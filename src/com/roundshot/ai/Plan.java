package com.roundshot.ai;

import com.roundshot.core.BaggageTrain;
import com.roundshot.core.Command;
import com.roundshot.core.GameState;
import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Leader;
import com.roundshot.core.Side;
import com.roundshot.core.Unit;
import com.roundshot.core.UnitClass;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The multi-turn intent (docs/AI_PLAN.md section 6): archetype and pace from
 * the {@link WinModel}, a main-effort sector (or defensive line), unit
 * roles, objectives as scoring biases, and the CAP shadow price lambda that
 * budgets the scarce CAP pool. Rebuilt at turn boundaries and on major
 * events; between revisions only candidate scores update.
 */
public record Plan(
        Side side,
        WinModel.SideAnalysis analysis,
        WinModel.SideAnalysis opponentAnalysis,
        List<Objective> objectives,
        Map<Integer, Role> unitRoles,
        Hex mainEffortHex,
        Set<Hex> mainEffortHexes,
        Set<Integer> targetUnitIds,
        Set<Hex> keyHexes,
        Set<Hex> avoidHexes,
        String phaseLabel,
        double lambda,
        double aggression,
        boolean generic,
        int createdTurn,
        String oneLiner) {

    public enum Role { MAIN_EFFORT, SUPPORT, SCREEN, RESERVE, ESCORT, GARRISON, EXPENDABLE }

    public sealed interface Objective {
        record DestroyUnits(Set<Integer> targetUnitIds, Hex sector) implements Objective {}
        record HuntLeader(String leaderName) implements Objective {}
        record ProtectLeader(String leaderName) implements Objective {}
        record HoldHexes(Set<Hex> hexes) implements Objective {}
        record EscapeQuota(Hex exitHex, int count) implements Objective {}
        record DelayUntil(int turn) implements Objective {}
        record PreserveForce() implements Objective {}
        record CaptureBaggage(int baggageId, Hex hex) implements Objective {}
        record DenyHexes(Set<Hex> hexes) implements Objective {}
    }

    /** Distance to the nearest main-effort hex (dual thrusts supported). */
    public int distanceToMainEffort(Hex hex) {
        if (mainEffortHexes == null || mainEffortHexes.isEmpty()) {
            return mainEffortHex == null ? 99 : HexGrid.distance(hex, mainEffortHex);
        }
        return mainEffortHexes.stream().mapToInt(h -> HexGrid.distance(hex, h)).min().orElse(99);
    }

    /**
     * Score penalty for attacking a plan avoid-hex. Avoid used to price
     * only occupying the hex, so a plan that said "march past the
     * redoubts" still spent some 27 CAP a game shooting their 0-VP
     * garrisons (Poltava, measured 2026-12-17: 16 of 36 Swedish attack
     * commands targeted the five redoubts). The material term barely
     * values a 0-VP unit, but reducing the exact-threat term and the
     * enemy position terms still paid more than a march, at a CAP shadow
     * price around 0.05. A bias, not a wall: a decisive blow can pay it.
     */
    public double avoidAttackPenalty(Command command) {
        Hex target = null;
        if (command instanceof Command.Fire c) target = c.targetHex();
        else if (command instanceof Command.CloseCombat c) target = c.targetHex();
        else if (command instanceof Command.Charge c) target = c.targetHex();
        else if (command instanceof Command.Skirmish c) target = c.targetHex();
        return target != null && avoidHexes.contains(target) ? 2.0 : 0.0;
    }

    public Role roleOf(int unitId) {
        return unitRoles.getOrDefault(unitId, Role.RESERVE);
    }

    /** No-plan ablation plan: fixed lambda, no objectives/roles/biases. */
    public static Plan generic(GameState state, Side side, AiWeights weights) {
        WinModel.SideAnalysis a = WinModel.analyse(state, side);
        WinModel.SideAnalysis o = WinModel.analyse(state, state.scenario().otherSide(side));
        return new Plan(side, a, o, List.of(), Map.of(), null, Set.of(), Set.of(), Set.of(),
                Set.of(), null, weights.lambdaBase(), 1.0, true, state.turn(),
                side + " plan: (no-plan greedy baseline)");
    }

    /** Builds a plan from the win model, geography and hints. */
    public static Plan build(GameState state, Side side, AiWeights weights,
                             AiHints.ForSide hints) {
        Side opponent = state.scenario().otherSide(side);
        WinModel.SideAnalysis a = WinModel.analyse(state, side);
        WinModel.SideAnalysis o = WinModel.analyse(state, opponent);

        List<Unit> own = state.units().stream()
                .filter(u -> u.alive() && u.side().equals(side)).toList();
        List<Unit> enemy = state.units().stream()
                .filter(u -> u.alive() && u.side().equals(opponent)).toList();

        // --- main effort sector: enemy VP density + vulnerability, reachable ---
        Hex mainEffort = null;
        Set<Integer> targets = new HashSet<>();
        if (!enemy.isEmpty()) {
            Map<Hex, Double> sectorScore = new HashMap<>();
            for (Unit e : enemy) {
                double vulnerability = 1.25 - 0.55 * ((double) e.mp() / e.startMp());
                double value = e.vp() * vulnerability
                        + (e.mp() == 1 ? 0.35 : 0);
                // Leaders in the hex make it a richer (and riskier) target.
                for (Leader l : state.aliveLeadersAt(e.hex())) {
                    if (l.side().equals(opponent)) value += 0.35 * l.vpValue();
                }
                sectorScore.merge(e.hex(), value, Double::sum);
            }
            double best = -1e9;
            for (Map.Entry<Hex, Double> entry : sectorScore.entrySet()) {
                Hex hex = entry.getKey();
                int reach = own.stream()
                        .mapToInt(u -> HexGrid.distance(u.hex(), hex)).min().orElse(9);
                // Penalise prepared positions and local enemy strength:
                // the main effort should find a weak point, not the
                // strongest entrenched stack.
                double defence = 0;
                if (state.charts().hasTerrain(state.terrainAt(hex))) {
                    var def = state.charts().terrainDef(state.terrainAt(hex));
                    if (def.combatIn() != null) defence += -def.combatIn();
                    if (def.moraleBonus() != null) defence += 0.7 * def.moraleBonus();
                }
                double localStrength = enemy.stream()
                        .filter(e -> HexGrid.distance(e.hex(), hex) <= 1)
                        .mapToDouble(e -> 0.35 * e.mp()).sum();
                double score = entry.getValue()
                        / (1.0 + 0.28 * Math.max(0, reach - 2))
                        / (1.0 + 0.38 * Math.max(0, defence) + 0.22 * localStrength);
                for (Hex hintHex : hints.mainEffortHexes()) {
                    score += 0.55 / (1.0 + HexGrid.distance(hex, hintHex));
                }
                if (hints.avoidHexes().contains(hex)) score -= 1.5;
                if (a.isDefenderLike()) {
                    // Defenders care about the enemy cluster nearest their line.
                    score = entry.getValue() / (1.0 + 0.45 * Math.max(0, reach - 1));
                }
                if (score > best) { best = score; mainEffort = hex; }
            }
            if (mainEffort != null) {
                Hex sector = mainEffort;
                for (Unit e : enemy) {
                    if (HexGrid.distance(e.hex(), sector) <= 2) targets.add(e.id());
                    for (Hex hintHex : hints.mainEffortHexes()) {
                        if (HexGrid.distance(e.hex(), hintHex) <= 2) targets.add(e.id());
                    }
                }
            }
            // Escape plans: the main effort is the exit corridor, not the
            // richest enemy cluster at the wrong end of the board.
            if (a.archetype() == WinModel.Archetype.ESCAPE
                    && !a.exitHexes().isEmpty()) {
                mainEffort = a.exitHexes().get(0);
            }
        }

        // --- key hexes: VP hexes, hold hex, hint hexes, exit hex ---
        Set<Hex> keyHexes = new HashSet<>(hints.keyHexes());
        keyHexes.removeAll(hints.avoidHexes());
        keyHexes.addAll(state.scenario().vpHexes().keySet());
        if (a.holdHex() != null) keyHexes.add(a.holdHex());
        // Town hexes matter where group VP pays for holding them (group VP).
        if (state.scenario().vpHexGroups().stream().anyMatch(g -> g.side().equals(side))) {
            state.scenario().terrain().forEach((hex, placement) -> {
                if (state.scenario().vpHexGroups().stream()
                        .anyMatch(g -> g.side().equals(side) && g.terrain() == placement.type())) {
                    keyHexes.add(hex);
                }
            });
        }

        // --- objectives ---
        List<Objective> objectives = new ArrayList<>();
        String protect = hints.protectLeader() != null ? hints.protectLeader()
                : a.protectedLeader();
        String hunt = hints.targetLeader() != null ? hints.targetLeader() : a.huntLeader();
        if (protect != null && WinModel.leaderAlive(state, protect)) {
            objectives.add(new Objective.ProtectLeader(protect));
        }
        if (a.escapeQuota() > 0 && !a.exitHexes().isEmpty()) {
            objectives.add(new Objective.EscapeQuota(a.exitHexes().get(0), a.escapeQuota()));
        }
        if (hunt != null && WinModel.leaderAlive(state, hunt)
                && (a.tags().contains(WinModel.Archetype.LEADER_HUNT))) {
            objectives.add(new Objective.HuntLeader(hunt));
        }
        if (!keyHexes.isEmpty() && (a.tags().contains(WinModel.Archetype.HOLD_HEXES)
                || a.isDefenderLike())) {
            objectives.add(new Objective.HoldHexes(Set.copyOf(keyHexes)));
        }
        for (BaggageTrain b : state.baggage()) {
            if (b.alive() && b.side().equals(opponent) && a.isAttackerLike()) {
                objectives.add(new Objective.CaptureBaggage(b.id(), b.hex()));
            }
        }
        if (a.archetype() == WinModel.Archetype.DELAY) {
            objectives.add(new Objective.DelayUntil(state.scenario().turns()));
            objectives.add(new Objective.PreserveForce());
            // Interdiction: deny the opponent's exit / hold / VP hexes.
            Set<Hex> deny = new HashSet<>(o.exitHexes());
            if (o.holdHex() != null) deny.add(o.holdHex());
            deny.addAll(state.scenario().vpHexes().keySet());
            if (!deny.isEmpty()) objectives.add(new Objective.DenyHexes(Set.copyOf(deny)));
        }
        if (a.isDefenderLike()) {
            objectives.add(new Objective.PreserveForce());
        }
        if (mainEffort != null && a.isAttackerLike()) {
            objectives.add(new Objective.DestroyUnits(Set.copyOf(targets), mainEffort));
        }

        // --- unit roles ---
        Map<Integer, Role> roles = new HashMap<>();
        Hex exit = a.exitHexes().isEmpty() ? null : a.exitHexes().get(0);
        // Escapers: required type first, then nearest to the exit.
        Set<Integer> escapers = new HashSet<>();
        if (a.escapeQuota() > 0 && exit != null) {
            List<Unit> candidates = new ArrayList<>(own);
            candidates.sort(Comparator
                    .comparingInt((Unit u) -> a.escapeType() != null && u.type() == a.escapeType() ? 0 : 1)
                    .thenComparingInt(u -> HexGrid.distance(u.hex(), exit)));
            int need = a.escapeQuota() - state.escapedUnits(side).size();
            for (int i = 0; i < Math.min(Math.max(need, 0) + 1, candidates.size()); i++) {
                escapers.add(candidates.get(i).id());
            }
        }
        for (Unit u : own) {
            Role role;
            if (escapers.contains(u.id())) {
                role = Role.ESCORT;
            } else if (a.isDefenderLike() && keyHexes.stream()
                    .anyMatch(h -> HexGrid.distance(u.hex(), h) <= 2)) {
                role = Role.GARRISON;
            } else if (u.unitClass() == UnitClass.CANNONS) {
                role = Role.SUPPORT;
            } else if (mainEffort != null
                    && (HexGrid.distance(u.hex(), mainEffort) <= 6
                        || hints.mainEffortHexes().stream()
                            .anyMatch(h -> HexGrid.distance(u.hex(), h) <= 6))
                    && a.isAttackerLike()) {
                role = Role.MAIN_EFFORT;
            } else if (u.unitClass() == UnitClass.HORSEMEN) {
                role = a.isAttackerLike() ? Role.MAIN_EFFORT : Role.SCREEN;
            } else if (u.vp() <= 0.5 && u.mp() == 1) {
                role = Role.EXPENDABLE;
            } else {
                role = a.isDefenderLike() ? Role.SCREEN : Role.RESERVE;
            }
            roles.put(u.id(), role);
        }

        // --- CAP shadow price lambda from pace (plan section 6.3) ---
        double lambda = weights.lambdaBase() * hints.lambdaScale();
        double pacePressure = 1.0;
        if (a.hasVpThreshold() && a.vpNeeded() > 0) {
            double sustainable = Math.max(0.15,
                    a.vpThreshold() / Math.max(1, state.scenario().turns()));
            pacePressure = a.paceRequired() / sustainable;
        }
        pacePressure *= hints.paceScale();
        if (a.isDefenderLike()) {
            // Bank CAP / refuse battle, but not so hard that interdiction
            // and the defender's own VP threshold are starved (screened:
            // x1.45 made delay sides passive).
            lambda *= a.timeout() == WinModel.TimeoutPolarity.DRAW ? 1.02 : 1.18;
            if (o.paceDelta() > 0) lambda *= 0.8; // counterpunch if they run hot
            if (a.hasVpThreshold() && a.vpNeeded() > 0
                    && a.timeout() != WinModel.TimeoutPolarity.ME) lambda *= 0.9;
        } else if (pacePressure > 1.15) {
            lambda *= Math.max(0.38, 1.0 / pacePressure); // behind pace: spend now
        } else if (pacePressure < 0.7 && a.vpNeeded() > 0) {
            lambda *= 1.25; // ahead of pace: protect the lead
        }
        if (a.desperation() > 0.4) lambda *= 1.0 - 0.45 * a.desperation();
        // CAP window: opponent CAP-starved (early turns) -> spend now.
        if (o.expectedCapPerTurn() < a.expectedCapPerTurn() - 1.5) lambda *= 0.8;
        // Aggression hints are real: they price CAP cheaper / dearer.
        lambda *= Math.pow(Math.max(0.5, hints.aggression()), -0.7);
        if (!a.winPathAlive() && a.isDefenderLike()) lambda *= 1.3;
        lambda = Math.max(0.018, Math.min(0.30, lambda));

        double aggression = hints.aggression()
                * (a.isAttackerLike() ? 1.0 : 0.72)
                * (0.8 + 0.45 * a.desperation());

        String oneLiner = oneLiner(state, side, a, mainEffort, protect, hunt, lambda);
        if (hints.activePhaseLabel() != null) {
            oneLiner += " [historical plan: " + hints.activePhaseLabel() + "]";
        }
        // Hint hexes are the distance anchor even when there is only one:
        // requiring two silently demoted a single-hex phase (say, the
        // camp centre) to a small sector-score bias and anchored the
        // march on whatever enemy cluster scored best instead.
        Set<Hex> mainEffortHexes = !hints.mainEffortHexes().isEmpty()
                ? Set.copyOf(hints.mainEffortHexes())
                : (mainEffort == null ? Set.of() : Set.of(mainEffort));
        return new Plan(side, a, o, List.copyOf(objectives), Map.copyOf(roles),
                mainEffort, mainEffortHexes, Set.copyOf(targets), Set.copyOf(keyHexes),
                Set.copyOf(hints.avoidHexes()), hints.activePhaseLabel(), lambda,
                aggression, false, state.turn(), oneLiner);
    }

    private static String oneLiner(GameState state, Side side,
                                   WinModel.SideAnalysis a, Hex mainEffort,
                                   String protect, String hunt, double lambda) {
        StringBuilder sb = new StringBuilder();
        sb.append(side).append(" plan: ").append(switch (a.archetype()) {
            case ATTACKER -> "attack";
            case MUTUAL -> "mutual destruction - must score";
            case DEFENDER -> "delay and deny";
            case DELAY -> "pure delay - survive to the clock";
            case ESCAPE -> "escape quota + score VP";
            case LEADER_HUNT -> "hunt the enemy leader";
            case LEADER_PROTECT -> "protect the leader";
            case HOLD_HEXES -> "seize and hold hexes";
            case ANNIHILATION -> "annihilate";
            case GENERIC -> "generic";
        });
        if (mainEffort != null && a.isAttackerLike()) {
            sb.append(", main effort vs ").append(mainEffort);
        }
        if (a.hasVpThreshold()) {
            sb.append(String.format(", VP %.1f/%.1f, needs %.1f in %d turns (pace %.2f/turn)",
                    a.vpNow(), a.vpThreshold(), a.vpNeeded(), a.turnsRemaining(),
                    a.paceRequired()));
        }
        if (a.holdHex() != null && !Double.isNaN(a.holdHexVpThreshold())) {
            sb.append(String.format(", or hold %s with %.1f VP",
                    a.holdHex(), a.holdHexVpThreshold()));
        }
        if (protect != null) sb.append(", protect ").append(protect.replace('_', ' '));
        if (hunt != null && a.tags().contains(WinModel.Archetype.LEADER_HUNT)) {
            sb.append(", hunt ").append(hunt.replace('_', ' '));
        }
        if (!a.winPathAlive()) sb.append(", primary win path dead - damage limitation");
        if (a.desperation() > 0.4) sb.append(", behind pace: playing to win, accepting risk");
        sb.append(String.format(" [CAP price %.3f]", lambda));
        return sb.toString();
    }
}
