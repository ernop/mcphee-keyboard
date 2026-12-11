# Field-Test Issue Pages (2026-12-11)

Per-issue breakdown from real Android typing captures (v1.0, commit `a3a4477`).
Each page isolates one observed failure mode, cites the verified code root cause,
and includes a `## Product needs` section for `@ernop` to record requirements and
design choices before implementation.

## Issues

1. [01 — Combined typo + bottom-row spacebar miss (`oiecebof` → `piece of`) gets zero suggestions](01-compound-typo-plus-spacebar-miss.md)
2. [02 — Context cache pollutes live suggestions with deleted/partial prefixes (`bu`, `bug`)](02-context-cache-pollutes-suggestions.md)
3. [03 — Suggestion strip contention between active word and earlier-message issues](03-strip-contention-active-vs-prior.md)
4. [04 — Multi-word spacebar-miss chains (`Ibjustvjee`) and `v/b/n` vs Spacebar collisions](04-multi-word-spacebar-miss-chain.md)
5. [05 — False green `✓` and clipboard URL takeover while typing an unrecognized word](05-false-green-check-and-clipboard-takeover.md)
6. [06 — Crowded `Nav`/`,` bottom row and horizontal jumping in the top utility bar](06-bottom-row-nav-crowding-and-top-bar-jump.md)
7. [07 — Duplicate `All`/`Copy`/`Cut` on `Nav` + top bar with conflicting scope (and no jump-to-unfixable-error)](07-nav-duplicate-conflicting-clipboard-keys.md)
8. [08 — Blind/dead `"McPhee ready"` state in Search fields (`baseball`), missing next-word prediction, and 92dp chrome](08-search-field-blind-state-and-empty-chrome.md)
