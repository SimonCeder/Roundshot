package com.roundshot.ai;

import com.roundshot.core.ChartData;
import com.roundshot.core.Command;
import com.roundshot.core.CombatKind;
import com.roundshot.core.Engine;
import com.roundshot.core.GameState;
import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Leader;
import com.roundshot.core.PendingDecision;
import com.roundshot.core.SeededRng;
import com.roundshot.core.Side;
import com.roundshot.core.Unit;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Tactical CAP-spending layer (docs/AI_PLAN.md section 5): prune the ~110
 * enumerated commands to a candidate set, score each by simulating it on
 * copied states with common-random-number dice samples, charge the plan's
 * CAP shadow price, and pick the best. A turn needs no opponent input:
 * defender reactions, ambush, retreats and hit allocation are engine
 * rules, so the simulation samples them as they will really fall, and
 * the only pending decisions ever resolved are the active side's own
 * (re-aiming fire, advancing, Army Commander replacement). Exact
 * reaction expectations price combat pruning and finalist selection
 * (ReactionPricing), and the end-of-turn seize option is priced exactly
 * rather than sampled (InitiativePricing). The legacy Hard tier adds
 * sampled opponent-reply modelling, using its time budget in widening
 * passes and always returning the best-so-far.
 *
 * <p>The AI never receives the game RNG: all simulation dice come from the
 * AI's own seeded stream, so decisions are reproducible from the save.
 */
public final class Tactician {
    private final AiWeights weights;
    private final AiHints hints;
    private final SeededRng rng;
    private final boolean historicalPlan;
    private final PhaseTracker opponentTracker = new PhaseTracker();
    private Plan cachedOpponentPlan;
    private int cachedOpponentPlanTurn = -1;
    private double cachedOpponentPlanVp = Double.NaN;

    public Tactician(AiWeights weights, AiHints hints, SeededRng rng) {
        this(weights, hints, rng, true);
    }

    public Tactician(AiWeights weights, AiHints hints, SeededRng rng,
                     boolean historicalPlan) {
        this.weights = weights;
        this.hints = hints;
        this.rng = rng;
        this.historicalPlan = historicalPlan;
    }

    public record Candidate(Command command, int capCost, double prescore,
                            boolean combat) {}

    public record Scored(Candidate candidate, double score, double meanEval,
                         double stdDev) {}

    // ------------------------------------------------------------- choosing

    /** Normal: greedy 1-activation with plan bias (best simple AI). */
    public Command chooseGreedy(GameState state, List<Command> legal, Side side,
                                Plan plan, long deadlineMillis) {
        long budget = deadlineMillis - System.currentTimeMillis();
        int samples = budget <= 45 ? 5 : budget <= 90 ? 7 : 10;
        int cap = budget <= 45 ? 24 : 30;
        // Normal is deterministic: fixed candidate/sample set, no
        // wall-clock truncation (same seed = same commands, plan 3.5).
        List<Scored> scored = scoreAll(state, legal, side, plan, samples, cap,
                Long.MAX_VALUE);
        return scored.isEmpty() ? legal.get(0) : scored.get(0).candidate().command();
    }

