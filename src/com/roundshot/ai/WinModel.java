package com.roundshot.ai;

import com.roundshot.core.BaggageTrain;
import com.roundshot.core.Engine;
import com.roundshot.core.GameState;
import com.roundshot.core.Hex;
import com.roundshot.core.Leader;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.Side;
import com.roundshot.core.Unit;
import com.roundshot.core.UnitType;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Derives how a side wins this scenario from the scenario's own victory
 * data (docs/AI_PLAN.md section 4): archetype, VP threshold vs available
 * pool, required pace, leader conjuncts, timeout polarity, escape/hold
 * objectives and CAP asymmetry. Pure function of scenario + state; the
 * classification of all 20 scenarios x 2 sides is unit-tested against the
 * plan's section 4.3 table.
 */
public final class WinModel {
    private WinModel() {}

    public enum Archetype {
        ATTACKER,        // timeout = opponent; must score VP before the clock
        DEFENDER,        // timeout = me; delay, refuse unfavourable battle
        MUTUAL,          // both-lose timeout; both sides must attack
        LEADER_HUNT,     // eliminate-leader (or enemy leader-alive conjunct)
        LEADER_PROTECT,  // own leader-alive conjunct is the binding constraint
        ESCAPE,          // escaped-at-least quota
        HOLD_HEXES,      // hold-hex / VP hexes are the path
        ANNIHILATION,    // eliminate all enemy units
        DELAY,           // no victory path of my own: pure clock defence
        GENERIC          // no-plan ablation baseline
    }

    public enum TimeoutPolarity { ME, OPPONENT, BOTH_LOSE, DRAW, ME_IF_LEADER_ALIVE }

    /**
     * @param vpThreshold   VP that wins on its own in the current state
     *                      (a plain group, or a victory-all group whose
     *                      other conditions already hold); when every VP
     *                      condition has an unmet conjunct, the lowest of
     *                      them, so pace still has a target. NaN when the
     *                      side has no VP-at-least condition at all
     * @param vpPool        VP still obtainable: surviving enemy units/leaders/
     *                      baggage + conditional hex VP not yet held
     * @param paceRequired  VP per own turn needed from now to reach the
     *                      threshold by the turn limit (0 when no threshold
     *                      or already met)
     * @param paceDelta     VP scored minus the pro-rata share expected by now;
     *                      negative = behind pace
     * @param progress      0..1 fraction of the primary win path achieved
     * @param winPathAlive  false when the primary path is dead (pool too
     *                      small, protected leader dead, escapers gone)
     * @param desperation   0..1 endgame pressure to seek variance: high when
     *                      projected to lose/both-lose on the clock
     * @param holdHexVpThreshold VP that wins only together with holding
     *                      {@code holdHex} (a victory-all conjunct), or NaN.
     *                      Deliberately separate from {@code vpThreshold}:
     *                      folding a conditional threshold into the plain
     *                      one told the AI the VP race was already won
     *                      while the required hex was still enemy-held
     *                      (diagnosed on Poltava 2026-12-15: "needs 0.0 in
     *                      11 turns" at 4 VP without the camp centre)
     */
    public record SideAnalysis(
            Side side,
            Archetype archetype,
            Set<Archetype> tags,
            TimeoutPolarity timeout,
            double vpThreshold,
            double vpNow,
            double vpNeeded,
            double vpPool,
            double paceRequired,
            double paceDelta,
            double progress,
            int turnsRemaining,
            double timeFraction,
            String protectedLeader,
            String huntLeader,
            int escapeQuota,
            UnitType escapeType,
            List<Hex> exitHexes,
            Hex holdHex,
            Side annihilateSide,
            boolean hasVictoryPath,
            boolean winPathAlive,
            double expectedCapPerTurn,
            double desperation,
            double holdHexVpThreshold) {

        public boolean hasVpThreshold() { return !Double.isNaN(vpThreshold); }

        public boolean isAttackerLike() {
            return archetype == Archetype.ATTACKER || archetype == Archetype.MUTUAL
                    || archetype == Archetype.ESCAPE || archetype == Archetype.LEADER_HUNT
                    || archetype == Archetype.ANNIHILATION;
        }

        public boolean isDefenderLike() {
            return archetype == Archetype.DEFENDER || archetype == Archetype.DELAY;
        }
    }

