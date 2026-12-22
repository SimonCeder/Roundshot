package com.roundshot.data;

import com.roundshot.core.ChartData;
import com.roundshot.core.CombatKind;
import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Leader;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.Side;
import com.roundshot.core.TerrainType;
import com.roundshot.core.UnitClass;
import com.roundshot.core.UnitType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Parser + validator for the plain-text data format (docs/DATA_FORMAT.md):
 * UTF-8, one directive per line, '#' comments, blank lines ignored, whitespace
 * tokens, underscores for spaces in names. "?" means an unknown chart value:
 * recorded as incompleteness, never guessed.
 */
public final class DataLoader {
    private DataLoader() {}

    public static class DataException extends RuntimeException {
        public DataException(String message) { super(message); }
    }

    public record LoadedData(ChartData charts, List<ScenarioDef> scenarios) {}
    public record ValidationReport(List<String> errors, List<String> warnings) {
        public boolean ok() { return errors.isEmpty(); }
    }

    // ------------------------------------------------------------ file entry

    public static LoadedData loadAll(Path dataDir) throws IOException {
        ChartData charts = loadCharts(dataDir.resolve("charts"));
        List<ScenarioDef> scenarios = new ArrayList<>();
        Path scenarioDir = dataDir.resolve("scenarios");
        try (Stream<Path> files = Files.list(scenarioDir)) {
            for (Path f : files.filter(p -> p.getFileName().toString().endsWith(".scenario")).sorted().toList()) {
                scenarios.add(parseScenario(f.getFileName().toString(),
                        Files.readString(f, StandardCharsets.UTF_8)));
            }
        }
        return new LoadedData(charts, scenarios);
    }

    public static ChartData loadCharts(Path chartsDir) throws IOException {
        ChartData charts = new ChartData();
        parseTerrain(charts, "terrain.txt", readIfPresent(chartsDir.resolve("terrain.txt")));
        parseUnits(charts, "units.txt", readIfPresent(chartsDir.resolve("units.txt")));
        parseBattleCharts(charts, "battle-charts.txt", readIfPresent(chartsDir.resolve("battle-charts.txt")));
        parseSsr(charts, "ssr.txt", readIfPresent(chartsDir.resolve("ssr.txt")));
        return charts;
    }

    private static String readIfPresent(Path p) throws IOException {
        return Files.exists(p) ? Files.readString(p, StandardCharsets.UTF_8) : "";
    }

    // ------------------------------------------------------------- line util

    private record Line(int number, String[] tokens) {}

    private static List<Line> lines(String source, String text) {
        List<Line> out = new ArrayList<>();
        String[] raw = text.split("\\R", -1);
        for (int i = 0; i < raw.length; i++) {
            String[] tokens = tokenize(source, i + 1, raw[i]);
            if (tokens.length > 0) out.add(new Line(i + 1, tokens));
        }
        return out;
    }

