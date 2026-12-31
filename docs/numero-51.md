# 51 — Recipe and per-account context (design part)

Status: implemented in this lane (`core/engine/.../design/`), pending integration.
Scope of this document: only the design-rules slice of idea 51 — the declared
scene model the checker reads, the per-account context files, and where the
design score and waivers live in the recipe. Rendering, scheduling and storage
of recipes belong to other lanes.

## Declared scene model

The checker never inspects renderer internals. It reads a declared model of
the video, written before rendering, when fixing a defect is still cheap:

- `VideoDesign`: id, account, canvas with platform safe zones, global palette
  and typography, ordered scenes, waivers.
- `Scene`: duration, the shape declaration (`idea` + `proofBeat`, rule D-01),
  `hookText` for frame 0 (D-12), optional palette/typography overrides, text
  elements, container tree, motion spec, background spec, caption spec.
- `Palette`: named colors with roles (background, ink, accent, neutral,
  extra). A second accent is representable on purpose; rule D-02 judges it,
  the model does not hide the defect.
- `Typography`: display/body/mono faces and sizes in canvas pixels, so
  thresholds compare directly.
- `ContainerNode`: tree with card depth, title reference and the
  icon-tile-above-title flag (D-04).
- `MotionSpec`: easing uses with an explicit `declaredInRecipe` opt-in for
  overshooting easings (D-08), authored-moment count, reduced-motion variant.
- `CaptionSpec`: size, band rectangle, max lines, karaoke flag (D-11).
- `Waiver`: rule code, scope (video / scene / element), mandatory reason.

Structural problems (no scenes, duplicate ids, dangling text references,
palette without background or ink) are not findings: they make the design
un-checkable and exit with code 2. `validateDesign` lists them.

## Recipe text format

`RecipeParser.kt` defines the line-based format the CLI reads and writes
(`parseRecipe` / `renderRecipe`, round-trip stable for everything the checker
reads). Unknown keys are errors with line numbers: a typo must not silently
disable a declaration. Example:

```text
video: hazlo-d01
account: hazlo-ahora
canvas: 1080x1920
palette: background #0A1128, ink #FFFFFF, accent #FFC300
typography: display=Archivo, body=Archivo, mono=JetBrains Mono, display-size=100, support-size=40, caption-size=52
waiver: D-02 scene=s2 reason=second accent is the data series color

scene: s1 duration=4500
  idea: Empezar cuesta menos que seguir postergando
  beat: El contador pasa de cero a tres minutos
  hook: Hacé esto hoy
  text: display "Hacé esto hoy" id=title size=100 color=#FFFFFF bold
  text: support "Tres minutos alcanzan" id=support size=40 color=#DCE6F5
  caption: size=52 band=80,1320,920,180 karaoke
  motion: easing=exponential-out target=title declared
  background: solid
  containers: card radius=24 title=title
end
```

If the recipe omits palette or typography, declared defaults are used and
reported as diagnostics, so a minimal recipe still checks, visibly.

## Per-account context: PRODUCT.md and DESIGN.md

Two Markdown files per account, read on every run (`Context.kt`):

- `PRODUCT.md`: account, platform, language, audience, job, constraints,
  tone words. Spanish section names (`Audiencia`, `Trabajo`, `Restricciones`,
  `Tono`, `Paleta`, `Tipografía`) are accepted alongside English ones.
- `DESIGN.md`: palette (background/ink/accent), typography (display/body/
  mono, plus `default-font-reason` for D-06), bans (named bans such as
  `gradient-text`, `kicker`, `second-accent`, plus `color: #RRGGBB` and
  `font: Name` entries), tone, and an optional `caption-min-px` override
  that tightens rule D-11 for the account.

Parsing is deliberately small Markdown: headings, `key: value` lines,
`- item` lists. Bad colors and unknown bans become diagnostics with line
numbers, never crashes and never guesses.

Missing files are a declared state, not a silent one: the report lists which
defaults were used (`PRODUCT.md missing: ...`, `DESIGN.md missing: ...`) in
both the human and JSON output.

Contexts round-trip: `renderProductMarkdown` / `renderDesignMarkdown` write
back everything the parser reads, so a context extracted from an approved
design (see tokens, idea 53) can be stored next to the account.

## Score and waivers in the recipe

- The P0-P3 `ScoreCard` (idea 52) is stored with the recipe as an input
  metric: numeric score, grade, per-severity counts, waived count, rules
  checked/skipped and `scoringVersion`, so stored scores stay comparable.
- Waivers live in the recipe next to the scenes they excuse. A waiver
  without a reason fails; a waiver that no longer covers any finding is
  stale and fails in CI (see numero-59.md), so rules cannot be switched off
  in silence.

## Integration notes

- Package: `com.rotalex.videostudio.core.engine.design`, Kotlin stdlib only,
  no new dependencies.
- The recipe format is the CLI interchange format; if the engine lane adopts
  a structured recipe (JSON/binary), the model maps field-for-field and only
  the parser changes.
