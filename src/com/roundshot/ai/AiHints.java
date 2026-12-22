package com.roundshot.ai;

import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Side;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Optional per-scenario plan hints (docs/AI_PLAN.md section 4.4): biases
 * into plan scoring, never scripted moves, so a stale hint degrades play
 * gracefully. Owner decision 2026-12-12: hints and tuning of specific
 * scenario plans are acceptable, but the AI must not become fully scripted.
 *
 * <p>Files live in {@code data/ai-hints/<scenario>.hints} (scenario name
 * lower-cased, spaces as underscores). Every field is optional; a missing
 * file means fully auto-derived defaults, and new scenarios work untouched.
 * The primary home is now the scenario file itself: its {@code plan}
 * directives carry the same lines (see {@link #withEmbeddedPlan}), and an
 * embedded section wins over the .hints file, which remains the fallback
 * for scenarios without one.
 * A line may be global or side-scoped:
 * <pre>
 * aggression 1.2
 * side REBELS main-effort-hexes I5 D7
 * side ROYALISTS target-leader Monmouth
 * key-hexes F7 G8
 * avoid-hexes C9
 * protect-leader Claverhouse
 * lambda-scale 0.8        # CAP shadow-price multiplier (tuning hook)
 * pace-scale 1.1          # pace-pressure multiplier (tuning hook)
 * notes "free text, ignored by the AI"
 * </pre>
 *
 * <p><b>Phase-sequenced historical plans</b> (owner request 2026-12-13):
 * a side may define ordered phases, each with its own biases and exit
 * conditions. Phases are the "historical plan" the in-game toggle turns
 * on/off; with the toggle off only the plain (free-play) hints above
 * apply. Syntax:
 * <pre>
 * side RED phase 1 name redoubts until-hex-cleared G5 deadline-turn 5 max-loss-vp 2.5
 * side RED phase 1 main-effort-hexes G5
 * side RED phase 1 aggression 1.35
 * side RED phase 2 name deploy key-hexes H8
 * side RED phase 2 avoid-hexes I8 J8 K8
 * side RED phase fallback name consolidate aggression 0.9
 * </pre>
 * Exit conditions, evaluated by {@link PhaseTracker} in this order:
 * <ul>
 *   <li><b>Success</b> — {@code until-turn N} (phase active through turn
 *       N, complete from turn N+1) and/or {@code until-hex-cleared H}
 *       (no living enemy unit on H). Success advances to the next phase.</li>
 *   <li><b>Abandonment</b> — {@code deadline-turn N} passed (turn &gt; N)
 *       or {@code max-loss-vp X} reached (opponent VP from eliminations
 *       scored since the phase started &gt;= X) before success. The plan
 *       is dropped to the {@code fallback} phase if one is defined,
 *       otherwise to the next phase. An abandoned phase is never
 *       re-entered (hysteresis): the tracker only moves forward.</li>
 * </ul>
 * Phase biases override the side's plain hints while the phase is active
 * (scalars when set, hex lists replace the plain lists when non-empty).
 */
public final class AiHints {

    /** One phase of a historical plan: biases plus exit conditions. */
    public record Phase(
            int order,
            boolean fallback,
            String name,
            Integer untilTurn,
            Hex untilHexCleared,
            Integer deadlineTurn,
            Double maxLossVp,
            Double aggression,
            Double lambdaScale,
            Double paceScale,
            List<Hex> mainEffortHexes,
            List<Hex> keyHexes,
            List<Hex> avoidHexes) {

        public String label() {
            return (fallback ? "fallback" : "phase " + order)
                    + (name == null || name.isEmpty() ? "" : " '" + name + "'");
        }
    }

    /** Hints applying to one side of one scenario (global merged with side). */
    public record ForSide(
            double aggression,
            double lambdaScale,
            double paceScale,
            List<Hex> mainEffortHexes,
            List<Hex> keyHexes,
            List<Hex> avoidHexes,
            String protectLeader,
            String targetLeader,
            String notes,
            List<Phase> phases,
            String activePhaseLabel) {

        public static final ForSide NONE = new ForSide(1.0, 1.0, 1.0,
                List.of(), List.of(), List.of(), null, null, "",
                List.of(), null);

        boolean isEmpty() {
            return aggression == 1.0 && lambdaScale == 1.0 && paceScale == 1.0
                    && mainEffortHexes.isEmpty() && keyHexes.isEmpty()
                    && avoidHexes.isEmpty() && protectLeader == null
                    && targetLeader == null && phases.isEmpty();
        }

        public boolean hasHistoricalPlan() { return !phases.isEmpty(); }

        /** Plain free-play hints: phases stripped (toggle off). */
        public ForSide withoutPhases() {
            if (phases.isEmpty() && activePhaseLabel == null) return this;
            return new ForSide(aggression, lambdaScale, paceScale,
                    mainEffortHexes, keyHexes, avoidHexes, protectLeader,
                    targetLeader, notes, List.of(), null);
        }

        /**
         * Effective hints while {@code phase} is active: phase scalars
         * override when set, non-empty phase hex lists replace the plain
         * lists. {@code abandonedFrom} names a dropped phase for the
         * sidebar one-liner, or is null on the success path.
         */
        public ForSide withPhase(Phase phase, String abandonedFrom) {
            String label = phase.label()
                    + (abandonedFrom == null ? ""
                            : " (abandoned " + abandonedFrom + ")");
            return new ForSide(
                    phase.aggression() != null ? phase.aggression() : aggression,
                    phase.lambdaScale() != null ? phase.lambdaScale() : lambdaScale,
                    phase.paceScale() != null ? phase.paceScale() : paceScale,
                    phase.mainEffortHexes().isEmpty()
                            ? mainEffortHexes : phase.mainEffortHexes(),
                    phase.keyHexes().isEmpty() ? keyHexes : phase.keyHexes(),
                    phase.avoidHexes().isEmpty() ? avoidHexes : phase.avoidHexes(),
                    protectLeader, targetLeader, notes, phases, label);
        }
    }

    private static final class MutablePhase {
        final int order;
        final boolean fallback;
        String name;
        Integer untilTurn, deadlineTurn;
        Hex untilHexCleared;
        Double maxLossVp, aggression, lambdaScale, paceScale;
        final List<Hex> mainEffort = new ArrayList<>();
        final List<Hex> key = new ArrayList<>();
        final List<Hex> avoid = new ArrayList<>();

        MutablePhase(int order, boolean fallback) {
            this.order = order;
            this.fallback = fallback;
        }

        Phase freeze() {
            return new Phase(order, fallback, name, untilTurn, untilHexCleared,
                    deadlineTurn, maxLossVp, aggression, lambdaScale, paceScale,
                    List.copyOf(mainEffort), List.copyOf(key), List.copyOf(avoid));
        }
    }

    private static final class Mutable {
        double aggression = 1.0, lambdaScale = 1.0, paceScale = 1.0;
        final List<Hex> mainEffort = new ArrayList<>();
        final List<Hex> key = new ArrayList<>();
        final List<Hex> avoid = new ArrayList<>();
        String protect, target, notes = "";
        final Map<String, MutablePhase> phases = new LinkedHashMap<>();

        MutablePhase phase(String id) {
            return phases.computeIfAbsent(id, k -> k.equals("fallback")
                    ? new MutablePhase(Integer.MAX_VALUE, true)
                    : new MutablePhase(Integer.parseInt(k), false));
        }

        List<Phase> freezePhases() {
            return phases.values().stream().map(MutablePhase::freeze)
                    .sorted(Comparator.comparingInt(Phase::order)).toList();
        }

        ForSide freeze() {
            return new ForSide(aggression, lambdaScale, paceScale,
                    List.copyOf(mainEffort), List.copyOf(key), List.copyOf(avoid),
                    protect, target, notes, freezePhases(), null);
        }

        void absorb(Mutable other) {
            aggression = other.aggression; lambdaScale = other.lambdaScale;
            paceScale = other.paceScale;
            mainEffort.addAll(other.mainEffort); key.addAll(other.key);
            avoid.addAll(other.avoid);
            if (other.protect != null) protect = other.protect;
            if (other.target != null) target = other.target;
            if (!other.notes.isEmpty()) notes = other.notes;
            phases.putAll(other.phases);
        }
    }

    private final Map<String, Map<String, ForSide>> byScenario; // scenario -> side name -> hints
    private final List<String> warnings;

    private AiHints(Map<String, Map<String, ForSide>> byScenario, List<String> warnings) {
        this.byScenario = byScenario;
        this.warnings = warnings;
    }

    public static AiHints none() { return new AiHints(Map.of(), List.of()); }

    public List<String> warnings() { return warnings; }

    /** Hints for a scenario/side; {@link ForSide#NONE} when no file/line applies. */
    public ForSide forSide(String scenarioName, Side side) {
        Map<String, ForSide> sides = byScenario.get(normalize(scenarioName));
        if (sides == null) return ForSide.NONE;
        // Side names match case-insensitively: the editor writes "Sweden"
        // where a hand-written hints file may say "SWEDEN", and a silent
        // miss turns the whole historical plan off (Poltava 2026-12-16).
        ForSide specific = sides.get(normalize(side.name()));
        return specific != null ? specific : sides.getOrDefault("", ForSide.NONE);
    }

    /** True when any side of the scenario defines a historical phase plan. */
    public boolean hasHistoricalPlan(String scenarioName, List<Side> sides) {
        for (Side side : sides) {
            if (forSide(scenarioName, side).hasHistoricalPlan()) return true;
        }
        return false;
    }

    public static String normalize(String scenarioName) {
        return scenarioName.strip().toLowerCase().replace(' ', '_');
    }

    /** Loads every {@code *.hints} file in a directory; missing dir = no hints. */
    public static AiHints load(Path dir) {
        Map<String, Map<String, ForSide>> byScenario = new LinkedHashMap<>();
        List<String> warnings = new ArrayList<>();
        if (dir == null || !Files.isDirectory(dir)) return new AiHints(byScenario, warnings);
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".hints"))
                    .sorted().toList()) {
                String scenario = normalize(file.getFileName().toString()
                        .replaceFirst("\\.hints$", ""));
                try {
                    byScenario.put(scenario, parse(file, warnings));
                } catch (IOException | RuntimeException e) {
                    warnings.add(file.getFileName() + ": " + e.getMessage());
                }
            }
        } catch (IOException e) {
            warnings.add("ai-hints directory unreadable: " + e.getMessage());
        }
        return new AiHints(byScenario, warnings);
    }

    /** Default location relative to the working directory (repo root). */
    public static AiHints loadDefault() {
        for (Path candidate : List.of(Path.of("data/ai-hints"),
                Path.of("../data/ai-hints"))) {
            if (Files.isDirectory(candidate)) return load(candidate);
        }
        return none();
    }

    private static Map<String, ForSide> parse(Path file, List<String> warnings)
            throws IOException {
        return parseLines(Files.readAllLines(file),
                file.getFileName().toString(), warnings);
    }

    /**
     * The embedded-plan twin of {@link #parse(Path, List)}: parses lines
     * in the hints syntax that came out of a scenario file's {@code plan}
     * section instead of a .hints file. Same grammar, same warnings.
     */
    public static Map<String, ForSide> parseEmbedded(List<String> planLines,
            String sourceName, List<String> warnings) {
        return parseLines(planLines, sourceName, warnings);
    }

    /**
     * This hints set with one scenario's entry replaced by its embedded
     * plan section (the scenario file wins over a .hints file of the
     * same name; the file stays the fallback for scenarios without an
     * embedded section). Empty plan lines change nothing.
     */
    public AiHints withEmbeddedPlan(String scenarioName, List<String> planLines) {
        if (planLines == null || planLines.isEmpty()) return this;
        List<String> mergedWarnings = new ArrayList<>(warnings);
        Map<String, ForSide> sides = parseEmbedded(planLines,
                scenarioName + " (embedded plan)", mergedWarnings);
        Map<String, Map<String, ForSide>> copy = new LinkedHashMap<>(byScenario);
        copy.put(normalize(scenarioName), sides);
        return new AiHints(copy, List.copyOf(mergedWarnings));
    }

    private static Map<String, ForSide> parseLines(List<String> rawLines,
            String sourceName, List<String> warnings) {
        Mutable global = new Mutable();
        Map<String, Mutable> sides = new LinkedHashMap<>();
        int lineNo = 0;
        for (String raw : rawLines) {
            lineNo++;
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] tokens = line.split("\\s+");
            int i = 0;
            Mutable target = global;
            if (tokens[0].equals("side")) {
                if (tokens.length < 3) {
                    warnings.add(sourceName + ":" + lineNo + ": side line too short");
                    continue;
                }
                target = sides.computeIfAbsent(normalize(tokens[1]),
                        k -> new Mutable());
                i = 2;
            }
            final Mutable targetFinal = target;
            String key = tokens[i];
            List<String> rest = List.of(tokens).subList(i + 1, tokens.length);
            try {
                if (key.equals("phase")) {
                    parsePhaseLine(target, rest, sourceName, lineNo, warnings);
                    continue;
                }
                switch (key) {
                    case "aggression" -> target.aggression = Double.parseDouble(rest.get(0));
                    case "lambda-scale" -> target.lambdaScale = Double.parseDouble(rest.get(0));
                    case "pace-scale" -> target.paceScale = Double.parseDouble(rest.get(0));
                    case "main-effort-hexes" -> rest.forEach(h -> targetFinal.mainEffort.add(HexGrid.parse(h)));
                    case "key-hexes" -> rest.forEach(h -> targetFinal.key.add(HexGrid.parse(h)));
                    case "avoid-hexes" -> rest.forEach(h -> targetFinal.avoid.add(HexGrid.parse(h)));
                    case "protect-leader" -> target.protect = rest.get(0);
                    case "target-leader" -> target.target = rest.get(0);
                    case "notes" -> target.notes = String.join(" ", rest);
                    default -> warnings.add(sourceName + ":" + lineNo
                            + ": unknown hints key '" + key + "'");
                }
            } catch (RuntimeException e) {
                warnings.add(sourceName + ":" + lineNo + ": " + e.getMessage());
            }
        }
        Map<String, ForSide> out = new LinkedHashMap<>();
        out.put("", global.freeze());
        for (Map.Entry<String, Mutable> e : sides.entrySet()) {
            Mutable merged = new Mutable();
            merged.absorb(global);
            // Side lines override scalars only when set away from default;
            // hex lists accumulate. (Documented in docs/DATA_FORMAT.md.)
            // Side phases replace global phases of the same id.
            Mutable side = e.getValue();
            if (side.aggression != 1.0) merged.aggression = side.aggression;
            if (side.lambdaScale != 1.0) merged.lambdaScale = side.lambdaScale;
            if (side.paceScale != 1.0) merged.paceScale = side.paceScale;
            merged.mainEffort.addAll(side.mainEffort);
            merged.key.addAll(side.key);
            merged.avoid.addAll(side.avoid);
            if (side.protect != null) merged.protect = side.protect;
            if (side.target != null) merged.target = side.target;
            if (!side.notes.isEmpty()) merged.notes = side.notes;
            merged.phases.putAll(side.phases);
            out.put(e.getKey(), merged.freeze());
        }
        return out;
    }

    /**
     * {@code phase <id|fallback> ...} where the rest is either a run of
     * condition pairs ({@code name X until-turn N until-hex-cleared H
     * deadline-turn N max-loss-vp X}) or one bias line in the plain syntax.
     */
    private static void parsePhaseLine(Mutable target, List<String> rest,
                                       String sourceName, int lineNo,
                                       List<String> warnings) {
        if (rest.size() < 2) {
            warnings.add(sourceName + ":" + lineNo + ": phase line too short");
            return;
        }
        MutablePhase phase = target.phase(rest.get(0));
        List<String> args = rest.subList(1, rest.size());
        String key = args.get(0);
        switch (key) {
            case "aggression" -> phase.aggression = Double.parseDouble(args.get(1));
            case "lambda-scale" -> phase.lambdaScale = Double.parseDouble(args.get(1));
            case "pace-scale" -> phase.paceScale = Double.parseDouble(args.get(1));
            case "main-effort-hexes" -> args.subList(1, args.size())
                    .forEach(h -> phase.mainEffort.add(HexGrid.parse(h)));
            case "key-hexes" -> args.subList(1, args.size())
                    .forEach(h -> phase.key.add(HexGrid.parse(h)));
            case "avoid-hexes" -> args.subList(1, args.size())
                    .forEach(h -> phase.avoid.add(HexGrid.parse(h)));
            default -> {
                // Condition pairs.
                for (int j = 0; j + 1 < args.size(); j += 2) {
                    String cond = args.get(j), value = args.get(j + 1);
                    switch (cond) {
                        case "name" -> phase.name = value;
                        case "until-turn" -> phase.untilTurn = Integer.parseInt(value);
                        case "until-hex-cleared" -> phase.untilHexCleared = HexGrid.parse(value);
                        case "deadline-turn" -> phase.deadlineTurn = Integer.parseInt(value);
                        case "max-loss-vp" -> phase.maxLossVp = Double.parseDouble(value);
                        default -> warnings.add(sourceName + ":" + lineNo
                                + ": unknown phase condition '" + cond + "'");
                    }
                }
            }
        }
    }
}
