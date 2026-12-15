package com.roundshot.test;

import com.roundshot.core.BaggageTrain;
import com.roundshot.core.Command;
import com.roundshot.core.Engine;
import com.roundshot.core.Exceptions;
import com.roundshot.core.GameState;
import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Leader;
import com.roundshot.core.PendingDecision;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.SeededRng;
import com.roundshot.core.Side;
import com.roundshot.core.Unit;
import com.roundshot.core.UnitClass;
import com.roundshot.core.UnitType;
import com.roundshot.data.DataLoader;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

/**
 * Random-agent fuzz / robustness harness.
 *
 * <p>Plays full games through the engine API: at every step the agent picks
 * uniformly at random among {@link Engine#legalCommands()} (which includes
 * the enumerated {@link Command.ResolveDecision} answers while a
 * {@link PendingDecision} is open). Invariants are checked after every
 * command. A game must reach GAME_OVER within a generous command cap; a
 * deadlock (no legal commands, game not over), a rejected enumerated
 * command, an invariant violation, or any exception is a failure and is
 * reported with the scenario, seed and full command history so it can be
 * replayed exactly (same seed + same commands = same dice).
 *
 * <p>Modes: {@code enumerated} (default; exactly the engine enumeration) and
 * {@code extra}, which additionally synthesises candidate Charge / Skirmish
 * commands and alternative Move/MoveLeader paths (none of which
 * legalCommands enumerates) and keeps only those the engine accepts when
 * trial-submitted on a copied state with a copied RNG -- the same trick the
 * desktop controller uses. The agent then picks uniformly from the union.
 * Mode {@code mutant} plays enumerated games but first submits one random
 * (usually illegal) command per step: rejection must throw
 * IllegalCommandException and leave the state signature, pending decision
 * and event log untouched; a mutant that turns out legal becomes part of
 * the game. Every mutant game is also replay-checked, which catches dice
 * consumed by a rejected command.
 *
 * <p>Usage: {@code Fuzz [dataDir] [gamesPerScenario] [baseSeed] [mode]}
 * Game i of each scenario uses engine seed {@code baseSeed + i}; the agent's
 * own choices come from a separate stream derived from that seed.
 * Exit code is nonzero iff any failure was found.
 */
public final class Fuzz {
    private Fuzz() {}

    /** Hard cap per game; a legal game needs far fewer (turns are bounded). */
    private static final int MAX_COMMANDS = 10_000;
    /** Cap on printed failure histories (all failures are still counted). */
    private static final int MAX_FAILURE_REPORTS = 10;

    private static final class Stats {
        int games;
        int failures;
        long totalCommands;
        int minCommands = Integer.MAX_VALUE;
        int maxCommands;
        long totalDecisions;
        final Map<String, Integer> outcomes = new TreeMap<>();
        final Map<String, Integer> commandKinds = new TreeMap<>();
        final Map<String, Integer> decisionKinds = new TreeMap<>();
        final Map<Integer, Integer> finalTurns = new TreeMap<>();
        final Map<String, Double> finalVpSum = new TreeMap<>();
        int replayChecks;
        int replayFailures;
        long mutantsSubmitted;
        long mutantsRejected;
        long mutantsAccepted;
    }

    private static final class Failure extends RuntimeException {
        Failure(String message) { super(message); }
    }

