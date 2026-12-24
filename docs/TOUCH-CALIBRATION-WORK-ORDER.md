# Work Order: Empirical Touch-Calibration Redesign

Status: Telemetry foundation shipped (schema v2; layout revisions separated in schema v7, slid presses in schema v9); empirical model redesign queued once sufficient geometry-tagged verified taps accumulate.

## Why the Existing Heuristic Calibration Must Be Replaced

The first-generation touch-calibration pipeline (`TouchCalibration.kt` + `TelemetryStore.kt`) combined two problems:

1. **Mixed-layout contamination (fixed in schema v2):** Earlier `key_events` rows did not record `qwerty_design`, `height_preset`, or `touch_adapt_mode`. Pooling raw canonical offsets across all four physical layouts (`A1_INVERTED_T`, `A2_WIDE_BOTTOM`, `A3_BIG_SPACE`, `B2_GBOARD_GAP`) and across height presets blended incompatible key geometries into one average.
   **Mixed-revision contamination (fixed in schema v7):** a design keeps its id when its keys are resized, so `qwerty_design` alone pooled taps from different painted layouts. The painted key centers recorded through 2026-12-21 show it: Classic's, A1's and A2's lower rows changed on 2026-12-19 (0a0c0ed) after every recorded tap on them, and `c16_c9_10k`'s keys sit up to 0.059 of the keyboard width apart between builds. Each tap now records `geometry_id` (`KeyboardLayout.geometryId`: design id plus a digest of every key's width and position, the row heights and the canonical centers), and calibration and Space reach read only taps whose `geometry_id` is the one painted now. Rows from before v7 stay in the database but no longer feed calibration, since which revision they were pressed on was not recorded; each layout starts uncalibrated until it has `MIN_TOTAL_SAMPLES` new taps.
   **Slid presses (fixed in schema v9):** with slide typing off, a finger that goes down on one key and slides onto a neighbour types the neighbour. The row stored the first touch-down with the final key's label and box, so the neighbour looked as if it were pressed where the first key is. Of the 24,088 recorded taps with key boxes through build 189, 66 went down inside another key's box. Each press now records `key_changed`: 1 when the finger went down on another key and slid onto the recorded one, 0 when it did not. `down_x/y` stays where the finger first touched and `up_x/y` where it lifted. A changed press has no canonical position, so the decoder does not read it as aim at the typed key either, and calibration and Space reach leave it out. For rows from before v9 they count only a touch-down inside the typed key's painted box, and `eval-telemetry.py` leaves out those that went down inside another key's box.
2. **Unjustified hardcoded numerical heuristics (still present in `TouchCalibration.kt`):**
   - `SPACEBAR_OUTLIER_Y = 3.125f`
   - `MAX_CLEAN_ABS_DX = 0.85f`, `MAX_CLEAN_ABS_DY = 0.70f`
   - `MIN_TOTAL_SAMPLES = 400`, `MIN_KEY_SAMPLES = 15`, `SHRINKAGE_PRIOR_K = 24f`
   - `MAX_BIAS_X = 0.28f`, `MAX_BIAS_Y = 0.25f`, `MAX_VISIBLE_SHIFT_SCALE = 0.45f`
   - Isotropic or fixed-weight Power-Diagram variance scaling rather than empirically fitted per-key 2D Gaussian log-likelihoods.

Hardcoded magic numbers with no empirical error-curve derivation violate the project's engineering principles.

## What Telemetry Schema v2 Now Captures (Completed)

Every Android tap in `mcphee_telemetry.db` (`DB_VERSION = 2`) now records:

- Exact physical geometry identity: `qwerty_design`, `height_preset`, `touch_adapt_mode`.
- Full press and release kinematics: `down_ts_ms`, `up_ts_ms`, `duration_ms`, `down_x`, `down_y`, `up_x`, `up_y`, plus canonical coordinates `canonical_x`, `canonical_y`.
- Ground-truth survival outcome: `word_seq` and `survived` (`1` when the word committed cleanly without backspace or auto-correct; `0` when edited, backspaced, or corrected).
- Causal operation links (`operation_id`, `target_operation_id`) in `correction_events` and full UI action logs in `ui_events`.

`TelemetryStore.computeTouchCalibration(qwertyDesign, heightPreset)` now scopes strictly to the current `(geometry_id, height_preset)` and excludes taps with `survived = 0`.

## Redesign Work Order

Once at least 3,000 verified (`survived = 1`) taps have been pulled for each actively used `(qwerty_design, height_preset)` pair via `./scripts/pull-telemetry.sh`:

1. **Fit per-key 2D full covariance Gaussians** (mean $(\mu_x, \mu_y)$ and $2 \times 2$ covariance $\Sigma_k$ including x-y tilt from thumb arc) per `(qwerty_design, height_preset)`, using verified taps only.
2. **Replace hardcoded outlier cutoffs with robust estimation:** Use Huber or median-absolute-deviation (MAD) trimming derived from each key's empirical scatter rather than fixed `0.85u` / `0.70u` boxes.
3. **Evaluate against held-out replay sessions** using `scripts/eval-telemetry.py` and an offline replay harness:
   - Measure top-1 letter hit accuracy, backspace rate, Spacebar-vs-`v/b/n` confusion rate, and auto-correct burden across all candidate priors and damping levels.
   - Verify whether `VISIBLE` border morphing induces eye-chase drift over sequential 1,000-tap windows compared to `INVISIBLE` Bayesian hit-testing.
4. **Replace `TouchCalibration.kt` heuristics** with the empirically validated Mahalanobis / Bayesian 2D key classifier and check in the evaluation notebook/report alongside unit tests covering every layout geometry.
