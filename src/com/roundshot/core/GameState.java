package com.roundshot.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Complete game state. No hidden information exists in this game, so the whole
 * state is visible to both players. {@link #copy()} is a deep copy (undo, AI
 * simulation, tests). Mutators are package-private: only the engine changes state.
 */
public final class GameState {
    public enum Phase { ACTIVATION, GAME_OVER }

    private final ScenarioDef scenario;
    private final ChartData charts;
    private int turn = 1;
    private Phase phase = Phase.ACTIVATION;
    private Side activeSide;
    /**
     * Side holding the initiative: it acts first each game turn. Starts as
     * the scenario's first side; a successful end-of-turn seize attempt
     * changes it from the next game turn. During a game turn this is the
     * holder that turn began with, until a seize at its very end succeeds.
     */
    private Side initiativeHolder;
    /** Order the two sides take their turns this game turn (holder first). */
    private List<Side> turnOrder;
    private int turnOrderIndex = 0;
    private int capAvailable = 0;
    private final Map<Side, Integer> capStored = new LinkedHashMap<>();
        /** Permanent base-CAP reductions from leader eliminations, per side. */
    private final Map<Side, Integer> baseCapReductions = new LinkedHashMap<>();
    private final Map<Side, Integer> seizeAttemptsUsed = new LinkedHashMap<>();
    private final List<Unit> units = new ArrayList<>();
    private final List<Leader> leaders = new ArrayList<>();
    private final List<BaggageTrain> baggage = new ArrayList<>();
    private final Set<Hex> overstackActive = new HashSet<>();
    private final Map<Side, Double> vpFromEliminations = new LinkedHashMap<>();
    private PendingDecision pending;
    private Side winner;
    private String outcomeDescription;
    private final List<GameEvent> eventLog = new ArrayList<>();
    // Turn-start snapshots for rally conditions (plan 6.7).
    private final Map<Integer, Hex> turnStartUnitHex = new HashMap<>();
    private final Map<Integer, Hex> turnStartLeaderHex = new HashMap<>();
    private boolean capReductionUsedThisTurn;
    private Integer capReductionUnitId;
    private final Set<Integer> ambushUsedThisTurn = new HashSet<>();

    public GameState(ScenarioDef scenario, ChartData charts) {
        this.scenario = scenario;
        this.charts = charts;
        this.activeSide = scenario.firstSide();
        this.initiativeHolder = scenario.firstSide();
        // Removed/unknown traits fail by name at setup, not mid-game.
        for (ScenarioDef.SsrAssignment a : scenario.ssrAssignments()) {
            if (charts.ssrEffects(a.name()).isEmpty()) {
                throw new Exceptions.UnknownDataException("Undefined SSR: " + a.name());
            }
        }
        this.turnOrder = List.of(scenario.firstSide(), scenario.otherSide(scenario.firstSide()));
        for (Side s : scenario.sides()) {
            capStored.put(s, 0);
            baseCapReductions.put(s, 0);
            seizeAttemptsUsed.put(s, 0);
            vpFromEliminations.put(s, 0.0);
        }
        int uid = 1;
        for (ScenarioDef.UnitSpec spec : scenario.units()) {
            units.add(new Unit(uid++, spec.type(), spec.side(), spec.nationality(),
                    spec.mp(), spec.vp(), spec.hex(), spec.specific(), spec.name()));
        }
        int lid = 1;
        for (ScenarioDef.LeaderSpec spec : scenario.leaders()) {
            leaders.add(new Leader(lid++, spec.name(), spec.side(), spec.nationality(),
                    spec.rating(), spec.subordinateRating(), spec.role(), spec.charismatic(), spec.hex(),
                    spec.foreignLeaderExempt()));
        }
        int bid = 1;
        for (ScenarioDef.BaggageSpec spec : scenario.baggage()) {
            baggage.add(new BaggageTrain(bid++, spec.side(), spec.nationality(), spec.vp(), spec.hex()));
        }
        overstackActive.addAll(scenario.overstackHexes());
    }

    private GameState(ScenarioDef scenario, ChartData charts, boolean blank) {
        this.scenario = scenario; this.charts = charts;
    }

    public GameState copy() { return copyInternal(true); }