    public static void main(String[] args) throws Exception {
        Path dataDir = args.length > 0 ? Path.of(args[0]) : Path.of("data");
        int gamesPerScenario = args.length > 1 ? Integer.parseInt(args[1]) : 500;
        long baseSeed = args.length > 2 ? Long.parseLong(args[2]) : 1L;
        String mode = args.length > 3 ? args[3] : "enumerated";
        if (!mode.equals("enumerated") && !mode.equals("extra") && !mode.equals("mutant")) {
            throw new IllegalArgumentException(
                    "mode must be 'enumerated', 'extra' or 'mutant', got: " + mode);
        }

        DataLoader.LoadedData data = DataLoader.loadAll(dataDir);
        if (data.scenarios().isEmpty()) throw new IllegalStateException("No scenarios in " + dataDir);
        System.out.println("Fuzz mode=" + mode + " gamesPerScenario=" + gamesPerScenario
                + " baseSeed=" + baseSeed + " (game i seed = baseSeed + i)"
                + " scenarios=" + data.scenarios().stream().map(ScenarioDef::name).toList());

        int totalFailures = 0;
        int[] reportsLeft = {MAX_FAILURE_REPORTS};
        long started = System.nanoTime();
        for (ScenarioDef scenario : data.scenarios()) {
            Stats stats = new Stats();
            for (int i = 0; i < gamesPerScenario; i++) {
                long seed = baseSeed + i;
                try {
                    playGame(data, scenario, seed, mode, stats,
                            mode.equals("mutant") || i % 20 == 0);
                } catch (RuntimeException e) {
                    stats.failures++;
                    if (reportsLeft[0]-- > 0) {
                        System.out.println("FAILURE scenario=" + scenario.name() + " seed=" + seed
                                + " mode=" + mode + ": " + e);
                        e.printStackTrace(System.out);
                    }
                }
            }
            totalFailures += stats.failures + stats.replayFailures;
            printStats(scenario, stats);
        }
        double seconds = (System.nanoTime() - started) / 1e9;
        System.out.printf("Fuzz %s: %s (%d failure(s), %.1f s)%n",
                mode, totalFailures == 0 ? "PASSED" : "FAILED", totalFailures, seconds);
        if (totalFailures > 0) System.exit(1);
    }

    private static void printStats(ScenarioDef scenario, Stats s) {
        double avg = s.games == 0 ? 0 : (double) s.totalCommands / s.games;
        System.out.println("== " + scenario.name() + " (" + scenario.turns() + " turns, sides "
                + scenario.sides() + ")");
        System.out.printf("   games=%d failures=%d commands avg=%.1f min=%d max=%d total=%d%n",
                s.games, s.failures, avg,
                s.games == 0 ? 0 : s.minCommands, s.maxCommands, s.totalCommands);
        System.out.println("   outcomes: " + s.outcomes);
        System.out.println("   final turns: " + s.finalTurns);
        Map<String, String> avgVp = new TreeMap<>();
        s.finalVpSum.forEach((side, sum) ->
                avgVp.put(side, String.format("%.2f", s.games == 0 ? 0 : sum / s.games)));
        System.out.println("   avg final VP: " + avgVp);
        System.out.println("   command kinds: " + s.commandKinds);
        System.out.println("   pending decisions: total=" + s.totalDecisions + " " + s.decisionKinds);
        System.out.println("   replay checks: " + s.replayChecks
                + " (failures " + s.replayFailures + ")");
        if (s.mutantsSubmitted > 0) {
            System.out.println("   mutants: submitted=" + s.mutantsSubmitted
                    + " rejected=" + s.mutantsRejected + " accepted=" + s.mutantsAccepted);
        }
    }

    // ------------------------------------------------------------- one game

