# 52 — Improvement loop metric (design part): P0-P3 score

Status: implemented in this lane (`Score.kt`, `Engine.kt`), pending integration.
Scope of this document: the design score that feeds the improvement loop.
Variant generation, audience metrics and loop scheduling belong to other lanes.

## What the score is

Every `design-check` run produces a `ScoreCard` stored with the recipe
(idea 51) as an input metric for the loop:

- `score`: 0-100, starting at 100, penalties per active finding:
  P0 = 40, P1 = 15, P2 = 5, P3 = 1. Floored at 0.
- `grade`: A >= 95, B >= 85, C >= 70, D >= 50, F below. Any P0 caps the
  grade at D regardless of the number, because a blocking defect is not a
  B-minus video.
- `p0..p3`: active finding counts per severity. Waived findings do not
  penalize but are counted separately (`waivedCount`), so a clean score
  bought with waivers reads differently from a clean design.
- `rulesChecked` / `rulesSkipped`: measured rules without snapshots report
  SKIP, and the card records how many rules actually ran. A 100 with two
  skipped rules is not the same evidence as a 100 with none.
- `scoringVersion`: bumped whenever weights or bands change.
  `scoreDelta(before, after)` returns null across versions instead of
  comparing incomparable numbers.

Severity assignment is part of the rule definitions, not the report:
P0 = blocks delivery (no idea/beat, contrast, captions, frame 0),
P1 = major tell or defect (gradient text, nested cards, undeclared bounce,
frozen/flicker, stale waiver), P2 = advisory (second accent, kicker,
default font, type budget, decorative grid), P3 = nit.

## Why it is comparable

- Deterministic: same design + context + measurements always produce the
  same report and score. No LLM, no network, no clock.
- Fixed weights in one place (`Severity.penaltyPoints`, `gradeFor`), versioned.
- Per-scene breakdown (`findingsByScene`) shows which scene drags the score,
  so a variant comparison can be read at scene granularity.

## How the loop should use it

1. Baseline: score the shipped variant; store the card in the recipe.
2. Variant: apply adjustment verbs (idea 53) or edit the declaration;
   re-check; compare with `scoreDelta`. A variant that raises the score by
   waiving findings is visible through `waivedCount`, not hidden.
3. Gate: the pipeline gate (idea 50/59) blocks on failures, ships advisories
   declared. The score never overrides the gate; it ranks, the gate decides.
4. Across accounts: same rules, same weights, account context only tightens
   (bans, caption floor). Scores are comparable, with the caveat that an
   account with stricter bans plays a harder game on purpose.

## Limits, declared

- The score measures rule compliance of the declaration and snapshots, not
  audience response. It is an input metric for the loop, not the loop's
  objective.
- Penalty weights are v1 judgments. Changing them bumps `scoringVersion`
  and invalidates deltas against older cards by design.
- Skipped measured rules inflate comparability risk; the card records them
  and `--gate` runs in the pipeline should require measurements
  (`CheckerConfig.requireMeasurements`) once snapshots are wired.
