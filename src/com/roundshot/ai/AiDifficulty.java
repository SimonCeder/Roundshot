package com.roundshot.ai;

/**
 * The two AI difficulties (owner decision 2026-12-12, docs/AI_PLAN.md §13):
 * {@link #NORMAL} is the best simple AI (full plan layer + greedy
 * tactician with exact reaction and seize pricing, fast); {@link #HARD} is
 * the search tier (wider Monte Carlo finalists, winner's-curse re-ranking
 * and an end-of-turn continuation value, up to 3 s per activation). No
 * Easy, no blunders,
 * no cheating: difficulty is decision quality only.
 */
public enum AiDifficulty {
    NORMAL("AI (Normal)", 900),
    HARD("AI (Hard)", 3000),
    /** Experimental: Hard search with a much wider deterministic work tier. */
    MASTER("AI (Master, experimental)", 10000);

    private final String label;
    private final int defaultBudgetMillis;

    AiDifficulty(String label, int defaultBudgetMillis) {
        this.label = label;
        this.defaultBudgetMillis = defaultBudgetMillis;
    }

    public String label() { return label; }

    /** Wall-clock budget per activation decision in the UI. */
    public int defaultBudgetMillis() { return defaultBudgetMillis; }
}
