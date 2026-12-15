package com.roundshot.core;

import java.util.List;

/**
 * What happened, out of the engine. Every die rolled appears here with raw values
 * and named modifiers, so UI/logs can explain exactly why something happened.
 * Event log + seed + command list = full replay.
 */
public sealed interface GameEvent {
    /** A named die-roll modifier from the modifier pipeline (terrain, SSR, unit type...). */
    record Modifier(String name, int value) {}

    record GameTurnStarted(int turn) implements GameEvent {}
    /**
     * End-of-turn seize attempt: challenger D6 + Army Commander rating must
     * exceed holder D6 + rating (tie keeps the holder). On success the
     * challenger holds the initiative from the next game turn.
     */
    record InitiativeSeizeAttempt(Side challenger, Side holder, int challengerDie,
                                  int challengerRating, int holderDie, int holderRating,
                                  boolean success) implements GameEvent {}
    record CapRolled(Side side, int die, int dieBonus, int baseCap, int storedUsed, int total) implements GameEvent {}
    record CapStored(Side side, int amount) implements GameEvent {}
    record CapReductionDeclared(int unitId) implements GameEvent {}
    record TurnEnded(Side side) implements GameEvent {}

    record UnitMoved(int unitId, Hex from, List<Hex> path) implements GameEvent {
        public UnitMoved { path = List.copyOf(path); }
    }
    record LeaderMoved(int leaderId, Hex from, List<Hex> path) implements GameEvent {
        public LeaderMoved { path = List.copyOf(path); }
    }
    record LeaderDisplaced(int leaderId, Hex from, Hex to, String reason) implements GameEvent {}
    record BaggageMoved(int baggageId, Hex from, List<Hex> path) implements GameEvent {
        public BaggageMoved { path = List.copyOf(path); }
    }
    /** Enemy unit entered the baggage hex: train destroyed, VP scored permanently. */
    record BaggageCaptured(int baggageId, int capturedByUnitId, Side vpAwardedTo, double vp,
                           Hex hex) implements GameEvent {}

    record MoraleCheck(int unitId, int die, List<Modifier> modifiers, int modifiedRoll,
                       int effectiveMp, boolean passed, String reason) implements GameEvent {
        public MoraleCheck { modifiers = List.copyOf(modifiers); }
    }
    /**
     * Automatic defender reaction (see Reaction). {@code die} is the D6, or 0
     * when no die was rolled (artillery, automatic-retreat trait);
     * {@code modifiers} are the named DRMs, {@code total} is die + DRM (0 when
     * no die), and {@code outcome} says in words what the band means here
     * (withdraws / shaken / stands / firm / countercharges).
     */
    record DefenderReaction(int defenderUnitId, int attackerUnitId, Reaction.Kind kind,
                            int die, List<Modifier> modifiers, int total,
                            Reaction.Band band, String outcome) implements GameEvent {
        public DefenderReaction { modifiers = List.copyOf(modifiers); }
        public int totalDrm() { return modifiers.stream().mapToInt(Modifier::value).sum(); }
    }
    /** A unit that gave way has no legal withdraw destination: it is shaken instead. */
    record GiveWayBlocked(int unitId, String reason) implements GameEvent {}
    record DiceRolled(int attackerUnitId, CombatKind kind, Hex targetHex, List<Integer> dice,
                      List<Modifier> modifiers, int threshold, int hits) implements GameEvent {
        public DiceRolled { dice = List.copyOf(dice); modifiers = List.copyOf(modifiers); }
        public int totalDrm() { return modifiers.stream().mapToInt(Modifier::value).sum(); }
    }
    record UnitHit(int unitId, int mpAfter) implements GameEvent {}
    record SurvivalRoll(int unitId, int die, boolean survived) implements GameEvent {}
    record UnitEliminated(int unitId, Side vpAwardedTo, double vp) implements GameEvent {}
    /** Unit escaped off the map from an exit hex: removed, not eliminated, no VP awarded. */
    record UnitEscaped(int unitId, Hex exitHex) implements GameEvent {}
    record LeaderCasualtyCheck(int leaderId, int die, boolean eliminated) implements GameEvent {}
    record LeaderEliminated(int leaderId, Side vpAwardedTo, double vp) implements GameEvent {}

    record Withdrew(int unitId, Hex from, Hex to) implements GameEvent {}
    record Retreated(int unitId, Hex from, Hex to) implements GameEvent {}
    /** A friendly unit displaced by a retreat into its hex, retreating in turn. */
    record UnitDisplaced(int unitId, Hex from, Hex to) implements GameEvent {}
    /** A leader automatically following a withdrawing unit it was stacked with. */
    record LeaderWithdrew(int leaderId, Hex from, Hex to) implements GameEvent {}
    record Advanced(int unitId, Hex from, Hex to) implements GameEvent {}
    /** Mandatory or offered advance withheld, e.g. it would cross impassable terrain. */
    record AdvanceBlocked(int unitId, Hex into, String reason) implements GameEvent {}
    record Rallied(int leaderId, int unitId, int mpAfter) implements GameEvent {}
    /** die is the D6 rolled, or 0 when no die was rolled (ambush-achieved auto-success). */
    record AmbushAttempt(int ambusherUnitId, int movingUnitId, int die, String outcome) implements GameEvent {}
    record FireCancelled(int attackerUnitId, String reason) implements GameEvent {}
    record AcReplaced(int leaderId) implements GameEvent {}
    record AcReplacementFailed(Side side, int leaderId, int die) implements GameEvent {}
    record DecisionRequested(Side decidingSide, String description, List<String> options) implements GameEvent {
        public DecisionRequested { options = List.copyOf(options); }
    }
    /** winner is null for both-lose / draw. */
    record VictoryDeclared(Side winner, String description) implements GameEvent {}
}
