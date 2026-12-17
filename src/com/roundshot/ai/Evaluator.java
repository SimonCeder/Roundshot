package com.roundshot.ai;

import com.roundshot.core.BaggageTrain;
import com.roundshot.core.ChartData;
import com.roundshot.core.GameState;
import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Leader;
import com.roundshot.core.Side;
import com.roundshot.core.TerrainType;
import com.roundshot.core.Unit;
import com.roundshot.core.UnitClass;

import java.util.List;

/**
 * Position evaluation in VP-equivalent units (docs/AI_PLAN.md section 7):
 * pace/progress toward this scenario's actual win, material, leaders,
 * position/objectives, cohesion, CAP economy, exposure, plus plan biases.
 * Antisymmetric-ish: opponent terms are subtracted. Terminal states
 * dominate. The current CAP pool is deliberately excluded (the tactician
 * charges lambda per CAP spent); stored CAP and base-CAP economy count.
 */
public final class Evaluator {
    private Evaluator() {}

    /** Evaluator value of one unspent seize attempt (see InitiativePricing). */
    public static final double SEIZE_ATTEMPT_EVAL = 0.02;

    public static final double WIN = 100.0;
    public static final double BOTH_LOSE = -60.0;

    /** Precomputed per-evaluation lookups (evaluation is the search hot path). */
    private record Context(java.util.Map<Hex, java.util.List<Unit>> unitsByHex,
                           java.util.Map<TerrainType, Double> terrainScore) {
        static Context of(GameState state) {
            java.util.Map<Hex, java.util.List<Unit>> byHex = new java.util.HashMap<>();
            for (Unit u : state.units()) {
                if (u.alive()) byHex.computeIfAbsent(u.hex(),
                        k -> new java.util.ArrayList<>()).add(u);
            }
            java.util.Map<TerrainType, Double> terrain = new java.util.EnumMap<>(
                    TerrainType.class);
            for (TerrainType type : TerrainType.values()) {
                if (!state.charts().hasTerrain(type)) continue;
                ChartData.TerrainDef def = state.charts().terrainDef(type);
                double score = 0;
                if (def.combatIn() != null) score += -def.combatIn() * 0.10;
                if (def.moraleBonus() != null) score += def.moraleBonus() * 0.07;
                terrain.put(type, score);
            }
            return new Context(byHex, terrain);
        }
    }

    private static int dist(Hex a, Hex b) {
        int dq = a.q() - b.q(), dr = a.r() - b.r();
        return (Math.abs(dq) + Math.abs(dr) + Math.abs(dq + dr)) / 2;
    }