    public static SideAnalysis analyse(GameState state, Side side) {
        ScenarioDef scenario = state.scenario();
        Side opponent = scenario.otherSide(side);

        // --- victory conditions for this side (all groups) ---
        // VP thresholds are resolved group by group below: groups are
        // OR-ed and victory-all conjuncts are real, so the lowest VP
        // number anywhere is not necessarily a way to win.
        String protectedLeader = null, huntLeader = null;
        int escapeQuota = 0;
        UnitType escapeType = null;
        Hex holdHex = null;
        Side annihilateSide = null;
        boolean hasVictoryPath = false;
        for (ScenarioDef.VictoryGroup group : scenario.victoryGroups()) {
            if (!group.side().equals(side) || group.conditions().isEmpty()) continue;
            hasVictoryPath = true;
            for (ScenarioDef.VictoryCondition c : group.conditions()) {
                if (c instanceof ScenarioDef.VictoryCondition.LeaderAlive v) {
                    protectedLeader = v.leaderName();
                } else if (c instanceof ScenarioDef.VictoryCondition.EliminateLeader v) {
                    huntLeader = v.leaderName();
                } else if (c instanceof ScenarioDef.VictoryCondition.EscapedAtLeast v) {
                    escapeQuota = v.count();
                    escapeType = v.includingType();
                } else if (c instanceof ScenarioDef.VictoryCondition.HoldHex v) {
                    holdHex = v.hex();
                } else if (c instanceof ScenarioDef.VictoryCondition.EliminateAllUnits v) {
                    annihilateSide = v.side();
                }
            }
        }
        VpPaths vpPaths = vpPaths(state, side);
        double vpThreshold = vpPaths.effective();
        double holdHexVpThreshold = vpPaths.holdHexVp();
        // If the enemy wins by eliminating one of my leaders, protecting
        // him is my objective even without a leader-alive conjunct
        // (one side hunts a leader, the other protects him).
        if (protectedLeader == null) {
            for (ScenarioDef.VictoryGroup group : scenario.victoryGroups()) {
                if (!group.side().equals(opponent)) continue;
                for (ScenarioDef.VictoryCondition c : group.conditions()) {
                    if (c instanceof ScenarioDef.VictoryCondition.EliminateLeader v
                            && state.leaders().stream().anyMatch(l ->
                                    l.name().equals(v.leaderName())
                                            && l.side().equals(side))) {
                        protectedLeader = v.leaderName();
                    }
                }
            }
        }
        // Hunting the enemy's protected leader also denies their win.
        if (huntLeader == null) {
            for (ScenarioDef.VictoryGroup group : scenario.victoryGroups()) {
                if (!group.side().equals(opponent)) continue;
                for (ScenarioDef.VictoryCondition c : group.conditions()) {
                    if (c instanceof ScenarioDef.VictoryCondition.LeaderAlive v) {
                        huntLeader = v.leaderName();
                    }
                }
            }
        }
        // Timeout-if-leader-alive also makes that leader a protect objective.
        TimeoutPolarity timeout;
        ScenarioDef.TimeoutOutcome t = scenario.timeout();
        if (t instanceof ScenarioDef.TimeoutOutcome.BothLose) {
            timeout = TimeoutPolarity.BOTH_LOSE;
        } else if (t instanceof ScenarioDef.TimeoutOutcome.Draw) {
            timeout = TimeoutPolarity.DRAW;
        } else if (t instanceof ScenarioDef.TimeoutOutcome.SideWins s) {
            timeout = s.side().equals(side) ? TimeoutPolarity.ME : TimeoutPolarity.OPPONENT;
        } else if (t instanceof ScenarioDef.TimeoutOutcome.SideWinsIfLeaderAlive s) {
            if (s.side().equals(side)) {
                timeout = TimeoutPolarity.ME_IF_LEADER_ALIVE;
                if (protectedLeader == null) protectedLeader = s.leaderName();
            } else {
                timeout = TimeoutPolarity.OPPONENT;
                if (huntLeader == null) huntLeader = s.leaderName();
            }
        } else {
            timeout = TimeoutPolarity.DRAW;
        }

        // --- VP numbers ---
        double vpNow = state.totalVp(side);
        double vpNeeded = Double.isNaN(vpThreshold) ? 0
                : Math.max(0, vpThreshold - vpNow);
        double vpPool = 0;
        for (Unit u : state.units()) {
            if (u.alive() && u.side().equals(opponent)) vpPool += u.vp();
        }
        for (Leader l : state.leaders()) {
            if (l.alive() && l.side().equals(opponent)) vpPool += l.vpValue();
        }
        for (BaggageTrain b : state.baggage()) {
            if (b.alive() && b.side().equals(opponent)) vpPool += b.vp();
        }
        // Conditional hex VP not currently held (held part is inside vpNow).
        double heldConditional = vpNow - state.vpFromEliminations(side);
        double conditionalTotal = scenario.vpHexes().values().stream()
                .mapToDouble(Double::doubleValue).sum();
        for (ScenarioDef.VpHexGroup g : scenario.vpHexGroups()) {
            if (g.side().equals(side)) {
                long hexes = scenario.terrain().values().stream()
                        .filter(p -> p.type() == g.terrain()).count();
                conditionalTotal += (hexes / g.per()) * g.vp();
            }
        }
        vpPool += Math.max(0, conditionalTotal - heldConditional);

        int turnsRemaining = Math.max(1, scenario.turns() - state.turn() + 1);
        double timeFraction = Math.min(1.0,
                (double) (state.turn() - 1) / Math.max(1, scenario.turns()));
        double paceRequired = vpNeeded <= 0 ? 0 : vpNeeded / turnsRemaining;
        double paceDelta = Double.isNaN(vpThreshold) ? 0
                : vpNow - vpThreshold * timeFraction;

        final UnitType escapeTypeFinal = escapeType;
        final Side annihilateFinal = annihilateSide;
        // --- progress along the primary path ---
        double progress;
        if (escapeQuota > 0) {
            List<Unit> escaped = state.escapedUnits(side);
            double quotaPart = Math.min(1.0, (double) escaped.size() / escapeQuota);
            boolean typeOk = escapeType == null
                    || escaped.stream().anyMatch(u -> u.type() == escapeTypeFinal);
            double vpPart = Double.isNaN(vpThreshold) || vpThreshold <= 0 ? 1
                    : Math.min(1.0, vpNow / vpThreshold);
            progress = 0.5 * quotaPart * (typeOk ? 1 : 0.7) + 0.5 * vpPart;
        } else if (!Double.isNaN(vpThreshold) && vpThreshold > 0) {
            progress = Math.min(1.0, vpNow / vpThreshold);
        } else if (annihilateSide != null) {
            long total = state.units().stream()
                    .filter(u -> u.side().equals(annihilateFinal)).count();
            long dead = state.units().stream()
                    .filter(u -> u.side().equals(annihilateFinal) && u.eliminated()).count();
            progress = total == 0 ? 1 : (double) dead / total;
        } else {
            progress = timeFraction; // delay: surviving is progress
        }

        // --- is the primary path still alive? ---
        boolean winPathAlive = true;
        if (!Double.isNaN(vpThreshold) && vpNeeded > vpPool + 1e-9
                && escapeQuota == 0 && holdHex == null) {
            winPathAlive = false;
        }
        if (protectedLeader != null && !leaderAlive(state, protectedLeader)
                && timeout != TimeoutPolarity.ME) {
            // The AND-group is unmeetable; only a timeout/other branch remains.
            // (When timeout is plain ME the VP path is a bonus, not the plan.)
            if (escapeQuota > 0 || !Double.isNaN(vpThreshold)) winPathAlive = false;
        }
        if (escapeQuota > 0) {
            long canStillEscape = state.units().stream()
                    .filter(u -> u.alive() && u.side().equals(side)).count()
                    + state.escapedUnits(side).size();
            boolean typePossible = escapeType == null
                    || state.units().stream().anyMatch(u -> u.side().equals(side)
                            && u.type() == escapeTypeFinal && !u.eliminated());
            if (canStillEscape < escapeQuota || !typePossible) winPathAlive = false;
        }

        double expectedCap = expectedCapPerTurn(state, side);
        double opponentCap = expectedCapPerTurn(state, opponent);

        // --- archetype classification (plan section 4.3) ---
        Set<Archetype> tags = EnumSet.noneOf(Archetype.class);
        if (protectedLeader != null) tags.add(Archetype.LEADER_PROTECT);
        if (huntLeader != null) tags.add(Archetype.LEADER_HUNT);
        if (escapeQuota > 0) tags.add(Archetype.ESCAPE);
        if (holdHex != null || !scenario.vpHexes().isEmpty()
                || scenario.vpHexGroups().stream().anyMatch(g -> g.side().equals(side))) {
            tags.add(Archetype.HOLD_HEXES);
        }
        if (annihilateSide != null) tags.add(Archetype.ANNIHILATION);

        Archetype archetype;
        if (escapeQuota > 0) {
            archetype = Archetype.ESCAPE;
        } else if (!hasVictoryPath) {
            archetype = Archetype.DELAY; // pure clock defence
        } else if (Double.isNaN(vpThreshold) && huntLeader != null) {
            archetype = Archetype.LEADER_HUNT;
        } else if (Double.isNaN(vpThreshold) && annihilateSide != null) {
            archetype = Archetype.ANNIHILATION;
        } else if (timeout == TimeoutPolarity.BOTH_LOSE) {
            archetype = Archetype.MUTUAL;
        } else if (timeout == TimeoutPolarity.ME
                || timeout == TimeoutPolarity.ME_IF_LEADER_ALIVE) {
            archetype = Archetype.DEFENDER;
            tags.add(Archetype.ATTACKER); // VP threshold still a live bonus path
        } else if (timeout == TimeoutPolarity.DRAW) {
            // The CAP-richer side must make the running; the other delays
            // for the draw (attacker vs delayer).
            archetype = expectedCap > opponentCap + 0.5
                    ? Archetype.ATTACKER : Archetype.DEFENDER;
        } else {
            archetype = Archetype.ATTACKER;
        }
        tags.add(archetype);

        // --- desperation: projected to lose on the clock -> seek variance ---
        double desperation = 0;
        boolean clockLoses = timeout == TimeoutPolarity.OPPONENT
                || timeout == TimeoutPolarity.BOTH_LOSE
                || timeout == TimeoutPolarity.DRAW
                || (timeout == TimeoutPolarity.ME_IF_LEADER_ALIVE
                        && protectedLeader != null && !leaderAlive(state, protectedLeader));
        if (clockLoses && vpNeeded > 0) {
            // Sustainable scoring rate estimate: threshold over the whole
            // game, with headroom. Needing much more than that late = gamble.
            double sustainable = Double.isNaN(vpThreshold) ? 0.25
                    : Math.max(0.15, vpThreshold / Math.max(1, scenario.turns()));
            double pressure = paceRequired / sustainable; // 1 = on pace
            desperation = clamp01((pressure - 1.0) / 1.5)
                    * (0.35 + 0.65 * timeFraction);
            if (timeout == TimeoutPolarity.DRAW) desperation *= 0.65;
            if (turnsRemaining <= 3 && vpNeeded > 0) {
                desperation = Math.max(desperation,
                        timeout == TimeoutPolarity.DRAW ? 0.5 : 0.75);
            }
        }
        if (!winPathAlive && clockLoses) desperation = Math.max(desperation, 0.5);
        if (clockLoses) {
            desperation = Math.max(desperation, holdHexPressure(state, side,
                    holdHex, holdHexVpThreshold, vpNow, timeFraction));
        }

        return new SideAnalysis(side, archetype, Set.copyOf(tags), timeout,
                vpThreshold, vpNow, vpNeeded, vpPool, paceRequired, paceDelta,
                progress, turnsRemaining, timeFraction, protectedLeader, huntLeader,
                escapeQuota, escapeType, scenario.exitHexesFor(side), holdHex,
                annihilateSide, hasVictoryPath, winPathAlive, expectedCap,
                desperation, holdHexVpThreshold);
    }

