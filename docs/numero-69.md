# 69 — Advanced text

Package: `com.rotalex.videostudio.core.engine.text`
Pure Kotlin stdlib, deterministic, no host ICU/JDK text services: every
property table is explicit in code so segmentation and levels never change
with the runtime version.

## Modules

| File | Contents |
|---|---|
| `Grapheme.kt` | Extended grapheme cluster segmentation (UAX #29 subset) |
| `Bidi.kt` | Simplified bidirectional algorithm (UAX #9 subset) |
| `Shaping.kt` | Rule-based shaping: Arabic joining, ligatures, kerning |
| `Karaoke.kt` | Per-cluster karaoke timings, sweep easing, timelines |
| `VariableFont.kt` | Variation axes with quantization + metrics blending |
| `LineLayout.kt` | Line breaking (greedy + optimal), Liang hyphenation, justification, kashida, RTL |

## Grapheme clusters

`GraphemeSegmenter.segment(text)` returns clusters with UTF-16 offsets.
Rules covered: GB1–GB9c, GB11, GB12/GB13 — CR/LF, controls, Hangul Jamo
(L/V/T/LV/LVT), Extend/ZWJ, SpacingMark, Prepend, Indic conjuncts
(consonant + linker + consonant), emoji ZWJ sequences with skin tones and
variation selectors, keycaps, regional-indicator flag pairs.

Property tables (Extend, SpacingMark, Prepend, Extended_Pictographic,
Indic_Conjunct_Break) are range lists searched by binary search. Code
points outside every table classify as `OTHER`, which is the correct
fallback for unassigned/private-use code points in captions.

The cluster is the indivisible unit for the whole engine: wrapping,
karaoke highlighting, caret snapping (`snapToBoundary`,
`nextBoundary`, `previousBoundary`) and truncation (`takeClusters`,
`ellipsize`) never split one.

## Bidi (simplified UAX #9)

`Bidi.resolve(text, base)` returns per-code-point embedding levels and
`visualOrder` (logical indices in display order), plus `visualString()`
with bracket mirroring applied at odd levels.

Implemented: P2/P3 paragraph level, W1–W7 weak resolution (NSM, EN→AN
after AL, AL→R, ES/CS joining numbers, ET runs, EN→L after L), N0-lite
bracket pairs (BD16 stack matching, enclosed/preceding strong context),
N1/N2 neutrals, I1/I2 implicit levels, L1 trailing-whitespace reset,
L2 visual reordering.

Deliberate limitations (documented, not accidental):

- Explicit embeddings/overrides (RLE/LRE/RLO/LRO/PDF) and isolates
  (LRI/RLI/FSI/PDI) are classified but treated as neutrals; they do not
  open a new embedding level. Caption text from ASR/translation does not
  rely on them, and a full X1–X10 stack is out of scope for this layer.
- One paragraph at a time; split on hard breaks before resolving.
- Bidi_Class tables cover Latin/Greek/Cyrillic (L), Hebrew (R), Arabic
  (AL/AN), digits and common punctuation; other scripts default to L
  (letters) or ON.

## Shaping by rules

`Shaper.shape(text, metrics, rtl, options)` produces glyphs that keep a
`clusterIndex` back into the grapheme segmentation, so ligature collapse
does not break karaoke or caret mapping.

- Arabic: joining type per letter (dual/right/join-causing/transparent),
  positional form (isolated/initial/medial/final) skipping transparent
  marks, mapped to Presentation Forms-B; lam-alef ligatures (isolated and
  final forms, transparent marks between lam and alef absorbed).
- Latin ligatures: ffi, ffl, fi, fl, ff, ſt, st (longest first).
- Kerning: pair table in `TableMetrics`; any `GlyphMetrics` backend can
  supply its own advances/kerns. Combining marks get zero advance.
- `shapeParagraph` splits mixed-direction text into directional runs via
  `Bidi.logicalRuns` and shapes each run.

This is the rule layer before a font backend, not an OpenType shaper:
GSUB/GPOS features beyond the above (contextual alternates, mark
positioning offsets) belong to the backend that implements
`GlyphMetrics`.

## Karaoke by clusters

`KaraokeTrack` attaches timings to clusters. Build from word timings
(`fromWords`, distribution EQUAL / WEIGHTED by speech weight /
PER_CODE_POINT), from a line span (`fromLineSpan`), or from explicit
per-cluster spans (`fromClusters`). Queries are pure functions of time:
`activeClusterAt` (binary search, highlight holds across gaps),
`progressAt` (completed clusters + eased sweep of the active one),
`clusterProgressAt`, `completedClustersAt`. `shifted`, `scaled` and
`madeContiguous` transform tracks; `validate` reports overlaps and index
drift. `KaraokeTimeline` groups lines and answers active line, gaps and
range queries.

## Variable fonts, quantized axes

`VariationAxis` declares range, default and a quantization step
(wght step 25, wdth 2.5, opsz 1, slnt 1, ital 1, GRAD 10). Requested
coordinates clamp and snap to the grid; the snapped tuple is the cache
key (`VariableFont.fingerprint`, e.g. `Inter|opsz=14|wdth=100|wght=700`).
Animated axes therefore rebuild the glyph atlas only when the quantized
instance changes — `animationKeyframes` returns exactly that deduplicated
set. Normalized coordinates (-1..0..1) follow OpenType convention.
`InterpolatedMetrics` blends two masters along an axis;
`SyntheticVariableMetrics` derives advances from width/weight/optical
size over `TableMetrics` for headless layout.

## Line layout + hyphenation + RTL

`LineLayout.layoutParagraph(text, metrics, options)`:

- Break opportunities: spaces, tabs, explicit hyphens, soft hyphens,
  and Liang-pattern hyphenation points (English pattern subset in a
  trie + exception dictionary, min prefix 2 / min suffix 3).
- Breakers: `GREEDY` first-fit and `OPTIMAL`, a Knuth-Plass-style DP
  minimizing squared slack + hyphen penalty. Overflow is only allowed
  for a single unbreakable item and is reported via `hasOverflow`.
- Alignment: START/END resolve against paragraph direction (RTL start
  is the right edge), CENTER, JUSTIFY (slack distributed over inter-word
  spaces, last line left ragged).
- Arabic justification support: `kashidaPoints` / `elongateArabic`
  insert tatweel at initial/medial joining positions.
- `ellipsize` truncates on cluster boundaries; `minWidthEm` and
  `balancedWidthEm` support caption box sizing.

## Verification

JUnit 5 tests mirror every file under
`core/engine/src/test/kotlin/.../text/`: segmentation edge cases
(flags, ZWJ families, conjuncts, Jamo), bidi levels/visual order/numbers/
brackets, Arabic forms and lam-alef, karaoke monotonicity, axis
quantization/fingerprints, hyphenation exceptions, greedy vs optimal
cost, justification and RTL offsets.
