use harper_brill::UPOS;
use harper_core::linting::{LintGroup, LintKind, Suggestion};
use harper_core::parsers::PlainEnglish;
use harper_core::spell::FstDictionary;
use harper_core::{Dialect, Document};
use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use serde::Serialize;
use std::sync::{Arc, Mutex, OnceLock};

#[derive(Debug, Serialize)]
pub struct HarperIssueDto {
    /// UTF-16 start offset in the input Java/Kotlin String.
    pub start: usize,
    /// UTF-16 end offset (exclusive) in the input Java/Kotlin String.
    pub end: usize,
    pub rule: String,
    pub kind: String,
    pub message: String,
    pub suggestions: Vec<String>,
}

static DICT: OnceLock<Arc<FstDictionary>> = OnceLock::new();
static LINTER_STANDARD: OnceLock<Mutex<LintGroup>> = OnceLock::new();
static LINTER_CASUAL: OnceLock<Mutex<LintGroup>> = OnceLock::new();
static LINTER_STRICT: OnceLock<Mutex<LintGroup>> = OnceLock::new();

fn shared_dict() -> Arc<FstDictionary> {
    DICT.get_or_init(|| FstDictionary::curated()).clone()
}

/// Maps Rust `char` index -> UTF-16 code-unit offset for exact Java/Kotlin String indexing
/// (important whenever emoji / surrogate pairs appear before an issue).
fn char_to_utf16_offsets(text: &str) -> Vec<usize> {
    let mut map = Vec::with_capacity(text.chars().count() + 1);
    let mut u16_pos = 0usize;
    for ch in text.chars() {
        map.push(u16_pos);
        u16_pos += ch.len_utf16();
    }
    map.push(u16_pos);
    map
}

fn apply_suggestion_text(orig: &[char], suggestion: &Suggestion) -> Option<String> {
    match suggestion {
        Suggestion::ReplaceWith(chars) => Some(chars.iter().collect()),
        Suggestion::Remove => Some(String::new()),
        Suggestion::InsertAfter(chars) => {
            let mut s: String = orig.iter().collect();
            s.extend(chars.iter());
            Some(s)
        }
    }
}

fn build_linter(profile: &str) -> LintGroup {
    let mut group = LintGroup::new_curated(shared_dict(), Dialect::American);
    // Audited across 601 real typing sessions: disable rules that duplicate McPheeEngine's own
    // spelling/split/spacing/caps passes or produce noise on technical/mobile prose.
    let always_off = [
        // Duplicates of McPheeEngine's spelling, spacing, splits, and caps passes
        "SpellCheck",
        "Spelling",
        "Spaces",
        "NoFrenchSpaces",
        "SplitWords",
        "MergeWords",
        "SentenceCapitalization",
        "CapitalizePersonalPronouns",
        // Typographic/markdown/style noise on mobile & technical messages
        "Dashes",
        "EnDash",
        "EmDash",
        "NumericRangeEnDash",
        "UseEllipsisCharacter",
        "EllipsisLength",
        "LongSentences",
        "OxfordComma",
        "NoOxfordComma",
        "UnclosedQuotes",
        "BoringWords",
        "AvoidCurses",
        "OrthographicConsistency",
        "Readability",
        "UseTitleCase",
        "UseCommaInsteadOfSemicolon",
        // High false-positive rules surfaced by 601-session telemetry audit
        "ExpandMemoryShorthands",
        "WrongNegative",
        "FindOut",
        "MassNouns",
        "Overall",
        "RedundantThat",
        "ThatWhich",
    ];
    for name in always_off {
        group.config.set_rule_enabled(name, false);
    }
    if profile != "strict" {
        // Keep casual/standard chats free of formal-register style nags; enable these in `formal`/`strict`.
        let non_formal_off = [
            "AvoidAndAlso",
            "CompoundNouns",
            "DiscourseMarkers",
            "QuantifierNeedsOf",
            "Gonna",
            "Gotta",
            "Wanna",
            "ExpandThough",
            "ExpandWith",
            "ExpandPeople",
            "ExpandFavourite",
            "ExpandTimeShorthands",
            "ByTheWay",
            "AsSoonAsPossible",
            "OkToOkay",
            "Informal",
            "Slang",
        ];
        for name in non_formal_off {
            group.config.set_rule_enabled(name, false);
        }
    }
    group
}

