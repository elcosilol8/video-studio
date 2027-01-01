# 67 — Comportamientos por situación + multi-personaje

## What it is

Situation-driven behaviour and a multi-character scene director. The
director declares what is happening (talking, listening, reacting…);
state machines pick poses and gestures that fit, instead of the
timeline author keyframing every idle.

Package: `com.rotalex.videostudio.core.engine.character2`
(`Behavior.kt`, `SceneDirector.kt`, `CharacterPose.kt`)

## Behaviour state machine

- `Situation`: idle, talking, listening, thinking, reacting, laughing,
  surprised, sad, celebrating, pointing, waving, walking, sitting,
  sleeping, working, waiting.
- `BehaviorState`: pose id (rig lane), emotion, gesture pool, loop
  length, energy, min/max duration, interruptibility, priority.
- `BehaviorTransition`: guard (emotion thresholds, time in state,
  situation, all/any/not combinators), blend seconds, cooldown, weight.
- `BehaviorMachine.step(context)`: respects min duration and
  non-interruptible states (no flicker), weighted choice by declared
  weight × emotion proximity × priority, seeded determinism, gesture
  triggering on a seeded interval, blend factor with smoothstep.
- `StandardBehaviors`: 16-state set with fully-connected guarded
  transitions; blend time grows with emotion/energy distance.
- `EmotionState` (valence/arousal/dominance) with labels, and
  `EmotionDrift` for asymmetric rise/fall toward targets.

## Multi-character director

`SceneDirector` owns blocking and interaction for a cast:

- **Auto-blocking**: even spread across the safe width on the floor
  line, group scale-down on overflow, depth stagger, facing by stage
  third.
- **Overlap resolution**: iterative X relaxation clamped to the stage;
  reports remaining overlap pairs instead of hiding them.
- **Dialogue**: turns with speaker/emotion/situation; listeners get
  LISTENING + gaze at the speaker; the speaker's gaze shifts between
  listeners on a seeded schedule; anticipation look before your turn;
  reaction beat (laugh/react) after high-arousal turns.
- **Framing**: scale/offset that fits the group with headroom.
- **Validation**: overlapping turns, unknown speakers, too-short turns.

`evaluateAt(time)` returns draw-ordered `CharacterFrameState`s
(placement, behaviour step, face state, mouth, gaze target, bounds).
Behaviour machines advance monotonically — call with increasing times
per render; everything else is a pure function of time.

## Poses

`CharacterPose` is the interface to the rig lane: slot transforms
(offset/rotation/scale/opacity), never bone internals. `PoseClip`
keyframes poses with easing and looping; `PoseBlender` layers base +
blend target + one-shot gesture overlay (fade envelope) + procedural
offsets (head tilt/bob, breathing chest). Squash-and-stretch and
anticipation curves included; pose distance metric for diagnostics.

## Relation to 64

Number 64 (rig/IK) is not duplicated: poses name slots, skins fill
slots, behaviour picks pose ids. How bones realise a pose is 64's
contract; what pose, when, and who looks at whom is this number's.

## Tests

`LipSyncFaceTest.kt` (behaviour), `DirectorPoseTest.kt` — situation
following, min-duration anti-flicker, guards, emotion drift, brow
mapping, auto-blocking on stage, overlap resolution, speaker/listener
resolution, gaze targets, draw order, framing, dialogue validation,
lip-sync feeding the mouth, pose blending/clips/gesture overlay.

## Wiring completion (64-67)

The character packages were previously unreachable from the engine: no
imports outside `character/` + `character2/`, the DSL `character` kind had
no node function, behaviour pose ids resolved to nothing, and acting was
monotonic-only (not seek-pure). Completed in the character packages:

- `Seekable.kt`: `SeekableBehavior` / `SeekableDirector` — deterministic
  replay at a fixed quantum, so any frame order/chunking renders identical
  acting. `character/SeekableAnimator.kt` does the same for rig clips;
  `CharacterEvaluator` accepts a pure `poseSource`.
- `StandardPoses.kt`: every pose/gesture id `StandardBehaviors` emits
  resolves to slot transforms; `WALKING`/`SITTING` gained standard states
  (previously unreachable situations) plus `pose_walk`/`pose_sit`.
- `CharacterRaster.kt`: skin parts (vector / PNG-alpha / video-alpha via
  `CharacterPixelSource`) composited with placement x pose x attachment x
  pivot transforms, bilinear premultiplied sampling, tint/palette/opacity,
  missing-pixel reporting.
- `CharacterSceneNode.kt`: `characterKindNodeFn` executes the DSL kind
  from node params (rig/expression/clip/seed), `multiCharacterNodeFn`
  renders a cast, `dispatchNodeFn` routes pull evaluation by kind and
  fails loudly on unregistered kinds.
- `CharacterDsl.kt`: declarative cast/skins/dialogue DSL producing an
  immutable spec with a fresh-director factory for seek-pure rendering.
- `CharacterPresets.kt`: `character_talking_head`, `character_wave_intro`,
  `character_two_shot_dialogue` preset contracts registered into the
  strict engine's `PresetRegistry`, with validated-params -> node-params
  translation.

Tests: `CharacterWiringTest.kt`, `SeekableAnimatorTest.kt` (seek purity in
any order, situation/pose coverage, raster compositing, video-alpha seek,
node execution from params, pull-graph CAS caching, preset validation).
