# 71 — Color / HDR / LUT

Package: `com.rotalex.videostudio.core.engine.color`
Pure Kotlin stdlib, Double math throughout, deterministic.

## Modules

| File | Contents |
|---|---|
| `ColorSpace.kt` | Primaries/white points, derived RGB<->XYZ matrices, Bradford/Von Kries, YCbCr, HSV/HSL |
| `Transfer.kt` | sRGB, Rec.709/BT.1886, Rec.2020, PQ (ST 2084), HLG + OOTF, gamma, log |
| `LutCube.kt` | .cube parser/writer, 1D + 3D LUTs, tetrahedral/trilinear interpolation |
| `ToneMap.kt` | BT.2390, Reinhard, ACES fitted, Hable, exponential, AgX approx, gamut mapping |
| `DeltaE.kt` | Lab/LCh, CIE76/94, CIEDE2000, CMC, OKLab, WCAG contrast |

## Color spaces

An `RgbColorSpace` is defined by primaries + white point; the
RGB->XYZ matrix is **derived** from the chromaticities (primary XYZ
columns scaled so RGB white lands on the white point), never hard-coded
per space. Built-ins: sRGB, Rec.709, Rec.2020, Display P3, DCI-P3,
Adobe RGB, ProPhoto, ACES AP0/AP1. `convertTo` goes through XYZ with
Bradford chromatic adaptation when white points differ.
`lumaCoefficients` reads the Y row (Rec.709: 0.2126/0.7152/0.0722;
Rec.2020: 0.2627/0.6780/0.0593 — verified in tests).

`YCbCr` converts with the space's coefficients and quantizes to code
values at 8–16 bit in limited/full range (8-bit limited black =
16/128/128, white = 235/128/128; 10-bit white Y = 940).

## Transfer functions

Encode = linear -> signal, decode = signal -> linear. Negative linear
values (out of gamut) use signed extensions so round trips stay exact.

- sRGB piecewise; gamma; Rec.709 OETF with BT.1886 EOTF (intentionally
  not exact inverses, matching broadcast practice) plus
  `decodeOetfInverse` for round-trip work; Rec.2020 (incl. 12-bit
  alpha/beta variant).
- PQ (SMPTE ST 2084): linear domain normalized 1.0 = 10,000 cd/m²;
  `encodeNits`/`decodeToNits` for absolute luminance.
  Reference points: 100 nits -> 0.5081, 1000 nits -> 0.7518,
  SDR reference white 203 nits (BT.2408) -> 0.5807.
- HLG (ARIB STD-B67): scene-referred; `hlgOotf`/`hlgInverseOotf`
  apply the display OOTF with system gamma from display peak.
- `convertSignal` chains decode -> primaries conversion -> encode;
  exposure helpers work in stops.

## LUTs (.cube)

`CubeParser.parse` handles TITLE, LUT_3D_SIZE, LUT_1D_SIZE (shaper
applied before the 3D LUT), DOMAIN_MIN/MAX, LUT_3D_INPUT_RANGE,
comments and unknown keywords; malformed input fails with line numbers
and exact value counts. `Lut3d.toCubeText` writes back (6 decimals,
red fastest — the .cube order).

Application: **tetrahedral** interpolation by default (six tetrahedra
around the main diagonal; no hue shift along the diagonal), trilinear
and nearest available. LUTs bake from functions (`Lut3d.bake`, with
input domain, e.g. tone mapping over 0..4 linear), resample to other
sizes, compose (`then`), blend and scale by strength against identity.
`lutMaxError` compares two LUTs on a sample grid.

## Tone mapping + gamut mapping

Operators take linear RGB and return display-linear RGB:

- `Bt2390ToneMap` — Hermite spline in PQ domain (knee from source/target
  peaks), ratio-preserving in linear RGB, soft gamut clip after.
  Source peak maps to target peak exactly.
- `ReinhardToneMap` (extended, white point; per-channel or luma-ratio),
  `AcesToneMap` (Narkowicz fitted), `HableToneMap`,
  `ExponentialToneMap`, `AgxToneMap` (log-domain sigmoid approximation).
- `GamutMapping.softClip` (C1 knee compression, negatives compressed
  towards 0), `desaturateToGamut` (binary search towards luma,
  constant-luma), `convertWithGamutMapping` for wide->narrow gamut.
- `HdrMetadata`: MaxCLL, MaxFALL, percentile luminance, suggested
  tone-map source peak. `ToneMappers.bakeToLut` bakes any operator
  (+ gamut clip) into a 3D LUT; `isMonotonic`, `inputForOutput`,
  `curveDistance`, `exposed` (stops wrapper) support validation.

## Delta E

Lab/LCh conversions (D65 default, any white point), CIE76, CIE94
(graphic arts / textiles), **CIEDE2000** (Sharma/Wu/Dalal formulation,
verified against their 32 published reference pairs within 0.0001),
CMC(l:c), OKLab/OKLCh with Delta E OK, WCAG relative luminance and
contrast ratio (black/white = 21:1), palette nearest-color search and
mean/max aggregates for LUT validation reports.

## Verification

JUnit 5 tests mirror every file under
`core/engine/src/test/kotlin/.../color/`: derived matrices against known
XYZ values, gamut containment (sRGB red inside Rec.2020, Rec.2020 green
outside sRGB), PQ/HLG reference points and round trips, .cube round
trip and malformed-input rejection, tetrahedral vs trilinear agreement,
BT.2390 peak mapping, CIEDE2000 reference pairs, WCAG contrast.
