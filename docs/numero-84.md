# 84 — Temporal effects, keying, 2.5D camera

Package: `core/engine/.../temporal/`. Pure Kotlin stdlib. All effects
are pure functions of frame/time with explicit dependency sets, keeping
random access, seeking and deterministic re-render intact.

## Echo and frame blending (`Echo.kt`)

Echo blends a frame with past (or future) copies: count, spacing,
exponential decay, start opacity. Operators: add, maximum, minimum,
screen, weighted average, composite-behind (classic motion trail) and
composite-in-front. `dependencies(frame, params)` exposes exactly which
source frames a render needs, so the scheduler prefetches without
guessing. Also: motion-energy map (max luma delta, to mask echo to
moving areas), strobe/time-slice source selection, shutter-angle sample
sets for motion blur (180° = half interval), weighted sample
accumulation, peak-gain planning for additive echo, and echoes-to-decay.

## Time displacement and remapping (`TimeDisplacement.kt`)

Per-pixel time offset from a displacement map (luma-derived with
gamma/invert, linear gradient, radial): slit-scan, wave-through-time.
Edge modes clamp, loop, ping-pong, hold-transparent.
`requiredSourceFrames` computes the source range a displaced frame
needs from the map's value range. `TimeRemap` is the global version:
piecewise-linear output→source curve with analytic speed, freeze
detection, reverse detection, source range, and inverse lookup (first
output time showing a source moment, null when skipped by a jump cut).
Constructors for constant speed and freeze-then-play. Rolling-shutter
row times and skew estimation included.

## Chroma key (`ChromaKey.kt`)

Keying in CbCr chroma space (BT.601), robust to luminance variation and
screen shadows: alpha from chroma distance with similarity/smoothness
smoothstep and black/white clip levels. Spill suppression pulls the
key's dominant channel toward the mean of the other two, scaled by
alpha at edges. `suggestParams` derives key colour (median) and
similarity from sampled screen pixels; `report` summarises
transparent/opaque/partial ratios and spill removed. Also luma key,
difference matte against a clean plate, and garbage-matte rect masking.
Matte output feeds `MatteAlgebra` refinement (levels, choke, blur).

## 2.5D camera, parallax, lights, shadows (`Camera25D.kt`)

Pinhole camera (position, focal length in px, viewport, yaw/pitch/roll)
projecting flat layers placed in 3D: `Layer25D` centre/size/rotation/
opacity/shadow flags. Projection returns screen point, depth and
perspective scale; behind-camera points return null. FOV conversions,
parallax shift per depth (near layers move more — verified), scene
projection sorted back-to-front (painter's algorithm), facing test via
rotated normal, defocus blur from depth error, fog factor/mixing, and
dolly-zoom focal compensation.

Lighting is Lambertian over layer normals: ambient, parallel, point
with distance falloff, spot with cone smoothstep. Shadows are analytic:
the caster quad is projected along the light direction onto a receiver
plane (parallel and point lights; ambient casts nothing), with blur
radius growing with caster–receiver distance and opacity diluted by
blur as an energy-conservation fake. Rasterisation stays with the
renderer; this number owns the mathematics and its invariants.

## Verification

`TemporalTest` (JUnit 5): echo dependencies/operators/gain, motion
energy, strobe, shutter weights; displacement maps/edge modes/required
frames; remap speed/freeze/reverse/inverse; rolling shutter; chroma
alpha/despill/report/suggested params, luma/difference keys, garbage
matte; camera centre/scale/behind/FOV, parallax ordering, painter sort,
facing, defocus/fog/dolly-zoom; ambient/point/spot lighting, shadow
quad projection and softness.