    private static void playGame(DataLoader.LoadedData data, ScenarioDef scenario, long seed,
                                 String mode, Stats stats, boolean replayCheck) {
        boolean extra = mode.equals("extra");
        boolean mutant = mode.equals("mutant");
        SeededRng rng = new SeededRng(seed);
        Engine engine = new Engine(scenario, data.charts(), rng);
        Random agent = new Random(seed * 0x9E3779B97F4A7C15L + 0x1234567L);
        List<Command> history = new ArrayList<>();
        Map<Side, Double> prevVp = new HashMap<>();
        Set<Integer> deadUnits = new HashSet<>();
        Set<Integer> deadLeaders = new HashSet<>();
        int prevEventLogSize = 0;

        checkInvariants(engine.state(), scenario, prevVp, deadUnits, deadLeaders, "initial state");
        int commands = 0;
        while (engine.state().phase() != GameState.Phase.GAME_OVER) {
            if (commands >= MAX_COMMANDS) {
                throw new Failure("non-termination: " + MAX_COMMANDS + " commands, turn "
                        + engine.state().turn() + "/" + scenario.turns() + ", phase "
                        + engine.state().phase() + ", pending " + engine.state().pending()
                        + ", history=" + history);
            }
            if (mutant) {
                Command accepted = submitMutant(engine, agent, stats, history);
                if (accepted != null) {
                    history.add(accepted);
                    commands++;
                    stats.commandKinds.merge(
                            "mutant:" + accepted.getClass().getSimpleName(), 1, Integer::sum);
                    prevEventLogSize = engine.state().eventLog().size();
                    checkInvariants(engine.state(), scenario, prevVp, deadUnits, deadLeaders,
                            "after accepted mutant " + accepted + ", history=" + history);
                    continue;
                }
            }
            List<Command> legal = engine.legalCommands();
            if (legal.isEmpty()) {
                throw new Failure("deadlock: no legal commands but game not over, turn "
                        + engine.state().turn() + ", phase " + engine.state().phase()
                        + ", pending " + engine.state().pending() + ", history=" + history);
            }
            if (extra && engine.state().pending() == null
                    && engine.state().phase() == GameState.Phase.ACTIVATION) {
                legal = new ArrayList<>(legal);
                legal.addAll(extraCandidates(engine, rng, legal));
            }
            Command command = legal.get(agent.nextInt(legal.size()));
            PendingDecision pendingBefore = engine.state().pending();
            if (pendingBefore != null) {
                stats.totalDecisions++;
                stats.decisionKinds.merge(
                        pendingBefore.getClass().getSimpleName(), 1, Integer::sum);
                if (pendingBefore.options().isEmpty()) {
                    throw new Failure("pending decision with no options: " + pendingBefore);
                }
            }
            try {
                engine.submit(command);
            } catch (Exceptions.IllegalCommandException e) {
                throw new Failure("enumerated command rejected as illegal: " + command
                        + " -- " + e.getMessage() + ", history=" + history);
            } catch (Exceptions.UnknownDataException | Exceptions.UnimplementedRuleException e) {
                throw new Failure("enumerated command hit " + e.getClass().getSimpleName()
                        + ": " + command + " -- " + e.getMessage() + ", history=" + history);
            }
            history.add(command);
            commands++;
            stats.commandKinds.merge(command.getClass().getSimpleName(), 1, Integer::sum);
            int eventLogSize = engine.state().eventLog().size();
            if (eventLogSize < prevEventLogSize) {
                throw new Failure("event log shrank after " + command);
            }
            prevEventLogSize = eventLogSize;
            checkInvariants(engine.state(), scenario, prevVp, deadUnits, deadLeaders,
                    "after command #" + commands + " " + command + ", history=" + history);
        }

        GameState end = engine.state();
        if (end.turn() > scenario.turns()) {
            throw new Failure("game ended after the turn limit: turn " + end.turn()
                    + " > " + scenario.turns() + ", history=" + history);
        }
        if (end.outcomeDescription() == null || end.outcomeDescription().isBlank()) {
            throw new Failure("game over with no outcome description, history=" + history);
        }
        if (end.pending() != null) {
            throw new Failure("game over with a pending decision still open: " + end.pending());
        }
        stats.games++;
        stats.totalCommands += commands;
        stats.minCommands = Math.min(stats.minCommands, commands);
        stats.maxCommands = Math.max(stats.maxCommands, commands);
        String outcome = end.winner() != null ? end.winner() + " wins" : end.outcomeDescription();
        stats.outcomes.merge(outcome, 1, Integer::sum);
        stats.finalTurns.merge(end.turn(), 1, Integer::sum);
        for (Side side : scenario.sides()) {
            stats.finalVpSum.merge(side.name(), end.totalVp(side), Double::sum);
        }

        if (replayCheck) {
            stats.replayChecks++;
            Engine replay = new Engine(scenario, data.charts(), new SeededRng(seed));
            for (Command command : history) replay.submit(command);
            if (!signature(replay.state()).equals(signature(end))) {
                stats.replayFailures++;
                System.out.println("REPLAY DIVERGENCE scenario=" + scenario.name() + " seed=" + seed
                        + "\n  original: " + signature(end)
                        + "\n  replay:   " + signature(replay.state())
                        + "\n  history=" + history);
            }
        }
    }

