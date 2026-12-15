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
            Hex skirmishFireTargetAfterMove) {
        public CombatContext {
            leaderIdsInTargetHex = List.copyOf(leaderIdsInTargetHex);
            remainingMovePath = remainingMovePath == null ? List.of() : List.copyOf(remainingMovePath);
        }
        public CombatContext(int attackerUnitId, Hex targetHex, CombatKind kind, int remainingHits,
                             boolean naturalFiveRolled, List<Integer> leaderIdsInTargetHex,
                             boolean longRangeProtection, AfterHits afterHits, CloseContext close,
                             List<Hex> remainingMovePath) {
            this(attackerUnitId, targetHex, kind, remainingHits, naturalFiveRolled, leaderIdsInTargetHex,
                    longRangeProtection, afterHits, close, remainingMovePath, null, null, null, null);
        }
        public CombatContext withRemainingHits(int hits) {
            return new CombatContext(attackerUnitId, targetHex, kind, hits, naturalFiveRolled,
                    leaderIdsInTargetHex, longRangeProtection, afterHits, close, remainingMovePath,
                    charge, chargeTargetAfterMove, secondPool, skirmishFireTargetAfterMove);
        }
        public CombatContext withSecondPool(Simultaneous second) {
            return new CombatContext(attackerUnitId, targetHex, kind, remainingHits, naturalFiveRolled,
                    leaderIdsInTargetHex, longRangeProtection, afterHits, close, remainingMovePath,
                    charge, chargeTargetAfterMove, second, skirmishFireTargetAfterMove);
        }
    }

    /** Second simultaneous dice pool (counter-charge), already rolled. */
    public record Simultaneous(int attackerUnitId, Hex targetHex, CombatKind kind, int hits,
                               boolean naturalFiveRolled, List<Integer> leaderIdsInTargetHex) {
        public Simultaneous { leaderIdsInTargetHex = List.copyOf(leaderIdsInTargetHex); }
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
            List<Integer> declinedLeaderIds) {
        public RetreatContext {
            stack = List.copyOf(stack);
            chainUnitIds = List.copyOf(chainUnitIds);
            chainHexes = List.copyOf(chainHexes);
            leaderOfferQueue = List.copyOf(leaderOfferQueue);
            loneLeaderIds = List.copyOf(loneLeaderIds);
            declinedLeaderIds = List.copyOf(declinedLeaderIds);
        }

        public static RetreatContext start(int attackerUnitId, Hex awayFrom, boolean withdraw,
                                           CloseContext close, ChargeContext charge,
                                           WithdrawFire withdrawFire) {
            return new RetreatContext(attackerUnitId, awayFrom, withdraw, close, charge,
                    withdrawFire, List.of(), List.of(), List.of(), List.of(), -1, null, null,
                    List.of(), List.of());
        }

        public RetreatContext withStack(List<RetreatFrame> newStack) {
            return new RetreatContext(attackerUnitId, awayFrom, withdraw, close, charge,
                    withdrawFire, newStack, chainUnitIds, chainHexes, leaderOfferQueue,
                    leaderOfferUnitId, leaderOfferFrom, leaderOfferTo, loneLeaderIds, declinedLeaderIds);
        }

        public RetreatContext withChain(List<Integer> units, List<Hex> hexes) {
            return new RetreatContext(attackerUnitId, awayFrom, withdraw, close, charge,
                    withdrawFire, stack, units, hexes, leaderOfferQueue,
                    leaderOfferUnitId, leaderOfferFrom, leaderOfferTo, loneLeaderIds, declinedLeaderIds);
        }

        public RetreatContext withLeaderOffers(List<Integer> queue, int unitId, Hex from, Hex to) {
            return new RetreatContext(attackerUnitId, awayFrom, withdraw, close, charge,
                    withdrawFire, stack, chainUnitIds, chainHexes, queue,
                    unitId, from, to, loneLeaderIds, declinedLeaderIds);
        }

        public RetreatContext withLoneLeaders(List<Integer> leaders) {
            return new RetreatContext(attackerUnitId, awayFrom, withdraw, close, charge,
                    withdrawFire, stack, chainUnitIds, chainHexes, leaderOfferQueue,
                    leaderOfferUnitId, leaderOfferFrom, leaderOfferTo, leaders, declinedLeaderIds);
        }

        public RetreatContext withDeclinedLeader(int leaderId) {
            List<Integer> declined = new java.util.ArrayList<>(declinedLeaderIds);
            if (!declined.contains(leaderId)) declined.add(leaderId);
            return new RetreatContext(attackerUnitId, awayFrom, withdraw, close, charge,
                    withdrawFire, stack, chainUnitIds, chainHexes, leaderOfferQueue,
                    leaderOfferUnitId, leaderOfferFrom, leaderOfferTo, loneLeaderIds, declined);
        }

    }
}
