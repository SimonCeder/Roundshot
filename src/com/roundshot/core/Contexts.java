package com.roundshot.core;

import java.util.List;

/**
 * Continuation contexts carried inside PendingDecisions, so a paused resolution
 * never hides state in a call stack. All fields are plain data (copyable).
 */
public final class Contexts {
    private Contexts() {}

    /** What to do after hit allocation + leader-casualty checks finish. */
    public enum AfterHits {
        NONE,
        /** Fire combat: offer R1 advance if the target hex was emptied. */
        FIRE_ADVANCE,
        /** Defensive fire in close combat: proceed to the attacker's close-combat dice. */
        CLOSE_ATTACKER_DICE,
        /** Attacker's close-combat dice: retreat failed defenders, then mandatory advance. */
        CLOSE_RETREATS,
        /** Ambush dice: the moving unit continues its move if it survived. */
        AMBUSH_CONTINUE_MOVE,
        /** Skirmish fire-first: move after the fire resolves. */
        SKIRMISH_MOVE,
        /** Optional Combat at R1 / Retreat in R1: drive the exchange state machine. */
        R1_EXCHANGE,
        /** Charge defensive fire: continue the charge sequence. */
        CHARGE_AFTER_DEFENSIVE,
        /** Charge attacker dice: retreat failed defenders, then mandatory advance. */
        CHARGE_RETREATS
    }

    public record CombatContext(
            int attackerUnitId,
            Hex targetHex,
            CombatKind kind,
            int remainingHits,
            boolean naturalFiveRolled,
            List<Integer> leaderIdsInTargetHex,
            boolean longRangeProtection,
            AfterHits afterHits,
            CloseContext close,
            List<Hex> remainingMovePath,
            ChargeContext charge,
            Hex chargeTargetAfterMove,
            Simultaneous secondPool,
            Hex skirmishFireTargetAfterMove,
            boolean naturalZeroRolled,
            R1Exchange r1,
            List<String> highlandRemaining, int r1PoolHits) {
        public CombatContext {
            highlandRemaining = highlandRemaining == null ? List.of() : List.copyOf(highlandRemaining);
            leaderIdsInTargetHex = List.copyOf(leaderIdsInTargetHex);
            remainingMovePath = remainingMovePath == null ? List.of() : List.copyOf(remainingMovePath);
        }
        public CombatContext(int attackerUnitId, Hex targetHex, CombatKind kind, int remainingHits,
                             boolean naturalFiveRolled, List<Integer> leaderIdsInTargetHex,
                             boolean longRangeProtection, AfterHits afterHits, CloseContext close,
                             List<Hex> remainingMovePath) {
            this(attackerUnitId, targetHex, kind, remainingHits, naturalFiveRolled, leaderIdsInTargetHex,
                    longRangeProtection, afterHits, close, remainingMovePath, null, null, null, null,
                    false, null, List.of(), 0);
        }
        public CombatContext withRemainingHits(int hits) {
            return new CombatContext(attackerUnitId, targetHex, kind, hits, naturalFiveRolled,
                    leaderIdsInTargetHex, longRangeProtection, afterHits, close, remainingMovePath,
                    charge, chargeTargetAfterMove, secondPool, skirmishFireTargetAfterMove,
                    naturalZeroRolled, r1, highlandRemaining, r1PoolHits);
        }
        public CombatContext withSecondPool(Simultaneous second) {
            return new CombatContext(attackerUnitId, targetHex, kind, remainingHits, naturalFiveRolled,
                    leaderIdsInTargetHex, longRangeProtection, afterHits, close, remainingMovePath,
                    charge, chargeTargetAfterMove, second, skirmishFireTargetAfterMove,
                    naturalZeroRolled, r1, highlandRemaining, r1PoolHits);
        }
    }

    /** Second simultaneous dice pool (counter-charge / Highlander), already rolled. */
    public record Simultaneous(int attackerUnitId, Hex targetHex, CombatKind kind, int hits,
                               boolean naturalFiveRolled, List<Integer> leaderIdsInTargetHex) {
        public Simultaneous { leaderIdsInTargetHex = List.copyOf(leaderIdsInTargetHex); }
    }