    /**
     * Hard: greedy pass first (best-so-far), then widening beam search over
     * the own CAP sequence and opponent-reply sampling until the budget is
     * used. Each completed pass replaces the root choice.
     */
    public Command chooseHard(GameState state, List<Command> legal, Side side,
                              Plan plan, long budgetMillis) {
        long deadline = System.currentTimeMillis() + Math.max(50, budgetMillis);
        int greedySamples = budgetMillis >= 1800 ? 24
                : budgetMillis >= 700 ? 18 : 14;
        int greedyCap = budgetMillis >= 700 ? 42 : 38;
        List<Scored> greedy = scoreAll(state, legal, side, plan,
                greedySamples, greedyCap, deadline);
        if (greedy.isEmpty()) return legal.get(0);
        Command best = greedy.get(0).candidate().command();
        if (legal.size() <= 2 || state.capAvailable() <= 0) return best;

        // Opponent-reply modelling blended with the greedy score.
        // A beam expectimax over the own CAP sequence was implemented
        // and measured harmful in every configuration tried (override
        // 0.469, blend 0.463, complete-sequence-only 0.444 vs Normal,
        // 80 paired games): sequence search farms position gradients
        // and amplifies evaluator error. Reply modelling alone measured
        // 0.575. See docs/AI_RESULTS.md. Widening tiers are keyed on the
        // budget value, not wall clock, for reproducibility; the
        // deadline is only a safety abort on a slow machine.
        Map<Command, Double> replyScores = new HashMap<>();
        if (!Boolean.getBoolean("roundshot.ai.hardNoReply")) {
            int roots = budgetMillis >= 1800 ? 7 : budgetMillis >= 700 ? 6 : 5;
            int samples = budgetMillis >= 1800 ? 18 : budgetMillis >= 700 ? 12 : 6;
            replyScores = opponentReplyChoice(state, side, plan, greedy,
                    roots, samples, deadline);
        }
        double blendW = Math.max(0.0, Math.min(1.0, weights.replyBlend()));
        // Centre reply scores: greedy is a 1-command delta, reply is a
        // ~2-turn delta with a large common offset. Only differential
        // reply information should move the choice; non-root candidates
        // (adjustment 0) are then treated consistently.
        double replyMean = replyScores.values().stream()
                .mapToDouble(Double::doubleValue).average().orElse(0.0);
        double bestBlend = -1e18;
        for (Scored scored : greedy) {
            Command command = scored.candidate().command();
            Double reply = replyScores.get(command);
            double blend = scored.score()
                    + (reply != null ? blendW * (reply - replyMean) : 0.0);
            if (blend > bestBlend) { bestBlend = blend; best = command; }
        }
        return best;
    }



    // ------------------------------------------------------------- scoring

    /**
     * Scores pruned candidates, best first. Score =
     * (expected eval after - eval now) - lambda * CAP cost
     * + variance term (desperation seeks variance, ahead/defending avoids)
     * + the seize option the candidate collects or leaves behind
     * (InitiativePricing: a non-terminal end of turn is the zero baseline
     * plus the attempt's exact expectation, never a sampled roll, and an
     * activation that spends the last CAP loses the reserve).
     */
    public List<Scored> scoreAll(GameState state, List<Command> legal, Side side,
                                 Plan plan, int samples, int candidateCap,
                                 long deadlineMillis) {
        return scoreAll(state, legal, side, plan, samples, candidateCap,
                deadlineMillis, rng);
    }

    List<Scored> scoreAll(GameState state, List<Command> legal, Side side,
                          Plan plan, int samples, int candidateCap,
                          long deadlineMillis, SeededRng sampleRng) {
        List<Candidate> candidates = generateCandidates(state, legal, side, plan,
                candidateCap);
        double baseEval = Evaluator.evaluate(state, side, plan, weights);
        long[] sampleSeeds = sampleSeeds(samples, sampleRng);
        double varianceK = varianceCoefficient(plan);
        InitiativePricing initiative = new InitiativePricing(state, side, plan, weights);
        // Two stages: cheap screen of every candidate, then full samples
        // only for the finalists. Common random numbers within each stage.
        List<Scored> screened = new ArrayList<>();
        for (Candidate candidate : candidates) {
            int n = candidate.combat() ? Math.min(4, samples) : 2;
            long[] seeds = java.util.Arrays.copyOf(sampleSeeds,
                    Math.min(n, sampleSeeds.length));
            double[] evals = InitiativePricing.isBaselineEndTurn(state,
                            candidate.command())
                    ? InitiativePricing.baselineEvals(seeds.length, baseEval)
                    : simulateEvals(state,
                            InitiativePricing.simulationCommand(candidate.command()),
                            side, plan, seeds, 0);
            double mean = mean(evals);
            double sd = stdDev(evals, mean);
            double score = (mean - baseEval) - plan.lambda() * candidate.capCost()
                    + varianceK * sd + 0.0005 * candidate.prescore()
                    + initiative.adjustment(candidate.command(), candidate.capCost())
                    - plan.avoidAttackPenalty(candidate.command());
            screened.add(new Scored(candidate, score, mean, sd));
            if (System.currentTimeMillis() > deadlineMillis
                    && screened.size() >= 8) break;
        }
        screened.sort(Comparator.comparingDouble(Scored::score).reversed());
        if (samples <= 4 || screened.size() <= 10
                || System.currentTimeMillis() > deadlineMillis) {
            return screened;
        }
        List<Scored> out = new ArrayList<>();
        int finalists = Math.min(10, screened.size());
        // The best attacks by exact reaction expectation are finalists
        // however their few screen samples fell (see ReactionPricing).
        java.util.Set<Command> exactCombat = screened.stream()
                .filter(e -> e.candidate().combat())
                .sorted(Comparator.comparingDouble(
                        (Scored e) -> e.candidate().prescore()).reversed())
                .limit(4).map(e -> e.candidate().command())
                .collect(java.util.stream.Collectors.toSet());
        for (int i = 0; i < screened.size(); i++) {
            Scored entry = screened.get(i);
            boolean finalist = i < finalists
                    || entry.candidate().command() instanceof Command.EndTurn
                    || entry.candidate().command() instanceof Command.EscapeUnit
                    || exactCombat.contains(entry.candidate().command());
            if (!finalist) {
                out.add(entry);
                continue;
            }
            Candidate candidate = entry.candidate();
            int n = candidate.combat()
                            || candidate.command() instanceof Command.Rally ? samples
                    : candidate.command() instanceof Command.MoveUnit ? 5 : 3;
            long[] seeds = java.util.Arrays.copyOf(sampleSeeds,
                    Math.min(n, sampleSeeds.length));
            double[] evals = InitiativePricing.isBaselineEndTurn(state,
                            candidate.command())
                    ? InitiativePricing.baselineEvals(seeds.length, baseEval)
                    : simulateEvals(state,
                            InitiativePricing.simulationCommand(candidate.command()),
                            side, plan, seeds, 0);
            double mean = mean(evals);
            double sd = stdDev(evals, mean);
            double score = (mean - baseEval) - plan.lambda() * candidate.capCost()
                    + varianceK * sd + 0.0005 * candidate.prescore()
                    + initiative.adjustment(candidate.command(), candidate.capCost())
                    - plan.avoidAttackPenalty(candidate.command());
            out.add(new Scored(candidate, score, mean, sd));
            if (System.currentTimeMillis() > deadlineMillis) {
                out.addAll(screened.subList(i + 1, screened.size()));
                break;
            }
        }
        out.sort(Comparator.comparingDouble(Scored::score).reversed());
        return out;
    }

