package com.roundshot.ai;

import com.roundshot.core.BaggageTrain;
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
import java.util.Set;
import java.util.HashSet;
import java.util.LinkedHashMap;

/**
 * Tactical CAP-spending layer for the search-tier AI. It prunes the
 * enumerated commands to a candidate set, scores each candidate on copied
 * states with common-random-number dice samples through the real engine,
 * charges the plan's CAP shadow price, and picks the best. A turn needs
 * no opponent input: defender reactions, ambush, retreats and hit
 * allocation are engine rules sampled by the simulation dice, and the
 * only pending decisions resolved inside a simulation are the active
 * side's own. Exact reaction expectations price combat pruning and
 * finalist selection (ReactionPricing); the end-of-turn seize option is
 * priced exactly rather than sampled (InitiativePricing), in the root
 * scoring, the winner's-curse re-ranking and the continuation value
 * alike. The search tier raises the sample and candidate budgets and
 * uses fixed deterministic work tiers rather than wall-clock cutoffs. All simulation dice come from the AI's own seeded
 * stream, never the game RNG, so decisions are reproducible from the save.
 */
public final class SearchTactician {
    private final AiWeights weights;
    private final AiHints hints;
    private final SeededRng rng;
    private final boolean historicalPlan;
    private final boolean master;
    private Command pendingReducedAction;

    // A/B knobs (system properties; defaults are the validated behaviour,
    // see docs/AI_RESULTS.md 2026-12-15): rs.deadline, rs.deadlineFloorMs,
    // rs.extraActs, rs.capPrelude, rs.correctedBlend, rs.reactionEval
    // (the last now means: evaluate the active side's own pending options
    // in continuation rollouts instead of taking the first; the name is
    // kept so old A/B commands still mean the nearest thing).
    static boolean cfg(String name, boolean def) {
        String v = System.getProperty(name);
        return v == null ? def : v.equals("1") || v.equalsIgnoreCase("true");
    }
    static int cfgInt(String name, int def) {
        String v = System.getProperty(name);
        if (v == null) return def;
        try { return Integer.parseInt(v); } catch (NumberFormatException e) { return def; }
    }
    private long deadlineNanos;
    private boolean pastDeadline() {
        return deadlineNanos != 0 && System.nanoTime() > deadlineNanos;
    }
    /** Arms the safety deadline for pending decisions too. */
    public void startDeadline(long budgetMillis) {
        if (cfg("rs.deadline", true)) {
            deadlineNanos = System.nanoTime()
                    + Math.max(Math.max(30, budgetMillis), cfgInt("rs.deadlineFloorMs", 1000)) * 1_000_000L;
        }
    }
    public void clearDeadline() { deadlineNanos = 0; }
    private long deadlineEpochMillis() {
        return deadlineNanos == 0 ? Long.MAX_VALUE
                : System.currentTimeMillis()
                        + Math.max(0, (deadlineNanos - System.nanoTime()) / 1_000_000);
    }

    /** Drops a remembered CAP-reduction follow-through (undo/load/new state). */
    public void clearPendingReducedAction() { pendingReducedAction = null; }

    private double eval(GameState state, Side side, Plan plan) {
        return Evaluator.evaluate(state, side, plan, weights);
    }

    public SearchTactician(AiWeights weights, AiHints hints, SeededRng rng) {
        this(weights, hints, rng, true);
    }

    public SearchTactician(AiWeights weights, AiHints hints, SeededRng rng,
                     boolean historicalPlan) {
        this(weights, hints, rng, historicalPlan, false);
    }

