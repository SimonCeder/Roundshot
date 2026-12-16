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

## Legal exact threat, behind a knob (2026-12-15)

The Evaluator's exposure term was a distance proxy: nearest enemy within
three hexes, a reach constant, fragility and terrain cover, whether or not
anyone could legally attack. A diagnostic on sampled AI games (1,126 side
turns, local-only scenarios) measured it correlating r=0.32 with the
expected damage of the attacks the enemy then chose; 35% of hexes carrying
proxy threat had no legal threat at all, and proxy and legality agreed on
the most threatened hex in 43% of turns. A CAP-greedy over the engine's
legal attacks, with a per-hex ceiling, reached r=0.79 at a stable 1.35x
overestimate -- but pricing it through `legalCommands()` cost about 3.5 ms
per side, against an evaluator costing about 11 us, so it could not simply
be dropped into every evaluation. The gate set before building was roughly
0.10-0.15 ms per side including pricing, or a finalist re-ranking instead.

What was built:

- `Engine.combatOptions(side, assumedCap)`: Fire, Close Combat and Charge
  for an arbitrary side and an assumed CAP pool, validated directly (LOS,
  nearest target, chart cells, fortified city, immobility, stacking, stop
  terrain, impassable crossings, trait costs), no trial copies, acted flags
  ignored and no CAP reduction declared, as a turn start would have it.
  Skirmish is omitted (about 3.5% of sampled threat damage; Fire 60%,
  Charge 23%, Close 13%). On 405 sampled turn starts it was exactly the
  Fire/Close/Charge subset of `legalCommands()`, deduplicated by striking
  hex, with no mismatches; a crowded synthetic case locks that in
  `AiSelfTest`.
- `ExactThreat`: engine dice previews (entrenchment hexsides, traits,
  blue-cell caps), withdraw-before-combat probabilities with legal
  destinations, engine hit allocation, range-3 protection, EL/SK survival,
  damage as material plus the linear VP term, then CAP-greedy by marginal
  damage per CAP with a per-hex ceiling and marginal re-pricing after every
  pick. The assumed pool is expected CAP per turn plus stored CAP.
  Defensive fire, ambush, leader casualties, retreat/advance position
  value, CAP reduction, attacks opened mid-turn and baggage are excluded,
  so it remains an upper bound as a turn forecast.
- Per-player knobs in `AiWeights`, no system property: `exactThreat` is the
  weight on the opponent's legal threat, `exactThreatOwn` the weight on
  this side's own. Both at 0, the default, is the proxy evaluation bit for
  bit (golden values in `AiSelfTest`, taken from the code before this
  existed), so `oldhard` stays a valid control only under that default.
  Opponent-only is `exactThreat` alone; both-sides is equal weights.

Latency, slow shared VM, 2,420 decision states from Normal AI games over 12
local-only regular-battle scenarios plus Kalisz: enumeration mean 34 us per
side; enumeration plus pricing mean 99 us per side best-of-7 (median 95,
p95 198, max 353), 124 us as a full-pass mean including GC, against the
proxy evaluator's 12-15 us. The mean is inside the gate and the tail is
not, so the term sits in every evaluation as opponent threat only in the
measured configuration; both sides cost about double (mean 197 us). The
tiers do not differ in form, but they differ in what it costs them:
sequential decision times on three larger scenarios went Normal 17 -> 91 ms
mean (p95 74 -> 259) and Hard at the 250 ms tier 77 -> 238 ms (p95 291 ->
719); Hard at its 3 s UI budget on Kalisz, two games, 151 -> 367 ms mean,
p95 1,205, max 3,010 ms, so the deadline stop does occasionally become the
thing that ends a Hard decision. Normal has no deadline protection beyond
its fixed work; its measured tail on those games was 1.7 s for one decision.

Behaviour before strength (52 Normal games each, same seeds, side-swapped;
distance is mean infantry distance to a required hex where one is defined,
otherwise to the nearest enemy, at own turn ends): proxy mirror averaged
5.7 infantry marches, 14.7 combat commands, 34.9 adjacent enemy pairs
summed over own turn ends, 1.37 CAP left per turn and distance 2.26 per
game. Opponent threat at 0.6: 5.7 marches, 17.0 combat commands, 35.2
pairs, 1.92 CAP left, 2.29. Both sides at 0.6: 5.3, 15.5, 31.5, 1.72, 2.25.
No passivity signal -- the march does not stall and combat rises -- though
more CAP is left at turn end in exact-threat games, for both players, which
is worth watching in tuning rather than explained here.

Benchmarks, paired side swaps, cluster bootstrap with
`tools/analyze_bench.py`, 12 local-only regular-battle scenarios plus
Kalisz, hints on, 250 ms nominal tier, three threads (decision times in the
bench therefore include contention). The weight 0.6 is the middle of the
diagnostic's 0.5-0.7 tuning start and was not tuned on these seeds:

