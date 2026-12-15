package com.roundshot.core;

import java.util.List;

/**
 * Player decisions into the engine. Every command is fully validated before any
 * state changes; an illegal command throws IllegalCommandException with a reason
 * and leaves the state untouched. Paths list the hexes entered, in order,
 * excluding the starting hex.
 */
public sealed interface Command {
    /** Player B tries to seize the initiative (costs 1 stored CAP). Only in the seize phase. */
    record AttemptSeizeInitiative() implements Command {}
    record DeclineSeizeInitiative() implements Command {}

    record MoveUnit(int unitId, List<Hex> path) implements Command {
        public MoveUnit { path = List.copyOf(path); }
    }
    /**
     * Escape off the map from a scenario exit hex (exit-hex directive): a Move
     * action (normal Move CAP cost, counts as the unit's action) that removes
     * the unit from play without eliminating it. No hex is entered, so the
     * exit step itself triggers no Ambush.
     */
    record EscapeUnit(int unitId) implements Command {}
    /** Fire combat at the enemy units in targetHex (range/LOS/nearest-target validated). */
    record Fire(int unitId, Hex targetHex) implements Command {}
    /** Skirmish action: move 1 hex and fire, in either order. targetHex may be null if only moving. */
    record Skirmish(int unitId, boolean fireFirst, List<Hex> path, Hex targetHex) implements Command {
        public Skirmish { path = List.copyOf(path); }
    }
    record CloseCombat(int unitId, Hex targetHex) implements Command {}
    /** Charge: path ends adjacent to targetHex. See Engine: sequence not yet implemented (plan 6.5). */
    record Charge(int unitId, Hex targetHex, List<Hex> path) implements Command {
        public Charge { path = List.copyOf(path); }
    }
    record MoveLeader(int leaderId, List<Hex> path) implements Command {
        public MoveLeader { path = List.copyOf(path); }
    }
    /** Baggage train move: exactly 1 hex, BAGGAGE_MOVE CAP cost, no Swamp/River entry. */
    record MoveBaggage(int baggageId, List<Hex> path) implements Command {
        public MoveBaggage { path = List.copyOf(path); }
    }
    record Rally(int leaderId, int unitId) implements Command {}
    /**
     * Army Commander CAP reduction (plan 6.7): once per turn, a unit that begins the
     * turn in the AC's hex gets its next CAP-costing action discounted by 1 CAP.
     * PROVISIONAL interpretation of the exact mechanics; verify against rulebook.
     */
    record UseCapReduction(int unitId) implements Command {}
    /**
     * Optional Jacobite Highland Move: for 4 CAP, each listed Highlander
     * moves 1 hex (hard limit). Moves are "unitId:HEX" strings.
     */
    record HighlandMove(List<String> moves) implements Command {
        public HighlandMove { moves = List.copyOf(moves); }
    }
    record EndTurn() implements Command {}
    /** Answer to the current PendingDecision; optionIndex indexes its legalOptions(). */
    record ResolveDecision(int optionIndex) implements Command {}
}
