package com.roundshot.core;

import java.util.List;

/**
 * Automatic defender reactions: the rule that lets a side play its whole turn
 * with no input from the opponent. The same table applies whoever controls a
 * side (human or AI); nobody chooses a reaction.
 *
 * <p>A reacting defender rolls R = D6 + DRM. Bands: R &lt;= 2 gives way,
 * 3-4 stands, R &gt;= 5 is firm. SK/HU/DR/CV giving way withdraw one hex
 * before combat if a legal destination exists (trapped, they are shaken:
 * no defensive fire, and in close combat/charge they retreat after the
 * attacker's dice if still alive). GR/LI/EL at R &lt;= 2 are shaken the same
 * way; formed infantry never withdraws before combat. Standing and firm
 * defenders give defensive fire where eligible, except that firm horsemen
 * against a charge countercharge instead (simultaneous charge dice, no
 * defensive fire). Artillery never rolls: it stands and defensive-fires in
 * close combat, and against a charge it is shaken without a roll (no
 * defensive fire, retreats after the charger's dice if alive). Under fire
 * only SK/HU/DR roll -- the light screen may give way; CV, formed infantry
 * and guns are not driven off by fire alone. Defensive fire and ambush dice
 * never provoke a reaction roll.
 *
 * <p>DRMs (see Engine.previewReaction for the live pipeline, which also
 * applies leaders, 1-MP, terrain and data-driven scenario traits):
 * weight difference defender minus attacker, capped at +/-2; doctrine
 * SK/HU/GR -1, DR 0, LI/EL/CV +1; terrain hill +1, woods/town/entrenchment
 * +2 (SK in woods +3 in total), fort +3, swamp/river/bridge -1, clear -1
 * only for SK/HU against heavier cavalry; charge by a heavier attacker -1;
 * fire -1 for SK/HU/DR.
 */
public final class Reaction {
    private Reaction() {}

    /** What the defender is reacting to. Fire range does not change the roll. */
    public enum Kind { FIRE, CLOSE, CHARGE }

    public enum Band { GIVE_WAY, STAND, FIRM }

    /** Troop weight: SK/HU 1, DR/GR/AR 2, LI/CV 3, EL 4. */
    public static int weight(UnitType type) {
        return switch (type) {
            case SK, HU -> 1;
            case DR, GR, AR -> 2;
            case LI, CV -> 3;
            case EL -> 4;
        };
    }

    /** Doctrine DRM: SK/HU/GR -1, DR 0, LI/EL/CV +1 (AR never rolls, 0). */
    public static int doctrine(UnitType type) {
        return switch (type) {
            case SK, HU, GR -> -1;
            case DR, AR -> 0;
            case LI, EL, CV -> 1;
        };
    }

    /** True if this type withdraws before combat when it gives way. */
    public static boolean withdrawsBeforeCombat(UnitType type) {
        return type == UnitType.SK || type == UnitType.HU
                || type == UnitType.DR || type == UnitType.CV;
    }

    public static Band bandForTotal(int total) {
        if (total <= 2) return Band.GIVE_WAY;
        if (total <= 4) return Band.STAND;
        return Band.FIRM;
    }

    /**
     * Exact preview of one defender's reaction, from the engine's real DRM
     * pipeline. {@code rolls} is false when no die is rolled (artillery,
     * CV/infantry/AR under fire, an automatic-retreat scenario trait); then
     * {@code automaticBand} is the band that applies without a roll and its
     * probability is 1. Modifiers are the named DRMs that would apply to a
     * roll (empty of zero entries); for a non-rolling defender they are
     * still reported so previews can explain the position, but no die uses
     * them.
     */
    public record Preview(int defenderUnitId, int attackerUnitId, Kind kind,
                          boolean rolls, Band automaticBand,
                          List<GameEvent.Modifier> modifiers) {
        public Preview { modifiers = List.copyOf(modifiers); }

        public int totalDrm() {
            return modifiers.stream().mapToInt(GameEvent.Modifier::value).sum();
        }

        /** Exact probability of a band: D6 + total DRM, or the automatic band. */
        public double probability(Band band) {
            if (!rolls) return band == automaticBand ? 1.0 : 0.0;
            int n = 0;
            for (int die = 1; die <= 6; die++) {
                if (bandForTotal(die + totalDrm()) == band) n++;
            }
            return n / 6.0;
        }

        public double giveWayProbability() { return probability(Band.GIVE_WAY); }
        public double standProbability() { return probability(Band.STAND); }
        public double firmProbability() { return probability(Band.FIRM); }
    }
}