    public static double evaluate(GameState state, Side side, Plan plan,
                                  AiWeights w) {
        Side opponent = state.scenario().otherSide(side);
        if (state.phase() == GameState.Phase.GAME_OVER) {
            if (side.equals(state.winner())) return WIN;
            if (opponent.equals(state.winner())) return -WIN;
            String outcome = state.outcomeDescription() == null
                    ? "" : state.outcomeDescription();
            if (outcome.contains("Both sides lose")) return BOTH_LOSE;
            if (outcome.contains("Both sides meet")) return -15.0;
            return 0.0; // draw
        }
        WinModel.SideAnalysis a = plan != null && plan.side().equals(side)
                ? plan.analysis() : WinModel.analyse(state, side);
        WinModel.SideAnalysis o = plan != null && plan.side().equals(side)
                ? plan.opponentAnalysis() : WinModel.analyse(state, opponent);
        // Analyses in a cached plan go stale as VP/turns move; refresh the
        // cheap pace numbers from the live state (full re-analysis per
        // evaluation would dominate search cost).
        a = WinModel.refreshLight(a, state);
        o = WinModel.refreshLight(o, state);

        double eval = 0;

        // A victory group already met wins at the next victory check
        // (end of the current side turn) unless the opponent also meets one.
        boolean ownMet = WinModel.victoryGroupMet(state, side);
        boolean oppMet = WinModel.victoryGroupMet(state, opponent);
        if (ownMet && !oppMet) eval += 45.0;
        if (oppMet && !ownMet) eval -= 45.0;
        if (ownMet && oppMet) eval -= 8.0;

        // --- pace / progress (the scenario term) ---
        if (plan != null && plan.generic()) {
            eval += w.pace() * (state.totalVp(side) - state.totalVp(opponent));
        } else {
            eval += w.pace() * (progressTerm(a, o) - progressTerm(o, a));
        }

        // --- material + position + cohesion + threat, both sides ---
        // Legal exact threat (ExactThreat) replaces the distance proxy in
        // sideTerms when either exact knob is set; with both at 0, the
        // default, this is exactly the proxy evaluation it always was.
        // The opponent's threat is the one that lands next, so it has its
        // own weight: exactThreatOwn at 0 prices only that (half the
        // latency, and no double count of attacks the simulation's own
        // combat candidates already price), equal weights price both.
        boolean exact = w.exactThreat() != 0 || w.exactThreatOwn() != 0;
        Context ctx = Context.of(state);
        eval += sideTerms(state, side, opponent, plan, w, a, ctx, exact);
        eval -= sideTerms(state, opponent, side, null, w, o, ctx, exact);
        if (exact) {
            if (w.exactThreat() != 0) {
                eval -= w.exactThreat() * ExactThreat.threat(state, opponent, w);
            }
            if (w.exactThreatOwn() != 0) {
                eval += w.exactThreatOwn() * ExactThreat.threat(state, side, w);
            }
        }

        // --- leaders ---
        eval += w.leader() * (leaderTerms(state, side, opponent, a, ctx)
                - leaderTerms(state, opponent, side, o, ctx));

        // --- CAP economy (stored + base stream + banking potential) ---
        eval += w.cap() * (capTerms(state, side, a) - capTerms(state, opponent, o));

        // --- plan objective biases (own side only) ---
        if (plan != null && !plan.generic()) {
            eval += w.objective() * objectiveTerms(state, side, plan, ctx);
            eval += w.objective() * requiredHexTerm(state, side, a);
        }
        return eval;
    }

    /**
     * Progress toward winning, convex near the threshold: the last VP is
     * worth far more than the first. Defenders gain by denial as the clock
     * runs; both-lose sides are penalised for projecting below threshold.
     */
    private static double progressTerm(WinModel.SideAnalysis a,
                                       WinModel.SideAnalysis opp) {
        double term = 0;
        if (a.hasVpThreshold() && a.vpThreshold() > 0) {
            double progress = Math.min(1.0, a.vpNow() / a.vpThreshold());
            term += 2.6 * Math.pow(progress, 1.55);
            // Linear VP component: early VP must not be convex-discounted
            // below its material worth, or the plan defers scoring.
            term += 0.45 * a.vpNow();
            // Pace surplus/deficit vs pro-rata expectation.
            term += 0.40 * a.paceDelta();
            if (a.vpNeeded() > a.vpPool() + 1e-9) term -= 1.6; // VP path dead
        } else {
            // No VP threshold (annihilation / hunt / delay): kills still
            // score VP and must be valued by VP, not by unit count.
            term += 0.55 * a.vpNow();
        }
        if (a.escapeQuota() > 0) {
            term += 2.4 * a.progress();
        }
        if (a.annihilateSide() != null && !a.hasVpThreshold()) {
            term += 3.0 * a.progress();
        }
        if (a.huntLeader() != null && a.archetype() == WinModel.Archetype.LEADER_HUNT) {
            term += 0.8 * a.progress();
        }
        switch (a.timeout()) {
            case ME, ME_IF_LEADER_ALIVE -> {
                // Denial: opponent below threshold as time runs out -> win.
                double oppProgress = opp.hasVpThreshold() && opp.vpThreshold() > 0
                        ? Math.min(1.0, opp.vpNow() / opp.vpThreshold()) : opp.progress();
                term += (0.6 + 3.4 * a.timeFraction()) * (1.0 - oppProgress);
                if (a.timeout() == WinModel.TimeoutPolarity.ME_IF_LEADER_ALIVE
                        && a.protectedLeader() != null) {
                    term += 0.8 * a.timeFraction();
                }
            }
            case BOTH_LOSE -> {
                if (a.hasVpThreshold() && a.vpNeeded() > 0) {
                    double shortfall = Math.max(0,
                            a.timeFraction() - Math.min(1.0, a.vpNow() / a.vpThreshold()));
                    term -= 4.5 * shortfall * a.timeFraction();
                }
            }
            case OPPONENT -> {
                if (a.hasVpThreshold() && a.vpNeeded() > 0) {
                    double shortfall = Math.max(0,
                            a.timeFraction() - Math.min(1.0, a.vpNow() / a.vpThreshold()));
                    term -= 3.0 * shortfall * a.timeFraction();
                }
            }
            case DRAW -> term += 0.35 * a.timeFraction();
        }
        if (!a.winPathAlive() && a.timeout() != WinModel.TimeoutPolarity.ME) {
            term -= 1.2;
        }
        return term;
    }

