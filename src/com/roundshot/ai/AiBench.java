package com.roundshot.ai;

import com.roundshot.core.Command;
import com.roundshot.core.Engine;
import com.roundshot.core.GameState;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.SeededRng;
import com.roundshot.core.Side;
import com.roundshot.data.DataLoader;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * AI benchmark harness (docs/AI_PLAN.md section 11): headless matchups
 * across scenarios x sides x seeds, in parallel, reporting win/draw/loss,
 * VP margin and decision times per scenario and pooled, with Wilson
 * confidence intervals. Tuning and validation seed ranges must be
 * disjoint: weights are selected on tuning seeds, reported on validation
 * seeds (recorded in docs/AI_RESULTS.md).
 *
 * <p>Usage: {@code AiBench [dataDir] --a normal --b random --seeds 20
 * --seed-base 1000 [--scenarios Kalisz] [--budget-ms 250]
 * [--weights file] [--threads 4] [--no-hints]
 * [--hints-a dir|none] [--hints-b dir|none]}
 * Kinds: {@code random}, {@code greedy} (no-plan ablation), {@code normal},
 * {@code hard}/{@code search} (new search-tier AI), {@code oldhard}
 * (frozen legacy Hard for A/B testing; exact threat is forced off for it,
 * whatever the weights say, so the control keeps the distance proxy),
 * {@code master} (experimental wider-work Hard). Each seed plays both side assignments, so
 * games = seeds x 2 x scenarios. Results are from kind A's perspective.
 */
public final class AiBench {
    private AiBench() {}

    public enum Kind { RANDOM, GREEDY, NORMAL, HARD, MASTER, OLD_HARD }

    public record GameResult(String scenario, Side aSide, long seed, int outcome,
                             double vpMargin, int turns, int commands,
                             List<Long> aDecisionMillis,
                             List<Long> bDecisionMillis,
                             int aPhasesCompleted, int aPhasesAbandoned) {}
    // outcome: 1 = A wins, 0 = draw/both-lose, -1 = B wins

