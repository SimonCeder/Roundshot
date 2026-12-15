package com.roundshot.core;

/**
 * A baggage / supply train (core rules: a VP marker designated as the baggage
 * train by the scenario). It is neither a unit nor a leader: it occupies one
 * stacking slot in its hex, may never stack with Infantry-class units, moves
 * 1 hex for the BAGGAGE_MOVE CAP cost (Actions Table: 2 CAP) and may not enter
 * Swamp or River (Bridge is allowed). When an enemy unit enters its hex it is
 * destroyed and the entering unit's side scores its VP permanently. It is not
 * a combat target and does not block line of sight.
 */
public final class BaggageTrain {
    private final int id;
    private final Side side;
    private final String nationality;
    private final double vp;
    private Hex hex;
    private boolean destroyed;
    private boolean actedThisTurn;
    /** Hex this train entered impassable terrain from; see Unit. */
    private Hex impassableEntryHex;

    public BaggageTrain(int id, Side side, String nationality, double vp, Hex hex) {
        this.id = id; this.side = side; this.nationality = nationality;
        this.vp = vp; this.hex = hex;
    }

    public BaggageTrain copy() {
        BaggageTrain b = new BaggageTrain(id, side, nationality, vp, hex);
        b.destroyed = destroyed; b.actedThisTurn = actedThisTurn;
        b.impassableEntryHex = impassableEntryHex;
        return b;
    }

    public int id() { return id; }
    public Side side() { return side; }
    public String nationality() { return nationality; }
    public double vp() { return vp; }
    public Hex hex() { return hex; }
    public boolean destroyed() { return destroyed; }
    public boolean alive() { return !destroyed; }
    public boolean actedThisTurn() { return actedThisTurn; }

    void setHex(Hex hex) { this.hex = hex; }
    void setDestroyed(boolean v) { destroyed = v; }
    void setActedThisTurn(boolean v) { actedThisTurn = v; }
    public Hex impassableEntryHex() { return impassableEntryHex; }
    void setImpassableEntryHex(Hex hex) { impassableEntryHex = hex; }

    @Override public String toString() {
        return "Baggage#" + id + "(" + side + "," + nationality + ",VP" + vp + "@" + hex
                + (destroyed ? ",destroyed" : "") + ")";
    }
}