    private static double sideTerms(GameState state, Side side, Side opponent,
                                    Plan plan, AiWeights w,
                                    WinModel.SideAnalysis analysis, Context ctx,
                                    boolean exactThreat) {
        double term = 0;
        List<Unit> own = new java.util.ArrayList<>();
        List<Unit> enemy = new java.util.ArrayList<>();
        for (Unit u : state.units()) {
            if (!u.alive()) continue;
            if (u.side().equals(side)) own.add(u);
            else if (u.side().equals(opponent)) enemy.add(u);
        }
        boolean ownTurn = state.activeSide().equals(side)
                && state.phase() == GameState.Phase.ACTIVATION;
        Hex exit = analysis.exitHexes().isEmpty() ? null : analysis.exitHexes().get(0);

        for (Unit u : own) {
            double value = unitValue(u);
            term += w.material() * value;

            // Terrain defence of the occupied hex.
            Double terrainBase = ctx.terrainScore().get(state.terrainAt(u.hex()));
            double terrainCover = 0;
            if (terrainBase != null) {
                double terrainScore = terrainBase;
                terrainCover = Math.max(0, terrainScore);
                if (state.terrainAt(u.hex()) == TerrainType.ENTRENCHMENT) {
                    Integer facing = state.scenario().facingAt(u.hex());
                    boolean protectedSide = false;
                    if (facing != null) {
                        for (Unit e : enemy) {
                            // Protection only counts against an enemy who
                            // can actually reach the works soon. Paying the
                            // full entrenchment bonus against an army ten
                            // hexes away made leaving a camp a bigger
                            // evaluation loss than a whole march toward the
                            // main effort could repay, so camp garrisons
                            // never counterattacked (Poltava 2026-12-16).
                            if (dist(u.hex(), e.hex()) <= 3
                                    && HexGrid.acrossHexsides(u.hex(), facing, e.hex())) {
                                protectedSide = true;
                                break;
                            }
                        }
                    }
                    terrainScore *= protectedSide ? 1.0 : 0.25;
                }
                term += w.position() * terrainScore * (0.5 + value);
            }
            if (state.scenario().vpHexes().containsKey(u.hex())) {
                term += w.position() * 0.55;
            }
            if (plan != null && plan.keyHexes().contains(u.hex())) {
                term += w.position() * 0.30;
            }
            if (plan != null && plan.avoidHexes().contains(u.hex())) {
                // Historical-plan avoid hexes (e.g. camp redoubts): a real
                // penalty, but not a wall -- a decisive blow can still pay.
                term -= w.position() * 0.55;
            }

            int nearestEnemy = 9;
            for (Unit e : enemy) {
                nearestEnemy = Math.min(nearestEnemy, dist(u.hex(), e.hex()));
            }
            boolean friendlyAdjacent = false, stacked = false;
            for (Unit f : own) {
                if (f.id() == u.id()) continue;
                if (f.hex().equals(u.hex())) stacked = true;
                else if (dist(f.hex(), u.hex()) == 1) friendlyAdjacent = true;
            }
            if (friendlyAdjacent || stacked) term += w.cohesion() * 0.045;
            if (ownTurn && !u.actedThisTurn()) term += w.cohesion() * 0.028;
            if (u.mp() == 1 && nearestEnemy <= 1) {
                term -= w.cohesion() * 0.22 * (0.4 + u.vp()); // free VP liability
            }

            // Exposure: expected loss next enemy turn (distance-based proxy
            // for fire/charge reach; exact combat is priced in simulation).
            // Skipped when the legal exact-threat term replaces it.
            if (!exactThreat && nearestEnemy <= 3 && !enemy.isEmpty()) {
                double reach = nearestEnemy == 1 ? 0.30
                        : nearestEnemy == 2 ? 0.16 : 0.08;
                double fragility = 1.15 - 0.5 * ((double) u.mp() / u.startMp());
                term -= w.threat() * reach * fragility * value
                        * (1.0 - Math.min(0.6, terrainCover * 1.6));
            }

            // Advance / objective distance (capped: no suicide advances).
            // Every attacker unit keeps a gradient: stranding reserves
            // with no pull was the plan layer's biggest self-inflicted
            // wound (diagnosed 2026-12-12).
            if (plan != null && !plan.generic() && plan.mainEffortHex() != null
                    && analysis.isAttackerLike()) {
                Plan.Role role = plan.roleOf(u.id());
                int d = plan.distanceToMainEffort(u.hex());
                // Distance in activations, not hexes. A hex gradient pays
                // a horseman three to four times what it pays formed
                // infantry for the same 1 CAP (movement 3-4 against 1),
                // so in a scarce CAP pool the cavalry won every auction
                // and the infantry never started the march it needed the
                // most turns for (Poltava 2026-12-15: several infantry
                // moves scored below ending the turn, 2.8-3.9 CAP a turn
                // went unspent, the mean infantry distance to the camp
                // centre moved 6.4 to 5.5 hexes in a whole game). One
                // activation now buys about one activation of distance
                // whoever spends it; coefficients keep a full cavalry
                // move worth roughly what it was.
                double pull = switch (role) {
                    case MAIN_EFFORT -> 0.20;
                    case SUPPORT -> 0.06; // guns fire from where they stand
                    case ESCORT -> 0.0; // exit gradient below governs
                    default -> 0.13;
                };
                // Cap at the board diameter, not below it: a cap of 9
                // made the first marches of infantry 10-12 activations
                // from the objective worth exactly nothing.
                term -= w.position() * pull * Math.min(activations(state, u, d), 16)
                        * (0.85 + 0.15 * plan.aggression());
            } else if (analysis.isAttackerLike() && u.unitClass() != UnitClass.CANNONS) {
                term -= w.position() * 0.040 * Math.min(nearestEnemy, 7);
            }
            if (exit != null && analysis.escapeQuota() > 0) {
                boolean escaper = plan != null && !plan.generic()
                        ? plan.roleOf(u.id()) == Plan.Role.ESCORT
                        : analysis.escapeType() == null
                                || u.type() == analysis.escapeType();
                if (escaper) {
                    int d = dist(u.hex(), exit);
                    term -= w.position() * 0.20 * Math.min(d, 14);
                    if (u.hex().equals(exit)) term += w.position() * 0.9;
                }
            }
            if (analysis.isDefenderLike() && nearestEnemy <= 1 && u.mp() <= 2) {
                term -= w.position() * 0.06; // defenders dislike contact at low MP
            }
            if (plan != null && !plan.generic() && analysis.isDefenderLike()
                    && !plan.keyHexes().isEmpty()
                    && plan.roleOf(u.id()) == Plan.Role.GARRISON) {
                int d = plan.keyHexes().stream()
                        .mapToInt(h -> dist(u.hex(), h)).min().orElse(9);
                term -= w.position() * 0.07 * Math.min(d, 8);
            }
        }
        for (BaggageTrain b : state.baggage()) {
            if (b.alive() && b.side().equals(side)) {
                int nearestEnemy = 9;
                for (Unit e : enemy) {
                    nearestEnemy = Math.min(nearestEnemy, dist(b.hex(), e.hex()));
                }
                term += w.material() * b.vp() * (nearestEnemy <= 2 ? 0.45 : 0.9);
            }
        }
        return term;
    }