    private double varianceCoefficient(Plan plan) {
        if (plan.generic()) return -weights.riskAversion() * 0.5;
        double desperation = plan.analysis().desperation();
        if (desperation > 0.25) {
            // Behind and projected to lose/both-lose: play to win.
            return weights.desperation() * desperation * plan.aggression();
        }
        if (plan.analysis().isDefenderLike() || plan.analysis().paceDelta() > 0.5) {
            return -weights.riskAversion();
        }
        return -weights.riskAversion() * 0.4;
    }

    private long[] sampleSeeds(int samples) { return sampleSeeds(samples, rng); }

    private long[] sampleSeeds(int samples, SeededRng sampleRng) {
        long[] seeds = new long[samples];
        for (int i = 0; i < samples; i++) seeds[i] = sampleRng.rollD6() * 1_000_003L
                + sampleRng.rollD10() * 10_007L + i * 97L + sampleRng.state();
        return seeds;
    }

    /**
     * Simulates a command {@code seeds.length} times on copied states with
     * common random numbers. Reactions, ambush and retreats are engine
     * rules, sampled by the simulation dice themselves; the only pending
     * decisions that can arise are the active side's own, resolved by
     * simulate-and-evaluate for that side. Returns the evaluation of each
     * resulting state from {@code side}'s perspective.
     */
    double[] simulateEvals(GameState state, Command command, Side side, Plan plan,
                           long[] seeds, int depth) {
        double[] evals = new double[seeds.length];
        for (int i = 0; i < seeds.length; i++) {
            GameState copy = state.copyForSimulation();
            Engine engine = new Engine(copy, new SeededRng(seeds[i]));
            try {
                engine.submit(command);
            } catch (RuntimeException e) {
                evals[i] = Evaluator.evaluate(state, side, plan, weights) - 5.0;
                continue;
            }
            if (depth < 2) {
                resolvePendingInSimulation(engine, side, plan, seeds[i], depth);
            }
            evals[i] = Evaluator.evaluate(engine.state(), side, plan, weights);
        }
        return evals;
    }

