package com.roundshot.core;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable scenario definition as parsed from data/scenarios/*.scenario.
 * See docs/DATA_FORMAT.md for the format. {@code provisional} marks a scenario whose
 * setup is known to be incomplete (validation warns instead of failing).
 * {@code date} (battle date, the chronological sort key), {@code subtitle}
 * and {@code background} (clean-room descriptive text, paragraphs joined
 * by blank lines) are display metadata; any of them may be null when a
 * scenario file does not carry them yet (validator warns).
 */
public record ScenarioDef(
        String name,
        ChartKind chart,
        int turns,
        Side firstSide,
        boolean provisional,
        List<Side> sides,
        Map<Side, Integer> baseCap,
        Map<Hex, TerrainPlacement> terrain,
        Map<Hex, Double> vpHexes,
        List<SsrAssignment> ssrAssignments,
        List<LeaderSpec> leaders,
        List<UnitSpec> units,
        Set<Hex> overstackHexes,
        List<VictoryGroup> victoryGroups,
        TimeoutOutcome timeout,
        List<Immobility> immobile,
        HillEffects hillEffects,
        Set<TerrainType> impassableTerrain,
        List<BaggageSpec> baggage,
        Map<TerrainType, TerrainEffectOverride> terrainEffectOverrides,
        List<CapSchedule> capSchedule,
        Map<String, Integer> leaderMoveLimits,
        Set<Hex> fortifiedCityHexes,
        List<IgnoreEntrenchment> ignoreEntrenchment,
        List<VpHexGroup> vpHexGroups,
        List<ExitHex> exitHexes,
        List<AmbushAchieved> ambushAchieved,
        LocalDate date,
        String subtitle,
        String background,
        Set<String> optionalRuleExceptions) {

    /**
     * When Hill Combat In/Out and Morale Bonus apply (core rule 2: hill
     * effects apply hill-to-hill unless the scenario specifies otherwise).
     * {@code HILL_TO_HILL} is the default; {@code ALWAYS} is the scenario
     * override ({@code hill-effects always} in data, docs/DATA_FORMAT.md).
     */
    public enum HillEffects { HILL_TO_HILL, ALWAYS }

    public ScenarioDef {
        sides = List.copyOf(sides);
        baseCap = Map.copyOf(baseCap);
        terrain = Map.copyOf(terrain);
        vpHexes = Map.copyOf(vpHexes);
        ssrAssignments = List.copyOf(ssrAssignments);
        leaders = List.copyOf(leaders);
        units = List.copyOf(units);
        overstackHexes = Set.copyOf(overstackHexes);
        victoryGroups = List.copyOf(victoryGroups);
        immobile = List.copyOf(immobile);
        impassableTerrain = Set.copyOf(impassableTerrain);
        baggage = List.copyOf(baggage);
        terrainEffectOverrides = Map.copyOf(terrainEffectOverrides);
        capSchedule = List.copyOf(capSchedule);
        leaderMoveLimits = Map.copyOf(leaderMoveLimits);
        fortifiedCityHexes = Set.copyOf(fortifiedCityHexes);
        ignoreEntrenchment = List.copyOf(ignoreEntrenchment);
        vpHexGroups = List.copyOf(vpHexGroups);
        exitHexes = List.copyOf(exitHexes);
        ambushAchieved = List.copyOf(ambushAchieved);
        optionalRuleExceptions = optionalRuleExceptions == null ? Set.of() : Set.copyOf(optionalRuleExceptions);
    }

    /** Compatibility constructor without optional-rule exceptions. */
    public ScenarioDef(String name, ChartKind chart, int turns, Side firstSide, boolean provisional,
                       List<Side> sides, Map<Side, Integer> baseCap,
                       Map<Hex, TerrainPlacement> terrain, Map<Hex, Double> vpHexes,
                       List<SsrAssignment> ssrAssignments, List<LeaderSpec> leaders,
                       List<UnitSpec> units, Set<Hex> overstackHexes,
                       List<VictoryGroup> victoryGroups, TimeoutOutcome timeout,
                       List<Immobility> immobile, HillEffects hillEffects,
                       Set<TerrainType> impassableTerrain, List<BaggageSpec> baggage,
                       Map<TerrainType, TerrainEffectOverride> terrainEffectOverrides,
                       List<CapSchedule> capSchedule, Map<String, Integer> leaderMoveLimits,
                       Set<Hex> fortifiedCityHexes, List<IgnoreEntrenchment> ignoreEntrenchment,
                       List<VpHexGroup> vpHexGroups, List<ExitHex> exitHexes,
                       List<AmbushAchieved> ambushAchieved, LocalDate date,
                       String subtitle, String background) {
        this(name, chart, turns, firstSide, provisional, sides, baseCap, terrain, vpHexes,
                ssrAssignments, leaders, units, overstackHexes, victoryGroups, timeout, immobile,
                hillEffects, impassableTerrain, baggage, terrainEffectOverrides, capSchedule,
                leaderMoveLimits, fortifiedCityHexes, ignoreEntrenchment, vpHexGroups, exitHexes,
                ambushAchieved, date, subtitle, background, Set.of());
    }

    /** True if scenario explicitly removes a nationality rule, e.g. RUSSIA:TENACITY. */
    public boolean optionalRuleExcepted(String nationality, String rule) {
        return optionalRuleExceptions.contains(nationality + ":" + rule);
    }

    /**
     * Scenario override of selected chart effects for one terrain type
     * ({@code terrain-effects <TYPE> [stop <bool>] [blocksLos <bool>]}).
     * A null component keeps the chart value; combat DRM, morale bonus and
     * stacking are never overridden by this directive.
     */
    public record TerrainEffectOverride(Boolean stop, Boolean blocksLos) {}

    /**
     * From {@code fromTurn} (inclusive) the side's scheduled base CAP is
     * {@code baseCap}, before permanent leader-elimination reductions
     * ({@code cap-schedule <SIDE> fromTurn <int> baseCap <int>}).
     */
    public record CapSchedule(Side side, int fromTurn, int baseCap) {}

    /**
     * Units matching this scope ignore Entrenchment effects
     * ({@code ignore-entrenchment <SIDE> [nationality=<NAT>] [types=<...>]}).
     * Empty {@code types} = every type; null nationality = every nationality.
     */
    public record IgnoreEntrenchment(Side side, String nationality, Set<UnitType> types) {
        public IgnoreEntrenchment { types = Set.copyOf(types); }
        public boolean matches(Unit unit) {
            return side.equals(unit.side())
                    && (nationality == null || nationality.equals(unit.nationality()))
                    && (types.isEmpty() || types.contains(unit.type()));
        }
    }

    /**
     * Conditional group VP ({@code vphex-group <SIDE> terrain <TYPE> per <int> vp <number>}):
     * floor(hexes of that terrain occupied by the side / per) * vp, only for
     * the named side, lost when the hexes are vacated.
     */
    public record VpHexGroup(Side side, TerrainType terrain, int per, double vp) {}

    /** A hex a side's units may escape from, leaving the map ({@code exit-hex <SIDE> <HEX>}). */
    public record ExitHex(Side side, Hex hex) {}

    /**
     * Ambush attempts by matching units automatically succeed through the
     * given turn ({@code ambush-achieved <SIDE> [types=<...>] throughTurn <int>}).
     * Empty {@code types} = every (otherwise ambush-eligible) type.
     */
    public record AmbushAchieved(Side side, Set<UnitType> types, int throughTurn) {
        public AmbushAchieved { types = Set.copyOf(types); }
        public boolean matches(Unit unit, int turn) {
            return side.equals(unit.side()) && turn <= throughTurn
                    && (types.isEmpty() || types.contains(unit.type()));
        }
    }

    /**
     * Terrain tile on a hex. {@code facing} 0..5 is required for Entrenchment
     * and forbidden for other terrain: it is the centre direction (HexGrid
     * direction numbering, 0=E, 1=NE, 2=NW, 3=W, 4=SW, 5=SE) of the three
     * entrenchment hexsides across which its effects apply. The tile art has its works on the three left (west) hexsides, i.e.
     * facing 3 unrotated (docs/GRAPHICS.md, docs/DATA_FORMAT.md section 2.3).
     */
    public record TerrainPlacement(TerrainType type, Integer facing) {}

    /**
     * SSR assigned to a side; inactive SSRs are listed for design/tinkering but have
     * no effect. {@code scopeTypes} empty = the SSR definition's own unit scope;
     * non-empty overrides it for this assignment (e.g. one contingent with Pikes/Matchlocks
     * scoped to MI,IR, the Rebel foot present). {@code nationality} null = all
     * nationalities of the side; non-null restricts the assignment to units of
     * that nationality (Pikes for one contingent only),
     * composing with {@code scopeTypes} when both are set. {@code scopeTerrains}
     * empty = the terrain list in the SSR definition's FROM_TERRAIN=/
     * TARGET_TERRAIN= condition; non-empty replaces that list for this
     * assignment only ({@code terrains=<...>}; Hussars may have Rough
     * Terrain Mastery for Woods/Swamp but not Town).
     */
    public record SsrAssignment(Side side, String name, boolean active, Set<UnitType> scopeTypes,
                                String nationality, Set<TerrainType> scopeTerrains) {
        public SsrAssignment {
            scopeTypes = Set.copyOf(scopeTypes);
            scopeTerrains = Set.copyOf(scopeTerrains);
        }
        public SsrAssignment(Side side, String name, boolean active, Set<UnitType> scopeTypes,
                             String nationality) {
            this(side, name, active, scopeTypes, nationality, Set.of());
        }
        public SsrAssignment(Side side, String name, boolean active, Set<UnitType> scopeTypes) {
            this(side, name, active, scopeTypes, null, Set.of());
        }
        public SsrAssignment(Side side, String name, boolean active) {
            this(side, name, active, Set.of(), null, Set.of());
        }
    }

    /** Units of this side/type may not move (Move/Skirmish-move/Charge) through this turn. */
    public record Immobility(Side side, UnitType type, int throughTurn) {}

    /**
     * {@code foreignLeaderExempt}: the scenario exempts this leader from the
     * foreign-leaders rule (e.g. "the army commander ignores the foreign leaders
     * rule"), so leader benefits apply regardless of unit nationality.
     */
    public record LeaderSpec(Side side, String name, int rating, int subordinateRating,
                             Leader.Role role, String nationality, boolean charismatic, Hex hex,
                             boolean foreignLeaderExempt) {}

    /** Baggage / supply train starting placement (see BaggageTrain). */
    public record BaggageSpec(Side side, String nationality, double vp, Hex hex) {}

    public record UnitSpec(Side side, UnitType type, int mp, double vp, String nationality,
                           Hex hex, boolean specific) {}

    /**
     * Victory conditions for one side. Groups are OR-ed between groups; within a group,
     * conditions are OR-ed unless {@code all} is set (the {@code victory-all} data prefix),
     * in which case every condition in the group must hold simultaneously.
     */
    public record VictoryGroup(Side side, boolean all, List<VictoryCondition> conditions) {
        public VictoryGroup { conditions = List.copyOf(conditions); }
    }

    public sealed interface VictoryCondition {
        record VpAtLeast(double vp) implements VictoryCondition {}
        record EliminateAllUnits(Side side) implements VictoryCondition {}
        record EliminateLeader(String leaderName) implements VictoryCondition {}
        /** Holds while the named leader is alive ("X must survive" conjunct). */
        record LeaderAlive(String leaderName) implements VictoryCondition {}
        record HoldHex(Hex hex) implements VictoryCondition {}
        /**
         * At least {@code count} of the side's units have escaped off the map
         * (via an {@code exit-hex}); if {@code includingType} is non-null at
         * least one escaped unit must be of that type.
         */
        record EscapedAtLeast(int count, UnitType includingType) implements VictoryCondition {}
    }

    /** What happens when the turn limit expires with no winner. */
    public sealed interface TimeoutOutcome {
        record SideWins(Side side) implements TimeoutOutcome {}
        record BothLose() implements TimeoutOutcome {}
        record Draw() implements TimeoutOutcome {}
        /**
         * The side wins on time only if the named leader is still alive;
         * otherwise both sides lose (e.g. one side avoids the other's victory,
         * but Augustus II must survive; if neither side wins, both lose).
         */
        record SideWinsIfLeaderAlive(Side side, String leaderName) implements TimeoutOutcome {}
    }

    public Side otherSide(Side side) {
        for (Side s : sides) if (!s.equals(side)) return s;
        throw new IllegalArgumentException("No other side for " + side);
    }

    public TerrainType terrainAt(Hex hex) {
        TerrainPlacement p = terrain.get(hex);
        return p == null ? TerrainType.CLEAR : p.type();
    }

    /** Placement on a hex, or null for Clear (no tile). */
    public TerrainPlacement placementAt(Hex hex) { return terrain.get(hex); }

    /** Scheduled base CAP for a side on a turn, before leader-loss reductions. */
    public int scheduledBaseCap(Side side, int turn) {
        int value = baseCap.getOrDefault(side, 0);
        int bestFromTurn = 0;
        for (CapSchedule entry : capSchedule) {
            if (entry.side().equals(side) && entry.fromTurn() <= turn
                    && entry.fromTurn() >= bestFromTurn) {
                bestFromTurn = entry.fromTurn();
                value = entry.baseCap();
            }
        }
        return value;
    }

    /** Leader Move path-length limit for a named leader, or null if unlimited (allowance). */
    public Integer leaderMoveLimit(String leaderName) { return leaderMoveLimits.get(leaderName); }

    /** Exit hexes declared for a side (usually zero or one). */
    public List<Hex> exitHexesFor(Side side) {
        return exitHexes.stream().filter(e -> e.side().equals(side)).map(ExitHex::hex).toList();
    }

    /** Entrenchment facing on a hex, or null if the hex has no facing. */
    public Integer facingAt(Hex hex) {
        TerrainPlacement p = terrain.get(hex);
        return p == null ? null : p.facing();
    }
}
