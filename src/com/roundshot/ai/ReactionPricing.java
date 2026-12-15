package com.roundshot.ai;

import com.roundshot.core.CombatKind;
import com.roundshot.core.Engine;
import com.roundshot.core.GameState;
import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Reaction;
import com.roundshot.core.SeededRng;
import com.roundshot.core.Unit;
import com.roundshot.core.UnitClass;

import java.util.List;

/**
 * Exact-reaction combat prescore, shared by the Normal and Hard
 * tacticians. Defender reactions are an engine rule now (see
 * {@link Reaction}): nobody chooses them, so there is no opponent policy
 * to model -- but a candidate attack still has to be priced against the
 * reaction distribution, or pruning would keep the charge that a firm
 * horseman countercharges and drop the one that drives a screen off a
 * VP hex.
 *
 * <p>Where the exact bands are used, and where they are not: candidate
 * pruning and finalist selection use this expectation, computed from
 * Engine.previewReaction / previewCombat -- the same DRM and dice
 * pipelines that will roll the combat, including leaders, terrain, 1 MP
 * and scenario traits, artillery never rolling, and only SK/HU/DR
 * reacting under fire. The candidate's actual score then comes from
 * Monte Carlo simulation through the real engine with common random
 * numbers, which samples reactions, ambush, retreats, displacement and
 * the attacker's own re-aim/advance choices together; adding this
 * expectation to that mean as well would count the reaction twice. The
 * exact prescore instead guarantees the best attacks by expectation
 * reach the full-sample finalist stage, so a lucky or unlucky 4-sample
 * screen cannot silently discard them. That matters most for Normal,
 * whose fixed sample set is the smaller one.
 *
 * <p>Per defender, from the exact band probabilities:
 * <ul>
 *   <li>give way and mobile (SK/HU/DR/CV) with a legal automatic
 *       withdraw destination: withdraws before combat;</li>
 *   <li>give way otherwise (trapped mobile troops, formed infantry,
 *       artillery against a charge): shaken -- no defensive fire, takes
 *       the attacker's dice, retreats afterwards if alive;</li>
 *   <li>stand, or firm except as below: defensive fire where the chart
 *       and traits allow it (a blank FIRE1 cell or NO_FIRE prices as
 *       zero dice, via the engine preview);</li>
 *   <li>firm horseman against a charge: countercharge dice instead of
 *       defensive fire, simultaneous with the charger's.</li>
 * </ul>
 * Attack dice are discounted by the probability a target is still there
 * (under fire only partly: a withdraw lets the attacker re-aim, so the
 * shot is degraded, not lost), driving defenders off the hex and the
 * mandatory advance into an emptied hex are credited, and expected
 * defensive-fire / countercharge hits on the attacker are charged.
 *
 * <p>Approximations, all in the prescore only: defenders' bands are
 * independent (they are -- separate dice) but withdraw destinations are
 * checked against the current board, so two defenders who would block
 * each other are both counted as able to leave; hit allocation inside a
 * stack (highest MP first) is averaged into one target value; ambush on
 * a charge or skirmish approach is not in the prescore and is left to
 * the simulation, as is everything after the first dice.
 */
final class ReactionPricing {
    private ReactionPricing() {}

