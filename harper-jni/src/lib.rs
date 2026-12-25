use harper_brill::UPOS;
use harper_core::linting::{LintGroup, LintKind, Suggestion};
use harper_core::parsers::PlainEnglish;
use harper_core::spell::FstDictionary;
use harper_core::{Dialect, Document};
use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use serde::Serialize;
use std::cell::Cell;
use std::panic::{self, AssertUnwindSafe, Location};
use std::sync::{Arc, Mutex, Once, OnceLock, PoisonError};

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

/// What this library was built from. Its builds for the app and for the JVM tests are made by hand, so
/// `HarperLibraryTest` looks for these bytes in both to tell when one is out of date.
#[no_mangle]
pub static HARPER_JNI_BUILT_FROM: [&[u8]; 3] =
    [include_bytes!("lib.rs"), include_bytes!("../Cargo.toml"), include_bytes!("../Cargo.lock")];

/// Checks one text at a time with a linter of its own.
struct Checker {
    profile: &'static str,
    /// None until the first check and during one. A check that panics leaves its linter half changed,
    /// so that one is dropped and the next text gets a new one.
    linter: Option<LintGroup>,
    /// The last text a check panicked on, and where. The same text is asked for again with every move
    /// of the caret, and would only panic again.
    failed: Option<(String, String)>,
}

impl Checker {
    const fn new(profile: &'static str) -> Self {
        Self { profile, linter: None, failed: None }
    }
}

static DICT: OnceLock<Arc<FstDictionary>> = OnceLock::new();
static CHECKER_STANDARD: Mutex<Checker> = Mutex::new(Checker::new("standard"));
static CHECKER_CASUAL: Mutex<Checker> = Mutex::new(Checker::new("casual"));
static CHECKER_STRICT: Mutex<Checker> = Mutex::new(Checker::new("strict"));
/// Candidate scoring's own linter: a key press scoring a few words never waits behind a
/// whole-document lint holding one of the profile linters on another thread.
static CHECKER_SCORING: Mutex<Checker> = Mutex::new(Checker::new("standard"));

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

fn checker_for_profile(profile: &str) -> &'static Mutex<Checker> {
    match profile {
        "casual" => &CHECKER_CASUAL,
        "strict" => &CHECKER_STRICT,
        _ => &CHECKER_STANDARD,
    }
}

/// Runs `work`. If it panics, `Err` is the place in the code, and only that: the message of a panic
/// can quote the text ("byte index 3 is not a char boundary; it is inside ..."), so it is not kept.
///
/// Nothing can catch a stack overflow or an abort, which end the process. No text is known to cause
/// one: 192 KB of stack were enough for every kind tried, up to 120,000 characters (2026-12-23), and
/// the threads that check texts have about 1 MB.
fn catch_panic<T>(work: impl FnOnce() -> T) -> Result<T, String> {
    thread_local! {
        static CATCHING: Cell<bool> = const { Cell::new(false) };
        static PLACE: Cell<Option<String>> = const { Cell::new(None) };
    }
    static HOOK: Once = Once::new();
    HOOK.call_once(|| {
        let earlier = panic::take_hook();
        panic::set_hook(Box::new(move |info| {
            if CATCHING.get() {
                PLACE.set(info.location().map(code_place));
            } else {
                earlier(info);
            }
        }));
    });
    let outer = CATCHING.replace(true);
    let result = panic::catch_unwind(AssertUnwindSafe(work));
    CATCHING.set(outer);
    result.map_err(|_| PLACE.take().unwrap_or_else(|| "unknown place".to_string()))
}

/// `harper-core-3.2.0/src/linting/there_is_agreement.rs:247`, without the build computer's folders.
fn code_place(location: &Location) -> String {
    let file = location.file();
    let in_crate = file
        .split_once("/registry/src/")
        .and_then(|(_, rest)| rest.split_once('/'))
        .map_or(file, |(_, rest)| rest);
    format!("{in_crate}:{}", location.line())
}