fn linter_for_profile(profile: &str) -> &'static Mutex<LintGroup> {
    match profile {
        "casual" => LINTER_CASUAL.get_or_init(|| Mutex::new(build_linter("casual"))),
        "strict" => LINTER_STRICT.get_or_init(|| Mutex::new(build_linter("strict"))),
        _ => LINTER_STANDARD.get_or_init(|| Mutex::new(build_linter("standard"))),
    }
}

pub fn list_rule_names() -> Vec<String> {
    let group = LintGroup::new_curated(shared_dict(), Dialect::American);
    let mut names: Vec<String> = group.all_descriptions().keys().map(|s| s.to_string()).collect();
    names.sort();
    names
}

/// POS-tagged complement to Harper's `ItsContraction`: catches predicative adjective/adverb clauses
/// (`"like its less dense."`, `"Its chilly out."`, `"Yeah its nice!"`, `"its pretty great"`) using
/// Harper's own Brill UPOS tagger while rejecting noun-phrase possessives (`"for its very high
/// correctness"`, `"its own accord"`, `"its ocean connection"`).
fn add_pos_its_predicate_lints(doc: &Document, u16_map: &[usize], out: &mut Vec<HarperIssueDto>) {
    let source = doc.get_source();
    let tokens = doc.get_tokens();
    let word_indices: Vec<usize> = tokens
        .iter()
        .enumerate()
        .filter_map(|(idx, t)| if t.kind.is_word() { Some(idx) } else { None })
        .collect();

    for wi in 0..word_indices.len() {
        let tidx = word_indices[wi];
        let tok = &tokens[tidx];
        let raw = tok.get_str(source);
        if raw != "its" && raw != "Its" {
            continue;
        }
        let s_u16 = u16_map[tok.span.start.min(source.len())];
        let e_u16 = u16_map[tok.span.end.min(source.len())];
        if out.iter().any(|existing| existing.start == s_u16 && existing.end == e_u16) {
            continue;
        }

        // Check whether a clause boundary separates this token from the previous word.
        let prev_boundary = if wi == 0 {
            true
        } else {
            let prev_tidx = word_indices[wi - 1];
            tokens[prev_tidx + 1..tidx]
                .iter()
                .any(|t| t.kind.is_punctuation() || t.kind.is_newline())
        };

        // Block possessive prepositions/determiners immediately before `its` (e.g. "for its very high correctness"),
        // while allowing subordinating conjunctions ("because its ...", "like its ...", "since its ...").
        let mut prev_is_verb = false;
        if !prev_boundary {
            let prev_tok = &tokens[word_indices[wi - 1]];
            let prev_low = prev_tok.get_str(source).to_ascii_lowercase();
            let prev_pos = prev_tok.kind.as_word().and_then(|m| m.as_ref()?.pos_tag);
            prev_is_verb = matches!(prev_pos, Some(UPOS::VERB));
            let prev_is_clause_conj = matches!(
                prev_low.as_str(),
                "like" | "because" | "since" | "though" | "although" | "while" | "if" | "unless" | "until" | "that" | "what" | "when" | "where" | "so" | "but" | "and" | "or"
            );
            let prev_is_poss_cue = !prev_is_clause_conj
                && (matches!(prev_pos, Some(UPOS::ADP | UPOS::DET))
                    || matches!(
                        prev_low.as_str(),
                        "of" | "for" | "from" | "with" | "without" | "in" | "into" | "on" | "by" | "at" | "to" | "about" | "through" | "under" | "over" | "within" | "against" | "despite" | "via" | "the" | "a" | "an" | "this" | "these" | "those"
                    ));
            if prev_is_poss_cue {
                continue;
            }
        }

        // Inspect tokens immediately following `its` within the same clause (stop at punctuation/newline).
        if wi + 1 >= word_indices.len() {
            continue;
        }
        let mut clause_words: Vec<usize> = Vec::with_capacity(4);
        for k in (wi + 1)..word_indices.len().min(wi + 5) {
            let prev_ti = word_indices[k - 1];
            let cur_ti = word_indices[k];
            if tokens[prev_ti + 1..cur_ti]
                .iter()
                .any(|t| t.kind.is_punctuation() || t.kind.is_newline())
            {
                break;
            }
            clause_words.push(cur_ti);
        }
        if clause_words.is_empty() {
            continue;
        }

        let first = &tokens[clause_words[0]];
        let first_low = first.get_str(source).to_ascii_lowercase();
        let first_pos = first.kind.as_word().and_then(|m| m.as_ref()?.pos_tag);

        // Skip explicit possessive heads like "its own ..." / "its only ...".
        if first_low == "own" || first_low == "only" {
            continue;
        }

        // Unambiguous non-possessive complements: "its all ...", "its about ...", "its around ...",
        // "its like ...", "its ok/okay/alright".
        let direct_non_possessive = matches!(
            first_low.as_str(),
            "all" | "about" | "around" | "like" | "ok" | "okay" | "alright"
        );

        // Scan optional leading adverbs ("not", "already", "less", "pretty", "very", "just", "so", "too")
        // followed by a predicative complement NOT modifying an immediately following noun.
        let mut idx = 0usize;
        let mut saw_adv = false;
        while !direct_non_possessive && idx < clause_words.len() && idx < 2 {
            let t = &tokens[clause_words[idx]];
            let low = t.get_str(source).to_ascii_lowercase();
            let pos = t.kind.as_word().and_then(|m| m.as_ref()?.pos_tag);
            if matches!(
                low.as_str(),
                "not" | "never" | "already" | "always" | "still" | "just" | "actually"
                    | "basically" | "probably" | "definitely" | "literally" | "almost"
                    | "really" | "quite" | "kinda" | "sorta"
                    | "less" | "more" | "pretty" | "so" | "too" | "very" | "much" | "way" | "super"
            ) || matches!(pos, Some(UPOS::ADV | UPOS::PART))
            {
                saw_adv = true;
                idx += 1;
            } else {
                break;
            }
        }

        let matches_predicate = if direct_non_possessive {
            true
        } else if idx < clause_words.len() {
            let head = &tokens[clause_words[idx]];
            let head_low = head.get_str(source).to_ascii_lowercase();
            let head_pos = head.kind.as_word().and_then(|m| m.as_ref()?.pos_tag);
            // English forbids a possessive determiner before another determiner/pronoun
            // ("its already a problem", "its not the issue", "its just my luck").
            let head_is_det_or_pron = saw_adv
                && (matches!(head_pos, Some(UPOS::DET | UPOS::PRON))
                    || matches!(
                        head_low.as_str(),
                        "a" | "an" | "the" | "my" | "your" | "our" | "their" | "this" | "that" | "these" | "those" | "no"
                    ));
            if head_is_det_or_pron {
                true
            } else {
                // After a transitive verb ("know its worth", "lost its cool"), a word that can be a noun
                // is the direct object of that verb unless an adverb precedes it ("think its very cool").
                let ambiguous_noun_head = head.kind.is_noun() && !saw_adv && prev_is_verb;
                let head_is_adj_or_pred = !ambiguous_noun_head
                    && (matches!(head_pos, Some(UPOS::ADJ | UPOS::VERB | UPOS::AUX))
                        || (head.kind.is_adjective() && !head.kind.is_noun()));
                if !head_is_adj_or_pred {
                    false
                } else {
                    // Ensure the adjective/participle is predicative (end of clause, or followed by
                    // conjunction/prep/infinitive/verb), NOT an attributive modifier before a noun
                    // ("its less dense foam", "its already impressive record", "its high correctness").
                    match clause_words.get(idx + 1) {
                        None => true,
                        Some(&next_ti) => {
                            let nt = &tokens[next_ti];
                            let npos = nt.kind.as_word().and_then(|m| m.as_ref()?.pos_tag);
                            let next_is_noun = matches!(npos, Some(UPOS::NOUN | UPOS::PROPN))
                                || (nt.kind.is_noun() && !nt.kind.is_conjunction() && !nt.kind.is_preposition() && !nt.kind.is_verb());
                            !next_is_noun
                        }
                    }
                }
            }
        } else {
            saw_adv && matches!(first_pos, Some(UPOS::ADV))
        };

        if matches_predicate {
            let rep = if raw.starts_with('I') { "It's" } else { "it's" };
            out.push(HarperIssueDto {
                start: s_u16,
                end: e_u16,
                rule: "ItsPredicateContraction".to_string(),
                kind: "WordChoice".to_string(),
                message: "Did you mean the contraction `it's` (it is / it has)?".to_string(),
                suggestions: vec![rep.to_string()],
            });
        }
    }
}