    /**
     * Optional Combat at R1 exchange state. Stage 0 = first side firing,
     * 1 = second side firing, 2 = natural-0 retreats, 3 = finish.
     * {@code queue} holds defender unit ids still to fire in the current
     * stage (empty when the single attacker is firing).
     */
    public record R1Exchange(int attackerUnitId, Hex targetHex, List<Hex> skirmishMoveAfter,
                             boolean defenderFirst, int stage, List<Integer> queue,
                             int hitsThisStage, List<Integer> zeroUnitsFirst,
                             List<Integer> zeroUnitsSecond, List<Integer> retreatQueue) {
        public R1Exchange {
            skirmishMoveAfter = skirmishMoveAfter == null ? null : List.copyOf(skirmishMoveAfter);
            queue = List.copyOf(queue);
            zeroUnitsFirst = List.copyOf(zeroUnitsFirst);
            zeroUnitsSecond = List.copyOf(zeroUnitsSecond);
            retreatQueue = List.copyOf(retreatQueue);
        }
        public R1Exchange withStageQueueHits(int newStage, List<Integer> newQueue, int hits) {
            return new R1Exchange(attackerUnitId, targetHex, skirmishMoveAfter, defenderFirst,
                    newStage, newQueue, hits, zeroUnitsFirst, zeroUnitsSecond, retreatQueue);
        }
        public R1Exchange withZero(int unitId, boolean firstStage) {
            List<Integer> first = new java.util.ArrayList<>(zeroUnitsFirst);
            List<Integer> second = new java.util.ArrayList<>(zeroUnitsSecond);
            if (firstStage) { if (!first.contains(unitId)) first.add(unitId); }
            else if (!second.contains(unitId)) second.add(unitId);
            return new R1Exchange(attackerUnitId, targetHex, skirmishMoveAfter, defenderFirst,
                    stage, queue, hitsThisStage, first, second, retreatQueue);
        }
        public R1Exchange withRetreatQueue(List<Integer> rq) {
            return new R1Exchange(attackerUnitId, targetHex, skirmishMoveAfter, defenderFirst,
                    stage, queue, hitsThisStage, zeroUnitsFirst, zeroUnitsSecond, rq);
        }
    }

    public enum ChargePhase { CHOICES, DEFENSIVE_FIRE, WITHDRAW, RETREATS }

    /** State of an ongoing charge (plan 6.5 / rulebook Charge Sequencing). */
    public record ChargeContext(
            int attackerUnitId,
            Hex targetHex,
            List<Integer> defenderUnitIds,
            List<String> choices,
            List<Integer> passedDefenderUnitIds,
            List<Integer> failedDefenderUnitIds,
            List<Integer> defensiveQueue,
            List<Integer> withdrawQueue,
            List<Integer> retreatQueue,
            Integer simultaneousUnitId,
            ChargePhase phase) {
        public ChargeContext {
            defenderUnitIds = List.copyOf(defenderUnitIds);
            choices = List.copyOf(choices);
            passedDefenderUnitIds = List.copyOf(passedDefenderUnitIds);
            failedDefenderUnitIds = List.copyOf(failedDefenderUnitIds);
            defensiveQueue = List.copyOf(defensiveQueue);
            withdrawQueue = List.copyOf(withdrawQueue);
            retreatQueue = List.copyOf(retreatQueue);
        }
        public String choiceFor(int unitId) {
            for (String c : choices) {
                if (c.startsWith(unitId + ":")) return c.substring(c.indexOf(':') + 1);
            }
            return null;
        }
        public ChargeContext withChoices(List<String> newChoices) {
            return new ChargeContext(attackerUnitId, targetHex, defenderUnitIds, newChoices,
                    passedDefenderUnitIds, failedDefenderUnitIds, defensiveQueue, withdrawQueue,
                    retreatQueue, simultaneousUnitId, phase);
        }
        public ChargeContext withQueues(List<Integer> defensive, List<Integer> withdraw, List<Integer> retreat) {
            return new ChargeContext(attackerUnitId, targetHex, defenderUnitIds, choices,
                    passedDefenderUnitIds, failedDefenderUnitIds, defensive, withdraw, retreat,
                    simultaneousUnitId, phase);
        }
        public ChargeContext withPhase(ChargePhase newPhase) {
            return new ChargeContext(attackerUnitId, targetHex, defenderUnitIds, choices,
                    passedDefenderUnitIds, failedDefenderUnitIds, defensiveQueue, withdrawQueue,
                    retreatQueue, simultaneousUnitId, newPhase);
        }
    }

