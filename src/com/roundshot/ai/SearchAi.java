package com.roundshot.ai;

import com.roundshot.core.Command;
import com.roundshot.core.GameState;
import com.roundshot.core.SeededRng;
import com.roundshot.core.Side;

import java.util.List;

/**
 * The Roundshot AI: win model + plan layer and tactical CAP layer.
 * {@link AiDifficulty#NORMAL} is greedy 1-activation with the full plan.
 * {@link AiDifficulty#HARD} is the search-tier implementation: wider
 * candidate evaluation, deterministic work tiers under a safety deadline,
 * full Monte Carlo finalist evaluation with common random numbers, folded
 * CAP-reduction declarations and an end-of-own-turn continuation value.
 * There is no reaction layer: defender reactions are an engine rule
 * sampled inside every simulation, so this AI is only ever asked for its
 * own turn -- activations, its own pending re-aim/advance/replacement
 * choices, and whether to end with a seize attempt, which the tactician
 * prices exactly.
 */
public final class SearchAi implements AiPlayer {
    private final Side side;
    private final AiDifficulty difficulty;
    private final AiWeights weights;
    private final AiHints hints;
    private final SeededRng rng;
    private final SearchTactician tactician;
    private final boolean historicalPlan;
    private final PhaseTracker phaseTracker = new PhaseTracker();

    private Plan cachedPlan;
    private int cachedPlanTurn = -1;
    private double cachedPlanVp = Double.NaN;
    private double cachedPlanOpponentVp = Double.NaN;
    private long cachedPlanLeaderSignature = Long.MIN_VALUE;
    private String cachedPlanPhaseLabel;

    public SearchAi(Side side, AiDifficulty difficulty, long aiSeed,
                AiWeights weights, AiHints hints) {
        this(side, difficulty, aiSeed, weights, hints, true);
    }

    /**
     * @param historicalPlan when true, phase-sequenced historical hint
     *        plans (where a scenario defines one) drive this AI; when
     *        false only the plain free-play hints apply. Scenarios
     *        without a historical plan are unaffected either way.
     */
    public SearchAi(Side side, AiDifficulty difficulty, long aiSeed,
                AiWeights weights, AiHints hints, boolean historicalPlan) {
        this.historicalPlan = historicalPlan;
        this.side = side;
        this.difficulty = difficulty;
        this.weights = weights;
        this.hints = hints;
        this.rng = new SeededRng(aiSeed ^ (side.name().hashCode() * 0x9E3779B97F4A7C15L)
                // Master shares Hard's stream: the tier is more work only.
                ^ ((difficulty == AiDifficulty.MASTER ? AiDifficulty.HARD : difficulty).ordinal() * 0x2545F4914F6CDD1DL));
        this.tactician = new SearchTactician(weights, hints, rng, historicalPlan,
                difficulty == AiDifficulty.MASTER);
    }

    @Override public Side side() { return side; }
    public AiDifficulty difficulty() { return difficulty; }
    public boolean historicalPlan() { return historicalPlan; }
    public PhaseTracker phaseTracker() { return phaseTracker; }

    /** Forgets any pending CAP-reduction follow-through after undo/load. */
    public void clearPendingReducedAction() {
        tactician.clearPendingReducedAction();
    }

    @Override
    public Command choose(GameState state, List<Command> legal, long budgetMillis) {
        if (legal.isEmpty()) throw new IllegalStateException("No legal commands");
        if (legal.size() == 1) return legal.get(0);
        Plan plan = plan(state);
        long profileT0 = System.nanoTime();
        Command choice;
        tactician.startDeadline(budgetMillis);
        if (state.pending() != null) {
            int samples = difficulty == AiDifficulty.MASTER ? 48
                    : budgetMillis >= 1500 ? 24 : budgetMillis >= 600 ? 12 : 9;
            int option = tactician.choosePendingOption(state, side, plan,
                    samples, rng.state() + state.turn() * 131L, 0);
            choice = new Command.ResolveDecision(
                    Math.min(option, legal.size() - 1));
        } else if (difficulty == AiDifficulty.HARD || difficulty == AiDifficulty.MASTER) {
            choice = tactician.chooseSearch(state, legal, side, plan, budgetMillis);
        } else {
            long deadline = System.currentTimeMillis() + Math.max(30, budgetMillis);
            choice = tactician.chooseGreedy(state, legal, side, plan, deadline);
        }
        if (System.getProperty("rs.profile") != null) {
            long ms = (System.nanoTime() - profileT0) / 1_000_000;
            if (ms >= 400) {
                System.err.printf("SLOW %d ms budget=%d scenario=%s turn=%d phase=%s "
                                + "pending=%s legal=%d cap=%d choice=%s%n",
                        ms, budgetMillis, state.scenario().name(), state.turn(),
                        state.phase(),
                        state.pending() == null ? "-"
                                : state.pending().getClass().getSimpleName(),
                        legal.size(), state.capAvailable(),
                        choice.getClass().getSimpleName());
            }
        }
        tactician.clearDeadline();
        // Contract: return a member of legal. Fall back defensively.
        if (!legal.contains(choice)) {
            for (Command c : legal) {
                if (c.getClass().equals(choice.getClass())) return c;
            }
            return legal.stream()
                    .filter(c -> c instanceof Command.EndTurn)
                    .findFirst().orElse(legal.get(0));
        }
        return choice;
    }

    /**
     * Current plan, rebuilt on revision triggers (plan section 6.4): new
     * game turn, VP scored by either side, a leader death, or first use.
     */
    public Plan plan(GameState state) {
        double vp = state.totalVp(side);
        double opponentVp = state.totalVp(state.scenario().otherSide(side));
        long leaderSignature = state.leaders().stream()
                .mapToLong(l -> l.alive() ? (1L << (l.id() % 60)) : 0L)
                .reduce(0L, (x, y) -> x | y);
        // Phase resolution first: a phase can complete/abandon without a
        // VP or turn change (redoubt cleared by a retreat), so the phase
        // label is part of the cache key.
        AiHints.ForSide effective = phaseTracker.resolve(state, side,
                hints.forSide(state.scenario().name(), side), historicalPlan);
        if (cachedPlan == null || cachedPlanTurn != state.turn()
                || vp != cachedPlanVp || opponentVp != cachedPlanOpponentVp
                || leaderSignature != cachedPlanLeaderSignature
                || !java.util.Objects.equals(effective.activePhaseLabel(),
                        cachedPlanPhaseLabel)) {
            cachedPlan = Plan.build(state, side, weights, effective);
            cachedPlanTurn = state.turn();
            cachedPlanVp = vp;
            cachedPlanOpponentVp = opponentVp;
            cachedPlanLeaderSignature = leaderSignature;
            cachedPlanPhaseLabel = effective.activePhaseLabel();
        }
        return cachedPlan;
    }

    @Override
    public String planOneLiner(GameState state) {
        return plan(state).oneLiner();
    }
}
