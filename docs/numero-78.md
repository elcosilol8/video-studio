# 78 — Accessibility: semantic ledger, SDH captions, audio description, calm variant

Package: `core/engine/.../a11y/`. Pure Kotlin stdlib, no I/O. Everything in
this number derives from one source of truth so accessible tracks cannot
drift from the picture.

## Semantic ledger (`SemanticLedger.kt`)

`SemanticEvent(id, kind, range, text, speaker, priority, language, scene, tags)`
over a fixed timeline. Kinds cover dialogue, narration, sound effects,
music, visual action, on-screen text, speaker/scene changes, silence and
ambience. `needsCaption` / `needsAudioDescription` classify each event for
deaf and blind viewers respectively; decorative priority opts out.

The ledger is immutable and deterministically ordered (start, end, id).
Operations: `ofKind`, `at`, `inRange`, `speakers`, `plus`/`minus`/`filter`,
`coalesce(maxGapMs)` (word-level dialogue → utterances), `gaps(blockingKinds)`
(dialogue-free intervals for AD), `validate()` (empty caption text, dialogue
without speaker, overlapping speakers, beyond-timeline), `coverage()`
(captioned/described/dialogue/silence ms, uncovered critical ids) and an
FNV-1a `fingerprint()` for cache keys.

## SDH captions with optimal cuts (`CaptionSegmenter.kt`, `SdhCaptions.kt`)

Segmentation is dynamic programming over timed words, not greedy: cue cost
penalises CPS violations, ragged lines, under/over-full cues, duration
outside [min, max], speaker changes inside a cue, and mid-sentence breaks;
it rewards sentence/clause boundaries and pauses. Complexity is
O(n · maxWordsPerCue) because cue length is char-bounded. If no feasible
segmentation exists, constraints relax in a documented way (violations
become cost) and `relaxed = true` is reported — words are never dropped.

Line breaking is its own DP minimising raggedness under
`maxCharsPerLine × maxLines` (default 42×2, CPS 20, 1–7 s, 80 ms gap).
`SdhCaptions.fromLedger` renders dialogue with speaker labels (only on
change by default), bracketed sound effects, ♪ music cues, and derives
pseudo-word timings proportional to character length when only event
timing exists. Reading analysis reports per-cue CPS/WPM, mean/p95 CPS,
verdicts (comfortable/acceptable/too-fast/flash) and a child profile
(13 CPS cap). `repairTiming` extends cues into gaps first, optionally
shifts later cues, and reports unrepairable cue indices honestly.

## Audio description (`AudioDescription.kt`)

AD is scheduling: description events compete for dialogue-free gaps
(guard-banded). Placement is priority-first, preferring gaps overlapping
or just before the visual, tightest-fit to waste least gap; descriptions
more than 4 s late are refused. Long text splits at sentence boundaries;
`shortenToFit` drops trailing clauses. Delivery modes: standard gaps,
extended (pause picture, reported), integrated. Unplaced critical/high
content makes `plan.complete = false` — it is surfaced, never silent.
Narration time is estimated from words-per-minute plus punctuation pauses.

## Flash QA and contrast (`FlashQa.kt`)

WCAG 2.3.1 pre-check on sampled frames: relative luminance (linearised
sRGB), general flash = opposing luminance changes ≥ 0.10 with darker
image < 0.80, saturated-red flash via R/(R+G+B) ≥ 0.8, area threshold
0.25, more than 3 flashes in any 1 s window fails. Also contrast ratio
(WCAG 1.4.3/1.4.6), `repairContrast` (binary search toward black/white
for the closest compliant colour) and a slowdown factor for remediation.
This is a pre-check, not a certified analyser.

## Calm variant (`CalmVariant.kt`)

Reduced-motion transform as a pure function of measured motion segments:
velocity/acceleration/rotation/zoom clamped, flashes removed, camera
shake zeroed, cuts become crossfades, parallax flattened. Essential
motion gets 1.5× limits and is flagged rather than deleted. Reports
every adjustment, time-stretch factors when travel slows, a vestibular
risk triage score, a gentler easing curve, and calm-profile caption
re-timing. `manifestLines` produces the human-readable variant manifest.

## Export (`SubtitleExport.kt`)

Deterministic WebVTT/SRT writers (stable order, LF, sorted metadata) and
tolerant parsers (BOM, CRLF, NOTE/STYLE blocks, cue settings, comma/dot
ms, inline tags stripped). Shift, scale (frame-rate conversion) and
export validation (monotonic, overlap, empty text) included.

## Verification

`CaptionsTest` + `AccessibilityTest` (JUnit 5): range algebra, ledger
validation/coalesce/gaps/fingerprint, DP feasibility/speaker cuts/
sentence preference/relaxation, SDH labels/brackets/music, CPS repair
(incl. unrepairable reporting), AD placement/unplaced/extended, flash
pass/fail/small-area/red, contrast known values (21:1) and repair, calm
clamps/essential relaxation/easing, VTT/SRT round-trips.
