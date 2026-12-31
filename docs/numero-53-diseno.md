# 53 — Adjustment vocabulary and CLI/MCP surface (design part)

Status: implemented in this lane (`Adjust.kt`, `Cli.kt`, `Tokens.kt`),
pending integration. Scope of this document: the design adjustment verbs,
the pure CLI command class, and token extraction. The MCP transport itself
belongs to its lane; this lane defines the operations it will expose.

## Adjustment verbs as pure transformations

Nine verbs, each a pure function over the declared model
(`applyAdjust(design, context, command) -> AdjustResult`): the new design,
every change in words, and warnings for what the verb deliberately did not
touch. Nothing is silently rewritten, and every result can be re-checked
with the same rules it claims to satisfy. Commands can be scoped to one
scene and sequenced (`applyAdjustSequence`).

| Verb | What it does |
| --- | --- |
| `bolder` | Display size/weight up, tracking tighter, accent saturation up, display text bold at display size. Support/captions untouched: boldness is hierarchy. |
| `quieter` | Inverse pressure: accent desaturates, display steps down, leading opens, support softens toward background without dropping below the contrast floor. |
| `distill` | Removes kickers/decorative numbers, gradient text becomes solid ink, extra accents become derived neutrals, nested cards flatten, decorative grid clears, extra display/support lines cut with warnings naming them. |
| `typeset` | Imposes DESIGN.md faces, snaps sizes to a 1.25 modular scale anchored at caption size, reassigns mono misuse to the role's face. |
| `layout` | Caption band into the safe zone, caption size to the floor, text bounds clamped, cards flattened, icon tiles above titles demoted to inline groups. |
| `animate` | Undeclared bounce/elastic become exponential ease-out, long linear becomes cubic ease-out, authored moments cap at one, still scenes gain one declared entrance, reduced-motion variant declared. Declared elastic is kept. |
| `polish` | Neutrals re-derived from background/ink, corner radii snapped to tokens, caption floor enforced. Finish only, never content. |
| `harden` | Minimum-change contrast fixes (binary search toward black/white), captions legal and in-zone, hook promoted from display phrase. Missing idea/beat and impossible contrast are warnings, never faked. |
| `adapt` | Re-targets canvas (9:16, 1:1, 16:9, custom): type scales by the smaller axis ratio, bounds and caption bands scale per axis and clamp into the new safe zone. |

Design decisions worth keeping:

- Verbs fix declarations, not pixels. `harden` changes the declared text
  color by the smallest blend that reaches the ratio; the renderer then
  produces frames that pass D-10 by construction.
- Verbs respect declarations of intent: declared elastic survives `animate`,
  a declared measurement grid survives `distill`. Removing intent requires
  editing the recipe, not running a verb.
- Every verb leaves the design structurally valid (`validateDesign` empty);
  tests assert this for all nine verbs on the clean design.

## CLI command class

`DesignCheckCommand` is pure: arguments plus an injected `DesignCliIo`
(file reads) in, `CliResult(exitCode, stdout, stderr)` out. No framework,
no process globals. The binary, tests and a future MCP adapter drive the
same logic.

```text
video-studio design-check check   --recipe <file> [--product PRODUCT.md]
                                  [--design DESIGN.md] [--json] [--strict]
                                  [--gate] [--gate-policy standard|strict|advisory]
                                  [--stale-warnings]
video-studio design-check adjust  --recipe <file> --verb <verb> [--verb ...]
                                  [--canvas 9:16|1:1|16:9] [--json]
video-studio design-check tokens  --recipe <file> [--format json|css|kotlin]
video-studio design-check score   --recipe <file> [--json]
```

Exit codes everywhere: 0 ok, 1 findings, 2 could not check (bad arguments,
unreadable or unparseable recipe, un-checkable design). `adjust` prints the
change list, the score after, and the adjusted recipe text so the author
can keep it. `check --json --gate` embeds the gate decision in the report
JSON for pipeline logs.

## Token extraction from an approved design

`extractTokens(design, score)` harvests what actually shipped: palette
colors (near-duplicates merged by RGB distance), faces, type scale, spacing
observed in safe zones and caption geometry, corner radii, motion durations
and easings, caption tokens. Each token is named (`color-accent`,
`type-display-size`, `safe-bottom`, ...) with provenance (source video,
account, shipping score). Exports: JSON, CSS custom properties, Kotlin
constants object. Extraction refuses structurally broken designs: tokens
must not canonize a broken recipe.

`contextFromTokens` closes the loop: an approved design becomes the
account's declared DESIGN.md system (palette, faces, caption floor, bans),
which the next preset is then checked against.

## MCP mapping (for the transport lane)

Safe operations to expose, all pure and deterministic: `check` (declared +
optional measurements), `score`, `adjust` (one verb or a sequence, returns
changes + adjusted recipe), `tokens`. None of them render, publish or write
files; the caller decides what to persist.