    /**
     * Resolves pending decisions inside a simulation. The decider is
     * always the side whose turn it is -- the opponent is never asked
     * anything -- but a simulated end of turn can open the next side's
     * Army Commander replacement, so the decider's own plan is used.
     */
    void resolvePendingInSimulation(Engine engine, Side perspective, Plan plan,
                                    long seed, int depth) {
        int guard = 0;
        while (engine.state().pending() != null && guard++ < 12) {
            PendingDecision pending = engine.state().pending();
            Side decider = pending.decidingSide();
            int option = choosePendingOption(engine.state(), decider,
                    decider.equals(perspective) ? plan : planFor(engine.state(), decider),
                    depth >= 1 ? 1 : 2, seed + guard * 131L, depth + 1);
            try {
                engine.submit(new Command.ResolveDecision(option));
            } catch (RuntimeException e) {
                // Fall back to the first option; simulation must not die.
                try {
                    engine.submit(new Command.ResolveDecision(0));
                } catch (RuntimeException ignored) {
                    return;
                }
            }
        }
    }

    /**
     * The active side's own pending decision (re-aiming fire after a
     * defender gave way, advancing after range-1 fire, Army Commander
     * replacement): simulate each option with common random numbers,
     * evaluate from the deciding side's perspective, pick the best.
     * Re-aimed fire provokes no second reaction, so the options differ
     * only in target and dice. The one cost the evaluation cannot see is
     * the paid replacement retry -- the current CAP pool is excluded from
     * it -- so that CAP is charged at the plan's shadow price.
     */
    public int choosePendingOption(GameState state, Side decider, Plan plan,
                                    int samples, long seedBase, int depth) {
        PendingDecision pending = state.pending();
        if (pending == null) return 0;
        int options = pending.options().size();
        if (options <= 1) return 0;
        long[] seeds = new long[samples];
        for (int i = 0; i < samples; i++) seeds[i] = seedBase + i * 7919L;
        double varianceK = varianceCoefficient(plan);
        int best = 0;
        double bestScore = -1e18;
        for (int option = 0; option < options; option++) {
            double[] evals = simulateEvals(state,
                    new Command.ResolveDecision(option), decider, plan, seeds, depth);
            double mean = mean(evals);
            double score = mean + varianceK * stdDev(evals, mean);
            if (pending instanceof PendingDecision.AcReplacement d && d.retry()
                    && option < d.candidateLeaderIds().size()) {
                score -= plan.lambda();
            }
            if (score > bestScore) { bestScore = score; best = option; }
        }
        return best;
    }

    // ------------------------------------------------------------- beam search

    /**
     * Opponent-reply modelling: for each top root candidate, simulate the
     * candidate, finish the own turn greedily, then play the opponent's
     * whole turn with a fast greedy policy, and average the evaluation.
     * Prices exposure (a charge that gains VP but dies next turn).
     */
    private Map<Command, Double> opponentReplyChoice(GameState state, Side side, Plan plan,
                                        List<Scored> greedy, int rootCount,
                                        int samples, long deadline) {
        Side opponent = state.scenario().otherSide(side);
        double baseEval = Evaluator.evaluate(state, side, plan, weights);
        List<Scored> roots = new ArrayList<>();
        for (Scored scored : greedy) {
            if (roots.size() >= rootCount) break;
            if (scored.candidate().command() instanceof Command.UseCapReduction) continue;
            roots.add(scored);
        }
        // Both ends of turn, plain and seize attempt: the attempt is a
        // real candidate here, rolled by the rollout engine.
        for (Scored scored : greedy) {
            if (scored.candidate().command() instanceof Command.EndTurn
                    && !roots.contains(scored)) roots.add(scored);
        }
        for (Scored scored : greedy) {
            if (!scored.candidate().combat()
                    && scored.candidate().command() instanceof Command.MoveUnit
                    && !roots.contains(scored)) { roots.add(scored); break; }
        }
        // Common random numbers across roots; round-robin samples so a
        // deadline abort leaves balanced counts; pooled means, never
        // max-of-passes (biased toward high-variance roots).
        long seedBase = rng.state() ^ (state.turn() * 0x9E3779B97F4A7C15L);
        double[] sums = new double[roots.size()];
        int[] counts = new int[roots.size()];
        String trackerSnapshot = opponentTracker.exportState();
        try {
            for (int sIdx = 0; sIdx < samples; sIdx++) {
                for (int r = 0; r < roots.size(); r++) {
                    if (System.currentTimeMillis() > deadline) {
                        return replyMeans(roots, sums, counts, baseEval);
                    }
                    Scored scored = roots.get(r);
                    long seed = seedBase + sIdx * 104729L;
                    opponentTracker.importState(trackerSnapshot);
                    cachedOpponentPlan = null;
                    GameState copy = state.copyForSimulation();
                    Engine engine = new Engine(copy, new SeededRng(seed));
                    try { engine.submit(scored.candidate().command()); }
                    catch (RuntimeException e) { continue; }
                    resolvePendingInSimulation(engine, side, plan, seed, 1);
                    playGreedyTurn(engine, side, plan, seed + 17, deadline, 3, 18);
                    // Rollouts roll the seize for real: if the greedy end
                    // of turn seized the initiative, this side acts again
                    // before the opponent replies, so play that turn too
                    // rather than scoring a boundary nobody would see.
                    if (engine.state().phase() == GameState.Phase.ACTIVATION
                            && engine.state().activeSide().equals(side)
                            && System.currentTimeMillis() <= deadline) {
                        playGreedyTurn(engine, side, plan, seed + 23, deadline, 3, 18);
                    }
                    if (engine.state().phase() != GameState.Phase.GAME_OVER
                            && System.currentTimeMillis() <= deadline) {
                        Plan opponentPlan = planFor(engine.state(), opponent);
                        playGreedyTurn(engine, opponent, opponentPlan, seed + 31, deadline, 3, 18);
                    }
                    sums[r] += Evaluator.evaluate(engine.state(), side, plan, weights)
                            - plan.lambda() * scored.candidate().capCost()
                            - plan.avoidAttackPenalty(scored.candidate().command());
                    counts[r]++;
                }
            }
        } finally {
            opponentTracker.importState(trackerSnapshot);
            cachedOpponentPlan = null;
        }
        return replyMeans(roots, sums, counts, baseEval);
    }

