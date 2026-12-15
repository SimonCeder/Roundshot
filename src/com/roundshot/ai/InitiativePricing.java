package com.roundshot.ai;

import com.roundshot.core.Command;
import com.roundshot.core.Engine;
import com.roundshot.core.GameState;
import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Leader;
import com.roundshot.core.SeededRng;
import com.roundshot.core.Side;
import com.roundshot.core.Unit;

import java.util.List;

/**
 * Exact pricing of the end-of-turn seize-initiative option, shared by the
 * Normal and Hard tacticians so the two tiers cannot drift apart on it.
 *
 * <p>Rules recap (see Engine.canAttemptSeize): the side that acted second
 * may end its turn with {@code EndTurn(true)}, spending 1 remaining current
 * CAP -- CAP that would otherwise be discarded, since Army Commander
 * storage is the commander's rating if he stayed idle, not the leftover
 * pool -- for a D6+rating roll against the holder, at most the Army
 * Commander's rating of attempts per commander. Success means acting first
 * next game turn, i.e. two own turns in a row with no enemy turn between.
 *
 * <p>The roll itself is never Monte Carlo sampled in candidate scoring:
 * a Bernoulli outcome in a 2-4 sample screen is mostly noise, and the
 * extra dice would also desynchronise the common random numbers of the
 * turn boundary that follows. Instead {@code EndTurn(true)} is simulated
 * as the plain end of turn ({@link #simulationCommand}) and the exact
 * expectation is added analytically:
 *
 * <pre>net = P(success) * V(acting first) - attempt cost</pre>
 *
 * with P from Engine.seizeSuccessProbability (the engine's own pipeline),
 * V a situational value of the double turn, and the attempt cost the
 * option value of a scarce attempt (see below) plus the small
 * attempts-left term the evaluator would have dropped. The evaluator
 * deliberately has no initiative-holder term: the holder is constant
 * through a side's own turn, so such a term could only act at this same
 * boundary, where this class already prices it once.
 *
 * <p>CAP shadow price: every candidate is credited with the seize option
 * it leaves behind ({@link #adjustment}). An activation that still leaves
 * at least 1 CAP keeps the option value {@code max(0, net)}; one that
 * spends the last CAP does not; {@code EndTurn(true)} collects {@code net}
 * itself and the plain {@code EndTurn} collects nothing. Crediting the
 * remaining option, rather than penalising the last CAP and also boosting
 * the seize, prices the reserve exactly once in every pairwise comparison
 * (cheap activation + seize vs expensive activation vs ending now), on
 * top of the plan's generic per-CAP lambda. Because the greedy layer
 * re-decides after every activation, this marginal price is all the
 * lookahead the reserve needs: early activations that leave CAP to spare
 * are untouched, and the decision that would spend the last CAP faces the
 * full option value.
 *
 * <p>Attempt scarcity is an optimal-stopping cost, not a flat fee: an
 * attempt is worth spending only when this turn's double turn beats the
 * best use expected later. The cost is the exact success probability
 * times a reference future value, scaled by how few attempts remain
 * against the end-of-turn opportunities still to come, and it falls to
 * zero when attempts would otherwise expire unused (at least as many
 * attempts left as future opportunities, or no future opportunity). A
 * quiet first turn therefore does not burn one of two attempts just
 * because a CAP happened to be left over, while the last chance is taken
 * whenever the double turn is worth anything.
 *
 * <p>The plain end of turn is the zero of candidate scoring, for the
 * same reason. Simulating it and charging the boundary evaluation --
 * the clock advancing, the opponent's units becoming unacted, stored
 * CAP being consumed, about half an evaluation unit in Kalisz -- only
 * to the end of turn, while every activation sequence pays that same
 * boundary when it ends, made ending the turn look worse than almost
 * any activation: the AI spent its last CAP whatever the reserve was
 * worth, and could never cash a seize in. A non-terminal end of turn
 * therefore scores its seize expectation against a zero baseline, and
 * an activation has to beat the plan's CAP shadow price, as the lambda
 * framework always intended. A terminal end of turn (a victory group
 * met, or the last side turn of the last game turn) is simulated for
 * real, so winning now, or the timeout, still dominates. Rollouts that
 * close every root's turn and evaluate at the same boundary keep the
 * real boundary evaluation, where it is common to all roots.
 *
 * <p>All constants are in the evaluator's VP-equivalent units and are
 * unvalidated starting values (the {@code initiative} AI weight scales V
 * for tuning); no strength claim is made for them yet.
 */
