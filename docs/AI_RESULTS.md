# AI benchmark results

> **Historical benchmark record.** The measurements and implementation
> descriptions below predate the no-input turn and dynamic initiative.
> Defender reactions, ambushes, retreat destinations, displacement,
> hit-allocation ties and leader placement are now resolved automatically
> by the engine; the only pending decisions belong to the active side
> (re-aiming fire, advancing, or replacing an Army Commander). References
> below to pending defender reactions or reaction choices therefore
> describe the benchmarked version, not the current rules, and the numbers
> have not been remeasured for the current game.

This document records how the current **Hard** AI (the search-tier
implementation in `SearchAi` / `SearchTactician`) was tested against the
previous Hard AI, retained as the `oldhard` benchmark opponent.

## What changed

The new Hard AI makes decisions with:

- **Wider deterministic candidate evaluation**: up to 40 candidates at the
  250 ms tier (46 at 1500 ms+), with 20 samples at 250 ms (24 at 600 ms+,
  28 at 1500 ms+). Work depends on the declared budget value, never on
  wall-clock time.
- **Complete reaction resolution**: pending decisions inside simulations
  are resolved to completion (nested reactions fall back to a shallow
  one-roll evaluator once search depth is exhausted), instead of
  evaluating an unfinished pending state.
- **State-local simulation plans**: plans for simulated positions are
  cached by a state signature rather than one mutable plan that leaks
  across sampled branches.
- **CAP-reduction folding**: an eligible unit's action is priced together
  with its free CAP-reduction declaration. When such an action wins, the
  AI declares the reduction on this decision and executes the intended
  action on the next one, so the saved CAP is real in the engine.
- **Winner's-curse correction**: after the top ten candidates are scored
  with the main sample batch, the top three are re-scored with a fresh,
  independent batch of 20 common-random samples.
- **End-of-own-turn continuation**: for the top four root candidates, four
  sampled continuations apply the root, let the current policy take one
  extra activation, close the turn through the engine (so CAP storage and
  turn state are real), and value the resulting position. This signal is
  blended into the root scores with weight 0.3.

