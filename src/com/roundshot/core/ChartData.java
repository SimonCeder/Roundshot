package com.roundshot.core;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * All chart/table data loaded from data/charts/*.txt. A {@code null} value means
 * "unknown" (written "?" in the data, or the row/cell is absent): the engine must
 * refuse to resolve anything needing it instead of guessing.
 */
public final class ChartData {

    /** Terrain Effects Chart row. Any field may be null = unknown. */
    public record TerrainDef(TerrainType type, Integer stacking, Boolean stop, Boolean blocksLos,
                             Integer combatIn, Integer combatOut, Integer moraleBonus) {
        public int requireStacking() { return require(stacking, "stacking limit of " + type); }
        public boolean requireStop() { return require(stop, "stop-movement of " + type); }
        public boolean requireBlocksLos() { return require(blocksLos, "LOS blocking of " + type); }
        public int requireCombatIn() { return require(combatIn, "Combat In of " + type); }
        public int requireCombatOut() { return require(combatOut, "Combat Out of " + type); }
        public int requireMoraleBonus() { return require(moraleBonus, "Morale Bonus of " + type); }
        private static <T> T require(T v, String what) {
            if (v == null) throw new Exceptions.UnknownDataException(
                    "Unknown chart value needed: " + what + " (transcribe the Terrain Effects Chart)");
            return v;
        }
        public boolean isComplete() {
            return stacking != null && stop != null && blocksLos != null
                    && combatIn != null && combatOut != null && moraleBonus != null;
        }
    }

    /** One battle-chart cell. threshold/dice may be null = unknown; maxDice null = no cap. */
    public record BattleCell(Integer threshold, Integer dice, Integer maxDice) {
        public int requireThreshold(UnitType type, CombatKind kind) {
            if (threshold == null) throw new Exceptions.UnknownDataException(
                    "Unknown battle-table threshold: " + type.code() + " " + kind);
            return threshold;
        }
        public int requireDice(UnitType type, CombatKind kind) {
            if (dice == null) throw new Exceptions.UnknownDataException(
                    "Unknown battle-table dice count: " + type.code() + " " + kind);
            return dice;
        }
    }

    /** The single battle table: regular battles, roughly 30,000-100,000 men. */
    public record BattleKey(UnitType type, CombatKind kind) {}

    /**
     * One SSR effect: a named effect code plus string parameters, interpreted by the
     * engine's modifier pipeline. An SSR may have several effect lines (they
     * accumulate in {@link #putSsr}). The full grammar is documented in
     * data/charts/ssr.txt; in short, {@code <scope>} is ALL, a unit class, a type
     * code, or a comma list mixing them, and {@code <kinds>} is ALL or a comma list
     * of FIRE/FIRE1/FIRE2/FIRE3/CLOSE/CHARGE/DEFENSIVE. Effect codes:
     * <ul>
     *   <li>{@code DICE_DELTA <int> <scope> <kinds> [MP_AT_LEAST_<n>] [FROM_TERRAIN=<list>]}
     *       — attacker-side dice added/removed.</li>
     *   <li>{@code DICE_DRM <int> <scope> <kinds>} — attacker-side per-die DRM.</li>
     *   <li>{@code TARGET_DICE_DELTA <int> <scope> <kinds> [TARGET_TERRAIN=<list>]}
     *       — dice for attacks on a hex held by this side.</li>
     *   <li>{@code NO_CLEAR_CHARGE_BONUS <scope>} — no +1 clear-terrain charge DRM
     *       against such units.</li>
     *   <li>{@code NO_FLANK_DIE <scope>} — no extra flank die against such units
     *       (vacuous until flank attacks exist in the engine).</li>
     *   <li>{@code NO_FIRE <scope>} — such units cannot fire at all.</li>
     *   <li>{@code NO_CLOSE_OR_CHARGE_INTO <terrainList>} — such hexes held by this
     *       side cannot be targeted by Close Combat or Charge.</li>
     *   <li>{@code MOVE_CAP_COST <int> <scope>} — Move costs this many CAP instead.</li>
     *   <li>{@code RETREAT_DESTROYS <scope>} — forced Retreat destroys such a unit.</li>
     *   <li>{@code WITHDRAW_DRM <int> <scope>} — withdraw morale DRM.</li>
     *   <li>{@code CAP_COST_AT_MOST <action> <int> <scope>} — action CAP cost cap.</li>
     *   <li>{@code TENACITY <scope>} — D6=1 survives elimination at MP 1.</li>
     *   <li>{@code CHART_ROW <scope> <type> <kinds>} — use another type's chart row.</li>
     *   <li>{@code AUTO_RETREAT_FROM_INFANTRY_CLOSE <scope>} — automatic retreat
     *       from Infantry Close Combat.</li>
     *   <li>{@code UNWIELDY_CHARGE <scope>} — morale check to charge, hit on failure.</li>
     *   <li>{@code HIT_PER_DEFENDER_MORALE_PASS <scope>} — attacker hit per
     *       defender morale pass in Close Combat/Charge.</li>
     * </ul>
     */
    public record SsrDef(String name, String effectCode, java.util.List<String> params) {
        public SsrDef { params = java.util.List.copyOf(params); }
        public int intParam(int i) {
            if (i >= params.size()) throw new Exceptions.UnknownDataException(
                    "SSR " + name + " (" + effectCode + ") is missing parameter " + i);
            try { return Integer.parseInt(params.get(i)); }
            catch (NumberFormatException e) {
                throw new Exceptions.UnknownDataException("SSR " + name + " parameter is not an integer: " + params.get(i));
            }
        }
        public String param(int i) {
            if (i >= params.size()) throw new Exceptions.UnknownDataException(
                    "SSR " + name + " (" + effectCode + ") is missing parameter " + i);
            return params.get(i);
        }
        public boolean hasParam(String p) { return params.contains(p); }

