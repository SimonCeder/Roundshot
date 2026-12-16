package com.roundshot.ai;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Every tunable number of the AI in one place (docs/AI_PLAN.md section 7.3).
 * Values are in VP-equivalent evaluation units. Tuning runs override fields
 * from a {@code key=value} text file ({@code ./run.sh ai-bench --weights f});
 * unknown keys are an error so a typo cannot silently tune nothing.
 */
public record AiWeights(
        double pace,          // VP progress vs required pace (scenario term)
        double material,      // unit value difference
        double leader,        // leader value / exposure
        double position,      // terrain, objectives distance, hex VP held
        double cohesion,      // support, isolation, unacted options
        double cap,           // stored CAP / base CAP economy
        double objective,     // plan objective biases
        double threat,        // exposure to enemy fire/charge next turn
        double lambdaBase,    // CAP shadow price before pace scaling
        double riskAversion,  // variance penalty when ahead / defending
        double desperation,   // variance seeking when behind (play to win)
        double replyBlend,    // Hard: weight on opponent-reply score vs greedy
        double initiative,    // value of acting first next turn (seize pricing)
        double exactThreat,   // legal next-turn threat replacing the exposure proxy:
                              // weight on the OPPONENT's threat (0 = proxy)
        double exactThreatOwn) { // weight on this side's OWN legal threat; 0 = opponent
                              // threat only (half the latency, no double count of
                              // attacks the simulation already prices). Both-sides
                              // is exactThreat=exactThreatOwn. Per player, so
                              // --weights-a/--weights-b A/B it cleanly; no system
                              // property is involved.

    public static AiWeights defaults() {
        return new AiWeights(
                1.00,  // pace
                0.95,  // material
                1.00,  // leader
                1.20,  // position (tuning round 2026-12-12: 0.569 vs old, 80 paired tuning games)
                1.00,  // cohesion
                1.00,  // cap
                1.00,  // objective
                0.85,  // threat (tuning: 0.580 tuning/0.523 validation, 200g each)
                0.055, // lambdaBase: one CAP is worth ~0.055 VP at the margin (screened: 0.12 is a cliff, 0.03 too cheap)
                0.12,  // riskAversion
                0.55,  // desperation
                0.50,  // replyBlend (centred pooled reply estimator; screened 0.30/0.50/0.70)
                1.00,  // initiative (scales InitiativePricing; unvalidated, no tuning run yet)
                0.80,  // exactThreat: middle of the 0.7-0.9 tuning plateau;
                       // held-out Hard 0.656 [0.632, 0.679], 689 clusters
                       // (docs/AI_RESULTS.md). oldhard forces 0 in AiBench,
                       // so the frozen control keeps the proxy
                0.00); // exactThreatOwn: opponent threat only unless set
    }

    /** Field names in declaration order, for tuning tools and docs. */
    public static final String[] KEYS = {
            "pace", "material", "leader", "position", "cohesion", "cap",
            "objective", "threat", "lambdaBase", "riskAversion", "desperation",
            "replyBlend", "initiative", "exactThreat", "exactThreatOwn"};

    public Map<String, Double> asMap() {
        Map<String, Double> m = new LinkedHashMap<>();
        m.put("pace", pace); m.put("material", material); m.put("leader", leader);
        m.put("position", position); m.put("cohesion", cohesion); m.put("cap", cap);
        m.put("objective", objective); m.put("threat", threat);
        m.put("lambdaBase", lambdaBase); m.put("riskAversion", riskAversion);
        m.put("desperation", desperation); m.put("replyBlend", replyBlend);
        m.put("initiative", initiative); m.put("exactThreat", exactThreat);
        m.put("exactThreatOwn", exactThreatOwn);
        return m;
    }

    public AiWeights withOverrides(Map<String, Double> overrides) {
        Map<String, Double> m = asMap();
        for (Map.Entry<String, Double> e : overrides.entrySet()) {
            if (!m.containsKey(e.getKey())) {
                throw new IllegalArgumentException("Unknown AI weight key: " + e.getKey()
                        + " (known: " + m.keySet() + ")");
            }
            m.put(e.getKey(), e.getValue());
        }
        return new AiWeights(m.get("pace"), m.get("material"), m.get("leader"),
                m.get("position"), m.get("cohesion"), m.get("cap"), m.get("objective"),
                m.get("threat"), m.get("lambdaBase"), m.get("riskAversion"),
                m.get("desperation"), m.get("replyBlend"), m.get("initiative"),
                m.get("exactThreat"), m.get("exactThreatOwn"));
    }

    /** Loads {@code key=value} lines ({@code #} comments) over the defaults. */
    public static AiWeights load(Path file) throws IOException {
        Map<String, Double> overrides = new LinkedHashMap<>();
        for (String raw : Files.readAllLines(file)) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int eq = line.indexOf('=');
            if (eq < 0) throw new IOException("Bad weights line (want key=value): " + raw);
            overrides.put(line.substring(0, eq).strip(),
                    Double.parseDouble(line.substring(eq + 1).strip()));
        }
        return defaults().withOverrides(overrides);
    }
}