    private Map<Command, Double> replyMeans(List<Scored> roots, double[] sums,
                                            int[] counts, double baseEval) {
        Map<Command, Double> values = new HashMap<>();
        for (int r = 0; r < roots.size(); r++) {
            if (counts[r] > 0) values.put(roots.get(r).candidate().command(),
                    sums[r] / counts[r] - baseEval);
        }
        return values;
    }

    /** Plays one side's remaining turn with the greedy policy (simulation). */
    private void playGreedyTurn(Engine engine, Side side, Plan plan, long seed,
                                long deadline, int samples, int cap) {
        int guard = 0;
        while (engine.state().phase() == GameState.Phase.ACTIVATION
                && engine.state().activeSide().equals(side) && guard++ < 24) {
            if (engine.state().pending() != null) {
                resolvePendingInSimulation(engine, side, plan, seed + guard, 1);
                continue;
            }
            List<Command> legal = engine.legalCommands();
            if (legal.isEmpty()) return;
            List<Scored> scored = scoreAll(engine.state(), legal, side, plan,
                    samples, cap, Math.min(System.currentTimeMillis() + 400, deadline),
                    new SeededRng(seed ^ (guard * 0x2545F4914F6CDD1DL)));
            Command choice = scored.isEmpty() ? new Command.EndTurn()
                    : scored.get(0).candidate().command();
            try {
                engine.submit(choice);
            } catch (RuntimeException e) {
                try { engine.submit(new Command.EndTurn()); }
                catch (RuntimeException ignored) { return; }
            }
            resolvePendingInSimulation(engine, side, plan, seed + guard * 7L, 1);
            if (choice instanceof Command.EndTurn) return;
        }
    }

    private Plan planFor(GameState state, Side side) {
        double vp = state.totalVp(side);
        if (cachedOpponentPlan == null || !cachedOpponentPlan.side().equals(side)
                || cachedOpponentPlanTurn != state.turn()
                || cachedOpponentPlanVp != vp) {
            cachedOpponentPlan = Plan.build(state, side, weights,
                    opponentTracker.resolve(state, side,
                            hints.forSide(state.scenario().name(), side),
                            historicalPlan));
            cachedOpponentPlanTurn = state.turn();
            cachedOpponentPlanVp = vp;
        }
        return cachedOpponentPlan;
    }

    // ------------------------------------------------------------- candidates

    /**
     * Prunes enumerated commands (plan section 5.2): dedupe moves by
     * destination keeping the safest path, restrict leader moves to useful
     * destinations, keep all combat/rally/escape/end-turn, cap by prescore.
     */
    private java.util.Set<Hex> enemyAdjacentHexes = java.util.Set.of();

