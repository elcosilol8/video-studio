# 83 — Masks, track mattes, adjustment layers, blend modes, F16

Package: `core/engine/.../masks/`. Pure Kotlin stdlib. Coverage is
`Float` 0..1 per pixel (HDR mattes may exceed 1 before clamping);
colours are straight (non-premultiplied) `Rgba` unless stated.

## Mask mathematics (`MaskGeometry.kt`)

Shapes are signed distance functions (negative inside, pixels), so
feather, expansion and combination are analytic and resolution
independent: `CircleMask`, `EllipseMask` (iq approximation, exact on
axes), `RoundedRectMask` (optional rotation), `PolygonMask` (exact SDF
via segment distance + ray casting, signed area, centroid).
`MaskLayer` adds combine mode, opacity, feather, expansion, inversion.
`MaskStack.coverage` folds layers in order: ADD = union (max),
SUBTRACT = `a·(1−b)`, INTERSECT = min, XOR = `a+b−2ab`. A leading
SUBTRACT starts from full coverage, matching editor behaviour.
`rasterize` samples pixel centres into a row-major matte.

## Feather (`Feather.kt`)

Analytic feather from SDF centred on the edge, four profiles (linear,
smoothstep, cosine, Gaussian via tanh). Raster feather: separable box
blur with sliding-window sums — O(w·h) for any radius — iterated to
approximate Gaussian, plus a true separable Gaussian for reference.
Also choke/spread (alpha remap), gamma, invert, scale, matte statistics
(mean/min/max/opaque/transparent/partial ratios) and RMS difference for
golden-matte regression.

## Matte algebra and track mattes (`MatteAlgebra.kt`)

Set algebra over equal-size mattes (mismatched sizes are refused, never
silently resampled): union, intersect, multiply, screen, subtract, xor,
difference, add-clamped, mix, folds. Track mattes extract alpha/luma/
RGB channels with alpha weighting; modes alpha, alpha-inverted, luma,
luma-inverted. Refinement: threshold with soft band, levels (the classic
key-cleaning move), temporal smoothing against matte chatter, and
morphological dilate/erode (separable max/min filter). `applyToPixels`
multiplies pixel alpha by coverage — what a track matte does to the
layer below.

## Blend modes (`BlendModes.kt`)

Separable modes follow the W3C Compositing and Blending formulas
exactly: normal, multiply, screen, overlay, darken, lighten, colour
dodge/burn, hard/soft light, difference, exclusion, linear dodge/burn,
vivid/linear/pin light, hard mix, subtract, divide. Non-separable
hue/saturation/colour/luminosity use the spec's setLum/setSat/clipColor.
`composite(backdrop, source, mode, opacity, coverage)` implements the
full W3C blend-then-source-over equation; adjustment layers, track
mattes and masked effects all funnel through it. Identity-source and
commutativity tables are exposed and test-verified.

## Adjustment layers (`AdjustmentLayers.kt`)

Adjustments are pure per-pixel transforms: exposure (stops), brightness/
contrast, saturation, hue rotate (YIQ matrix), levels, channel gain,
invert, posterize, 1-D curve LUT with S-curve builder. An
`AdjustmentLayer` applies its stack to everything below, modulated by
opacity, blend mode and an optional mask matte; it owns no pixels.
`AdjustmentStack.fuse` merges consecutive unmasked full-opacity normal
layers into one pass with identical results. QA helpers: clamp with
clip report, mean luma, luma histogram.

## Half float F16 (`HalfFloat.kt`)

Exact IEEE 754 binary16 conversion both ways with round-to-nearest-even,
subnormals, infinities and NaN; arithmetic by widening to Float (matches
GPU F16 behaviour for mask ops at this precision); lerp, clamp, saturate,
nextUp/nextDown, pack2/unpack for GPU-style pairs, buffer conversion,
quantisation-error and exactness checks, storage comparison (U8/F16/F32).
`HalfMatte` stores a matte as half samples and reports HDR headroom use —
values above 1.0 survive, unlike 8-bit mattes, at half F32 bandwidth.

## Verification

`MasksTest` (JUnit 5): F16 exact round-trips, specials, tie-to-even,
arithmetic/packing; blend known values, identity no-ops for every mode
that has one, commutativity claims; SDF signs/distances, polygon area/
centroid, stack combine modes, feather/expansion/inversion; blur
uniformity and edge softening; matte algebra, track-matte extraction,
morphology, temporal smoothing; adjustment transform/mask/fuse/primitives.