| Run | Clusters | Games | Balanced score | 95% CI | VP margin |
|---|---|---|---|---|---|
| Normal, opponent 0.6 vs proxy, seeds 73000-73019 | 260 | 520 | 0.606 | [0.570, 0.639] | +0.81 |
| Normal, both sides 0.6 vs proxy, seeds 73000-73009 | 130 | 260 | 0.631 | [0.577, 0.685] | +0.95 |
| Normal, opponent 0.6, same first 10 seeds | 130 | 260 | 0.633 | [0.585, 0.681] | +1.07 |
| Hard, opponent 0.6 vs proxy, seeds 74000-74009 | 130 | 260 | 0.646 | [0.596, 0.696] | +0.98 |

Bench decision means: Normal opponent-only 56 ms against the proxy's 9,
both-sides 108; Hard 249-264 against 69-85, p95 about 0.8-1.0 s. Both
sides measured the same as opponent-only on the same seeds at twice the
latency, consistent with own threat being partly double-counted against
the simulation's own combat candidates, so opponent-only is the
configuration carried forward.

Honest limits: this is a screen and a first Hard check, not the roughly
680-cluster held-out validation a +3-point claim would need, although the
measured effects are far larger than +3 points and every interval excludes
0.5. The weight is untuned, the local scenarios are not the shipped game,
games end early under current reactions, and Hard's deadline stop fires
more often with the term on, which if anything handicaps the exact side in
the bench. **The default stays off** until the owner has felt the latency
on a real machine and decided; turning it on is a weights file, not a code
change:

```sh
printf 'exactThreat=0.6\n' > /tmp/exact.txt
./run.sh ai-bench --a normal --b normal --seeds 20 --seed-base 73000 \
  --budget-ms 250 --weights-a /tmp/exact.txt --csv /tmp/exact.csv
python3 tools/analyze_bench.py /tmp/exact.csv
```

In a fresh clone that runs the shipped scenarios only; the figures above
need the local 13-scenario set. Next steps, in order: tune the weight
(0.4-0.9) and re-check CAP left at turn end, a larger held-out Hard run,
skirmish in the enumerator if its 3.5% is ever worth the latency, and only
then a default decision.

### Weight tuning, held-out Hard, and an experimental Master tier (2026-12-16)

Normal tuning on fresh seeds 76000-76014 (195 clusters, 390 games per
weight, same local 13-scenario set, hints on, 250 ms, opponent threat
only): 0.4 scored 0.591 [0.546, 0.636], 0.5 0.626 [0.582, 0.668],
0.6 0.622 [0.577, 0.665], 0.7 0.655 [0.609, 0.697], 0.8 0.649
[0.608, 0.688], 0.9 0.678 [0.635, 0.722]. Because 0.9 was the edge of
the planned range, 1.1 was also run: 0.644 [0.603, 0.682]. Paired
cluster differences do not separate 0.7-0.9 (0.9 minus 0.8: +0.029
[-0.008, +0.067]), so 0.8 was chosen as the middle of the plateau
rather than the noisy peak. Behaviour on 78 Normal games per weight
showed no passivity at 0.8: 6.17 infantry marches against the proxy
mirror's 6.42/6.15, 17.60 combat commands against 14.94/14.67, 34.65
adjacent pairs, 1.727 CAP left per turn (mirror 1.724/1.726) and mean
infantry distance 2.27 against 2.36/2.39. The earlier CAP-left worry
was mostly the proxy opponent's CAP, not the exact side's.

Held-out Hard at 0.8, fresh seeds 77000-77052, 689 clusters, 1,378
games, paired side swaps: **0.656 [0.632, 0.679], VP margin +0.97**,
bench decision means 251 ms against the proxy's 73 ms under three
threads on a slow shared VM. The shipped Kalisz alone was neutral
(0.514 over 106 games) and one local scenario was slightly negative,
so the pooled local set is not proof for every shipped scenario. On
the owner's machine the term was not noticeable in play, probably
thinking during animations; the VM tail is not his experience. Normal
therefore keeps its deliberately deterministic fixed work for now:
`scoreAll` supports a deadline, but truncating Normal would make
choices machine-dependent and candidate-order biased, which is not
worth it without a felt delay.

Raising Hard's budget alone buys almost nothing: work tiers stop
growing at 1.5 s (28 samples, 46 candidates, fixed winner's-curse and
continuation sizes), so 10 s is only a later deadline stop. The
experimental Master tier is therefore more deterministic work, not a
larger number: 60 samples, 70 candidates, 16 finalists, wider screen,
six winner's-curse finalists at 40 samples, and a continuation over
8 roots and 8 samples with a wider inner policy, still one extra
activation (two measured negative earlier). Master against Hard, both
at exactThreat 0.8, Hard at its 3 s UI budget, seeds 78000-78004,
65 clusters, 130 games: **0.515 [0.454, 0.577], VP +0.23**, at bench
decision means 1,834 ms against 285 ms, p95 about 5.3-5.9 s on the VM
and one 16.5 s decision, so the 10 s deadline is a safety stop checked
between units of work, not a hard cap. That is no evidence of a
further gain at about 6.5x the decision time; Master is labelled
experimental in the UI and the bench (`--a master`). On the held-out
result the owner made exactThreat 0.8 the default for Normal and Hard
(Master inherits it); `oldhard` explicitly forces both exact-threat
knobs to 0 in AiBench, so the frozen control keeps the distance proxy
bit for bit, and a weights file with `exactThreat=0` restores the
proxy for any other kind.
