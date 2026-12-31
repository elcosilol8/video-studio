# 59 — Design detector and pipeline gate (design part)

Status: implemented in this lane (`RulesDeclared.kt`, `RulesMeasured.kt`,
`Waivers.kt`, `Engine.kt`, `Report.kt`), pending integration. Scope of this
document: the deterministic design detector and its gate decision. Snapshot
extraction from rendered frames and pipeline wiring belong to other lanes;
this lane defines the measurement inputs they must supply.

## Shape

One checker, three moments, same code path:

1. Authoring: declared rules D-01..D-09 and D-14 over the recipe model,
   before rendering. The prohibitions are checked while they are cheap.
2. Pipeline gate: declared rules plus measured rules D-10..D-14 over frame
   snapshots; FAIL blocks delivery, advisories ship declared.
3. MCP/CLI: the same check as a pure operation (numero-53.md).

Deterministic, no LLM, no network. Per-account context comes from
PRODUCT.md / DESIGN.md (numero-51.md); missing context falls back to
declared defaults and says so in the report.

## Rules

Declared (recipe, before render):

| Id | Rule | Default verdict |
| --- | --- | --- |
| D-01 | One idea per scene, declared with its proof beat | FAIL when missing, WARN on two-idea smell |
| D-02 | Background + ink + one accent (+ derived neutrals) | WARN on second accent, FAIL under account ban or banned color |
| D-03 | No gradient text, no violet-blue gradient background | FAIL |
| D-04 | Card depth <= 1, no icon tile above title | FAIL |
| D-05 | No decorative kicker/eyebrow or numbering | WARN, FAIL under account ban |
| D-06 | Display face with character, declared per account | WARN on default-looking face without recorded reason, FAIL on banned font |
| D-07 | Mono only for code/data | FAIL on display/support/caption, WARN on labels |
| D-08 | Exponential ease-out default; bounce/elastic only declared; one authored moment | FAIL on undeclared/banned overshoot, WARN on extra moments |
| D-09 | One display phrase + one support line per scene | WARN |
| D-14 | Background grid only when it measures something | WARN decorative, FAIL under ban; declared measurement grid passes |

Measured (snapshots; pure arithmetic over supplied samples):

| Id | Rule | Input |
| --- | --- | --- |
| D-10 | Contrast >= 4.5:1, large display >= 3:1 (WCAG relative luminance, worst sample per element) | `TextRegionSample` fg/bg/size |
| D-11 | Captions >= 48px (or account floor), band inside safe zone (top 220 / bottom 420 on 1080x1920); declared spec and measured band both checked | caption spec + snapshot band/size |
| D-12 | Frame 0 complete: hook visible, alpha >= 0.95, hook contrast >= 3:1; declared hook required even without snapshots | first snapshot |
| D-13 | No frozen stretch > 3s, no single-frame flicker, over the mean-luma series; a genuine cut is not flicker | `LumaPoint` series |
| D-14 | Strong periodic grid in snapshots of a scene that did not declare a measurement grid | `backgroundGridScore` per snapshot |

Without snapshots, D-10 and D-13 report SKIP (never PASS) and the score
records them as skipped. `CheckerConfig.requireMeasurements` turns missing
snapshots into exit 2 for gate runs once extraction is wired.

All thresholds live in `DesignThresholds` with spec defaults; account
context can tighten (bans, caption floor), code never silently loosens.

## Waivers

- One waiver per rule and scope (video / scene / element), reason mandatory.
  A reasonless waiver fails (P0) and covers nothing.
- Unknown rule codes fail; duplicates warn; meta-findings are not waivable,
  so the waiver system cannot waive itself.
- Stale detection: a reasoned waiver covering zero findings is stale.
  Default policy FAIL (CI), configurable to WARN (authoring) or IGNORE.
  Nobody switches a rule off in silence.

## Output and exit codes

- Human report: verdict first, score, context sources and declared
  defaults, per-rule status with measured summaries, findings sorted by
  severity with measured/threshold evidence, waived and stale sections,
  findings-by-scene ranking.
- JSON report (own writer, stable key order): same shape as editorial QA —
  per rule `id`, `status` (pass/fail/warn/skip/waived), `measured`,
  `threshold`, `detail` — plus findings, score card, waivers applied/stale,
  context defaults and diagnostics.
- Exit codes: 0 ok (advisories allowed unless `--strict`), 1 findings,
  2 could not check (structural problems, missing required measurements,
  unreadable input at the CLI layer).

## Pipeline gate

`evaluateGate(report, policy)` returns PASS / ADVISORY / FAIL /
CANNOT_CHECK with reasons and exit code:

- STANDARD: failures block, warnings ship declared as ADVISORY.
- STRICT: warnings block too, for accounts treating advisories as debt.
- ADVISORY_ONLY: nothing blocks, everything is reported. Never the default.
- CANNOT_CHECK blocks: an unchecked video is not a passed video.

The gate reads the same report the author saw, so authoring, CI and
delivery cannot disagree about what was checked.

## What was deliberately not copied

Live browser overlay, Chrome extension, web-literal layout rules: generic
web infrastructure that does not change the result in video. The medium
here is time, movement and platform safe area; every rule is expressed in
those terms.
