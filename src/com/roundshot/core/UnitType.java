package com.roundshot.core;

/**
 * Unit types and their stacking class. Movement allowances and combat values are
 * chart data (data/charts/units.txt, battle-charts.txt), never hard-coded here.
 */
public enum UnitType {
    LI(UnitClass.INFANTRY),        // Line Infantry
    EL(UnitClass.INFANTRY),        // Elite Infantry
    HL(UnitClass.LIGHT_FOOTMEN),   // Highlander
    MI(UnitClass.LIGHT_FOOTMEN),   // Militia
    IR(UnitClass.LIGHT_FOOTMEN),   // Irregular
    SK(UnitClass.LIGHT_FOOTMEN),   // Skirmisher
    NT(UnitClass.LIGHT_FOOTMEN),   // Native
    DR(UnitClass.HORSEMEN),        // Dragoon
    CV(UnitClass.HORSEMEN),        // Cavalry
    HU(UnitClass.HORSEMEN),        // Hussar
    AR(UnitClass.CANNONS),         // Artillery
    SA(UnitClass.CANNONS);         // Siege Artillery

    private final UnitClass unitClass;
    UnitType(UnitClass unitClass) { this.unitClass = unitClass; }
    public UnitClass unitClass() { return unitClass; }
    public String code() { return name(); }

    public static UnitType fromCode(String code) {
        try { return valueOf(code); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("Unknown unit code: " + code); }
    }
}