    /** Unit value: VP at stake, MP fraction, type premium (plan 7.2). */
    public static double unitValue(Unit u) {
        return unitValueAtMp(u, u.mp());
    }

    /** As {@link #unitValue} at a hypothetical MP (0 = eliminated), for
     *  pricing expected damage without mutating the unit. */
    public static double unitValueAtMp(Unit u, int mp) {
        if (mp <= 0) return 0;
        double premium = switch (u.type()) {
            case AR -> 0.26;
            case EL -> 0.20;
            case CV -> 0.18;
            case DR, HU -> 0.10;
            case SK -> 0.08;
            default -> 0.04;
        };
        return u.vp() * (0.35 + 0.65 * ((double) mp / u.startMp())) + premium;
    }

    private static double leaderTerms(GameState state, Side side, Side opponent,
                                      WinModel.SideAnalysis analysis, Context ctx) {
        double term = 0;
        List<Unit> enemy = new java.util.ArrayList<>();
        for (Unit u : state.units()) {
            if (u.alive() && u.side().equals(opponent)) enemy.add(u);
        }
        for (Leader l : state.leaders()) {
            if (!l.side().equals(side)) continue;
            if (!l.alive()) {
                if (l.name().equals(analysis.protectedLeader())) term -= 3.2;
                continue;
            }
            double value = 0.75 * l.vpValue() + 0.16 * l.rating()
                    + (l.charismatic() ? 0.16 : 0)
                    + (l.isArmyCommander() ? 0.34 : 0);
            if (l.name().equals(analysis.protectedLeader())) value += 2.6;
            term += value;
            // Morale coverage: friendly units stacked with the leader.
            long stacked = 0;
            for (Unit u : ctx.unitsByHex().getOrDefault(l.hex(), List.of())) {
                if (u.side().equals(side)) stacked++;
            }
            term += 0.05 * Math.min(stacked, 2) * Math.max(1, l.rating());
            // Exposure: enemy reach into the leader's hex.
            int nearestEnemy = 9;
            for (Unit e : enemy) {
                nearestEnemy = Math.min(nearestEnemy,
                        HexGrid.distance(l.hex(), e.hex()));
            }
            double exposure = nearestEnemy <= 1 ? 0.30
                    : nearestEnemy == 2 ? 0.14
                    : nearestEnemy == 3 ? 0.06 : 0.0;
            if (stacked == 0) exposure *= 1.7; // lone leader: displacement risk
            double protectMultiplier = l.name().equals(analysis.protectedLeader())
                    ? 2.6 : 1.0;
            term -= exposure * value * protectMultiplier;
        }
        return term;
    }