    /**
     * Cheap refresh of the pace numbers of an existing analysis against the
     * live state (VP, turns, desperation), keeping archetype/pool/objectives
     * from plan time. The evaluator calls this instead of full re-analysis.
     */
    public static SideAnalysis refreshLight(SideAnalysis a, GameState state) {
        double vpNow = state.totalVp(a.side());
        int turnsRemaining = Math.max(1,
                state.scenario().turns() - state.turn() + 1);
        // The effective threshold can change inside a simulation: taking
        // a required hex makes its conditional VP threshold the live one,
        // losing it again restores the standalone threshold. Victory
        // groups are few, so resolving them here stays cheap.
        VpPaths paths = vpPaths(state, a.side());
        double vpThreshold = paths.effective();
        if (vpNow == a.vpNow() && turnsRemaining == a.turnsRemaining()
                && Double.compare(vpThreshold, a.vpThreshold()) == 0) return a;
        boolean hasThreshold = !Double.isNaN(vpThreshold);
        double vpNeeded = hasThreshold ? Math.max(0, vpThreshold - vpNow) : 0;
        double timeFraction = Math.min(1.0, (double) (state.turn() - 1)
                / Math.max(1, state.scenario().turns()));
        double paceRequired = vpNeeded <= 0 ? 0 : vpNeeded / turnsRemaining;
        double paceDelta = hasThreshold
                ? vpNow - vpThreshold * timeFraction : 0;
        double progress = hasThreshold && vpThreshold > 0
                ? Math.min(1.0, vpNow / vpThreshold) : a.progress();
        double desperation = a.desperation();
        boolean clockLoses = a.timeout() == TimeoutPolarity.OPPONENT
                || a.timeout() == TimeoutPolarity.BOTH_LOSE
                || a.timeout() == TimeoutPolarity.DRAW;
        if (clockLoses && vpNeeded > 0) {
            double sustainable = hasThreshold
                    ? Math.max(0.15, vpThreshold
                            / Math.max(1, state.scenario().turns())) : 0.25;
            desperation = clamp01((paceRequired / sustainable - 1.0) / 1.5)
                    * (0.35 + 0.65 * timeFraction);
            if (a.timeout() == TimeoutPolarity.DRAW) desperation *= 0.65;
            if (turnsRemaining <= 3) {
                desperation = Math.max(desperation,
                        a.timeout() == TimeoutPolarity.DRAW ? 0.5 : 0.75);
            }
        } else if (vpNeeded <= 0) {
            desperation = 0;
        }
        if (clockLoses) {
            desperation = Math.max(desperation, holdHexPressure(state, a.side(),
                    a.holdHex(), paths.holdHexVp(), vpNow, timeFraction));
        }
        return new SideAnalysis(a.side(), a.archetype(), a.tags(), a.timeout(),
                vpThreshold, vpNow, vpNeeded,
                Math.max(0, a.vpPool() - Math.max(0, vpNow - a.vpNow())),
                paceRequired, paceDelta, progress, turnsRemaining, timeFraction,
                a.protectedLeader(), a.huntLeader(), a.escapeQuota(),
                a.escapeType(), a.exitHexes(), a.holdHex(), a.annihilateSide(),
                a.hasVictoryPath(), a.winPathAlive(), a.expectedCapPerTurn(),
                desperation, paths.holdHexVp());
    }

