package com.roundshot.test;

import com.roundshot.ai.AiBench;
import com.roundshot.ai.AiDifficulty;
import com.roundshot.ai.AiHints;
import com.roundshot.ai.AiWeights;
import com.roundshot.ai.RoundshotAi;
import com.roundshot.ai.SearchAi;
import com.roundshot.ai.PhaseTracker;
import com.roundshot.ai.Plan;
import com.roundshot.ai.WinModel;
import com.roundshot.core.Command;
import com.roundshot.core.Engine;
import com.roundshot.core.GameState;
import com.roundshot.core.HexGrid;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.SeededRng;
import com.roundshot.core.Side;
import com.roundshot.data.DataLoader;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * AI tests: WinModel classification of the shipped Kalisz scenario,
 * engine prerequisites (capCost, copyForSimulation), hints loading
 * (none shipped; generic defaults), phase-plan mechanics on synthetic
 * hints, AI legality over full games, and determinism.
 * Run by {@code ./run.sh selftest} after the engine SelfTest.
 */
public final class AiSelfTest {
    private static int checks;
    private static int failures;

    private AiSelfTest() {}

    public static void main(String[] args) throws Exception {
        Path dataDir = args.length > 0 ? Path.of(args[0]) : Path.of("data");
        DataLoader.LoadedData data = DataLoader.loadAll(dataDir);
        testClassification(data);
        testEnginePrerequisites(data);
        testHints(data, dataDir);
        testAiLegalityAndDeterminism(data, dataDir);
        System.out.println("AiSelfTest: " + checks + " checks, " + failures
                + " failure(s)");
        if (failures > 0) {
            System.out.println("AiSelfTest FAILED");
            System.exit(1);
        }
        System.out.println("AiSelfTest PASSED");
    }

    private static void check(boolean condition, String name) {
        checks++;
        if (!condition) {
            failures++;
            System.out.println("FAIL: " + name);
        }
    }

    private static ScenarioDef scenario(DataLoader.LoadedData data, String name) {
        return data.scenarios().stream()
                .filter(s -> AiHints.normalize(s.name()).equals(AiHints.normalize(name)))
                .findFirst().orElseThrow(() -> new IllegalStateException(name));
    }

    private static final Map<String, Map<String, WinModel.Archetype>> EXPECTED = Map.of(
            "Kalisz", Map.of("SWEDISH_ALLIES", WinModel.Archetype.DEFENDER,
                    "COALITION", WinModel.Archetype.ATTACKER));

    private static void testClassification(DataLoader.LoadedData data) {
        check(data.scenarios().size() == 1, "1 scenario loaded (Kalisz)");
        for (ScenarioDef scenario : data.scenarios()) {
            Engine engine = new Engine(scenario, data.charts(), new SeededRng(7));
            GameState state = engine.state();
            for (Side side : scenario.sides()) {
                WinModel.SideAnalysis a = WinModel.analyse(state, side);
                WinModel.Archetype expected = EXPECTED
                        .getOrDefault(scenario.name(), Map.of()).get(side.name());
                if (expected != null) {
                    check(a.archetype() == expected,
                            scenario.name() + " " + side + " archetype " + a.archetype()
                                    + " expected " + expected);
                } else {
                    check(a.archetype() != null,
                            scenario.name() + " " + side + " has an archetype");
                }
                Plan plan = Plan.build(state, side, AiWeights.defaults(),
                        AiHints.ForSide.NONE);
                check(plan.oneLiner() != null && plan.oneLiner().contains("plan:"),
                        scenario.name() + " " + side + " plan one-liner");
                check(plan.lambda() >= 0.018 && plan.lambda() <= 0.30,
                        scenario.name() + " " + side + " lambda in range: "
                                + plan.lambda());
            }
        }
        checkThreshold(data, "Kalisz", "COALITION", 4.5);
        checkThreshold(data, "Kalisz", "SWEDISH_ALLIES", 5.0);
    }

