# 66 — Lip-sync

## What it is

Viseme-based lip-sync plus the procedural face life that sells it:
blink, gaze, breathing. Everything evaluates as a pure function of
time from a seed — frame N never depends on frame N−1, so chunked and
parallel rendering stay exact.

Package: `com.rotalex.videostudio.core.engine.character2`
(`Visemes.kt`, `LipSync.kt`, `ProceduralFace.kt`)

## Visemes

17 shapes (rest, bmp, fv, th, tdn, kg, sz, shch, r, aa, ae, eh, ee, ih,
oh, oo, uw), each with jaw-open / lip-round / lip-width parameters.
`VisemeWeights` blends shapes; `MouthShape.fromWeights` derives render
parameters including teeth/tongue visibility and lip press.

Phoneme input:
- ARPAbet (CMUdict) with stress-digit stripping; schwa reduces.
- IPA symbols including affricates (tʃ, dʒ) and Spanish ɾ.
- Spanish grapheme fallback (`SpanishGraphemeMap`): digraphs ch/ll/rr,
  silent h, soft c/g — for text without an alignment. Clearly an
  estimate, documented as such.

## Coarticulation

Each viseme event has a dominance curve: full weight inside the event
(with a minimum hold), raised-cosine falloff across a spread window
outside it, extra anticipation for lip closures (BMP must land).
Overlapping curves blend and normalise; a rest bias relaxes the mouth
in gaps instead of freezing it. `LipSyncQuality` measures closure hit
rate and maximum jaw velocity so regressions are numbers, not vibes.

Fallback: `AmplitudeLipSync` drives jaw opening from a precomputed RMS
envelope when no phonemes exist (singing, crowd).

## Procedural face

- **Blink** (`BlinkTrack`): seeded schedule, mean interval + jitter,
  occasional double blinks, asymmetric close/open curve, forced event
  blinks. Same seed → same schedule, seekable.
- **Gaze** (`GazeTrack`): saccades between seeded targets (mostly near
  centre, occasional wide glances), fast settle curve, micro-jitter,
  focus bias toward a conversation partner.
- **Breathing** (`BreathingTrack`): shaped inhale/exhale with rate and
  depth noise, phase-modulated so it stays seekable; shoulder bob.
- **Brow** (`BrowState`): neutral/surprised/angry/sad/happy/focused
  presets, lerped by acting state.
- `ProceduralFace.stateAt(time, brow, gazeFocus, energy)` combines all
  of it; `SeededRandom` (SplitMix64 hashing) is the shared deterministic
  source — no mutable generator anywhere.

## Usage

```kotlin
val timeline = LipSyncBuilder.fromArpabet(phonemeEvents)
val mouth = timeline.mouthAt(1.25)          // MouthShape
val face = ProceduralFace(blinkSettings = BlinkSettings(seed = 7))
val state = face.stateAt(1.25, BrowState.HAPPY, gazeFocus = Point2(0.6, 0.0))
```

## Tests

`LipSyncFaceTest.kt` — phoneme mapping, Spanish graphemes, dominant
viseme at event centres, silence→rest, closure anticipation, weight
normalisation across time, closure quality, amplitude fallback, seeded
random determinism/continuity, blink schedule, gaze range/motion,
breathing oscillation.