/// Does `work` on `text` with the linter of `checker`, or says where in the code that panicked.
fn check<T>(
    checker: &Mutex<Checker>,
    text: &str,
    work: impl FnOnce(&mut LintGroup) -> T,
) -> Result<T, String> {
    // No panic leaves a broken linter in the checker, so a poisoned lock says nothing about it.
    let mut checker = checker.lock().unwrap_or_else(PoisonError::into_inner);
    if let Some((_, place)) = checker.failed.as_ref().filter(|(failed, _)| failed == text) {
        return Err(place.clone());
    }
    let result = catch_panic(|| {
        let mut linter = checker.linter.take().unwrap_or_else(|| build_linter(checker.profile));
        let result = work(&mut linter);
        checker.linter = Some(linter);
        result
    });
    if let Err(place) = &result {
        checker.failed = Some((text.to_string(), place.clone()));
    }
    result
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

/// The grammar issues of `text`, or the place in the code where its check panicked.
pub fn lint_text(text: &str, profile: &str) -> Result<Vec<HarperIssueDto>, String> {
    if text.is_empty() {
        return Ok(Vec::new());
    }
    check(checker_for_profile(profile), text, |linter| document_issues(linter, text))
}

fn document_issues(linter: &mut LintGroup, text: &str) -> Vec<HarperIssueDto> {
    let parser = PlainEnglish;
    let doc = Document::new(text, &parser, shared_dict().as_ref());
    let u16_map = char_to_utf16_offsets(text);
    let source = doc.get_source();
    let mut out = Vec::new();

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

    add_pos_its_predicate_lints(&doc, &u16_map, &mut out);
    out.sort_by_key(|i| (i.start, i.end));
    out
}

/// Answers Kotlin in JSON: `{"Ok": ...}`, or `{"Err": "<why there is no answer>"}`. Null only after a
/// JNI call failed, which leaves its own Java exception to be thrown.
fn answer<T: Serialize>(
    env: &mut JNIEnv,
    work: impl FnOnce(&mut JNIEnv) -> jni::errors::Result<Result<T, String>>,
) -> jstring {
    let result = match catch_panic(|| work(env)) {
        Ok(Ok(result)) => result,
        Ok(Err(_)) => return std::ptr::null_mut(),
        Err(place) => Err(place),
    };
    match serde_json::to_string(&result).map(|json| env.new_string(json)) {
        Ok(Ok(js)) => js.into_raw(),
        _ => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_HarperGrammarBridge_nativeLint(
    mut env: JNIEnv,
    _class: JClass,
    input: JString,
    profile: JString,
) -> jstring {
    answer(&mut env, |env| {
        let text: String = env.get_string(&input)?.into();
        let prof: String = env.get_string(&profile)?.into();
        Ok(lint_text(&text, &prof))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_HarperGrammarBridge_nativeVersion(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        match env.new_string("harper-core-3.3") {
            Ok(js) => js.into_raw(),
            Err(_) => std::ptr::null_mut(),
        }
    }));
    match result {
        Ok(ptr) => ptr,
        Err(_) => std::ptr::null_mut(),
    }
}

fn trim_words_tail(s: &str, max_words: usize) -> String {
    let words: Vec<&str> = s.split_whitespace().collect();
    if words.len() <= max_words {
        words.join(" ")
    } else {
        words[words.len() - max_words..].join(" ")
    }
}

fn trim_words_head(s: &str, max_words: usize) -> String {
    let words: Vec<&str> = s.split_whitespace().collect();
    if words.len() <= max_words {
        words.join(" ")
    } else {
        words[..max_words].join(" ")
    }
}

/// Evaluates candidate words in local clause context (`prefix_clause` + candidate + optional
/// `suffix_clause`) using Harper's warmed FST dictionary, Brill UPOS tagger, and grammar linter.
///
/// Returns one score delta in bits per candidate: `0.0` = neutral, negative = grammatical fit
/// bonus, positive = grammatical lint or UPOS transition penalty. `Err` is the place in the code
/// where the check of one of them panicked.
pub fn score_candidates(
    prefix_clause: &str,
    suffix_clause: &str,
    candidates: &[String],
) -> Result<Vec<f32>, String> {
    if candidates.is_empty() {
        return Ok(Vec::new());
    }
    let asked = format!("{prefix_clause:?} {candidates:?} {suffix_clause:?}");
    check(&CHECKER_SCORING, &asked, |linter| {
        candidate_scores(linter, prefix_clause, suffix_clause, candidates)
    })
}

fn candidate_scores(
    linter: &mut LintGroup,
    prefix_clause: &str,
    suffix_clause: &str,
    candidates: &[String],
) -> Vec<f32> {
    let prefix = trim_words_tail(prefix_clause, 10);
    let suffix = trim_words_head(suffix_clause, 4);
    let parser = PlainEnglish;
    let dict = shared_dict();

    let mut scores = Vec::with_capacity(candidates.len());
    for cand in candidates {
        let trimmed = cand.trim();
        if trimmed.is_empty() {
            scores.push(0.0);
            continue;
        }
        let mut clause = String::with_capacity(prefix.len() + trimmed.len() + suffix.len() + 4);
        if !prefix.is_empty() {
            clause.push_str(&prefix);
            clause.push(' ');
        }
        let cand_char_start = clause.chars().count();
        clause.push_str(trimmed);
        let cand_char_end = clause.chars().count();
        if !suffix.is_empty() {
            clause.push(' ');
            clause.push_str(&suffix);
        }
        if !clause.ends_with(['.', '!', '?']) {
            clause.push('.');
        }

        let doc = Document::new(&clause, &parser, dict.as_ref());
        let source = doc.get_source();
        let tokens = doc.get_tokens();
        let word_indices: Vec<usize> = tokens
            .iter()
            .enumerate()
            .filter_map(|(idx, t)| if t.kind.is_word() { Some(idx) } else { None })
            .collect();

        // Locate the candidate word inside the tokenized clause.
        let cand_word_pos = word_indices.iter().position(|&ti| {
            let sp = tokens[ti].span;
            sp.start < cand_char_end && sp.end > cand_char_start
        });

        let mut score: f32 = 0.0;

        // 1. Harper curated grammar lints overlapping the candidate or its adjacent neighbor.
        let win_start = cand_char_start.saturating_sub(12);
        let win_end = (cand_char_end + 12).min(source.len());
        let organized = linter.organized_lints(&doc);
        let mut grammar_hits = 0usize;
        for (rule_name, lints) in organized {
            for lint in lints {
                if lint.lint_kind == LintKind::Spelling {
                    continue;
                }
                if rule_name == "PronounVerbAgreement"
                    && tokens
                        .iter()
                        .any(|t| t.span == lint.span && t.get_str(source).eq_ignore_ascii_case("guys"))
                {
                    continue;
                }
                let s = lint.span.start.min(source.len());
                let e = lint.span.end.min(source.len());
                if s < win_end && e > win_start {
                    grammar_hits += 1;
                }
            }
        }
        score += (grammar_hits as f32) * 3.2;

        // 1b. Run POS-based `its`/`it's` predicate check when suffix context is present.
        if !suffix.is_empty() && trimmed.eq_ignore_ascii_case("its") {
            let mut u16_map: Vec<usize> = Vec::with_capacity(source.len() + 1);
            let mut u16_pos = 0usize;
            for ch in source {
                u16_map.push(u16_pos);
                u16_pos += ch.len_utf16();
            }
            u16_map.push(u16_pos);
            let mut its_lints = Vec::new();
            add_pos_its_predicate_lints(&doc, &u16_map, &mut its_lints);
            let cand_u16_s = u16_map[cand_char_start.min(source.len())];
            let cand_u16_e = u16_map[cand_char_end.min(source.len())];
            if its_lints.iter().any(|l| l.start < cand_u16_e && l.end > cand_u16_s) {
                score += 2.6;
            }
        }

        // 2. Lexical feasibility (curated FST dictionary POS flags) + Brill UPOS transition check.
        if let Some(wi) = cand_word_pos {
            let cand_tok = &tokens[word_indices[wi]];
            let cand_low = trimmed.to_ascii_lowercase();
            let cand_meta = cand_tok.kind.as_word().and_then(|m| m.as_ref());
            let cand_pos = cand_meta.and_then(|m| m.pos_tag);
            let has_lex_flags = cand_tok.kind.is_noun()
                || cand_tok.kind.is_verb()
                || cand_tok.kind.is_adjective()
                || cand_tok.kind.is_adverb()
                || cand_tok.kind.is_pronoun()
                || cand_tok.kind.is_preposition()
                || cand_tok.kind.is_conjunction()
                || cand_tok.kind.is_determiner();
            let cand_is_noun = if has_lex_flags {
                cand_tok.kind.is_noun()
            } else {
                matches!(cand_pos, Some(UPOS::NOUN | UPOS::PROPN))
            };
            let cand_is_adj = if has_lex_flags {
                cand_tok.kind.is_adjective()
            } else {
                matches!(cand_pos, Some(UPOS::ADJ))
            };
            let cand_is_verb = if has_lex_flags {
                cand_tok.kind.is_verb()
            } else {
                matches!(cand_pos, Some(UPOS::VERB | UPOS::AUX))
            };
            let cand_is_adv = if has_lex_flags {
                cand_tok.kind.is_adverb()
            } else {
                matches!(cand_pos, Some(UPOS::ADV))
            };
            let cand_is_pron = if has_lex_flags {
                cand_tok.kind.is_pronoun()
            } else {
                matches!(cand_pos, Some(UPOS::PRON))
            };
            let cand_is_det = if has_lex_flags {
                cand_tok.kind.is_determiner()
            } else {
                matches!(cand_pos, Some(UPOS::DET))
            };
            let cand_is_num = matches!(cand_pos, Some(UPOS::NUM))
                || matches!(
                    cand_low.as_str(),
                    "zero" | "one" | "two" | "three" | "four" | "five" | "six" | "seven"
                        | "eight" | "nine" | "ten" | "eleven" | "twelve" | "hundred" | "thousand"
                );
            let cand_is_intj = matches!(cand_pos, Some(UPOS::INTJ))
                || matches!(
                    cand_low.as_str(),
                    "wow" | "yeah" | "yes" | "no" | "okay" | "ok" | "hey" | "oh" | "whoa" | "man" | "god" | "nice" | "cool" | "great" | "really" | "right" | "sure"
                );
            let cand_is_pure_det = matches!(
                cand_low.as_str(),
                "a" | "an" | "the" | "my" | "your" | "our" | "their" | "his" | "her" | "its" | "every" | "each" | "another"
            ) || (cand_is_det && !cand_is_noun && !cand_is_adj && !cand_is_pron);
            let cand_is_pure_prep_or_conj = (cand_tok.kind.is_preposition() || cand_tok.kind.is_conjunction())
                && !cand_is_noun
                && !cand_is_adj
                && !cand_is_num;

            let next_tok_opt = word_indices.get(wi + 1).map(|&ti| &tokens[ti]);
            let next_is_noun = next_tok_opt
                .map(|t| {
                    let p = t.kind.as_word().and_then(|m| m.as_ref()?.pos_tag);
                    matches!(p, Some(UPOS::NOUN | UPOS::PROPN)) || (t.kind.is_noun() && !t.kind.is_verb())
                })
                .unwrap_or(false);

            let prev_ti_opt = if wi > 0 { Some(word_indices[wi - 1]) } else { None };
            let has_punct_between = prev_ti_opt
                .map(|prev_ti| {
                    tokens[prev_ti + 1..word_indices[wi]]
                        .iter()
                        .any(|t| t.kind.is_punctuation() || t.kind.is_newline())
                })
                .unwrap_or(true);
            let prev_tok_opt = if !has_punct_between {
                prev_ti_opt.map(|ti| &tokens[ti])
            } else {
                None
            };
            let prev_low = prev_tok_opt
                .map(|t| t.get_str(source).to_ascii_lowercase())
                .unwrap_or_default();
            let prev_pos = prev_tok_opt.and_then(|t| t.kind.as_word().and_then(|m| m.as_ref()?.pos_tag));
            let prev2_low = if wi >= 2 && !has_punct_between {
                let p2_ti = word_indices[wi - 2];
                let p1_ti = word_indices[wi - 1];
                let p2_punct = tokens[p2_ti + 1..p1_ti]
                    .iter()
                    .any(|t| t.kind.is_punctuation() || t.kind.is_newline());
                if !p2_punct {
                    tokens[p2_ti].get_str(source).to_ascii_lowercase()
                } else {
                    String::new()
                }
            } else {
                String::new()
            };

            // 2a. Clause-aware scoring for high-frequency ambiguous contractions & standalone I/you.
            let is_clause_start = prev_tok_opt.is_none();
            let prev_is_clause_intro = is_clause_start
                || matches!(
                    prev_low.as_str(),
                    "because" | "since" | "if" | "unless" | "though" | "although" | "while"
                        | "until" | "til" | "so" | "but" | "and" | "or" | "that" | "now" | "then"
                        | "think" | "know" | "hope" | "guess" | "believe" | "feel" | "find"
                        | "mean" | "say" | "said" | "told" | "sure" | "glad" | "bet" | "wish"
                        | "yeah" | "yes" | "no" | "ok" | "okay" | "well" | "wait" | "hey"
                        | "maybe" | "probably" | "actually" | "honestly" | "hopefully"
                        | "tomorrow" | "later" | "soon" | "tonight" | "otherwise"
                );
            let prev_is_poss_prep = matches!(
                prev_low.as_str(),
                "in" | "for" | "of" | "on" | "at" | "by" | "from" | "into" | "with" | "over"
                    | "under" | "without" | "through" | "via" | "despite" | "against" | "about"
                    | "the" | "a" | "an"
            );

            match cand_low.as_str() {
                "it's" | "its" => {
                    let is_contr = cand_low == "it's";
                    if prev_is_poss_prep {
                        score += if is_contr { 1.8 } else { -1.2 };
                    } else if prev_is_clause_intro || matches!(prev_low.as_str(), "like" | "weird" | "nice" | "cool" | "crazy") {
                        score += if is_contr { -1.2 } else { 1.4 };
                    }
                }
                "i'll" | "ill" => {
                    let is_contr = cand_low == "i'll";
                    let prev_ill_literal = matches!(
                        prev_low.as_str(),
                        "am" | "is" | "was" | "were" | "be" | "been" | "being" | "feel" | "feels"
                            | "felt" | "feeling" | "become" | "became" | "get" | "got" | "getting"
                            | "fall" | "fell" | "fallen" | "very" | "quite" | "too" | "extremely"
                            | "severely" | "mentally" | "terminally" | "critically" | "chronically"
                            | "physically" | "seriously" | "the" | "an" | "a" | "my" | "your" | "his" | "her"
                    );
                    if prev_ill_literal {
                        score += if is_contr { 2.0 } else { -1.4 };
                    } else if prev_is_clause_intro || matches!(prev_low.as_str(), "after" | "when" | "once") {
                        score += if is_contr { -0.9 } else { 1.4 };
                    }
                }
                "i'd" | "id" => {
                    let is_contr = cand_low == "i'd";
                    let prev_id_literal = matches!(
                        prev_low.as_str(),
                        "the" | "a" | "an" | "my" | "your" | "his" | "her" | "our" | "their"
                            | "this" | "each" | "every" | "any" | "no" | "same" | "new" | "old"
                            | "valid" | "fake" | "real" | "unique" | "user" | "photo" | "caller"
                            | "face" | "touch" | "session" | "message" | "event" | "account"
                            | "tax" | "student" | "state" | "gov" | "government" | "apple"
                            | "google" | "device" | "layout" | "card" | "number" | "by" | "with" | "for" | "of"
                    );
                    if prev_id_literal {
                        score += if is_contr { 2.2 } else { -1.4 };
                    } else if prev_is_clause_intro {
                        if !is_contr { score += 1.8; }
                    }
                }
                "let's" | "lets" => {
                    let is_contr = cand_low == "let's";
                    let prev_3sg = matches!(
                        prev_low.as_str(),
                        "he" | "she" | "it" | "this" | "which" | "who" | "what"
                    ) || (prev_low == "that" && !matches!(prev2_low.as_str(), "think" | "know" | "hope" | "said" | "mean" | "sure" | "glad"))
                        || prev_tok_opt
                            .map(|t| {
                                !prev_is_clause_intro
                                    && t.kind.is_noun()
                                    && !t.kind.is_plural_noun()
                                    && !t.kind.is_preposition()
                                    && !t.kind.is_conjunction()
                            })
                            .unwrap_or(false);
                    if prev_3sg {
                        score += if is_contr { 2.2 } else { -1.4 };
                    } else if prev_is_clause_intro || matches!(prev_low.as_str(), "first" | "next" | "also") {
                        score += if is_contr { -1.1 } else { 1.4 };
                    }
                }
                "we're" | "were" => {
                    let is_contr = cand_low == "we're";
                    let prev_plural_subj = matches!(
                        prev_low.as_str(),
                        "we" | "they" | "you" | "there" | "who" | "which" | "all" | "both"
                            | "many" | "some" | "few" | "these" | "those" | "people" | "things"
                    ) || (prev_low == "that" && !matches!(prev2_low.as_str(), "think" | "know" | "hope" | "said" | "believe" | "feel" | "sure" | "glad" | "mean"))
                        || prev_tok_opt.map(|t| t.kind.is_plural_noun()).unwrap_or(false);
                    if prev_plural_subj {
                        score += if is_contr { 2.0 } else { -1.4 };
                    } else if prev_is_clause_intro {
                        score += if is_contr { -1.2 } else { 1.4 };
                    }
                }
                "we'll" | "well" => {
                    let is_contr = cand_low == "we'll";
                    let prev_well_literal = matches!(
                        prev_low.as_str(),
                        "as" | "very" | "pretty" | "quite" | "so" | "too" | "really" | "super"
                            | "fairly" | "equally" | "how" | "the" | "a" | "an" | "do" | "does"
                            | "did" | "doing" | "done" | "go" | "goes" | "went" | "gone" | "going"
                            | "work" | "works" | "worked" | "working" | "feel" | "feels" | "felt"
                            | "feeling" | "know" | "knows" | "knew" | "known" | "fit" | "fits"
                            | "play" | "plays" | "played" | "sleep" | "slept" | "fare" | "fared"
                            | "age" | "aged" | "hold" | "held" | "turn" | "turned" | "run" | "ran"
                            | "written" | "made" | "built" | "designed" | "said" | "put"
                    );
                    let prev_well_contr = matches!(
                        prev_low.as_str(),
                        "tomorrow" | "later" | "soon" | "tonight" | "hopefully" | "maybe"
                            | "then" | "otherwise" | "if" | "unless" | "once" | "when" | "until"
                            | "til" | "think" | "hope" | "bet" | "guess" | "sure"
                    );
                    if prev_well_literal {
                        score += if is_contr { 1.8 } else { -1.4 };
                    } else if prev_well_contr {
                        score += if is_contr { -1.0 } else { 1.2 };
                    }
                }
                "i" | "you" => {
                    let is_you = cand_low == "you";
                    let prev_obj_you = matches!(
                        prev_low.as_str(),
                        "to" | "for" | "with" | "of" | "from" | "at" | "about" | "by" | "on"
                            | "without" | "against" | "thank" | "thanks" | "tell" | "told" | "see"
                            | "saw" | "give" | "gave" | "ask" | "asked" | "help" | "helped"
                            | "miss" | "missed" | "love" | "loved" | "meet" | "met" | "call"
                            | "called" | "text" | "email" | "send" | "sent" | "show" | "showed"
                            | "let" | "are" | "were" | "hate" | "need" | "want" | "believe"
                            | "trust" | "watch" | "hear" | "heard" | "wish" | "remind" | "join"
                            | "visit" | "follow"
                    );
                    let prev_subj_i = matches!(prev_low.as_str(), "am" | "was");
                    if prev_obj_you {
                        score += if is_you { -2.0 } else { 2.0 };
                    } else if prev_subj_i {
                        score += if is_you { 2.0 } else { -2.0 };
                    }
                }
                _ => {}
            }

            if prev_tok_opt.is_some() {
                // `that` after epistemic verbs ("think that ...", "know that ...") introduces a clause, not a noun phrase.
                let that_is_complementizer = prev_low == "that"
                    && matches!(
                        prev2_low.as_str(),
                        "think" | "know" | "hope" | "believe" | "feel" | "said" | "say" | "told"
                            | "mean" | "means" | "sure" | "glad" | "wish" | "see" | "saw" | "find"
                            | "found" | "notice" | "noticed" | "realize" | "heard" | "guess" | "assume"
                    );

                // Determiners ("a", "an", "the", "this", "that", "these", "those", "my", "our", "your", "their", "his", "her", "every", "each", "some", "any", "no")
                let prev_is_det = !that_is_complementizer
                    && (matches!(
                        prev_low.as_str(),
                        "a" | "an" | "the" | "this" | "that" | "these" | "those"
                            | "my" | "your" | "our" | "their" | "his" | "her"
                            | "every" | "each" | "some" | "any" | "no" | "another"
                    ) || matches!(prev_pos, Some(UPOS::DET)));

                if prev_is_det {
                    if cand_is_pure_det && prev_low != "all" && prev_low != "both" && prev_low != "half" {
                        // Reject stacked determiners ("the your", "a my", "this the")
                        score += 2.4;
                    } else if cand_is_pure_prep_or_conj {
                        // Reject determiner followed directly by preposition/conjunction ("the for", "a to")
                        score += 2.2;
                    } else if next_is_noun {
                        // DET [cand] NOUN -> adjective/number strongly preferred ("a wide road" vs "a ride road")
                        if (cand_is_adj || cand_is_num) && !cand_is_verb {
                            score -= 1.4;
                        } else if cand_is_adj {
                            score -= 0.7;
                        } else if !cand_is_noun && !cand_is_adv {
                            score += 1.8;
                        } else if cand_is_verb && !cand_is_adj {
                            score += 0.9;
                        }
                    } else if cand_is_noun || cand_is_adj || cand_is_num {
                        score -= 0.7;
                    } else if cand_is_verb && !cand_is_noun {
                        // "this hear" vs "this year"
                        score += 2.2;
                    }
                }

                // Prepositions ("in", "on", "at", "for", "of", "with", "from", "into", "about", "by", ...)
                let prev_is_prep = matches!(
                    prev_low.as_str(),
                    "in" | "on" | "at" | "for" | "of" | "with" | "from" | "into" | "about" | "by"
                        | "under" | "over" | "through" | "without" | "during" | "between" | "against"
                        | "around" | "behind" | "beside" | "toward" | "towards" | "upon" | "within"
                );
                if prev_is_prep {
                    let cand_is_gerund = cand_is_verb && cand_low.ends_with("ing");
                    if cand_is_noun || cand_is_pron || cand_is_det || cand_is_adj || cand_is_num || cand_is_gerund {
                        score -= 0.6;
                    } else if cand_is_verb && !cand_is_noun && !cand_is_gerund {
                        // "at go", "for took"
                        score += 1.6;
                    }
                }

                // Infinitive "to" or modal/auxiliary/contraction-modal ("can", "will", "would", ..., "I'd", "I'll", "we'll", "let's")
                let prev_expects_verb = matches!(
                    prev_low.as_str(),
                    "can" | "will" | "would" | "could" | "should" | "must" | "might" | "may"
                        | "did" | "do" | "does" | "don't" | "doesn't" | "didn't" | "won't" | "can't"
                        | "cannot" | "couldn't" | "wouldn't" | "shouldn't" | "let's"
                        | "i'd" | "i'll" | "we'll" | "we'd" | "you'd" | "you'll"
                        | "they'd" | "they'll" | "he'd" | "he'll" | "she'd" | "she'll"
                );
                if prev_expects_verb {
                    if cand_is_verb {
                        score -= 1.2;
                    } else if !cand_is_adv {
                        score += 2.2;
                    }
                } else if prev_low == "to" {
                    if cand_is_verb && !cand_is_noun {
                        score -= 1.0;
                    } else if cand_is_verb {
                        score -= 0.4;
                    } else if !cand_is_noun && !cand_is_adj && !cand_is_det && !cand_is_pron {
                        score += 1.0;
                    }
                }

                // Subject pronouns ("i", "we", "they", "you", "he", "she", "it") -> verb/aux/adv expected
                let prev_is_subj_pron = matches!(prev_low.as_str(), "i" | "we" | "they" | "you" | "he" | "she" | "it");
                if prev_is_subj_pron {
                    let prev_is_3sg_pron = matches!(prev_low.as_str(), "he" | "she" | "it");
                    if cand_is_verb || cand_is_adv {
                        // For 3rd-person singular subject ("he", "she", "it"), penalize bare uninflected
                        // non-past non-modal verbs ("he book" vs "he took", "she make" vs "she made").
                        let is_modal_or_aux = matches!(
                            cand_low.as_str(),
                            "can" | "could" | "will" | "would" | "should" | "must" | "might" | "may"
                                | "did" | "had" | "was" | "is" | "has" | "doesn't" | "didn't"
                                | "won't" | "can't" | "couldn't" | "wouldn't" | "shouldn't" | "isn't" | "wasn't" | "hasn't"
                        );
                        let is_inflected_3sg_or_past = is_modal_or_aux
                            || cand_meta
                                .map(|m| m.is_verb_past_form() || m.is_verb_third_person_singular_present_form())
                                .unwrap_or(false)
                            || cand_low.ends_with('s')
                            || cand_low.ends_with("ed");
                        if prev_is_3sg_pron && !cand_is_adv && !is_inflected_3sg_or_past {
                            score += 1.6;
                        } else {
                            score -= 0.8;
                        }
                    } else if cand_is_noun && !cand_is_verb {
                        score += 1.8;
                    }
                }

                // Discourse interjections ("oh", "whoa", "hey", "ah") prefer interjections/adverbs over bare singular nouns ("oh wow" vs "oh row").
                let prev_is_intj = matches!(prev_low.as_str(), "oh" | "ah" | "whoa" | "ooh" | "oof" | "hey" | "uh" | "um");
                if prev_is_intj {
                    if cand_is_intj {
                        score -= 1.2;
                    } else if cand_is_noun && !cand_tok.kind.is_plural_noun() && !cand_is_adv && !cand_is_adj && !cand_is_pron {
                        score += 0.9;
                    }
                }
            } else if next_is_noun {
                // Start of clause before a noun ("wide road" vs "ride road")
                if cand_is_adj && !cand_is_verb {
                    score -= 1.2;
                } else if cand_is_verb && !cand_is_adj {
                    score += 0.6;
                }
            }
        }

        scores.push(score);
    }

    scores
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_HarperGrammarBridge_nativeScoreCandidates(
    mut env: JNIEnv,
    _class: JClass,
    prefix: JString,
    suffix: JString,
    candidates_json: JString,
) -> jstring {
    answer(&mut env, |env| {
        let pref: String = env.get_string(&prefix)?.into();
        let suff: String = env.get_string(&suffix)?.into();
        let cands_raw: String = env.get_string(&candidates_json)?.into();
        // The parse error can quote a candidate, so it is not passed on.
        let cands: Result<Vec<String>, _> = serde_json::from_str(&cands_raw);
        Ok(match cands {
            Ok(cands) => score_candidates(&pref, &suff, &cands),
            Err(_) => Err("candidates are not a JSON list of strings".to_string()),
        })
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn grammar_tie_breaker_prefers_grammatical_candidates() {
        let s1 = score_candidates("this", "", &["hear".into(), "year".into()]).unwrap();
        assert!(s1[1] < s1[0], "expected 'this year' to beat 'this hear', got {:?}", s1);

        let s2 = score_candidates("I can", "", &["year".into(), "hear".into()]).unwrap();
        assert!(s2[1] < s2[0], "expected 'I can hear' to beat 'I can year', got {:?}", s2);

        let s3 = score_candidates("a", "road", &["ride".into(), "wide".into()]).unwrap();
        assert!(s3[1] < s3[0], "expected 'a wide road' to beat 'a ride road', got {:?}", s3);

        let s4 = score_candidates("take a", "", &["apple".into(), "banana".into()]).unwrap();
        assert!(s4[1] < s4[0], "expected 'take a banana' to beat 'take a apple', got {:?}", s4);

        // Determiner + number vs stacked determiner ("the four" vs "the your")
        let s5 = score_candidates("the", "", &["your".into(), "four".into()]).unwrap();
        assert!(s5[1] < s5[0], "expected 'the four' to beat 'the your', got {:?}", s5);

        // 3rd-person singular subject agreement ("he took" vs "he book")
        let s6 = score_candidates("he", "", &["book".into(), "took".into()]).unwrap();
        assert!(s6[1] < s6[0], "expected 'he took' to beat 'he book', got {:?}", s6);

        // Contraction vs literal (positive and contrasting negative cases)
        let s7a = score_candidates("because", "", &["its".into(), "it's".into()]).unwrap();
        assert!(s7a[1] < s7a[0], "expected 'because it's' > 'because its', got {:?}", s7a);
        let s7b = score_candidates("in", "", &["its".into(), "it's".into()]).unwrap();
        assert!(s7b[0] < s7b[1], "expected 'in its' > 'in it's', got {:?}", s7b);
        let s7c = score_candidates("", "less dense", &["its".into(), "it's".into()]).unwrap();
        assert!(s7c[1] < s7c[0], "expected 'it's less dense' > 'its less dense', got {:?}", s7c);

        let s8a = score_candidates("they", "", &["were".into(), "we're".into()]).unwrap();
        assert!(s8a[0] < s8a[1], "expected 'they were' > 'they we're', got {:?}", s8a);
        let s8b = score_candidates("now", "", &["were".into(), "we're".into()]).unwrap();
        assert!(s8b[1] < s8b[0], "expected 'now we're' > 'now were', got {:?}", s8b);

        let s9a = score_candidates("my", "", &["id".into(), "I'd".into()]).unwrap();
        assert!(s9a[0] < s9a[1], "expected 'my id' > 'my I'd', got {:?}", s9a);
        let s9b = score_candidates("but", "", &["id".into(), "I'd".into()]).unwrap();
        assert!(s9b[1] < s9b[0], "expected 'but I'd' > 'but id', got {:?}", s9b);

        let s10a = score_candidates("feel", "", &["ill".into(), "I'll".into()]).unwrap();
        assert!(s10a[0] < s10a[1], "expected 'feel ill' > 'feel I'll', got {:?}", s10a);
        let s10b = score_candidates("so", "", &["ill".into(), "I'll".into()]).unwrap();
        assert!(s10b[1] < s10b[0], "expected 'so I'll' > 'so ill', got {:?}", s10b);

        let s11a = score_candidates("he", "", &["lets".into(), "let's".into()]).unwrap();
        assert!(s11a[0] < s11a[1], "expected 'he lets' > 'he let's', got {:?}", s11a);
        let s11b = score_candidates("so", "", &["lets".into(), "let's".into()]).unwrap();
        assert!(s11b[1] < s11b[0], "expected 'so let's' > 'so lets', got {:?}", s11b);

        // Interjection ("Oh wow" vs "Oh row")
        let s12 = score_candidates("Oh", "", &["row".into(), "wow".into()]).unwrap();
        assert!(s12[1] < s12[0], "expected 'Oh wow' > 'Oh row', got {:?}", s12);

        // Standalone I vs you
        let s13a = score_candidates("thank", "", &["I".into(), "you".into()]).unwrap();
        assert!(s13a[1] < s13a[0], "expected 'thank you' > 'thank I', got {:?}", s13a);
        let s13b = score_candidates("was", "", &["I".into(), "you".into()]).unwrap();
        assert!(s13b[0] < s13b[1], "expected 'was I' > 'was you', got {:?}", s13b);
    }

    #[test]
    fn scoring_never_waits_for_a_document_lint() {
        // Hold the standard linter as a whole-document lint on another thread would.
        let held = checker_for_profile("standard").lock().unwrap();
        let (tx, rx) = std::sync::mpsc::channel();
        std::thread::spawn(move || {
            tx.send(score_candidates("this", "", &["hear".into(), "year".into()])).unwrap();
        });
        let scored = rx
            .recv_timeout(std::time::Duration::from_secs(60))
            .expect("scoring waited for the standard linter's lock");
        assert_eq!(scored.unwrap().len(), 2);
        drop(held);
    }

    fn rules_hit(linter: &mut LintGroup, text: &str) -> Vec<String> {
        document_issues(linter, text).into_iter().map(|issue| issue.rule).collect()
    }

    #[test]
    fn a_text_the_check_panics_on_fails_alone() {
        let checker = Mutex::new(Checker::new("standard"));
        let apple = |linter: &mut LintGroup| rules_hit(linter, "This is a apple.");
        assert_eq!(check(&checker, "This is a apple.", apple).unwrap(), ["AnA"]);

        let typed = "typed words";
        let failed = check(&checker, typed, |linter| -> Vec<String> {
            linter.config.set_rule_enabled("AnA", false);
            panic!("stopped halfway in `{typed}`");
        });
        // The place, and nothing of the text.
        let place = failed.unwrap_err();
        assert!(place.starts_with("src/lib.rs:"), "{place}");
        assert!(!place.contains("typed"), "{place}");

        // Checked with a new linter, not with the half-changed one.
        assert_eq!(check(&checker, "This is a apple.", apple).unwrap(), ["AnA"]);
    }

    #[test]
    fn a_text_that_failed_is_not_tried_again() {
        let checker = Mutex::new(Checker::new("standard"));
        let runs = Cell::new(0);
        let fail = |_: &mut LintGroup| -> usize {
            runs.set(runs.get() + 1);
            panic!("again")
        };
        let place = check(&checker, "first", fail).unwrap_err();
        assert_eq!(check(&checker, "next", |_| 2), Ok(2));
        assert_eq!(check(&checker, "first", fail), Err(place));
        assert_eq!(runs.get(), 1);
        assert!(checker.lock().unwrap().linter.is_some(), "the linter of the next text is gone");
    }

    #[test]
    fn a_place_in_a_crate_leaves_out_the_build_computers_folders() {
        let doc = Document::new("text", &PlainEnglish, shared_dict().as_ref());
        let beyond_the_end = harper_core::Span::new(9, 12);
        let place = catch_panic(|| doc.get_span_content(&beyond_the_end).len()).unwrap_err();
        assert!(place.starts_with("harper-core-"), "{place}");
    }
}