    /** Which stage of a close combat a retreat/withdraw queue belongs to. */
    public enum ClosePhase { WITHDRAW, DEFENSIVE_FIRE, RETREATS }

    /** State of an ongoing close combat (plan 6.5). */
    public record CloseContext(
            int attackerUnitId,
            Hex targetHex,
            List<Integer> defenderUnitIds,
            List<Integer> failedDefenderUnitIds,
            List<Integer> retreatQueue,
            List<Integer> defensiveQueue,
            ClosePhase phase) {
        public CloseContext {
            defenderUnitIds = List.copyOf(defenderUnitIds);
            failedDefenderUnitIds = List.copyOf(failedDefenderUnitIds);
            retreatQueue = List.copyOf(retreatQueue);
            defensiveQueue = List.copyOf(defensiveQueue);
        }
        public CloseContext withRetreatQueue(List<Integer> queue) {
            return new CloseContext(attackerUnitId, targetHex, defenderUnitIds, failedDefenderUnitIds, queue, defensiveQueue, phase);
        }
        public CloseContext withDefensiveQueue(List<Integer> queue) {
            return new CloseContext(attackerUnitId, targetHex, defenderUnitIds, failedDefenderUnitIds, retreatQueue, queue, phase);
        }
        public CloseContext withFailed(List<Integer> failed) {
            return new CloseContext(attackerUnitId, targetHex, defenderUnitIds, failed, retreatQueue, defensiveQueue, phase);
        }
        public CloseContext withPhase(ClosePhase newPhase) {
            return new CloseContext(attackerUnitId, targetHex, defenderUnitIds, failedDefenderUnitIds, retreatQueue, defensiveQueue, newPhase);
        }
    }

    /** Fire-combat withdraw continuation: after the withdraw, re-aim or cancel. */
    public record WithdrawFire(int attackerUnitId, List<Hex> skirmishMoveAfter) {
        public WithdrawFire {
            skirmishMoveAfter = skirmishMoveAfter == null ? null : List.copyOf(skirmishMoveAfter);
        }
    }

    /**
     * One displacement frame: {@code unitId} will move into {@code destination}
     * once {@code displacedUnitId} has vacated it (its own retreat, possibly a
     * further displacement, resolves first).
     */
    public record RetreatFrame(int unitId, Hex destination, int displacedUnitId) {}

