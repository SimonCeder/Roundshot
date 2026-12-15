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
     * Chooses the next command for this side: activation, pending reaction
     * or seize-initiative decision, whichever is currently open.
     *
     * @param budgetMillis wall-clock budget for this decision
     */
    Command choose(GameState state, List<Command> legal, long budgetMillis);

    Side side();

    /** One-line description of the current plan, for the sidebar/log. */
    String planOneLiner(GameState state);
}