    /** VP thresholds resolved from the victory groups as they stand now. */
    private record VpPaths(double effective, double holdHexVp) {}

    /**
     * Groups are OR-ed; within a victory-all group every condition must
     * hold at once. A VP condition therefore wins on its own only in a
     * plain group or when its conjuncts already hold (a surviving leader,
     * a hex already taken). The VP number of a hold-hex conjunct is kept
     * apart so the evaluator can price marching on that hex; it never
     * lowers the standalone threshold while the hex is enemy-held.
     */
    private static VpPaths vpPaths(GameState state, Side side) {
        double standalone = Double.NaN, anyVp = Double.NaN, holdHexVp = Double.NaN;
        for (ScenarioDef.VictoryGroup group : state.scenario().victoryGroups()) {
            if (!group.side().equals(side)) continue;
            boolean conjunctsHold = !group.all() || group.conditions().stream()
                    .filter(c -> !(c instanceof ScenarioDef.VictoryCondition.VpAtLeast))
                    .allMatch(c -> conditionMet(state, side, c));
            boolean hasHoldHex = group.conditions().stream().anyMatch(
                    c -> c instanceof ScenarioDef.VictoryCondition.HoldHex);
            for (ScenarioDef.VictoryCondition c : group.conditions()) {
                if (c instanceof ScenarioDef.VictoryCondition.VpAtLeast v) {
                    anyVp = Double.isNaN(anyVp) ? v.vp() : Math.min(anyVp, v.vp());
                    if (conjunctsHold) {
                        standalone = Double.isNaN(standalone) ? v.vp()
                                : Math.min(standalone, v.vp());
                    }
                    if (group.all() && hasHoldHex) {
                        holdHexVp = Double.isNaN(holdHexVp) ? v.vp()
                                : Math.min(holdHexVp, v.vp());
                    }
                }
            }
        }
        return new VpPaths(Double.isNaN(standalone) ? anyVp : standalone, holdHexVp);
    }