    public SearchTactician(AiWeights weights, AiHints hints, SeededRng rng,
                     boolean historicalPlan, boolean master) {
        this.weights = weights;
        this.hints = hints;
        this.rng = rng;
        this.historicalPlan = historicalPlan;
        this.master = master;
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
     * Strong tier: deterministic budgeted evaluation. Every candidate gets a
     * screened Monte Carlo value, then the best finalists are re-evaluated
     * with the full sample count (common random numbers across candidates).
     * Work tiers are keyed on the budget value, never wall-clock time, so a
     * seed + budget reproduces the same command stream on any machine.
     */
    public Command chooseSearch(GameState state, List<Command> legal, Side side,
                                Plan plan, long budgetMillis) {
        // Follow through on a CAP-reduction declaration made on the previous
        // decision: declare cheaply, then take the action that was priced.
        if (pendingReducedAction != null) {
            Command intended = pendingReducedAction;
            pendingReducedAction = null;
            if (legal.contains(intended)) return intended;
        }
        long previousDeadline = deadlineNanos;
        if (cfg("rs.deadline", true)) {
            // Safety stop only: deterministic work tiers normally finish
            // far inside the budget; the cap (budget, at least 1 s so the
            // nominal 250 ms bench tier is not truncated in normal play)
            // cuts the rare tail of nested pending chains. Determinism
            // is lost only when the cap actually fires.
            deadlineNanos = System.nanoTime()
                    + Math.max(Math.max(30, budgetMillis), cfgInt("rs.deadlineFloorMs", 1000)) * 1_000_000L;
        }
        try {
        // Master is more deterministic work, not just a larger deadline:
        // above 1.5 s the ordinary tiers stop growing.
        int greedySamples = master ? 60 : budgetMillis >= 1500 ? 28 : budgetMillis >= 600 ? 24 : 20;
        int greedyCap = master ? 70 : budgetMillis >= 1500 ? 46 : budgetMillis >= 600 ? 44 : 40;
        List<Scored> scored = scoreAll(state, legal, side, plan,
                greedySamples, greedyCap, deadlineEpochMillis());
        if (scored.isEmpty()) return legal.get(0);
        // 1) Winner's-curse correction: re-rank the top finalists on a fresh
        //    independent sample batch.
        Map<Command, Double> corrected = reevaluate(state, legal, side, plan, scored);
        Command best = scored.get(0).candidate().command();
        double bestCorrected = -1e18;
        for (Map.Entry<Command, Double> e : corrected.entrySet()) {
            if (e.getValue() > bestCorrected) {
                bestCorrected = e.getValue(); best = e.getKey();
            }
        }
        // 2) Blend an end-of-own-turn continuation value for the top roots.
        if (legal.size() > 2 && state.capAvailable() > 0 && !pastDeadline()) {
            Map<Command, Double> follow = master
                    ? followTurnValues(state, legal, side, plan, scored,
                            8, 8, 4, 16, cfgInt("rs.extraActs", 1))
                    : followTurnValues(state, legal, side, plan, scored,
                            4, 4, 2, 8, cfgInt("rs.extraActs", 1));
            if (!follow.isEmpty()) {
                double fMean = follow.values().stream()
                        .mapToDouble(Double::doubleValue).average().orElse(0.0);
                double bestScore = -1e18;
                for (Scored sc : scored) {
                    Double f = follow.get(sc.candidate().command());
                    double base = cfg("rs.correctedBlend", true)
                            ? corrected.getOrDefault(sc.candidate().command(), sc.score())
                            : sc.score();
                    double v = base + (f == null ? 0.0 : 0.3 * (f - fMean));
                    if (v > bestScore) { bestScore = v; best = sc.candidate().command(); }
                }
            }
        }
        // 3) CAP reduction is free but must be declared before the unit acts.
        //    scoreAll prices eligible actions as declaration+action, so when
        //    the winner used that reduction, return the declaration now and
        //    execute the intended action on the next decision.
        int uid = unitIdOf(best);
        if (uid >= 0 && !(best instanceof Command.EndTurn)) {
            Command declare = new Command.UseCapReduction(uid);
            if (legal.contains(declare)
                    && new Engine(state, new SeededRng(1)).capCost(best) > 0) {
                pendingReducedAction = best;
                return declare;
            }
        }
        return best;
        } finally {
            deadlineNanos = previousDeadline;
        }
    }

    private static int unitIdOf(Command c) {
        if (c instanceof Command.MoveUnit x) return x.unitId();
        if (c instanceof Command.Fire x) return x.unitId();
        if (c instanceof Command.Skirmish x) return x.unitId();
        if (c instanceof Command.CloseCombat x) return x.unitId();
        if (c instanceof Command.Charge x) return x.unitId();
        if (c instanceof Command.EscapeUnit x) return x.unitId();
        return -1;
    }

    private List<Scored> selectRoots(List<Scored> greedy, int rootCount) {
        List<Scored> roots = new ArrayList<>();
        for (Scored sc : greedy) {
            if (roots.size() >= rootCount) break;
            roots.add(sc);
        }
        // Both ends of turn, plain and seize attempt, so the continuation
        // value compares the attempt against ending plainly and against
        // spending the CAP, instead of whichever happened to rank first.
        for (Scored sc : greedy) {
            if (sc.candidate().command() instanceof Command.EndTurn
                    && !roots.contains(sc)) roots.add(sc);
        }
        return roots;
    }

    private boolean evaluatingPending;

    /**
     * One-sample evaluated choice among the active side's own pending
     * options, with the same dice seed for every option (common random
     * numbers, as in the main scoring).
     */
    private int evaluatePendingOptions(Engine engine, PendingDecision p,
                                        Plan plan, long seed) {
        Side decider = p.decidingSide();
        Plan dp = decider.equals(plan.side()) ? plan : planFor(engine.state(), decider);
        int best = 0;
        double bestScore = -1e18;
        evaluatingPending = true;
        try {
            for (int option = 0; option < p.options().size(); option++) {
                GameState copy = engine.state().copyForSimulation();
                Engine sim = new Engine(copy, new SeededRng(seed));
                try {
                    sim.submit(new Command.ResolveDecision(option));
                } catch (RuntimeException e) {
                    continue;
                }
                resolvePendingHeuristic(sim, decider, plan, seed + 7, 2);
                double score = eval(sim.state(), decider, dp);
                if (score > bestScore) { bestScore = score; best = option; }
            }
        } finally {
            evaluatingPending = false;
        }
        return best;
    }

    /**
     * Cheap pending policy for continuation rollouts (no recursive
     * search): the active side's own re-aim, advance or Army Commander
     * replacement, evaluated one sample per option, or the first option
     * when that is switched off. There is no defender policy to apply --
     * reactions, retreat destinations, hit allocation and ambush are
     * engine rules the rollout dice have already settled.
     */
    private void resolvePendingHeuristic(Engine engine, Side perspective, Plan plan,
                                         long seed, int salt) {
        int guard = 0;
        while (engine.state().pending() != null && guard++ < 12) {
            PendingDecision p = engine.state().pending();
            int choice = 0;
            if (p.options().size() > 1 && cfg("rs.reactionEval", true)
                    && !evaluatingPending && !pastDeadline()) {
                choice = evaluatePendingOptions(engine, p, plan, seed + guard * 31L);
            }
            try {
                engine.submit(new Command.ResolveDecision(choice));
            } catch (RuntimeException e) {
                try { engine.submit(new Command.ResolveDecision(0)); }
                catch (RuntimeException ignored) { return; }
            }
        }
    }

    /**
     * Winner's-curse correction: the top finalists were selected using one
     * sample batch, so the maximum is biased toward lucky high-variance
     * candidates. Re-score the top few with a fresh independent batch of
     * common random numbers and pick the best of that unbiased comparison.
     */
    private Map<Command, Double> reevaluate(GameState state, List<Command> legal,
                                         Side side, Plan plan, List<Scored> scored) {
        Map<Command, Double> out = new HashMap<>();
        int k = Math.min(master ? 6 : 3, scored.size());
        if (k <= 1) {
            if (k == 1) out.put(scored.get(0).candidate().command(), scored.get(0).score());
            return out;
        }
        Set<Integer> reducible = new HashSet<>();
        for (Command c : legal) {
            if (c instanceof Command.UseCapReduction u) reducible.add(u.unitId());
        }
        double baseEval = eval(state, side, plan);
        int samples = master ? 40 : 20;
        long[] seeds = sampleSeeds(samples);
        double varianceK = varianceCoefficient(plan);
        InitiativePricing initiative = new InitiativePricing(state, side, plan, weights);
        for (int i = 0; i < k; i++) {
            if (pastDeadline() && !out.isEmpty()) break;
            Candidate c = scored.get(i).candidate();
            Command prelude = preludeFor(c, reducible);
            Candidate priced = priced(c, prelude);
            double[] evals = InitiativePricing.isBaselineEndTurn(state, c.command())
                    ? InitiativePricing.baselineEvals(seeds.length, baseEval)
                    : simulateEvals(state, prelude,
                            InitiativePricing.simulationCommand(c.command()), side,
                            plan, seeds, 0);
            double mean = mean(evals);
            double sd = stdDev(evals, mean);
            double score = (mean - baseEval) - plan.lambda() * priced.capCost()
                    + varianceK * sd + 0.0005 * priced.prescore()
                    + initiative.adjustment(c.command(), priced.capCost())
                    - plan.avoidAttackPenalty(c.command());
            out.put(c.command(), score);
        }
        return out;
    }

    /** Compares two candidate commands with fresh common-random samples. */
    public Command chooseBetween(GameState state, List<Command> legal, Side side,
                                 Plan plan, int samples, Command a, Command b) {
        if (a.equals(b) || !legal.contains(a) || !legal.contains(b)) {
            return legal.contains(a) ? a : b;
        }
        Set<Integer> reducible = new HashSet<>();
        for (Command c : legal) {
            if (c instanceof Command.UseCapReduction u) reducible.add(u.unitId());
        }
        long[] seeds = sampleSeeds(samples);
        double baseEval = eval(state, side, plan);
        double varianceK = varianceCoefficient(plan);
        InitiativePricing initiative = new InitiativePricing(state, side, plan, weights);
        Command best = a;
        double bestScore = -1e18;
        for (Command cmd : new Command[]{a, b}) {
            // EndTurn at cap cost 0, as in candidate scoring: the seize
            // CAP is priced by InitiativePricing, not by lambda.
            int cost = cmd instanceof Command.EndTurn ? 0
                    : new Engine(state, new SeededRng(1)).capCost(cmd);
            Candidate tmp = new Candidate(cmd, cost, 0.0, false);
            Command prelude = preludeFor(tmp, reducible);
            Candidate priced = priced(tmp, prelude);
            double[] evals = InitiativePricing.isBaselineEndTurn(state, cmd)
                    ? InitiativePricing.baselineEvals(seeds.length, baseEval)
                    : simulateEvals(state, prelude,
                            InitiativePricing.simulationCommand(cmd), side, plan,
                            seeds, 0);
            double mean = mean(evals);
            double sd = stdDev(evals, mean);
            double score = (mean - baseEval) - plan.lambda() * priced.capCost()
                    + varianceK * sd
                    + initiative.adjustment(cmd, priced.capCost())
                    - plan.avoidAttackPenalty(cmd);
            if (score > bestScore) { bestScore = score; best = cmd; }
        }
        return best;
    }

    /**
     * End-of-own-turn continuation value: apply the root action, let the
     * current policy play a bounded number of extra own activations, close
     * the turn through the engine (so storage/turn state are real), and
     * evaluate at the consistent opponent-turn boundary. CAP actually spent
     * on our turn is priced at lambda. Unused CAP has no terminal value
     * except the seize option: a root or continuation that ends the turn
     * with an attempt collects its exact expectation (simulated as the
     * plain end of turn, never sampled in four rollouts), a turn closed
     * by the bound with 1 CAP still in hand collects the reserve value
     * re-priced on the board it reached, and a turn that spent the last
     * CAP collects neither. CAP spent is measured before the turn closes,
     * so a continuation that ends the turn itself is charged for what it
     * spent just as one closed by the bound is.
     */
    private Map<Command, Double> followTurnValues(GameState state, List<Command> legal,
                                                  Side side, Plan plan,
                                                  List<Scored> greedy, int rootCount,
                                                  int samples, int innerSamples,
                                                  int innerCap, int extraActs) {
        List<Scored> roots = selectRoots(greedy, rootCount);
        Set<Integer> rootReducible = new HashSet<>();
        for (Command c : legal) {
            if (c instanceof Command.UseCapReduction u) rootReducible.add(u.unitId());
        }
        InitiativePricing initiative = new InitiativePricing(state, side, plan, weights);
        long seedBase = rng.state() ^ (state.turn() * 0x9E3779B97F4A7C15L);
        double[] sums = new double[roots.size()];
        int[] counts = new int[roots.size()];
        for (int s = 0; s < samples; s++) {
            long seed = seedBase + s * 104729L;
            for (int r = 0; r < roots.size(); r++) {
                if (pastDeadline() && counts[r] > 0) continue;
                Scored sc = roots.get(r);
                Command root = sc.candidate().command();
                GameState copy = state.copyForSimulation();
                Engine engine = new Engine(copy, new SeededRng(seed));
                int capStart = engine.state().capAvailable();
                // Own CAP left when the turn closed, and the seize value
                // collected at that close; null while the turn is open.
                Integer capAtClose = null;
                double seizeValue = 0.0;
                try {
                    if (cfg("rs.capPrelude", true)) {
                        Command prelude = preludeFor(sc.candidate(), rootReducible);
                        if (prelude != null) engine.submit(prelude);
                    }
                    if (root instanceof Command.EndTurn) {
                        capAtClose = engine.state().capAvailable();
                        seizeValue = initiative.adjustment(root, 0);
                    }
                    engine.submit(InitiativePricing.simulationCommand(root));
                } catch (RuntimeException e) {
                    continue;
                }
                resolvePendingHeuristic(engine, side, plan, seed + 3, 0);
                for (int e = 0; e < extraActs
                        && engine.state().phase() == GameState.Phase.ACTIVATION
                        && engine.state().activeSide().equals(side)
                        && engine.state().capAvailable() > 0; e++) {
                    List<Command> legalNow = engine.legalCommands();
                    if (legalNow.isEmpty()) break;
                    List<Scored> follow = scoreAll(engine.state(), legalNow, side, plan,
                            innerSamples, innerCap, deadlineEpochMillis(),
                            new SeededRng(seed ^ ((e + 1) * 0x2545F4914F6CDD1DL)));
                    if (follow.isEmpty()) break;
                    Command next = follow.get(0).candidate().command();
                    try {
                        if (cfg("rs.capPrelude", true)) {
                            Set<Integer> reducible = new HashSet<>();
                            for (Command c : legalNow) {
                                if (c instanceof Command.UseCapReduction u) {
                                    reducible.add(u.unitId());
                                }
                            }
                            Command prelude = preludeFor(
                                    follow.get(0).candidate(), reducible);
                            if (prelude != null) engine.submit(prelude);
                        }
                        if (next instanceof Command.EndTurn) {
                            capAtClose = engine.state().capAvailable();
                            seizeValue = new InitiativePricing(engine.state(), side,
                                    plan, weights).adjustment(next, 0);
                        }
                        engine.submit(InitiativePricing.simulationCommand(next));
                    } catch (RuntimeException ex) {
                        break;
                    }
                    resolvePendingHeuristic(engine, side, plan, seed + 13 + e, 1);
                    if (next instanceof Command.EndTurn) break;
                }
                if (capAtClose == null
                        && engine.state().phase() == GameState.Phase.ACTIVATION
                        && engine.state().activeSide().equals(side)) {
                    capAtClose = engine.state().capAvailable();
                    seizeValue = new InitiativePricing(engine.state(), side, plan,
                            weights).reserveValue();
                    try {
                        engine.submit(new Command.EndTurn());
                    } catch (RuntimeException ignored) { }
                    resolvePendingHeuristic(engine, side, plan, seed + 29, 2);
                }
                double ownSpent = capAtClose == null ? 0
                        : Math.max(0, capStart - capAtClose);
                sums[r] += eval(engine.state(), side, plan)
                        - plan.lambda() * ownSpent + seizeValue;
                counts[r]++;
            }
        }
        Map<Command, Double> values = new HashMap<>();
        for (int r = 0; r < roots.size(); r++) {
            if (counts[r] > 0) values.put(roots.get(r).candidate().command(),
                    sums[r] / counts[r]);
        }
        return values;
    }

    // ------------------------------------------------------------- scoring

    /**
     * Scores pruned candidates, best first. Score =
     * (expected eval after - eval now) - lambda * CAP cost
     * + variance term (desperation seeks variance, ahead/defending avoids)
     * + the seize option the candidate collects or leaves behind
     * (InitiativePricing: a non-terminal end of turn is the zero baseline
     * plus the attempt's exact expectation, never a sampled roll, and an
     * activation that spends the last CAP -- after any folded CAP
     * reduction -- loses the reserve).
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
        Set<Integer> reducible = new HashSet<>();
        for (Command c : legal) {
            if (c instanceof Command.UseCapReduction u) reducible.add(u.unitId());
        }
        double baseEval = eval(state, side, plan);
        long[] sampleSeeds = sampleSeeds(samples, sampleRng);
        double varianceK = varianceCoefficient(plan);
        InitiativePricing initiative = new InitiativePricing(state, side, plan, weights);
        // Two stages: cheap screen of every candidate, then full samples
        // only for the finalists. Common random numbers within each stage.
        List<Scored> screened = new ArrayList<>();
        for (Candidate candidate : candidates) {
            Command prelude = preludeFor(candidate, reducible);
            Candidate priced = priced(candidate, prelude);
            int n = candidate.combat() ? Math.min(master ? 8 : 4, samples) : (master ? 4 : 2);
            long[] seeds = java.util.Arrays.copyOf(sampleSeeds,
                    Math.min(n, sampleSeeds.length));
            double[] evals = InitiativePricing.isBaselineEndTurn(state,
                            candidate.command())
                    ? InitiativePricing.baselineEvals(seeds.length, baseEval)
                    : simulateEvals(state, prelude,
                            InitiativePricing.simulationCommand(candidate.command()),
                            side, plan, seeds, 0);
            double mean = mean(evals);
            double sd = stdDev(evals, mean);
            double score = (mean - baseEval) - plan.lambda() * priced.capCost()
                    + varianceK * sd + 0.0005 * priced.prescore()
                    + initiative.adjustment(candidate.command(), priced.capCost())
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
        int finalists = Math.min(master ? 16 : 10, screened.size());
        // The best attacks by exact reaction expectation are finalists
        // however their few screen samples fell (see ReactionPricing).
        Set<Command> exactCombat = screened.stream()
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
            Command prelude = preludeFor(candidate, reducible);
            Candidate priced = priced(candidate, prelude);
            int n = candidate.combat()
                            || candidate.command() instanceof Command.Rally ? samples
                    : candidate.command() instanceof Command.MoveUnit ? (master ? 10 : 5) : (master ? 6 : 3);
            long[] seeds = java.util.Arrays.copyOf(sampleSeeds,
                    Math.min(n, sampleSeeds.length));
            double[] evals = InitiativePricing.isBaselineEndTurn(state,
                            candidate.command())
                    ? InitiativePricing.baselineEvals(seeds.length, baseEval)
                    : simulateEvals(state, prelude,
                            InitiativePricing.simulationCommand(candidate.command()),
                            side, plan, seeds, 0);
            double mean = mean(evals);
            double sd = stdDev(evals, mean);
            double score = (mean - baseEval) - plan.lambda() * priced.capCost()
                    + varianceK * sd + 0.0005 * priced.prescore()
                    + initiative.adjustment(candidate.command(), priced.capCost())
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

    /** Prelude declaration for an eligible unit action, or null. */
    private static Command preludeFor(Candidate candidate, Set<Integer> reducible) {
        if (candidate.capCost() <= 0) return null;
        int uid = unitIdOf(candidate.command());
        if (uid < 0 || !reducible.contains(uid)) return null;
        return new Command.UseCapReduction(uid);
    }

    /** Candidate with CAP cost after its prelude declaration, if any. */
    private static Candidate priced(Candidate c, Command prelude) {
        if (prelude == null) return c;
        return new Candidate(c.command(), Math.max(0, c.capCost() - 1),
                c.prescore(), c.combat());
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
        return simulateEvals(state, null, command, side, plan, seeds, depth);
    }

    double[] simulateEvals(GameState state, Command prelude, Command command,
                           Side side, Plan plan, long[] seeds, int depth) {
        double[] evals = new double[seeds.length];
        for (int i = 0; i < seeds.length; i++) {
            if (i > 0 && pastDeadline()) {
                double m = 0;
                for (int j = 0; j < i; j++) m += evals[j];
                m /= i;
                for (int j = i; j < seeds.length; j++) evals[j] = m;
                break;
            }
            GameState copy = state.copyForSimulation();
            Engine engine = new Engine(copy, new SeededRng(seeds[i]));
            try {
                if (prelude != null) engine.submit(prelude);
                engine.submit(command);
            } catch (RuntimeException e) {
                evals[i] = eval(state, side, plan) - 5.0;
                continue;
            }
            resolvePendingInSimulation(engine, side, plan, seeds[i] + 17L, depth);
            evals[i] = eval(engine.state(), side, plan);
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
        while (engine.state().pending() != null && guard++ < 16) {
            if (depth >= 3 || pastDeadline()) {
                resolvePendingShallow(engine, perspective, plan, seed + guard * 53L);
                continue;
            }
            PendingDecision pending = engine.state().pending();
            Side decider = pending.decidingSide();
            int option = choosePendingOption(engine.state(), decider,
                    decider.equals(perspective) ? plan : planFor(engine.state(), decider),
                    depth == 0 ? 2 : 1, seed + guard * 131L, depth + 1);
            try {
                engine.submit(new Command.ResolveDecision(option));
            } catch (RuntimeException e) {
                try {
                    engine.submit(new Command.ResolveDecision(0));
                } catch (RuntimeException ignored) {
                    return;
                }
            }
        }
    }

    /**
     * Last-resort pending resolution once nested search is exhausted:
     * evaluate each option after one common-random-number sample with no
     * further simulation, then submit the best for the decider.
     */
    private void resolvePendingShallow(Engine engine, Side perspective, Plan plan,
                                       long seed) {
        int guard = 0;
        while (engine.state().pending() != null && guard++ < 8) {
            PendingDecision pending = engine.state().pending();
            int options = pending.options().size();
            if (options <= 1) {
                try { engine.submit(new Command.ResolveDecision(0)); }
                catch (RuntimeException e) { return; }
                continue;
            }
            Side decider = pending.decidingSide();
            Plan dp = decider.equals(perspective) ? plan : planFor(engine.state(), decider);
            int best = 0;
            double bestScore = -1e18;
            for (int option = 0; option < options; option++) {
                GameState copy = engine.state().copyForSimulation();
                Engine sim = new Engine(copy, new SeededRng(seed + guard));
                try {
                    sim.submit(new Command.ResolveDecision(option));
                    int g2 = 0;
                    while (sim.state().pending() != null && g2++ < 4) {
                        sim.submit(new Command.ResolveDecision(0));
                    }
                    double score = eval(sim.state(), decider, dp);
                    if (score > bestScore) { bestScore = score; best = option; }
                } catch (RuntimeException ignored) {}
            }
            try { engine.submit(new Command.ResolveDecision(best)); }
            catch (RuntimeException e) {
                try { engine.submit(new Command.ResolveDecision(0)); }
                catch (RuntimeException ignored) { return; }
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
            if (option > 0 && pastDeadline()) break;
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

    /** State-local plan cache: never reuse a plan built for a different state. */
    private final Map<Long, Plan> rolloutPlans = new LinkedHashMap<>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, Plan> eldest) {
            return size() > 192;
        }
    };

    private Plan planFor(GameState state, Side side) {
        long h = 1469598103934665603L;
        h = (h ^ (side.name().hashCode() + 1)) * 1099511628211L;
        h = (h ^ state.turn()) * 1099511628211L;
        h = (h ^ Double.doubleToLongBits(state.totalVp(side))) * 1099511628211L;
        h = (h ^ Double.doubleToLongBits(state.totalVp(
                state.scenario().otherSide(side)))) * 1099511628211L;
        for (Unit u : state.units()) {
            h = (h ^ u.id()) * 1099511628211L;
            h = (h ^ (u.alive() ? 1 : 0)) * 1099511628211L;
            if (u.alive()) {
                h = (h ^ u.hex().hashCode()) * 1099511628211L;
                h = (h ^ u.mp()) * 1099511628211L;
            }
        }
        for (Leader l : state.leaders()) {
            h = (h ^ (l.id() + 1000)) * 1099511628211L;
            h = (h ^ (l.alive() ? 1 : 0)) * 1099511628211L;
            if (l.alive()) h = (h ^ l.hex().hashCode()) * 1099511628211L;
        }
        for (BaggageTrain b : state.baggage()) {
            h = (h ^ (b.id() + 2000)) * 1099511628211L;
            h = (h ^ (b.alive() ? 1 : 0)) * 1099511628211L;
            if (b.alive()) h = (h ^ b.hex().hashCode()) * 1099511628211L;
        }
        Plan cached = rolloutPlans.get(h);
        if (cached != null && cached.side().equals(side)) return cached;
        Plan built = Plan.build(state, side, weights,
                hints.forSide(state.scenario().name(), side).withoutPhases());
        rolloutPlans.put(h, built);
        return built;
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
            } else if (command instanceof Command.UseCapReduction) {
                // Folded into eligible unit actions by scoreAll/chooseSearch.
                continue;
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