    private static void checkThreshold(DataLoader.LoadedData data, String scenario,
                                       String side, double expected) {
        Engine engine = new Engine(scenario(data, scenario), data.charts(),
                new SeededRng(7));
        WinModel.SideAnalysis a = WinModel.analyse(engine.state(), new Side(side));
        check(a.hasVpThreshold() && a.vpThreshold() == expected,
                scenario + " " + side + " threshold " + expected
                        + " got " + a.vpThreshold());
    }

    private static void testEnginePrerequisites(DataLoader.LoadedData data) {
        ScenarioDef kalisz = scenario(data, "Kalisz");
        Engine engine = new Engine(kalisz, data.charts(), new SeededRng(11));
        GameState state = engine.state();
        check(!state.eventLog().isEmpty(), "event log non-empty at start");
        GameState sim = state.copyForSimulation();
        check(sim.eventLog().isEmpty(), "copyForSimulation skips event log");
        check(sim.units().size() == state.units().size()
                && sim.capAvailable() == state.capAvailable(),
                "copyForSimulation keeps game state");
        List<Command> legal = engine.legalCommands();
        boolean sawMove = false, sawEnd = false;
        for (Command c : legal) {
            int cost = engine.capCost(c);
            check(cost >= 0 && cost <= 3, "capCost in range for " + c);
            if (c instanceof Command.MoveUnit) {
                sawMove = true;
                check(cost == 1 || cost == 2, "Move costs 1 CAP (2 for rigid artillery)");
            }
            if (c instanceof Command.EndTurn) {
                sawEnd = true;
                check(cost == 0, "EndTurn costs 0 CAP");
            }
            if (c instanceof Command.Charge) check(cost == 2, "Charge costs 2 CAP");
            if (c instanceof Command.CloseCombat) {
                check(cost == 2 || cost == 3, "Close combat costs 2-3 CAP");
            }
        }
        check(sawMove && sawEnd, "legal commands include Move and EndTurn");
        check(Engine.leaderCasualtyProbability(0) == 0
                && Engine.leaderCasualtyProbability(3) > 0.03
                && Engine.leaderCasualtyProbability(3) < 0.06,
                "leader casualty probability sane");
        double morale = engine.moralePassProbability(state.units().get(0), null,
                null, 0);
        check(morale >= 0 && morale <= 1, "morale pass probability in [0,1]");
        check(Math.abs(Engine.expectedCapBonus() - 13.0 / 6.0) < 1e-9,
                "expected CAP bonus 13/6");
    }

    private static void testHints(DataLoader.LoadedData data, Path dataDir) {
        AiHints hints = AiHints.load(dataDir.resolve("ai-hints"));
        check(hints.warnings().isEmpty(), "hints load without warnings: "
                + hints.warnings());
        check(hints.forSide("Kalisz", new Side("COALITION")) == AiHints.ForSide.NONE,
                "no shipped hints: Kalisz gets auto-derived defaults");
        check(!hints.hasHistoricalPlan("Kalisz", scenario(data, "Kalisz").sides()),
                "no historical plan shipped (toggle no-ops)");
        AiHints.ForSide unknown = hints.forSide("No_Such_Scenario", new Side("X"));
        check(unknown == AiHints.ForSide.NONE,
                "unknown scenario gets auto-derived defaults");
        testHistoricalPhases(data, hints);
        // No-hints plan still builds for every scenario (acceptance gate).
        for (ScenarioDef scenario : data.scenarios()) {
            Engine engine = new Engine(scenario, data.charts(), new SeededRng(3));
            for (Side side : scenario.sides()) {
                Plan plan = Plan.build(engine.state(), side,
                        AiWeights.defaults(), AiHints.ForSide.NONE);
                check(plan != null && plan.objectives() != null,
                        scenario.name() + " " + side + " no-hints plan builds");
            }
        }
    }