    /**
     * Deep copy for AI/search simulation: identical to {@link #copy()} except
     * the (potentially thousands-long) event log is not copied, so simulation
     * copies stay cheap late in a game. Events produced on the copy accumulate
     * in its own fresh log; nothing leaks back into the live state.
     */
    public GameState copyForSimulation() { return copyInternal(false); }

    private GameState copyInternal(boolean includeEventLog) {
        GameState g = new GameState(scenario, charts, true);
        g.turn = turn; g.phase = phase; g.activeSide = activeSide;
        g.initiativeHolder = initiativeHolder;
        g.turnOrder = turnOrder; g.turnOrderIndex = turnOrderIndex;
        g.capAvailable = capAvailable;
        g.capStored.putAll(capStored); g.baseCapReductions.putAll(baseCapReductions);
        g.seizeAttemptsUsed.putAll(seizeAttemptsUsed);
        for (Unit u : units) g.units.add(u.copy());
        for (Leader l : leaders) g.leaders.add(l.copy());
        for (BaggageTrain b : baggage) g.baggage.add(b.copy());
        g.overstackActive.addAll(overstackActive);
        g.vpFromEliminations.putAll(vpFromEliminations);
        g.pending = pending; // immutable records
        g.winner = winner; g.outcomeDescription = outcomeDescription;
        if (includeEventLog) g.eventLog.addAll(eventLog);
        g.turnStartUnitHex.putAll(turnStartUnitHex);
        g.turnStartLeaderHex.putAll(turnStartLeaderHex);
        g.capReductionUsedThisTurn = capReductionUsedThisTurn;
        g.capReductionUnitId = capReductionUnitId;
        g.ambushUsedThisTurn.addAll(ambushUsedThisTurn);
        return g;
    }

    // --- accessors ---
    public ScenarioDef scenario() { return scenario; }
    public ChartData charts() { return charts; }
    public int turn() { return turn; }
    public Phase phase() { return phase; }
    public Side activeSide() { return activeSide; }
    public Side initiativeHolder() { return initiativeHolder; }
    public List<Side> turnOrder() { return turnOrder; }
    public int turnOrderIndex() { return turnOrderIndex; }
    public int capAvailable() { return capAvailable; }
    public int capStored(Side s) { return capStored.getOrDefault(s, 0); }
    /**
     * Effective base CAP for the current Game Turn: the scenario's scheduled
     * base CAP for this turn (side baseCap, overridden from a cap-schedule
     * entry's fromTurn on) minus accumulated permanent leader-elimination
     * reductions, floored at 0. A later schedule rise therefore does not
     * erase reductions already suffered.
     */
    public int baseCap(Side s) {
        return Math.max(0, scenario.scheduledBaseCap(s, turn) - baseCapReductions(s));
    }
    /** Scheduled base CAP for the current turn, before leader-loss reductions. */
    public int scheduledBaseCap(Side s) { return scenario.scheduledBaseCap(s, turn); }
    public int baseCapReductions(Side s) { return baseCapReductions.getOrDefault(s, 0); }
    public int seizeAttemptsUsed(Side s) { return seizeAttemptsUsed.getOrDefault(s, 0); }
    public List<Unit> units() { return List.copyOf(units); }
    public List<Leader> leaders() { return List.copyOf(leaders); }
    public List<BaggageTrain> baggage() { return List.copyOf(baggage); }
    public Set<Hex> overstackActive() { return Set.copyOf(overstackActive); }
    public double vpFromEliminations(Side s) { return vpFromEliminations.getOrDefault(s, 0.0); }
    public PendingDecision pending() { return pending; }
    public Side winner() { return winner; }
    public String outcomeDescription() { return outcomeDescription; }
    public List<GameEvent> eventLog() { return List.copyOf(eventLog); }
    public boolean capReductionUsedThisTurn() { return capReductionUsedThisTurn; }
    public Integer capReductionUnitId() { return capReductionUnitId; }
    public Set<Integer> ambushUsedThisTurn() { return Set.copyOf(ambushUsedThisTurn); }
    public Hex turnStartUnitHex(int unitId) { return turnStartUnitHex.get(unitId); }
    public Hex turnStartLeaderHex(int leaderId) { return turnStartLeaderHex.get(leaderId); }