    /** Compact full-state signature for replay comparison. */
    static String signature(GameState state) {
        StringBuilder sb = new StringBuilder();
        sb.append(state.turn()).append('|').append(state.phase()).append('|')
                .append(state.activeSide()).append('|').append(state.capAvailable())
                .append('|').append(state.winner()).append('|').append(state.outcomeDescription());
        for (Side side : state.scenario().sides()) {
            sb.append('|').append(side).append(":cap").append(state.capStored(side))
                    .append(",vp").append(state.totalVp(side));
        }
        for (Unit u : state.units()) {
            sb.append("|U").append(u.id()).append('@').append(u.hex())
                    .append(",mp").append(u.mp()).append(u.escaped() ? ",escaped" : u.alive() ? "" : ",dead")
                    .append(u.actedThisTurn() ? ",acted" : "")
                    .append(",entry").append(u.impassableEntryHex());
        }
        for (Leader l : state.leaders()) {
            sb.append("|L").append(l.id()).append('@').append(l.hex())
                    .append(',').append(l.role()).append(l.alive() ? "" : ",dead")
                    .append(l.actedThisTurn() ? ",acted" : "")
                    .append(l.movedThisTurn() ? ",moved" : "")
                    .append(l.ralliedThisTurn() ? ",rallied" : "")
                    .append(l.foughtThisTurn() ? ",fought" : "")
                    .append(",entry").append(l.impassableEntryHex());
        }
        for (BaggageTrain b : state.baggage()) {
            sb.append("|B").append(b.id()).append('@').append(b.hex())
                    .append(b.alive() ? "" : ",destroyed")
                    .append(b.actedThisTurn() ? ",acted" : "")
                    .append(",entry").append(b.impassableEntryHex());
        }
        return sb.toString();
    }

    // ------------------------------------------------------------- mutants

    /**
     * Submits one random, usually illegal, command. Returns it if the engine
     * accepted it (it was legal after all); returns null if it was rejected
     * cleanly. A rejection that mutates state, or an UnknownData /
     * Unimplemented escape, is a failure.
     */
    private static Command submitMutant(Engine engine, Random agent, Stats stats,
                                        List<Command> history) {
        Command mutant = randomMutant(engine.state(), agent);
        String signatureBefore = signature(engine.state());
        String pendingBefore = String.valueOf(engine.state().pending());
        int eventLogBefore = engine.state().eventLog().size();
        stats.mutantsSubmitted++;
        try {
            engine.submit(mutant);
        } catch (Exceptions.IllegalCommandException rejected) {
            stats.mutantsRejected++;
            if (!signature(engine.state()).equals(signatureBefore)
                    || !String.valueOf(engine.state().pending()).equals(pendingBefore)
                    || engine.state().eventLog().size() != eventLogBefore) {
                throw new Failure("rejected mutant mutated state: " + mutant
                        + " -- " + rejected.getMessage()
                        + "\n  before: " + signatureBefore + " pending=" + pendingBefore
                        + "\n  after:  " + signature(engine.state())
                        + " pending=" + engine.state().pending()
                        + ", history=" + history);
            }
            return null;
        } catch (Exceptions.UnknownDataException | Exceptions.UnimplementedRuleException e) {
            throw new Failure("mutant hit " + e.getClass().getSimpleName() + ": " + mutant
                    + " -- " + e.getMessage() + ", history=" + history);
        }
        stats.mutantsAccepted++;
        return mutant;
    }

