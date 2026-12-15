package com.roundshot.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;

/**
 * The rules engine. Commands in, events out. A side plays its whole turn
 * with no input from the opponent: defender reactions are an engine rule
 * (see {@link Reaction}), retreat/withdraw destinations, displacement
 * chains, hit-allocation ties, leader placement/following and ambush are
 * automatic and deterministic apart from the dice, and the only pending
 * decisions are the active side's own (re-aiming fire after a defender gave
 * way, advancing after range-1 fire, Army Commander replacement on its own
 * turn). Initiative is dynamic: the holder acts first each game turn, and
 * the side that acted second may spend 1 remaining CAP at the end of its
 * turn to try to seize it for the next game turn.
 *
 * <p>Scenario traits are data-driven SSR assignments; the engine knows no
 * countries, scenario dates or per-game rule toggles. Formation/facing
 * remain out of scope.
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
        this.state = new GameState(scenario, charts);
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
        else if (command instanceof Command.EndTurn c) endTurn(c.attemptSeize(), events);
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
        Side active = state.activeSide();
        out.add(new Command.EndTurn());
        if (canAttemptSeize()) out.add(new Command.EndTurn(true));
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
                        u.type());
                if (chargeRange != null && chargeRange >= 1 && chargeRange <= 5
                        && u.unitClass() == UnitClass.HORSEMEN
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
                boolean skirmishType = u.type() == UnitType.SK
                        || u.unitClass() == UnitClass.HORSEMEN;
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
     * dice outcomes (reactions are automatic), so the trial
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

    // ------------------------------------------- combat-only enumeration

    /**
     * One attack a side could declare at the start of a turn of its own:
     * the acting unit, the dice-pool kind, the hex it strikes from (the
     * end of the approach for a charge, its own hex otherwise), the target
     * hex and the CAP cost. Path identity beyond the striking hex is not
     * kept, because it does not change the pool.
     */
    public record CombatOption(int unitId, CombatKind kind, Hex fromHex,
                               Hex targetHex, int capCost) {}

    /**
     * Every Fire / Close Combat / Charge {@code side} could declare if a
     * turn of its own started in this position with {@code assumedCap} CAP,
     * validated directly against the same rules the real commands face
     * (LOS, nearest target, chart cells, fortified city, immobility,
     * stacking, stop terrain, impassable crossings, trait cost overrides)
     * -- no trial copies, and unlike {@link #legalCommands()} it works for
     * either side at any moment, which is what an AI pricing the
     * opponent's next turn needs.
     *
     * <p>Turn-start assumptions, all of them what {@code startSideTurn}
     * would actually do: acted flags are ignored, no CAP reduction is
     * declared, and an option is listed when its own cost fits
     * {@code assumedCap} (sharing one pool between options is the
     * caller's problem). The current turn number still governs scenario
     * immobility, so a unit immobile through this turn stays immobile in
     * the hypothetical turn even when that turn would really be the next
     * game turn. Skirmish is deliberately absent: in sampled AI games it
     * carried about 3.5% of legal threat damage, against Fire 60%,
     * Charge 23% and Close 13%, and its move-then-fire form is the
     * expensive one to enumerate. Options whose chart or trait values are
     * unknown are skipped, as in {@link #legalCommands()}; a blank battle
     * cell for Close/Charge is left for the caller's pricing to reject,
     * again as {@code legalCommands()} leaves it.
     */
    public List<CombatOption> combatOptions(Side side, double assumedCap) {
        List<CombatOption> out = new ArrayList<>();
        if (state.phase() == GameState.Phase.GAME_OVER || assumedCap <= 0) return out;
        List<Unit> units = state.units();
        List<Hex> enemyHexes = null; // built lazily: only chargers need it
        for (Unit u : units) {
            if (!u.alive() || !u.side().equals(side)) continue;
            try {
                int fireCost = effectiveCost("FIRE", u, false);
                if (fireCost <= assumedCap) {
                    for (Hex target : legalFireTargets(u)) {
                        out.add(new CombatOption(u.id(),
                                CombatKind.fireAtRange(HexGrid.distance(u.hex(), target)),
                                u.hex(), target, fireCost));
                    }
                }
            } catch (Exceptions.UnknownDataException ignored) { }
            try {
                if (u.unitClass() != UnitClass.CANNONS) {
                    int closeCost = effectiveCost("CLOSE", u, false);
                    if (closeCost <= assumedCap) {
                        for (Hex n : HexGrid.neighbors(u.hex())) {
                            if (hasEnemyAt(units, n, side)
                                    && !fortifiedAgainstCloseOrCharge(n)) {
                                out.add(new CombatOption(u.id(), CombatKind.CLOSE,
                                        u.hex(), n, closeCost));
                            }
                        }
                    }
                }
            } catch (Exceptions.UnknownDataException ignored) { }
            try {
                Integer chargeRange = state.charts().chargeRangeOrNull(u.type());
                if (chargeRange != null && chargeRange >= 1 && chargeRange <= 5
                        && u.unitClass() == UnitClass.HORSEMEN && !immobile(u)) {
                    int chargeCost = effectiveCost("CHARGE", u, false);
                    if (chargeCost <= assumedCap) {
                        if (enemyHexes == null) enemyHexes = enemyHexes(side);
                        addChargeOptions(u, chargeRange, chargeCost, units,
                                enemyHexes, out);
                    }
                }
            } catch (Exceptions.UnknownDataException ignored) { }
        }
        return out;
    }

    private static boolean hasEnemyAt(List<Unit> units, Hex hex, Side side) {
        for (Unit u : units) {
            if (u.alive() && !u.side().equals(side) && u.hex().equals(hex)) return true;
        }
        return false;
    }

    /**
     * Charge options for one horseman, by direct validation instead of the
     * trial copies {@link #legalCommands()} uses: the charger may not start
     * adjacent to an enemy, needs line of sight to the target from where
     * it stands, and must have a simple path of 1..chargeRange legal steps
     * (crossing, stacking; stop terrain only as the final hex) ending
     * adjacent to the target. The depth-first walk prunes illegal steps as
     * it goes and never expands past stop terrain, so it stays tiny at the
     * shipped charge ranges. One option per (target, striking hex).
     */
    private void addChargeOptions(Unit u, int chargeRange, int cost,
                                  List<Unit> units, List<Hex> enemyHexes,
                                  List<CombatOption> out) {
        for (Hex n : HexGrid.neighbors(u.hex())) {
            if (hasEnemyAt(units, n, u.side())) return; // starts adjacent to an enemy
        }
        List<Hex> targets = new ArrayList<>();
        for (Hex target : enemyHexes) {
            if (HexGrid.distance(u.hex(), target) <= chargeRange + 1
                    && !fortifiedAgainstCloseOrCharge(target)
                    && hasLineOfSight(u.hex(), target)) {
                targets.add(target);
            }
        }
        if (targets.isEmpty()) return;
        // Striking hexes reachable by a legal simple path.
        List<Hex> ends = new ArrayList<>();
        List<Hex> path = new ArrayList<>();
        chargeWalk(u, u.hex(), u.impassableEntryHex(), chargeRange, path, ends);
        for (Hex target : targets) {
            for (Hex end : ends) {
                if (HexGrid.adjacent(end, target)) {
                    out.add(new CombatOption(u.id(), CombatKind.CHARGE, end,
                            target, cost));
                }
            }
        }
    }

    private void chargeWalk(Unit u, Hex at, Hex entryHex, int stepsLeft,
                            List<Hex> path, List<Hex> ends) {
        if (stepsLeft == 0) return;
        for (Hex step : HexGrid.neighbors(at)) {
            if (step.equals(u.hex()) || path.contains(step)) continue;
            if (crossingProblem(at, entryHex, step) != null) continue;
            if (stackingProblem(u, step, occupantsExcept(step, u)) != null) continue;
            if (!ends.contains(step)) ends.add(step);
            // Stop terrain may end a charge path but never be charged through.
            if (stopsMovementFor(u, step, at)) continue;
            path.add(step);
            chargeWalk(u, step, entryAfterStep(at, entryHex, step),
                    stepsLeft - 1, path, ends);
            path.remove(path.size() - 1);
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

    /** Holder first, then the other side. There is no round-start phase. */
    private void beginGameTurn(List<GameEvent> events) {
        Side holder = state.initiativeHolder();
        state.setTurnOrder(List.of(holder, state.scenario().otherSide(holder)));
        state.setTurnOrderIndex(0);
        state.setPhase(GameState.Phase.ACTIVATION);
        startSideTurn(holder, events);
    }

    /**
     * Whether the active side may end its turn with a seize attempt
     * ({@code new Command.EndTurn(true)}): the other side held the initiative
     * this game turn (so this side acted second), a next game turn exists,
     * at least 1 current CAP remains to spend, its Army Commander is alive,
     * and that commander has attempts left. The attempts limit is kept from
     * the old rule -- at most the Army Commander's rating of attempts per
     * commander, reset on replacement -- because 1 leftover CAP is often
     * nearly free, so the CAP cost alone would allow fishing every turn.
     */
    public boolean canAttemptSeize() { return seizeIneligibilityReason() == null; }

    /** Why a seize attempt is not legal now, or null if it is (UI tooltips). */
    public String seizeIneligibilityReason() {
        if (state.phase() == GameState.Phase.GAME_OVER) return "the game is over";
        if (state.pending() != null) return "a decision is pending";
        Side side = state.activeSide();
        if (state.initiativeHolder().equals(side)) {
            return side + " already holds the initiative this game turn";
        }
        if (state.turn() >= state.scenario().turns()) return "there is no next game turn";
        if (state.capAvailable() < 1) return "no CAP left to spend on the attempt";
        Leader ac = state.armyCommander(side);
        if (ac == null) return side + " has no Army Commander";
        if (state.seizeAttemptsUsed(side) >= ac.rating()) {
            return "seize attempts exhausted for this Army Commander ("
                    + ac.rating() + ")";
        }
        return null;
    }

    /**
     * Exact success probability of a seize attempt by the active side now
     * (D6 + its Army Commander rating must exceed D6 + the holder's, a dead
     * holder commander rating 0), or 0 when no attempt is legal.
     */
    public double seizeSuccessProbability() {
        if (!canAttemptSeize()) return 0.0;
        int challenger = state.armyCommander(state.activeSide()).rating();
        Leader holderAc = state.armyCommander(state.initiativeHolder());
        int holder = holderAc == null ? 0 : holderAc.rating();
        int wins = 0;
        for (int a = 1; a <= 6; a++) for (int b = 1; b <= 6; b++) {
            if (a + challenger > b + holder) wins++;
        }
        return wins / 36.0;
    }

    /**
     * Spends 1 remaining current CAP -- before CAP storage, which is
     * otherwise unchanged, so stored CAP never pays for a seize -- and rolls
     * both commanders. Success changes the holder from the next game turn.
     */
    private void attemptSeize(List<GameEvent> events) {
        Side challenger = state.activeSide();
        Side holder = state.initiativeHolder();
        state.setCapAvailable(state.capAvailable() - 1);
        state.incrementSeizeAttempts(challenger);
        int challengerRating = state.armyCommander(challenger).rating();
        Leader holderAc = state.armyCommander(holder);
        int holderRating = holderAc == null ? 0 : holderAc.rating();
        int challengerDie = dice.rollD6();
        int holderDie = dice.rollD6();
        boolean success = challengerDie + challengerRating > holderDie + holderRating;
        events.add(new GameEvent.InitiativeSeizeAttempt(challenger, holder, challengerDie,
                challengerRating, holderDie, holderRating, success));
        if (success) state.setInitiativeHolder(challenger);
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

    private void endTurn(boolean attemptSeize, List<GameEvent> events) {
        if (attemptSeize) {
            String reason = seizeIneligibilityReason();
            if (reason != null) {
                throw new Exceptions.IllegalCommandException(
                        "Cannot attempt to seize the initiative: " + reason);
            }
            attemptSeize(events);
        }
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

    /** Scenario assignments and charts are immutable, so a side's active
     *  effects never change under an engine; previewing a dozen combat
     *  pools (the AI's threat pricing) should not rescan them each time. */
    private final Map<Side, List<SsrEffect>> ssrEffectsBySide = new HashMap<>();

    private List<SsrEffect> ssrEffects(Side side) {
        List<SsrEffect> cached = ssrEffectsBySide.get(side);
        if (cached != null) return cached;
        List<SsrEffect> out = new ArrayList<>();
        for (ScenarioDef.SsrAssignment a : state.scenario().ssrAssignments()) {
            if (!a.side().equals(side) || !a.active()) continue;
            List<ChartData.SsrDef> effects = state.charts().ssrEffects(a.name());
            if (effects.isEmpty()) throw new Exceptions.UnknownDataException("Undefined SSR: " + a.name());
            for (ChartData.SsrDef def : effects) out.add(new SsrEffect(a, def));
        }
        ssrEffectsBySide.put(side, out);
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
     * (TARGET_DICE_DELTA, NO_CLEAR_CHARGE_BONUS).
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
                && state.charts().battleCellOrNull(defender.type(),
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


    // ------------------------------------------------ defender reactions

    /**
     * Exact reaction preview for {@code defenderUnitId} against
     * {@code attackerUnitId} (see {@link Reaction}): named DRMs, total DRM
     * and exact band probabilities, from the same pipeline that rolls it.
     */
    public Reaction.Preview previewReaction(int defenderUnitId, int attackerUnitId,
                                            Reaction.Kind kind) {
        Unit attacker = state.unitById(attackerUnitId);
        return reactionPreview(state.unitById(defenderUnitId), attacker, kind, attacker.hex());
    }

    /**
     * As above, but as if the attacker struck from {@code attackerHex} (a
     * charge priced before the approach move; only entrenchment hexsides
     * care which hex the attacker is in).
     */
    public Reaction.Preview previewReaction(int defenderUnitId, int attackerUnitId,
                                            Reaction.Kind kind, Hex attackerHex) {
        return reactionPreview(state.unitById(defenderUnitId),
                state.unitById(attackerUnitId), kind, attackerHex);
    }

    private boolean autoRetreatsFrom(Unit defender, Unit attacker, Reaction.Kind kind) {
        return kind == Reaction.Kind.CLOSE && attacker.unitClass() == UnitClass.INFANTRY
                && unitHasSsrEffect(defender, "AUTO_RETREAT_FROM_INFANTRY_CLOSE");
    }

    private Reaction.Preview reactionPreview(Unit defender, Unit attacker,
                                             Reaction.Kind kind, Hex attackerHex) {
        List<GameEvent.Modifier> mods = new ArrayList<>();
        int defWeight = Reaction.weight(defender.type());
        int atkWeight = Reaction.weight(attacker.type());
        int weightDrm = Math.max(-2, Math.min(2, defWeight - atkWeight));
        if (weightDrm != 0) mods.add(new GameEvent.Modifier(
                "Weight (" + defender.type().code() + " " + defWeight + " vs "
                        + attacker.type().code() + " " + atkWeight + ")", weightDrm));
        int doctrine = Reaction.doctrine(defender.type());
        if (doctrine != 0) mods.add(new GameEvent.Modifier(
                "Doctrine (" + defender.type().code() + ")", doctrine));
        // Terrain of the defender's hex. Entrenchment protects only across
        // its three hexsides and not a unit that ignores the works; the rest
        // is the position itself, not the gated combat-DRM relation.
        TerrainType terrain = state.terrainAt(defender.hex());
        int terrainDrm = switch (terrain) {
            case HILL -> 1;
            case WOODS -> defender.type() == UnitType.SK ? 3 : 2;
            case TOWN -> 2;
            case ENTRENCHMENT -> !ignoresEntrenchment(defender)
                    && terrainEffectsApply(defender.hex(), attackerHex) ? 2 : 0;
            case FORT -> 3;
            case SWAMP, RIVER, BRIDGE -> -1;
            case CLEAR -> (defender.type() == UnitType.SK || defender.type() == UnitType.HU)
                    && attacker.unitClass() == UnitClass.HORSEMEN
                    && atkWeight > defWeight ? -1 : 0;
        };
        if (terrainDrm != 0) mods.add(new GameEvent.Modifier("Terrain (" + terrain + ")", terrainDrm));
        if (kind == Reaction.Kind.CHARGE && atkWeight > defWeight) {
            mods.add(new GameEvent.Modifier("Charged by heavier troops", -1));
        }
        if (kind == Reaction.Kind.FIRE && (defender.type() == UnitType.SK
                || defender.type() == UnitType.HU || defender.type() == UnitType.DR)) {
            mods.add(new GameEvent.Modifier("Under fire", -1));
        }
        if (defender.mp() == 1) mods.add(new GameEvent.Modifier("1 MP", -1));
        // Best applicable leader in the hex (same nationality, or exempt
        // from the foreign-leaders rule): rating 1-2 +1, rating 3-4 +2.
        Leader bestLeader = null;
        int bestBonus = 0;
        for (Leader l : state.aliveLeadersAt(defender.hex())) {
            if (!l.side().equals(defender.side())
                    || !(l.foreignLeaderExempt() || l.nationality().equals(defender.nationality()))) {
                continue;
            }
            int bonus = l.rating() >= 3 ? 2 : l.rating() >= 1 ? 1 : 0;
            if (bonus > bestBonus || (bonus == bestBonus && bestLeader != null
                    && l.rating() > bestLeader.rating())) {
                bestBonus = bonus; bestLeader = l;
            }
        }
        if (bestLeader != null && bestBonus != 0) {
            mods.add(new GameEvent.Modifier("Leader (" + bestLeader.name() + ")", bestBonus));
        }
        // Data-driven traits: elusive horsemen negative, pikes +2 vs horsemen.
        for (SsrEffect e : ssrEffects(defender.side())) {
            if (e.def().effectCode().equals("REACTION_DRM")
                    && ssrAppliesTo(e, e.def().param(1), defender)
                    && (!e.def().hasParam("VS_HORSEMEN")
                            || attacker.unitClass() == UnitClass.HORSEMEN)
                    && e.def().intParam(0) != 0) {
                mods.add(new GameEvent.Modifier(e.def().name(), e.def().intParam(0)));
            }
        }
        boolean rolls;
        Reaction.Band automatic = null;
        if (defender.type() == UnitType.AR) {
            rolls = false;
            automatic = kind == Reaction.Kind.CHARGE
                    ? Reaction.Band.GIVE_WAY : Reaction.Band.STAND;
        } else if (autoRetreatsFrom(defender, attacker, kind)) {
            rolls = false;
            automatic = Reaction.Band.GIVE_WAY;
        } else if (kind == Reaction.Kind.FIRE && defender.type() != UnitType.SK
                && defender.type() != UnitType.HU && defender.type() != UnitType.DR) {
            rolls = false;
            automatic = Reaction.Band.STAND;
        } else {
            rolls = true;
        }
        return new Reaction.Preview(defender.id(), attacker.id(), kind, rolls, automatic, mods);
    }

    /** Rolls (or applies) one defender's reaction and logs it with named DRMs. */
    private Reaction.Band rollReaction(Unit defender, Unit attacker, Reaction.Kind kind,
                                       List<GameEvent> events) {
        Reaction.Preview preview = reactionPreview(defender, attacker, kind, attacker.hex());
        int die = preview.rolls() ? dice.rollD6() : 0;
        int total = preview.rolls() ? die + preview.totalDrm() : 0;
        Reaction.Band band = preview.rolls()
                ? Reaction.bandForTotal(total) : preview.automaticBand();
        String outcome;
        if (!preview.rolls() && defender.type() == UnitType.AR) {
            outcome = kind == Reaction.Kind.CHARGE
                    ? "shaken (artillery does not roll)" : "stands (artillery does not roll)";
        } else if (!preview.rolls() && autoRetreatsFrom(defender, attacker, kind)) {
            outcome = "gives way (automatic retreat from infantry close combat)";
        } else {
            outcome = switch (band) {
                case GIVE_WAY -> Reaction.withdrawsBeforeCombat(defender.type())
                        ? "gives way" : "shaken";
                case STAND -> "stands";
                case FIRM -> kind == Reaction.Kind.CHARGE
                        && defender.unitClass() == UnitClass.HORSEMEN
                        ? "countercharges" : "firm";
            };
        }
        events.add(new GameEvent.DefenderReaction(defender.id(), attacker.id(), kind, die,
                preview.modifiers(), total, band, outcome));
        return band;
    }

    /** Sorted result of every defender reaction in one hex. */
    private record ReactionOutcome(List<Integer> shakenUnitIds,
                                   List<Integer> defensiveUnitIds,
                                   Integer counterchargerUnitId,
                                   boolean anyWithdrew) {}

    /**
     * Rolls every reaction in the target hex first (unit-id order, so a
     * leader following one unit cannot change another's roll), then
     * withdraws those that gave way and can. Under fire only SK/HU/DR react
     * at all; in close combat/charge every defender does, artillery without
     * a die. A trapped unit that gave way is shaken instead.
     */
    private ReactionOutcome resolveReactions(Unit attacker, Hex targetHex,
                                             Reaction.Kind kind, List<GameEvent> events) {
        List<Unit> defenders = state.aliveUnitsAt(targetHex).stream()
                .filter(u -> !u.side().equals(attacker.side()))
                .filter(u -> kind != Reaction.Kind.FIRE || u.type() == UnitType.SK
                        || u.type() == UnitType.HU || u.type() == UnitType.DR)
                .sorted(Comparator.comparingInt(Unit::id)).toList();
        Map<Integer, Reaction.Band> bands = new HashMap<>();
        for (Unit defender : defenders) {
            bands.put(defender.id(), rollReaction(defender, attacker, kind, events));
        }
        List<Integer> shaken = new ArrayList<>();
        List<Integer> defensive = new ArrayList<>();
        Integer countercharger = null;
        boolean anyWithdrew = false;
        for (Unit defender : defenders) {
            if (!defender.alive() || !defender.hex().equals(targetHex)) continue;
            Reaction.Band band = bands.get(defender.id());
            if (band == Reaction.Band.GIVE_WAY
                    && Reaction.withdrawsBeforeCombat(defender.type())) {
                if (retreatAutomatically(defender, attacker.hex(), true, attacker.id(), events)) {
                    anyWithdrew = true;
                } else {
                    events.add(new GameEvent.GiveWayBlocked(defender.id(),
                            "no legal withdraw destination; shaken instead"));
                    shaken.add(defender.id());
                }
            } else if (band == Reaction.Band.GIVE_WAY) {
                shaken.add(defender.id());
            } else if (band == Reaction.Band.FIRM && kind == Reaction.Kind.CHARGE
                    && defender.unitClass() == UnitClass.HORSEMEN && countercharger == null) {
                countercharger = defender.id();
            } else {
                defensive.add(defender.id());
            }
        }
        return new ReactionOutcome(shaken, defensive, countercharger, anyWithdrew);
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
        return effectiveCost(action, unit, true);
    }

    private int effectiveCost(String action, Unit unit, boolean declaredReduction) {
        // CAP cost may depend on unit type (Close Combat: 3 for GR/Infantry, else 2).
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
        if (unit != null) {
            // CAP_COST_AT_MOST caps the (possibly overridden) cost of one
            // named unit action; several applicable caps take the lowest.
            // No shipped trait uses it yet: the code is kept, tested, for a
            // future shock-infantry-style trait defined in data.
            for (SsrEffect e : ssrEffects(unit.side())) {
                if (e.def().effectCode().equals("CAP_COST_AT_MOST")
                        && e.def().param(0).equals(action)
                        && ssrAppliesTo(e, e.def().param(2), unit)) {
                    cost = Math.min(cost, e.def().intParam(1));
                }
            }
        }
        if (declaredReduction && unit != null && state.capReductionUnitId() != null && state.capReductionUnitId() == unit.id()) {
            cost = Math.max(0, cost - 1);
        }
        return cost;
    }

    /**
     * CAP cost of a command in the current state, without submitting it
     * (AI tactician / UI). Includes SSR cost overrides and a declared CAP
     * reduction for the acting unit. EndTurn(true) costs the 1 remaining
     * CAP its seize attempt spends; ResolveDecision costs 0.
     */
    public int capCost(Command command) {
        if (command instanceof Command.MoveUnit c) return effectiveCost("MOVE", state.unitById(c.unitId()));
        if (command instanceof Command.EscapeUnit c) return effectiveCost("MOVE", state.unitById(c.unitId()));
        if (command instanceof Command.Fire c) return effectiveCost("FIRE", state.unitById(c.unitId()));
        if (command instanceof Command.Skirmish c) return effectiveCost("SKIRMISH", state.unitById(c.unitId()));
        if (command instanceof Command.CloseCombat c) return effectiveCost("CLOSE", state.unitById(c.unitId()));
        if (command instanceof Command.Charge c) return effectiveCost("CHARGE", state.unitById(c.unitId()));
        if (command instanceof Command.MoveLeader) return 0;
        if (command instanceof Command.MoveBaggage) return state.charts().requireActionCap("BAGGAGE_MOVE");
        if (command instanceof Command.Rally c) {
            Leader leader = state.leaderById(c.leaderId());
            return leader.charismatic() ? 0 : state.charts().requireActionCap("RALLY");
        }
        if (command instanceof Command.EndTurn c) return c.attemptSeize() ? 1 : 0;
        return 0; // UseCapReduction, ResolveDecision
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
                + terrainBonus + leaderBonus;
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
     * Executes movement step by step. Lone leaders are placed automatically
     * and a qualified ambusher always attempts its ambush; neither asks the
     * opponent anything.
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
     *                            (skirmish move-then-fire)
     */
    private void executeMoveSteps(Unit unit, List<Hex> path, List<GameEvent> events,
                                  Hex chargeTarget, Hex skirmishFireTarget) {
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
                for (Leader leader : loneLeaders) placeLoneLeader(leader, events);
            }
            // Ambush: a qualified defender adjacent to the hex just entered
            // always attempts it, then the move continues.
            List<Hex> rest = path.subList(i + 1, path.size());
            Unit ambusher = ambushCandidate(unit);
            if (ambusher != null) {
                events.add(new GameEvent.UnitMoved(unit.id(), from, walked));
                attemptAmbush(ambusher, unit, rest, chargeTarget, skirmishFireTarget, events);
                return;
            }
        }
        events.add(new GameEvent.UnitMoved(unit.id(), from, walked));
        if (!unit.alive()) return;
        if (chargeTarget != null) beginChargeReactions(unit, chargeTarget, events);
        else if (skirmishFireTarget != null) beginSkirmishFire(unit, skirmishFireTarget, events);
    }

    /**
     * Skirmish fire after the move (an ambush may have changed the board): the declared target is fired on if it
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

    /** Light Footman or Hussar in Woods/Hill/Swamp adjacent to the mover, once per turn. */
    private Unit ambushCandidate(Unit mover) {
        // Ambush rolls Close Combat dice: a Fortified City hex cannot be targeted.
        if (fortifiedAgainstCloseOrCharge(mover.hex())) return null;
        for (Hex n : HexGrid.neighbors(mover.hex())) {
            TerrainType t = state.terrainAt(n);
            if (t != TerrainType.WOODS && t != TerrainType.HILL && t != TerrainType.SWAMP) continue;
            for (Unit u : state.aliveUnitsAt(n)) {
                if (u.side().equals(mover.side())) continue;
                if (state.ambushUsedThisTurn().contains(u.id())) continue;
                boolean qualified = u.unitClass() == UnitClass.LIGHT_FOOTMEN
                        || u.type() == UnitType.HU
                        // ambush-achieved also makes matching units eligible
                        // ambushers for its duration (e.g. Green infantry, who
                        // normally cannot ambush at all); qualifying terrain,
                        // adjacency and once-per-turn still apply.
                        || ambushAchieved(u);
                if (qualified) return u;
            }
        }
        return null;
    }

    /**
     * Automatic ambush attempt: no decline, once per ambusher per turn.
     * Ambush-achieved succeeds without a die; otherwise D6 &lt;= 2 rolls Close
     * Combat dice (no reaction roll for the mover -- the ambush is the
     * reaction), 6 costs the ambusher 1 MP. The mover then continues.
     */
    private void attemptAmbush(Unit ambusher, Unit mover, List<Hex> remainingPath,
                               Hex chargeTarget, Hex skirmishFireTarget,
                               List<GameEvent> events) {
        state.markAmbushUsed(ambusher.id());
        int die = ambushAchieved(ambusher) ? 0 : dice.rollD6();
        if (die == 0 || die <= 2) {
            events.add(new GameEvent.AmbushAttempt(ambusher.id(), mover.id(), die,
                    die == 0 ? "ambush achieved (scenario rule, automatic success)"
                            : "ambush succeeded"));
            Contexts.CloseContext carrier = new Contexts.CloseContext(mover.id(), mover.hex(),
                    List.of(), List.of(), List.of());
            rollCombatDice(ambusher, CombatKind.CLOSE, mover.hex(),
                    Contexts.AfterHits.AMBUSH_CONTINUE_MOVE, carrier, remainingPath,
                    null, chargeTarget, skirmishFireTarget, events);
        } else {
            events.add(new GameEvent.AmbushAttempt(ambusher.id(), mover.id(), die,
                    die == 6 ? "ambush failed, ambusher loses 1 MP" : "ambush failed"));
            if (die == 6) applyHit(ambusher, mover.side(), events);
            continueMoveAfterAmbush(mover, remainingPath, chargeTarget,
                    skirmishFireTarget, events);
        }
    }

    // ------------------------------------------- automatic bookkeeping scores

    /**
     * How much a unit is worth protecting: VP first, then troop quality,
     * then MP. Used for hit-allocation ties (the least valuable tied unit
     * takes the hit), retreat displacement penalties and leader placement.
     */
    private double unitValue(Unit unit) {
        int rank = switch (unit.type()) {
            case EL -> 60; case CV -> 50; case LI -> 45; case AR -> 40;
            case DR -> 35; case SK -> 25; case HU -> 20; case GR -> 15;
        };
        return unit.vp() * 100 + rank + unit.mp() * 2;
    }

    /** Defensive worth of a hex's terrain for automatic destinations. */
    private double terrainSafetyScore(Hex hex, Unit unit) {
        return switch (state.terrainAt(hex)) {
            case FORT -> 120;
            case ENTRENCHMENT -> 90;
            case TOWN -> 80;
            case WOODS -> unit != null && unit.type() == UnitType.SK ? 100 : 70;
            case HILL -> 60;
            case CLEAR -> 0;
            case BRIDGE -> -60;
            case SWAMP -> -70;
            case RIVER -> -80;
        };
    }

    /** Exposure penalty: adjacent enemies dominate, nearer is worse. */
    private double enemyExposure(Hex hex, Side side) {
        double penalty = 0;
        for (Unit e : state.units()) {
            if (!e.alive() || e.side().equals(side)) continue;
            int d = HexGrid.distance(hex, e.hex());
            if (d == 1) penalty += 300;
            else if (d == 2) penalty += 60;
            else if (d == 3) penalty += 15;
        }
        return penalty;
    }

    /**
     * Places a lone leader with the nearest friendly unit. Distance ties are
     * scored, never asked: value of the units there (full for units the
     * leader can actually benefit, a quarter otherwise), terrain, VP hex,
     * minus enemy exposure; hex label breaks exact ties. If no friendly unit
     * exists the leader stays put.
     */
    private void placeLoneLeader(Leader leader, List<GameEvent> events) {
        Map<Hex, Integer> distByHex = new HashMap<>();
        for (Unit u : state.units()) {
            if (u.alive() && u.side().equals(leader.side())) {
                distByHex.merge(u.hex(), HexGrid.distance(leader.hex(), u.hex()), Math::min);
            }
        }
        if (distByHex.isEmpty()) return;
        int nearest = distByHex.values().stream().mapToInt(Integer::intValue).min().orElseThrow();
        List<Hex> candidates = distByHex.entrySet().stream()
                .filter(e -> e.getValue() == nearest).map(Map.Entry::getKey)
                .sorted(Comparator.comparing(HexGrid::label)).toList();
        Hex best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (Hex hex : candidates) {
            double score = terrainSafetyScore(hex, null)
                    + state.scenario().vpHexes().getOrDefault(hex, 0.0) * 100
                    - enemyExposure(hex, leader.side());
            for (Unit u : state.aliveUnitsAt(hex)) {
                if (!u.side().equals(leader.side())) continue;
                boolean benefits = leader.foreignLeaderExempt()
                        || u.nationality().equals(leader.nationality());
                score += benefits ? unitValue(u) : unitValue(u) / 4;
            }
            if (score > bestScore) { bestScore = score; best = hex; }
        }
        if (best.equals(leader.hex())) return;
        Hex from = leader.hex();
        moveLeaderTo(leader, best);
        events.add(new GameEvent.LeaderDisplaced(leader.id(), from, best, "lone leader displaced"));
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
               ;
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
            if (state.charts().battleCellOrNull(attacker.type(),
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

    /**
     * After CAP/acted are settled: SK/HU/DR in the target hex react (CV,
     * formed infantry and guns do not give way to fire alone). If anyone
     * withdrew the attacker re-aims or cancels -- the active side's own
     * choice -- and the re-aimed fire provokes no second reaction.
     */
    private void beginFire(Unit attacker, Hex targetHex, List<Hex> skirmishMoveAfter, List<GameEvent> events) {
        beginFire(attacker, targetHex, skirmishMoveAfter, events, false);
    }

    private void beginFire(Unit attacker, Hex targetHex, List<Hex> skirmishMoveAfter, List<GameEvent> events,
                           boolean skipReactions) {
        if (!skipReactions
                && resolveReactions(attacker, targetHex, Reaction.Kind.FIRE, events).anyWithdrew()) {
            offerFireTargetChoice(attacker, skirmishMoveAfter, events);
            return;
        }
        int range = HexGrid.distance(attacker.hex(), targetHex);
        Contexts.AfterHits after = skirmishMoveAfter != null
                ? Contexts.AfterHits.SKIRMISH_MOVE : Contexts.AfterHits.FIRE_ADVANCE;
        rollCombatDice(attacker, CombatKind.fireAtRange(range), targetHex, after, null, skirmishMoveAfter, events);
    }

    private void skirmish(Command.Skirmish c, List<GameEvent> events) {
        Unit unit = requireActiveUnit(c.unitId());
        boolean skirmishEligible = unit.type() == UnitType.SK
                || unit.unitClass() == UnitClass.HORSEMEN;
        if (!skirmishEligible) {
            throw new Exceptions.IllegalCommandException(
                    "Skirmish action is only for SK/Horsemen (Actions Table)");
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
            // before CAP is spent. Automatic ambushes and leader placement
            // resolve inside the move; the fire then resolves when the move
            // completes (beginSkirmishFire re-checks target legality then).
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
     * Charge: move adjacent to the target (ambush may trigger), automatic
     * defender reactions, withdraw those that gave way, defensive fire,
     * attacker dice (simultaneous with a firm horseman's countercharge),
     * shaken defenders retreat, mandatory advance if the hex is vacated.
     */
    private void charge(Command.Charge c, List<GameEvent> events) {
        Unit unit = requireActiveUnit(c.unitId());
        requireMobile(unit, "Charge");
        if (fortifiedAgainstCloseOrCharge(c.targetHex())) {
            throw new Exceptions.IllegalCommandException(
                    "Fortified City hex " + c.targetHex() + " cannot be targeted by Charge");
        }
        if (unit.unitClass() != UnitClass.HORSEMEN) {
            throw new Exceptions.IllegalCommandException("Only Horsemen may charge");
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
        int chargeRange = state.charts().requireChargeRange(unit.type());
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
        if (unitHasSsrEffect(unit, "UNWIELDY_CHARGE")) {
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
        ReactionOutcome outcome = resolveReactions(attacker, targetHex,
                Reaction.Kind.CHARGE, events);
        Contexts.ChargeContext charge = new Contexts.ChargeContext(attacker.id(), targetHex,
                defenders.stream().map(Unit::id).toList(), outcome.shakenUnitIds(),
                outcome.defensiveUnitIds(), outcome.counterchargerUnitId());
        if (state.aliveUnitsAt(targetHex).stream()
                .noneMatch(u -> !u.side().equals(attacker.side()))) {
            finishCharge(charge, events);
            return;
        }
        continueChargeDefensive(charge, events);
    }

    private void continueChargeDefensive(Contexts.ChargeContext charge, List<GameEvent> events) {
        Unit attacker = state.unitById(charge.attackerUnitId());
        List<Integer> queue = new ArrayList<>(charge.defensiveQueue());
        while (!queue.isEmpty()) {
            int defenderId = queue.remove(0);
            Unit defender = state.unitById(defenderId);
            if (!defender.alive() || !attacker.alive() || !canDefensiveFire(defender)
                    || !defender.hex().equals(charge.targetHex())) continue;
            rollCombatDice(defender, CombatKind.DEFENSIVE, attacker.hex(),
                    Contexts.AfterHits.CHARGE_AFTER_DEFENSIVE, null, null,
                    charge.withDefensiveQueue(queue), null, events);
            return;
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
        if (charge.simultaneousUnitId() != null) {
            Unit partner = state.unitById(charge.simultaneousUnitId());
            if (partner.alive() && partner.hex().equals(charge.targetHex())) {
                // Countercharge: both pools rolled before any hits land.
                rollSimultaneous(attacker, CombatKind.CHARGE, charge.targetHex(),
                        partner, CombatKind.CHARGE, attacker.hex(), null,
                        Contexts.AfterHits.CHARGE_RETREATS, null, charge, events);
                return;
            }
        }
        rollCombatDice(attacker, CombatKind.CHARGE, charge.targetHex(),
                Contexts.AfterHits.CHARGE_RETREATS, null, null, charge, null, events);
    }

    /** Shaken defenders that survived the dice retreat, then advance. */
    private void continueChargeRetreats(Contexts.ChargeContext charge, List<GameEvent> events) {
        for (int id : charge.failedDefenderUnitIds()) {
            Unit unit = state.unitById(id);
            if (unit.alive() && unit.hex().equals(charge.targetHex())) {
                retreatAutomatically(unit, state.unitById(charge.attackerUnitId()).hex(),
                        false, charge.attackerUnitId(), events);
            }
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
     * Elite +1 at R1 (incl. Defensive
     * Fire) and Close; SSR dice deltas; then the blue-cell maxDice cap, floor 0.
     * DRM: R1/Close/Charge use Combat In of the target hex; R2/R3 net Combat Out
     * of the firer hex with Combat In of the target; Defensive Fire uses Combat
     * In of the defender's hex (no benefit from Fort/Entrenchment); SSR DICE_DRM
     * modifiers are named individually in the pipeline. Terrain DRM is gated by
     * core rule 2 (entrenchment hexsides, hill-to-hill; see terrainEffectsApply).
     */
    private CombatPreview previewCombat(Unit attacker, CombatKind kind, Hex targetHex,
                                        Integer thresholdFloor, Hex fromHex) {
        CombatKind cellKind = kind == CombatKind.DEFENSIVE ? CombatKind.FIRE1 : kind;
        UnitType cellType = attacker.type();
        ChartData.BattleCell cell = state.charts().battleCellOrNull(cellType, cellKind);
        if (cell == null) {
            throw new Exceptions.IllegalCommandException(
                    attacker.type().code() + " cannot perform " + kind
                            + " (blank battle-table cell)");
        }
        int chartThreshold = cell.requireThreshold(cellType, cellKind);
        int threshold = chartThreshold;
        if (thresholdFloor != null) threshold = Math.max(threshold, thresholdFloor);
        int chartDice = cell.requireDice(cellType, cellKind);
        int diceCount = chartDice;
        List<GameEvent.Modifier> diceModifiers = new ArrayList<>();

        if (attacker.mp() == 1 || (attacker.unitClass() == UnitClass.INFANTRY && attacker.mp() == 2)) {
            int reduced = Math.min(diceCount, 2);
            if (reduced != diceCount) {
                diceModifiers.add(new GameEvent.Modifier(
                        "Reduced MP (" + attacker.mp() + " MP)", reduced - diceCount));
                diceCount = reduced;
            }
        }
        if (attacker.type() == UnitType.EL && (kind == CombatKind.FIRE1
                || kind == CombatKind.DEFENSIVE || kind == CombatKind.CLOSE)) {
            diceCount += 1;
            diceModifiers.add(new GameEvent.Modifier("Elite Infantry", 1));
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
                case "TARGET_DICE_DELTA", "NO_CLEAR_CHARGE_BONUS",
                     "NO_CLOSE_OR_CHARGE_INTO", "MOVE_CAP_COST", "CAP_COST_AT_MOST",
                     "RETREAT_DESTROYS", "REACTION_DRM", "AUTO_RETREAT_FROM_INFANTRY_CLOSE",
                     "UNWIELDY_CHARGE" -> {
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
                    case "DICE_DELTA", "DICE_DRM", "NO_FIRE", "NO_CLOSE_OR_CHARGE_INTO",
                         "MOVE_CAP_COST", "CAP_COST_AT_MOST", "RETREAT_DESTROYS",
                         "REACTION_DRM",
                         "AUTO_RETREAT_FROM_INFANTRY_CLOSE",
                         "UNWIELDY_CHARGE" -> { /* attacker-side / elsewhere */ }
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
        return new CombatPreview(attacker.id(), kind, fromHex, targetHex, chartThreshold, threshold,
                chartDice, diceCount, diceModifiers, modifiers);
    }

    /**
     * SSR effect conditions: MP_AT_LEAST_<n>, FROM_TERRAIN=<list>, ATTACKER=<scope>,
     * TARGET_TERRAIN=<list>. An assignment-level terrains= scope replaces
     * the definition's FROM_TERRAIN=/TARGET_TERRAIN= list for that assignment
     * (an unscoped assignment keeps the definition terrains).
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
            } else if (cond.startsWith("ATTACKER=")) {
                if (!ChartData.SsrDef.scopeMatches(cond.substring("ATTACKER=".length()), attacker.type())) {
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
        CombatPreview preview = previewCombat(attacker, kind, targetHex, null, attacker.hex());
        int drm = preview.drmModifiers().stream().mapToInt(GameEvent.Modifier::value).sum();
        List<Integer> rolled = new ArrayList<>();
        int hits = 0;
        boolean naturalFive = false;
        for (int i = 0; i < preview.diceCount(); i++) {
            int die = dice.rollD10();
            rolled.add(die);
            if (die == 5) naturalFive = true;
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
        boolean longRange = kind.isFire() && range >= 3;
        List<Integer> leaderIds = state.aliveLeadersAt(targetHex).stream().map(Leader::id).toList();
        Contexts.CombatContext ctx = new Contexts.CombatContext(attacker.id(), targetHex, kind, hits,
                naturalFive, leaderIds, longRange, afterHits, close, remainingMovePath,
                charge, chargeTargetAfterMove, null, skirmishFireTargetAfterMove);
        allocateHits(ctx, events);
    }

    private record RolledPool(int hits, boolean naturalFive) {}

    private RolledPool rollPool(Unit attacker, CombatKind kind, Hex targetHex,
                                CombatPreview preview, List<GameEvent> events) {
        int drm = preview.drmModifiers().stream().mapToInt(GameEvent.Modifier::value).sum();
        List<Integer> rolled = new ArrayList<>();
        int hits = 0;
        boolean naturalFive = false;
        for (int i = 0; i < preview.diceCount(); i++) {
            int die = dice.rollD10();
            rolled.add(die);
            if (die == 5) naturalFive = true;
            if (die == 9 || (die != 0 && die + drm >= preview.threshold())) hits++;
        }
        events.add(new GameEvent.DiceRolled(attacker.id(), kind, targetHex, rolled,
                preview.drmModifiers(), preview.threshold(), hits));
        for (Leader l : state.aliveLeadersAt(attacker.hex())) {
            if (l.side().equals(attacker.side())) l.setFoughtThisTurn(true);
        }
        for (Leader l : state.aliveLeadersAt(targetHex)) l.setFoughtThisTurn(true);
        return new RolledPool(hits, naturalFive);
    }

    /**
     * Simultaneous dice (counter-charge): both pools are rolled before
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
                false, afterHits, close, List.of(), charge, null, second, null);
        allocateHits(ctx, events);
    }

    /**
     * Allocates hits one at a time to the highest-MP unit. Ties are automatic
     * and protect valuable units: the tied unit of least value (VP, then
     * troop quality) takes the hit, unit id breaking exact ties.
     */
    private void allocateHits(Contexts.CombatContext ctx, List<GameEvent> events) {
        int remaining = ctx.remainingHits();
        while (remaining > 0) {
            List<Unit> targets = state.aliveUnitsAt(ctx.targetHex());
            if (targets.isEmpty()) break;
            int maxMp = targets.stream().mapToInt(Unit::mp).max().orElseThrow();
            if (ctx.longRangeProtection() && maxMp <= 1) break; // hits ignored at 1 MP
            Unit chosen = targets.stream().filter(u -> u.mp() == maxMp)
                    .min(Comparator.comparingDouble(this::unitValue)
                            .thenComparingInt(Unit::id)).orElseThrow();
            applyHit(chosen, state.unitById(ctx.attackerUnitId()).side(), events);
            remaining--;
        }
        afterHitsAllocated(ctx.withRemainingHits(0), events);
    }

    /** One hit: -1 MP, EL/SK survival roll at 0, elimination + VP. */
    private void applyHit(Unit unit, Side vpAwardedTo, List<GameEvent> events) {
        unit.setMp(unit.mp() - 1);
        events.add(new GameEvent.UnitHit(unit.id(), Math.max(0, unit.mp())));
        if (unit.mp() <= 0) {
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
                    ctx.skirmishFireTargetAfterMove());
            allocateHits(secondCtx, events);
            return;
        }
        // Lone surviving leaders in the target hex are placed with friendly units,
        // unless an advance into the hex is about to be offered (placement then
        // happens if/when the advance is taken; see AdvanceChoice resolution).
        boolean advanceOffer = ctx.afterHits() == Contexts.AfterHits.FIRE_ADVANCE
                && HexGrid.distance(state.unitById(ctx.attackerUnitId()).hex(), ctx.targetHex()) == 1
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
                if (!friendlyUnits) placeLoneLeader(leader, events);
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
                            ctx.skirmishFireTargetAfterMove(), events);
                }
            }
            case CLOSE_ATTACKER_DICE -> continueCloseDefensive(ctx.close(), events);
            case CLOSE_RETREATS -> continueCloseRetreats(ctx.close(), events);
            case CHARGE_AFTER_DEFENSIVE -> continueChargeDefensive(ctx.charge(), events);
            case CHARGE_RETREATS -> continueChargeRetreats(ctx.charge(), events);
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
        // Automatic reactions (an AUTO_RETREAT_FROM_INFANTRY_CLOSE defender
        // gives way without a die), withdraw, defensive fire, attacker dice.
        ReactionOutcome outcome = resolveReactions(attacker, c.targetHex(),
                Reaction.Kind.CLOSE, events);
        Contexts.CloseContext close = new Contexts.CloseContext(attacker.id(), c.targetHex(),
                defenders.stream().map(Unit::id).toList(), outcome.shakenUnitIds(),
                outcome.defensiveUnitIds());
        if (state.aliveUnitsAt(c.targetHex()).stream()
                .noneMatch(u -> !u.side().equals(attacker.side()))) {
            finishClose(close, events);
            return;
        }
        continueCloseDefensive(close, events);
    }

    private void continueCloseDefensive(Contexts.CloseContext close, List<GameEvent> events) {
        Unit attacker = state.unitById(close.attackerUnitId());
        List<Integer> queue = new ArrayList<>(close.defensiveQueue());
        while (!queue.isEmpty()) {
            int defenderId = queue.remove(0);
            Unit defender = state.unitById(defenderId);
            if (!defender.alive() || !attacker.alive() || !canDefensiveFire(defender)
                    || !defender.hex().equals(close.targetHex())) continue;
            rollCombatDice(defender, CombatKind.DEFENSIVE, attacker.hex(),
                    Contexts.AfterHits.CLOSE_ATTACKER_DICE, close.withDefensiveQueue(queue),
                    null, events);
            return; // continuation re-enters here after hits/leader checks
        }
        if (!attacker.alive() || state.aliveUnitsAt(close.targetHex()).stream()
                .noneMatch(u -> !u.side().equals(attacker.side()))) {
            finishClose(close, events);
            return;
        }
        rollCombatDice(attacker, CombatKind.CLOSE, close.targetHex(),
                Contexts.AfterHits.CLOSE_RETREATS, close, null, events);
    }

    /** Shaken defenders that survived the dice retreat, then advance. */
    private void continueCloseRetreats(Contexts.CloseContext close, List<GameEvent> events) {
        for (int id : close.failedDefenderUnitIds()) {
            Unit unit = state.unitById(id);
            if (unit.alive() && unit.hex().equals(close.targetHex())) {
                retreatAutomatically(unit, state.unitById(close.attackerUnitId()).hex(),
                        false, close.attackerUnitId(), events);
            }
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
            if (!leader.side().equals(unit.side())) placeLoneLeader(leader, events);
        }
    }

    // ------------------------------------------------- retreat / displacement

    /** Explicit depth guard for displacement chains (each step also moves
     *  strictly farther from the attacker, so real chains are far shorter). */
    static final int MAX_DISPLACEMENT_DEPTH = 16;

    /** One legal retreat destination; displacedUnitId -1 = plain move. */
    private record RetreatOption(Hex destination, int displacedUnitId) {}

    /**
     * Retreats (shaken, after the attacker's dice) or withdraws (gave way,
     * before combat) {@code unit} one hex away from {@code awayFrom},
     * including displacement chains: a destination whose stacking would be
     * violated may displace a friendly unit there, which retreats in turn
     * (recursively). Both the retreating and the displaced unit morale-check
     * before moving; failure still moves but loses 1 MP, and a new hex
     * adjacent to an enemy triggers the usual further check. Destinations
     * are scored by the engine (see retreatOptionScore), never chosen by a
     * player; only viable options exist (a displacement counts only if the
     * displaced unit itself has a legal retreat, checked recursively with a
     * visited-unit/hex loop guard and depth limit), so a chain can always
     * complete. Returns false when there is no legal destination: a withdraw
     * then simply does not happen (the caller makes the unit shaken), a
     * forced retreat loses 1 MP and stays.
     */
    private boolean retreatAutomatically(Unit unit, Hex awayFrom, boolean withdraw,
                                         int attackerId, List<GameEvent> events) {
        Contexts.RetreatContext ctx = Contexts.RetreatContext.start(attackerId, awayFrom, withdraw)
                .withChain(List.of(unit.id()), List.of(unit.hex()));
        // Rigid Artillery: cannot Retreat, destroyed if forced to Retreat.
        if (!withdraw && unitHasSsrEffect(unit, "RETREAT_DESTROYS")) {
            destroyForcedRetreat(unit, attackerId, events);
            finishRetreat(ctx, events);
            return true;
        }
        List<RetreatOption> options = retreatOptions(unit, awayFrom,
                List.of(unit.id()), List.of(unit.hex()), 0);
        if (options.isEmpty()) {
            if (withdraw) return false;
            applyHit(unit, state.unitById(attackerId).side(), events);
            finishRetreat(ctx, events);
            return false;
        }
        executeBestRetreatOption(ctx, unit, options, events);
        return true;
    }

    /**
     * The hex the engine would retreat/withdraw this unit to away from
     * {@code awayFrom}, or null if none is legal (AI/UI preview; a forced
     * retreat of a RETREAT_DESTROYS unit destroys it instead).
     */
    public Hex automaticRetreatDestination(int unitId, Hex awayFrom) {
        Unit unit = state.unitById(unitId);
        List<RetreatOption> options = retreatOptions(unit, awayFrom,
                List.of(unit.id()), List.of(unit.hex()), 0);
        return options.isEmpty() ? null : bestRetreatOption(unit, options, awayFrom).destination();
    }

    private void destroyForcedRetreat(Unit unit, int attackerId, List<GameEvent> events) {
        Side vpTo = state.unitById(attackerId).side();
        unit.setMp(0);
        unit.setEliminated(true);
        state.addVpFromEliminations(vpTo, unit.vp());
        events.add(new GameEvent.UnitEliminated(unit.id(), vpTo, unit.vp()));
    }

    /**
     * Score of one automatic destination: safety (enemy exposure, distance
     * from the attacker), terrain, VP hex (full only if not already held),
     * captured enemy baggage, cohesion (friendly units in/around the hex,
     * leaders near), and a heavy penalty for displacing a friendly unit --
     * overwhelming when the displacement would destroy it. Deterministic;
     * hex label, then displaced unit id, break exact ties. Each unit of a
     * displacement chain is scored the same way when its turn comes.
     */
    private double retreatOptionScore(Unit unit, RetreatOption option, Hex awayFrom) {
        Hex dest = option.destination();
        double score = terrainSafetyScore(dest, unit) - enemyExposure(dest, unit.side())
                + HexGrid.distance(dest, awayFrom) * 20;
        List<Unit> friendlyThere = state.aliveUnitsAt(dest).stream()
                .filter(u -> u.side().equals(unit.side()) && u.id() != option.displacedUnitId())
                .toList();
        double vp = state.scenario().vpHexes().getOrDefault(dest, 0.0);
        score += vp * (friendlyThere.isEmpty() ? 150 : 30);
        for (BaggageTrain b : state.aliveBaggageAt(dest)) {
            if (!b.side().equals(unit.side())) score += 100 * b.vp();
        }
        score += friendlyThere.size() * 40;
        for (Hex n : HexGrid.neighbors(dest)) {
            score += state.aliveUnitsAt(n).stream()
                    .filter(u -> u.side().equals(unit.side()) && u.id() != unit.id()).count() * 25;
        }
        score += state.aliveLeadersAt(dest).stream()
                .filter(l -> l.side().equals(unit.side())).count() * 50;
        int leaderDist = state.leaders().stream()
                .filter(l -> l.alive() && l.side().equals(unit.side()))
                .mapToInt(l -> HexGrid.distance(dest, l.hex())).min().orElse(0);
        score -= leaderDist * 8;
        if (option.displacedUnitId() >= 0) {
            Unit displaced = state.unitById(option.displacedUnitId());
            score -= unitHasSsrEffect(displaced, "RETREAT_DESTROYS")
                    ? 10000 + unitValue(displaced) : 600 + unitValue(displaced);
        }
        return score;
    }

    private RetreatOption bestRetreatOption(Unit unit, List<RetreatOption> options, Hex awayFrom) {
        return options.stream().max(Comparator
                .comparingDouble((RetreatOption o) -> retreatOptionScore(unit, o, awayFrom))
                .thenComparing(o -> HexGrid.label(o.destination()),
                        Comparator.reverseOrder())
                .thenComparingInt(o -> -o.displacedUnitId())).orElseThrow();
    }

    private void executeBestRetreatOption(Contexts.RetreatContext ctx, Unit unit,
                                          List<RetreatOption> options, List<GameEvent> events) {
        executeRetreatOption(ctx, unit, bestRetreatOption(unit, options, ctx.awayFrom()), events);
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
        // The displaced unit retreats first (scored destination, possibly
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
        executeBestRetreatOption(next, displaced, displacedOptions, events);
    }

    /** Moves a retreating/withdrawing/displaced unit, leaders following, adjacency check. */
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
        // Leaders stacked with a withdrawing unit follow it automatically,
        // unless another friendly unit remains in the hex for them to stay
        // with. Before the adjacency morale check, so an accompanying
        // leader's bonus applies.
        if (ctx.withdraw() && !wasDisplaced
                && state.aliveUnitsAt(from).stream()
                        .noneMatch(u -> u.side().equals(unit.side()))) {
            for (Leader leader : state.aliveLeadersAt(from)) {
                if (leader.side().equals(unit.side())
                        && crossingProblem(from, leader.impassableEntryHex(), destination) == null) {
                    moveLeaderTo(leader, destination);
                    events.add(new GameEvent.LeaderWithdrew(leader.id(), from, destination));
                }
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

    /** Chain complete: place any leaders the chain left alone. */
    private void finishRetreat(Contexts.RetreatContext ctx, List<GameEvent> events) {
        Side retreatingSide = state.scenario().otherSide(state.unitById(ctx.attackerUnitId()).side());
        java.util.Set<Integer> placed = new java.util.HashSet<>();
        for (Hex hex : ctx.chainHexes()) {
            for (Leader leader : state.aliveLeadersAt(hex)) {
                if (!leader.side().equals(retreatingSide) || !placed.add(leader.id())) continue;
                if (state.aliveUnitsAt(hex).stream()
                        .noneMatch(u -> u.side().equals(leader.side()))) {
                    placeLoneLeader(leader, events);
                }
            }
        }
    }

    // -------------------------------------------------------- decision answers

    /** Answers the active side's own pending decision; there are no others. */
    private void resolveDecision(int optionIndex, List<GameEvent> events) {
        PendingDecision pending = state.pending();
        if (optionIndex < 0 || optionIndex >= pending.options().size()) {
            throw new Exceptions.IllegalCommandException(
                    "Option index " + optionIndex + " out of range " + pending.options());
        }
        state.setPending(null);
        if (pending instanceof PendingDecision.TargetChoice d) {
            Unit attacker = state.unitById(d.attackerUnitId());
            if (d.allowCancel() && optionIndex == d.candidateHexes().size()) {
                events.add(new GameEvent.FireCancelled(attacker.id(), "attacker declined a new target after withdraw"));
                if (d.skirmishMoveAfter() != null && !d.skirmishMoveAfter().isEmpty() && attacker.alive()) {
                    executeMoveSteps(attacker, d.skirmishMoveAfter(), events);
                }
            } else {
                // Re-aimed fire provokes no second reaction.
                beginFire(attacker, d.candidateHexes().get(optionIndex),
                        d.skirmishMoveAfter(), events, true);
            }
        } else if (pending instanceof PendingDecision.AdvanceChoice d) {
            if (optionIndex == 0) {
                advanceInto(state.unitById(d.unitId()), d.into(), events);
            } else {
                // Staying: lone leaders in the emptied hex are placed with friendly units.
                for (Leader leader : state.aliveLeadersAt(d.into())) {
                    if (state.aliveUnitsAt(d.into()).stream().noneMatch(u -> u.side().equals(leader.side()))) {
                        placeLoneLeader(leader, events);
                    }
                }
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

    /**
     * Continues a move after an ambush at the mover's current hex: another
     * qualified ambusher adjacent to this hex attempts first, then the
     * remaining path, then the charge/skirmish continuation.
     */
    private void continueMoveAfterAmbush(Unit mover, List<Hex> remainingPath, Hex chargeTarget,
                                         Hex skirmishFireTarget, List<GameEvent> events) {
        if (!mover.alive()) return;
        Unit ambusher = ambushCandidate(mover);
        if (ambusher != null) {
            attemptAmbush(ambusher, mover, remainingPath, chargeTarget,
                    skirmishFireTarget, events);
            return;
        }
        if (!remainingPath.isEmpty()) {
            executeMoveSteps(mover, remainingPath, events, chargeTarget, skirmishFireTarget);
        } else if (chargeTarget != null) {
            beginChargeReactions(mover, chargeTarget, events);
        } else if (skirmishFireTarget != null) {
            beginSkirmishFire(mover, skirmishFireTarget, events);
        }
    }

}
