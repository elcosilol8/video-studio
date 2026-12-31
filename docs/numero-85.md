# 85 — T0 typed signals, expression graph, rig and constraints

Package: `core/engine/.../signals/`. Pure Kotlin stdlib. T0 means a
value at time *t* depends only on *t* and declared inputs — never on
evaluation history — so seeking is exact and renders reproduce frame by
frame.

## Typed signals (`TypedSignal.kt`)

`Quantity(value, unit)` with units px, deg, s, ms, Hz, ratio, %, dB,
frames, px/s, deg/s. Addition/subtraction refuse unit mismatches
(unitless adopts the other unit); conversions cover s↔ms, ratio↔percent,
deg→rad. `Signal` is a pure function of time in seconds. Constructors:
constant, ramp, sine/cosine, square, triangle. Combinators: add,
subtract, scale, multiply (one side must be unitless), clamp, abs,
min/max, delay, time-scale, loop, numerical derivative (unit becomes
px/s, deg/s where defined), centred moving-average smoothing, remap,
gate, mix. Analysis: sample ranges, RMS, peak, min/max.

## Signal graph (`SignalGraph.kt`)

Immutable DAG of source and derived nodes with declared output units.
Construction rejects duplicate ids, unknown inputs and cycles (with the
cycle path). Evaluation walks the topological order once per sample, so
shared subexpressions compute once; `evaluateNode` evaluates only the
transitive inputs of one node. Queries: transitive inputs, dependents,
sources, sinks, depth. Validation probes sample times and flags unit
mismatch vs declaration, non-finite values, unused sources and
self-inputs. Editing returns a new graph; `structureFingerprint`
supports cache keys. Builder helpers for add/subtract/scale/clamp/mix
nodes plus time and frame sources.

## Typed expressions (`Expressions.kt`)

Expression AST — literals (optionally unit-bearing), variables, binary
ops (+ − × ÷ ^ min max), unary functions (negate, abs, sin/cos in
degrees, sqrt, floor/ceil/round/sign), conditional, clamp — with unit
inference that rejects px+deg, px×px, deg exponents and branch mismatch
at authoring time, not mid-render. Utilities: constant folding and
identity simplification, symbolic derivative (arithmetic, constant-
exponent power, trig, sqrt, abs via sign; min/max/conditional/clamp
branch-wise), conversion to graph node or to a signal of time, depth
and size. Derivative correctness is test-verified against numeric
differentiation.

## Constraints solver (`Constraints.kt`)

`Transform2D` (position, rotation, scale, opacity) with parent
composition and shortest-arc interpolation. Constraints: position,
rotation, scale (optionally uniform), look-at (element or fixed point),
distance (rope link), bounds clamp, mirror across an axis — each with
weight and priority. The solver orders by priority and dependency
depth, then iterates Gauss-Seidel style until movement falls below
epsilon or the budget ends; non-convergence is reported with the
residual instead of silently returning jitter. Conflicting full-weight
writers on one target are reported. Two-bone IK with reach clamping and
bend side included.

## Rig (`Rig.kt`)

Elements in a parent hierarchy (cycles rejected), named controls with
unit/range/default (values clamped), per-property expressions
(x, y, rotation, scaleX, scaleY, opacity) and constraints. Evaluation
order: base transforms → expressions (variables resolve controls, then
external signals, then `element.property` of already-evaluated locals,
plus `time`) → constraint solve → world composition down the hierarchy.
Pure function of (time, control values, signals).
`validateExpressions` checks inferred units against property expectations
before any render.

## Verification

`SignalsTest` (JUnit 5): unit arithmetic/conversion/refusal, signal
shapes and combinators, derivative units, smoothing/statistics, graph
evaluation/sharing/cycle rejection/validation/editing/fingerprint,
expression units/simplify/derivative-vs-numeric/node+signal conversion,
transform composition/shortest arc, every constraint kind, distance
link, two-bone IK reach, conflict reporting, full rig evaluation with
hierarchy/controls/expressions and validation failures.
