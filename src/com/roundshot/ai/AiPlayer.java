package com.roundshot.ai;

import com.roundshot.core.Command;
import com.roundshot.core.GameState;
import com.roundshot.core.Side;

import java.util.List;

/**
 * One AI-controlled side (docs/AI_PLAN.md section 3.1). The controller hands
 * over a <em>copy</em> of the state and the enumerated legal commands; the
 * AI returns a member of {@code legal}. It never receives the game RNG, so
 * it cannot peek at future dice, and its own seeded stream makes decisions
 * reproducible from the save file.
 */
public interface AiPlayer {
    /**
     * Chooses the next command for this side's own turn: an activation,
     * its own pending decision (re-aiming fire, advancing, Army Commander
     * replacement), or ending the turn, with or without a seize attempt.
     * The opponent's turn never asks this side anything.
     *
     * @param budgetMillis wall-clock budget for this decision
     */
    Command choose(GameState state, List<Command> legal, long budgetMillis);

    Side side();

    /** One-line description of the current plan, for the sidebar/log. */
    String planOneLiner(GameState state);
}
