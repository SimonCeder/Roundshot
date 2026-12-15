package com.roundshot.core;

import java.util.List;

/**
 * Continuation contexts for combat resolution (defensive-fire queues,
 * simultaneous dice, displacement chains). All fields are plain data.
 * Resolution itself never pauses for the opponent: reactions and
 * bookkeeping are engine rules, so these contexts only thread one
 * synchronous resolution through its stages.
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

    /**
     * State of an ongoing charge: defenders still to defensive-fire, the
     * shaken defenders who retreat after the charger's dice, and the firm
     * horseman countercharging simultaneously, if any.
     */
    public record ChargeContext(
            int attackerUnitId,
            Hex targetHex,
            List<Integer> defenderUnitIds,
            List<Integer> failedDefenderUnitIds,
            List<Integer> defensiveQueue,
            Integer simultaneousUnitId) {
        public ChargeContext {
            defenderUnitIds = List.copyOf(defenderUnitIds);
            failedDefenderUnitIds = List.copyOf(failedDefenderUnitIds);
            defensiveQueue = List.copyOf(defensiveQueue);
        }
        public ChargeContext withDefensiveQueue(List<Integer> queue) {
            return new ChargeContext(attackerUnitId, targetHex, defenderUnitIds,
                    failedDefenderUnitIds, queue, simultaneousUnitId);
        }
    }

    /**
     * State of an ongoing close combat: defenders still to defensive-fire
     * and the shaken defenders who retreat after the attacker's dice.
     * (Ambush also carries its mover in one of these, attackerUnitId = mover.)
     */
    public record CloseContext(
            int attackerUnitId,
            Hex targetHex,
            List<Integer> defenderUnitIds,
            List<Integer> failedDefenderUnitIds,
            List<Integer> defensiveQueue) {
        public CloseContext {
            defenderUnitIds = List.copyOf(defenderUnitIds);
            failedDefenderUnitIds = List.copyOf(failedDefenderUnitIds);
            defensiveQueue = List.copyOf(defensiveQueue);
        }
        public CloseContext withDefensiveQueue(List<Integer> queue) {
            return new CloseContext(attackerUnitId, targetHex, defenderUnitIds,
                    failedDefenderUnitIds, queue);
        }
    }

    /**
     * One displacement frame: {@code unitId} will move into {@code destination}
     * once {@code displacedUnitId} has vacated it (its own retreat, possibly a
     * further displacement, resolves first).
     */
    public record RetreatFrame(int unitId, Hex destination, int displacedUnitId) {}

    /**
     * State of an ongoing retreat/withdraw, including displacement chains.
     * {@code stack} holds displacement frames waiting for the displaced unit
     * to vacate (innermost last). {@code chainUnitIds}/{@code chainHexes} are
     * the loop guard: a unit or hex already in the chain cannot be displaced
     * into again. Destinations are chosen by the
     * engine's scoring, never by a player, and the chain drives no
     * continuation: the caller resumes when it returns.
     */
    public record RetreatContext(
            int attackerUnitId,
            Hex awayFrom,
            boolean withdraw,
            List<RetreatFrame> stack,
            List<Integer> chainUnitIds,
            List<Hex> chainHexes) {
        public RetreatContext {
            stack = List.copyOf(stack);
            chainUnitIds = List.copyOf(chainUnitIds);
            chainHexes = List.copyOf(chainHexes);
        }

        public static RetreatContext start(int attackerUnitId, Hex awayFrom, boolean withdraw) {
            return new RetreatContext(attackerUnitId, awayFrom, withdraw,
                    List.of(), List.of(), List.of());
        }

        public RetreatContext withStack(List<RetreatFrame> newStack) {
            return new RetreatContext(attackerUnitId, awayFrom, withdraw, newStack,
                    chainUnitIds, chainHexes);
        }

        public RetreatContext withChain(List<Integer> units, List<Hex> hexes) {
            return new RetreatContext(attackerUnitId, awayFrom, withdraw, stack,
                    units, hexes);
        }

    }
}