    /** Phase-sequenced plans: transitions, abandonment + hysteresis,
     *  avoid-hexes, save state — on synthetic hints. */
    private static void testHistoricalPhases(DataLoader.LoadedData data,
                                             AiHints hints) {
        Side sweden = new Side("SWEDISH_ALLIES");
        Engine engine = new Engine(scenario(data, "Kalisz"), data.charts(),
                new SeededRng(7));
        GameState state = engine.state();

        // Deadline abandonment -> fallback, and hysteresis (never returns).
        AiHints.ForSide deadlineHints = new AiHints.ForSide(1.2, 1.0, 1.0,
                List.of(), List.of(), List.of(), null, null, "",
                List.of(new AiHints.Phase(1, false, "doomed", null,
                                HexGrid.parse("H3"), 0, null, 1.35, null, null,
                                List.of(HexGrid.parse("G5")), List.of(), List.of()),
                        new AiHints.Phase(Integer.MAX_VALUE, true, "consolidate",
                                null, null, null, null, 0.95, null, null,
                                List.of(), List.of(),
                                List.of(HexGrid.parse("I8")))),
                null);
        PhaseTracker abandoning = new PhaseTracker();
        AiHints.ForSide fellBack = abandoning.resolve(state, sweden,
                deadlineHints, true);
        check(abandoning.inFallback()
                        && fellBack.activePhaseLabel().contains("consolidate")
                        && fellBack.activePhaseLabel().contains("abandoned"),
                "deadline abandonment drops to fallback: "
                        + fellBack.activePhaseLabel());
        check(abandoning.resolve(state, sweden, deadlineHints, true)
                        .activePhaseLabel().equals(fellBack.activePhaseLabel()),
                "abandoned phase never re-entered (hysteresis)");
        check(abandoning.abandonedPhases().size() == 1,
                "abandonment recorded");

        // Success: until-hex-cleared on an empty hex advances immediately.
        AiHints.ForSide successHints = new AiHints.ForSide(1.2, 1.0, 1.0,
                List.of(), List.of(), List.of(), null, null, "",
                List.of(new AiHints.Phase(1, false, "clear", null,
                                HexGrid.parse("A1"), 5, 2.5, 1.35, null, null,
                                List.of(), List.of(), List.of()),
                        new AiHints.Phase(2, false, "deploy", null, null,
                                null, null, 1.2, null, null, List.of(),
                                List.of(HexGrid.parse("H8")),
                                List.of(HexGrid.parse("I8"),
                                        HexGrid.parse("J8"),
                                        HexGrid.parse("K8")))),
                null);
        PhaseTracker succeeding = new PhaseTracker();
        AiHints.ForSide phase2 = succeeding.resolve(state, sweden,
                successHints, true);
        check(phase2.activePhaseLabel().contains("deploy")
                        && succeeding.completedPhases().size() == 1,
                "hex-cleared success advances to phase 2");
        check(phase2.keyHexes().contains(HexGrid.parse("H8"))
                        && phase2.avoidHexes().size() == 3,
                "phase 2 key/avoid hexes effective");

        // Loss-budget abandonment (budget 0 = already spent).
        AiHints.ForSide lossHints = new AiHints.ForSide(1.2, 1.0, 1.0,
                List.of(), List.of(), List.of(), null, null, "",
                List.of(new AiHints.Phase(1, false, "costly", null,
                                HexGrid.parse("H3"), 9, 0.0, 1.35, null, null,
                                List.of(), List.of(), List.of()),
                        new AiHints.Phase(Integer.MAX_VALUE, true, "consolidate",
                                null, null, null, null, 0.95, null, null,
                                List.of(), List.of(), List.of())),
                null);
        PhaseTracker losing = new PhaseTracker();
        losing.resolve(state, sweden, lossHints, true);
        check(losing.inFallback()
                        && losing.abandonedPhases().get(0).contains("losses"),
                "loss-budget abandonment drops to fallback");

        // Avoid-hexes reach the plan (and leave key hexes).
        Plan plan = Plan.build(state, sweden, AiWeights.defaults(), phase2);
        check(plan.avoidHexes().contains(HexGrid.parse("I8"))
                        && !plan.keyHexes().contains(HexGrid.parse("I8")),
                "plan carries avoid-hexes, excluded from key hexes");
        check(plan.oneLiner().contains("historical plan"),
                "sidebar one-liner shows phase: " + plan.oneLiner());

        // Tracker state round-trips for save/load + undo.
        PhaseTracker restored = new PhaseTracker();
        restored.importState(abandoning.exportState());
        check(restored.inFallback()
                        && restored.abandonedPhases().equals(
                                abandoning.abandonedPhases()),
                "phase tracker state round-trips");
    }