    private static Command randomMutant(GameState state, Random agent) {
        List<Unit> units = state.units();
        List<Leader> leaders = state.leaders();
        List<Hex> hexes = HexGrid.allHexes();
        Unit unit = units.get(agent.nextInt(units.size()));
        Leader leader = leaders.get(agent.nextInt(leaders.size()));
        Hex target = hexes.get(agent.nextInt(hexes.size()));
        List<BaggageTrain> trains = state.baggage();
        return switch (agent.nextInt(14)) {
            case 0 -> new Command.MoveUnit(unit.id(), randomPath(unit.hex(), agent));
            case 1 -> new Command.Fire(unit.id(), target);
            case 2 -> new Command.CloseCombat(unit.id(), target);
            case 3 -> new Command.Charge(unit.id(), target, randomPath(unit.hex(), agent));
            case 4 -> new Command.Skirmish(unit.id(), agent.nextBoolean(),
                    agent.nextBoolean() ? List.of() : randomPath(unit.hex(), agent),
                    agent.nextBoolean() ? target : null);
            case 5 -> new Command.MoveLeader(leader.id(), randomPath(leader.hex(), agent));
            case 6 -> new Command.Rally(leader.id(), unit.id());
            case 7 -> new Command.UseCapReduction(unit.id());
            case 8 -> new Command.ResolveDecision(agent.nextInt(8) - 2);
            case 9 -> new Command.EndTurn(true);
            case 10 -> new Command.EndTurn(false);
            case 11 -> trains.isEmpty()
                    ? new Command.MoveBaggage(1 + agent.nextInt(3), randomPath(target, agent))
                    : new Command.MoveBaggage(
                            trains.get(agent.nextInt(trains.size())).id(),
                            randomPath(trains.get(agent.nextInt(trains.size())).hex(), agent));
            case 12 -> new Command.EscapeUnit(unit.id());
            default -> new Command.EndTurn();
        };
    }

    /** Random walk of 1..4 steps (may revisit hexes; often illegal). */
    private static List<Hex> randomPath(Hex start, Random agent) {
        List<Hex> path = new ArrayList<>();
        Hex at = start;
        int length = 1 + agent.nextInt(4);
        for (int i = 0; i < length; i++) {
            List<Hex> neighbours = HexGrid.neighbors(at);
            at = neighbours.get(agent.nextInt(neighbours.size()));
            path.add(at);
        }
        return path;
    }

    // ------------------------------------------------------------- invariants