    public List<Candidate> generateCandidates(GameState state, List<Command> legal,
                                              Side side, Plan plan, int cap) {
        Engine engine = new Engine(state, new SeededRng(1));
        enemyAdjacentHexes = new java.util.HashSet<>();
        for (Unit e : state.units()) {
            if (e.alive() && !e.side().equals(side)) {
                enemyAdjacentHexes.addAll(HexGrid.neighbors(e.hex()));
            }
        }
        Map<String, Candidate> bestByKey = new HashMap<>();
        List<Candidate> always = new ArrayList<>();
        Map<Integer, List<Candidate>> movesByUnit = new HashMap<>();

        for (Command command : legal) {
            int cost;
            try {
                cost = engine.capCost(command);
            } catch (RuntimeException e) {
                cost = 1;
            }
            if (command instanceof Command.EndTurn) {
                // Plain and seize attempt alike, at cap cost 0: the seize
                // CAP would otherwise be discarded, and InitiativePricing
                // charges its opportunity cost as the reserve comparison.
                always.add(new Candidate(command, 0, 0.0, false));
            } else if (command instanceof Command.MoveUnit m) {
                Unit unit = state.unitById(m.unitId());
                Hex dest = m.path().get(m.path().size() - 1);
                double pre = movePrescore(state, unit, dest, m.path(), plan);
                String key = "move:" + m.unitId() + ":" + dest;
                Candidate candidate = new Candidate(command, cost, pre, false);
                Candidate existing = bestByKey.get(key);
                if (existing == null || pre > existing.prescore()) {
                    bestByKey.put(key, candidate);
                }
            } else if (command instanceof Command.MoveLeader m) {
                Leader leader = state.leaderById(m.leaderId());
                Hex dest = m.path().get(m.path().size() - 1);
                double pre = leaderMovePrescore(state, leader, dest, plan);
                if (pre < -0.9) continue; // useless leader wander
                String key = "leader:" + m.leaderId() + ":" + dest;
                Candidate candidate = new Candidate(command, cost, pre, false);
                Candidate existing = bestByKey.get(key);
                if (existing == null || pre > existing.prescore()) {
                    bestByKey.put(key, candidate);
                }
            } else if (command instanceof Command.Skirmish s) {
                Hex dest = s.path().isEmpty() ? state.unitById(s.unitId()).hex()
                        : s.path().get(s.path().size() - 1);
                String key = "skirmish:" + s.unitId() + ":" + s.fireFirst()
                        + ":" + dest + ":" + s.targetHex();
                // Priced from the hex the shot is really taken from, at
                // its real range, against the exact reaction bands.
                Hex strikeHex = s.fireFirst() ? state.unitById(s.unitId()).hex() : dest;
                double pre = ReactionPricing.firePrescore(state, s.unitId(),
                        s.targetHex(), strikeHex) + 0.05;
                Candidate candidate = new Candidate(command, cost, pre, true);
                Candidate existing = bestByKey.get(key);
                if (existing == null || pre > existing.prescore()) {
                    bestByKey.put(key, candidate);
                }
            } else if (command instanceof Command.Fire f) {
                double pre = ReactionPricing.firePrescore(state, f.unitId(),
                        f.targetHex(), state.unitById(f.unitId()).hex());
                always.add(new Candidate(command, cost, pre, true));
            } else if (command instanceof Command.CloseCombat c) {
                double pre = ReactionPricing.prescore(state, c.unitId(), CombatKind.CLOSE,
                        c.targetHex(), state.unitById(c.unitId()).hex()) + 0.12;
                always.add(new Candidate(command, cost, pre, true));
            } else if (command instanceof Command.Charge c) {
                Hex dest = c.path().get(c.path().size() - 1);
                String key = "charge:" + c.unitId() + ":" + c.targetHex() + ":" + dest;
                // From the charge destination: entrenchment hexsides and
                // the withdraw direction depend on where the charger ends.
                double pre = ReactionPricing.prescore(state, c.unitId(), CombatKind.CHARGE,
                        c.targetHex(), dest) + 0.15;
                Candidate candidate = new Candidate(command, cost, pre, true);
                Candidate existing = bestByKey.get(key);
                if (existing == null || pre > existing.prescore()) {
                    bestByKey.put(key, candidate);
                }
            } else if (command instanceof Command.EscapeUnit) {
                always.add(new Candidate(command, cost, 2.0, false));
            } else if (command instanceof Command.Rally r) {
                Unit unit = state.unitById(r.unitId());
                always.add(new Candidate(command, cost,
                        0.35 + 0.2 * unit.vp(), false));
            } else if (command instanceof Command.UseCapReduction u) {
                always.add(new Candidate(command, 0, 0.30, false));
            } else if (command instanceof Command.MoveBaggage b) {
                Hex dest = b.path().get(b.path().size() - 1);
                int nearestEnemy = nearestEnemyDistance(state, side, dest);
                double pre = 0.08 * nearestEnemy;
                String key = "baggage:" + b.baggageId() + ":" + dest;
                Candidate candidate = new Candidate(command, cost, pre, false);
                Candidate existing = bestByKey.get(key);
                if (existing == null || pre > existing.prescore()) {
                    bestByKey.put(key, candidate);
                }
            } else {
                always.add(new Candidate(command, cost, 0.0, false));
            }
        }

        // Per-unit move caps: relevant units keep several destinations,
        // out-of-scope units at most their best improvement move.
        for (Candidate candidate : bestByKey.values()) {
            if (candidate.command() instanceof Command.MoveUnit m) {
                movesByUnit.computeIfAbsent(m.unitId(), k -> new ArrayList<>())
                        .add(candidate);
            } else {
                always.add(candidate);
            }
        }
        List<Candidate> out = new ArrayList<>(always);
        for (Map.Entry<Integer, List<Candidate>> entry : movesByUnit.entrySet()) {
            List<Candidate> moves = entry.getValue();
            moves.sort(Comparator.comparingDouble(Candidate::prescore).reversed());
            Unit unit = state.unitById(entry.getKey());
            int keep = planRelevant(state, unit, plan) ? 5 : 3;
            out.addAll(moves.subList(0, Math.min(keep, moves.size())));
        }
        // Leader moves: top few per leader.
        Map<Integer, List<Candidate>> leaderMoves = new HashMap<>();
        out.removeIf(c -> {
            if (c.command() instanceof Command.MoveLeader m) {
                leaderMoves.computeIfAbsent(m.leaderId(), k -> new ArrayList<>()).add(c);
                return true;
            }
            return false;
        });
        for (List<Candidate> moves : leaderMoves.values()) {
            moves.sort(Comparator.comparingDouble(Candidate::prescore).reversed());
            out.addAll(moves.subList(0, Math.min(4, moves.size())));
        }
        // Skirmish/charge caps per unit (combat kept, but path variants pruned).
        out.sort(Comparator.comparingDouble(
                (Candidate c) -> c.prescore() + (c.combat() ? 0.35 : 0)
                        + (c.command() instanceof Command.EndTurn ? 0.5 : 0)
                        + (c.command() instanceof Command.EscapeUnit ? 2.0 : 0))
                .reversed());
        if (out.size() > cap) {
            List<Candidate> capped = new ArrayList<>(out.subList(0, cap));
            // EndTurn, Escape and the best plain move of each unit must
            // survive any cap (combat prescores otherwise evict all
            // positioning moves in contact scenarios).
            java.util.Set<Integer> unitsWithMove = new java.util.HashSet<>();
            for (Candidate c : capped) {
                if (c.command() instanceof Command.MoveUnit m) {
                    unitsWithMove.add(m.unitId());
                }
            }
            for (Candidate c : out) {
                if ((c.command() instanceof Command.EndTurn
                        || c.command() instanceof Command.EscapeUnit)
                        && !capped.contains(c)) {
                    capped.add(c);
                } else if (c.command() instanceof Command.MoveUnit m
                        && unitsWithMove.add(m.unitId())
                        && !capped.contains(c)) {
                    capped.add(c);
                }
            }
            out = capped;
        }
        return out;
    }