    public Unit unitById(int id) {
        for (Unit u : units) if (u.id() == id) return u;
        throw new Exceptions.IllegalCommandException("No unit #" + id);
    }
    public Leader leaderById(int id) {
        for (Leader l : leaders) if (l.id() == id) return l;
        throw new Exceptions.IllegalCommandException("No leader #" + id);
    }
    public BaggageTrain baggageById(int id) {
        for (BaggageTrain b : baggage) if (b.id() == id) return b;
        throw new Exceptions.IllegalCommandException("No baggage train #" + id);
    }
    public List<Unit> aliveUnitsAt(Hex hex) {
        return units.stream().filter(u -> u.alive() && u.hex().equals(hex)).toList();
    }
    public List<Leader> aliveLeadersAt(Hex hex) {
        return leaders.stream().filter(l -> l.alive() && l.hex().equals(hex)).toList();
    }
    public List<BaggageTrain> aliveBaggageAt(Hex hex) {
        return baggage.stream().filter(b -> b.alive() && b.hex().equals(hex)).toList();
    }
    public Leader armyCommander(Side side) {
        for (Leader l : leaders) if (l.alive() && l.side().equals(side) && l.isArmyCommander()) return l;
        return null;
    }
    public TerrainType terrainAt(Hex hex) { return scenario.terrainAt(hex); }

    /**
     * Total VP: permanently scored VP (eliminations and captured baggage,
     * accumulated in vpFromEliminations) + VP hexes / VP hex groups currently
     * held (computed, plan 6.8).
     */
    public double totalVp(Side side) {
        double vp = vpFromEliminations(side);
        for (Map.Entry<Hex, Double> e : scenario.vpHexes().entrySet()) {
            boolean held = units.stream().anyMatch(u -> u.alive() && u.side().equals(side) && u.hex().equals(e.getKey()));
            if (held) vp += e.getValue();
        }
        // Group VP (vphex-group): floor(occupied hexes of the terrain / per) * vp,
        // for the named side only; each occupied hex counts once however many
        // of the side's units are stacked in it. Conditional: lost when vacated.
        for (ScenarioDef.VpHexGroup group : scenario.vpHexGroups()) {
            if (!group.side().equals(side)) continue;
            long occupied = units.stream()
                    .filter(u -> u.alive() && u.side().equals(side)
                            && scenario.terrainAt(u.hex()) == group.terrain())
                    .map(Unit::hex).distinct().count();
            vp += (occupied / group.per()) * group.vp();
        }
        return vp;
    }

    /** Units of the side that have escaped off the map (not eliminated). */
    public List<Unit> escapedUnits(Side side) {
        return units.stream().filter(u -> u.escaped() && u.side().equals(side)).toList();
    }

    /** Active (not inactive) SSR names for a side. */
    public List<String> activeSsr(Side side) {
        return scenario.ssrAssignments().stream()
                .filter(a -> a.side().equals(side) && a.active()).map(ScenarioDef.SsrAssignment::name).toList();
    }

    // --- engine-only mutators ---
    void setTurn(int turn) { this.turn = turn; }
    void setPhase(Phase phase) { this.phase = phase; }
    void setActiveSide(Side side) { activeSide = side; }
    void setInitiativeHolder(Side side) { initiativeHolder = side; }
    void setTurnOrder(List<Side> order) { turnOrder = List.copyOf(order); }
    void setTurnOrderIndex(int i) { turnOrderIndex = i; }
    void setCapAvailable(int cap) { capAvailable = cap; }
    void setCapStored(Side s, int v) { capStored.put(s, v); }
    void incrementBaseCapReduction(Side s) { baseCapReductions.merge(s, 1, Integer::sum); }
    void incrementSeizeAttempts(Side s) { seizeAttemptsUsed.merge(s, 1, Integer::sum); }
    void resetSeizeAttempts(Side s) { seizeAttemptsUsed.put(s, 0); }
    void addVpFromEliminations(Side s, double vp) { vpFromEliminations.merge(s, vp, Double::sum); }
    void setPending(PendingDecision pending) { this.pending = pending; }
    void setWinner(Side winner, String description) { this.winner = winner; outcomeDescription = description; }
    void logEvents(List<GameEvent> events) { eventLog.addAll(events); }
    void clearOverstack(Hex hex) { overstackActive.remove(hex); }
    void setCapReductionUsedThisTurn(boolean v) { capReductionUsedThisTurn = v; }
    void setCapReductionUnitId(Integer id) { capReductionUnitId = id; }
    void markAmbushUsed(int unitId) { ambushUsedThisTurn.add(unitId); }
    void clearAmbushUsed() { ambushUsedThisTurn.clear(); }
    void snapshotTurnStartPositions() {
        turnStartUnitHex.clear(); turnStartLeaderHex.clear();
        for (Unit u : units) turnStartUnitHex.put(u.id(), u.hex());
        for (Leader l : leaders) turnStartLeaderHex.put(l.id(), l.hex());
    }

