*Written by an AI coding agent for @ernop.*

# Keyboard vocabulary

The frequency file supplies ranks and stable bigram IDs. A frequent web token can
still be markup. A word missing from the file can still be useful to type.

Tap and swipe share the index builder in `LexiconConstants.kt`. It combines the
active Hunspell dictionary, common names, the shared McPhee rules and
[`keyboard-vocabulary.json`](../app/src/main/assets/mcphee/keyboard-vocabulary.json).
The last file holds public keyboard additions, reviewed exclusions and ranking
decisions. It lives outside the synced vendor and spec directories. Multiword
place names are indexed one word at a time. Ordinary lowercase spellings take
precedence when a name shares the same letters.

An exact spelling, a completion and a spelling correction serve different purposes.
Unranked four-letter words and capitalized forms can appear for literal input
and exact combined keys without becoming general typo or split targets. Short
forms close to function words and contractions keep their spelling as a manual
choice while the keyboard checks for a typo. Editorial abbreviations and short
Roman numerals stay out of the four-letter expansion. Swipe builds templates
for the short and cased additions. The full expansion of longer lowercase
Hunspell words remains specific to tap.

## Personal vocabulary

An explicit `+ word` save goes into the persistent personal dictionary. The
on-device model separately rebuilds temporary candidates from local telemetry.
It looks for an unknown spelling in at least three sessions with different
neighboring words or a linked undo of an automatic correction. A retained
manual correction to a verified spelling counts against promotion. Rebuilding
the model never treats its own candidates as explicit saves.

`python3 scripts/backfill-personal-dict.py` previews a private import. The
optional `--gmail-sent-max` includes sent mail. The script counts the latest
revision per message, keeps separate sends distinct and ignores duplicate
closing snapshots. It considers three documents or two sent emails sufficient
for review. Phone-only evidence also needs different surrounding words.
Multiple sources or repeated casing can support a spelling one edit away from
an existing word.

The default private directory is `~/.local/state/mcphee-personal-backfill/`.
An optional `overrides.json` there takes priority over corpus decisions. A
spelling may appear in only one array, ignoring case. For example,

```json
{
  "custom_words": ["GlimmerBox"],
  "contact_names": ["O'Example"],
  "exclude": ["glimmrebx"]
}
```

`latest-plan.json` contains every selected word, contact, covered spelling and
rejection with evidence counts. The plan and overrides belong outside version
control. Only `--apply` imports words on a connected device. Exclusions prevent
import and leave existing device entries in place.
