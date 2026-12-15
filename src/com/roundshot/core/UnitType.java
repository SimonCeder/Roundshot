package com.roundshot.core;

/**
 * Unit types and their stacking class. Movement allowances and combat values are
 * chart data (data/charts/units.txt, battle-charts.txt), never hard-coded here.
 */
public enum UnitType {
    LI(UnitClass.INFANTRY),        // Line Infantry
    EL(UnitClass.INFANTRY),        // Elite Infantry
    GR(UnitClass.INFANTRY),        // Green Infantry (low-quality line)
    SK(UnitClass.LIGHT_FOOTMEN),   // Skirmisher
    DR(UnitClass.HORSEMEN),        // Dragoon
    CV(UnitClass.HORSEMEN),        // Cavalry
    HU(UnitClass.HORSEMEN),        // Hussar
    AR(UnitClass.CANNONS);         // Artillery

    private final UnitClass unitClass;
    UnitType(UnitClass unitClass) { this.unitClass = unitClass; }
    public UnitClass unitClass() { return unitClass; }
    public String code() { return name(); }

    public static UnitType fromCode(String code) {
        // MI (the old Militia code) is Green infantry in old scenarios/saves.
        if (code.equals("MI")) return GR;
        try { return valueOf(code); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("Unknown unit code: " + code); }
    }
}
