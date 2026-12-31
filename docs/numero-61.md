# 61 — LottieLayer

## What it is

A self-contained Lottie (Bodymovin) layer for video-studio: own JSON
parser, own animation model, deterministic per-frame evaluation. No
external dependency, no JavaScript evaluation, no wall clock.

Package: `com.rotalex.videostudio.core.engine.lottie`

## Files

| File | Contents |
|---|---|
| `JsonParser.kt` | RFC 8259 recursive-descent parser, `JsonValue` tree, line/column errors, depth cap, serializer |
| `AnimatedProperty.kt` | Cubic-bezier easing (Newton + bisection), keyframes, hold, spatial tangents, colours |
| `LottieModel.kt` | Composition, layers, shapes, masks, mattes, gradients, assets, markers, bezier paths |
| `LottieParser.kt` | JSON → model, expression rejection, tolerant mode with report, preflight scan |
| `LottieEvaluator.kt` | Frame evaluation: parent chains, precomps, masks/mattes, trim, repeater, rounded corners, polystar, draw commands |
| `LottieGeometry.kt` | Adaptive flattening, arc length, trim-paths, dash segmentation, point-in-path, bounds |

## Determinism contract

`LottieEvaluator.evaluate(frame)` is a pure function of the composition
and the frame number. Rendering frame N twice, out of order, or in
parallel chunks yields identical draw commands. This is the property
the render scheduler depends on, and it is why expressions are rejected:
`Math.random()`, `time` and host state cannot honour it.

## Expressions

Any `"x"` string on a property aborts the parse by default, with the
JSON path of the offending property. With
`LottieParseOptions(rejectExpressions = false)` the expression is
dropped, the baked keyframes/static value are used, and the path is
reported in `LottieParseResult.droppedExpressions` so the author can
bake or remove it. `findLottieExpressions(json)` preflights a file
without a full parse.

## Supported

- Layer types: shape, solid, precomp (nested evaluation), null (parent),
  image/text/camera as resolved data for other lanes.
- Shapes: group, path, rect, ellipse, polystar, fill, stroke, gradient
  fill/stroke (linear/radial, colour + alpha stops), trim paths,
  repeater, rounded corners, merge (parsed), transforms.
- Animation: keyframes with bezier easing, hold keyframes, spatial
  tangents, split position, animated paths, time remap, stretch,
  auto-orient, masks, alpha/luma mattes, blend modes (carried through).
- Markers, assets (image/precomp), text documents (layout data).

## Limits (declared)

- No expression evaluation, ever (see above).
- Gradient highlight (focal point) is parsed but not applied.
- Merge paths are parsed, not boolean-combined; shapes draw in order.
- Text is not rasterised here; the text lane owns glyph layout.
- Image assets are referenced, not decoded; the asset lane owns pixels.

## Usage

```kotlin
val composition = LottieParser().parse(jsonText)
val evaluator = LottieEvaluator(composition)
val frame = evaluator.evaluate(42.0)          // composition frames
val atTime = evaluator.evaluateAtSeconds(1.4) // via frame rate
for (layer in frame.layers) {
    for (command in layer.drawCommands) { /* fill/stroke path + matrix */ }
}
```

## Tests

`LottieTest.kt` — JSON parser (escapes, surrogates, errors, depth cap),
easing symmetry, keyframe/hold/spatial interpolation, expression
rejection + tolerant drop, split position, parent transform composition,
determinism/seekability, geometry (flatten, trim, dash, rounded corners).
