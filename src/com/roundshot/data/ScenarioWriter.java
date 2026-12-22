package com.roundshot.data;

import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.Side;
import com.roundshot.core.TerrainType;
import com.roundshot.core.UnitType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Writes a {@link ScenarioDef} back in the .scenario format
 * (docs/DATA_FORMAT.md), the inverse of {@link DataLoader#parseScenario}.
 * Every directive the engine supports is covered: header (name, turns,
 * first, provisional, date, subtitle, background), hill-effects, sides and
 * base CAP, cap-schedule, terrain with entrenchment facing, impassable,
 * terrain-effects, fortified-city, vphex and vphex-group, overstack, SSR
 * assignments active and inactive with types=/nationality=/terrains=
 * scopes, immobile, ignore-entrenchment, ambush-achieved, leaders (incl.
 * foreignLeaderExempt), leader-move-limit, baggage, units (incl.
 * {@code specific} and the quoted {@code name="..."} display name),
 * exit-hex, victory/victory-all in all six condition forms, timeout in
 * all four forms, and the embedded AI plan section ({@code plan} lines,
 * written back verbatim in order; absent when the scenario has none, so
 * a plan-less scenario never grows a spurious section).
 *
 * <p>Output is deterministic (hex-keyed maps and sets sorted by board
 * position, lists in scenario order, OR victory lines before the
 * victory-all group) so re-saving an unedited scenario is a stable diff.
 * A scenario parsed from a file round-trips to an equal ScenarioDef.
 *
 * <p>What the format cannot say is <em>reported</em>, never silently
 * dropped or guessed: {@link #tryWrite} returns every problem (an
 * identifier with spaces or '#', prose containing '#', an off-board hex,
 * a duplicate the parser rejects, two victory-all groups for one side, a
 * missing base CAP, non-finite numbers, out-of-range values the parser
 * refuses, ...) and no text. Two normalizations are semantic, not lossy,
 * and therefore not problems: subtitle/background whitespace is collapsed
 * to single spaces per paragraph (exactly what the parser does), and an OR
 * victory group with several conditions is written as one {@code victory}
 * line per condition (each line is its own OR group; same win routes).
 * Comments and the original file's directive order are not part of a
 * ScenarioDef and do not survive.
 */
public final class ScenarioWriter {
    private ScenarioWriter() {}

    /** Serialized text, or the reasons there is none ({@code text} null). */
    public record Result(String text, List<String> problems) {
        public Result { problems = List.copyOf(problems); }
        public boolean ok() { return problems.isEmpty(); }
    }

    public static Result tryWrite(ScenarioDef s) {
        List<String> problems = new ArrayList<>();
        String text = new Emitter(s, problems).emit();
        return problems.isEmpty() ? new Result(text, problems) : new Result(null, problems);
    }

    /** The .scenario text, or a DataException listing every problem. */
    public static String write(ScenarioDef s) {
        Result result = tryWrite(s);
        if (!result.ok()) {
            throw new DataLoader.DataException("scenario " + s.name()
                    + " cannot be written in the .scenario format:\n  "
                    + String.join("\n  ", result.problems()));
        }
        return result.text();
    }

    /** Writes UTF-8 .scenario text to a file; nothing is written on problems. */
    public static void writeFile(ScenarioDef s, Path file) throws IOException {
        Files.writeString(file, write(s), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------- emitter

    private static final Comparator<Hex> BOARD_ORDER =
            Comparator.comparingInt(HexGrid::row).thenComparingInt(HexGrid::column);

    private static final class Emitter {
        private final ScenarioDef s;
        private final List<String> problems;
        private final StringBuilder out = new StringBuilder();

        Emitter(ScenarioDef s, List<String> problems) { this.s = s; this.problems = problems; }

        private void line(String text) { out.append(text).append('\n'); }
        private void blank() { out.append('\n'); }
        private void problem(String text) { problems.add(text); }

        /** A single-token identifier (side, nationality, leader/SSR/scenario name). */
        private String token(String value, String what) {
            if (value == null || value.isBlank() || value.indexOf('#') >= 0
                    || value.chars().anyMatch(c -> Character.isWhitespace(c)
                            || Character.isISOControl(c))) {
                problem(what + " '" + value + "' is not one token (no spaces or '#';"
                        + " use underscores)");
                return String.valueOf(value);
            }
            return value;
        }

        private String hex(Hex hex, String what) {
            if (hex == null || !HexGrid.onBoard(hex)) {
                problem(what + " is on a hex that does not exist (" + hex + ")");
                return String.valueOf(hex);
            }
            return HexGrid.label(hex);
        }

        private String number(double value, String what) {
            if (!Double.isFinite(value)) {
                problem(what + " is not a finite number (" + value + ")");
                return "0";
            }
            return value == Math.rint(value) && Math.abs(value) < 1e15
                    ? Long.toString((long) value) : Double.toString(value);
        }

        /** Free prose to end of line: whitespace collapsed, '#' impossible. */
        private String prose(String value, String what) {
            if (value.indexOf('#') >= 0) {
                problem(what + " contains '#' (it would start a comment)");
            }
            return value.strip().replaceAll("\\s+", " ");
        }

        private static String typeScope(Set<UnitType> types) {
            List<String> codes = new ArrayList<>();
            for (UnitType t : UnitType.values()) if (types.contains(t)) codes.add(t.code());
            return String.join(",", codes);
        }

        private static String terrainScope(Set<TerrainType> terrains) {
            List<String> names = new ArrayList<>();
            for (TerrainType t : TerrainType.values()) if (terrains.contains(t)) names.add(t.name());
            return String.join(",", names);
        }

        String emit() {
            header();
            sides();
            traits();
            terrain();
            pieces();
            scenarioRules();
            victory();
            plan();
            return out.toString();
        }

        /**
         * The embedded AI plan section: each stored line is one line of
         * the hints syntax behind a {@code plan} directive. Lines are
         * data, not prose: a '#' would start a comment on re-read and an
         * empty line is not a line at all, so both are problems.
         */
        private void plan() {
            if (s.planLines().isEmpty()) return;
            blank();
            for (String planLine : s.planLines()) {
                if (planLine == null || planLine.isBlank()) {
                    problem("a plan line is blank");
                    continue;
                }
                if (planLine.indexOf('#') >= 0) {
                    problem("plan line '" + planLine + "' contains '#' "
                            + "(it would start a comment)");
                    continue;
                }
                if (!planLine.equals(planLine.strip())) {
                    problem("plan line '" + planLine + "' has leading or "
                            + "trailing whitespace");
                    continue;
                }
                line("plan " + planLine);
            }
        }

        private void header() {
            line("scenario " + token(s.name(), "scenario name"));
            line("turns " + s.turns());
            line("first " + token(s.firstSide() == null ? null : s.firstSide().name(), "first side"));
            line("provisional " + s.provisional());
            if (s.date() != null) line("date " + s.date());
            if (s.subtitle() != null && !s.subtitle().isBlank()) {
                line("subtitle " + prose(s.subtitle(), "subtitle"));
            } else if (s.subtitle() != null) {
                problem("subtitle is blank (leave it absent instead)");
            }
            if (s.background() != null) {
                boolean any = false;
                for (String paragraph : s.background().split("\\R\\s*\\R")) {
                    if (paragraph.isBlank()) continue;
                    line("background " + prose(paragraph, "background"));
                    any = true;
                }
                if (!any) problem("background is blank (leave it absent instead)");
            }
            if (s.hillEffects() == null) problem("no hill-effects setting");
            else if (s.hillEffects() == ScenarioDef.HillEffects.ALWAYS) line("hill-effects always");
            // HILL_TO_HILL is the parser default; omitting it keeps files clean.
        }

        private void sides() {
            if (new HashSet<>(s.sides()).size() != s.sides().size()) {
                problem("duplicate side in " + s.sides());
            }
            for (Side side : s.sides()) {
                Integer cap = s.baseCap().get(side);
                if (cap == null) problem("side " + side + " has no baseCap");
                line("side " + token(side.name(), "side name") + " baseCap " + (cap == null ? 0 : cap));
            }
            for (Side side : s.baseCap().keySet()) {
                if (!s.sides().contains(side)) problem("baseCap for undeclared side " + side);
            }
            Set<String> seen = new HashSet<>();
            for (ScenarioDef.CapSchedule e : s.capSchedule()) {
                if (e.fromTurn() < 1) problem("cap-schedule fromTurn must be >= 1 (" + e.side() + ")");
                if (e.baseCap() < 0) problem("cap-schedule baseCap must be >= 0 (" + e.side() + ")");
                if (!seen.add(e.side() + "@" + e.fromTurn())) {
                    problem("duplicate cap-schedule for " + e.side() + " fromTurn " + e.fromTurn());
                }
                line("cap-schedule " + token(e.side().name(), "side name")
                        + " fromTurn " + e.fromTurn() + " baseCap " + e.baseCap());
            }
        }

        private void traits() {
            for (ScenarioDef.SsrAssignment a : s.ssrAssignments()) {
                String name = token(a.name(), "SSR name");
                if (name.startsWith("types=") || name.startsWith("nationality=")
                        || name.startsWith("terrains=")) {
                    problem("SSR name '" + name + "' looks like a scope token");
                }
                StringBuilder sb = new StringBuilder(a.active() ? "ssr " : "ssr-inactive ")
                        .append(token(a.side().name(), "side name")).append(' ').append(name);
                if (!a.scopeTypes().isEmpty()) sb.append(" types=").append(typeScope(a.scopeTypes()));
                if (a.nationality() != null) {
                    sb.append(" nationality=").append(token(a.nationality(), "nationality"));
                }
                if (!a.scopeTerrains().isEmpty()) {
                    sb.append(" terrains=").append(terrainScope(a.scopeTerrains()));
                }
                line(sb.toString());
            }
        }

        private void terrain() {
            if (s.terrain().isEmpty() && s.vpHexes().isEmpty() && s.impassableTerrain().isEmpty()
                    && s.terrainEffectOverrides().isEmpty() && s.fortifiedCityHexes().isEmpty()
                    && s.vpHexGroups().isEmpty() && s.overstackHexes().isEmpty()) return;
            blank();
            Map<Hex, ScenarioDef.TerrainPlacement> sorted = new TreeMap<>(BOARD_ORDER);
            sorted.putAll(s.terrain());
            sorted.forEach((hex, p) -> {
                if (p.type() == TerrainType.ENTRENCHMENT
                        && (p.facing() == null || p.facing() < 0 || p.facing() > 5)) {
                    problem("ENTRENCHMENT at " + hex + " requires facing 0-5");
                }
                if (p.type() != TerrainType.ENTRENCHMENT && p.facing() != null) {
                    problem("facing on non-ENTRENCHMENT terrain at " + hex);
                }
                line("terrain " + hex(hex, "terrain") + " " + p.type()
                        + (p.facing() == null ? "" : " facing " + p.facing()));
            });
            for (TerrainType t : TerrainType.values()) {
                if (s.impassableTerrain().contains(t)) line("impassable " + t);
            }
            for (TerrainType t : TerrainType.values()) {
                ScenarioDef.TerrainEffectOverride o = s.terrainEffectOverrides().get(t);
                if (o == null) continue;
                if (o.stop() == null && o.blocksLos() == null) {
                    problem("terrain-effects override for " + t + " sets neither stop nor blocksLos");
                    continue;
                }
                line("terrain-effects " + t
                        + (o.stop() == null ? "" : " stop " + o.stop())
                        + (o.blocksLos() == null ? "" : " blocksLos " + o.blocksLos()));
            }
            s.fortifiedCityHexes().stream().sorted(BOARD_ORDER)
                    .forEach(h -> line("fortified-city " + hex(h, "fortified-city")));
            Map<Hex, Double> vp = new TreeMap<>(BOARD_ORDER);
            vp.putAll(s.vpHexes());
            vp.forEach((h, v) -> line("vphex " + hex(h, "VP hex") + " " + number(v, "VP hex " + h)));
            Set<String> seenGroups = new HashSet<>();
            for (ScenarioDef.VpHexGroup g : s.vpHexGroups()) {
                if (g.per() < 1) problem("vphex-group per must be >= 1 (" + g.side() + ")");
                if (g.vp() <= 0) problem("vphex-group vp must be positive (" + g.side() + ")");
                if (!seenGroups.add(g.side() + "/" + g.terrain())) {
                    problem("duplicate vphex-group for " + g.side() + " terrain " + g.terrain());
                }
                line("vphex-group " + token(g.side().name(), "side name") + " terrain " + g.terrain()
                        + " per " + g.per() + " vp " + number(g.vp(), "vphex-group vp"));
            }
            s.overstackHexes().stream().sorted(BOARD_ORDER)
                    .forEach(h -> line("overstack " + hex(h, "overstack hex")));
        }

        private void pieces() {
            blank();
            for (ScenarioDef.BaggageSpec b : s.baggage()) {
                if (b.vp() <= 0) problem("baggage at " + b.hex() + " vp must be positive");
                line("baggage " + token(b.side().name(), "side name")
                        + " at " + hex(b.hex(), "baggage")
                        + " vp " + number(b.vp(), "baggage vp")
                        + " nationality " + token(b.nationality(), "nationality"));
            }
            if (!s.baggage().isEmpty()) blank();
            for (ScenarioDef.LeaderSpec l : s.leaders()) {
                line("leader " + token(l.side().name(), "side name") + " "
                        + token(l.name(), "leader name")
                        + " rating " + l.rating() + " subordinateRating " + l.subordinateRating()
                        + " role " + l.role()
                        + " nationality " + token(l.nationality(), "nationality")
                        + " charismatic " + l.charismatic()
                        + (l.foreignLeaderExempt() ? " foreignLeaderExempt true" : "")
                        + " at " + hex(l.hex(), "leader " + l.name()));
            }
            for (ScenarioDef.UnitSpec u : s.units()) {
                StringBuilder sb = new StringBuilder("unit ")
                        .append(token(u.side().name(), "side name")).append(' ').append(u.type().code())
                        .append(" mp ").append(u.mp())
                        .append(" vp ").append(number(u.vp(), "unit vp at " + u.hex()))
                        .append(" nationality ").append(token(u.nationality(), "nationality"))
                        .append(" at ").append(hex(u.hex(), "unit " + u.type().code()));
                if (u.specific()) sb.append(" specific");
                if (u.name() != null) {
                    if (u.name().isBlank()
                            || u.name().chars().anyMatch(Character::isISOControl)) {
                        problem("unit at " + u.hex() + " has a blank/control-character name");
                    }
                    sb.append(" name=\"")
                            .append(u.name().replace("\\", "\\\\").replace("\"", "\\\""))
                            .append('"');
                }
                line(sb.toString());
            }
        }

        private void scenarioRules() {
            List<String> rules = new ArrayList<>();
            s.leaderMoveLimits().entrySet().stream()
                    .sorted(Map.Entry.comparingByKey()).forEach(e -> {
                        if (e.getValue() < 0) {
                            problem("leader-move-limit for " + e.getKey() + " must be >= 0");
                        }
                        rules.add("leader-move-limit " + token(e.getKey(), "leader name")
                                + " " + e.getValue());
                    });
            for (ScenarioDef.Immobility im : s.immobile()) {
                rules.add("immobile " + token(im.side().name(), "side name") + " "
                        + im.type().code() + " throughTurn " + im.throughTurn());
            }
            for (ScenarioDef.IgnoreEntrenchment r : s.ignoreEntrenchment()) {
                rules.add("ignore-entrenchment " + token(r.side().name(), "side name")
                        + (r.nationality() == null ? ""
                                : " nationality=" + token(r.nationality(), "nationality"))
                        + (r.types().isEmpty() ? "" : " types=" + typeScope(r.types())));
            }
            for (ScenarioDef.AmbushAchieved r : s.ambushAchieved()) {
                if (r.throughTurn() < 1) {
                    problem("ambush-achieved throughTurn must be >= 1 (" + r.side() + ")");
                }
                rules.add("ambush-achieved " + token(r.side().name(), "side name")
                        + (r.types().isEmpty() ? "" : " types=" + typeScope(r.types()))
                        + " throughTurn " + r.throughTurn());
            }
            Set<ScenarioDef.ExitHex> seenExits = new HashSet<>();
            for (ScenarioDef.ExitHex e : s.exitHexes()) {
                if (!seenExits.add(e)) problem("duplicate exit-hex " + e.side() + " " + e.hex());
                rules.add("exit-hex " + token(e.side().name(), "side name") + " "
                        + hex(e.hex(), "exit-hex"));
            }
            if (!rules.isEmpty()) {
                blank();
                rules.forEach(this::line);
            }
        }

        private String condition(ScenarioDef.VictoryCondition c) {
            if (c instanceof ScenarioDef.VictoryCondition.VpAtLeast v) {
                return "vp-at-least " + number(v.vp(), "vp-at-least");
            }
            if (c instanceof ScenarioDef.VictoryCondition.EliminateAllUnits e) {
                return "eliminate-all-units " + token(e.side().name(), "side name");
            }
            if (c instanceof ScenarioDef.VictoryCondition.EliminateLeader e) {
                return "eliminate-leader " + token(e.leaderName(), "leader name");
            }
            if (c instanceof ScenarioDef.VictoryCondition.LeaderAlive e) {
                return "leader-alive " + token(e.leaderName(), "leader name");
            }
            if (c instanceof ScenarioDef.VictoryCondition.HoldHex e) {
                return "hold-hex " + hex(e.hex(), "hold-hex");
            }
            if (c instanceof ScenarioDef.VictoryCondition.EscapedAtLeast e) {
                if (e.count() < 1) problem("escaped-at-least count must be >= 1");
                return "escaped-at-least " + e.count()
                        + (e.includingType() == null ? ""
                                : " including-type " + e.includingType().code());
            }
            problem("unknown victory condition " + c);
            return "vp-at-least 0";
        }

        private void victory() {
            blank();
            // OR lines first, then each side's one conjunction: the order
            // the parser rebuilds, so a parsed scenario round-trips equal.
            for (boolean all : new boolean[] {false, true}) {
                Set<Side> andSides = new HashSet<>();
                for (ScenarioDef.VictoryGroup g : s.victoryGroups()) {
                    if (g.all() != all) continue;
                    if (g.conditions().isEmpty()) {
                        problem("empty victory group for " + g.side());
                        continue;
                    }
                    if (all && !andSides.add(g.side())) {
                        problem(g.side() + " has more than one victory-all group; the format"
                                + " holds exactly one conjunction group per side");
                    }
                    for (ScenarioDef.VictoryCondition c : g.conditions()) {
                        line((all ? "victory-all " : "victory ")
                                + token(g.side().name(), "side name") + " " + condition(c));
                    }
                }
            }
            ScenarioDef.TimeoutOutcome t = s.timeout();
            if (t == null) {
                problem("no timeout outcome");
            } else if (t instanceof ScenarioDef.TimeoutOutcome.BothLose) {
                line("timeout BOTH_LOSE");
            } else if (t instanceof ScenarioDef.TimeoutOutcome.Draw) {
                line("timeout DRAW");
            } else if (t instanceof ScenarioDef.TimeoutOutcome.SideWins w) {
                timeoutSide(w.side());
                line("timeout " + token(w.side().name(), "side name"));
            } else if (t instanceof ScenarioDef.TimeoutOutcome.SideWinsIfLeaderAlive w) {
                timeoutSide(w.side());
                line("timeout " + token(w.side().name(), "side name") + " leader-alive "
                        + token(w.leaderName(), "leader name"));
            }
        }

        private void timeoutSide(Side side) {
            if (side.name().equals("BOTH_LOSE") || side.name().equals("DRAW")) {
                problem("side named " + side + " collides with the timeout keywords");
            }
        }
    }

}
