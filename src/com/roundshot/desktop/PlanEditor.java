package com.roundshot.desktop;

import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.data.ScenarioDraft;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.SpinnerNumberModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The editor's AI plan tab: the scenario's embedded AI plan section
 * (the {@code plan} directives of the .scenario file, docs/DATA_FORMAT.md
 * section 5) as labelled form fields instead of hand-written text.
 *
 * <p>The plan is a set of <em>biases</em> for the AI — preferred sectors,
 * hexes to hold or avoid, an aggression dial — plus an optional
 * phase-sequenced "historical plan" (an opening phase with an objective
 * and exit conditions, then the next, with a fallback when a phase is
 * abandoned). Nothing here scripts a move; a plan the AI cannot use
 * degrades to free play. The tab edits a {@link Document} model of the
 * draft's plan lines and writes every change straight back into the
 * draft, so the plan saves as part of the scenario file — one document,
 * one save. Hex lists are filled by clicking the board (the Pick toggle
 * arms it; clicking a listed hex again removes it), never by typing
 * coordinates.
 */
final class PlanEditor extends JPanel {

    /** What the tab needs from the editor around it. */
    interface Host {
        ScenarioDraft draft();
        /** The draft's plan lines changed: refresh validation and the board. */
        void planChanged();
        void setStatus(String text);
    }

    // ------------------------------------------------------------- model

    /** One phase of a historical plan: biases plus exit conditions. */
    static final class PhaseModel {
        String id; // "1", "2", ... or "fallback"
        String name;
        Integer untilTurn;
        Hex untilHexCleared;
        Integer deadlineTurn;
        Double maxLossVp;
        Double aggression, lambdaScale, paceScale;
        final List<Hex> mainEffort = new ArrayList<>();
        final List<Hex> key = new ArrayList<>();
        final List<Hex> avoid = new ArrayList<>();
        /** Unknown condition pairs, kept verbatim ("key value"). */
        final List<String> extraPairs = new ArrayList<>();
        /** Unknown bias lines for this phase, kept verbatim (no prefix). */
        final List<String> extraLines = new ArrayList<>();

        boolean fallback() { return "fallback".equals(id); }

        int order() {
            if (fallback()) return Integer.MAX_VALUE;
            try { return Integer.parseInt(id); }
            catch (NumberFormatException e) { return Integer.MAX_VALUE - 1; }
        }

        String label() {
            StringBuilder sb = new StringBuilder(fallback() ? "Fallback" : "Phase " + id);
            if (name != null && !name.isEmpty()) {
                sb.append(" — ").append(name.replace('_', ' '));
            }
            if (untilTurn != null) sb.append(" (until turn ").append(untilTurn).append(')');
            else if (untilHexCleared != null) {
                sb.append(" (until ").append(HexGrid.label(untilHexCleared))
                        .append(" is cleared)");
            }
            return sb.toString();
        }
    }

    /** The plain hints of one scope (the whole scenario, or one side). */
    static final class ScopeModel {
        /** Side name as written, or null for the global (all-sides) scope. */
        final String sideName;
        Double aggression, lambdaScale, paceScale;
        final List<Hex> mainEffort = new ArrayList<>();
        final List<Hex> key = new ArrayList<>();
        final List<Hex> avoid = new ArrayList<>();
        String protectLeader, targetLeader, notes;
        final Map<String, PhaseModel> phases = new LinkedHashMap<>();
        /** Lines the form does not model, kept verbatim (no prefix). */
        final List<String> extraLines = new ArrayList<>();

        ScopeModel(String sideName) { this.sideName = sideName; }

        PhaseModel phase(String id) {
            return phases.computeIfAbsent(id, k -> {
                PhaseModel p = new PhaseModel();
                p.id = k;
                return p;
            });
        }

        List<PhaseModel> phasesInOrder() {
            return phases.values().stream()
                    .sorted(Comparator.comparingInt(PhaseModel::order)).toList();
        }

        boolean isEmpty() {
            return aggression == null && lambdaScale == null && paceScale == null
                    && mainEffort.isEmpty() && key.isEmpty() && avoid.isEmpty()
                    && protectLeader == null && targetLeader == null && notes == null
                    && phases.isEmpty() && extraLines.isEmpty();
        }
    }

