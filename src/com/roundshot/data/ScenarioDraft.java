package com.roundshot.data;

import com.roundshot.core.ChartData;
import com.roundshot.core.Hex;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.Side;
import com.roundshot.core.TerrainType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The mutable working copy a scenario editor edits: one field per
 * {@link ScenarioDef} component, scalars behind getters/setters and the
 * collections exposed live (add/remove/replace the immutable spec records
 * in place; the draft owns its copies, the source ScenarioDef never
 * changes). {@link #toScenarioDef()} freezes it, {@link #validate} lists
 * everything wrong with it in editor-ready strings, and {@link #toText()} /
 * {@link #save} write the .scenario format via {@link ScenarioWriter}.
 *
 * <p>A draft may be temporarily invalid (no Army Commander yet, an
 * overstacked hex): only {@link #validate} and saving care. Collections
 * must not hold nulls.
 */
public final class ScenarioDraft {
    private String name;
    private int turns;
    private Side firstSide;
    private boolean provisional;
    private final List<Side> sides = new ArrayList<>();
    private final Map<Side, Integer> baseCap = new LinkedHashMap<>();
    private final Map<Hex, ScenarioDef.TerrainPlacement> terrain = new LinkedHashMap<>();
    private final Map<Hex, Double> vpHexes = new LinkedHashMap<>();
    private final List<ScenarioDef.SsrAssignment> ssrAssignments = new ArrayList<>();
    private final List<ScenarioDef.LeaderSpec> leaders = new ArrayList<>();
    private final List<ScenarioDef.UnitSpec> units = new ArrayList<>();
    private final Set<Hex> overstackHexes = new LinkedHashSet<>();
    private final List<ScenarioDef.VictoryGroup> victoryGroups = new ArrayList<>();
    private ScenarioDef.TimeoutOutcome timeout;
    private final List<ScenarioDef.Immobility> immobile = new ArrayList<>();
    private ScenarioDef.HillEffects hillEffects;
    private final Set<TerrainType> impassableTerrain = new LinkedHashSet<>();
    private final List<ScenarioDef.BaggageSpec> baggage = new ArrayList<>();
    private final Map<TerrainType, ScenarioDef.TerrainEffectOverride> terrainEffectOverrides =
            new LinkedHashMap<>();
    private final List<ScenarioDef.CapSchedule> capSchedule = new ArrayList<>();
    private final Map<String, Integer> leaderMoveLimits = new LinkedHashMap<>();
    private final Set<Hex> fortifiedCityHexes = new LinkedHashSet<>();
    private final List<ScenarioDef.IgnoreEntrenchment> ignoreEntrenchment = new ArrayList<>();
    private final List<ScenarioDef.VpHexGroup> vpHexGroups = new ArrayList<>();
    private final List<ScenarioDef.ExitHex> exitHexes = new ArrayList<>();
    private final List<ScenarioDef.AmbushAchieved> ambushAchieved = new ArrayList<>();
    private LocalDate date;
    private String subtitle;
    private String background;
    private final List<String> planLines = new ArrayList<>();

    private ScenarioDraft() {}

    /** A new, empty battle: two placeholder sides, clear board, no pieces. */
    public static ScenarioDraft blank() {
        ScenarioDraft d = new ScenarioDraft();
        d.name = "Untitled";
        d.turns = 12;
        Side a = new Side("SIDE_A");
        Side b = new Side("SIDE_B");
        d.sides.addAll(List.of(a, b));
        d.firstSide = a;
        d.baseCap.put(a, 4);
        d.baseCap.put(b, 4);
        d.timeout = new ScenarioDef.TimeoutOutcome.BothLose();
        d.hillEffects = ScenarioDef.HillEffects.HILL_TO_HILL;
        return d;
    }

    /** An editable copy of an existing scenario (the original is untouched). */
    public static ScenarioDraft from(ScenarioDef s) {
        ScenarioDraft d = new ScenarioDraft();
        d.name = s.name();
        d.turns = s.turns();
        d.firstSide = s.firstSide();
        d.provisional = s.provisional();
        d.sides.addAll(s.sides());
        d.baseCap.putAll(s.baseCap());
        d.terrain.putAll(s.terrain());
        d.vpHexes.putAll(s.vpHexes());
        d.ssrAssignments.addAll(s.ssrAssignments());
        d.leaders.addAll(s.leaders());
        d.units.addAll(s.units());
        d.overstackHexes.addAll(s.overstackHexes());
        d.victoryGroups.addAll(s.victoryGroups());
        d.timeout = s.timeout();
        d.immobile.addAll(s.immobile());
        d.hillEffects = s.hillEffects();
        d.impassableTerrain.addAll(s.impassableTerrain());
        d.baggage.addAll(s.baggage());
        d.terrainEffectOverrides.putAll(s.terrainEffectOverrides());
        d.capSchedule.addAll(s.capSchedule());
        d.leaderMoveLimits.putAll(s.leaderMoveLimits());
        d.fortifiedCityHexes.addAll(s.fortifiedCityHexes());
        d.ignoreEntrenchment.addAll(s.ignoreEntrenchment());
        d.vpHexGroups.addAll(s.vpHexGroups());
        d.exitHexes.addAll(s.exitHexes());
        d.ambushAchieved.addAll(s.ambushAchieved());
        d.date = s.date();
        d.subtitle = s.subtitle();
        d.background = s.background();
        d.planLines.addAll(s.planLines());
        return d;
    }

    /** Loads a .scenario file as a draft (parse errors carry file and line). */
    public static ScenarioDraft load(Path file) throws IOException {
        return from(DataLoader.parseScenario(file.getFileName().toString(),
                Files.readString(file, StandardCharsets.UTF_8)));
    }

    public ScenarioDraft copy() { return from(toScenarioDef()); }

    public ScenarioDef toScenarioDef() {
        return new ScenarioDef(name, turns, firstSide, provisional, sides, baseCap, terrain,
                vpHexes, ssrAssignments, leaders, units, overstackHexes, victoryGroups, timeout,
                immobile, hillEffects, impassableTerrain, baggage, terrainEffectOverrides,
                capSchedule, leaderMoveLimits, fortifiedCityHexes, ignoreEntrenchment,
                vpHexGroups, exitHexes, ambushAchieved, date, subtitle, background, planLines);
    }

    /**
     * Every problem an editor should show, in one report: the semantic
     * checks of {@link DataLoader#validateScenario} (stacking, Army
     * Commanders, undefined traits, duplicates, dangling references) plus
     * anything {@link ScenarioWriter} cannot represent in the file format,
     * as errors. Warnings are legal-but-suspect (a trait that can never
     * apply, two units with one name, missing date/subtitle/background).
     */
    public DataLoader.ValidationReport validate(ChartData charts) {
        ScenarioDef scenario;
        try {
            scenario = toScenarioDef();
        } catch (NullPointerException e) {
            return new DataLoader.ValidationReport(
                    List.of("scenario " + name + ": a required field or collection entry is missing"),
                    List.of());
        }
        DataLoader.ValidationReport semantic = DataLoader.validateScenario(scenario, charts);
        List<String> errors = new ArrayList<>(semantic.errors());
        for (String problem : ScenarioWriter.tryWrite(scenario).problems()) {
            String prefixed = "scenario " + name + ": " + problem;
            if (!errors.contains(prefixed)) errors.add(prefixed);
        }
        return new DataLoader.ValidationReport(List.copyOf(errors), semantic.warnings());
    }

    /** .scenario text, or a DataException listing what cannot be written. */
    public String toText() { return ScenarioWriter.write(toScenarioDef()); }

    /** Saves UTF-8 .scenario text; nothing is written if it cannot be represented. */
    public void save(Path file) throws IOException {
        ScenarioWriter.writeFile(toScenarioDef(), file);
    }

    // ------------------------------------------------------------ map helpers

    /** Terrain on a hex, Clear when no tile is placed. */
    public TerrainType terrainAt(Hex hex) {
        ScenarioDef.TerrainPlacement p = terrain.get(hex);
        return p == null ? TerrainType.CLEAR : p.type();
    }

    /**
     * Places/replaces a tile; Clear (or a null type) removes it. Facing is
     * kept only for Entrenchment, defaulting to 3 (works west, the unrotated
     * tile) when the caller passes null there.
     */
    public void setTerrain(Hex hex, TerrainType type, Integer facing) {
        if (type == null || type == TerrainType.CLEAR) {
            terrain.remove(hex);
        } else if (type == TerrainType.ENTRENCHMENT) {
            terrain.put(hex, new ScenarioDef.TerrainPlacement(type, facing == null ? 3 : facing));
        } else {
            terrain.put(hex, new ScenarioDef.TerrainPlacement(type, null));
        }
    }

    public List<ScenarioDef.UnitSpec> unitsAt(Hex hex) {
        return units.stream().filter(u -> u.hex().equals(hex)).toList();
    }

    public List<ScenarioDef.LeaderSpec> leadersAt(Hex hex) {
        return leaders.stream().filter(l -> l.hex().equals(hex)).toList();
    }

    public List<ScenarioDef.BaggageSpec> baggageAt(Hex hex) {
        return baggage.stream().filter(b -> b.hex().equals(hex)).toList();
    }

    /** Removes every unit, leader and baggage train on a hex (terrain stays). */
    public void clearPiecesAt(Hex hex) {
        units.removeIf(u -> u.hex().equals(hex));
        leaders.removeIf(l -> l.hex().equals(hex));
        baggage.removeIf(b -> b.hex().equals(hex));
    }

    // ---------------------------------------------------------------- fields

    public String name() { return name; }
    public void setName(String name) { this.name = name; }
    public int turns() { return turns; }
    public void setTurns(int turns) { this.turns = turns; }
    public Side firstSide() { return firstSide; }
    public void setFirstSide(Side firstSide) { this.firstSide = firstSide; }
    public boolean provisional() { return provisional; }
    public void setProvisional(boolean provisional) { this.provisional = provisional; }
    public List<Side> sides() { return sides; }
    public Map<Side, Integer> baseCap() { return baseCap; }
    public Map<Hex, ScenarioDef.TerrainPlacement> terrain() { return terrain; }
    public Map<Hex, Double> vpHexes() { return vpHexes; }
    public List<ScenarioDef.SsrAssignment> ssrAssignments() { return ssrAssignments; }
    public List<ScenarioDef.LeaderSpec> leaders() { return leaders; }
    public List<ScenarioDef.UnitSpec> units() { return units; }
    public Set<Hex> overstackHexes() { return overstackHexes; }
    public List<ScenarioDef.VictoryGroup> victoryGroups() { return victoryGroups; }
    public ScenarioDef.TimeoutOutcome timeout() { return timeout; }
    public void setTimeout(ScenarioDef.TimeoutOutcome timeout) { this.timeout = timeout; }
    public List<ScenarioDef.Immobility> immobile() { return immobile; }
    public ScenarioDef.HillEffects hillEffects() { return hillEffects; }
    public void setHillEffects(ScenarioDef.HillEffects hillEffects) { this.hillEffects = hillEffects; }
    public Set<TerrainType> impassableTerrain() { return impassableTerrain; }
    public List<ScenarioDef.BaggageSpec> baggage() { return baggage; }
    public Map<TerrainType, ScenarioDef.TerrainEffectOverride> terrainEffectOverrides() {
        return terrainEffectOverrides;
    }
    public List<ScenarioDef.CapSchedule> capSchedule() { return capSchedule; }
    public Map<String, Integer> leaderMoveLimits() { return leaderMoveLimits; }
    public Set<Hex> fortifiedCityHexes() { return fortifiedCityHexes; }
    public List<ScenarioDef.IgnoreEntrenchment> ignoreEntrenchment() { return ignoreEntrenchment; }
    public List<ScenarioDef.VpHexGroup> vpHexGroups() { return vpHexGroups; }
    public List<ScenarioDef.ExitHex> exitHexes() { return exitHexes; }
    public List<ScenarioDef.AmbushAchieved> ambushAchieved() { return ambushAchieved; }
    public LocalDate date() { return date; }
    public void setDate(LocalDate date) { this.date = date; }
    public String subtitle() { return subtitle; }
    public void setSubtitle(String subtitle) { this.subtitle = subtitle; }
    /** Paragraphs joined by blank lines, as in ScenarioDef. */
    public String background() { return background; }
    public void setBackground(String background) { this.background = background; }
    /** The embedded AI plan section, as hints-syntax lines (live list). */
    public List<String> planLines() { return planLines; }
}