        /** Does a scope token (ALL / class / type code / comma list) cover this type? */
        public static boolean scopeMatches(String scope, UnitType type) {
            for (String token : scope.split(",")) {
                if (token.equals("MI")) token = "GR"; // old code alias
                if (token.equals("ALL") || token.equals(type.code())
                        || token.equals(type.unitClass().name())) return true;
            }
            return false;
        }

        /** Does a kinds token (ALL / FIRE / comma list of CombatKind names) cover this kind? */
        public static boolean kindsMatch(String kinds, CombatKind kind) {
            for (String token : kinds.split(",")) {
                if (token.equals("ALL") || token.equals(kind.name())) return true;
                if (token.equals("FIRE") && kind.isFire()) return true;
            }
            return false;
        }
    }

    private final Map<TerrainType, TerrainDef> terrain = new EnumMap<>(TerrainType.class);
    private final Map<UnitType, Integer> movement = new EnumMap<>(UnitType.class);
    private final Map<UnitType, UnitClass> unitClasses = new EnumMap<>(UnitType.class);
    private final Map<String, Integer> actionCap = new HashMap<>();
    private final Map<String, Map<UnitType, Integer>> actionCapByType = new HashMap<>();
    private final Map<UnitType, Integer> chargeRange = new EnumMap<>(UnitType.class);
    private final Map<BattleKey, BattleCell> battle = new HashMap<>();
    private final Map<String, java.util.List<SsrDef>> ssr = new HashMap<>();

    // --- builders used by the parser (and by tests building synthetic charts) ---
    public void putTerrain(TerrainDef def) { terrain.put(def.type(), def); }
    public void putMovement(UnitType type, Integer move) { movement.put(type, move); }
    public void putUnitClass(UnitType type, UnitClass cls) { unitClasses.put(type, cls); }
    public void putActionCap(String action, Integer cap) { actionCap.put(action, cap); }
    /** Per-unit-type CAP override, e.g. Close Combat costs 3 for GR/LI/EL, 2 otherwise. */
    public void putActionCapForType(String action, UnitType type, Integer cap) {
        actionCapByType.computeIfAbsent(action, k -> new EnumMap<>(UnitType.class)).put(type, cap);
    }
    public void putChargeRange(UnitType type, Integer range) {
        chargeRange.put(type, range);
    }
    public void putBattleCell(UnitType type, CombatKind kind, BattleCell cell) {
        battle.put(new BattleKey(type, kind), cell);
    }
    /** Adds one effect line; several lines for the same SSR name accumulate. */
    public void putSsr(SsrDef def) {
        ssr.computeIfAbsent(def.name(), k -> new java.util.ArrayList<>()).add(def);
    }