    /** True when a living unit of the side stands on the hex. */
    public static boolean holdsHex(GameState state, Side side, Hex hex) {
        return hex != null && state.aliveUnitsAt(hex).stream()
                .anyMatch(u -> u.side().equals(side));
    }

    /**
     * Clock pressure from a required hex that is still not held. It grows
     * with the VP half of the conjunct and with time: a side that already
     * has the VP but not the hex is losing on the clock however good its
     * VP pace looks, so it must spend CAP and accept variance now.
     */
    private static double holdHexPressure(GameState state, Side side, Hex holdHex,
                                          double holdHexVp, double vpNow,
                                          double timeFraction) {
        if (holdHex == null || Double.isNaN(holdHexVp) || holdHexVp <= 0
                || holdsHex(state, side, holdHex)) return 0;
        double vpPart = clamp01(vpNow / holdHexVp);
        return (0.25 + 0.75 * vpPart) * (0.30 + 0.70 * timeFraction);
    }

    public static boolean leaderAlive(GameState state, String name) {
        return state.leaders().stream()
                .anyMatch(l -> l.name().equals(name) && l.alive());
    }

    /** Base CAP (schedule-aware, leader losses included) + expected roll. */
    public static double expectedCapPerTurn(GameState state, Side side) {
        return state.baseCap(side) + Engine.expectedCapBonus();
    }