    private static double capTerms(GameState state, Side side,
                                   WinModel.SideAnalysis analysis) {
        double term = 0.075 * state.capStored(side);
        term += 0.030 * state.baseCap(side) * Math.min(analysis.turnsRemaining(), 10);
        Leader ac = state.armyCommander(side);
        if (ac != null && state.activeSide().equals(side)
                && state.phase() == GameState.Phase.ACTIVATION
                && !ac.movedThisTurn() && !ac.ralliedThisTurn() && !ac.foughtThisTurn()) {
            // Idle AC banks rating CAP at end of turn: moving him for trivia
            // must pay for the lost storage.
            term += 0.055 * ac.rating();
        }
        // No initiative-holder term: the holder is constant through a
        // side's own turn, and the end-of-turn seize boundary is priced
        // exactly once by InitiativePricing.
        int seizeLeft = ac == null ? 0
                : Math.max(0, ac.rating() - state.seizeAttemptsUsed(side));
        term += SEIZE_ATTEMPT_EVAL * seizeLeft;
        return term;
    }

    /**
     * Hex distance as the activations this unit needs to cover it
     * (movement allowance only; stop terrain and stacking are left to
     * the simulation, which plays the real move).
     */
    static double activations(GameState state, Unit u, int hexDistance) {
        Integer allowance = state.charts().movementOrNull(u.type());
        return (double) hexDistance / Math.max(1, allowance == null ? 1 : allowance);
    }

    /**
     * A hold-hex a victory group names -- a victory-all conjunct or a
     * standalone OR path that wins by itself -- priced as mass on the way
     * there rather than as a binary held/not-held bonus. The binary term
     * alone is invisible to a search a few activations deep: nothing
     * paid for the six infantry marches before the assault, and the
     * nearest unit "covering" the hex must not end the gradient for the
     * rest of the army, so every unit keeps its own distance term.
     * Formed infantry counts most because it is what can take and keep
     * ground -- horsemen and light troops may give way before combat in
     * the reaction table, formed infantry never does. Urgency rises
     * with the clock, and holding the hex pays on top of the distance
     * terms so the term stays continuous.
     */
    private static double requiredHexTerm(GameState state, Side side,
                                          WinModel.SideAnalysis a) {
        Hex hex = a.holdHex();
        if (hex == null) return 0;
        double urgency = 0.80 + 0.70 * a.timeFraction();
        double term = 0;
        for (Unit u : state.units()) {
            if (!u.alive() || !u.side().equals(side)) continue;
            double holding = switch (u.unitClass()) {
                case INFANTRY -> 1.0;
                case LIGHT_FOOTMEN -> 0.65;
                case HORSEMEN -> 0.45;
                case CANNONS -> 0.30;
            };
            holding *= 0.55 + 0.45 * ((double) u.mp() / u.startMp());
            term -= 0.13 * holding
                    * Math.min(activations(state, u, dist(u.hex(), hex)), 16);
        }
        if (WinModel.holdsHex(state, side, hex)) term += 0.9;
        return urgency * term;
    }