final class InitiativePricing {
    /** Reference value of the best future double turn, for attempt scarcity. */
    private static final double FUTURE_REFERENCE_VALUE = 0.27;

    private final int capAvailable;
    private final boolean eligible;
    private final double successProbability;
    private final double initiativeValue;
    private final double attemptCost;
    private final double netAttemptValue;

    InitiativePricing(GameState state, Side side, Plan plan, AiWeights weights) {
        this.capAvailable = state.capAvailable();
        Engine engine = new Engine(state, new SeededRng(1));
        // canAttemptSeize covers: second side, a next game turn, 1 CAP
        // left, Army Commander alive, attempts left, nothing pending.
        this.eligible = state.activeSide().equals(side) && engine.canAttemptSeize();
        if (!eligible) {
            this.successProbability = 0.0;
            this.initiativeValue = 0.0;
            this.attemptCost = 0.0;
            this.netAttemptValue = 0.0;
            return;
        }
        this.successProbability = engine.seizeSuccessProbability();
        this.initiativeValue = weights.initiative()
                * valueOfActingFirst(state, side, plan);
        Leader ac = state.armyCommander(side);
        int attemptsLeft = ac.rating() - state.seizeAttemptsUsed(side);
        // End-of-turn opportunities after this one, if this side stayed
        // second every game turn (a success hands the chance to the
        // opponent, who may hand it back; this is the simple bound).
        int futureOpportunities = Math.max(0,
                state.scenario().turns() - state.turn() - 1);
        double scarcity = 0.0;
        if (futureOpportunities > 0 && attemptsLeft <= futureOpportunities) {
            double pressure = Math.max(0.0, Math.min(1.0,
                    1.0 - (attemptsLeft - 1.0) / futureOpportunities));
            scarcity = successProbability * FUTURE_REFERENCE_VALUE * pressure;
        }
        // Plus the attempts-left term the evaluator drops once the attempt
        // is really spent; the plain-end-turn simulation still contains it.
        this.attemptCost = scarcity + Evaluator.SEIZE_ATTEMPT_EVAL * weights.cap();
        this.netAttemptValue = successProbability * initiativeValue - attemptCost;
    }

    boolean eligible() { return eligible; }
    double successProbability() { return successProbability; }
    double initiativeValue() { return initiativeValue; }
    double attemptCost() { return attemptCost; }
    double netAttemptValue() { return netAttemptValue; }

    /** Value of still being able to attempt at the end of this turn. */
    double reserveValue() { return eligible ? Math.max(0.0, netAttemptValue) : 0.0; }

    /**
     * Score adjustment for one candidate: the seize expectation it
     * collects or leaves behind. {@code actualCapCost} is the cost really
     * paid (after a folded CAP-reduction declaration, where the tactician
     * folds one), because that is what decides whether 1 CAP survives.
     * EndTurn candidates carry cap cost 0 in candidate scoring -- the
     * seize CAP would otherwise be discarded, and its opportunity cost is
     * exactly the reserve comparison this adjustment makes.
     */
    double adjustment(Command command, int actualCapCost) {
        if (!eligible) return 0.0;
        if (command instanceof Command.EndTurn end) {
            return end.attemptSeize() ? netAttemptValue : 0.0;
        }
        return capAvailable - actualCapCost >= 1 ? reserveValue() : 0.0;
    }

    /**
     * The command to put through the engine in simulation: a seize attempt
     * is simulated as the plain end of turn, with its expectation added by
     * {@link #adjustment} instead of sampled. Everything else is itself.
     * (Full-turn rollouts that play on past the boundary are the exception:
     * there the engine rolls the attempt for real, so the double turn, or
     * its absence, is part of the sampled continuation.)
     */
    static Command simulationCommand(Command command) {
        return command instanceof Command.EndTurn end && end.attemptSeize()
                ? new Command.EndTurn() : command;
    }

