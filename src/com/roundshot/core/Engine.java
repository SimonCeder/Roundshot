package com.roundshot.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;

/**
 * The rules engine (plan sections 4 and 6). Commands in, events out; when a player
 * choice is needed mid-resolution the engine pauses in a {@link PendingDecision}.
 *
 * <p>Implemented: turn/CAP state machine with seize initiative, CAP storage/reduction,
 * AC replacement, victory checks; movement + class stacking + initial overstack +
 * lone-leader displacement + leader movement + rally; morale; fire combat (nearest
 * target, Dragoon/Hussar withdraw, hit allocation with tie decisions, long-range
 * 1-MP protection, EL/SK survival, leader casualty, R1 advance); skirmish move+fire;
 * close combat (reaction choice, morale, defensive fire, attacker dice, retreats,
 * mandatory advance); charge (approach, reaction choices, morale, defensive fire,
 * withdraw, simultaneous counter-charge/Highlander dice, retreats, advance);
 * ambush offers during movement and charge approach; retreat/withdraw
 * displacement chains with morale checks and explicit depth/loop guards;
 * leader free-withdraw choices; skirmish move-first through ambush and
 * leader-placement pauses; entrenchment hexside and hill-to-hill terrain
 * restrictions (core rule 2); baggage/supply trains (move, stacking slot,
 * Infantry ban, capture on enemy-unit entry); foreign-leader exemption;
 * conditional (leader-alive) timeout; nationality-scoped SSR assignments;
 * scenario terrain-effect overrides (stop/LOS), CAP schedules, leader move
 * limits, hex-scoped Fortified City, SSR terrains= scope, ignore-entrenchment
 * units, VP hex groups, exit-hex escape, and ambush-achieved auto-success.
 * Optional rules (owner decision 2026-12-14): Nationality Rules and
 * close-range fire rules (Combat at R1, Randomized Combat at R1,
 * Retreat in R1 Fire Combat) as per-game toggles, default off.
 * Formation/Facing remain out of scope.
 *
 * <p>Any resolution needing an unknown ("?"/absent) chart value throws
 * UnknownDataException instead of guessing.
 */
public final class Engine {
    /** Leader movement allowance in hexes (plan 6.2). */
    public static final int LEADER_MOVE_ALLOWANCE = 4;

    private final GameState state;
    private final DiceSource dice;

    public Engine(ScenarioDef scenario, ChartData charts, DiceSource dice) {
        this(scenario, charts, dice, OptionalRules.NONE);
    }

    public Engine(ScenarioDef scenario, ChartData charts, DiceSource dice, OptionalRules optionalRules) {
        this.state = new GameState(scenario, charts, optionalRules);
        this.dice = dice;
        List<GameEvent> events = new ArrayList<>();
        events.add(new GameEvent.GameTurnStarted(1));
        beginGameTurn(events);
        state.logEvents(events);
    }

    /** Engine over an existing (e.g. copied) state; used by tests/AI simulation. */
    public Engine(GameState state, DiceSource dice) {
        this.state = state;
        this.dice = dice;
    }

    public GameState state() { return state; }

    // ------------------------------------------------------------------ API

    /**
     * Submits a command. Returns the events it produced (also appended to the log).
     * Throws IllegalCommandException (illegal, state untouched) or
     * UnknownDataException (needs an unknown chart value).
     */
    public List<GameEvent> submit(Command command) {
        if (state.phase() == GameState.Phase.GAME_OVER) {
            throw new Exceptions.IllegalCommandException("The game is over: " + state.outcomeDescription());
        }
        List<GameEvent> events = new ArrayList<>();
        if (state.pending() != null) {
            if (!(command instanceof Command.ResolveDecision resolve)) {
                throw new Exceptions.IllegalCommandException(
                        "Waiting for decision by " + state.pending().decidingSide() + ": " + state.pending().description());
            }
            resolveDecision(resolve.optionIndex(), events);
        } else if (command instanceof Command.ResolveDecision) {
            throw new Exceptions.IllegalCommandException("No pending decision to resolve");
        } else if (state.phase() == GameState.Phase.SEIZE_INITIATIVE) {
            if (command instanceof Command.AttemptSeizeInitiative) attemptSeize(events);
            else if (command instanceof Command.DeclineSeizeInitiative) {
                state.setPhase(GameState.Phase.ACTIVATION);
                startSideTurn(state.turnOrder().get(0), events);
            } else {
                throw new Exceptions.IllegalCommandException(
                        "Seize-initiative phase: only AttemptSeizeInitiative / DeclineSeizeInitiative are legal");
            }
        } else {
            dispatch(command, events);
        }
        state.logEvents(events);
        return List.copyOf(events);
    }

    private void dispatch(Command command, List<GameEvent> events) {
        if (command instanceof Command.MoveUnit c) moveUnit(c, events);
        else if (command instanceof Command.EscapeUnit c) escapeUnit(c, events);
        else if (command instanceof Command.Fire c) fire(c.unitId(), c.targetHex(), null, events);
        else if (command instanceof Command.Skirmish c) skirmish(c, events);
        else if (command instanceof Command.CloseCombat c) closeCombat(c, events);
        else if (command instanceof Command.Charge c) charge(c, events);
        else if (command instanceof Command.MoveLeader c) moveLeader(c, events);
        else if (command instanceof Command.MoveBaggage c) moveBaggage(c, events);
        else if (command instanceof Command.Rally c) rally(c, events);
        else if (command instanceof Command.UseCapReduction c) useCapReduction(c, events);
        else if (command instanceof Command.HighlandMove c) highlandMove(c, events);
        else if (command instanceof Command.EndTurn) endTurn(events);
        else throw new Exceptions.IllegalCommandException("Command not legal now: " + command);
    }

    /** Enumerates currently legal commands (decision answers, or activation choices). */
    public List<Command> legalCommands() {
        List<Command> out = new ArrayList<>();
        if (state.phase() == GameState.Phase.GAME_OVER) return out;
        if (state.pending() != null) {
            for (int i = 0; i < state.pending().options().size(); i++) out.add(new Command.ResolveDecision(i));
            return out;
        }
        if (state.phase() == GameState.Phase.SEIZE_INITIATIVE) {
            out.add(new Command.AttemptSeizeInitiative());
            out.add(new Command.DeclineSeizeInitiative());
            return out;
        }
        Side active = state.activeSide();
        out.add(new Command.EndTurn());
        for (Unit u : state.units()) {
            if (!u.alive() || !u.side().equals(active) || u.actedThisTurn()) continue;
            try {
                if (!immobile(u) && state.capAvailable() >= effectiveCost("MOVE", u)) {
                    for (List<Hex> path : reachablePaths(u)) out.add(new Command.MoveUnit(u.id(), path));
                    if (state.scenario().exitHexesFor(u.side()).contains(u.hex())
                            && state.charts().requireMovement(u.type()) >= 1) {
                        out.add(new Command.EscapeUnit(u.id()));
                    }
                }
            } catch (Exceptions.UnknownDataException ignored) { /* unknown chart value: not enumerable */ }
            try {
                if (state.capAvailable() >= effectiveCost("FIRE", u)) {
                    for (Hex target : legalFireTargets(u)) out.add(new Command.Fire(u.id(), target));
                }
            } catch (Exceptions.UnknownDataException ignored) { }
            try {
                if (u.unitClass() != UnitClass.CANNONS && state.capAvailable() >= effectiveCost("CLOSE", u)) {
                    for (Hex n : HexGrid.neighbors(u.hex())) {
                        if (state.aliveUnitsAt(n).stream().anyMatch(e -> !e.side().equals(active))
                                && !fortifiedAgainstCloseOrCharge(n)) {
                            out.add(new Command.CloseCombat(u.id(), n));
                        }
                    }
                }
            } catch (Exceptions.UnknownDataException ignored) { }
            // Charge: candidate paths/targets, legality decided by trial on a
            // copied state (same validation the real command will face).
            try {
                Integer chargeRange = state.charts().chargeRangeOrNull(
                        state.scenario().chart(), u.type());
                if (chargeRange != null && chargeRange >= 1 && chargeRange <= 5
                        && (u.unitClass() == UnitClass.HORSEMEN || u.type() == UnitType.HL)
                        && !immobile(u)
                        && state.capAvailable() >= effectiveCost("CHARGE", u)) {
                    List<List<Hex>> paths = simplePaths(u.hex(), chargeRange);
                    for (Hex target : enemyHexes(u.side())) {
                        for (List<Hex> path : paths) {
                            if (!HexGrid.adjacent(path.get(path.size() - 1), target)) continue;
                            Command.Charge candidate = new Command.Charge(u.id(), target, path);
                            if (trialLegal(candidate)) out.add(candidate);
                        }
                    }
                }
            } catch (Exceptions.UnknownDataException ignored) { }
            // Skirmish move-and-fire, either order. Move-only/fire-only
            // skirmish forms are legal commands but are not enumerated:
            // plain Move/Fire cover them at lower or equal CAP cost.
            try {
                boolean skirmishType = u.type() == UnitType.SK || u.type() == UnitType.IR
                        || u.type() == UnitType.HL || u.unitClass() == UnitClass.HORSEMEN;
                if (skirmishType && !immobile(u)
                        && state.capAvailable() >= effectiveCost("SKIRMISH", u)) {
                    List<Hex> targets = new ArrayList<>();
                    for (Hex target : enemyHexes(u.side())) {
                        if (HexGrid.distance(u.hex(), target) <= 4) targets.add(target);
                    }
                    for (Hex step : HexGrid.neighbors(u.hex())) {
                        for (Hex target : targets) {
                            for (boolean fireFirst : new boolean[]{true, false}) {
                                Command.Skirmish candidate = new Command.Skirmish(
                                        u.id(), fireFirst, List.of(step), target);
                                if (trialLegal(candidate)) out.add(candidate);
                            }
                        }
                    }
                }
            } catch (Exceptions.UnknownDataException ignored) { }
        }
        // Optional Highland Move candidates: one per destination of each
        // Jacobite Highlander; other Highlanders auto-move toward nearest
        // enemy in the candidate (engine validates the explicit list).
        if (state.optionalRules().nationalityRules() && state.capAvailable() >= 4) {
            List<Unit> highlanders = state.units().stream()
                    .filter(u -> u.alive() && u.side().equals(active) && !u.actedThisTurn()
                            && u.type() == UnitType.HL && "JACOBITE".equals(u.nationality())
                            && !immobile(u)).toList();
            for (Unit hl : highlanders) {
                for (Hex dest : HexGrid.neighbors(hl.hex())) {
                    List<String> moves = new ArrayList<>();
                    moves.add(hl.id() + ":" + HexGrid.label(dest));
                    for (Unit other : highlanders) {
                        if (other.id() == hl.id()) continue;
                        Hex best = null; int bestDist = Integer.MAX_VALUE;
                        for (Hex n : HexGrid.neighbors(other.hex())) {
                            int d = state.units().stream()
                                    .filter(e -> e.alive() && !e.side().equals(active))
                                    .mapToInt(e -> HexGrid.distance(n, e.hex())).min().orElse(99);
                            if (d < bestDist) { bestDist = d; best = n; }
                        }
                        if (best != null) moves.add(other.id() + ":" + HexGrid.label(best));
                    }
                    Command.HighlandMove candidate = new Command.HighlandMove(moves);
                    if (trialLegal(candidate)) out.add(candidate);
                }
            }
        }
        for (Leader l : state.leaders()) {
            if (!l.alive() || !l.side().equals(active) || l.actedThisTurn()) continue;
            for (List<Hex> path : reachableLeaderPaths(l)) out.add(new Command.MoveLeader(l.id(), path));
            for (Unit u : state.units()) {
                if (rallyProblem(l, u) == null) out.add(new Command.Rally(l.id(), u.id()));
            }
        }
        for (BaggageTrain b : state.baggage()) {
            if (!b.alive() || !b.side().equals(active) || b.actedThisTurn()) continue;
            try {
                if (state.capAvailable() < state.charts().requireActionCap("BAGGAGE_MOVE")) continue;
                for (Hex n : HexGrid.neighbors(b.hex())) {
                    if (baggageMoveProblem(b, n) == null) {
                        out.add(new Command.MoveBaggage(b.id(), List.of(n)));
                    }
                }
            } catch (Exceptions.UnknownDataException ignored) { }
        }
        if (!state.capReductionUsedThisTurn() && state.capAvailable() > 0) {
            Leader ac = state.armyCommander(active);
            if (ac != null) {
                for (Unit u : state.units()) {
                    if (u.alive() && u.side().equals(active) && !u.actedThisTurn()
                            && ac.hex().equals(state.turnStartUnitHex(u.id()))
                            && ac.hex().equals(state.turnStartLeaderHex(ac.id()))) {
                        out.add(new Command.UseCapReduction(u.id()));
                    }
                }
            }
        }
        return out;
    }

    /** Hexes containing alive enemy units of the given side. */
    private List<Hex> enemyHexes(Side side) {
        List<Hex> out = new ArrayList<>();
        for (Unit u : state.units()) {
            if (u.alive() && !u.side().equals(side) && !out.contains(u.hex())) out.add(u.hex());
        }
        return out;
    }

    /** All simple paths of length 1..maxSteps starting next to {@code from}. */
    private List<List<Hex>> simplePaths(Hex from, int maxSteps) {
        List<List<Hex>> out = new ArrayList<>();
        ArrayDeque<List<Hex>> stack = new ArrayDeque<>();
        for (Hex n : HexGrid.neighbors(from)) stack.push(List.of(n));
        while (!stack.isEmpty()) {
            List<Hex> path = stack.pop();
            out.add(path);
            if (path.size() >= maxSteps) continue;
            for (Hex n : HexGrid.neighbors(path.get(path.size() - 1))) {
                if (n.equals(from) || path.contains(n)) continue;
                List<Hex> next = new ArrayList<>(path);
                next.add(n);
                stack.push(next);
            }
        }
        return out;
    }

