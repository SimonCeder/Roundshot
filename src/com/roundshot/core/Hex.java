package com.roundshot.core;

/** Axial hex coordinate. Board labels (A1..M9, minus nonexistent M2/M4/M6/M8)
 * are converted by {@link HexGrid}. */
public record Hex(int q, int r) {
    @Override public String toString() { return HexGrid.label(this); }
}
