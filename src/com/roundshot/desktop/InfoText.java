package com.roundshot.desktop;

import com.roundshot.core.BaggageTrain;
import com.roundshot.core.ChartData;
import com.roundshot.core.CombatKind;
import com.roundshot.core.Engine;
import com.roundshot.core.GameState;
import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Leader;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.Side;
import com.roundshot.core.TerrainType;
import com.roundshot.core.Unit;
import com.roundshot.core.UnitClass;
import com.roundshot.core.UnitType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Display information derived from the loaded chart/scenario data
 * ({@link ChartData}, {@link ScenarioDef}) and live {@link GameState}:
 * unit firepower by range, special rules applying to a piece, terrain
 * rules for a hex, and the reference tables. Values are read from the
 * data files at runtime, never copied into string constants, so a chart
 * correction in {@code data/charts/} shows up here automatically.
 *
 * <p>The one deliberate mirror of engine logic is the attacker-side dice
 * count in {@link #firepower}: chart dice (CHART_ROW traits included),
 * the reduced-MP adjustment,
 * Elite +1 at range 1 / Defensive / Close, SSR
 * dice deltas and DRM scoped to this unit, the blue-cell cap and the
 * zero floor — the same attacker-side steps as
 * {@code Engine.previewCombat}, but without a target hex, so terrain
 * Combat In/Out and target-side SSRs (e.g. Fortified City) are excluded
 * and named as such in the UI. The armed-action preview remains the
 * exact engine pipeline for a concrete target.
 */
final class InfoText {
    private InfoText() {}

    // ------------------------------------------------------------- firepower

    /** One combat column for one unit at its current MP. */
    record FirepowerRow(CombatKind kind, String label, boolean possible,
                        int dice, int threshold, int drm, boolean blueCap,
                        List<String> notes) {
        /** Compact cell text, e.g. "4d ≥7", "3d ≥9 -1", "—", "cannot fire". */
        String cellText() {
            if (!possible) return notes.isEmpty() ? "—" : "✕";
            StringBuilder sb = new StringBuilder();
            sb.append(dice).append("d ≥").append(threshold);
            if (drm != 0) sb.append(' ').append(signed(drm));
            if (blueCap) sb.append(" (blue)");
            return sb.toString();
        }

        String tooltip() {
            StringBuilder sb = new StringBuilder("<html><b>").append(label).append("</b>");
            if (!possible) {
                sb.append(notes.isEmpty()
                        ? ": blank battle-table cell — this unit cannot perform this combat."
                        : ": " + String.join("; ", notes));
            } else {
                sb.append(": ").append(dice).append(" dice, each hits on a modified roll of ")
                        .append(threshold).append(" or more (natural 9 always hits, natural 0 never)");
                if (drm != 0) sb.append(", with ").append(signed(drm)).append(" DRM on every die");
                sb.append('.');
                for (String note : notes) sb.append("<br>").append(escapeHtml(note));
                sb.append("<br>Before terrain Combat In/Out and target-side rules;"
                        + " arm the action for the exact preview against a target.");
            }
            return sb.append("</html>").toString();
        }
    }

    private static final CombatKind[] FIREPOWER_KINDS = {
            CombatKind.FIRE1, CombatKind.FIRE2, CombatKind.FIRE3,
            CombatKind.CLOSE, CombatKind.CHARGE};

    static String combatLabel(CombatKind kind) {
        return switch (kind) {
            case FIRE1 -> "Fire R1";
            case FIRE2 -> "Fire R2";
            case FIRE3 -> "Fire R3";
            case CLOSE -> "Close";
            case CHARGE -> "Charge";
            case DEFENSIVE -> "Defensive";
        };
    }

    /**
     * Firepower of {@code unit} in every combat column of the battle
     * table, at the unit's current MP and in its current hex
     * (for FROM_TERRAIN SSR conditions).
     */
    static List<FirepowerRow> firepower(GameState state, Unit unit) {
        List<FirepowerRow> rows = new ArrayList<>();
        for (CombatKind kind : FIREPOWER_KINDS) rows.add(firepowerRow(state, unit, kind));
        return rows;
    }

    private static FirepowerRow firepowerRow(GameState state, Unit unit, CombatKind kind) {
        List<AppliedSsr> applied = appliedSsrs(state, unit);
        // CHART_ROW scenario traits, mirroring Engine.previewCombat: the
        // last matching trait supplies the battle-table row for this kind.
        UnitType cellType = unit.type();
        String chartRowTrait = null;
        for (AppliedSsr a : applied) {
            if (a.def().effectCode().equals("CHART_ROW")
                    && ssrScopeApplies(a, a.def().param(0), unit)
                    && ChartData.SsrDef.kindsMatch(a.def().param(2), kind)) {
                cellType = UnitType.fromCode(a.def().param(1));
                chartRowTrait = prettySsrName(a.def().name());
            }
        }
        ChartData.BattleCell cell = state.charts().battleCellOrNull(cellType, kind);
        String label = combatLabel(kind);
        if (cell == null || cell.threshold() == null || cell.dice() == null) {
            return new FirepowerRow(kind, label, false, 0, 0, 0, false, List.of());
        }
        // NO_FIRE SSR (e.g. Superior Charging Cavalry): fire columns impossible.
        if (kind.isFire()) {
            for (AppliedSsr a : applied) {
                if (a.def().effectCode().equals("NO_FIRE")
                        && ssrScopeApplies(a, a.def().param(0), unit)) {
                    return new FirepowerRow(kind, label, false, 0, 0, 0, false,
                            List.of("Cannot fire at all (" + prettySsrName(a.def().name()) + ")."));
                }
            }
        }
        List<String> notes = new ArrayList<>();
        notes.add("Battle table, " + cellType.code()
                + ": " + cell.dice() + " dice, threshold " + cell.threshold()
                + (cell.maxDice() != null ? ", blue cell (max " + cell.maxDice() + " dice)" : "")
                + ".");
        if (chartRowTrait != null && cellType != unit.type()) {
            notes.add(chartRowTrait + ": " + unit.type().code() + " uses the "
                    + cellType.code() + " battle-table row here.");
        }
        int dice = cell.dice();
        // Reduced-MP adjustment (Engine.previewCombat): MP 1, or Infantry
        // at MP 2, rolls at most 2 dice.
        if (unit.mp() == 1 || (unit.unitClass() == UnitClass.INFANTRY && unit.mp() == 2)) {
            int reduced = Math.min(dice, 2);
            if (reduced != dice) {
                notes.add("Reduced MP (" + unit.mp() + " MP): " + signed(reduced - dice) + " dice.");
                dice = reduced;
            }
        }
        if (unit.type() == UnitType.EL && (kind == CombatKind.FIRE1 || kind == CombatKind.CLOSE)) {
            dice += 1;
            notes.add("Elite Infantry: +1 die at R1/Close (also Defensive Fire).");
        }
        int drm = 0;
        TerrainType ownTerrain = state.terrainAt(unit.hex());
        for (AppliedSsr a : applied) {
            ChartData.SsrDef def = a.def();
            switch (def.effectCode()) {
                case "DICE_DELTA" -> {
                    if (ChartData.SsrDef.kindsMatch(def.param(2), kind)
                            && ssrScopeApplies(a, def.param(1), unit)
                            && conditionsMet(a, unit, ownTerrain)) {
                        dice += def.intParam(0);
                        notes.add(prettySsrName(def.name()) + ": " + signed(def.intParam(0)) + " dice.");
                    }
                }
                case "DICE_DRM" -> {
                    if (ChartData.SsrDef.kindsMatch(def.param(2), kind)
                            && ssrScopeApplies(a, def.param(1), unit)) {
                        drm += def.intParam(0);
                        notes.add(prettySsrName(def.name()) + ": " + signed(def.intParam(0)) + " DRM.");
                    }
                }
                default -> { /* non-dice effects are listed as special rules */ }
            }
        }
        boolean blueCap = cell.maxDice() != null && dice > cell.maxDice();
        if (blueCap) {
            notes.add("Blue battle-table cell caps the pool at " + cell.maxDice() + " dice.");
            dice = cell.maxDice();
        }
        if (dice < 0) dice = 0;
        if (kind == CombatKind.FIRE1) {
            notes.add("Defensive Fire uses this R1 column.");
        }
        if (kind == CombatKind.CHARGE) {
            Integer range = state.charts().chargeRangeOrNull(unit.type());
            if (range != null) notes.add("Charge range " + range + " hex(es).");
            if (unit.unitClass() == UnitClass.HORSEMEN) {
                notes.add("Horsemen charging into Clear terrain: +1 DRM"
                        + " (not counted above; target-dependent, and suppressed"
                        + " by a defender's Infantry with Pikes).");
            }
        }
        return new FirepowerRow(kind, label, true, dice, cell.threshold(), drm,
                cell.maxDice() != null, List.copyOf(notes));
    }

    // ------------------------------------------------------------- SSR model

    /** One active SSR effect line together with its scenario assignment. */
    record AppliedSsr(ScenarioDef.SsrAssignment assignment, ChartData.SsrDef def) {}

    /** Active SSR effect lines assigned to {@code side} in this scenario. */
    static List<AppliedSsr> appliedSsrs(GameState state, Side side) {
        List<AppliedSsr> out = new ArrayList<>();
        for (ScenarioDef.SsrAssignment a : state.scenario().ssrAssignments()) {
            if (!a.side().equals(side) || !a.active()) continue;
            for (ChartData.SsrDef def : state.charts().ssrEffects(a.name())) {
                out.add(new AppliedSsr(a, def));
            }
        }
        return out;
    }

    static List<AppliedSsr> appliedSsrs(GameState state, Unit unit) {
        return appliedSsrs(state, unit.side());
    }

    /**
     * Scope check mirroring the engine: a nationality-scoped assignment
     * applies only to that nationality; an assignment types= scope
     * overrides the effect definition's own scope token.
     */
    static boolean ssrScopeApplies(AppliedSsr effect, String scopeToken, Unit unit) {
        String nationality = effect.assignment().nationality();
        if (nationality != null && !nationality.equals(unit.nationality())) return false;
        if (!effect.assignment().scopeTypes().isEmpty()) {
            return effect.assignment().scopeTypes().contains(unit.type());
        }
        return ChartData.SsrDef.scopeMatches(scopeToken, unit.type());
    }

    /** MP_AT_LEAST / FROM_TERRAIN / ATTACKER conditions (target terrain unknown here). */
    private static boolean conditionsMet(AppliedSsr effect, Unit unit, TerrainType ownTerrain) {
        ChartData.SsrDef def = effect.def();
        for (int i = 3; i < def.params().size(); i++) {
            String cond = def.params().get(i);
            if (cond.startsWith("MP_AT_LEAST_")) {
                if (unit.mp() < Integer.parseInt(cond.substring("MP_AT_LEAST_".length()))) return false;
            } else if (cond.startsWith("FROM_TERRAIN=")) {
                if (!terrainConditionMet(effect, cond.substring("FROM_TERRAIN=".length()), ownTerrain)) {
                    return false;
                }
            } else if (cond.startsWith("ATTACKER=")) {
                if (!ChartData.SsrDef.scopeMatches(
                        cond.substring("ATTACKER=".length()), unit.type())) return false;
            }
            // TARGET_TERRAIN= cannot be judged without a target; the armed
            // preview applies it. No attacker-side DICE_DELTA uses it today.
        }
        return true;
    }

    private static boolean terrainConditionMet(AppliedSsr effect, String terrainList,
                                               TerrainType terrain) {
        if (!effect.assignment().scopeTerrains().isEmpty()) {
            return effect.assignment().scopeTerrains().contains(terrain);
        }
        for (String token : terrainList.split(",")) {
            if (token.equals(terrain.name())) return true;
        }
        return false;
    }

    static String prettySsrName(String name) {
        StringBuilder sb = new StringBuilder();
        for (String word : name.toLowerCase().split("_")) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return sb.toString();
    }

    /** Human summary of one SSR effect line, generated from its parameters. */
    static String ssrEffectSummary(ChartData.SsrDef def) {
        List<String> p = def.params();
        return switch (def.effectCode()) {
            case "DICE_DELTA" -> signed(def.intParam(0)) + " dice for " + scopeText(p.get(1))
                    + " in " + kindsText(p.get(2)) + conditionText(def);
            case "DICE_DRM" -> signed(def.intParam(0)) + " DRM for " + scopeText(p.get(1))
                    + " in " + kindsText(p.get(2));
            case "TARGET_DICE_DELTA" -> signed(def.intParam(0))
                    + " dice for attacks on a hex held by " + scopeText(p.get(1))
                    + " (" + kindsText(p.get(2)) + ")" + conditionText(def);
            case "NO_CLEAR_CHARGE_BONUS" -> "Horsemen charging " + scopeText(p.get(0))
                    + " in Clear terrain get no +1 clear-terrain charge DRM";
            case "NO_FLANK_DIE" -> "no extra flank die against " + scopeText(p.get(0))
                    + " (flank die not implemented yet)";
            case "NO_FIRE" -> scopeText(p.get(0)) + " cannot fire at all (incl. Defensive Fire)";
            case "NO_CLOSE_OR_CHARGE_INTO" -> terrainListText(p.get(0))
                    + " hexes held by this side cannot be targeted by Close Combat or Charge";
            case "MOVE_CAP_COST" -> "Move costs " + p.get(0) + " CAP for " + scopeText(p.get(1));
            case "RETREAT_DESTROYS" -> scopeText(p.get(0))
                    + " forced to Retreat is destroyed instead (still rolls Defensive Fire)";
            case "WITHDRAW_DRM" -> signed(def.intParam(0))
                    + " DRM on withdrawal morale checks for " + scopeText(p.get(1));
            case "CAP_COST_AT_MOST" -> actionText(p.get(0)) + " costs at most "
                    + p.get(1) + " CAP for " + scopeText(p.get(2));
            case "TENACITY" -> scopeText(p.get(0))
                    + " that would be eliminated rolls a D6; on a 1 it remains at 1 MP";
            case "CHART_ROW" -> scopeText(p.get(0)) + " uses the " + p.get(1)
                    + " battle-table row in " + kindsText(p.get(2));
            case "AUTO_RETREAT_FROM_INFANTRY_CLOSE" -> scopeText(p.get(0))
                    + " automatically retreats when targeted by Infantry Close Combat";
            case "UNWIELDY_CHARGE" -> scopeText(p.get(0))
                    + " morale-checks when charging; failure inflicts 1 hit";
            case "HIT_PER_DEFENDER_MORALE_PASS" -> scopeText(p.get(0))
                    + " in Close Combat/Charge: 1 automatic hit on the attacker"
                    + " for each defender morale check passed";
            default -> def.effectCode() + " " + String.join(" ", p);
        };
    }

    private static String conditionText(ChartData.SsrDef def) {
        List<String> parts = new ArrayList<>();
        for (int i = 3; i < def.params().size(); i++) {
            String cond = def.params().get(i);
            if (cond.startsWith("MP_AT_LEAST_")) {
                parts.add("at " + cond.substring("MP_AT_LEAST_".length()) + "+ MP");
            } else if (cond.startsWith("FROM_TERRAIN=")) {
                parts.add("firing from " + terrainListText(cond.substring("FROM_TERRAIN=".length())));
            } else if (cond.startsWith("TARGET_TERRAIN=")) {
                parts.add("target in " + terrainListText(cond.substring("TARGET_TERRAIN=".length())));
            } else if (cond.startsWith("ATTACKER=")) {
                parts.add("attacker: " + scopeText(cond.substring("ATTACKER=".length())));
            } else {
                parts.add(cond);
            }
        }
        return parts.isEmpty() ? "" : " (" + String.join(", ", parts) + ")";
    }

    static String scopeText(String scope) {
        List<String> parts = new ArrayList<>();
        for (String token : scope.split(",")) {
            parts.add(switch (token) {
                case "ALL" -> "all units";
                case "INFANTRY" -> "Infantry (LI/EL/GR)";
                case "LIGHT_FOOTMEN" -> "Light Footmen";
                case "HORSEMEN" -> "Horsemen";
                case "CANNONS" -> "Cannons";
                default -> token;
            });
        }
        return String.join("/", parts);
    }

    static String kindsText(String kinds) {
        List<String> parts = new ArrayList<>();
        for (String token : kinds.split(",")) {
            parts.add(switch (token) {
                case "ALL" -> "all combat";
                case "FIRE" -> "fire (R1-R3)";
                case "FIRE1" -> "fire R1";
                case "FIRE2" -> "fire R2";
                case "FIRE3" -> "fire R3";
                case "CLOSE" -> "Close Combat";
                case "CHARGE" -> "Charge";
                case "DEFENSIVE" -> "Defensive Fire";
                default -> token;
            });
        }
        return String.join(", ", parts);
    }

    private static String actionText(String action) {
        return switch (action) {
            case "MOVE" -> "Move";
            case "FIRE" -> "Fire";
            case "SKIRMISH" -> "Skirmish";
            case "CLOSE" -> "Close Combat";
            case "CHARGE" -> "Charge";
            case "RALLY" -> "Rally";
            case "LEADER_MOVE" -> "Move leader";
            case "AMBUSH" -> "Ambush";
            case "BAGGAGE_MOVE" -> "Move baggage train";
            default -> action;
        };
    }

    static String terrainListText(String list) {
        List<String> parts = new ArrayList<>();
        for (String token : list.split(",")) {
            try {
                parts.add(EventText.terrainName(TerrainType.fromName(token)));
            } catch (IllegalArgumentException e) {
                parts.add(token);
            }
        }
        return String.join("/", parts);
    }

    /** Assignment scope suffix, e.g. " (GR,SK; REBEL only; from Woods/Swamp)". */
    static String assignmentScopeText(ScenarioDef.SsrAssignment a) {
        List<String> parts = new ArrayList<>();
        if (!a.scopeTypes().isEmpty()) {
            List<String> types = new ArrayList<>();
            for (UnitType t : a.scopeTypes()) types.add(t.code());
            types.sort(String::compareTo);
            parts.add(String.join(",", types));
        }
        if (a.nationality() != null) parts.add(a.nationality() + " only");
        if (!a.scopeTerrains().isEmpty()) {
            List<String> terrains = new ArrayList<>();
            for (TerrainType t : a.scopeTerrains()) terrains.add(EventText.terrainName(t));
            terrains.sort(String::compareTo);
            parts.add("terrains " + String.join("/", terrains));
        }
        if (!a.active()) parts.add("inactive in this scenario");
        return parts.isEmpty() ? "" : " (" + String.join("; ", parts) + ")";
    }

    // ------------------------------------------------------------- piece rules

    /**
     * Special rules affecting this unit: scenario SSRs scoped to it (with
     * generated effect summaries), scenario directives naming its
     * side/type, and data-derived traits (movement, charge range, CAP
     * costs). Empty when nothing special applies.
     */
    static List<String> unitSpecialRules(GameState state, Unit unit) {
        List<String> rules = new ArrayList<>();
        // SSRs: group effect lines by SSR name, keep only lines whose scope
        // covers this unit (target-side lines cover it as an occupant).
        Map<String, List<String>> byName = new TreeMap<>();
        for (AppliedSsr a : appliedSsrs(state, unit)) {
            ChartData.SsrDef def = a.def();
            String scopeToken = switch (def.effectCode()) {
                case "DICE_DELTA", "DICE_DRM", "TARGET_DICE_DELTA",
                     "MOVE_CAP_COST", "WITHDRAW_DRM" -> def.param(1);
                case "CAP_COST_AT_MOST" -> def.param(2);
                case "NO_CLOSE_OR_CHARGE_INTO" -> null; // hex rule, handled below
                default -> def.param(0);
            };
            boolean covers = scopeToken == null
                    ? ssrScopeApplies(a, "ALL", unit)
                    : ssrScopeApplies(a, scopeToken, unit);
            if (!covers) continue;
            byName.computeIfAbsent(prettySsrName(def.name()), k -> new ArrayList<>())
                    .add(ssrEffectSummary(def));
        }
        byName.forEach((name, effects) ->
                rules.add(name + ": " + String.join("; ", effects) + "."));

        ScenarioDef scenario = state.scenario();
        for (ScenarioDef.Immobility im : scenario.immobile()) {
            if (im.side().equals(unit.side()) && im.type() == unit.type()) {
                rules.add("Immobile through turn " + im.throughTurn()
                        + (state.turn() <= im.throughTurn() ? " (in effect now)" : " (expired)")
                        + ": may not Move, Skirmish-move or Charge.");
            }
        }
        for (ScenarioDef.IgnoreEntrenchment rule : scenario.ignoreEntrenchment()) {
            if (rule.matches(unit)) rules.add("Ignores the effects of entrenchments.");
        }
        for (ScenarioDef.AmbushAchieved rule : scenario.ambushAchieved()) {
            if (rule.side().equals(unit.side())
                    && (rule.types().isEmpty() || rule.types().contains(unit.type()))) {
                rules.add("Ambush achieved through turn " + rule.throughTurn()
                        + ": eligible ambush attempts succeed automatically.");
            }
        }
        if (scenario.fortifiedCityHexes().contains(unit.hex())) {
            rules.add("In a Fortified City hex: attacks on this hex roll 2 fewer dice;"
                    + " it cannot be targeted by Close Combat or Charge.");
        }
        for (ScenarioDef.ExitHex exit : scenario.exitHexes()) {
            if (exit.side().equals(unit.side())) {
                rules.add("May escape off the map from exit hex " + HexGrid.label(exit.hex())
                        + " as a Move action.");
            }
        }
        if (state.capReductionUnitId() != null && state.capReductionUnitId() == unit.id()) {
            rules.add("CAP reduction active: its next CAP-costing action costs 1 CAP less.");
        }
        // Type traits that are engine rules, named so the firepower table
        // above is not mysterious. Values themselves come from the charts.
        if (unit.type() == UnitType.EL) {
            rules.add("Elite Infantry: +1 die at R1/Close/Defensive Fire, -1 DRM on morale checks.");
        }
        return rules;
    }

    /**
     * Chart CAP cost of an action for a unit with the scenario's SSR/trait
     * overrides applied (MOVE_CAP_COST, then CAP_COST_AT_MOST caps, as in
     * the engine), before any declared CAP reduction. Null when the chart
     * cost is unknown.
     */
    static Integer actionCap(GameState state, String action, Unit unit) {
        Integer cost = state.charts().actionCapOrNull(action, unit.type());
        if (cost == null) return null;
        List<AppliedSsr> applied = appliedSsrs(state, unit);
        if (action.equals("MOVE")) {
            for (AppliedSsr a : applied) {
                if (a.def().effectCode().equals("MOVE_CAP_COST")
                        && ssrScopeApplies(a, a.def().param(1), unit)) {
                    cost = a.def().intParam(0);
                }
            }
        }
        for (AppliedSsr a : applied) {
            if (a.def().effectCode().equals("CAP_COST_AT_MOST")
                    && a.def().param(0).equals(action)
                    && ssrScopeApplies(a, a.def().param(2), unit)) {
                cost = Math.min(cost, a.def().intParam(1));
            }
        }
        return cost;
    }

    /** CAP costs relevant to a unit, from the Actions Table data (+ SSR/trait overrides). */
    static String unitCapCosts(GameState state, Unit unit) {
        List<String> parts = new ArrayList<>();
        Integer move = actionCap(state, "MOVE", unit);
        if (move != null) parts.add("Move " + move);
        addCap(parts, state, "Fire", "FIRE", unit);
        addCap(parts, state, "Skirmish", "SKIRMISH", unit);
        addCap(parts, state, "Close", "CLOSE", unit);
        addCap(parts, state, "Charge", "CHARGE", unit);
        return parts.isEmpty() ? "" : "CAP: " + String.join(" · ", parts);
    }

    private static void addCap(List<String> parts, GameState state, String label,
                               String action, Unit unit) {
        Integer cap = actionCap(state, action, unit);
        if (cap != null) parts.add(label + " " + cap);
    }

    static List<String> leaderSpecialRules(GameState state, Leader leader) {
        List<String> rules = new ArrayList<>();
        if (leader.charismatic()) rules.add("Charismatic: rallies for 0 CAP.");
        if (leader.foreignLeaderExempt()) {
            rules.add("Ignores the foreign leaders rule: benefits apply regardless of unit nationality.");
        }
        Integer limit = state.scenario().leaderMoveLimit(leader.name());
        if (limit != null) {
            rules.add("Scenario rule: may only move " + limit + " hex(es) per Leader Move action.");
        }
        if (leader.isArmyCommander()) {
            rules.add("Army Commander: stores CAP when inactive; seize-initiative roll uses this rating.");
        }
        return rules;
    }

    static List<String> baggageSpecialRules(GameState state, BaggageTrain baggage) {
        List<String> rules = new ArrayList<>();
        Integer cost = state.charts().actionCapOrNull("BAGGAGE_MOVE");
        rules.add("Moves 1 hex for " + (cost == null ? "?" : cost)
                + " CAP; may not enter Swamp or River (Bridge allowed);"
                + " occupies one stacking slot and may never stack with Infantry.");
        rules.add("Worth " + EventText.vp(baggage.vp())
                + " VP to the enemy side whose unit enters its hex.");
        return rules;
    }

    // ------------------------------------------------------------- terrain

    /** One terrain-effect chip: short label plus explanatory tooltip. */
    record TerrainChip(String label, String tooltip) {}

    /**
     * Terrain rules for a hex from the Terrain Effects Chart data, with
     * scenario overrides (terrain-effects, impassable, fortified city,
     * entrenchment facing, hill-to-hill) applied/named.
     */
    static List<TerrainChip> terrainChips(GameState state, Hex hex) {
        TerrainType terrain = state.terrainAt(hex);
        ChartData.TerrainDef def = state.charts().hasTerrain(terrain)
                ? state.charts().terrainDef(terrain) : null;
        ScenarioDef.TerrainEffectOverride override =
                state.scenario().terrainEffectOverrides().get(terrain);
        List<TerrainChip> chips = new ArrayList<>();
        if (def == null) {
            chips.add(new TerrainChip("terrain ?",
                    "No Terrain Effects Chart row loaded for " + terrain + "."));
            return chips;
        }
        String name = EventText.terrainName(terrain);
        if (def.stacking() != null) {
            chips.add(new TerrainChip("Stack " + def.stacking(),
                    "Stacking limit in " + name + ": " + def.stacking()
                            + " unit(s)/baggage (leaders stack without limit)."));
        }
        Boolean stop = override != null && override.stop() != null ? override.stop() : def.stop();
        if (stop != null) {
            chips.add(new TerrainChip(stop ? "Stops move" : "No stop",
                    (stop ? "Entering " + name + " stops movement (red X)."
                            : "Entering " + name + " does not stop movement.")
                            + (override != null && override.stop() != null
                                    ? " Scenario terrain-effects override." : "")
                            + (terrain == TerrainType.ENTRENCHMENT
                                    ? " Entrenchment stops only across its three works hexsides." : "")));
        }
        Boolean blocks = override != null && override.blocksLos() != null
                ? override.blocksLos() : def.blocksLos();
        if (blocks != null) {
            chips.add(new TerrainChip(blocks ? "Blocks LOS" : "LOS clear",
                    (blocks ? name + " blocks line of sight through the hex (black border)."
                            : name + " does not block line of sight.")
                            + (override != null && override.blocksLos() != null
                                    ? " Scenario terrain-effects override." : "")));
        }
        if (def.combatIn() != null || def.combatOut() != null) {
            chips.add(new TerrainChip(
                    "In/Out " + (def.combatIn() == null ? "?" : signed(def.combatIn()))
                            + "/" + (def.combatOut() == null ? "?" : signed(def.combatOut())),
                    "Combat In DRM " + (def.combatIn() == null ? "?" : signed(def.combatIn()))
                            + " applies to R1/Close/Charge/Defensive dice into " + name
                            + "; Combat Out DRM "
                            + (def.combatOut() == null ? "?" : signed(def.combatOut()))
                            + " is netted with Combat In for fire at R2/R3 out of " + name + "."
                            + gateNote(state, terrain)));
        }
        if (def.moraleBonus() != null) {
            chips.add(new TerrainChip("Morale " + signed(def.moraleBonus()),
                    "Morale bonus " + signed(def.moraleBonus())
                            + ": added to the MP a morale check in " + name + " is compared against."
                            + gateNote(state, terrain)));
        }
        if (state.scenario().impassableTerrain().contains(terrain)) {
            chips.add(new TerrainChip("Impassable",
                    "Scenario rule: units may enter and move along " + name
                            + " hexes but may only leave back to the entry side, never cross."));
        }
        if (state.scenario().fortifiedCityHexes().contains(hex)) {
            chips.add(new TerrainChip("Fortified City",
                    "This hex only, whoever occupies it: attacks on it roll 2 fewer dice;"
                            + " it cannot be targeted by Close Combat or Charge."));
        }
        Double vpHex = state.scenario().vpHexes().get(hex);
        if (vpHex != null) {
            chips.add(new TerrainChip("VP " + EventText.vp(vpHex),
                    "VP hex: " + EventText.vp(vpHex) + " VP to the side holding it."));
        }
        for (ScenarioDef.VpHexGroup group : state.scenario().vpHexGroups()) {
            if (terrain == group.terrain()) {
                chips.add(new TerrainChip("Group VP",
                        "Counts toward " + group.side() + " group VP: every " + group.per()
                                + " " + name + " hexes held = " + EventText.vp(group.vp()) + " VP."));
            }
        }
        for (ScenarioDef.ExitHex exit : state.scenario().exitHexes()) {
            if (exit.hex().equals(hex)) {
                chips.add(new TerrainChip("Exit hex",
                        "Exit hex for " + exit.side()
                                + ": a unit here may escape off the map as a Move action."));
            }
        }
        Integer facing = state.scenario().facingAt(hex);
        if (facing != null) {
            chips.add(new TerrainChip("Works " + HexGrid.directionName(facing),
                    "Entrenchment works face " + HexGrid.directionName(facing)
                            + " (protected hexsides " + HexGrid.directionName(facing - 1) + "/"
                            + HexGrid.directionName(facing) + "/"
                            + HexGrid.directionName(facing + 1)
                            + "); effects apply only across those hexsides."));
        }
        return chips;
    }

    private static String gateNote(GameState state, TerrainType terrain) {
        if (terrain == TerrainType.ENTRENCHMENT) {
            return " Applies only across the three works hexsides;"
                    + " Defensive Fire gets no benefit from Entrenchment/Fort.";
        }
        if (terrain == TerrainType.HILL) {
            return state.scenario().hillEffects() == ScenarioDef.HillEffects.ALWAYS
                    ? " Scenario override: hill effects apply always, not only hill-to-hill."
                    : " Hill effects apply hill-to-hill only (unless the scenario says otherwise).";
        }
        return "";
    }

    /** One-line terrain summary for text contexts. */
    static String terrainLine(GameState state, Hex hex) {
        StringBuilder sb = new StringBuilder();
        sb.append(HexGrid.label(hex)).append(' ')
                .append(EventText.terrainName(state.terrainAt(hex)));
        List<String> labels = new ArrayList<>();
        for (TerrainChip chip : terrainChips(state, hex)) labels.add(chip.label());
        if (!labels.isEmpty()) sb.append(": ").append(String.join(" · ", labels));
        return sb.toString();
    }

    // ------------------------------------------------------------- scenario

    static String sideName(Side side) {
        return side.toString().replace('_', ' ');
    }

    /** Brief victory summary for lists, generated from the victory groups. */
    static String victoryBrief(ScenarioDef scenario) {
        List<String> perSide = new ArrayList<>();
        for (Side side : scenario.sides()) {
            List<String> groups = new ArrayList<>();
            for (ScenarioDef.VictoryGroup g : scenario.victoryGroups()) {
                if (!g.side().equals(side)) continue;
                List<String> parts = new ArrayList<>();
                for (ScenarioDef.VictoryCondition c : g.conditions()) parts.add(conditionBrief(c));
                groups.add(String.join(g.all() ? " + " : " / ", parts));
            }
            perSide.add(sideName(side) + ": "
                    + (groups.isEmpty() ? "—" : String.join(" or ", groups)));
        }
        String timeout;
        if (scenario.timeout() instanceof ScenarioDef.TimeoutOutcome.SideWins s) {
            timeout = sideName(s.side()) + " on time";
        } else if (scenario.timeout() instanceof ScenarioDef.TimeoutOutcome.SideWinsIfLeaderAlive c) {
            timeout = sideName(c.side()) + " on time if " + c.leaderName().replace('_', ' ') + " alive";
        } else if (scenario.timeout() instanceof ScenarioDef.TimeoutOutcome.BothLose) {
            timeout = "both lose on time";
        } else {
            timeout = "draw on time";
        }
        return String.join(" · ", perSide) + " · " + timeout;
    }

    private static String conditionBrief(ScenarioDef.VictoryCondition c) {
        if (c instanceof ScenarioDef.VictoryCondition.VpAtLeast v) {
            return EventText.vp(v.vp()) + " VP";
        } else if (c instanceof ScenarioDef.VictoryCondition.EliminateAllUnits e) {
            return "eliminate all " + sideName(e.side());
        } else if (c instanceof ScenarioDef.VictoryCondition.EliminateLeader e) {
            return "eliminate " + e.leaderName().replace('_', ' ');
        } else if (c instanceof ScenarioDef.VictoryCondition.LeaderAlive l) {
            return l.leaderName().replace('_', ' ') + " alive";
        } else if (c instanceof ScenarioDef.VictoryCondition.HoldHex h) {
            return "hold " + HexGrid.label(h.hex());
        } else if (c instanceof ScenarioDef.VictoryCondition.EscapedAtLeast e) {
            return "escape " + e.count() + (e.includingType() == null
                    ? " units" : " incl. " + e.includingType().code());
        }
        return String.valueOf(c);
    }

    /** Starting-setup summary from the scenario specs (not live state). */
    static String setupSummary(ScenarioDef scenario) {
        StringBuilder sb = new StringBuilder();
        for (Side side : scenario.sides()) {
            Map<String, Integer> counts = new TreeMap<>();
            int units = 0;
            for (ScenarioDef.UnitSpec u : scenario.units()) {
                if (!u.side().equals(side)) continue;
                counts.merge(u.type().code(), 1, Integer::sum);
                units++;
            }
            List<String> leaders = new ArrayList<>();
            for (ScenarioDef.LeaderSpec l : scenario.leaders()) {
                if (!l.side().equals(side)) continue;
                leaders.add(l.name() + " " + l.rating()
                        + (l.role() == Leader.Role.ARMY_COMMANDER ? " (AC)" : "")
                        + (l.charismatic() ? " *" : "") + " at " + HexGrid.label(l.hex()));
            }
            long baggage = scenario.baggage().stream().filter(b -> b.side().equals(side)).count();
            sb.append(sideName(side)).append(": ").append(units).append(" units (");
            List<String> countText = new ArrayList<>();
            counts.forEach((type, n) -> countText.add(n + "×" + type));
            sb.append(String.join(", ", countText)).append("), base CAP ")
                    .append(scenario.baseCap().getOrDefault(side, 0));
            if (baggage > 0) sb.append(", ").append(baggage).append(" baggage train(s)");
            sb.append("\n  Leaders: ").append(leaders.isEmpty() ? "none" : String.join("; ", leaders));
            sb.append('\n');
        }
        Map<String, Integer> terrainCounts = new TreeMap<>();
        scenario.terrain().values().forEach(p ->
                terrainCounts.merge(EventText.terrainName(p.type()), 1, Integer::sum));
        List<String> terrainText = new ArrayList<>();
        terrainCounts.forEach((name, n) -> terrainText.add(n + " " + name));
        sb.append("Terrain: ").append(terrainText.isEmpty()
                ? "all Clear" : String.join(", ", terrainText) + ", rest Clear");
        if (!scenario.vpHexes().isEmpty()) {
            List<String> vp = new ArrayList<>();
            scenario.vpHexes().entrySet().stream()
                    .sorted(Comparator.comparing(e -> HexGrid.label(e.getKey())))
                    .forEach(e -> vp.add(HexGrid.label(e.getKey()) + " (" + EventText.vp(e.getValue()) + " VP)"));
            sb.append("\nVP hexes: ").append(String.join(", ", vp));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------- helpers

    static String signed(int v) {
        return v > 0 ? "+" + v : String.valueOf(v);
    }

    static String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    static String unitTypeName(UnitType type) {
        return switch (type) {
            case LI -> "Line Infantry";
            case EL -> "Elite Infantry";
            case GR -> "Green Infantry";
            case SK -> "Skirmisher";
            case DR -> "Dragoon";
            case CV -> "Cavalry";
            case HU -> "Hussar";
            case AR -> "Artillery";
        };
    }

    /** Leader movement allowance text (engine constant + scenario limit). */
    static String leaderMoveText(GameState state, Leader leader) {
        Integer limit = state.scenario().leaderMoveLimit(leader.name());
        int allowance = limit == null ? Engine.LEADER_MOVE_ALLOWANCE
                : Math.min(Engine.LEADER_MOVE_ALLOWANCE, limit);
        Integer cap = state.charts().actionCapOrNull("LEADER_MOVE");
        Integer rally = leader.charismatic() ? 0 : state.charts().actionCapOrNull("RALLY");
        return "Move " + allowance + " hexes (" + (cap == null ? "?" : cap) + " CAP)"
                + " · Rally " + (rally == null ? "?" : rally) + " CAP";
    }
}