    /**
     * Prescore of {@code attackerUnitId} performing {@code kind} into
     * {@code targetHex} as if striking from {@code attackerHex} (the
     * charge destination, or the skirmish destination when the move comes
     * first; the current hex otherwise). Same scale as the move prescores
     * it is ranked against. A combat the engine cannot preview (blank
     * chart cell, unknown data) keeps the old neutral prescore and lets
     * simulation judge it.
     */
    static double prescore(GameState state, int attackerUnitId, CombatKind kind,
                           Hex targetHex, Hex attackerHex) {
        if (targetHex == null) return 0.05;
        try {
            Engine engine = new Engine(state, new SeededRng(1));
            Unit attacker = state.unitById(attackerUnitId);
            List<Unit> defenders = state.aliveUnitsAt(targetHex).stream()
                    .filter(u -> !u.side().equals(attacker.side())).toList();
            if (defenders.isEmpty()) return 0.05;
            Engine.CombatPreview attack = engine.previewCombatFrom(
                    attackerUnitId, kind, attackerHex, targetHex);
            Reaction.Kind reactionKind = switch (kind) {
                case CLOSE -> Reaction.Kind.CLOSE;
                case CHARGE -> Reaction.Kind.CHARGE;
                default -> Reaction.Kind.FIRE;
            };

            double allWithdraw = 1.0;   // P(every defender leaves before combat)
            double allGiveWay = 1.0;    // P(nobody stands: hex empties or retreats)
            double presenceWeight = 0.0;
            double presentValue = 0.0;
            double meanWithdraw = 0.0;
            double displacement = 0.0;
            double returnHits = 0.0;
            for (Unit defender : defenders) {
                Reaction.Preview reaction = engine.previewReaction(
                        defender.id(), attackerUnitId, reactionKind, attackerHex);
                double giveWay = reaction.giveWayProbability();
                boolean canWithdraw = Reaction.withdrawsBeforeCombat(defender.type())
                        && engine.automaticRetreatDestination(defender.id(),
                                attackerHex) != null;
                double withdraw = canWithdraw ? giveWay : 0.0;
                double shaken = giveWay - withdraw;
                double firm = reaction.firmProbability();
                double countercharge = reactionKind == Reaction.Kind.CHARGE
                        && defender.unitClass() == UnitClass.HORSEMEN ? firm : 0.0;
                double defensiveFire = reactionKind == Reaction.Kind.FIRE ? 0.0
                        : reaction.standProbability() + firm - countercharge;

                allWithdraw *= withdraw;
                allGiveWay *= giveWay;
                meanWithdraw += withdraw / defenders.size();
                double presence = 1.0 - withdraw;
                presenceWeight += presence;
                presentValue += presence * targetValue(defender);
                // Driving a unit off the hex is worth something even when
                // no hit lands; a shaken unit still has to survive the
                // dice first, so it counts for less.
                displacement += 0.12 * withdraw + 0.08 * shaken;
                if (defensiveFire > 0) {
                    returnHits += defensiveFire * expectedHits(engine,
                            defender.id(), CombatKind.DEFENSIVE, attackerHex);
                }
                if (countercharge > 0) {
                    returnHits += countercharge * expectedHits(engine,
                            defender.id(), CombatKind.CHARGE, attackerHex);
                }
            }

            double targetValue = presenceWeight > 0
                    ? presentValue / presenceWeight
                    : defenders.stream().mapToDouble(ReactionPricing::targetValue)
                            .max().orElse(0.4);
            double availability;
            double advance = 0.0;
            if (reactionKind == Reaction.Kind.FIRE) {
                // Anyone withdrawing offers the attacker a re-aim (the
                // withdrawn unit, another legal target, or the defenders
                // who stayed), with no second reaction: a screen that
                // gives way degrades the shot rather than wasting it.
                availability = 1.0 - 0.55 * allWithdraw - 0.08 * meanWithdraw;
            } else {
                availability = 1.0 - allWithdraw;
                // Mandatory advance when the hex empties: at once if all
                // withdrew, after the dice if the rest were shaken and
                // retreat (discounted -- the attacker must survive, and
                // a shaken unit with nowhere to go stays).
                double advanceValue = 0.22
                        + 0.5 * state.scenario().vpHexes().getOrDefault(targetHex, 0.0);
                advance = advanceValue * (allWithdraw
                        + 0.7 * Math.max(0.0, allGiveWay - allWithdraw));
            }
            double leaderBonus = state.aliveLeadersAt(targetHex).stream()
                    .anyMatch(l -> !l.side().equals(attacker.side())) ? 0.25 : 0.0;
            return availability * (attack.expectedHits() * 0.55 * targetValue
                            + attack.probabilityAtLeastOneHit() * 0.18 + leaderBonus)
                    + displacement + advance
                    - returnHits * 0.45 * (0.4 + attacker.vp());
        } catch (RuntimeException e) {
            return 0.05;
        }
    }

    /** Fire prescore at the range the shot will really be taken from. */
    static double firePrescore(GameState state, int attackerUnitId, Hex targetHex,
                               Hex attackerHex) {
        if (targetHex == null) return 0.05;
        int range = HexGrid.distance(attackerHex, targetHex);
        if (range < 1 || range > 3) return 0.05;
        return prescore(state, attackerUnitId, CombatKind.fireAtRange(range),
                targetHex, attackerHex);
    }

    /** VP at stake, with a wounded unit worth finishing. */
    private static double targetValue(Unit defender) {
        return 0.4 + defender.vp()
                + 0.25 * (1.0 - (double) defender.mp() / defender.startMp());
    }

    /** Exact expected hits of one return pool; a pool that cannot roll is 0. */
    private static double expectedHits(Engine engine, int unitId, CombatKind kind,
                                       Hex targetHex) {
        try {
            return engine.previewCombat(unitId, kind, targetHex).expectedHits();
        } catch (RuntimeException e) {
            return 0.0;
        }
    }
}