    private boolean planRelevant(GameState state, Unit unit, Plan plan) {
        if (plan.generic()) return true;
        Plan.Role role = plan.roleOf(unit.id());
        if (role == Plan.Role.MAIN_EFFORT || role == Plan.Role.ESCORT
                || role == Plan.Role.GARRISON || role == Plan.Role.SCREEN) return true;
        int nearestEnemy = nearestEnemyDistance(state, unit.side(), unit.hex());
        if (nearestEnemy <= 4) return true;
        if (plan.mainEffortHex() != null
                && plan.distanceToMainEffort(unit.hex()) <= 5) return true;
        return unit.mp() < unit.startMp();
    }

    private double movePrescore(GameState state, Unit unit, Hex dest,
                                List<Hex> path, Plan plan) {
        double pre = 0;
        int nearestBefore = nearestEnemyDistance(state, unit.side(), unit.hex());
        int nearestAfter = nearestEnemyDistance(state, unit.side(), dest);
        if (plan.analysis().isAttackerLike()) {
            pre += 0.10 * (nearestBefore - nearestAfter);
            if (plan.mainEffortHex() != null) {
                pre += 0.12 * (plan.distanceToMainEffort(unit.hex())
                        - plan.distanceToMainEffort(dest));
            }
        } else {
            // Defenders: prefer keeping distance unless taking key terrain.
            pre += 0.05 * Math.min(nearestAfter, 4);
            if (nearestAfter <= 1) pre -= 0.18;
        }
        if (plan.keyHexes().contains(dest)) pre += 0.45;
        if (plan.avoidHexes().contains(dest)) pre -= 0.9;
        if (state.scenario().vpHexes().containsKey(dest)) pre += 0.5;
        // Terrain defence at destination.
        if (state.charts().hasTerrain(state.terrainAt(dest))) {
            ChartData.TerrainDef def = state.charts().terrainDef(state.terrainAt(dest));
            if (def.combatIn() != null) pre += -def.combatIn() * 0.09;
            if (def.moraleBonus() != null) pre += def.moraleBonus() * 0.05;
        }
        // Path exposure: steps adjacent to ambush-capable enemies.
        for (Hex step : path) {
            if (enemyAdjacentHexes.contains(step)) pre -= 0.07;
        }
        // Escapers head for the exit.
        if (!plan.analysis().exitHexes().isEmpty()
                && plan.roleOf(unit.id()) == Plan.Role.ESCORT) {
            Hex exit = plan.analysis().exitHexes().get(0);
            pre += 0.30 * (HexGrid.distance(unit.hex(), exit)
                    - HexGrid.distance(dest, exit));
            if (dest.equals(exit)) pre += 0.8;
        }
        // Wounded units prefer safety / leader hexes (rally next turn).
        if (unit.mp() == 1) {
            pre += 0.08 * Math.min(nearestAfter, 4);
            boolean leaderThere = state.aliveLeadersAt(dest).stream()
                    .anyMatch(l -> l.side().equals(unit.side()));
            if (leaderThere) pre += 0.15;
        }
        return pre;
    }