    /**
     * Whitespace tokens, '#' comment to end of line. The one quoted form in
     * the format is a unit's display name, {@code name="..."} on a
     * {@code unit} line: free Unicode text (spaces and '#' included, kept
     * verbatim) with {@code \"} and {@code \\} as the only escapes. It
     * tokenizes to {@code name=<decoded text>}, so the rest of the parser
     * sees one token. Quotes anywhere else (background prose, say) are
     * ordinary characters.
     */
    private static String[] tokenize(String source, int number, String s) {
        List<String> tokens = new ArrayList<>();
        boolean unitLine = s.stripLeading().startsWith("unit ")
                || s.stripLeading().startsWith("unit\t");
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) { i++; continue; }
            if (c == '#') break;
            if (unitLine && s.startsWith("name=\"", i)) {
                StringBuilder name = new StringBuilder();
                i += "name=\"".length();
                boolean closed = false;
                while (i < s.length()) {
                    char ch = s.charAt(i++);
                    if (ch == '"') { closed = true; break; }
                    if (ch == '\\') {
                        if (i >= s.length() || (s.charAt(i) != '"' && s.charAt(i) != '\\')) {
                            throw new DataException(source + ":" + number
                                    + ": in a quoted unit name only an escaped quote or backslash may follow a backslash");
                        }
                        name.append(s.charAt(i++));
                    } else {
                        name.append(ch);
                    }
                }
                if (!closed) {
                    throw new DataException(source + ":" + number
                            + ": unterminated name=\"...\" (missing closing quote)");
                }
                if (i < s.length() && !Character.isWhitespace(s.charAt(i)) && s.charAt(i) != '#') {
                    throw new DataException(source + ":" + number
                            + ": text glued to the closing quote of name=\"...\"");
                }
                tokens.add("name=" + name);
                continue;
            }
            int start = i;
            while (i < s.length() && !Character.isWhitespace(s.charAt(i)) && s.charAt(i) != '#') i++;
            tokens.add(s.substring(start, i));
        }
        return tokens.toArray(String[]::new);
    }

    private static DataException error(String source, Line line, String message) {
        return new DataException(source + ":" + line.number() + ": " + message
                + " [" + String.join(" ", line.tokens()) + "]");
    }

    private static void requireTokens(String source, Line line, int min) {
        if (line.tokens().length < min) throw error(source, line, "too few tokens");
    }

    /** Parses "key value" pairs from token index {@code from}; bare flags go to {@code flags}. */
    private static Map<String, String> keyValues(String source, Line line, int from, Set<String> flags) {
        Map<String, String> map = new LinkedHashMap<>();
        String[] t = line.tokens();
        for (int i = from; i < t.length; i++) {
            if (flags.contains(t[i])) { map.put(t[i], "true"); continue; }
            if (i + 1 >= t.length) throw error(source, line, "missing value for '" + t[i] + "'");
            map.put(t[i], t[++i]);
        }
        return map;
    }

    private static String required(String source, Line line, Map<String, String> kv, String key) {
        String v = kv.get(key);
        if (v == null) throw error(source, line, "missing '" + key + "'");
        return v;
    }

    private static Integer intOrUnknown(String source, Line line, String value) {
        if (value.equals("?")) return null;
        try { return Integer.parseInt(value); }
        catch (NumberFormatException e) { throw error(source, line, "expected integer or '?', got '" + value + "'"); }
    }

    private static Boolean boolOrUnknown(String source, Line line, String value) {
        if (value.equals("?")) return null;
        if (value.equals("true")) return Boolean.TRUE;
        if (value.equals("false")) return Boolean.FALSE;
        throw error(source, line, "expected true/false/?, got '" + value + "'");
    }

    private static int parseInt(String source, Line line, String value) {
        try { return Integer.parseInt(value); }
        catch (NumberFormatException e) { throw error(source, line, "expected integer, got '" + value + "'"); }
    }

    private static double parseDouble(String source, Line line, String value) {
        try { return Double.parseDouble(value); }
        catch (NumberFormatException e) { throw error(source, line, "expected number, got '" + value + "'"); }
    }

    private static boolean parseBool(String source, Line line, String value) {
        if (value.equals("true")) return true;
        if (value.equals("false")) return false;
        throw error(source, line, "expected true/false, got '" + value + "'");
    }

    /**
     * Parses a board hex label via HexGrid; nonexistent hexes (M2/M4/M6/M8)
     * and any other off-board label are a data error. Every scenario hex
     * (terrain, vphex, leader/unit placement, overstack, hold-hex) goes
     * through here.
     */
    private static Hex parseHex(String source, Line line, String value) {
        try { return HexGrid.parse(value); }
        catch (IllegalArgumentException e) { throw error(source, line, e.getMessage()); }
    }

    // ------------------------------------------------------------ chart files

    public static void parseTerrain(ChartData charts, String source, String text) {
        for (Line line : lines(source, text)) {
            String[] t = line.tokens();
            if (!t[0].equals("terrain")) throw error(source, line, "unknown directive '" + t[0] + "'");
            requireTokens(source, line, 2);
            TerrainType type;
            try { type = TerrainType.fromName(t[1]); }
            catch (IllegalArgumentException e) { throw error(source, line, e.getMessage()); }
            Map<String, String> kv = keyValues(source, line, 2, Set.of());
            charts.putTerrain(new ChartData.TerrainDef(type,
                    intOrUnknown(source, line, required(source, line, kv, "stacking")),
                    boolOrUnknown(source, line, required(source, line, kv, "stop")),
                    boolOrUnknown(source, line, required(source, line, kv, "blocksLos")),
                    intOrUnknown(source, line, required(source, line, kv, "combatIn")),
                    intOrUnknown(source, line, required(source, line, kv, "combatOut")),
                    intOrUnknown(source, line, required(source, line, kv, "moraleBonus"))));
        }
    }

    public static void parseUnits(ChartData charts, String source, String text) {
        for (Line line : lines(source, text)) {
            String[] t = line.tokens();
            switch (t[0]) {
                case "unit" -> {
                    requireTokens(source, line, 2);
                    UnitType type;
                    try { type = UnitType.fromCode(t[1]); }
                    catch (IllegalArgumentException e) { throw error(source, line, e.getMessage()); }
                    Map<String, String> kv = keyValues(source, line, 2, Set.of());
                    String cls = required(source, line, kv, "class");
                    try { charts.putUnitClass(type, UnitClass.valueOf(cls)); }
                    catch (IllegalArgumentException e) { throw error(source, line, "unknown unit class '" + cls + "'"); }
                    charts.putMovement(type, intOrUnknown(source, line, required(source, line, kv, "move")));
                }
                case "action" -> {
                    // action <NAME> cap <int|?> [types <CODE,CODE,...>]
                    // The types form sets a per-unit-type CAP override (e.g. Close
                    // Combat costs more for GR/Infantry); without it, the base cost.
                    requireTokens(source, line, 2);
                    Map<String, String> kv = keyValues(source, line, 2, Set.of());
                    Integer cap = intOrUnknown(source, line, required(source, line, kv, "cap"));
                    String types = kv.get("types");
                    if (types == null) {
                        charts.putActionCap(t[1], cap);
                    } else {
                        for (String code : types.split(",")) {
                            try { charts.putActionCapForType(t[1], UnitType.fromCode(code), cap); }
                            catch (IllegalArgumentException e) { throw error(source, line, e.getMessage()); }
                        }
                    }
                }
                case "charge" -> {
                    requireTokens(source, line, 2);
                    UnitType type;
                    try {
                        type = UnitType.fromCode(t[1]);
                    } catch (IllegalArgumentException e) { throw error(source, line, e.getMessage()); }
                    Map<String, String> kv = keyValues(source, line, 2, Set.of());
                    charts.putChargeRange(type,
                            intOrUnknown(source, line, required(source, line, kv, "range")));
                }
                default -> throw error(source, line, "unknown directive '" + t[0] + "'");
            }
        }
    }

    public static void parseBattleCharts(ChartData charts, String source, String text) {
        for (Line line : lines(source, text)) {
            String[] t = line.tokens();
            if (!t[0].equals("chart")) throw error(source, line, "unknown directive '" + t[0] + "'");
            requireTokens(source, line, 3);
            UnitType type;
            CombatKind kind;
            try {
                type = UnitType.fromCode(t[1]);
                kind = CombatKind.valueOf(t[2]);
            } catch (IllegalArgumentException e) { throw error(source, line, e.getMessage()); }
            if (kind == CombatKind.DEFENSIVE) {
                throw error(source, line, "no Defensive Fire chart column exists; "
                        + "Defensive Fire uses the FIRE1 column");
            }
            Map<String, String> kv = keyValues(source, line, 3, Set.of());
            Integer maxDice = kv.containsKey("maxDice") ? parseInt(source, line, kv.get("maxDice")) : null;
            charts.putBattleCell(type, kind, new ChartData.BattleCell(
                    intOrUnknown(source, line, required(source, line, kv, "threshold")),
                    intOrUnknown(source, line, required(source, line, kv, "dice")),
                    maxDice));
        }
    }

    public static void parseSsr(ChartData charts, String source, String text) {
        for (Line line : lines(source, text)) {
            String[] t = line.tokens();
            if (!t[0].equals("ssr")) throw error(source, line, "unknown directive '" + t[0] + "'");
            requireTokens(source, line, 4);
            if (!t[2].equals("effect")) throw error(source, line, "expected 'effect' after SSR name");
            List<String> params = List.of(java.util.Arrays.copyOfRange(t, 4, t.length));
            charts.putSsr(new ChartData.SsrDef(t[1], t[3], params));
        }
    }

    // --------------------------------------------------------------- scenario

    public static ScenarioDef parseScenario(String source, String text) {
        String name = null;
        Integer turns = null;
        Side first = null;
        boolean provisional = false;
        List<Side> sides = new ArrayList<>();
        Map<Side, Integer> baseCap = new LinkedHashMap<>();
        Map<Hex, ScenarioDef.TerrainPlacement> terrain = new LinkedHashMap<>();
        Map<Hex, Double> vpHexes = new LinkedHashMap<>();
        List<ScenarioDef.SsrAssignment> ssrAssignments = new ArrayList<>();
        List<ScenarioDef.LeaderSpec> leaders = new ArrayList<>();
        List<ScenarioDef.UnitSpec> units = new ArrayList<>();
        Set<Hex> overstack = new HashSet<>();
        // victory lines: each is its own OR group; all victory-all lines for a side
        // together form one AND group for that side (documented in DATA_FORMAT.md).
        List<ScenarioDef.VictoryGroup> victoryGroups = new ArrayList<>();
        Map<Side, List<ScenarioDef.VictoryCondition>> andGroups = new LinkedHashMap<>();
        ScenarioDef.TimeoutOutcome timeout = null;
        List<ScenarioDef.Immobility> immobile = new ArrayList<>();
        ScenarioDef.HillEffects hillEffects = null;
        Set<TerrainType> impassableTerrain = new HashSet<>();
        List<ScenarioDef.BaggageSpec> baggage = new ArrayList<>();
        Map<TerrainType, ScenarioDef.TerrainEffectOverride> terrainEffectOverrides = new LinkedHashMap<>();
        List<ScenarioDef.CapSchedule> capSchedule = new ArrayList<>();
        Map<String, Integer> leaderMoveLimits = new LinkedHashMap<>();
        Set<Hex> fortifiedCityHexes = new HashSet<>();
        List<ScenarioDef.IgnoreEntrenchment> ignoreEntrenchment = new ArrayList<>();
        List<ScenarioDef.VpHexGroup> vpHexGroups = new ArrayList<>();
        List<ScenarioDef.ExitHex> exitHexes = new ArrayList<>();
        List<ScenarioDef.AmbushAchieved> ambushAchieved = new ArrayList<>();
        java.time.LocalDate date = null;
        String subtitle = null;
        List<String> backgroundParagraphs = new ArrayList<>();
        List<String> planLines = new ArrayList<>();

        for (Line line : lines(source, text)) {
            String[] t = line.tokens();
            switch (t[0]) {
                case "scenario" -> { requireTokens(source, line, 2); name = t[1]; }
                case "chart" -> {
                    // One battle table only. An old "chart BATTLES" line is
                    // accepted and ignored; SMALL/GRAND scenarios were
                    // balanced on removed tables and are rejected clearly.
                    requireTokens(source, line, 2);
                    if (!t[1].equals("BATTLES")) {
                        throw error(source, line, "chart '" + t[1] + "' no longer exists: "
                                + "Roundshot has one battle table (regular battles); "
                                + "remove the chart line and rebalance the scenario");
                    }
                }
                case "turns" -> { requireTokens(source, line, 2); turns = parseInt(source, line, t[1]); }
                case "first" -> { requireTokens(source, line, 2); first = new Side(t[1]); }
                case "provisional" -> { requireTokens(source, line, 2); provisional = parseBool(source, line, t[1]); }
                case "date" -> {
                    requireTokens(source, line, 2);
                    if (date != null) throw error(source, line, "duplicate date directive");
                    try { date = java.time.LocalDate.parse(t[1]); }
                    catch (java.time.format.DateTimeParseException e) {
                        throw error(source, line, "date must be ISO yyyy-MM-dd, got '" + t[1] + "'");
                    }
                }
                case "subtitle" -> {
                    requireTokens(source, line, 2);
                    if (subtitle != null) throw error(source, line, "duplicate subtitle directive");
                    subtitle = String.join(" ", java.util.Arrays.copyOfRange(t, 1, t.length));
                }
                case "background" -> {
                    requireTokens(source, line, 2);
                    backgroundParagraphs.add(
                            String.join(" ", java.util.Arrays.copyOfRange(t, 1, t.length)));
                }
                case "plan" -> {
                    // plan <hints line>: the embedded AI plan section. The
                    // rest of the line is one line of the AI hints syntax
                    // (docs/DATA_FORMAT.md section 5), stored uninterpreted;
                    // com.roundshot.ai.AiHints parses it where hints load.
                    requireTokens(source, line, 2);
                    planLines.add(String.join(" ",
                            java.util.Arrays.copyOfRange(t, 1, t.length)));
                }
                case "hill-effects" -> {
                    // hill-effects hill-to-hill (default) | always (scenario override
                    // of core rule 2; docs/DATA_FORMAT.md section 2.3).
                    requireTokens(source, line, 2);
                    if (hillEffects != null) throw error(source, line, "duplicate hill-effects directive");
                    hillEffects = switch (t[1]) {
                        case "hill-to-hill" -> ScenarioDef.HillEffects.HILL_TO_HILL;
                        case "always" -> ScenarioDef.HillEffects.ALWAYS;
                        default -> throw error(source, line,
                                "unknown hill-effects value '" + t[1] + "' (expected hill-to-hill or always)");
                    };
                }
                case "side" -> {
                    requireTokens(source, line, 2);
                    Side side = new Side(t[1]);
                    Map<String, String> kv = keyValues(source, line, 2, Set.of());
                    if (!sides.contains(side)) sides.add(side);
                    baseCap.put(side, parseInt(source, line, required(source, line, kv, "baseCap")));
                }
                case "terrain" -> {
                    requireTokens(source, line, 3);
                    Hex hex = parseHex(source, line, t[1]);
                    TerrainType type;
                    try { type = TerrainType.fromName(t[2]); }
                    catch (IllegalArgumentException e) { throw error(source, line, e.getMessage()); }
                    Map<String, String> kv = keyValues(source, line, 3, Set.of());
                    Integer facing = kv.containsKey("facing") ? parseInt(source, line, kv.get("facing")) : null;
                    if (facing != null && (facing < 0 || facing > 5)) {
                        throw error(source, line, "facing must be 0-5");
                    }
                    // Facing is the entrenchment hexside orientation; it is
                    // required there and meaningless (hence an error) elsewhere.
                    // Never guess an orientation for an entrenchment tile.
                    if (type == TerrainType.ENTRENCHMENT && facing == null) {
                        throw error(source, line,
                                "ENTRENCHMENT at " + hex + " requires facing <0-5> (centre hexside of its three works)");
                    }
                    if (type != TerrainType.ENTRENCHMENT && facing != null) {
                        throw error(source, line, "facing is only allowed for ENTRENCHMENT, not " + type);
                    }
                    if (terrain.put(hex, new ScenarioDef.TerrainPlacement(type, facing)) != null) {
                        throw error(source, line, "duplicate terrain at " + hex);
                    }
                }
                case "impassable" -> {
                    // impassable <TERRAIN>: hexes of this terrain may be entered
                    // but not crossed (docs/DATA_FORMAT.md section 2.3).
                    requireTokens(source, line, 2);
                    TerrainType type;
                    try { type = TerrainType.fromName(t[1]); }
                    catch (IllegalArgumentException e) { throw error(source, line, e.getMessage()); }
                    if (!impassableTerrain.add(type)) {
                        throw error(source, line, "duplicate impassable directive for " + type);
                    }
                }
                case "vphex" -> {
                    requireTokens(source, line, 3);
                    vpHexes.put(parseHex(source, line, t[1]), parseDouble(source, line, t[2]));
                }
                case "ssr", "ssr-inactive" -> {
                    // ssr <SIDE> <NAME> [types=<CODE,CODE,...>] [nationality=<NAT>]
                    //     [terrains=<TYPE,TYPE,...>] [<NAME> ...]
                    // A types= token scopes the preceding SSR assignment to those
                    // unit types, overriding the definition's own scope; a
                    // nationality= token restricts it to units of that
                    // nationality; a terrains= token replaces the terrain list
                    // of the definition's FROM_TERRAIN=/TARGET_TERRAIN=
                    // condition for this assignment. All compose and must
                    // follow an SSR name on the same line.
                    requireTokens(source, line, 3);
                    Side side = new Side(t[1]);
                    int addedBefore = ssrAssignments.size();
                    for (int i = 2; i < t.length; i++) {
                        if (t[i].startsWith("types=") || t[i].startsWith("nationality=")
                                || t[i].startsWith("terrains=")) {
                            if (ssrAssignments.size() == addedBefore
                                    || !ssrAssignments.get(ssrAssignments.size() - 1).side().equals(side)) {
                                throw error(source, line,
                                        "types=/nationality=/terrains= must follow an SSR name on the same line");
                            }
                            ScenarioDef.SsrAssignment prev =
                                    ssrAssignments.remove(ssrAssignments.size() - 1);
                            if (t[i].startsWith("types=")) {
                                if (!prev.scopeTypes().isEmpty()) {
                                    throw error(source, line, "duplicate types= for SSR " + prev.name());
                                }
                                Set<UnitType> scope = new HashSet<>();
                                for (String code : t[i].substring("types=".length()).split(",")) {
                                    try { scope.add(UnitType.fromCode(code)); }
                                    catch (IllegalArgumentException e) { throw error(source, line, e.getMessage()); }
                                }
                                ssrAssignments.add(new ScenarioDef.SsrAssignment(
                                        prev.side(), prev.name(), prev.active(), scope, prev.nationality(),
                                        prev.scopeTerrains()));
                            } else if (t[i].startsWith("terrains=")) {
                                if (!prev.scopeTerrains().isEmpty()) {
                                    throw error(source, line, "duplicate terrains= for SSR " + prev.name());
                                }
                                Set<TerrainType> terrains = new HashSet<>();
                                for (String terrainName : t[i].substring("terrains=".length()).split(",")) {
                                    try { terrains.add(TerrainType.fromName(terrainName)); }
                                    catch (IllegalArgumentException e) { throw error(source, line, e.getMessage()); }
                                }
                                if (terrains.isEmpty()) {
                                    throw error(source, line, "terrains= needs at least one terrain type");
                                }
                                ssrAssignments.add(new ScenarioDef.SsrAssignment(
                                        prev.side(), prev.name(), prev.active(), prev.scopeTypes(),
                                        prev.nationality(), terrains));
                            } else {
                                String nationality = t[i].substring("nationality=".length());
                                if (nationality.isEmpty()) {
                                    throw error(source, line, "nationality= needs a nationality token");
                                }
                                if (prev.nationality() != null) {
                                    throw error(source, line, "duplicate nationality= for SSR " + prev.name());
                                }
                                ssrAssignments.add(new ScenarioDef.SsrAssignment(
                                        prev.side(), prev.name(), prev.active(), prev.scopeTypes(), nationality,
                                        prev.scopeTerrains()));
                            }
                        } else {
                            ssrAssignments.add(new ScenarioDef.SsrAssignment(side, t[i], t[0].equals("ssr")));
                        }
                    }
                }
                case "immobile" -> {
                    // immobile <SIDE> <TYPE> throughTurn <int>
                    requireTokens(source, line, 3);
                    Side side = new Side(t[1]);
                    UnitType type;
                    try { type = UnitType.fromCode(t[2]); }
                    catch (IllegalArgumentException e) { throw error(source, line, e.getMessage()); }
                    Map<String, String> kv = keyValues(source, line, 3, Set.of());
                    immobile.add(new ScenarioDef.Immobility(side, type,
                            parseInt(source, line, required(source, line, kv, "throughTurn"))));
                }
                case "leader" -> {
                    // leader <SIDE> <Name> rating <int> subordinateRating <int>
                    //   role <...> nationality <NAT> charismatic <bool>
                    //   [foreignLeaderExempt <bool>] at <HEX>
                    requireTokens(source, line, 3);
                    Side side = new Side(t[1]);
                    Map<String, String> kv = keyValues(source, line, 3, Set.of());
                    for (String key : kv.keySet()) {
                        if (!Set.of("rating", "subordinateRating", "role", "nationality",
                                "charismatic", "foreignLeaderExempt", "at").contains(key)) {
                            throw error(source, line, "unknown leader key '" + key + "'");
                        }
                    }
                    Leader.Role role;
                    try { role = Leader.Role.valueOf(required(source, line, kv, "role")); }
                    catch (IllegalArgumentException e) { throw error(source, line, "unknown leader role"); }
                    leaders.add(new ScenarioDef.LeaderSpec(side, t[2],
                            parseInt(source, line, required(source, line, kv, "rating")),
                            parseInt(source, line, required(source, line, kv, "subordinateRating")),
                            role,
                            required(source, line, kv, "nationality"),
                            parseBool(source, line, required(source, line, kv, "charismatic")),
                            parseHex(source, line, required(source, line, kv, "at")),
                            kv.containsKey("foreignLeaderExempt")
                                    && parseBool(source, line, kv.get("foreignLeaderExempt"))));
                }
                case "baggage" -> {
                    // baggage <SIDE> at <HEX> vp <number> nationality <NAT>
                    // One line per baggage/supply train; several per scenario
                    // are allowed. Nationality is required, as for units/leaders.
                    requireTokens(source, line, 2);
                    Side side = new Side(t[1]);
                    Map<String, String> kv = keyValues(source, line, 2, Set.of());
                    for (String key : kv.keySet()) {
                        if (!Set.of("at", "vp", "nationality").contains(key)) {
                            throw error(source, line, "unknown baggage key '" + key + "'");
                        }
                    }
                    double vp = parseDouble(source, line, required(source, line, kv, "vp"));
                    if (vp <= 0) throw error(source, line, "baggage vp must be positive");
                    baggage.add(new ScenarioDef.BaggageSpec(side,
                            required(source, line, kv, "nationality"), vp,
                            parseHex(source, line, required(source, line, kv, "at"))));
                }
                case "unit" -> {
                    requireTokens(source, line, 3);
                    Side side = new Side(t[1]);
                    UnitType type;
                    try { type = UnitType.fromCode(t[2]); }
                    catch (IllegalArgumentException e) { throw error(source, line, e.getMessage()); }
                    // Optional display name: name="Västgöta regemente" (quoted,
                    // tokenized as one token) or name=<one-token>. Display only.
                    String unitName = null;
                    List<String> rest = new ArrayList<>();
                    for (int i = 0; i < t.length; i++) {
                        if (i >= 3 && t[i].startsWith("name=")) {
                            if (unitName != null) throw error(source, line, "duplicate name= for unit");
                            unitName = t[i].substring("name=".length());
                        } else {
                            rest.add(t[i]);
                        }
                    }
                    if (unitName != null && (unitName.isBlank()
                            || unitName.chars().anyMatch(Character::isISOControl))) {
                        throw error(source, line,
                                "unit name= must be non-blank text without control characters");
                    }
                    Line unitLine = new Line(line.number(), rest.toArray(String[]::new));
                    Map<String, String> kv = keyValues(source, unitLine, 3, Set.of("specific"));
                    for (String key : kv.keySet()) {
                        if (!Set.of("mp", "vp", "nationality", "at", "specific").contains(key)) {
                            throw error(source, line, "unknown unit key '" + key
                                    + "' (a display name is written name=\"...\")");
                        }
                    }
                    units.add(new ScenarioDef.UnitSpec(side, type,
                            parseInt(source, line, required(source, line, kv, "mp")),
                            parseDouble(source, line, required(source, line, kv, "vp")),
                            required(source, line, kv, "nationality"),
                            parseHex(source, line, required(source, line, kv, "at")),
                            kv.containsKey("specific"), unitName));
                }
                case "overstack" -> { requireTokens(source, line, 2); overstack.add(parseHex(source, line, t[1])); }
                case "victory", "victory-all" -> {
                    requireTokens(source, line, 3);
                    Side side = new Side(t[1]);
                    ScenarioDef.VictoryCondition condition = switch (t[2]) {
                        case "vp-at-least" -> {
                            requireTokens(source, line, 4);
                            yield new ScenarioDef.VictoryCondition.VpAtLeast(parseDouble(source, line, t[3]));
                        }
                        case "eliminate-all-units" -> {
                            requireTokens(source, line, 4);
                            yield new ScenarioDef.VictoryCondition.EliminateAllUnits(new Side(t[3]));
                        }
                        case "eliminate-leader" -> {
                            requireTokens(source, line, 4);
                            yield new ScenarioDef.VictoryCondition.EliminateLeader(t[3]);
                        }
                        case "leader-alive" -> {
                            requireTokens(source, line, 4);
                            yield new ScenarioDef.VictoryCondition.LeaderAlive(t[3]);
                        }
                        case "hold-hex" -> {
                            requireTokens(source, line, 4);
                            yield new ScenarioDef.VictoryCondition.HoldHex(parseHex(source, line, t[3]));
                        }
                        case "escaped-at-least" -> {
                            // escaped-at-least <int> [including-type <CODE>]
                            requireTokens(source, line, 4);
                            int count = parseInt(source, line, t[3]);
                            if (count < 1) {
                                throw error(source, line, "escaped-at-least count must be >= 1");
                            }
                            UnitType including = null;
                            if (t.length == 6 && t[4].equals("including-type")) {
                                try { including = UnitType.fromCode(t[5]); }
                                catch (IllegalArgumentException e) { throw error(source, line, e.getMessage()); }
                            } else if (t.length != 4) {
                                throw error(source, line, "expected 'escaped-at-least <int> "
                                        + "[including-type <CODE>]'");
                            }
                            yield new ScenarioDef.VictoryCondition.EscapedAtLeast(count, including);
                        }
                        default -> throw error(source, line, "unknown victory condition '" + t[2] + "'");
                    };
                    if (t[0].equals("victory-all")) {
                        andGroups.computeIfAbsent(side, k -> new ArrayList<>()).add(condition);
                    } else {
                        victoryGroups.add(new ScenarioDef.VictoryGroup(side, false, List.of(condition)));
                    }
                }
                case "timeout" -> {
                    // timeout <SIDE|BOTH_LOSE|DRAW>
                    // timeout <SIDE> leader-alive <LeaderName>  (side wins on
                    // time only if that leader survives; otherwise both lose)
                    requireTokens(source, line, 2);
                    if (timeout != null) throw error(source, line, "duplicate timeout directive");
                    if (t.length == 2) {
                        timeout = switch (t[1]) {
                            case "BOTH_LOSE" -> new ScenarioDef.TimeoutOutcome.BothLose();
                            case "DRAW" -> new ScenarioDef.TimeoutOutcome.Draw();
                            default -> new ScenarioDef.TimeoutOutcome.SideWins(new Side(t[1]));
                        };
                    } else if (t.length == 4 && t[2].equals("leader-alive")
                            && !t[1].equals("BOTH_LOSE") && !t[1].equals("DRAW")) {
                        timeout = new ScenarioDef.TimeoutOutcome.SideWinsIfLeaderAlive(
                                new Side(t[1]), t[3]);
                    } else {
                        throw error(source, line, "expected 'timeout <SIDE|BOTH_LOSE|DRAW>' or "
                                + "'timeout <SIDE> leader-alive <LeaderName>'");
                    }
                }

                case "terrain-effects" -> {
                    // terrain-effects <TYPE> [stop <bool>] [blocksLos <bool>]
                    // Scenario override of the chart stop/LOS values for one
                    // terrain type (e.g. swamp); at least one key required.
                    requireTokens(source, line, 4);
                    TerrainType type;
                    try { type = TerrainType.fromName(t[1]); }
                    catch (IllegalArgumentException e) { throw error(source, line, e.getMessage()); }
                    Map<String, String> kv = keyValues(source, line, 2, Set.of());
                    for (String key : kv.keySet()) {
                        if (!Set.of("stop", "blocksLos").contains(key)) {
                            throw error(source, line, "unknown terrain-effects key '" + key
                                    + "' (only stop and blocksLos can be overridden)");
                        }
                    }
                    if (kv.isEmpty()) {
                        throw error(source, line, "terrain-effects needs stop and/or blocksLos");
                    }
                    if (terrainEffectOverrides.put(type, new ScenarioDef.TerrainEffectOverride(
                            kv.containsKey("stop") ? parseBool(source, line, kv.get("stop")) : null,
                            kv.containsKey("blocksLos") ? parseBool(source, line, kv.get("blocksLos")) : null)) != null) {
                        throw error(source, line, "duplicate terrain-effects directive for " + type);
                    }
                }
                case "cap-schedule" -> {
                    // cap-schedule <SIDE> fromTurn <int> baseCap <int>
                    requireTokens(source, line, 6);
                    Side side = new Side(t[1]);
                    Map<String, String> kv = keyValues(source, line, 2, Set.of());
                    for (String key : kv.keySet()) {
                        if (!Set.of("fromTurn", "baseCap").contains(key)) {
                            throw error(source, line, "unknown cap-schedule key '" + key + "'");
                        }
                    }
                    int fromTurn = parseInt(source, line, required(source, line, kv, "fromTurn"));
                    int scheduled = parseInt(source, line, required(source, line, kv, "baseCap"));
                    if (fromTurn < 1) throw error(source, line, "cap-schedule fromTurn must be >= 1");
                    if (scheduled < 0) throw error(source, line, "cap-schedule baseCap must be >= 0");
                    if (capSchedule.stream().anyMatch(e -> e.side().equals(side) && e.fromTurn() == fromTurn)) {
                        throw error(source, line, "duplicate cap-schedule for " + side + " fromTurn " + fromTurn);
                    }
                    capSchedule.add(new ScenarioDef.CapSchedule(side, fromTurn, scheduled));
                }
                case "leader-move-limit" -> {
                    // leader-move-limit <LeaderName> <int>
                    if (t.length != 3) throw error(source, line, "expected 'leader-move-limit <LeaderName> <int>'");
                    int limit = parseInt(source, line, t[2]);
                    if (limit < 0) throw error(source, line, "leader-move-limit must be >= 0");
                    if (leaderMoveLimits.put(t[1], limit) != null) {
                        throw error(source, line, "duplicate leader-move-limit for " + t[1]);
                    }
                }
                case "fortified-city" -> {
                    // fortified-city <HEX>: this hex alone is a Fortified City,
                    // whoever occupies it (a fortress hex; Towns do not count).
                    if (t.length != 2) throw error(source, line, "expected 'fortified-city <HEX>'");
                    if (!fortifiedCityHexes.add(parseHex(source, line, t[1]))) {
                        throw error(source, line, "duplicate fortified-city hex " + t[1]);
                    }
                }
                case "ignore-entrenchment" -> {
                    // ignore-entrenchment <SIDE> [nationality=<NAT>] [types=<CODE,...>]
                    requireTokens(source, line, 2);
                    Side side = new Side(t[1]);
                    String nationality = null;
                    Set<UnitType> types = new HashSet<>();
                    for (int i = 2; i < t.length; i++) {
                        if (t[i].startsWith("nationality=") && nationality == null
                                && t[i].length() > "nationality=".length()) {
                            nationality = t[i].substring("nationality=".length());
                        } else if (t[i].startsWith("types=") && types.isEmpty()) {
                            for (String code : t[i].substring("types=".length()).split(",")) {
                                try { types.add(UnitType.fromCode(code)); }
                                catch (IllegalArgumentException e) { throw error(source, line, e.getMessage()); }
                            }
                            if (types.isEmpty()) throw error(source, line, "types= needs at least one unit type");
                        } else {
                            throw error(source, line, "expected [nationality=<NAT>] [types=<CODE,...>] "
                                    + "after ignore-entrenchment side, got '" + t[i] + "'");
                        }
                    }
                    ignoreEntrenchment.add(new ScenarioDef.IgnoreEntrenchment(side, nationality, types));
                }
                case "vphex-group" -> {
                    // vphex-group <SIDE> terrain <TYPE> per <int> vp <number>
                    requireTokens(source, line, 8);
                    Side side = new Side(t[1]);
                    Map<String, String> kv = keyValues(source, line, 2, Set.of());
                    for (String key : kv.keySet()) {
                        if (!Set.of("terrain", "per", "vp").contains(key)) {
                            throw error(source, line, "unknown vphex-group key '" + key + "'");
                        }
                    }
                    TerrainType terrainType;
                    try { terrainType = TerrainType.fromName(required(source, line, kv, "terrain")); }
                    catch (IllegalArgumentException e) { throw error(source, line, e.getMessage()); }
                    int per = parseInt(source, line, required(source, line, kv, "per"));
                    double vp = parseDouble(source, line, required(source, line, kv, "vp"));
                    if (per < 1) throw error(source, line, "vphex-group per must be >= 1");
                    if (vp <= 0) throw error(source, line, "vphex-group vp must be positive");
                    if (vpHexGroups.stream().anyMatch(g -> g.side().equals(side) && g.terrain() == terrainType)) {
                        throw error(source, line, "duplicate vphex-group for " + side + " terrain " + terrainType);
                    }
                    vpHexGroups.add(new ScenarioDef.VpHexGroup(side, terrainType, per, vp));
                }
                case "exit-hex" -> {
                    // exit-hex <SIDE> <HEX>
                    if (t.length != 3) throw error(source, line, "expected 'exit-hex <SIDE> <HEX>'");
                    ScenarioDef.ExitHex exit = new ScenarioDef.ExitHex(new Side(t[1]), parseHex(source, line, t[2]));
                    if (exitHexes.contains(exit)) throw error(source, line, "duplicate exit-hex " + t[1] + " " + t[2]);
                    exitHexes.add(exit);
                }
                case "ambush-achieved" -> {
                    // ambush-achieved <SIDE> [types=<CODE,...>] throughTurn <int>
                    requireTokens(source, line, 4);
                    Side side = new Side(t[1]);
                    Set<UnitType> types = new HashSet<>();
                    Integer throughTurn = null;
                    for (int i = 2; i < t.length; i++) {
                        if (t[i].startsWith("types=") && types.isEmpty()) {
                            for (String code : t[i].substring("types=".length()).split(",")) {
                                try { types.add(UnitType.fromCode(code)); }
                                catch (IllegalArgumentException e) { throw error(source, line, e.getMessage()); }
                            }
                            if (types.isEmpty()) throw error(source, line, "types= needs at least one unit type");
                        } else if (t[i].equals("throughTurn") && throughTurn == null && i + 1 < t.length) {
                            throughTurn = parseInt(source, line, t[++i]);
                        } else {
                            throw error(source, line, "expected [types=<CODE,...>] throughTurn <int> "
                                    + "after ambush-achieved side, got '" + t[i] + "'");
                        }
                    }
                    if (throughTurn == null) throw error(source, line, "ambush-achieved needs throughTurn <int>");
                    if (throughTurn < 1) throw error(source, line, "ambush-achieved throughTurn must be >= 1");
                    ambushAchieved.add(new ScenarioDef.AmbushAchieved(side, types, throughTurn));
                }
                default -> throw error(source, line, "unknown directive '" + t[0] + "'");
            }
        }
        for (Map.Entry<Side, List<ScenarioDef.VictoryCondition>> e : andGroups.entrySet()) {
            victoryGroups.add(new ScenarioDef.VictoryGroup(e.getKey(), true, e.getValue()));
        }
        if (name == null) throw new DataException(source + ": missing 'scenario' directive");
        if (turns == null) throw new DataException(source + ": missing 'turns' directive");
        if (first == null) throw new DataException(source + ": missing 'first' directive");
        if (timeout == null) timeout = new ScenarioDef.TimeoutOutcome.BothLose();
        return new ScenarioDef(name, turns, first, provisional, sides, baseCap, terrain,
                vpHexes, ssrAssignments, leaders, units, overstack, victoryGroups, timeout, immobile,
                hillEffects == null ? ScenarioDef.HillEffects.HILL_TO_HILL : hillEffects,
                impassableTerrain, baggage, terrainEffectOverrides, capSchedule, leaderMoveLimits,
                fortifiedCityHexes, ignoreEntrenchment, vpHexGroups, exitHexes, ambushAchieved,
                date, subtitle,
                backgroundParagraphs.isEmpty() ? null : String.join("\n\n", backgroundParagraphs),
                planLines);
    }

    // -------------------------------------------------------------- validator

    /** Validates all data under dataDir. Hard errors vs provisional/incomplete warnings. */
    public static ValidationReport validate(Path dataDir) {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        LoadedData data;
        try {
            data = loadAll(dataDir);
        } catch (DataException | IOException e) {
            errors.add(e.getMessage());
            return new ValidationReport(errors, warnings);
        }
        ChartData charts = data.charts();

        // Chart completeness warnings for unknown ("?") values. Absent battle-chart
        // cells are blank printed cells (cannot perform), not missing data.
        int unknownTerrain = charts.unknownTerrainValues();
        if (unknownTerrain > 0) {
            warnings.add("terrain.txt: " + unknownTerrain + " unknown (?) terrain value(s)");
        }
        int missingCells = charts.missingBattleCells();
        if (missingCells > 0) {
            warnings.add("battle-charts.txt: " + missingCells + " battle-chart cell(s) with unknown (?) values");
        }
        for (UnitType type : List.of(UnitType.CV, UnitType.DR, UnitType.HU)) {
            if (charts.chargeRangeOrNull(type) == null) {
                warnings.add("units.txt: charge range unknown for " + type.code());
            }
        }
        for (UnitType type : UnitType.values()) {
            if (charts.movementOrNull(type) == null) {
                warnings.add("units.txt: movement unknown for " + type.code());
            }
            UnitClass declared = charts.declaredClassOrNull(type);
            if (declared != null && declared != type.unitClass()) {
                errors.add("units.txt: class of " + type.code() + " is " + declared
                        + " but engine expects " + type.unitClass());
            }
        }
        for (Map.Entry<String, Integer> e : charts.actionCaps().entrySet()) {
            if (e.getValue() == null) warnings.add("units.txt: CAP cost unknown for action " + e.getKey());
        }
        charts.actionCapOverrides().forEach((action, byType) -> byType.forEach((type, cap) -> {
            if (cap == null) warnings.add("units.txt: CAP cost unknown for action " + action + " by " + type.code());
        }));
        for (List<ChartData.SsrDef> effects : charts.ssrDefs().values()) {
            for (ChartData.SsrDef def : effects) validateSsrDef(def, errors);
        }
        if (data.scenarios().isEmpty()) warnings.add("no scenario files found");

        for (ScenarioDef scenario : data.scenarios()) {
            validateScenario(scenario, charts, errors, warnings);
        }
        return new ValidationReport(errors, warnings);
    }

    /** Checks one SSR effect line against the grammar in data/charts/ssr.txt. */
    private static void validateSsrDef(ChartData.SsrDef def, List<String> errors) {
        String prefix = "ssr.txt: SSR " + def.name() + " (" + def.effectCode() + "): ";
        List<String> p = def.params();
        java.util.function.Predicate<String> isInt = v -> {
            try { Integer.parseInt(v); return true; } catch (NumberFormatException e) { return false; }
        };
        java.util.function.Predicate<String> isScope = v -> {
            for (String token : v.split(",")) {
                if (token.equals("ALL") || token.equals("MI")) continue; // MI = old GR code
                boolean ok = false;
                for (UnitClass c : UnitClass.values()) if (token.equals(c.name())) ok = true;
                for (UnitType t : UnitType.values()) if (token.equals(t.code())) ok = true;
                if (!ok) return false;
            }
            return true;
        };
        java.util.function.Predicate<String> isKinds = v -> {
            for (String token : v.split(",")) {
                if (token.equals("ALL") || token.equals("FIRE")) continue;
                boolean ok = false;
                for (CombatKind k : CombatKind.values()) if (token.equals(k.name())) ok = true;
                if (!ok) return false;
            }
            return true;
        };
        java.util.function.Predicate<String> isTerrains = v -> {
            for (String token : v.split(",")) {
                boolean ok = false;
                for (TerrainType t : TerrainType.values()) if (token.equals(t.name())) ok = true;
                if (!ok) return false;
            }
            return true;
        };
        switch (def.effectCode()) {
            case "DICE_DELTA", "DICE_DRM", "TARGET_DICE_DELTA" -> {
                if (p.size() < 3 || !isInt.test(p.get(0)) || !isScope.test(p.get(1)) || !isKinds.test(p.get(2))) {
                    errors.add(prefix + "expected <int> <scope> <kinds> [conditions], got " + p);
                }
                for (int i = 3; i < p.size(); i++) {
                    String cond = p.get(i);
                    boolean ok = (cond.startsWith("MP_AT_LEAST_") && isInt.test(cond.substring("MP_AT_LEAST_".length())))
                            || (cond.startsWith("FROM_TERRAIN=") && isTerrains.test(cond.substring("FROM_TERRAIN=".length())))
                            || (cond.startsWith("TARGET_TERRAIN=") && isTerrains.test(cond.substring("TARGET_TERRAIN=".length())))
                            || (cond.startsWith("ATTACKER=") && isScope.test(cond.substring("ATTACKER=".length())));
                    if (!ok) errors.add(prefix + "unknown condition '" + cond + "'");
                }
            }
            case "NO_CLEAR_CHARGE_BONUS", "NO_FIRE", "RETREAT_DESTROYS",
                 "AUTO_RETREAT_FROM_INFANTRY_CLOSE", "UNWIELDY_CHARGE" -> {
                if (p.size() != 1 || !isScope.test(p.get(0))) {
                    errors.add(prefix + "expected <scope>, got " + p);
                }
            }
            case "NO_CLOSE_OR_CHARGE_INTO" -> {
                if (p.size() != 1 || !isTerrains.test(p.get(0))) {
                    errors.add(prefix + "expected <terrainList>, got " + p);
                }
            }
            case "MOVE_CAP_COST" -> {
                if (p.size() != 2 || !isInt.test(p.get(0)) || !isScope.test(p.get(1))) {
                    errors.add(prefix + "expected <int> <scope>, got " + p);
                }
            }
            case "CAP_COST_AT_MOST" -> {
                // Only unit actions go through Engine.effectiveCost, so a
                // cap on anything else would silently never apply.
                if (p.size() != 3 || !List.of("MOVE", "FIRE", "SKIRMISH", "CLOSE", "CHARGE")
                                .contains(p.get(0))
                        || !isInt.test(p.get(1)) || Integer.parseInt(p.get(1)) < 0
                        || !isScope.test(p.get(2))) {
                    errors.add(prefix + "expected <MOVE|FIRE|SKIRMISH|CLOSE|CHARGE> "
                            + "<non-negative int> <scope>, got " + p);
                }
            }
            case "REACTION_DRM" -> {
                if (p.size() < 2 || p.size() > 3 || !isInt.test(p.get(0)) || !isScope.test(p.get(1))
                        || (p.size() == 3 && !p.get(2).equals("VS_HORSEMEN"))) {
                    errors.add(prefix + "expected <int> <scope> [VS_HORSEMEN], got " + p);
                }
            }
            default -> errors.add(prefix + "unknown effect code");
        }
    }

    /**
     * Validates one in-memory scenario (the editor's live check; no files
     * read): the same checks {@link #validate(Path)} runs per shipped
     * scenario — stacking, exactly one Army Commander per side, undefined
     * traits, off-board hexes, duplicates, dangling leader/side references,
     * out-of-range values — returned as plain error/warning strings an
     * editor can list verbatim. Never throws for a merely invalid scenario.
     * Whether the scenario can be written in the .scenario format at all is
     * {@link ScenarioWriter}'s separate report ({@link ScenarioDraft#validate}
     * combines both).
     */
    public static ValidationReport validateScenario(ScenarioDef scenario, ChartData charts) {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        validateScenario(scenario, charts, errors, warnings);
        return new ValidationReport(List.copyOf(errors), List.copyOf(warnings));
    }

    private static void validateScenario(ScenarioDef s, ChartData charts,
                                         List<String> errors, List<String> warnings) {
        String prefix = "scenario " + s.name() + ": ";
        validateScenarioShape(s, prefix, errors, warnings);
        if (s.date() == null) warnings.add(prefix + "no date directive (chronological list order)");
        if (s.subtitle() == null) warnings.add(prefix + "no subtitle directive");
        if (s.background() == null) warnings.add(prefix + "no background directive");
        // Every placed hex must exist on the 113-hex board (no M2/M4/M6/M8).
        for (Hex hex : s.terrain().keySet()) {
            if (!HexGrid.onBoard(hex)) errors.add(prefix + "terrain on nonexistent hex " + hex);
        }
        for (Map.Entry<Hex, ScenarioDef.TerrainPlacement> e : s.terrain().entrySet()) {
            Integer facing = e.getValue().facing();
            if (e.getValue().type() == TerrainType.ENTRENCHMENT
                    && (facing == null || facing < 0 || facing > 5)) {
                errors.add(prefix + "ENTRENCHMENT at " + e.getKey() + " requires facing 0-5");
            }
            if (e.getValue().type() != TerrainType.ENTRENCHMENT && facing != null) {
                errors.add(prefix + "facing on non-ENTRENCHMENT terrain at " + e.getKey());
            }
        }
        for (Hex hex : s.vpHexes().keySet()) {
            if (!HexGrid.onBoard(hex)) errors.add(prefix + "VP hex " + hex + " does not exist");
        }
        for (ScenarioDef.LeaderSpec l : s.leaders()) {
            if (!HexGrid.onBoard(l.hex())) {
                errors.add(prefix + "leader " + l.name() + " on nonexistent hex " + l.hex());
            }
        }
        for (ScenarioDef.UnitSpec u : s.units()) {
            if (!HexGrid.onBoard(u.hex())) {
                errors.add(prefix + "unit " + u.type().code() + " on nonexistent hex " + u.hex());
            }
        }
        for (Hex hex : s.overstackHexes()) {
            if (!HexGrid.onBoard(hex)) errors.add(prefix + "overstack hex " + hex + " does not exist");
        }
        for (ScenarioDef.VictoryGroup g : s.victoryGroups()) {
            for (ScenarioDef.VictoryCondition c : g.conditions()) {
                if (c instanceof ScenarioDef.VictoryCondition.HoldHex hold
                        && !HexGrid.onBoard(hold.hex())) {
                    errors.add(prefix + "hold-hex " + hold.hex() + " does not exist");
                }
            }
        }
        if (s.provisional()) {
            warnings.add(prefix + "marked provisional - setup is incomplete");
        }
        if (s.sides().size() != 2) errors.add(prefix + "expected exactly 2 sides, got " + s.sides());
        if (!s.sides().contains(s.firstSide())) errors.add(prefix + "first side " + s.firstSide() + " is not a declared side");
        for (Side side : s.sides()) {
            if (!s.baseCap().containsKey(side)) errors.add(prefix + "missing baseCap for " + side);
            long acs = s.leaders().stream()
                    .filter(l -> l.side().equals(side) && l.role() == Leader.Role.ARMY_COMMANDER).count();
            if (acs != 1) {
                String msg = prefix + side + " has " + acs + " Army Commander(s), expected exactly 1";
                if (s.provisional()) warnings.add(msg + " (provisional)"); else errors.add(msg);
            }
            long unitCount = s.units().stream().filter(u -> u.side().equals(side)).count();
            if (unitCount == 0) {
                String msg = prefix + side + " has no units";
                if (s.provisional()) warnings.add(msg + " (provisional)"); else errors.add(msg);
            }
        }
        for (ScenarioDef.SsrAssignment a : s.ssrAssignments()) {
            if (!s.sides().contains(a.side())) errors.add(prefix + "SSR for undeclared side " + a.side());
            if (!charts.hasSsr(a.name())) errors.add(prefix + "undefined SSR " + a.name());
            if (!a.active()) warnings.add(prefix + "SSR " + a.name() + " for " + a.side() + " is inactive");
            if (a.nationality() != null && s.units().stream().noneMatch(u ->
                    u.side().equals(a.side()) && u.nationality().equals(a.nationality()))) {
                warnings.add(prefix + "SSR " + a.name() + " for " + a.side()
                        + " is scoped to nationality " + a.nationality()
                        + ", which no unit of that side has (it would never apply)");
            }
            if (!a.scopeTerrains().isEmpty() && charts.hasSsr(a.name())
                    && charts.ssrEffects(a.name()).stream().noneMatch(def -> def.params().stream()
                            .anyMatch(param -> param.startsWith("FROM_TERRAIN=")
                                    || param.startsWith("TARGET_TERRAIN=")))) {
                warnings.add(prefix + "SSR " + a.name() + " for " + a.side()
                        + " has a terrains= scope but the SSR definition has no "
                        + "FROM_TERRAIN=/TARGET_TERRAIN= condition (it would never apply)");
            }
        }
        for (ScenarioDef.BaggageSpec b : s.baggage()) {
            if (!s.sides().contains(b.side())) {
                errors.add(prefix + "baggage for undeclared side " + b.side());
            }
            if (!HexGrid.onBoard(b.hex())) {
                errors.add(prefix + "baggage on nonexistent hex " + b.hex());
            }
            TerrainType terrain = s.terrainAt(b.hex());
            if (terrain == TerrainType.SWAMP || terrain == TerrainType.RIVER) {
                errors.add(prefix + "baggage starts in " + terrain + " at " + b.hex()
                        + " (baggage may not enter Swamp/River)");
            }
            if (b.vp() <= 0) errors.add(prefix + "baggage at " + b.hex() + " has non-positive VP");
        }
        for (ScenarioDef.Immobility im : s.immobile()) {
            if (!s.sides().contains(im.side())) errors.add(prefix + "immobile for undeclared side " + im.side());
            if (im.throughTurn() < 1) errors.add(prefix + "immobile throughTurn must be >= 1");
        }
        for (TerrainType type : s.terrainEffectOverrides().keySet()) {
            if (s.terrain().values().stream().noneMatch(pl -> pl.type() == type)) {
                warnings.add(prefix + "terrain-effects override for " + type
                        + " but no hex has that terrain (it would never apply)");
            }
        }
        for (ScenarioDef.CapSchedule entry : s.capSchedule()) {
            if (!s.sides().contains(entry.side())) {
                errors.add(prefix + "cap-schedule for undeclared side " + entry.side());
            }
            if (entry.fromTurn() > s.turns()) {
                warnings.add(prefix + "cap-schedule for " + entry.side() + " fromTurn "
                        + entry.fromTurn() + " is after the turn limit (it would never apply)");
            }
        }
        for (Map.Entry<String, Integer> e : s.leaderMoveLimits().entrySet()) {
            if (s.leaders().stream().noneMatch(l -> l.name().equals(e.getKey()))) {
                errors.add(prefix + "leader-move-limit references unknown leader " + e.getKey());
            }
            if (e.getValue() > 4) {
                warnings.add(prefix + "leader-move-limit for " + e.getKey() + " is " + e.getValue()
                        + ", above the leader movement allowance 4 (it would never bind)");
            }
        }
        for (Hex hex : s.fortifiedCityHexes()) {
            if (!HexGrid.onBoard(hex)) errors.add(prefix + "fortified-city hex " + hex + " does not exist");
        }
        for (ScenarioDef.IgnoreEntrenchment rule : s.ignoreEntrenchment()) {
            if (!s.sides().contains(rule.side())) {
                errors.add(prefix + "ignore-entrenchment for undeclared side " + rule.side());
            }
            if (s.units().stream().noneMatch(u -> u.side().equals(rule.side())
                    && (rule.nationality() == null || rule.nationality().equals(u.nationality()))
                    && (rule.types().isEmpty() || rule.types().contains(u.type())))) {
                warnings.add(prefix + "ignore-entrenchment for " + rule.side()
                        + " matches no unit of that side (it would never apply)");
            }
            if (s.terrain().values().stream().noneMatch(pl -> pl.type() == TerrainType.ENTRENCHMENT)) {
                warnings.add(prefix + "ignore-entrenchment but the scenario has no Entrenchment hex");
            }
        }
        for (ScenarioDef.VpHexGroup group : s.vpHexGroups()) {
            if (!s.sides().contains(group.side())) {
                errors.add(prefix + "vphex-group for undeclared side " + group.side());
            }
            long hexes = s.terrain().values().stream().filter(pl -> pl.type() == group.terrain()).count();
            if (hexes < group.per()) {
                warnings.add(prefix + "vphex-group for " + group.side() + " needs " + group.per()
                        + " " + group.terrain() + " hexes but the scenario has " + hexes
                        + " (it can never score)");
            }
        }
        for (ScenarioDef.ExitHex exit : s.exitHexes()) {
            if (!s.sides().contains(exit.side())) {
                errors.add(prefix + "exit-hex for undeclared side " + exit.side());
            }
            if (!HexGrid.onBoard(exit.hex())) {
                errors.add(prefix + "exit-hex " + exit.hex() + " does not exist");
            }
        }
        for (ScenarioDef.AmbushAchieved rule : s.ambushAchieved()) {
            if (!s.sides().contains(rule.side())) {
                errors.add(prefix + "ambush-achieved for undeclared side " + rule.side());
            }
            if (s.units().stream().noneMatch(u -> u.side().equals(rule.side())
                    && (rule.types().isEmpty() || rule.types().contains(u.type())))) {
                warnings.add(prefix + "ambush-achieved for " + rule.side()
                        + " matches no unit of that side (it would never apply)");
            }
        }
        for (ScenarioDef.LeaderSpec l : s.leaders()) {
            if (!s.sides().contains(l.side())) errors.add(prefix + "leader " + l.name() + " for undeclared side " + l.side());
            if (l.rating() < 0 || l.rating() > 4) warnings.add(prefix + "leader " + l.name() + " rating outside 0-4");
        }
        for (ScenarioDef.UnitSpec u : s.units()) {
            if (!s.sides().contains(u.side())) errors.add(prefix + "unit " + u.type().code() + " for undeclared side " + u.side());
            if (u.mp() < 1) errors.add(prefix + "unit " + u.type().code() + " at " + u.hex() + " has MP < 1");
        }
        // Initial stacking (overstack hexes exempt from the slot limit).
        // Baggage occupies one slot and may never stack with Infantry or
        // start in a hex with enemy units, overstack hex or not.
        Map<Hex, List<ScenarioDef.UnitSpec>> byHex = new HashMap<>();
        for (ScenarioDef.UnitSpec u : s.units()) byHex.computeIfAbsent(u.hex(), k -> new ArrayList<>()).add(u);
        Map<Hex, List<ScenarioDef.BaggageSpec>> baggageByHex = new HashMap<>();
        for (ScenarioDef.BaggageSpec b : s.baggage()) {
            baggageByHex.computeIfAbsent(b.hex(), k -> new ArrayList<>()).add(b);
        }
        Set<Hex> stackHexes = new HashSet<>(byHex.keySet());
        stackHexes.addAll(baggageByHex.keySet());
        for (Hex stackHex : stackHexes) {
            List<ScenarioDef.UnitSpec> stack = byHex.getOrDefault(stackHex, List.of());
            List<ScenarioDef.BaggageSpec> trains = baggageByHex.getOrDefault(stackHex, List.of());
            for (ScenarioDef.BaggageSpec b : trains) {
                for (ScenarioDef.UnitSpec u : stack) {
                    if (u.type().unitClass() == UnitClass.INFANTRY) {
                        errors.add(prefix + "baggage stacked with Infantry at " + stackHex);
                    }
                    if (!u.side().equals(b.side())) {
                        errors.add(prefix + "baggage shares hex " + stackHex + " with enemy units");
                    }
                }
            }
            if (s.overstackHexes().contains(stackHex)) continue;
            Set<Side> sidesInHex = new HashSet<>();
            Set<UnitClass> classes = new HashSet<>();
            for (ScenarioDef.UnitSpec u : stack) {
                sidesInHex.add(u.side());
                if (!classes.add(u.type().unitClass())) {
                    errors.add(prefix + "two " + u.type().unitClass() + " units stacked at " + stackHex);
                }
            }
            if (sidesInHex.size() > 1) errors.add(prefix + "enemy units share hex " + stackHex);
            TerrainType terrain = s.terrainAt(stackHex);
            if (charts.hasTerrain(terrain)) {
                Integer limit = charts.terrainDef(terrain).stacking();
                if (limit == null) {
                    if (stack.size() + trains.size() > 1) {
                        warnings.add(prefix + "stacking at " + stackHex + " cannot be checked ("
                                + terrain + " stacking limit unknown)");
                    }
                } else if (stack.size() + trains.size() > limit) {
                    errors.add(prefix + "stacking limit " + limit + " exceeded at " + stackHex);
                }
            }
        }
        for (Hex hex : s.overstackHexes()) {
            if (!byHex.containsKey(hex)) warnings.add(prefix + "overstack hex " + hex + " has no units");
        }
        for (ScenarioDef.VictoryGroup g : s.victoryGroups()) {
            if (!s.sides().contains(g.side())) errors.add(prefix + "victory group for undeclared side " + g.side());
            for (ScenarioDef.VictoryCondition c : g.conditions()) {
                if (c instanceof ScenarioDef.VictoryCondition.EliminateAllUnits e
                        && !s.sides().contains(e.side())) {
                    errors.add(prefix + "victory condition references undeclared side " + e.side());
                }
                if (c instanceof ScenarioDef.VictoryCondition.EliminateLeader e
                        && s.leaders().stream().noneMatch(l -> l.name().equals(e.leaderName()))) {
                    String msg = prefix + "victory condition references unknown leader " + e.leaderName();
                    if (s.provisional()) warnings.add(msg + " (provisional)"); else errors.add(msg);
                }
                if (c instanceof ScenarioDef.VictoryCondition.LeaderAlive e
                        && s.leaders().stream().noneMatch(l -> l.name().equals(e.leaderName()))) {
                    String msg = prefix + "victory condition references unknown leader " + e.leaderName();
                    if (s.provisional()) warnings.add(msg + " (provisional)"); else errors.add(msg);
                }
                if (c instanceof ScenarioDef.VictoryCondition.EscapedAtLeast
                        && s.exitHexesFor(g.side()).isEmpty()) {
                    String msg = prefix + "escaped-at-least victory for " + g.side()
                            + " but no exit-hex is declared for that side";
                    if (s.provisional()) warnings.add(msg + " (provisional)"); else errors.add(msg);
                }
            }
        }
        if (s.timeout() instanceof ScenarioDef.TimeoutOutcome.SideWins w && !s.sides().contains(w.side())) {
            errors.add(prefix + "timeout winner " + w.side() + " is not a declared side");
        }
        if (s.timeout() instanceof ScenarioDef.TimeoutOutcome.SideWinsIfLeaderAlive c) {
            if (!s.sides().contains(c.side())) {
                errors.add(prefix + "timeout winner " + c.side() + " is not a declared side");
            }
            if (s.leaders().stream().noneMatch(l -> l.name().equals(c.leaderName()))) {
                String msg = prefix + "conditional timeout references unknown leader " + c.leaderName();
                if (s.provisional()) warnings.add(msg + " (provisional)"); else errors.add(msg);
            }
        }
        if (s.victoryGroups().isEmpty()) warnings.add(prefix + "no victory conditions");
    }

    /**
     * Structural checks an in-memory (editor-built) scenario can violate
     * even though the parser rejects some of them in a file: duplicates,
     * out-of-range values, empty victory groups. Kept apart from the
     * long-standing per-directive checks above.
     */
    private static void validateScenarioShape(ScenarioDef s, String prefix,
                                              List<String> errors, List<String> warnings) {
        if (s.name() == null || s.name().isBlank()) errors.add(prefix + "scenario has no name");
        if (s.turns() < 1) errors.add(prefix + "turns must be >= 1, got " + s.turns());
        if (s.timeout() == null) errors.add(prefix + "no timeout outcome");
        if (s.hillEffects() == null) errors.add(prefix + "no hill-effects setting");
        if (new HashSet<>(s.sides()).size() != s.sides().size()) {
            errors.add(prefix + "duplicate side in " + s.sides());
        }
        s.baseCap().forEach((side, cap) -> {
            if (!s.sides().contains(side)) errors.add(prefix + "baseCap for undeclared side " + side);
            if (cap == null || cap < 0) errors.add(prefix + "baseCap for " + side + " must be >= 0");
        });
        s.vpHexes().forEach((hex, vp) -> {
            if (vp == null || !Double.isFinite(vp) || vp <= 0) {
                errors.add(prefix + "VP hex " + hex + " must have a positive VP value");
            }
        });
        Set<String> leaderNames = new HashSet<>();
        for (ScenarioDef.LeaderSpec l : s.leaders()) {
            if (!leaderNames.add(l.name())) {
                errors.add(prefix + "duplicate leader name " + l.name()
                        + " (victory conditions refer to leaders by name)");
            }
            if (l.subordinateRating() < 0 || l.subordinateRating() > 4) {
                warnings.add(prefix + "leader " + l.name() + " subordinateRating outside 0-4");
            }
        }
        Set<ScenarioDef.SsrAssignment> seenSsr = new HashSet<>();
        for (ScenarioDef.SsrAssignment a : s.ssrAssignments()) {
            if (!seenSsr.add(a)) {
                errors.add(prefix + "duplicate SSR assignment " + a.name() + " for " + a.side()
                        + " (its effects would apply twice)");
            }
            if (a.active() && s.ssrAssignments().stream().anyMatch(other -> other != a
                    && other.side().equals(a.side()) && other.name().equals(a.name())
                    && other.active() != a.active())) {
                errors.add(prefix + "SSR " + a.name() + " for " + a.side()
                        + " is listed as both active and inactive");
            }
        }
        Set<String> seenSchedule = new HashSet<>();
        for (ScenarioDef.CapSchedule e : s.capSchedule()) {
            if (e.fromTurn() < 1) errors.add(prefix + "cap-schedule fromTurn must be >= 1");
            if (e.baseCap() < 0) errors.add(prefix + "cap-schedule baseCap must be >= 0");
            if (!seenSchedule.add(e.side() + "@" + e.fromTurn())) {
                errors.add(prefix + "duplicate cap-schedule for " + e.side()
                        + " fromTurn " + e.fromTurn());
            }
        }
        s.terrainEffectOverrides().forEach((type, o) -> {
            if (o.stop() == null && o.blocksLos() == null) {
                errors.add(prefix + "terrain-effects override for " + type
                        + " sets neither stop nor blocksLos");
            }
        });
        s.leaderMoveLimits().forEach((name, limit) -> {
            if (limit == null || limit < 0) {
                errors.add(prefix + "leader-move-limit for " + name + " must be >= 0");
            }
        });
        Set<String> seenGroups = new HashSet<>();
        for (ScenarioDef.VpHexGroup g : s.vpHexGroups()) {
            if (g.per() < 1) errors.add(prefix + "vphex-group per must be >= 1");
            if (!Double.isFinite(g.vp()) || g.vp() <= 0) {
                errors.add(prefix + "vphex-group vp must be positive");
            }
            if (!seenGroups.add(g.side() + "/" + g.terrain())) {
                errors.add(prefix + "duplicate vphex-group for " + g.side()
                        + " terrain " + g.terrain());
            }
        }
        if (new HashSet<>(s.exitHexes()).size() != s.exitHexes().size()) {
            errors.add(prefix + "duplicate exit-hex");
        }
        for (ScenarioDef.AmbushAchieved r : s.ambushAchieved()) {
            if (r.throughTurn() < 1) errors.add(prefix + "ambush-achieved throughTurn must be >= 1");
        }
        Set<String> unitNames = new HashSet<>();
        for (ScenarioDef.UnitSpec u : s.units()) {
            if (!Double.isFinite(u.vp()) || u.vp() < 0) {
                errors.add(prefix + "unit " + u.type().code() + " at " + u.hex()
                        + " has a negative/non-finite VP value");
            }
            if (u.name() != null) {
                if (u.name().isBlank() || u.name().chars().anyMatch(Character::isISOControl)) {
                    errors.add(prefix + "unit at " + u.hex() + " has a blank/control-character name");
                } else if (!unitNames.add(u.side() + "\0" + u.name())) {
                    warnings.add(prefix + "two " + u.side() + " units are both named \""
                            + u.name() + "\" (allowed, but the log cannot tell them apart by name)");
                }
            }
        }
        for (Side side : s.sides()) {
            long andGroups = s.victoryGroups().stream()
                    .filter(g -> g.side().equals(side) && g.all()).count();
            if (andGroups > 1) {
                errors.add(prefix + side + " has " + andGroups + " victory-all groups; the format"
                        + " holds exactly one conjunction group per side");
            }
        }
        for (ScenarioDef.VictoryGroup g : s.victoryGroups()) {
            if (g.conditions().isEmpty()) {
                errors.add(prefix + "empty victory group for " + g.side());
            }
            for (ScenarioDef.VictoryCondition c : g.conditions()) {
                if (c instanceof ScenarioDef.VictoryCondition.EscapedAtLeast e && e.count() < 1) {
                    errors.add(prefix + "escaped-at-least count must be >= 1");
                }
                if (c instanceof ScenarioDef.VictoryCondition.VpAtLeast v && !Double.isFinite(v.vp())) {
                    errors.add(prefix + "vp-at-least must be a finite number");
                }
            }
        }
    }
}
