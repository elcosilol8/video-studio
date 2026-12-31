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
