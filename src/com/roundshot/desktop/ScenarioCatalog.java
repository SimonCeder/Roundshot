package com.roundshot.desktop;

import com.roundshot.core.ScenarioDef;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Scenario-list metadata: battle date, subtitle and background text are
 * scenario data ({@code date}/{@code subtitle}/{@code background}
 * directives in {@code data/scenarios/*.scenario}, see
 * docs/DATA_FORMAT.md); the date is the chronological sort key. Only the
 * difficulty tier remains desktop-side. The chart category (Small Battles / Battles / Grand
 * Battles) comes from {@link ScenarioDef#chart()}.
 *
 * <p>A scenario without a date still works: it lists with an unknown
 * date and sorts after dated scenarios (the validator warns).
 */
final class ScenarioCatalog {
    private ScenarioCatalog() {}

    enum Tier {
        BEGINNER("Beginner"), INTERMEDIATE("Intermediate"), ADVANCED("Advanced");
        private final String label;
        Tier(String label) { this.label = label; }
        String label() { return label; }
    }

    private static final Map<String, Tier> TIERS = Map.ofEntries(
            Map.entry("Kalisz", Tier.BEGINNER));

    private static final DateTimeFormatter DATE_FORMAT =
            DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    static Tier tier(ScenarioDef scenario) {
        return TIERS.get(scenario.name());
    }

    /** Battle date from scenario data (chronological sort key), or null. */
    static LocalDate date(ScenarioDef scenario) {
        return scenario.date();
    }

    static String subtitle(ScenarioDef scenario) {
        return scenario.subtitle() == null ? "" : scenario.subtitle();
    }

    static String dateText(ScenarioDef scenario) {
        LocalDate date = date(scenario);
        return date == null ? "date unknown" : DATE_FORMAT.format(date);
    }

    static String tierText(ScenarioDef scenario) {
        Tier tier = tier(scenario);
        return tier == null ? "" : tier.label();
    }

    static boolean isBeginner(ScenarioDef scenario) {
        return tier(scenario) == Tier.BEGINNER;
    }

    /** Display name with underscores as spaces (underscores become spaces). */
    static String displayName(ScenarioDef scenario) {
        return scenario.name().replace('_', ' ')
                + (scenario.provisional() ? " (provisional)" : "");
    }

    /** Chronological order; undated scenarios last, then by name. */
    static final Comparator<ScenarioDef> CHRONOLOGICAL = Comparator
            .comparing((ScenarioDef s) -> date(s) == null)
            .thenComparing(s -> date(s) == null ? LocalDate.MAX : date(s))
            .thenComparing(ScenarioDef::name);

    static List<ScenarioDef> chronological(List<ScenarioDef> scenarios) {
        return scenarios.stream().sorted(CHRONOLOGICAL).toList();
    }
}
