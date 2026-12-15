package com.roundshot.desktop;

import com.roundshot.core.BaggageTrain;
import com.roundshot.core.CombatKind;
import com.roundshot.core.Command;
import com.roundshot.core.GameEvent;
import com.roundshot.core.GameState;
import com.roundshot.core.Hex;
import com.roundshot.core.Leader;
import com.roundshot.core.Unit;
import com.roundshot.core.UnitClass;
import com.roundshot.core.UnitType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Presentation-only animation scripts for resolved commands.
 *
 * <p>The engine has already resolved a command by the time a script is
 * built: {@link #build} reads the command, the events the engine emitted
 * (including the actual dice outcome) and the pre-command state snapshot,
 * and produces a sequence of timed steps the board renders over the
 * already-final state. Nothing here feeds back into rules, RNG, history
 * or save/load, so replay determinism is untouched.
 *
 * <p>Each step carries a {@link Cue} (and the fraction of the step at
 * which it fires) so a future sound round can attach audio to exactly
 * the moments the visuals use, without re-deriving them.
 */
final class Animation {
    private Animation() {}

    /** User-facing animation speed setting (View menu, persisted). */
    enum Speed {
        OFF("Off", 0.0),
        SLOW("Slow", 1.6),
        NORMAL("Normal", 1.0),
        FAST("Fast", 0.45);

        private final String label;
        private final double durationFactor;
        Speed(String label, double durationFactor) {
            this.label = label;
            this.durationFactor = durationFactor;
        }
        String label() { return label; }
        double durationFactor() { return durationFactor; }
    }

    /**
     * Sound-hook moment, fired as a step starts. Carries the acting
     * piece so the sound layer can pick by unit type (march vs
     * gallop vs wagon, volley vs skirmish, cavalry vs Highlander
     * charge) without re-deriving it.
     */
    record Cue(Kind kind, UnitType type, boolean baggage, boolean leader) {
        enum Kind {
            MOVE, CHARGE, VOLLEY, SPORADIC_FIRE, CANNON, CLOSE_COMBAT,
            IMPACT, RALLY, RETREAT, ESCAPE
        }

        static Cue of(Kind kind, Piece piece) {
            return new Cue(kind,
                    piece.unit() != null ? piece.unit().type() : null,
                    piece.baggage() != null, piece.leader() != null);
        }

        static Cue plain(Kind kind) {
            return new Cue(kind, null, false, false);
        }
    }

    interface CueListener {
        void onCue(Cue cue, Speed speed);
    }

    /** How a unit's fire looks, classified from its type/class data. */
    enum FireStyle {
        /** Line/elite infantry: synchronised ranks of smoke. */
        VOLLEY,
        /** Light footmen: scattered puffs at random moments. */
        SPORADIC,
        /** Heavy cavalry: one ordered rank, less volume than infantry. */
        CAVALRY_ORDERED,
        /** Light cavalry/dragoons: scattered, less volume than infantry. */
        CAVALRY_SPORADIC,
        /** Artillery: three heavy shots with visible cannonballs. */
        CANNON
    }

    /**
     * Fire style from unit data: cannons by class, line infantry (LI) and
     * elite infantry (EL) volley in ranks, other footmen (HL/MI/IR/SK/NT)
     * fire sporadically, heavy cavalry (CV) in one ordered rank, light
     * horse (HU/DR) sporadically.
     */
    static FireStyle fireStyle(UnitType type) {
        if (type.unitClass() == UnitClass.CANNONS) return FireStyle.CANNON;
        if (type == UnitType.LI || type == UnitType.EL) return FireStyle.VOLLEY;
        if (type.unitClass() == UnitClass.HORSEMEN) {
            return type == UnitType.CV
                    ? FireStyle.CAVALRY_ORDERED : FireStyle.CAVALRY_SPORADIC;
        }
        return FireStyle.SPORADIC;
    }

    enum Tempo { NORMAL, CHARGE, RETREAT, ADVANCE }

    /** A piece as it was before the command, for ghost/overlay drawing. */
    record Piece(Unit unit, Leader leader, BaggageTrain baggage) {
        static Piece of(Unit u) { return new Piece(u.copy(), null, null); }
        static Piece of(Leader l) { return new Piece(null, l.copy(), null); }
        static Piece of(BaggageTrain b) { return new Piece(null, null, b.copy()); }
        int unitId() { return unit == null ? -1 : unit.id(); }
        int leaderId() { return leader == null ? -1 : leader.id(); }
        int baggageId() { return baggage == null ? -1 : baggage.id(); }
        String key() {
            return unit != null ? "u" + unit.id()
                    : leader != null ? "l" + leader.id() : "b" + baggage.id();
        }
    }

    /**
     * A piece at a graphical position (board coordinates, counter centre
     * plus its drawn size). Scripts carry these through every step so a
     * piece's next animation always starts where it was last drawn --
     * never snapping back to a hex centre or jumping to its final hex
     * while an earlier step is still playing.
     */
    record Placed(Piece piece, double x, double y, int w, int h) {
        Placed at(double nx, double ny) { return new Placed(piece, nx, ny, w, h); }
    }

    sealed interface Step {
        long durationMillis();
        Cue cue();
        /** All cues fired when this step starts (parallel moves: each). */
        default List<Cue> cues() { return List.of(cue()); }
        /** Unit ids whose real counter is hidden while this step plays. */
        default Set<Integer> hiddenUnits() { return Set.of(); }
        default Set<Integer> hiddenLeaders() { return Set.of(); }
        default Set<Integer> hiddenBaggage() { return Set.of(); }
    }

    /**
     * Counter glides along its path (waypoints include the start hex),
     * from its current graphical position (fx, fy) to its graphical
     * destination (tx, ty) -- e.g. an advance starts at the lunge
     * position on the attacked hex's border, a retreat at the stack
     * cell the defender was actually drawn in.
     */
    record Move(Piece piece, List<Hex> waypoints, Tempo tempo,
                double fx, double fy, double tx, double ty) implements Step {
        Move { waypoints = List.copyOf(waypoints); }
        Move(Piece piece, List<Hex> waypoints, Tempo tempo) {
            this(piece, waypoints, tempo,
                    BoardPanel.centre(waypoints.get(0)).x,
                    BoardPanel.centre(waypoints.get(0)).y,
                    BoardPanel.centre(waypoints.get(waypoints.size() - 1)).x,
                    BoardPanel.centre(waypoints.get(waypoints.size() - 1)).y);
        }
        @Override public long durationMillis() {
            int hexes = Math.max(1, waypoints.size() - 1);
            long perHex = switch (tempo) {
                case NORMAL, ADVANCE -> 340;
                case CHARGE -> 250;
                case RETREAT -> 240;
            };
            return Math.min(1600, 140 + perHex * hexes);
        }
        @Override public Cue cue() {
            return Cue.of(switch (tempo) {
                case CHARGE -> Cue.Kind.CHARGE;
                case RETREAT -> Cue.Kind.RETREAT;
                case NORMAL, ADVANCE -> Cue.Kind.MOVE;
            }, piece);
        }
        @Override public Set<Integer> hiddenUnits() {
            return piece.unitId() >= 0 ? Set.of(piece.unitId()) : Set.of();
        }
        @Override public Set<Integer> hiddenLeaders() {
            return piece.leaderId() >= 0 ? Set.of(piece.leaderId()) : Set.of();
        }
        @Override public Set<Integer> hiddenBaggage() {
            return piece.baggageId() >= 0 ? Set.of(piece.baggageId()) : Set.of();
        }
    }

    /**
     * Fire from one hex at another. hits is the engine's actual outcome:
     * 0 = no effect (thin smoke), 1+ = effect (denser smoke, impact
     * effects, target shake), 2+ heavier still. ghosts are pieces
     * eliminated by this command that must stay visible until impact.
     */
    record Fire(Piece attacker, Hex from, Hex target, FireStyle style,
                int hits, List<Placed> ghosts, long seed,
                double fx, double fy) implements Step {
        Fire { ghosts = List.copyOf(ghosts); }
        Fire(Piece attacker, Hex from, Hex target, FireStyle style,
             int hits, List<Placed> ghosts, long seed) {
            this(attacker, from, target, style, hits, ghosts, seed,
                    BoardPanel.centre(from).x, BoardPanel.centre(from).y);
        }
        /** Cannon shots are staggered this far apart (owner request):
         *  the next shot fires before the previous ball has landed. */
        static final long CANNON_SHOT_INTERVAL_MS = 300;
        /** Cannonball flight time; longer than the interval, so
         *  flights overlap. */
        static final long CANNON_FLIGHT_MS = 380;
        /** Impact burst lifetime after a ball lands. */
        static final long CANNON_IMPACT_MS = 420;
        @Override public long durationMillis() {
            return style == FireStyle.CANNON
                    ? 2 * CANNON_SHOT_INTERVAL_MS + CANNON_FLIGHT_MS + CANNON_IMPACT_MS
                    : 820;
        }
        @Override public Cue cue() {
            return Cue.of(switch (style) {
                case VOLLEY, CAVALRY_ORDERED -> Cue.Kind.VOLLEY;
                case SPORADIC, CAVALRY_SPORADIC -> Cue.Kind.SPORADIC_FIRE;
                case CANNON -> Cue.Kind.CANNON;
            }, attacker);
        }
    }

    /**
     * Close combat / charge clash: the attacker lunges from its
     * graphical position to the border of the attacked hex and clashes
     * there in smoke. It returns only when nothing follows for it; if
     * it will advance (or itself retreat), it stays at the border so
     * the next step starts exactly where it was drawn.
     */
    record Lunge(Piece attacker, Hex from, Hex target, int hits,
                 List<Placed> ghosts, long seed,
                 double fx, double fy, boolean stayAtBorder) implements Step {
        Lunge { ghosts = List.copyOf(ghosts); }
        Lunge(Piece attacker, Hex from, Hex target, int hits,
              List<Placed> ghosts, long seed) {
            this(attacker, from, target, hits, ghosts, seed,
                    BoardPanel.centre(from).x, BoardPanel.centre(from).y, false);
        }
        /** Graphical point on the attacked hex's border. */
        java.awt.geom.Point2D.Double borderPoint() {
            var fromC = BoardPanel.centre(from);
            var targetC = BoardPanel.centre(target);
            double dx = targetC.x - fromC.x;
            double dy = targetC.y - fromC.y;
            double dist = Math.hypot(dx, dy);
            double border = Math.sqrt(3) / 2 * BoardPanel.HEX_SIZE;
            double reach = dist == 0 ? 0 : border / dist;
            return new java.awt.geom.Point2D.Double(
                    fromC.x + dx * reach, fromC.y + dy * reach);
        }
        /** Where the attacker is drawn when this step ends. */
        java.awt.geom.Point2D.Double endPoint() {
            return stayAtBorder ? borderPoint()
                    : new java.awt.geom.Point2D.Double(fx, fy);
        }
        @Override public long durationMillis() { return 720; }
        @Override public Cue cue() { return Cue.of(Cue.Kind.CLOSE_COMBAT, attacker); }
        @Override public Set<Integer> hiddenUnits() {
            return attacker.unitId() >= 0 ? Set.of(attacker.unitId()) : Set.of();
        }
    }

    /** Expanding ring at a hex (rally). */
    record Pulse(Hex hex, Cue cue) implements Step {
        @Override public long durationMillis() { return 480; }
    }

    /** Particle burst at a hex (elimination, baggage capture). */
    record Burst(Hex hex, Placed ghost, long seed) implements Step {
        @Override public long durationMillis() { return 560; }
        @Override public Cue cue() {
            return ghost != null
                    ? Cue.of(Cue.Kind.IMPACT, ghost.piece())
                    : Cue.plain(Cue.Kind.IMPACT);
        }
    }

    /** Counter fades/rises out of its hex (escape off the map). */
    record Fade(Piece piece, Hex hex, double fx, double fy) implements Step {
        Fade(Piece piece, Hex hex) {
            this(piece, hex, BoardPanel.centre(hex).x, BoardPanel.centre(hex).y);
        }
        @Override public long durationMillis() { return 620; }
        @Override public Cue cue() { return Cue.of(Cue.Kind.ESCAPE, piece); }
        @Override public Set<Integer> hiddenUnits() {
            return piece.unitId() >= 0 ? Set.of(piece.unitId()) : Set.of();
        }
    }

    /**
     * Several moves at once: the defender flees its hex while the
     * attacker advances into it from the lunge border (owner request:
     * the attacker must not glide home first, and ideally follows the
     * fleeing occupant straight in).
     */
    record Parallel(List<Move> moves) implements Step {
        Parallel { moves = List.copyOf(moves); }
        @Override public long durationMillis() {
            return moves.stream().mapToLong(Move::durationMillis).max().orElse(0);
        }
        @Override public Cue cue() { return moves.get(0).cue(); }
        @Override public List<Cue> cues() {
            return moves.stream().map(Move::cue).toList();
        }
        @Override public Set<Integer> hiddenUnits() {
            Set<Integer> out = new HashSet<>();
            for (Move m : moves) out.addAll(m.hiddenUnits());
            return out;
        }
        @Override public Set<Integer> hiddenLeaders() {
            Set<Integer> out = new HashSet<>();
            for (Move m : moves) out.addAll(m.hiddenLeaders());
            return out;
        }
        @Override public Set<Integer> hiddenBaggage() {
            Set<Integer> out = new HashSet<>();
            for (Move m : moves) out.addAll(m.hiddenBaggage());
            return out;
        }
    }

    /** A unit that lost morale outside a fire/lunge step: shake + red flash. */
    record Shake(Placed placed, int losses) implements Step {
        @Override public long durationMillis() { return 480; }
        @Override public Cue cue() {
            return Cue.of(Cue.Kind.IMPACT, placed.piece());
        }
        @Override public Set<Integer> hiddenUnits() {
            return placed.piece().unitId() >= 0
                    ? Set.of(placed.piece().unitId()) : Set.of();
        }
    }

    /** A piece losing morale points during a step (shake + red flash). */
    record MoraleHit(Placed placed, int losses) {}

    record Script(List<Step> steps, List<List<Placed>> held,
                  List<List<MoraleHit>> morale,
                  Map<String, Placed> endPositions) {
        Script {
            steps = List.copyOf(steps);
            held = held == null ? List.of() : List.copyOf(held);
            morale = morale == null ? List.of() : List.copyOf(morale);
            endPositions = endPositions == null ? Map.of() : Map.copyOf(endPositions);
        }
        Script(List<Step> steps) { this(steps, List.of(), List.of(), Map.of()); }
        /** Pieces held at their graphical position during a step. */
        List<Placed> heldAt(int stepIndex) {
            return stepIndex >= 0 && stepIndex < held.size()
                    ? held.get(stepIndex) : List.of();
        }
        /** Morale losses to shake/flash during a step. */
        List<MoraleHit> moraleAt(int stepIndex) {
            return stepIndex >= 0 && stepIndex < morale.size()
                    ? morale.get(stepIndex) : List.of();
        }
        boolean isEmpty() { return steps.isEmpty(); }
        long totalMillis(Speed speed) {
            long total = 0;
            for (Step s : steps) total += Math.round(s.durationMillis() * speed.durationFactor());
            return total;
        }
    }

    // ------------------------------------------------------------- building

    /**
     * Builds the script for one resolved command. Graphical positions
     * are tracked through the event stream starting from the stack
     * cells pieces occupied before the command: every step starts each
     * piece where the previous step left it drawn (lunge border,
     * retreat stack cell, displacement chain), and pieces that will
     * move in a later step are held at their graphical position --
     * hidden from the final-state counters -- until their step comes.
     * Nothing snaps to a hex centre or jumps to its final hex early.
     */
    static Script build(Command command, List<GameEvent> events,
                        GameState before, GameState after) {
        return build(command, events, before, after, Map.of());
    }

    /**
     * carryOver holds graphical positions from the previous script
     * when a pending decision split one action across submissions
     * (close combat -> retreat choice -> advance choice): the
     * attacker stays at the lunge border through the defender's
     * retreat script and advances from there, instead of gliding
     * back to its hex centre between submissions.
     */
    static Script build(Command command, List<GameEvent> events,
                        GameState before, GameState after,
                        Map<String, Placed> carryOver) {
        List<Step> steps = new ArrayList<>();
        List<Map<String, Placed>> snapshots = new ArrayList<>();
        Map<Integer, Hex> unitPos = new HashMap<>();
        Map<Integer, Unit> unitsBefore = new HashMap<>();
        for (Unit u : before.units()) {
            unitsBefore.put(u.id(), u);
            if (u.alive()) unitPos.put(u.id(), u.hex());
        }
        Map<Integer, Hex> leaderPos = new HashMap<>();
        Map<Integer, Leader> leadersBefore = new HashMap<>();
        for (Leader l : before.leaders()) {
            leadersBefore.put(l.id(), l);
            if (l.alive()) leaderPos.put(l.id(), l.hex());
        }
        Map<Integer, Hex> baggagePos = new HashMap<>();
        Map<Integer, BaggageTrain> baggageBefore = new HashMap<>();
        for (BaggageTrain b : before.baggage()) {
            baggageBefore.put(b.id(), b);
            if (b.alive()) baggagePos.put(b.id(), b.hex());
        }
        // Graphical positions: stack cells before, stack cells after.
        Map<String, Placed> graphical = placedPieces(before);
        if (carryOver != null) {
            for (var entry : carryOver.entrySet()) {
                if (graphical.containsKey(entry.getKey())) {
                    graphical.put(entry.getKey(), entry.getValue());
                }
            }
        }
        List<List<MoraleHit>> morale = new ArrayList<>();
        Map<String, Placed> finalPlaced = placedPieces(after);
        // Last movement destination per piece, so a piece's final move
        // can land exactly on its final stack cell.
        Map<String, Hex> lastDest = new HashMap<>();
        for (GameEvent e : events) {
            if (e instanceof GameEvent.UnitMoved m && !m.path().isEmpty())
                lastDest.put("u" + m.unitId(), m.path().get(m.path().size() - 1));
            else if (e instanceof GameEvent.LeaderMoved m && !m.path().isEmpty())
                lastDest.put("l" + m.leaderId(), m.path().get(m.path().size() - 1));
            else if (e instanceof GameEvent.BaggageMoved m && !m.path().isEmpty())
                lastDest.put("b" + m.baggageId(), m.path().get(m.path().size() - 1));
            else if (e instanceof GameEvent.Withdrew w) lastDest.put("u" + w.unitId(), w.to());
            else if (e instanceof GameEvent.Retreated r) lastDest.put("u" + r.unitId(), r.to());
            else if (e instanceof GameEvent.UnitDisplaced d) lastDest.put("u" + d.unitId(), d.to());
            else if (e instanceof GameEvent.Advanced a) lastDest.put("u" + a.unitId(), a.to());
            else if (e instanceof GameEvent.LeaderWithdrew w) lastDest.put("l" + w.leaderId(), w.to());
            else if (e instanceof GameEvent.LeaderDisplaced d) lastDest.put("l" + d.leaderId(), d.to());
        }
        Set<Integer> eliminatedUnits = new HashSet<>();
        Set<Integer> eliminatedLeaders = new HashSet<>();
        for (GameEvent e : events) {
            if (e instanceof GameEvent.UnitEliminated ue) eliminatedUnits.add(ue.unitId());
            if (e instanceof GameEvent.LeaderEliminated le) eliminatedLeaders.add(le.leaderId());
        }
        boolean chargeCommand = command instanceof Command.Charge;
        long seedBase = 0x9E3779B97F4A7C15L
                ^ (command == null ? 0 : command.hashCode() * 31L);
        int stepIndex = 0;

        for (int ei = 0; ei < events.size(); ei++) {
            GameEvent e = events.get(ei);
            long seed = seedBase + (++stepIndex) * 0x2545F4914F6CDD1DL;
            Map<String, Placed> snapshot = new HashMap<>(graphical);
            if (e instanceof GameEvent.UnitMoved m) {
                Unit u = unitsBefore.get(m.unitId());
                if (u == null) continue;
                List<Hex> waypoints = new ArrayList<>();
                waypoints.add(m.from());
                waypoints.addAll(m.path());
                Tempo tempo = chargeCommand && m.unitId() == ((Command.Charge) command).unitId()
                        ? Tempo.CHARGE : Tempo.NORMAL;
                addMove(steps, snapshots, snapshot, graphical, finalPlaced, lastDest,
                        Piece.of(u), waypoints, tempo);
                if (!m.path().isEmpty()) unitPos.put(m.unitId(), m.path().get(m.path().size() - 1));
            } else if (e instanceof GameEvent.LeaderMoved m) {
                Leader l = leadersBefore.get(m.leaderId());
                if (l == null) continue;
                List<Hex> waypoints = new ArrayList<>();
                waypoints.add(m.from());
                waypoints.addAll(m.path());
                addMove(steps, snapshots, snapshot, graphical, finalPlaced, lastDest,
                        Piece.of(l), waypoints, Tempo.NORMAL);
                if (!m.path().isEmpty()) leaderPos.put(m.leaderId(), m.path().get(m.path().size() - 1));
            } else if (e instanceof GameEvent.BaggageMoved m) {
                BaggageTrain b = baggageBefore.get(m.baggageId());
                if (b == null) continue;
                List<Hex> waypoints = new ArrayList<>();
                waypoints.add(m.from());
                waypoints.addAll(m.path());
                addMove(steps, snapshots, snapshot, graphical, finalPlaced, lastDest,
                        Piece.of(b), waypoints, Tempo.NORMAL);
                if (!m.path().isEmpty()) baggagePos.put(m.baggageId(), m.path().get(m.path().size() - 1));
            } else if (e instanceof GameEvent.DiceRolled d) {
                Unit attacker = unitsBefore.get(d.attackerUnitId());
                Hex from = unitPos.get(d.attackerUnitId());
                if (attacker == null || from == null) continue;
                List<Placed> ghosts = ghostsAt(d.targetHex(), unitPos, graphical,
                        eliminatedUnits, leaderPos, eliminatedLeaders);
                // An attacker eliminated by defensive fire is its own ghost.
                boolean attackerDies = eliminatedUnits.contains(d.attackerUnitId())
                        && !d.targetHex().equals(from);
                if (attackerDies && ghosts.stream().noneMatch(
                        g -> g.piece().unitId() == d.attackerUnitId())) {
                    Placed gp = graphical.get("u" + d.attackerUnitId());
                    if (gp != null) ghosts.add(gp);
                }
                Placed ap = graphical.get("u" + d.attackerUnitId());
                double fx = ap != null ? ap.x() : BoardPanel.centre(from).x;
                double fy = ap != null ? ap.y() : BoardPanel.centre(from).y;
                steps.add(null); // placeholder replaced below
                snapshots.add(snapshot);
                if (d.kind() == CombatKind.CLOSE || d.kind() == CombatKind.CHARGE) {
                    boolean stay = attackerDies || movesLater(events, ei, d.attackerUnitId())
                            || after.pending() != null;
                    Lunge lunge = new Lunge(Piece.of(attacker), from, d.targetHex(),
                            d.hits(), ghosts, seed, fx, fy, stay);
                    steps.set(steps.size() - 1, lunge);
                    var end = lunge.endPoint();
                    graphical.put("u" + d.attackerUnitId(),
                            new Placed(Piece.of(attacker), end.x, end.y, 46, 32));
                } else {
                    steps.set(steps.size() - 1, new Fire(Piece.of(attacker), from,
                            d.targetHex(), fireStyle(attacker.type()), d.hits(),
                            ghosts, seed, fx, fy));
                }
                for (Placed g : ghosts) graphical.remove(g.piece().key());
            } else if (e instanceof GameEvent.UnitHit hit) {
                // Morale point lost: shake + red flash on the step
                // that caused it (the fire/lunge just added), or a
                // dedicated shake step when there is none.
                Placed gp = graphical.get("u" + hit.unitId());
                if (gp != null) {
                    while (morale.size() < steps.size()) morale.add(new ArrayList<>());
                    Step last = steps.isEmpty() ? null : steps.get(steps.size() - 1);
                    if (last instanceof Fire || last instanceof Lunge) {
                        var list = morale.get(steps.size() - 1);
                        int idx = -1;
                        for (int i = 0; i < list.size(); i++) {
                            if (list.get(i).placed().piece().unitId() == hit.unitId()) idx = i;
                        }
                        if (idx >= 0) list.set(idx, new MoraleHit(gp, list.get(idx).losses() + 1));
                        else list.add(new MoraleHit(gp, 1));
                    } else {
                        steps.add(new Shake(gp, 1));
                        snapshots.add(snapshot);
                        morale.add(new ArrayList<>(List.of(new MoraleHit(gp, 1))));
                    }
                }
            } else if (e instanceof GameEvent.Withdrew w) {
                addUnitMove(steps, snapshots, snapshot, graphical, finalPlaced, lastDest,
                        unitsBefore, unitPos, w.unitId(), w.from(), w.to(), Tempo.RETREAT);
            } else if (e instanceof GameEvent.Retreated r) {
                addUnitMove(steps, snapshots, snapshot, graphical, finalPlaced, lastDest,
                        unitsBefore, unitPos, r.unitId(), r.from(), r.to(), Tempo.RETREAT);
            } else if (e instanceof GameEvent.UnitDisplaced d) {
                addUnitMove(steps, snapshots, snapshot, graphical, finalPlaced, lastDest,
                        unitsBefore, unitPos, d.unitId(), d.from(), d.to(), Tempo.RETREAT);
            } else if (e instanceof GameEvent.Advanced a) {
                addUnitMove(steps, snapshots, snapshot, graphical, finalPlaced, lastDest,
                        unitsBefore, unitPos, a.unitId(), a.from(), a.to(), Tempo.ADVANCE);
            } else if (e instanceof GameEvent.LeaderWithdrew w) {
                Leader l = leadersBefore.get(w.leaderId());
                if (l != null) {
                    addMove(steps, snapshots, snapshot, graphical, finalPlaced, lastDest,
                            Piece.of(l), List.of(w.from(), w.to()), Tempo.RETREAT);
                    leaderPos.put(w.leaderId(), w.to());
                }
            } else if (e instanceof GameEvent.LeaderDisplaced d) {
                Leader l = leadersBefore.get(d.leaderId());
                if (l != null) {
                    addMove(steps, snapshots, snapshot, graphical, finalPlaced, lastDest,
                            Piece.of(l), List.of(d.from(), d.to()), Tempo.RETREAT);
                    leaderPos.put(d.leaderId(), d.to());
                }
            } else if (e instanceof GameEvent.UnitEscaped esc) {
                Unit u = unitsBefore.get(esc.unitId());
                if (u != null) {
                    Placed gp = graphical.get("u" + esc.unitId());
                    steps.add(new Fade(Piece.of(u), esc.exitHex(),
                            gp != null ? gp.x() : BoardPanel.centre(esc.exitHex()).x,
                            gp != null ? gp.y() : BoardPanel.centre(esc.exitHex()).y));
                    snapshots.add(snapshot);
                }
                graphical.remove("u" + esc.unitId());
                unitPos.remove(esc.unitId());
            } else if (e instanceof GameEvent.Rallied r) {
                Hex hex = unitPos.get(r.unitId());
                if (hex != null) {
                    steps.add(new Pulse(hex, Cue.plain(Cue.Kind.RALLY)));
                    snapshots.add(snapshot);
                }
            } else if (e instanceof GameEvent.AmbushAttempt amb) {
                Unit ambusher = unitsBefore.get(amb.ambusherUnitId());
                Hex from = unitPos.get(amb.ambusherUnitId());
                Hex target = unitPos.get(amb.movingUnitId());
                if (ambusher != null && from != null && target != null) {
                    boolean hit = amb.outcome() != null
                            && !amb.outcome().toLowerCase().contains("fail");
                    Placed ap = graphical.get("u" + amb.ambusherUnitId());
                    steps.add(new Fire(Piece.of(ambusher), from, target,
                            fireStyle(ambusher.type()), hit ? 1 : 0, List.of(), seed,
                            ap != null ? ap.x() : BoardPanel.centre(from).x,
                            ap != null ? ap.y() : BoardPanel.centre(from).y));
                    snapshots.add(snapshot);
                }
            } else if (e instanceof GameEvent.BaggageCaptured cap) {
                steps.add(new Burst(cap.hex(), graphical.get("b" + cap.baggageId()), seed));
                snapshots.add(snapshot);
                graphical.remove("b" + cap.baggageId());
                baggagePos.remove(cap.baggageId());
            } else if (e instanceof GameEvent.UnitEliminated ue) {
                Hex hex = unitPos.get(ue.unitId());
                if (hex != null && steps.stream().noneMatch(s -> coversHex(s, hex))) {
                    steps.add(new Burst(hex, graphical.get("u" + ue.unitId()), seed));
                    snapshots.add(snapshot);
                }
                graphical.remove("u" + ue.unitId());
                unitPos.remove(ue.unitId());
            } else if (e instanceof GameEvent.LeaderEliminated le) {
                Hex hex = leaderPos.get(le.leaderId());
                if (hex != null && steps.stream().noneMatch(s -> coversHex(s, hex))) {
                    steps.add(new Burst(hex, graphical.get("l" + le.leaderId()), seed));
                    snapshots.add(snapshot);
                }
                graphical.remove("l" + le.leaderId());
                leaderPos.remove(le.leaderId());
            }
        }
        while (morale.size() < steps.size()) morale.add(new ArrayList<>());
        // Defender flees + attacker advances into the vacated hex in
        // the same submission: play them simultaneously, the attacker
        // following straight in from the lunge border.
        for (int i = 0; i + 1 < steps.size(); i++) {
            if (steps.get(i) instanceof Move retreat
                    && retreat.tempo() == Tempo.RETREAT
                    && steps.get(i + 1) instanceof Move advance
                    && advance.tempo() == Tempo.ADVANCE
                    && !advance.waypoints().isEmpty()
                    && advance.waypoints().get(advance.waypoints().size() - 1)
                            .equals(retreat.waypoints().get(0))
                    && !retreat.piece().key().equals(advance.piece().key())) {
                steps.set(i, new Parallel(List.of(retreat, advance)));
                steps.remove(i + 1);
                snapshots.remove(i + 1);
                morale.get(i).addAll(morale.get(i + 1));
                morale.remove(i + 1);
            }
        }
        List<List<MoraleHit>> moraleCopy = new ArrayList<>();
        for (var list : morale) moraleCopy.add(List.copyOf(list));
        // Carry-over candidates: pieces left drawn away from their
        // final counter (attacker at the lunge border while a
        // retreat/advance decision is pending).
        Map<String, Placed> endPositions = new HashMap<>();
        for (var entry : graphical.entrySet()) {
            Placed fin = finalPlaced.get(entry.getKey());
            Placed gp = entry.getValue();
            if (fin == null || Math.hypot(fin.x() - gp.x(), fin.y() - gp.y()) > 1.5) {
                endPositions.put(entry.getKey(), gp);
            }
        }
        return new Script(steps, heldPerStep(steps, snapshots, finalPlaced),
                moraleCopy, endPositions);
    }

    /** True when a later event moves this unit again (advance/retreat/...). */
    private static boolean movesLater(List<GameEvent> events, int fromIndex, int unitId) {
        for (int i = fromIndex + 1; i < events.size(); i++) {
            GameEvent e = events.get(i);
            if (e instanceof GameEvent.Advanced a && a.unitId() == unitId) return true;
            if (e instanceof GameEvent.Retreated r && r.unitId() == unitId) return true;
            if (e instanceof GameEvent.Withdrew w && w.unitId() == unitId) return true;
            if (e instanceof GameEvent.UnitDisplaced d && d.unitId() == unitId) return true;
            if (e instanceof GameEvent.UnitMoved m && m.unitId() == unitId) return true;
            if (e instanceof GameEvent.UnitEscaped esc && esc.unitId() == unitId) return true;
        }
        return false;
    }

    /** Stack-cell graphical positions of every alive piece in a state. */
    private static Map<String, Placed> placedPieces(GameState state) {
        Map<String, Placed> out = new HashMap<>();
        for (Hex hex : com.roundshot.core.HexGrid.allHexes()) {
            List<Piece> pieces = new ArrayList<>();
            for (Unit u : state.aliveUnitsAt(hex)) pieces.add(Piece.of(u));
            for (Leader l : state.aliveLeadersAt(hex)) pieces.add(Piece.of(l));
            for (BaggageTrain b : state.aliveBaggageAt(hex)) pieces.add(Piece.of(b));
            if (pieces.isEmpty()) continue;
            var c = BoardPanel.centre(hex);
            List<java.awt.Rectangle> cells = BoardPanel.counterCells(pieces.size());
            for (int i = 0; i < Math.min(pieces.size(), cells.size()); i++) {
                java.awt.Rectangle cell = cells.get(i);
                Piece piece = pieces.get(i);
                out.put(piece.key(), new Placed(piece,
                        c.x + cell.x + cell.width / 2.0,
                        c.y + cell.y + cell.height / 2.0,
                        cell.width, cell.height));
            }
            // Overflow pieces beyond the drawn cells share the last cell.
            for (int i = cells.size(); i < pieces.size(); i++) {
                java.awt.Rectangle cell = cells.get(cells.size() - 1);
                Piece piece = pieces.get(i);
                out.put(piece.key(), new Placed(piece,
                        c.x + cell.x + cell.width / 2.0,
                        c.y + cell.y + cell.height / 2.0,
                        cell.width, cell.height));
            }
        }
        return out;
    }

    /**
     * Per step, the pieces that must be held at their graphical
     * position: everything whose graphical spot differs from its
     * final-state counter (it moves later, dies later, or its stack
     * mates shift), except the piece animated/ghosted by the step.
     */
    private static List<List<Placed>> heldPerStep(List<Step> steps,
                                                  List<Map<String, Placed>> snapshots,
                                                  Map<String, Placed> finalPlaced) {
        List<List<Placed>> out = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            Step step = steps.get(i);
            Set<String> busy = new HashSet<>();
            if (step instanceof Move m) busy.add(m.piece().key());
            if (step instanceof Parallel par) {
                for (Move m : par.moves()) busy.add(m.piece().key());
            }
            if (step instanceof Shake sh) busy.add(sh.placed().piece().key());
            if (step instanceof Fire f) {
                // The attacker counter itself is not drawn by the fire
                // step, so it stays held-eligible: if it moves later
                // (skirmish), it must not jump to its final hex early.
                for (Placed g : f.ghosts()) busy.add(g.piece().key());
            }
            if (step instanceof Lunge l) {
                busy.add(l.attacker().key());
                for (Placed g : l.ghosts()) busy.add(g.piece().key());
            }
            if (step instanceof Fade f) busy.add(f.piece().key());
            if (step instanceof Burst b && b.ghost() != null) busy.add(b.ghost().piece().key());
            List<Placed> held = new ArrayList<>();
            for (Placed p : snapshots.get(i).values()) {
                if (busy.contains(p.piece().key())) continue;
                Placed fin = finalPlaced.get(p.piece().key());
                if (fin == null || Math.hypot(fin.x() - p.x(), fin.y() - p.y()) > 1.5) {
                    held.add(p);
                }
            }
            out.add(List.copyOf(held));
        }
        return out;
    }

    private static boolean coversHex(Step s, Hex hex) {
        if (s instanceof Fire f) return f.target().equals(hex) || f.from().equals(hex);
        if (s instanceof Lunge l) return l.target().equals(hex) || l.from().equals(hex);
        if (s instanceof Burst b) return b.hex().equals(hex);
        return false;
    }

    private static void addUnitMove(List<Step> steps, List<Map<String, Placed>> snapshots,
                                    Map<String, Placed> snapshot,
                                    Map<String, Placed> graphical,
                                    Map<String, Placed> finalPlaced,
                                    Map<String, Hex> lastDest,
                                    Map<Integer, Unit> unitsBefore,
                                    Map<Integer, Hex> unitPos, int unitId,
                                    Hex from, Hex to, Tempo tempo) {
        Unit u = unitsBefore.get(unitId);
        if (u == null || from.equals(to)) return;
        addMove(steps, snapshots, snapshot, graphical, finalPlaced, lastDest,
                Piece.of(u), List.of(from, to), tempo);
        unitPos.put(unitId, to);
    }

    /**
     * Adds a Move step from the piece's current graphical position to
     * its graphical destination (its final stack cell when this is its
     * last move of the command, else the destination hex centre), and
     * advances the graphical tracker to match.
     */
    private static void addMove(List<Step> steps, List<Map<String, Placed>> snapshots,
                                Map<String, Placed> snapshot,
                                Map<String, Placed> graphical,
                                Map<String, Placed> finalPlaced,
                                Map<String, Hex> lastDest,
                                Piece piece, List<Hex> waypoints, Tempo tempo) {
        Hex dest = waypoints.get(waypoints.size() - 1);
        Placed start = graphical.get(piece.key());
        double fx = start != null ? start.x() : BoardPanel.centre(waypoints.get(0)).x;
        double fy = start != null ? start.y() : BoardPanel.centre(waypoints.get(0)).y;
        Placed fin = finalPlaced.get(piece.key());
        boolean landsFinal = fin != null && dest.equals(lastDest.get(piece.key()));
        double tx = landsFinal ? fin.x() : BoardPanel.centre(dest).x;
        double ty = landsFinal ? fin.y() : BoardPanel.centre(dest).y - 2;
        steps.add(new Move(piece, waypoints, tempo, fx, fy, tx, ty));
        snapshots.add(snapshot);
        graphical.put(piece.key(), new Placed(piece, tx, ty,
                landsFinal ? fin.w() : 46, landsFinal ? fin.h() : 32));
    }

    private static List<Placed> ghostsAt(Hex hex, Map<Integer, Hex> unitPos,
                                         Map<String, Placed> graphical,
                                         Set<Integer> eliminatedUnits,
                                         Map<Integer, Hex> leaderPos,
                                         Set<Integer> eliminatedLeaders) {
        List<Placed> ghosts = new ArrayList<>();
        for (int id : eliminatedUnits) {
            if (hex.equals(unitPos.get(id)) && graphical.get("u" + id) != null) {
                ghosts.add(graphical.get("u" + id));
            }
        }
        for (int id : eliminatedLeaders) {
            if (hex.equals(leaderPos.get(id)) && graphical.get("l" + id) != null) {
                ghosts.add(graphical.get("l" + id));
            }
        }
        return ghosts;
    }


    // ------------------------------------------------------------- playback

    /**
     * Plays a script step by step. The board's Swing timer advances it;
     * headless tests advance it directly. Skipping finishes the current
     * step instantly; finishing all is what a subsequent submit does, so
     * rapid input (fuzz, replay) can never corrupt sequencing.
     */
    static final class Player {
        private Script script = new Script(List.of());
        private Speed speed = Speed.NORMAL;
        private int index;
        private long elapsedInStep;
        private CueListener cueListener = (cue, speed) -> {};
        private boolean cueFired;

        void setCueListener(CueListener listener) {
            this.cueListener = listener == null ? (cue, speed) -> {} : listener;
        }

        void start(Script newScript, Speed newSpeed) {
            script = newScript == null ? new Script(List.of()) : newScript;
            speed = newSpeed == null ? Speed.NORMAL : newSpeed;
            index = 0;
            elapsedInStep = 0;
            cueFired = false;
            fireCueIfNeeded();
        }

        boolean playing() {
            return speed != Speed.OFF && index < script.steps().size();
        }

        Step current() {
            return playing() ? script.steps().get(index) : null;
        }

        /** Pieces held at their graphical position in the current step. */
        List<Placed> currentHeld() {
            return playing() ? script.heldAt(index) : List.of();
        }

        /** Morale losses to shake/flash in the current step. */
        List<MoraleHit> currentMorale() {
            return playing() ? script.moraleAt(index) : List.of();
        }

        Script script() { return script; }

        /** Progress through the current step, 0..1. */
        double progress() {
            Step step = current();
            if (step == null) return 1.0;
            long duration = Math.max(1,
                    Math.round(step.durationMillis() * speed.durationFactor()));
            return Math.min(1.0, (double) elapsedInStep / duration);
        }

        /** Test hook: jump the current step to a progress fraction. */
        void seek(double fraction) {
            Step step = current();
            if (step == null) return;
            long duration = Math.max(1,
                    Math.round(step.durationMillis() * speed.durationFactor()));
            elapsedInStep = Math.round(duration * Math.max(0, Math.min(1, fraction)));
        }

        /**
         * Advances playback by real elapsed time; returns true when
         * the script just finished. Leftover time carries into the
         * next step, so duration is wall-clock: dropped frames skip
         * interpolation instead of stretching the animation (the old
         * fixed 16 ms per timer tick made animations run several
         * times slower on machines where painting took longer).
         */
        boolean advance(long dtMillis) {
            if (!playing()) return false;
            elapsedInStep += dtMillis;
            while (playing()) {
                Step step = current();
                long duration = Math.max(1,
                        Math.round(step.durationMillis() * speed.durationFactor()));
                if (elapsedInStep < duration) return false;
                elapsedInStep -= duration;
                index++;
                cueFired = false;
                fireCueIfNeeded();
            }
            elapsedInStep = 0;
            return true;
        }

        /** Skips the current step (board click / Space). */
        void skipCurrent() {
            if (!playing()) return;
            index++;
            elapsedInStep = 0;
            cueFired = false;
            fireCueIfNeeded();
        }

        void finishAll() {
            index = script.steps().size();
            elapsedInStep = 0;
        }

        void cancel() {
            script = new Script(List.of());
            index = 0;
            elapsedInStep = 0;
        }

        private void fireCueIfNeeded() {
            Step step = current();
            if (step != null && !cueFired) {
                cueFired = true;
                for (Cue cue : step.cues()) cueListener.onCue(cue, speed);
            }
        }
    }
}
