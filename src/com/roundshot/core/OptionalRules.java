package com.roundshot.core;

/**
 * Optional-rule toggles chosen per game (owner decision 2026-12-14).
 * Formation/Facing are deliberately absent. All default off, preserving
 * core-rules balance and earlier AI measurements.
 *
 * @param nationalityRules Optional Nationality Rules (PAC p.3, 18 rules)
 * @param combatAtR1       Combat at R1 (return fire at range 1)
 * @param randomizedCombatAtR1 Randomized Combat at R1 (requires combatAtR1)
 * @param retreatInR1Fire  Retreat in R1 Fire Combat (natural 0)
 */
public record OptionalRules(boolean nationalityRules, boolean combatAtR1,
                            boolean randomizedCombatAtR1, boolean retreatInR1Fire) {
    public static final OptionalRules NONE = new OptionalRules(false, false, false, false);
    public static final OptionalRules ALL = new OptionalRules(true, true, true, true);

    public OptionalRules {
        if (randomizedCombatAtR1 && !combatAtR1) combatAtR1 = true;
    }

    public boolean any() {
        return nationalityRules || combatAtR1 || randomizedCombatAtR1 || retreatInR1Fire;
    }

    /** Save-file encoding, e.g. {@code nationality,combat-r1,retreat-r1} or {@code none}. */
    public String encode() {
        if (!any()) return "none";
        StringBuilder sb = new StringBuilder();
        if (nationalityRules) sb.append("nationality");
        if (combatAtR1) { if (!sb.isEmpty()) sb.append(','); sb.append("combat-r1"); }
        if (randomizedCombatAtR1) { if (!sb.isEmpty()) sb.append(','); sb.append("randomized-r1"); }
        if (retreatInR1Fire) { if (!sb.isEmpty()) sb.append(','); sb.append("retreat-r1"); }
        return sb.toString();
    }

    public static OptionalRules decode(String text) {
        if (text == null || text.isBlank() || text.strip().equals("none")) return NONE;
        boolean nat = false, combat = false, randomized = false, retreat = false;
        for (String token : text.strip().split(",")) {
            switch (token.strip()) {
                case "nationality" -> nat = true;
                case "combat-r1" -> combat = true;
                case "randomized-r1" -> randomized = true;
                case "retreat-r1" -> retreat = true;
                case "none" -> { }
                default -> throw new IllegalArgumentException("Unknown optional rule '" + token + "'");
            }
        }
        return new OptionalRules(nat, combat, randomized, retreat);
    }

    /** Human-readable active list for UI/reference. */
    public String describe() {
        if (!any()) return "none (core rules)";
        StringBuilder sb = new StringBuilder();
        if (nationalityRules) sb.append("Nationality Rules");
        if (combatAtR1) { if (!sb.isEmpty()) sb.append(", "); sb.append("Combat at R1"); }
        if (randomizedCombatAtR1) { if (!sb.isEmpty()) sb.append(", "); sb.append("Randomized Combat at R1"); }
        if (retreatInR1Fire) { if (!sb.isEmpty()) sb.append(", "); sb.append("Retreat in R1 Fire Combat"); }
        return sb.toString();
    }
}
