package com.roundshot.core;

/**
 * Terrain types referenced by the rules / play example. Their effects are chart data
 * (data/charts/terrain.txt); most values are still unknown ("?") pending transcription
 * of the Terrain Effects Chart. The full terrain list awaits that transcription too.
 */
public enum TerrainType {
    CLEAR, RIVER, BRIDGE, WOODS, HILL, SWAMP, TOWN, FORT, ENTRENCHMENT;

    public static TerrainType fromName(String name) {
        try { return valueOf(name); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("Unknown terrain type: " + name); }
    }
}
