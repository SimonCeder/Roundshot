package com.roundshot.test;

import com.roundshot.core.BaggageTrain;
import com.roundshot.core.ChartData;
import com.roundshot.core.ChartKind;
import com.roundshot.core.CombatKind;
import com.roundshot.core.Command;
import com.roundshot.core.Engine;
import com.roundshot.core.Exceptions;
import com.roundshot.core.GameEvent;
import com.roundshot.core.GameState;
import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Leader;
import com.roundshot.core.OptionalRules;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.ScriptedDice;
import com.roundshot.core.SeededRng;
import com.roundshot.core.Side;
import com.roundshot.core.TerrainType;
import com.roundshot.core.Unit;
import com.roundshot.core.UnitType;
import com.roundshot.data.DataLoader;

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
        optionalRulesTests();
        desktopLabelTests();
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
                case SK, NT -> 2;
                case DR, CV -> 3;
                case HU -> 4;
                case SA -> 0;
                default -> 1;
            };
            c.putMovement(t, move);
            for (ChartKind chart : ChartKind.values()) {
                for (CombatKind kind : CombatKind.values()) {
                    // No DEFENSIVE column exists; defensive fire uses FIRE1.
                    if (kind == CombatKind.DEFENSIVE) continue;
                    c.putBattleCell(chart, t, kind, new ChartData.BattleCell(7, 3, null));
                }
            }
            c.putChargeRange(ChartKind.SMALL, t, 2);
            c.putChargeRange(ChartKind.BATTLES, t, 1);
            c.putChargeRange(ChartKind.GRAND, t, 1);
        }
        c.putActionCap("MOVE", 1);
        c.putActionCap("FIRE", 1);
        c.putActionCap("SKIRMISH", 2);
        c.putActionCap("CLOSE", 2);
        for (UnitType t : List.of(UnitType.MI, UnitType.LI, UnitType.EL)) {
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
                ssr INFANTRY_WITH_PIKES effect NO_FLANK_DIE INFANTRY
                ssr INFANTRY_WITH_PIKES effect NO_CLEAR_CHARGE_BONUS INFANTRY
                ssr INFERIOR_ARTILLERY effect DICE_DELTA -1 AR FIRE,DEFENSIVE
                ssr INFERIOR_HORSEMEN effect DICE_DELTA -1 HORSEMEN ALL
                ssr INFERIOR_INFANTRY effect DICE_DELTA -1 INFANTRY FIRE,CLOSE,DEFENSIVE
                ssr MATCHLOCK_INFANTRY effect DICE_DELTA -1 INFANTRY,MI FIRE1,FIRE2,CLOSE,DEFENSIVE
                ssr RIGID_ARTILLERY effect MOVE_CAP_COST 2 AR
                ssr RIGID_ARTILLERY effect RETREAT_DESTROYS AR
                ssr ROUGH_TERRAIN_MASTERY effect DICE_DELTA 1 ALL FIRE,DEFENSIVE FROM_TERRAIN=WOODS,SWAMP,TOWN
                ssr SUPERIOR_CHARGING_CAVALRY effect NO_FIRE CV
                ssr SUPERIOR_CHARGING_CAVALRY effect DICE_DELTA 1 CV CLOSE,CHARGE
                ssr SUPERIOR_HORSEMEN effect DICE_DELTA 1 HORSEMEN ALL
                ssr VOLLEY_FIRE effect DICE_DELTA 1 INFANTRY FIRE1,DEFENSIVE MP_AT_LEAST_3
                """);
        return c;
    }

    /** Two-side scenario, RED first, ACs in far corners. First scripted die = CAP roll. */
    private static ScenarioDef scenario(String extra) {
        String text = """
                scenario Test
                chart SMALL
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

    /** Ends the turn, declining any seize-initiative offer that follows. */
    private static void endTurn(Engine e) {
        e.submit(new Command.EndTurn());
        if (e.state().phase() == GameState.Phase.SEIZE_INITIATIVE) {
            e.submit(new Command.DeclineSeizeInitiative());
        }
    }

    private static boolean pendingHasOption(Engine e, String text) {
        return e.state().pending() != null
                && e.state().pending().options().stream().anyMatch(o -> o.contains(text));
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
                ssr RED INFANTRY_WITH_PIKES types=MI,IR MATCHLOCK_INFANTRY
                ssr-inactive BLUE INFANTRY_WITH_PIKES
                immobile BLUE MI throughTurn 2
                unit RED LI mp 4 vp 1 nationality REDNAT at F5 specific
                """);
        checkEq("Test", s.name(), "parser: scenario name");
        checkEq(ChartKind.SMALL, s.chart(), "parser: chart");
        checkEq(TerrainType.ENTRENCHMENT, s.terrainAt(h("G5")), "parser: terrain");
        checkEq(2, s.terrain().get(h("G5")).facing(), "parser: terrain facing");
        checkEq(TerrainType.CLEAR, s.terrainAt(h("A5")), "parser: default terrain Clear");
        check(s.units().get(0).specific(), "parser: specific flag");
        checkEq(2L, s.ssrAssignments().stream().filter(a -> a.active()).count(), "parser: active SSR");
        checkEq(1L, s.ssrAssignments().stream().filter(a -> !a.active()).count(), "parser: inactive SSR");
        checkEq(java.util.Set.of(UnitType.MI, UnitType.IR),
                s.ssrAssignments().get(0).scopeTypes(), "parser: SSR types= scope");
        checkEq(1, s.immobile().size(), "parser: immobile directive");
        checkEq(2, s.immobile().get(0).throughTurn(), "parser: immobile throughTurn");
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseBattleCharts(new ChartData(), "b.txt",
                        "chart SMALL LI DEFENSIVE threshold 7 dice 3\n"),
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
                        "scenario X\nchart SMALL\nturns 3\nfirst RED\nunit RED XX mp 3 vp 1 nationality N at F5\n"),
                "parser: unknown unit code rejected");
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseScenario("bad.scenario",
                        "scenario X\nchart SMALL\nturns 3\nfirst RED\nterrain Z9 WOODS\n"),
                "parser: off-board hex rejected");
        // Nonexistent hexes M2/M4/M6/M8 must be rejected wherever a scenario
        // places terrain, units, leaders or VP hexes; M5 (odd row) is fine.
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseScenario("bad.scenario",
                        "scenario X\nchart SMALL\nturns 3\nfirst RED\nterrain M2 WOODS\n"),
                "parser: terrain on nonexistent M2 rejected");
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseScenario("bad.scenario",
                        "scenario X\nchart SMALL\nturns 3\nfirst RED\n"
                                + "unit RED LI mp 3 vp 1 nationality N at M4\n"),
                "parser: unit on nonexistent M4 rejected");
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseScenario("bad.scenario",
                        "scenario X\nchart SMALL\nturns 3\nfirst RED\n"
                                + "leader RED Boss rating 2 subordinateRating 1 role ARMY_COMMANDER"
                                + " nationality N charismatic false at M6\n"),
                "parser: leader on nonexistent M6 rejected");
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseScenario("bad.scenario",
                        "scenario X\nchart SMALL\nturns 3\nfirst RED\nvphex M8 1\n"),
                "parser: vphex on nonexistent M8 rejected");
        ScenarioDef m5 = DataLoader.parseScenario("m5.scenario", """
                scenario M5Test
                chart SMALL
                turns 3
                first RED
                terrain M5 RIVER
                """);
        checkEq(TerrainType.RIVER, m5.terrainAt(h("M5")), "parser: terrain on M5 accepted");
        try {
            DataLoader.parseScenario("bad.scenario", "scenario X\nchart SMALL\nturns nope\n");
            check(false, "parser: error carries line number");
        } catch (DataLoader.DataException e) {
            check(e.getMessage().contains(":3:"), "parser: error carries line number (" + e.getMessage() + ")");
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
        check(shipped.charts().battleCellOrNull(ChartKind.SMALL, UnitType.AR, CombatKind.FIRE2) != null,
                "shipped cell SMALL AR FIRE2 present");
        check(shipped.charts().battleCellOrNull(ChartKind.SMALL, UnitType.LI, CombatKind.FIRE3) == null,
                "blank chart cell SMALL LI FIRE3 is absent (cannot fire at R3)");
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
        Engine e3 = engine("unit RED MI mp 3 vp 1 nationality REDNAT at F6\n"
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
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at F6\n", 3);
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
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at H6\n"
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
        e9.submit(new Command.EndTurn()); // BLUE stores CAP; seize offered to BLUE
        checkEq(GameState.Phase.SEIZE_INITIATIVE, e9.state().phase(), "seize offered after storage");
        e9.submit(new Command.DeclineSeizeInitiative()); // RED CAP roll = 3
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
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at H5\n", 3, 7, 6, 9);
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
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at H5\n", 3, 8, 7, 9);
        List<GameEvent> ev3 = e3.submit(new Command.Fire(unitAt(e3, "F5", red).id(), h("H5")));
        checkEq(-1, lastDice(ev3).totalDrm(), "fire R2: Combat Out applies");
        checkEq(2, lastDice(ev3).hits(), "fire R2: DRM applied per die");

        // Dice-count rules.
        Engine elFull = engine("unit RED EL mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0, 0);
        checkEq(4, lastDice(elFull.submit(new Command.Fire(unitAt(elFull, "F5", red).id(), h("G5")))).dice().size(),
                "dice: Elite +1 at R1");
        Engine elReduced = engine("unit RED EL mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0);
        checkEq(3, lastDice(elReduced.submit(new Command.Fire(unitAt(elReduced, "F5", red).id(), h("G5")))).dice().size(),
                "dice: Elite MP2 base 2 + 1 bonus");
        Engine liOne = engine("unit RED LI mp 1 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0);
        checkEq(2, lastDice(liOne.submit(new Command.Fire(unitAt(liOne, "F5", red).id(), h("G5")))).dice().size(),
                "dice: MP1 -> 2 dice");
        Engine liTwo = engine("unit RED LI mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0);
        checkEq(2, lastDice(liTwo.submit(new Command.Fire(unitAt(liTwo, "F5", red).id(), h("G5")))).dice().size(),
                "dice: Infantry MP2 -> 2 dice");
        Engine hlOne = engine("unit RED HL mp 1 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0);
        checkEq(3, lastDice(hlOne.submit(new Command.Fire(unitAt(hlOne, "F5", red).id(), h("G5")))).dice().size(),
                "dice: Highlander exempt from MP adjustment");

        // maxDice cap from chart cell.
        ChartData maxCharts = syntheticCharts();
        maxCharts.putBattleCell(ChartKind.SMALL, UnitType.LI, CombatKind.FIRE1,
                new ChartData.BattleCell(7, 3, 1));
        Engine maxE = new Engine(scenario("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n"), maxCharts, new ScriptedDice(3, 0));
        checkEq(1, lastDice(maxE.submit(new Command.Fire(unitAt(maxE, "F5", red).id(), h("G5")))).dice().size(),
                "dice: maxDice cap");

        // SSR dice deltas.
        Engine match = engine("ssr RED MATCHLOCK_INFANTRY\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0);
        checkEq(2, lastDice(match.submit(new Command.Fire(unitAt(match, "F5", red).id(), h("G5")))).dice().size(),
                "dice: Matchlock Infantry -1 fire die");
        Engine infArty = engine("ssr RED INFERIOR_ARTILLERY\n"
                + "unit RED AR mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at H5\n", 3, 0, 0);
        checkEq(2, lastDice(infArty.submit(new Command.Fire(unitAt(infArty, "F5", red).id(), h("H5")))).dice().size(),
                "dice: Inferior Artillery rolls 2 instead of 3");

        // Natural 9 always hits, natural 0 always misses.
        ChartData hardCharts = syntheticCharts();
        hardCharts.putBattleCell(ChartKind.SMALL, UnitType.LI, CombatKind.FIRE1,
                new ChartData.BattleCell(9, 3, null));
        Engine nat = new Engine(scenario("terrain G5 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n"), hardCharts, new ScriptedDice(3, 9, 0, 8));
        checkEq(1, lastDice(nat.submit(new Command.Fire(unitAt(nat, "F5", red).id(), h("G5")))).hits(),
                "fire: natural 9 hits, natural 0 misses despite DRM");

        // Hit allocation: highest MP first.
        Engine alloc = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 2 vp 1 nationality BLUENAT at H5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at H5\n", 3, 9, 9, 0);
        alloc.submit(new Command.Fire(unitAt(alloc, "F5", red).id(), h("H5")));
        checkEq(2, alloc.state().aliveUnitsAt(h("H5")).stream()
                .filter(u -> u.type() == UnitType.MI).findFirst().orElseThrow().mp(),
                "allocation: hits go to highest MP first");
        checkEq(2, alloc.state().aliveUnitsAt(h("H5")).stream()
                .filter(u -> u.type() == UnitType.LI).findFirst().orElseThrow().mp(),
                "allocation: lower MP untouched");

        // Tie: owner chooses via pending decision.
        Engine tie = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 3 vp 1 nationality BLUENAT at H5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at H5\n", 3, 9, 0, 0);
        tie.submit(new Command.Fire(unitAt(tie, "F5", red).id(), h("H5")));
        check(tie.state().pending() != null, "allocation tie: pending decision");
        checkEq(blue, tie.state().pending().decidingSide(), "allocation tie: owner decides");
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> tie.submit(new Command.EndTurn()), "pending decision blocks other commands");
        tie.submit(new Command.ResolveDecision(1)); // second candidate = MI (unit order)
        checkEq(2, tie.state().aliveUnitsAt(h("H5")).stream()
                .filter(u -> u.type() == UnitType.MI).findFirst().orElseThrow().mp(),
                "allocation tie: chosen unit takes the hit");

        // Long-range 1-MP protection at R3, and at R2 on the GRAND chart.
        Engine lr = engine("unit RED AR mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at I5\n", 3, 9, 9, 9);
        lr.submit(new Command.Fire(unitAt(lr, "F5", red).id(), h("I5")));
        checkEq(1, unitAt(lr, "I5", blue).mp(), "long range: hits ignored at 1 MP (R3)");
        String grandText = """
                scenario GrandTest
                chart GRAND
                turns 6
                first RED
                side RED baseCap 4
                side BLUE baseCap 5
                leader RED RedAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality REDNAT charismatic false at A1
                leader BLUE BlueAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality BLUENAT charismatic false at M9
                unit RED AR mp 4 vp 1 nationality REDNAT at F5
                unit BLUE MI mp 1 vp 1 nationality BLUENAT at H5
                victory RED vp-at-least 99
                victory BLUE vp-at-least 99
                timeout DRAW
                """;
        Engine grand = new Engine(DataLoader.parseScenario("grand.scenario", grandText),
                syntheticCharts(), new ScriptedDice(3, 9, 9, 9));
        grand.submit(new Command.Fire(unitAt(grand, "F5", red).id(), h("H5")));
        checkEq(1, unitAt(grand, "H5", blue).mp(), "long range: R2 protection on GRAND chart");

        // EL/SK survival rolls.
        Engine surv = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE EL mp 1 vp 1 nationality BLUENAT at G5\n", 3, 9, 0, 0, 2);
        surv.submit(new Command.Fire(unitAt(surv, "F5", red).id(), h("G5")));
        checkEq(1, unitAt(surv, "G5", blue).mp(), "survival: EL survives on D6 1-2 at 1 MP");
        Engine noSurv = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 1 vp 2 nationality BLUENAT at G5\n", 3, 9, 0, 0, 3);
        noSurv.submit(new Command.Fire(unitAt(noSurv, "F5", red).id(), h("G5")));
        check(noSurv.state().aliveUnitsAt(h("G5")).isEmpty(), "survival: SK eliminated on D6 3+");
        checkEq(2.0, noSurv.state().vpFromEliminations(red), "elimination awards unit VP");

        // Leader casualty on natural 5; base CAP permanently -1.
        Engine casualty = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at H5\n"
                + "leader BLUE Sub rating 1 subordinateRating 1 role SUBORDINATE nationality BLUENAT charismatic false at H5\n",
                3, 5, 0, 0, 1);
        casualty.submit(new Command.Fire(unitAt(casualty, "F5", red).id(), h("H5")));
        var deadLeader = casualty.state().leaders().stream()
                .filter(l -> l.name().equals("Sub")).findFirst().orElseThrow();
        check(deadLeader.eliminated(), "leader casualty: natural 5 triggers check, 1 eliminates");
        checkEq(4, casualty.state().baseCap(blue), "leader casualty: base CAP -1 permanent");
        checkEq(1.0, casualty.state().vpFromEliminations(red), "leader casualty: VP awarded");
        Engine casualtySurvives = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at H5\n"
                + "leader BLUE Sub rating 1 subordinateRating 1 role SUBORDINATE nationality BLUENAT charismatic false at H5\n",
                3, 5, 0, 0, 2);
        casualtySurvives.submit(new Command.Fire(unitAt(casualtySurvives, "F5", red).id(), h("H5")));
        check(casualtySurvives.state().leaders().stream()
                        .filter(l -> l.name().equals("Sub")).findFirst().orElseThrow().alive(),
                "leader casualty: survives on D6 2+");

        // Nearest-target rule and LOS blocking.
        Engine nearest = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at H5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> nearest.submit(new Command.Fire(unitAt(nearest, "F5", red).id(), h("H5"))),
                "nearest target: farther target rejected");
        // Spine LOS under odd-r: F5->F7 runs along the spine between E6
        // and F6 (F5->H5 is not a spine; G5 is its unique intermediate).
        Engine spineLos = engine("terrain E6 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at F7\n", 3, 0, 0, 0);
        check(spineLos.hasLineOfSight(h("F5"), h("F7")),
                "LOS: spine line past one Woods hex is clear");
        Engine los = engine("terrain E6 WOODS\nterrain F6 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at F7\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> los.submit(new Command.Fire(unitAt(los, "F5", red).id(), h("F7"))),
                "LOS: both spine hexes blocking rejects fire");
        // F5->H5 with Woods in the unique intermediate G5: no LOS.
        Engine rowLos = engine("terrain G5 WOODS\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at H5\n", 3);
        check(!rowLos.hasLineOfSight(h("F5"), h("H5")),
                "LOS: Woods in unique intermediate G5 blocks F5-H5");

        // Dragoon withdraw: stand, failed withdraw, successful withdraw + cancel.
        Engine stand = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at G5\n", 3, 9, 0, 0);
        stand.submit(new Command.Fire(unitAt(stand, "F5", red).id(), h("G5")));
        check(stand.state().pending() != null, "withdraw: DR offered withdraw before fire");
        stand.submit(new Command.ResolveDecision(1)); // Stand
        checkEq(2, unitAt(stand, "G5", blue).mp(), "withdraw: standing DR takes fire");
        Engine withdrawFail = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at G5\n", 3, 6, 9, 0, 0);
        withdrawFail.submit(new Command.Fire(unitAt(withdrawFail, "F5", red).id(), h("G5")));
        withdrawFail.submit(new Command.ResolveDecision(0)); // Withdraw, morale 6 fails
        checkEq(h("G5"), unitAt(withdrawFail, "G5", blue).hex(), "withdraw: failed morale stays");
        checkEq(2, unitAt(withdrawFail, "G5", blue).mp(), "withdraw: failed withdraw still takes fire");
        Engine withdrawOk = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at G5\n", 3, 2);
        withdrawOk.submit(new Command.Fire(unitAt(withdrawOk, "F5", red).id(), h("G5")));
        withdrawOk.submit(new Command.ResolveDecision(0)); // Withdraw, morale 2 passes
        check(withdrawOk.state().pending() != null, "withdraw: destination or retarget decision pending");
        // Resolve destination choices (first option) until the target choice appears.
        int guard = 0;
        while (withdrawOk.state().pending() != null && guard++ < 5) {
            var pending = withdrawOk.state().pending();
            if (pending.options().contains("Cancel fire")) {
                withdrawOk.submit(new Command.ResolveDecision(pending.options().size() - 1));
            } else {
                withdrawOk.submit(new Command.ResolveDecision(0));
            }
        }
        check(withdrawOk.state().pending() == null, "withdraw: sequence completes");
        check(withdrawOk.state().aliveUnitsAt(h("G5")).stream()
                        .noneMatch(u -> u.side().equals(blue)),
                "withdraw: DR left the target hex");

        // R1 advance choice after emptying the hex.
        Engine adv = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 1 vp 1 nationality BLUENAT at G5\n", 3, 9, 0, 0);
        adv.submit(new Command.Fire(unitAt(adv, "F5", red).id(), h("G5")));
        check(adv.state().pending() != null, "advance: offered after R1 fire empties hex");
        adv.submit(new Command.ResolveDecision(0)); // Advance
        checkEq(h("G5"), unitAt(adv, "G5", red).hex(), "advance: attacker advances");
        Engine stay = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 1 vp 1 nationality BLUENAT at G5\n", 3, 9, 0, 0);
        stay.submit(new Command.Fire(unitAt(stay, "F5", red).id(), h("G5")));
        stay.submit(new Command.ResolveDecision(1)); // Stay
        checkEq(h("F5"), unitAt(stay, "F5", red).hex(), "advance: attacker may stay");

        // Skirmish: move then fire, and fire then move.
        Engine skirmish = engine("unit RED SK mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at H6\n", 3, 9, 0, 0);
        skirmish.submit(new Command.Skirmish(unitAt(skirmish, "F5", red).id(), false,
                List.of(h("F6")), h("H6")));
        checkEq(h("F6"), unitAt(skirmish, "F6", red).hex(), "skirmish: moved 1");
        checkEq(2, unitAt(skirmish, "H6", blue).mp(), "skirmish: fired after moving");
        Engine skirmish2 = engine("unit RED SK mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n", 3, 9, 0, 0);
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
        e.submit(new Command.EndTurn()); // BLUE stores too; seize offered to BLUE
        checkEq(GameState.Phase.SEIZE_INITIATIVE, e.state().phase(), "storage: seize offered to second player");
        e.submit(new Command.DeclineSeizeInitiative());
        checkEq(2, e.state().turn(), "turn counter advances");
        checkEq(4 + 2 + 2, e.state().capAvailable(), "storage: stored CAP added to next turn");
        checkEq(0, e.state().capStored(red), "storage: stored CAP consumed");

        // AC that moved stores nothing.
        Engine moved = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n", 3, 3);
        moved.submit(new Command.MoveLeader(moved.state().armyCommander(red).id(), List.of(h("B1"))));
        moved.submit(new Command.EndTurn());
        checkEq(0, moved.state().capStored(red), "storage: AC that moved stores nothing");

        // Seize initiative: success swaps turn order, costs 1 stored CAP.
        Engine seize = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n", 3, 3, 1, 6, 3);
        seize.submit(new Command.EndTurn());
        seize.submit(new Command.EndTurn());
        seize.submit(new Command.AttemptSeizeInitiative()); // RED 1+2=3, BLUE 6+2=8
        checkEq(blue, seize.state().activeSide(), "seize: winner takes first turn");
        checkEq(5 + 1 + 2, seize.state().capAvailable(), "seize: 1 stored CAP spent, rest consumed");
        checkEq(1, seize.state().seizeAttemptsUsed(blue), "seize: attempt counted");

        // Seize tie goes to the first player.
        Engine tie = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n", 3, 3, 4, 4, 3);
        tie.submit(new Command.EndTurn());
        tie.submit(new Command.EndTurn());
        tie.submit(new Command.AttemptSeizeInitiative()); // both 4+2
        checkEq(red, tie.state().activeSide(), "seize: tie goes to first player");

        // AC replacement: attempt, fail, paid retry, success.
        String noAc = """
                scenario NoAc
                chart SMALL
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
                + "unit RED MI mp 3 vp 1 nationality REDNAT at F5\n", 3);
        Unit acUnit = unitAt(red2, "A1", red);
        int capBefore = red2.state().capAvailable();
        red2.submit(new Command.UseCapReduction(acUnit.id()));
        red2.submit(new Command.MoveUnit(acUnit.id(), List.of(h("A2"))));
        checkEq(capBefore, red2.state().capAvailable(), "CAP reduction: move discounted to 0");
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> red2.submit(new Command.UseCapReduction(unitAt(red2, "F5", red).id())),
                "CAP reduction: only once per turn");
        Engine red3 = engine("unit RED MI mp 3 vp 1 nationality REDNAT at F5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> red3.submit(new Command.UseCapReduction(unitAt(red3, "F5", red).id())),
                "CAP reduction: unit must begin in AC hex");

        // Victory checked after the player turn.
        String victoryText = """
                scenario VictoryTest
                chart SMALL
                turns 6
                first RED
                side RED baseCap 4
                side BLUE baseCap 5
                leader RED RedAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality REDNAT charismatic false at A1
                leader BLUE BlueAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality BLUENAT charismatic false at M9
                unit RED LI mp 4 vp 1 nationality REDNAT at F5
                unit BLUE MI mp 1 vp 1 nationality BLUENAT at G5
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
        // Stand: morale pass, defensive fire, attacker dice.
        Engine e = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n",
                3, 2, 0, 0, 0, 9, 0, 0);
        e.submit(new Command.CloseCombat(unitAt(e, "F5", red).id(), h("G5")));
        check(e.state().pending() != null, "close: defender reaction decision");
        checkEq(2, e.state().pending().options().size(), "close: LF defender may withdraw vs Infantry");
        e.submit(new Command.ResolveDecision(0)); // Stand
        checkEq(2, unitAt(e, "G5", blue).mp(), "close: attacker dice hit defender");
        checkEq(h("F5"), unitAt(e, "F5", red).hex(), "close: no advance while hex occupied");
        check(e.state().pending() == null, "close: sequence completes");

        // Failed morale: no defensive fire, retreat, mandatory advance.
        Engine retreat = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n",
                3, 6, 0, 0, 0, 3);
        retreat.submit(new Command.CloseCombat(unitAt(retreat, "F5", red).id(), h("G5")));
        retreat.submit(new Command.ResolveDecision(0)); // Stand, morale 6 fails
        check(retreat.state().pending() != null, "close retreat: destination choice pending");
        retreat.submit(new Command.ResolveDecision(0));
        check(retreat.state().aliveUnitsAt(h("G5")).stream().allMatch(u -> u.side().equals(red)),
                "close retreat: defender left, attacker advanced");
        checkEq(h("G5"), unitAt(retreat, "G5", red).hex(), "close: mandatory advance into emptied hex");

        // Withdraw choice vs Infantry.
        Engine withdraw = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n",
                3, 2, 3);
        withdraw.submit(new Command.CloseCombat(unitAt(withdraw, "F5", red).id(), h("G5")));
        withdraw.submit(new Command.ResolveDecision(1)); // Withdraw, morale 2 passes
        if (withdraw.state().pending() != null) withdraw.submit(new Command.ResolveDecision(0));
        checkEq(h("G5"), unitAt(withdraw, "G5", red).hex(), "close withdraw: attacker advances");
        check(withdraw.state().units().stream()
                        .filter(u -> u.side().equals(blue)).allMatch(u -> u.mp() == 3),
                "close withdraw: defender unharmed");

        // Infantry + Cannon stack: cannon auto-passes morale if infantry passes,
        // both defensive-fire.
        Engine stack = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE AR mp 4 vp 1 nationality BLUENAT at G5\n",
                3, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        stack.submit(new Command.CloseCombat(unitAt(stack, "F5", red).id(), h("G5")));
        checkEq(1, stack.state().pending().options().size(),
                "close: no withdraw vs Horsemen attacker");
        List<GameEvent> stackEvents = stack.submit(new Command.ResolveDecision(0));
        long defensiveRolls = stackEvents.stream()
                .filter(ev -> ev instanceof GameEvent.DiceRolled d && d.kind() == CombatKind.DEFENSIVE).count();
        checkEq(2L, defensiveRolls, "close: both stacked defenders defensive-fire");

        // Inferior Horsemen: -1 defensive fire die.
        Engine infHorse = engine("ssr BLUE INFERIOR_HORSEMEN\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at G5\n",
                3, 2, 0, 0, 0, 0, 0);
        infHorse.submit(new Command.CloseCombat(unitAt(infHorse, "F5", red).id(), h("G5")));
        List<GameEvent> ihEvents = infHorse.submit(new Command.ResolveDecision(0)); // Stand
        GameEvent.DiceRolled defensive = ihEvents.stream()
                .filter(ev -> ev instanceof GameEvent.DiceRolled d && d.kind() == CombatKind.DEFENSIVE)
                .map(ev -> (GameEvent.DiceRolled) ev).findFirst().orElseThrow();
        checkEq(2, defensive.dice().size(), "close: Inferior Horsemen -1 defensive die (all combat)");
    }

    private static void chargeTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");
        // Charge vs Infantry: morale, defensive fire, attacker dice with +1 clear bonus.
        Engine e = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n",
                3, 2, 0, 0, 0, 6, 5, 0);
        int cap = e.state().capAvailable();
        List<GameEvent> events = e.submit(new Command.Charge(unitAt(e, "F5", red).id(), h("H5"), List.of(h("G5"))));
        checkEq(cap - 2, e.state().capAvailable(), "charge: costs 2 CAP");
        checkEq(h("G5"), unitAt(e, "G5", red).hex(), "charge: moved adjacent");
        checkEq(3, unitAt(e, "H5", blue).mp(), "charge: +1 clear-terrain DRM makes 6 hit");
        checkEq(1, lastDice(events).totalDrm(), "charge: horsemen clear bonus modifier");

        // Charge vs Cannon: auto-fail, retreats, attacker advances.
        Engine cannon = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE AR mp 4 vp 1 nationality BLUENAT at H5\n",
                3, 0, 0, 0, 3);
        cannon.submit(new Command.Charge(unitAt(cannon, "F5", red).id(), h("H5"), List.of(h("G5"))));
        check(cannon.state().pending() != null, "charge vs cannon: retreat destination choice");
        cannon.submit(new Command.ResolveDecision(0));
        checkEq(h("H5"), unitAt(cannon, "H5", red).hex(), "charge vs cannon: attacker advances");

        // Horsemen withdraw from charge.
        Engine withdraw = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at H5\n", 3, 3);
        withdraw.submit(new Command.Charge(unitAt(withdraw, "F5", red).id(), h("H5"), List.of(h("G5"))));
        check(withdraw.state().pending() != null, "charge: horsemen reaction choice");
        withdraw.submit(new Command.ResolveDecision(0)); // Withdraw, morale 3-1=2 < 4
        if (withdraw.state().pending() != null) withdraw.submit(new Command.ResolveDecision(0));
        checkEq(h("H5"), unitAt(withdraw, "H5", red).hex(), "charge withdraw: attacker advances into vacated hex");
        check(withdraw.state().units().stream().filter(u -> u.side().equals(blue))
                .allMatch(u -> u.mp() == 3), "charge withdraw: no hit on clear pass");

        // Withdraw pass exactly equal to modified morale: suffer a hit first.
        Engine equal = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at H5\n", 3, 5);
        equal.submit(new Command.Charge(unitAt(equal, "F5", red).id(), h("H5"), List.of(h("G5"))));
        equal.submit(new Command.ResolveDecision(0)); // Withdraw, 5-1=4 == morale 4
        if (equal.state().pending() != null) equal.submit(new Command.ResolveDecision(0));
        check(equal.state().units().stream().filter(u -> u.side().equals(blue))
                .allMatch(u -> u.mp() == 2), "charge withdraw: equal roll suffers a hit");

        // Counter-charge: simultaneous Charge dice both ways.
        Engine counter = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE CV mp 3 vp 1 nationality BLUENAT at H5\n",
                3, 2, 9, 0, 0, 9, 0, 0);
        counter.submit(new Command.Charge(unitAt(counter, "F5", red).id(), h("H5"), List.of(h("G5"))));
        counter.submit(new Command.ResolveDecision(1)); // Counter-charge, morale 2 passes
        checkEq(2, unitAt(counter, "G5", red).mp(), "counter-charge: attacker takes simultaneous hit");
        checkEq(2, unitAt(counter, "H5", blue).mp(), "counter-charge: defender takes simultaneous hit");

        // Highlander stands vs charge: defensive fire + simultaneous dice hitting only on 7+.
        ChartData hlCharts = syntheticCharts();
        hlCharts.putBattleCell(ChartKind.SMALL, UnitType.HL, CombatKind.CLOSE,
                new ChartData.BattleCell(5, 3, null));
        Engine hl = new Engine(scenario("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE HL mp 3 vp 1 nationality BLUENAT at H5\n"),
                hlCharts, new ScriptedDice(3, 2, 0, 0, 0, 0, 0, 0, 6, 7, 0));
        hl.submit(new Command.Charge(unitAt(hl, "F5", red).id(), h("H5"), List.of(h("G5"))));
        hl.submit(new Command.ResolveDecision(0)); // Stand
        checkEq(2, unitAt(hl, "G5", red).mp(), "charge vs HL: simultaneous dice hit only on 7+");

        // Illegal charges: through stop terrain, beyond charge range.
        Engine stop = engine("terrain G5 WOODS\n"
                + "unit RED HU mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at I5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> stop.submit(new Command.Charge(unitAt(stop, "F5", red).id(), h("I5"),
                        List.of(h("G5"), h("H5")))),
                "charge: through stop terrain rejected");
        Engine range = engine("unit RED CV mp 3 vp 1 nationality REDNAT at D5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at H5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> range.submit(new Command.Charge(unitAt(range, "D5", red).id(), h("H5"),
                        List.of(h("E5"), h("F5"), h("G5")))),
                "charge: beyond charge range rejected");

        // Highlander simultaneous dice in close combat.
        Engine hlClose = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE HL mp 3 vp 1 nationality BLUENAT at G5\n",
                3, 2, 0, 0, 0, 9, 0, 0, 9, 0, 0);
        hlClose.submit(new Command.CloseCombat(unitAt(hlClose, "F5", red).id(), h("G5")));
        hlClose.submit(new Command.ResolveDecision(0)); // Stand
        checkEq(3, unitAt(hlClose, "F5", red).mp(), "close vs HL: simultaneous hit on attacker");
        checkEq(2, unitAt(hlClose, "G5", blue).mp(), "close vs HL: attacker hit on HL");

        // Cannons are exempt from the nearest-target rule.
        // Nearer enemy at F6 (adjacent, off the F5-H5 line; a unit in G5
        // would block LOS to H5 entirely under odd-r).
        Engine cannonFire = engine("unit RED AR mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at F6\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at H5\n", 3, 9, 0, 0);
        cannonFire.submit(new Command.Fire(unitAt(cannonFire, "F5", red).id(), h("H5")));
        checkEq(2, unitAt(cannonFire, "H5", blue).mp(), "fire: cannon may fire past nearest target");
    }

    private static void actionCostTests() {
        Side red = new Side("RED");
        // Close Combat CAP: 3 for LI, 2 for CV (Actions Table).
        Engine liClose = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        int cap = liClose.state().capAvailable();
        liClose.submit(new Command.CloseCombat(unitAt(liClose, "F5", red).id(), h("G5")));
        checkEq(cap - 3, liClose.state().capAvailable(), "CAP: Close Combat costs 3 for Infantry");
        Engine cvClose = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        cap = cvClose.state().capAvailable();
        cvClose.submit(new Command.CloseCombat(unitAt(cvClose, "F5", red).id(), h("G5")));
        checkEq(cap - 2, cvClose.state().capAvailable(), "CAP: Close Combat costs 2 for Horsemen");
        // Cannons cannot declare Close Combat.
        Engine cannon = engine("unit RED AR mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> cannon.submit(new Command.CloseCombat(unitAt(cannon, "F5", red).id(), h("G5"))),
                "close: cannons cannot declare close combat");
        // Skirmish eligibility and cost: IR may, LI may not; cost 2.
        Engine irSkirmish = engine("unit RED IR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at H6\n", 3, 0, 0, 0);
        cap = irSkirmish.state().capAvailable();
        irSkirmish.submit(new Command.Skirmish(unitAt(irSkirmish, "F5", red).id(), false,
                List.of(h("F6")), h("H6")));
        checkEq(cap - 2, irSkirmish.state().capAvailable(), "CAP: Skirmish costs 2");
        Engine liSkirmish = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> liSkirmish.submit(new Command.Skirmish(unitAt(liSkirmish, "F5", red).id(), false,
                        List.of(h("F6")), h("G5"))),
                "skirmish: LI not eligible");
        // Parser: per-type override lines.
        ChartData parsed = new ChartData();
        DataLoader.parseUnits(parsed, "u.txt",
                "action CLOSE cap 2\naction CLOSE cap 3 types MI,LI,EL\n");
        checkEq(2, parsed.requireActionCap("CLOSE", UnitType.CV), "parser: base action CAP");
        checkEq(3, parsed.requireActionCap("CLOSE", UnitType.MI), "parser: per-type CAP override");
        checkThrows(DataLoader.DataException.class,
                () -> DataLoader.parseUnits(new ChartData(), "u.txt", "action CLOSE cap 3 types XX\n"),
                "parser: bad type in CAP override rejected");
    }

    private static void ambushTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");
        // Successful ambush from Woods.
        Engine e = engine("terrain G5 WOODS\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 3 vp 1 nationality BLUENAT at G5\n",
                3, 2, 9, 0, 0);
        e.submit(new Command.MoveUnit(unitAt(e, "F5", red).id(), List.of(h("F6"))));
        check(e.state().pending() != null, "ambush: offered when moving adjacent to Woods SK");
        checkEq(blue, e.state().pending().decidingSide(), "ambush: defender decides");
        e.submit(new Command.ResolveDecision(0)); // Ambush, die 2 succeeds
        checkEq(2, unitAt(e, "F6", red).mp(), "ambush: close-combat dice hit mover");

        // Declined ambush; mover continues.
        Engine decline = engine("terrain G5 WOODS\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        decline.submit(new Command.MoveUnit(unitAt(decline, "F5", red).id(), List.of(h("F6"))));
        decline.submit(new Command.ResolveDecision(1)); // Let pass
        checkEq(3, unitAt(decline, "F6", red).mp(), "ambush: declined, mover unharmed");

        // Ambush roll 6: ambusher loses 1 MP.
        Engine fumble = engine("terrain G5 WOODS\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 3 vp 1 nationality BLUENAT at G5\n", 3, 6);
        fumble.submit(new Command.MoveUnit(unitAt(fumble, "F5", red).id(), List.of(h("F6"))));
        fumble.submit(new Command.ResolveDecision(0));
        checkEq(2, unitAt(fumble, "G5", blue).mp(), "ambush: roll 6 costs ambusher 1 MP");

        // Militia cannot ambush; Clear terrain does not qualify.
        Engine militia = engine("terrain G5 WOODS\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        militia.submit(new Command.MoveUnit(unitAt(militia, "F5", red).id(), List.of(h("F6"))));
        check(militia.state().pending() == null, "ambush: Militia cannot ambush");
        Engine clear = engine("unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        clear.submit(new Command.MoveUnit(unitAt(clear, "F5", red).id(), List.of(h("F6"))));
        check(clear.state().pending() == null, "ambush: Clear terrain does not qualify");
    }

    private static void miscTests(Path dataDir) throws Exception {
        Side red = new Side("RED"), blue = new Side("BLUE");
        Engine chargeAdjacent = engine("unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> chargeAdjacent.submit(new Command.Charge(
                        unitAt(chargeAdjacent, "F5", red).id(), h("G5"), List.of())),
                "charge: may not start adjacent to enemy");

        // Unknown ("?") chart values refuse rather than guess; CAP unspent.
        ChartData unknownCharts = syntheticCharts();
        unknownCharts.putBattleCell(ChartKind.SMALL, UnitType.LI, CombatKind.FIRE1,
                new ChartData.BattleCell(null, null, null));
        Engine unknown = new Engine(scenario("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n"),
                unknownCharts, new ScriptedDice(3));
        int unknownCap = unknown.state().capAvailable();
        checkThrows(Exceptions.UnknownDataException.class,
                () -> unknown.submit(new Command.Fire(unitAt(unknown, "F5", red).id(), h("G5"))),
                "unknown battle-chart cell refuses fire");
        checkEq(unknownCap, unknown.state().capAvailable(), "unknown data: CAP unspent");

        // Blank chart cell (absent line) is illegal, not unknown: MI cannot
        // fire at R2 on the Battles chart (shipped data).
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
                unit RED MI mp 2 vp 0.5 nationality REDNAT at F5
                unit BLUE MI mp 2 vp 0.5 nationality BLUENAT at H5
                victory RED vp-at-least 99
                victory BLUE vp-at-least 99
                timeout DRAW
                """;
        Engine blank = new Engine(DataLoader.parseScenario("battles.scenario", battlesText),
                shipped.charts(), new ScriptedDice(3));
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> blank.submit(new Command.Fire(unitAt(blank, "F5", red).id(), h("H5"))),
                "blank chart cell: MI cannot fire at R2 on Battles chart");

        // Determinism: same seed + same commands = same event log.
        String extra = "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at H5\n";
        Engine a = new Engine(scenario(extra), syntheticCharts(), new SeededRng(42));
        Engine b = new Engine(scenario(extra), syntheticCharts(), new SeededRng(42));
        for (Engine eng : List.of(a, b)) {
            eng.submit(new Command.Fire(unitAt(eng, "F5", red).id(), h("H5")));
            eng.submit(new Command.EndTurn());
            eng.submit(new Command.EndTurn());
            if (eng.state().phase() == GameState.Phase.SEIZE_INITIATIVE) {
                eng.submit(new Command.DeclineSeizeInitiative());
            }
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
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at H5\n", 3);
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
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at H5\n", 3);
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

    /** The 12 PAC SSRs (synthetic charts carry the real definitions). */
    private static void ssrTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");

        // Bayonet Doctrine: Infantry +1 die in Close Combat.
        Engine bayonet = engine("ssr RED BAYONET_DOCTRINE\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 2, 0, 0, 0, 0, 0, 0, 0);
        bayonet.submit(new Command.CloseCombat(unitAt(bayonet, "F5", red).id(), h("G5")));
        List<GameEvent> bayonetEvents = bayonet.submit(new Command.ResolveDecision(0));
        checkEq(4, diceOfKind(bayonetEvents, CombatKind.CLOSE).dice().size(),
                "SSR Bayonet Doctrine: +1 close-combat die");

        // Fortified City: -2 dice into Town, no Close Combat / Charge targeting.
        Engine fortified = engine("terrain G5 TOWN\nssr BLUE FORTIFIED_CITY\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0);
        checkEq(1, lastDice(fortified.submit(new Command.Fire(
                unitAt(fortified, "F5", red).id(), h("G5")))).dice().size(),
                "SSR Fortified City: attack into Town rolls 2 fewer dice");
        Engine fortifiedClose = engine("terrain G5 TOWN\nssr BLUE FORTIFIED_CITY\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> fortifiedClose.submit(new Command.CloseCombat(
                        unitAt(fortifiedClose, "F5", red).id(), h("G5"))),
                "SSR Fortified City: Close Combat into Town prohibited");
        Engine fortifiedCharge = engine("terrain H5 TOWN\nssr BLUE FORTIFIED_CITY\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at H5\n", 3);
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
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at I5\n", 3, 0, 0, 0);
        checkEq(0, lastDice(pikesR3.submit(new Command.Fire(
                unitAt(pikesR3, "F5", red).id(), h("I5")))).totalDrm(),
                "SSR Pikes: no DRM at R3");

        // Inferior / Superior Horsemen: all combat kinds.
        Engine infHorseFire = engine("ssr RED INFERIOR_HORSEMEN\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0);
        // DR target is MI, no withdraw offer; attacker DR fires.
        checkEq(2, lastDice(infHorseFire.submit(new Command.Fire(
                unitAt(infHorseFire, "F5", red).id(), h("G5")))).dice().size(),
                "SSR Inferior Horsemen: -1 fire die");
        Engine supHorse = engine("ssr RED SUPERIOR_HORSEMEN\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0, 0);
        checkEq(4, lastDice(supHorse.submit(new Command.Fire(
                unitAt(supHorse, "F5", red).id(), h("G5")))).dice().size(),
                "SSR Superior Horsemen: +1 fire die");

        // Inferior Infantry: -1 die firing and in Close Combat.
        Engine infInf = engine("ssr RED INFERIOR_INFANTRY\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0);
        checkEq(2, lastDice(infInf.submit(new Command.Fire(
                unitAt(infInf, "F5", red).id(), h("G5")))).dice().size(),
                "SSR Inferior Infantry: -1 fire die");

        // Matchlock Infantry: play-example Close Combat scope (1-MP MI rolls
        // a single die), and assignment-level types= scope for IR.
        Engine matchClose = engine("ssr RED MATCHLOCK_INFANTRY\n"
                + "unit RED MI mp 1 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 2, 0, 0, 0, 0);
        matchClose.submit(new Command.CloseCombat(unitAt(matchClose, "F5", red).id(), h("G5")));
        checkEq(1, diceOfKind(matchClose.submit(new Command.ResolveDecision(0)),
                CombatKind.CLOSE).dice().size(),
                "SSR Matchlock: 1-MP Militia rolls 1 die in Close Combat (play example)");
        Engine matchScoped = engine("ssr RED MATCHLOCK_INFANTRY types=IR\n"
                + "unit RED IR mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0);
        checkEq(2, lastDice(matchScoped.submit(new Command.Fire(
                unitAt(matchScoped, "F5", red).id(), h("G5")))).dice().size(),
                "SSR scoped assignment: types=IR extends Matchlock to Irregulars");
        Engine matchUnscoped = engine("ssr RED MATCHLOCK_INFANTRY\n"
                + "unit RED IR mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0);
        checkEq(3, lastDice(matchUnscoped.submit(new Command.Fire(
                unitAt(matchUnscoped, "F5", red).id(), h("G5")))).dice().size(),
                "SSR Matchlock: Irregulars not covered by default scope");

        // Rigid Artillery: Move costs 2 CAP; forced Retreat destroys.
        Engine rigidMove = engine("ssr RED RIGID_ARTILLERY\n"
                + "unit RED AR mp 2 vp 1 nationality REDNAT at F5\n", 3);
        int rigidCap = rigidMove.state().capAvailable();
        rigidMove.submit(new Command.MoveUnit(unitAt(rigidMove, "F5", red).id(), List.of(h("F6"))));
        checkEq(rigidCap - 2, rigidMove.state().capAvailable(),
                "SSR Rigid Artillery: Move costs 2 CAP");
        Engine rigidRetreat = engine("ssr BLUE RIGID_ARTILLERY\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE AR mp 2 vp 1 nationality BLUENAT at G5\n", 3, 6, 0, 0, 0);
        rigidRetreat.submit(new Command.CloseCombat(unitAt(rigidRetreat, "F5", red).id(), h("G5")));
        rigidRetreat.submit(new Command.ResolveDecision(0)); // Stand, morale 6 fails
        check(rigidRetreat.state().units().stream()
                        .filter(u -> u.side().equals(blue)).allMatch(u -> u.eliminated()),
                "SSR Rigid Artillery: destroyed instead of retreating");
        checkEq(1.0, rigidRetreat.state().vpFromEliminations(red),
                "SSR Rigid Artillery: elimination awards VP");

        // Rough Terrain Mastery: +1 die firing from Woods.
        Engine rough = engine("terrain F5 WOODS\nssr RED ROUGH_TERRAIN_MASTERY\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0, 0);
        checkEq(4, lastDice(rough.submit(new Command.Fire(
                unitAt(rough, "F5", red).id(), h("G5")))).dice().size(),
                "SSR Rough Terrain Mastery: +1 die firing from Woods");

        // Superior Charging Cavalry: cannot fire, +1 Close, no Defensive Fire.
        Engine supChargeFire = engine("ssr RED SUPERIOR_CHARGING_CAVALRY\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> supChargeFire.submit(new Command.Fire(
                        unitAt(supChargeFire, "F5", red).id(), h("G5"))),
                "SSR Superior Charging Cavalry: cannot fire");
        Engine supChargeClose = engine("ssr RED SUPERIOR_CHARGING_CAVALRY\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 2, 0, 0, 0, 0, 0, 0, 0);
        supChargeClose.submit(new Command.CloseCombat(unitAt(supChargeClose, "F5", red).id(), h("G5")));
        checkEq(4, diceOfKind(supChargeClose.submit(new Command.ResolveDecision(0)),
                CombatKind.CLOSE).dice().size(),
                "SSR Superior Charging Cavalry: +1 Close Combat die");
        Engine supChargeDef = engine("ssr BLUE SUPERIOR_CHARGING_CAVALRY\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE CV mp 3 vp 1 nationality BLUENAT at G5\n", 3, 2, 0, 0, 0);
        supChargeDef.submit(new Command.CloseCombat(unitAt(supChargeDef, "F5", red).id(), h("G5")));
        List<GameEvent> supDefEvents = supChargeDef.submit(new Command.ResolveDecision(0));
        checkEq(0L, supDefEvents.stream()
                        .filter(ev -> ev instanceof GameEvent.DiceRolled d && d.kind() == CombatKind.DEFENSIVE)
                        .count(),
                "SSR Superior Charging Cavalry: no Defensive Fire");

        // Volley Fire: Infantry at 3-4 MP +1 die at R1 only.
        Engine volley = engine("ssr RED VOLLEY_FIRE\n"
                + "unit RED LI mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0, 0);
        checkEq(4, lastDice(volley.submit(new Command.Fire(
                unitAt(volley, "F5", red).id(), h("G5")))).dice().size(),
                "SSR Volley Fire: +1 die at R1 at 3 MP");
        Engine volleyLow = engine("ssr RED VOLLEY_FIRE\n"
                + "unit RED LI mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0);
        checkEq(2, lastDice(volleyLow.submit(new Command.Fire(
                unitAt(volleyLow, "F5", red).id(), h("G5")))).dice().size(),
                "SSR Volley Fire: no bonus at 2 MP");

        // Inferior Artillery covers AR only, not SA.
        Engine infSa = engine("ssr RED INFERIOR_ARTILLERY\n"
                + "unit RED SA mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at H5\n", 3, 0, 0, 0);
        checkEq(3, lastDice(infSa.submit(new Command.Fire(
                unitAt(infSa, "F5", red).id(), h("H5")))).dice().size(),
                "SSR Inferior Artillery: Siege Artillery unaffected");

        // Scenario immobility: cannot Move, may still Fire, not enumerated.
        Engine immobile = engine("immobile RED MI throughTurn 2\n"
                + "unit RED MI mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0);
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

    private static void checkCell(ChartData charts, ChartKind chart, UnitType type,
                                  CombatKind kind, Integer threshold, Integer maxDice) {
        ChartData.BattleCell cell = charts.battleCellOrNull(chart, type, kind);
        if (threshold == null) {
            check(cell == null, "real charts: " + chart + " " + type.code() + " " + kind + " blank");
        } else {
            check(cell != null && cell.threshold().equals(threshold)
                            && java.util.Objects.equals(cell.maxDice(), maxDice)
                            && cell.dice() == 3,
                    "real charts: " + chart + " " + type.code() + " " + kind
                            + " threshold " + threshold + " maxDice " + maxDice);
        }
    }

    /** Shipped transcribed data: charts, terrain, units, SSRs, Kalisz. */
    // ------------------------------------------------ displacement chains

    private static void displacementTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");
        // Retreat into a full friendly hex displaces a unit, which retreats
        // in turn; both morale-check (displaced fails: still moves, -1 MP).
        Engine e = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n"
                + "unit BLUE AR mp 4 vp 1 nationality BLUENAT at H5\n",
                3, 6, 0, 0, 0, 2, 5);
        int arId = unitAt(e, "H5", blue).id() == 4 ? 4 : 3;
        // Identify the AR by type for the option label.
        arId = e.state().units().stream().filter(u -> u.type() == UnitType.AR)
                .findFirst().orElseThrow().id();
        e.submit(new Command.CloseCombat(unitAt(e, "F5", red).id(), h("G5")));
        e.submit(new Command.ResolveDecision(0)); // Stand, morale 6 fails, dice miss
        check(pendingHasOption(e, "H5 (displace unit #" + arId + ")"),
                "displacement: full-hex destination offered with displaced unit named");
        check(pendingHasOption(e, "G4") && pendingHasOption(e, "G6"),
                "displacement: plain destinations still offered alongside");
        resolveOption(e, "H5 (displace unit #" + arId + ")");
        // Retreater morale 2 passes, displaced AR morale 5 fails (-1 MP);
        // displaced unit then chooses its own retreat hex.
        check(e.state().pending() != null
                        && e.state().pending().description().contains("displaced"),
                "displacement: displaced unit chooses its retreat hex");
        List<GameEvent> events = resolveOption(e, "I5");
        check(events.stream().anyMatch(ev -> ev instanceof GameEvent.UnitDisplaced),
                "displacement: UnitDisplaced event emitted");
        checkEq(h("H5"), e.state().units().stream()
                        .filter(u -> u.type() == UnitType.MI).findFirst().orElseThrow().hex(),
                "displacement: retreating unit ends in the vacated hex");
        Unit ar = e.state().unitById(arId);
        checkEq(h("I5"), ar.hex(), "displacement: displaced unit retreated in turn");
        checkEq(3, ar.mp(), "displacement: failed morale check still moves but loses 1 MP");
        checkEq(h("G5"), unitAt(e, "G5", red).hex(),
                "displacement: attacker advances after the chain completes");
        check(e.state().pending() == null, "displacement: sequence completes");
        check(e.state().checkInvariants().isEmpty(), "displacement: invariants hold");

        // Two-deep chain: displaced unit displaces a third unit.
        Engine chain = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n"
                + "unit BLUE AR mp 4 vp 1 nationality BLUENAT at H5\n"
                + "unit BLUE CV mp 3 vp 1 nationality BLUENAT at I5\n"
                + "unit BLUE SK mp 2 vp 1 nationality BLUENAT at I5\n"
                + "unit BLUE CV mp 3 vp 1 nationality BLUENAT at H4\n"
                + "unit BLUE SK mp 2 vp 1 nationality BLUENAT at H4\n"
                + "unit BLUE CV mp 3 vp 1 nationality BLUENAT at H6\n"
                + "unit BLUE SK mp 2 vp 1 nationality BLUENAT at H6\n",
                3, 6, 0, 0, 0, 2, 2, 2, 2);
        int chainArId = chain.state().units().stream().filter(u -> u.type() == UnitType.AR)
                .findFirst().orElseThrow().id();
        int i5SkId = chain.state().aliveUnitsAt(h("I5")).stream()
                .filter(u -> u.type() == UnitType.SK).findFirst().orElseThrow().id();
        chain.submit(new Command.CloseCombat(unitAt(chain, "F5", red).id(), h("G5")));
        chain.submit(new Command.ResolveDecision(0));
        resolveOption(chain, "H5 (displace unit #" + chainArId + ")");
        check(pendingHasOption(chain, "I5 (displace unit #" + i5SkId + ")"),
                "displacement chain: second-level displacement offered");
        resolveOption(chain, "I5 (displace unit #" + i5SkId + ")");
        resolveOption(chain, "J5");
        checkEq(h("J5"), chain.state().unitById(i5SkId).hex(),
                "displacement chain: third unit retreated");
        checkEq(h("I5"), chain.state().unitById(chainArId).hex(),
                "displacement chain: second unit ends in third unit's hex");
        checkEq(h("H5"), chain.state().units().stream()
                        .filter(u -> u.type() == UnitType.MI).findFirst().orElseThrow().hex(),
                "displacement chain: first unit ends in second unit's hex");
        check(chain.state().pending() == null, "displacement chain: completes");
        check(chain.state().checkInvariants().isEmpty(), "displacement chain: invariants hold");

        // Viability/loop guard: a displacement whose displaced unit has no
        // legal retreat (all exits enemy-occupied or not farther away) is
        // not offered at all.
        Engine blocked = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n"
                + "unit BLUE AR mp 4 vp 1 nationality BLUENAT at H5\n"
                + "unit RED MI mp 2 vp 1 nationality REDNAT at I5\n"
                + "unit RED MI mp 2 vp 1 nationality REDNAT at H4\n"
                + "unit RED MI mp 2 vp 1 nationality REDNAT at H6\n",
                3, 6, 0, 0, 0);
        blocked.submit(new Command.CloseCombat(unitAt(blocked, "F5", red).id(), h("G5")));
        blocked.submit(new Command.ResolveDecision(0));
        check(!pendingHasOption(blocked, "displace"),
                "displacement guard: non-viable displacement not offered");
        check(pendingHasOption(blocked, "G4") && pendingHasOption(blocked, "G6"),
                "displacement guard: plain destinations remain");

        // Retreater eliminated by its displacement morale check: the
        // displacement is aborted and the displaced unit never moves/checks.
        Engine abort = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 1 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n"
                + "unit BLUE AR mp 4 vp 1 nationality BLUENAT at H5\n",
                3, 6, 0, 0, 0, 6);
        int abortArId = abort.state().units().stream().filter(u -> u.type() == UnitType.AR)
                .findFirst().orElseThrow().id();
        abort.submit(new Command.CloseCombat(unitAt(abort, "F5", red).id(), h("G5")));
        abort.submit(new Command.ResolveDecision(0));
        List<GameEvent> abortEvents = resolveOption(abort, "H5 (displace unit #" + abortArId + ")");
        check(abort.state().units().stream().filter(u -> u.type() == UnitType.MI)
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

        // Adjacency-to-enemy check after displacement: displaced unit ends
        // adjacent to another enemy and checks again.
        Engine adj = engine("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at G5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n"
                + "unit BLUE AR mp 2 vp 1 nationality BLUENAT at H5\n"
                + "unit RED MI mp 2 vp 1 nationality REDNAT at J5\n",
                3, 6, 0, 0, 0, 2, 2, 6);
        int adjArId = adj.state().units().stream().filter(u -> u.type() == UnitType.AR)
                .findFirst().orElseThrow().id();
        adj.submit(new Command.CloseCombat(unitAt(adj, "F5", red).id(), h("G5")));
        adj.submit(new Command.ResolveDecision(0));
        resolveOption(adj, "H5 (displace unit #" + adjArId + ")");
        resolveOption(adj, "I5"); // adjacent to RED MI at J5; morale 6 fails
        checkEq(1, adj.state().unitById(adjArId).mp(),
                "displacement adjacency: further morale check on enemy adjacency, -1 MP");

        // Leader free-withdraw: leader stacked with a withdrawing Dragoon
        // may accompany it, then the attacker re-aims or cancels.
        Engine leaderWithdraw = engine(
                "leader BLUE BlueSub rating 1 subordinateRating 1 role SUBORDINATE nationality BLUENAT charismatic false at G5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at G5\n",
                3, 2);
        leaderWithdraw.submit(new Command.Fire(unitAt(leaderWithdraw, "F5", red).id(), h("G5")));
        resolveOption(leaderWithdraw, "Withdraw"); // morale 2 passes
        resolveOption(leaderWithdraw, "H5");
        check(leaderWithdraw.state().pending() != null
                        && leaderWithdraw.state().pending().description().contains("withdraw free"),
                "leader withdraw: free-withdraw choice offered");
        List<GameEvent> lwEvents = resolveOption(leaderWithdraw, "withdraws with the unit");
        check(lwEvents.stream().anyMatch(ev -> ev instanceof GameEvent.LeaderWithdrew),
                "leader withdraw: LeaderWithdrew event");
        checkEq(h("H5"), leaderWithdraw.state().leaders().stream()
                        .filter(l -> l.name().equals("BlueSub")).findFirst().orElseThrow().hex(),
                "leader withdraw: leader accompanies the unit");
        resolveOption(leaderWithdraw, "Cancel fire");
        check(leaderWithdraw.state().pending() == null, "leader withdraw: sequence completes");

        // Leader declines: stays in the vacated hex.
        Engine leaderStays = engine(
                "leader BLUE BlueSub rating 1 subordinateRating 1 role SUBORDINATE nationality BLUENAT charismatic false at G5\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 3 vp 1 nationality BLUENAT at G5\n",
                3, 2);
        leaderStays.submit(new Command.Fire(unitAt(leaderStays, "F5", red).id(), h("G5")));
        resolveOption(leaderStays, "Withdraw");
        resolveOption(leaderStays, "H5");
        resolveOption(leaderStays, "stays");
        checkEq(h("G5"), leaderStays.state().leaders().stream()
                        .filter(l -> l.name().equals("BlueSub")).findFirst().orElseThrow().hex(),
                "leader withdraw: declining leader stays");
        resolveOption(leaderStays, "Cancel fire");

        // Skirmish move-first through an ambush pause, then fire.
        Engine skirmishAmbush = engine("terrain G6 WOODS\n"
                + "unit RED SK mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 3 vp 1 nationality BLUENAT at G6\n",
                3, 1, 0, 0, 0, 9, 0, 0);
        skirmishAmbush.submit(new Command.Skirmish(unitAt(skirmishAmbush, "F5", red).id(),
                false, List.of(h("F6")), h("G6")));
        check(skirmishAmbush.state().pending() != null
                        && skirmishAmbush.state().pending().description().contains("Ambush"),
                "skirmish ambush: move-first pauses for ambush offer");
        resolveOption(skirmishAmbush, "Ambush"); // die 1 succeeds, dice miss
        checkEq(2, unitAt(skirmishAmbush, "G6", blue).mp(),
                "skirmish ambush: fire resolves after the ambush pause");
        check(skirmishAmbush.state().pending() == null, "skirmish ambush: completes");

        // Skirmish move-first through a lone-leader placement tie, then fire.
        Engine skirmishLeader = engine(
                "leader BLUE BlueSub rating 1 subordinateRating 1 role SUBORDINATE nationality BLUENAT charismatic false at G5\n"
                + "unit RED SK mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at I5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G3\n",
                3, 9, 0, 0);
        skirmishLeader.submit(new Command.Skirmish(unitAt(skirmishLeader, "F5", red).id(),
                false, List.of(h("G5")), h("I5")));
        check(skirmishLeader.state().pending() != null
                        && skirmishLeader.state().pending().description().contains("leader"),
                "skirmish leader: move-first pauses for leader placement tie");
        resolveOption(skirmishLeader, "I5");
        checkEq(h("I5"), skirmishLeader.state().leaders().stream()
                        .filter(l -> l.name().equals("BlueSub")).findFirst().orElseThrow().hex(),
                "skirmish leader: leader placed with chosen unit");
        checkEq(2, unitAt(skirmishLeader, "I5", blue).mp(),
                "skirmish leader: fire resolves after placement");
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
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n", 3);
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
                + "unit RED MI mp 3 vp 1 nationality REDNAT at E5\n"
                + "unit RED MI mp 3 vp 1 nationality REDNAT at I5\n", 3);
        Unit ar = unitAt(entOut, "G5", blue);
        checkEq(-1, entOut.previewCombat(ar.id(), CombatKind.FIRE2, h("E5")).totalDrm(),
                "entrenchment Combat Out applies firing across protected hexside");
        checkEq(0, entOut.previewCombat(ar.id(), CombatKind.FIRE2, h("I5")).totalDrm(),
                "entrenchment Combat Out withheld firing across unprotected hexside");

        // Morale bonus only against an attacker across the works.
        Engine entMorale = engine("terrain G5 ENTRENCHMENT facing 3\n"
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at G5\n", 3, 3, 3);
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
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(0, hill.previewCombat(unitAt(hill, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).totalDrm(),
                "hill Combat In withheld hill-to-clear");
        Engine hillHill = engine("terrain F5 HILL\nterrain G5 HILL\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(-1, hillHill.previewCombat(unitAt(hillHill, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).totalDrm(),
                "hill Combat In applies hill-to-hill");
        Engine hillAlways = engine("hill-effects always\nterrain G5 HILL\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(-1, hillAlways.previewCombat(unitAt(hillAlways, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).totalDrm(),
                "hill-effects always override applies hill Combat In vs clear");

        // Hill Combat Out + target Combat In at R2 (synthetic Out -1).
        Engine hillOut = engine("terrain G5 HILL\n"
                + "unit BLUE AR mp 3 vp 1 nationality BLUENAT at G5\n"
                + "unit RED MI mp 3 vp 1 nationality REDNAT at E5\n", 3);
        checkEq(0, hillOut.previewCombat(unitAt(hillOut, "G5", blue).id(),
                        CombatKind.FIRE2, h("E5")).totalDrm(),
                "hill Combat Out withheld firing hill-to-clear");
        Engine hillOutHill = engine("terrain E5 HILL\nterrain G5 HILL\n"
                + "unit BLUE AR mp 3 vp 1 nationality BLUENAT at G5\n"
                + "unit RED MI mp 3 vp 1 nationality REDNAT at E5\n", 3);
        checkEq(-2, hillOutHill.previewCombat(unitAt(hillOutHill, "G5", blue).id(),
                        CombatKind.FIRE2, h("E5")).totalDrm(),
                "hill Combat Out and In both apply hill-to-hill at R2");

        // Hill morale bonus.
        Engine hillMorale = engine("terrain G5 HILL\n"
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at G5\n", 3, 3, 3);
        Unit hillMi = unitAt(hillMorale, "G5", blue);
        check(!hillMorale.moraleCheck(hillMi, "test", null, h("F5"), new ArrayList<>()),
                "hill morale bonus withheld vs clear-hex attacker");
        Engine hillMoraleHill = engine("terrain F5 HILL\nterrain G5 HILL\n"
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at G5\n", 3, 3);
        check(hillMoraleHill.moraleCheck(unitAt(hillMoraleHill, "G5", blue),
                        "test", null, h("F5"), new ArrayList<>()),
                "hill morale bonus applies hill-to-hill");
        Engine hillMoraleAlways = engine("hill-effects always\nterrain G5 HILL\n"
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at G5\n", 3, 3);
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
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n", 3, 9, 0, 0, 0, 0);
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
        Engine reduced = engine("ssr RED MATCHLOCK_INFANTRY types=MI\n"
                + "unit RED MI mp 1 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n", 3);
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
        blueCharts.putBattleCell(ChartKind.SMALL, UnitType.LI, CombatKind.FIRE1,
                new ChartData.BattleCell(7, 3, 1));
        Engine blueCell = new Engine(scenario("ssr RED VOLLEY_FIRE\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n"),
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
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at G5\n"),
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
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at A9\n",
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
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at A9\n",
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
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at F5\n",
                3, 3, 3, 6, 0, 0, 0);
        endTurn(retreat); // RED passes
        retreat.submit(new Command.MoveUnit(unitAt(retreat, "F5", blue).id(), List.of(h("G5"))));
        endTurn(retreat); // BLUE done, RED turn
        retreat.submit(new Command.CloseCombat(unitAt(retreat, "G4", red).id(), h("G5")));
        retreat.submit(new Command.ResolveDecision(0)); // Stand, morale 6 fails, dice miss
        check(!pendingHasOption(retreat, "G6"),
                "impassable retreat: far-side retreat destination is not offered");
        check(pendingHasOption(retreat, "F5") && pendingHasOption(retreat, "F6"),
                "impassable retreat: entry-side retreat destinations are offered");
        resolveOption(retreat, "F6");
        checkEq(h("F6"), retreat.state().units().stream()
                        .filter(u -> u.side().equals(blue)).findFirst().orElseThrow().hex(),
                "impassable retreat: unit retreats to the entry side");
        check(retreat.state().pending() == null, "impassable retreat: completes");

        // Leaders are bound too.
        Engine leader = engine("impassable RIVER\nterrain G5 RIVER\n"
                + "leader RED RedSub rating 1 subordinateRating 1 role SUBORDINATE nationality REDNAT charismatic false at F5\n"
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at A9\n",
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
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at H5\n",
                3, 3, 3, 6, 0, 0, 0);
        int cvId = unitAt(advance, "F5", red).id();
        advance.submit(new Command.MoveUnit(cvId, List.of(h("G5"))));
        endTurn(advance);
        endTurn(advance);
        advance.submit(new Command.CloseCombat(cvId, h("H5")));
        advance.submit(new Command.ResolveDecision(0)); // Stand, morale 6 fails, dice miss
        List<GameEvent> advanceEvents = resolveOption(advance, "I5");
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
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at G5\n", 3);
        endTurn(win);
        checkEq(GameState.Phase.GAME_OVER, win.state().phase(),
                "leader-alive: AND group met with leader alive ends the game");
        checkEq(red, win.state().winner(), "leader-alive: surviving leader side wins");

        String text = """
                scenario LeaderAlive
                chart SMALL
                turns 2
                first RED
                side RED baseCap 4
                side BLUE baseCap 5
                leader RED RedAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality REDNAT charismatic false at F5
                leader BLUE BlueAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality BLUENAT charismatic false at M9
                unit RED MI mp 1 vp 1 nationality REDNAT at F5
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
        // Dice 9,5,0: two hits kill the 1-MP MI (second hit has no target),
        // natural 5 triggers leader casualty, roll 1 eliminates RedAC.
        resolveOption(killed, "Stay"); // optional R1 advance into the emptied hex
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
                "scenario X\nchart SMALL\nturns 3\nfirst RED\n"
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

        // Battle charts spot values across all three charts (charts.md 2.1-2.3).
        checkCell(charts, ChartKind.BATTLES, UnitType.LI, CombatKind.FIRE2, 9, 1);
        checkCell(charts, ChartKind.BATTLES, UnitType.EL, CombatKind.CLOSE, 6, null);
        checkCell(charts, ChartKind.BATTLES, UnitType.HL, CombatKind.CLOSE, 4, null);
        checkCell(charts, ChartKind.BATTLES, UnitType.AR, CombatKind.FIRE3, 9, 1);
        checkCell(charts, ChartKind.BATTLES, UnitType.SK, CombatKind.FIRE2, 9, null);
        checkCell(charts, ChartKind.BATTLES, UnitType.CV, CombatKind.CHARGE, 5, null);
        checkCell(charts, ChartKind.BATTLES, UnitType.MI, CombatKind.FIRE2, null, null);
        checkCell(charts, ChartKind.BATTLES, UnitType.SA, CombatKind.CLOSE, null, null);
        checkCell(charts, ChartKind.GRAND, UnitType.LI, CombatKind.FIRE2, null, null);
        checkCell(charts, ChartKind.GRAND, UnitType.SK, CombatKind.FIRE2, 9, 1);
        checkCell(charts, ChartKind.GRAND, UnitType.NT, CombatKind.FIRE2, 9, 1);
        checkCell(charts, ChartKind.GRAND, UnitType.AR, CombatKind.FIRE3, null, null);
        checkCell(charts, ChartKind.GRAND, UnitType.SA, CombatKind.FIRE2, 8, null);
        checkCell(charts, ChartKind.GRAND, UnitType.DR, CombatKind.CHARGE, 8, null);
        checkCell(charts, ChartKind.SMALL, UnitType.HL, CombatKind.FIRE2, 9, 1);
        checkCell(charts, ChartKind.SMALL, UnitType.MI, CombatKind.FIRE2, 9, 1);
        checkCell(charts, ChartKind.SMALL, UnitType.DR, CombatKind.FIRE2, 8, 1);
        checkCell(charts, ChartKind.SMALL, UnitType.HU, CombatKind.FIRE2, 9, 1);
        checkCell(charts, ChartKind.SMALL, UnitType.AR, CombatKind.FIRE3, 9, null);
        checkCell(charts, ChartKind.SMALL, UnitType.LI, CombatKind.FIRE2, 9, null);
        checkCell(charts, ChartKind.SMALL, UnitType.CV, CombatKind.CHARGE, 5, null);
        checkCell(charts, ChartKind.SMALL, UnitType.EL, CombatKind.FIRE1, 7, null);
        checkEq(102, charts.battleCells().size(), "real charts: 102 printed cells");
        check(charts.battleCells().keySet().stream().noneMatch(k -> k.kind() == CombatKind.DEFENSIVE),
                "real charts: no Defensive Fire column");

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

        // Units / actions / charge ranges incl. GRAND.
        checkEq(4, charts.requireMovement(UnitType.HU), "real units: HU move 4");
        checkEq(0, charts.requireMovement(UnitType.SA), "real units: SA move 0");
        checkEq(2, charts.requireMovement(UnitType.SK), "real units: SK move 2");
        checkEq(3, charts.requireActionCap("CLOSE", UnitType.MI), "real units: MI Close costs 3");
        checkEq(2, charts.requireActionCap("CLOSE", UnitType.CV), "real units: CV Close costs 2");
        checkEq(1, charts.requireChargeRange(ChartKind.GRAND, UnitType.HL), "real units: GRAND HL charge 1");
        checkEq(2, charts.requireChargeRange(ChartKind.GRAND, UnitType.DR), "real units: GRAND DR charge 2");
        checkEq(2, charts.requireChargeRange(ChartKind.SMALL, UnitType.CV), "real units: SMALL CV charge 2");
        checkEq(3, charts.requireChargeRange(ChartKind.SMALL, UnitType.HU), "real units: SMALL HU charge 3");
        checkEq(1, charts.requireChargeRange(ChartKind.BATTLES, UnitType.CV), "real units: BATTLES CV charge 1");

        // Exactly the 12 SSRs.
        checkEq(java.util.Set.of("BAYONET_DOCTRINE", "FORTIFIED_CITY", "INFANTRY_WITH_PIKES",
                        "INFERIOR_ARTILLERY", "INFERIOR_HORSEMEN", "INFERIOR_INFANTRY",
                        "MATCHLOCK_INFANTRY", "RIGID_ARTILLERY", "ROUGH_TERRAIN_MASTERY",
                        "SUPERIOR_CHARGING_CAVALRY", "SUPERIOR_HORSEMEN", "VOLLEY_FIRE"),
                charts.ssrDefs().keySet(), "real SSRs: exactly the 12 SSRs");

        // Kalisz test scenario setup.
        ScenarioDef kalisz = shipped.scenarios().get(0);
        Side allies = new Side("SWEDISH_ALLIES"), coalition = new Side("COALITION");
        checkEq(ChartKind.BATTLES, kalisz.chart(), "Kalisz: Battles chart");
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
                chart SMALL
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
        elDef.submit(new Command.CloseCombat(unitAt(elDef, "F5", new Side("RED")).id(), h("G5")));
        List<GameEvent> elEvents = elDef.submit(new Command.ResolveDecision(0));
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
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at M5\n", 3);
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
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at M5\n", 3, 3, 3);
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
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at M5\n", 3);
        Leader sub = leaderEntry.state().leaders().stream()
                .filter(l -> l.name().equals("Sub")).findFirst().orElseThrow();
        leaderEntry.submit(new Command.MoveLeader(sub.id(), List.of(h("F5"))));
        check(leaderEntry.state().baggage().get(0).alive(),
                "baggage: enemy leader entering does not capture");
        checkEq(0.0, leaderEntry.state().totalVp(red), "baggage: no VP for leader entry");

        // Capture on close-combat advance into the emptied baggage hex.
        Engine advance = engine("baggage BLUE at G5 vp 1 nationality BLUENAT\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 1 vp 1 nationality BLUENAT at G5\n", 3, 6, 9, 0, 0);
        advance.submit(new Command.CloseCombat(unitAt(advance, "F5", red).id(), h("G5")));
        advance.submit(new Command.ResolveDecision(0)); // Stand, morale 6 fails, dice kill MI
        check(advance.state().baggage().get(0).destroyed(),
                "baggage: captured on close-combat advance");
        checkEq(h("G5"), unitAt(advance, "G5", red).hex(), "baggage: attacker advanced into the hex");
        checkEq(2.0, advance.state().totalVp(red),
                "baggage: advance capture VP adds to elimination VP");

        // Capture by a retreating enemy unit.
        Engine retreat = engine("baggage RED at H5 vp 1 nationality REDNAT\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at G5\n", 3, 6, 0, 0, 0);
        retreat.submit(new Command.CloseCombat(unitAt(retreat, "F5", red).id(), h("G5")));
        retreat.submit(new Command.ResolveDecision(0)); // Stand, morale fails, dice miss
        check(retreat.state().pending() != null, "baggage: retreat destination choice pending");
        resolveOption(retreat, "H5");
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
                chart SMALL
                turns 6
                first RED
                side RED baseCap 4
                side BLUE baseCap 5
                leader RED ExemptSub rating 1 subordinateRating 2 role SUBORDINATE nationality FOREIGN charismatic false foreignLeaderExempt true at F5
                leader RED NatSub rating 1 subordinateRating 2 role SUBORDINATE nationality REDNAT charismatic false at G5
                leader BLUE BlueAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality BLUENAT charismatic false at M9
                unit RED LI mp 4 vp 1 nationality REDNAT at F5
                unit RED MI mp 2 vp 1 nationality REDNAT at G5
                unit RED CV mp 3 vp 1 nationality OTHER at H5
                unit BLUE MI mp 2 vp 1 nationality BLUENAT at M5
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
                chart SMALL
                turns 1
                first RED
                side RED baseCap 4
                side BLUE baseCap 5
                leader RED RedAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality REDNAT charismatic false at A1
                leader BLUE BlueAC rating 2 subordinateRating 1 role ARMY_COMMANDER nationality BLUENAT charismatic false at G5
                unit RED LI mp 4 vp 1 nationality REDNAT at F5
                unit BLUE MI mp 1 vp 1 nationality BLUENAT at G5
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
        // Dice 9,5,0 kill the 1-MP MI; natural 5 + casualty roll 1 kill BlueAC.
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
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0);
        checkEq(-1, lastDice(russian.submit(new Command.Fire(
                        unitAt(russian, "F5", red).id(), h("G5")))).totalDrm(),
                "nationality SSR: Russian LI gets Pikes DRM");
        Engine saxon = engine("ssr RED INFANTRY_WITH_PIKES nationality=RUSSIA\n"
                + "unit RED LI mp 4 vp 1 nationality SAXONY at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0);
        checkEq(0, lastDice(saxon.submit(new Command.Fire(
                        unitAt(saxon, "F5", red).id(), h("G5")))).totalDrm(),
                "nationality SSR: Saxon LI on the same side gets no Pikes DRM");
        Engine unscoped = engine("ssr RED INFANTRY_WITH_PIKES\n"
                + "unit RED LI mp 4 vp 1 nationality SAXONY at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at G5\n", 3, 0, 0, 0);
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
                + "unit BLUE MI mp 4 vp 1 nationality RUSSIA at G5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> fortRussian.submit(new Command.CloseCombat(
                        unitAt(fortRussian, "F5", red).id(), h("G5"))),
                "nationality SSR: Fortified City applies to Russian occupants");
        Engine fortSaxon = engine("terrain G5 TOWN\nssr BLUE FORTIFIED_CITY nationality=RUSSIA\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 4 vp 1 nationality SAXONY at G5\n", 3);
        fortSaxon.submit(new Command.CloseCombat(unitAt(fortSaxon, "F5", red).id(), h("G5")));
        check(fortSaxon.state().pending() != null,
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
        checkEq(1, shipped.scenarios().size(), "shipped: 1 scenario (Kalisz)");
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
                "ambush-achieved RED types=MI throughTurn 0\n",
                "ambush-achieved RED types=MI\n",
                "ambush-achieved RED types=XX throughTurn 1\n",
                "ssr RED terrains=WOODS\n",
                "ssr RED ROUGH_TERRAIN_MASTERY terrains=WOODS terrains=SWAMP\n",
                "ssr RED ROUGH_TERRAIN_MASTERY terrains=FOO\n",
                "victory RED escaped-at-least 0\n",
                "victory RED escaped-at-least 2 including-type XX\n",
                "victory RED escaped-at-least 2 foo MI\n",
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
                ambush-achieved RED types=MI,NT throughTurn 1
                ssr RED ROUGH_TERRAIN_MASTERY types=HU terrains=WOODS,SWAMP
                victory-all RED escaped-at-least 2 including-type MI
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
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n", 3, 6, 0, 0, 0);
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
                + "unit BLUE MI mp 4 vp 1 nationality BLUENAT at H5\n"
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
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(3, townNotFort.previewCombat(unitAt(townNotFort, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).diceCount(),
                "fortified-city: other Town hexes do not count");
        townNotFort.submit(new Command.CloseCombat(unitAt(townNotFort, "F5", red).id(), h("G5")));
        check(townNotFort.state().pending() != null,
                "fortified-city: Close Combat into a non-fortified Town is allowed");
        Engine fortNoStack = engine("terrain G5 FORT\nfortified-city G5\nssr BLUE FORTIFIED_CITY\n"
                + "unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(1, fortNoStack.previewCombat(unitAt(fortNoStack, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).diceCount(),
                "fortified-city: hex property and SSR assignment do not stack -2 twice");

        // ---- SSR terrains= scope replaces definition terrain list
        Engine roughWoods = engine("terrain F5 WOODS\nssr RED ROUGH_TERRAIN_MASTERY types=HU terrains=WOODS,SWAMP\n"
                + "unit RED HU mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(4, roughWoods.previewCombat(unitAt(roughWoods, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).diceCount(),
                "SSR terrains=: listed terrain grants the bonus");
        Engine roughTownScoped = engine("terrain F5 TOWN\nssr RED ROUGH_TERRAIN_MASTERY types=HU terrains=WOODS,SWAMP\n"
                + "unit RED HU mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(3, roughTownScoped.previewCombat(unitAt(roughTownScoped, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).diceCount(),
                "SSR terrains=: unlisted Town grants no bonus (scoped Hussars)");
        Engine roughTownUnscoped = engine("terrain F5 TOWN\nssr RED ROUGH_TERRAIN_MASTERY types=HU\n"
                + "unit RED HU mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", 3);
        checkEq(4, roughTownUnscoped.previewCombat(unitAt(roughTownUnscoped, "F5", red).id(),
                        CombatKind.FIRE1, h("G5")).diceCount(),
                "SSR terrains=: unscoped assignment keeps definition terrains (unscoped form)");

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
                + "unit BLUE MI mp 3 vp 1 nationality BLUENAT at E5\n", 3);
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
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at H5\n", 3, 6, 0, 0, 0);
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
                + "unit RED MI mp 2 vp 1 nationality REDNAT at H5\n"
                + "victory RED vp-at-least 1\n", 3);
        endTurn(vpGroupWin);
        checkEq(red, vpGroupWin.state().winner(),
                "vphex-group: group VP counts toward vp-at-least victory");

        // ---- exit-hex escape + escaped-at-least
        Engine escape = engine("exit-hex RED F5\n"
                + "unit RED MI mp 2 vp 1 nationality REDNAT at F5\n"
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
                + "unit RED MI mp 2 vp 1 nationality REDNAT at E5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> escapeWrongHex.submit(new Command.EscapeUnit(
                        unitAt(escapeWrongHex, "E5", red).id())),
                "escape: unit not on an exit hex cannot escape");
        Engine escapeImmobile = engine("exit-hex RED F5\nimmobile RED MI throughTurn 2\n"
                + "unit RED MI mp 2 vp 1 nationality REDNAT at F5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> escapeImmobile.submit(new Command.EscapeUnit(
                        unitAt(escapeImmobile, "F5", red).id())),
                "escape: immobile unit cannot escape");
        Engine escapeSa = engine("exit-hex RED F5\n"
                + "unit RED SA mp 2 vp 1 nationality REDNAT at F5\n", 3);
        checkThrows(Exceptions.IllegalCommandException.class,
                () -> escapeSa.submit(new Command.EscapeUnit(unitAt(escapeSa, "F5", red).id())),
                "escape: movement-allowance-0 unit cannot escape");
        Engine escapeRigid = engine("exit-hex RED F5\nssr RED RIGID_ARTILLERY\n"
                + "unit RED AR mp 2 vp 1 nationality REDNAT at F5\n", 3);
        int rigidCapBefore = escapeRigid.state().capAvailable();
        escapeRigid.submit(new Command.EscapeUnit(unitAt(escapeRigid, "F5", red).id()));
        checkEq(rigidCapBefore - 2, escapeRigid.state().capAvailable(),
                "escape: Move CAP cost includes MOVE_CAP_COST SSR (Rigid Artillery 2)");
        Engine escapeNoAmbush = engine("exit-hex RED F5\nterrain G5 WOODS\n"
                + "unit RED MI mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 2 vp 1 nationality BLUENAT at G5\n", 3);
        escapeNoAmbush.submit(new Command.EscapeUnit(unitAt(escapeNoAmbush, "F5", red).id()));
        check(escapeNoAmbush.state().pending() == null,
                "escape: exit step triggers no ambush");
        Engine escapeWin = engine("exit-hex RED F5\n"
                + "unit RED MI mp 2 vp 1 nationality REDNAT at F5\n"
                + "unit RED NT mp 2 vp 1 nationality REDNAT at E5\n"
                + "victory-all RED vp-at-least 0\n"
                + "victory-all RED escaped-at-least 2 including-type MI\n", 3, 3, 3);
        escapeWin.submit(new Command.EscapeUnit(unitAt(escapeWin, "F5", red).id()));
        escapeWin.submit(new Command.MoveUnit(unitAt(escapeWin, "E5", red).id(), List.of(h("F5"))));
        endTurn(escapeWin); // BLUE turn; only 1 escaped, no victory yet
        check(escapeWin.state().phase() != GameState.Phase.GAME_OVER,
                "escaped-at-least: one escape does not meet the AND group");
        endTurn(escapeWin); // turn 2 RED (seize declined)
        escapeWin.submit(new Command.EscapeUnit(unitAt(escapeWin, "F5", red).id()));
        endTurn(escapeWin);
        checkEq(red, escapeWin.state().winner(),
                "escaped-at-least: 2 escaped including an MI wins via victory-all");
        Engine escapeWrongType = engine("exit-hex RED F5\n"
                + "unit RED NT mp 2 vp 1 nationality REDNAT at F5\n"
                + "victory-all RED vp-at-least 0\n"
                + "victory-all RED escaped-at-least 1 including-type MI\n", 3, 3);
        escapeWrongType.submit(new Command.EscapeUnit(unitAt(escapeWrongType, "F5", red).id()));
        endTurn(escapeWrongType);
        check(escapeWrongType.state().phase() != GameState.Phase.GAME_OVER,
                "escaped-at-least: including-type not satisfied by another type");
        Engine escapeNotEliminated = engine("exit-hex RED F5\n"
                + "unit RED MI mp 2 vp 1 nationality REDNAT at F5\n"
                + "victory BLUE eliminate-all-units RED\n", 3, 3);
        escapeNotEliminated.submit(new Command.EscapeUnit(
                unitAt(escapeNotEliminated, "F5", red).id()));
        endTurn(escapeNotEliminated);
        check(escapeNotEliminated.state().phase() != GameState.Phase.GAME_OVER,
                "escape: escaped unit does not satisfy eliminate-all-units");

        // ---- ambush-achieved: eligibility + automatic success, scoped, expiring
        Engine achieved = engine("terrain G5 WOODS\nambush-achieved BLUE types=MI,NT throughTurn 1\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit RED CV mp 3 vp 1 nationality REDNAT at E5\n"
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at G5\n",
                3, 9, 0, 0); // CAP, then close dice; a D6 roll of 9 would be invalid
        achieved.submit(new Command.MoveUnit(unitAt(achieved, "F5", red).id(), List.of(h("F6"))));
        check(achieved.state().pending() != null,
                "ambush-achieved: Militia is an eligible ambusher on turn 1");
        List<GameEvent> achievedEvents = achieved.submit(new Command.ResolveDecision(0));
        checkEq(2, unitAt(achieved, "F6", red).mp(),
                "ambush-achieved: automatic success, close dice hit the mover");
        check(achievedEvents.stream().anyMatch(e -> e instanceof GameEvent.AmbushAttempt a
                        && a.die() == 0 && a.outcome().contains("achieved")),
                "ambush-achieved: event records no die roll (die 0)");
        achieved.submit(new Command.MoveUnit(unitAt(achieved, "E5", red).id(), List.of(h("F5"))));
        check(achieved.state().pending() == null,
                "ambush-achieved: once-per-unit-per-turn limit still applies");
        Engine achievedExpired = engine("terrain G5 WOODS\nambush-achieved BLUE types=MI,NT throughTurn 1\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE MI mp 2 vp 1 nationality BLUENAT at G5\n", 3, 3, 3);
        endTurn(achievedExpired); // BLUE turn 1
        endTurn(achievedExpired); // turn 2 RED (seize declined)
        achievedExpired.submit(new Command.MoveUnit(unitAt(achievedExpired, "F5", red).id(),
                List.of(h("F6"))));
        check(achievedExpired.state().pending() == null,
                "ambush-achieved: expired after throughTurn (Militia cannot ambush)");
        Engine achievedScoped = engine("terrain G5 WOODS\nambush-achieved BLUE types=NT throughTurn 1\n"
                + "unit RED DR mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE SK mp 2 vp 1 nationality BLUENAT at G5\n", 3, 6);
        achievedScoped.submit(new Command.MoveUnit(unitAt(achievedScoped, "F5", red).id(),
                List.of(h("F6"))));
        achievedScoped.submit(new Command.ResolveDecision(0)); // normal roll 6: fumble
        checkEq(1, unitAt(achievedScoped, "G5", blue).mp(),
                "ambush-achieved: non-matching type still rolls (6 loses 1 MP)");

        // ---- shipped scenario validates clean
        DataLoader.LoadedData shipped = DataLoader.loadAll(dataDir);
        checkEq(1, shipped.scenarios().size(), "shipped: 1 scenario (Kalisz)");
        check(shipped.scenarios().stream().noneMatch(ScenarioDef::provisional),
                "shipped: no scenario is provisional");
        DataLoader.ValidationReport report = DataLoader.validate(dataDir);
        check(report.errors().isEmpty() && report.warnings().isEmpty(),
                "shipped: validate clean (0 errors, 0 warnings): " + report);
    }

    /**
     * Desktop category flow: Action.category() derivation (skirmish split by
     * order) and category display names. Desktop classes are package-private,
     * hence reflection. (This replaced the old per-destination button label
     * tests when the side panel switched to category buttons + map clicks.)
     */
    @SuppressWarnings({"unchecked", "rawtypes"})

    private static Engine engineOpt(String extra, OptionalRules rules, int... dice) {
        return new Engine(scenario(extra), syntheticCharts(), new ScriptedDice(dice), rules);
    }

    private static void optionalRulesTests() {
        Side red = new Side("RED"), blue = new Side("BLUE");
        OptionalRules nat = new OptionalRules(true, false, false, false);
        checkEq(OptionalRules.ALL, OptionalRules.decode(OptionalRules.ALL.encode()),
                "optional rules encode/decode round-trip");
        checkEq(OptionalRules.NONE, OptionalRules.decode("none"), "optional rules decode none");
        check(new OptionalRules(false, false, true, false).combatAtR1(),
                "randomized R1 implies Combat at R1");

        // Bayonet Doctrine +1 die Close; off by default.
        String brit = "unit RED LI mp 4 vp 1 nationality BRITAIN at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n";
        Engine eNat = engineOpt(brit, nat, 5);
        checkEq(4, eNat.previewCombat(unitAt(eNat, "F5", red).id(), CombatKind.CLOSE, h("G5")).diceCount(),
                "nationality: British Bayonet Doctrine +1 die Close");
        Engine eOff = engine(brit, 5);
        checkEq(3, eOff.previewCombat(unitAt(eOff, "F5", red).id(), CombatKind.CLOSE, h("G5")).diceCount(),
                "nationality off by default: no Bayonet die");
        // Spain exception removes it.
        Engine eExc = engineOpt("optional-exception SPAIN BAYONET_DOCTRINE\n"
                + "unit RED LI mp 4 vp 1 nationality SPAIN at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", nat, 5);
        checkEq(3, eExc.previewCombat(unitAt(eExc, "F5", red).id(), CombatKind.CLOSE, h("G5")).diceCount(),
                "nationality: scenario exception removes Spanish Bayonet Doctrine");

        // Ga Pa: +1 die Close/Charge, Close costs 2 CAP.
        Engine eSwe = engineOpt("unit RED LI mp 4 vp 1 nationality SWEDEN at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", nat, 5);
        Unit swe = unitAt(eSwe, "F5", red);
        checkEq(4, eSwe.previewCombat(swe.id(), CombatKind.CLOSE, h("G5")).diceCount(),
                "nationality: Ga Pa +1 die Close");
        checkEq(2, eSwe.capCost(new Command.CloseCombat(swe.id(), h("G5"))),
                "nationality: Ga Pa Close costs 2 CAP");

        // France Improved Bayonet date gate.
        String fr = "unit RED LI mp 4 vp 1 nationality FRANCE at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n";
        Engine eFrPre = engineOpt("date 1693-07-29\n" + fr, nat, 5);
        Unit frPre = unitAt(eFrPre, "F5", red);
        checkEq(3, eFrPre.previewCombat(frPre.id(), CombatKind.CLOSE, h("G5")).diceCount(),
                "nationality: France before 1693 no bayonet die");
        checkEq(3, eFrPre.capCost(new Command.CloseCombat(frPre.id(), h("G5"))),
                "nationality: France before 1693 Close costs 3 CAP");
        Engine eFrPost = engineOpt("date 1693-10-04\n" + fr, nat, 5);
        Unit frPost = unitAt(eFrPost, "F5", red);
        checkEq(4, eFrPost.previewCombat(frPost.id(), CombatKind.CLOSE, h("G5")).diceCount(),
                "nationality: France from 1693 +1 die Close");
        checkEq(2, eFrPost.capCost(new Command.CloseCombat(frPost.id(), h("G5"))),
                "nationality: France from 1693 Close costs 2 CAP");

        // French Limited Formation: charging Horsemen -1 die.
        Engine eLim = engineOpt("unit RED CV mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality FRANCE at G5\n", nat, 5);
        checkEq(2, eLim.previewCombat(unitAt(eLim, "F5", red).id(), CombatKind.CHARGE, h("G5")).diceCount(),
                "nationality: French Limited Formation -1 die vs charge");

        // Tenacity: British LI destroyed, D6=1 remains at 1 MP.
        Engine eTen = engineOpt("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 1 vp 1 nationality BRITAIN at H5\n", nat, 5, 9, 1, 1, 1);
        eTen.submit(new Command.Fire(unitAt(eTen, "F5", red).id(), h("H5")));
        Unit britLi = unitAt(eTen, "H5", blue);
        check(britLi.alive() && britLi.mp() == 1, "nationality: Tenacity keeps LI at 1 MP on D6=1");

        // Dragoon Fire: Russian DR uses LI row at R1 (custom cells).
        ChartData charts = syntheticCharts();
        charts.putBattleCell(ChartKind.SMALL, UnitType.LI, CombatKind.FIRE1,
                new ChartData.BattleCell(7, 5, null));
        charts.putBattleCell(ChartKind.SMALL, UnitType.DR, CombatKind.FIRE1,
                new ChartData.BattleCell(7, 2, null));
        Engine eDr = new Engine(scenario("unit RED DR mp 4 vp 1 nationality RUSSIA at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n"),
                charts, new ScriptedDice(5), nat);
        checkEq(5, eDr.previewCombat(unitAt(eDr, "F5", red).id(), CombatKind.FIRE1, h("G5")).diceCount(),
                "nationality: Russian Dragoon Fire uses LI row");

        // Highland Tactics vs Volley.
        Engine eVol = engineOpt("ssr RED VOLLEY_FIRE\n"
                + "unit RED LI mp 3 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE HL mp 4 vp 1 nationality JACOBITE at G5\n", nat, 5);
        checkEq(3, eVol.previewCombat(unitAt(eVol, "F5", red).id(), CombatKind.FIRE1, h("G5")).diceCount(),
                "nationality: Volley bonus lost vs Jacobite Highlanders");

        // Charismatic Leadership: +2 morale with leader stacked.
        Engine eChar = engineOpt("leader RED RedSub rating 1 subordinateRating 1 role SUBORDINATE nationality JACOBITE charismatic false at F5\n"
                + "unit RED HL mp 2 vp 1 nationality JACOBITE at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", nat, 5);
        Unit hl = unitAt(eChar, "F5", red);
        check(eChar.moralePassProbability(hl, null, h("G5"), 0) > 0.6,
                "nationality: Charismatic Leadership raises HL morale");

        // Highland Move: 4 CAP, all Highlanders 1 hex.
        Engine eHm = engineOpt("unit RED HL mp 4 vp 1 nationality JACOBITE at F5\n"
                + "unit RED HL mp 4 vp 1 nationality JACOBITE at D5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", nat, 5);
        check(eHm.legalCommands().stream().anyMatch(c -> c instanceof Command.HighlandMove),
                "nationality: Highland Move enumerated in legalCommands");
        int capBefore = eHm.state().capAvailable();
        Unit hl1 = unitAt(eHm, "F5", red), hl2 = unitAt(eHm, "D5", red);
        eHm.submit(new Command.HighlandMove(List.of(hl1.id() + ":F6", hl2.id() + ":D6")));
        checkEq(capBefore - 4, eHm.state().capAvailable(), "nationality: Highland Move costs 4 CAP");
        check(hl1.hex().equals(h("F6")) && hl2.hex().equals(h("D6"))
                && hl1.actedThisTurn() && hl2.actedThisTurn(),
                "nationality: Highland Move moves all listed Highlanders 1 hex");

        // Turkish Horsemen Withdrawal -2: DR withdraw die 5 -> 3 passes
        // at 4 MP (without the rule 5 > 4 would fail and stand).
        Engine eAus = engineOpt("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE DR mp 4 vp 1 nationality TURKEY at G5\n", nat, 5, 5);
        eAus.submit(new Command.Fire(unitAt(eAus, "F5", red).id(), h("G5")));
        resolveOption(eAus, "Withdraw");
        if (eAus.state().pending() != null) eAus.submit(new Command.ResolveDecision(0));
        check(eAus.state().aliveUnitsAt(h("G5")).stream()
                        .noneMatch(u -> u.side().equals(blue)),
                "nationality: Turkish withdrawal DRM helps DR withdraw");

        // Russian Hussars auto-retreat vs Infantry Close Combat.
        Engine eHu = engineOpt("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE HU mp 4 vp 1 nationality RUSSIA at G5\n", nat, 5);
        eHu.submit(new Command.CloseCombat(unitAt(eHu, "F5", red).id(), h("G5")));
        if (eHu.state().pending() != null) eHu.submit(new Command.ResolveDecision(0));
        check(eHu.state().aliveUnitsAt(h("G5")).stream()
                        .noneMatch(u -> u.side().equals(blue)),
                "nationality: Russian Hussars auto-retreat from Infantry Close Combat");

        // Spanish Unwieldy Cavalry: failed morale = 1 hit on charge.
        Engine eUnw = engineOpt("unit RED CV mp 3 vp 1 nationality SPAIN at E5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n", nat, 5, 6, 1, 1, 1, 1, 1, 1, 1, 1, 1);
        Unit cv = unitAt(eUnw, "E5", red);
        eUnw.submit(new Command.Charge(cv.id(), h("G5"), List.of(h("F5"))));
        checkEq(2, cv.mp(), "nationality: Unwieldy Cavalry takes hit on failed morale");

        // Turkish Fierce Charge: +1 die, hit when defender passes morale.
        Engine eFierce = engineOpt("unit RED LI mp 4 vp 1 nationality TURKEY at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n",
                nat, 5, 1, 1, 1, 1, 1, 1, 1, 1);
        Unit turk = unitAt(eFierce, "F5", red);
        checkEq(4, eFierce.previewCombat(turk.id(), CombatKind.CLOSE, h("G5")).diceCount(),
                "nationality: Fierce Charge +1 die Close");
        eFierce.submit(new Command.CloseCombat(turk.id(), h("G5")));
        resolveOption(eFierce, "Stand");
        checkEq(3, turk.mp(), "nationality: Fierce hit when opponent passes morale");

        // Combat at R1: defender chooses second, +1 DRM return fire.
        OptionalRules r1 = new OptionalRules(false, true, false, false);
        Engine eR1 = engineOpt("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n",
                r1, 5, 9, 1, 1, 6, 1, 1);
        Unit atk = unitAt(eR1, "F5", red);
        eR1.submit(new Command.Fire(atk.id(), h("G5")));
        check(pendingHasOption(eR1, "Fire second"), "Combat at R1: inactive chooses order");
        resolveOption(eR1, "Fire second");
        checkEq(3, atk.mp(), "Combat at R1: second fire at +1 DRM hits (6+1>=7)");

        // Combat at R1 suppression: first firer 2 hits, no return.
        Engine eSup = engineOpt("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n",
                r1, 5, 9, 9, 1);
        Unit atk2 = unitAt(eSup, "F5", red);
        eSup.submit(new Command.Fire(atk2.id(), h("G5")));
        List<GameEvent> supEvents = resolveOption(eSup, "Fire first");
        checkEq(2, atk2.mp(), "Combat at R1: defender first inflicts 2 hits");
        checkEq(1L, supEvents.stream().filter(ev -> ev instanceof GameEvent.DiceRolled).count(),
                "Combat at R1: 2+ hits suppress return fire");

        // NT in Woods firing R1: no return vs LI target.
        Engine eNt = engineOpt("terrain F5 WOODS\n"
                + "unit RED NT mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n",
                r1, 5, 1, 1, 1);
        eNt.submit(new Command.Fire(unitAt(eNt, "F5", red).id(), h("G5")));
        check(eNt.state().pending() == null,
                "Combat at R1: NT in Woods cannot be fired back at by LI");

        // Randomized order: Britain +1 (die 2 = 3) vs Russia -2 (die 6 = 4):
        // defender first.
        Engine eRand = engineOpt("unit RED LI mp 4 vp 1 nationality BRITAIN at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality RUSSIA at G5\n",
                new OptionalRules(false, true, true, false), 5, 2, 6, 9, 9, 1);
        Unit atk3 = unitAt(eRand, "F5", red);
        List<GameEvent> randEvents = eRand.submit(new Command.Fire(atk3.id(), h("G5")));
        check(randEvents.stream().anyMatch(ev -> ev instanceof GameEvent.R1OrderRolled o
                        && o.defenderFirst()),
                "Randomized Combat at R1: modified roll decides order, defender first");
        checkEq(2, atk3.mp(), "Randomized Combat at R1: defender fired first and suppressed");

        // Retreat in R1 Fire Combat (alone): natural 0 retreats.
        Engine eRet = engineOpt("unit RED LI mp 4 vp 1 nationality REDNAT at F5\n"
                + "unit BLUE LI mp 4 vp 1 nationality BLUENAT at G5\n",
                new OptionalRules(false, false, false, true), 5, 0, 1, 1);
        Unit atk4 = unitAt(eRet, "F5", red);
        eRet.submit(new Command.Fire(atk4.id(), h("G5")));
        check(eRet.state().pending() != null, "Retreat in R1: natural 0 offers retreat destination");
        eRet.submit(new Command.ResolveDecision(0));
        check(!atk4.hex().equals(h("F5")), "Retreat in R1: firer retreated 1 hex");
        check(eRet.state().checkInvariants().isEmpty(), "optional rules: invariants hold");
    }

    private static void desktopLabelTests() throws Exception {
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
    }
}
