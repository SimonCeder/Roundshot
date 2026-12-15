package com.roundshot.ai;

import com.roundshot.core.GameState;
import com.roundshot.core.Side;

import java.util.ArrayList;
import java.util.List;

/**
 * Runtime state of one side's phase-sequenced historical plan
 * (see {@link AiHints}): which phase is active, when it started (for the
 * loss budget), and which phases were completed or abandoned.
 *
 * <p>The tracker only ever moves forward — an abandoned phase (deadline
 * passed or loss budget spent before its success condition) is never
 * re-entered, so the AI cannot oscillate back into a failed plan
 * (hysteresis, owner request 2026-12-13). Success advances to the next
 * phase; abandonment drops to the fallback phase when one is defined.
 *
 * <p>State is small and serialisable ({@link #exportState()} /
 * {@link #importState(String)}) so save/load and undo restore it exactly;
 * replaying a save's command history does not need it because the
 * commands themselves are recorded.
 */
public final class PhaseTracker {

    private int index = 0;               // into the non-fallback phases
    private boolean inFallback = false;
    private boolean finished = false;    // past the last phase: plain hints
    private double phaseStartOpponentVp = Double.NaN;
    private String abandonedFrom;        // label of last abandoned phase
    private final List<String> completed = new ArrayList<>();
    private final List<String> abandoned = new ArrayList<>();

    /**
     * Advances the tracker against the live state and returns the
     * effective hints for planning. Idempotent for an unchanged state.
     * With {@code historicalEnabled} false (toggle off) or no phases,
     * returns the plain free-play hints and leaves the tracker untouched.
     */
    public AiHints.ForSide resolve(GameState state, Side side,
                                   AiHints.ForSide hints,
                                   boolean historicalEnabled) {
        if (!historicalEnabled || !hints.hasHistoricalPlan()) {
            return hints.withoutPhases();
        }
        List<AiHints.Phase> phases = hints.phases().stream()
                .filter(p -> !p.fallback()).toList();
        AiHints.Phase fallback = hints.phases().stream()
                .filter(AiHints.Phase::fallback).findFirst().orElse(null);
        if (finished) return hints.withoutPhases();
        if (inFallback) {
            return fallback == null ? hints.withoutPhases()
                    : hints.withPhase(fallback, abandonedFrom);
        }
        Side opponent = state.scenario().otherSide(side);
        double opponentVp = state.vpFromEliminations(opponent);
        while (index < phases.size()) {
            AiHints.Phase phase = phases.get(index);
            if (Double.isNaN(phaseStartOpponentVp)) {
                phaseStartOpponentVp = opponentVp;
            }
            if (succeeded(state, side, phase)) {
                completed.add(phase.label());
                index++;
                phaseStartOpponentVp = opponentVp;
                abandonedFrom = null;
                continue;
            }
            boolean deadlineMissed = phase.deadlineTurn() != null
                    && state.turn() > phase.deadlineTurn();
            boolean lossBudgetSpent = phase.maxLossVp() != null
                    && opponentVp - phaseStartOpponentVp >= phase.maxLossVp() - 1e-9;
            if (deadlineMissed || lossBudgetSpent) {
                abandoned.add(phase.label()
                        + (deadlineMissed ? " (deadline)" : " (losses)"));
                abandonedFrom = phase.label();
                if (fallback != null) {
                    inFallback = true;
                    return hints.withPhase(fallback, abandonedFrom);
                }
                index++;
                phaseStartOpponentVp = opponentVp;
                continue;
            }
            return hints.withPhase(phase, null);
        }
        finished = true;
        return hints.withoutPhases();
    }

    private boolean succeeded(GameState state, Side side, AiHints.Phase phase) {
        boolean any = false;
        if (phase.untilTurn() != null) {
            any = true;
            if (state.turn() <= phase.untilTurn()) return false;
        }
        if (phase.untilHexCleared() != null) {
            any = true;
            boolean enemyThere = state.units().stream().anyMatch(u ->
                    u.alive() && !u.side().equals(side)
                            && u.hex().equals(phase.untilHexCleared()));
            if (enemyThere) return false;
        }
        return any;
    }

    public List<String> completedPhases() { return List.copyOf(completed); }
    public List<String> abandonedPhases() { return List.copyOf(abandoned); }
    public boolean inFallback() { return inFallback; }
    public boolean finished() { return finished; }
    public int phaseIndex() { return index; }

    /** Compact serial form for save files / undo snapshots. */
    public String exportState() {
        return index + ";" + (inFallback ? 1 : 0) + ";" + (finished ? 1 : 0)
                + ";" + (Double.isNaN(phaseStartOpponentVp)
                        ? "nan" : phaseStartOpponentVp)
                + ";" + (abandonedFrom == null ? "-" : abandonedFrom)
                + ";" + String.join(",", completed)
                + ";" + String.join(",", abandoned);
    }

    public void importState(String text) {
        if (text == null || text.isBlank()) return;
        String[] parts = text.split(";", -1);
        if (parts.length < 7) return;
        try {
            index = Integer.parseInt(parts[0]);
            inFallback = parts[1].equals("1");
            finished = parts[2].equals("1");
            phaseStartOpponentVp = parts[3].equals("nan")
                    ? Double.NaN : Double.parseDouble(parts[3]);
            abandonedFrom = parts[4].equals("-") ? null : parts[4];
            completed.clear();
            abandoned.clear();
            if (!parts[5].isEmpty()) completed.addAll(List.of(parts[5].split(",")));
            if (!parts[6].isEmpty()) abandoned.addAll(List.of(parts[6].split(",")));
        } catch (RuntimeException ignored) {
            // A corrupt tracker line must not break loading a save.
        }
    }
}