    /**
     * The whole plan section as scopes. {@link #load} reads plan lines
     * (hints syntax, no {@code plan} prefix); {@link #save} writes them
     * back in a canonical order that parses to the identical plan.
     */
    static final class Document {
        ScopeModel global = new ScopeModel(null);
        final Map<String, ScopeModel> sides = new LinkedHashMap<>();
        /** Lines that fit no scope at all, kept verbatim at the end. */
        final List<String> orphanLines = new ArrayList<>();

        boolean isEmpty() {
            return global.isEmpty() && orphanLines.isEmpty()
                    && sides.values().stream().allMatch(ScopeModel::isEmpty);
        }

        ScopeModel scope(String sideName) {
            if (sideName == null) return global;
            for (Map.Entry<String, ScopeModel> e : sides.entrySet()) {
                if (e.getKey().equalsIgnoreCase(sideName)) return e.getValue();
            }
            ScopeModel scope = new ScopeModel(sideName);
            sides.put(sideName, scope);
            return scope;
        }

        static Document load(List<String> lines) {
            Document doc = new Document();
            for (String raw : lines) {
                String line = raw.strip();
                if (line.isEmpty()) continue;
                String[] tokens = line.split("\\s+");
                ScopeModel scope = doc.global;
                int i = 0;
                if (tokens[0].equals("side")) {
                    if (tokens.length < 3) {
                        doc.orphanLines.add(line);
                        continue;
                    }
                    scope = doc.scope(tokens[1]);
                    i = 2;
                }
                String content = String.join(" ",
                        List.of(tokens).subList(i, tokens.length));
                try {
                    parseLine(scope, tokens, i, content);
                } catch (RuntimeException e) {
                    scope.extraLines.add(content);
                }
            }
            return doc;
        }

        private static void parseLine(ScopeModel scope, String[] tokens, int i,
                                      String content) {
            String key = tokens[i];
            List<String> rest = List.of(tokens).subList(i + 1, tokens.length);
            switch (key) {
                case "aggression" -> scope.aggression = Double.parseDouble(rest.get(0));
                case "lambda-scale" -> scope.lambdaScale = Double.parseDouble(rest.get(0));
                case "pace-scale" -> scope.paceScale = Double.parseDouble(rest.get(0));
                case "main-effort-hexes" -> rest.forEach(h -> scope.mainEffort.add(HexGrid.parse(h)));
                case "key-hexes" -> rest.forEach(h -> scope.key.add(HexGrid.parse(h)));
                case "avoid-hexes" -> rest.forEach(h -> scope.avoid.add(HexGrid.parse(h)));
                case "protect-leader" -> scope.protectLeader = rest.get(0);
                case "target-leader" -> scope.targetLeader = rest.get(0);
                case "notes" -> scope.notes = String.join(" ", rest);
                case "phase" -> parsePhase(scope, rest, content);
                default -> scope.extraLines.add(content);
            }
        }