    private static double objectiveTerms(GameState state, Side side, Plan plan,
                                         Context ctx) {
        double term = 0;
        for (Plan.Objective objective : plan.objectives()) {
            if (objective instanceof Plan.Objective.HoldHexes hold) {
                for (Hex hex : hold.hexes()) {
                    boolean held = false;
                    for (Unit u : ctx.unitsByHex().getOrDefault(hex, List.of())) {
                        if (u.side().equals(side)) { held = true; break; }
                    }
                    term += held ? 0.42 : 0;
                }
            } else if (objective instanceof Plan.Objective.DenyHexes deny) {
                for (Hex hex : deny.hexes()) {
                    boolean occupied = false;
                    for (Unit u : ctx.unitsByHex().getOrDefault(hex, List.of())) {
                        if (u.side().equals(side)) { occupied = true; break; }
                    }
                    boolean adjacent = false;
                    if (!occupied) {
                        for (Unit u : state.units()) {
                            if (u.alive() && u.side().equals(side)
                                    && dist(u.hex(), hex) == 1) {
                                adjacent = true;
                                break;
                            }
                        }
                    }
                    term += occupied ? 0.5 : adjacent ? 0.18 : 0;
                }
            } else if (objective instanceof Plan.Objective.EscapeQuota escape) {
                long escaped = state.escapedUnits(side).size();
                term += 0.9 * Math.min(escaped, escape.count());
            } else if (objective instanceof Plan.Objective.CaptureBaggage capture) {
                boolean captured = state.baggage().stream()
                        .anyMatch(b -> b.id() == capture.baggageId() && !b.alive());
                if (captured) term += 0.7;
            } else if (objective instanceof Plan.Objective.DestroyUnits destroy) {
                // Damage credit on target units, not sector occupancy.
                for (Unit u : state.units()) {
                    if (!destroy.targetUnitIds().contains(u.id())) continue;
                    if (u.eliminated()) term += 0.35 * u.vp();
                    else term += 0.18 * u.vp()
                            * (1.0 - (double) u.mp() / u.startMp());
                }
                boolean sectorTaken = false;
                for (Unit u : ctx.unitsByHex().getOrDefault(destroy.sector(),
                        List.of())) {
                    if (u.side().equals(side)) { sectorTaken = true; break; }
                }
                if (sectorTaken) term += 0.20;
            } else if (objective instanceof Plan.Objective.ProtectLeader protect) {
                for (Leader l : state.leaders()) {
                    if (!l.name().equals(protect.leaderName()) || !l.alive()) continue;
                    int nearest = 9;
                    for (Unit u : state.units()) {
                        if (u.alive() && !u.side().equals(side)) {
                            nearest = Math.min(nearest, dist(u.hex(), l.hex()));
                        }
                    }
                    term += 0.07 * Math.min(nearest, 5);
                }
            } else if (objective instanceof Plan.Objective.HuntLeader hunt) {
                for (Leader l : state.leaders()) {
                    if (!l.name().equals(hunt.leaderName()) || !l.alive()) continue;
                    int nearest = 9;
                    for (Unit u : state.units()) {
                        if (u.alive() && u.side().equals(side)) {
                            nearest = Math.min(nearest, dist(u.hex(), l.hex()));
                        }
                    }
                    term -= 0.06 * Math.min(nearest, 8);
                }
            } else if (objective instanceof Plan.Objective.DelayUntil) {
                term += 0.6 * plan.analysis().timeFraction();
            } else if (objective instanceof Plan.Objective.PreserveForce) {
                long alive = state.units().stream()
                        .filter(u -> u.alive() && u.side().equals(side)).count();
                term += 0.03 * alive;
            }
        }
        return term;
    }
}
