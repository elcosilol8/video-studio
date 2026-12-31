# 62 — ScriptLayer (deterministic script interpreter)

Status: implemented in this lane, pending integration review.

## What it is

A built-in interpreter for a reduced, JS-flavored script language that
draws one frame by emitting typed draw commands. A script layer is a pure
function of (source, frame context, seed): scrubbing to a frame reproduces
it exactly, and parallel frame rendering needs no shared state.

```js
function draw() {
  clear('#0A1128');
  for (let i = 0; i < 40; i++) {
    let x = noise2(i * 0.3, time) * width;
    circle(x, 300 + i * 30, 6 + randInt(0, 10), '#FFC300');
  }
  text('Hola', width / 2, 200, 96, '#FFFFFF', 'center', true);
}
```

If a top-level `draw()` exists it is called after the top-level statements;
otherwise the top level itself draws. Host globals: `width`, `height`,
`time`, `frame`, `fps`, `duration`, `progress`, `params`, drawing
(`clear`, `rect`, `circle`, `text`, transforms, clipping, …), color
(`rgb`, `rgba`, `hexColor`, `lerpColor`), math, seeded randomness
(`rand`, `randRange`, `randInt`), value noise (`noise1`, `noise2`, `fbm2`),
easing curves, and small utilities (`len`, `push`, `keys`, `str`, `log`).

## Language

`let`/`const`, `if`/`else`, C-style `for`, `while`, `break`/`continue`,
named and anonymous functions, arrow functions, closures, arrays, objects,
ternary, compound assignment, `++`/`--`, strict equality (no `==`
coercion), string concatenation, member/index access. Semicolons are
required (no ASI). Undeclared variables, const reassignment, and
out-of-bounds indexing are errors with line:column, not silent `undefined`.

## Determinism and limits

- RNG is xorshift64* seeded per frame from (script seed, frame index) via a
  SplitMix64 finalizer; noise is hash-based value noise. No wall clock, no
  `Math.random`, no I/O, no `eval` — forbidden globals are rejected by a
  static check before evaluation.
- `ScriptLimits` caps steps, call depth, draw commands, array/string/object
  sizes, and allocated values. Every limit fails loudly with phase
  `limit`. `strict()` suits model-generated scripts; `relaxed()` suits
  first-party presets.
- Draw commands reject non-finite coordinates. Commands are immutable data
  (`DrawCommand`), replayable by Compose/Skia or baked into the HTML
  backend, with balance/bounds/fingerprint analysis for QA and cache keys.

## QuickJS seam

No real QuickJS is bundled. `ScriptEngine` is the seam, and
`QuickJsContract` documents — as testable code — what a QuickJS/JNI backend
must guarantee before replacing the built-in interpreter: identical host
globals, no ambient authority, byte-identical determinism, step/memory
limits, typed draw commands across the boundary, typed errors with
positions, and per-job isolation. `QuickJsContract.verify` checks a
candidate backend's declared capabilities.

## Files

- `core/engine/.../script/DrawCommands.kt` — typed commands, colors, analysis
- `core/engine/.../script/ScriptLexer.kt` — tokenizer with positions and caps
- `core/engine/.../script/ScriptAst.kt` — AST, static checks
- `core/engine/.../script/ScriptParser.kt` — recursive-descent parser
- `core/engine/.../script/ScriptHost.kt` — limits, RNG, noise, values, contract
- `core/engine/.../script/ScriptEvaluator.kt` — tree-walking evaluator + builtins

## Limits

Tree-walking speed is adequate for per-frame layer scripts under the step
cap, not for heavy per-pixel work. No classes, prototypes, exceptions,
modules, or async. Strings are UTF-16 code units like JS.