    /**
     * Invariants that must hold outside an ongoing resolution (plan 3.4).
     * Returns a list of violations; empty means healthy. Stacking checks that need
     * unknown terrain values are skipped here (the engine refuses those moves instead).
     */
    public List<String> checkInvariants() {
        List<String> problems = new ArrayList<>();
        if (capAvailable < 0) problems.add("CAP available is negative");
        for (Side s : scenario.sides()) {
            if (capStored(s) < 0) problems.add("Stored CAP negative for " + s);
            if (baseCapReductions(s) < 0) problems.add("Base CAP reductions negative for " + s);
            long acs = leaders.stream().filter(l -> l.alive() && l.side().equals(s) && l.isArmyCommander()).count();
            if (acs > 1) problems.add("More than one Army Commander for " + s);
        }
        for (Unit u : units) {
            if (u.escaped() && u.eliminated()) problems.add(u + " is both escaped and eliminated");
            if (u.alive()) {
                if (!HexGrid.onBoard(u.hex())) problems.add(u + " is off board");
                if (u.mp() < 1 || u.mp() > u.startMp()) problems.add(u + " MP out of range");
            }
        }
        for (Leader l : leaders) {
            if (l.alive() && !HexGrid.onBoard(l.hex())) problems.add(l + " is off board");
        }
        for (BaggageTrain b : baggage) {
            if (b.alive() && !HexGrid.onBoard(b.hex())) problems.add(b + " is off board");
        }
        // Stacking per hex (leaders unlimited; initial overstack hexes exempt while flagged).
        // A baggage train occupies one stacking slot and may never stack with
        // Infantry or share a hex with enemy units (entry captures it instead).
        Map<Hex, List<Unit>> byHex = new HashMap<>();
        for (Unit u : units) if (u.alive()) byHex.computeIfAbsent(u.hex(), k -> new ArrayList<>()).add(u);
        Map<Hex, List<BaggageTrain>> baggageByHex = new HashMap<>();
        for (BaggageTrain b : baggage) {
            if (b.alive()) baggageByHex.computeIfAbsent(b.hex(), k -> new ArrayList<>()).add(b);
        }
        java.util.Set<Hex> stackHexes = new HashSet<>(byHex.keySet());
        stackHexes.addAll(baggageByHex.keySet());
        for (Hex stackHex : stackHexes) {
            List<Unit> stack = byHex.getOrDefault(stackHex, List.of());
            List<BaggageTrain> trains = baggageByHex.getOrDefault(stackHex, List.of());
            for (BaggageTrain b : trains) {
                for (Unit u : stack) {
                    if (u.unitClass() == UnitClass.INFANTRY) {
                        problems.add(b + " stacked with Infantry " + u + " at " + stackHex);
                    }
                    if (!u.side().equals(b.side())) {
                        problems.add(b + " shares hex " + stackHex + " with enemy unit " + u);
                    }
                }
            }
            if (overstackActive.contains(stackHex)) continue;
            ChartData.TerrainDef def = charts.hasTerrain(terrainAt(stackHex))
                    ? charts.terrainDef(terrainAt(stackHex)) : null;
            if (def != null && def.stacking() != null
                    && stack.size() + trains.size() > def.stacking()) {
                problems.add("Stacking limit exceeded at " + stackHex + ": "
                        + stack.size() + " units + " + trains.size() + " baggage");
            }
            Set<UnitClass> classes = new HashSet<>();
            for (Unit u : stack) {
                if (!classes.add(u.unitClass())) {
                    problems.add("Two " + u.unitClass() + " units stacked at " + stackHex);
                }
            }
            Set<Side> sidesInHex = new HashSet<>();
            for (Unit u : stack) sidesInHex.add(u.side());
            if (sidesInHex.size() > 1) problems.add("Enemy units share hex " + stackHex);
        }
        return problems;
    }
}
