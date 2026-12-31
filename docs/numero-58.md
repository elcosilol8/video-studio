# 58 — HTML backend via Bloodmotion CLI

Status: implemented in this lane, pending integration review.

## What it is

An optional second renderer beside Compose/Skia. A declarative scene is
turned into one self-contained HTML document; the host renders it with the
pinned Bloodmotion CLI. The engine itself never shells out implicitly: it
produces an inspectable invocation plan and verifies the result summary.

## Determinism contract

The generated document guarantees:

- Single file; no external references except workspace-relative images
  (remote image sources are a validation error).
- `window.__seek(tSeconds)` positions every element as a pure function of
  `t`; any call order yields the same frame.
- `window.__composition = {width, height, fps, duration, totalFrames}`.
- No `Date`, `Math.random`, timers, or network access.
- DOM element ids equal scene element ids.
- Byte-deterministic generation: same scene in, same HTML out. The scene
  hash is embedded as a meta tag and feeds the cache key.

Script layers are baked host-side to typed draw commands per frame and
replayed on a canvas; script source never runs in the browser, so there is
exactly one script semantics across backends.

## Binary pinning

`BloodmotionPin` records version + platform + SHA-256 of the executable.
Verification is constant-time and fails closed: a swapped or updated binary
refuses to render until an operator re-pins explicitly. The pin hash is
part of every cache key, so a binary change invalidates cached renders.

## Invocation plan

`BloodmotionPlanner.plan` returns argv, environment (telemetry off,
deterministic mode on, UTC, C locale), input/output paths, planned files
with content hashes, expected frame count, a timeout estimate, and the
cache key. The cache key covers generator version, scene hash, binary pin,
size/fps/duration, CRF, preset, and audio — everything that can change
output bytes.

## Output verification

The plan requests `--json-summary`; `BloodmotionOutputParser` extracts the
last JSON line from stdout (progress logs may precede it, unknown fields
are ignored for forward compatibility). `BloodmotionChecker` compares the
summary against the plan and reports named checks: exit code, summary
present/ok, frames, size, fps, duration, non-empty output. A mismatch is a
failed check with detail, never a bare boolean.

## Files

- `core/engine/.../htmlbackend/HtmlScene.kt` — scene model, tracks, validation
- `core/engine/.../htmlbackend/HtmlGenerator.kt` — deterministic HTML + seek(t)
- `core/engine/.../htmlbackend/BloodmotionBackend.kt` — pin, plan, parse, check

## Limits

No audio mixing (an optional audio file is passed through to the CLI).
Text layout is browser-defined; scenes that need exact glyph metrics
belong on the Compose/Skia backend. Baked script frames hold the previous
frame when a frame index is missing.
