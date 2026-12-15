package com.roundshot.core;

import java.util.Objects;

/** A scenario-defined side (e.g. REBELS, ROYALISTS). Sides are names from scenario data, not a fixed enum. */
public record Side(String name) {
    public Side { Objects.requireNonNull(name); if (name.isBlank()) throw new IllegalArgumentException("blank side"); }
    @Override public String toString() { return name; }
}
