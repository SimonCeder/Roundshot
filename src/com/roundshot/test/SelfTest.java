package com.roundshot.test;

import com.roundshot.core.BaggageTrain;
import com.roundshot.core.ChartData;
import com.roundshot.core.CombatKind;
import com.roundshot.core.Command;
import com.roundshot.core.Engine;
import com.roundshot.core.Exceptions;
import com.roundshot.core.GameEvent;
import com.roundshot.core.GameState;
import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Leader;
import com.roundshot.core.PendingDecision;
import com.roundshot.core.Reaction;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.ScriptedDice;
import com.roundshot.core.SeededRng;
import com.roundshot.core.Side;
import com.roundshot.core.TerrainType;
import com.roundshot.core.Unit;
import com.roundshot.core.UnitType;
import com.roundshot.data.DataLoader;
import com.roundshot.data.ScenarioDraft;
import com.roundshot.data.ScenarioWriter;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * SelfTest harness (Sargon style): plain assertions, counted, exit nonzero on
 * failure. Combat tests use synthetic chart data built here; realDataTests
 * separately load the shipped charts and Kalisz setup.
 */
public final class SelfTest {
    private static int checks;
    private static int failures;

    public static void main(String[] args) throws Exception {
        Path dataDir = args.length > 0 ? Path.of(args[0]) : Path.of("data");
        geometryTests();
        parserTests(dataDir);
        capTableTests();
        movementTests();
        moraleTests();
        fireTests();
        turnFlowTests();
        closeCombatTests();
        actionCostTests();
        ambushTests();
        chargeTests();
        miscTests(dataDir);
        ssrTests();
        displacementTests();
        terrainGatingTests();
        combatPreviewTests();
        impassableTests();
        leaderAliveTests(dataDir);
        baggageTests();
        foreignLeaderTests();
        conditionalTimeoutTests();
        nationalitySsrTests();
        shippedKaliszTests(dataDir);
        scenarioMechanismTests(dataDir);
        realDataTests(dataDir);
        scenarioTraitTests();
        automaticReactionTests();
        editorDataTests(dataDir);
        desktopLabelTests(dataDir);
        System.out.println("SelfTest: " + checks + " checks, " + failures + " failure(s)");
        if (failures > 0) System.exit(1);
        System.out.println("SelfTest PASSED");
    }

    private static void check(boolean condition, String name) {
        checks++;
        if (!condition) { failures++; System.out.println("FAIL: " + name); }
    }

    private static void checkEq(Object expected, Object actual, String name) {
        checks++;
        if (!java.util.Objects.equals(expected, actual)) {
            failures++;
            System.out.println("FAIL: " + name + " expected=" + expected + " actual=" + actual);
        }
    }

    private static void checkThrows(Class<? extends Throwable> type, Runnable action, String name) {
        checks++;
        try {
            action.run();
            failures++;
            System.out.println("FAIL: " + name + " (no exception)");
        } catch (Throwable t) {
            if (!type.isInstance(t)) {
                failures++;
                System.out.println("FAIL: " + name + " wrong exception: " + t);
            }
        }
    }

    private static Hex h(String label) { return HexGrid.parse(label); }

    /** Complete synthetic charts for engine tests (not shipped data). */
    private static ChartData syntheticCharts() {
        ChartData c = new ChartData();
        c.putTerrain(new ChartData.TerrainDef(TerrainType.CLEAR, 2, false, false, 0, 0, 0));
        c.putTerrain(new ChartData.TerrainDef(TerrainType.WOODS, 2, true, true, -2, -1, 1));
        // Synthetic Combat Out -1 for HILL/ENTRENCHMENT (real chart: 0) so the
        // hill-to-hill / hexside gating of Combat Out is testable.
        c.putTerrain(new ChartData.TerrainDef(TerrainType.HILL, 2, false, true, -1, -1, 1));
        c.putTerrain(new ChartData.TerrainDef(TerrainType.SWAMP, 1, true, false, 0, 0, 0));
        c.putTerrain(new ChartData.TerrainDef(TerrainType.RIVER, 2, true, false, 1, 0, 0));
        c.putTerrain(new ChartData.TerrainDef(TerrainType.BRIDGE, 2, false, false, 1, 0, 0));
        c.putTerrain(new ChartData.TerrainDef(TerrainType.TOWN, 2, true, true, -2, -1, 1));
        c.putTerrain(new ChartData.TerrainDef(TerrainType.FORT, 2, true, true, -3, 0, 2));
        c.putTerrain(new ChartData.TerrainDef(TerrainType.ENTRENCHMENT, 2, true, false, -2, -1, 1));
        for (UnitType t : UnitType.values()) {
            c.putUnitClass(t, t.unitClass());
            int move = switch (t) {
                case SK -> 2;
                case DR, CV -> 3;
                case HU -> 4;
                default -> 1;
            };
            c.putMovement(t, move);
            for (CombatKind kind : CombatKind.values()) {
                // No DEFENSIVE column exists; defensive fire uses FIRE1.
                if (kind == CombatKind.DEFENSIVE) continue;
                c.putBattleCell(t, kind, new ChartData.BattleCell(7, 3, null));
            }
            c.putChargeRange(t, 2);
        }
        c.putActionCap("MOVE", 1);
        c.putActionCap("FIRE", 1);
        c.putActionCap("SKIRMISH", 2);
        c.putActionCap("CLOSE", 2);
        for (UnitType t : List.of(UnitType.GR, UnitType.LI, UnitType.EL)) {
            c.putActionCapForType("CLOSE", t, 3);
        }
        c.putActionCap("CHARGE", 2);
        c.putActionCap("RALLY", 1);
        c.putActionCap("LEADER_MOVE", 0);
        c.putActionCap("AMBUSH", 0);
        c.putActionCap("BAGGAGE_MOVE", 2);
        DataLoader.parseSsr(c, "ssr.txt", """
                ssr BAYONET_DOCTRINE effect DICE_DELTA 1 INFANTRY CLOSE
                ssr FORTIFIED_CITY effect TARGET_DICE_DELTA -2 ALL ALL TARGET_TERRAIN=TOWN,FORT
                ssr FORTIFIED_CITY effect NO_CLOSE_OR_CHARGE_INTO TOWN,FORT
                ssr INFANTRY_WITH_PIKES effect DICE_DRM -1 INFANTRY FIRE1,FIRE2,DEFENSIVE
                ssr INFANTRY_WITH_PIKES effect REACTION_DRM 2 INFANTRY VS_HORSEMEN
                ssr INFANTRY_WITH_PIKES effect NO_CLEAR_CHARGE_BONUS INFANTRY
                ssr INFERIOR_ARTILLERY effect DICE_DELTA -1 AR FIRE,DEFENSIVE
                ssr INFERIOR_HORSEMEN effect DICE_DELTA -1 HORSEMEN ALL
                ssr INFERIOR_INFANTRY effect DICE_DELTA -1 INFANTRY FIRE,CLOSE,DEFENSIVE
                ssr MATCHLOCK_INFANTRY effect DICE_DELTA -1 INFANTRY FIRE1,FIRE2,CLOSE,DEFENSIVE
                ssr RIGID_ARTILLERY effect MOVE_CAP_COST 2 AR
                ssr RIGID_ARTILLERY effect RETREAT_DESTROYS AR
                ssr SUPERIOR_CHARGING_CAVALRY effect NO_FIRE CV
                ssr SUPERIOR_CHARGING_CAVALRY effect DICE_DELTA 1 CV CLOSE,CHARGE
                ssr SUPERIOR_HORSEMEN effect DICE_DELTA 1 HORSEMEN ALL
                ssr VOLLEY_FIRE effect DICE_DELTA 1 INFANTRY FIRE1,DEFENSIVE MP_AT_LEAST_3
                ssr ELUSIVE_HORSEMEN effect REACTION_DRM -1 HORSEMEN
                ssr VERY_ELUSIVE_HORSEMEN effect REACTION_DRM -2 HORSEMEN
                ssr ELUSIVE_LIGHT_HORSE effect REACTION_DRM -2 HU
                ssr ELUSIVE_LIGHT_HORSE effect AUTO_RETREAT_FROM_INFANTRY_CLOSE HU
                ssr UNWIELDY_CAVALRY effect UNWIELDY_CHARGE CV
                """);
        return c;
    }

    /** Two-side scenario, RED first, ACs in far corners. First scripted die = CAP roll. */
    private static ScenarioDef scenario(String extra) {
        String text = """
                scenario Test
                turns 12
                first RED
                provisional false
                side RED baseCap 4
                side BLUE baseCap 5
                leader RED RedAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality REDNAT charismatic false at A1
                leader BLUE BlueAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality BLUENAT charismatic false at M9
                victory RED vp-at-least 99
                victory BLUE vp-at-least 99
                timeout BOTH_LOSE
                """ + extra;
        return DataLoader.parseScenario("test.scenario", text);
    }

    private static Engine engine(String extra, int... dice) {
        return new Engine(scenario(extra), syntheticCharts(), new ScriptedDice(dice));
    }

    private static Unit unitAt(Engine e, String label, Side side) {
        return e.state().aliveUnitsAt(h(label)).stream()
                .filter(u -> u.side().equals(side)).findFirst().orElseThrow();
    }

    /** Resolves the pending decision option whose label contains {@code text}. */
    private static List<GameEvent> resolveOption(Engine e, String text) {
        var pending = e.state().pending();
        if (pending == null) throw new IllegalStateException("No pending decision, wanted option: " + text);
        for (int i = 0; i < pending.options().size(); i++) {
            if (pending.options().get(i).contains(text)) {
                return e.submit(new Command.ResolveDecision(i));
            }
        }
        throw new IllegalStateException("No option containing '" + text + "' in " + pending.options());
    }

    /** Ends the turn without attempting to seize initiative. */
    private static void endTurn(Engine e) {
        e.submit(new Command.EndTurn());
    }

    private static void checkProbability(double expected, double actual, String name) {
        check(Math.abs(expected - actual) < 1e-9,
                name + " expected=" + expected + " actual=" + actual);
    }

    private static GameEvent.DefenderReaction reactionEvent(List<GameEvent> events,
                                                              int defenderUnitId) {
        return events.stream()
                .filter(ev -> ev instanceof GameEvent.DefenderReaction r
                        && r.defenderUnitId() == defenderUnitId)
                .map(ev -> (GameEvent.DefenderReaction) ev).findFirst().orElseThrow();
    }

    private static java.util.Set<String> neighbourLabels(String label) {
        java.util.Set<String> out = new java.util.TreeSet<>();
        for (Hex n : HexGrid.neighbors(h(label))) out.add(HexGrid.label(n));
        return out;
    }

    private static void geometryTests() {
        // Printed-map neighbour evidence (odd-r pointy-top, VERIFIED against
        // map PDF 2026-12-12): odd printed rows A..M, even printed rows
        // shifted right and A..L only, so M2/M4/M6/M8 do not exist.
        checkEq(java.util.Set.of("A3", "C3", "A2", "B2", "A4", "B4"),
                neighbourLabels("B3"), "printed-map neighbours of B3");
        checkEq(java.util.Set.of("D7", "F7", "D6", "E6", "D8", "E8"),
                neighbourLabels("E7"), "printed-map neighbours of E7");
        checkEq(java.util.Set.of("E4", "G4", "F3", "G3", "F5", "G5"),
                neighbourLabels("F4"), "printed-map neighbours of F4");
        checkEq(java.util.Set.of("G8", "I8", "H7", "I7", "H9", "I9"),
                neighbourLabels("H8"), "printed-map neighbours of H8");
        checkEq(java.util.Set.of("B2", "A1", "B1", "A3", "B3"),
                neighbourLabels("A2"), "printed-map neighbours of A2 (left edge, 5)");
        checkEq(java.util.Set.of("L3", "L2", "L4"),
                neighbourLabels("M3"), "printed-map neighbours of M3 (only 3; M2/M4 absent)");

        // Rulebook play-example adjacencies (hold under odd-r as they did
        // under the refuted even-q, so they do not discriminate).
        String[][] adjacencies = {
                {"G4", "G5"}, {"H4", "H5"}, {"I4", "I5"}, {"E3", "D4"}, {"E7", "D7"},
                {"D8", "C8"}, {"G9", "H9"}, {"H9", "H8"}, {"H8", "H7"}, {"E9", "E8"},
                {"H6", "I5"}};
        for (String[] pair : adjacencies) {
            check(HexGrid.adjacent(h(pair[0]), h(pair[1])),
                    "play-example adjacency " + pair[0] + "-" + pair[1]);
            check(HexGrid.neighbors(h(pair[0])).contains(h(pair[1])),
                    "neighbours contain " + pair[0] + "->" + pair[1]);
            check(HexGrid.neighbors(h(pair[1])).contains(h(pair[0])),
                    "neighbours contain " + pair[1] + "->" + pair[0]);
        }
        for (Hex hex : HexGrid.allHexes()) {
            checkEq(hex, HexGrid.parse(HexGrid.label(hex)), "label round-trip " + HexGrid.label(hex));
            check(HexGrid.onBoard(hex), "allHexes on board " + HexGrid.label(hex));
        }
        checkEq(113, HexGrid.allHexes().size(), "board has 113 hexes (5x13 + 4x12)");
        checkEq(113, HexGrid.HEX_COUNT, "HEX_COUNT is 113");
        checkEq(113L, HexGrid.allHexes().stream().distinct().count(), "allHexes are distinct");
        for (int row = 0; row < HexGrid.ROWS; row++) {
            int r = row;
            checkEq(row % 2 == 0 ? 13 : 12,
                    (int) HexGrid.allHexes().stream().filter(x -> HexGrid.row(x) == r).count(),
                    "printed row " + (row + 1) + " hex count");
        }
        for (String label : new String[]{"M1", "M3", "M5", "M7", "M9", "L2", "L4", "L6", "L8"}) {
            check(HexGrid.onBoard(h(label)), label + " exists");
        }
        for (String label : new String[]{"M2", "M4", "M6", "M8"}) {
            checkThrows(IllegalArgumentException.class, () -> HexGrid.parse(label),
                    "nonexistent hex " + label + " rejected");
            check(HexGrid.allHexes().stream().noneMatch(x -> HexGrid.label(x).equals(label)),
                    label + " not in allHexes");
        }
        check(!HexGrid.onBoard(HexGrid.toAxial(12, 1)), "toAxial M2 position is off board");
        checkEq(0, HexGrid.distance(h("F5"), h("F5")), "distance to self");
        checkEq(3, HexGrid.distance(h("F5"), h("I5")), "distance F5-I5");
        checkEq(2, HexGrid.distance(h("F5"), h("F7")), "distance F5-F7");
        checkEq(6, HexGrid.neighbors(h("F5")).size(), "interior hex has 6 neighbours");
        checkThrows(IllegalArgumentException.class, () -> HexGrid.parse("N1"), "off-board column rejected");
        checkThrows(IllegalArgumentException.class, () -> HexGrid.parse("A10"), "off-board row rejected");
        checkThrows(IllegalArgumentException.class, () -> HexGrid.parse("A0"), "row 0 rejected");
        checkThrows(IllegalArgumentException.class, () -> HexGrid.parse("ZZ"), "malformed label rejected");

        // LOS under odd-r. A1->C1 and F5->H5 run straight along a printed
        // row: the intermediate hex is unique (B1 resp. G5), NOT a spine
        // pair as even-q had it, so that one hex blocking blocks LOS.
        check(HexGrid.hasLineOfSight(h("A1"), h("C1"), x -> false), "LOS clear with no blockers");
        check(!HexGrid.hasLineOfSight(h("A1"), h("C1"), x -> x.equals(h("B1"))),
                "LOS A1-C1: unique intermediate B1 blocking blocks");
        check(HexGrid.hasLineOfSight(h("A1"), h("C1"), x -> x.equals(h("B2"))),
                "LOS A1-C1: B2 is not on the line and does not block");
        checkEq(java.util.List.of(h("G5")), HexGrid.lineIntermediates(h("F5"), h("H5")),
                "LOS F5-H5: unique intermediate is G5 (not a spine)");
        check(!HexGrid.hasLineOfSight(h("F5"), h("H5"), x -> x.equals(h("G5"))),
                "LOS F5-H5: G5 blocking blocks");
        check(HexGrid.hasLineOfSight(h("F5"), h("H5"),
                        x -> x.equals(h("G4")) || x.equals(h("G6"))),
                "LOS F5-H5: G4/G6 are not on the line and do not block");
        // True spine case under odd-r: F5->F7 runs along the spine between
        // E6 and F6, so LOS is blocked only if both spine hexes block.
        check(HexGrid.hasLineOfSight(h("F5"), h("F7"), x -> x.equals(h("E6"))),
                "spine LOS F5-F7: one spine hex (E6) blocking does not block");
        check(HexGrid.hasLineOfSight(h("F5"), h("F7"), x -> x.equals(h("F6"))),
                "spine LOS F5-F7: other spine hex (F6) blocking does not block");
        check(!HexGrid.hasLineOfSight(h("F5"), h("F7"),
                        x -> x.equals(h("E6")) || x.equals(h("F6"))),
                "spine LOS F5-F7: both spine hexes blocking blocks");
        check(!HexGrid.hasLineOfSight(h("A5"), h("D5"), x -> x.equals(h("B5")) || x.equals(h("C5"))),
                "LOS blocked by intermediate hexes");
        check(HexGrid.hasLineOfSight(h("A5"), h("B5"), x -> true), "adjacent LOS always clear");
    }

