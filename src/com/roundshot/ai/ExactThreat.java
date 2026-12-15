package com.roundshot.ai;

import com.roundshot.core.CombatKind;
import com.roundshot.core.Engine;
import com.roundshot.core.GameState;
import com.roundshot.core.Hex;
import com.roundshot.core.Reaction;
import com.roundshot.core.SeededRng;
import com.roundshot.core.Side;
import com.roundshot.core.Unit;
import com.roundshot.core.UnitType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Legal next-turn threat: what one side could actually do to the other if
 * a turn of its own started in this position, in evaluator units. This is
 * the bounded replacement for the Evaluator's distance-based exposure
 * proxy, built after a diagnostic on sampled AI games showed the proxy
 * correlating only r=0.32 with the expected damage of the attacks the
 * enemy then chose (35% of proxy hexes had no legal threat at all), while
 * the capped CAP-greedy below reached r=0.79 at a stable 1.35x
 * overestimate. See docs/AI_RESULTS.md for the latency gate and the
 * benchmarks; the term is off by default ({@code exactThreat} in
 * {@link AiWeights}).
 *
 * <p>Definition:
 * <ul>
 * <li>Attacks: {@link Engine#combatOptions} -- Fire, Close Combat and
 * Charge validated by the engine's own rules for an arbitrary side and an
 * assumed CAP pool (expected CAP per turn plus stored CAP). Skirmish is
 * omitted (about 3.5% of sampled threat damage).</li>
 * <li>Dice: {@code previewCombatFrom}, so chart cell, MP, elite, terrain
 * including entrenchment hexsides, traits and blue-cell caps are the
 * engine's, not a reimplementation.</li>
 * <li>Reactions: a defender that would withdraw before combat is present
 * only with the complementary probability, from {@code previewReaction}
 * and a legal {@code automaticRetreatDestination}; presence subsets of
 * the hex are enumerated. Shaken/stand/firm do not change attack dice.</li>
 * <li>Allocation: engine order (highest MP first, ties to the least
 * valuable unit, then id), range-3 fire cannot reduce below 1 MP, EL/SK
 * survive 0 MP on 1-2 of a D6 and can be hit again.</li>
 * <li>Damage: material loss at the evaluator's material weight plus the
 * linear VP term (0.45 per VP at the pace weight) for eliminations. The
 * convex progress, pace, cohesion and position side effects of a loss are
 * excluded, as they were from the proxy.</li>
 * <li>Aggregation: CAP-greedy by marginal damage per CAP, one action per
 * unit, with a per-hex ceiling -- cumulative expected damage to a hex can
 * never exceed everything in it, and selection re-prices marginal damage
 * after every pick, so a 1 MP unit cannot be killed seven times and one
 * CAP pool is never spent twice.</li>
 * </ul>
 *
 * <p>Excluded, so an upper bound as a turn forecast and exact only for the
 * attack pool: defensive fire / ambush / countercharge hurting the
 * attacker first, fire re-aim after a withdraw, leader casualties,
 * retreat/advance position value, CAP reduction, attacks opened by earlier
 * moves or retreats in the same turn, baggage, and the exact MP
 * distribution between several attacks on one hex (the ceiling is the
 * approximation). The weight that multiplies this term is therefore
 * expected to sit below 1.
 */
public final class ExactThreat {
    private ExactThreat() {}

    /** One priced attack; in a {@link Result} the damage is the marginal
     *  damage the greedy credited it with, after the hex ceiling. */
    public record Attack(int unitId, CombatKind kind, Hex fromHex, Hex targetHex,
                         int capCost, double damage) {}

    /** Total threat and the attacks the capped greedy chose, in pick order. */
    public record Result(double total, List<Attack> chosen, int optionsPriced) {}

    /** Threat of {@code attacker}'s hypothetical next turn: expected CAP
     *  per turn plus whatever it has stored. */
    public static double threat(GameState state, Side attacker, AiWeights w) {
        return analyse(state, attacker,
                WinModel.expectedCapPerTurn(state, attacker)
                        + state.capStored(attacker), w).total();
    }

    public static Result analyse(GameState state, Side attacker, double assumedCap,
                                 AiWeights w) {
        // Query engine only: previews and enumeration roll no dice.
        Engine engine = new Engine(state, new SeededRng(0));
        List<Engine.CombatOption> options = engine.combatOptions(attacker, assumedCap);
        if (options.isEmpty()) return new Result(0, List.of(), 0);

        Map<Hex, List<Unit>> defendersByHex = new HashMap<>();
        for (Unit u : state.units()) {
            if (u.alive() && !u.side().equals(attacker)) {
                defendersByHex.computeIfAbsent(u.hex(), k -> new ArrayList<>()).add(u);
            }
        }
        Map<Hex, Double> ceiling = new HashMap<>();
        defendersByHex.forEach((hex, us) -> {
            double sum = 0;
            for (Unit u : us) sum += w.material() * Evaluator.unitValue(u) + vpValue(u, w);
            ceiling.put(hex, sum);
        });

        List<Attack> priced = new ArrayList<>(options.size());
        Map<Long, Boolean> canWithdraw = new HashMap<>();
        for (Engine.CombatOption option : options) {
            Attack attack = price(engine, option,
                    defendersByHex.getOrDefault(option.targetHex(), List.of()),
                    canWithdraw, w);
            if (attack != null && attack.damage() > 0) priced.add(attack);
        }
        return greedyCapped(priced, assumedCap, ceiling, options.size());
    }

    private static double vpValue(Unit u, AiWeights w) {
        return 0.45 * w.pace() * u.vp();
    }

    /**
     * CAP-greedy with a per-hex ceiling and marginal re-pricing after every
     * pick. Deterministic: exact score ties go to the larger marginal
     * damage, then to the earlier option in engine enumeration order.
     */
    private static Result greedyCapped(List<Attack> attacks, double cap,
                                       Map<Hex, Double> ceiling, int optionsPriced) {
        List<Attack> chosen = new ArrayList<>();
        java.util.Set<Integer> used = new java.util.HashSet<>();
        Map<Hex, Double> assigned = new HashMap<>();
        double left = cap, total = 0;
        while (true) {
            Attack best = null;
            double bestMarginal = 0, bestScore = 0;
            for (Attack a : attacks) {
                if (used.contains(a.unitId()) || a.capCost() > left) continue;
                double room = ceiling.getOrDefault(a.targetHex(), 0.0)
                        - assigned.getOrDefault(a.targetHex(), 0.0);
                double marginal = Math.min(a.damage(), Math.max(0, room));
                if (marginal <= 0.001) continue;
                double score = marginal / Math.max(1, a.capCost());
                if (score > bestScore || (score == bestScore && marginal > bestMarginal)) {
                    bestScore = score;
                    bestMarginal = marginal;
                    best = a;
                }
            }
            if (best == null) break;
            chosen.add(new Attack(best.unitId(), best.kind(), best.fromHex(),
                    best.targetHex(), best.capCost(), bestMarginal));
            used.add(best.unitId());
            left -= best.capCost();
            total += bestMarginal;
            assigned.merge(best.targetHex(), bestMarginal, Double::sum);
        }
        return new Result(total, List.copyOf(chosen), optionsPriced);
    }

    /** Expected damage of one option, or null when it cannot be priced
     *  (blank chart cell, unknown chart/trait value, nobody home). */
    private static Attack price(Engine engine, Engine.CombatOption option,
                                List<Unit> defenders,
                                Map<Long, Boolean> canWithdraw, AiWeights w) {
        if (defenders.isEmpty()) return null;
        Engine.CombatPreview preview;
        try {
            preview = engine.previewCombatFrom(option.unitId(), option.kind(),
                    option.fromHex(), option.targetHex());
        } catch (RuntimeException e) {
            return null;
        }
        if (preview.diceCount() <= 0) return null;
        Reaction.Kind reactionKind = option.kind() == CombatKind.CLOSE
                ? Reaction.Kind.CLOSE
                : option.kind() == CombatKind.CHARGE
                        ? Reaction.Kind.CHARGE : Reaction.Kind.FIRE;
        int n = defenders.size();
        double[] presentP = new double[n];
        for (int i = 0; i < n; i++) {
            Unit d = defenders.get(i);
            double withdraw = 0;
            // Under fire only SK/HU/DR roll at all (Reaction), so a CV
            // defender is simply present; every other case asks the engine.
            if (Reaction.withdrawsBeforeCombat(d.type())
                    && !(reactionKind == Reaction.Kind.FIRE && d.type() == UnitType.CV)) {
                double giveWay = engine.previewReaction(d.id(), option.unitId(),
                        reactionKind, option.fromHex()).giveWayProbability();
                if (giveWay > 0) {
                    long key = ((long) d.id() << 32)
                            ^ ((option.fromHex().q() & 0xffffL) << 16)
                            ^ (option.fromHex().r() & 0xffffL);
                    Boolean can = canWithdraw.get(key);
                    if (can == null) {
                        can = engine.automaticRetreatDestination(d.id(),
                                option.fromHex()) != null;
                        canWithdraw.put(key, can);
                    }
                    if (can) withdraw = giveWay;
                }
            }
            presentP[i] = 1 - withdraw;
        }
        boolean longRange = option.kind().isFire() && option.kind().fireRange() >= 3;
        double[] dist = hitDistribution(preview.diceCount(),
                preview.hitChancePerDie());
        double damage = 0;
        for (int mask = 0; mask < (1 << n); mask++) {
            double p = 1;
            List<Unit> present = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                if ((mask & (1 << i)) != 0) {
                    p *= presentP[i];
                    present.add(defenders.get(i));
                } else {
                    p *= 1 - presentP[i];
                }
            }
            if (p <= 0 || present.isEmpty()) continue;
            int[] mp = new int[present.size()];
            for (int i = 0; i < mp.length; i++) mp[i] = present.get(i).mp();
            for (int k = 1; k < dist.length; k++) {
                if (dist[k] > 0) {
                    damage += p * dist[k] * damageOfHits(present, mp, k, longRange, w);
                }
            }
        }
        return new Attack(option.unitId(), option.kind(), option.fromHex(),
                option.targetHex(), option.capCost(), damage);
    }

    private static double[] hitDistribution(int dice, double p) {
        double[] out = new double[dice + 1];
        for (int k = 0; k <= dice; k++) {
            double binomial = 1;
            for (int i = 1; i <= k; i++) binomial = binomial * (dice - k + i) / i;
            out[k] = binomial * Math.pow(p, k) * Math.pow(1 - p, dice - k);
        }
        return out;
    }

    /** Engine hit-allocation value (Engine.unitValue): VP, quality, MP. */
    private static double engineRank(Unit u, int mp) {
        int rank = switch (u.type()) {
            case EL -> 60; case CV -> 50; case LI -> 45; case AR -> 40;
            case DR -> 35; case SK -> 25; case HU -> 20; case GR -> 15;
        };
        return u.vp() * 100 + rank + mp * 2;
    }

    /** Expected evaluator damage of {@code hits} hits into the present units,
     *  allocated exactly as the engine allocates them. */
    static double damageOfHits(List<Unit> units, int[] mp, int hits,
                               boolean longRange, AiWeights w) {
        if (hits == 0) return 0;
        int maxMp = 0;
        for (int m : mp) maxMp = Math.max(maxMp, m);
        if (maxMp <= 0 || (longRange && maxMp <= 1)) return 0;
        int chosen = -1;
        for (int i = 0; i < units.size(); i++) {
            if (mp[i] != maxMp) continue;
            if (chosen < 0
                    || engineRank(units.get(i), mp[i]) < engineRank(units.get(chosen), mp[chosen])
                    || (engineRank(units.get(i), mp[i]) == engineRank(units.get(chosen), mp[chosen])
                            && units.get(i).id() < units.get(chosen).id())) {
                chosen = i;
            }
        }
        Unit u = units.get(chosen);
        double before = w.material() * Evaluator.unitValueAtMp(u, mp[chosen]);
        if (mp[chosen] - 1 > 0) {
            int[] next = mp.clone();
            next[chosen]--;
            return before - w.material() * Evaluator.unitValueAtMp(u, next[chosen])
                    + damageOfHits(units, next, hits - 1, longRange, w);
        }
        // Hit to 0 MP: EL/SK survive on 1-2 of a D6, back to 1 MP.
        double surviveP = (u.type() == UnitType.EL || u.type() == UnitType.SK)
                ? 2.0 / 6 : 0;
        int[] dead = mp.clone();
        dead[chosen] = 0;
        double deadDamage = before + vpValue(u, w)
                + damageOfHits(units, dead, hits - 1, longRange, w);
        if (surviveP == 0) return deadDamage;
        int[] alive = mp.clone();
        alive[chosen] = 1;
        double aliveDamage = before - w.material() * Evaluator.unitValueAtMp(u, 1)
                + damageOfHits(units, alive, hits - 1, longRange, w);
        return surviveP * aliveDamage + (1 - surviveP) * deadDamage;
    }
}
