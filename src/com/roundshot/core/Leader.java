package com.roundshot.core;

/**
 * A leader counter. Leaders are not units: they stack without limit and have their
 * own displacement / casualty / rally rules. Both counter ratings are stored
 * (Army Commander side and Subordinate side); {@link #rating()} is the rating for
 * the leader's current role.
 */
public final class Leader {
    public enum Role { ARMY_COMMANDER, SUBORDINATE }

    private final int id;
    private final String name;
    private final Side side;
    private final String nationality;
    private final int armyCommanderRating;
    private final int subordinateRating;
    private final boolean charismatic;
    /** Exempt from the foreign-leaders rule: benefits ignore unit nationality. */
    private final boolean foreignLeaderExempt;
    private Role role;
    private Hex hex;
    private boolean actedThisTurn;
    private boolean eliminated;
    // Per-turn activity flags for Army Commander CAP storage (plan 6.7).
    /** Hex this leader entered impassable terrain from; see Unit. */
    private Hex impassableEntryHex;
    private boolean movedThisTurn;
    private boolean ralliedThisTurn;
    private boolean foughtThisTurn;

    public Leader(int id, String name, Side side, String nationality, int rating, int subordinateRating,
                  Role role, boolean charismatic, Hex hex, boolean foreignLeaderExempt) {
        this.id = id; this.name = name; this.side = side; this.nationality = nationality;
        this.foreignLeaderExempt = foreignLeaderExempt;
        // Scenario data gives "rating" for the leader's starting role and the other
        // side of the counter as subordinateRating. Normalise to both values.
        if (role == Role.ARMY_COMMANDER) {
            this.armyCommanderRating = rating; this.subordinateRating = subordinateRating;
        } else {
            this.subordinateRating = rating; this.armyCommanderRating = subordinateRating;
        }
        this.role = role; this.charismatic = charismatic; this.hex = hex;
    }

    public Leader copy() {
        Leader l = new Leader(id, name, side, nationality,
                role == Role.ARMY_COMMANDER ? armyCommanderRating : subordinateRating,
                role == Role.ARMY_COMMANDER ? subordinateRating : armyCommanderRating,
                role, charismatic, hex, foreignLeaderExempt);
        l.actedThisTurn = actedThisTurn; l.eliminated = eliminated;
        l.movedThisTurn = movedThisTurn; l.ralliedThisTurn = ralliedThisTurn; l.foughtThisTurn = foughtThisTurn;
        l.impassableEntryHex = impassableEntryHex;
        return l;
    }

    public int id() { return id; }
    public String name() { return name; }
    public Side side() { return side; }
    public String nationality() { return nationality; }
    public int rating() { return role == Role.ARMY_COMMANDER ? armyCommanderRating : subordinateRating; }
    public int armyCommanderRating() { return armyCommanderRating; }
    public int subordinateRating() { return subordinateRating; }
    public Role role() { return role; }
    public boolean isArmyCommander() { return role == Role.ARMY_COMMANDER; }
    public boolean charismatic() { return charismatic; }
    public boolean foreignLeaderExempt() { return foreignLeaderExempt; }
    public Hex hex() { return hex; }
    public boolean actedThisTurn() { return actedThisTurn; }
    public boolean eliminated() { return eliminated; }
    public boolean alive() { return !eliminated; }
    public boolean movedThisTurn() { return movedThisTurn; }
    public boolean ralliedThisTurn() { return ralliedThisTurn; }
    public boolean foughtThisTurn() { return foughtThisTurn; }
    /** VP awarded to the enemy when this leader is eliminated (plan 6.8). */
    public double vpValue() { return rating() >= 3 ? 2.0 : 1.0; }

    void setRole(Role role) { this.role = role; }
    void setHex(Hex hex) { this.hex = hex; }
    void setActedThisTurn(boolean v) { actedThisTurn = v; }
    void setEliminated(boolean v) { eliminated = v; }
    void setMovedThisTurn(boolean v) { movedThisTurn = v; }
    void setRalliedThisTurn(boolean v) { ralliedThisTurn = v; }
    void setFoughtThisTurn(boolean v) { foughtThisTurn = v; }
    public Hex impassableEntryHex() { return impassableEntryHex; }
    void setImpassableEntryHex(Hex hex) { impassableEntryHex = hex; }

    @Override public String toString() {
        return name + "(" + side + "," + nationality + ",rating" + rating() + "," + role + "@" + hex + (eliminated ? ",eliminated" : "") + ")";
    }
}