Other lookahead and tuning ideas were tested and rejected; see
[Ablations and rejected alternatives](#ablations-and-rejected-alternatives).

## Benchmark protocol

- **Opponents**: new Hard (`--a hard`) vs frozen legacy Hard
  (`--b oldhard`); both at the same nominal budget (`--budget-ms 250`).
- **Scenarios**: 21 scenarios in the local test set used for the holdout:
  the shipped Kalisz plus 20 scenarios from the original game, tested
  locally only. Those 20 are **not** shipped in this repository
  (`data/scenarios/` here contains Kalisz only), so the reproduce command
  below runs Kalisz only in a fresh clone; the 1,260-game figures require
  the local 21-scenario set.
- **Seeds**: 30 seeds never used during development
  (`--seed-base 10000`..`10029`), both side assignments per seed and
  scenario: 21 x 30 x 2 = **1,260 games**.
- **Unbalanced scenarios**: several scenarios are won by one side no
  matter which AI plays it. Each `(scenario, seed)` cluster therefore
  contains two games with the new AI on each side. The **balanced score**
  is the mean of the 630 cluster averages (win = 1, draw = 0.5, loss = 0).
  Fixed side winners contribute 0.5 for both sides and cancel, so a
  balanced score above 0.5 means the new AI is stronger regardless of
  scenario balance. Per-side win rates are deliberately not used as
  evidence. In this sample, 408
  of 630 clusters were fixed side wins.
- **Interval**: 5,000-replicate percentile bootstrap over
  `(scenario, seed)` clusters (resampling clusters, not individual games).
- **Metrics**: balanced score, win/draw/loss from the new AI's perspective,
  mean VP margin, per-scenario balanced score, and decision latency.

Reproduce the holdout run with:

```sh
./run.sh ai-bench --a hard --b oldhard --seeds 30 --seed-base 10000 \
  --budget-ms 250 --csv /tmp/ai-proof.csv
python3 tools/analyze_bench.py /tmp/ai-proof.csv
```

(the 1,260 games reported here were run as two 15-seed batches,
`10000..10014` and `10015..10029`; the analysis script's cluster bootstrap
gives the same interval when run on the merged CSV).

## Head-to-head result (new Hard vs legacy Hard)

**Result: 1,260 games** (630 `(scenario, seed)` clusters, 30 seeds x 21 scenarios x 2 side assignments, 250 ms budget).

| Metric (new Hard's perspective) | New Hard | Legacy Hard |
|---|---:|---:|
| Wins / draws / losses | 654 / 23 / 583 | 583 / 23 / 654 |
| Balanced score (win=1, draw=0.5) | 0.528 | 0.472 |
| 95% CI, cluster bootstrap | [0.506, 0.550] | [0.450, 0.494] |
| Mean VP margin | +0.14 | -0.14 |
| Mean decision time | see below | see below |

The lower bound of the 95% interval is above 0.500, so the holdout result is
statistically significant at the two-sided 5% level. Of the
630 clusters, 408
were fixed side wins (each AI wins on its favoured side, so the cluster
average is 0.5 regardless of skill). Among the 222
swing clusters - where the side-swap did not simply split 1-1 - the new
Hard's mean score was 0.580. This latter figure is
descriptive, not the primary endpoint; the primary endpoint is the
all-cluster balanced score above.


### Per-scenario results

| Scenario | Games | New W/D/L | Balanced score | 95% CI | VP margin |
|---|---:|---:|---:|---|---:|
| Almansa | 60 | 27/0/33 | 0.450 | [0.350, 0.550] | -0.08 |
| Aughrim | 60 | 35/0/25 | 0.583 | [0.483, 0.683] | +0.53 |
| Blenheim | 60 | 36/0/24 | 0.600 | [0.500, 0.700] | +0.47 |
| Chiari | 60 | 34/0/26 | 0.567 ↑ | [0.517, 0.633] | +0.65 |
| Fleurus | 60 | 34/0/26 | 0.567 ↑ | [0.517, 0.633] | +0.05 |
| Fraustadt | 60 | 31/0/29 | 0.517 | [0.450, 0.583] | +0.13 |
| Glen_Shiel | 60 | 25/18/17 | 0.567 | [0.475, 0.658] | +0.36 |
| Kalisz | 60 | 29/0/31 | 0.483 | [0.383, 0.583] | -0.13 |
| Killiecrankie | 60 | 30/0/30 | 0.500 | [0.500, 0.500] | -0.08 |
| Klissow | 60 | 29/0/31 | 0.483 | [0.367, 0.600] | -0.08 |
| La_Prairie | 60 | 31/0/29 | 0.517 | [0.383, 0.650] | -0.03 |
| Malplaquet | 60 | 26/0/34 | 0.433 | [0.350, 0.517] | -0.33 |
| Marsaglia | 60 | 35/0/25 | 0.583 | [0.483, 0.683] | +0.52 |
| Narva | 60 | 35/0/25 | 0.583 | [0.467, 0.700] | +0.27 |
| Neerwinden | 60 | 32/0/28 | 0.533 | [0.417, 0.650] | +0.18 |
| Poltava | 60 | 31/0/29 | 0.517 | [0.383, 0.650] | +0.12 |
| Sedgemoor | 60 | 28/5/27 | 0.508 | [0.425, 0.592] | -0.12 |
| Sheriffmuir | 60 | 34/0/26 | 0.567 | [0.433, 0.700] | +0.56 |
| Turin | 60 | 33/0/27 | 0.550 | [0.433, 0.667] | +0.05 |
| Vienna | 60 | 33/0/27 | 0.550 | [0.417, 0.683] | +0.42 |
| Villaviciosa | 60 | 26/0/34 | 0.433 | [0.350, 0.517] | -0.53 |

↑ / ↓ mark scenarios whose individual 95% CI excludes 0.500; most scenarios have 60 games and are individually underpowered, so these are descriptive. The pooled result is the primary test.

### Decision time

Measured per decision by the benchmark harness over the proof games (including all reaction decisions):

| Build | Latency at 250 ms tier |
|---|---|
| New Hard | mean 121.9 ms, p95 557 ms, max 13,040 ms (37,814 decisions) in batch 1; mean 135.4 ms, p95 596 ms, max 13,848 ms (38,229 decisions) in batch 2 |
| Legacy Hard | mean 148.6 ms, p95 300 ms, max 2,416 ms (38,004 decisions) in batch 1; mean 152.2 ms, p95 305 ms, max 2,023 ms (38,608 decisions) in batch 2 |

Both AIs fit inside the same nominal 250 ms budget on average. New Hard has a
heavier tail because its work tier is deterministic rather than wall-clock
truncated; legacy Hard caps work by wall clock. The new AI's extra lookahead
(a re-ranking batch and four end-of-turn continuations) costs roughly 2-3x
the legacy mean at this tier but remains inside budget.


## Ablations and rejected alternatives

Each ablation below is a direct head-to-head match between two
configurations of the same base AI, five seeds across all 21 scenarios
(210 games) at 250 ms, on separate development seeds. "A beats B" reports
A's balanced win share from A's perspective.

| Experiment | Result (210 games) | Decision |
|---|---|---|
| More samples/candidates: 36 samples / 48 cap vs 20 / 40 | 20/40 build won 51.9% (109-101, seeds 6000-6004) | Rejected; extra samples added time without a measurable gain |
| Turn-neutral leaf evaluation vs normal evaluation | Normal evaluation won 55.7% (114-90, 6 draws, seeds 6000-6004) | Rejected; the unacted/AC terms carry real tempo value |
| One-ply opponent best-reply blend vs no reply | No-reply won 56.9% (118-89, 3 draws, seeds 8100-8104) | Rejected; the reply model added more evaluator error than information |
| CAP-reduction folding vs standalone declaration | Folding won 51.4% (106-100, 4 draws, seeds 8000-8004) | Kept; small positive gain and rules-correct use of free CAP |
| Winner's-curse re-ranking vs no re-ranking | Re-ranking won 51.2% (104-99, 7 draws, seeds 8300-8304) | Kept; cheap (20 extra samples for top 3) |
| End-of-own-turn continuation vs none | Continuation won 51.2% (106-100, 4 draws, seeds 8700-8704) with better VP margin | Kept; models multi-action turns at a consistent turn boundary |
| Continuation + re-ranking stacked vs no continuation/re-ranking | Stacked won 53.8% (112-96, 2 draws, seeds 8800-8804) | Kept as the final configuration |
| 6 inner reaction samples vs 2 | 6 samples won the 210-game screen 51.2% (106-101, 3 draws, seeds 8200-8204), but **lost** a 630-game holdout (48.3%, seeds 9000-9014) | Rejected; screen gain was noise, final keeps 2 |
| Weight changes: objective weight 0.6, risk aversion 0.03 | Variant scores 41.9% and 48.3% respectively vs default (seeds 7000-7004) | Rejected; defaults remain strongest |
| Ensemble with legacy Hard via fresh-sample arbitration | Beat the search-only build 52.1% (106-97, 7 draws, seeds 8400-8404), but only split 50.5% vs legacy Hard (104-102, 4 draws, seeds 8600-8604) and adds nondeterministic latency | Rejected; not reliably additive |

The failed 6-inner-sample holdout is why the final configuration keeps the
2-sample inner setting even though it looked positive on a 210-game screen.

## Threats to validity

- **Legacy Hard is time-sliced.** Its reply search uses wall-clock cutoffs,
  so individual legacy Hard games can vary under machine load. New Hard's
  work tiers are deterministic; repeatability against a deterministic
  opponent is checked in `AiSelfTest`.
- **Many scenarios are side-determined.** Roughly two thirds of clusters
  in this sample are fixed side wins, which contribute 0.5 and widen the
  interval. The all-cluster balanced score is the pre-declared primary
  endpoint; the swing-cluster number is descriptive.
- **One budget tier was proven.** New Hard scales its work upward at
  600 ms and 1500 ms+, but the formal holdout covers the 250 ms tier.
  Legacy Hard cannot practically be run at its 3 s UI default across a
  thousand games.
- **Core rules only.** No per-game rule toggles exist; scenario traits beyond those in the tested scenarios are not covered.
- **No hidden information.** The engine has no hidden state, so no
  imperfect-information claims are made.

## Deadline stop and deeper continuation (2026-12-15)

Provenance: paired seats/seeds vs frozen `oldhard` at the nominal 250 ms
tier, 21 scenarios in a local test set (shipped Kalisz plus 20 original-game
scenarios tested locally only, not shipped here), slow shared VM (wall times
are inflated by thread contention; relative tails are the point).

Tail profile: of 139 decisions over 400 ms in a 20-game profile of the five
largest scenarios, 135 were ordinary activation decisions (not pending
reactions), typically early turns with 200-415 legal commands; the rest were
AmbushOffer/ChargeReaction. The explosion is nested pending-reaction
resolution inside candidate simulations.

Adopted (defaults, A/B knobs `rs.deadline`, `rs.deadlineFloorMs`,
`rs.capPrelude`, `rs.correctedBlend`, `rs.reactionEval`, `rs.extraActs`):

- **Deadline safety stop**: hard cap at the budget, at least 1 s (so the
  nominal 250 ms bench tier is not truncated in normal play; a strict 250 ms
  cap truncated the p95 and measured worse). Checks between candidates,
  samples and reaction options; pending chains fall back to shallow
  resolution past the cap. Tail at 250 ms tier: baseline max 11.0-13.7 s
  across runs -> 1.2-1.5 s with the stop (mean ~80-93 ms, p95 ~400-483 ms).
  At the 3000 ms UI budget (Kalisz+Neerwinden, 4 games, 1 thread): baseline
  mean 250 / p95 1882 / max 4227 ms -> mean 237 / p95 1087 / max 3035 ms.
  Determinism is lost only when the cap fires.
- **CAP prelude in continuation simulation** (root and extra activation now
  declare the CAP reduction they were priced with) and **winner's-curse
  corrected scores in the continuation blend**. Together with the deadline:
  fresh seeds 34000, 126 games, 0.492 [0.406, 0.578] vs baseline 0.504 on the
  same seeds (paired diff -0.012, SE 0.048) - neutral within noise, kept as
  correctness fixes.
- **Evaluated defensive reactions in continuation rollouts** (one-sample
  simulation per option for WithdrawOrStand/CloseCombatReaction/
  ChargeReaction/AdvanceChoice/AmbushOffer instead of always Stand/option 0).
  Screen seeds 32000, 84 games: 0.583 vs baseline 0.423. Fresh-seed
  validation seeds 36000, 126 games: 0.480 [0.395, 0.567], VP +0.08 vs
  baseline 0.448 [0.364, 0.535], VP -0.03 (paired diff +0.032, SE 0.049;
  Kalisz 6 games 0.500 both, original 20: 0.479 vs 0.446). Positive but not
  conclusive at this n; kept because it removes a systematic defensive blind
  spot at no measured cost.

Rejected: **extraActs 1 -> 2**. Screen 0.506 vs baseline 0.423, but fresh
seeds 34000, 126 games: 0.460 vs baseline 0.504 (paired diff -0.044,
SE 0.052), and the strict-250 ms combined variant lost its validation too
(0.484 vs 0.563, seeds 33000). The cheap inner policy's second activation
adds evaluator noise faster than information, and raises mean decision time
by roughly a third. `rs.extraActs=2` remains available for re-testing with a
stronger inner policy.