    private static void testAiLegalityAndDeterminism(DataLoader.LoadedData data,
                                                     Path dataDir) throws Exception {
        AiHints hints = AiHints.load(dataDir.resolve("ai-hints"));
        // Full games, Normal vs Random, one seed per scenario, both side
        // assignments for two scenarios. AiBench.playGame asserts legality.
        for (ScenarioDef scenario : data.scenarios()) {
            AiBench.GameResult result = AiBench.playGame(data, scenario,
                    scenario.sides().get(0), AiBench.Kind.NORMAL,
                    AiBench.Kind.RANDOM, 4242, 120, AiWeights.defaults(), hints);
            check(result.commands() > 0 && result.commands() < 10_000,
                    scenario.name() + " AI game completes legally");
        }
        // Determinism: same seed, same AI commands and outcome.
        ScenarioDef kalisz = scenario(data, "Kalisz");
        String first = playScriptedAiGame(data, kalisz, 99, hints);
        String second = playScriptedAiGame(data, kalisz, 99, hints);
        check(first.equals(second), "AI determinism: same seed, same game");
        // Hard chooses a legal command within budget.
        Engine engine = new Engine(kalisz, data.charts(), new SeededRng(5));
        Side side = engine.state().activeSide();
        RoundshotAi hard = new RoundshotAi(side, AiDifficulty.HARD, 5,
                AiWeights.defaults(), hints);
        List<Command> legal = engine.legalCommands();
        long t0 = System.currentTimeMillis();
        Command choice = hard.choose(engine.state().copyForSimulation(), legal, 600);
        long elapsed = System.currentTimeMillis() - t0;
        check(legal.contains(choice), "Hard choice is legal");
        check(elapsed < 2500, "Hard respects budget-ish, took " + elapsed + " ms");
        // Search-tier Hard: legal, deterministic, and repeatable vs Normal.
        SearchAi search = new SearchAi(side, AiDifficulty.HARD, 5,
                AiWeights.defaults(), hints);
        Command searchChoice = search.choose(engine.state().copyForSimulation(),
                legal, 120);
        check(legal.contains(searchChoice), "Search Hard choice is legal");
        AiBench.GameResult r1 = AiBench.playGame(data, kalisz, kalisz.sides().get(0),
                AiBench.Kind.HARD, AiBench.Kind.NORMAL, 321, 120,
                AiWeights.defaults(), hints);
        AiBench.GameResult r2 = AiBench.playGame(data, kalisz, kalisz.sides().get(0),
                AiBench.Kind.HARD, AiBench.Kind.NORMAL, 321, 120,
                AiWeights.defaults(), hints);
        check(r1.outcome() == r2.outcome() && r1.commands() == r2.commands()
                        && r1.turns() == r2.turns() && r1.vpMargin() == r2.vpMargin(),
                "Search Hard determinism: same seed, same game");
    }

    private static String playScriptedAiGame(DataLoader.LoadedData data,
                                             ScenarioDef scenario, long seed,
                                             AiHints hints) {
        Engine engine = new Engine(scenario, data.charts(), new SeededRng(seed));
        Map<Side, RoundshotAi> players = Map.of(
                scenario.sides().get(0), new RoundshotAi(scenario.sides().get(0),
                        AiDifficulty.NORMAL, seed, AiWeights.defaults(), hints),
                scenario.sides().get(1), new RoundshotAi(scenario.sides().get(1),
                        AiDifficulty.NORMAL, seed, AiWeights.defaults(), hints));
        StringBuilder history = new StringBuilder();
        int guard = 0;
        while (engine.state().phase() != GameState.Phase.GAME_OVER && guard++ < 5000) {
            GameState state = engine.state();
            Side decider = state.pending() != null
                    ? state.pending().decidingSide() : state.activeSide();
            List<Command> legal = engine.legalCommands();
            Command choice = players.get(decider)
                    .choose(state.copyForSimulation(), legal, 120);
            history.append(choice).append('\n');
            engine.submit(choice);
        }
        history.append(engine.state().outcomeDescription());
        return history.toString();
    }
}