    /**
     * State of an ongoing retreat/withdraw, including displacement chains
     * (RULES_SPEC section 10.2). Exactly one continuation is set: {@code close},
     * {@code charge} or {@code withdrawFire}. {@code stack} holds displacement
     * frames waiting for the displaced unit to vacate (innermost last).
     * {@code chainUnitIds}/{@code chainHexes} are the loop guard: a unit or
     * hex already in the chain cannot be displaced into again.
     * {@code leaderOfferQueue} lists leaders still to be offered a free
     * withdraw with {@code leaderOfferUnitId} from {@code leaderOfferFrom} to
     * {@code leaderOfferTo}; {@code loneLeaderIds} are leaders left alone by
     * the chain, placed with friendly units when it completes;
     * {@code declinedLeaderIds} explicitly chose to stay when offered a free
     * withdraw and are therefore not placed elsewhere.
     */
    public record RetreatContext(
            int attackerUnitId,
            Hex awayFrom,
            boolean withdraw,
            CloseContext close,
            ChargeContext charge,
            WithdrawFire withdrawFire,
            List<RetreatFrame> stack,
            List<Integer> chainUnitIds,
            List<Hex> chainHexes,
            List<Integer> leaderOfferQueue,
            int leaderOfferUnitId,
            Hex leaderOfferFrom,
            Hex leaderOfferTo,
            List<Integer> loneLeaderIds,
            List<Integer> declinedLeaderIds,
            R1Exchange r1After,
            List<String> highlandRemaining) {
        public RetreatContext {
            stack = List.copyOf(stack);
            chainUnitIds = List.copyOf(chainUnitIds);
            chainHexes = List.copyOf(chainHexes);
            leaderOfferQueue = List.copyOf(leaderOfferQueue);
            loneLeaderIds = List.copyOf(loneLeaderIds);
            declinedLeaderIds = List.copyOf(declinedLeaderIds);
            highlandRemaining = highlandRemaining == null ? List.of() : List.copyOf(highlandRemaining);
        }

        public static RetreatContext start(int attackerUnitId, Hex awayFrom, boolean withdraw,
                                           CloseContext close, ChargeContext charge,
                                           WithdrawFire withdrawFire) {
            return new RetreatContext(attackerUnitId, awayFrom, withdraw, close, charge,
                    withdrawFire, List.of(), List.of(), List.of(), List.of(), -1, null, null,
                    List.of(), List.of(), null, List.of());
        }

        public RetreatContext withStack(List<RetreatFrame> newStack) {
            return new RetreatContext(attackerUnitId, awayFrom, withdraw, close, charge,
                    withdrawFire, newStack, chainUnitIds, chainHexes, leaderOfferQueue,
                    leaderOfferUnitId, leaderOfferFrom, leaderOfferTo, loneLeaderIds, declinedLeaderIds,
                    r1After, highlandRemaining);
        }

        public RetreatContext withChain(List<Integer> units, List<Hex> hexes) {
            return new RetreatContext(attackerUnitId, awayFrom, withdraw, close, charge,
                    withdrawFire, stack, units, hexes, leaderOfferQueue,
                    leaderOfferUnitId, leaderOfferFrom, leaderOfferTo, loneLeaderIds, declinedLeaderIds,
                    r1After, highlandRemaining);
        }

        public RetreatContext withLeaderOffers(List<Integer> queue, int unitId, Hex from, Hex to) {
            return new RetreatContext(attackerUnitId, awayFrom, withdraw, close, charge,
                    withdrawFire, stack, chainUnitIds, chainHexes, queue,
                    unitId, from, to, loneLeaderIds, declinedLeaderIds, r1After, highlandRemaining);
        }

        public RetreatContext withLoneLeaders(List<Integer> leaders) {
            return new RetreatContext(attackerUnitId, awayFrom, withdraw, close, charge,
                    withdrawFire, stack, chainUnitIds, chainHexes, leaderOfferQueue,
                    leaderOfferUnitId, leaderOfferFrom, leaderOfferTo, leaders, declinedLeaderIds,
                    r1After, highlandRemaining);
        }

        public RetreatContext withDeclinedLeader(int leaderId) {
            List<Integer> declined = new java.util.ArrayList<>(declinedLeaderIds);
            if (!declined.contains(leaderId)) declined.add(leaderId);
            return new RetreatContext(attackerUnitId, awayFrom, withdraw, close, charge,
                    withdrawFire, stack, chainUnitIds, chainHexes, leaderOfferQueue,
                    leaderOfferUnitId, leaderOfferFrom, leaderOfferTo, loneLeaderIds, declined,
                    r1After, highlandRemaining);
        }

        public RetreatContext withR1After(R1Exchange r1) {
            return new RetreatContext(attackerUnitId, awayFrom, withdraw, close, charge,
                    withdrawFire, stack, chainUnitIds, chainHexes, leaderOfferQueue,
                    leaderOfferUnitId, leaderOfferFrom, leaderOfferTo, loneLeaderIds,
                    declinedLeaderIds, r1, highlandRemaining);
        }

        public RetreatContext withHighlandRemaining(List<String> remaining) {
            return new RetreatContext(attackerUnitId, awayFrom, withdraw, close, charge,
                    withdrawFire, stack, chainUnitIds, chainHexes, leaderOfferQueue,
                    leaderOfferUnitId, leaderOfferFrom, leaderOfferTo, loneLeaderIds,
                    declinedLeaderIds, r1After, remaining);
        }
    }
}
