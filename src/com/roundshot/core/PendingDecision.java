package com.roundshot.core;

import java.util.List;

/**
 * A named decision point where the engine pauses mid-resolution and waits for a
 * player choice (plan 4.3). Options are fully enumerated and already validated;
 * the UI/AI never computes legality itself. Answer with Command.ResolveDecision.
 */
public sealed interface PendingDecision {
    Side decidingSide();
    List<String> options();
    String description();

    /** Dragoon/Hussar in the target hex may try to withdraw before fire combat. Options: Withdraw, Stand. */
    record WithdrawOrStand(Side decidingSide, int attackerUnitId, int defenderUnitId, Hex targetHex,
                           java.util.List<Hex> skirmishMoveAfter) implements PendingDecision {
        public WithdrawOrStand { skirmishMoveAfter = skirmishMoveAfter == null ? null : List.copyOf(skirmishMoveAfter); }
        public List<String> options() { return List.of("Withdraw", "Stand"); }
        public String description() { return "Withdraw or stand against fire into " + targetHex + "?"; }
    }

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

    /** Hits are allocated to the highest-MP unit; the owner breaks ties. */
    record HitAllocationTie(Side decidingSide, List<Integer> candidateUnitIds, Contexts.CombatContext context)
            implements PendingDecision {
        public HitAllocationTie { candidateUnitIds = List.copyOf(candidateUnitIds); }
        public List<String> options() { return candidateUnitIds.stream().map(id -> "Hit unit #" + id).toList(); }
        public String description() { return "Allocate hit (" + context.remainingHits() + " remaining)"; }
    }

    /** Optional advance after R1 fire empties the target hex. Options: Advance, Stay. */
    record AdvanceChoice(Side decidingSide, int unitId, Hex into) implements PendingDecision {
        public List<String> options() { return List.of("Advance into " + into, "Stay"); }
        public String description() { return "Advance into " + into + "?"; }
    }

    /** A lone leader is placed with the nearest friendly unit; owner breaks distance ties. */
    record LeaderPlacementTie(Side decidingSide, int leaderId, List<Hex> candidates,
                              Integer advanceUnitId, Hex advanceInto, List<Hex> remainingMovePath,
                              Contexts.CombatContext afterPlacement, Contexts.CloseContext closeAfter,
                              Hex chargeTargetAfterMove, Hex skirmishFireTargetAfterMove,
                              Contexts.RetreatContext retreatAfter,
                              java.util.List<String> highlandRemaining)
            implements PendingDecision {
        public LeaderPlacementTie {
            candidates = List.copyOf(candidates);
            remainingMovePath = remainingMovePath == null ? List.of() : List.copyOf(remainingMovePath);
            highlandRemaining = highlandRemaining == null ? List.of() : List.copyOf(highlandRemaining);
        }
        public List<String> options() { return candidates.stream().map(HexGrid::label).toList(); }
        public String description() { return "Place displaced leader where?"; }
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

    /** Defender reaction to close combat. Options depend on eligibility. */
    record CloseCombatReaction(Side decidingSide, int attackerUnitId, Hex targetHex,
                               boolean withdrawEligible) implements PendingDecision {
        public List<String> options() {
            return withdrawEligible
                    ? List.of("Stand (morale check, then defensive fire)", "Withdraw")
                    : List.of("Stand (morale check, then defensive fire)");
        }
        public String description() { return "React to close combat into " + targetHex; }
    }

    /**
     * Owner picks a retreat/withdraw destination. {@code displacedUnitIds} is
     * parallel to {@code destinations}: -1 for a plain move, otherwise the
     * friendly unit that would be displaced (and must retreat in turn) to make
     * room. The same decision serves a displaced unit choosing where it goes
     * ({@code context.stack()} non-empty). Only viable options are listed: a
     * displacement is offered only if the displaced unit itself has a legal
     * retreat (recursively), so the chain can always complete.
     */
    record RetreatDestination(Side decidingSide, int unitId, List<Hex> destinations,
                              List<Integer> displacedUnitIds, Contexts.RetreatContext context)
            implements PendingDecision {
        public RetreatDestination {
            destinations = List.copyOf(destinations);
            displacedUnitIds = List.copyOf(displacedUnitIds);
        }
        public List<String> options() {
            var out = new java.util.ArrayList<String>();
            for (int i = 0; i < destinations.size(); i++) {
                String label = HexGrid.label(destinations.get(i));
                int displaced = displacedUnitIds.get(i);
                if (displaced >= 0) label += " (displace unit #" + displaced + ")";
                out.add(label);
            }
            return List.copyOf(out);
        }
        public String description() {
            String verb = context.withdraw() && context.stack().isEmpty() ? "Withdraw" : "Retreat";
            String displaced = context.stack().isEmpty() ? "" : " (displaced)";
            return verb + " unit #" + unitId + displaced + " to which hex?";
        }
    }

    /**
     * A leader stacked with a withdrawing unit may withdraw with it for free
     * (core rule 9). Options: withdraw with the unit, or stay.
     */
    record LeaderWithdrawChoice(Side decidingSide, int leaderId, int unitId, Hex from, Hex to,
                                Contexts.RetreatContext context) implements PendingDecision {
        public List<String> options() {
            return List.of("Leader withdraws with the unit to " + to, "Leader stays in " + from);
        }
        public String description() {
            return "Leader #" + leaderId + " may withdraw free with unit #" + unitId + " to " + to + "?";
        }
    }

    /** Ambush offer when a unit moves adjacent to a qualified defender. Options: Ambush, Let pass. */
    record AmbushOffer(Side decidingSide, int ambusherUnitId, int movingUnitId, List<Hex> remainingPath,
                       Hex chargeTargetAfterMove, Hex skirmishFireTargetAfterMove,
                       List<String> highlandRemaining) implements PendingDecision {
        public AmbushOffer {
            remainingPath = List.copyOf(remainingPath);
            highlandRemaining = highlandRemaining == null ? List.of() : List.copyOf(highlandRemaining);
        }
        public AmbushOffer(Side decidingSide, int ambusherUnitId, int movingUnitId, List<Hex> remainingPath,
                           Hex chargeTargetAfterMove, Hex skirmishFireTargetAfterMove) {
            this(decidingSide, ambusherUnitId, movingUnitId, remainingPath,
                    chargeTargetAfterMove, skirmishFireTargetAfterMove, List.of());
        }
        public List<String> options() { return List.of("Ambush", "Let pass"); }
        public String description() { return "Ambush the moving unit?"; }
    }

    /** Optional Combat at R1: inactive player chooses fire order. */
    record R1FireOrder(Side decidingSide, int attackerUnitId, Hex targetHex,
                       java.util.List<Hex> skirmishMoveAfter) implements PendingDecision {
        public R1FireOrder { skirmishMoveAfter = skirmishMoveAfter == null ? null : List.copyOf(skirmishMoveAfter); }
        public List<String> options() { return List.of("Fire first", "Fire second (+1 DRM)"); }
        public String description() { return "Combat at R1: fire first or second?"; }
    }

    /** Defender choice against a charge: Highlander withdraw/stand, Horsemen withdraw/counter-charge. */
    record ChargeReaction(Side decidingSide, int defenderUnitId, List<String> optionLabels,
                          Contexts.ChargeContext charge) implements PendingDecision {
        public ChargeReaction { optionLabels = List.copyOf(optionLabels); }
        public List<String> options() { return optionLabels; }
        public String description() { return "React to charge into " + charge.targetHex(); }
    }
}


