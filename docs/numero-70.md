# 70 — Deterministic VideoLayer

Package: `com.rotalex.videostudio.core.engine.video`
Pure Kotlin stdlib. All times are exact rationals; every plan (seek, CFR
conversion, crop path, stabilization, time remap) is a pure function of
its inputs, so the same source always produces the same frames on every
machine.

## Modules

| File | Contents |
|---|---|
| `FrameIndex.kt` | Rational time, frame rates, frame index, seek plans, CFR plans, timecode |
| `Ingest.kt` | Normalized ingest contract (FFV1 mezzanine), validation, plans, manifest |
| `Reframe.kt` | Saliency crop/reframe, integral image search, temporal smoothing |
| `Stabilize.kt` | Feature-trajectory stabilization, similarity transforms, crop zoom |
| `TimeRemap.kt` | Piecewise time remap curves, speed ramps, freeze, reverse, sampling plans |

## Frame index

`Rational` is exact (normalized numerator/denominator); frame selection
never depends on floating point. `FrameRate` carries NTSC rates exactly
(30000/1001), converts frame <-> time exactly, finds the nearest standard
rate and approximates decimal fps by continued search.

`FrameIndex` stores entries in presentation order (PTS, DTS, keyframe,
byte offset/size) and answers:

- `frameAtTime` (last frame with PTS <= t, clamped), `nearestFrame`
- `seekPlan` — previous keyframe + decode-forward count; `maxDecodeForward`
- `gopSizes`, `framesInRange`, `validate` (keyframe first, PTS gaps,
  DTS monotonicity), `isConstantFrameRate`, `meanFps`
- `cfrPlan(outputRate)` — for every output tick, the source frame shown
  (last PTS <= tick), with duplicate marks and dropped-frame counts.
  This is the deterministic VFR->CFR and rate-conversion rule.
- `Timecode` — SMPTE timecode including drop-frame for 29.97/59.94,
  round-trip exact (frame 1800 = `00:01:00;02`, frame 107892 =
  `01:00:00;00`).

## Ingest contract (FFV1)

Every source is normalized once into a mezzanine with fixed properties;
downstream layers never guess.

- Codec FFV1 v3 (lossless, intra-only, deterministic decode), GOP 1.
- Pixel format YUV422P10 by default (10-bit preserved for HDR sources).
- Constant frame rate (VFR resampled by the CFR plan), square pixels
  (SAR resolved), rotation baked, even dimensions for chroma.
- Explicit color metadata: unspecified sources are tagged by inference
  (PQ/HLG -> BT.2020, >=4K -> BT.2020, HD -> BT.709, SD -> BT.601).
- Audio extracted to 48 kHz stereo sidecar when it differs.

`Ingest.plan(source, contract)` returns ordered steps
(`bake-rotation -> square-pixels -> even-dimensions -> tag-color ->
cfr -> pixfmt -> encode-ffv1 -> build-frame-index -> extract-audio`)
plus output shape; a source already satisfying the contract yields a
passthrough plan. `rejectReasons` refuses oversize/over-rate/non-90°
rotation sources before planning. `IngestManifest` serializes to sorted
key=value lines and parses back; the fingerprint is FNV-1a over the
contract-relevant fields + plan summary, so identical source shape +
plan always produce the identical fingerprint. Executing the plan is
the encoder backend's job; this layer defines and validates the contract.

## Crop / reframe with simple saliency

`SaliencyMap.fromLuma` combines Sobel gradient magnitude, deviation from
mean luma and a mild center prior. `Reframe.bestCrop` scans candidate
windows of the target aspect (9:16 default) scoring captured saliency
mass via integral image (O(1) per window) + peak-coverage bonus - center
distance penalty, honoring safe margins and even dimensions.
`capturedMass` measures how much saliency a crop keeps.

For video, `reframeSequence` + `smoothPath` / `smoothPathWithCuts`
apply exponential smoothing with a maximum pan velocity, resetting at
shot cuts so the crop never pans across a cut. The path is a pure
function of the saliency sequence: seek-safe and reproducible.

## Stabilization by trajectories

Feature tracks (`FeatureTrack`: per-frame positions, null when occluded)
are reduced to a camera path:

1. `frameToFrame` — per-transition similarity transform (translation +
   rotation + uniform scale) by least squares (Umeyama) with iterative
   outlier rejection (`estimateRobust`); transitions with too few
   inliers fall back to identity and are flagged by inlier count 0.
2. `accumulate` — compose into the camera path.
3. `smoothPath` — Gaussian-weighted moving average over the path.
4. Corrections = smoothed ∘ inverse(original), blended by `strength`.
5. `requiredZoom` — minimum center zoom so corrected frames never show
   empty borders, computed from transformed corners; `zoomCrop` turns
   it into an even-dimension crop rect.

Extras: `rollingShutterCorrections` (per-row-band interpolation),
`jitter` metric (mean |second derivative| of translation, for
before/after comparison), `detectCuts` by translation threshold.

## Time remap

`TimeRemap` is a piecewise curve output-time -> source-time from
keyframes with per-segment easing (linear, hold, ease in/out, cubic,
smoothstep). Supports speed ramps (`speedRamp`), freeze (`freeze`),
reverse (decreasing segments / negative constant speed), boomerang.
`sourceTimeAt` extrapolates flat outside the keyframe range;
`speedAt` is analytic (easing derivative); `outputTimesForSource`
inverts by bisection per segment (multiple hits for boomerang).

`samplePlan(outputRate, sourceRate, sourceFrameCount)` emits one sample
per output frame: nearest source frame (half-up, clamped), sub-frame
fraction for blending/optical-flow backends, instantaneous speed, and
freeze/reverse flags. `skippedFrames` / `repeatedFrames` audit the plan.

## Verification

JUnit 5 tests mirror every file under
`core/engine/src/test/kotlin/.../video/`: rational exactness, drop-frame
timecode round trips, CFR duplicate/drop counts, ingest plans for phone
/ anamorphic / HDR / passthrough sources, manifest round trip, saliency
crop attraction and velocity-limited paths, transform estimation with
outliers, jitter reduction, zoom math, remap sampling and inversion.
