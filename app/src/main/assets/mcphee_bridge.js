// Thin JS bridge running inside QuickJS over canonical mcphee.js.
// Keeps all rule, dictionary, and fix logic inside McPhee itself.
(function (global) {
  "use strict";

  function requireMcPhee() {
    if (!global.__mcphee) {
      throw new Error("McPhee is not initialized");
    }
    return global.__mcphee;
  }

  function normKey(s) {
    return String(s || "").normalize("NFC").replace(/\u2019/g, "'").toLowerCase();
  }

  function sectionKeyFor(issue) {
    if (!issue) return "other";
    if (issue.kind === "word") return issue.classification || "misspelled";
    return issue.classification || issue.kind || "other";
  }

  function buildWordSuggestions(sw, issue, opts) {
    var list = [];
    var seen = new Set();

    function push(start, end, to, automatic, viterbi) {
      if (typeof to !== "string" || !to.length) return;
      var k = start + ":" + end + ":" + normKey(to);
      if (seen.has(k) || list.length >= 5) return;
      seen.add(k);
      list.push({
        start: start,
        end: end,
        to: to,
        automatic: !!automatic,
        viterbi: !!viterbi,
      });
    }

    if (issue.regionFix) {
      push(
        issue.regionFix.start,
        issue.regionFix.end,
        issue.regionFix.to,
        !!issue.regionFix.automatic,
        !!issue.regionFix.viterbi
      );
    }
    if (issue.contextFix) {
      push(
        issue.contextFix.start,
        issue.contextFix.end,
        issue.contextFix.to,
        !!issue.contextFix.automatic,
        true
      );
    }
    if (Array.isArray(issue.contextSuggestions)) {
      for (var i = 0; i < issue.contextSuggestions.length; i++) {
        push(issue.start, issue.end, issue.contextSuggestions[i], false, true);
      }
    }

    var preferred = null;
    if (issue.classification === "misspelled") {
      preferred = sw.pickCorrection(issue.value, opts);
      if (preferred) {
        push(issue.start, issue.end, preferred, true, false);
      }
    }

    var rawSugg = sw.suggest(issue.value, 5, opts) || [];
    for (var j = 0; j < rawSugg.length; j++) {
      push(issue.start, issue.end, rawSugg[j], false, false);
    }

    if (!list.length && issue.value && issue.value.length > 1 && issue.value === issue.value.toUpperCase()) {
      var title = issue.value.charAt(0) + issue.value.slice(1).toLowerCase();
      push(issue.start, issue.end, title, false, false);
    }

    var bestFix = null;
    if (issue.classification === "misspelled") {
      if (issue.regionFix && issue.regionFix.automatic) {
        bestFix = {
          start: issue.regionFix.start,
          end: issue.regionFix.end,
          to: issue.regionFix.to,
          automatic: true,
          viterbi: !!issue.regionFix.viterbi,
        };
      } else if (issue.contextFix && issue.contextFix.automatic) {
        bestFix = {
          start: issue.contextFix.start,
          end: issue.contextFix.end,
          to: issue.contextFix.to,
          automatic: true,
          viterbi: true,
        };
      } else if (preferred) {
        bestFix = {
          start: issue.start,
          end: issue.end,
          to: preferred,
          automatic: true,
          viterbi: false,
        };
      }
    }

    return { bestFix: bestFix, suggestions: list };
  }

  global.initMcPhee = async function (configJson) {
    var cfg = configJson ? JSON.parse(configJson) : {};
    var createOpts = {
      affUrl: cfg.affUrl || "vendor/typo/en_US.aff",
      dicUrl: cfg.dicUrl || "vendor/typo/en_US.dic",
      affUrl2026: cfg.affUrl2026 || "vendor/typo/en_US_2026.aff",
      dicUrl2026: cfg.dicUrl2026 || "vendor/typo/en_US_2026.dic",
      freqUrl: cfg.freqUrl || "vendor/wordfreq/en-30k.txt",
      bigramUrl: cfg.bigramUrl || "vendor/wordfreq/en-bigrams.txt",
      originsUrl: cfg.originsUrl || "vendor/etymology/en-origins.txt",
      customDictStorageKey: cfg.customDictStorageKey || "mcphee_keyboard_mcphee",
      profile: cfg.profile || "standard",
    };
    var sw = await global.McPhee.create(createOpts);
    global.__mcphee = sw;
    return JSON.stringify({
      version: global.McPhee.version,
      checkers: sw.availableCheckers().map(function (c) { return c.id; }),
      customWords: sw.listCustomWords().length,
      ignoredWords: sw.listIgnoredWords().length,
      notRareWords: sw.listNotRareWords().length,
    });
  };

  function emptyCapsReport() {
    return {
      starts: { upper: 0, lower: 0, neutral: 0 },
      gaps: { one: 0, two: 0, more: 0 },
      startCase: null,
      gapWidth: null,
      consistent: true,
      styles: [],
    };
  }

  function analyzeCore(text, opts) {
    var sw = requireMcPhee();
    var rawIssues = sw.analyze(text, opts);
    var rankMap = sw.sectionRank(opts);

    var counts = {
      misspelled: 0,
      unknown: 0,
      culture: 0,
      doublespace: 0,
      echo: 0,
      obscure: 0,
      caps: 0,
      punctuation: 0,
      capitalization: 0,
      other: 0,
    };

    var out = [];
    var repeatGroups = new Map();
    var seenRegionFixes = new Set();

    for (var i = 0; i < rawIssues.length; i++) {
      var issue = rawIssues[i];
      var secKey = sectionKeyFor(issue);
      var secRank = typeof rankMap[secKey] === "number" ? rankMap[secKey] : 999;

      if (issue.kind === "echo" || issue.kind === "obscure") {
        var rKey = issue.kind + ":" + (issue.norm || normKey(issue.value));
        var group = repeatGroups.get(rKey);
        if (!group) {
          counts[issue.kind] = (counts[issue.kind] || 0) + 1;
          group = {
            id: rKey,
            kind: issue.kind,
            classification: issue.classification || issue.kind,
            value: issue.value,
            norm: issue.norm || normKey(issue.value),
            start: issue.start,
            end: issue.end,
            bestFix: null,
            suggestions: [],
            occurrences: [],
            distance: typeof issue.distance === "number" ? issue.distance : null,
            phraseWords: typeof issue.phraseWords === "number" ? issue.phraseWords : null,
            capsKind: null,
            count: 0,
            sectionOrder: secRank,
          };
          repeatGroups.set(rKey, group);
          out.push(group);
        }
        group.occurrences.push({
          start: issue.start,
          end: issue.end,
          value: issue.value,
        });
        group.count = group.occurrences.length;
        continue;
      }

      if (issue.kind === "word") {
        var cls = issue.classification || "misspelled";
        counts[cls] = (counts[cls] || 0) + 1;
        var resolved = opts.includeFixes === false
          ? { bestFix: null, suggestions: [] }
          : buildWordSuggestions(sw, issue, opts);

        var spanStart = issue.start;
        var spanEnd = issue.end;
        var displayVal = issue.value;
        if (issue.regionFix && issue.regionFix.end > issue.regionFix.start) {
          var rfKey = issue.regionFix.start + ":" + issue.regionFix.end + ":" + issue.regionFix.to;
          if (seenRegionFixes.has(rfKey)) {
            continue;
          }
          seenRegionFixes.add(rfKey);
          spanStart = issue.regionFix.start;
          spanEnd = issue.regionFix.end;
          displayVal = text.slice(spanStart, spanEnd);
        }

        out.push({
          id: cls + ":" + spanStart + ":" + spanEnd + ":" + displayVal,
          kind: "word",
          classification: cls,
          value: displayVal,
          norm: normKey(displayVal),
          start: spanStart,
          end: spanEnd,
          bestFix: resolved.bestFix,
          suggestions: resolved.suggestions,
          occurrences: [{ start: spanStart, end: spanEnd, value: displayVal }],
          distance: null,
          phraseWords: null,
          capsKind: null,
          count: 1,
          sectionOrder: secRank,
        });
        continue;
      }

      if (issue.kind === "culture") {
        counts.culture++;
        var cFix = { start: issue.start, end: issue.end, to: issue.expected, automatic: true, viterbi: false };
        out.push({
          id: "culture:" + issue.start + ":" + issue.end + ":" + issue.value,
          kind: "culture",
          classification: "culture",
          value: issue.value,
          norm: normKey(issue.value),
          start: issue.start,
          end: issue.end,
          bestFix: cFix,
          suggestions: [cFix],
          occurrences: [{ start: issue.start, end: issue.end, value: issue.value }],
          distance: null,
          phraseWords: null,
          capsKind: null,
          count: 1,
          sectionOrder: secRank,
        });
        continue;
      }

      if (issue.kind === "capitalization") {
        counts.capitalization++;
        var capTo = issue.value.charAt(0).toUpperCase() + issue.value.slice(1);
        var capFix = { start: issue.start, end: issue.end, to: capTo, automatic: true, viterbi: false };
        out.push({
          id: "capitalization:" + issue.start + ":" + issue.end,
          kind: "capitalization",
          classification: "capitalization",
          value: issue.value,
          norm: normKey(issue.value),
          start: issue.start,
          end: issue.end,
          bestFix: capFix,
          suggestions: [capFix],
          occurrences: [{ start: issue.start, end: issue.end, value: issue.value }],
          distance: null,
          phraseWords: null,
          capsKind: null,
          count: 1,
          sectionOrder: secRank,
        });
        continue;
      }

      if (issue.kind === "doublespace") {
        counts.doublespace++;
        var dsTo = typeof issue.collapseTo === "string" ? issue.collapseTo : " ";
        var dsFix = { start: issue.start, end: issue.end, to: dsTo, automatic: true, viterbi: false };
        out.push({
          id: "doublespace:" + issue.start + ":" + issue.end,
          kind: "doublespace",
          classification: "doublespace",
          value: issue.value,
          norm: null,
          start: issue.start,
          end: issue.end,
          bestFix: dsFix,
          suggestions: [dsFix],
          occurrences: [{ start: issue.start, end: issue.end, value: issue.value }],
          distance: null,
          phraseWords: null,
          capsKind: null,
          count: 1,
          sectionOrder: secRank,
        });
        continue;
      }

      if (issue.kind === "caps") {
        counts.caps++;
        var capsFix = typeof issue.expected === "string"
          ? { start: issue.start, end: issue.end, to: issue.expected, automatic: true, viterbi: false }
          : null;
        out.push({
          id: "caps:" + issue.start + ":" + issue.end,
          kind: "caps",
          classification: "caps",
          value: issue.value,
          norm: null,
          start: issue.start,
          end: issue.end,
          bestFix: capsFix,
          suggestions: capsFix ? [capsFix] : [],
          occurrences: [{ start: issue.start, end: issue.end, value: issue.value }],
          distance: null,
          phraseWords: null,
          capsKind: issue.capsKind || null,
          count: 1,
          sectionOrder: secRank,
        });
        continue;
      }

      if (issue.kind === "punctuation") {
        counts.punctuation++;
        out.push({
          id: "punctuation:" + issue.start + ":" + issue.end,
          kind: "punctuation",
          classification: "punctuation",
          value: issue.value,
          norm: null,
          start: issue.start,
          end: issue.end,
          bestFix: null,
          suggestions: [],
          occurrences: [{ start: issue.start, end: issue.end, value: issue.value }],
          distance: null,
          phraseWords: null,
          capsKind: null,
          count: 1,
          sectionOrder: secRank,
        });
        continue;
      }

      counts.other++;
      out.push({
        id: (issue.kind || "other") + ":" + issue.start + ":" + issue.end,
        kind: issue.kind || "other",
        classification: issue.classification || issue.kind || "other",
        value: issue.value || "",
        norm: null,
        start: issue.start,
        end: issue.end,
        bestFix: null,
        suggestions: [],
        occurrences: [{ start: issue.start, end: issue.end, value: issue.value || "" }],
        distance: null,
        phraseWords: null,
        capsKind: null,
        count: 1,
        sectionOrder: secRank,
      });
    }

    out.sort(function (a, b) {
      if (a.sectionOrder !== b.sectionOrder) return a.sectionOrder - b.sectionOrder;
      return a.start - b.start;
    });

    var caps = opts.includeCaps === false ? emptyCapsReport() : sw.capsReport(text, opts);
    return {
      issues: out,
      caps: caps,
      counts: counts,
    };
  }

  function backwardFixFromIssues(text, issues, backwardCaret) {
    if (!text || !issues || !issues.length) {
      return { found: false };
    }
    var best = null;
    for (var i = 0; i < issues.length; i++) {
      var issue = issues[i];
      if (issue.kind !== "word" || issue.classification !== "misspelled") continue;
      if (issue.start > backwardCaret) continue;
      if (!best || issue.start > best.start) best = issue;
    }
    if (!best) {
      return { found: false };
    }
    var primary = best.bestFix || (best.suggestions && best.suggestions.length ? best.suggestions[0] : null);
    if (!primary) {
      return { found: false };
    }
    var primaryKey = primary.start + ":" + primary.end + ":" + normKey(primary.to);
    var alternatives = [];
    var suggs = best.suggestions || [];
    for (var j = 0; j < suggs.length && alternatives.length < 4; j++) {
      var cand = suggs[j];
      var k = cand.start + ":" + cand.end + ":" + normKey(cand.to);
      if (k === primaryKey) continue;
      alternatives.push(cand);
    }
    return {
      found: true,
      start: primary.start,
      end: primary.end,
      from: text.slice(primary.start, primary.end),
      to: primary.to,
      automatic: !!primary.automatic,
      viterbi: !!primary.viterbi,
      alternatives: alternatives,
    };
  }

  global.analyzeText = function (text, optsJson) {
    var opts = optsJson ? JSON.parse(optsJson) : {};
    return JSON.stringify(analyzeCore(text, opts));
  };

  // Single-pass IME check: avoids running sw.analyze() + buildWordSuggestions() twice per pause.
  global.analyzeForIme = function (text, optsJson) {
    var opts = optsJson ? JSON.parse(optsJson) : {};
    var backwardCaret = typeof opts.backwardCaret === "number" ? opts.backwardCaret : text.length;
    var analysis = analyzeCore(text, opts);
    var backwardFix = backwardFixFromIssues(text, analysis.issues, backwardCaret);
    return JSON.stringify({
      analysis: analysis,
      backwardFix: backwardFix,
    });
  };

  global.nearestBackwardFix = function (text, caret, optsJson) {
    var sw = requireMcPhee();
    var opts = optsJson ? JSON.parse(optsJson) : {};
    delete opts.caret;
    var issue = sw.nearestMisspellingBehind(text, caret, opts);
    if (!issue) {
      return JSON.stringify({ found: false });
    }
    var resolved = buildWordSuggestions(sw, issue, opts);
    var primary = resolved.bestFix || (resolved.suggestions.length ? resolved.suggestions[0] : null);
    if (!primary) {
      return JSON.stringify({ found: false });
    }
    var primaryKey = primary.start + ":" + primary.end + ":" + normKey(primary.to);
    var alternatives = [];
    for (var i = 0; i < resolved.suggestions.length && alternatives.length < 4; i++) {
      var cand = resolved.suggestions[i];
      var k = cand.start + ":" + cand.end + ":" + normKey(cand.to);
      if (k === primaryKey) continue;
      alternatives.push(cand);
    }
    return JSON.stringify({
      found: true,
      start: primary.start,
      end: primary.end,
      from: text.slice(primary.start, primary.end),
      to: primary.to,
      automatic: !!primary.automatic,
      viterbi: !!primary.viterbi,
      alternatives: alternatives,
    });
  };

  global.planLocalFix = function (text, optsJson) {
    var sw = requireMcPhee();
    var opts = optsJson ? JSON.parse(optsJson) : {};
    delete opts.caret;
    var fix = sw.localFix(text, opts);
    return JSON.stringify({
      text: fix.text,
      edits: fix.edits.map(function (e) {
        return { start: e.start, end: e.end, to: e.to, automatic: true, viterbi: !!e.viterbi };
      }),
      wordChangeCount: fix.wordChanges.length,
      spaceRuns: fix.spaceRuns,
    });
  };

  global.addCustomWord = function (word) {
    var sw = requireMcPhee();
    sw.addCustomWord(word);
    return JSON.stringify(sw.listCustomWords());
  };

  global.removeCustomWord = function (word) {
    var sw = requireMcPhee();
    sw.removeCustomWord(word);
    return JSON.stringify(sw.listCustomWords());
  };

  global.listCustomWords = function () {
    return JSON.stringify(requireMcPhee().listCustomWords());
  };

  global.ignoreWord = function (word) {
    var sw = requireMcPhee();
    sw.ignoreWord(word);
    return JSON.stringify(sw.listIgnoredWords());
  };

  global.unignoreWord = function (word) {
    var sw = requireMcPhee();
    sw.unignoreWord(word);
    return JSON.stringify(sw.listIgnoredWords());
  };

  global.unignoreAll = function () {
    var sw = requireMcPhee();
    sw.unignoreAll();
    return JSON.stringify(sw.listIgnoredWords());
  };

  global.listIgnoredWords = function () {
    return JSON.stringify(requireMcPhee().listIgnoredWords());
  };

  global.ignoreRepeat = function (norm) {
    var sw = requireMcPhee();
    sw.ignoreRepeat(norm);
    return JSON.stringify(Array.from(sw.ignoredRepeats));
  };

  global.clearSessionRepeats = function () {
    var sw = requireMcPhee();
    sw.ignoredRepeats.clear();
    return "true";
  };

  global.markNotRare = function (word) {
    var sw = requireMcPhee();
    sw.markNotRare(word);
    return JSON.stringify(sw.listNotRareWords());
  };

  global.unmarkNotRare = function (word) {
    var sw = requireMcPhee();
    sw.unmarkNotRare(word);
    return JSON.stringify(sw.listNotRareWords());
  };

  global.listNotRareWords = function () {
    return JSON.stringify(requireMcPhee().listNotRareWords());
  };

  global.convertCaps = function (text, styleId, optsJson) {
    var sw = requireMcPhee();
    var opts = optsJson ? JSON.parse(optsJson) : {};
    var res = sw.convertCaps(text, styleId, opts);
    return JSON.stringify({
      text: res.text,
      changeCount: res.changes.length,
    });
  };

  global.originReport = function (text, optsJson) {
    var sw = requireMcPhee();
    var opts = optsJson ? JSON.parse(optsJson) : {};
    var report = sw.originReport(text, opts);
    if (report && Array.isArray(report.suggestions)) {
      report.suggestions = report.suggestions.map(function (s) {
        var styled = sw.angloSuggestions(s.word);
        return Object.assign({}, s, {
          alternatives: styled && styled.length ? styled : s.alternatives,
        });
      });
    }
    return JSON.stringify(report);
  };

  global.ignoreOriginSuggestion = function (word) {
    requireMcPhee().ignoreOriginSuggestion(word);
    return "true";
  };

  global.dictSummary = function () {
    var sw = requireMcPhee();
    return JSON.stringify({
      customWords: sw.listCustomWords(),
      ignoredWords: sw.listIgnoredWords(),
      notRareWords: sw.listNotRareWords(),
    });
  };
})(globalThis);
