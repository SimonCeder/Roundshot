package com.roundshot.core;

/** A unit counter. MP is a plain integer (the physical counter flip is not modelled). */
public final class Unit {
    private final int id;
    private final UnitType type;
    private final Side side;
    private final String nationality;
    private final int startMp;
    private final double vp;
    private final boolean specific;
    /** Optional display name (regiment/formation), or null. Display only. */
    private final String name;
    private int mp;
    private Hex hex;
    private boolean actedThisTurn;
    private boolean eliminated;
    /** Escaped off the map via a scenario exit hex: removed from play, NOT eliminated. */
    private boolean escaped;
    /**
     * Hex this unit entered impassable terrain from (scenario impassable
     * rule: may enter, may not cross), or null when not in impassable
     * terrain or when it started there (first exit then unrestricted).
     */
    private Hex impassableEntryHex;

    public Unit(int id, UnitType type, Side side, String nationality, int mp, double vp, Hex hex, boolean specific) {
        this(id, type, side, nationality, mp, vp, hex, specific, null);
    }

    public Unit(int id, UnitType type, Side side, String nationality, int mp, double vp, Hex hex,
                boolean specific, String name) {
        this.id = id; this.type = type; this.side = side; this.nationality = nationality;
        this.mp = mp; this.startMp = mp; this.vp = vp; this.hex = hex; this.specific = specific;
        this.name = name;
    }

    public Unit copy() {
        Unit u = new Unit(id, type, side, nationality, startMp, vp, hex, specific, name);
        u.mp = mp; u.actedThisTurn = actedThisTurn; u.eliminated = eliminated; u.escaped = escaped;
        u.impassableEntryHex = impassableEntryHex;
        return u;
    }

    public int id() { return id; }
    public UnitType type() { return type; }
    public UnitClass unitClass() { return type.unitClass(); }
    public Side side() { return side; }
    public String nationality() { return nationality; }
    public int mp() { return mp; }
    public int startMp() { return startMp; }
    public double vp() { return vp; }
    public Hex hex() { return hex; }
    public boolean specific() { return specific; }
    /** Optional display name, or null for an unnamed generic counter. */
    public String name() { return name; }
    public boolean actedThisTurn() { return actedThisTurn; }
    public boolean eliminated() { return eliminated; }
    public boolean escaped() { return escaped; }
    /** On the board and in play: neither eliminated nor escaped off the map. */
    public boolean alive() { return !eliminated && !escaped; }

    void setMp(int mp) { this.mp = mp; }
    void setHex(Hex hex) { this.hex = hex; }
    void setActedThisTurn(boolean v) { actedThisTurn = v; }
    void setEliminated(boolean v) { eliminated = v; }
    void setEscaped(boolean v) { escaped = v; }
    public Hex impassableEntryHex() { return impassableEntryHex; }
    void setImpassableEntryHex(Hex hex) { impassableEntryHex = hex; }

    @Override public String toString() {
        return type.code() + "#" + id + "(" + side + "," + nationality + ",MP" + mp + "@" + hex + (eliminated ? ",eliminated" : escaped ? ",escaped" : "") + ")";
    }
}
