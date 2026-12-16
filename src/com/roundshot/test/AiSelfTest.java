package com.roundshot.test;

import com.roundshot.ai.AiBench;
import com.roundshot.ai.AiDifficulty;
import com.roundshot.ai.AiHints;
import com.roundshot.ai.AiWeights;
import com.roundshot.ai.Evaluator;
import com.roundshot.ai.ExactThreat;
import com.roundshot.ai.RoundshotAi;
import com.roundshot.ai.SearchAi;
import com.roundshot.ai.PhaseTracker;
import com.roundshot.ai.Plan;
import com.roundshot.ai.WinModel;
import com.roundshot.core.Command;
import com.roundshot.core.Engine;
import com.roundshot.core.GameEvent;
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
        testVictoryGroups(data);
        testEnginePrerequisites(data);
        testHints(data, dataDir);
        testNoInputAiTurn(data);
        testExactThreat(data);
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
        check(data.scenarios().size() == 2, "2 scenarios loaded (Kalisz, Poltava)");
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

    /**
     * Victory groups are OR-ed and victory-all conjuncts are real: a
     * conditional VP threshold must never become the plain threshold
     * while its hex is enemy-held, the required hex must pull every
     * unit (not only the nearest), and taking it must make the
     * conditional threshold live. Synthetic, so scenario retuning
     * cannot silently untest the bug this locks in.
     */
    private static void testVictoryGroups(DataLoader.LoadedData data) {
        String template = """
                scenario Coup
                turns 16
                first RED
                side RED baseCap 5
                side BLUE baseCap 2
                leader RED RedAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality REDNAT charismatic false at A9
                leader BLUE BlueAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality BLUENAT charismatic false at M1
                vphex H2 2
                unit RED LI mp 3 vp 1 nationality REDNAT at INFHEX
                unit RED CV mp 3 vp 1 nationality REDNAT at H4
                BLUEUNIT
                victory-all RED hold-hex H2
                victory-all RED vp-at-least 4
                victory RED vp-at-least 9
                victory BLUE vp-at-least 11
                timeout BLUE
                """;
        Side red = new Side("RED");
        java.util.function.Function<String[], GameState> stateOf = parts ->
                new Engine(DataLoader.parseScenario("coup.scenario",
                        template.replace("INFHEX", parts[0])
                                .replace("BLUEUNIT", parts[1])),
                        data.charts(), new SeededRng(7)).state();
        String blueOnHex = "unit BLUE EL mp 4 vp 2 nationality BLUENAT at H2";

        GameState far = stateOf.apply(new String[]{"H8", blueOnHex});
        WinModel.SideAnalysis a = WinModel.analyse(far, red);
        check(a.vpThreshold() == 9.0,
                "conditional 4 VP is not the plain threshold, got " + a.vpThreshold());
        check(a.holdHexVpThreshold() == 4.0
                        && HexGrid.parse("H2").equals(a.holdHex()),
                "hold-hex conjunct kept apart: H2 with 4 VP");
        check(Math.abs(a.paceRequired() - 9.0 / 16) < 1e-9,
                "pace runs on the standalone threshold: " + a.paceRequired());
        Plan farPlan = Plan.build(far, red, AiWeights.defaults(), AiHints.ForSide.NONE);
        check(farPlan.oneLiner().contains("or hold H2 with 4.0 VP"),
                "one-liner shows both win paths: " + farPlan.oneLiner());

        // The cavalry is already near H2 in both states; the infantry
        // must still have a gradient of its own.
        GameState nearer = stateOf.apply(new String[]{"H6", blueOnHex});
        Plan nearerPlan = Plan.build(nearer, red, AiWeights.defaults(),
                AiHints.ForSide.NONE);
        check(Evaluator.evaluate(nearer, red, nearerPlan, AiWeights.defaults())
                        > Evaluator.evaluate(far, red, farPlan, AiWeights.defaults()),
                "required hex pulls the infantry too, not only the nearest unit");

        // Holding the hex makes the conditional threshold the live one.
        GameState held = stateOf.apply(new String[]{"H2",
                "unit BLUE EL mp 4 vp 2 nationality BLUENAT at M5"});
        check(WinModel.analyse(held, red).vpThreshold() == 4.0,
                "held hex: conditional threshold live");
        check(WinModel.refreshLight(a, held).vpThreshold() == 4.0,
                "refresh inside a simulation sees the hex taken");

        // A single hint hex anchors the march; it is not demoted to a
        // sector-score bias.
        AiHints.ForSide oneHex = new AiHints.ForSide(1.3, 1.0, 1.0,
                List.of(HexGrid.parse("H2")), List.of(), List.of(), null, null, "",
                List.of(), null);
        check(Plan.build(far, red, AiWeights.defaults(), oneHex)
                        .mainEffortHexes().equals(java.util.Set.of(HexGrid.parse("H2"))),
                "single main-effort hint hex is the distance anchor");

        // A standalone OR hold-hex (no VP conjunct) pulls too, including
        // from more than nine infantry activations away: both the
        // conjunct-only gate and the old distance cap made the first
        // marches toward Poltava's camp worth nothing (2026-12-16).
        String standalone = template
                .replace("victory-all RED hold-hex H2", "victory RED hold-hex H2")
                .replace("victory-all RED vp-at-least 4\n", "");
        java.util.function.Function<String, GameState> standaloneOf = hex ->
                new Engine(DataLoader.parseScenario("coup2.scenario",
                        standalone.replace("INFHEX", hex)
                                .replace("BLUEUNIT", blueOnHex)),
                        data.charts(), new SeededRng(7)).state();
        GameState veryFar = standaloneOf.apply("A8");
        GameState lessFar = standaloneOf.apply("C7");
        check(Evaluator.evaluate(lessFar, red,
                        Plan.build(lessFar, red, AiWeights.defaults(), oneHex),
                        AiWeights.defaults())
                        > Evaluator.evaluate(veryFar, red,
                                Plan.build(veryFar, red, AiWeights.defaults(), oneHex),
                                AiWeights.defaults()),
                "standalone hold-hex pulls infantry from beyond nine activations");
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
                "Kalisz ships no historical plan (toggle no-ops)");
        check(hints.hasHistoricalPlan("Poltava", scenario(data, "Poltava").sides()),
                "Poltava ships a historical phase plan (toggle enabled)");
        check(hints.forSide("Poltava", new Side("SWEDEN")).phases().stream()
                        .filter(ph -> !ph.fallback())
                        .allMatch(ph -> ph.maxLossVp() != null
                                && (ph.deadlineTurn() != null || ph.untilTurn() != null)),
                "every Poltava phase is time-boxed with a loss budget");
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

    /**
     * A full AI turn in a position close enough that the AI really fights:
     * every defender reaction is an engine rule, the only pending decisions
     * are the AI side's own, and the opponent is asked exactly nothing
     * before the turn ends.
     */
    private static void testNoInputAiTurn(DataLoader.LoadedData data) {
        ScenarioDef scenario = DataLoader.parseScenario("ai-turn.scenario", """
                scenario AiTurn
                turns 6
                first RED
                side RED baseCap 6
                side BLUE baseCap 3
                leader RED RedAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality REDNAT charismatic false at A1
                leader BLUE BlueAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality BLUENAT charismatic false at M9
                terrain G4 WOODS
                unit RED CV mp 3 vp 1 nationality REDNAT at F5
                unit RED LI mp 4 vp 1 nationality REDNAT at F7
                unit RED EL mp 4 vp 2 nationality REDNAT at F3
                unit RED AR mp 2 vp 1 nationality REDNAT at E5
                unit BLUE HU mp 2 vp 0.5 nationality BLUENAT at H5
                unit BLUE GR mp 2 vp 0.5 nationality BLUENAT at G7
                unit BLUE SK mp 2 vp 1 nationality BLUENAT at G4
                unit BLUE DR mp 2 vp 1 nationality BLUENAT at H3
                victory RED vp-at-least 2
                victory BLUE vp-at-least 99
                timeout BLUE
                """);
        Side red = new Side("RED"), blue = new Side("BLUE");
        Engine engine = new Engine(scenario, data.charts(), new SeededRng(42));
        RoundshotAi ai = new RoundshotAi(red, AiDifficulty.NORMAL, 42,
                AiWeights.defaults(), AiHints.none());
        int commands = 0, reactions = 0, combatCommands = 0;
        int opponentDecisions = 0, ownDecisions = 0;
        boolean ended = false;
        while (!ended && commands < 100) {
            GameState state = engine.state();
            check(state.activeSide().equals(red),
                    "no-input AI turn: still the AI side's turn");
            if (state.pending() != null) {
                if (state.pending().decidingSide().equals(red)) ownDecisions++;
                else opponentDecisions++;
            }
            List<Command> legal = engine.legalCommands();
            Command choice = ai.choose(state.copyForSimulation(), legal, 600);
            check(legal.contains(choice), "no-input AI turn: AI choice is legal");
            if (choice instanceof Command.Fire || choice instanceof Command.CloseCombat
                    || choice instanceof Command.Charge
                    || choice instanceof Command.Skirmish) {
                combatCommands++;
            }
            List<GameEvent> events = engine.submit(choice);
            commands++;
            reactions += (int) events.stream()
                    .filter(ev -> ev instanceof GameEvent.DefenderReaction).count();
            opponentDecisions += (int) events.stream()
                    .filter(ev -> ev instanceof GameEvent.DecisionRequested d
                            && !d.decidingSide().equals(red)).count();
            ended = choice instanceof Command.EndTurn;
        }
        check(ended, "no-input AI turn: the AI ends its own turn");
        check(commands > 1 && combatCommands > 0,
                "no-input AI turn: a real turn with combat, commands=" + commands
                        + " combat=" + combatCommands);
        check(reactions > 0,
                "no-input AI turn: automatic defender reactions happened: " + reactions);
        check(opponentDecisions == 0,
                "no-input AI turn: zero opponent decisions, own=" + ownDecisions);
        check(engine.state().activeSide().equals(blue)
                        || engine.state().phase() == GameState.Phase.GAME_OVER,
                "no-input AI turn: play passes only at the end of the turn");
        check(engine.state().checkInvariants().isEmpty(),
                "no-input AI turn: invariants hold");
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
            // No-input turn: a pending decision can only be the active
            // side's own, so the active AI always chooses next.
            check(state.pending() == null
                            || state.pending().decidingSide().equals(state.activeSide()),
                    "AI game: no opponent decision is ever pending");
            Side decider = state.activeSide();
            List<Command> legal = engine.legalCommands();
            Command choice = players.get(decider)
                    .choose(state.copyForSimulation(), legal, 120);
            history.append(choice).append('\n');
            engine.submit(choice);
        }
        history.append(engine.state().outcomeDescription());
        return history.toString();
    }

    /**
     * Legal exact threat (ExactThreat + Engine.combatOptions) on synthetic
     * positions: the cases the distance proxy was measured getting wrong.
     * Shipped charts, so the numbers move only when the game does.
     */
    private static void testExactThreat(DataLoader.LoadedData data) {
        Side red = new Side("RED"), blue = new Side("BLUE");
        AiWeights w = AiWeights.defaults();
        java.util.function.Function<String, GameState> stateOf = extra -> new Engine(
                DataLoader.parseScenario("threat.scenario", """
                        scenario Threat
                        turns 16
                        first RED
                        side RED baseCap 5
                        side BLUE baseCap 5
                        leader RED RedAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality REDNAT charismatic false at A9
                        leader BLUE BlueAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality BLUENAT charismatic false at M1
                        """ + extra + """
                        victory RED vp-at-least 11
                        victory BLUE vp-at-least 11
                        timeout BLUE
                        """), data.charts(), new SeededRng(7)).state();
        java.util.function.ToDoubleFunction<GameState> redThreat =
                st -> ExactThreat.analyse(st, red, 8, w).total();

        // Clear against entrenchment across the works, behind the works,
        // and a fort. The proxy gave full cover from every side.
        String pair = "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n";
        double clear = redThreat.applyAsDouble(stateOf.apply(pair));
        double across = redThreat.applyAsDouble(stateOf.apply(
                "terrain G5 ENTRENCHMENT facing 3\n" + pair));
        double behind = redThreat.applyAsDouble(stateOf.apply(
                "terrain G5 ENTRENCHMENT facing 3\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at H5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n"));
        double fort = redThreat.applyAsDouble(stateOf.apply(
                "terrain G5 FORT\n" + pair));
        check(clear > 0, "exact threat: adjacent infantry threatens, got " + clear);
        check(across < clear, "exact threat: entrenchment across the works protects ("
                + across + " < " + clear + ")");
        check(Math.abs(behind - clear) < 1e-9,
                "exact threat: entrenchment behind the works is clear ground ("
                + behind + " vs " + clear + ")");
        check(fort < across, "exact threat: fort protects more than works ("
                + fort + " < " + across + ")");

        // 1 MP against full strength: the nearly dead unit is worth far
        // more to attack, because the VP is actually reachable.
        double full = redThreat.applyAsDouble(stateOf.apply(
                "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE EL mp 4 vp 2 nationality BLUENAT at G5\n"));
        double oneMp = redThreat.applyAsDouble(stateOf.apply(
                "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE EL mp 1 vp 2 nationality BLUENAT at G5\n"));
        check(oneMp > full * 2, "exact threat: 1 MP elite threatened far more than "
                + "full (" + oneMp + " vs " + full + ")");

        // Trapped against withdrawable light horse. At M5 no neighbour is
        // farther from L5, so giving way cannot become a withdraw.
        GameState trappedState = stateOf.apply(
                "unit RED LI mp 4 vp 1 nationality REDNAT at L5\n"
                + "unit BLUE HU mp 2 vp 1 nationality BLUENAT at M5\n");
        int huId = trappedState.units().stream()
                .filter(u -> u.side().equals(blue)).findFirst().orElseThrow().id();
        check(new Engine(trappedState, new SeededRng(0))
                        .automaticRetreatDestination(huId, HexGrid.parse("L5")) == null,
                "exact threat setup: M5 hussar is really trapped");
        double trapped = redThreat.applyAsDouble(trappedState);
        double withdrawable = redThreat.applyAsDouble(stateOf.apply(
                "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE HU mp 2 vp 1 nationality BLUENAT at G5\n"));
        check(trapped > withdrawable * 2, "exact threat: trapped light horse "
                + "threatened far more than one that can give way (" + trapped
                + " vs " + withdrawable + ")");

        // Several attackers, one 1 MP hex: the ceiling is everything in
        // the hex, however many units can reach it and however much CAP.
        GameState surrounded = stateOf.apply(
                "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at H5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F4\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at G4\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F6\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at G6\n"
                + "unit RED AR mp 2 vp 1 nationality REDNAT at E5\n"
                + "unit BLUE EL mp 1 vp 2 nationality BLUENAT at G5\n");
        com.roundshot.core.Unit elite = surrounded.units().stream()
                .filter(u -> u.side().equals(blue)).findFirst().orElseThrow();
        double ceiling = w.material() * Evaluator.unitValue(elite) + 0.45 * elite.vp();
        ExactThreat.Result capped = ExactThreat.analyse(surrounded, red, 30, w);
        check(capped.total() <= ceiling + 1e-9, "exact threat: hex ceiling holds ("
                + capped.total() + " <= " + ceiling + ")");
        check(capped.total() > oneMp, "exact threat: more attackers still add "
                + "threat up to the ceiling");
        check(capped.chosen().stream().map(ExactThreat.Attack::unitId).distinct().count()
                        == capped.chosen().size(),
                "exact threat: one action per unit in the greedy");

        // One CAP pool, never spent twice.
        check(ExactThreat.analyse(surrounded, red, 0, w).total() == 0,
                "exact threat: no CAP, no threat");
        ExactThreat.Result oneCap = ExactThreat.analyse(surrounded, red, 1, w);
        check(oneCap.chosen().size() == 1
                        && oneCap.chosen().get(0).capCost() <= 1,
                "exact threat: 1 CAP buys one 1-CAP attack");
        check(ExactThreat.analyse(surrounded, red, 3, w).chosen().stream()
                        .mapToInt(ExactThreat.Attack::capCost).sum() <= 3,
                "exact threat: chosen attacks fit the assumed pool");

        // Nearest target: infantry with an enemy adjacent may not fire at
        // the one two hexes away; without the adjacent enemy it may.
        java.util.function.Function<GameState, List<Engine.CombatOption>> options =
                st -> new Engine(st, new SeededRng(0)).combatOptions(red, 8);
        List<Engine.CombatOption> screened = options.apply(stateOf.apply(
                "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE EL mp 4 vp 2 nationality BLUENAT at F3\n"));
        check(screened.stream().noneMatch(o -> o.kind().isFire()
                        && o.targetHex().equals(HexGrid.parse("F3"))),
                "combat options: nearest-target rule screens F3");
        check(screened.stream().anyMatch(o -> o.kind().isFire()
                        && o.targetHex().equals(HexGrid.parse("G5"))),
                "combat options: the adjacent enemy can be fired at");
        check(options.apply(stateOf.apply(
                "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE EL mp 4 vp 2 nationality BLUENAT at F3\n")).stream()
                        .anyMatch(o -> o.kind().isFire()
                                && o.targetHex().equals(HexGrid.parse("F3"))),
                "combat options: unscreened, the same fire is legal");

        // Charge reach the distance proxy cannot see, and its limits.
        check(options.apply(stateOf.apply(
                "unit RED DR mp 3 vp 1 nationality REDNAT at D5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n")).stream()
                        .anyMatch(o -> o.kind() == com.roundshot.core.CombatKind.CHARGE
                                && o.targetHex().equals(HexGrid.parse("G5"))),
                "combat options: dragoons charge three hexes away");
        check(options.apply(stateOf.apply(
                "unit RED CV mp 3 vp 1 nationality REDNAT at D5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n")).stream()
                        .noneMatch(o -> o.kind() == com.roundshot.core.CombatKind.CHARGE),
                "combat options: charge range 1 does not reach");
        check(options.apply(stateOf.apply(
                "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n")).stream()
                        .noneMatch(o -> o.kind() == com.roundshot.core.CombatKind.CHARGE),
                "combat options: no charge starting adjacent to an enemy");

        // Either side, mid-turn, acted flags ignored: BLUE threatens RED
        // during RED's turn, which legalCommands() cannot enumerate.
        GameState contact = stateOf.apply(pair);
        check(contact.activeSide().equals(red)
                        && ExactThreat.analyse(contact, blue, 8, w).total() > 0,
                "exact threat: the inactive side has a priceable next turn");

        // Enumerator equivalence: on a crowded position, combatOptions for
        // the active side at its real CAP is exactly the Fire/Close/Charge
        // subset of legalCommands(), deduplicated by striking hex.
        GameState crowded = stateOf.apply(
                "terrain G5 ENTRENCHMENT facing 3\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at D6\n"
                + "unit RED AR mp 2 vp 1 nationality REDNAT at E4\n"
                + "unit RED SK mp 2 vp 1 nationality REDNAT at G4\n"
                + "unit BLUE EL mp 4 vp 2 nationality BLUENAT at G5\n"
                + "unit BLUE HU mp 2 vp 1 nationality BLUENAT at H6\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at I5\n");
        Engine crowdedEngine = new Engine(crowded, new SeededRng(0));
        java.util.Set<String> mine = new java.util.TreeSet<>(), theirs = new java.util.TreeSet<>();
        for (Engine.CombatOption o : crowdedEngine.combatOptions(red, crowded.capAvailable())) {
            mine.add(o.unitId() + "|" + o.kind() + "|" + o.fromHex() + "|"
                    + o.targetHex() + "|" + o.capCost());
        }
        for (Command c : crowdedEngine.legalCommands()) {
            if (c instanceof Command.Fire f) {
                var from = crowded.unitById(f.unitId()).hex();
                theirs.add(f.unitId() + "|"
                        + com.roundshot.core.CombatKind.fireAtRange(
                                HexGrid.distance(from, f.targetHex()))
                        + "|" + from + "|" + f.targetHex() + "|" + crowdedEngine.capCost(c));
            } else if (c instanceof Command.CloseCombat cc) {
                theirs.add(cc.unitId() + "|CLOSE|" + crowded.unitById(cc.unitId()).hex()
                        + "|" + cc.targetHex() + "|" + crowdedEngine.capCost(c));
            } else if (c instanceof Command.Charge ch) {
                theirs.add(ch.unitId() + "|CHARGE|" + ch.path().get(ch.path().size() - 1)
                        + "|" + ch.targetHex() + "|" + crowdedEngine.capCost(c));
            }
        }
        check(!mine.isEmpty() && mine.equals(theirs),
                "combat options: exactly legalCommands' combat subset, mine="
                        + mine + " theirs=" + theirs);

        // Purity: pricing a hypothetical turn must not touch the state
        // it prices (the evaluator calls this on simulated positions).
        String before = crowded.units().toString() + crowded.capAvailable()
                + crowded.turn() + crowded.activeSide() + crowded.eventLog().size();
        ExactThreat.analyse(crowded, blue, 8, w);
        check(before.equals(crowded.units().toString() + crowded.capAvailable()
                        + crowded.turn() + crowded.activeSide()
                        + crowded.eventLog().size()),
                "exact threat: state untouched by pricing");

        // Determinism.
        ExactThreat.Result first = ExactThreat.analyse(crowded, red, 8, w);
        ExactThreat.Result second = ExactThreat.analyse(crowded, red, 8, w);
        check(first.equals(second), "exact threat: deterministic");

        // Knobs: knob 0 is the proxy, bit for bit (golden values taken
        // from the code before exact threat existed); opponent-only and
        // both-sides are different evaluations, per player. The default
        // is 0.8 since the held-out run, so the golden weights say 0
        // explicitly.
        GameState golden = stateOf.apply(
                "terrain G5 ENTRENCHMENT facing 3\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at E6\n"
                + "unit BLUE EL mp 4 vp 2 nationality BLUENAT at G5\n"
                + "unit BLUE AR mp 2 vp 1 nationality BLUENAT at H5\n");
        AiWeights proxyW = w.withOverrides(Map.of("exactThreat", 0.0,
                "exactThreatOwn", 0.0));
        Plan redPlan = Plan.build(golden, red, proxyW, AiHints.ForSide.NONE);
        check(Math.abs(Evaluator.evaluate(golden, red, redPlan, proxyW)
                        - -3.664142800000) < 1e-9,
                "exact threat off: proxy evaluation unchanged for RED, got "
                        + Evaluator.evaluate(golden, red, redPlan, proxyW));
        Plan bluePlan = Plan.build(golden, blue, proxyW, AiHints.ForSide.NONE);
        check(Math.abs(Evaluator.evaluate(golden, blue, bluePlan, proxyW)
                        - 3.466642800000) < 1e-9,
                "exact threat off: proxy evaluation unchanged for BLUE");
        check(w.exactThreat() == 0.8 && w.exactThreatOwn() == 0,
                "exact threat: default 0.8, opponent threat only");
        // oldhard is the frozen control: AiBench forces both knobs to 0
        // whatever it is handed, and touches no other kind or weight.
        AiWeights oldHard = AiBench.effectiveWeights(AiBench.Kind.OLD_HARD,
                w.withOverrides(Map.of("exactThreatOwn", 0.6)));
        check(oldHard.exactThreat() == 0 && oldHard.exactThreatOwn() == 0
                        && oldHard.asMap().equals(proxyW.asMap()),
                "exact threat: oldhard forced to the proxy, other weights kept");
        check(AiBench.effectiveWeights(AiBench.Kind.HARD, w).equals(w)
                        && AiBench.effectiveWeights(AiBench.Kind.NORMAL, w).equals(w)
                        && AiBench.effectiveWeights(AiBench.Kind.MASTER, w).equals(w),
                "exact threat: Normal, Hard and Master keep the default");
        AiWeights opponentOnly = w.withOverrides(Map.of("exactThreat", 0.6));
        AiWeights both = w.withOverrides(Map.of("exactThreat", 0.6, "exactThreatOwn", 0.6));
        check(opponentOnly.exactThreat() == 0.6 && opponentOnly.exactThreatOwn() == 0
                        && both.exactThreatOwn() == 0.6
                        && opponentOnly.asMap().containsKey("exactThreat")
                        && java.util.Arrays.asList(AiWeights.KEYS).contains("exactThreatOwn"),
                "exact threat: per-player weight keys round-trip");
        double proxy = Evaluator.evaluate(golden, red, redPlan, proxyW);
        double opp = Evaluator.evaluate(golden, red, redPlan, opponentOnly);
        double bothEval = Evaluator.evaluate(golden, red, redPlan, both);
        check(opp != proxy && bothEval != opp,
                "exact threat: opponent-only and both-sides really differ ("
                        + proxy + ", " + opp + ", " + bothEval + ")");
        check(Math.abs((bothEval - opp)
                        - 0.6 * ExactThreat.threat(golden, red, both)) < 1e-9,
                "exact threat: own knob adds exactly the own threat term");
    }
}
