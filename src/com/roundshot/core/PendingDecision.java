package com.roundshot.core;

import java.util.List;

/**
 * A named decision point where the engine pauses and waits for a player
 * choice. Options are fully enumerated and already validated; the UI/AI
 * never computes legality itself. Answer with Command.ResolveDecision.
 *
 * <p>Only the active side is ever asked anything, and only about its own
 * action: re-aiming fire after a defender gave way, advancing after
 * range-1 fire, and Army Commander replacement at the start of its own
 * turn. Defender reactions, retreat/withdraw destinations, displacement
 * chains, hit-allocation ties, leader placement/following and ambush are
 * engine rules (see {@link Reaction}), so a turn needs no opponent input.
 */
public sealed interface PendingDecision {
    Side decidingSide();
    List<String> options();
    String description();

    /** Attacker picks a (new) fire target, e.g. after a successful withdraw. Last option may be "Cancel fire". */
    record TargetChoice(Side decidingSide, int attackerUnitId, List<Hex> candidateHexes, boolean allowCancel,
                        List<Hex> skirmishMoveAfter) implements PendingDecision {
        public TargetChoice {
            candidateHexes = List.copyOf(candidateHexes);
            skirmishMoveAfter = skirmishMoveAfter == null ? null : List.copyOf(skirmishMoveAfter);
        }
        public List<String> options() {
            var out = new java.util.ArrayList<>(candidateHexes.stream().map(HexGrid::label).toList());
            if (allowCancel) out.add("Cancel fire");
            return List.copyOf(out);
        }
        public String description() { return "Choose fire target"; }
    }

    /** Offered advance after range-1 fire empties the target hex. Options: Advance, Stay. */
    record AdvanceChoice(Side decidingSide, int unitId, Hex into) implements PendingDecision {
        public List<String> options() { return List.of("Advance into " + into, "Stay"); }
        public String description() { return "Advance into " + into + "?"; }
    }

    /**
     * Army Commander replacement attempt (plan 6.7). Options: one per candidate leader,
     * then "Decline". If {@code retry} is true this is the paid second attempt.
     */
    record AcReplacement(Side decidingSide, List<Integer> candidateLeaderIds, boolean retry)
            implements PendingDecision {
        public AcReplacement { candidateLeaderIds = List.copyOf(candidateLeaderIds); }
        public List<String> options() {
            var out = new java.util.ArrayList<String>();
            for (int id : candidateLeaderIds) out.add("Attempt with leader #" + id + (retry ? " (costs 1 CAP)" : ""));
            out.add("Decline");
            return List.copyOf(out);
        }
        public String description() { return "Attempt Army Commander replacement?"; }
    }

}