    /**
     * True if this engine would accept the command, decided by submitting it
     * to a copy of the state with throwaway dice. Legality never depends on
     * dice outcomes (reactions pause as pending decisions), so the trial
     * result is exact and the real state/RNG are untouched.
     */
    private boolean trialLegal(Command candidate) {
        try {
            new Engine(state.copy(), new SeededRng(0x484D4C4547414CL)).submit(candidate);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ------------------------------------------------------- turn / CAP flow

    /** CAP bonus for a D6 roll: 1->+1, 2-4->+2, 5-6->+3. */
    public static int capBonusForRoll(int die) {
        if (die == 1) return 1;
        if (die >= 2 && die <= 4) return 2;
        if (die >= 5 && die <= 6) return 3;
        throw new IllegalArgumentException("D6 value out of range: " + die);
    }

    private void beginGameTurn(List<GameEvent> events) {
        Side first = state.scenario().firstSide();
        Side second = state.scenario().otherSide(first);
        state.setTurnOrder(List.of(first, second));
        state.setTurnOrderIndex(0);
        Leader ac = state.armyCommander(second);
        boolean canSeize = ac != null && state.capStored(second) >= 1
                && state.seizeAttemptsUsed(second) < ac.rating();
        if (canSeize) {
            state.setPhase(GameState.Phase.SEIZE_INITIATIVE);
            state.setActiveSide(second);
            events.add(new GameEvent.SeizeInitiativeOffered(second));
        } else {
            state.setPhase(GameState.Phase.ACTIVATION);
            startSideTurn(first, events);
        }
    }

    private void attemptSeize(List<GameEvent> events) {
        Side second = state.scenario().otherSide(state.scenario().firstSide());
        Side first = state.scenario().firstSide();
        Leader acSecond = state.armyCommander(second);
        Leader acFirst = state.armyCommander(first);
        if (acSecond == null || state.capStored(second) < 1) {
            throw new Exceptions.IllegalCommandException(second + " cannot seize the initiative now");
        }
        if (state.seizeAttemptsUsed(second) >= acSecond.rating()) {
            throw new Exceptions.IllegalCommandException("Seize attempts exhausted for this Army Commander");
        }
        state.setCapStored(second, state.capStored(second) - 1);
        state.incrementSeizeAttempts(second);
        int rollFirst = dice.rollD6() + (acFirst == null ? 0 : acFirst.rating());
        int rollSecond = dice.rollD6() + acSecond.rating();
        boolean success = rollSecond > rollFirst; // tie goes to the first player
        events.add(new GameEvent.InitiativeSeizeAttempt(second, rollFirst, rollSecond, success));
        if (success) state.setTurnOrder(List.of(second, first));
        state.setPhase(GameState.Phase.ACTIVATION);
        startSideTurn(state.turnOrder().get(0), events);
    }

    private void startSideTurn(Side side, List<GameEvent> events) {
        state.setActiveSide(side);
        state.snapshotTurnStartPositions();
        state.setCapReductionUsedThisTurn(false);
        state.setCapReductionUnitId(null);
        state.clearAmbushUsed();
        for (Unit u : state.units()) if (u.side().equals(side)) u.setActedThisTurn(false);
        for (Leader l : state.leaders()) if (l.side().equals(side)) {
            l.setActedThisTurn(false);
            l.setMovedThisTurn(false); l.setRalliedThisTurn(false); l.setFoughtThisTurn(false);
        }
        for (BaggageTrain b : state.baggage()) if (b.side().equals(side)) b.setActedThisTurn(false);
        int stored = state.capStored(side);
        state.setCapStored(side, 0);
        int die = dice.rollD6();
        int bonus = capBonusForRoll(die);
        int total = state.baseCap(side) + stored + bonus;
        state.setCapAvailable(total);
        events.add(new GameEvent.CapRolled(side, die, bonus, state.baseCap(side), stored, total));
        // Army Commander replacement happens after the CAP roll, before actions (plan 6.7).
        if (state.armyCommander(side) == null) {
            List<Leader> candidates = acReplacementCandidates(side);
            if (!candidates.isEmpty()) {
                setPending(new PendingDecision.AcReplacement(side,
                        candidates.stream().map(Leader::id).toList(), false), events);
            }
        }
    }

    private List<Leader> acReplacementCandidates(Side side) {
        List<Leader> subordinates = state.leaders().stream()
                .filter(l -> l.alive() && l.side().equals(side) && !l.isArmyCommander()).toList();
        if (subordinates.isEmpty()) return List.of();
        // The leader with the most units of its nationality must attempt; owner breaks ties.
        // A foreign-leader-exempt candidate counts all of the side's units.
        int best = -1;
        Map<Leader, Integer> counts = new HashMap<>();
        for (Leader l : subordinates) {
            int n = (int) state.units().stream()
                    .filter(u -> u.alive() && u.side().equals(side)
                            && (l.foreignLeaderExempt() || u.nationality().equals(l.nationality()))).count();
            counts.put(l, n);
            best = Math.max(best, n);
        }
        int bestFinal = best;
        return subordinates.stream().filter(l -> counts.get(l) == bestFinal).toList();
    }

    private void endTurn(List<GameEvent> events) {
        Side side = state.activeSide();
        // Army Commander CAP storage: rating, if the AC did not move/rally/fight (plan 6.7).
        Leader ac = state.armyCommander(side);
        if (ac != null && !ac.movedThisTurn() && !ac.ralliedThisTurn() && !ac.foughtThisTurn()) {
            state.setCapStored(side, ac.rating());
            if (ac.rating() > 0) events.add(new GameEvent.CapStored(side, ac.rating()));
        }
        state.setCapAvailable(0);
        events.add(new GameEvent.TurnEnded(side));
        if (checkVictory(events)) return;
        if (state.turnOrderIndex() == 0) {
            state.setTurnOrderIndex(1);
            startSideTurn(state.turnOrder().get(1), events);
        } else {
            int nextTurn = state.turn() + 1;
            if (nextTurn > state.scenario().turns()) {
                declareTimeout(events);
                return;
            }
            state.setTurn(nextTurn);
            events.add(new GameEvent.GameTurnStarted(nextTurn));
            beginGameTurn(events);
        }
    }

    /** Victory is checked after each player turn (plan 6.8). Returns true if the game ended. */
    private boolean checkVictory(List<GameEvent> events) {
        List<Side> winners = new ArrayList<>();
        for (Side side : state.scenario().sides()) {
            for (ScenarioDef.VictoryGroup group : state.scenario().victoryGroups()) {
                if (!group.side().equals(side) || group.conditions().isEmpty()) continue;
                boolean met = group.all()
                        ? group.conditions().stream().allMatch(c -> conditionMetFor(side, c))
                        : group.conditions().stream().anyMatch(c -> conditionMetFor(side, c));
                if (met) { winners.add(side); break; }
            }
        }
        if (winners.isEmpty()) return false;
        state.setPhase(GameState.Phase.GAME_OVER);
        if (winners.size() == 1) {
            state.setWinner(winners.get(0), winners.get(0) + " wins");
            events.add(new GameEvent.VictoryDeclared(winners.get(0), winners.get(0) + " meets its victory conditions"));
        } else {
            state.setWinner(null, "Both sides meet victory conditions");
            events.add(new GameEvent.VictoryDeclared(null, "Both sides meet victory conditions"));
        }
        return true;
    }

    private boolean conditionMetFor(Side side, ScenarioDef.VictoryCondition condition) {
        if (condition instanceof ScenarioDef.VictoryCondition.VpAtLeast c) {
            return state.totalVp(side) >= c.vp();
        } else if (condition instanceof ScenarioDef.VictoryCondition.EliminateAllUnits c) {
            // Escaped units are not eliminated, so they do not satisfy this.
            return state.units().stream().filter(u -> u.side().equals(c.side()))
                    .allMatch(Unit::eliminated);
        } else if (condition instanceof ScenarioDef.VictoryCondition.EliminateLeader c) {
            return state.leaders().stream().anyMatch(l -> l.name().equals(c.leaderName()) && l.eliminated());
        } else if (condition instanceof ScenarioDef.VictoryCondition.LeaderAlive c) {
            // Survival conjunct (a named leader must survive).
            // Checked at the normal victory-check points; the leader's death
            // makes the group unmeetable but is not itself an opposing
            // victory, so play continues to the timeout/other victory.
            return state.leaders().stream()
                    .anyMatch(l -> l.name().equals(c.leaderName()) && l.alive());
        } else if (condition instanceof ScenarioDef.VictoryCondition.HoldHex c) {
            return state.aliveUnitsAt(c.hex()).stream().anyMatch(u -> u.side().equals(side));
        } else if (condition instanceof ScenarioDef.VictoryCondition.EscapedAtLeast c) {
            List<Unit> escaped = state.escapedUnits(side);
            return escaped.size() >= c.count()
                    && (c.includingType() == null
                            || escaped.stream().anyMatch(u -> u.type() == c.includingType()));
        }
        throw new IllegalStateException("Unknown victory condition " + condition);
    }

    private void declareTimeout(List<GameEvent> events) {
        state.setPhase(GameState.Phase.GAME_OVER);
        ScenarioDef.TimeoutOutcome timeout = state.scenario().timeout();
        if (timeout instanceof ScenarioDef.TimeoutOutcome.SideWins s) {
            state.setWinner(s.side(), s.side() + " wins on time");
            events.add(new GameEvent.VictoryDeclared(s.side(), "Turn limit reached: " + s.side() + " wins"));
        } else if (timeout instanceof ScenarioDef.TimeoutOutcome.SideWinsIfLeaderAlive c) {
            boolean leaderAlive = state.leaders().stream()
                    .anyMatch(l -> l.name().equals(c.leaderName()) && l.alive());
            if (leaderAlive) {
                state.setWinner(c.side(), c.side() + " wins on time");
                events.add(new GameEvent.VictoryDeclared(c.side(),
                        "Turn limit reached: " + c.side() + " wins (" + c.leaderName() + " survives)"));
            } else {
                state.setWinner(null, "Both sides lose");
                events.add(new GameEvent.VictoryDeclared(null,
                        "Turn limit reached: " + c.leaderName() + " did not survive, so "
                                + c.side() + " does not win on time; both sides lose"));
            }
        } else if (timeout instanceof ScenarioDef.TimeoutOutcome.BothLose) {
            state.setWinner(null, "Both sides lose");
            events.add(new GameEvent.VictoryDeclared(null, "Turn limit reached: both sides lose"));
        } else {
            state.setWinner(null, "Draw");
            events.add(new GameEvent.VictoryDeclared(null, "Turn limit reached: draw"));
        }
    }

    // ------------------------------------------------------------- CAP costs

    // ------------------------------------------------------------- SSR model

    /** One active SSR effect line together with its scenario assignment. */
    private record SsrEffect(ScenarioDef.SsrAssignment assignment, ChartData.SsrDef def) {}

    private List<SsrEffect> ssrEffects(Side side) {
        List<SsrEffect> out = new ArrayList<>();
        for (ScenarioDef.SsrAssignment a : state.scenario().ssrAssignments()) {
            if (!a.side().equals(side) || !a.active()) continue;
            List<ChartData.SsrDef> effects = state.charts().ssrEffects(a.name());
            if (effects.isEmpty()) throw new Exceptions.UnknownDataException("Undefined SSR: " + a.name());
            for (ChartData.SsrDef def : effects) out.add(new SsrEffect(a, def));
        }
        return out;
    }

    /**
     * Scope check: an assignment-level types= scope overrides the effect
     * definition's own scope token for that assignment.
     */
    /**
     * Scope check for one unit: a nationality-scoped assignment
     * ({@code nationality=<NAT>}) applies only to units of that nationality,
     * composing with the types=/definition scope. This is the single funnel
     * for attacker-side effects and, via ssrAppliesToOccupants, for
     * target-side effects evaluated against the occupying/defending units
     * (TARGET_DICE_DELTA, NO_CLEAR_CHARGE_BONUS; NO_FLANK_DIE likewise once a
     * flank die exists).
     */
    private boolean ssrAppliesTo(SsrEffect effect, String scopeToken, Unit unit) {
        String nationality = effect.assignment().nationality();
        if (nationality != null && !nationality.equals(unit.nationality())) return false;
        if (!effect.assignment().scopeTypes().isEmpty()) {
            return effect.assignment().scopeTypes().contains(unit.type());
        }
        return ChartData.SsrDef.scopeMatches(scopeToken, unit.type());
    }

    private boolean ssrAppliesToOccupants(SsrEffect effect, String scopeToken, List<Unit> occupants) {
        return occupants.stream().anyMatch(u -> ssrAppliesTo(effect, scopeToken, u));
    }

    /** True if the unit's side has an SSR effect {@code code} whose scope (param 0) covers it. */
    private boolean unitHasSsrEffect(Unit unit, String code) {
        for (SsrEffect e : ssrEffects(unit.side())) {
            if (e.def().effectCode().equals(code) && ssrAppliesTo(e, e.def().param(0), unit)) return true;
        }
        return false;
    }

    /** Superior Charging Cavalry: cannot fire at all, including Defensive Fire. */
    private boolean cannotFire(Unit unit) { return unitHasSsrEffect(unit, "NO_FIRE"); }

    /**
     * Defensive Fire uses the FIRE1 (R1) chart column. A defender that cannot
     * fire at all (NO_FIRE SSR) or has a blank FIRE1 cell simply does not roll.
     */
    private boolean canDefensiveFire(Unit defender) {
        return !cannotFire(defender)
                && state.charts().battleCellOrNull(state.scenario().chart(), defender.type(),
                        CombatKind.FIRE1) != null;
    }

    /**
     * Fortified City: a Town/Fort hex held by a side with NO_CLOSE_OR_CHARGE_INTO
     * cannot be targeted by Close Combat or Charge (Ambush included), and
     * neither can a hex named by the hex-scoped fortified-city directive,
     * whoever occupies it.
     */
    private boolean fortifiedAgainstCloseOrCharge(Hex targetHex) {
        List<Unit> occupants = state.aliveUnitsAt(targetHex);
        if (occupants.isEmpty()) return false;
        // Hex-scoped Fortified City (fortified-city directive): this hex alone,
        // whoever occupies it; other Town/Fort hexes do not count.
        if (state.scenario().fortifiedCityHexes().contains(targetHex)) return true;
        Side holder = occupants.get(0).side();
        TerrainType terrain = state.terrainAt(targetHex);
        for (SsrEffect e : ssrEffects(holder)) {
            if (!e.def().effectCode().equals("NO_CLOSE_OR_CHARGE_INTO")) continue;
            boolean terrainListed = java.util.Arrays.stream(e.def().param(0).split(","))
                    .anyMatch(t -> t.equals(terrain.name()));
            boolean scopeOk = occupants.stream().anyMatch(u ->
                    (e.assignment().scopeTypes().isEmpty()
                            || e.assignment().scopeTypes().contains(u.type()))
                    && (e.assignment().nationality() == null
                            || e.assignment().nationality().equals(u.nationality())));
            if (terrainListed && scopeOk) return true;
        }
        return false;
    }

    /** Scenario immobility (units immobile for the first turns). */
    private boolean immobile(Unit unit) {
        return state.scenario().immobile().stream().anyMatch(im ->
                im.side().equals(unit.side()) && im.type() == unit.type()
                        && state.turn() <= im.throughTurn());
    }

    /** Scenario ignore-entrenchment scope (scoped units). */
    private boolean ignoresEntrenchment(Unit unit) {
        return unit != null && state.scenario().ignoreEntrenchment().stream()
                .anyMatch(rule -> rule.matches(unit));
    }


    // ------------------------------------------------- optional nationality rules

    /** Nationality rule active for this unit (toggle on, not scenario-excepted). */
    private boolean natRule(Unit unit, String rule) {
        return state.optionalRules().nationalityRules()
                && !state.scenario().optionalRuleExcepted(unit.nationality(), rule);
    }

    private boolean natIs(Unit unit, String nationality, String rule) {
        return natRule(unit, rule) && nationality.equals(unit.nationality());
    }

    /** France Improved Bayonet Doctrine applies from 1693-10-04 on. */
    private boolean franceImprovedBayonet() {
        return state.scenario().date() != null
                && !state.scenario().date().isBefore(java.time.LocalDate.of(1693, 10, 4));
    }

    /** Withdraw morale DRM from nationality rules (stacks with core DR/HU DRM). */
    private List<GameEvent.Modifier> withdrawNatModifiers(Unit unit) {
        List<GameEvent.Modifier> out = new ArrayList<>();
        if (unit.unitClass() != UnitClass.HORSEMEN) return out;
        if (natIs(unit, "AUSTRIA", "HORSEMEN_WITHDRAWAL")) {
            out.add(new GameEvent.Modifier("Austrian Horsemen Withdrawal", -1));
        }
        if (natIs(unit, "TURKEY", "HORSEMEN_WITHDRAWAL")) {
            out.add(new GameEvent.Modifier("Turkish Horsemen Withdrawal", -2));
        }
        if (unit.type() == UnitType.HU && natIs(unit, "RUSSIA", "HUSSARS_WITHDRAWAL")) {
            out.add(new GameEvent.Modifier("Russian Hussars Withdrawal", -2));
        }
        return out;
    }

    /** Jacobite Charismatic Leadership: leader stacked with HL raises its morale by 2. */
    private int charismaticLeadershipBonus(Unit unit) {
        if (unit.type() != UnitType.HL || !natIs(unit, "JACOBITE", "CHARISMATIC_LEADERSHIP")) return 0;
        boolean leaderPresent = state.aliveLeadersAt(unit.hex()).stream()
                .anyMatch(l -> l.side().equals(unit.side()));
        return leaderPresent ? 2 : 0;
    }

    private void requireMobile(Unit unit, String action) {
        if (immobile(unit)) {
            throw new Exceptions.IllegalCommandException(
                    unit + " may not move through turn "
                            + state.scenario().immobile().stream()
                                    .filter(im -> im.side().equals(unit.side()) && im.type() == unit.type())
                                    .mapToInt(ScenarioDef.Immobility::throughTurn).max().orElse(0)
                            + " (scenario special rule), so it cannot " + action);
        }
    }

    private int effectiveCost(String action, Unit unit) {
        // CAP cost may depend on unit type (Close Combat: 3 for MI/Infantry, else 2).
        int cost = unit == null
                ? state.charts().requireActionCap(action)
                : state.charts().requireActionCap(action, unit.type());
        // SSR MOVE_CAP_COST override (Rigid Artillery: AR Move costs 2 CAP).
        if (unit != null && action.equals("MOVE")) {
            for (SsrEffect e : ssrEffects(unit.side())) {
                if (e.def().effectCode().equals("MOVE_CAP_COST")
                        && ssrAppliesTo(e, e.def().param(1), unit)) {
                    cost = e.def().intParam(0);
                }
            }
        }
        if (unit != null && action.equals("CLOSE")) {
            // Ga Pa (Sweden) and Improved Bayonet Doctrine (France from
            // 1693) initiate Close Combat for 2 CAP.
            if (natIs(unit, "SWEDEN", "GA_PA")) cost = Math.min(cost, 2);
            if (unit.unitClass() == UnitClass.INFANTRY
                    && natIs(unit, "FRANCE", "IMPROVED_BAYONET_DOCTRINE")
                    && franceImprovedBayonet()) cost = Math.min(cost, 2);
        }
        if (unit != null && state.capReductionUnitId() != null && state.capReductionUnitId() == unit.id()) {
            cost = Math.max(0, cost - 1);
        }
        return cost;
    }

    /**
     * CAP cost of a command in the current state, without submitting it
     * (AI tactician / UI). Includes SSR cost overrides and a declared CAP
     * reduction for the acting unit. ResolveDecision and seize commands
     * cost 0 CAP from the pool (seize pays 1 stored CAP instead).
     */
    public int capCost(Command command) {
        if (command instanceof Command.MoveUnit c) return effectiveCost("MOVE", state.unitById(c.unitId()));
        if (command instanceof Command.EscapeUnit c) return effectiveCost("MOVE", state.unitById(c.unitId()));
        if (command instanceof Command.Fire c) return effectiveCost("FIRE", state.unitById(c.unitId()));
        if (command instanceof Command.Skirmish c) return effectiveCost("SKIRMISH", state.unitById(c.unitId()));
        if (command instanceof Command.CloseCombat c) return effectiveCost("CLOSE", state.unitById(c.unitId()));
        if (command instanceof Command.Charge c) return effectiveCost("CHARGE", state.unitById(c.unitId()));
        if (command instanceof Command.HighlandMove) return 4;
        if (command instanceof Command.MoveLeader) return 0;
        if (command instanceof Command.MoveBaggage) return state.charts().requireActionCap("BAGGAGE_MOVE");
        if (command instanceof Command.Rally c) {
            Leader leader = state.leaderById(c.leaderId());
            return leader.charismatic() ? 0 : state.charts().requireActionCap("RALLY");
        }
        return 0; // EndTurn, UseCapReduction, ResolveDecision, seize attempt/decline
    }

    /** Expected CAP bonus of the turn-start D6 roll (1->1, 2-4->2, 5-6->3). */
    public static double expectedCapBonus() { return (1 + 2 + 2 + 2 + 3 + 3) / 6.0; }

    /**
     * Exact probability that a morale check for {@code unit} passes, using the
     * same effective-MP computation as {@link #moraleCheckDetailed} (terrain
     * bonus gated by core rule 2 against {@code contextHex}, leader bonus,
     * Elite -1 DRM, natural 6 always fails) plus an extra DRM sum. Lets the
     * AI price morale outcomes without reimplementing the maths.
     */
    public double moralePassProbability(Unit unit, Integer effectiveMpOverride,
                                        Hex contextHex, int extraDrm) {
        int terrainBonus = terrainEffectsApply(unit.hex(), contextHex)
                && !(state.terrainAt(unit.hex()) == TerrainType.ENTRENCHMENT
                        && ignoresEntrenchment(unit))
                ? state.charts().terrainDef(state.terrainAt(unit.hex())).requireMoraleBonus() : 0;
        int leaderBonus = state.aliveLeadersAt(unit.hex()).stream()
                .filter(l -> l.side().equals(unit.side())
                        && (l.foreignLeaderExempt() || l.nationality().equals(unit.nationality())))
                .mapToInt(Leader::rating).max().orElse(0);
        int drm = extraDrm + (unit.type() == UnitType.EL ? -1 : 0);
        int effectiveMp = (effectiveMpOverride != null ? effectiveMpOverride : unit.mp())
                + terrainBonus + leaderBonus + charismaticLeadershipBonus(unit);
        int passes = 0;
        for (int die = 1; die <= 6; die++) {
            if (die != 6 && die + drm <= effectiveMp) passes++;
        }
        return passes / 6.0;
    }

    /**
     * Probability that a leader in a hex taking a combat dice pool of
     * {@code diceCount} D10 becomes a casualty: a natural 5 among the dice
     * triggers a check that kills on 1/6 (see leader casualty resolution).
     * Approximation when several leaders share the hex (each is checked);
     * exact for the common single-leader case the AI prices.
     */
    public static double leaderCasualtyProbability(int diceCount) {
        if (diceCount <= 0) return 0.0;
        return (1.0 - Math.pow(0.9, diceCount)) / 6.0;
    }

    private void payCap(String action, Unit unit) {
        int cost = effectiveCost(action, unit);
        if (state.capAvailable() < cost) {
            throw new Exceptions.IllegalCommandException(
                    "Not enough CAP for " + action + " (needs " + cost + ", has " + state.capAvailable() + ")");
        }
        state.setCapAvailable(state.capAvailable() - cost);
        if (unit != null && action.equals("CLOSE")) {
            // Ga Pa (Sweden) and Improved Bayonet Doctrine (France from
            // 1693) initiate Close Combat for 2 CAP.
            if (natIs(unit, "SWEDEN", "GA_PA")) cost = Math.min(cost, 2);
            if (unit.unitClass() == UnitClass.INFANTRY
                    && natIs(unit, "FRANCE", "IMPROVED_BAYONET_DOCTRINE")
                    && franceImprovedBayonet()) cost = Math.min(cost, 2);
        }
        if (unit != null && state.capReductionUnitId() != null && state.capReductionUnitId() == unit.id()) {
            state.setCapReductionUnitId(null);
        }
    }

    private void useCapReduction(Command.UseCapReduction c, List<GameEvent> events) {
        Unit unit = requireActiveUnit(c.unitId());
        if (state.capReductionUsedThisTurn()) {
            throw new Exceptions.IllegalCommandException("CAP reduction already used this turn");
        }
        if (state.capAvailable() <= 0) {
            throw new Exceptions.IllegalCommandException("CAP reduction must be declared before CAP reaches 0");
        }
        Leader ac = state.armyCommander(state.activeSide());
        if (ac == null) throw new Exceptions.IllegalCommandException("No Army Commander");
        Hex acStart = state.turnStartLeaderHex(ac.id());
        if (!acStart.equals(state.turnStartUnitHex(unit.id()))) {
            throw new Exceptions.IllegalCommandException("Unit did not begin the turn in the Army Commander's hex");
        }
        state.setCapReductionUsedThisTurn(true);
        state.setCapReductionUnitId(unit.id());
        events.add(new GameEvent.CapReductionDeclared(unit.id()));
    }

    private Unit requireActiveUnit(int unitId) {
        Unit u = state.unitById(unitId);
        if (!u.alive()) throw new Exceptions.IllegalCommandException(
                u + (u.escaped() ? " has escaped off the map" : " is eliminated"));
        if (!u.side().equals(state.activeSide())) {
            throw new Exceptions.IllegalCommandException(u + " does not belong to the active side " + state.activeSide());
        }
        if (u.actedThisTurn()) throw new Exceptions.IllegalCommandException(u + " has already acted this turn");
        return u;
    }

    private void setPending(PendingDecision decision, List<GameEvent> events) {
        state.setPending(decision);
        events.add(new GameEvent.DecisionRequested(decision.decidingSide(), decision.description(), decision.options()));
    }

    // ------------------------------------------------ terrain effect gating

    /**
     * Whether the directional/relational terrain effects (Combat In/Out DRM
     * and Morale Bonus) of {@code hex} apply against a counterpart in
     * {@code otherHex} (the attacker for Combat In/morale, the target for
     * Combat Out). Core rule 2: Entrenchment effects apply only across its
     * three hexsides; Hill effects apply hill-to-hill unless the scenario
     * overrides with {@code hill-effects always}. Stacking limit, LOS
     * blocking and (for Hill) stop-movement are intrinsic to the hex and are
     * not gated here; Entrenchment stop-movement is gated by entry side (see
     * {@link #stopsMovement(Hex, Hex)}). A null counterpart means no
     * direction/relation is known, so gated effects do not apply (callers
     * that know the attacker must pass its hex).
     */
    boolean terrainEffectsApply(Hex hex, Hex otherHex) {
        TerrainType terrain = state.terrainAt(hex);
        if (terrain == TerrainType.ENTRENCHMENT) {
            Integer facing = state.scenario().facingAt(hex);
            if (facing == null) {
                throw new Exceptions.UnknownDataException(
                        "ENTRENCHMENT at " + hex + " has no facing in scenario data; refusing to guess its hexsides");
            }
            return otherHex != null && HexGrid.acrossHexsides(hex, facing, otherHex);
        }
        if (terrain == TerrainType.HILL) {
            if (state.scenario().hillEffects() == ScenarioDef.HillEffects.ALWAYS) return true;
            return otherHex != null && state.terrainAt(otherHex) == TerrainType.HILL;
        }
        return true;
    }

    /** Why a gated terrain effect was withheld, for modifier sources in previews/logs. */
    private String terrainGateReason(Hex hex) {
        return switch (state.terrainAt(hex)) {
            case ENTRENCHMENT -> "unprotected hexside";
            case HILL -> "not hill-to-hill";
            default -> "not applicable";
        };
    }

    /**
     * Combat In/Out DRM of {@code hex} against {@code otherHex}, as a named
     * modifier, or null when the chart value is 0. A non-zero value withheld
     * by the entrenchment-hexside / hill-to-hill restriction is returned as a
     * 0 modifier naming the reason, so previews and logs show the source.
     */
    private GameEvent.Modifier terrainDrm(String label, Hex hex, Hex otherHex, boolean combatIn) {
        return terrainDrm(label, hex, otherHex, combatIn, null);
    }

    /**
     * As above, with the unit whose combat this is. An ignore-entrenchment
     * unit ignores Entrenchment Combat In/Out for itself: attacking into an
     * Entrenchment, its Combat In is withheld; firing/close-combating out of
     * one, its Combat Out is withheld; and Combat In into its own hex is
     * withheld when every occupant ignores Entrenchment (a mixed stack keeps
     * the benefit for the occupants that do not ignore it). The withheld
     * modifier is named, not dropped.
     */
    private GameEvent.Modifier terrainDrm(String label, Hex hex, Hex otherHex, boolean combatIn,
                                          Unit unit) {
        TerrainType terrain = state.terrainAt(hex);
        ChartData.TerrainDef def = state.charts().terrainDef(terrain);
        int value = combatIn ? def.requireCombatIn() : def.requireCombatOut();
        if (value == 0) return null;
        if (terrain == TerrainType.ENTRENCHMENT
                && ((unit != null && ignoresEntrenchment(unit))
                        || (combatIn && !state.aliveUnitsAt(hex).isEmpty()
                                && state.aliveUnitsAt(hex).stream()
                                        .allMatch(this::ignoresEntrenchment)))) {
            // Combat Out is always the attacker's own hex and Combat In the
            // target hex, so an ignoring attacker withholds either; Combat In
            // is also withheld when every occupant ignores the works (they
            // forgo its protection), while a mixed stack keeps the benefit.
            return new GameEvent.Modifier(label + " (ENTRENCHMENT, ignored)", 0);
        }
        if (!terrainEffectsApply(hex, otherHex)) {
            return new GameEvent.Modifier(
                    label + " (" + terrain + ", " + terrainGateReason(hex) + ")", 0);
        }
        return new GameEvent.Modifier(label + " (" + terrain + ")", value);
    }

    /**
     * Stop-movement on entering {@code hex} from {@code fromHex}. Entrenchment
     * works only impede crossing their three hexsides, so entering across an
     * unprotected side does not stop movement; every other terrain's red X
     * is intrinsic unless the scenario overrides it with terrain-effects
     * (Swamp stop false, so movement and charge paths may pass
     * through Swamp; its combat/morale/stacking effects are retained).
     * A null {@code fromHex} (no entry direction) is treated as crossing
     * the works.
     */
    private boolean stopsMovement(Hex hex, Hex fromHex) {
        ScenarioDef.TerrainEffectOverride override =
                state.scenario().terrainEffectOverrides().get(state.terrainAt(hex));
        boolean stop = override != null && override.stop() != null
                ? override.stop()
                : state.charts().terrainDef(state.terrainAt(hex)).requireStop();
        if (!stop) return false;
        if (state.terrainAt(hex) == TerrainType.ENTRENCHMENT && fromHex != null) {
            return terrainEffectsApply(hex, fromHex);
        }
        return true;
    }

    /** Stop-movement for a specific unit: ignore-entrenchment units are not stopped by works. */
    private boolean stopsMovementFor(Unit unit, Hex hex, Hex fromHex) {
        if (state.terrainAt(hex) == TerrainType.ENTRENCHMENT && ignoresEntrenchment(unit)) {
            return false;
        }
        return stopsMovement(hex, fromHex);
    }

    // --------------------------------------------------- impassable terrain

    private boolean isImpassable(Hex hex) {
        return state.scenario().impassableTerrain().contains(state.terrainAt(hex));
    }

    /**
     * Scenario impassable rule ("River hexes are impassable. Units may enter
     * the hex but not cross the hex"): entering impassable terrain and
     * moving along it are allowed; leaving it is allowed only back to the
     * entry side -- the hex entered from, or a hex adjacent to it (the same
     * bank). Leaving to any other non-impassable hex is crossing and is
     * forbidden for voluntary and forced movement alike (Move, Skirmish
     * move, Charge path, Retreat/Withdraw/displacement, Advance, leader
     * movement and leader free-withdraw). Lone-leader placement is not
     * movement through hexes and is exempt. A piece that starts the scenario
     * in impassable terrain has no entry hex; its first exit is unrestricted.
     * Returns why the step crosses, or null if allowed.
     */
    private String crossingProblem(Hex from, Hex entryHex, Hex destination) {
        if (!isImpassable(from) || isImpassable(destination)) return null;
        if (entryHex == null) return null;
        if (destination.equals(entryHex) || HexGrid.adjacent(destination, entryHex)) return null;
        return "impassable " + state.terrainAt(from) + " at " + from
                + " may be entered but not crossed (entered from " + entryHex + ")";
    }

    /** Entry-hex state after a step, for path simulation and real moves. */
    private Hex entryAfterStep(Hex from, Hex entryHex, Hex destination) {
        if (!isImpassable(destination)) return null;
        if (!isImpassable(from)) return from;
        return entryHex;
    }

    /** Impassable entry-hex state after following {@code path} from {@code start}. */
    private Hex entryAfterPath(Hex start, Hex entryHex, List<Hex> path) {
        Hex at = start;
        Hex entry = entryHex;
        for (Hex step : path) {
            entry = entryAfterStep(at, entry, step);
            at = step;
        }
        return entry;
    }

    private void moveUnitTo(Unit unit, Hex destination) {
        unit.setImpassableEntryHex(entryAfterStep(unit.hex(), unit.impassableEntryHex(), destination));
        unit.setHex(destination);
    }

    private void moveLeaderTo(Leader leader, Hex destination) {
        leader.setImpassableEntryHex(
                entryAfterStep(leader.hex(), leader.impassableEntryHex(), destination));
        leader.setHex(destination);
    }

    // ---------------------------------------------- stacking / movement rules

    /**
     * Why {@code unit} may not end a step in {@code hex}, or null if legal.
     * {@code occupants} are the alive units that would be there besides the mover.
     * Baggage trains in the hex occupy one stacking slot each and may never
     * stack with Infantry; an enemy train does not block entry at all, because
     * the entering unit captures (destroys) it instead (see captureBaggageAt).
     * Throws UnknownDataException if the terrain stacking limit is unknown.
     */
    private String stackingProblem(Unit unit, Hex hex, List<Unit> occupants) {
        for (Unit o : occupants) {
            if (!o.side().equals(unit.side())) return "hex " + hex + " is occupied by enemy units";
        }
        List<BaggageTrain> friendlyBaggage = state.aliveBaggageAt(hex).stream()
                .filter(b -> b.side().equals(unit.side())).toList();
        if (!friendlyBaggage.isEmpty() && unit.unitClass() == UnitClass.INFANTRY) {
            return "baggage may never stack with Infantry at " + hex;
        }
        int limit = state.charts().terrainDef(state.terrainAt(hex)).requireStacking();
        if (occupants.size() + friendlyBaggage.size() + 1 > limit) {
            return "stacking limit " + limit + " exceeded at " + hex + " (" + state.terrainAt(hex) + ")";
        }
        for (Unit o : occupants) {
            if (o.unitClass() == unit.unitClass()) {
                return "two " + unit.unitClass() + " units may not stack at " + hex;
            }
        }
        return null;
    }

    /**
     * Capture check after a unit enters a hex by any means (Move, Skirmish
     * move, Charge approach, advance, Retreat/Withdraw/displacement): every
     * enemy baggage train there is destroyed and the unit's side scores its
     * VP permanently. Leaders entering a baggage hex do not capture it, and
     * baggage movement never captures (only units capture).
     */
    private void captureBaggageAt(Unit unit, List<GameEvent> events) {
        for (BaggageTrain b : state.aliveBaggageAt(unit.hex())) {
            if (b.side().equals(unit.side())) continue;
            b.setDestroyed(true);
            state.addVpFromEliminations(unit.side(), b.vp());
            events.add(new GameEvent.BaggageCaptured(b.id(), unit.id(), unit.side(), b.vp(), b.hex()));
        }
    }

    private List<Unit> occupantsExcept(Hex hex, Unit mover) {
        return state.aliveUnitsAt(hex).stream().filter(u -> u.id() != mover.id()).toList();
    }

    /** Validates a whole unit path before anything moves. Returns nothing; throws on illegality. */
    private void validateUnitPath(Unit unit, List<Hex> path, int allowance) {
        if (path.isEmpty()) throw new Exceptions.IllegalCommandException("Empty move path");
        if (path.size() > allowance) {
            throw new Exceptions.IllegalCommandException(
                    unit.type().code() + " may move " + allowance + " hex(es), path has " + path.size());
        }
        Hex at = unit.hex();
        Hex entryHex = unit.impassableEntryHex();
        for (int i = 0; i < path.size(); i++) {
            Hex step = path.get(i);
            if (!HexGrid.onBoard(step)) throw new Exceptions.IllegalCommandException("Path leaves the board at " + step);
            if (!HexGrid.adjacent(at, step)) {
                throw new Exceptions.IllegalCommandException("Path step " + at + " -> " + step + " is not adjacent");
            }
            String crossing = crossingProblem(at, entryHex, step);
            if (crossing != null) throw new Exceptions.IllegalCommandException("Illegal move: " + crossing);
            entryHex = entryAfterStep(at, entryHex, step);
            String problem = stackingProblem(unit, step, occupantsExcept(step, unit));
            if (problem != null) throw new Exceptions.IllegalCommandException("Illegal move: " + problem);
            boolean stop = stopsMovementFor(unit, step, at);
            if (stop && i < path.size() - 1) {
                throw new Exceptions.IllegalCommandException(
                        "Stop terrain at " + step + " (" + state.terrainAt(step) + ") ends movement");
            }
            at = step;
        }
    }

    private void moveUnit(Command.MoveUnit c, List<GameEvent> events) {
        Unit unit = requireActiveUnit(c.unitId());
        requireMobile(unit, "Move");
        int allowance = state.charts().requireMovement(unit.type());
        validateUnitPath(unit, c.path(), allowance);
        payCap("MOVE", unit);
        unit.setActedThisTurn(true);
        executeMoveSteps(unit, c.path(), events);
    }

    /**
     * Escape off the map from a scenario exit hex: a Move action (normal Move
     * CAP cost, including any MOVE_CAP_COST SSR and CAP reduction; counts as
     * the unit's action, immobility bars it, movement allowance 0 cannot).
     * The unit is removed from play, NOT eliminated: no VP to the enemy, and
     * it does not satisfy eliminate-all-units. No hex is entered, so the exit
     * step itself triggers no Ambush and captures no baggage; leaders and
     * baggage in the hex stay where they are.
     */
    private void escapeUnit(Command.EscapeUnit c, List<GameEvent> events) {
        Unit unit = requireActiveUnit(c.unitId());
        requireMobile(unit, "Escape");
        if (!state.scenario().exitHexesFor(unit.side()).contains(unit.hex())) {
            throw new Exceptions.IllegalCommandException(
                    unit + " is not on an exit hex for " + unit.side()
                            + " (exit hexes: " + state.scenario().exitHexesFor(unit.side()) + ")");
        }
        if (state.charts().requireMovement(unit.type()) < 1) {
            throw new Exceptions.IllegalCommandException(
                    unit.type().code() + " has movement allowance 0 and cannot escape");
        }
        payCap("MOVE", unit);
        unit.setActedThisTurn(true);
        Hex exitHex = unit.hex();
        if (state.overstackActive().contains(exitHex)) state.clearOverstack(exitHex);
        unit.setImpassableEntryHex(null);
        unit.setEscaped(true);
        events.add(new GameEvent.UnitEscaped(unit.id(), exitHex));
    }

    /**
     * Executes movement step by step, pausing for lone-leader placement ties and
     * ambush offers. The remaining path travels inside the pending decision.
     */
    private void executeMoveSteps(Unit unit, List<Hex> path, List<GameEvent> events) {
        executeMoveSteps(unit, path, events, null, null);
    }

    private void executeMoveSteps(Unit unit, List<Hex> path, List<GameEvent> events, Hex chargeTarget) {
        executeMoveSteps(unit, path, events, chargeTarget, null);
    }

    /**
     * @param chargeTarget        begin charge reactions when the path completes
     * @param skirmishFireTarget  fire at this hex when the path completes
     *                            (skirmish move-then-fire; pauses for ambush or
     *                            leader placement carry it in the decision)
     */
    private void executeMoveSteps(Unit unit, List<Hex> path, List<GameEvent> events,
                                  Hex chargeTarget, Hex skirmishFireTarget) {
        executeMoveSteps(unit, path, events, chargeTarget, skirmishFireTarget, List.of());
    }

    private void executeMoveSteps(Unit unit, List<Hex> path, List<GameEvent> events,
                                  Hex chargeTarget, Hex skirmishFireTarget,
                                  List<String> highlandRemaining) {
        Hex from = unit.hex();
        List<Hex> walked = new ArrayList<>();
        for (int i = 0; i < path.size(); i++) {
            Hex step = path.get(i);
            Hex previous = unit.hex();
            moveUnitTo(unit, step);
            captureBaggageAt(unit, events);
            walked.add(step);
            if (state.overstackActive().contains(previous)) state.clearOverstack(previous);
            // Lone enemy leaders are displaced immediately when an enemy unit enters.
            List<Leader> loneLeaders = state.aliveLeadersAt(step).stream()
                    .filter(l -> !l.side().equals(unit.side())).toList();
            boolean enemyUnitsPresent = state.aliveUnitsAt(step).stream()
                    .anyMatch(u -> !u.side().equals(unit.side()));
            if (!enemyUnitsPresent) {
                for (Leader leader : loneLeaders) {
                    List<Hex> rest = path.subList(i + 1, path.size());
                    if (!placeLoneLeader(leader, events, unit.id(), null, rest, null, null,
                            chargeTarget, skirmishFireTarget, null, highlandRemaining)) {
                        events.add(new GameEvent.UnitMoved(unit.id(), from, walked));
                        return; // paused on placement tie
                    }
                }
            }
            // Ambush offer: qualified defender adjacent to the hex just entered.
            List<Hex> rest = path.subList(i + 1, path.size());
            Unit ambusher = ambushCandidate(unit);
            if (ambusher != null) {
                events.add(new GameEvent.UnitMoved(unit.id(), from, walked));
                setPending(new PendingDecision.AmbushOffer(ambusher.side(), ambusher.id(), unit.id(),
                        rest, chargeTarget, skirmishFireTarget, highlandRemaining), events);
                return;
            }
        }
        events.add(new GameEvent.UnitMoved(unit.id(), from, walked));
        if (!unit.alive()) return;
        if (chargeTarget != null) beginChargeReactions(unit, chargeTarget, events);
        else if (skirmishFireTarget != null) beginSkirmishFire(unit, skirmishFireTarget, events);
        else if (!highlandRemaining.isEmpty()) executeHighlandMoves(highlandRemaining, events);
    }

    /**
     * Skirmish fire after the move (which may have paused for ambush or leader
     * placement and changed the board): the declared target is fired on if it
     * is still a legal fire target; otherwise the attacker chooses among the
     * currently legal targets or cancels (CAP already spent).
     */
    private void beginSkirmishFire(Unit unit, Hex targetHex, List<GameEvent> events) {
        List<Hex> legal = legalFireTargets(unit);
        if (legal.contains(targetHex)) {
            beginFire(unit, targetHex, null, events);
        } else if (!legal.isEmpty()) {
            setPending(new PendingDecision.TargetChoice(unit.side(), unit.id(), legal, true, null), events);
        } else {
            events.add(new GameEvent.FireCancelled(unit.id(),
                    "declared skirmish target " + targetHex + " is no longer a legal fire target"));
        }
    }

    /** True if an ambush-achieved directive covers this unit on the current turn. */
    private boolean ambushAchieved(Unit unit) {
        return state.scenario().ambushAchieved().stream()
                .anyMatch(rule -> rule.matches(unit, state.turn()));
    }

    /** Light Footman (not Militia) or Hussar in Woods/Hill/Swamp adjacent to the mover, once per turn. */
    private Unit ambushCandidate(Unit mover) {
        // Ambush rolls Close Combat dice: a Fortified City hex cannot be targeted.
        if (fortifiedAgainstCloseOrCharge(mover.hex())) return null;
        for (Hex n : HexGrid.neighbors(mover.hex())) {
            TerrainType t = state.terrainAt(n);
            if (t != TerrainType.WOODS && t != TerrainType.HILL && t != TerrainType.SWAMP) continue;
            for (Unit u : state.aliveUnitsAt(n)) {
                if (u.side().equals(mover.side())) continue;
                if (state.ambushUsedThisTurn().contains(u.id())) continue;
                boolean qualified = (u.unitClass() == UnitClass.LIGHT_FOOTMEN && u.type() != UnitType.MI)
                        || u.type() == UnitType.HU
                        // ambush-achieved also makes matching units eligible
                        // ambushers for its duration (militia ambushers, who
                        // normally cannot ambush at all); qualifying terrain,
                        // adjacency and once-per-turn still apply.
                        || ambushAchieved(u);
                if (qualified) return u;
            }
        }
        return null;
    }

    /**
     * Places a lone leader with the nearest friendly unit. Returns false if paused
     * on a distance tie (pending decision set). If no friendly unit exists the
     * leader stays put.
     */
    private boolean placeLoneLeader(Leader leader, List<GameEvent> events,
                                    Integer advanceUnitId, Hex advanceInto, List<Hex> remainingMovePath) {
        return placeLoneLeader(leader, events, advanceUnitId, advanceInto, remainingMovePath,
                null, null, null, null, null);
    }

    private boolean placeLoneLeader(Leader leader, List<GameEvent> events,
                                    Integer advanceUnitId, Hex advanceInto, List<Hex> remainingMovePath,
                                    Contexts.CombatContext afterPlacement, Contexts.CloseContext closeAfter,
                                    Hex chargeTargetAfterMove, Hex skirmishFireTargetAfterMove,
                                    Contexts.RetreatContext retreatAfter) {
        return placeLoneLeader(leader, events, advanceUnitId, advanceInto, remainingMovePath,
                afterPlacement, closeAfter, chargeTargetAfterMove, skirmishFireTargetAfterMove,
                retreatAfter, List.of());
    }
    private boolean placeLoneLeader(Leader leader, List<GameEvent> events,
                                    Integer advanceUnitId, Hex advanceInto, List<Hex> remainingMovePath,
                                    Contexts.CombatContext afterPlacement, Contexts.CloseContext closeAfter,
                                    Hex chargeTargetAfterMove, Hex skirmishFireTargetAfterMove,
                                    Contexts.RetreatContext retreatAfter,
                                    List<String> highlandRemaining) {
        Map<Hex, Integer> distByHex = new HashMap<>();
        for (Unit u : state.units()) {
            if (u.alive() && u.side().equals(leader.side())) {
                distByHex.merge(u.hex(), HexGrid.distance(leader.hex(), u.hex()), Math::min);
            }
        }
        if (distByHex.isEmpty()) return true;
        int best = distByHex.values().stream().mapToInt(Integer::intValue).min().orElseThrow();
        List<Hex> candidates = distByHex.entrySet().stream()
                .filter(e -> e.getValue() == best).map(Map.Entry::getKey)
                .sorted(Comparator.comparing(HexGrid::label)).toList();
        if (candidates.size() == 1) {
            Hex from = leader.hex();
            moveLeaderTo(leader, candidates.get(0));
            events.add(new GameEvent.LeaderDisplaced(leader.id(), from, candidates.get(0), "lone leader displaced"));
            return true;
        }
        setPending(new PendingDecision.LeaderPlacementTie(leader.side(), leader.id(), candidates,
                advanceUnitId, advanceInto, remainingMovePath, afterPlacement, closeAfter,
                chargeTargetAfterMove, skirmishFireTargetAfterMove, retreatAfter,
                highlandRemaining), events);
        return false;
    }

    /** BFS reachable destinations with one legal path each, for legalCommands(). */
    private List<List<Hex>> reachablePaths(Unit unit) {
        int allowance = state.charts().requireMovement(unit.type());
        Map<Hex, List<Hex>> best = new HashMap<>();
        java.util.Set<String> visitedStates = new java.util.HashSet<>();
        Queue<List<Hex>> queue = new ArrayDeque<>();
        queue.add(List.of());
        List<List<Hex>> out = new ArrayList<>();
        while (!queue.isEmpty()) {
            List<Hex> path = queue.poll();
            Hex at = path.isEmpty() ? unit.hex() : path.get(path.size() - 1);
            if (path.size() >= allowance) continue;
            boolean atStop = !path.isEmpty() && stopsMovementFor(unit, at,
                    path.size() >= 2 ? path.get(path.size() - 2) : unit.hex());
            if (atStop) continue;
            Hex entryHex = entryAfterPath(unit.hex(), unit.impassableEntryHex(), path);
            for (Hex n : HexGrid.neighbors(at)) {
                if (n.equals(unit.hex())) continue;
                if (crossingProblem(at, entryHex, n) != null) continue;
                if (stackingProblem(unit, n, occupantsExcept(n, unit)) != null) continue;
                List<Hex> next = new ArrayList<>(path);
                next.add(n);
                if (!best.containsKey(n)) {
                    best.put(n, next);
                    out.add(next);
                }
                String stateKey = n + "|" + entryAfterStep(at, entryHex, n);
                if (visitedStates.add(stateKey)) queue.add(next);
            }
        }
        return out;
    }

    private void moveLeader(Command.MoveLeader c, List<GameEvent> events) {
        Leader leader = state.leaderById(c.leaderId());
        if (!leader.alive()) throw new Exceptions.IllegalCommandException(leader + " is eliminated");
        if (!leader.side().equals(state.activeSide())) {
            throw new Exceptions.IllegalCommandException(leader + " does not belong to the active side");
        }
        if (leader.actedThisTurn()) throw new Exceptions.IllegalCommandException(leader + " has already acted this turn");
        if (c.path().isEmpty()) throw new Exceptions.IllegalCommandException("Empty leader move path");
        int allowance = leaderMoveAllowance(leader);
        if (c.path().size() > allowance) {
            Integer limit = state.scenario().leaderMoveLimit(leader.name());
            throw new Exceptions.IllegalCommandException(limit != null && limit < LEADER_MOVE_ALLOWANCE
                    ? leader.name() + " may only move " + limit + " hex(es) per turn (scenario special rule)"
                    : "Leaders may move " + LEADER_MOVE_ALLOWANCE + " hexes");
        }
        Hex at = leader.hex();
        Hex leaderEntryHex = leader.impassableEntryHex();
        for (int i = 0; i < c.path().size(); i++) {
            Hex step = c.path().get(i);
            if (!HexGrid.onBoard(step) || !HexGrid.adjacent(at, step)) {
                throw new Exceptions.IllegalCommandException("Illegal leader path step " + at + " -> " + step);
            }
            String crossing = crossingProblem(at, leaderEntryHex, step);
            if (crossing != null) throw new Exceptions.IllegalCommandException("Illegal leader move: " + crossing);
            leaderEntryHex = entryAfterStep(at, leaderEntryHex, step);
            if (state.aliveUnitsAt(step).stream().anyMatch(u -> !u.side().equals(leader.side()))) {
                throw new Exceptions.IllegalCommandException("Leader may not enter enemy-occupied hex " + step);
            }
            boolean stop = stopsMovement(step, at);
            if (stop && i < c.path().size() - 1) {
                throw new Exceptions.IllegalCommandException("Stop terrain at " + step + " ends movement");
            }
            at = step;
        }
        payCap("LEADER_MOVE", null);
        leader.setActedThisTurn(true);
        leader.setMovedThisTurn(true);
        Hex from = leader.hex();
        for (Hex step : c.path()) moveLeaderTo(leader, step);
        events.add(new GameEvent.LeaderMoved(leader.id(), from, c.path()));
    }

    /**
     * Leader Move allowance: the general allowance, capped by a scenario
     * leader-move-limit for this named leader (Charles XII: 1). Only the
     * Leader Move action is limited; forced movement (lone-leader placement,
     * free withdraw with a withdrawing unit) is exempt.
     */
    private int leaderMoveAllowance(Leader leader) {
        Integer limit = state.scenario().leaderMoveLimit(leader.name());
        return limit == null ? LEADER_MOVE_ALLOWANCE : Math.min(LEADER_MOVE_ALLOWANCE, limit);
    }

    private List<List<Hex>> reachableLeaderPaths(Leader leader) {
        Map<Hex, List<Hex>> best = new HashMap<>();
        java.util.Set<String> visitedStates = new java.util.HashSet<>();
        Queue<List<Hex>> queue = new ArrayDeque<>();
        queue.add(List.of());
        List<List<Hex>> out = new ArrayList<>();
        while (!queue.isEmpty()) {
            List<Hex> path = queue.poll();
            Hex at = path.isEmpty() ? leader.hex() : path.get(path.size() - 1);
            if (path.size() >= leaderMoveAllowance(leader)) continue;
            try {
                if (!path.isEmpty() && stopsMovement(at,
                        path.size() >= 2 ? path.get(path.size() - 2) : leader.hex())) continue;
            } catch (Exceptions.UnknownDataException e) { continue; }
            Hex entryHex = entryAfterPath(leader.hex(), leader.impassableEntryHex(), path);
            for (Hex n : HexGrid.neighbors(at)) {
                if (n.equals(leader.hex())) continue;
                if (crossingProblem(at, entryHex, n) != null) continue;
                if (state.aliveUnitsAt(n).stream().anyMatch(u -> !u.side().equals(leader.side()))) continue;
                List<Hex> next = new ArrayList<>(path);
                next.add(n);
                if (!best.containsKey(n)) {
                    best.put(n, next);
                    out.add(next);
                }
                String stateKey = n + "|" + entryAfterStep(at, entryHex, n);
                if (visitedStates.add(stateKey)) queue.add(next);
            }
        }
        return out;
    }

    // ---------------------------------------------------------- baggage train

    /**
     * Why this baggage train may not move into {@code destination}, or null if
     * legal (adjacency/CAP/acted are checked by the caller): no Swamp or River
     * entry (Bridge allowed), scenario impassable-terrain crossing rule as for
     * units, no entry into enemy-occupied hexes, never stack with Infantry,
     * and the train occupies one stacking slot. Throws UnknownDataException
     * if the terrain stacking limit is unknown.
     */
    private String baggageMoveProblem(BaggageTrain baggage, Hex destination) {
        TerrainType terrain = state.terrainAt(destination);
        if (terrain == TerrainType.SWAMP || terrain == TerrainType.RIVER) {
            return "baggage may not enter " + terrain + " at " + destination
                    + " (Swamp/River; Bridge is allowed)";
        }
        String crossing = crossingProblem(baggage.hex(), baggage.impassableEntryHex(), destination);
        if (crossing != null) return crossing;
        List<Unit> occupants = state.aliveUnitsAt(destination);
        for (Unit o : occupants) {
            if (!o.side().equals(baggage.side())) {
                return "hex " + destination + " is occupied by enemy units";
            }
            if (o.unitClass() == UnitClass.INFANTRY) {
                return "baggage may never stack with Infantry at " + destination;
            }
        }
        long otherBaggage = state.aliveBaggageAt(destination).stream()
                .filter(b -> b.id() != baggage.id()).count();
        int limit = state.charts().terrainDef(terrain).requireStacking();
        if (occupants.size() + otherBaggage + 1 > limit) {
            return "stacking limit " + limit + " exceeded at " + destination + " (" + terrain + ")";
        }
        return null;
    }

    private void moveBaggage(Command.MoveBaggage c, List<GameEvent> events) {
        BaggageTrain baggage = state.baggageById(c.baggageId());
        if (!baggage.alive()) {
            throw new Exceptions.IllegalCommandException(baggage + " is destroyed");
        }
        if (!baggage.side().equals(state.activeSide())) {
            throw new Exceptions.IllegalCommandException(
                    baggage + " does not belong to the active side " + state.activeSide());
        }
        if (baggage.actedThisTurn()) {
            throw new Exceptions.IllegalCommandException(baggage + " has already acted this turn");
        }
        if (c.path().size() != 1) {
            throw new Exceptions.IllegalCommandException(
                    "Baggage moves exactly 1 hex, path has " + c.path().size());
        }
        Hex destination = c.path().get(0);
        if (!HexGrid.onBoard(destination) || !HexGrid.adjacent(baggage.hex(), destination)) {
            throw new Exceptions.IllegalCommandException(
                    "Illegal baggage move step " + baggage.hex() + " -> " + destination);
        }
        String problem = baggageMoveProblem(baggage, destination);
        if (problem != null) throw new Exceptions.IllegalCommandException("Illegal baggage move: " + problem);
        payCap("BAGGAGE_MOVE", null);
        baggage.setActedThisTurn(true);
        Hex from = baggage.hex();
        baggage.setImpassableEntryHex(
                entryAfterStep(from, baggage.impassableEntryHex(), destination));
        baggage.setHex(destination);
        events.add(new GameEvent.BaggageMoved(baggage.id(), from, c.path()));
    }

    // ------------------------------------------------------------------ rally

    /** Why this rally is illegal, or null. Plan 6.7 conditions. */
    private String rallyProblem(Leader leader, Unit unit) {
        if (!leader.alive() || !unit.alive()) return "leader or unit eliminated";
        if (!leader.side().equals(state.activeSide()) || !unit.side().equals(state.activeSide())) {
            return "not the active side";
        }
        if (leader.actedThisTurn()) return "leader has already acted";
        if (unit.actedThisTurn()) return "unit has already acted";
        if (unit.unitClass() == UnitClass.CANNONS) return "cannons cannot rally";
        if (unit.mp() >= unit.startMp()) return "unit is not reduced";
        if (!leader.hex().equals(unit.hex())) return "leader and unit are not in the same hex";
        if (!unit.hex().equals(state.turnStartUnitHex(unit.id()))) return "unit was not in this hex at turn start";
        if (!leader.hex().equals(state.turnStartLeaderHex(leader.id()))) return "leader was not in this hex at turn start";
        for (Hex n : HexGrid.neighbors(unit.hex())) {
            if (state.aliveUnitsAt(n).stream().anyMatch(u -> !u.side().equals(unit.side()))) {
                return "unit is adjacent to the enemy";
            }
        }
        int cost = leader.charismatic() ? 0 : state.charts().requireActionCap("RALLY");
        if (state.capAvailable() < cost) return "not enough CAP to rally";
        return null;
    }

    private void rally(Command.Rally c, List<GameEvent> events) {
        Leader leader = state.leaderById(c.leaderId());
        Unit unit = state.unitById(c.unitId());
        String problem = rallyProblem(leader, unit);
        if (problem != null) throw new Exceptions.IllegalCommandException("Illegal rally: " + problem);
        int cost = leader.charismatic() ? 0 : state.charts().requireActionCap("RALLY");
        state.setCapAvailable(state.capAvailable() - cost);
        leader.setActedThisTurn(true);
        leader.setRalliedThisTurn(true);
        unit.setActedThisTurn(true); // the rallied unit takes no other action
        unit.setMp(Math.min(unit.startMp(), unit.mp() + 1));
        events.add(new GameEvent.Rallied(leader.id(), unit.id(), unit.mp()));
    }

    // -------------------------------------------------------------- LOS/morale

    /**
     * LOS with spine rule. Intermediate terrain with unknown blocking and units in
     * intermediate hexes block (units: PROVISIONAL reading of plan 6.1 — verify
     * which units block). If the answer depends on an unknown terrain value, throws
     * UnknownDataException. LOS blocking (black border) is intrinsic to the
     * intervening hex: a Hill blocks fire through it hill-to-hill or not, and an
     * Entrenchment never blocks (chart value), whatever its facing. A
     * scenario terrain-effects blocksLos override replaces the chart value
     * (Swamp need not block LOS; units in the hex still block).
     */
    /** Chart LOS blocking for a hex, overridden by terrain-effects blocksLos if set. */
    private Boolean effectiveBlocksLos(Hex hex) {
        ScenarioDef.TerrainEffectOverride override =
                state.scenario().terrainEffectOverrides().get(state.terrainAt(hex));
        if (override != null && override.blocksLos() != null) return override.blocksLos();
        return state.charts().terrainDef(state.terrainAt(hex)).blocksLos();
    }

    public boolean hasLineOfSight(Hex a, Hex b) {
        java.util.function.Predicate<Hex> unknownAsClear = h -> {
            if (!state.aliveUnitsAt(h).isEmpty()) return true;
            Boolean blocks = effectiveBlocksLos(h);
            return blocks != null && blocks;
        };
        java.util.function.Predicate<Hex> unknownAsBlocking = h -> {
            if (!state.aliveUnitsAt(h).isEmpty()) return true;
            Boolean blocks = effectiveBlocksLos(h);
            return blocks == null || blocks;
        };
        boolean clearIfUnknownClear = HexGrid.hasLineOfSight(a, b, unknownAsClear);
        boolean clearIfUnknownBlocking = HexGrid.hasLineOfSight(a, b, unknownAsBlocking);
        if (clearIfUnknownClear != clearIfUnknownBlocking) {
            throw new Exceptions.UnknownDataException(
                    "LOS " + a + "->" + b + " depends on unknown terrain LOS-blocking values");
        }
        return clearIfUnknownClear;
    }

    /**
     * Morale check (plan 6.4): D6 modified, over MP modified by terrain bonus and
     * the highest same-nationality leader rating in the hex, fails. Natural 6 always
     * fails; Elite Infantry has -1 DRM. Foreign leaders give no bonus, unless
     * the scenario exempts the leader from the foreign-leaders rule. The terrain
     * Morale Bonus is gated by core rule 2 (entrenchment hexsides, hill-to-hill):
     * {@code contextHex} is the opposing hex the check is made against (usually
     * the attacker's); with no context, gated bonuses do not apply.
     */
    public record MoraleResult(boolean passed, int die, int modifiedRoll, int effectiveMp) {}

    public boolean moraleCheck(Unit unit, String reason, Integer effectiveMpOverride, List<GameEvent> events) {
        return moraleCheck(unit, reason, effectiveMpOverride, null, events);
    }

    public boolean moraleCheck(Unit unit, String reason, Integer effectiveMpOverride,
                               Hex contextHex, List<GameEvent> events) {
        return moraleCheckDetailed(unit, reason, effectiveMpOverride, List.of(), contextHex, events).passed();
    }

    public MoraleResult moraleCheckDetailed(Unit unit, String reason, Integer effectiveMpOverride,
                                            List<GameEvent.Modifier> extraModifiers, List<GameEvent> events) {
        return moraleCheckDetailed(unit, reason, effectiveMpOverride, extraModifiers, null, events);
    }

    public MoraleResult moraleCheckDetailed(Unit unit, String reason, Integer effectiveMpOverride,
                                            List<GameEvent.Modifier> extraModifiers, Hex contextHex,
                                            List<GameEvent> events) {
        // An ignore-entrenchment unit gets no Entrenchment morale bonus when
        // defending in the works. (An ignoring attacker does not remove the
        // defender's bonus: that bonus is the defender's effect, not the
        // attacker's; Combat In is what the attacker ignores.)
        int terrainBonus = terrainEffectsApply(unit.hex(), contextHex)
                && !(state.terrainAt(unit.hex()) == TerrainType.ENTRENCHMENT
                        && ignoresEntrenchment(unit))
                ? state.charts().terrainDef(state.terrainAt(unit.hex())).requireMoraleBonus() : 0;
        int leaderBonus = state.aliveLeadersAt(unit.hex()).stream()
                .filter(l -> l.side().equals(unit.side())
                        && (l.foreignLeaderExempt() || l.nationality().equals(unit.nationality())))
                .mapToInt(Leader::rating).max().orElse(0);
        List<GameEvent.Modifier> modifiers = new ArrayList<>();
        if (unit.type() == UnitType.EL) modifiers.add(new GameEvent.Modifier("Elite Infantry", -1));
        modifiers.addAll(extraModifiers);
        int die = dice.rollD6();
        int modified = die + modifiers.stream().mapToInt(GameEvent.Modifier::value).sum();
        int effectiveMp = (effectiveMpOverride != null ? effectiveMpOverride : unit.mp()) + terrainBonus + leaderBonus
                + charismaticLeadershipBonus(unit);
        boolean passed = die != 6 && modified <= effectiveMp;
        events.add(new GameEvent.MoraleCheck(unit.id(), die, modifiers, modified, effectiveMp, passed, reason));
        return new MoraleResult(passed, die, modified, effectiveMp);
    }

    // ------------------------------------------------------------ fire combat

    private List<Hex> legalFireTargets(Unit attacker) {
        List<Hex> out = new ArrayList<>();
        if (cannotFire(attacker)) return out;
        int nearest = Integer.MAX_VALUE;
        Map<Hex, Integer> distByHex = new HashMap<>();
        for (Unit e : state.units()) {
            if (!e.alive() || e.side().equals(attacker.side())) continue;
            int d = HexGrid.distance(attacker.hex(), e.hex());
            if (d < 1 || d > 3) continue;
            // Blank chart cell at this range: the unit cannot fire that far.
            if (state.charts().battleCellOrNull(state.scenario().chart(), attacker.type(),
                    CombatKind.fireAtRange(d)) == null) continue;
            if (!hasLineOfSight(attacker.hex(), e.hex())) continue;
            distByHex.put(e.hex(), d);
            nearest = Math.min(nearest, d);
        }
        // Cannon-class units are exempt from the nearest-target rule.
        boolean cannon = attacker.unitClass() == UnitClass.CANNONS;
        for (Map.Entry<Hex, Integer> e : distByHex.entrySet()) {
            if (cannon || e.getValue() == nearest) out.add(e.getKey());
        }
        out.sort(Comparator.comparing(HexGrid::label));
        return out;
    }

    /** Validates a fire target (enemy present, range, LOS, nearest-target rule). Returns range. */
    private int validateFireTarget(Unit attacker, Hex targetHex) {
        List<Unit> targets = state.aliveUnitsAt(targetHex).stream()
                .filter(u -> !u.side().equals(attacker.side())).toList();
        if (targets.isEmpty()) {
            throw new Exceptions.IllegalCommandException("No enemy units in " + targetHex);
        }
        int range = HexGrid.distance(attacker.hex(), targetHex);
        if (range < 1 || range > 3) {
            throw new Exceptions.IllegalCommandException("Fire range " + range + " is out of bounds (1-3)");
        }
        if (!hasLineOfSight(attacker.hex(), targetHex)) {
            throw new Exceptions.IllegalCommandException("No line of sight to " + targetHex);
        }
        List<Hex> legal = legalFireTargets(attacker);
        if (!legal.contains(targetHex)) {
            throw new Exceptions.IllegalCommandException(
                    "Nearest-target rule: must fire at " + legal + ", not " + targetHex);
        }
        return range;
    }

    private void fire(int unitId, Hex targetHex, List<Hex> skirmishMoveAfter, List<GameEvent> events) {
        Unit attacker = requireActiveUnit(unitId);
        int range = validateFireTarget(attacker, targetHex);
        // Refuse up front if the chart cell / DRM values are unknown, before spending CAP.
        previewCombat(attacker, CombatKind.fireAtRange(range), targetHex);
        payCap("FIRE", attacker);
        attacker.setActedThisTurn(true);
        beginFire(attacker, targetHex, skirmishMoveAfter, events);
    }

    /** After CAP/acted are settled: withdraw offer for DR/HU, else dice. */
    private void beginFire(Unit attacker, Hex targetHex, List<Hex> skirmishMoveAfter, List<GameEvent> events) {
        beginFire(attacker, targetHex, skirmishMoveAfter, events, false);
    }

    private void beginFire(Unit attacker, Hex targetHex, List<Hex> skirmishMoveAfter, List<GameEvent> events,
                           boolean skipWithdraw) {
        Unit withdrawer = skipWithdraw ? null : state.aliveUnitsAt(targetHex).stream()
                .filter(u -> !u.side().equals(attacker.side()))
                .filter(u -> u.type() == UnitType.DR || u.type() == UnitType.HU)
                .findFirst().orElse(null);
        if (withdrawer != null) {
            setPending(new PendingDecision.WithdrawOrStand(withdrawer.side(), attacker.id(),
                    withdrawer.id(), targetHex, skirmishMoveAfter), events);
            return;
        }
        int range = HexGrid.distance(attacker.hex(), targetHex);
        if (range == 1 && attacker.unitClass() != UnitClass.CANNONS
                && (state.optionalRules().combatAtR1() || state.optionalRules().retreatInR1Fire())) {
            beginR1Fire(attacker, targetHex, skirmishMoveAfter, events);
            return;
        }
        Contexts.AfterHits after = skirmishMoveAfter != null
                ? Contexts.AfterHits.SKIRMISH_MOVE : Contexts.AfterHits.FIRE_ADVANCE;
        rollCombatDice(attacker, CombatKind.fireAtRange(range), targetHex, after, null, skirmishMoveAfter, events);
    }

    // ------------------------------------------ optional close-range fire rules

    private List<Unit> r1ReturnUnits(Unit attacker, Hex targetHex) {
        List<Unit> defenders = state.aliveUnitsAt(targetHex).stream()
                .filter(u -> !u.side().equals(attacker.side()))
                .filter(this::canDefensiveFire).toList();
        boolean attackerCovered = (attacker.type() == UnitType.NT || attacker.type() == UnitType.SK)
                && (state.terrainAt(attacker.hex()) == TerrainType.SWAMP
                        || state.terrainAt(attacker.hex()) == TerrainType.WOODS
                        || state.terrainAt(attacker.hex()) == TerrainType.HILL
                        || state.terrainAt(attacker.hex()) == TerrainType.TOWN);
        if (attackerCovered) {
            defenders = defenders.stream().filter(u -> u.type() == UnitType.NT
                    || u.type() == UnitType.SK || u.type() == UnitType.HU).toList();
        }
        return defenders;
    }

    private int randomizedR1Modifier(String nationality) {
        return switch (nationality) {
            case "BRITAIN", "NETHERLANDS", "PRUSSIA" -> 1;
            case "AUSTRIA", "DENMARK", "FRANCE", "SAVOY", "SAXONY" -> 0;
            case "BAVARIA", "GERMANY", "JACOBITE", "POLAND", "SPAIN", "SWEDEN" -> -1;
            case "PORTUGAL", "REBEL", "RUSSIA", "TURKEY" -> -2;
            default -> 0;
        };
    }

    private void beginR1Fire(Unit attacker, Hex targetHex, List<Hex> skirmishMoveAfter,
                             List<GameEvent> events) {
        List<Unit> defenders = state.optionalRules().combatAtR1()
                ? r1ReturnUnits(attacker, targetHex) : List.of();
        if (defenders.isEmpty()) {
            // No return fire (or Retreat-only): attacker fires, natural-0
            // retreat handled by the exchange continuation.
            Contexts.R1Exchange exchange = new Contexts.R1Exchange(attacker.id(), targetHex,
                    skirmishMoveAfter, false, 0, List.of(), 0, List.of(), List.of(), List.of());
            rollCombatDice(attacker, CombatKind.FIRE1, targetHex, Contexts.AfterHits.R1_EXCHANGE,
                    null, skirmishMoveAfter, null, null, null, 0, exchange, List.of(), events);
            return;
        }
        if (state.optionalRules().randomizedCombatAtR1()) {
            int attackerRoll = dice.rollD6() + randomizedR1Modifier(attacker.nationality());
            int defenderMod = defenders.stream().map(Unit::nationality).distinct()
                    .mapToInt(this::randomizedR1Modifier).sum();
            int defenderRoll = dice.rollD6() + defenderMod;
            boolean defenderFirst = defenderRoll >= attackerRoll; // tie: inactive first
            events.add(new GameEvent.R1OrderRolled(attackerRoll, defenderRoll, defenderFirst));
            startR1Exchange(attacker, targetHex, skirmishMoveAfter, defenderFirst, events);
        } else {
            Side defenderSide = defenders.get(0).side();
            setPending(new PendingDecision.R1FireOrder(defenderSide, attacker.id(), targetHex,
                    skirmishMoveAfter), events);
        }
    }

    private void startR1Exchange(Unit attacker, Hex targetHex, List<Hex> skirmishMoveAfter,
                                 boolean defenderFirst, List<GameEvent> events) {
        List<Integer> queue = defenderFirst
                ? r1ReturnUnits(attacker, targetHex).stream().map(Unit::id).toList()
                : List.of();
        Contexts.R1Exchange exchange = new Contexts.R1Exchange(attacker.id(), targetHex,
                skirmishMoveAfter, defenderFirst, 0, queue, 0, List.of(), List.of(), List.of());
        fireR1Stage(exchange, events);
    }

    /** Fires the next pool in the current R1 stage, or advances the stage. */
    private void fireR1Stage(Contexts.R1Exchange exchange, List<GameEvent> events) {
        Unit attacker = state.unitById(exchange.attackerUnitId());
        boolean defenderStage = exchange.stage() == 0 ? exchange.defenderFirst()
                : exchange.stage() == 1 && !exchange.defenderFirst();
        if (exchange.stage() >= 2) { beginR1Retreats(exchange, events); return; }
        if (defenderStage) {
            List<Integer> queue = new ArrayList<>(exchange.queue());
            while (!queue.isEmpty()) {
                int defenderId = queue.remove(0);
                Unit defender = state.unitById(defenderId);
                if (!defender.alive() || !defender.hex().equals(exchange.targetHex())
                        || !attacker.alive() || !canDefensiveFire(defender)) continue;
                Contexts.R1Exchange next = exchange.withStageQueueHits(
                        exchange.stage(), queue, exchange.hitsThisStage());
                int drm = exchange.stage() == 1 ? 1 : 0;
                rollCombatDice(defender, CombatKind.FIRE1, attacker.hex(),
                        Contexts.AfterHits.R1_EXCHANGE, null, null, null, null, null,
                        drm, next, List.of(), events);
                return;
            }
            advanceR1Stage(exchange, events);
            return;
        }
        // Attacker stage.
        if (!attacker.alive()) { advanceR1Stage(exchange, events); return; }
        int drm = exchange.stage() == 1 ? 1 : 0;
        rollCombatDice(attacker, CombatKind.FIRE1, exchange.targetHex(),
                Contexts.AfterHits.R1_EXCHANGE, null, exchange.skirmishMoveAfter(),
                null, null, null, drm, exchange, List.of(), events);
    }

    private void advanceR1Stage(Contexts.R1Exchange exchange, List<GameEvent> events) {
        if (exchange.stage() == 0) {
            if (exchange.hitsThisStage() >= 2 || !state.optionalRules().combatAtR1()) {
                beginR1Retreats(exchange.withStageQueueHits(2, List.of(), 0), events);
                return;
            }
            Unit attacker = state.unitById(exchange.attackerUnitId());
            List<Integer> queue = exchange.defenderFirst() ? List.of()
                    : r1ReturnUnits(attacker, exchange.targetHex()).stream().map(Unit::id).toList();
            if (!exchange.defenderFirst() && queue.isEmpty()) {
                beginR1Retreats(exchange.withStageQueueHits(2, List.of(), 0), events);
                return;
            }
            fireR1Stage(exchange.withStageQueueHits(1, queue, 0), events);
        } else {
            beginR1Retreats(exchange.withStageQueueHits(2, List.of(), 0), events);
        }
    }

    private void continueR1Exchange(Contexts.CombatContext ctx, List<GameEvent> events) {
        Contexts.R1Exchange exchange = ctx.r1();
        if (exchange == null) return;
        // Hits inflicted by this pool = allocated hits (remainingHits is 0
        // here; the pool size was carried as the context's initial hits,
        // reconstructed from DiceRolled in the log is fragile, so the
        // exchange tracks via ctx: hits allocated = initial - remaining,
        // but initial is lost. Instead fireR1Stage pools are single-unit
        // and allocateHits consumed ctx.remainingHits from the rolled
        // total; we stored that total in the context before allocation
        // via withRemainingHits(0) only. See note in rollCombatDice:
        // R1 pools pass hits through exchange.hitsThisStage accumulation
        // in allocateHits completion below.
        int poolHits = ctx.r1PoolHits();
        exchange = exchange.withStageQueueHits(exchange.stage(), exchange.queue(),
                exchange.hitsThisStage() + poolHits);
        if (ctx.naturalZeroRolled() && state.optionalRules().retreatInR1Fire()) {
            exchange = exchange.withZero(ctx.attackerUnitId(), exchange.stage() == 0);
        }
        // More defender pools queued in this stage?
        boolean defenderStage = exchange.stage() == 0 ? exchange.defenderFirst()
                : exchange.stage() == 1 && !exchange.defenderFirst();
        if (defenderStage && !exchange.queue().isEmpty()) {
            fireR1Stage(exchange, events);
        } else {
            advanceR1Stage(exchange, events);
        }
    }

    private void beginR1Retreats(Contexts.R1Exchange exchange, List<GameEvent> events) {
        List<Integer> retreats = List.of();
        if (state.optionalRules().retreatInR1Fire()) {
            retreats = !exchange.zeroUnitsFirst().isEmpty()
                    ? exchange.zeroUnitsFirst() : exchange.zeroUnitsSecond();
        }
        continueR1Retreats(exchange.withStageQueueHits(2, List.of(), 0)
                .withRetreatQueue(retreats), events);
    }

    private void continueR1Retreats(Contexts.R1Exchange exchange, List<GameEvent> events) {
        List<Integer> queue = new ArrayList<>(exchange.retreatQueue());
        while (!queue.isEmpty()) {
            int unitId = queue.remove(0);
            Unit unit = state.unitById(unitId);
            if (!unit.alive()) continue;
            Unit attacker = state.unitById(exchange.attackerUnitId());
            Hex awayFrom = unit.id() == attacker.id() ? exchange.targetHex() : attacker.hex();
            if (!HexGrid.adjacent(unit.hex(), awayFrom)) continue;
            Contexts.R1Exchange next = exchange.withRetreatQueue(queue);
            Contexts.RetreatContext ctx = Contexts.RetreatContext.start(
                    attacker.id(), awayFrom, false, null, null, null).withR1After(next);
            List<RetreatOption> options = retreatOptions(unit, awayFrom,
                    List.of(unit.id()), List.of(unit.hex()), 0);
            if (options.isEmpty()) {
                applyHit(unit, state.scenario().otherSide(unit.side()), events);
                continueR1Retreats(next, events);
                return;
            }
            offerRetreatOptions(ctx, unit, options, events);
            return;
        }
        finishR1Exchange(exchange, events);
    }

    private void finishR1Exchange(Contexts.R1Exchange exchange, List<GameEvent> events) {
        Unit attacker = state.unitById(exchange.attackerUnitId());
        if (exchange.skirmishMoveAfter() != null && !exchange.skirmishMoveAfter().isEmpty()) {
            if (attacker.alive()) executeMoveSteps(attacker, exchange.skirmishMoveAfter(), events);
            return;
        }
        // R1 advance offer, as normal fire.
        if (attacker.alive() && attacker.unitClass() != UnitClass.CANNONS
                && HexGrid.distance(attacker.hex(), exchange.targetHex()) == 1
                && state.aliveUnitsAt(exchange.targetHex()).isEmpty()
                && crossingProblem(attacker.hex(), attacker.impassableEntryHex(),
                        exchange.targetHex()) == null) {
            setPending(new PendingDecision.AdvanceChoice(attacker.side(), attacker.id(),
                    exchange.targetHex()), events);
        } else {
            for (Leader leader : state.aliveLeadersAt(exchange.targetHex())) {
                if (state.aliveUnitsAt(exchange.targetHex()).stream()
                        .noneMatch(u -> u.side().equals(leader.side()))) {
                    placeLoneLeader(leader, events, null, null, List.of());
                    if (state.pending() != null) return;
                }
            }
        }
    }


    private void skirmish(Command.Skirmish c, List<GameEvent> events) {
        Unit unit = requireActiveUnit(c.unitId());
        boolean skirmishEligible = unit.type() == UnitType.SK || unit.type() == UnitType.IR
                || unit.type() == UnitType.HL || unit.unitClass() == UnitClass.HORSEMEN;
        if (!skirmishEligible) {
            throw new Exceptions.IllegalCommandException(
                    "Skirmish action is only for SK/IR/HL/Horsemen (Actions Table)");
        }
        if (c.path().size() > 1) {
            throw new Exceptions.IllegalCommandException("Skirmish move is at most 1 hex");
        }
        if (!c.path().isEmpty()) requireMobile(unit, "Skirmish-move");
        if (!c.path().isEmpty()) validateUnitPath(unit, c.path(), 1);
        if (c.targetHex() == null && c.path().isEmpty()) {
            throw new Exceptions.IllegalCommandException("Skirmish must move and/or fire");
        }
        if (c.fireFirst()) {
            if (c.targetHex() != null) {
                int range = validateFireTarget(unit, c.targetHex());
                previewCombat(unit, CombatKind.fireAtRange(range), c.targetHex());
            }
            payCap("SKIRMISH", unit);
            unit.setActedThisTurn(true);
            if (c.targetHex() != null) beginFire(unit, c.targetHex(), c.path(), events);
            else if (!c.path().isEmpty()) executeMoveSteps(unit, c.path(), events);
        } else {
            // Move first: the fire target is validated from the destination hex
            // before CAP is spent. The move may pause for an ambush offer or a
            // lone-leader placement tie; the declared target travels inside
            // those decisions and the fire resolves when the move completes
            // (beginSkirmishFire re-checks target legality at that moment).
            Hex destination = c.path().isEmpty() ? unit.hex() : c.path().get(0);
            if (c.targetHex() != null) {
                Hex original = unit.hex();
                unit.setHex(destination);
                try {
                    int range = validateFireTarget(unit, c.targetHex());
                    previewCombat(unit, CombatKind.fireAtRange(range), c.targetHex());
                } finally { unit.setHex(original); }
            }
            payCap("SKIRMISH", unit);
            unit.setActedThisTurn(true);
            if (!c.path().isEmpty()) {
                executeMoveSteps(unit, c.path(), events, null, c.targetHex());
            } else if (c.targetHex() != null && unit.alive()) {
                beginFire(unit, c.targetHex(), null, events);
            }
        }
    }

    /**
     * Charge (rulebook Charge Combat + Charge Sequencing): move adjacent to the
     * target (may trigger Ambush), then both defenders morale-check as needed,
     * Defensive Fire, Withdraw, attacker dice (simultaneous with Counter-charge
     * or Highlander), Retreat, mandatory advance if the hex is vacated.
     */
    private void charge(Command.Charge c, List<GameEvent> events) {
        Unit unit = requireActiveUnit(c.unitId());
        requireMobile(unit, "Charge");
        if (fortifiedAgainstCloseOrCharge(c.targetHex())) {
            throw new Exceptions.IllegalCommandException(
                    "Fortified City hex " + c.targetHex() + " cannot be targeted by Charge");
        }
        if (unit.unitClass() != UnitClass.HORSEMEN && unit.type() != UnitType.HL) {
            throw new Exceptions.IllegalCommandException("Only Horsemen and Highlanders may charge");
        }
        for (Hex n : HexGrid.neighbors(unit.hex())) {
            if (state.aliveUnitsAt(n).stream().anyMatch(u -> !u.side().equals(unit.side()))) {
                throw new Exceptions.IllegalCommandException("Charger may not start adjacent to an enemy unit");
            }
        }
        if (state.aliveUnitsAt(c.targetHex()).stream().noneMatch(u -> !u.side().equals(unit.side()))) {
            throw new Exceptions.IllegalCommandException("No enemy units in charge target " + c.targetHex());
        }
        if (!hasLineOfSight(unit.hex(), c.targetHex())) {
            throw new Exceptions.IllegalCommandException("Charge requires line of sight to the target");
        }
        int chargeRange = state.charts().requireChargeRange(state.scenario().chart(), unit.type());
        if (c.path().isEmpty() || c.path().size() > chargeRange) {
            throw new Exceptions.IllegalCommandException(
                    "Charge path must traverse 1.." + chargeRange + " hexes to become adjacent");
        }
        Hex end = c.path().get(c.path().size() - 1);
        if (!HexGrid.adjacent(end, c.targetHex())) {
            throw new Exceptions.IllegalCommandException("Charge path must end adjacent to the target");
        }
        // Path legality: adjacent steps, stacking, no enemy hexes, and no stop
        // terrain traversed (the final adjacent hex may be stop terrain).
        Hex at = unit.hex();
        Hex chargeEntryHex = unit.impassableEntryHex();
        for (int i = 0; i < c.path().size(); i++) {
            Hex step = c.path().get(i);
            if (!HexGrid.onBoard(step) || !HexGrid.adjacent(at, step)) {
                throw new Exceptions.IllegalCommandException("Illegal charge path step " + at + " -> " + step);
            }
            String crossing = crossingProblem(at, chargeEntryHex, step);
            if (crossing != null) throw new Exceptions.IllegalCommandException("Illegal charge: " + crossing);
            chargeEntryHex = entryAfterStep(at, chargeEntryHex, step);
            String problem = stackingProblem(unit, step, occupantsExcept(step, unit));
            if (problem != null) throw new Exceptions.IllegalCommandException("Illegal charge: " + problem);
            if (i < c.path().size() - 1 && stopsMovementFor(unit, step, at)) {
                throw new Exceptions.IllegalCommandException(
                        "Cannot charge through stop terrain at " + step);
            }
            at = step;
        }
        previewCombat(unit, CombatKind.CHARGE, c.targetHex());
        payCap("CHARGE", unit);
        unit.setActedThisTurn(true);
        if (unit.type() == UnitType.CV && natIs(unit, "SPAIN", "UNWIELDY_CAVALRY")) {
            if (!moraleCheck(unit, "unwieldy cavalry charge", null, c.targetHex(), events)) {
                applyHit(unit, state.scenario().otherSide(unit.side()), events);
                if (!unit.alive()) return;
            }
        }
        executeMoveSteps(unit, c.path(), events, c.targetHex());
    }

    private void beginChargeReactions(Unit attacker, Hex targetHex, List<GameEvent> events) {
        List<Unit> defenders = state.aliveUnitsAt(targetHex).stream()
                .filter(u -> !u.side().equals(attacker.side())).toList();
        if (defenders.isEmpty()) { // vacated during approach (e.g. ambush side effects)
            if (attacker.alive() && HexGrid.adjacent(attacker.hex(), targetHex)) {
                advanceInto(attacker, targetHex, events);
            }
            return;
        }
        Contexts.ChargeContext charge = new Contexts.ChargeContext(attacker.id(), targetHex,
                defenders.stream().map(Unit::id).toList(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), null, Contexts.ChargePhase.CHOICES);
        continueChargeChoices(charge, events);
    }

    /** Highlander and Horsemen defenders choose their reaction before morale checks. */
    private void continueChargeChoices(Contexts.ChargeContext charge, List<GameEvent> events) {
        for (int defenderId : charge.defenderUnitIds()) {
            Unit defender = state.unitById(defenderId);
            if (!defender.alive() || charge.choiceFor(defenderId) != null) continue;
            if (defender.type() == UnitType.HL) {
                setPending(new PendingDecision.ChargeReaction(defender.side(), defenderId,
                        List.of("Stand (defensive fire + simultaneous dice)", "Withdraw"), charge), events);
                return;
            }
            if (defender.unitClass() == UnitClass.HORSEMEN) {
                setPending(new PendingDecision.ChargeReaction(defender.side(), defenderId,
                        List.of("Withdraw", "Counter-charge"), charge), events);
                return;
            }
        }
        chargeMoraleChecks(charge, events);
    }

    private void chargeMoraleChecks(Contexts.ChargeContext charge, List<GameEvent> events) {
        Unit attacker = state.unitById(charge.attackerUnitId());
        List<Integer> passed = new ArrayList<>();
        List<Integer> failed = new ArrayList<>();
        List<Integer> defensive = new ArrayList<>();
        List<Integer> withdraw = new ArrayList<>();
        Integer simultaneous = null;
        for (int defenderId : charge.defenderUnitIds()) {
            Unit defender = state.unitById(defenderId);
            if (!defender.alive()) continue;
            String choice = charge.choiceFor(defenderId);
            switch (defender.unitClass()) {
                case INFANTRY -> {
                    if (moraleCheck(defender, "defensive fire vs charge", null, attacker.hex(), events)) {
                        passed.add(defenderId); defensive.add(defenderId);
                    } else failed.add(defenderId);
                }
                case LIGHT_FOOTMEN -> {
                    if (defender.type() == UnitType.HL) {
                        boolean ok = moraleCheck(defender, "charge reaction", 4, attacker.hex(), events);
                        if ("WITHDRAW".equals(choice)) {
                            if (ok) { passed.add(defenderId); withdraw.add(defenderId); }
                            else failed.add(defenderId);
                        } else {
                            // Standing Highlander: defensive fire if morale passed,
                            // simultaneous dice (hits only on 7+) either way.
                            simultaneous = defenderId;
                            if (ok) { passed.add(defenderId); defensive.add(defenderId); }
                            else failed.add(defenderId);
                        }
                    } else {
                        failed.add(defenderId); // automatically fails, no roll
                    }
                }
                case CANNONS -> failed.add(defenderId); // automatically fails, no roll
                case HORSEMEN -> {
                    Integer effectiveMp = (defender.type() == UnitType.DR || defender.type() == UnitType.HU) ? 4 : null;
                    List<GameEvent.Modifier> drm = new ArrayList<>();
                    if ("WITHDRAW".equals(choice)) {
                        if (defender.type() == UnitType.DR) drm.add(new GameEvent.Modifier("Dragoon withdraw", -1));
                        if (defender.type() == UnitType.HU) drm.add(new GameEvent.Modifier("Hussar withdraw", -2));
                        drm.addAll(withdrawNatModifiers(defender));
                    }
                    MoraleResult result = moraleCheckDetailed(defender,
                            "WITHDRAW".equals(choice) ? "withdraw from charge" : "counter-charge",
                            effectiveMp, drm, attacker.hex(), events);
                    if (!result.passed()) {
                        failed.add(defenderId);
                    } else if ("WITHDRAW".equals(choice)) {
                        passed.add(defenderId);
                        withdraw.add(defenderId);
                        // Pass but roll equal to modified morale: suffer a hit first.
                        if (result.modifiedRoll() == result.effectiveMp()) {
                            applyHit(defender, attacker.side(), events);
                        }
                    } else {
                        passed.add(defenderId);
                        simultaneous = defenderId;
                    }
                }
            }
        }
        // Turkish Fierce Charge: 1 automatic hit each time an opponent
        // passes a morale check induced by the charge.
        if (natIs(attacker, "TURKEY", "FIERCE_CHARGE")) {
            for (int ignored : passed) {
                if (attacker.alive()) applyHit(attacker, state.scenario().otherSide(attacker.side()), events);
            }
        }
        Contexts.ChargeContext next = new Contexts.ChargeContext(charge.attackerUnitId(), charge.targetHex(),
                charge.defenderUnitIds(), charge.choices(), passed, failed, defensive, withdraw,
                List.of(), simultaneous, Contexts.ChargePhase.DEFENSIVE_FIRE);
        continueChargeDefensive(next, events);
    }

    private void continueChargeDefensive(Contexts.ChargeContext charge, List<GameEvent> events) {
        Unit attacker = state.unitById(charge.attackerUnitId());
        List<Integer> queue = new ArrayList<>(charge.defensiveQueue());
        while (!queue.isEmpty()) {
            int defenderId = queue.remove(0);
            Unit defender = state.unitById(defenderId);
            if (!defender.alive() || !attacker.alive() || !canDefensiveFire(defender)) continue;
            Contexts.ChargeContext next = charge.withQueues(queue, charge.withdrawQueue(), charge.retreatQueue());
            rollCombatDice(defender, CombatKind.DEFENSIVE, attacker.hex(),
                    Contexts.AfterHits.CHARGE_AFTER_DEFENSIVE, null, null, next, null, events);
            return;
        }
        continueChargeWithdraw(charge.withPhase(Contexts.ChargePhase.WITHDRAW), events);
    }

    private void continueChargeWithdraw(Contexts.ChargeContext charge, List<GameEvent> events) {
        List<Integer> queue = new ArrayList<>(charge.withdrawQueue());
        while (!queue.isEmpty()) {
            int unitId = queue.remove(0);
            Unit unit = state.unitById(unitId);
            if (!unit.alive() || !unit.hex().equals(charge.targetHex())) continue;
            Contexts.ChargeContext next = charge.withQueues(charge.defensiveQueue(), queue, charge.retreatQueue());
            beginRetreat(unit, state.unitById(charge.attackerUnitId()).hex(), true, null, next, null, events);
            return; // retreat continuation drives the rest of the queue
        }
        chargeAttackerDice(charge, events);
    }

    private void chargeAttackerDice(Contexts.ChargeContext charge, List<GameEvent> events) {
        Unit attacker = state.unitById(charge.attackerUnitId());
        boolean defendersRemain = state.aliveUnitsAt(charge.targetHex()).stream()
                .anyMatch(u -> !u.side().equals(attacker.side()));
        if (!attacker.alive() || !defendersRemain) {
            finishCharge(charge, events);
            return;
        }
        Contexts.ChargeContext next = charge.withPhase(Contexts.ChargePhase.RETREATS);
        if (charge.simultaneousUnitId() != null) {
            Unit partner = state.unitById(charge.simultaneousUnitId());
            if (partner.alive() && partner.hex().equals(charge.targetHex())) {
                if (partner.type() == UnitType.HL) {
                    // Highlander simultaneous dice hit only on 7+.
                    rollSimultaneous(attacker, CombatKind.CHARGE, charge.targetHex(),
                            partner, CombatKind.CLOSE, attacker.hex(), 7,
                            Contexts.AfterHits.CHARGE_RETREATS, null, next, events);
                } else {
                    rollSimultaneous(attacker, CombatKind.CHARGE, charge.targetHex(),
                            partner, CombatKind.CHARGE, attacker.hex(), null,
                            Contexts.AfterHits.CHARGE_RETREATS, null, next, events);
                }
                return;
            }
        }
        rollCombatDice(attacker, CombatKind.CHARGE, charge.targetHex(),
                Contexts.AfterHits.CHARGE_RETREATS, null, null, next, null, events);
    }

    private void continueChargeRetreats(Contexts.ChargeContext charge, List<GameEvent> events) {
        continueChargeRetreats(charge, true, events);
    }

    private void continueChargeRetreats(Contexts.ChargeContext charge, boolean rebuildQueue,
                                        List<GameEvent> events) {
        List<Integer> queue = new ArrayList<>(charge.retreatQueue());
        if (rebuildQueue && queue.isEmpty()) {
            for (int id : charge.failedDefenderUnitIds()) {
                Unit u = state.unitById(id);
                if (u.alive() && u.hex().equals(charge.targetHex())) queue.add(id);
            }
        }
        while (!queue.isEmpty()) {
            int unitId = queue.remove(0);
            Unit unit = state.unitById(unitId);
            if (!unit.alive() || !unit.hex().equals(charge.targetHex())) continue;
            Contexts.ChargeContext next = charge.withQueues(charge.defensiveQueue(), charge.withdrawQueue(), queue);
            beginRetreat(unit, state.unitById(charge.attackerUnitId()).hex(), false, null, next, null, events);
            return;
        }
        finishCharge(charge, events);
    }

    private void finishCharge(Contexts.ChargeContext charge, List<GameEvent> events) {
        Unit attacker = state.unitById(charge.attackerUnitId());
        if (attacker.alive() && state.aliveUnitsAt(charge.targetHex()).isEmpty()
                && HexGrid.adjacent(attacker.hex(), charge.targetHex())) {
            advanceInto(attacker, charge.targetHex(), events);
        }
    }

    // ------------------------------------------------------- combat dice core

    /**
     * Exact preview of a combat dice pool, from the engine's real modifier
     * pipeline (the same computation that rolls the dice): chart threshold
     * and base dice, every dice-count adjustment and DRM modifier with its
     * source, the final dice count and threshold, and exact probabilities.
     * {@code diceModifiers} deltas sum with {@code chartDice} to
     * {@code diceCount}. A die hits on natural 9, never on natural 0,
     * otherwise when die + total DRM reaches the threshold.
     */
    public record CombatPreview(int attackerUnitId, CombatKind kind, Hex fromHex, Hex targetHex,
                                int chartThreshold, int threshold, int chartDice, int diceCount,
                                List<GameEvent.Modifier> diceModifiers,
                                List<GameEvent.Modifier> drmModifiers) {
        public CombatPreview {
            diceModifiers = List.copyOf(diceModifiers);
            drmModifiers = List.copyOf(drmModifiers);
        }

        public int totalDrm() {
            return drmModifiers.stream().mapToInt(GameEvent.Modifier::value).sum();
        }

        /** Exact probability that one die hits. */
        public double hitChancePerDie() {
            int hits = 0;
            for (int die = 0; die <= 9; die++) {
                if (die == 9 || (die != 0 && die + totalDrm() >= threshold)) hits++;
            }
            return hits / 10.0;
        }

        public double expectedHits() { return hitChancePerDie() * diceCount; }

        /** Exact probability of scoring at least one hit. */
        public double probabilityAtLeastOneHit() {
            return 1.0 - Math.pow(1.0 - hitChancePerDie(), diceCount);
        }

        /** Exact distribution: index k is the probability of exactly k hits. */
        public List<Double> hitDistribution() {
            double p = hitChancePerDie();
            List<Double> out = new ArrayList<>();
            for (int k = 0; k <= diceCount; k++) {
                out.add(binomial(diceCount, k) * Math.pow(p, k) * Math.pow(1.0 - p, diceCount - k));
            }
            return List.copyOf(out);
        }

        private static double binomial(int n, int k) {
            double result = 1.0;
            for (int i = 1; i <= k; i++) result = result * (n - k + i) / i;
            return result;
        }
    }

    /**
     * Preview of {@code attackerUnitId} performing {@code kind} combat into
     * {@code targetHex} from its current hex, without rolling or mutating
     * state. Throws UnknownDataException if a needed chart/terrain/SSR value
     * is unknown, IllegalCommandException for a blank chart cell or a unit
     * that cannot fire at all. This does not check range, LOS, nearest-target
     * or CAP: it prices the dice pool for a combat the caller has established
     * (or is considering) as legal.
     */
    public CombatPreview previewCombat(int attackerUnitId, CombatKind kind, Hex targetHex) {
        Unit attacker = state.unitById(attackerUnitId);
        return previewCombat(attacker, kind, targetHex, null, attacker.hex());
    }

    /**
     * As {@link #previewCombat(int, CombatKind, Hex)} but pricing the pool as
     * if the attacker stood in {@code fromHex} (skirmish move-then-fire
     * preview before the move is taken).
     */
    public CombatPreview previewCombatFrom(int attackerUnitId, CombatKind kind, Hex fromHex, Hex targetHex) {
        return previewCombat(state.unitById(attackerUnitId), kind, targetHex, null, fromHex);
    }

    private CombatPreview previewCombat(Unit attacker, CombatKind kind, Hex targetHex) {
        return previewCombat(attacker, kind, targetHex, null, attacker.hex());
    }

    /**
     * Computes threshold, dice count and DRM modifiers without rolling. Throws
     * UnknownDataException if a needed chart/terrain value is unknown ("?"), and
     * IllegalCommandException for a blank chart cell (the unit cannot perform
     * that combat). There is no Defensive Fire chart column: DEFENSIVE resolves
     * through the FIRE1 (R1) cell, keeping kind DEFENSIVE for SSR scope checks.
     * Dice-count rules: chart base; MP 1 -> 2 dice; Infantry MP 1-2 -> 2;
     * Highlander exempt from the MP adjustment; Elite +1 at R1 (incl. Defensive
     * Fire) and Close; SSR dice deltas; then the blue-cell maxDice cap, floor 0.
     * DRM: R1/Close/Charge use Combat In of the target hex; R2/R3 net Combat Out
     * of the firer hex with Combat In of the target; Defensive Fire uses Combat
     * In of the defender's hex (no benefit from Fort/Entrenchment); SSR DICE_DRM
     * modifiers are named individually in the pipeline. Terrain DRM is gated by
     * core rule 2 (entrenchment hexsides, hill-to-hill; see terrainEffectsApply).
     */
    private CombatPreview previewCombat(Unit attacker, CombatKind kind, Hex targetHex,
                                        Integer thresholdFloor, Hex fromHex) {
        return previewCombat(attacker, kind, targetHex, thresholdFloor, fromHex, 0);
    }

    private CombatPreview previewCombat(Unit attacker, CombatKind kind, Hex targetHex,
                                        Integer thresholdFloor, Hex fromHex, int extraDrm) {
        ChartKind chart = state.scenario().chart();
        CombatKind cellKind = kind == CombatKind.DEFENSIVE ? CombatKind.FIRE1 : kind;
        // Russian Dragoon Fire: DR use the Line Infantry row at R1-R2.
        UnitType cellType = attacker.type();
        if (attacker.type() == UnitType.DR && natIs(attacker, "RUSSIA", "DRAGOON_FIRE")
                && (kind == CombatKind.FIRE1 || kind == CombatKind.FIRE2 || kind == CombatKind.DEFENSIVE)) {
            cellType = UnitType.LI;
        }
        ChartData.BattleCell cell = state.charts().battleCellOrNull(chart, cellType, cellKind);
        if (cell == null) {
            throw new Exceptions.IllegalCommandException(
                    attacker.type().code() + " cannot perform " + kind + " on the " + chart
                            + " chart (blank chart cell)");
        }
        int chartThreshold = cell.requireThreshold(chart, cellType, cellKind);
        int threshold = chartThreshold;
        if (thresholdFloor != null) threshold = Math.max(threshold, thresholdFloor);
        int chartDice = cell.requireDice(chart, cellType, cellKind);
        int diceCount = chartDice;
        List<GameEvent.Modifier> diceModifiers = new ArrayList<>();

        if (attacker.type() != UnitType.HL) {
            if (attacker.mp() == 1 || (attacker.unitClass() == UnitClass.INFANTRY && attacker.mp() == 2)) {
                int reduced = Math.min(diceCount, 2);
                if (reduced != diceCount) {
                    diceModifiers.add(new GameEvent.Modifier(
                            "Reduced MP (" + attacker.mp() + " MP)", reduced - diceCount));
                    diceCount = reduced;
                }
            }
        }
        if (attacker.type() == UnitType.EL && (kind == CombatKind.FIRE1
                || kind == CombatKind.DEFENSIVE || kind == CombatKind.CLOSE)) {
            diceCount += 1;
            diceModifiers.add(new GameEvent.Modifier("Elite Infantry", 1));
        }
        // Optional Nationality Rules dice adjustments.
        if (state.optionalRules().nationalityRules()) {
            if (kind == CombatKind.CLOSE && attacker.unitClass() == UnitClass.INFANTRY) {
                if (natIs(attacker, "BAVARIA", "BAYONET_DOCTRINE")
                        || natIs(attacker, "BRITAIN", "BAYONET_DOCTRINE")
                        || natIs(attacker, "SPAIN", "BAYONET_DOCTRINE")) {
                    diceCount += 1;
                    diceModifiers.add(new GameEvent.Modifier("Bayonet Doctrine (nationality)", 1));
                } else if (natIs(attacker, "FRANCE", "IMPROVED_BAYONET_DOCTRINE")
                        && franceImprovedBayonet()) {
                    diceCount += 1;
                    diceModifiers.add(new GameEvent.Modifier("Improved Bayonet Doctrine (nationality)", 1));
                }
            }
            if ((kind == CombatKind.CLOSE || kind == CombatKind.CHARGE)
                    && natIs(attacker, "SWEDEN", "GA_PA")) {
                diceCount += 1;
                diceModifiers.add(new GameEvent.Modifier("Ga Pa (nationality)", 1));
            }
            if ((kind == CombatKind.CLOSE || kind == CombatKind.CHARGE)
                    && natIs(attacker, "TURKEY", "FIERCE_CHARGE")) {
                diceCount += 1;
                diceModifiers.add(new GameEvent.Modifier("Fierce Charge (nationality)", 1));
            }
            if (kind == CombatKind.CHARGE && attacker.unitClass() == UnitClass.HORSEMEN
                    && state.aliveUnitsAt(targetHex).stream().anyMatch(u ->
                            u.unitClass() == UnitClass.INFANTRY
                                    && natIs(u, "FRANCE", "LIMITED_FORMATION"))) {
                diceCount -= 1;
                diceModifiers.add(new GameEvent.Modifier("French Limited Formation (nationality)", -1));
            }
        }
        TerrainType targetTerrain = state.terrainAt(targetHex);
        TerrainType attackerTerrain = state.terrainAt(fromHex);
        List<GameEvent.Modifier> ssrModifiers = new ArrayList<>();
        boolean suppressClearChargeBonus = false;
        // Attacker-side SSR effects.
        for (SsrEffect e : ssrEffects(attacker.side())) {
            ChartData.SsrDef def = e.def();
            switch (def.effectCode()) {
                case "DICE_DELTA" -> {
                    if (ChartData.SsrDef.kindsMatch(def.param(2), kind)
                            && ssrAppliesTo(e, def.param(1), attacker)
                            && ssrConditionsMet(e, attacker, attackerTerrain, targetTerrain)
                            && !(def.name().equals("VOLLEY_FIRE")
                                    && state.aliveUnitsAt(targetHex).stream().anyMatch(u ->
                                            u.type() == UnitType.HL
                                                    && natIs(u, "JACOBITE", "HIGHLAND_TACTICS_VS_VOLLEY")))
                            && def.intParam(0) != 0) {
                        diceCount += def.intParam(0);
                        diceModifiers.add(new GameEvent.Modifier(def.name(), def.intParam(0)));
                    }
                }
                case "DICE_DRM" -> {
                    if (ChartData.SsrDef.kindsMatch(def.param(2), kind)
                            && ssrAppliesTo(e, def.param(1), attacker) && def.intParam(0) != 0) {
                        ssrModifiers.add(new GameEvent.Modifier(def.name(), def.intParam(0)));
                    }
                }
                case "NO_FIRE" -> {
                    if (ssrAppliesTo(e, def.param(0), attacker)) {
                        if (kind.isFire()) {
                            throw new Exceptions.IllegalCommandException(
                                    attacker + " cannot fire at all (" + def.name() + ")");
                        }
                        if (kind == CombatKind.DEFENSIVE && diceCount != 0) {
                            diceModifiers.add(new GameEvent.Modifier(def.name(), -diceCount));
                            diceCount = 0;
                        }
                    }
                }
                case "TARGET_DICE_DELTA", "NO_CLEAR_CHARGE_BONUS", "NO_FLANK_DIE",
                     "NO_CLOSE_OR_CHARGE_INTO", "MOVE_CAP_COST", "RETREAT_DESTROYS" -> {
                    // Target-side or non-combat effects, handled elsewhere.
                }
                default -> throw new Exceptions.UnknownDataException(
                        "SSR " + def.name() + " has unknown effect code " + def.effectCode());
            }
        }
        // Target-side SSR effects (side holding the target hex).
        List<Unit> occupants = state.aliveUnitsAt(targetHex);
        boolean fortifiedCityDiceApplied = false;
        if (!occupants.isEmpty()) {
            Side holder = occupants.get(0).side();
            for (SsrEffect e : ssrEffects(holder)) {
                ChartData.SsrDef def = e.def();
                switch (def.effectCode()) {
                    case "TARGET_DICE_DELTA" -> {
                        if (ChartData.SsrDef.kindsMatch(def.param(2), kind)
                                && ssrAppliesToOccupants(e, def.param(1), occupants)
                                && ssrConditionsMet(e, attacker, attackerTerrain, targetTerrain)
                                && def.intParam(0) != 0) {
                            diceCount += def.intParam(0);
                            diceModifiers.add(new GameEvent.Modifier(def.name(), def.intParam(0)));
                            if (def.name().equals("FORTIFIED_CITY")) fortifiedCityDiceApplied = true;
                        }
                    }
                    case "NO_CLEAR_CHARGE_BONUS" -> {
                        if (ssrAppliesToOccupants(e, def.param(0), occupants)) {
                            suppressClearChargeBonus = true;
                        }
                    }
                    case "NO_FLANK_DIE" -> {
                        // No flank-attack extra die exists in the engine yet,
                        // so there is nothing to suppress (recorded in ssr.txt).
                    }
                    case "DICE_DELTA", "DICE_DRM", "NO_FIRE", "NO_CLOSE_OR_CHARGE_INTO",
                         "MOVE_CAP_COST", "RETREAT_DESTROYS" -> { /* attacker-side / elsewhere */ }
                    default -> throw new Exceptions.UnknownDataException(
                            "SSR " + def.name() + " has unknown effect code " + def.effectCode());
                }
            }
        }
        // Hex-scoped Fortified City (fortified-city directive): attacks on
        // units in that hex roll 2 fewer dice, whoever occupies it, exactly
        // as the FORTIFIED_CITY SSR does for Town/Fort hexes. Applied once:
        // if the SSR assignment already gave the -2 for this hex, the hex
        // property does not stack a second -2.
        if (!fortifiedCityDiceApplied && !occupants.isEmpty()
                && state.scenario().fortifiedCityHexes().contains(targetHex)) {
            diceCount -= 2;
            diceModifiers.add(new GameEvent.Modifier("FORTIFIED_CITY", -2));
        }
        if (cell.maxDice() != null && diceCount > cell.maxDice()) {
            diceModifiers.add(new GameEvent.Modifier(
                    "Blue chart cell (max " + cell.maxDice() + " dice)", cell.maxDice() - diceCount));
            diceCount = cell.maxDice();
        }
        if (diceCount < 0) {
            diceModifiers.add(new GameEvent.Modifier("Dice floor (minimum 0)", -diceCount));
            diceCount = 0;
        }

        List<GameEvent.Modifier> modifiers = new ArrayList<>();
        switch (kind) {
            case FIRE2, FIRE3 -> {
                GameEvent.Modifier out = terrainDrm("Combat Out", fromHex, targetHex, false, attacker);
                if (out != null) modifiers.add(out);
                GameEvent.Modifier in = terrainDrm("Combat In", targetHex, fromHex, true, attacker);
                if (in != null) modifiers.add(in);
            }
            case DEFENSIVE -> {
                // Combat into the defender's hex, but the attacker never
                // benefits from the defender's Entrenchment/Fort.
                if (attackerTerrain == TerrainType.FORT || attackerTerrain == TerrainType.ENTRENCHMENT) {
                    int in = state.charts().terrainDef(attackerTerrain).requireCombatIn();
                    if (in != 0) {
                        modifiers.add(new GameEvent.Modifier(
                                "Combat In (" + attackerTerrain + ", defensive fire exception)", 0));
                    }
                } else {
                    GameEvent.Modifier in = terrainDrm("Combat In", fromHex, targetHex, true, attacker);
                    if (in != null) modifiers.add(in);
                }
            }
            default -> { // FIRE1, CLOSE, CHARGE
                GameEvent.Modifier in = terrainDrm("Combat In", targetHex, fromHex, true, attacker);
                if (in != null) modifiers.add(in);
                if (kind == CombatKind.CHARGE && attacker.unitClass() == UnitClass.HORSEMEN
                        && targetTerrain == TerrainType.CLEAR && !suppressClearChargeBonus) {
                    modifiers.add(new GameEvent.Modifier("Horsemen charge into Clear", 1));
                }
            }
        }
        modifiers.addAll(ssrModifiers);
        if (extraDrm != 0) modifiers.add(new GameEvent.Modifier("Combat at R1 second fire", extraDrm));
        return new CombatPreview(attacker.id(), kind, fromHex, targetHex, chartThreshold, threshold,
                chartDice, diceCount, diceModifiers, modifiers);
    }

    /**
     * Optional SSR effect conditions: MP_AT_LEAST_<n>, FROM_TERRAIN=<list>,
     * TARGET_TERRAIN=<list>. An assignment-level terrains= scope replaces
     * the definition's FROM_TERRAIN=/TARGET_TERRAIN= list for that assignment
     * (Rough Terrain Mastery for Woods/Swamp, not Town; an unscoped
     * assignment keeps the definition terrains).
     */
    private boolean ssrConditionsMet(SsrEffect effect, Unit attacker,
                                     TerrainType attackerTerrain, TerrainType targetTerrain) {
        ChartData.SsrDef def = effect.def();
        for (int i = 3; i < def.params().size(); i++) {
            String cond = def.params().get(i);
            if (cond.startsWith("MP_AT_LEAST_")) {
                if (attacker.mp() < Integer.parseInt(cond.substring("MP_AT_LEAST_".length()))) return false;
            } else if (cond.startsWith("FROM_TERRAIN=")) {
                if (!terrainConditionMet(effect, cond.substring("FROM_TERRAIN=".length()), attackerTerrain)) {
                    return false;
                }
            } else if (cond.startsWith("TARGET_TERRAIN=")) {
                if (!terrainConditionMet(effect, cond.substring("TARGET_TERRAIN=".length()), targetTerrain)) {
                    return false;
                }
            } else {
                throw new Exceptions.UnknownDataException(
                        "SSR " + def.name() + " has unknown condition '" + cond + "'");
            }
        }
        return true;
    }

    private boolean terrainConditionMet(SsrEffect effect, String definitionList, TerrainType terrain) {
        if (!effect.assignment().scopeTerrains().isEmpty()) {
            return effect.assignment().scopeTerrains().contains(terrain);
        }
        return java.util.Arrays.asList(definitionList.split(",")).contains(terrain.name());
    }

    private void rollCombatDice(Unit attacker, CombatKind kind, Hex targetHex,
                                Contexts.AfterHits afterHits, Contexts.CloseContext close,
                                List<Hex> remainingMovePath, List<GameEvent> events) {
        rollCombatDice(attacker, kind, targetHex, afterHits, close, remainingMovePath, null, null, null, events);
    }

    private void rollCombatDice(Unit attacker, CombatKind kind, Hex targetHex,
                                Contexts.AfterHits afterHits, Contexts.CloseContext close,
                                List<Hex> remainingMovePath, Contexts.ChargeContext charge,
                                Hex chargeTargetAfterMove, List<GameEvent> events) {
        rollCombatDice(attacker, kind, targetHex, afterHits, close, remainingMovePath, charge,
                chargeTargetAfterMove, null, events);
    }

    private void rollCombatDice(Unit attacker, CombatKind kind, Hex targetHex,
                                Contexts.AfterHits afterHits, Contexts.CloseContext close,
                                List<Hex> remainingMovePath, Contexts.ChargeContext charge,
                                Hex chargeTargetAfterMove, Hex skirmishFireTargetAfterMove,
                                List<GameEvent> events) {
        rollCombatDice(attacker, kind, targetHex, afterHits, close, remainingMovePath, charge,
                chargeTargetAfterMove, skirmishFireTargetAfterMove, 0, null, List.of(), events);
    }

    private void rollCombatDice(Unit attacker, CombatKind kind, Hex targetHex,
                                Contexts.AfterHits afterHits, Contexts.CloseContext close,
                                List<Hex> remainingMovePath, Contexts.ChargeContext charge,
                                Hex chargeTargetAfterMove, Hex skirmishFireTargetAfterMove,
                                int extraDrm, Contexts.R1Exchange r1,
                                List<String> highlandRemaining, List<GameEvent> events) {
        CombatPreview preview = previewCombat(attacker, kind, targetHex, null, attacker.hex(), extraDrm);
        int drm = preview.drmModifiers().stream().mapToInt(GameEvent.Modifier::value).sum();
        List<Integer> rolled = new ArrayList<>();
        int hits = 0;
        boolean naturalFive = false;
        boolean naturalZero = false;
        for (int i = 0; i < preview.diceCount(); i++) {
            int die = dice.rollD10();
            rolled.add(die);
            if (die == 5) naturalFive = true;
            if (die == 0) naturalZero = true;
            boolean hit = die == 9 || (die != 0 && die + drm >= preview.threshold());
            if (hit) hits++;
        }
        events.add(new GameEvent.DiceRolled(attacker.id(), kind, targetHex, rolled,
                preview.drmModifiers(), preview.threshold(), hits));
        // Leaders in both hexes count as having fought (AC storage, plan 6.7).
        for (Leader l : state.aliveLeadersAt(attacker.hex())) {
            if (l.side().equals(attacker.side())) l.setFoughtThisTurn(true);
        }
        for (Leader l : state.aliveLeadersAt(targetHex)) l.setFoughtThisTurn(true);
        int range = HexGrid.distance(attacker.hex(), targetHex);
        boolean longRange = kind.isFire()
                && (range >= 3 || (state.scenario().chart() == ChartKind.GRAND && range >= 2));
        List<Integer> leaderIds = state.aliveLeadersAt(targetHex).stream().map(Leader::id).toList();
        Contexts.CombatContext ctx = new Contexts.CombatContext(attacker.id(), targetHex, kind, hits,
                naturalFive, leaderIds, longRange, afterHits, close, remainingMovePath,
                charge, chargeTargetAfterMove, null, skirmishFireTargetAfterMove,
                naturalZero, r1, highlandRemaining, hits);
        allocateHits(ctx, events);
    }

    private record RolledPool(int hits, boolean naturalFive, boolean naturalZero) {}

    private RolledPool rollPool(Unit attacker, CombatKind kind, Hex targetHex,
                                CombatPreview preview, List<GameEvent> events) {
        int drm = preview.drmModifiers().stream().mapToInt(GameEvent.Modifier::value).sum();
        List<Integer> rolled = new ArrayList<>();
        int hits = 0;
        boolean naturalFive = false;
        boolean naturalZero = false;
        for (int i = 0; i < preview.diceCount(); i++) {
            int die = dice.rollD10();
            rolled.add(die);
            if (die == 5) naturalFive = true;
            if (die == 0) naturalZero = true;
            if (die == 9 || (die != 0 && die + drm >= preview.threshold())) hits++;
        }
        events.add(new GameEvent.DiceRolled(attacker.id(), kind, targetHex, rolled,
                preview.drmModifiers(), preview.threshold(), hits));
        for (Leader l : state.aliveLeadersAt(attacker.hex())) {
            if (l.side().equals(attacker.side())) l.setFoughtThisTurn(true);
        }
        for (Leader l : state.aliveLeadersAt(targetHex)) l.setFoughtThisTurn(true);
        return new RolledPool(hits, naturalFive, naturalZero);
    }

    /**
     * Simultaneous dice (counter-charge, Highlander): both pools are rolled before
     * any hits are allocated, so neither side's losses reduce the other's dice.
     */
    private void rollSimultaneous(Unit attackerA, CombatKind kindA, Hex targetA,
                                  Unit attackerB, CombatKind kindB, Hex targetB, Integer thresholdFloorB,
                                  Contexts.AfterHits afterHits, Contexts.CloseContext close,
                                  Contexts.ChargeContext charge, List<GameEvent> events) {
        CombatPreview previewA = previewCombat(attackerA, kindA, targetA);
        CombatPreview previewB = previewCombat(attackerB, kindB, targetB, thresholdFloorB, attackerB.hex());
        RolledPool poolA = rollPool(attackerA, kindA, targetA, previewA, events);
        RolledPool poolB = rollPool(attackerB, kindB, targetB, previewB, events);
        Contexts.Simultaneous second = new Contexts.Simultaneous(attackerB.id(), targetB, kindB,
                poolB.hits(), poolB.naturalFive(),
                state.aliveLeadersAt(targetB).stream().map(Leader::id).toList());
        Contexts.CombatContext ctx = new Contexts.CombatContext(attackerA.id(), targetA, kindA, poolA.hits(),
                poolA.naturalFive(), state.aliveLeadersAt(targetA).stream().map(Leader::id).toList(),
                false, afterHits, close, List.of(), charge, null, second, null,
                poolA.naturalZero(), null, List.of(), 0);
        allocateHits(ctx, events);
    }

    /** Allocates hits one at a time to the highest-MP unit; owner breaks ties (pending). */
    private void allocateHits(Contexts.CombatContext ctx, List<GameEvent> events) {
        int remaining = ctx.remainingHits();
        while (remaining > 0) {
            List<Unit> targets = state.aliveUnitsAt(ctx.targetHex());
            if (targets.isEmpty()) break;
            int maxMp = targets.stream().mapToInt(Unit::mp).max().orElseThrow();
            if (ctx.longRangeProtection() && maxMp <= 1) break; // hits ignored at 1 MP
            List<Unit> candidates = targets.stream().filter(u -> u.mp() == maxMp).toList();
            if (candidates.size() > 1) {
                setPending(new PendingDecision.HitAllocationTie(candidates.get(0).side(),
                        candidates.stream().map(Unit::id).toList(), ctx.withRemainingHits(remaining)), events);
                return;
            }
            applyHit(candidates.get(0), state.unitById(ctx.attackerUnitId()).side(), events);
            remaining--;
        }
        afterHitsAllocated(ctx.withRemainingHits(0), events);
    }

    /** One hit: -1 MP, EL/SK survival roll at 0, elimination + VP. */
    private void applyHit(Unit unit, Side vpAwardedTo, List<GameEvent> events) {
        unit.setMp(unit.mp() - 1);
        events.add(new GameEvent.UnitHit(unit.id(), Math.max(0, unit.mp())));
        if (unit.mp() <= 0) {
            if (unit.type() == UnitType.LI
                    && (natIs(unit, "BRITAIN", "TENACITY") || natIs(unit, "RUSSIA", "TENACITY"))) {
                int die = dice.rollD6();
                boolean survived = die == 1;
                events.add(new GameEvent.SurvivalRoll(unit.id(), die, survived));
                if (survived) { unit.setMp(1); return; }
            }
            if (unit.type() == UnitType.EL || unit.type() == UnitType.SK) {
                int die = dice.rollD6();
                boolean survived = die <= 2;
                events.add(new GameEvent.SurvivalRoll(unit.id(), die, survived));
                if (survived) { unit.setMp(1); return; }
            }
            unit.setMp(0);
            unit.setEliminated(true);
            state.addVpFromEliminations(vpAwardedTo, unit.vp());
            events.add(new GameEvent.UnitEliminated(unit.id(), vpAwardedTo, unit.vp()));
        }
    }

    private void afterHitsAllocated(Contexts.CombatContext ctx, List<GameEvent> events) {
        // Leader casualty: leader in hex when dice were rolled and (natural 5 or all
        // units eliminated). D6 per leader, 1 = eliminated, base CAP -1 (min 0).
        boolean allEliminated = state.aliveUnitsAt(ctx.targetHex()).isEmpty();
        if (ctx.naturalFiveRolled() || allEliminated) {
            Side attackerSide = state.unitById(ctx.attackerUnitId()).side();
            for (int leaderId : ctx.leaderIdsInTargetHex()) {
                Leader leader = state.leaderById(leaderId);
                if (!leader.alive() || !leader.hex().equals(ctx.targetHex())) continue;
                int die = dice.rollD6();
                boolean eliminated = die == 1;
                events.add(new GameEvent.LeaderCasualtyCheck(leaderId, die, eliminated));
                if (eliminated) eliminateLeader(leader, attackerSide, events);
            }
        }
        if (ctx.secondPool() != null) {
            Contexts.Simultaneous second = ctx.secondPool();
            Contexts.CombatContext secondCtx = new Contexts.CombatContext(second.attackerUnitId(),
                    second.targetHex(), second.kind(), second.hits(), second.naturalFiveRolled(),
                    second.leaderIdsInTargetHex(), false, ctx.afterHits(), ctx.close(),
                    ctx.remainingMovePath(), ctx.charge(), ctx.chargeTargetAfterMove(), null,
                    ctx.skirmishFireTargetAfterMove(), false, null, ctx.highlandRemaining(), 0);
            allocateHits(secondCtx, events);
            return;
        }
        // Lone surviving leaders in the target hex are placed with friendly units,
        // unless an advance into the hex is about to be offered (placement then
        // happens if/when the advance is taken; see AdvanceChoice resolution).
        boolean advanceOffer = ctx.afterHits() == Contexts.AfterHits.FIRE_ADVANCE
                && state.aliveUnitsAt(ctx.targetHex()).isEmpty()
                && state.unitById(ctx.attackerUnitId()).alive()
                && state.unitById(ctx.attackerUnitId()).unitClass() != UnitClass.CANNONS
                && crossingProblem(state.unitById(ctx.attackerUnitId()).hex(),
                        state.unitById(ctx.attackerUnitId()).impassableEntryHex(),
                        ctx.targetHex()) == null;
        if (!advanceOffer) {
            for (Leader leader : state.aliveLeadersAt(ctx.targetHex())) {
                boolean friendlyUnits = state.aliveUnitsAt(ctx.targetHex()).stream()
                        .anyMatch(u -> u.side().equals(leader.side()));
                if (!friendlyUnits) {
                    if (!placeLoneLeader(leader, events, null, null, List.of(), ctx, null, null, null, null)) {
                        return; // paused; after-hits step runs after placement
                    }
                }
            }
        }
        runAfterHits(ctx, events);
    }

    private void eliminateLeader(Leader leader, Side vpAwardedTo, List<GameEvent> events) {
        leader.setEliminated(true);
        state.incrementBaseCapReduction(leader.side());
        state.addVpFromEliminations(vpAwardedTo, leader.vpValue());
        events.add(new GameEvent.LeaderEliminated(leader.id(), vpAwardedTo, leader.vpValue()));
    }

    private void runAfterHits(Contexts.CombatContext ctx, List<GameEvent> events) {
        Unit attacker = state.unitById(ctx.attackerUnitId());
        switch (ctx.afterHits()) {
            case NONE -> { }
            case FIRE_ADVANCE -> {
                if (attacker.alive() && attacker.unitClass() != UnitClass.CANNONS
                        && HexGrid.distance(attacker.hex(), ctx.targetHex()) == 1
                        && state.aliveUnitsAt(ctx.targetHex()).isEmpty()
                        && crossingProblem(attacker.hex(), attacker.impassableEntryHex(),
                                ctx.targetHex()) == null) {
                    setPending(new PendingDecision.AdvanceChoice(attacker.side(), attacker.id(), ctx.targetHex()), events);
                }
            }
            case SKIRMISH_MOVE -> {
                if (attacker.alive() && ctx.remainingMovePath() != null && !ctx.remainingMovePath().isEmpty()) {
                    executeMoveSteps(attacker, ctx.remainingMovePath(), events);
                }
            }
            case AMBUSH_CONTINUE_MOVE -> {
                Unit mover = state.unitById(ctx.attackerUnitId()); // mover id stored as attacker for ambush
                // For ambush, attackerUnitId is the ambusher; the mover is in remainingMovePath's owner.
                // The mover id is carried in close.attackerUnitId by construction (see ambush resolution).
                Unit moving = ctx.close() != null ? state.unitById(ctx.close().attackerUnitId()) : mover;
                if (moving.alive()) {
                    continueMoveAfterAmbush(moving, ctx.remainingMovePath(), ctx.chargeTargetAfterMove(),
                            ctx.skirmishFireTargetAfterMove(), ctx.highlandRemaining(), events);
                }
            }
            case CLOSE_ATTACKER_DICE -> continueCloseDefensive(ctx.close(), events);
            case CLOSE_RETREATS -> continueCloseRetreats(ctx.close(), events);
            case CHARGE_AFTER_DEFENSIVE -> continueChargeDefensive(ctx.charge(), events);
            case CHARGE_RETREATS -> continueChargeRetreats(ctx.charge(), events);
            case R1_EXCHANGE -> continueR1Exchange(ctx, events);
        }
    }

    // ----------------------------------------------------------- close combat

    private void closeCombat(Command.CloseCombat c, List<GameEvent> events) {
        Unit attacker = requireActiveUnit(c.unitId());
        if (attacker.unitClass() == UnitClass.CANNONS) {
            throw new Exceptions.IllegalCommandException(
                    "Cannons are not listed for Close Combat and cannot declare it (Actions Table)");
        }
        if (!HexGrid.adjacent(attacker.hex(), c.targetHex())) {
            throw new Exceptions.IllegalCommandException("Close combat target must be adjacent");
        }
        List<Unit> defenders = state.aliveUnitsAt(c.targetHex()).stream()
                .filter(u -> !u.side().equals(attacker.side())).toList();
        if (defenders.isEmpty()) {
            throw new Exceptions.IllegalCommandException("No enemy units in " + c.targetHex());
        }
        if (fortifiedAgainstCloseOrCharge(c.targetHex())) {
            throw new Exceptions.IllegalCommandException(
                    "Fortified City hex " + c.targetHex() + " cannot be targeted by Close Combat");
        }
        previewCombat(attacker, CombatKind.CLOSE, c.targetHex());
        payCap("CLOSE", attacker);
        attacker.setActedThisTurn(true);
        // Russian Hussars automatically retreat if targeted by Infantry
        // using Close Combat (Optional Nationality Rule).
        List<Unit> russianHussars = attacker.unitClass() == UnitClass.INFANTRY
                ? defenders.stream().filter(u -> u.type() == UnitType.HU
                        && natIs(u, "RUSSIA", "HUSSARS_WITHDRAWAL")).toList()
                : List.of();
        if (!russianHussars.isEmpty()) {
            Contexts.CloseContext close = new Contexts.CloseContext(attacker.id(), c.targetHex(),
                    defenders.stream().map(Unit::id).toList(), List.of(),
                    russianHussars.stream().map(Unit::id).toList(), List.of(),
                    Contexts.ClosePhase.WITHDRAW);
            continueCloseWithdraw(close, events);
            return;
        }
        boolean withdrawEligible = attacker.unitClass() == UnitClass.INFANTRY
                && defenders.stream().anyMatch(u -> u.unitClass() == UnitClass.LIGHT_FOOTMEN
                        || u.unitClass() == UnitClass.HORSEMEN);
        setPending(new PendingDecision.CloseCombatReaction(defenders.get(0).side(),
                attacker.id(), c.targetHex(), withdrawEligible), events);
    }

    /** Stand path: defender morale checks, defensive fire, then attacker dice. */
    private void closeStand(Contexts.CloseContext close, List<GameEvent> events) {
        Unit attacker = state.unitById(close.attackerUnitId());
        List<Unit> defenders = state.aliveUnitsAt(close.targetHex()).stream()
                .filter(u -> !u.side().equals(attacker.side())).toList();
        // Morale: Infantry first; a stacked Cannon auto-passes if the Infantry passes,
        // otherwise checks separately (plan 6.5).
        List<Integer> passed = new ArrayList<>();
        List<Integer> failed = new ArrayList<>(close.failedDefenderUnitIds());
        defenders = defenders.stream().filter(u -> !failed.contains(u.id())).toList();
        Unit infantry = defenders.stream().filter(u -> u.unitClass() == UnitClass.INFANTRY).findFirst().orElse(null);
        Boolean infantryPassed = null;
        if (infantry != null) {
            infantryPassed = moraleCheck(infantry, "close combat defence", null, attacker.hex(), events);
            (infantryPassed ? passed : failed).add(infantry.id());
        }
        for (Unit defender : defenders) {
            if (defender == infantry) continue;
            if (defender.unitClass() == UnitClass.CANNONS && infantry != null && infantryPassed) {
                passed.add(defender.id());
            } else {
                boolean ok = moraleCheck(defender, "close combat defence", null, attacker.hex(), events);
                (ok ? passed : failed).add(defender.id());
            }
        }
        if (natIs(attacker, "TURKEY", "FIERCE_CHARGE")) {
            for (int ignored : passed) {
                if (attacker.alive()) applyHit(attacker, state.scenario().otherSide(attacker.side()), events);
            }
        }
        Contexts.CloseContext ctx = new Contexts.CloseContext(close.attackerUnitId(), close.targetHex(),
                defenders.stream().map(Unit::id).toList(), failed, List.of(), passed,
                Contexts.ClosePhase.DEFENSIVE_FIRE);
        continueCloseDefensive(ctx, events);
    }

    private void continueCloseDefensive(Contexts.CloseContext close, List<GameEvent> events) {
        Unit attacker = state.unitById(close.attackerUnitId());
        List<Integer> queue = new ArrayList<>(close.defensiveQueue());
        while (!queue.isEmpty()) {
            int defenderId = queue.remove(0);
            Unit defender = state.unitById(defenderId);
            if (!defender.alive() || !attacker.alive() || !canDefensiveFire(defender)) continue;
            Contexts.CloseContext next = close.withDefensiveQueue(queue);
            rollCombatDice(defender, CombatKind.DEFENSIVE, attacker.hex(),
                    Contexts.AfterHits.CLOSE_ATTACKER_DICE, next, null, events);
            return; // continuation re-enters here after hits/leader checks
        }
        // Attacker's close-combat dice. A Highlander defender that stood rolls its own
        // close-combat dice simultaneously; modelled as rolling immediately after the
        // attacker's dice are rolled but before hits are allocated is not possible in
        // this sequential pipeline, so the Highlander rolls first here if it passed
        // morale, then the attacker rolls regardless of the outcome unless eliminated.
        // PROVISIONAL sequencing; verify against rulebook (plan 6.5).
        if (!attacker.alive()) { finishClose(close, events); return; }
        Unit highlander = state.aliveUnitsAt(close.targetHex()).stream()
                .filter(u -> u.type() == UnitType.HL && !close.failedDefenderUnitIds().contains(u.id()))
                .findFirst().orElse(null);
        if (highlander != null) {
            // Highlander that stood rolls its own Close Combat dice simultaneous
            // with the attacker's (rulebook Close Combat Special Cases).
            rollSimultaneous(attacker, CombatKind.CLOSE, close.targetHex(),
                    highlander, CombatKind.CLOSE, attacker.hex(), null,
                    Contexts.AfterHits.CLOSE_RETREATS, close.withPhase(Contexts.ClosePhase.RETREATS),
                    null, events);
            return;
        }
        rollCombatDice(attacker, CombatKind.CLOSE, close.targetHex(),
                Contexts.AfterHits.CLOSE_RETREATS, close.withPhase(Contexts.ClosePhase.RETREATS), null, events);
    }

    private void continueCloseRetreats(Contexts.CloseContext close, List<GameEvent> events) {
        continueCloseRetreats(close, true, events);
    }

    private void continueCloseRetreats(Contexts.CloseContext close, boolean rebuildQueue,
                                       List<GameEvent> events) {
        // Failed-morale defenders that survived retreat one hex away from the attacker.
        // rebuildQueue is only for the first entry (queue derived from failed
        // defenders); continuations carry the explicit remaining queue, so a
        // unit that could not retreat is never retried.
        List<Integer> queue = new ArrayList<>(close.retreatQueue());
        if (rebuildQueue && queue.isEmpty()) {
            for (int id : close.failedDefenderUnitIds()) {
                Unit u = state.unitById(id);
                if (u.alive() && u.hex().equals(close.targetHex())) queue.add(id);
            }
        }
        while (!queue.isEmpty()) {
            int unitId = queue.remove(0);
            Unit unit = state.unitById(unitId);
            if (!unit.alive() || !unit.hex().equals(close.targetHex())) continue;
            Contexts.CloseContext next = close.withRetreatQueue(queue);
            beginRetreat(unit, state.unitById(close.attackerUnitId()).hex(), false, next, null, null, events);
            return;
        }
        finishClose(close, events);
    }

    /** Mandatory advance if the hex was emptied; cannons never advance. */
    private void finishClose(Contexts.CloseContext close, List<GameEvent> events) {
        Unit attacker = state.unitById(close.attackerUnitId());
        if (attacker.alive() && attacker.unitClass() != UnitClass.CANNONS
                && state.aliveUnitsAt(close.targetHex()).isEmpty()
                && HexGrid.adjacent(attacker.hex(), close.targetHex())) {
            advanceInto(attacker, close.targetHex(), events);
        }
    }

    private void advanceInto(Unit unit, Hex into, List<GameEvent> events) {
        String crossing = crossingProblem(unit.hex(), unit.impassableEntryHex(), into);
        if (crossing != null) {
            // Even a mandatory advance may not cross impassable terrain.
            events.add(new GameEvent.AdvanceBlocked(unit.id(), into, crossing));
            return;
        }
        String stacking = stackingProblem(unit, into, occupantsExcept(into, unit));
        if (stacking != null) {
            // E.g. a friendly baggage train holds the hex (slot / Infantry ban).
            // An enemy train never blocks: the advance captures it.
            events.add(new GameEvent.AdvanceBlocked(unit.id(), into, stacking));
            return;
        }
        Hex from = unit.hex();
        moveUnitTo(unit, into);
        captureBaggageAt(unit, events);
        if (state.overstackActive().contains(from)) state.clearOverstack(from);
        events.add(new GameEvent.Advanced(unit.id(), from, into));
        for (Leader leader : state.aliveLeadersAt(into)) {
            if (!leader.side().equals(unit.side())) {
                placeLoneLeader(leader, events, null, null, List.of());
                if (state.pending() != null) return;
            }
        }
    }

    // ------------------------------------------------- retreat / displacement

    /** Explicit depth guard for displacement chains (each step also moves
     *  strictly farther from the attacker, so real chains are far shorter). */
    static final int MAX_DISPLACEMENT_DEPTH = 16;

    /** One legal retreat destination; displacedUnitId -1 = plain move. */
    private record RetreatOption(Hex destination, int displacedUnitId) {}

    /**
     * Begins a retreat (failed morale) or withdraw (passed morale, before
     * combat) of {@code unit} one hex away from {@code awayFrom}, including
     * displacement chains (RULES_SPEC section 10.2): a destination whose
     * stacking would be violated may displace a friendly unit there, which
     * retreats in turn (recursively). Both the retreating and the displaced
     * unit morale-check before moving; failure still moves but loses 1 MP,
     * and a new hex adjacent to an enemy triggers the usual further check.
     * The owner chooses destinations and which unit is displaced at explicit
     * pending decisions; only viable options are offered (a displacement is
     * listed only if the displaced unit itself has a legal retreat, checked
     * recursively with a visited-unit/hex loop guard and depth limit), so a
     * chosen chain can always complete. Exactly one continuation (close,
     * charge or fire-withdraw) is driven when the chain finishes, including
     * leader free-withdraw choices and lone-leader placement. No legal
     * destination: retreat loses 1 MP and stays; a fire withdraw simply
     * stands and takes the fire.
     */
    private void beginRetreat(Unit unit, Hex awayFrom, boolean withdraw,
                              Contexts.CloseContext close, Contexts.ChargeContext charge,
                              Contexts.WithdrawFire withdrawFire, List<GameEvent> events) {
        int attackerId = close != null ? close.attackerUnitId()
                : charge != null ? charge.attackerUnitId() : withdrawFire.attackerUnitId();
        Contexts.RetreatContext ctx = Contexts.RetreatContext.start(
                attackerId, awayFrom, withdraw, close, charge, withdrawFire);
        // Rigid Artillery: cannot Retreat, destroyed if forced to Retreat
        // (it still rolled Defensive Fire earlier in the sequence).
        if (!withdraw && unitHasSsrEffect(unit, "RETREAT_DESTROYS")) {
            destroyForcedRetreat(unit, attackerId, events);
            finishRetreat(ctx, events);
            return;
        }
        List<RetreatOption> options = retreatOptions(unit, awayFrom,
                List.of(unit.id()), List.of(unit.hex()), 0);
        if (options.isEmpty()) {
            if (withdrawFire != null) {
                // Nowhere to withdraw to: stand and take the fire.
                Unit attacker = state.unitById(attackerId);
                int range = HexGrid.distance(attacker.hex(), unit.hex());
                Contexts.AfterHits after = withdrawFire.skirmishMoveAfter() != null
                        ? Contexts.AfterHits.SKIRMISH_MOVE : Contexts.AfterHits.FIRE_ADVANCE;
                rollCombatDice(attacker, CombatKind.fireAtRange(range), unit.hex(), after, null,
                        withdrawFire.skirmishMoveAfter(), events);
            } else {
                applyHit(unit, state.unitById(attackerId).side(), events);
                finishRetreat(ctx, events);
            }
            return;
        }
        offerRetreatOptions(ctx, unit, options, events);
    }

    private void destroyForcedRetreat(Unit unit, int attackerId, List<GameEvent> events) {
        if (unit.type() == UnitType.LI
                && (natIs(unit, "BRITAIN", "TENACITY") || natIs(unit, "RUSSIA", "TENACITY"))) {
            int die = dice.rollD6();
            boolean survived = die == 1;
            events.add(new GameEvent.SurvivalRoll(unit.id(), die, survived));
            if (survived) { unit.setMp(1); return; }
        }
        Side vpTo = state.unitById(attackerId).side();
        unit.setMp(0);
        unit.setEliminated(true);
        state.addVpFromEliminations(vpTo, unit.vp());
        events.add(new GameEvent.UnitEliminated(unit.id(), vpTo, unit.vp()));
    }

    /** Executes the single option, or pauses for the owner to choose. */
    private void offerRetreatOptions(Contexts.RetreatContext ctx, Unit unit,
                                     List<RetreatOption> options, List<GameEvent> events) {
        if (options.size() == 1) {
            executeRetreatOption(ctx, unit, options.get(0), events);
            return;
        }
        setPending(new PendingDecision.RetreatDestination(unit.side(), unit.id(),
                options.stream().map(RetreatOption::destination).toList(),
                options.stream().map(RetreatOption::displacedUnitId).toList(), ctx), events);
    }

    /**
     * All viable retreat options for {@code unit}: neighbours strictly
     * farther from {@code awayFrom}, not enemy-occupied, not already in the
     * chain. Plain options satisfy stacking as-is; displacement options
     * remove one friendly occupant (not already in the chain) so stacking is
     * satisfied, and that occupant must itself have a viable retreat
     * (recursively), unless it is destroyed instead of retreating
     * (RETREAT_DESTROYS), which always makes room.
     */
    private List<RetreatOption> retreatOptions(Unit unit, Hex awayFrom, List<Integer> chainUnitIds,
                                               List<Hex> chainHexes, int depth) {
        List<RetreatOption> out = new ArrayList<>();
        if (depth > MAX_DISPLACEMENT_DEPTH) return out;
        int currentDist = HexGrid.distance(unit.hex(), awayFrom);
        List<Hex> neighbours = new ArrayList<>(HexGrid.neighbors(unit.hex()));
        neighbours.sort(Comparator.comparing(HexGrid::label));
        for (Hex n : neighbours) {
            if (HexGrid.distance(n, awayFrom) <= currentDist) continue;
            if (chainHexes.contains(n)) continue;
            if (crossingProblem(unit.hex(), unit.impassableEntryHex(), n) != null) continue;
            List<Unit> occupants = occupantsExcept(n, unit);
            if (occupants.stream().anyMatch(o -> !o.side().equals(unit.side()))) continue;
            if (stackingProblem(unit, n, occupants) == null) {
                out.add(new RetreatOption(n, -1));
                continue;
            }
            if (depth >= MAX_DISPLACEMENT_DEPTH) continue;
            for (Unit occupant : occupants) {
                if (chainUnitIds.contains(occupant.id())) continue;
                List<Unit> remaining = occupants.stream().filter(o -> o.id() != occupant.id()).toList();
                if (stackingProblem(unit, n, remaining) != null) continue;
                if (unitHasSsrEffect(occupant, "RETREAT_DESTROYS")) {
                    out.add(new RetreatOption(n, occupant.id()));
                    continue;
                }
                List<Integer> nextChainUnits = new ArrayList<>(chainUnitIds);
                nextChainUnits.add(unit.id());
                nextChainUnits.add(occupant.id());
                List<Hex> nextChainHexes = new ArrayList<>(chainHexes);
                nextChainHexes.add(unit.hex());
                nextChainHexes.add(n);
                if (!retreatOptions(occupant, awayFrom, nextChainUnits, nextChainHexes, depth + 1).isEmpty()) {
                    out.add(new RetreatOption(n, occupant.id()));
                }
            }
        }
        out.sort(Comparator.comparing((RetreatOption o) -> HexGrid.label(o.destination()))
                .thenComparingInt(RetreatOption::displacedUnitId));
        return out;
    }

    private void executeRetreatOption(Contexts.RetreatContext ctx, Unit unit,
                                      RetreatOption option, List<GameEvent> events) {
        if (option.displacedUnitId() < 0) {
            moveRetreatingUnit(ctx, unit, option.destination(), !ctx.stack().isEmpty(), events);
            return;
        }
        Unit displaced = state.unitById(option.displacedUnitId());
        // Both units morale-check before either moves; failure still moves
        // but loses 1 MP. If the retreating unit is eliminated by its check,
        // the displacement is aborted (the displaced unit stays, unchecked).
        boolean retreaterPassed = moraleCheck(unit, "displacement (retreating unit)", null,
                ctx.awayFrom(), events);
        if (!retreaterPassed) {
            applyHit(unit, state.unitById(ctx.attackerUnitId()).side(), events);
            if (!unit.alive()) {
                proceedRetreatStack(ctx, events);
                return;
            }
        }
        if (unitHasSsrEffect(displaced, "RETREAT_DESTROYS")) {
            destroyForcedRetreat(displaced, ctx.attackerUnitId(), events);
            moveRetreatingUnit(ctx, unit, option.destination(), !ctx.stack().isEmpty(), events);
            return;
        }
        boolean displacedPassed = moraleCheck(displaced, "displacement (displaced unit)", null,
                ctx.awayFrom(), events);
        if (!displacedPassed) {
            applyHit(displaced, state.unitById(ctx.attackerUnitId()).side(), events);
            if (!displaced.alive()) {
                moveRetreatingUnit(ctx, unit, option.destination(), !ctx.stack().isEmpty(), events);
                return;
            }
        }
        // The displaced unit retreats first (choosing its destination, possibly
        // displacing in turn); this unit's frame waits on the stack.
        List<Contexts.RetreatFrame> stack = new ArrayList<>(ctx.stack());
        stack.add(new Contexts.RetreatFrame(unit.id(), option.destination(), displaced.id()));
        List<Integer> chainUnits = new ArrayList<>(ctx.chainUnitIds());
        chainUnits.add(unit.id());
        chainUnits.add(displaced.id());
        List<Hex> chainHexes = new ArrayList<>(ctx.chainHexes());
        chainHexes.add(unit.hex());
        chainHexes.add(option.destination());
        Contexts.RetreatContext next = ctx.withStack(stack).withChain(chainUnits, chainHexes);
        List<RetreatOption> displacedOptions = retreatOptions(displaced, ctx.awayFrom(),
                chainUnits, chainHexes, stack.size());
        if (displacedOptions.isEmpty()) {
            // Unreachable given the viability pre-check (state can only have
            // changed by the morale checks above); fail safe rather than
            // break stacking: the displaced unit loses 1 MP and stays, and
            // the waiting frame then cannot enter.
            applyHit(displaced, state.unitById(ctx.attackerUnitId()).side(), events);
            proceedRetreatStack(next, events);
            return;
        }
        offerRetreatOptions(next, displaced, displacedOptions, events);
    }

    /** Moves a retreating/withdrawing/displaced unit, then leader offers and adjacency check. */
    private void moveRetreatingUnit(Contexts.RetreatContext ctx, Unit unit, Hex destination,
                                    boolean wasDisplaced, List<GameEvent> events) {
        Hex from = unit.hex();
        moveUnitTo(unit, destination);
        captureBaggageAt(unit, events);
        if (state.overstackActive().contains(from)) state.clearOverstack(from);
        if (wasDisplaced) {
            events.add(new GameEvent.UnitDisplaced(unit.id(), from, destination));
        } else if (ctx.withdraw()) {
            events.add(new GameEvent.Withdrew(unit.id(), from, destination));
        } else {
            events.add(new GameEvent.Retreated(unit.id(), from, destination));
        }
        List<Integer> chainUnits = new ArrayList<>(ctx.chainUnitIds());
        chainUnits.add(unit.id());
        List<Hex> chainHexes = new ArrayList<>(ctx.chainHexes());
        chainHexes.add(from);
        chainHexes.add(destination);
        Contexts.RetreatContext next = ctx.withChain(chainUnits, chainHexes);
        // Leaders stacked with a withdrawing unit may withdraw with it for
        // free (core rule 9), each choosing in turn, before the adjacency
        // morale check (an accompanying leader's bonus then applies).
        if (ctx.withdraw() && !wasDisplaced) {
            List<Leader> leaders = state.aliveLeadersAt(from).stream()
                    .filter(l -> l.side().equals(unit.side()))
                    .filter(l -> crossingProblem(from, l.impassableEntryHex(), destination) == null)
                    .toList();
            if (!leaders.isEmpty()) {
                List<Integer> queue = leaders.stream().map(Leader::id).toList();
                Contexts.RetreatContext offerCtx = next.withLeaderOffers(
                        queue.subList(1, queue.size()), unit.id(), from, destination);
                setPending(new PendingDecision.LeaderWithdrawChoice(
                        leaders.get(0).side(), leaders.get(0).id(), unit.id(), from, destination,
                        offerCtx), events);
                return;
            }
        }
        adjacencyCheckAndProceed(next, unit, wasDisplaced, events);
    }

    /** Retreat/withdraw into a hex adjacent to an enemy triggers a morale check (fail = -1 MP). */
    private void adjacencyCheckAndProceed(Contexts.RetreatContext ctx, Unit unit,
                                          boolean wasDisplaced, List<GameEvent> events) {
        if (unit.alive()) {
            boolean adjacentEnemy = HexGrid.neighbors(unit.hex()).stream()
                    .anyMatch(n -> state.aliveUnitsAt(n).stream()
                            .anyMatch(u -> !u.side().equals(unit.side())));
            if (adjacentEnemy) {
                String reason = wasDisplaced ? "displaced adjacent to enemy"
                        : ctx.withdraw() ? "withdraw adjacent to enemy" : "retreat adjacent to enemy";
                boolean passed = moraleCheck(unit, reason, null, ctx.awayFrom(), events);
                if (!passed) applyHit(unit, state.unitById(ctx.attackerUnitId()).side(), events);
            }
        }
        proceedRetreatStack(ctx, events);
    }

    /** After a displaced unit vacates, the waiting frame's unit moves in. */
    private void proceedRetreatStack(Contexts.RetreatContext ctx, List<GameEvent> events) {
        if (ctx.stack().isEmpty()) {
            finishRetreat(ctx, events);
            return;
        }
        Contexts.RetreatFrame frame = ctx.stack().get(ctx.stack().size() - 1);
        Contexts.RetreatContext next = ctx.withStack(ctx.stack().subList(0, ctx.stack().size() - 1));
        Unit retreater = state.unitById(frame.unitId());
        if (!retreater.alive()) {
            proceedRetreatStack(next, events);
            return;
        }
        if (stackingProblem(retreater, frame.destination(),
                occupantsExcept(frame.destination(), retreater)) == null) {
            moveRetreatingUnit(next, retreater, frame.destination(), !next.stack().isEmpty(), events);
        } else {
            // Guard for the unreachable viability failure above: never break
            // stacking; the unit loses 1 MP and stays where it is.
            applyHit(retreater, state.unitById(ctx.attackerUnitId()).side(), events);
            proceedRetreatStack(next, events);
        }
    }

    /**
     * Chain complete: place any leaders the chain left alone (nearest
     * friendly unit, owner breaks ties), then drive the continuation.
     */
    private void finishRetreat(Contexts.RetreatContext ctx, List<GameEvent> events) {
        if (ctx.r1After() != null) {
            continueR1Retreats(ctx.r1After(), events);
            return;
        }
        if (!ctx.highlandRemaining().isEmpty()) {
            executeHighlandMoves(ctx.highlandRemaining(), events);
            return;
        }
        Side retreatingSide = state.scenario().otherSide(state.unitById(ctx.attackerUnitId()).side());
        for (Hex hex : ctx.chainHexes()) {
            for (Leader leader : state.aliveLeadersAt(hex)) {
                if (!leader.side().equals(retreatingSide)) continue;
                if (ctx.loneLeaderIds().contains(leader.id())) continue;
                if (ctx.declinedLeaderIds().contains(leader.id())) continue;
                boolean friendlyUnits = state.aliveUnitsAt(hex).stream()
                        .anyMatch(u -> u.side().equals(leader.side()));
                if (friendlyUnits) continue;
                List<Integer> attempted = new ArrayList<>(ctx.loneLeaderIds());
                attempted.add(leader.id());
                Contexts.RetreatContext next = ctx.withLoneLeaders(attempted);
                if (!placeLoneLeader(leader, events, null, null, List.of(),
                        null, null, null, null, next)) {
                    return; // paused on placement tie; resolution re-enters here
                }
                finishRetreat(next, events);
                return;
            }
        }
        if (ctx.withdrawFire() != null) {
            offerFireTargetChoice(state.unitById(ctx.attackerUnitId()),
                    ctx.withdrawFire().skirmishMoveAfter(), events);
        } else if (ctx.charge() != null) {
            if (ctx.charge().phase() == Contexts.ChargePhase.WITHDRAW) {
                continueChargeWithdraw(ctx.charge(), events);
            } else {
                continueChargeRetreats(ctx.charge(), false, events);
            }
        } else if (ctx.close() != null) {
            if (ctx.close().phase() == Contexts.ClosePhase.WITHDRAW) {
                continueCloseWithdraw(ctx.close(), events);
            } else {
                continueCloseRetreats(ctx.close(), false, events);
            }
        }
    }

    // -------------------------------------------------------- decision answers

    private void resolveDecision(int optionIndex, List<GameEvent> events) {
        PendingDecision pending = state.pending();
        if (optionIndex < 0 || optionIndex >= pending.options().size()) {
            throw new Exceptions.IllegalCommandException(
                    "Option index " + optionIndex + " out of range " + pending.options());
        }
        state.setPending(null);
        if (pending instanceof PendingDecision.WithdrawOrStand d) {
            Unit attacker = state.unitById(d.attackerUnitId());
            Unit defender = state.unitById(d.defenderUnitId());
            if (optionIndex == 1 || !defender.alive()) { // Stand
                beginFire(attacker, d.targetHex(), d.skirmishMoveAfter(), events, true);
            } else {
                boolean passed = moraleCheckDetailed(defender, "withdraw before fire", null,
                        withdrawNatModifiers(defender), attacker.hex(), events).passed();
                if (!passed) {
                    beginFire(attacker, d.targetHex(), d.skirmishMoveAfter(), events, true);
                } else {
                    beginRetreat(defender, attacker.hex(), true, null, null,
                            new Contexts.WithdrawFire(attacker.id(), d.skirmishMoveAfter()), events);
                }
            }
        } else if (pending instanceof PendingDecision.TargetChoice d) {
            Unit attacker = state.unitById(d.attackerUnitId());
            if (d.allowCancel() && optionIndex == d.candidateHexes().size()) {
                events.add(new GameEvent.FireCancelled(attacker.id(), "attacker declined a new target after withdraw"));
                if (d.skirmishMoveAfter() != null && !d.skirmishMoveAfter().isEmpty() && attacker.alive()) {
                    executeMoveSteps(attacker, d.skirmishMoveAfter(), events);
                }
            } else {
                Hex target = d.candidateHexes().get(optionIndex);
                beginFire(attacker, target, d.skirmishMoveAfter(), events, true);
            }
        } else if (pending instanceof PendingDecision.R1FireOrder d) {
            Unit attacker = state.unitById(d.attackerUnitId());
            startR1Exchange(attacker, d.targetHex(), d.skirmishMoveAfter(), optionIndex == 0, events);
        } else if (pending instanceof PendingDecision.HitAllocationTie d) {
            Unit chosen = state.unitById(d.candidateUnitIds().get(optionIndex));
            applyHit(chosen, state.unitById(d.context().attackerUnitId()).side(), events);
            allocateHits(d.context().withRemainingHits(d.context().remainingHits() - 1), events);
        } else if (pending instanceof PendingDecision.AdvanceChoice d) {
            if (optionIndex == 0) {
                advanceInto(state.unitById(d.unitId()), d.into(), events);
            } else {
                // Staying: lone leaders in the emptied hex are placed with friendly units.
                for (Leader leader : state.aliveLeadersAt(d.into())) {
                    if (state.aliveUnitsAt(d.into()).stream().noneMatch(u -> u.side().equals(leader.side()))) {
                        placeLoneLeader(leader, events, null, null, List.of());
                        if (state.pending() != null) return;
                    }
                }
            }
        } else if (pending instanceof PendingDecision.LeaderPlacementTie d) {
            Leader leader = state.leaderById(d.leaderId());
            Hex from = leader.hex();
            moveLeaderTo(leader, d.candidates().get(optionIndex));
            events.add(new GameEvent.LeaderDisplaced(leader.id(), from, leader.hex(), "lone leader placed"));
            if (d.advanceUnitId() != null && d.advanceInto() != null) {
                advanceInto(state.unitById(d.advanceUnitId()), d.advanceInto(), events);
            } else if (d.advanceUnitId() != null) {
                Unit mover = state.unitById(d.advanceUnitId());
                if (mover.alive()) {
                    continueMoveAfterAmbush(mover, d.remainingMovePath(), d.chargeTargetAfterMove(),
                            d.skirmishFireTargetAfterMove(), d.highlandRemaining(), events);
                }
            }
            if (state.pending() == null && d.afterPlacement() != null) {
                runAfterHits(d.afterPlacement(), events);
            }
            if (state.pending() == null && d.closeAfter() != null) {
                if (d.closeAfter().phase() == Contexts.ClosePhase.WITHDRAW) {
                    continueCloseWithdraw(d.closeAfter(), events);
                } else {
                    continueCloseRetreats(d.closeAfter(), events);
                }
            }
            if (state.pending() == null && d.retreatAfter() != null) {
                finishRetreat(d.retreatAfter(), events);
            }
            if (state.pending() == null && d.advanceUnitId() == null
                    && !d.highlandRemaining().isEmpty()) {
                executeHighlandMoves(d.highlandRemaining(), events);
            }
        } else if (pending instanceof PendingDecision.AcReplacement d) {
            if (optionIndex == d.candidateLeaderIds().size()) {
                // Declined; nothing happens.
            } else {
                Leader candidate = state.leaderById(d.candidateLeaderIds().get(optionIndex));
                if (d.retry()) {
                    if (state.capAvailable() < 1) {
                        throw new Exceptions.IllegalCommandException("Not enough CAP for a second replacement attempt");
                    }
                    state.setCapAvailable(state.capAvailable() - 1);
                }
                int die = dice.rollD6();
                if (die <= candidate.armyCommanderRating()) {
                    candidate.setRole(Leader.Role.ARMY_COMMANDER);
                    state.resetSeizeAttempts(d.decidingSide());
                    events.add(new GameEvent.AcReplaced(candidate.id()));
                } else {
                    events.add(new GameEvent.AcReplacementFailed(d.decidingSide(), candidate.id(), die));
                    if (!d.retry() && state.capAvailable() >= 1) {
                        setPending(new PendingDecision.AcReplacement(d.decidingSide(),
                                d.candidateLeaderIds(), true), events);
                    }
                }
            }
        } else if (pending instanceof PendingDecision.CloseCombatReaction d) {
            Contexts.CloseContext close = new Contexts.CloseContext(d.attackerUnitId(), d.targetHex(),
                    state.aliveUnitsAt(d.targetHex()).stream().map(Unit::id).toList(),
                    List.of(), List.of(), List.of(), Contexts.ClosePhase.WITHDRAW);
            if (optionIndex == 1 && d.withdrawEligible()) {
                closeWithdraw(close, events);
            } else {
                closeStand(close, events);
            }
        } else if (pending instanceof PendingDecision.RetreatDestination d) {
            Unit unit = state.unitById(d.unitId());
            executeRetreatOption(d.context(), unit,
                    new RetreatOption(d.destinations().get(optionIndex),
                            d.displacedUnitIds().get(optionIndex)), events);
        } else if (pending instanceof PendingDecision.LeaderWithdrawChoice d) {
            Leader leader = state.leaderById(d.leaderId());
            if (optionIndex == 0 && leader.alive()) {
                Hex from = leader.hex();
                moveLeaderTo(leader, d.to());
                events.add(new GameEvent.LeaderWithdrew(leader.id(), from, d.to()));
            }
            Contexts.RetreatContext ctx = d.context();
            if (optionIndex != 0) ctx = ctx.withDeclinedLeader(d.leaderId());
            if (!ctx.leaderOfferQueue().isEmpty()) {
                int nextLeaderId = ctx.leaderOfferQueue().get(0);
                Leader nextLeader = state.leaderById(nextLeaderId);
                Contexts.RetreatContext offerCtx = ctx.withLeaderOffers(
                        ctx.leaderOfferQueue().subList(1, ctx.leaderOfferQueue().size()),
                        ctx.leaderOfferUnitId(), ctx.leaderOfferFrom(), ctx.leaderOfferTo());
                setPending(new PendingDecision.LeaderWithdrawChoice(nextLeader.side(), nextLeaderId,
                        ctx.leaderOfferUnitId(), ctx.leaderOfferFrom(), ctx.leaderOfferTo(),
                        offerCtx), events);
            } else {
                adjacencyCheckAndProceed(ctx, state.unitById(ctx.leaderOfferUnitId()), false, events);
            }
        } else if (pending instanceof PendingDecision.ChargeReaction d) {
            Unit defender = state.unitById(d.defenderUnitId());
            String choice;
            if (defender.type() == UnitType.HL) {
                choice = optionIndex == 1 ? "WITHDRAW" : "STAND";
            } else {
                choice = optionIndex == 0 ? "WITHDRAW" : "COUNTERCHARGE";
            }
            List<String> choices = new ArrayList<>(d.charge().choices());
            choices.add(d.defenderUnitId() + ":" + choice);
            continueChargeChoices(d.charge().withChoices(choices), events);
        } else if (pending instanceof PendingDecision.AmbushOffer d) {
            Unit ambusher = state.unitById(d.ambusherUnitId());
            Unit mover = state.unitById(d.movingUnitId());
            state.markAmbushUsed(ambusher.id());
            if (optionIndex == 1) { // Let pass
                continueMoveAfterAmbush(mover, d.remainingPath(), d.chargeTargetAfterMove(),
                            d.skirmishFireTargetAfterMove(), d.highlandRemaining(), events);
            } else if (ambushAchieved(ambusher)) {
                // ambush-achieved: automatic success, no D6 roll (die 0 in the
                // event), so no failure / ambusher-loses-MP outcomes. The
                // once-per-unit-per-turn limit above still applies.
                events.add(new GameEvent.AmbushAttempt(ambusher.id(), mover.id(), 0,
                        "ambush achieved (scenario rule, automatic success)"));
                Contexts.CloseContext carrier = new Contexts.CloseContext(mover.id(), mover.hex(),
                        List.of(), List.of(), List.of(), List.of(), Contexts.ClosePhase.RETREATS);
                rollCombatDice(ambusher, CombatKind.CLOSE, mover.hex(),
                        Contexts.AfterHits.AMBUSH_CONTINUE_MOVE, carrier, d.remainingPath(),
                        null, d.chargeTargetAfterMove(), d.skirmishFireTargetAfterMove(),
                        0, null, d.highlandRemaining(), events);
            } else {
                int die = dice.rollD6();
                if (die <= 2) {
                    events.add(new GameEvent.AmbushAttempt(ambusher.id(), mover.id(), die, "ambush succeeded"));
                    Contexts.CloseContext carrier = new Contexts.CloseContext(mover.id(), mover.hex(),
                            List.of(), List.of(), List.of(), List.of(), Contexts.ClosePhase.RETREATS);
                    rollCombatDice(ambusher, CombatKind.CLOSE, mover.hex(),
                            Contexts.AfterHits.AMBUSH_CONTINUE_MOVE, carrier, d.remainingPath(),
                            null, d.chargeTargetAfterMove(), d.skirmishFireTargetAfterMove(),
                            0, null, d.highlandRemaining(), events);
                } else if (die == 6) {
                    events.add(new GameEvent.AmbushAttempt(ambusher.id(), mover.id(), die,
                            "ambush failed, ambusher loses 1 MP"));
                    applyHit(ambusher, mover.side(), events);
                    continueMoveAfterAmbush(mover, d.remainingPath(), d.chargeTargetAfterMove(),
                            d.skirmishFireTargetAfterMove(), d.highlandRemaining(), events);
                } else {
                    events.add(new GameEvent.AmbushAttempt(ambusher.id(), mover.id(), die, "ambush failed"));
                    continueMoveAfterAmbush(mover, d.remainingPath(), d.chargeTargetAfterMove(),
                            d.skirmishFireTargetAfterMove(), d.highlandRemaining(), events);
                }
            }
        } else {
            throw new IllegalStateException("Unhandled pending decision " + pending);
        }
    }

    /** After a successful withdraw the attacker may fire at a legal target or cancel. */
    private void offerFireTargetChoice(Unit attacker, List<Hex> skirmishMoveAfter, List<GameEvent> events) {
        List<Hex> candidates = legalFireTargets(attacker);
        if (candidates.isEmpty()) {
            events.add(new GameEvent.FireCancelled(attacker.id(), "no legal target after withdraw"));
            if (skirmishMoveAfter != null && !skirmishMoveAfter.isEmpty() && attacker.alive()) {
                executeMoveSteps(attacker, skirmishMoveAfter, events);
            }
            return;
        }
        setPending(new PendingDecision.TargetChoice(attacker.side(), attacker.id(), candidates, true,
                skirmishMoveAfter), events);
    }

    /** Close-combat withdraw: eligible defenders morale-check (DR/HU count as 4 MP) and retreat. */
    private void closeWithdraw(Contexts.CloseContext close, List<GameEvent> events) {
        Unit attacker = state.unitById(close.attackerUnitId());
        List<Integer> queue = new ArrayList<>();
        List<Integer> failed = new ArrayList<>();
        for (Unit defender : state.aliveUnitsAt(close.targetHex())) {
            if (defender.side().equals(attacker.side())) continue;
            boolean eligible = defender.unitClass() == UnitClass.LIGHT_FOOTMEN
                    || defender.unitClass() == UnitClass.HORSEMEN;
            if (!eligible) continue;
            Integer effectiveMp = (defender.type() == UnitType.DR || defender.type() == UnitType.HU) ? 4 : null;
            boolean passed = moraleCheckDetailed(defender, "withdraw from close combat", effectiveMp,
                    withdrawNatModifiers(defender), attacker.hex(), events).passed();
            // Failed withdraw: no defensive fire, must retreat after attacker dice.
            if (passed) queue.add(defender.id()); else failed.add(defender.id());
        }
        continueCloseWithdraw(close.withRetreatQueue(queue).withFailed(failed), events);
    }

    private void continueCloseWithdraw(Contexts.CloseContext close, List<GameEvent> events) {
        List<Integer> queue = new ArrayList<>(close.retreatQueue());
        while (!queue.isEmpty()) {
            int unitId = queue.remove(0);
            Unit unit = state.unitById(unitId);
            if (!unit.alive() || !unit.hex().equals(close.targetHex())) continue;
            Contexts.CloseContext next = close.withRetreatQueue(queue);
            beginRetreat(unit, state.unitById(close.attackerUnitId()).hex(), true, next, null, null, events);
            return;
        }
        // Anyone left in the hex stands and fights the stand sequence; empty hex = advance.
        Unit attacker = state.unitById(close.attackerUnitId());
        boolean defendersLeft = state.aliveUnitsAt(close.targetHex()).stream()
                .anyMatch(u -> !u.side().equals(attacker.side()));
        if (defendersLeft) closeStand(close, events);
        else finishClose(close, events);
    }

    /**
     * Continues a move after an ambush offer or leader-placement pause at the
     * mover's current hex: another qualified ambusher adjacent to this hex is
     * offered first, then the remaining path, then the charge/skirmish
     * continuation the move was part of.
     */
    private void continueMoveAfterAmbush(Unit mover, List<Hex> remainingPath, Hex chargeTarget,
                                         Hex skirmishFireTarget, List<GameEvent> events) {
        continueMoveAfterAmbush(mover, remainingPath, chargeTarget, skirmishFireTarget, List.of(), events);
    }

    private void continueMoveAfterAmbush(Unit mover, List<Hex> remainingPath, Hex chargeTarget,
                                         Hex skirmishFireTarget, List<String> highlandRemaining,
                                         List<GameEvent> events) {
        if (!mover.alive()) {
            if (!highlandRemaining.isEmpty()) executeHighlandMoves(highlandRemaining, events);
            return;
        }
        Unit ambusher = ambushCandidate(mover);
        if (ambusher != null) {
            setPending(new PendingDecision.AmbushOffer(ambusher.side(), ambusher.id(), mover.id(),
                    remainingPath, chargeTarget, skirmishFireTarget, highlandRemaining), events);
            return;
        }
        if (!remainingPath.isEmpty()) {
            executeMoveSteps(mover, remainingPath, events, chargeTarget, skirmishFireTarget,
                    highlandRemaining);
        } else if (chargeTarget != null) {
            beginChargeReactions(mover, chargeTarget, events);
        } else if (skirmishFireTarget != null) {
            beginSkirmishFire(mover, skirmishFireTarget, events);
        } else if (!highlandRemaining.isEmpty()) {
            executeHighlandMoves(highlandRemaining, events);
        }
    }

    // ------------------------------------------------ optional Highland Move

    private void highlandMove(Command.HighlandMove c, List<GameEvent> events) {
        if (!state.optionalRules().nationalityRules()) {
            throw new Exceptions.IllegalCommandException("Highland Move needs Nationality Rules");
        }
        if (c.moves().isEmpty()) throw new Exceptions.IllegalCommandException("Highland Move needs a move");
        if (state.capAvailable() < 4) throw new Exceptions.IllegalCommandException("Highland Move costs 4 CAP");
        // Validate all before spending.
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        for (String move : c.moves()) {
            String[] parts = move.split(":", 2);
            if (parts.length != 2) throw new Exceptions.IllegalCommandException("Bad Highland move " + move);
            Unit unit = state.unitById(Integer.parseInt(parts[0]));
            Hex dest = HexGrid.parse(parts[1]);
            if (!seen.add(unit.id())) throw new Exceptions.IllegalCommandException("Duplicate Highland move");
            if (!unit.alive() || !unit.side().equals(state.activeSide()) || unit.actedThisTurn()
                    || unit.type() != UnitType.HL || !"JACOBITE".equals(unit.nationality())
                    || immobile(unit)) {
                throw new Exceptions.IllegalCommandException("Not an eligible Highlander: " + unit.id());
            }
            if (HexGrid.distance(unit.hex(), dest) != 1) {
                throw new Exceptions.IllegalCommandException("Highland Move is exactly 1 hex (hard limit)");
            }
            validateUnitPath(unit, List.of(dest), 1);
        }
        state.setCapAvailable(state.capAvailable() - 4);
        for (String move : c.moves()) {
            Unit unit = state.unitById(Integer.parseInt(move.split(":", 2)[0]));
            unit.setActedThisTurn(true);
        }
        executeHighlandMoves(c.moves(), events);
    }

    private void executeHighlandMoves(List<String> moves, List<GameEvent> events) {
        List<String> remaining = new ArrayList<>(moves);
        while (!remaining.isEmpty()) {
            String move = remaining.remove(0);
            String[] parts = move.split(":", 2);
            Unit unit = state.unitById(Integer.parseInt(parts[0]));
            Hex dest = HexGrid.parse(parts[1]);
            if (!unit.alive() || HexGrid.distance(unit.hex(), dest) != 1) continue;
            try {
                validateUnitPath(unit, List.of(dest), 1);
            } catch (RuntimeException e) {
                continue; // board changed under a pause; skip this Highlander
            }
            executeMoveSteps(unit, List.of(dest), events, null, null, remaining);
            return; // executeMoveSteps continues the rest (or pauses carrying them)
        }
    }

}