    /** True when the side currently satisfies one of its victory groups. */
    public static boolean victoryGroupMet(GameState state, Side side) {
        for (ScenarioDef.VictoryGroup group : state.scenario().victoryGroups()) {
            if (!group.side().equals(side) || group.conditions().isEmpty()) continue;
            boolean met = group.all()
                    ? group.conditions().stream().allMatch(c -> conditionMet(state, side, c))
                    : group.conditions().stream().anyMatch(c -> conditionMet(state, side, c));
            if (met) return true;
        }
        return false;
    }

    private static boolean conditionMet(GameState state, Side side,
                                        ScenarioDef.VictoryCondition c) {
        if (c instanceof ScenarioDef.VictoryCondition.VpAtLeast v) {
            return state.totalVp(side) >= v.vp();
        }
        if (c instanceof ScenarioDef.VictoryCondition.EliminateAllUnits v) {
            return state.units().stream().filter(u -> u.side().equals(v.side()))
                    .allMatch(Unit::eliminated);
        }
        if (c instanceof ScenarioDef.VictoryCondition.EliminateLeader v) {
            return state.leaders().stream()
                    .anyMatch(l -> l.name().equals(v.leaderName()) && l.eliminated());
        }
        if (c instanceof ScenarioDef.VictoryCondition.LeaderAlive v) {
            return leaderAlive(state, v.leaderName());
        }
        if (c instanceof ScenarioDef.VictoryCondition.HoldHex v) {
            return state.aliveUnitsAt(v.hex()).stream()
                    .anyMatch(u -> u.side().equals(side));
        }
        if (c instanceof ScenarioDef.VictoryCondition.EscapedAtLeast v) {
            List<Unit> escaped = state.escapedUnits(side);
            return escaped.size() >= v.count()
                    && (v.includingType() == null
                            || escaped.stream().anyMatch(u -> u.type() == v.includingType()));
        }
        return false;
    }

    static double clamp01(double v) { return Math.max(0, Math.min(1, v)); }
}