    public static void main(String[] args) throws Exception {
        Path dataDir = Path.of("data");
        Kind kindA = Kind.NORMAL, kindB = Kind.RANDOM;
        int seeds = 10;
        long seedBase = 1000;
        int budgetMillis = 250;
        int threads = Math.max(1, Runtime.getRuntime().availableProcessors() - 1);
        AiWeights weights = AiWeights.defaults();
        AiWeights weightsA = null, weightsB = null;
        List<String> scenarioFilter = null;
        boolean useHints = true;
        boolean historicalA = true, historicalB = true;
        String hintsADir = null, hintsBDir = null;
        String csvPath = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--a" -> kindA = parseKind(args[++i]);
                case "--b" -> kindB = parseKind(args[++i]);
                case "--seeds" -> seeds = Integer.parseInt(args[++i]);
                case "--seed-base" -> seedBase = Long.parseLong(args[++i]);
                case "--budget-ms" -> budgetMillis = Integer.parseInt(args[++i]);
                case "--threads" -> threads = Integer.parseInt(args[++i]);
                case "--weights" -> weights = AiWeights.load(Path.of(args[++i]));
                case "--weights-a" -> weightsA = AiWeights.load(Path.of(args[++i]));
                case "--weights-b" -> weightsB = AiWeights.load(Path.of(args[++i]));
                case "--scenarios" -> scenarioFilter = List.of(args[++i].split(","));
                case "--no-hints" -> useHints = false;
                case "--hints-a" -> hintsADir = args[++i];
                case "--hints-b" -> hintsBDir = args[++i];
                case "--historical-a" -> historicalA = parseOnOff(args[++i]);
                case "--historical-b" -> historicalB = parseOnOff(args[++i]);
                case "--csv" -> csvPath = args[++i];
                default -> {
                    if (args[i].startsWith("--")) {
                        throw new IllegalArgumentException("Unknown option: " + args[i]);
                    }
                    dataDir = Path.of(args[i]);
                }
            }
        }
        DataLoader.LoadedData data = DataLoader.loadAll(dataDir);
        AiHints hints = useHints ? AiHints.load(dataDir.resolve("ai-hints"))
                : AiHints.none();
        AiHints hintsA = hintsADir == null ? hints
                : hintsADir.equals("none") ? AiHints.none()
                : AiHints.load(Path.of(hintsADir));
        AiHints hintsB = hintsBDir == null ? hints
                : hintsBDir.equals("none") ? AiHints.none()
                : AiHints.load(Path.of(hintsBDir));
        List<ScenarioDef> scenarios = data.scenarios();
        if (scenarioFilter != null) {
            List<String> filter = scenarioFilter;
            scenarios = scenarios.stream()
                    .filter(s -> filter.stream().anyMatch(f ->
                            AiHints.normalize(f).equals(AiHints.normalize(s.name()))))
                    .toList();
        }
        // Embedded plan sections win over the .hints file for their
        // scenario. An explicit --hints-a/--hints-b directory (or "none")
        // stays fully in charge of that seat: it is an experiment
        // override, so the embedded plan does not leak into it.
        for (ScenarioDef s : scenarios) {
            if (s.planLines().isEmpty()) continue;
            if (useHints) hints = hints.withEmbeddedPlan(s.name(), s.planLines());
            if (hintsADir == null) hintsA = hintsA.withEmbeddedPlan(s.name(), s.planLines());
            if (hintsBDir == null) hintsB = hintsB.withEmbeddedPlan(s.name(), s.planLines());
        }
        System.out.printf("ai-bench A=%s B=%s seeds=%d seedBase=%d budgetMs=%d "
                        + "scenarios=%d hints=%s threads=%d%n",
                kindA, kindB, seeds, seedBase, budgetMillis, scenarios.size(),
                useHints, threads);
        if (!hints.warnings().isEmpty()) {
            System.out.println("hints warnings: " + hints.warnings());
        }
        long started = System.nanoTime();
        List<GameResult> results = runMatchup(data, scenarios, kindA, kindB,
                seeds, seedBase, budgetMillis,
                weightsA != null ? weightsA : weights,
                weightsB != null ? weightsB : weights, hintsA, hintsB,
                historicalA, historicalB, threads);
        double seconds = (System.nanoTime() - started) / 1e9;
        report(results, kindA, kindB, seconds);
        if (csvPath != null) writeCsv(Path.of(csvPath), results, kindA, kindB);
    }

    private static void writeCsv(Path path, List<GameResult> results,
                                 Kind kindA, Kind kindB) throws Exception {
        if (path.getParent() != null) java.nio.file.Files.createDirectories(path.getParent());
        StringBuilder sb = new StringBuilder();
        sb.append("scenario,aSide,seed,outcome,vpMargin,turns,commands,"
                + "aMeanMs,bMeanMs,aGamesKind,bGamesKind\n");
        for (GameResult r : results) {
            sb.append(r.scenario()).append(',').append(r.aSide().name()).append(',')
              .append(r.seed()).append(',').append(r.outcome()).append(',')
              .append(String.format(java.util.Locale.ROOT, "%.3f", r.vpMargin())).append(',')
              .append(r.turns()).append(',').append(r.commands()).append(',')
              .append(String.format(java.util.Locale.ROOT, "%.1f", mean(r.aDecisionMillis()))).append(',')
              .append(String.format(java.util.Locale.ROOT, "%.1f", mean(r.bDecisionMillis()))).append(',')
              .append(kindA).append(',').append(kindB).append('\n');
        }
        java.nio.file.Files.writeString(path, sb.toString());
    }

    private static boolean parseOnOff(String text) {
        return switch (text.toLowerCase()) {
            case "on", "true", "yes" -> true;
            case "off", "false", "no" -> false;
            default -> throw new IllegalArgumentException(
                    "Expected on/off: " + text);
        };
    }

    private static Kind parseKind(String text) {
        return switch (text.toLowerCase()) {
            case "random" -> Kind.RANDOM;
            case "greedy" -> Kind.GREEDY;
            case "normal" -> Kind.NORMAL;
            case "hard", "search" -> Kind.HARD;
            case "master" -> Kind.MASTER;
            case "oldhard", "old-hard", "legacy-hard" -> Kind.OLD_HARD;
            default -> throw new IllegalArgumentException("Unknown AI kind: " + text);
        };
    }

    public static AiPlayer makePlayer(Kind kind, Side side, long aiSeed,
                                      AiWeights weights, AiHints hints) {
        return makePlayer(kind, side, aiSeed, weights, hints, true);
    }

    /**
     * Weights a kind actually plays with. OLD_HARD is the frozen control:
     * exact threat postdates it, so both knobs are forced to 0 here rather
     * than left to the defaults (0.8 since the held-out run) or a weights
     * file. Every other kind plays the weights as given.
     */
    public static AiWeights effectiveWeights(Kind kind, AiWeights weights) {
        return kind == Kind.OLD_HARD
                ? weights.withOverrides(Map.of("exactThreat", 0.0,
                        "exactThreatOwn", 0.0))
                : weights;
    }

    public static AiPlayer makePlayer(Kind kind, Side side, long aiSeed,
                                      AiWeights weights, AiHints hints,
                                      boolean historicalPlan) {
        weights = effectiveWeights(kind, weights);
        return switch (kind) {
            case RANDOM -> new RandomAi(side, aiSeed);
            case GREEDY -> RoundshotAi.noPlanGreedy(side, aiSeed, weights);
            case NORMAL -> new RoundshotAi(side, AiDifficulty.NORMAL, aiSeed, weights,
                    hints, historicalPlan);
            case HARD -> new SearchAi(side, AiDifficulty.HARD, aiSeed,
                    weights, hints, historicalPlan);
            case MASTER -> new SearchAi(side, AiDifficulty.MASTER, aiSeed,
                    weights, hints, historicalPlan);
            case OLD_HARD -> new RoundshotAi(side, AiDifficulty.HARD, aiSeed,
                    weights, hints, historicalPlan);
        };
    }

    public static List<GameResult> runMatchup(DataLoader.LoadedData data,
                                              List<ScenarioDef> scenarios,
                                              Kind kindA, Kind kindB, int seeds,
                                              long seedBase, int budgetMillis,
                                              AiWeights weights, AiHints hints,
                                              int threads) throws Exception {
        return runMatchup(data, scenarios, kindA, kindB, seeds, seedBase,
                budgetMillis, weights, weights, hints, hints, true, true,
                threads);
    }

    public static List<GameResult> runMatchup(DataLoader.LoadedData data,
                                              List<ScenarioDef> scenarios,
                                              Kind kindA, Kind kindB, int seeds,
                                              long seedBase, int budgetMillis,
                                              AiWeights weightsA, AiWeights weightsB,
                                              AiHints hintsA, AiHints hintsB,
                                              int threads) throws Exception {
        return runMatchup(data, scenarios, kindA, kindB, seeds, seedBase,
                budgetMillis, weightsA, weightsB, hintsA, hintsB, true, true,
                threads);
    }

    public static List<GameResult> runMatchup(DataLoader.LoadedData data,
                                              List<ScenarioDef> scenarios,
                                              Kind kindA, Kind kindB, int seeds,
                                              long seedBase, int budgetMillis,
                                              AiWeights weightsA, AiWeights weightsB,
                                              AiHints hintsA, AiHints hintsB,
                                              boolean historicalA,
                                              boolean historicalB,
                                              int threads) throws Exception {
        List<Callable<GameResult>> tasks = new ArrayList<>();
        for (ScenarioDef scenario : scenarios) {
            for (int i = 0; i < seeds; i++) {
                long seed = seedBase + i;
                for (int swap = 0; swap < 2; swap++) {
                    Side aSide = scenario.sides().get(swap);
                    tasks.add(() -> playGame(data, scenario, aSide, kindA, kindB,
                            seed, budgetMillis, weightsA, weightsB, hintsA, hintsB,
                            historicalA, historicalB));
                }
            }
        }
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, threads));
        try {
            List<Future<GameResult>> futures = pool.invokeAll(tasks);
            List<GameResult> results = new ArrayList<>();
            for (Future<GameResult> future : futures) results.add(future.get());
            return results;
        } finally {
            pool.shutdown();
        }
    }

    /** One full game; asserts AI legality (chosen command must be legal). */
    public static GameResult playGame(DataLoader.LoadedData data,
                                      ScenarioDef scenario, Side aSide,
                                      Kind kindA, Kind kindB, long seed,
                                      int budgetMillis, AiWeights weights,
                                      AiHints hints) {
        return playGame(data, scenario, aSide, kindA, kindB, seed,
                budgetMillis, weights, weights, hints, hints, true, true);
    }

    public static GameResult playGame(DataLoader.LoadedData data,
                                      ScenarioDef scenario, Side aSide,
                                      Kind kindA, Kind kindB, long seed,
                                      int budgetMillis, AiWeights weightsA,
                                      AiWeights weightsB, AiHints hintsA,
                                      AiHints hintsB) {
        return playGame(data, scenario, aSide, kindA, kindB, seed,
                budgetMillis, weightsA, weightsB, hintsA, hintsB, true, true);
    }

    public static GameResult playGame(DataLoader.LoadedData data,
                                      ScenarioDef scenario, Side aSide,
                                      Kind kindA, Kind kindB, long seed,
                                      int budgetMillis, AiWeights weightsA,
                                      AiWeights weightsB, AiHints hintsA,
                                      AiHints hintsB, boolean historicalA,
                                      boolean historicalB) {
        Side bSide = scenario.otherSide(aSide);
        Engine engine = new Engine(scenario, data.charts(), new SeededRng(seed));
        Map<Side, AiPlayer> players = Map.of(
                aSide, makePlayer(kindA, aSide, seed ^ 0xA17EL, weightsA, hintsA,
                        historicalA),
                bSide, makePlayer(kindB, bSide, seed ^ 0xB17EL, weightsB, hintsB,
                        historicalB));
        List<Long> aTimes = new ArrayList<>();
        List<Long> bTimes = new ArrayList<>();
        int commands = 0;
        while (engine.state().phase() != GameState.Phase.GAME_OVER) {
            if (++commands > 10_000) {
                throw new IllegalStateException("Game did not terminate: "
                        + scenario.name() + " seed " + seed);
            }
            GameState state = engine.state();
            // No-input turn: a pending decision can only ever be the
            // active side's own, in the bench exactly as in the game.
            if (state.pending() != null
                    && !state.pending().decidingSide().equals(state.activeSide())) {
                throw new IllegalStateException("Opponent decision pending: "
                        + scenario.name() + " seed " + seed + " turn " + state.turn()
                        + " pending " + state.pending().description()
                        + " for " + state.pending().decidingSide()
                        + " during " + state.activeSide() + "'s turn");
            }
            Side decider = state.activeSide();
            List<Command> legal = engine.legalCommands();
            if (legal.isEmpty()) {
                throw new IllegalStateException("Deadlock: " + scenario.name()
                        + " seed " + seed + " turn " + state.turn());
            }
            AiPlayer player = players.get(decider);
            // Master always gets its 10 s deadline; the bench budget is
            // the other player's, so Master vs Hard is a tier comparison.
            Kind deciderKind = decider.equals(aSide) ? kindA : kindB;
            long budget = state.pending() != null ? Math.min(budgetMillis, 400)
                    : deciderKind == Kind.MASTER ? 10000 : budgetMillis;
            long t0 = System.nanoTime();
            Command choice = player.choose(state.copyForSimulation(), legal, budget);
            long millis = (System.nanoTime() - t0) / 1_000_000;
            (decider.equals(aSide) ? aTimes : bTimes).add(millis);
            if (!legal.contains(choice)) {
                throw new IllegalStateException("AI chose illegal command "
                        + choice + " in " + scenario.name() + " seed " + seed);
            }
            engine.submit(choice);
        }
        GameState end = engine.state();
        int outcome = aSide.equals(end.winner()) ? 1
                : bSide.equals(end.winner()) ? -1 : 0;
        double vpMargin = end.totalVp(aSide) - end.totalVp(bSide);
        int completed = 0, abandoned = 0;
        com.roundshot.ai.PhaseTracker tracker = null;
        if (players.get(aSide) instanceof RoundshotAi hm) tracker = hm.phaseTracker();
        else if (players.get(aSide) instanceof SearchAi sa) tracker = sa.phaseTracker();
        if (tracker != null) {
            completed = tracker.completedPhases().size();
            abandoned = tracker.abandonedPhases().size();
        }
        return new GameResult(scenario.name(), aSide, seed, outcome, vpMargin,
                end.turn(), commands, aTimes, bTimes, completed, abandoned);
    }

    private static void report(List<GameResult> results, Kind kindA, Kind kindB,
                               double seconds) {
        Map<String, List<GameResult>> byScenario = new TreeMap<>();
        for (GameResult r : results) {
            byScenario.computeIfAbsent(r.scenario(), k -> new ArrayList<>()).add(r);
        }
        for (Map.Entry<String, List<GameResult>> entry : byScenario.entrySet()) {
            printLine(entry.getKey(), entry.getValue());
            Map<String, List<GameResult>> bySide = new TreeMap<>();
            for (GameResult r : entry.getValue()) {
                bySide.computeIfAbsent(r.aSide().name(),
                        k -> new ArrayList<>()).add(r);
            }
            if (bySide.size() > 1) {
                bySide.forEach((side, rs) ->
                        printLine("  A=" + side, rs));
            }
        }
        printLine("POOLED " + kindA + " vs " + kindB, results);
        List<Long> aTimes = results.stream()
                .flatMap(r -> r.aDecisionMillis().stream()).sorted().toList();
        List<Long> bTimes = results.stream()
                .flatMap(r -> r.bDecisionMillis().stream()).sorted().toList();
        System.out.printf("decision ms A(%s): mean=%.1f p95=%d max=%d (n=%d)%n",
                kindA, mean(aTimes), percentile(aTimes, 95),
                aTimes.isEmpty() ? 0 : aTimes.get(aTimes.size() - 1), aTimes.size());
        System.out.printf("decision ms B(%s): mean=%.1f p95=%d max=%d (n=%d)%n",
                kindB, mean(bTimes), percentile(bTimes, 95),
                bTimes.isEmpty() ? 0 : bTimes.get(bTimes.size() - 1), bTimes.size());
        System.out.printf("wall time %.1f s for %d games%n", seconds, results.size());
    }

    private static void printLine(String label, List<GameResult> results) {
        int wins = 0, draws = 0, losses = 0;
        double vpMargin = 0;
        for (GameResult r : results) {
            if (r.outcome() > 0) wins++;
            else if (r.outcome() < 0) losses++;
            else draws++;
            vpMargin += r.vpMargin();
        }
        int n = results.size();
        double share = n == 0 ? 0 : (wins + 0.5 * draws) / n;
        double[] ci = wilson(share, n);
        int completed = results.stream().mapToInt(GameResult::aPhasesCompleted).sum();
        int abandoned = results.stream().mapToInt(GameResult::aPhasesAbandoned).sum();
        System.out.printf("%-28s games=%-4d W/D/L=%d/%d/%d winShare=%.3f "
                        + "[%.3f, %.3f] vpMargin=%+.2f phasesDone=%d phasesAbandoned=%d%n",
                label, n, wins, draws, losses, share, ci[0], ci[1],
                n == 0 ? 0 : vpMargin / n, completed, abandoned);
    }

    /** Wilson score interval for a proportion. */
    static double[] wilson(double p, int n) {
        if (n == 0) return new double[]{0, 1};
        double z = 1.96;
        double denom = 1 + z * z / n;
        double centre = (p + z * z / (2.0 * n)) / denom;
        double half = z * Math.sqrt(p * (1 - p) / n + z * z / (4.0 * n * n)) / denom;
        return new double[]{Math.max(0, centre - half), Math.min(1, centre + half)};
    }

    private static double mean(List<Long> values) {
        return values.isEmpty() ? 0
                : values.stream().mapToLong(Long::longValue).average().orElse(0);
    }

    private static long percentile(List<Long> sorted, int pct) {
        if (sorted.isEmpty()) return 0;
        int index = Math.min(sorted.size() - 1,
                (int) Math.ceil(pct / 100.0 * sorted.size()) - 1);
        return sorted.get(Math.max(0, index));
    }

    static Comparator<GameResult> byScenario() {
        return Comparator.comparing(GameResult::scenario);
    }
}