        private static void parsePhase(ScopeModel scope, List<String> rest,
                                       String content) {
            if (rest.size() < 2) {
                scope.extraLines.add(content);
                return;
            }
            PhaseModel phase = scope.phase(rest.get(0));
            List<String> args = rest.subList(1, rest.size());
            String key = args.get(0);
            try {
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
                        for (int j = 0; j < args.size(); j += 2) {
                            if (j + 1 >= args.size()) {
                                phase.extraPairs.add(args.get(j));
                                break;
                            }
                            String cond = args.get(j), value = args.get(j + 1);
                            switch (cond) {
                                case "name" -> phase.name = value;
                                case "until-turn" -> phase.untilTurn = Integer.parseInt(value);
                                case "until-hex-cleared" ->
                                        phase.untilHexCleared = HexGrid.parse(value);
                                case "deadline-turn" ->
                                        phase.deadlineTurn = Integer.parseInt(value);
                                case "max-loss-vp" ->
                                        phase.maxLossVp = Double.parseDouble(value);
                                default -> phase.extraPairs.add(cond + " " + value);
                            }
                        }
                    }
                }
            } catch (RuntimeException e) {
                phase.extraLines.add(String.join(" ", rest));
            }
        }

        List<String> save() {
            List<String> out = new ArrayList<>();
            saveScope(out, global);
            for (ScopeModel scope : sides.values()) saveScope(out, scope);
            out.addAll(orphanLines);
            return out;
        }

        private static void saveScope(List<String> out, ScopeModel scope) {
            String prefix = scope.sideName == null ? "" : "side " + scope.sideName + " ";
            if (scope.aggression != null) out.add(prefix + "aggression " + num(scope.aggression));
            if (scope.lambdaScale != null) {
                out.add(prefix + "lambda-scale " + num(scope.lambdaScale));
            }
            if (scope.paceScale != null) out.add(prefix + "pace-scale " + num(scope.paceScale));
            if (!scope.mainEffort.isEmpty()) {
                out.add(prefix + "main-effort-hexes " + hexes(scope.mainEffort));
            }
            if (!scope.key.isEmpty()) out.add(prefix + "key-hexes " + hexes(scope.key));
            if (!scope.avoid.isEmpty()) out.add(prefix + "avoid-hexes " + hexes(scope.avoid));
            if (scope.protectLeader != null) {
                out.add(prefix + "protect-leader " + scope.protectLeader);
            }
            if (scope.targetLeader != null) {
                out.add(prefix + "target-leader " + scope.targetLeader);
            }
            if (scope.notes != null) out.add(prefix + "notes " + scope.notes);
            for (PhaseModel phase : scope.phasesInOrder()) {
                savePhase(out, prefix, phase);
            }
            scope.extraLines.forEach(line -> out.add(prefix + line));
        }

        private static void savePhase(List<String> out, String prefix, PhaseModel phase) {
            String head = prefix + "phase " + phase.id + " ";
            StringBuilder conditions = new StringBuilder();
            if (phase.name != null && !phase.name.isEmpty()) {
                conditions.append("name ").append(phase.name).append(' ');
            }
            if (phase.untilTurn != null) {
                conditions.append("until-turn ").append(phase.untilTurn).append(' ');
            }
            if (phase.untilHexCleared != null) {
                conditions.append("until-hex-cleared ")
                        .append(HexGrid.label(phase.untilHexCleared)).append(' ');
            }
            if (phase.deadlineTurn != null) {
                conditions.append("deadline-turn ").append(phase.deadlineTurn).append(' ');
            }
            if (phase.maxLossVp != null) {
                conditions.append("max-loss-vp ").append(num(phase.maxLossVp)).append(' ');
            }
            for (String pair : phase.extraPairs) conditions.append(pair).append(' ');
            if (conditions.length() > 0) out.add(head + conditions.toString().strip());
            if (!phase.mainEffort.isEmpty()) {
                out.add(head + "main-effort-hexes " + hexes(phase.mainEffort));
            }
            if (!phase.key.isEmpty()) out.add(head + "key-hexes " + hexes(phase.key));
            if (!phase.avoid.isEmpty()) {
                out.add(head + "avoid-hexes " + hexes(phase.avoid));
            }
            if (phase.aggression != null) {
                out.add(head + "aggression " + num(phase.aggression));
            }
            if (phase.lambdaScale != null) {
                out.add(head + "lambda-scale " + num(phase.lambdaScale));
            }
            if (phase.paceScale != null) {
                out.add(head + "pace-scale " + num(phase.paceScale));
            }
            phase.extraLines.forEach(line -> out.add(head + line));
        }

        private static String hexes(List<Hex> hexes) {
            List<String> labels = new ArrayList<>();
            hexes.forEach(h -> labels.add(HexGrid.label(h)));
            return String.join(" ", labels);
        }

        /** The writer's number style: whole numbers without a decimal point. */
        static String num(double value) {
            return value == Math.rint(value) && Math.abs(value) < 1e15
                    ? Long.toString((long) value) : Double.toString(value);
        }
    }

    // ------------------------------------------------------------- widgets

    /** An optional double: a "set" checkbox plus a spinner. */
    private static final class OptDouble {
        final JCheckBox set = new JCheckBox();
        final JSpinner value;

        OptDouble(double initial, double min, double max, double step) {
            value = new JSpinner(new SpinnerNumberModel(initial, min, max, step));
            value.setEditor(new JSpinner.NumberEditor(value, "0.0#"));
            set.addActionListener(e -> value.setEnabled(set.isSelected()));
        }

        JPanel row() {
            JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
            panel.add(set);
            panel.add(value);
            return panel;
        }

        void load(Double v) {
            set.setSelected(v != null);
            if (v != null) value.setValue(v);
            value.setEnabled(v != null);
        }

        Double read() {
            return set.isSelected() ? ((Number) value.getValue()).doubleValue() : null;
        }

        void onChange(Runnable action) {
            set.addActionListener(e -> action.run());
            value.addChangeListener(e -> { if (set.isSelected()) action.run(); });
        }
    }

    /** An optional integer: a "set" checkbox plus a spinner. */
    private static final class OptInt {
        final JCheckBox set = new JCheckBox();
        final JSpinner value;

        OptInt(int initial, int min, int max) {
            value = EditorForms.intSpinner(initial, min, max);
            set.addActionListener(e -> value.setEnabled(set.isSelected()));
        }

        JPanel row() {
            JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
            panel.add(set);
            panel.add(value);
            return panel;
        }

        void load(Integer v) {
            set.setSelected(v != null);
            if (v != null) value.setValue(v);
            value.setEnabled(v != null);
        }

        Integer read() {
            return set.isSelected() ? EditorForms.intValue(value) : null;
        }

        void onChange(Runnable action) {
            set.addActionListener(e -> action.run());
            value.addChangeListener(e -> { if (set.isSelected()) action.run(); });
        }
    }

    /**
     * A hex list filled from the board: a read-only display of the chosen
     * hexes, a Pick toggle (click hexes to add; click a listed hex again
     * to remove it) and a Clear button.
     */
    private final class HexListField {
        final JTextField display = new JTextField();
        final JToggleButton pick = new JToggleButton("Pick");
        final JButton clear = new JButton("Clear");
        final List<Hex> hexes = new ArrayList<>();
        private final Consumer<List<Hex>> sink;

        HexListField(String tooltip, Consumer<List<Hex>> sink) {
            this.sink = sink;
            display.setEditable(false);
            display.setToolTipText(tooltip);
            pick.setToolTipText("Then click hexes on the board: a click adds the "
                    + "hex, clicking a hex already in the list removes it. "
                    + "Right-click or Esc stops picking.");
            pick.addActionListener(e -> {
                if (pick.isSelected()) armPick(this);
                else disarmPick();
            });
            clear.addActionListener(e -> {
                hexes.clear();
                refresh();
                sink.accept(List.copyOf(hexes));
            });
        }

        JPanel row() {
            JPanel panel = new JPanel(new BorderLayout(4, 0));
            panel.add(display, BorderLayout.CENTER);
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
            buttons.add(pick);
            buttons.add(clear);
            panel.add(buttons, BorderLayout.EAST);
            return panel;
        }

        void load(List<Hex> values) {
            hexes.clear();
            hexes.addAll(values);
            refresh();
        }

        void refresh() {
            List<String> labels = new ArrayList<>();
            hexes.forEach(h -> labels.add(HexGrid.label(h)));
            display.setText(String.join(" ", labels));
        }

        void toggle(Hex hex) {
            if (!hexes.remove(hex)) hexes.add(hex);
            refresh();
            sink.accept(List.copyOf(hexes));
        }
    }

    // ------------------------------------------------------------- the tab

    private final Host host;
    private Document document = new Document();
    private boolean syncing;

    private final JComboBox<String> scopeChoice = new JComboBox<>();
    private final OptDouble plainAggression = new OptDouble(1.25, 0.0, 9.0, 0.05);
    private final OptDouble plainLambda = new OptDouble(1.0, 0.0, 9.0, 0.05);
    private final OptDouble plainPace = new OptDouble(1.0, 0.0, 9.0, 0.05);
    private final HexListField plainMainEffort;
    private final HexListField plainKey;
    private final HexListField plainAvoid;
    private final JTextField protectField = new JTextField();
    private final JTextField targetField = new JTextField();
    private final JTextField notesField = new JTextField();

    private final DefaultListModel<String> phaseModel = new DefaultListModel<>();
    private final JList<String> phaseList = new JList<>(phaseModel);
    private final JTextField phaseName = new JTextField();
    private final OptInt phaseUntilTurn = new OptInt(3, 1, 999);
    private final OptInt phaseDeadline = new OptInt(10, 1, 999);
    private final JCheckBox untilHexSet = new JCheckBox();
    private final JTextField untilHexDisplay = new JTextField();
    private final JToggleButton untilHexPick = new JToggleButton("Pick");
    private final OptDouble phaseMaxLoss = new OptDouble(4.0, 0.0, 999.0, 0.5);
    private final OptDouble phaseAggression = new OptDouble(1.25, 0.0, 9.0, 0.05);
    private final OptDouble phaseLambda = new OptDouble(1.0, 0.0, 9.0, 0.05);
    private final OptDouble phasePace = new OptDouble(1.0, 0.0, 9.0, 0.05);
    private final HexListField phaseMainEffort;
    private final HexListField phaseKey;
    private final HexListField phaseAvoid;
    private final JPanel phaseForm = new JPanel(new BorderLayout());

    private HexListField armedField;
    private boolean armedUntilHex;
    private PhaseModel currentPhase;

    PlanEditor(Host host) {
        this.host = host;
        plainMainEffort = new HexListField("Hexes the AI should attack toward.",
                hexes -> { currentScope().mainEffort.clear();
                        currentScope().mainEffort.addAll(hexes); commit(); });
        plainKey = new HexListField("Hexes worth holding beyond their VP value.",
                hexes -> { currentScope().key.clear();
                        currentScope().key.addAll(hexes); commit(); });
        plainAvoid = new HexListField("Hexes the AI should stay out of.",
                hexes -> { currentScope().avoid.clear();
                        currentScope().avoid.addAll(hexes); commit(); });
        phaseMainEffort = new HexListField("Hexes the AI should attack toward in this phase.",
                hexes -> { if (currentPhase != null) { currentPhase.mainEffort.clear();
                        currentPhase.mainEffort.addAll(hexes); commit(); } });
        phaseKey = new HexListField("Hexes worth holding beyond their VP value in this phase.",
                hexes -> { if (currentPhase != null) { currentPhase.key.clear();
                        currentPhase.key.addAll(hexes); commit(); } });
        phaseAvoid = new HexListField("Hexes the AI should stay out of in this phase.",
                hexes -> { if (currentPhase != null) { currentPhase.avoid.clear();
                        currentPhase.avoid.addAll(hexes); commit(); } });
        buildUi();
    }

    private void buildUi() {
        setLayout(new BorderLayout());
        JPanel content = new JPanel(new GridBagLayout());
        int row = 0;
        content.add(note("The AI plan is a set of biases saved inside the "
                + "scenario file — preferred sectors, hexes to hold or avoid, an "
                + "aggression dial, and optionally a phase-by-phase historical "
                + "plan. It never scripts a move: the AI still chooses, and a "
                + "plan that stops fitting is abandoned for free play. Every "
                + "field is optional; an empty plan is plain free play."), wideAt(row++));
        EditorForms.Form scopeForm = new EditorForms.Form()
                .add("Applies to", scopeChoice);
        scopeChoice.setToolTipText("Whose hints you are editing: both sides "
                + "(global lines, the starting point for each side) or one side, "
                + "whose values then override and add to the global ones.");
        scopeChoice.addActionListener(e -> { if (!syncing) loadScope(); });
        content.add(EditorForms.section("Scope", scopeForm.panel), wideAt(row++));

        plainAggression.set.setToolTipText("How hard this side presses: above 1 "
                + "attacks sooner and accepts worse odds, below 1 plays more "
                + "cautiously. 1.0 is the AI's own judgement.");
        plainLambda.set.setToolTipText("Advanced tuning hook: scales the shadow "
                + "price of CAP in plan scoring. Leave unset unless tuning.");
        plainPace.set.setToolTipText("Advanced tuning hook: scales how strongly "
                + "the victory pace pressures this side. Leave unset unless tuning.");
        protectField.setToolTipText("A leader the AI treats with extra caution, "
                + "beyond any victory condition. One name, or blank.");
        targetField.setToolTipText("An enemy leader the AI hunts with extra "
                + "weight. One name, or blank.");
        notesField.setToolTipText("Free text for the scenario author. "
                + "The AI ignores it.");
        EditorForms.Form plain = new EditorForms.Form()
                .add("Aggression", plainAggression.row())
                .add("Main effort", plainMainEffort.row())
                .add("Key hexes", plainKey.row())
                .add("Avoid hexes", plainAvoid.row())
                .add("Protect leader", protectField)
                .add("Target leader", targetField)
                .add("Notes", notesField)
                .add("CAP price scale", plainLambda.row())
                .add("Pace scale", plainPace.row());
        content.add(EditorForms.section("Plain hints (free play)", plain.panel), wideAt(row++));
        plainAggression.onChange(() -> { currentScope().aggression = plainAggression.read(); commit(); });
        plainLambda.onChange(() -> { currentScope().lambdaScale = plainLambda.read(); commit(); });
        plainPace.onChange(() -> { currentScope().paceScale = plainPace.read(); commit(); });
        onText(protectField, () -> { currentScope().protectLeader = tokenOrNull(protectField); commit(); });
        onText(targetField, () -> { currentScope().targetLeader = tokenOrNull(targetField); commit(); });
        onText(notesField, () -> {
            String text = notesField.getText().strip();
            currentScope().notes = text.isEmpty() ? null : text;
            commit();
        });

        phaseList.setVisibleRowCount(5);
        phaseList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && !syncing) loadPhase();
        });
        JPanel phaseButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        JButton addPhase = new JButton("Add phase");
        addPhase.setToolTipText("A numbered phase, played in order after the "
                + "previous one succeeds or is abandoned.");
        addPhase.addActionListener(e -> addPhase(false));
        JButton addFallback = new JButton("Add fallback");
        addFallback.setToolTipText("The phase the plan drops to when a phase is "
                + "abandoned (deadline passed or loss budget spent). At most one.");
        addFallback.addActionListener(e -> addPhase(true));
        JButton removePhase = new JButton("Remove phase");
        removePhase.addActionListener(e -> removePhase());
        phaseButtons.add(addPhase);
        phaseButtons.add(addFallback);
        phaseButtons.add(removePhase);

        phaseName.setToolTipText("A short name for the phase, one word with "
                + "underscores (cross_the_river). Shown in the game's AI plan "
                + "one-liner.");
        phaseUntilTurn.set.setToolTipText("Success: the phase is complete at "
                + "the end of this turn, and the plan moves on.");
        phaseDeadline.set.setToolTipText("Abandonment: if the phase has not "
                + "succeeded by the end of this turn, the plan drops it and "
                + "goes to the fallback (or the next phase).");
        untilHexSet.setToolTipText("Success: the phase is complete once no "
                + "living enemy unit stands on this hex.");
        untilHexDisplay.setEditable(false);
        untilHexPick.setToolTipText("Then click the hex on the board.");
        untilHexPick.addActionListener(e -> {
            if (untilHexPick.isSelected()) armUntilHex();
            else disarmPick();
        });
        untilHexSet.addActionListener(e -> {
            if (currentPhase == null) return;
            if (!untilHexSet.isSelected()) {
                currentPhase.untilHexCleared = null;
                untilHexDisplay.setText("");
                commit();
            }
        });
        phaseMaxLoss.set.setToolTipText("Abandonment: the plan drops the phase "
                + "once the enemy has scored this much VP from eliminating this "
                + "side's units since the phase began.");
        phaseAggression.set.setToolTipText("This phase's aggression, replacing "
                + "the plain value while the phase is active.");
        EditorForms.Form phase = new EditorForms.Form()
                .add("Name", phaseName)
                .add("Ends after turn", phaseUntilTurn.row())
                .add("Ends when hex cleared", untilHexRow())
                .add("Give up after turn", phaseDeadline.row())
                .add("Give up at loss (VP)", phaseMaxLoss.row())
                .add("Aggression", phaseAggression.row())
                .add("Main effort", phaseMainEffort.row())
                .add("Key hexes", phaseKey.row())
                .add("Avoid hexes", phaseAvoid.row())
                .add("CAP price scale", phaseLambda.row())
                .add("Pace scale", phasePace.row());
        phaseForm.add(phase.panel, BorderLayout.CENTER);
        onText(phaseName, () -> {
            if (currentPhase == null) return;
            String text = phaseName.getText().strip().replace(' ', '_');
            currentPhase.name = text.isEmpty() ? null : text;
            commit();
            refreshPhaseList();
        });
        phaseUntilTurn.onChange(() -> { if (currentPhase != null) {
            currentPhase.untilTurn = phaseUntilTurn.read(); commit(); refreshPhaseList(); } });
        phaseDeadline.onChange(() -> { if (currentPhase != null) {
            currentPhase.deadlineTurn = phaseDeadline.read(); commit(); } });
        phaseMaxLoss.onChange(() -> { if (currentPhase != null) {
            currentPhase.maxLossVp = phaseMaxLoss.read(); commit(); } });
        phaseAggression.onChange(() -> { if (currentPhase != null) {
            currentPhase.aggression = phaseAggression.read(); commit(); } });
        phaseLambda.onChange(() -> { if (currentPhase != null) {
            currentPhase.lambdaScale = phaseLambda.read(); commit(); } });
        phasePace.onChange(() -> { if (currentPhase != null) {
            currentPhase.paceScale = phasePace.read(); commit(); } });

        JPanel phases = new JPanel(new BorderLayout());
        phases.add(new JScrollPane(phaseList), BorderLayout.NORTH);
        phases.add(phaseButtons, BorderLayout.CENTER);
        phases.add(phaseForm, BorderLayout.SOUTH);
        content.add(EditorForms.section(
                "Historical plan (phases, played in order)", phases), wideAt(row++));

        JButton clearPlan = new JButton("Remove the whole plan");
        clearPlan.setToolTipText("Deletes every plan line from the scenario; "
                + "the AI then plays free, with no biases.");
        clearPlan.addActionListener(e -> {
            int answer = JOptionPane.showConfirmDialog(this,
                    "Remove the whole AI plan from this scenario?",
                    "AI plan", JOptionPane.YES_NO_OPTION);
            if (answer != JOptionPane.YES_OPTION) return;
            document = new Document();
            commit();
            reload();
        });
        JPanel clearRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        clearRow.add(clearPlan);
        content.add(clearRow, wideAt(row++));

        GridBagConstraints glue = new GridBagConstraints();
        glue.gridx = 0;
        glue.gridy = row;
        glue.weighty = 1;
        glue.fill = GridBagConstraints.BOTH;
        content.add(Box.createVerticalGlue(), glue);
        add(content, BorderLayout.CENTER);
    }

    private JPanel untilHexRow() {
        JPanel panel = new JPanel(new BorderLayout(4, 0));
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
        left.add(untilHexSet);
        left.add(untilHexDisplay);
        panel.add(left, BorderLayout.CENTER);
        panel.add(untilHexPick, BorderLayout.EAST);
        untilHexDisplay.setColumns(4);
        return panel;
    }

    private static GridBagConstraints wideAt(int row) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.gridy = row;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.anchor = GridBagConstraints.NORTH;
        return c;
    }

    private static JTextArea note(String text) {
        JTextArea area = new JTextArea(text, 0, 32);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setOpaque(false);
        area.setFont(new JLabel().getFont());
        return area;
    }

    private void onText(JTextField field, Runnable action) {
        field.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { run(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { run(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { run(); }
            private void run() { if (!syncing) action.run(); }
        });
    }

    private static String tokenOrNull(JTextField field) {
        String text = field.getText().strip().replace(' ', '_');
        return text.isEmpty() ? null : text;
    }

    // ------------------------------------------------------------- state

    /** Reloads the tab from the draft (open, new, rename, external edits). */
    void reload() {
        syncing = true;
        try {
            document = Document.load(host.draft().planLines());
            String current = scopeChoice.getSelectedItem() == null
                    ? null : String.valueOf(scopeChoice.getSelectedItem());
            scopeChoice.removeAllItems();
            scopeChoice.addItem("All sides (global)");
            List<String> names = new ArrayList<>();
            host.draft().sides().forEach(s -> names.add(s.name()));
            for (String name : document.sides.keySet()) {
                if (names.stream().noneMatch(name::equalsIgnoreCase)) names.add(name);
            }
            names.forEach(scopeChoice::addItem);
            if (current != null) scopeChoice.setSelectedItem(current);
            if (scopeChoice.getSelectedIndex() < 0) scopeChoice.setSelectedIndex(0);
        } finally {
            syncing = false;
        }
        loadScope();
    }

    Document document() { return document; }

    private ScopeModel currentScope() {
        Object selected = scopeChoice.getSelectedItem();
        if (selected == null || String.valueOf(selected).startsWith("All sides")) {
            return document.global;
        }
        return document.scope(String.valueOf(selected));
    }

    private void loadScope() {
        syncing = true;
        try {
            ScopeModel scope = currentScope();
            plainAggression.load(scope.aggression);
            plainLambda.load(scope.lambdaScale);
            plainPace.load(scope.paceScale);
            plainMainEffort.load(scope.mainEffort);
            plainKey.load(scope.key);
            plainAvoid.load(scope.avoid);
            protectField.setText(scope.protectLeader == null ? "" : scope.protectLeader);
            targetField.setText(scope.targetLeader == null ? "" : scope.targetLeader);
            notesField.setText(scope.notes == null ? "" : scope.notes);
        } finally {
            syncing = false;
        }
        refreshPhaseList();
        if (!phaseModel.isEmpty()) phaseList.setSelectedIndex(0);
        loadPhase();
    }

    private void refreshPhaseList() {
        String keep = currentPhase == null ? null : currentPhase.id;
        phaseModel.clear();
        for (PhaseModel phase : currentScope().phasesInOrder()) {
            phaseModel.addElement(phase.label());
        }
        if (keep != null) {
            List<PhaseModel> ordered = currentScope().phasesInOrder();
            for (int i = 0; i < ordered.size(); i++) {
                if (ordered.get(i).id.equals(keep)) {
                    phaseList.setSelectedIndex(i);
                    break;
                }
            }
        }
    }

    private void loadPhase() {
        int i = phaseList.getSelectedIndex();
        List<PhaseModel> ordered = currentScope().phasesInOrder();
        currentPhase = i >= 0 && i < ordered.size() ? ordered.get(i) : null;
        syncing = true;
        try {
            phaseForm.setVisible(currentPhase != null);
            if (currentPhase != null) {
                phaseName.setText(currentPhase.name == null ? "" : currentPhase.name);
                phaseUntilTurn.load(currentPhase.untilTurn);
                phaseDeadline.load(currentPhase.deadlineTurn);
                untilHexSet.setSelected(currentPhase.untilHexCleared != null);
                untilHexDisplay.setText(currentPhase.untilHexCleared == null
                        ? "" : HexGrid.label(currentPhase.untilHexCleared));
                phaseMaxLoss.load(currentPhase.maxLossVp);
                phaseAggression.load(currentPhase.aggression);
                phaseLambda.load(currentPhase.lambdaScale);
                phasePace.load(currentPhase.paceScale);
                phaseMainEffort.load(currentPhase.mainEffort);
                phaseKey.load(currentPhase.key);
                phaseAvoid.load(currentPhase.avoid);
            }
        } finally {
            syncing = false;
        }
    }

    private void addPhase(boolean fallback) {
        ScopeModel scope = currentScope();
        String id;
        if (fallback) {
            if (scope.phases.containsKey("fallback")) {
                host.setStatus("This scope already has a fallback phase.");
                return;
            }
            id = "fallback";
        } else {
            int next = 1;
            for (String existing : scope.phases.keySet()) {
                try { next = Math.max(next, Integer.parseInt(existing) + 1); }
                catch (NumberFormatException ignored) { }
            }
            id = String.valueOf(next);
        }
        PhaseModel created = scope.phase(id);
        if (created.name == null) created.name = fallback ? "fallback" : "phase_" + id;
        commit();
        refreshPhaseList();
        List<PhaseModel> ordered = scope.phasesInOrder();
        for (int i = 0; i < ordered.size(); i++) {
            if (ordered.get(i).id.equals(id)) phaseList.setSelectedIndex(i);
        }
        loadPhase();
    }

    private void removePhase() {
        if (currentPhase == null) return;
        currentScope().phases.remove(currentPhase.id);
        currentPhase = null;
        commit();
        refreshPhaseList();
        loadPhase();
    }

    /** Writes the model into the draft and tells the editor. */
    private void commit() {
        if (syncing) return;
        List<String> lines = document.save();
        List<String> target = host.draft().planLines();
        target.clear();
        target.addAll(lines);
        host.planChanged();
    }

    // ------------------------------------------------------------- picking

    boolean isPicking() { return armedField != null || armedUntilHex; }

    private void armPick(HexListField field) {
        disarmPick();
        armedField = field;
        field.pick.setSelected(true);
        host.setStatus("Click hexes on the board to add them; click a listed "
                + "hex again to remove it. Right-click or Esc stops picking.");
    }

    private void armUntilHex() {
        disarmPick();
        armedUntilHex = true;
        untilHexPick.setSelected(true);
        host.setStatus("Click the hex this phase must clear.");
    }

    void cancelPick() {
        disarmPick();
        host.setStatus("Hex picking stopped.");
    }

    private void disarmPick() {
        if (armedField != null) armedField.pick.setSelected(false);
        armedField = null;
        if (armedUntilHex) untilHexPick.setSelected(false);
        armedUntilHex = false;
    }

    /** One board click while a pick is armed. */
    void pickHex(Hex hex) {
        if (armedField != null) {
            armedField.toggle(hex);
        } else if (armedUntilHex && currentPhase != null) {
            currentPhase.untilHexCleared = hex;
            untilHexSet.setSelected(true);
            untilHexDisplay.setText(HexGrid.label(hex));
            disarmPick();
            commit();
            refreshPhaseList();
        }
    }

    // ------------------------------------------------- smoke-test access

    JComboBox<String> scopeChoice() { return scopeChoice; }
    JList<String> phaseList() { return phaseList; }
    HexListField plainMainEffortField() { return plainMainEffort; }
    void armPlainMainEffortPick() { armPick(plainMainEffort); }
}