    /**
     * True when ending the turn now ends the game: a victory group is
     * already met (checked at every end of turn), or this is the second
     * side turn of the last game turn (the timeout). Only then is the
     * end of turn simulated in candidate scoring instead of taken as the
     * zero baseline.
     */
    static boolean endTurnEndsGame(GameState state) {
        Side side = state.activeSide();
        return WinModel.victoryGroupMet(state, side)
                || WinModel.victoryGroupMet(state, state.scenario().otherSide(side))
                || (state.turnOrderIndex() == 1
                        && state.turn() >= state.scenario().turns());
    }

    /** A non-terminal end of turn: scored at the zero baseline, not simulated. */
    static boolean isBaselineEndTurn(GameState state, Command command) {
        return command instanceof Command.EndTurn && !endTurnEndsGame(state);
    }

    /** Constant evaluations for a baseline candidate (no variance either). */
    static double[] baselineEvals(int samples, double baseEval) {
        double[] evals = new double[samples];
        java.util.Arrays.fill(evals, baseEval);
        return evals;
    }

    /**
     * Situational value of acting first next game turn: a base tempo value
     * for two turns in a row (scaled by the CAP stream that double turn
     * will spend), raised by what the extra turn can actually do before
     * the enemy replies -- finish 1-MP enemies in reach, rally or pull
     * back own 1-MP units in contact, exploit a contact line, run units
     * off an exit -- and by what is at stake: either side close to its VP
     * threshold (victory is checked after each side turn, so moving first
     * can win, or pre-empt, before the reply), desperation, and the last
     * turns. Zero when a victory group is already met, because the game
     * then ends at this very end of turn and there is no next turn to lead.
     */
    private static double valueOfActingFirst(GameState state, Side side, Plan plan) {
        Side opponent = state.scenario().otherSide(side);
        if (WinModel.victoryGroupMet(state, side)
                || WinModel.victoryGroupMet(state, opponent)) {
            return 0.0;
        }
        WinModel.SideAnalysis a = plan != null && plan.side().equals(side)
                ? WinModel.refreshLight(plan.analysis(), state)
                : WinModel.analyse(state, side);
        WinModel.SideAnalysis o = plan != null && plan.side().equals(side)
                ? WinModel.refreshLight(plan.opponentAnalysis(), state)
                : WinModel.analyse(state, opponent);

        double capScale = Math.max(0.75, Math.min(1.25,
                WinModel.expectedCapPerTurn(state, side) / 6.0));
        double value = 0.18 * capScale + (a.isAttackerLike() ? 0.03 : 0.0);

        List<Unit> own = state.units().stream()
                .filter(u -> u.alive() && u.side().equals(side)).toList();
        List<Unit> enemy = state.units().stream()
                .filter(u -> u.alive() && u.side().equals(opponent)).toList();
        int inContact = 0, ownInDanger = 0, finishable = 0, nearExit = 0;
        for (Unit u : own) {
            int nearest = nearestDistance(u.hex(), enemy);
            if (nearest <= 2) inContact++;
            if (u.mp() == 1 && nearest <= 2) ownInDanger++;
            for (Hex exit : a.exitHexes()) {
                if (HexGrid.distance(u.hex(), exit) <= 2) { nearExit++; break; }
            }
        }
        for (Unit e : enemy) {
            if (e.mp() == 1 && nearestDistance(e.hex(), own) <= 3) finishable++;
        }
        value += 0.025 * Math.min(6, inContact);
        value += 0.06 * Math.min(3, finishable);
        value += 0.04 * Math.min(3, ownInDanger);
        value += 0.05 * Math.min(2, nearExit);

        value += thresholdUrgency(a, 0.20);
        value += thresholdUrgency(o, 0.16);
        value += 0.15 * a.desperation();
        int turnsAfterThis = state.scenario().turns() - state.turn();
        if (turnsAfterThis <= 2) value += 0.08;
        return Math.min(0.85, value);
    }

    /** Rises as a side's remaining VP need shrinks inside one good turn. */
    private static double thresholdUrgency(WinModel.SideAnalysis a, double weight) {
        if (!a.hasVpThreshold() || a.vpNeeded() <= 0 || a.vpNeeded() > 2.5) return 0.0;
        return weight * (1.0 - a.vpNeeded() / 3.0);
    }

    private static int nearestDistance(Hex hex, List<Unit> units) {
        int best = 99;
        for (Unit u : units) best = Math.min(best, HexGrid.distance(hex, u.hex()));
        return best;
    }
}