    private static void checkInvariants(GameState state, ScenarioDef scenario,
                                        Map<Side, Double> prevVp,
                                        Set<Integer> deadUnits, Set<Integer> deadLeaders,
                                        String where) {
        List<String> problems = new ArrayList<>(state.checkInvariants());
        if (state.turn() < 1 || state.turn() > scenario.turns()) {
            problems.add("turn " + state.turn() + " outside 1.." + scenario.turns());
        }
        if (state.capAvailable() < 0) problems.add("capAvailable negative");
        if (state.phase() == GameState.Phase.GAME_OVER) {
            if (state.outcomeDescription() == null) problems.add("game over, no outcome");
        } else if (state.winner() != null) {
            problems.add("winner set before game over: " + state.winner());
        }
        PendingDecision pending = state.pending();
        if (pending != null) {
            if (pending.options().isEmpty()) problems.add("pending decision with no options");
            if (!scenario.sides().contains(pending.decidingSide())) {
                problems.add("pending deciding side not in scenario: " + pending.decidingSide());
            }
            if (!pending.decidingSide().equals(state.activeSide())) {
                problems.add("pending decision for non-active side " + pending.decidingSide()
                        + ", active " + state.activeSide() + ": " + pending);
            }
        }
        for (Side side : scenario.sides()) {
            if (state.capStored(side) < 0) problems.add("stored CAP negative for " + side);
            if (state.baseCap(side) < 0) problems.add("base CAP negative for " + side);
            double vp = state.vpFromEliminations(side);
            if (vp < 0 || Double.isNaN(vp) || Double.isInfinite(vp)) {
                problems.add("elimination VP not finite/non-negative for " + side + ": " + vp);
            }
            Double prev = prevVp.put(side, vp);
            if (prev != null && vp < prev - 1e-9) {
                problems.add("elimination VP decreased for " + side + ": " + prev + " -> " + vp);
            }
            long acs = state.leaders().stream()
                    .filter(l -> l.alive() && l.side().equals(side) && l.isArmyCommander()).count();
            if (acs > 1) problems.add(acs + " Army Commanders for " + side);
        }
        for (Unit u : state.units()) {
            if (deadUnits.contains(u.id()) && u.alive()) {
                problems.add("eliminated unit came back: " + u);
            }
            if (!u.alive()) deadUnits.add(u.id());
            if (u.alive()) {
                if (!HexGrid.onBoard(u.hex())) problems.add("unit off board / nonexistent hex: " + u);
                if (u.mp() < 1 || u.mp() > u.startMp()) problems.add("unit MP out of range: " + u);
                checkImpassableEntry(state, u.hex(), u.impassableEntryHex(), "unit " + u, problems);
            }
        }
        for (Leader l : state.leaders()) {
            if (deadLeaders.contains(l.id()) && l.alive()) {
                problems.add("eliminated leader came back: " + l);
            }
            if (!l.alive()) deadLeaders.add(l.id());
            if (l.alive()) {
                if (!HexGrid.onBoard(l.hex())) problems.add("leader off board / nonexistent hex: " + l);
                checkImpassableEntry(state, l.hex(), l.impassableEntryHex(), "leader " + l, problems);
            }
        }
        // Enemy leaders sharing a hex with enemy units is displacement
        // territory; only same-hex enemy *units* are an invariant (already
        // in checkInvariants). Stacking beyond the chart limit must be
        // flagged overstack (also in checkInvariants); assert the flag only
        // ever covers hexes that really are over the class-stacking rule or
        // were scenario overstack hexes, so a stale flag cannot hide a bug.
        for (Hex hex : state.overstackActive()) {
            if (!scenario.overstackHexes().contains(hex)) {
                problems.add("overstack flag on hex that was not a scenario overstack hex: " + hex);
            }
        }
        if (!problems.isEmpty()) {
            throw new Failure("invariant violation(s) " + where + ": " + problems);
        }
    }

    private static void checkImpassableEntry(GameState state, Hex hex, Hex entry,
                                             String who, List<String> problems) {
        if (entry == null) return;
        if (!HexGrid.onBoard(entry)) problems.add(who + " impassable entry off board: " + entry);
        if (!state.scenario().impassableTerrain().contains(state.terrainAt(hex))) {
            problems.add(who + " has impassable entry " + entry
                    + " but is not in impassable terrain (" + state.terrainAt(hex) + " at " + hex + ")");
        }
        // NOTE: the entry hex is remembered while moving along a chain of
        // impassable terrain, so it need not be adjacent to the current hex
        // (docs/DATA_FORMAT.md impassable semantics). It must be a bank hex:
        // on board and not itself impassable terrain.
        if (state.scenario().impassableTerrain().contains(state.terrainAt(entry))) {
            problems.add(who + " impassable entry " + entry + " is itself impassable terrain");
        }
    }

    // ------------------------------------------------- extra (non-enumerated)