    // --- lookups; null means unknown/absent ---
    public TerrainDef terrainDef(TerrainType type) {
        TerrainDef def = terrain.get(type);
        if (def == null) throw new Exceptions.UnknownDataException("No terrain row in data for " + type);
        return def;
    }
    public boolean hasTerrain(TerrainType type) { return terrain.containsKey(type); }
    public Map<TerrainType, TerrainDef> terrainDefs() { return Map.copyOf(terrain); }

    public Integer movementOrNull(UnitType type) { return movement.get(type); }
    public int requireMovement(UnitType type) {
        Integer m = movement.get(type);
        if (m == null) throw new Exceptions.UnknownDataException("Unknown movement allowance for " + type.code());
        return m;
    }
    public UnitClass declaredClassOrNull(UnitType type) { return unitClasses.get(type); }

    public Integer actionCapOrNull(String action) { return actionCap.get(action); }
    public Integer actionCapOrNull(String action, UnitType type) {
        Map<UnitType, Integer> byType = actionCapByType.get(action);
        if (byType != null && byType.containsKey(type)) return byType.get(type);
        return actionCap.get(action);
    }
    public int requireActionCap(String action) {
        Integer c = actionCap.get(action);
        if (c == null) throw new Exceptions.UnknownDataException("Unknown CAP cost for action " + action);
        return c;
    }
    public int requireActionCap(String action, UnitType type) {
        Integer c = actionCapOrNull(action, type);
        if (c == null) throw new Exceptions.UnknownDataException(
                "Unknown CAP cost for action " + action + " by " + type.code());
        return c;
    }
    public Map<String, Map<UnitType, Integer>> actionCapOverrides() { return Map.copyOf(actionCapByType); }
    public Map<String, Integer> actionCaps() { return Map.copyOf(actionCap); }

    public Integer chargeRangeOrNull(UnitType type) {
        return chargeRange.get(type);
    }
    public int requireChargeRange(UnitType type) {
        Integer r = chargeRangeOrNull(type);
        if (r == null) throw new Exceptions.UnknownDataException(
                "Unknown charge range: " + type.code());
        return r;
    }

    public BattleCell battleCellOrNull(UnitType type, CombatKind kind) {
        return battle.get(new BattleKey(type, kind));
    }
    public BattleCell requireBattleCell(UnitType type, CombatKind kind) {
        BattleCell cell = battleCellOrNull(type, kind);
        if (cell == null) throw new Exceptions.UnknownDataException(
                "Missing battle-table cell: " + type.code() + " " + kind);
        return cell;
    }
    public Map<BattleKey, BattleCell> battleCells() { return Map.copyOf(battle); }

    public boolean hasSsr(String name) { return ssr.containsKey(name); }
    /** All effect lines for an SSR; empty if the SSR is undefined. */
    public java.util.List<SsrDef> ssrEffects(String name) {
        return java.util.List.copyOf(ssr.getOrDefault(name, java.util.List.of()));
    }
    public Map<String, java.util.List<SsrDef>> ssrDefs() { return Map.copyOf(ssr); }

    /** Counts of unknown/absent values, for the validate report. */
    public int unknownTerrainValues() {
        int n = 0;
        for (TerrainType t : TerrainType.values()) {
            TerrainDef d = terrain.get(t);
            if (d == null) { n += 6; continue; }
            if (d.stacking() == null) n++;
            if (d.stop() == null) n++;
            if (d.blocksLos() == null) n++;
            if (d.combatIn() == null) n++;
            if (d.combatOut() == null) n++;
            if (d.moraleBonus() == null) n++;
        }
        return n;
    }

    /**
     * Battle-chart cells present in the data but with unknown ("?") values.
     * An absent cell is a blank printed cell (the unit cannot perform that
     * combat; Defensive Fire has no column and uses FIRE1), not missing data.
     */
    public int missingBattleCells() {
        int n = 0;
        for (BattleCell c : battle.values()) if (c.threshold() == null || c.dice() == null) n++;
        return n;
    }

    @Override public boolean equals(Object o) { return o instanceof ChartData other && terrain.equals(other.terrain) && battle.equals(other.battle); }
    @Override public int hashCode() { return Objects.hash(terrain, battle); }
}
