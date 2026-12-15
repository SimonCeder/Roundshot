package com.roundshot.core;

/** Battle-chart columns. FIRE1/2/3 are fire combat at range 1/2/3. */
public enum CombatKind {
    FIRE1, FIRE2, FIRE3, CLOSE, CHARGE, DEFENSIVE;

    public static CombatKind fireAtRange(int range) {
        return switch (range) {
            case 1 -> FIRE1;
            case 2 -> FIRE2;
            case 3 -> FIRE3;
            default -> throw new IllegalArgumentException("Fire range out of bounds: " + range);
        };
    }
    public boolean isFire() { return this == FIRE1 || this == FIRE2 || this == FIRE3; }
    public int fireRange() {
        return switch (this) { case FIRE1 -> 1; case FIRE2 -> 2; case FIRE3 -> 3; default -> -1; };
    }
}
