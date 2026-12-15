package com.roundshot.core;

import java.util.ArrayDeque;
import java.util.Deque;

/** Dice source for tests: returns queued raw values, validating the range for each die. */
public final class ScriptedDice implements DiceSource {
    private final Deque<Integer> queue = new ArrayDeque<>();

    public ScriptedDice(int... values) { for (int v : values) queue.addLast(v); }
    public ScriptedDice add(int... values) { for (int v : values) queue.addLast(v); return this; }
    public int remaining() { return queue.size(); }

    private int next(String die, int lo, int hi) {
        Integer v = queue.pollFirst();
        if (v == null) throw new IllegalStateException("ScriptedDice exhausted rolling " + die);
        if (v < lo || v > hi) throw new IllegalStateException("Scripted " + die + " value out of range: " + v);
        return v;
    }

    @Override public int rollD6() { return next("D6", 1, 6); }
    @Override public int rollD10() { return next("D10", 0, 9); }
}