    private double leaderMovePrescore(GameState state, Leader leader, Hex dest,
                                      Plan plan) {
        long friendlyThere = state.aliveUnitsAt(dest).stream()
                .filter(u -> u.side().equals(leader.side())).count();
        long woundedThere = state.aliveUnitsAt(dest).stream()
                .filter(u -> u.side().equals(leader.side()) && u.mp() < u.startMp())
                .count();
        int nearestEnemy = nearestEnemyDistance(state, leader.side(), dest);
        double pre = 0.22 * Math.min(friendlyThere, 2) + 0.18 * woundedThere
                + 0.05 * Math.min(nearestEnemy, 4);
        if (friendlyThere == 0 && nearestEnemy > 3) pre -= 0.55; // alone, far away
        if (nearestEnemy <= 1) pre -= 0.45;
        if (leader.isArmyCommander()) {
            // Moving the AC forfeits CAP storage: only for real value.
            pre -= 0.16 * leader.rating();
            if (friendlyThere == 0) pre -= 0.8;
        }
        if (leader.name().equals(plan.analysis().protectedLeader())) {
            pre += 0.10 * Math.min(nearestEnemy, 5);
            if (nearestEnemy <= 2) pre -= 0.7;
        }
        return pre;
    }

    static int nearestEnemyDistance(GameState state, Side side, Hex hex) {
        int best = 9;
        for (Unit u : state.units()) {
            if (u.alive() && !u.side().equals(side)) {
                best = Math.min(best, HexGrid.distance(hex, u.hex()));
            }
        }
        return best;
    }

    private static double mean(double[] values) {
        double sum = 0;
        for (double v : values) sum += v;
        return values.length == 0 ? 0 : sum / values.length;
    }

    private static double stdDev(double[] values, double mean) {
        if (values.length < 2) return 0;
        double sum = 0;
        for (double v : values) sum += (v - mean) * (v - mean);
        return Math.sqrt(sum / values.length);
    }

    /** Candidate counts after pruning, for benchmark diagnostics. */
    public int candidateCount(GameState state, List<Command> legal, Side side,
                              Plan plan) {
        return generateCandidates(state, legal, side, plan, 44).size();
    }

}