pub fn lint_text(text: &str, profile: &str) -> Result<Vec<HarperIssueDto>, &'static str> {
    if text.is_empty() {
        return Ok(Vec::new());
    }
    let parser = PlainEnglish;
    let doc = Document::new(text, &parser, shared_dict().as_ref());
    let u16_map = char_to_utf16_offsets(text);
    let source = doc.get_source();
    let mut out = Vec::new();

    let mut linter = linter_for_profile(profile)
        .lock()
        .map_err(|_| "HARPER_LINTER_MUTEX_POISONED")?;
    let organized = linter.organized_lints(&doc);
    for (rule_name, lints) in organized {
        for lint in lints {
            if lint.lint_kind == LintKind::Spelling {
                continue;
            }
            let s_char = lint.span.start.min(source.len());
            let e_char = lint.span.end.min(source.len());
            if s_char >= e_char {
                continue;
            }
            let orig = &source[s_char..e_char];
            let orig_str: String = orig.iter().collect();
            // Skip known benign idioms/syntax operators surfaced in corpus audit:
            // - "you guys" misparsed by PronounVerbAgreement as verb "guy"
            // - uppercase option label "A is right" misparsed by AnA as article
            // - search operator tokens like "to:me" or "from:me"
            if rule_name == "PronounVerbAgreement" && orig_str.eq_ignore_ascii_case("guys") {
                continue;
            }
            if rule_name == "AnA" && orig_str == "A" {
                let tail: String = source[e_char..source.len().min(e_char + 6)].iter().collect();
                let next_w = tail.trim_start().split_whitespace().next().unwrap_or("");
                if matches!(next_w, "is" | "are" | "was" | "were" | "or" | "and" | "=") {
                    continue;
                }
            }
            if source.get(e_char) == Some(&':') || (s_char > 0 && source.get(s_char - 1) == Some(&':')) {
                continue;
            }
            let mut suggs = Vec::with_capacity(lint.suggestions.len());
            for sug in &lint.suggestions {
                if let Some(rep) = apply_suggestion_text(orig, sug) {
                    if !suggs.contains(&rep) {
                        suggs.push(rep);
                    }
                }
            }
            if suggs.is_empty() {
                continue;
            }
            out.push(HarperIssueDto {
                start: u16_map[s_char],
                end: u16_map[e_char],
                rule: rule_name.clone(),
                kind: format!("{:?}", lint.lint_kind),
                message: lint.message,
                suggestions: suggs,
            });
        }
    }
    drop(linter);

    add_pos_its_predicate_lints(&doc, &u16_map, &mut out);
    out.sort_by_key(|i| (i.start, i.end));
    Ok(out)
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_HarperGrammarBridge_nativeLint(
    mut env: JNIEnv,
    _class: JClass,
    input: JString,
    profile: JString,
) -> jstring {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let text: String = match env.get_string(&input) {
            Ok(s) => s.into(),
            Err(_) => return std::ptr::null_mut(),
        };
        let prof: String = match env.get_string(&profile) {
            Ok(s) => s.into(),
            Err(_) => "standard".to_string(),
        };
        let issues = match lint_text(&text, &prof) {
            Ok(list) => list,
            Err(_) => return std::ptr::null_mut(),
        };
        let json = match serde_json::to_string(&issues) {
            Ok(j) => j,
            Err(_) => return std::ptr::null_mut(),
        };
        match env.new_string(json) {
            Ok(js) => js.into_raw(),
            Err(_) => std::ptr::null_mut(),
        }
    }));
    match result {
        Ok(ptr) => ptr,
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_HarperGrammarBridge_nativeVersion(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        match env.new_string("harper-core-3.2") {
            Ok(js) => js.into_raw(),
            Err(_) => std::ptr::null_mut(),
        }
    }));
    match result {
        Ok(ptr) => ptr,
        Err(_) => std::ptr::null_mut(),
    }
}
