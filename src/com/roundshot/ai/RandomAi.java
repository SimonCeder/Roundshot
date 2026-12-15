package com.roundshot.ai;

import com.roundshot.core.Command;
import com.roundshot.core.GameState;
import com.roundshot.core.SeededRng;
import com.roundshot.core.Side;

import java.util.List;

/**
 * EndTurn-biased uniform random agent: permanent benchmark baseline
 * (docs/AI_PLAN.md section 10, Phase B). The bias lets games develop
 * instead of spending every CAP on random wandering.
 */
public final class RandomAi implements AiPlayer {
    private final Side side;
    private final SeededRng rng;

    public RandomAi(Side side, long aiSeed) {
        this.side = side;
        this.rng = new SeededRng(aiSeed ^ side.name().hashCode());
    }

    @Override public Side side() { return side; }

    @Override
    public Command choose(GameState state, List<Command> legal, long budgetMillis) {
        if (legal.size() == 1) return legal.get(0);
        List<Command> nonEnd = legal.stream()
                .filter(c -> !(c instanceof Command.EndTurn)).toList();
        boolean hasEnd = nonEnd.size() < legal.size();
        if (hasEnd && (nonEnd.isEmpty() || rng.rollD10() < 2)) {
            // A seize attempt is just another legal way to end the turn:
            // take it half the time it is offered, so the baseline
            // exercises the rule.
            return legal.contains(new Command.EndTurn(true)) && rng.rollD10() < 5
                    ? new Command.EndTurn(true) : new Command.EndTurn();
        }
        List<Command> pool = nonEnd.isEmpty() ? legal : nonEnd;
        return pool.get(Math.floorMod(rng.rollD10() * 31 + rng.rollD6(), pool.size()));
    }

    @Override
    public String planOneLiner(GameState state) {
        return side + " plan: (random baseline)";
    }
}