    /**
     * Charge / Skirmish / alternative-path candidates, trial-filtered on a
     * copied state exactly like GameController does. Candidates already in
     * the enumerated list are skipped.
     */
    private static List<Command> extraCandidates(Engine engine, SeededRng rng,
                                                 List<Command> enumerated) {
        GameState state = engine.state();
        Side active = state.activeSide();
        Set<Command> seen = new HashSet<>(enumerated);
        List<Command> out = new ArrayList<>();
        List<Hex> enemyHexes = new ArrayList<>();
        for (Unit u : state.units()) {
            if (u.alive() && !u.side().equals(active) && !enemyHexes.contains(u.hex())) {
                enemyHexes.add(u.hex());
            }
        }
        for (Unit unit : state.units()) {
            if (!unit.alive() || !unit.side().equals(active) || unit.actedThisTurn()) continue;
            Integer allowance = state.charts().movementOrNull(unit.type());
            if (allowance != null && allowance >= 1 && allowance <= 5) {
                for (List<Hex> path : simplePaths(unit.hex(), allowance)) {
                    addIfLegal(engine, rng, seen, out, new Command.MoveUnit(unit.id(), path));
                }
            }
            Integer chargeRange = state.charts().chargeRangeOrNull(unit.type());
            if (chargeRange != null && chargeRange >= 1 && chargeRange <= 5
                    && unit.unitClass() == UnitClass.HORSEMEN) {
                for (List<Hex> path : simplePaths(unit.hex(), chargeRange)) {
                    Hex last = path.get(path.size() - 1);
                    for (Hex target : enemyHexes) {
                        if (HexGrid.adjacent(last, target)) {
                            addIfLegal(engine, rng, seen, out,
                                    new Command.Charge(unit.id(), target, path));
                        }
                    }
                }
            }
            boolean skirmishType = unit.type() == UnitType.SK
                    || unit.unitClass() == UnitClass.HORSEMEN;
            if (skirmishType) {
                for (Hex step : HexGrid.neighbors(unit.hex())) {
                    for (Hex target : enemyHexes) {
                        if (HexGrid.distance(unit.hex(), target) > 4
                                && HexGrid.distance(step, target) > 4) continue;
                        for (boolean fireFirst : new boolean[]{true, false}) {
                            addIfLegal(engine, rng, seen, out, new Command.Skirmish(
                                    unit.id(), fireFirst, List.of(step), target));
                        }
                    }
                    // Move-only and fire-only skirmish forms.
                    addIfLegal(engine, rng, seen, out,
                            new Command.Skirmish(unit.id(), false, List.of(step), null));
                }
                for (Hex target : enemyHexes) {
                    if (HexGrid.distance(unit.hex(), target) <= 4) {
                        addIfLegal(engine, rng, seen, out,
                                new Command.Skirmish(unit.id(), true, List.of(), target));
                    }
                }
            }
        }
        for (Leader leader : state.leaders()) {
            if (!leader.alive() || !leader.side().equals(active) || leader.actedThisTurn()) continue;
            for (List<Hex> path : simplePaths(leader.hex(), Engine.LEADER_MOVE_ALLOWANCE)) {
                addIfLegal(engine, rng, seen, out, new Command.MoveLeader(leader.id(), path));
            }
        }
        out.sort(Comparator.comparing(Object::toString));
        return out;
    }

    private static void addIfLegal(Engine engine, SeededRng rng, Set<Command> seen,
                                   List<Command> out, Command candidate) {
        if (!seen.add(candidate)) return;
        try {
            new Engine(engine.state().copy(), rng.copy()).submit(candidate);
            out.add(candidate);
        } catch (Exceptions.IllegalCommandException | Exceptions.UnknownDataException
                 | Exceptions.UnimplementedRuleException rejected) {
            // Not legal (or not resolvable) in this state: not a candidate.
        }
    }

    private static final Map<String, List<List<Hex>>> PATH_CACHE = new HashMap<>();

    /** All simple paths of length 1..maxLength from start (no hex revisited). */
    static List<List<Hex>> simplePaths(Hex start, int maxLength) {
        return PATH_CACHE.computeIfAbsent(start + "/" + maxLength, key -> {
            List<List<Hex>> out = new ArrayList<>();
            extend(start, maxLength, new ArrayList<>(), new HashSet<>(Set.of(start)), out);
            return List.copyOf(out);
        });
    }

    private static void extend(Hex at, int remaining, List<Hex> path, Set<Hex> visited,
                               List<List<Hex>> out) {
        if (remaining == 0) return;
        for (Hex next : HexGrid.neighbors(at)) {
            if (!visited.add(next)) continue;
            path.add(next);
            out.add(List.copyOf(path));
            extend(next, remaining - 1, path, visited, out);
            path.remove(path.size() - 1);
            visited.remove(next);
        }
    }

}