    private static void parserTests(Path dataDir) throws Exception {
        ScenarioDef s = scenario("""
                terrain G5 ENTRENCHMENT facing 2
                vphex H5 1
                overstack F5
                ssr RED INFANTRY_WITH_PIKES types=GR,SK MATCHLOCK_INFANTRY
                ssr-inactive BLUE INFANTRY_WITH_PIKES
                immobile BLUE GR throughTurn 2
                unit RED LI mp 4 vp 1 nationality REDNAT at F5 specific
                """);
        checkEq("Test", s.name(), "parser: scenario name");
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseScenario("old.scenario",
                        "scenario X\nchart GRAND\nturns 3\nfirst RED\n"),
                "parser: removed GRAND chart rejected clearly");
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseScenario("old.scenario",
                        "scenario X\nchart SMALL\nturns 3\nfirst RED\n"),
                "parser: removed SMALL chart rejected clearly");
        // An old "chart BATTLES" line parses (andScenario below carries one).
        checkEq(TerrainType.ENTRENCHMENT, s.terrainAt(h("G5")), "parser: terrain");
        checkEq(2, s.terrain().get(h("G5")).facing(), "parser: terrain facing");
        checkEq(TerrainType.CLEAR, s.terrainAt(h("A5")), "parser: default terrain Clear");
        check(s.units().get(0).specific(), "parser: specific flag");
        checkEq(2L, s.ssrAssignments().stream().filter(a -> a.active()).count(), "parser: active SSR");
        checkEq(1L, s.ssrAssignments().stream().filter(a -> !a.active()).count(), "parser: inactive SSR");
        checkEq(java.util.Set.of(UnitType.GR, UnitType.SK),
                s.ssrAssignments().get(0).scopeTypes(), "parser: SSR types= scope");
        checkEq(1, s.immobile().size(), "parser: immobile directive");
        checkEq(2, s.immobile().get(0).throughTurn(), "parser: immobile throughTurn");
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseBattleCharts(new ChartData(), "b.txt",
                        "chart LI DEFENSIVE threshold 7 dice 3\n"),
                "parser: DEFENSIVE chart column rejected (uses FIRE1)");

        ScenarioDef andScenario = DataLoader.parseScenario("and.scenario", """
                scenario AndTest
                chart BATTLES
                turns 6
                first RED
                side RED baseCap 3
                side BLUE baseCap 3
                victory-all RED vp-at-least 2
                victory-all RED hold-hex F5
                victory BLUE eliminate-all-units RED
                timeout DRAW
                """);
        checkEq(2, andScenario.victoryGroups().size(), "parser: victory groups");
        check(andScenario.victoryGroups().stream().anyMatch(g -> g.all() && g.conditions().size() == 2),
                "parser: victory-all AND group");

        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseScenario("bad.scenario", "scenario X\nbogus directive here\n"),
                "parser: unknown directive rejected");
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseScenario("bad.scenario",
                        "scenario X\nturns 3\nfirst RED\nunit RED XX mp 3 vp 1 nationality N at F5\n"),
                "parser: unknown unit code rejected");
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseScenario("bad.scenario",
                        "scenario X\nturns 3\nfirst RED\nterrain Z9 WOODS\n"),
                "parser: off-board hex rejected");
        // Nonexistent hexes M2/M4/M6/M8 must be rejected wherever a scenario
        // places terrain, units, leaders or VP hexes; M5 (odd row) is fine.
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseScenario("bad.scenario",
                        "scenario X\nturns 3\nfirst RED\nterrain M2 WOODS\n"),
                "parser: terrain on nonexistent M2 rejected");
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseScenario("bad.scenario",
                        "scenario X\nturns 3\nfirst RED\n"
                                + "unit RED LI mp 3 vp 1 nationality N at M4\n"),
                "parser: unit on nonexistent M4 rejected");
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseScenario("bad.scenario",
                        "scenario X\nturns 3\nfirst RED\n"
                                + "leader RED Boss rating 2 subordinateRating 1 role ARMY_COMMANDER"
                                + " nationality N charismatic false at M6\n"),
                "parser: leader on nonexistent M6 rejected");
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseScenario("bad.scenario",
                        "scenario X\nturns 3\nfirst RED\nvphex M8 1\n"),
                "parser: vphex on nonexistent M8 rejected");
        ScenarioDef m5 = DataLoader.parseScenario("m5.scenario", """
                scenario M5Test
                turns 3
                first RED
                terrain M5 RIVER
                """);
        checkEq(TerrainType.RIVER, m5.terrainAt(h("M5")), "parser: terrain on M5 accepted");
        try {
            DataLoader.parseScenario("bad.scenario", "scenario X\nturns nope\n");
            check(false, "parser: error carries line number");
        } catch (DataLoader.DataException e) {
            check(e.getMessage().contains(":2:"), "parser: error carries line number (" + e.getMessage() + ")");
        }

        ChartData charts = new ChartData();
        DataLoader.parseTerrain(charts, "t.txt",
                "terrain WOODS stacking ? stop true blocksLos ? combatIn -2 combatOut ? moraleBonus 1\n");
        check(charts.terrainDef(TerrainType.WOODS).stacking() == null, "parser: ? is unknown");
        checkEq(-2, charts.terrainDef(TerrainType.WOODS).combatIn(), "parser: known terrain value");
        checkThrows(Exceptions.UnknownDataException.class,
                () -> charts.terrainDef(TerrainType.WOODS).requireStacking(),
                "unknown terrain value refuses instead of guessing");

        DataLoader.ValidationReport report = DataLoader.validate(dataDir);
        check(report.ok(), "shipped data has no hard validation errors: " + report.errors());
        // Provisional scenarios under transcription may warn; nothing else may.
        check(report.warnings().stream().allMatch(w -> w.contains("marked provisional")),
                "shipped data validates with no warnings beyond provisional scenarios: " + report.warnings());
        DataLoader.LoadedData shipped = DataLoader.loadAll(dataDir);
        check(!shipped.scenarios().isEmpty(), "at least one shipped scenario");
        check(shipped.scenarios().stream().anyMatch(sc -> sc.name().equals("Kalisz") && !sc.provisional()),
                "Kalisz setup is complete (not provisional)");
        check(shipped.charts().battleCellOrNull(UnitType.AR, CombatKind.FIRE2) != null,
                "shipped cell AR FIRE2 present");
        check(shipped.charts().battleCellOrNull(UnitType.LI, CombatKind.FIRE3) == null,
                "blank table cell LI FIRE3 is absent (cannot fire at R3)");
    }

    private static void capTableTests() {
        checkEq(1, Engine.capBonusForRoll(1), "CAP roll 1 -> +1");
        checkEq(2, Engine.capBonusForRoll(2), "CAP roll 2 -> +2");
        checkEq(2, Engine.capBonusForRoll(4), "CAP roll 4 -> +2");
        checkEq(3, Engine.capBonusForRoll(5), "CAP roll 5 -> +3");
        checkEq(3, Engine.capBonusForRoll(6), "CAP roll 6 -> +3");
        // CAP at turn start = base + stored + die bonus.
        Engine e = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n", 5);
        checkEq(4 + 3, e.state().capAvailable(), "CAP total base+bonus");
        checkEq(new Side("RED"), e.state().activeSide(), "first side active");
    }

    private static void movementTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");
        // Basic move, CAP cost, acted flag.
        Engine e = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n", 3);
        int capBefore = e.state().capAvailable();
        Unit li = unitAt(e, "F5", red);
        e.submit(new Command.MoveUnit(li.id(), List.of(h("F6"))));
        checkEq(h("F6"), li.hex(), "move: unit moved");
        checkEq(capBefore - 1, e.state().capAvailable(), "move: CAP spent");
        check(li.actedThisTurn(), "move: acted flag set");
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> e.submit(new Command.MoveUnit(li.id(), List.of(h("F5")))),
                "move: second action in a turn rejected");
        check(e.state().checkInvariants().isEmpty(), "invariants hold after move");

        // Allowance and adjacency.
        Engine e2 = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit RED SK mp 3 vp 1 nationality REDNAT at D5\n", 3);
        Unit li2 = unitAt(e2, "F5", red);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> e2.submit(new Command.MoveUnit(li2.id(), List.of(h("F6"), h("F7")))),
                "move: LI may not move 2 hexes");
        checkEq(h("F5"), li2.hex(), "move: rejected move leaves state untouched");
        Unit sk = unitAt(e2, "D5", red);
        e2.submit(new Command.MoveUnit(sk.id(), List.of(h("D6"), h("D7"))));
        checkEq(h("D7"), sk.hex(), "move: SK moves 2 hexes");
        Engine e2b = engine("unit RED DR mp 3 vp 1 nationality REDNAT at F5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> e2b.submit(new Command.MoveUnit(unitAt(e2b, "F5", red).id(), List.of(h("H5")))),
                "move: non-adjacent step rejected");

        // Stacking: different classes OK, same class illegal, limit 2 in Clear.
        Engine e3 = engine("unit RED SK mp 3 vp 1 nationality REDNAT at F6\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit RED EL mp 4 vp 1 nationality REDNAT at E6\n"
                + "unit RED AR mp 4 vp 1 nationality REDNAT at G5\n", 3);
        e3.submit(new Command.MoveUnit(unitAt(e3, "F5", red).id(), List.of(h("F6"))));
        checkEq(2, e3.state().aliveUnitsAt(h("F6")).size(), "stacking: two different classes stack");
        // E6 is adjacent to F6 under odd-r (E5 is not), so this rejection
        // is the stacking rule, not non-adjacency.
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> e3.submit(new Command.MoveUnit(unitAt(e3, "E6", red).id(), List.of(h("F6")))),
                "stacking: third unit / same class rejected");
        Engine e3b = engine("unit RED EL mp 4 vp 1 nationality REDNAT at F6\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> e3b.submit(new Command.MoveUnit(unitAt(e3b, "F5", red).id(), List.of(h("F6")))),
                "stacking: two Infantry may not stack");

        // Enemy-occupied hex entry illegal.
        Engine e4 = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at F6\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> e4.submit(new Command.MoveUnit(unitAt(e4, "F5", red).id(), List.of(h("F6")))),
                "move: enemy-occupied hex rejected");

        // Stop terrain ends movement.
        Engine e5 = engine("terrain F6 WOODS\nunit RED SK mp 3 vp 1 nationality REDNAT at F5\n", 3);
        Unit sk5 = unitAt(e5, "F5", red);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> e5.submit(new Command.MoveUnit(sk5.id(), List.of(h("F6"), h("F7")))),
                "move: stop terrain ends movement");
        e5.submit(new Command.MoveUnit(sk5.id(), List.of(h("F6"))));
        checkEq(h("F6"), sk5.hex(), "move: may end in stop terrain");

        // Initial overstack: legal while flagged, flag clears on first exit.
        Engine e6 = engine("overstack F5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit RED EL mp 4 vp 1 nationality REDNAT at F5\n", 3);
        check(e6.state().checkInvariants().isEmpty(), "overstack: exempt from invariants while flagged");
        e6.submit(new Command.MoveUnit(unitAt(e6, "F5", red).id(), List.of(h("F6"))));
        check(e6.state().overstackActive().isEmpty(), "overstack: flag clears when a unit leaves");

        // Lone enemy leader displaced to nearest friendly unit hex.
        Engine e7 = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at H6\n"
                + "leader BLUE Sub rating 1 subordinateRating 1 role SUBORDINATE nationality BLUENAT charismatic false at F6\n", 3);
        e7.submit(new Command.MoveUnit(unitAt(e7, "F5", red).id(), List.of(h("F6"))));
        var sub = e7.state().leaders().stream().filter(l -> l.name().equals("Sub")).findFirst().orElseThrow();
        checkEq(h("H6"), sub.hex(), "lone leader displaced to nearest friendly unit");

        // Leader movement: 4 hexes, 0 CAP.
        Engine e8 = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n", 3);
        int cap8 = e8.state().capAvailable();
        var redAc = e8.state().armyCommander(red);
        e8.submit(new Command.MoveLeader(redAc.id(), List.of(h("B1"), h("C1"), h("D1"), h("E1"))));
        checkEq(h("E1"), redAc.hex(), "leader moves 4 hexes");
        checkEq(cap8, e8.state().capAvailable(), "leader move costs 0 CAP");
        Engine e8b = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n", 3);
        var redAcB = e8b.state().armyCommander(red);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> e8b.submit(new Command.MoveLeader(redAcB.id(),
                        List.of(h("B1"), h("C1"), h("D1"), h("E1"), h("F1")))),
                "leader may not move 5 hexes");

        // Rally: unit damaged by fire, rallied next turn by leader present since turn start.
        Engine e9 = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n"
                + "leader RED Sub rating 1 subordinateRating 1 role SUBORDINATE nationality REDNAT charismatic false at F5\n",
                3, 3, 9, 0, 0, 3);
        e9.submit(new Command.EndTurn()); // RED done; BLUE CAP roll = 3
        Unit blueLi = unitAt(e9, "H5", blue);
        e9.submit(new Command.Fire(blueLi.id(), h("F5"))); // one hit: RED LI MP 4 -> 3
        checkEq(3, unitAt(e9, "F5", red).mp(), "rally setup: unit damaged");
        check(e9.canAttemptSeize(), "seize possible at second side end of turn");
        e9.submit(new Command.EndTurn()); // plain end; RED CAP roll = 3
        var rallyLeader = e9.state().leaders().stream().filter(l -> l.name().equals("Sub")).findFirst().orElseThrow();
        int cap9 = e9.state().capAvailable();
        e9.submit(new Command.Rally(rallyLeader.id(), unitAt(e9, "F5", red).id()));
        checkEq(4, unitAt(e9, "F5", red).mp(), "rally restores 1 MP");
        checkEq(cap9 - 1, e9.state().capAvailable(), "rally costs 1 CAP");

        // Rally rejections: full MP, cannon.
        Engine e10 = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit RED AR mp 4 vp 1 nationality REDNAT at D5\n"
                + "leader RED Sub rating 1 subordinateRating 1 role SUBORDINATE nationality REDNAT charismatic true at F5\n"
                + "leader RED Sub2 rating 1 subordinateRating 1 role SUBORDINATE nationality REDNAT charismatic false at D5\n", 3);
        var sub10 = e10.state().leaders().stream().filter(l -> l.name().equals("Sub")).findFirst().orElseThrow();
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> e10.submit(new Command.Rally(sub10.id(), unitAt(e10, "F5", red).id())),
                "rally: full-MP unit rejected");
        var sub2 = e10.state().leaders().stream().filter(l -> l.name().equals("Sub2")).findFirst().orElseThrow();
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> e10.submit(new Command.Rally(sub2.id(), unitAt(e10, "D5", red).id())),
                "rally: cannon rejected");
    }

    private static void moraleTests() {
        Side red = new Side("RED");
        // Boundary: modified roll == MP passes, MP+1 fails.
        Engine e = engine("unit RED LI mp 3 vp 1 nationality REDNAT at F5\n", 3, 3, 4);
        Unit li = unitAt(e, "F5", red);
        List<GameEvent> events = new ArrayList<>();
        check(e.moraleCheck(li, "test", null, events), "morale: roll == MP passes");
        check(!e.moraleCheck(li, "test", null, events), "morale: roll == MP+1 fails");
        // Natural 6 always fails.
        Engine e2 = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "leader RED Sub rating 2 subordinateRating 1 role SUBORDINATE nationality REDNAT charismatic false at F5\n",
                3, 6);
        check(!e2.moraleCheck(unitAt(e2, "F5", red), "test", null, new ArrayList<>()),
                "morale: natural 6 always fails");
        // Elite -1 DRM.
        Engine e3 = engine("unit RED EL mp 3 vp 1 nationality REDNAT at F5\n", 3, 4);
        check(e3.moraleCheck(unitAt(e3, "F5", red), "test", null, new ArrayList<>()),
                "morale: Elite -1 DRM");
        // Terrain morale bonus (synthetic Woods +1).
        Engine e4 = engine("terrain F5 WOODS\nunit RED LI mp 3 vp 1 nationality REDNAT at F5\n", 3, 4);
        check(e4.moraleCheck(unitAt(e4, "F5", red), "test", null, new ArrayList<>()),
                "morale: terrain bonus applies");
        // Same-nationality leader bonus; foreign leader gives none.
        Engine e5 = engine("unit RED LI mp 2 vp 1 nationality REDNAT at F5\n"
                + "leader RED Sub rating 2 subordinateRating 1 role SUBORDINATE nationality REDNAT charismatic false at F5\n",
                3, 4);
        check(e5.moraleCheck(unitAt(e5, "F5", red), "test", null, new ArrayList<>()),
                "morale: same-nationality leader bonus");
        Engine e6 = engine("unit RED LI mp 2 vp 1 nationality REDNAT at F5\n"
                + "leader RED Sub rating 2 subordinateRating 1 role SUBORDINATE nationality FOREIGN charismatic false at F5\n",
                3, 4);
        check(!e6.moraleCheck(unitAt(e6, "F5", red), "test", null, new ArrayList<>()),
                "morale: foreign leader gives no bonus");
    }

    private static GameEvent.DiceRolled lastDice(List<GameEvent> events) {
        return events.stream().filter(ev -> ev instanceof GameEvent.DiceRolled)
                .map(ev -> (GameEvent.DiceRolled) ev).reduce((a, b) -> b).orElseThrow();
    }

    private static void fireTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");
        // Basic R2 fire: threshold 7, 3 dice (synthetic chart).
        Engine e = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at H5\n", 3, 7, 6, 9);
        List<GameEvent> events = e.submit(new Command.Fire(unitAt(e, "F5", red).id(), h("H5")));
        checkEq(2, lastDice(events).hits(), "fire: hits counted vs threshold");
        checkEq(1, unitAt(e, "H5", blue).mp(), "fire: MP reduced by hits");

        // River Combat In +1 and attacker's Pikes -1 DRM net to 0 (play example).
        Engine e2 = engine("terrain G5 RIVER\nssr RED INFANTRY_WITH_PIKES\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 7, 6, 0);
        List<GameEvent> ev2 = e2.submit(new Command.Fire(unitAt(e2, "F5", red).id(), h("G5")));
        checkEq(0, lastDice(ev2).totalDrm(), "fire: River +1 and Pikes -1 net 0");
        checkEq(2, lastDice(ev2).modifiers().size(), "fire: modifiers are named individually");
        checkEq(1, lastDice(ev2).hits(), "fire: net-0 DRM hits on 7");

        // R2 nets Combat Out of firer hex with Combat In of target hex.
        Engine e3 = engine("terrain F5 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at H5\n", 3, 8, 7, 9);
        List<GameEvent> ev3 = e3.submit(new Command.Fire(unitAt(e3, "F5", red).id(), h("H5")));
        checkEq(-1, lastDice(ev3).totalDrm(), "fire R2: Combat Out applies");
        checkEq(2, lastDice(ev3).hits(), "fire R2: DRM applied per die");

        // Dice-count rules.
        Engine elFull = engine("unit RED EL mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0, 0);
        checkEq(4, lastDice(elFull.submit(new Command.Fire(unitAt(elFull, "F5", red).id(), h("G5")))).dice().size(),
                "dice: Elite +1 at R1");
        Engine elReduced = engine("unit RED EL mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0);
        checkEq(3, lastDice(elReduced.submit(new Command.Fire(unitAt(elReduced, "F5", red).id(), h("G5")))).dice().size(),
                "dice: Elite MP2 base 2 + 1 bonus");
        Engine liOne = engine("unit RED LI mp 1 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0);
        checkEq(2, lastDice(liOne.submit(new Command.Fire(unitAt(liOne, "F5", red).id(), h("G5")))).dice().size(),
                "dice: MP1 -> 2 dice");
        Engine liTwo = engine("unit RED LI mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0);
        checkEq(2, lastDice(liTwo.submit(new Command.Fire(unitAt(liTwo, "F5", red).id(), h("G5")))).dice().size(),
                "dice: Infantry MP2 -> 2 dice");
        // maxDice cap from chart cell.
        ChartData maxCharts = syntheticCharts();
        maxCharts.putBattleCell(UnitType.LI, CombatKind.FIRE1,
                new ChartData.BattleCell(7, 3, 1));
        Engine maxE = new Engine(scenario("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n"), maxCharts, new ScriptedDice(3, 0));
        checkEq(1, lastDice(maxE.submit(new Command.Fire(unitAt(maxE, "F5", red).id(), h("G5")))).dice().size(),
                "dice: maxDice cap");

        // SSR dice deltas.
        Engine match = engine("ssr RED MATCHLOCK_INFANTRY\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0);
        checkEq(2, lastDice(match.submit(new Command.Fire(unitAt(match, "F5", red).id(), h("G5")))).dice().size(),
                "dice: Matchlock Infantry -1 fire die");
        Engine infArty = engine("ssr RED INFERIOR_ARTILLERY\n"
                + "unit RED AR mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at H5\n", 3, 0, 0);
        checkEq(2, lastDice(infArty.submit(new Command.Fire(unitAt(infArty, "F5", red).id(), h("H5")))).dice().size(),
                "dice: Inferior Artillery rolls 2 instead of 3");

        // Natural 9 always hits, natural 0 always misses.
        ChartData hardCharts = syntheticCharts();
        hardCharts.putBattleCell(UnitType.LI, CombatKind.FIRE1,
                new ChartData.BattleCell(9, 3, null));
        Engine nat = new Engine(scenario("terrain G5 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n"), hardCharts, new ScriptedDice(3, 9, 0, 8));
        checkEq(1, lastDice(nat.submit(new Command.Fire(unitAt(nat, "F5", red).id(), h("G5")))).hits(),
                "fire: natural 9 hits, natural 0 misses despite DRM");

        // Hit allocation: highest MP first. The SK is in woods so its
        // automatic fire reaction can stand (D6 5 at DRM -1); the LI does
        // not react to fire at all.
        Engine alloc = engine("terrain H5 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 2 vp 1 nationality BLUENAT at H5\n"
                + "unit BLUE SK mp 4 vp 1 nationality BLUENAT at H5\n", 3, 5, 9, 9, 0);
        alloc.submit(new Command.Fire(unitAt(alloc, "F5", red).id(), h("H5")));
        checkEq(2, alloc.state().aliveUnitsAt(h("H5")).stream()
                .filter(u -> u.type() == UnitType.SK).findFirst().orElseThrow().mp(),
                "allocation: hits go to highest MP first");
        checkEq(2, alloc.state().aliveUnitsAt(h("H5")).stream()
                .filter(u -> u.type() == UnitType.LI).findFirst().orElseThrow().mp(),
                "allocation: lower MP untouched");

        // Tie: automatic bookkeeping, never an opponent decision. At equal
        // MP and VP the lower-quality SK takes the hit and the LI is spared.
        Engine tie = engine("terrain H5 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 3 vp 1 nationality BLUENAT at H5\n"
                + "unit BLUE SK mp 3 vp 1 nationality BLUENAT at H5\n", 3, 5, 9, 0, 0);
        tie.submit(new Command.Fire(unitAt(tie, "F5", red).id(), h("H5")));
        check(tie.state().pending() == null, "allocation tie: no pending decision");
        checkEq(2, tie.state().aliveUnitsAt(h("H5")).stream()
                .filter(u -> u.type() == UnitType.SK).findFirst().orElseThrow().mp(),
                "allocation tie: least valuable tied unit takes the hit");
        checkEq(3, tie.state().aliveUnitsAt(h("H5")).stream()
                .filter(u -> u.type() == UnitType.LI).findFirst().orElseThrow().mp(),
                "allocation tie: more valuable tied unit is protected");

        // Long-range 1-MP protection at R3 only (one battle table).
        Engine lr = engine("unit RED AR mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 2 vp 1 nationality BLUENAT at I5\n", 3, 9, 9, 9);
        lr.submit(new Command.Fire(unitAt(lr, "F5", red).id(), h("I5")));
        checkEq(1, unitAt(lr, "I5", blue).mp(), "long range: hits ignored at 1 MP (R3)");
        Engine lr2 = engine("unit RED AR mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 1 vp 1 nationality BLUENAT at H5\n", 3, 9, 9, 9);
        lr2.submit(new Command.Fire(unitAt(lr2, "F5", red).id(), h("H5")));
        check(lr2.state().aliveUnitsAt(h("H5")).isEmpty(),
                "long range: no R2 protection on the single table");

        // EL/SK survival rolls.
        Engine surv = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE EL mp 1 vp 1 nationality BLUENAT at G5\n", 3, 9, 0, 0, 2);
        surv.submit(new Command.Fire(unitAt(surv, "F5", red).id(), h("G5")));
        checkEq(1, unitAt(surv, "G5", blue).mp(), "survival: EL survives on D6 1-2 at 1 MP");
        // Woods let the 1-MP SK stand under fire on D6 6 (DRM -2).
        Engine noSurv = engine("terrain G5 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 1 vp 2 nationality BLUENAT at G5\n", 3, 6, 9, 0, 0, 3);
        noSurv.submit(new Command.Fire(unitAt(noSurv, "F5", red).id(), h("G5")));
        check(noSurv.state().aliveUnitsAt(h("G5")).isEmpty(), "survival: SK eliminated on D6 3+");
        checkEq(2.0, noSurv.state().vpFromEliminations(red), "elimination awards unit VP");

        // Leader casualty on natural 5; base CAP permanently -1.
        Engine casualty = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at H5\n"
                + "leader BLUE Sub rating 1 subordinateRating 1 role SUBORDINATE nationality BLUENAT charismatic false at H5\n",
                3, 5, 0, 0, 1);
        casualty.submit(new Command.Fire(unitAt(casualty, "F5", red).id(), h("H5")));
        var deadLeader = casualty.state().leaders().stream()
                .filter(l -> l.name().equals("Sub")).findFirst().orElseThrow();
        check(deadLeader.eliminated(), "leader casualty: natural 5 triggers check, 1 eliminates");
        checkEq(4, casualty.state().baseCap(blue), "leader casualty: base CAP -1 permanent");
        checkEq(1.0, casualty.state().vpFromEliminations(red), "leader casualty: VP awarded");
        Engine casualtySurvives = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at H5\n"
                + "leader BLUE Sub rating 1 subordinateRating 1 role SUBORDINATE nationality BLUENAT charismatic false at H5\n",
                3, 5, 0, 0, 2);
        casualtySurvives.submit(new Command.Fire(unitAt(casualtySurvives, "F5", red).id(), h("H5")));
        check(casualtySurvives.state().leaders().stream()
                        .filter(l -> l.name().equals("Sub")).findFirst().orElseThrow().alive(),
                "leader casualty: survives on D6 2+");

        // Nearest-target rule and LOS blocking.
        Engine nearest = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at H5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> nearest.submit(new Command.Fire(unitAt(nearest, "F5", red).id(), h("H5"))),
                "nearest target: farther target rejected");
        // Spine LOS under odd-r: F5->F7 runs along the spine between E6
        // and F6 (F5->H5 is not a spine; G5 is its unique intermediate).
        Engine spineLos = engine("terrain E6 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at F7\n", 3, 0, 0, 0);
        check(spineLos.hasLineOfSight(h("F5"), h("F7")),
                "LOS: spine line past one Woods hex is clear");
        Engine los = engine("terrain E6 WOODS\nterrain F6 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at F7\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> los.submit(new Command.Fire(unitAt(los, "F5", red).id(), h("F7"))),
                "LOS: both spine hexes blocking rejects fire");
        // F5->H5 with Woods in the unique intermediate G5: no LOS.
        Engine rowLos = engine("terrain G5 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at H5\n", 3);
        check(!rowLos.hasLineOfSight(h("F5"), h("H5")),
                "LOS: Woods in unique intermediate G5 blocks F5-H5");

        // Automatic dragoon reactions to fire: stand, trapped (shaken in
        // place), and give way followed by the attacker's own re-aim choice.
        // DR vs LI under fire is DRM -2, so D6 5 stands and D6 1 gives way.
        Engine stand = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at G5\n", 3, 5, 9, 0, 0);
        List<GameEvent> standEvents = stand.submit(
                new Command.Fire(unitAt(stand, "F5", red).id(), h("G5")));
        check(stand.state().pending() == null, "reaction: standing DR asks nobody anything");
        checkEq(Reaction.Band.STAND,
                reactionEvent(standEvents, unitAt(stand, "G5", blue).id()).band(),
                "reaction: DR stand band logged");
        checkEq(2, unitAt(stand, "G5", blue).mp(), "reaction: standing DR takes fire");
        Engine trapped = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit RED GR mp 2 vp 1 nationality REDNAT at G4\n"
                + "unit RED GR mp 2 vp 1 nationality REDNAT at G6\n"
                + "unit RED GR mp 2 vp 1 nationality REDNAT at H5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at G5\n", 3, 1, 9, 0, 0);
        List<GameEvent> trappedEvents = trapped.submit(
                new Command.Fire(unitAt(trapped, "F5", red).id(), h("G5")));
        check(trappedEvents.stream().anyMatch(ev -> ev instanceof GameEvent.GiveWayBlocked),
                "reaction: trapped give-way is logged as blocked");
        checkEq(h("G5"), unitAt(trapped, "G5", blue).hex(),
                "reaction: trapped DR is shaken in place, no MP lost for being trapped");
        checkEq(2, unitAt(trapped, "G5", blue).mp(),
                "reaction: shaken DR still takes the fire itself");
        Engine withdrawOk = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at G5\n", 3, 1);
        withdrawOk.submit(new Command.Fire(unitAt(withdrawOk, "F5", red).id(), h("G5")));
        check(withdrawOk.state().pending() instanceof PendingDecision.TargetChoice,
                "reaction: withdrawal leaves only the attacker's re-aim choice");
        checkEq(red, withdrawOk.state().pending().decidingSide(),
                "reaction: re-aim belongs to the active side");
        check(withdrawOk.state().aliveUnitsAt(h("G5")).stream()
                        .noneMatch(u -> u.side().equals(blue)),
                "reaction: DR withdrew before any fire dice");
        resolveOption(withdrawOk, "Cancel fire");
        check(withdrawOk.state().pending() == null, "reaction: cancelled re-aim completes");

        // R1 advance choice after emptying the hex.
        Engine adv = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 1 vp 1 nationality BLUENAT at G5\n", 3, 9, 0, 0);
        adv.submit(new Command.Fire(unitAt(adv, "F5", red).id(), h("G5")));
        check(adv.state().pending() != null, "advance: offered after R1 fire empties hex");
        checkEq(red, adv.state().pending().decidingSide(),
                "advance: the active side decides its own advance");
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> adv.submit(new Command.EndTurn()), "pending decision blocks other commands");
        adv.submit(new Command.ResolveDecision(0)); // Advance
        checkEq(h("G5"), unitAt(adv, "G5", red).hex(), "advance: attacker advances");
        Engine stay = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 1 vp 1 nationality BLUENAT at G5\n", 3, 9, 0, 0);
        stay.submit(new Command.Fire(unitAt(stay, "F5", red).id(), h("G5")));
        stay.submit(new Command.ResolveDecision(1)); // Stay
        checkEq(h("F5"), unitAt(stay, "F5", red).hex(), "advance: attacker may stay");

        // Skirmish: move then fire, and fire then move.
        Engine skirmish = engine("unit RED SK mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at H6\n", 3, 9, 0, 0);
        skirmish.submit(new Command.Skirmish(unitAt(skirmish, "F5", red).id(), false,
                List.of(h("F6")), h("H6")));
        checkEq(h("F6"), unitAt(skirmish, "F6", red).hex(), "skirmish: moved 1");
        checkEq(2, unitAt(skirmish, "H6", blue).mp(), "skirmish: fired after moving");
        Engine skirmish2 = engine("unit RED SK mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n", 3, 9, 0, 0);
        skirmish2.submit(new Command.Skirmish(unitAt(skirmish2, "F5", red).id(), true,
                List.of(h("F6")), h("G5")));
        checkEq(2, unitAt(skirmish2, "G5", blue).mp(), "skirmish: fired first");
        checkEq(h("F6"), unitAt(skirmish2, "F6", red).hex(), "skirmish: moved after firing");
    }

    private static void turnFlowTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");
        // AC storage and consumption next turn.
        Engine e = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n", 3, 3, 3);
        e.submit(new Command.EndTurn());
        checkEq(2, e.state().capStored(red), "storage: idle AC stores its rating");
        check(e.canAttemptSeize(), "storage: seize possible for second player");
        e.submit(new Command.EndTurn());
        checkEq(2, e.state().turn(), "turn counter advances");
        checkEq(4 + 2 + 2, e.state().capAvailable(), "storage: stored CAP added to next turn");
        checkEq(0, e.state().capStored(red), "storage: stored CAP consumed");

        // AC that moved stores nothing.
        Engine moved = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n", 3, 3);
        moved.submit(new Command.MoveLeader(moved.state().armyCommander(red).id(), List.of(h("B1"))));
        moved.submit(new Command.EndTurn());
        checkEq(0, moved.state().capStored(red), "storage: AC that moved stores nothing");

        // Seize initiative: success swaps turn order, costs 1 stored CAP.
        Engine seize = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n", 3, 3, 6, 1, 3);
        seize.submit(new Command.EndTurn());
        seize.submit(new Command.EndTurn(true)); // BLUE 6+2, RED 1+2
        checkEq(blue, seize.state().activeSide(), "seize: winner takes first turn");
        checkEq(blue, seize.state().initiativeHolder(), "seize: dynamic holder");
        checkEq(5 + 2 + 2, seize.state().capAvailable(), "seize: current CAP spent, storage unchanged");
        checkEq(1, seize.state().seizeAttemptsUsed(blue), "seize: attempt counted");

        // Seize tie goes to the first player.
        Engine tie = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n", 3, 3, 4, 4, 3);
        tie.submit(new Command.EndTurn());
        tie.submit(new Command.EndTurn(true)); // both 4+2
        checkEq(red, tie.state().activeSide(), "seize: tie goes to first player");

        // AC replacement: attempt, fail, paid retry, success.
        String noAc = """
                scenario NoAc
                turns 6
                first RED
                side RED baseCap 4
                side BLUE baseCap 5
                leader RED Sub rating 1 subordinateRating 2 role SUBORDINATE nationality REDNAT charismatic false at F5
                leader BLUE BlueAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality BLUENAT charismatic false at M9
                unit RED LI mp 4 vp 1 nationality REDNAT at F5
                victory RED vp-at-least 99
                victory BLUE vp-at-least 99
                timeout DRAW
                """;
        Engine repl = new Engine(DataLoader.parseScenario("noac.scenario", noAc),
                syntheticCharts(), new ScriptedDice(3, 6, 2));
        check(repl.state().pending() != null, "AC replacement offered after CAP roll");
        int capBeforeRetry = repl.state().capAvailable();
        repl.submit(new Command.ResolveDecision(0)); // attempt, die 6 > rating 2: fail
        check(repl.state().pending() != null, "AC replacement: paid retry offered");
        repl.submit(new Command.ResolveDecision(0)); // retry, die 2 <= 2: success
        check(repl.state().armyCommander(red) != null, "AC replacement: new AC promoted");
        checkEq(capBeforeRetry - 1, repl.state().capAvailable(), "AC replacement: retry costs 1 CAP");

        // CAP reduction: unit beginning in AC hex acts at -1 CAP, once per turn.
        Engine red2 = engine("unit RED LI mp 4 vp 1 nationality REDNAT at A1\n"
                + "unit RED GR mp 3 vp 1 nationality REDNAT at F5\n", 3);
        Unit acUnit = unitAt(red2, "A1", red);
        int capBefore = red2.state().capAvailable();
        red2.submit(new Command.UseCapReduction(acUnit.id()));
        red2.submit(new Command.MoveUnit(acUnit.id(), List.of(h("A2"))));
        checkEq(capBefore, red2.state().capAvailable(), "CAP reduction: move discounted to 0");
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> red2.submit(new Command.UseCapReduction(unitAt(red2, "F5", red).id())),
                "CAP reduction: only once per turn");
        Engine red3 = engine("unit RED GR mp 3 vp 1 nationality REDNAT at F5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> red3.submit(new Command.UseCapReduction(unitAt(red3, "F5", red).id())),
                "CAP reduction: unit must begin in AC hex");

        // Victory checked after the player turn.
        String victoryText = """
                scenario VictoryTest
                turns 6
                first RED
                side RED baseCap 4
                side BLUE baseCap 5
                leader RED RedAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality REDNAT charismatic false at A1
                leader BLUE BlueAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality BLUENAT charismatic false at M9
                unit RED LI mp 4 vp 1 nationality REDNAT at F5
                unit BLUE GR mp 1 vp 1 nationality BLUENAT at G5
                victory RED vp-at-least 1
                victory BLUE vp-at-least 99
                timeout BOTH_LOSE
                """;
        Engine vic = new Engine(DataLoader.parseScenario("vic.scenario", victoryText),
                syntheticCharts(), new ScriptedDice(3, 9, 0, 0));
        vic.submit(new Command.Fire(unitAt(vic, "F5", red).id(), h("G5")));
        check(vic.state().phase() != GameState.Phase.GAME_OVER,
                "victory: not declared mid-turn");
        if (vic.state().pending() != null) vic.submit(new Command.ResolveDecision(1)); // stay
        vic.submit(new Command.EndTurn());
        checkEq(GameState.Phase.GAME_OVER, vic.state().phase(), "victory: declared after turn");
        checkEq(red, vic.state().winner(), "victory: correct winner");

        // Timeout: both lose.
        String timeoutText = victoryText.replace("turns 6", "turns 1")
                .replace("victory RED vp-at-least 1", "victory RED vp-at-least 99");
        Engine timeout = new Engine(DataLoader.parseScenario("timeout.scenario", timeoutText),
                syntheticCharts(), new ScriptedDice(3, 3));
        timeout.submit(new Command.EndTurn());
        timeout.submit(new Command.EndTurn());
        checkEq(GameState.Phase.GAME_OVER, timeout.state().phase(), "timeout: game over at turn limit");
        check(timeout.state().winner() == null, "timeout: both lose has no winner");
    }

    private static void closeCombatTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");
        // Stand: SK vs LI in the clear is DRM -3, so only D6 6 stands.
        // Defensive fire, then attacker dice; nobody is asked anything.
        Engine e = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 3 vp 1 nationality BLUENAT at G5\n",
                3, 6, 0, 0, 0, 9, 0, 0);
        int skId = unitAt(e, "G5", blue).id();
        List<GameEvent> eEvents = e.submit(
                new Command.CloseCombat(unitAt(e, "F5", red).id(), h("G5")));
        checkEq(Reaction.Band.STAND, reactionEvent(eEvents, skId).band(),
                "close: automatic stand reaction");
        checkEq(2, unitAt(e, "G5", blue).mp(), "close: attacker dice hit defender");
        checkEq(h("F5"), unitAt(e, "F5", red).hex(), "close: no advance while hex occupied");
        check(e.state().pending() == null, "close: sequence completes with no decision");

        // Shaken formed infantry: no defensive fire, automatic retreat
        // after the attacker's dice, mandatory advance. GR vs LI is DRM -2.
        Engine retreat = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n",
                3, 1, 0, 0, 0);
        List<GameEvent> retreatEvents = retreat.submit(
                new Command.CloseCombat(unitAt(retreat, "F5", red).id(), h("G5")));
        checkEq(0L, retreatEvents.stream()
                        .filter(ev -> ev instanceof GameEvent.DiceRolled d
                                && d.kind() == CombatKind.DEFENSIVE).count(),
                "close: shaken defender gives no defensive fire");
        check(retreatEvents.stream().anyMatch(ev -> ev instanceof GameEvent.Retreated),
                "close: shaken defender retreats automatically after the dice");
        check(retreat.state().aliveUnitsAt(h("G5")).stream().allMatch(u -> u.side().equals(red)),
                "close retreat: defender left, attacker advanced");
        checkEq(h("G5"), unitAt(retreat, "G5", red).hex(), "close: mandatory advance into emptied hex");
        check(retreat.state().pending() == null, "close retreat: no destination decision");

        // Light troops giving way withdraw before any combat dice.
        Engine withdraw = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 3 vp 1 nationality BLUENAT at G5\n", 3, 1);
        List<GameEvent> withdrawEvents = withdraw.submit(
                new Command.CloseCombat(unitAt(withdraw, "F5", red).id(), h("G5")));
        check(withdrawEvents.stream().noneMatch(ev -> ev instanceof GameEvent.DiceRolled),
                "close withdraw: vacated hex means no combat dice");
        checkEq(h("G5"), unitAt(withdraw, "G5", red).hex(), "close withdraw: attacker advances");
        check(withdraw.state().units().stream()
                        .filter(u -> u.side().equals(blue)).allMatch(u -> u.mp() == 3),
                "close withdraw: defender unharmed");

        // Infantry + cannon stack: the LI rolls and stands (DRM +1, D6 2),
        // artillery never rolls and stands in close combat; both
        // defensive-fire.
        Engine stack = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE AR mp 4 vp 1 nationality BLUENAT at G5\n",
                3, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        int arId = stack.state().units().stream().filter(u -> u.type() == UnitType.AR)
                .findFirst().orElseThrow().id();
        List<GameEvent> stackEvents = stack.submit(
                new Command.CloseCombat(unitAt(stack, "F5", red).id(), h("G5")));
        checkEq(0, reactionEvent(stackEvents, arId).die(),
                "close: artillery reaction uses no die");
        checkEq(Reaction.Band.STAND, reactionEvent(stackEvents, arId).band(),
                "close: artillery stands");
        long defensiveRolls = stackEvents.stream()
                .filter(ev -> ev instanceof GameEvent.DiceRolled d && d.kind() == CombatKind.DEFENSIVE).count();
        checkEq(2L, defensiveRolls, "close: both stacked defenders defensive-fire");

        // Inferior Horsemen: -1 defensive fire die. DR vs LI close is
        // DRM -1, so D6 4 stands.
        Engine infHorse = engine("ssr BLUE INFERIOR_HORSEMEN\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at G5\n",
                3, 4, 0, 0, 0, 0, 0);
        List<GameEvent> ihEvents = infHorse.submit(
                new Command.CloseCombat(unitAt(infHorse, "F5", red).id(), h("G5")));
        GameEvent.DiceRolled defensive = ihEvents.stream()
                .filter(ev -> ev instanceof GameEvent.DiceRolled d && d.kind() == CombatKind.DEFENSIVE)
                .map(ev -> (GameEvent.DiceRolled) ev).findFirst().orElseThrow();
        checkEq(2, defensive.dice().size(), "close: Inferior Horsemen -1 defensive die (all combat)");
    }

    private static void chargeTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");
        // Charge vs infantry: LI stands (DRM +1, D6 2), defensive fire,
        // attacker dice with +1 clear bonus.
        Engine e = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n",
                3, 2, 0, 0, 0, 6, 5, 0);
        int cap = e.state().capAvailable();
        List<GameEvent> events = e.submit(new Command.Charge(unitAt(e, "F5", red).id(), h("H5"), List.of(h("G5"))));
        checkEq(cap - 2, e.state().capAvailable(), "charge: costs 2 CAP");
        checkEq(h("G5"), unitAt(e, "G5", red).hex(), "charge: moved adjacent");
        checkEq(3, unitAt(e, "H5", blue).mp(), "charge: +1 clear-terrain DRM makes 6 hit");
        checkEq(1, lastDice(events).totalDrm(), "charge: horsemen clear bonus modifier");

        // Charge vs cannon: artillery is shaken with no die, gives no
        // defensive fire, retreats automatically after the dice, and the
        // charger advances.
        Engine cannon = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE AR mp 4 vp 1 nationality BLUENAT at H5\n",
                3, 0, 0, 0);
        int cannonId = unitAt(cannon, "H5", blue).id();
        List<GameEvent> cannonEvents = cannon.submit(
                new Command.Charge(unitAt(cannon, "F5", red).id(), h("H5"), List.of(h("G5"))));
        checkEq(0, reactionEvent(cannonEvents, cannonId).die(),
                "charge vs cannon: no reaction die");
        checkEq(Reaction.Band.GIVE_WAY, reactionEvent(cannonEvents, cannonId).band(),
                "charge vs cannon: shaken band");
        check(cannonEvents.stream().noneMatch(ev -> ev instanceof GameEvent.DiceRolled d
                        && d.kind() == CombatKind.DEFENSIVE),
                "charge vs cannon: no defensive fire");
        check(cannon.state().pending() == null, "charge vs cannon: no retreat decision");
        checkEq(h("H5"), unitAt(cannon, "H5", red).hex(), "charge vs cannon: attacker advances");

        // Horsemen giving way to a heavier charge withdraw before combat.
        // DR vs CV charge is DRM -2.
        Engine withdraw = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at H5\n", 3, 1);
        List<GameEvent> withdrawEvents = withdraw.submit(
                new Command.Charge(unitAt(withdraw, "F5", red).id(), h("H5"), List.of(h("G5"))));
        check(withdrawEvents.stream().noneMatch(ev -> ev instanceof GameEvent.DiceRolled),
                "charge withdraw: no combat dice in a vacated hex");
        check(withdraw.state().pending() == null, "charge: no horsemen reaction choice");
        checkEq(h("H5"), unitAt(withdraw, "H5", red).hex(), "charge withdraw: attacker advances into vacated hex");
        check(withdraw.state().units().stream().filter(u -> u.side().equals(blue))
                .allMatch(u -> u.mp() == 3), "charge withdraw: defender unharmed");

        // The same dragoons on D6 5 stand, defensive-fire and take the charge.
        Engine stand = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at H5\n",
                3, 5, 0, 0, 0, 9, 0, 0);
        List<GameEvent> standEvents = stand.submit(
                new Command.Charge(unitAt(stand, "F5", red).id(), h("H5"), List.of(h("G5"))));
        check(standEvents.stream().anyMatch(ev -> ev instanceof GameEvent.DiceRolled d
                        && d.kind() == CombatKind.DEFENSIVE),
                "charge stand: standing horsemen defensive-fire");
        checkEq(2, unitAt(stand, "H5", blue).mp(), "charge stand: defender takes the hit");

        // Firm horsemen countercharge: CV vs CV is DRM +1, so D6 4 is firm.
        // Both charge pools are rolled before either side's hits land.
        Engine counter = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE CV mp 3 vp 1 nationality BLUENAT at H5\n",
                3, 4, 9, 0, 0, 9, 0, 0);
        int counterId = unitAt(counter, "H5", blue).id();
        List<GameEvent> counterEvents = counter.submit(
                new Command.Charge(unitAt(counter, "F5", red).id(), h("H5"), List.of(h("G5"))));
        checkEq(Reaction.Band.FIRM, reactionEvent(counterEvents, counterId).band(),
                "counter-charge: firm band");
        checkEq(2L, counterEvents.stream()
                        .filter(ev -> ev instanceof GameEvent.DiceRolled d
                                && d.kind() == CombatKind.CHARGE).count(),
                "counter-charge: two charge pools, no defensive fire");
        checkEq(2, unitAt(counter, "G5", red).mp(), "counter-charge: attacker takes simultaneous hit");
        checkEq(2, unitAt(counter, "H5", blue).mp(), "counter-charge: defender takes simultaneous hit");

        // Illegal charges: through stop terrain, beyond charge range.
        Engine stop = engine("terrain G5 WOODS\n"
                + "unit RED HU mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at I5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> stop.submit(new Command.Charge(unitAt(stop, "F5", red).id(), h("I5"),
                        List.of(h("G5"), h("H5")))),
                "charge: through stop terrain rejected");
        Engine range = engine("unit RED CV mp 3 vp 1 nationality REDNAT at D5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at H5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> range.submit(new Command.Charge(unitAt(range, "D5", red).id(), h("H5"),
                        List.of(h("E5"), h("F5"), h("G5")))),
                "charge: beyond charge range rejected");

        // Cannons are exempt from the nearest-target rule.
        // Nearer enemy at F6 (adjacent, off the F5-H5 line; a unit in G5
        // would block LOS to H5 entirely under odd-r). The SK under artillery
        // fire is DRM -3 and stands only on D6 6.
        Engine cannonFire = engine("unit RED AR mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at F6\n"
                + "unit BLUE SK mp 3 vp 1 nationality BLUENAT at H5\n", 3, 6, 9, 0, 0);
        cannonFire.submit(new Command.Fire(unitAt(cannonFire, "F5", red).id(), h("H5")));
        checkEq(2, unitAt(cannonFire, "H5", blue).mp(), "fire: cannon may fire past nearest target");
    }

    private static void actionCostTests() {
        Side red = new Side("RED");
        // Close Combat CAP: 3 for LI, 2 for CV (Actions Table).
        Engine liClose = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n", 3, 1, 0, 0, 0);
        int cap = liClose.state().capAvailable();
        liClose.submit(new Command.CloseCombat(unitAt(liClose, "F5", red).id(), h("G5")));
        checkEq(cap - 3, liClose.state().capAvailable(), "CAP: Close Combat costs 3 for Infantry");
        Engine cvClose = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n", 3, 1, 0, 0, 0);
        cap = cvClose.state().capAvailable();
        cvClose.submit(new Command.CloseCombat(unitAt(cvClose, "F5", red).id(), h("G5")));
        checkEq(cap - 2, cvClose.state().capAvailable(), "CAP: Close Combat costs 2 for Horsemen");
        // Cannons cannot declare Close Combat.
        Engine cannon = engine("unit RED AR mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> cannon.submit(new Command.CloseCombat(unitAt(cannon, "F5", red).id(), h("G5"))),
                "close: cannons cannot declare close combat");
        // Skirmish eligibility and cost: SK may, LI/GR may not; cost 2.
        Engine irSkirmish = engine("unit RED SK mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at H6\n", 3, 0, 0, 0);
        cap = irSkirmish.state().capAvailable();
        irSkirmish.submit(new Command.Skirmish(unitAt(irSkirmish, "F5", red).id(), false,
                List.of(h("F6")), h("H6")));
        checkEq(cap - 2, irSkirmish.state().capAvailable(), "CAP: Skirmish costs 2");
        Engine liSkirmish = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> liSkirmish.submit(new Command.Skirmish(unitAt(liSkirmish, "F5", red).id(), false,
                        List.of(h("F6")), h("G5"))),
                "skirmish: LI not eligible");
        Engine miSkirmish = engine("unit RED GR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> miSkirmish.submit(new Command.Skirmish(unitAt(miSkirmish, "F5", red).id(), false,
                        List.of(h("F6")), h("G5"))),
                "skirmish: GR (infantry) not eligible");
        // Parser: per-type override lines.
        ChartData parsed = new ChartData();
        DataLoader.parseUnits(parsed, "u.txt",
                "action CLOSE cap 2\naction CLOSE cap 3 types GR,LI,EL\n");
        checkEq(2, parsed.requireActionCap("CLOSE", UnitType.CV), "parser: base action CAP");
        checkEq(3, parsed.requireActionCap("CLOSE", UnitType.GR), "parser: per-type CAP override");
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseUnits(new ChartData(), "u.txt", "action CLOSE cap 3 types XX\n"),
                "parser: bad type in CAP override rejected");

        // CAP_COST_AT_MOST, restored for future trait data (no shipped
        // trait uses it, and this synthetic trait is test-only: the
        // 15-entry catalogue check below reads a fresh syntheticCharts()).
        ChartData capped = syntheticCharts();
        DataLoader.parseSsr(capped, "ssr.txt", """
                ssr TEST_CAP_CAP effect CAP_COST_AT_MOST CLOSE 2 INFANTRY
                ssr TEST_CAP_CAP effect CAP_COST_AT_MOST MOVE 1 AR
                ssr TEST_CAP_CAP effect CAP_COST_AT_MOST FIRE 5 INFANTRY
                """);
        Engine capCap = new Engine(scenario("ssr RED TEST_CAP_CAP nationality=REDNAT\n"
                + "ssr RED RIGID_ARTILLERY\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit RED LI mp 4 vp 1 nationality OTHERNAT at C5\n"
                + "unit RED AR mp 2 vp 1 nationality REDNAT at D5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n"),
                capped, new ScriptedDice(3));
        checkEq(2, capCap.capCost(new Command.CloseCombat(
                unitAt(capCap, "F5", red).id(), h("G5"))),
                "CAP_COST_AT_MOST: Infantry Close Combat 3 capped to 2");
        checkEq(3, capCap.capCost(new Command.CloseCombat(
                unitAt(capCap, "C5", red).id(), h("G5"))),
                "CAP_COST_AT_MOST: nationality= scope leaves the other contingent at 3");
        checkEq(1, capCap.capCost(new Command.MoveUnit(
                unitAt(capCap, "D5", red).id(), List.of(h("D6")))),
                "CAP_COST_AT_MOST: caps after the MOVE_CAP_COST override (Rigid AR 2 -> 1)");
        checkEq(1, capCap.capCost(new Command.Fire(
                unitAt(capCap, "F5", red).id(), h("G5"))),
                "CAP_COST_AT_MOST: a cap above the base cost never raises it");
        check(capCap.previewCombat(unitAt(capCap, "F5", red).id(),
                CombatKind.CLOSE, h("G5")) != null,
                "CAP_COST_AT_MOST: combat pipeline knows the code (no unknown-effect refusal)");
        Engine capSubmit = new Engine(scenario("ssr RED TEST_CAP_CAP\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n"),
                capped, new ScriptedDice(3, 1, 0, 0, 0));
        int capBeforeClose = capSubmit.state().capAvailable();
        capSubmit.submit(new Command.CloseCombat(
                unitAt(capSubmit, "F5", red).id(), h("G5")));
        checkEq(capBeforeClose - 2, capSubmit.state().capAvailable(),
                "CAP_COST_AT_MOST: the submitted Close Combat really spends 2 CAP");
        // Validator: only unit actions, non-negative cap, known scope.
        try {
            Path dir = java.nio.file.Files.createTempDirectory("roundshot-cap-cap");
            java.nio.file.Files.createDirectories(dir.resolve("charts"));
            java.nio.file.Files.createDirectories(dir.resolve("scenarios"));
            java.nio.file.Files.writeString(dir.resolve("charts/ssr.txt"),
                    "ssr OK_TRAIT effect CAP_COST_AT_MOST CLOSE 2 INFANTRY\n"
                    + "ssr BAD_ACTION effect CAP_COST_AT_MOST RALLY 0 INFANTRY\n"
                    + "ssr BAD_CAP effect CAP_COST_AT_MOST CLOSE -1 INFANTRY\n");
            List<String> errors = DataLoader.validate(dir).errors();
            check(errors.stream().noneMatch(e -> e.contains("OK_TRAIT")),
                    "CAP_COST_AT_MOST: well-formed line validates: " + errors);
            check(errors.stream().anyMatch(e -> e.contains("BAD_ACTION"))
                    && errors.stream().anyMatch(e -> e.contains("BAD_CAP")),
                    "CAP_COST_AT_MOST: non-unit action and negative cap are errors: " + errors);
        } catch (java.io.IOException e) {
            check(false, "CAP_COST_AT_MOST validator temp data: " + e);
        }
        checkEq(15, syntheticCharts().ssrDefs().size(),
                "CAP_COST_AT_MOST: catalogue still 15, no trait added");
    }

    private static void ambushTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");
        // Automatic successful ambush from woods: no offer, no decline, and
        // no reaction roll for the mover -- the ambush is the reaction.
        Engine e = engine("terrain G5 WOODS\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 3 vp 1 nationality BLUENAT at G5\n",
                3, 2, 9, 0, 0);
        List<GameEvent> ambushEvents = e.submit(
                new Command.MoveUnit(unitAt(e, "F5", red).id(), List.of(h("F6"))));
        check(e.state().pending() == null, "ambush: automatic, never offered");
        check(ambushEvents.stream().anyMatch(ev -> ev instanceof GameEvent.AmbushAttempt a
                        && a.die() == 2),
                "ambush: attempt logged with its die");
        check(ambushEvents.stream().noneMatch(ev -> ev instanceof GameEvent.DefenderReaction),
                "ambush: mover rolls no reaction");
        checkEq(2, unitAt(e, "F6", red).mp(), "ambush: close-combat dice hit mover");

        // A qualified ambusher always attempts it; D6 3-5 simply fails and
        // still consumes the once-per-turn allowance.
        Engine failed = engine("terrain G5 WOODS\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 3 vp 1 nationality BLUENAT at G5\n", 3, 4);
        int ambusherId = unitAt(failed, "G5", blue).id();
        failed.submit(new Command.MoveUnit(unitAt(failed, "F5", red).id(), List.of(h("F6"))));
        checkEq(3, unitAt(failed, "F6", red).mp(), "ambush: D6 4 has no effect");
        check(failed.state().ambushUsedThisTurn().contains(ambusherId),
                "ambush: failed attempt still consumes the allowance");

        // Ambush roll 6: ambusher loses 1 MP.
        Engine fumble = engine("terrain G5 WOODS\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 3 vp 1 nationality BLUENAT at G5\n", 3, 6);
        fumble.submit(new Command.MoveUnit(unitAt(fumble, "F5", red).id(), List.of(h("F6"))));
        checkEq(2, unitAt(fumble, "G5", blue).mp(), "ambush: roll 6 costs ambusher 1 MP");

        // Green infantry cannot ambush; Clear terrain does not qualify.
        Engine lowQuality = engine("terrain G5 WOODS\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        List<GameEvent> lowEvents = lowQuality.submit(
                new Command.MoveUnit(unitAt(lowQuality, "F5", red).id(), List.of(h("F6"))));
        check(lowEvents.stream().noneMatch(ev -> ev instanceof GameEvent.AmbushAttempt),
                "ambush: Green infantry cannot ambush");
        Engine clear = engine("unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        List<GameEvent> clearEvents = clear.submit(
                new Command.MoveUnit(unitAt(clear, "F5", red).id(), List.of(h("F6"))));
        check(clearEvents.stream().noneMatch(ev -> ev instanceof GameEvent.AmbushAttempt),
                "ambush: Clear terrain does not qualify");
    }

    private static void miscTests(Path dataDir) throws Exception {
        Side red = new Side("RED"), blue = new Side("BLUE");
        Engine chargeAdjacent = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> chargeAdjacent.submit(new Command.Charge(
                        unitAt(chargeAdjacent, "F5", red).id(), h("G5"), List.of())),
                "charge: may not start adjacent to enemy");

        // Unknown ("?") chart values refuse rather than guess; CAP unspent.
        ChartData unknownCharts = syntheticCharts();
        unknownCharts.putBattleCell(UnitType.LI, CombatKind.FIRE1,
                new ChartData.BattleCell(null, null, null));
        Engine unknown = new Engine(scenario("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n"),
                unknownCharts, new ScriptedDice(3));
        int unknownCap = unknown.state().capAvailable();
        checkThrows(Exceptions.UnknownDataException.class,
                () -> unknown.submit(new Command.Fire(unitAt(unknown, "F5", red).id(), h("G5"))),
                "unknown battle-chart cell refuses fire");
        checkEq(unknownCap, unknown.state().capAvailable(), "unknown data: CAP unspent");

        // Blank chart cell (absent line) is illegal, not unknown: GR cannot
        // fire at R2 on the battle table (shipped data).
        DataLoader.LoadedData shipped = DataLoader.loadAll(dataDir);
        String battlesText = """
                scenario BattlesTest
                chart BATTLES
                turns 6
                first RED
                side RED baseCap 4
                side BLUE baseCap 5
                leader RED RedAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality REDNAT charismatic false at A1
                leader BLUE BlueAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality BLUENAT charismatic false at M9
                unit RED GR mp 2 vp 0.5 nationality REDNAT at F5
                unit BLUE GR mp 2 vp 0.5 nationality BLUENAT at H5
                victory RED vp-at-least 99
                victory BLUE vp-at-least 99
                timeout DRAW
                """;
        Engine blank = new Engine(DataLoader.parseScenario("battles.scenario", battlesText),
                shipped.charts(), new ScriptedDice(3));
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> blank.submit(new Command.Fire(unitAt(blank, "F5", red).id(), h("H5"))),
                "blank chart cell: GR cannot fire at R2 on the battle table");

        // Determinism: same seed + same commands = same event log.
        String extra = "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at H5\n";
        Engine a = new Engine(scenario(extra), syntheticCharts(), new SeededRng(42));
        Engine b = new Engine(scenario(extra), syntheticCharts(), new SeededRng(42));
        for (Engine eng : List.of(a, b)) {
            eng.submit(new Command.Fire(unitAt(eng, "F5", red).id(), h("H5")));
            eng.submit(new Command.EndTurn());
            eng.submit(new Command.EndTurn());
        }
        checkEq(a.state().eventLog().toString(), b.state().eventLog().toString(),
                "determinism: same seed + commands = same events");

        // State copy independence.
        Engine original = engine(extra, 3, 3);
        GameState copy = original.state().copy();
        Engine copyEngine = new Engine(copy, new ScriptedDice(3));
        copyEngine.submit(new Command.MoveUnit(unitAt(copyEngine, "F5", red).id(), List.of(h("F6"))));
        checkEq(h("F5"), unitAt(original, "F5", red).hex(), "copy: original untouched by copy mutation");
        checkEq(h("F6"), unitAt(copyEngine, "F6", red).hex(), "copy: copy mutated independently");

        // Legal command enumeration.
        Engine legal = engine(extra, 3);
        List<Command> commands = legal.legalCommands();
        check(commands.stream().anyMatch(c -> c instanceof Command.EndTurn), "legal: EndTurn enumerated");
        check(commands.stream().anyMatch(c -> c instanceof Command.MoveUnit), "legal: moves enumerated");
        check(commands.stream().anyMatch(c -> c instanceof Command.Fire), "legal: fire enumerated");
        check(commands.stream().anyMatch(c -> c instanceof Command.CloseCombat) == false,
                "legal: no close combat at range 2");

        // Charge + Skirmish enumeration (needed before any AI): a Cavalry two
        // hexes from the enemy can charge it and skirmish against it; every
        // enumerated command must actually be accepted by a fresh copy.
        Engine chargeLegal = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at H5\n", 3);
        List<Command> chargeCommands = chargeLegal.legalCommands();
        check(chargeCommands.stream().anyMatch(c -> c instanceof Command.Charge),
                "legal: charge enumerated");
        check(chargeCommands.stream().anyMatch(c -> c instanceof Command.Skirmish),
                "legal: skirmish enumerated");
        check(chargeCommands.stream().filter(c -> c instanceof Command.Charge
                        || c instanceof Command.Skirmish)
                .allMatch(c -> {
                    try {
                        new Engine(chargeLegal.state().copy(), new SeededRng(7)).submit(c);
                        return true;
                    } catch (RuntimeException ex) {
                        return false;
                    }
                }), "legal: every enumerated charge/skirmish is accepted on a copy");
        // Adjacent start: charge must not be enumerated.
        Engine adjacent = engine("unit RED CV mp 3 vp 1 nationality REDNAT at G5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at H5\n", 3);
        check(adjacent.legalCommands().stream().noneMatch(c -> c instanceof Command.Charge),
                "legal: no charge from adjacent start");

        // VP hexes are computed from occupation, not accumulated.
        Engine vpHex = engine("vphex F5 1\nunit RED LI mp 4 vp 1 nationality REDNAT at F5\n", 3);
        checkEq(1.0, vpHex.state().totalVp(red), "VP hex: held hex scores");
        vpHex.submit(new Command.MoveUnit(unitAt(vpHex, "F5", red).id(), List.of(h("F6"))));
        checkEq(0.0, vpHex.state().totalVp(red), "VP hex: leaving loses the VP");
        check(vpHex.state().checkInvariants().isEmpty(), "invariants hold at end of misc tests");
    }

    private static GameEvent.DiceRolled diceOfKind(List<GameEvent> events, CombatKind kind) {
        return events.stream().filter(ev -> ev instanceof GameEvent.DiceRolled d && d.kind() == kind)
                .map(ev -> (GameEvent.DiceRolled) ev).reduce((a, b) -> b).orElseThrow();
    }

    /** Scenario traits (synthetic charts carry the 15-trait catalogue). */
    private static void ssrTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");

        // Bayonet Doctrine: Infantry +1 die in Close Combat.
        Engine bayonet = engine("ssr RED BAYONET_DOCTRINE\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 5, 0, 0, 0, 0, 0, 0, 0);
        // GR vs LI is reaction DRM -2: D6 5 stands and defensive-fires.
        List<GameEvent> bayonetEvents = bayonet.submit(
                new Command.CloseCombat(unitAt(bayonet, "F5", red).id(), h("G5")));
        checkEq(4, diceOfKind(bayonetEvents, CombatKind.CLOSE).dice().size(),
                "SSR Bayonet Doctrine: +1 close-combat die");

        // Fortified City: -2 dice into Town, no Close Combat / Charge targeting.
        Engine fortified = engine("terrain G5 TOWN\nssr BLUE FORTIFIED_CITY\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0);
        checkEq(1, lastDice(fortified.submit(new Command.Fire(
                unitAt(fortified, "F5", red).id(), h("G5")))).dice().size(),
                "SSR Fortified City: attack into Town rolls 2 fewer dice");
        Engine fortifiedClose = engine("terrain G5 TOWN\nssr BLUE FORTIFIED_CITY\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> fortifiedClose.submit(new Command.CloseCombat(
                        unitAt(fortifiedClose, "F5", red).id(), h("G5"))),
                "SSR Fortified City: Close Combat into Town prohibited");
        Engine fortifiedCharge = engine("terrain H5 TOWN\nssr BLUE FORTIFIED_CITY\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at H5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> fortifiedCharge.submit(new Command.Charge(
                        unitAt(fortifiedCharge, "F5", red).id(), h("H5"), List.of(h("G5")))),
                "SSR Fortified City: Charge into Town prohibited");

        // Pikes: Horsemen charging pike Infantry in Clear get no +1 DRM;
        // pike DRM applies at R1-R2 only, not R3.
        Engine pikesCharge = engine("ssr BLUE INFANTRY_WITH_PIKES\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n", 3, 2, 0, 0, 0, 6, 0, 0);
        List<GameEvent> pikesEvents = pikesCharge.submit(new Command.Charge(
                unitAt(pikesCharge, "F5", red).id(), h("H5"), List.of(h("G5"))));
        checkEq(0, diceOfKind(pikesEvents, CombatKind.CHARGE).totalDrm(),
                "SSR Pikes: no clear-terrain charge DRM vs pike Infantry");
        checkEq(4, unitAt(pikesCharge, "H5", blue).mp(), "SSR Pikes: charge die 6 misses at 7+");
        checkEq(-1, diceOfKind(pikesEvents, CombatKind.DEFENSIVE).totalDrm(),
                "SSR Pikes: -1 DRM on Defensive Fire (R1)");
        Engine pikesR3 = engine("ssr RED INFANTRY_WITH_PIKES\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at I5\n", 3, 0, 0, 0);
        checkEq(0, lastDice(pikesR3.submit(new Command.Fire(
                unitAt(pikesR3, "F5", red).id(), h("I5")))).totalDrm(),
                "SSR Pikes: no DRM at R3");

        // Inferior / Superior Horsemen: all combat kinds.
        Engine infHorseFire = engine("ssr RED INFERIOR_HORSEMEN\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0);
        // Formed infantry does not react to fire; attacker DR fires.
        checkEq(2, lastDice(infHorseFire.submit(new Command.Fire(
                unitAt(infHorseFire, "F5", red).id(), h("G5")))).dice().size(),
                "SSR Inferior Horsemen: -1 fire die");
        Engine supHorse = engine("ssr RED SUPERIOR_HORSEMEN\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0, 0);
        checkEq(4, lastDice(supHorse.submit(new Command.Fire(
                unitAt(supHorse, "F5", red).id(), h("G5")))).dice().size(),
                "SSR Superior Horsemen: +1 fire die");

        // Inferior Infantry: -1 die firing and in Close Combat.
        Engine infInf = engine("ssr RED INFERIOR_INFANTRY\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0);
        checkEq(2, lastDice(infInf.submit(new Command.Fire(
                unitAt(infInf, "F5", red).id(), h("G5")))).dice().size(),
                "SSR Inferior Infantry: -1 fire die");

        // Matchlock Infantry: Close Combat scope (1-MP GR rolls a single
        // die), and assignment-level types= scope for SK. GR vs GR is
        // reaction DRM -1, so D6 4 stands.
        Engine matchClose = engine("ssr RED MATCHLOCK_INFANTRY\n"
                + "unit RED GR mp 1 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 4, 0, 0, 0, 0);
        checkEq(1, diceOfKind(matchClose.submit(
                        new Command.CloseCombat(unitAt(matchClose, "F5", red).id(), h("G5"))),
                CombatKind.CLOSE).dice().size(),
                "SSR Matchlock: 1-MP Green infantry rolls 1 die in Close Combat");
        Engine matchScoped = engine("ssr RED MATCHLOCK_INFANTRY types=SK\n"
                + "unit RED SK mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0);
        checkEq(2, lastDice(matchScoped.submit(new Command.Fire(
                unitAt(matchScoped, "F5", red).id(), h("G5")))).dice().size(),
                "SSR scoped assignment: types=SK extends Matchlock to Skirmishers");
        Engine matchUnscoped = engine("ssr RED MATCHLOCK_INFANTRY\n"
                + "unit RED SK mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0);
        checkEq(3, lastDice(matchUnscoped.submit(new Command.Fire(
                unitAt(matchUnscoped, "F5", red).id(), h("G5")))).dice().size(),
                "SSR Matchlock: Skirmishers not covered by default INFANTRY scope");

        // Rigid Artillery: Move costs 2 CAP; forced Retreat destroys.
        Engine rigidMove = engine("ssr RED RIGID_ARTILLERY\n"
                + "unit RED AR mp 2 vp 1 nationality REDNAT at F5\n", 3);
        int rigidCap = rigidMove.state().capAvailable();
        rigidMove.submit(new Command.MoveUnit(unitAt(rigidMove, "F5", red).id(), List.of(h("F6"))));
        checkEq(rigidCap - 2, rigidMove.state().capAvailable(),
                "SSR Rigid Artillery: Move costs 2 CAP");
        // Artillery stands in close combat, so the forced retreat comes
        // from a charge: shaken with no die, then destroyed instead of
        // retreating after the charger's dice.
        Engine rigidRetreat = engine("ssr BLUE RIGID_ARTILLERY\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE AR mp 2 vp 1 nationality BLUENAT at H5\n", 3, 0, 0, 0);
        rigidRetreat.submit(new Command.Charge(unitAt(rigidRetreat, "F5", red).id(),
                h("H5"), List.of(h("G5"))));
        check(rigidRetreat.state().units().stream()
                        .filter(u -> u.side().equals(blue)).allMatch(u -> u.eliminated()),
                "SSR Rigid Artillery: destroyed instead of retreating");
        checkEq(1.0, rigidRetreat.state().vpFromEliminations(red),
                "SSR Rigid Artillery: elimination awards VP");

        // Superior Charging Cavalry: cannot fire, +1 Close, no Defensive Fire.
        Engine supChargeFire = engine("ssr RED SUPERIOR_CHARGING_CAVALRY\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> supChargeFire.submit(new Command.Fire(
                        unitAt(supChargeFire, "F5", red).id(), h("G5"))),
                "SSR Superior Charging Cavalry: cannot fire");
        Engine supChargeClose = engine("ssr RED SUPERIOR_CHARGING_CAVALRY\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 5, 0, 0, 0, 0, 0, 0, 0);
        checkEq(4, diceOfKind(supChargeClose.submit(
                        new Command.CloseCombat(unitAt(supChargeClose, "F5", red).id(), h("G5"))),
                CombatKind.CLOSE).dice().size(),
                "SSR Superior Charging Cavalry: +1 Close Combat die");
        Engine supChargeDef = engine("ssr BLUE SUPERIOR_CHARGING_CAVALRY\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE CV mp 3 vp 1 nationality BLUENAT at G5\n", 3, 2, 0, 0, 0);
        // CV vs LI is reaction DRM +1: D6 2 stands, but the trait bars fire.
        List<GameEvent> supDefEvents = supChargeDef.submit(
                new Command.CloseCombat(unitAt(supChargeDef, "F5", red).id(), h("G5")));
        checkEq(0L, supDefEvents.stream()
                        .filter(ev -> ev instanceof GameEvent.DiceRolled d && d.kind() == CombatKind.DEFENSIVE)
                        .count(),
                "SSR Superior Charging Cavalry: no Defensive Fire");

        // Volley Fire: Infantry at 3-4 MP +1 die at R1 only.
        Engine volley = engine("ssr RED VOLLEY_FIRE\n"
                + "unit RED LI mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0, 0);
        checkEq(4, lastDice(volley.submit(new Command.Fire(
                unitAt(volley, "F5", red).id(), h("G5")))).dice().size(),
                "SSR Volley Fire: +1 die at R1 at 3 MP");
        Engine volleyLow = engine("ssr RED VOLLEY_FIRE\n"
                + "unit RED LI mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0);
        checkEq(2, lastDice(volleyLow.submit(new Command.Fire(
                unitAt(volleyLow, "F5", red).id(), h("G5")))).dice().size(),
                "SSR Volley Fire: no bonus at 2 MP");


        // Scenario immobility: cannot Move, may still Fire, not enumerated.
        Engine immobile = engine("immobile RED GR throughTurn 2\n"
                + "unit RED GR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> immobile.submit(new Command.MoveUnit(
                        unitAt(immobile, "F5", red).id(), List.of(h("F6")))),
                "immobile: Move prohibited through turn 2");
        check(immobile.legalCommands().stream().noneMatch(c -> c instanceof Command.MoveUnit),
                "immobile: no Move commands enumerated");
        checkEq(3, lastDice(immobile.submit(new Command.Fire(
                unitAt(immobile, "F5", red).id(), h("G5")))).dice().size(),
                "immobile: firing still allowed");
    }

    private static void checkCell(ChartData charts, UnitType type,
                                  CombatKind kind, Integer threshold, Integer maxDice) {
        ChartData.BattleCell cell = charts.battleCellOrNull(type, kind);
        if (threshold == null) {
            check(cell == null, "real table: " + type.code() + " " + kind + " blank");
        } else {
            check(cell != null && cell.threshold().equals(threshold)
                            && java.util.Objects.equals(cell.maxDice(), maxDice)
                            && cell.dice() == 3,
                    "real table: " + type.code() + " " + kind
                            + " threshold " + threshold + " maxDice " + maxDice);
        }
    }

    // ------------------------------------------------ displacement chains

    private static void displacementTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");
        // Automatic destinations heavily penalise displacing a friendly
        // unit, so these cases block the plain exits with enemy units: the
        // scored displacement is then the only legal way out. The SK gives
        // way to LI close combat (DRM -3, D6 1) and withdraws before dice.
        String blockers = "unit RED GR mp 2 vp 1 nationality REDNAT at G4\n"
                + "unit RED GR mp 2 vp 1 nationality REDNAT at G6\n";

        // Withdraw into a full friendly hex displaces the less valuable
        // occupant (AR rather than LI), which retreats in turn; both
        // morale-check (displaced fails: still moves, -1 MP).
        Engine e = engine(blockers
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 2 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n"
                + "unit BLUE AR mp 4 vp 1 nationality BLUENAT at H5\n",
                3, 1, 2, 5, 2);
        int arId = e.state().units().stream().filter(u -> u.type() == UnitType.AR)
                .findFirst().orElseThrow().id();
        int skId = unitAt(e, "G5", blue).id();
        checkEq(h("H5"), e.automaticRetreatDestination(skId, h("F5")),
                "displacement: scored destination is the full friendly hex");
        // Reaction 1; retreater morale 2 passes, displaced AR morale 5
        // fails (-1 MP), then the SK checks again next to the blockers.
        List<GameEvent> events = e.submit(
                new Command.CloseCombat(unitAt(e, "F5", red).id(), h("G5")));
        check(events.stream().anyMatch(ev -> ev instanceof GameEvent.UnitDisplaced d
                        && d.unitId() == arId),
                "displacement: less valuable occupant displaced, event emitted");
        checkEq(h("H5"), e.state().unitById(skId).hex(),
                "displacement: withdrawing unit ends in the vacated slot");
        Unit ar = e.state().unitById(arId);
        checkEq(h("I5"), ar.hex(), "displacement: displaced unit retreated in turn");
        checkEq(3, ar.mp(), "displacement: failed morale check still moves but loses 1 MP");
        checkEq(h("G5"), unitAt(e, "G5", red).hex(),
                "displacement: attacker advances after the chain completes");
        check(e.state().pending() == null, "displacement: no destination decisions");
        check(e.state().checkInvariants().isEmpty(), "displacement: invariants hold");

        // Two-deep chain: every exit of the first full hex is full too, so
        // the displaced AR displaces a third unit in the safest hex (I5,
        // away from the blockers), and that SK retreats toward its friends.
        Engine chain = engine(blockers
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 2 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n"
                + "unit BLUE AR mp 4 vp 1 nationality BLUENAT at H5\n"
                + "unit BLUE CV mp 3 vp 1 nationality BLUENAT at I5\n"
                + "unit BLUE SK mp 2 vp 1 nationality BLUENAT at I5\n"
                + "unit BLUE CV mp 3 vp 1 nationality BLUENAT at H4\n"
                + "unit BLUE SK mp 2 vp 1 nationality BLUENAT at H4\n"
                + "unit BLUE CV mp 3 vp 1 nationality BLUENAT at H6\n"
                + "unit BLUE SK mp 2 vp 1 nationality BLUENAT at H6\n",
                3, 1, 2, 2, 2, 2, 2);
        int chainSkId = unitAt(chain, "G5", blue).id();
        int chainArId = chain.state().units().stream().filter(u -> u.type() == UnitType.AR)
                .findFirst().orElseThrow().id();
        int i5SkId = chain.state().aliveUnitsAt(h("I5")).stream()
                .filter(u -> u.type() == UnitType.SK).findFirst().orElseThrow().id();
        chain.submit(new Command.CloseCombat(unitAt(chain, "F5", red).id(), h("G5")));
        checkEq(h("I6"), chain.state().unitById(i5SkId).hex(),
                "displacement chain: third unit retreated");
        checkEq(h("I5"), chain.state().unitById(chainArId).hex(),
                "displacement chain: second unit ends in third unit's hex");
        checkEq(h("H5"), chain.state().unitById(chainSkId).hex(),
                "displacement chain: first unit ends in second unit's hex");
        check(chain.state().pending() == null, "displacement chain: completes unaided");
        check(chain.state().checkInvariants().isEmpty(), "displacement chain: invariants hold");

        // Viability/loop guard: a displacement whose displaced unit has no
        // legal retreat does not count as a destination at all. With the
        // plain exits blocked too, the SK is trapped: shaken before the
        // dice, then its forced retreat has nowhere to go and costs 1 MP.
        Engine blocked = engine(blockers
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 2 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n"
                + "unit BLUE AR mp 4 vp 1 nationality BLUENAT at H5\n"
                + "unit RED GR mp 2 vp 1 nationality REDNAT at I5\n"
                + "unit RED GR mp 2 vp 1 nationality REDNAT at H4\n"
                + "unit RED GR mp 2 vp 1 nationality REDNAT at H6\n",
                3, 1, 0, 0, 0);
        int blockedSkId = unitAt(blocked, "G5", blue).id();
        check(blocked.automaticRetreatDestination(blockedSkId, h("F5")) == null,
                "displacement guard: non-viable displacement is not a destination");
        List<GameEvent> blockedEvents = blocked.submit(
                new Command.CloseCombat(unitAt(blocked, "F5", red).id(), h("G5")));
        check(blockedEvents.stream().anyMatch(ev -> ev instanceof GameEvent.GiveWayBlocked),
                "displacement guard: trapped unit shaken instead of withdrawing");
        checkEq(h("G5"), blocked.state().unitById(blockedSkId).hex(),
                "displacement guard: forced retreat with no destination stays in place");
        checkEq(1, blocked.state().unitById(blockedSkId).mp(),
                "displacement guard: forced retreat with no destination loses 1 MP");
        check(blocked.state().pending() == null, "displacement guard: completes unaided");

        // Retreater eliminated by its displacement morale check: the
        // displacement is aborted and the displaced unit never moves/checks.
        Engine abort = engine(blockers
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 1 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n"
                + "unit BLUE AR mp 4 vp 1 nationality BLUENAT at H5\n",
                3, 1, 6, 3); // reaction, displacement morale 6, SK survival fails
        int abortArId = abort.state().units().stream().filter(u -> u.type() == UnitType.AR)
                .findFirst().orElseThrow().id();
        List<GameEvent> abortEvents = abort.submit(
                new Command.CloseCombat(unitAt(abort, "F5", red).id(), h("G5")));
        check(abort.state().units().stream().filter(u -> u.type() == UnitType.SK && u.side().equals(blue))
                        .allMatch(u -> u.eliminated()),
                "displacement abort: retreater eliminated by failed check at 1 MP");
        checkEq(h("H5"), abort.state().unitById(abortArId).hex(),
                "displacement abort: displaced unit stays put");
        checkEq(4, abort.state().unitById(abortArId).mp(),
                "displacement abort: displaced unit unchecked and unharmed");
        check(abortEvents.stream().noneMatch(ev -> ev instanceof GameEvent.UnitDisplaced),
                "displacement abort: no displacement event");
        checkEq(h("G5"), unitAt(abort, "G5", red).hex(),
                "displacement abort: attacker still advances");

        // Adjacency-to-enemy check after displacement: the fort at I5 is
        // the safest scored exit despite the enemy at J5, and ending next
        // to that enemy costs a further morale check.
        Engine adj = engine("terrain I5 FORT\n" + blockers
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 2 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n"
                + "unit BLUE AR mp 2 vp 1 nationality BLUENAT at H5\n"
                + "unit RED GR mp 2 vp 1 nationality REDNAT at J5\n",
                3, 1, 2, 2, 6, 2);
        int adjArId = adj.state().units().stream().filter(u -> u.type() == UnitType.AR)
                .findFirst().orElseThrow().id();
        adj.submit(new Command.CloseCombat(unitAt(adj, "F5", red).id(), h("G5")));
        checkEq(h("I5"), adj.state().unitById(adjArId).hex(),
                "displacement adjacency: safest scored exit chosen");
        checkEq(1, adj.state().unitById(adjArId).mp(),
                "displacement adjacency: further morale check on enemy adjacency, -1 MP");

        // A leader stacked with a withdrawing unit follows it automatically
        // when no friendly unit remains; only the attacker's re-aim is asked.
        // The rating-1 leader makes the DR reaction DRM -1, D6 1 gives way.
        Engine leaderWithdraw = engine(
                "leader BLUE BlueSub rating 1 subordinateRating 1 role SUBORDINATE nationality BLUENAT charismatic false at G5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at G5\n",
                3, 1);
        int leaderDrId = unitAt(leaderWithdraw, "G5", blue).id();
        List<GameEvent> lwEvents = leaderWithdraw.submit(
                new Command.Fire(unitAt(leaderWithdraw, "F5", red).id(), h("G5")));
        check(lwEvents.stream().anyMatch(ev -> ev instanceof GameEvent.LeaderWithdrew),
                "leader withdraw: LeaderWithdrew event");
        checkEq(leaderWithdraw.state().unitById(leaderDrId).hex(),
                leaderWithdraw.state().leaders().stream()
                        .filter(l -> l.name().equals("BlueSub")).findFirst().orElseThrow().hex(),
                "leader withdraw: leader accompanies the unit unaided");
        checkEq(red, leaderWithdraw.state().pending().decidingSide(),
                "leader withdraw: only the active side's re-aim is pending");
        resolveOption(leaderWithdraw, "Cancel fire");
        check(leaderWithdraw.state().pending() == null, "leader withdraw: sequence completes");

        // A friendly unit remaining in the hex keeps the leader there.
        Engine leaderStays = engine(
                "leader BLUE BlueSub rating 1 subordinateRating 1 role SUBORDINATE nationality BLUENAT charismatic false at G5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n",
                3, 1);
        List<GameEvent> staysEvents = leaderStays.submit(
                new Command.Fire(unitAt(leaderStays, "F5", red).id(), h("G5")));
        check(staysEvents.stream().noneMatch(ev -> ev instanceof GameEvent.LeaderWithdrew),
                "leader withdraw: no following while a friendly unit remains");
        checkEq(h("G5"), leaderStays.state().leaders().stream()
                        .filter(l -> l.name().equals("BlueSub")).findFirst().orElseThrow().hex(),
                "leader withdraw: leader stays with the remaining unit");
        resolveOption(leaderStays, "Cancel fire");

        // Skirmish move-first through an automatic ambush, then fire. The
        // ambush dice miss; the woods SK then stands to the fire itself
        // (reaction DRM +1, D6 2).
        Engine skirmishAmbush = engine("terrain G6 WOODS\n"
                + "unit RED SK mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 3 vp 1 nationality BLUENAT at G6\n",
                3, 1, 0, 0, 0, 2, 9, 0, 0);
        List<GameEvent> skirmishEvents = skirmishAmbush.submit(
                new Command.Skirmish(unitAt(skirmishAmbush, "F5", red).id(),
                        false, List.of(h("F6")), h("G6")));
        check(skirmishEvents.stream().anyMatch(ev -> ev instanceof GameEvent.AmbushAttempt),
                "skirmish ambush: move-first triggers the automatic ambush");
        checkEq(2, unitAt(skirmishAmbush, "G6", blue).mp(),
                "skirmish ambush: fire resolves after the ambush");
        check(skirmishAmbush.state().pending() == null, "skirmish ambush: completes unaided");

        // Skirmish move-first through automatic lone-leader placement, then
        // fire. Both friendly units are two hexes away; the woods hex wins
        // the placement score.
        Engine skirmishLeader = engine("terrain I5 WOODS\n"
                + "leader BLUE BlueSub rating 1 subordinateRating 1 role SUBORDINATE nationality BLUENAT charismatic false at G5\n"
                + "unit RED SK mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at I5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G3\n",
                3, 9, 0, 0);
        skirmishLeader.submit(new Command.Skirmish(unitAt(skirmishLeader, "F5", red).id(),
                false, List.of(h("G5")), h("I5")));
        checkEq(h("I5"), skirmishLeader.state().leaders().stream()
                        .filter(l -> l.name().equals("BlueSub")).findFirst().orElseThrow().hex(),
                "skirmish leader: leader placed by score, not by a player");
        checkEq(2, unitAt(skirmishLeader, "I5", blue).mp(),
                "skirmish leader: fire resolves after placement");
        check(skirmishLeader.state().pending() == null, "skirmish leader: completes unaided");
    }

    // ------------------------------------------- entrenchment / hill gating

    private static void terrainGatingTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");
        // Direction numbering: 0=E 1=NE 2=NW 3=W 4=SW 5=SE; printed
        // entrenchment works are on the three left (west) hexsides, facing 3.
        checkEq(0, HexGrid.directionBetween(h("F5"), h("G5")), "directions: F5->G5 is E (0)");
        checkEq(3, HexGrid.directionBetween(h("G5"), h("F5")), "directions: G5->F5 is W (3)");
        check(HexGrid.acrossHexsides(h("G5"), 3, h("F5")),
                "entrenchment geometry: west attacker crosses facing-3 works");
        check(!HexGrid.acrossHexsides(h("G5"), 3, h("H5")),
                "entrenchment geometry: east attacker does not cross facing-3 works");
        check(HexGrid.acrossHexsides(h("G5"), 3, h("E5")),
                "entrenchment geometry: ranged line from west crosses the works");
        check(!HexGrid.acrossHexsides(h("G5"), 3, h("I5")),
                "entrenchment geometry: ranged line from east does not");

        // Combat In across / not across the works.
        Engine ent = engine("terrain G5 ENTRENCHMENT facing 3\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at H5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        Unit west = unitAt(ent, "F5", red), east = unitAt(ent, "H5", red);
        checkEq(-2, ent.previewCombat(west.id(), CombatKind.FIRE1, h("G5")).totalDrm(),
                "entrenchment Combat In applies across protected hexside");
        Engine.CombatPreview eastPreview = ent.previewCombat(east.id(), CombatKind.FIRE1, h("G5"));
        checkEq(0, eastPreview.totalDrm(),
                "entrenchment Combat In withheld across unprotected hexside");
        check(eastPreview.drmModifiers().stream()
                        .anyMatch(m -> m.name().contains("unprotected hexside") && m.value() == 0),
                "entrenchment preview names the withheld modifier source");

        // Combat Out across / not across (synthetic Combat Out -1).
        Engine entOut = engine("terrain G5 ENTRENCHMENT facing 3\n"
                + "unit BLUE AR mp 3 vp 1 nationality BLUENAT at G5\n"
                + "unit RED GR mp 3 vp 1 nationality REDNAT at E5\n"
                + "unit RED GR mp 3 vp 1 nationality REDNAT at I5\n", 3);
        Unit ar = unitAt(entOut, "G5", blue);
        checkEq(-1, entOut.previewCombat(ar.id(), CombatKind.FIRE2, h("E5")).totalDrm(),
                "entrenchment Combat Out applies firing across protected hexside");
        checkEq(0, entOut.previewCombat(ar.id(), CombatKind.FIRE2, h("I5")).totalDrm(),
                "entrenchment Combat Out withheld firing across unprotected hexside");

        // Morale bonus only against an attacker across the works.
        Engine entMorale = engine("terrain G5 ENTRENCHMENT facing 3\n"
                + "unit BLUE GR mp 2 vp 1 nationality BLUENAT at G5\n", 3, 3, 3);
        Unit mi = unitAt(entMorale, "G5", blue);
        check(entMorale.moraleCheck(mi, "test", null, h("F5"), new ArrayList<>()),
                "entrenchment morale bonus vs attacker across works (roll 3 vs MP 2+1)");
        check(!entMorale.moraleCheck(mi, "test", null, h("H5"), new ArrayList<>()),
                "entrenchment morale bonus withheld vs attacker behind works");

        // LOS: entrenchment never blocks; hill blocks through it either way.
        Engine los = engine("terrain G5 ENTRENCHMENT facing 3\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n", 3);
        check(los.hasLineOfSight(h("F5"), h("H5")), "entrenchment does not block LOS");
        Engine hillLos = engine("terrain F5 HILL\nterrain G5 HILL\nterrain H5 HILL\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n", 3);
        check(!hillLos.hasLineOfSight(h("F5"), h("H5")),
                "hill blocks LOS through it, hill-to-hill included");

        // Stop movement only when entering across the works.
        Engine stopProtected = engine("terrain G5 ENTRENCHMENT facing 3\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> stopProtected.submit(new Command.MoveUnit(
                        unitAt(stopProtected, "F5", red).id(), List.of(h("G5"), h("H5")))),
                "entrenchment stop: entering across works ends movement");
        Engine stopRear = engine("terrain G5 ENTRENCHMENT facing 0\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n", 3);
        stopRear.submit(new Command.MoveUnit(unitAt(stopRear, "F5", red).id(),
                List.of(h("G5"), h("H5"))));
        checkEq(h("H5"), unitAt(stopRear, "H5", red).hex(),
                "entrenchment stop: entering from behind the works does not stop");

        // Defensive Fire from entrenchment: attacker never benefits.
        Engine entDef = engine("terrain G5 ENTRENCHMENT facing 3\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(0, entDef.previewCombat(unitAt(entDef, "G5", blue).id(),
                        CombatKind.DEFENSIVE, h("F5")).totalDrm(),
                "defensive fire from entrenchment gives attacker no Combat In benefit");

        // Hill-to-hill Combat In.
        Engine hill = engine("terrain G5 HILL\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(0, hill.previewCombat(unitAt(hill, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).totalDrm(),
                "hill Combat In withheld hill-to-clear");
        Engine hillHill = engine("terrain F5 HILL\nterrain G5 HILL\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(-1, hillHill.previewCombat(unitAt(hillHill, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).totalDrm(),
                "hill Combat In applies hill-to-hill");
        Engine hillAlways = engine("hill-effects always\nterrain G5 HILL\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(-1, hillAlways.previewCombat(unitAt(hillAlways, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).totalDrm(),
                "hill-effects always override applies hill Combat In vs clear");

        // Hill Combat Out + target Combat In at R2 (synthetic Out -1).
        Engine hillOut = engine("terrain G5 HILL\n"
                + "unit BLUE AR mp 3 vp 1 nationality BLUENAT at G5\n"
                + "unit RED GR mp 3 vp 1 nationality REDNAT at E5\n", 3);
        checkEq(0, hillOut.previewCombat(unitAt(hillOut, "G5", blue).id(),
                        CombatKind.FIRE2, h("E5")).totalDrm(),
                "hill Combat Out withheld firing hill-to-clear");
        Engine hillOutHill = engine("terrain E5 HILL\nterrain G5 HILL\n"
                + "unit BLUE AR mp 3 vp 1 nationality BLUENAT at G5\n"
                + "unit RED GR mp 3 vp 1 nationality REDNAT at E5\n", 3);
        checkEq(-2, hillOutHill.previewCombat(unitAt(hillOutHill, "G5", blue).id(),
                        CombatKind.FIRE2, h("E5")).totalDrm(),
                "hill Combat Out and In both apply hill-to-hill at R2");

        // Hill morale bonus.
        Engine hillMorale = engine("terrain G5 HILL\n"
                + "unit BLUE GR mp 2 vp 1 nationality BLUENAT at G5\n", 3, 3, 3);
        Unit hillMi = unitAt(hillMorale, "G5", blue);
        check(!hillMorale.moraleCheck(hillMi, "test", null, h("F5"), new ArrayList<>()),
                "hill morale bonus withheld vs clear-hex attacker");
        Engine hillMoraleHill = engine("terrain F5 HILL\nterrain G5 HILL\n"
                + "unit BLUE GR mp 2 vp 1 nationality BLUENAT at G5\n", 3, 3);
        check(hillMoraleHill.moraleCheck(unitAt(hillMoraleHill, "G5", blue),
                        "test", null, h("F5"), new ArrayList<>()),
                "hill morale bonus applies hill-to-hill");
        Engine hillMoraleAlways = engine("hill-effects always\nterrain G5 HILL\n"
                + "unit BLUE GR mp 2 vp 1 nationality BLUENAT at G5\n", 3, 3);
        check(hillMoraleAlways.moraleCheck(unitAt(hillMoraleAlways, "G5", blue),
                        "test", null, h("F5"), new ArrayList<>()),
                "hill-effects always: morale bonus vs clear-hex attacker");

        // Parser enforcement: facing required for entrenchment, forbidden
        // elsewhere; hill-effects values validated.
        checkThrows(DataLoader.DataException.class,
                () -> scenario("terrain G5 ENTRENCHMENT\n"),
                "parser: entrenchment without facing rejected");
        checkThrows(DataLoader.DataException.class,
                () -> scenario("terrain G5 RIVER facing 2\n"),
                "parser: facing on non-entrenchment rejected");
        checkThrows(DataLoader.DataException.class,
                () -> scenario("hill-effects sometimes\n"),
                "parser: unknown hill-effects value rejected");
        checkThrows(DataLoader.DataException.class,
                () -> scenario("hill-effects always\nhill-effects hill-to-hill\n"),
                "parser: duplicate hill-effects rejected");
        checkEq(ScenarioDef.HillEffects.ALWAYS,
                scenario("hill-effects always\n").hillEffects(),
                "parser: hill-effects always parsed");
        checkEq(ScenarioDef.HillEffects.HILL_TO_HILL, scenario("").hillEffects(),
                "parser: hill-effects defaults to hill-to-hill");
    }

    // ------------------------------------------------------- combat preview

    private static void combatPreviewTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");
        // Dice pipeline with sources: Elite +1, Volley Fire +1.
        Engine e = engine("ssr RED VOLLEY_FIRE\n"
                + "unit RED EL mp 4 vp 2 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n", 3, 9, 0, 0, 0, 0);
        Engine.CombatPreview preview = e.previewCombat(
                unitAt(e, "F5", red).id(), CombatKind.FIRE1, h("G5"));
        checkEq(3, preview.chartDice(), "preview: chart base dice");
        checkEq(5, preview.diceCount(), "preview: Elite + Volley dice applied");
        check(preview.diceModifiers().stream().anyMatch(m -> m.name().contains("Elite")),
                "preview: Elite dice modifier named");
        check(preview.diceModifiers().stream().anyMatch(m -> m.name().contains("VOLLEY")),
                "preview: SSR dice modifier named");
        checkEq(preview.chartDice() + preview.diceModifiers().stream()
                        .mapToInt(GameEvent.Modifier::value).sum(), preview.diceCount(),
                "preview: dice modifiers sum to final dice count");
        checkEq(7, preview.threshold(), "preview: threshold");
        check(Math.abs(preview.hitChancePerDie() - 0.3) < 1e-9,
                "preview: exact hit chance per die at threshold 7");
        check(Math.abs(preview.expectedHits() - 1.5) < 1e-9, "preview: expected hits");
        check(Math.abs(preview.hitDistribution().stream().mapToDouble(Double::doubleValue).sum()
                - 1.0) < 1e-9, "preview: hit distribution sums to 1");
        check(Math.abs(preview.hitDistribution().get(0) - Math.pow(0.7, 5)) < 1e-9,
                "preview: exact zero-hit probability");
        // Preview matches the actual roll.
        GameEvent.DiceRolled rolled = lastDice(e.submit(new Command.Fire(
                unitAt(e, "F5", red).id(), h("G5"))));
        checkEq(preview.diceCount(), rolled.dice().size(), "preview: rolled dice count matches");
        checkEq(preview.threshold(), rolled.threshold(), "preview: rolled threshold matches");
        checkEq(preview.drmModifiers(), rolled.modifiers(), "preview: rolled DRM sources match");

        // Reduced MP + Matchlock dice reductions named.
        Engine reduced = engine("ssr RED MATCHLOCK_INFANTRY types=GR\n"
                + "unit RED GR mp 1 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        Engine.CombatPreview reducedPreview = reduced.previewCombat(
                unitAt(reduced, "F5", red).id(), CombatKind.FIRE1, h("G5"));
        checkEq(1, reducedPreview.diceCount(), "preview: MP reduction + Matchlock = 1 die");
        check(reducedPreview.diceModifiers().stream()
                        .anyMatch(m -> m.name().contains("Reduced MP")),
                "preview: reduced-MP dice modifier named");
        check(reducedPreview.diceModifiers().stream()
                        .anyMatch(m -> m.name().contains("MATCHLOCK")),
                "preview: Matchlock dice modifier named");

        // Blue-cell cap named.
        ChartData blueCharts = syntheticCharts();
        blueCharts.putBattleCell(UnitType.LI, CombatKind.FIRE1,
                new ChartData.BattleCell(7, 3, 1));
        Engine blueCell = new Engine(scenario("ssr RED VOLLEY_FIRE\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n"),
                blueCharts, new ScriptedDice(3));
        Engine.CombatPreview bluePreview = blueCell.previewCombat(
                unitAt(blueCell, "F5", red).id(), CombatKind.FIRE1, h("G5"));
        checkEq(1, bluePreview.diceCount(), "preview: blue-cell cap applied after bonuses");
        check(bluePreview.diceModifiers().stream()
                        .anyMatch(m -> m.name().contains("Blue chart cell")),
                "preview: blue-cell cap named");

        // Unknown data refuses loudly instead of guessing.
        ChartData unknownCharts = syntheticCharts();
        unknownCharts.putTerrain(new ChartData.TerrainDef(
                TerrainType.WOODS, 2, true, true, null, -1, 1));
        Engine unknown = new Engine(scenario("terrain G5 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n"),
                unknownCharts, new ScriptedDice(3));
        checkThrows(Exceptions.UnknownDataException.class,
                () -> unknown.previewCombat(unitAt(unknown, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")),
                "preview: unknown terrain value refuses");
    }

    // ---------------------------------------------------- impassable terrain

    private static void impassableTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");
        // Enter the river, then: far-side exit illegal, entry-side exit legal.
        Engine e = engine("impassable RIVER\nterrain G5 RIVER\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 2 vp 1 nationality BLUENAT at A9\n",
                3, 3, 3, 3, 3);
        int drId = unitAt(e, "F5", red).id();
        e.submit(new Command.MoveUnit(drId, List.of(h("G5")))); // enter, stop terrain
        checkEq(h("G5"), e.state().unitById(drId).hex(), "impassable: entering the river is allowed");
        endTurn(e);
        endTurn(e);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> e.submit(new Command.MoveUnit(drId, List.of(h("H5")))),
                "impassable: leaving to the far side (crossing) is illegal");
        check(e.legalCommands().stream()
                        .filter(c -> c instanceof Command.MoveUnit m && m.unitId() == drId)
                        .noneMatch(c -> ((Command.MoveUnit) c).path().get(0).equals(h("H5"))),
                "impassable: legalCommands offers no crossing move");
        e.submit(new Command.MoveUnit(drId, List.of(h("F4")))); // same bank as entry F5
        checkEq(h("F4"), e.state().unitById(drId).hex(),
                "impassable: leaving back to the entry side is allowed");

        // Moving along the chain does not change the entry side.
        Engine along = engine("impassable RIVER\nterrain G5 RIVER\nterrain H5 RIVER\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 2 vp 1 nationality BLUENAT at A9\n",
                3, 3, 3, 3, 3, 3, 3, 3, 3);
        int alongId = unitAt(along, "F5", red).id();
        along.submit(new Command.MoveUnit(alongId, List.of(h("G5"))));
        endTurn(along);
        endTurn(along);
        along.submit(new Command.MoveUnit(alongId, List.of(h("H5")))); // along the chain
        checkEq(h("H5"), along.state().unitById(alongId).hex(),
                "impassable: moving along the river chain is allowed");
        endTurn(along);
        endTurn(along);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> along.submit(new Command.MoveUnit(alongId, List.of(h("I5")))),
                "impassable: far-side exit after moving along the chain is still crossing");
        along.submit(new Command.MoveUnit(alongId, List.of(h("G5"))));
        endTurn(along);
        endTurn(along);
        along.submit(new Command.MoveUnit(alongId, List.of(h("F5"))));
        checkEq(h("F5"), along.state().unitById(alongId).hex(),
                "impassable: returning along the chain and exiting at entry is allowed");

        // Forced movement: retreat destinations that would cross are excluded.
        Engine retreat = engine("impassable RIVER\nterrain G5 RIVER\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at G4\n"
                + "unit BLUE GR mp 2 vp 1 nationality BLUENAT at F5\n",
                3, 3, 3, 1, 0, 0, 0);
        endTurn(retreat); // RED passes
        retreat.submit(new Command.MoveUnit(unitAt(retreat, "F5", blue).id(), List.of(h("G5"))));
        endTurn(retreat); // BLUE done, RED turn
        // G6 would outscore both entry-side hexes if crossing were legal,
        // so the scored destination being F6 proves it is excluded.
        checkEq(h("F6"), retreat.automaticRetreatDestination(
                        unitAt(retreat, "G5", blue).id(), h("G4")),
                "impassable retreat: far-side destination excluded from scoring");
        // GR in a river vs LI is reaction DRM -3: D6 1 shaken, dice miss.
        retreat.submit(new Command.CloseCombat(unitAt(retreat, "G4", red).id(), h("G5")));
        checkEq(h("F6"), retreat.state().units().stream()
                        .filter(u -> u.side().equals(blue)).findFirst().orElseThrow().hex(),
                "impassable retreat: unit retreats to the entry side");
        check(retreat.state().pending() == null, "impassable retreat: completes");

        // Leaders are bound too.
        Engine leader = engine("impassable RIVER\nterrain G5 RIVER\n"
                + "leader RED RedSub rating 1 subordinateRating 1 role SUBORDINATE nationality REDNAT charismatic false at F5\n"
                + "unit BLUE GR mp 2 vp 1 nationality BLUENAT at A9\n",
                3, 3, 3);
        int leaderId = leader.state().leaders().stream()
                .filter(l -> l.name().equals("RedSub")).findFirst().orElseThrow().id();
        leader.submit(new Command.MoveLeader(leaderId, List.of(h("G5"))));
        endTurn(leader);
        endTurn(leader);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> leader.submit(new Command.MoveLeader(leaderId, List.of(h("H5")))),
                "impassable: leader may not cross either");
        leader.submit(new Command.MoveLeader(leaderId, List.of(h("F5"))));
        checkEq(h("F5"), leader.state().leaderById(leaderId).hex(),
                "impassable: leader may leave back to the entry side");

        // Mandatory advance may not cross: attacker in the river stays.
        Engine advance = engine("impassable RIVER\nterrain G5 RIVER\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 2 vp 1 nationality BLUENAT at H5\n",
                3, 3, 3, 1, 0, 0, 0);
        int cvId = unitAt(advance, "F5", red).id();
        advance.submit(new Command.MoveUnit(cvId, List.of(h("G5"))));
        endTurn(advance);
        endTurn(advance);
        // GR vs CV is reaction DRM -2: D6 1 shaken, dice miss, retreat.
        List<GameEvent> advanceEvents = advance.submit(new Command.CloseCombat(cvId, h("H5")));
        check(advanceEvents.stream().anyMatch(ev -> ev instanceof GameEvent.AdvanceBlocked),
                "impassable advance: blocked advance is logged");
        checkEq(h("G5"), advance.state().unitById(cvId).hex(),
                "impassable advance: attacker does not cross into the vacated hex");

        checkThrows(DataLoader.DataException.class,
                () -> scenario("impassable LAVA\n"),
                "parser: impassable unknown terrain rejected");
        checkThrows(DataLoader.DataException.class,
                () -> scenario("impassable RIVER\nimpassable RIVER\n"),
                "parser: duplicate impassable rejected");
    }

    // ------------------------------------------------------- leader-alive VP

    private static void leaderAliveTests(Path dataDir) throws Exception {
        Side red = new Side("RED");
        // AND group met while the leader lives: win at the victory check.
        Engine win = engine("victory-all RED vp-at-least 0\n"
                + "victory-all RED leader-alive RedAC\n"
                + "unit BLUE GR mp 2 vp 1 nationality BLUENAT at G5\n", 3);
        endTurn(win);
        checkEq(GameState.Phase.GAME_OVER, win.state().phase(),
                "leader-alive: AND group met with leader alive ends the game");
        checkEq(red, win.state().winner(), "leader-alive: surviving leader side wins");

        String text = """
                scenario LeaderAlive
                turns 2
                first RED
                side RED baseCap 4
                side BLUE baseCap 5
                leader RED RedAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality REDNAT charismatic false at F5
                leader BLUE BlueAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality BLUENAT charismatic false at M9
                unit RED GR mp 1 vp 1 nationality REDNAT at F5
                unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5
                victory-all RED vp-at-least 0
                victory-all RED leader-alive RedAC
                victory BLUE vp-at-least 99
                timeout BLUE
                """;
        // RED ends (victory check: group met, RED would win) -- so instead
        // BLUE must kill the leader before the first check; use first BLUE.
        String blueFirst = text.replace("first RED", "first BLUE");
        Engine killed = new Engine(DataLoader.parseScenario("la.scenario", blueFirst),
                syntheticCharts(), new ScriptedDice(3, 9, 5, 0, 1, 3, 3, 3));
        Side blue = new Side("BLUE");
        killed.submit(new Command.Fire(unitAt(killed, "G5", blue).id(), h("F5")));
        // Dice 9,5,0: two hits kill the 1-MP GR (second hit has no target),
        // natural 5 triggers leader casualty, roll 1 eliminates RedAC.
        resolveOption(killed, "Stay"); // offered R1 advance into the emptied hex
        check(killed.state().leaders().stream()
                        .filter(l -> l.name().equals("RedAC")).allMatch(l -> l.eliminated()),
                "leader-alive: leader eliminated by casualty check");
        endTurn(killed); // BLUE check: no BLUE victory
        check(killed.state().phase() != GameState.Phase.GAME_OVER,
                "leader-alive: leader death is not an immediate opposing win");
        endTurn(killed); // RED check: group unmeetable now
        check(killed.state().phase() != GameState.Phase.GAME_OVER,
                "leader-alive: dead leader blocks the AND group at the check");
        endTurn(killed); // BLUE, turn 2
        endTurn(killed); // RED, turn 2 -> timeout
        checkEq(GameState.Phase.GAME_OVER, killed.state().phase(),
                "leader-alive: timeout eventually decides");
        checkEq(blue, killed.state().winner(), "leader-alive: timeout winner declared");

        ScenarioDef parsed = DataLoader.parseScenario("bad.scenario",
                "scenario X\nturns 3\nfirst RED\n"
                        + "side RED baseCap 3\nside BLUE baseCap 3\n"
                        + "victory-all RED leader-alive Nobody\ntimeout DRAW\n");
        check(parsed.victoryGroups().stream().flatMap(g -> g.conditions().stream())
                        .anyMatch(c -> c instanceof ScenarioDef.VictoryCondition.LeaderAlive),
                "leader-alive: parser accepts the form");
        // (Unknown-leader validation runs in DataLoader.validate over the
        // shipped data directory; exercised by ./run.sh validate.)

        DataLoader.LoadedData shipped = DataLoader.loadAll(dataDir);
        check(shipped.scenarios().stream().anyMatch(sc -> sc.name().equals("Kalisz")),
                "shipped scenarios include Kalisz");
    }

    private static void realDataTests(Path dataDir) throws Exception {
        DataLoader.LoadedData shipped = DataLoader.loadAll(dataDir);
        ChartData charts = shipped.charts();

        // The single battle table: former BATTLES values.
        checkCell(charts, UnitType.LI, CombatKind.FIRE2, 9, 1);
        checkCell(charts, UnitType.EL, CombatKind.CLOSE, 6, null);
        checkCell(charts, UnitType.AR, CombatKind.FIRE3, 9, 1);
        checkCell(charts, UnitType.SK, CombatKind.FIRE2, 9, null);
        checkCell(charts, UnitType.CV, CombatKind.CHARGE, 5, null);
        checkCell(charts, UnitType.GR, CombatKind.FIRE2, null, null);
        checkCell(charts, UnitType.AR, CombatKind.CLOSE, null, null);
        checkEq(23, charts.battleCells().size(), "real table: 23 cells");
        check(charts.battleCells().keySet().stream().noneMatch(k -> k.kind() == CombatKind.DEFENSIVE),
                "real table: no Defensive Fire column");

        // Terrain (charts.md section 3).
        var river = charts.terrainDef(TerrainType.RIVER);
        check(river.stacking() == 1 && river.stop() && !river.blocksLos()
                        && river.combatIn() == 1 && river.combatOut() == -1 && river.moraleBonus() == -1,
                "real terrain: River values");
        check(!charts.terrainDef(TerrainType.BRIDGE).stop(), "real terrain: Bridge does not stop");
        var fort = charts.terrainDef(TerrainType.FORT);
        check(fort.combatIn() == -2 && fort.moraleBonus() == 2 && fort.stacking() == 1,
                "real terrain: Fort values");
        var entrenchment = charts.terrainDef(TerrainType.ENTRENCHMENT);
        check(entrenchment.stacking() == 2 && entrenchment.combatIn() == -1
                        && entrenchment.moraleBonus() == 1 && !entrenchment.blocksLos(),
                "real terrain: Entrenchment values");
        check(charts.terrainDef(TerrainType.TOWN).stacking() == 1, "real terrain: Town stacking 1");
        check(charts.terrainDef(TerrainType.SWAMP).moraleBonus() == -1, "real terrain: Swamp morale -1");
        check(charts.terrainDef(TerrainType.CLEAR).stacking() == 2, "real terrain: Clear stacking 2");
        checkEq(0, charts.unknownTerrainValues(), "real terrain: no unknown values");

        // Units / actions / charge ranges.
        checkEq(4, charts.requireMovement(UnitType.HU), "real units: HU move 4");
        checkEq(8, UnitType.values().length, "real units: eight unit types");
        checkEq(2, charts.requireMovement(UnitType.SK), "real units: SK move 2");
        checkEq(3, charts.requireActionCap("CLOSE", UnitType.GR), "real units: GR Close costs 3");
        checkEq(2, charts.requireActionCap("CLOSE", UnitType.CV), "real units: CV Close costs 2");
        checkEq(2, charts.requireChargeRange(UnitType.DR), "real units: DR charge 2");
        checkEq(2, charts.requireChargeRange(UnitType.HU), "real units: HU charge 2");
        checkEq(1, charts.requireChargeRange(UnitType.CV), "real units: CV charge 1");
        checkEq(com.roundshot.core.UnitClass.INFANTRY, UnitType.GR.unitClass(),
                "real units: GR is Green infantry");

        // One trait catalogue: era SSRs and doctrine/quality traits alike.
        checkEq(java.util.Set.of("BAYONET_DOCTRINE", "FORTIFIED_CITY", "INFANTRY_WITH_PIKES",
                        "INFERIOR_ARTILLERY", "INFERIOR_HORSEMEN", "INFERIOR_INFANTRY",
                        "MATCHLOCK_INFANTRY", "RIGID_ARTILLERY",
                        "SUPERIOR_CHARGING_CAVALRY", "SUPERIOR_HORSEMEN", "VOLLEY_FIRE",
                        "ELUSIVE_HORSEMEN", "VERY_ELUSIVE_HORSEMEN", "ELUSIVE_LIGHT_HORSE",
                        "UNWIELDY_CAVALRY"),
                charts.ssrDefs().keySet(), "real traits: exactly the 15 catalogue entries");

        // Kalisz test scenario setup.
        ScenarioDef kalisz = shipped.scenarios().get(0);
        Side allies = new Side("SWEDISH_ALLIES"), coalition = new Side("COALITION");
        checkEq(16, kalisz.turns(), "Kalisz: 16 turns");
        checkEq(coalition, kalisz.firstSide(), "Kalisz: Coalition first");
        checkEq(3, kalisz.baseCap().get(allies), "Kalisz: Swedish Allies base CAP 3");
        checkEq(4, kalisz.baseCap().get(coalition), "Kalisz: Coalition base CAP 4");
        checkEq(29, kalisz.units().size(), "Kalisz: 29 units");
        checkEq(6, kalisz.leaders().size(), "Kalisz: 6 leaders");
        checkEq(22, kalisz.terrain().size(), "Kalisz: 22 non-clear hexes");
        checkEq(TerrainType.BRIDGE, kalisz.terrainAt(h("F5")), "Kalisz: Bridge at F5");
        checkEq(TerrainType.TOWN, kalisz.terrainAt(h("B5")), "Kalisz: Town at B5");
        Engine opening = new Engine(kalisz, charts, new ScriptedDice(3));
        check(opening.state().checkInvariants().isEmpty(), "Kalisz opening: invariants hold");
        checkEq(0.0, opening.state().totalVp(allies), "Kalisz opening: town VP needs a unit, baggage alone scores 0");

        // EL Defensive Fire (FIRE1 column: 7+, Elite +1 die, Pikes -1 DRM)
        // and Close Combat (6+, 4 dice) on shipped charts.
        String elText = """
                scenario ElTest
                turns 6
                first RED
                side RED baseCap 4
                side BLUE baseCap 5
                leader RED RedAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality REDNAT charismatic false at A1
                leader BLUE BlueAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality BLUENAT charismatic false at M9
                ssr BLUE INFANTRY_WITH_PIKES
                unit RED LI mp 4 vp 1 nationality REDNAT at F5
                unit BLUE EL mp 3 vp 2 nationality BLUENAT at G5
                victory RED vp-at-least 99
                victory BLUE vp-at-least 99
                timeout DRAW
                """;
        Engine elDef = new Engine(DataLoader.parseScenario("el.scenario", elText),
                charts, new ScriptedDice(3, 2, 0, 0, 0, 0, 0, 0, 0));
        // EL vs LI is reaction DRM +2 (pikes help only vs horsemen): D6 2 stands.
        List<GameEvent> elEvents = elDef.submit(
                new Command.CloseCombat(unitAt(elDef, "F5", new Side("RED")).id(), h("G5")));
        GameEvent.DiceRolled defensive = diceOfKind(elEvents, CombatKind.DEFENSIVE);
        checkEq(7, defensive.threshold(), "EL Defensive Fire: FIRE1 threshold 7+");
        checkEq(4, defensive.dice().size(), "EL Defensive Fire: 3+1 Elite dice at 3 MP");
        checkEq(-1, defensive.totalDrm(), "EL Defensive Fire: Pikes -1 DRM");
        checkEq(6, diceOfKind(elEvents, CombatKind.CLOSE).threshold(),
                "LI Close Combat vs EL: threshold 6+");
    }

    // ------------------------------------------------------- baggage trains

    private static void baggageTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");

        // Parse + initial state.
        ScenarioDef parsed = scenario(
                "baggage BLUE at F5 vp 1 nationality BLUENAT\n"
                        + "unit RED CV mp 3 vp 1 nationality REDNAT at E5\n");
        checkEq(1, parsed.baggage().size(), "baggage: parser reads baggage line");
        check(parsed.baggage().get(0).side().equals(blue)
                        && parsed.baggage().get(0).hex().equals(h("F5"))
                        && parsed.baggage().get(0).vp() == 1.0
                        && parsed.baggage().get(0).nationality().equals("BLUENAT"),
                "baggage: parsed side/hex/vp/nationality");
        checkThrows(DataLoader.DataException.class,
                () -> scenario("baggage BLUE at F5 vp 1\n"),
                "baggage: nationality is required");
        checkThrows(DataLoader.DataException.class,
                () -> scenario("baggage BLUE at F5 vp 1 nationality BLUENAT colour RED\n"),
                "baggage: unknown key rejected");

        // Move: 2 CAP (BAGGAGE_MOVE chart cost), 1 hex, acted flag, enumeration.
        Engine move = engine("baggage RED at F5 vp 1 nationality REDNAT\n"
                + "unit BLUE GR mp 2 vp 1 nationality BLUENAT at M5\n", 3);
        BaggageTrain train = move.state().baggage().get(0);
        checkEq(6L, move.legalCommands().stream()
                        .filter(c -> c instanceof Command.MoveBaggage).count(),
                "baggage: legalCommands enumerates all 6 neighbour moves");
        int capBefore = move.state().capAvailable();
        List<GameEvent> moveEvents = move.submit(new Command.MoveBaggage(train.id(), List.of(h("G5"))));
        checkEq(capBefore - 2, move.state().capAvailable(), "baggage: move costs 2 CAP");
        checkEq(h("G5"), train.hex(), "baggage: moved 1 hex");
        check(train.actedThisTurn(), "baggage: acted flag set");
        check(moveEvents.stream().anyMatch(ev -> ev instanceof GameEvent.BaggageMoved),
                "baggage: BaggageMoved event emitted");
        check(move.state().checkInvariants().isEmpty(), "baggage: invariants hold after move");
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> move.submit(new Command.MoveBaggage(train.id(), List.of(h("H5")))),
                "baggage: cannot move twice in a turn");
        check(move.legalCommands().stream().noneMatch(c -> c instanceof Command.MoveBaggage),
                "baggage: acted train not enumerated");

        // Path length, wrong side.
        Engine badPath = engine("baggage RED at F5 vp 1 nationality REDNAT\n"
                + "baggage BLUE at H5 vp 2 nationality BLUENAT\n", 3);
        int redTrain = badPath.state().baggage().get(0).id();
        int blueTrain = badPath.state().baggage().get(1).id();
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> badPath.submit(new Command.MoveBaggage(redTrain, List.of(h("G5"), h("H5")))),
                "baggage: path longer than 1 hex rejected");
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> badPath.submit(new Command.MoveBaggage(blueTrain, List.of(h("G5")))),
                "baggage: only the active side's train may move");

        // Terrain bans: Swamp/River forbidden, Bridge allowed.
        Engine terrain = engine("terrain G5 SWAMP\nterrain E5 RIVER\nterrain F4 BRIDGE\n"
                + "baggage RED at F5 vp 1 nationality REDNAT\n", 3);
        int terrainTrain = terrain.state().baggage().get(0).id();
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> terrain.submit(new Command.MoveBaggage(terrainTrain, List.of(h("G5")))),
                "baggage: may not enter Swamp");
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> terrain.submit(new Command.MoveBaggage(terrainTrain, List.of(h("E5")))),
                "baggage: may not enter River");
        check(terrain.legalCommands().stream()
                        .filter(c -> c instanceof Command.MoveBaggage m)
                        .noneMatch(c -> ((Command.MoveBaggage) c).path().equals(List.of(h("G5")))
                                || ((Command.MoveBaggage) c).path().equals(List.of(h("E5")))),
                "baggage: Swamp/River moves not enumerated");
        terrain.submit(new Command.MoveBaggage(terrainTrain, List.of(h("F4"))));
        checkEq(h("F4"), terrain.state().baggage().get(0).hex(), "baggage: may enter Bridge");

        // Scenario impassable terrain: enter but not cross, as for units.
        Engine impassable = engine("terrain F5 WOODS\nimpassable WOODS\n"
                + "baggage RED at E5 vp 1 nationality REDNAT\n"
                + "unit BLUE GR mp 2 vp 1 nationality BLUENAT at M5\n", 3, 3, 3);
        int impTrain = impassable.state().baggage().get(0).id();
        impassable.submit(new Command.MoveBaggage(impTrain, List.of(h("F5"))));
        endTurn(impassable); // BLUE
        endTurn(impassable); // turn 2, RED again (seize declined by helper)
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> impassable.submit(new Command.MoveBaggage(impTrain, List.of(h("G5")))),
                "baggage: may not cross impassable terrain");
        impassable.submit(new Command.MoveBaggage(impTrain, List.of(h("E5"))));
        checkEq(h("E5"), impassable.state().baggage().get(0).hex(),
                "baggage: may leave impassable terrain back to the entry side");

        // Infantry ban, both directions; stacking slot.
        Engine banOut = engine("baggage RED at F5 vp 1 nationality REDNAT\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at G5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> banOut.submit(new Command.MoveBaggage(
                        banOut.state().baggage().get(0).id(), List.of(h("G5")))),
                "baggage: may not move into a hex with friendly Infantry");
        Engine banIn = engine("baggage RED at F5 vp 1 nationality REDNAT\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at E5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> banIn.submit(new Command.MoveUnit(
                        unitAt(banIn, "E5", red).id(), List.of(h("F5")))),
                "baggage: friendly Infantry may not move into the baggage hex");
        Engine stackOk = engine("baggage RED at F5 vp 1 nationality REDNAT\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at E5\n", 3);
        stackOk.submit(new Command.MoveUnit(unitAt(stackOk, "E5", red).id(), List.of(h("F5"))));
        check(stackOk.state().baggage().get(0).alive(),
                "baggage: friendly Horsemen may stack with the train (no capture)");
        check(stackOk.state().checkInvariants().isEmpty(),
                "baggage: invariants hold stacked with Horsemen");
        Engine slotFull = engine("baggage RED at F5 vp 1 nationality REDNAT\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at G5\n"
                + "unit RED AR mp 2 vp 1 nationality REDNAT at G5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> slotFull.submit(new Command.MoveBaggage(
                        slotFull.state().baggage().get(0).id(), List.of(h("G5")))),
                "baggage: train occupies a stacking slot (full hex rejected)");
        Engine slotFullIn = engine("baggage RED at F5 vp 1 nationality REDNAT\n"
                + "unit RED AR mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at E5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> slotFullIn.submit(new Command.MoveUnit(
                        unitAt(slotFullIn, "E5", red).id(), List.of(h("F5")))),
                "baggage: unit entry respects the train's stacking slot");

        // Capture by move (Horsemen and Infantry alike), VP scored permanently.
        Engine capture = engine("baggage BLUE at F5 vp 1 nationality BLUENAT\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at E5\n", 3);
        List<GameEvent> captureEvents = capture.submit(new Command.MoveUnit(
                unitAt(capture, "E5", red).id(), List.of(h("F5"))));
        check(capture.state().baggage().get(0).destroyed(), "baggage: captured by enemy unit entry");
        checkEq(1.0, capture.state().vpFromEliminations(red), "baggage: capture scores VP");
        checkEq(1.0, capture.state().totalVp(red), "baggage: capture VP counts in total VP");
        check(captureEvents.stream().anyMatch(ev -> ev instanceof GameEvent.BaggageCaptured bc
                        && bc.vpAwardedTo().equals(red) && bc.vp() == 1.0),
                "baggage: BaggageCaptured event emitted");
        check(capture.state().checkInvariants().isEmpty(), "baggage: invariants hold after capture");
        Engine captureInf = engine("baggage BLUE at F5 vp 1 nationality BLUENAT\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at E5\n", 3);
        captureInf.submit(new Command.MoveUnit(unitAt(captureInf, "E5", red).id(), List.of(h("F5"))));
        check(captureInf.state().baggage().get(0).destroyed(),
                "baggage: enemy Infantry captures instead of stacking");

        // Enemy leader entry does not capture.
        Engine leaderEntry = engine("baggage BLUE at F5 vp 1 nationality BLUENAT\n"
                + "leader RED Sub rating 1 subordinateRating 1 role SUBORDINATE nationality REDNAT charismatic false at E5\n"
                + "unit BLUE GR mp 2 vp 1 nationality BLUENAT at M5\n", 3);
        Leader sub = leaderEntry.state().leaders().stream()
                .filter(l -> l.name().equals("Sub")).findFirst().orElseThrow();
        leaderEntry.submit(new Command.MoveLeader(sub.id(), List.of(h("F5"))));
        check(leaderEntry.state().baggage().get(0).alive(),
                "baggage: enemy leader entering does not capture");
        checkEq(0.0, leaderEntry.state().totalVp(red), "baggage: no VP for leader entry");

        // Capture on close-combat advance into the emptied baggage hex.
        Engine advance = engine("baggage BLUE at G5 vp 1 nationality BLUENAT\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 1 vp 1 nationality BLUENAT at G5\n", 3, 1, 9, 0, 0);
        // 1-MP GR vs LI is reaction DRM -3: shaken, no defensive fire, dice kill.
        advance.submit(new Command.CloseCombat(unitAt(advance, "F5", red).id(), h("G5")));
        check(advance.state().baggage().get(0).destroyed(),
                "baggage: captured on close-combat advance");
        checkEq(h("G5"), unitAt(advance, "G5", red).hex(), "baggage: attacker advanced into the hex");
        checkEq(2.0, advance.state().totalVp(red),
                "baggage: advance capture VP adds to elimination VP");

        // Capture by a retreating enemy unit.
        Engine retreat = engine("baggage RED at H5 vp 1 nationality REDNAT\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 2 vp 1 nationality BLUENAT at G5\n", 3, 1, 0, 0, 0);
        // Shaken GR, dice miss; enemy baggage makes H5 the scored retreat.
        retreat.submit(new Command.CloseCombat(unitAt(retreat, "F5", red).id(), h("G5")));
        check(retreat.state().pending() == null, "baggage: retreat needs no decision");
        check(retreat.state().baggage().get(0).destroyed(),
                "baggage: captured by retreating enemy unit");
        checkEq(1.0, retreat.state().totalVp(blue), "baggage: retreat capture scores VP");

        // Deep copy independence.
        Engine original = engine("baggage RED at F5 vp 1 nationality REDNAT\n", 3);
        Engine copy = new Engine(original.state().copy(), new ScriptedDice());
        copy.submit(new Command.MoveBaggage(copy.state().baggage().get(0).id(), List.of(h("G5"))));
        checkEq(h("F5"), original.state().baggage().get(0).hex(),
                "baggage: copy move does not move the original");
        check(!original.state().baggage().get(0).actedThisTurn(),
                "baggage: copy acted flag does not leak to the original");
    }

    // ------------------------------------------------- foreign-leader exemption

    private static void foreignLeaderTests() {
        Side red = new Side("RED");
        // Exempt foreign leader gives the morale bonus (non-exempt does not:
        // see moraleTests "foreign leader gives no bonus").
        Engine exempt = engine("unit RED LI mp 2 vp 1 nationality REDNAT at F5\n"
                + "leader RED Sub rating 2 subordinateRating 1 role SUBORDINATE nationality FOREIGN charismatic false foreignLeaderExempt true at F5\n",
                3, 4);
        check(exempt.moraleCheck(unitAt(exempt, "F5", red), "test", null, new ArrayList<>()),
                "foreign leader exempt: morale bonus applies regardless of nationality");
        check(exempt.state().leaders().stream()
                        .filter(l -> l.name().equals("Sub")).allMatch(Leader::foreignLeaderExempt),
                "foreign leader exempt: flag parsed onto the leader");
        checkThrows(DataLoader.DataException.class,
                () -> scenario("leader RED Sub rating 1 subordinateRating 1 role SUBORDINATE "
                        + "nationality FOREIGN charismatic false foreignLeaderExempt yes at F5\n"),
                "foreign leader exempt: non-boolean value rejected");
        checkThrows(DataLoader.DataException.class,
                () -> scenario("leader RED Sub rating 1 subordinateRating 1 role SUBORDINATE "
                        + "nationality FOREIGN charismatic false foreignLeaderExemptt true at F5\n"),
                "foreign leader exempt: misspelt key rejected, not silently dropped");

        // AC replacement: an exempt candidate counts all of the side's units,
        // so it outranks a same-nationality candidate with fewer.
        String text = """
                scenario ExemptReplacement
                turns 6
                first RED
                side RED baseCap 4
                side BLUE baseCap 5
                leader RED ExemptSub rating 1 subordinateRating 2 role SUBORDINATE nationality FOREIGN charismatic false foreignLeaderExempt true at F5
                leader RED NatSub rating 1 subordinateRating 2 role SUBORDINATE nationality REDNAT charismatic false at G5
                leader BLUE BlueAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality BLUENAT charismatic false at M9
                unit RED LI mp 4 vp 1 nationality REDNAT at F5
                unit RED GR mp 2 vp 1 nationality REDNAT at G5
                unit RED CV mp 3 vp 1 nationality OTHER at H5
                unit BLUE GR mp 2 vp 1 nationality BLUENAT at M5
                victory RED vp-at-least 99
                victory BLUE vp-at-least 99
                timeout DRAW
                """;
        Engine repl = new Engine(DataLoader.parseScenario("exempt.scenario", text),
                syntheticCharts(), new ScriptedDice(3));
        check(repl.state().pending() != null, "foreign leader exempt: AC replacement offered");
        // ExemptSub counts 3 units, NatSub counts 2: only ExemptSub is a candidate.
        checkEq(2, repl.state().pending().options().size(),
                "foreign leader exempt: exempt candidate counts all side units (sole candidate)");
        int exemptId = repl.state().leaders().stream()
                .filter(l -> l.name().equals("ExemptSub")).findFirst().orElseThrow().id();
        check(repl.state().pending().options().get(0).contains("leader #" + exemptId),
                "foreign leader exempt: the exempt leader is the replacement candidate");
    }

    // ---------------------------------------------------- conditional timeout

    private static void conditionalTimeoutTests() {
        Side blue = new Side("BLUE");
        String base = """
                scenario ConditionalTimeout
                turns 1
                first RED
                side RED baseCap 4
                side BLUE baseCap 5
                leader RED RedAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality REDNAT charismatic false at A1
                leader BLUE BlueAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality BLUENAT charismatic false at G5
                unit RED LI mp 4 vp 1 nationality REDNAT at F5
                unit BLUE GR mp 1 vp 1 nationality BLUENAT at G5
                victory RED vp-at-least 99
                victory BLUE vp-at-least 99
                timeout BLUE leader-alive BlueAC
                """;
        ScenarioDef parsed = DataLoader.parseScenario("ct.scenario", base);
        check(parsed.timeout() instanceof ScenarioDef.TimeoutOutcome.SideWinsIfLeaderAlive c
                        && c.side().equals(blue) && c.leaderName().equals("BlueAC"),
                "conditional timeout: parser reads side + leader-alive form");
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseScenario("ct.scenario",
                        base.replace("timeout BLUE leader-alive BlueAC",
                                "timeout BOTH_LOSE leader-alive BlueAC")),
                "conditional timeout: BOTH_LOSE takes no leader-alive clause");
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseScenario("ct.scenario", base + "timeout DRAW\n"),
                "conditional timeout: duplicate timeout directive rejected");

        // Leader alive at the limit: the named side wins on time.
        Engine alive = new Engine(DataLoader.parseScenario("ct.scenario", base),
                syntheticCharts(), new ScriptedDice(3, 3));
        alive.submit(new Command.EndTurn());
        List<GameEvent> timeoutEvents = alive.submit(new Command.EndTurn());
        checkEq(GameState.Phase.GAME_OVER, alive.state().phase(),
                "conditional timeout: game over at turn limit (leader alive)");
        checkEq(blue, alive.state().winner(),
                "conditional timeout: side wins on time when its leader survives");
        check(timeoutEvents.stream().anyMatch(ev -> ev instanceof GameEvent.VictoryDeclared v
                        && v.description().contains("BlueAC survives")),
                "conditional timeout: outcome text names the surviving leader");

        // Leader dead at the limit: both sides lose.
        Engine dead = new Engine(DataLoader.parseScenario("ct.scenario", base),
                syntheticCharts(), new ScriptedDice(3, 9, 5, 0, 1, 3));
        Side red = new Side("RED");
        dead.submit(new Command.Fire(unitAt(dead, "F5", red).id(), h("G5")));
        // Dice 9,5,0 kill the 1-MP GR; natural 5 + casualty roll 1 kill BlueAC.
        resolveOption(dead, "Stay");
        check(dead.state().leaders().stream()
                        .filter(l -> l.name().equals("BlueAC")).allMatch(l -> l.eliminated()),
                "conditional timeout: leader eliminated before the limit");
        dead.submit(new Command.EndTurn());
        List<GameEvent> deadEvents = dead.submit(new Command.EndTurn());
        checkEq(GameState.Phase.GAME_OVER, dead.state().phase(),
                "conditional timeout: game over at turn limit (leader dead)");
        check(dead.state().winner() == null,
                "conditional timeout: both sides lose when the leader is dead");
        checkEq("Both sides lose", dead.state().outcomeDescription(),
                "conditional timeout: both-lose outcome description");
        check(deadEvents.stream().anyMatch(ev -> ev instanceof GameEvent.VictoryDeclared v
                        && v.description().contains("both sides lose")),
                "conditional timeout: outcome text says both sides lose");
    }

    // ---------------------------------------------- nationality-scoped SSR

    private static void nationalitySsrTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");

        // Pikes scoped to Russians: Russian LI gets the -1 DRM, Saxon LI of
        // the same side and type does not; unscoped assignment is unchanged.
        Engine russian = engine("ssr RED INFANTRY_WITH_PIKES nationality=RUSSIA\n"
                + "unit RED LI mp 4 vp 1 nationality RUSSIA at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0);
        checkEq(-1, lastDice(russian.submit(new Command.Fire(
                        unitAt(russian, "F5", red).id(), h("G5")))).totalDrm(),
                "nationality SSR: Russian LI gets Pikes DRM");
        Engine saxon = engine("ssr RED INFANTRY_WITH_PIKES nationality=RUSSIA\n"
                + "unit RED LI mp 4 vp 1 nationality SAXONY at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0);
        checkEq(0, lastDice(saxon.submit(new Command.Fire(
                        unitAt(saxon, "F5", red).id(), h("G5")))).totalDrm(),
                "nationality SSR: Saxon LI on the same side gets no Pikes DRM");
        Engine unscoped = engine("ssr RED INFANTRY_WITH_PIKES\n"
                + "unit RED LI mp 4 vp 1 nationality SAXONY at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0);
        checkEq(-1, lastDice(unscoped.submit(new Command.Fire(
                        unitAt(unscoped, "F5", red).id(), h("G5")))).totalDrm(),
                "nationality SSR: unscoped assignment unchanged");

        // Defensive effect (NO_CLEAR_CHARGE_BONUS) evaluated against the
        // occupying unit's nationality.
        Engine chargeRussian = engine("ssr BLUE INFANTRY_WITH_PIKES nationality=RUSSIA\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality RUSSIA at H5\n", 3, 2, 0, 0, 0, 6, 0, 0);
        List<GameEvent> chargeRussianEvents = chargeRussian.submit(new Command.Charge(
                unitAt(chargeRussian, "F5", red).id(), h("H5"), List.of(h("G5"))));
        checkEq(0, diceOfKind(chargeRussianEvents, CombatKind.CHARGE).totalDrm(),
                "nationality SSR: no clear charge DRM vs Russian pike LI");
        checkEq(-1, diceOfKind(chargeRussianEvents, CombatKind.DEFENSIVE).totalDrm(),
                "nationality SSR: Russian LI Defensive Fire gets Pikes DRM");
        Engine chargeSaxon = engine("ssr BLUE INFANTRY_WITH_PIKES nationality=RUSSIA\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality SAXONY at H5\n", 3, 2, 0, 0, 0, 6, 0, 0);
        List<GameEvent> chargeSaxonEvents = chargeSaxon.submit(new Command.Charge(
                unitAt(chargeSaxon, "F5", red).id(), h("H5"), List.of(h("G5"))));
        checkEq(1, diceOfKind(chargeSaxonEvents, CombatKind.CHARGE).totalDrm(),
                "nationality SSR: clear charge DRM applies vs Saxon LI without Pikes");
        checkEq(0, diceOfKind(chargeSaxonEvents, CombatKind.DEFENSIVE).totalDrm(),
                "nationality SSR: Saxon LI Defensive Fire has no Pikes DRM");

        // Fortified City (occupant-evaluated) respects the nationality scope.
        Engine fortRussian = engine("terrain G5 TOWN\nssr BLUE FORTIFIED_CITY nationality=RUSSIA\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality RUSSIA at G5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> fortRussian.submit(new Command.CloseCombat(
                        unitAt(fortRussian, "F5", red).id(), h("G5"))),
                "nationality SSR: Fortified City applies to Russian occupants");
        Engine fortSaxon = engine("terrain G5 TOWN\nssr BLUE FORTIFIED_CITY nationality=RUSSIA\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality SAXONY at G5\n", 3, 3, 0, 0, 0, 0, 0, 0);
        // GR in a town vs LI is reaction DRM 0: D6 3 stands.
        List<GameEvent> fortSaxonEvents = fortSaxon.submit(
                new Command.CloseCombat(unitAt(fortSaxon, "F5", red).id(), h("G5")));
        check(fortSaxonEvents.stream().anyMatch(ev -> ev instanceof GameEvent.DiceRolled d
                        && d.kind() == CombatKind.CLOSE),
                "nationality SSR: Fortified City does not apply to Saxon occupants");

        // types= and nationality= compose, in either order; stray/duplicate
        // scope tokens are parse errors.
        ScenarioDef composed = scenario("ssr RED INFANTRY_WITH_PIKES types=LI nationality=RUSSIA\n");
        check(composed.ssrAssignments().get(0).scopeTypes().equals(java.util.Set.of(UnitType.LI))
                        && "RUSSIA".equals(composed.ssrAssignments().get(0).nationality()),
                "nationality SSR: types= and nationality= compose");
        ScenarioDef composedReverse = scenario(
                "ssr RED INFANTRY_WITH_PIKES nationality=RUSSIA types=LI\n");
        check(composedReverse.ssrAssignments().get(0).scopeTypes().equals(java.util.Set.of(UnitType.LI))
                        && "RUSSIA".equals(composedReverse.ssrAssignments().get(0).nationality()),
                "nationality SSR: nationality= before types= also composes");
        checkThrows(DataLoader.DataException.class,
                () -> scenario("ssr RED nationality=RUSSIA INFANTRY_WITH_PIKES\n"),
                "nationality SSR: stray nationality= rejected");
        checkThrows(DataLoader.DataException.class,
                () -> scenario("ssr RED INFANTRY_WITH_PIKES nationality=RUSSIA nationality=SAXONY\n"),
                "nationality SSR: duplicate nationality= rejected");
    }

    private static void shippedKaliszTests(Path dataDir) throws Exception {
        DataLoader.LoadedData shipped = DataLoader.loadAll(dataDir);
        checkEq(2, shipped.scenarios().size(), "shipped: 2 scenarios (Kalisz, Poltava)");
        ScenarioDef kalisz = shipped.scenarios().get(0);
        check(!kalisz.provisional(), "Kalisz is provisional false");
        checkEq(1, kalisz.baggage().size(), "Kalisz: one baggage train");
    }

    private static void scenarioMechanismTests(Path dataDir) throws Exception {
        Side red = new Side("RED"), blue = new Side("BLUE");

        // ---- parser: malformed new directives are errors, never guessed
        String[] malformed = {
                "terrain-effects SWAMP combatIn -1\n",
                "terrain-effects SWAMP stop maybe\n",
                "terrain-effects FOO stop false\n",
                "terrain-effects SWAMP stop false\nterrain-effects SWAMP blocksLos false\n",
                "cap-schedule RED fromTurn 0 baseCap 2\n",
                "cap-schedule RED fromTurn 2 baseCap -1\n",
                "cap-schedule RED fromTurn 2 cap 2\n",
                "cap-schedule RED fromTurn 2 baseCap 2\ncap-schedule RED fromTurn 2 baseCap 3\n",
                "leader-move-limit RedAC -1\n",
                "leader-move-limit RedAC 1\nleader-move-limit RedAC 2\n",
                "fortified-city M2\n",
                "fortified-city G5\nfortified-city G5\n",
                "ignore-entrenchment RED types=XX\n",
                "ignore-entrenchment RED nationality=POLAND nationality=FRANCE\n",
                "ignore-entrenchment RED foo\n",
                "vphex-group RED terrain TOWN per 0 vp 1\n",
                "vphex-group RED terrain TOWN per 2 vp 0\n",
                "vphex-group RED terrain FOO per 2 vp 1\n",
                "vphex-group RED terrain TOWN per 2 vp 1\nvphex-group RED terrain TOWN per 3 vp 1\n",
                "exit-hex RED M2\n",
                "exit-hex RED G5\nexit-hex RED G5\n",
                "ambush-achieved RED types=GR throughTurn 0\n",
                "ambush-achieved RED types=GR\n",
                "ambush-achieved RED types=XX throughTurn 1\n",
                "ssr RED terrains=WOODS\n",
                "ssr RED SUPERIOR_HORSEMEN terrains=WOODS terrains=SWAMP\n",
                "ssr RED SUPERIOR_HORSEMEN terrains=FOO\n",
                "victory RED escaped-at-least 0\n",
                "victory RED escaped-at-least 2 including-type XX\n",
                "victory RED escaped-at-least 2 foo GR\n",
        };
        for (String bad : malformed) {
            checkThrows(DataLoader.DataException.class, () -> scenario(bad),
                    "parser: malformed directive rejected: " + bad.strip().replace('\n', ';'));
        }
        ScenarioDef parsed = scenario("""
                terrain-effects SWAMP stop false blocksLos false
                cap-schedule BLUE fromTurn 4 baseCap 2
                leader-move-limit RedAC 1
                fortified-city G5
                ignore-entrenchment RED nationality=POLAND types=CV
                vphex-group RED terrain TOWN per 2 vp 1
                exit-hex RED M9
                ambush-achieved RED types=GR,SK throughTurn 1
                ssr RED SUPERIOR_HORSEMEN types=HU terrains=WOODS,SWAMP
                victory-all RED escaped-at-least 2 including-type GR
                """);
        checkEq(Boolean.FALSE, parsed.terrainEffectOverrides().get(TerrainType.SWAMP).stop(),
                "parser: terrain-effects stop parsed");
        checkEq(2, parsed.scheduledBaseCap(blue, 4), "parser: cap-schedule applies from fromTurn");
        checkEq(5, parsed.scheduledBaseCap(blue, 3), "parser: cap-schedule not before fromTurn");
        checkEq(1, parsed.leaderMoveLimit("RedAC"), "parser: leader-move-limit parsed");
        check(parsed.fortifiedCityHexes().contains(h("G5")), "parser: fortified-city parsed");
        checkEq(1, parsed.ignoreEntrenchment().size(), "parser: ignore-entrenchment parsed");
        checkEq(1, parsed.vpHexGroups().size(), "parser: vphex-group parsed");
        checkEq(List.of(h("M9")), parsed.exitHexesFor(red), "parser: exit-hex parsed");
        checkEq(1, parsed.ambushAchieved().size(), "parser: ambush-achieved parsed");
        checkEq(java.util.Set.of(TerrainType.WOODS, TerrainType.SWAMP),
                parsed.ssrAssignments().get(0).scopeTerrains(), "parser: SSR terrains= parsed");

        // ---- terrain-effects: stop/LOS overridden, other effects retained
        Engine swampMove = engine("terrain G5 SWAMP\nterrain-effects SWAMP stop false blocksLos false\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n", 3);
        swampMove.submit(new Command.MoveUnit(unitAt(swampMove, "F5", red).id(),
                List.of(h("G5"), h("H5"))));
        checkEq(h("H5"), unitAt(swampMove, "H5", red).hex(),
                "terrain-effects: move may pass through overridden stop=false terrain");
        Engine swampStop = engine("terrain G5 SWAMP\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> swampStop.submit(new Command.MoveUnit(unitAt(swampStop, "F5", red).id(),
                        List.of(h("G5"), h("H5")))),
                "terrain-effects: without override stop terrain ends movement");
        Engine woodsLos = engine("terrain G5 WOODS\nterrain-effects WOODS stop false blocksLos false\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 3);
        check(new Engine(scenario("terrain G5 WOODS\n"
                        + "terrain-effects WOODS stop false blocksLos false\n"),
                        syntheticCharts(), new ScriptedDice(3)).hasLineOfSight(h("F5"), h("H5")),
                "terrain-effects: overridden blocksLos=false does not block LOS");
        checkEq(-2, woodsLos.previewCombat(unitAt(woodsLos, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).totalDrm(),
                "terrain-effects: Combat In retained despite stop/LOS override");
        check(woodsLos.moraleCheck(unitAt(woodsLos, "G5", blue), "test", null, h("F5"),
                        new ArrayList<>()),
                "terrain-effects: morale bonus retained despite stop/LOS override");
        Engine swampStack = engine("terrain G5 SWAMP\nterrain-effects SWAMP stop false blocksLos false\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at G5\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> swampStack.submit(new Command.MoveUnit(unitAt(swampStack, "F5", red).id(),
                        List.of(h("G5")))),
                "terrain-effects: stacking limit retained despite stop override");
        // Charge pathing through overridden terrain (stop + LOS both lifted).
        Engine chargeThrough = engine("terrain G5 WOODS\nterrain-effects WOODS stop false blocksLos false\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at E5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n", 3, 3, 0, 0, 0, 0, 0, 0);
        // LI vs CV is reaction DRM +1: D6 3 stands, defensive and charge dice miss.
        chargeThrough.submit(new Command.Charge(unitAt(chargeThrough, "E5", red).id(),
                h("H5"), List.of(h("F5"), h("G5"))));
        check(!chargeThrough.state().aliveUnitsAt(h("G5")).isEmpty(),
                "terrain-effects: charge path may pass through overridden stop=false terrain");
        Engine chargeBlocked = engine("terrain G5 WOODS\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at E5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> chargeBlocked.submit(new Command.Charge(unitAt(chargeBlocked, "E5", red).id(),
                        h("H5"), List.of(h("F5"), h("G5")))),
                "terrain-effects: without override charge through stop terrain rejected");

        // ---- cap-schedule: scheduled value minus leader-loss reductions
        Engine capSched = engine("cap-schedule BLUE fromTurn 1 baseCap 0\n"
                + "cap-schedule BLUE fromTurn 2 baseCap 2\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 4 vp 1 nationality BLUENAT at H5\n"
                + "leader BLUE Sub rating 1 subordinateRating 1 role SUBORDINATE nationality BLUENAT charismatic false at H5\n",
                3, 5, 0, 0, 1, 3, 3);
        checkEq(0, capSched.state().baseCap(blue), "cap-schedule: turn 1 scheduled base CAP 0");
        capSched.submit(new Command.Fire(unitAt(capSched, "F5", red).id(), h("H5")));
        checkEq(1, capSched.state().baseCapReductions(blue),
                "cap-schedule: leader elimination records a permanent reduction");
        checkEq(0, capSched.state().baseCap(blue),
                "cap-schedule: effective base CAP floored at 0");
        endTurn(capSched); // BLUE turn 1
        endTurn(capSched); // turn 2, RED to act (seize declined)
        checkEq(2, capSched.state().turn(), "cap-schedule: reached turn 2");
        checkEq(2, capSched.state().scheduledBaseCap(blue),
                "cap-schedule: scheduled base CAP rises at fromTurn");
        checkEq(1, capSched.state().baseCap(blue),
                "cap-schedule: rise does not erase leader-loss reduction (2-1)");

        // ---- leader-move-limit: Leader Move only, forced movement exempt
        Engine leaderLimit = engine("leader-move-limit Sub 1\n"
                + "leader RED Sub rating 1 subordinateRating 1 role SUBORDINATE nationality REDNAT charismatic false at F5\n",
                3);
        int subId = leaderLimit.state().leaders().stream()
                .filter(l -> l.name().equals("Sub")).findFirst().orElseThrow().id();
        check(leaderLimit.legalCommands().stream()
                        .filter(c -> c instanceof Command.MoveLeader m && m.leaderId() == subId)
                        .allMatch(c -> ((Command.MoveLeader) c).path().size() <= 1),
                "leader-move-limit: legalCommands enumerates only 1-hex paths");
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> leaderLimit.submit(new Command.MoveLeader(subId, List.of(h("G5"), h("H5")))),
                "leader-move-limit: 2-hex Leader Move rejected");
        leaderLimit.submit(new Command.MoveLeader(subId, List.of(h("G5"))));
        checkEq(h("G5"), leaderLimit.state().leaderById(subId).hex(),
                "leader-move-limit: 1-hex Leader Move allowed");
        Engine leaderForced = engine("leader-move-limit Sub 1\n"
                + "leader RED Sub rating 1 subordinateRating 1 role SUBORDINATE nationality REDNAT charismatic false at F5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at I5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at E5\n", 3, 3);
        endTurn(leaderForced); // BLUE to act
        leaderForced.submit(new Command.MoveUnit(unitAt(leaderForced, "E5", blue).id(),
                List.of(h("F5"))));
        checkEq(h("I5"), leaderForced.state().leaders().stream()
                        .filter(l -> l.name().equals("Sub")).findFirst().orElseThrow().hex(),
                "leader-move-limit: lone-leader placement (forced) is exempt");

        // ---- fortified-city hex: that hex only, whoever occupies it
        Engine fortHex = engine("terrain G5 FORT\nfortified-city G5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(1, fortHex.previewCombat(unitAt(fortHex, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).diceCount(),
                "fortified-city: attacks on the hex roll 2 fewer dice");
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> fortHex.submit(new Command.CloseCombat(unitAt(fortHex, "F5", red).id(), h("G5"))),
                "fortified-city: hex cannot be targeted by Close Combat");
        Engine fortHexCharge = engine("terrain G5 FORT\nfortified-city G5\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at E5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> fortHexCharge.submit(new Command.Charge(unitAt(fortHexCharge, "E5", red).id(),
                        h("G5"), List.of(h("F5")))),
                "fortified-city: hex cannot be targeted by Charge");
        Engine fortHexRed = engine("terrain G5 FORT\nfortified-city G5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at G5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at F5\n", 3);
        checkEq(1, fortHexRed.previewCombat(unitAt(fortHexRed, "F5", blue).id(),
                        CombatKind.FIRE1, h("G5")).diceCount(),
                "fortified-city: protects either side's occupants");
        Engine townNotFort = engine("terrain G5 TOWN\nfortified-city H5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 1, 0, 0, 0, 0, 0, 0);
        checkEq(3, townNotFort.previewCombat(unitAt(townNotFort, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).diceCount(),
                "fortified-city: other Town hexes do not count");
        // LI in a town vs LI is reaction DRM +3: even D6 1 stands.
        List<GameEvent> townEvents = townNotFort.submit(
                new Command.CloseCombat(unitAt(townNotFort, "F5", red).id(), h("G5")));
        check(townEvents.stream().anyMatch(ev -> ev instanceof GameEvent.DiceRolled d
                        && d.kind() == CombatKind.CLOSE),
                "fortified-city: Close Combat into a non-fortified Town is allowed");
        Engine fortNoStack = engine("terrain G5 FORT\nfortified-city G5\nssr BLUE FORTIFIED_CITY\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(1, fortNoStack.previewCombat(unitAt(fortNoStack, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).diceCount(),
                "fortified-city: hex property and SSR assignment do not stack -2 twice");

        // ---- SSR terrains= scope replaces a definition terrain list.
        // No shipped trait is terrain-conditioned, so the mechanism is
        // exercised with a synthetic definition (new traits are data).
        ChartData terrainCharts = syntheticCharts();
        DataLoader.parseSsr(terrainCharts, "ssr.txt",
                "ssr ROUGH_GROUND_HORSEMEN effect DICE_DELTA 1 HORSEMEN ALL"
                        + " FROM_TERRAIN=WOODS,SWAMP,TOWN\n");
        Engine roughWoods = new Engine(scenario(
                "terrain F5 WOODS\nssr RED ROUGH_GROUND_HORSEMEN types=HU terrains=WOODS,SWAMP\n"
                + "unit RED HU mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n"),
                terrainCharts, new ScriptedDice(3));
        checkEq(4, roughWoods.previewCombat(unitAt(roughWoods, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).diceCount(),
                "SSR terrains=: listed terrain grants the bonus");
        Engine roughTownScoped = new Engine(scenario(
                "terrain F5 TOWN\nssr RED ROUGH_GROUND_HORSEMEN types=HU terrains=WOODS,SWAMP\n"
                + "unit RED HU mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n"),
                terrainCharts, new ScriptedDice(3));
        checkEq(3, roughTownScoped.previewCombat(unitAt(roughTownScoped, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).diceCount(),
                "SSR terrains=: assignment list replaces the definition list");
        Engine roughTownUnscoped = new Engine(scenario(
                "terrain F5 TOWN\nssr RED ROUGH_GROUND_HORSEMEN types=HU\n"
                + "unit RED HU mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n"),
                terrainCharts, new ScriptedDice(3));
        checkEq(4, roughTownUnscoped.previewCombat(unitAt(roughTownUnscoped, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).diceCount(),
                "SSR terrains=: unscoped assignment keeps definition terrains");

        // ---- ignore-entrenchment
        String ignoreRule = "ignore-entrenchment RED nationality=POLAND types=CV\n"
                + "terrain G5 ENTRENCHMENT facing 3\n";
        Engine ignoreIn = engine(ignoreRule
                + "unit RED CV mp 3 vp 1 nationality POLAND at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 3);
        var ignorePreview = ignoreIn.previewCombat(unitAt(ignoreIn, "F5", red).id(),
                CombatKind.FIRE1, h("G5"));
        checkEq(0, ignorePreview.totalDrm(),
                "ignore-entrenchment: attacking into works ignores Combat In");
        check(ignorePreview.drmModifiers().stream()
                        .anyMatch(m -> m.name().contains("ignored") && m.value() == 0),
                "ignore-entrenchment: withheld modifier is named in preview");
        Engine ignoreWrongType = engine(ignoreRule
                + "unit RED DR mp 3 vp 1 nationality POLAND at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(-2, ignoreWrongType.previewCombat(unitAt(ignoreWrongType, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).totalDrm(),
                "ignore-entrenchment: other types still face Combat In");
        Engine ignoreDefend = engine(ignoreRule
                + "unit RED CV mp 3 vp 1 nationality POLAND at G5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at F5\n", 3);
        checkEq(0, ignoreDefend.previewCombat(unitAt(ignoreDefend, "F5", blue).id(),
                        CombatKind.FIRE1, h("G5")).totalDrm(),
                "ignore-entrenchment: defending in works forgoes Combat In benefit");
        Engine ignoreMixed = engine(ignoreRule
                + "unit RED CV mp 3 vp 1 nationality POLAND at G5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at G5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at F5\n", 3);
        checkEq(-2, ignoreMixed.previewCombat(unitAt(ignoreMixed, "F5", blue).id(),
                        CombatKind.FIRE1, h("G5")).totalDrm(),
                "ignore-entrenchment: mixed stack keeps Combat In benefit");
        Engine ignoreOut = engine(ignoreRule
                + "unit RED CV mp 3 vp 1 nationality POLAND at G5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at E5\n", 3);
        checkEq(0, ignoreOut.previewCombat(unitAt(ignoreOut, "G5", red).id(),
                        CombatKind.FIRE2, h("E5")).totalDrm(),
                "ignore-entrenchment: firing out of works ignores Combat Out");
        Engine ignoreMorale = engine(ignoreRule
                + "unit RED CV mp 2 vp 1 nationality POLAND at G5\n", 3, 3);
        check(!ignoreMorale.moraleCheck(unitAt(ignoreMorale, "G5", red), "test", null,
                        h("F5"), new ArrayList<>()),
                "ignore-entrenchment: no morale bonus defending in works");
        Engine defenderMoraleKept = engine(ignoreRule
                + "unit RED CV mp 3 vp 1 nationality POLAND at F5\n"
                + "unit BLUE LI mp 2 vp 1 nationality BLUENAT at G5\n", 3, 3);
        check(defenderMoraleKept.moraleCheck(unitAt(defenderMoraleKept, "G5", blue), "test",
                        null, h("F5"), new ArrayList<>()),
                "ignore-entrenchment: defender's own morale bonus vs ignoring attacker retained");
        Engine ignoreStop = engine(ignoreRule
                + "unit RED CV mp 3 vp 1 nationality POLAND at F5\n", 3);
        ignoreStop.submit(new Command.MoveUnit(unitAt(ignoreStop, "F5", red).id(),
                List.of(h("G5"), h("H5"))));
        checkEq(h("H5"), unitAt(ignoreStop, "H5", red).hex(),
                "ignore-entrenchment: entering works does not stop movement");
        Engine ignoreCharge = engine("ignore-entrenchment RED nationality=POLAND types=CV\n"
                + "terrain F5 ENTRENCHMENT facing 3\n"
                + "unit RED CV mp 3 vp 1 nationality POLAND at E5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n", 3, 3, 0, 0, 0, 0, 0, 0);
        ignoreCharge.submit(new Command.Charge(unitAt(ignoreCharge, "E5", red).id(),
                h("H5"), List.of(h("F5"), h("G5"))));
        check(!ignoreCharge.state().aliveUnitsAt(h("G5")).isEmpty(),
                "ignore-entrenchment: charge path may pass through works");

        // ---- vphex-group: floor(occupied/per)*vp, named side only, conditional
        Engine vpGroup = engine("terrain G5 TOWN\nterrain H5 TOWN\nterrain I5 TOWN\n"
                + "vphex-group RED terrain TOWN per 2 vp 1\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at G5\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at G5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at I5\n", 3);
        checkEq(0.0, vpGroup.state().totalVp(red),
                "vphex-group: two units in one town hex count as one hex (floor 1/2 = 0)");
        checkEq(0.0, vpGroup.state().totalVp(blue),
                "vphex-group: only the named side scores group VP");
        vpGroup.submit(new Command.MoveUnit(
                vpGroup.state().aliveUnitsAt(h("G5")).stream()
                        .filter(u -> u.type() == UnitType.CV).findFirst().orElseThrow().id(),
                List.of(h("H5"))));
        checkEq(1.0, vpGroup.state().totalVp(red),
                "vphex-group: 2 occupied town hexes = 1 VP");
        vpGroup.submit(new Command.MoveUnit(unitAt(vpGroup, "G5", red).id(), List.of(h("G6"))));
        checkEq(0.0, vpGroup.state().totalVp(red),
                "vphex-group: VP lost when a town is vacated (conditional)");
        Engine vpGroupWin = engine("terrain G5 TOWN\nterrain H5 TOWN\n"
                + "vphex-group RED terrain TOWN per 2 vp 1\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at G5\n"
                + "unit RED GR mp 2 vp 1 nationality REDNAT at H5\n"
                + "victory RED vp-at-least 1\n", 3);
        endTurn(vpGroupWin);
        checkEq(red, vpGroupWin.state().winner(),
                "vphex-group: group VP counts toward vp-at-least victory");

        // ---- exit-hex escape + escaped-at-least
        Engine escape = engine("exit-hex RED F5\n"
                + "unit RED GR mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at I5\n", 3);
        int escapeMiId = unitAt(escape, "F5", red).id();
        check(escape.legalCommands().stream()
                        .anyMatch(c -> c instanceof Command.EscapeUnit esc && esc.unitId() == escapeMiId),
                "escape: legalCommands enumerates EscapeUnit on the exit hex");
        int capBefore = escape.state().capAvailable();
        List<GameEvent> escapeEvents = escape.submit(new Command.EscapeUnit(escapeMiId));
        Unit escapedMi = escape.state().unitById(escapeMiId);
        check(escapedMi.escaped() && !escapedMi.eliminated() && !escapedMi.alive(),
                "escape: unit removed from play, not eliminated");
        checkEq(capBefore - 1, escape.state().capAvailable(),
                "escape: costs the normal Move CAP");
        check(escapedMi.actedThisTurn(), "escape: counts as the unit's action");
        checkEq(0.0, escape.state().totalVp(blue), "escape: no VP to the enemy");
        checkEq(1, escape.state().escapedUnits(red).size(), "escape: escaped units recorded");
        check(escapeEvents.stream().anyMatch(e -> e instanceof GameEvent.UnitEscaped),
                "escape: UnitEscaped event emitted");
        check(escape.state().checkInvariants().isEmpty(), "escape: state invariants hold");
        Engine escapeWrongHex = engine("exit-hex RED F5\n"
                + "unit RED GR mp 2 vp 1 nationality REDNAT at E5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> escapeWrongHex.submit(new Command.EscapeUnit(
                        unitAt(escapeWrongHex, "E5", red).id())),
                "escape: unit not on an exit hex cannot escape");
        Engine escapeImmobile = engine("exit-hex RED F5\nimmobile RED GR throughTurn 2\n"
                + "unit RED GR mp 2 vp 1 nationality REDNAT at F5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> escapeImmobile.submit(new Command.EscapeUnit(
                        unitAt(escapeImmobile, "F5", red).id())),
                "escape: immobile unit cannot escape");
        Engine escapeRigid = engine("exit-hex RED F5\nssr RED RIGID_ARTILLERY\n"
                + "unit RED AR mp 2 vp 1 nationality REDNAT at F5\n", 3);
        int rigidCapBefore = escapeRigid.state().capAvailable();
        escapeRigid.submit(new Command.EscapeUnit(unitAt(escapeRigid, "F5", red).id()));
        checkEq(rigidCapBefore - 2, escapeRigid.state().capAvailable(),
                "escape: Move CAP cost includes MOVE_CAP_COST SSR (Rigid Artillery 2)");
        Engine escapeNoAmbush = engine("exit-hex RED F5\nterrain G5 WOODS\n"
                + "unit RED GR mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 2 vp 1 nationality BLUENAT at G5\n", 3);
        escapeNoAmbush.submit(new Command.EscapeUnit(unitAt(escapeNoAmbush, "F5", red).id()));
        check(escapeNoAmbush.state().pending() == null,
                "escape: exit step triggers no ambush");
        Engine escapeWin = engine("exit-hex RED F5\n"
                + "unit RED GR mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit RED SK mp 2 vp 1 nationality REDNAT at E5\n"
                + "victory-all RED vp-at-least 0\n"
                + "victory-all RED escaped-at-least 2 including-type GR\n", 3, 3, 3);
        escapeWin.submit(new Command.EscapeUnit(unitAt(escapeWin, "F5", red).id()));
        escapeWin.submit(new Command.MoveUnit(unitAt(escapeWin, "E5", red).id(), List.of(h("F5"))));
        endTurn(escapeWin); // BLUE turn; only 1 escaped, no victory yet
        check(escapeWin.state().phase() != GameState.Phase.GAME_OVER,
                "escaped-at-least: one escape does not meet the AND group");
        endTurn(escapeWin); // turn 2 RED (seize declined)
        escapeWin.submit(new Command.EscapeUnit(unitAt(escapeWin, "F5", red).id()));
        endTurn(escapeWin);
        checkEq(red, escapeWin.state().winner(),
                "escaped-at-least: 2 escaped including an GR wins via victory-all");
        Engine escapeWrongType = engine("exit-hex RED F5\n"
                + "unit RED SK mp 2 vp 1 nationality REDNAT at F5\n"
                + "victory-all RED vp-at-least 0\n"
                + "victory-all RED escaped-at-least 1 including-type GR\n", 3, 3);
        escapeWrongType.submit(new Command.EscapeUnit(unitAt(escapeWrongType, "F5", red).id()));
        endTurn(escapeWrongType);
        check(escapeWrongType.state().phase() != GameState.Phase.GAME_OVER,
                "escaped-at-least: including-type not satisfied by another type");
        Engine escapeNotEliminated = engine("exit-hex RED F5\n"
                + "unit RED GR mp 2 vp 1 nationality REDNAT at F5\n"
                + "victory BLUE eliminate-all-units RED\n", 3, 3);
        escapeNotEliminated.submit(new Command.EscapeUnit(
                unitAt(escapeNotEliminated, "F5", red).id()));
        endTurn(escapeNotEliminated);
        check(escapeNotEliminated.state().phase() != GameState.Phase.GAME_OVER,
                "escape: escaped unit does not satisfy eliminate-all-units");

        // ---- ambush-achieved: eligibility + automatic success, scoped, expiring
        Engine achieved = engine("terrain G5 WOODS\nambush-achieved BLUE types=GR,SK throughTurn 1\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at E5\n"
                + "unit BLUE GR mp 2 vp 1 nationality BLUENAT at G5\n",
                3, 9, 0, 0); // CAP, then close dice; a D6 roll of 9 would be invalid
        List<GameEvent> achievedEvents = achieved.submit(
                new Command.MoveUnit(unitAt(achieved, "F5", red).id(), List.of(h("F6"))));
        check(achieved.state().pending() == null,
                "ambush-achieved: automatic, never offered");
        checkEq(2, unitAt(achieved, "F6", red).mp(),
                "ambush-achieved: automatic success, close dice hit the mover");
        check(achievedEvents.stream().anyMatch(e -> e instanceof GameEvent.AmbushAttempt a
                        && a.die() == 0 && a.outcome().contains("achieved")),
                "ambush-achieved: event records no die roll (die 0)");
        List<GameEvent> secondMoveEvents = achieved.submit(
                new Command.MoveUnit(unitAt(achieved, "E5", red).id(), List.of(h("F5"))));
        check(secondMoveEvents.stream().noneMatch(ev -> ev instanceof GameEvent.AmbushAttempt),
                "ambush-achieved: once-per-unit-per-turn limit still applies");
        Engine achievedExpired = engine("terrain G5 WOODS\nambush-achieved BLUE types=GR,SK throughTurn 1\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 2 vp 1 nationality BLUENAT at G5\n", 3, 3, 3);
        endTurn(achievedExpired); // BLUE turn 1
        endTurn(achievedExpired); // turn 2 RED (seize declined)
        List<GameEvent> expiredEvents = achievedExpired.submit(
                new Command.MoveUnit(unitAt(achievedExpired, "F5", red).id(), List.of(h("F6"))));
        check(expiredEvents.stream().noneMatch(ev -> ev instanceof GameEvent.AmbushAttempt),
                "ambush-achieved: expired after throughTurn (Green infantry cannot ambush)");
        Engine achievedScoped = engine("terrain G5 WOODS\nambush-achieved BLUE types=GR throughTurn 1\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 2 vp 1 nationality BLUENAT at G5\n", 3, 6);
        achievedScoped.submit(new Command.MoveUnit(unitAt(achievedScoped, "F5", red).id(),
                List.of(h("F6")))); // automatic normal roll 6: fumble
        checkEq(1, unitAt(achievedScoped, "G5", blue).mp(),
                "ambush-achieved: non-matching type still rolls (6 loses 1 MP)");

        // ---- shipped scenario validates clean
        DataLoader.LoadedData shipped = DataLoader.loadAll(dataDir);
        checkEq(2, shipped.scenarios().size(), "shipped: 2 scenarios (Kalisz, Poltava)");
        check(shipped.scenarios().stream().noneMatch(ScenarioDef::provisional),
                "shipped: no scenario is provisional");
        DataLoader.ValidationReport report = DataLoader.validate(dataDir);
        check(report.errors().isEmpty() && report.warnings().isEmpty(),
                "shipped: validate clean (0 errors, 0 warnings): " + report);
    }

    /**
     * Doctrine/quality traits are ordinary scenario assignments: the engine
     * knows no countries or dates, and an unassigned trait does nothing.
     */
    private static void scenarioTraitTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");
        String liVsLi = "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n";

        Engine eBay = engine("ssr RED BAYONET_DOCTRINE\n" + liVsLi, 5);
        checkEq(4, eBay.previewCombat(unitAt(eBay, "F5", red).id(), CombatKind.CLOSE, h("G5")).diceCount(),
                "trait: BAYONET_DOCTRINE +1 die Close");
        Engine eNone = engine(liVsLi, 5);
        checkEq(3, eNone.previewCombat(unitAt(eNone, "F5", red).id(), CombatKind.CLOSE, h("G5")).diceCount(),
                "trait: unassigned trait does nothing");

        // Elusive reaction DRMs: DR under LI fire starts at DRM -2, so
        // -1 still gives way on D6 5 and -2 gives way on every die.
        for (String[] c : new String[][]{{"ELUSIVE_HORSEMEN", "5", "-3"},
                {"VERY_ELUSIVE_HORSEMEN", "6", "-4"}}) {
            Engine eW = engine("ssr BLUE " + c[0] + "\n"
                    + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                    + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at G5\n",
                    5, Integer.parseInt(c[1]));
            checkEq(Integer.parseInt(c[2]), eW.previewReaction(
                            unitAt(eW, "G5", blue).id(), unitAt(eW, "F5", red).id(),
                            Reaction.Kind.FIRE).totalDrm(),
                    "trait: " + c[0] + " reaction DRM in the preview pipeline");
            eW.submit(new Command.Fire(unitAt(eW, "F5", red).id(), h("G5")));
            check(eW.state().aliveUnitsAt(h("G5")).stream()
                            .noneMatch(u -> u.side().equals(blue)),
                    "trait: " + c[0] + " makes the DR give way");
            checkEq(red, eW.state().pending().decidingSide(),
                    "trait: " + c[0] + " leaves only the attacker's re-aim");
            resolveOption(eW, "Cancel fire");
        }

        // ELUSIVE_LIGHT_HORSE auto-retreat vs Infantry Close Combat.
        Engine eHu = engine("ssr BLUE ELUSIVE_LIGHT_HORSE\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE HU mp 4 vp 1 nationality BLUENAT at G5\n", 5);
        int huId = unitAt(eHu, "G5", blue).id();
        List<GameEvent> huEvents = eHu.submit(
                new Command.CloseCombat(unitAt(eHu, "F5", red).id(), h("G5")));
        checkEq(0, reactionEvent(huEvents, huId).die(),
                "trait: ELUSIVE_LIGHT_HORSE automatic retreat uses no die");
        check(eHu.state().pending() == null,
                "trait: ELUSIVE_LIGHT_HORSE asks nobody anything");
        check(eHu.state().aliveUnitsAt(h("G5")).stream()
                        .noneMatch(u -> u.side().equals(blue)),
                "trait: ELUSIVE_LIGHT_HORSE auto-retreats from Infantry Close Combat");

        // UNWIELDY_CAVALRY: failed morale = 1 hit on charge.
        Engine eUnw = engine("ssr RED UNWIELDY_CAVALRY\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at E5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n",
                5, 6, 1, 1, 1, 1, 1, 1, 1, 1, 1);
        Unit cv = unitAt(eUnw, "E5", red);
        eUnw.submit(new Command.Charge(cv.id(), h("G5"), List.of(h("F5"))));
        checkEq(2, cv.mp(), "trait: UNWIELDY_CAVALRY takes hit on failed morale");

        // GR is low-quality INFANTRY: 2-MP dice cap, INFANTRY trait scopes,
        // stacking, charge/close reactions.
        Engine eMi2 = engine("unit RED GR mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 5);
        checkEq(2, eMi2.previewCombat(unitAt(eMi2, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).diceCount(),
                "GR infantry: at most 2 dice at 2 MP");
        Engine eMiBay = engine("ssr RED BAYONET_DOCTRINE\n"
                + "unit RED GR mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 5);
        checkEq(4, eMiBay.previewCombat(unitAt(eMiBay, "F5", red).id(),
                        CombatKind.CLOSE, h("G5")).diceCount(),
                "GR infantry: INFANTRY trait scope includes GR");
        Engine eMiStack = engine("unit RED GR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at G5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at I5\n", 5);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> eMiStack.submit(new Command.MoveUnit(
                        unitAt(eMiStack, "F5", red).id(), List.of(h("G5")))),
                "GR infantry: cannot stack with LI");
        Engine eMiSk = engine("unit RED GR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit RED SK mp 3 vp 1 nationality REDNAT at G5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at I5\n", 5);
        eMiSk.submit(new Command.MoveUnit(unitAt(eMiSk, "F5", red).id(), List.of(h("G5"))));
        checkEq(2, eMiSk.state().aliveUnitsAt(h("G5")).size(),
                "GR infantry: may stack with SK");
        Engine eMiBag = engine("baggage RED at G5 vp 1 nationality REDNAT\n"
                + "unit RED GR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at I5\n", 5);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> eMiBag.submit(new Command.MoveUnit(
                        unitAt(eMiBag, "F5", red).id(), List.of(h("G5")))),
                "GR infantry: baggage may not stack with GR");
        // Charge defence: GR vs CV is reaction DRM -3, so only D6 6 stands
        // and defensive-fires; formed infantry is never auto-shaken.
        Engine eMiCharge = engine("unit RED CV mp 3 vp 1 nationality REDNAT at E5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n",
                5, 6, 9, 0, 0, 0, 0, 0);
        Unit charger = unitAt(eMiCharge, "E5", red);
        eMiCharge.submit(new Command.Charge(charger.id(), h("G5"), List.of(h("F5"))));
        checkEq(2, charger.mp(), "GR infantry: defensive fire vs charge after standing");
        check(unitAt(eMiCharge, "G5", blue).alive(),
                "GR infantry: stood, holds the hex vs charge");
        // Close defence: formed infantry never withdraws before combat.
        // GR vs LI is DRM -2; D6 1 is shaken in the hex, and only the
        // attacker's dice can move it (here they miss, so it retreats after).
        Engine eMiClose = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n", 5, 1, 0, 0, 0);
        List<GameEvent> miCloseEvents = eMiClose.submit(
                new Command.CloseCombat(unitAt(eMiClose, "F5", red).id(), h("G5")));
        check(miCloseEvents.stream().noneMatch(ev -> ev instanceof GameEvent.Withdrew),
                "GR infantry: never withdraws before close combat");
        check(miCloseEvents.stream().anyMatch(ev -> ev instanceof GameEvent.Retreated),
                "GR infantry: shaken retreat happens after the dice");
        check(eMiClose.state().pending() == null, "GR infantry: no reaction decision");
    }

    // -------------------------------------- automatic reactions / initiative

    private static String seizeScenario(int turns, int redRating, int blueRating,
                                        String extra) {
        return "scenario Seize\n"
                + "turns " + turns + "\n"
                + "first RED\n"
                + "side RED baseCap 0\n"
                + "side BLUE baseCap 0\n"
                + "leader RED RedAC rating " + redRating
                + " subordinateRating 1 role ARMY_COMMANDER nationality REDNAT"
                + " charismatic false at A1\n"
                + "leader BLUE BlueAC rating " + blueRating
                + " subordinateRating 1 role ARMY_COMMANDER nationality BLUENAT"
                + " charismatic false at M9\n"
                + "victory RED vp-at-least 99\n"
                + "victory BLUE vp-at-least 99\n"
                + "timeout DRAW\n" + extra;
    }

    private static Engine seizeEngine(int turns, int redRating, int blueRating,
                                      String extra, int... dice) {
        return new Engine(DataLoader.parseScenario("seize.scenario",
                seizeScenario(turns, redRating, blueRating, extra)),
                syntheticCharts(), new ScriptedDice(dice));
    }

    /**
     * The no-input turn in detail: exact reaction probabilities from the
     * engine's own DRM pipeline, automatic bookkeeping, ambush chains,
     * end-of-turn seize initiative, and the pruned trait catalogue.
     */
    private static void automaticReactionTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");

        // Headline probabilities. HU vs CV charge in the clear: weight -2,
        // doctrine -1, clear vs heavier horsemen -1, charged by heavier -1.
        Engine hu = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE HU mp 2 vp 0.5 nationality BLUENAT at G5\n", 3);
        Reaction.Preview huPreview = hu.previewReaction(unitAt(hu, "G5", blue).id(),
                unitAt(hu, "F5", red).id(), Reaction.Kind.CHARGE);
        checkEq(-5, huPreview.totalDrm(), "reaction odds: HU vs CV clear charge DRM -5");
        checkProbability(1.0, huPreview.giveWayProbability(),
                "reaction odds: HU vs CV clear charge always gives way");
        check(huPreview.modifiers().stream().anyMatch(m -> m.name().startsWith("Weight"))
                        && huPreview.modifiers().stream()
                                .anyMatch(m -> m.name().startsWith("Doctrine"))
                        && huPreview.modifiers().stream()
                                .anyMatch(m -> m.name().equals("Terrain (CLEAR)"))
                        && huPreview.modifiers().stream()
                                .anyMatch(m -> m.name().equals("Charged by heavier troops")),
                "reaction odds: every DRM is named");

        // SK in woods vs LI close combat: -2 -1 +3 = 0, an even three ways.
        Engine skWoods = engine("terrain G5 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 2 vp 1 nationality BLUENAT at G5\n", 3);
        Reaction.Preview skPreview = skWoods.previewReaction(
                unitAt(skWoods, "G5", blue).id(), unitAt(skWoods, "F5", red).id(),
                Reaction.Kind.CLOSE);
        checkEq(0, skPreview.totalDrm(), "reaction odds: SK woods vs LI close DRM 0");
        checkProbability(1.0 / 3, skPreview.giveWayProbability(),
                "reaction odds: SK woods gives way 33%");
        checkProbability(1.0 / 3, skPreview.standProbability(),
                "reaction odds: SK woods stands 33%");
        checkProbability(1.0 / 3, skPreview.firmProbability(),
                "reaction odds: SK woods firm 33%");

        // CV vs CV charge: doctrine +1 only.
        Engine cvCv = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE CV mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        Reaction.Preview cvPreview = cvCv.previewReaction(
                unitAt(cvCv, "G5", blue).id(), unitAt(cvCv, "F5", red).id(),
                Reaction.Kind.CHARGE);
        checkProbability(1.0 / 6, cvPreview.giveWayProbability(),
                "reaction odds: CV vs CV gives way 17%");
        checkProbability(1.0 / 3, cvPreview.standProbability(),
                "reaction odds: CV vs CV stands 33%");
        checkProbability(1.0 / 2, cvPreview.firmProbability(),
                "reaction odds: CV vs CV countercharges 50%");

        // GR vs CV charge: weight -1, doctrine -1, heavier charger -1.
        Engine grCv = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 2 vp 0.5 nationality BLUENAT at G5\n", 3);
        Reaction.Preview grPreview = grCv.previewReaction(
                unitAt(grCv, "G5", blue).id(), unitAt(grCv, "F5", red).id(),
                Reaction.Kind.CHARGE);
        checkProbability(5.0 / 6, grPreview.giveWayProbability(),
                "reaction odds: GR vs CV shaken 83%");
        checkProbability(1.0 / 6, grPreview.standProbability(),
                "reaction odds: GR vs CV stands only on D6 6");
        checkProbability(0.0, grPreview.firmProbability(),
                "reaction odds: GR vs CV is never firm");

        // Pikes: +2 against horsemen only, no flank or infantry effect.
        Engine pikes = engine("ssr BLUE INFANTRY_WITH_PIKES\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at H5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 3);
        Reaction.Preview pikesVsHorse = pikes.previewReaction(
                unitAt(pikes, "G5", blue).id(), unitAt(pikes, "F5", red).id(),
                Reaction.Kind.CHARGE);
        checkEq(3, pikesVsHorse.totalDrm(),
                "reaction traits: pikes +2 and doctrine +1 vs cavalry");
        checkProbability(0.0, pikesVsHorse.giveWayProbability(),
                "reaction traits: pike LI never gives way to CV");
        check(pikesVsHorse.modifiers().stream()
                        .anyMatch(m -> m.name().equals("INFANTRY_WITH_PIKES") && m.value() == 2),
                "reaction traits: pikes DRM named");
        Reaction.Preview pikesVsFoot = pikes.previewReaction(
                unitAt(pikes, "G5", blue).id(), unitAt(pikes, "H5", red).id(),
                Reaction.Kind.CLOSE);
        checkEq(1, pikesVsFoot.totalDrm(),
                "reaction traits: pikes do nothing against infantry");
        check(pikesVsFoot.modifiers().stream()
                        .noneMatch(m -> m.name().equals("INFANTRY_WITH_PIKES")),
                "reaction traits: no pike modifier against infantry");

        // Elusive traits shift the same CV-vs-CV roll down by 1 or 2.
        for (Object[] c : new Object[][]{{"ELUSIVE_HORSEMEN", 0},
                {"VERY_ELUSIVE_HORSEMEN", -1}}) {
            Engine elusive = engine("ssr BLUE " + c[0] + "\n"
                    + "unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                    + "unit BLUE CV mp 3 vp 1 nationality BLUENAT at G5\n", 3);
            checkEq(c[1], elusive.previewReaction(unitAt(elusive, "G5", blue).id(),
                            unitAt(elusive, "F5", red).id(), Reaction.Kind.CHARGE).totalDrm(),
                    "reaction traits: " + c[0] + " DRM");
        }
        Engine lightHorse = engine("ssr BLUE ELUSIVE_LIGHT_HORSE\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at H5\n"
                + "unit BLUE HU mp 2 vp 0.5 nationality BLUENAT at G5\n", 3);
        Reaction.Preview auto = lightHorse.previewReaction(
                unitAt(lightHorse, "G5", blue).id(), unitAt(lightHorse, "F5", red).id(),
                Reaction.Kind.CLOSE);
        check(!auto.rolls() && auto.automaticBand() == Reaction.Band.GIVE_WAY,
                "reaction traits: elusive light horse gives way to infantry with no die");
        checkEq(-6, lightHorse.previewReaction(unitAt(lightHorse, "G5", blue).id(),
                        unitAt(lightHorse, "H5", red).id(), Reaction.Kind.CLOSE).totalDrm(),
                "reaction traits: elusive light horse -2 also applies vs cavalry");

        // Leaders: rating 1-2 gives +1, 3-4 gives +2, foreign leaders give
        // nothing unless exempt, and only the best applicable leader counts.
        Engine led = engine(
                "leader BLUE Sub rating 3 subordinateRating 1 role SUBORDINATE nationality BLUENAT charismatic false at G5\n"
                + "leader BLUE Sub2 rating 2 subordinateRating 1 role SUBORDINATE nationality BLUENAT charismatic false at G5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        Reaction.Preview ledPreview = led.previewReaction(
                unitAt(led, "G5", blue).id(), unitAt(led, "F5", red).id(),
                Reaction.Kind.CLOSE);
        checkEq(1, ledPreview.totalDrm(),
                "reaction leader: DR -1 plus best leader +2, leaders do not stack");
        check(ledPreview.modifiers().stream()
                        .anyMatch(m -> m.name().equals("Leader (Sub)") && m.value() == 2),
                "reaction leader: rating-3 leader named at +2");
        Engine foreignLed = engine(
                "leader BLUE Sub rating 3 subordinateRating 1 role SUBORDINATE nationality FOREIGN charismatic false at G5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(-1, foreignLed.previewReaction(unitAt(foreignLed, "G5", blue).id(),
                        unitAt(foreignLed, "F5", red).id(), Reaction.Kind.CLOSE).totalDrm(),
                "reaction leader: foreign leader gives no DRM");
        Engine exemptLed = engine(
                "leader BLUE Sub rating 3 subordinateRating 1 role SUBORDINATE nationality FOREIGN charismatic false foreignLeaderExempt true at G5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(1, exemptLed.previewReaction(unitAt(exemptLed, "G5", blue).id(),
                        unitAt(exemptLed, "F5", red).id(), Reaction.Kind.CLOSE).totalDrm(),
                "reaction leader: foreign-exempt leader gives the DRM");

        // Terrain is the position itself; entrenchment only across the works.
        for (Object[] c : new Object[][]{{"HILL", 2}, {"WOODS", 3}, {"TOWN", 3},
                {"FORT", 4}, {"SWAMP", 0}, {"RIVER", 0}, {"BRIDGE", 0}}) {
            Engine terrain = engine("terrain G5 " + c[0] + "\n"
                    + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                    + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 3);
            checkEq(c[1], terrain.previewReaction(unitAt(terrain, "G5", blue).id(),
                            unitAt(terrain, "F5", red).id(), Reaction.Kind.CLOSE).totalDrm(),
                    "reaction terrain: LI in " + c[0]);
        }
        Engine works = engine("terrain G5 ENTRENCHMENT facing 3\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at H5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(3, works.previewReaction(unitAt(works, "G5", blue).id(),
                        unitAt(works, "F5", red).id(), Reaction.Kind.CLOSE).totalDrm(),
                "reaction terrain: entrenchment +2 across the works");
        checkEq(1, works.previewReaction(unitAt(works, "G5", blue).id(),
                        unitAt(works, "H5", red).id(), Reaction.Kind.CLOSE).totalDrm(),
                "reaction terrain: no entrenchment DRM from behind");
        Engine oneMp = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 1 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(0, oneMp.previewReaction(unitAt(oneMp, "G5", blue).id(),
                        unitAt(oneMp, "F5", red).id(), Reaction.Kind.CLOSE).totalDrm(),
                "reaction: 1 MP is -1");

        // Who rolls at all: fire drives off only the light screen, and
        // artillery never rolls.
        Engine who = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE CV mp 3 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE AR mp 2 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0);
        int whoCvId = who.state().units().stream().filter(u -> u.type() == UnitType.CV)
                .findFirst().orElseThrow().id();
        int whoArId = who.state().units().stream().filter(u -> u.type() == UnitType.AR)
                .findFirst().orElseThrow().id();
        int whoAttackerId = unitAt(who, "F5", red).id();
        check(!who.previewReaction(whoCvId, whoAttackerId, Reaction.Kind.FIRE).rolls(),
                "reaction: CV does not react to fire");
        check(!who.previewReaction(whoArId, whoAttackerId, Reaction.Kind.FIRE).rolls()
                        && who.previewReaction(whoArId, whoAttackerId, Reaction.Kind.CLOSE)
                                .automaticBand() == Reaction.Band.STAND
                        && who.previewReaction(whoArId, whoAttackerId, Reaction.Kind.CHARGE)
                                .automaticBand() == Reaction.Band.GIVE_WAY,
                "reaction: artillery stands to fire/close, shaken by charge, never rolls");
        List<GameEvent> whoEvents = who.submit(new Command.Fire(whoAttackerId, h("G5")));
        check(whoEvents.stream().noneMatch(ev -> ev instanceof GameEvent.DefenderReaction),
                "reaction: fire at CV+AR rolls no reactions");

        // All reactions in a hex are rolled before anyone withdraws, so a
        // leader following one unit cannot change another unit's roll.
        Engine both = engine(
                "leader BLUE Sub rating 1 subordinateRating 1 role SUBORDINATE nationality BLUENAT charismatic false at G5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE SK mp 2 vp 1 nationality BLUENAT at G5\n", 3, 1, 1);
        List<GameEvent> bothEvents = both.submit(
                new Command.Fire(unitAt(both, "F5", red).id(), h("G5")));
        int lastReaction = -1, firstWithdraw = Integer.MAX_VALUE;
        for (int i = 0; i < bothEvents.size(); i++) {
            if (bothEvents.get(i) instanceof GameEvent.DefenderReaction) lastReaction = i;
            if (bothEvents.get(i) instanceof GameEvent.Withdrew) {
                firstWithdraw = Math.min(firstWithdraw, i);
            }
        }
        checkEq(2L, bothEvents.stream()
                        .filter(ev -> ev instanceof GameEvent.DefenderReaction).count(),
                "reaction order: both light defenders react");
        check(lastReaction < firstWithdraw,
                "reaction order: every roll precedes every withdrawal");
        resolveOption(both, "Cancel fire");

        // Re-aimed fire provokes no second reaction.
        Engine reaim = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at G5\n", 3, 1, 9, 0, 0);
        int reaimDrId = unitAt(reaim, "G5", blue).id();
        reaim.submit(new Command.Fire(unitAt(reaim, "F5", red).id(), h("G5")));
        Hex withdrawnTo = reaim.state().unitById(reaimDrId).hex();
        List<GameEvent> reaimEvents = resolveOption(reaim, HexGrid.label(withdrawnTo));
        check(reaimEvents.stream().noneMatch(ev -> ev instanceof GameEvent.DefenderReaction),
                "reaction: re-aimed fire rolls no second reaction");
        checkEq(2, reaim.state().unitById(reaimDrId).mp(),
                "reaction: re-aimed fire still hits the withdrawn unit");

        // Defensive fire never provokes a reaction either.
        Engine defensive = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n",
                3, 2, 9, 0, 0, 0, 0, 0);
        List<GameEvent> defensiveEvents = defensive.submit(
                new Command.CloseCombat(unitAt(defensive, "F5", red).id(), h("G5")));
        checkEq(1L, defensiveEvents.stream()
                        .filter(ev -> ev instanceof GameEvent.DefenderReaction).count(),
                "reaction: defensive fire adds no reaction roll");

        // Shaken defenders stay if defensive fire eliminates the attacker
        // before its dice.
        Engine shakenStays = engine("unit RED LI mp 1 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE AR mp 4 vp 1 nationality BLUENAT at G5\n", 3, 1, 9, 0, 0);
        List<GameEvent> shakenEvents = shakenStays.submit(
                new Command.CloseCombat(unitAt(shakenStays, "F5", red).id(), h("G5")));
        check(shakenEvents.stream().noneMatch(ev -> ev instanceof GameEvent.DiceRolled d
                        && d.kind() == CombatKind.CLOSE),
                "reaction: dead attacker rolls no close dice");
        checkEq(2, shakenStays.state().aliveUnitsAt(h("G5")).size(),
                "reaction: shaken defender stays when the attacker dies first");

        // A countercharge is simultaneous even when the charger kills the
        // countercharger: both pools were rolled first.
        Engine simultaneous = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE CV mp 1 vp 1 nationality BLUENAT at H5\n",
                3, 5, 9, 0, 0, 9, 0, 0);
        simultaneous.submit(new Command.Charge(unitAt(simultaneous, "F5", red).id(),
                h("H5"), List.of(h("G5"))));
        check(simultaneous.state().units().stream()
                        .filter(u -> u.side().equals(blue)).allMatch(u -> u.eliminated()),
                "counter-charge: charger kills the countercharger");
        checkEq(2, simultaneous.state().units().stream()
                        .filter(u -> u.side().equals(red)).findFirst().orElseThrow().mp(),
                "counter-charge: dead countercharger's dice still land");

        // ---- automatic hit allocation
        // VP dominates troop quality in a tie.
        Engine vpTie = engine("terrain H5 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 3 vp 0.5 nationality BLUENAT at H5\n"
                + "unit BLUE SK mp 3 vp 2 nationality BLUENAT at H5\n", 3, 5, 9, 0, 0);
        vpTie.submit(new Command.Fire(unitAt(vpTie, "F5", red).id(), h("H5")));
        checkEq(2, vpTie.state().aliveUnitsAt(h("H5")).stream()
                        .filter(u -> u.type() == UnitType.LI).findFirst().orElseThrow().mp(),
                "bookkeeping: low-VP LI takes the tied hit");
        checkEq(3, vpTie.state().aliveUnitsAt(h("H5")).stream()
                        .filter(u -> u.type() == UnitType.SK).findFirst().orElseThrow().mp(),
                "bookkeeping: high-VP SK is protected");
        // Exact value tie (SK 100+25+6, DR 90+35+6): lowest unit id.
        Engine exactTie = engine("terrain H5 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 3 vp 1 nationality BLUENAT at H5\n"
                + "unit BLUE DR mp 3 vp 0.9 nationality BLUENAT at H5\n",
                3, 5, 3, 9, 0, 0);
        exactTie.submit(new Command.Fire(unitAt(exactTie, "F5", red).id(), h("H5")));
        checkEq(2, exactTie.state().aliveUnitsAt(h("H5")).stream()
                        .filter(u -> u.type() == UnitType.SK).findFirst().orElseThrow().mp(),
                "bookkeeping: exact value tie goes to the lowest unit id");
        // Sequential: after the tied SK drops, the LI is highest and is next.
        Engine sequential = engine("terrain H5 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 3 vp 1 nationality BLUENAT at H5\n"
                + "unit BLUE SK mp 3 vp 1 nationality BLUENAT at H5\n", 3, 5, 9, 9, 0);
        sequential.submit(new Command.Fire(unitAt(sequential, "F5", red).id(), h("H5")));
        check(sequential.state().aliveUnitsAt(h("H5")).stream().allMatch(u -> u.mp() == 2),
                "bookkeeping: hits re-evaluate highest MP one at a time");

        // ---- scored retreat destinations
        Engine woodsExit = engine("terrain G4 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(h("G4"), woodsExit.automaticRetreatDestination(
                        unitAt(woodsExit, "G5", blue).id(), h("F5")),
                "bookkeeping: retreat prefers woods to clear");
        Engine vpExit = engine("terrain G4 WOODS\nvphex H5 1\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(h("H5"), vpExit.automaticRetreatDestination(
                        unitAt(vpExit, "G5", blue).id(), h("F5")),
                "bookkeeping: an unheld VP hex beats woods");
        Engine exposed = engine("terrain H5 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit RED GR mp 2 vp 1 nationality REDNAT at I5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(h("G6"), exposed.automaticRetreatDestination(
                        unitAt(exposed, "G5", blue).id(), h("F5")),
                "bookkeeping: enemy adjacency outweighs woods");
        Engine cohesion = engine(
                "leader BLUE Sub rating 1 subordinateRating 1 role SUBORDINATE nationality BLUENAT charismatic false at H5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(h("H5"), cohesion.automaticRetreatDestination(
                        unitAt(cohesion, "G5", blue).id(), h("F5")),
                "bookkeeping: retreat joins a friendly leader");

        // ---- scored lone-leader placement
        Engine leaderValue = engine(
                "leader BLUE Sub rating 1 subordinateRating 1 role SUBORDINATE nationality BLUENAT charismatic false at G5\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE EL mp 4 vp 2 nationality BLUENAT at I5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G3\n", 3);
        leaderValue.submit(new Command.MoveUnit(unitAt(leaderValue, "F5", red).id(),
                List.of(h("G5"))));
        checkEq(h("I5"), leaderValue.state().leaders().stream()
                        .filter(l -> l.name().equals("Sub")).findFirst().orElseThrow().hex(),
                "bookkeeping: lone leader joins the more valuable unit");
        Engine leaderForeign = engine(
                "leader BLUE Sub rating 1 subordinateRating 1 role SUBORDINATE nationality BLUENAT charismatic false at G5\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE EL mp 4 vp 2 nationality FOREIGN at I5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G3\n", 3);
        leaderForeign.submit(new Command.MoveUnit(unitAt(leaderForeign, "F5", red).id(),
                List.of(h("G5"))));
        checkEq(h("G3"), leaderForeign.state().leaders().stream()
                        .filter(l -> l.name().equals("Sub")).findFirst().orElseThrow().hex(),
                "bookkeeping: leader prefers units it can actually benefit");

        // ---- ambush chains and continuations
        // Two qualified ambushers next to the entered hex both attempt, in
        // turn, and the mover then continues its path.
        Engine twoAmbush = engine("terrain G5 WOODS\nterrain G6 WOODS\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 3 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE HU mp 2 vp 0.5 nationality BLUENAT at G6\n",
                3, 4, 2, 9, 0, 0);
        int moverId = unitAt(twoAmbush, "F5", red).id();
        List<GameEvent> twoEvents = twoAmbush.submit(
                new Command.MoveUnit(moverId, List.of(h("F6"), h("F7"))));
        checkEq(2L, twoEvents.stream()
                        .filter(ev -> ev instanceof GameEvent.AmbushAttempt).count(),
                "ambush: second qualified ambusher attempts in turn");
        checkEq(2, twoAmbush.state().unitById(moverId).mp(),
                "ambush: successful second attempt hits the mover");
        checkEq(h("F7"), twoAmbush.state().unitById(moverId).hex(),
                "ambush: mover continues its path afterwards");
        check(twoAmbush.state().pending() == null, "ambush chain: no decisions");

        // A charge approach can be ambushed and still reaches reactions.
        Engine chargeAmbush = engine("terrain G6 WOODS\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at E5\n"
                + "unit BLUE SK mp 2 vp 1 nationality BLUENAT at G6\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n",
                3, 4, 3, 0, 0, 0, 0, 0, 0);
        List<GameEvent> chargeAmbushEvents = chargeAmbush.submit(
                new Command.Charge(unitAt(chargeAmbush, "E5", red).id(), h("H5"),
                        List.of(h("F5"), h("G5"))));
        check(chargeAmbushEvents.stream()
                        .anyMatch(ev -> ev instanceof GameEvent.AmbushAttempt),
                "ambush: charge approach is ambushed automatically");
        check(chargeAmbushEvents.stream()
                        .anyMatch(ev -> ev instanceof GameEvent.DefenderReaction),
                "ambush: charge still reaches defender reactions");

        // ---- seize initiative
        // Exactly 1 current CAP pays for it; storage is unchanged; success
        // makes the challenger act first next turn, and then the other side
        // is the one who may challenge. A tie keeps the holder.
        Engine seize = seizeEngine(3, 2, 2,
                "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at I5\n",
                1, 1, 6, 1, 3, 3, 4, 4, 3);
        check(!seize.canAttemptSeize()
                        && seize.seizeIneligibilityReason().contains("already holds"),
                "seize: the holder cannot attempt it");
        check(seize.legalCommands().stream()
                        .noneMatch(c -> c instanceof Command.EndTurn e && e.attemptSeize()),
                "seize: not enumerated for the holder");
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> seize.submit(new Command.EndTurn(true)),
                "seize: illegal attempt rejected");
        checkEq(red, seize.state().activeSide(),
                "seize: rejected attempt leaves the turn untouched");
        seize.submit(new Command.EndTurn());
        checkEq(1, seize.state().capAvailable(), "seize setup: exactly 1 CAP left");
        check(seize.canAttemptSeize(), "seize: second side with 1 CAP may attempt");
        checkProbability(15.0 / 36, seize.seizeSuccessProbability(),
                "seize: equal commanders succeed 15/36 (tie keeps holder)");
        check(seize.legalCommands().contains(new Command.EndTurn())
                        && seize.legalCommands().contains(new Command.EndTurn(true)),
                "seize: plain and seizing end of turn both enumerated");
        List<GameEvent> seizeEvents = seize.submit(new Command.EndTurn(true));
        check(seizeEvents.stream().anyMatch(ev -> ev instanceof GameEvent.CapStored c
                        && c.side().equals(blue) && c.amount() == 2),
                "seize: storage is still the full AC rating");
        check(seizeEvents.stream().anyMatch(
                        ev -> ev instanceof GameEvent.InitiativeSeizeAttempt a
                                && a.success() && a.challengerDie() == 6 && a.holderDie() == 1),
                "seize: attempt logged with both dice");
        checkEq(2, seize.state().turn(), "seize: next game turn begins");
        checkEq(blue, seize.state().initiativeHolder(), "seize: holder changes dynamically");
        checkEq(List.of(blue, red), seize.state().turnOrder(),
                "seize: new holder acts first");
        checkEq(blue, seize.state().activeSide(), "seize: challenger opens the next turn");
        checkEq(4, seize.state().capAvailable(),
                "seize: stored 2 plus CAP bonus 2, attempt paid from last turn");
        checkEq(1, seize.state().seizeAttemptsUsed(blue), "seize: attempt counted");
        check(!seize.canAttemptSeize(), "seize: new holder cannot challenge itself");
        seize.submit(new Command.EndTurn());
        check(seize.canAttemptSeize(),
                "seize: the former holder is now the challenger");
        List<GameEvent> tieEvents = seize.submit(new Command.EndTurn(true));
        check(tieEvents.stream().anyMatch(
                        ev -> ev instanceof GameEvent.InitiativeSeizeAttempt a && !a.success()),
                "seize: equal totals fail");
        checkEq(blue, seize.state().initiativeHolder(), "seize: tie keeps the holder");
        checkEq(blue, seize.state().activeSide(), "seize: holder still acts first after a tie");

        // No current CAP: the storage the AC is about to earn cannot pay.
        Engine noCap = seizeEngine(3, 2, 2,
                "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at I5\n", 3, 1);
        noCap.submit(new Command.EndTurn());
        noCap.submit(new Command.MoveUnit(unitAt(noCap, "I5", blue).id(), List.of(h("I6"))));
        checkEq(0, noCap.state().capAvailable(), "seize setup: pool spent");
        check(!noCap.canAttemptSeize()
                        && noCap.seizeIneligibilityReason().contains("no CAP"),
                "seize: stored CAP never pays for an attempt");
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> noCap.submit(new Command.EndTurn(true)),
                "seize: attempt with an empty pool rejected");

        // No next turn, rating 0, exhausted attempts, and no commander.
        Engine lastTurn = seizeEngine(1, 2, 2,
                "unit BLUE LI mp 4 vp 1 nationality BLUENAT at I5\n", 3, 3);
        lastTurn.submit(new Command.EndTurn());
        check(!lastTurn.canAttemptSeize()
                        && lastTurn.seizeIneligibilityReason().contains("no next game turn"),
                "seize: no attempt on the last turn");
        Engine ratingZero = seizeEngine(3, 2, 0,
                "unit BLUE LI mp 4 vp 1 nationality BLUENAT at I5\n", 3, 3);
        ratingZero.submit(new Command.EndTurn());
        check(!ratingZero.canAttemptSeize()
                        && ratingZero.seizeIneligibilityReason().contains("exhausted"),
                "seize: a rating-0 commander has no attempts");
        Engine exhausted = seizeEngine(3, 2, 1,
                "unit BLUE LI mp 4 vp 1 nationality BLUENAT at I5\n",
                3, 3, 1, 6, 3, 3);
        exhausted.submit(new Command.EndTurn());
        exhausted.submit(new Command.EndTurn(true)); // 1+1 against 6+2: fails
        exhausted.submit(new Command.EndTurn());
        checkEq(1, exhausted.state().seizeAttemptsUsed(blue),
                "seize: failed attempt still counts");
        check(!exhausted.canAttemptSeize()
                        && exhausted.seizeIneligibilityReason().contains("exhausted"),
                "seize: attempts are limited to the AC rating");
        String noCommander = seizeScenario(3, 2, 2,
                "unit BLUE LI mp 4 vp 1 nationality BLUENAT at I5\n")
                .lines().filter(l -> !l.startsWith("leader BLUE"))
                .reduce("", (a, b) -> a + b + "\n");
        Engine leaderless = new Engine(DataLoader.parseScenario("seize.scenario", noCommander),
                syntheticCharts(), new ScriptedDice(3, 3));
        leaderless.submit(new Command.EndTurn());
        check(!leaderless.canAttemptSeize()
                        && leaderless.seizeIneligibilityReason().contains("no Army Commander"),
                "seize: no commander, no attempt");

        // A dead holder commander rates 0 in the opposed roll.
        Engine deadHolder = seizeEngine(3, 2, 2,
                "unit RED GR mp 1 vp 1 nationality REDNAT at A1\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at B1\n",
                3, 3, 9, 5, 0, 1);
        deadHolder.submit(new Command.EndTurn());
        deadHolder.submit(new Command.Fire(unitAt(deadHolder, "B1", blue).id(), h("A1")));
        resolveOption(deadHolder, "Stay");
        check(deadHolder.state().armyCommander(red) == null,
                "seize setup: holder commander eliminated");
        checkProbability(26.0 / 36, deadHolder.seizeSuccessProbability(),
                "seize: dead holder commander rates 0");

        // Replacement resets the attempts: a fresh commander may fish again.
        Engine replaced = seizeEngine(4, 2, 1,
                "leader BLUE Sub rating 1 subordinateRating 2 role SUBORDINATE nationality BLUENAT charismatic false at I5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at L9\n"
                + "unit BLUE GR mp 1 vp 1 nationality BLUENAT at M9\n",
                3, 3, 1, 6, 3, 9, 5, 0, 1, 3, 2);
        replaced.submit(new Command.EndTurn());
        replaced.submit(new Command.EndTurn(true)); // the rating-1 AC's only attempt, failed
        replaced.submit(new Command.Fire(unitAt(replaced, "L9", red).id(), h("M9")));
        resolveOption(replaced, "Stay");
        replaced.submit(new Command.EndTurn());
        check(replaced.state().pending() instanceof PendingDecision.AcReplacement,
                "seize setup: replacement offered on the side's own turn");
        checkEq(blue, replaced.state().pending().decidingSide(),
                "seize setup: replacement is the active side's decision");
        replaced.submit(new Command.ResolveDecision(0)); // D6 2 <= AC rating 2
        checkEq(0, replaced.state().seizeAttemptsUsed(blue),
                "seize: replacement resets attempts");
        check(replaced.canAttemptSeize(),
                "seize: replacement commander has fresh attempts");

        // ---- pruned trait catalogue
        checkEq(15, syntheticCharts().ssrDefs().size(),
                "traits: exactly 15 catalogue entries");
        for (String removed : List.of("ROUGH_TERRAIN_MASTERY", "TENACIOUS_LINE",
                "BAYONET_ASSAULT", "SHOCK_DOCTRINE", "FIERCE_SHOCK",
                "STEADY_INFANTRY", "MOUNTED_FIRE", "NO_SUCH_TRAIT")) {
            String message = null;
            try {
                engine("ssr RED " + removed + "\n"
                        + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n", 3);
            } catch (Exceptions.UnknownDataException ex) {
                message = ex.getMessage();
            }
            check(message != null && message.contains(removed),
                    "traits: removed/unknown trait fails by name: " + removed);
        }
        ChartData badEffect = syntheticCharts();
        DataLoader.parseSsr(badEffect, "ssr.txt", "ssr MYSTERY effect TELEPORT INFANTRY\n");
        Engine mystery = new Engine(scenario("ssr RED MYSTERY\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE GR mp 3 vp 1 nationality BLUENAT at G5\n"),
                badEffect, new ScriptedDice(3));
        checkThrows(Exceptions.UnknownDataException.class,
                () -> mystery.previewCombat(unitAt(mystery, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")),
                "traits: unknown effect code refuses rather than guessing");
    }

    // ------------------------------------------ named units / editor data APIs

    /** Every directive the engine supports, in one synthetic scenario. */
    private static final String FULL_DIRECTIVES = """
            scenario Full_Test
            turns 14
            first BLUE
            provisional true
            date 1708-07-14
            subtitle Åäö — a subtitle with "quotes"
            background First paragraph, with "quoted prose" and åäö.
            background Second paragraph.
            hill-effects always
            side RED baseCap 4
            side BLUE baseCap 0
            cap-schedule RED fromTurn 3 baseCap 5
            cap-schedule BLUE fromTurn 4 baseCap 6
            ssr RED INFANTRY_WITH_PIKES types=EL,LI nationality=REDNAT
            ssr RED FORTIFIED_CITY terrains=TOWN
            ssr BLUE RIGID_ARTILLERY
            ssr-inactive BLUE VOLLEY_FIRE types=LI
            terrain A1 CLEAR
            terrain B2 HILL
            terrain C2 WOODS
            terrain D2 SWAMP
            terrain E2 RIVER
            terrain F2 BRIDGE
            terrain G2 TOWN
            terrain H2 TOWN
            terrain I2 FORT
            terrain G5 ENTRENCHMENT facing 1
            impassable RIVER
            terrain-effects SWAMP stop false blocksLos false
            terrain-effects WOODS blocksLos false
            fortified-city G2
            vphex G2 1.5
            vphex I2 2
            vphex-group RED terrain TOWN per 2 vp 1
            overstack F5
            baggage RED at A5 vp 1 nationality REDNAT
            baggage BLUE at M5 vp 0.5 nationality BLUENAT
            leader RED Red_Boss rating 3 subordinateRating 2 role ARMY_COMMANDER nationality REDNAT charismatic true foreignLeaderExempt true at A5
            leader RED Red_Sub rating 1 subordinateRating 1 role SUBORDINATE nationality OTHER charismatic false at E5
            leader BLUE Blue_Boss rating 2 subordinateRating 2 role ARMY_COMMANDER nationality BLUENAT charismatic false at M5
            unit RED EL mp 4 vp 2 nationality REDNAT at E5 specific name="Västgöta regemente"
            unit RED LI mp 4 vp 1 nationality REDNAT at F5 name="1:a \\"gamla\\" #2 \\\\ kompani" # comment after a name holding a hash
            unit RED CV mp 3 vp 1 nationality OTHER at F5
            unit RED AR mp 2 vp 1 nationality REDNAT at F5
            unit RED SK mp 2 vp 1 nationality REDNAT at D5 name=Jägare
            unit RED HU mp 2 vp 0.5 nationality OTHER at C5
            unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5 name="Новгородский полк"
            unit BLUE DR mp 2 vp 1 nationality BLUENAT at I5
            unit BLUE GR mp 2 vp 0.5 nationality BLUENAT at K5
            leader-move-limit Red_Boss 1
            immobile BLUE GR throughTurn 2
            ignore-entrenchment RED nationality=REDNAT types=EL,LI
            ignore-entrenchment BLUE
            ambush-achieved RED types=SK,HU throughTurn 3
            ambush-achieved BLUE throughTurn 2
            exit-hex RED A9
            exit-hex BLUE M9
            victory RED vp-at-least 4.5
            victory RED eliminate-leader Blue_Boss
            victory BLUE eliminate-all-units RED
            victory BLUE escaped-at-least 2 including-type DR
            victory BLUE escaped-at-least 3
            victory-all RED hold-hex G2
            victory-all RED leader-alive Red_Boss
            timeout RED leader-alive Red_Boss
            """;

    private static void editorDataTests(Path dataDir) throws Exception {
        ChartData charts = syntheticCharts();
        ScenarioDef full = DataLoader.parseScenario("full.scenario", FULL_DIRECTIVES);

        // Named units: Unicode, spaces, quotes, hash, backslash; unnamed stay null.
        checkEq("Västgöta regemente", full.units().get(0).name(), "names: quoted Unicode with spaces");
        check(full.units().get(0).specific(), "names: specific independent of name");
        checkEq("1:a \"gamla\" #2 \\ kompani", full.units().get(1).name(),
                "names: escaped quote/backslash and a hash inside quotes");
        checkEq(null, full.units().get(2).name(), "names: unnamed unit is generic");
        checkEq("Jägare", full.units().get(4).name(), "names: unquoted one-token form");
        checkEq("Новгородский полк", full.units().get(6).name(), "names: Cyrillic");
        for (String bad : List.of(
                "unit RED LI mp 4 vp 1 nationality N at F5 name=\"unterminated\n",
                "unit RED LI mp 4 vp 1 nationality N at F5 name=\"  \"\n",
                "unit RED LI mp 4 vp 1 nationality N at F5 name=A name=B\n",
                "unit RED LI mp 4 vp 1 nationality N at F5 name=\"bad \\x escape\"\n",
                "unit RED LI mp 4 vp 1 nationality N at F5 name=\"glued\"x\n",
                "unit RED LI mp 4 vp 1 nationality N at F5 nickname X\n")) {
            checkThrows(DataLoader.DataException.class,
                    () -> DataLoader.parseScenario("bad.scenario",
                            "scenario X\nturns 3\nfirst RED\n" + bad),
                    "names: rejected: " + bad.strip());
        }

        // Semantic round-trip: every directive, and every shipped scenario.
        String written = ScenarioWriter.write(full);
        checkEq(full, DataLoader.parseScenario("full2.scenario", written),
                "writer: full-directive scenario round-trips equal");
        checkEq(written, ScenarioWriter.write(DataLoader.parseScenario("full2.scenario", written)),
                "writer: output is stable under re-save");
        check(written.contains("name=\"Västgöta regemente\"")
                        && written.contains("terrain G5 ENTRENCHMENT facing 1")
                        && written.contains("ssr-inactive BLUE VOLLEY_FIRE types=LI")
                        && written.contains("timeout RED leader-alive Red_Boss"),
                "writer: names/facing/inactive trait/conditional timeout in text");
        for (ScenarioDef shipped : DataLoader.loadAll(dataDir).scenarios()) {
            checkEq(shipped, DataLoader.parseScenario("rt.scenario", ScenarioWriter.write(shipped)),
                    "writer: shipped " + shipped.name() + " round-trips equal");
            check(!shipped.name().equals("Kalisz")
                            || shipped.units().stream().allMatch(u -> u.name() == null),
                    "names: Kalisz left unnamed (names not asserted without sources)");
        }
        // The other timeout forms, and an OR group flattened to its lines.
        for (ScenarioDef.TimeoutOutcome outcome : List.of(
                new ScenarioDef.TimeoutOutcome.BothLose(), new ScenarioDef.TimeoutOutcome.Draw(),
                new ScenarioDef.TimeoutOutcome.SideWins(new Side("BLUE")))) {
            ScenarioDraft d = ScenarioDraft.from(full);
            d.setTimeout(outcome);
            checkEq(d.toScenarioDef(),
                    DataLoader.parseScenario("t.scenario", d.toText()),
                    "writer: timeout " + outcome);
        }
        ScenarioDraft orGroup = ScenarioDraft.from(full);
        orGroup.victoryGroups().set(0, new ScenarioDef.VictoryGroup(new Side("RED"), false,
                List.of(new ScenarioDef.VictoryCondition.VpAtLeast(4.5),
                        new ScenarioDef.VictoryCondition.HoldHex(h("I2")))));
        ScenarioDef flattened = DataLoader.parseScenario("or.scenario", orGroup.toText());
        check(flattened.victoryGroups().stream().filter(g -> !g.all())
                        .allMatch(g -> g.conditions().size() == 1)
                        && flattened.victoryGroups().size() == full.victoryGroups().size() + 1,
                "writer: multi-condition OR group becomes one victory line each");

        // Not representable: reported, no text, nothing silently dropped.
        ScenarioDraft impossible = ScenarioDraft.from(full);
        impossible.setName("Two Words");
        impossible.setSubtitle("hash # here");
        impossible.baseCap().remove(new Side("BLUE"));
        impossible.victoryGroups().add(new ScenarioDef.VictoryGroup(new Side("RED"), true,
                List.of(new ScenarioDef.VictoryCondition.HoldHex(h("I2")))));
        impossible.units().add(new ScenarioDef.UnitSpec(new Side("RED"), UnitType.LI, 4, 1,
                "REDNAT", HexGrid.toAxial(12, 1), false, "Off board"));
        ScenarioWriter.Result refused = ScenarioWriter.tryWrite(impossible.toScenarioDef());
        check(!refused.ok() && refused.text() == null, "writer: unrepresentable gives no text");
        String problems = String.join(" | ", refused.problems());
        check(problems.contains("not one token") && problems.contains("contains '#'")
                        && problems.contains("no baseCap")
                        && problems.contains("more than one victory-all")
                        && problems.contains("does not exist"),
                "writer: every problem named: " + problems);
        checkThrows(DataLoader.DataException.class, impossible::toText,
                "writer: toText throws listing the problems");

        // Validation API: clean synthetic, blank draft, and one of each fault.
        check(DataLoader.validateScenario(full, charts).errors().isEmpty(),
                "validate: full synthetic has no errors: "
                        + DataLoader.validateScenario(full, charts).errors());
        DataLoader.ValidationReport blank = ScenarioDraft.blank().validate(charts);
        check(blank.errors().stream().anyMatch(e -> e.contains("0 Army Commander"))
                        && blank.errors().stream().anyMatch(e -> e.contains("has no units"))
                        && blank.warnings().stream().anyMatch(w -> w.contains("no date")),
                "validate: blank draft lists missing ACs/units/date: " + blank);
        ScenarioDraft faulty = ScenarioDraft.from(full);
        faulty.units().add(new ScenarioDef.UnitSpec(new Side("RED"), UnitType.LI, 4, 1,
                "REDNAT", h("E5"), false, "Västgöta regemente"));
        faulty.units().add(new ScenarioDef.UnitSpec(new Side("RED"), UnitType.CV, 3, 1,
                "REDNAT", HexGrid.toAxial(12, 1), false));
        faulty.ssrAssignments().add(new ScenarioDef.SsrAssignment(
                new Side("RED"), "NO_SUCH_TRAIT", true));
        faulty.ssrAssignments().add(faulty.ssrAssignments().get(2));
        faulty.leaders().add(faulty.leaders().get(1));
        faulty.capSchedule().add(faulty.capSchedule().get(0));
        faulty.exitHexes().add(faulty.exitHexes().get(0));
        DataLoader.ValidationReport report = faulty.validate(charts);
        String errors = String.join(" | ", report.errors());
        check(errors.contains("INFANTRY units stacked at E5")
                        && errors.contains("nonexistent hex")
                        && errors.contains("undefined SSR NO_SUCH_TRAIT")
                        && errors.contains("duplicate SSR assignment")
                        && errors.contains("duplicate leader name")
                        && errors.contains("duplicate cap-schedule")
                        && errors.contains("duplicate exit-hex"),
                "validate: stacking/hex/trait/duplicates all listed: " + errors);
        check(report.warnings().stream().anyMatch(w -> w.contains("both named")),
                "validate: duplicate unit name warns, does not fail");

        // Draft model: helpers, and edits never touch the source.
        ScenarioDraft draft = ScenarioDraft.from(full);
        draft.setTerrain(h("B5"), TerrainType.ENTRENCHMENT, null);
        checkEq(3, draft.terrain().get(h("B5")).facing(), "draft: entrenchment defaults facing 3");
        draft.setTerrain(h("B5"), TerrainType.WOODS, 1);
        checkEq(null, draft.terrain().get(h("B5")).facing(), "draft: facing dropped off entrenchment");
        draft.setTerrain(h("B5"), TerrainType.CLEAR, null);
        check(!draft.terrain().containsKey(h("B5")) && draft.terrainAt(h("B5")) == TerrainType.CLEAR,
                "draft: Clear removes the tile");
        checkEq(3, draft.unitsAt(h("F5")).size(), "draft: unitsAt");
        draft.clearPiecesAt(h("F5"));
        check(draft.unitsAt(h("F5")).isEmpty() && full.units().size() == 9,
                "draft: clearPiecesAt leaves the source scenario untouched");
        ScenarioDraft copy = draft.copy();
        copy.units().clear();
        check(!draft.units().isEmpty(), "draft: copy is independent");
        Path draftFile = java.nio.file.Files.createTempFile("roundshot-draft", ".scenario");
        try {
            ScenarioDraft.from(full).save(draftFile);
            checkEq(full, ScenarioDraft.load(draftFile).toScenarioDef(),
                    "draft: save/load file round-trip (UTF-8 names)");
        } finally {
            java.nio.file.Files.deleteIfExists(draftFile);
        }

        // Display only: identical legal commands with and without names.
        String setup = "unit RED EL mp 4 vp 2 nationality REDNAT at F5 %s\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5 %s\n";
        Engine named = new Engine(scenario(setup.formatted(
                "name=\"Västgöta regemente\"", "name=\"Новгородский полк\"")),
                charts, new ScriptedDice(3, 3, 3, 3));
        Engine unnamed = new Engine(scenario(setup.formatted("", "")),
                charts, new ScriptedDice(3, 3, 3, 3));
        checkEq(unnamed.legalCommands(), named.legalCommands(),
                "names: legal commands identical (AI/rules unaffected)");
        checkEq("Västgöta regemente", named.state().units().get(0).name(),
                "names: spec name reaches the live unit");
        checkEq("Västgöta regemente", named.state().copy().units().get(0).name(),
                "names: deep copy keeps the name");

        // Log, reaction log, tooltip/summary and scenario info carry the name.
        Class<?> eventText = Class.forName("com.roundshot.desktop.EventText");
        var event = eventText.getDeclaredMethod("event", GameState.class, GameEvent.class);
        event.setAccessible(true);
        var hexSummary = eventText.getDeclaredMethod("hexSummary", GameState.class, Hex.class);
        hexSummary.setAccessible(true);
        var unitDetails = eventText.getDeclaredMethod("unitDetails", GameState.class, Unit.class);
        unitDetails.setAccessible(true);
        GameState state = named.state();
        int redId = state.units().get(0).id();
        int blueId = state.units().get(1).id();
        check(String.valueOf(event.invoke(null, state,
                        new GameEvent.UnitMoved(redId, h("F5"), List.of(h("G5")))))
                        .contains("Västgöta regemente (EL #" + redId),
                "display: event log names the unit");
        check(String.valueOf(event.invoke(null, state, new GameEvent.DefenderReaction(
                        blueId, redId, Reaction.Kind.CLOSE, 4, List.of(), 4,
                        Reaction.Band.STAND, "stands")))
                        .contains("Новгородский полк"),
                "display: reaction log names the defender");
        check(String.valueOf(hexSummary.invoke(null, state, h("F5")))
                        .contains("Västgöta regemente"),
                "display: hex tooltip/summary names the unit");
        check(String.valueOf(unitDetails.invoke(null, state, state.units().get(0)))
                        .startsWith("Västgöta regemente"),
                "display: unit details lead with the name");
        Class<?> infoText = Class.forName("com.roundshot.desktop.InfoText");
        var setupSummary = infoText.getDeclaredMethod("setupSummary", ScenarioDef.class);
        setupSummary.setAccessible(true);
        check(String.valueOf(setupSummary.invoke(null, state.scenario()))
                        .contains("Named units: Västgöta regemente (EL at F5)"),
                "display: scenario info lists named units");

        // Save/load: the save replays scenario + commands, so the name returns.
        Class<?> controller = Class.forName("com.roundshot.desktop.GameController");
        var ctor = controller.getDeclaredConstructor(
                DataLoader.LoadedData.class, ScenarioDef.class, long.class);
        ctor.setAccessible(true);
        var save = controller.getDeclaredMethod("save", Path.class);
        save.setAccessible(true);
        var load = controller.getDeclaredMethod("load", Path.class);
        load.setAccessible(true);
        var stateOf = controller.getDeclaredMethod("state");
        stateOf.setAccessible(true);
        var submit = controller.getDeclaredMethod("submit", Command.class);
        submit.setAccessible(true);
        DataLoader.LoadedData data = new DataLoader.LoadedData(charts, List.of(state.scenario()));
        Object original = ctor.newInstance(data, state.scenario(), 42L);
        submit.invoke(original, new Command.EndTurn());
        Path saveFile = java.nio.file.Files.createTempFile("roundshot-named-save", ".txt");
        try {
            save.invoke(original, saveFile);
            Object restored = ctor.newInstance(data, state.scenario(), 1L);
            load.invoke(restored, saveFile);
            GameState after = (GameState) stateOf.invoke(restored);
            checkEq("Västgöta regemente", after.units().get(0).name(),
                    "save/load: unit name survives command replay");
            checkEq("Новгородский полк", after.units().get(1).name(),
                    "save/load: enemy unit name survives too");
        } finally {
            java.nio.file.Files.deleteIfExists(saveFile);
        }
    }

    /**
     * Desktop category flow: Action.category() derivation (skirmish split by
     * order) and category display names. Desktop classes are package-private,
     * hence reflection. (This replaced the old per-destination button label
     * tests when the side panel switched to category buttons + map clicks.)
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void desktopLabelTests(Path dataDir) throws Exception {
        Class<?> actionKind = Class.forName("com.roundshot.desktop.GameController$ActionKind");
        Class<?> action = Class.forName("com.roundshot.desktop.GameController$Action");
        var actionCtor = action.getDeclaredConstructor(actionKind, Command.class, Hex.class,
                List.class, String.class, String.class, Integer.class);
        actionCtor.setAccessible(true);
        var category = action.getDeclaredMethod("category");
        category.setAccessible(true);

        Object move = actionCtor.newInstance(
                Enum.valueOf((Class<Enum>) actionKind, "MOVE"),
                new Command.MoveUnit(1, List.of(h("G5"))), h("G5"), List.of(h("G5")),
                "Move to G5 via G5 (1 CAP)", "MOVE|G5", 1);
        checkEq("MOVE", category.invoke(move).toString(),
                "category: Move action maps to MOVE category");

        Object skirmishMoveFirst = actionCtor.newInstance(
                Enum.valueOf((Class<Enum>) actionKind, "SKIRMISH"),
                new Command.Skirmish(1, false, List.of(h("G5")), h("G6")), h("G6"),
                List.of(h("G5")), "Skirmish move first", "SKIRMISH|G6|G5|false", 2);
        checkEq("SKIRMISH_MOVE_FIRE", category.invoke(skirmishMoveFirst).toString(),
                "category: move-first skirmish maps to SKIRMISH_MOVE_FIRE");

        Object skirmishFireFirst = actionCtor.newInstance(
                Enum.valueOf((Class<Enum>) actionKind, "SKIRMISH"),
                new Command.Skirmish(1, true, List.of(h("G5")), h("G6")), h("G6"),
                List.of(h("G5")), "Skirmish fire first", "SKIRMISH|G6|G5|true", 2);
        checkEq("SKIRMISH_FIRE_MOVE", category.invoke(skirmishFireFirst).toString(),
                "category: fire-first skirmish maps to SKIRMISH_FIRE_MOVE");

        Class<?> categoryEnum = Class.forName("com.roundshot.desktop.GameController$Category");
        var displayName = categoryEnum.getDeclaredMethod("displayName");
        displayName.setAccessible(true);
        checkEq("Skirmish (Move + Fire)",
                displayName.invoke(Enum.valueOf((Class<Enum>) categoryEnum, "SKIRMISH_MOVE_FIRE")),
                "category: move-first display name");
        checkEq("Skirmish (Fire + Move)",
                displayName.invoke(Enum.valueOf((Class<Enum>) categoryEnum, "SKIRMISH_FIRE_MOVE")),
                "category: fire-first display name");

        // Save/load replay encoding for the escape command.
        Class<?> controller = Class.forName("com.roundshot.desktop.GameController");
        var encode = controller.getDeclaredMethod("encodeCommand", Command.class);
        encode.setAccessible(true);
        var decode = controller.getDeclaredMethod("decodeCommand", String.class);
        decode.setAccessible(true);
        checkEq("ESCAPE 7", encode.invoke(null, new Command.EscapeUnit(7)),
                "save encoding: EscapeUnit encodes as ESCAPE <id>");
        checkEq(new Command.EscapeUnit(7), decode.invoke(null, "ESCAPE 7"),
                "save encoding: ESCAPE decodes back to EscapeUnit");
        checkEq("END_TURN", encode.invoke(null, new Command.EndTurn()),
                "save encoding: plain end of turn");
        checkEq("END_TURN seize", encode.invoke(null, new Command.EndTurn(true)),
                "save encoding: seize attempt rides on the end of turn");
        checkEq(new Command.EndTurn(true), decode.invoke(null, "END_TURN seize"),
                "save encoding: seize end of turn decodes back");

        // Full format-2 save round-trip through the real controller: a move,
        // a plain end of turn and a seize attempt replay to the same state.
        DataLoader.LoadedData shipped = DataLoader.loadAll(dataDir);
        ScenarioDef kalisz = shipped.scenarios().get(0);
        var controllerCtor = controller.getDeclaredConstructor(
                DataLoader.LoadedData.class, ScenarioDef.class, long.class);
        controllerCtor.setAccessible(true);
        var stateMethod = controller.getDeclaredMethod("state");
        stateMethod.setAccessible(true);
        var legalMethod = controller.getDeclaredMethod("legalCommands");
        legalMethod.setAccessible(true);
        var submitMethod = controller.getDeclaredMethod("submit", Command.class);
        submitMethod.setAccessible(true);
        var saveMethod = controller.getDeclaredMethod("save", Path.class);
        saveMethod.setAccessible(true);
        var loadMethod = controller.getDeclaredMethod("load", Path.class);
        loadMethod.setAccessible(true);
        var historyMethod = controller.getDeclaredMethod("historySize");
        historyMethod.setAccessible(true);
        Object original = controllerCtor.newInstance(shipped, kalisz, 20261215L);
        Command aMove = ((List<Command>) legalMethod.invoke(original)).stream()
                .filter(c -> c instanceof Command.MoveUnit).findFirst().orElseThrow();
        for (Command command : List.of(aMove, new Command.EndTurn(),
                new Command.EndTurn(true))) {
            Object result = submitMethod.invoke(original, command);
            var okMethod = result.getClass().getDeclaredMethod("ok");
            okMethod.setAccessible(true);
            check(Boolean.TRUE.equals(okMethod.invoke(result)),
                    "save round-trip: command accepted: " + command);
        }
        GameState before = (GameState) stateMethod.invoke(original);
        Path saveFile = java.nio.file.Files.createTempFile("roundshot-save", ".txt");
        Path oldFile = java.nio.file.Files.createTempFile("roundshot-old-save", ".txt");
        try {
            saveMethod.invoke(original, saveFile);
            String saveText = java.nio.file.Files.readString(saveFile);
            check(saveText.lines().anyMatch(l -> l.equals("format 2")),
                    "save round-trip: format 2 header");
            check(saveText.contains("command END_TURN seize"),
                    "save round-trip: seize attempt recorded");
            Object restored = controllerCtor.newInstance(shipped, kalisz, 1L);
            loadMethod.invoke(restored, saveFile);
            GameState after = (GameState) stateMethod.invoke(restored);
            checkEq(historyMethod.invoke(original), historyMethod.invoke(restored),
                    "save round-trip: same command history");
            checkEq(before.turn(), after.turn(), "save round-trip: turn");
            checkEq(before.activeSide(), after.activeSide(), "save round-trip: active side");
            checkEq(before.initiativeHolder(), after.initiativeHolder(),
                    "save round-trip: dynamic initiative holder");
            checkEq(before.turnOrder(), after.turnOrder(), "save round-trip: turn order");
            checkEq(before.capAvailable(), after.capAvailable(), "save round-trip: CAP pool");
            check(kalisz.sides().stream().allMatch(side ->
                            before.capStored(side) == after.capStored(side)
                                    && before.seizeAttemptsUsed(side)
                                            == after.seizeAttemptsUsed(side)
                                    && before.totalVp(side) == after.totalVp(side)),
                    "save round-trip: stored CAP, seize attempts and VP");
            checkEq(before.units().stream()
                            .map(u -> u.id() + "@" + u.hex() + "/" + u.mp() + "/" + u.actedThisTurn())
                            .toList(),
                    after.units().stream()
                            .map(u -> u.id() + "@" + u.hex() + "/" + u.mp() + "/" + u.actedThisTurn())
                            .toList(),
                    "save round-trip: every unit replayed");
            checkEq(before.eventLog().toString(), after.eventLog().toString(),
                    "save round-trip: identical event log from the seed");

            // A pre-format-2 save is refused by name, before any replay, and
            // the game in progress is left alone.
            java.nio.file.Files.writeString(oldFile,
                    saveText.replace("format 2\n", ""));
            String oldMessage = null;
            try {
                loadMethod.invoke(restored, oldFile);
            } catch (java.lang.reflect.InvocationTargetException ex) {
                oldMessage = String.valueOf(ex.getCause().getMessage());
                check(ex.getCause() instanceof java.io.IOException,
                        "old save: refused with a clear IOException");
            }
            check(oldMessage != null && oldMessage.contains("predates the no-input turn")
                            && oldMessage.contains("start a new game"),
                    "old save: message says why and what to do: " + oldMessage);
            checkEq(before.eventLog().toString(),
                    ((GameState) stateMethod.invoke(restored)).eventLog().toString(),
                    "old save: refused load leaves the current game untouched");
        } finally {
            java.nio.file.Files.deleteIfExists(saveFile);
            java.nio.file.Files.deleteIfExists(oldFile);
        }
    }
}
