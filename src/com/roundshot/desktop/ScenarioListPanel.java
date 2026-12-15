package com.roundshot.desktop;

import com.roundshot.core.GameState;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Leader;
import com.roundshot.core.OptionalRules;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.Side;
import com.roundshot.core.Unit;
import com.roundshot.core.UnitType;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Startup / new-game scenario selection, laid out per the owner's
 * sketch (2026-12-14): a scrollable scenario list on the left; centre
 * a live preview of the selected scenario's map (actual setup —
 * terrain, units, leaders — in the current board style); right the
 * order of battle for each side; below, the historical background,
 * then victory rules and special rules; at the bottom the per-side
 * AI alternatives, CAP handicaps, historical-plan and optional-rules
 * toggles, seed, and the Start button at the bottom right.
 *
 * Scenarios are sorted chronologically by battle date by default
 * (see {@link ScenarioCatalog}); name, category and tier orders and
 * a text search filter the list. Returning here mid-game keeps the
 * current game untouched until Start is pressed; Back returns to it.
 */
final class ScenarioListPanel extends JPanel {

    interface StartHandler {
        void start(ScenarioDef scenario, GameController.SideControl[] controls,
                   int[] capHandicaps, long seed, boolean historicalPlan,
                   OptionalRules optionalRules);
    }

    private enum SortOrder {
        CHRONOLOGICAL("Chronological (battle date)"),
        NAME("Name"),
        CATEGORY("Category (chart), then date"),
        TIER("Tier, then date");
        private final String label;
        SortOrder(String label) { this.label = label; }
    }

    private final GameController controller;
    private final StartHandler onStart;
    private final Runnable onBack;
    private final JComboBox<String> sortBox = new JComboBox<>();
    private final JTextField searchField = new JTextField();
    private final DefaultListModel<ScenarioDef> listModel = new DefaultListModel<>();
    private final JList<ScenarioDef> scenarioList = new JList<>(listModel);
    private final List<ScenarioDef> displayed = new ArrayList<>();
    private final BoardPanel mapPreview;
    private final JTextPane oobPane = new JTextPane();
    private final JTextArea backgroundArea = new JTextArea();
    private final JTextArea victoryArea = new JTextArea();
    private final JLabel sideALabel = new JLabel();
    private final JLabel sideBLabel = new JLabel();
    private final JComboBox<String> controlBoxA = new JComboBox<>(
            new String[]{"Human", "AI (Normal)", "AI (Hard)"});
    private final JComboBox<String> controlBoxB = new JComboBox<>(
            new String[]{"Human", "AI (Normal)", "AI (Hard)"});
    private final JSpinner handicapA = new JSpinner(new SpinnerNumberModel(0, -2, 3, 1));
    private final JSpinner handicapB = new JSpinner(new SpinnerNumberModel(0, -2, 3, 1));
    private final JTextField seedField = new JTextField(8);
    private final JCheckBox historicalPlanBox =
            new JCheckBox("Historical plan (AI)", true);
    private final JCheckBox nationalityBox =
            new JCheckBox("Nationality rules", false);
    private final JCheckBox combatR1Box =
            new JCheckBox("Combat at R1", false);
    private final JCheckBox randomizedR1Box =
            new JCheckBox("Randomized R1 order", false);
    private final JCheckBox retreatR1Box =
            new JCheckBox("Retreat in R1 fire", false);
    private final JLabel errorLabel = new JLabel();
    private final JButton startButton = new JButton("Start game");
    private final JButton backButton = new JButton("Back to game");
    /** Initial states for map preview / OOB, built once per scenario. */
    private final Map<String, GameState> initialStates = new HashMap<>();

    ScenarioListPanel(GameController controller, StartHandler onStart, Runnable onBack) {
        this.controller = controller;
        this.onStart = onStart;
        this.onBack = onBack;
        this.mapPreview = new BoardPanel(controller);
        setLayout(new BorderLayout(8, 0));
        setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        add(buildListColumn(), BorderLayout.WEST);
        add(buildDetailColumn(), BorderLayout.CENTER);
        rebuildRows(null);
    }

    // ------------------------------------------------------------ left list

    private JPanel buildListColumn() {
        JPanel column = new JPanel(new BorderLayout(0, 6));
        column.setPreferredSize(new Dimension(308, 100));
        column.setMinimumSize(new Dimension(240, 100));

        JPanel header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("Roundshot");
        title.setFont(new Font("SansSerif", Font.BOLD, 20));
        title.setAlignmentX(Component.LEFT_ALIGNMENT);
        header.add(title);
        JLabel subtitle = new JLabel("Dawn of an Era — choose a scenario");
        subtitle.setAlignmentX(Component.LEFT_ALIGNMENT);
        header.add(subtitle);
        header.add(Box.createVerticalStrut(6));
        JPanel sortRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        sortRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        sortRow.add(new JLabel("Sort:"));
        for (SortOrder order : SortOrder.values()) sortBox.addItem(order.label);
        sortBox.setSelectedIndex(0);
        sortBox.addActionListener(e -> rebuildRows(selectedScenario()));
        sortRow.add(sortBox);
        header.add(sortRow);
        header.add(Box.createVerticalStrut(4));
        searchField.setAlignmentX(Component.LEFT_ALIGNMENT);
        searchField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 26));
        searchField.putClientProperty("JTextField.placeholderText", "Search scenarios…");
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { refilter(); }
            @Override public void removeUpdate(DocumentEvent e) { refilter(); }
            @Override public void changedUpdate(DocumentEvent e) { refilter(); }
        });
        header.add(searchField);
        column.add(header, BorderLayout.NORTH);

        scenarioList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        scenarioList.setFixedCellHeight(54);
        scenarioList.setCellRenderer(new ScenarioCellRenderer());
        scenarioList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) updateDetails();
        });
        scenarioList.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) startSelected();
            }
        });
        JScrollPane scroll = new JScrollPane(scenarioList);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        column.add(scroll, BorderLayout.CENTER);

        JLabel note = new JLabel("<html>★ = beginner scenario.<br>"
                + "Double-click a scenario to start.</html>");
        note.setFont(new Font("SansSerif", Font.PLAIN, 11));
        column.add(note, BorderLayout.SOUTH);
        return column;
    }

    private static final class ScenarioCellRenderer extends DefaultListCellRenderer {
        @Override public Component getListCellRendererComponent(JList<?> list, Object value,
                int index, boolean selected, boolean focus) {
            JLabel label = (JLabel) super.getListCellRendererComponent(
                    list, value, index, selected, focus);
            ScenarioDef scenario = (ScenarioDef) value;
            String star = ScenarioCatalog.isBeginner(scenario) ? " ★" : "";
            String chart = switch (scenario.chart()) {
                case SMALL -> "Small";
                case BATTLES -> "Battles";
                case GRAND -> "Grand";
            };
            String meta = ScenarioCatalog.dateText(scenario) + " · " + chart
                    + " · " + scenario.turns() + " turns · "
                    + ScenarioCatalog.tierText(scenario);
            String sub = ScenarioCatalog.subtitle(scenario);
            label.setText("<html><b>" + InfoText.escapeHtml(
                            ScenarioCatalog.displayName(scenario)) + star + "</b>"
                    + "<br><font size=\"-1\">" + InfoText.escapeHtml(meta) + "</font>"
                    + (sub.isEmpty() ? ""
                            : "<br><i><font size=\"-1\">" + InfoText.escapeHtml(sub)
                                    + "</font></i>")
                    + "</html>");
            label.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
            label.setVerticalAlignment(JLabel.CENTER);
            return label;
        }
    }

    // --------------------------------------------------------- detail column

    private JPanel buildDetailColumn() {
        JPanel detail = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(0, 0, 6, 6);
        c.fill = GridBagConstraints.BOTH;

        // Top row: map preview (flexible) + OOB (fixed-ish column).
        JPanel mapBox = new JPanel(new BorderLayout());
        mapBox.setBorder(BorderFactory.createTitledBorder("Map preview — starting setup"));
        mapPreview.setPreferredSize(new Dimension(520, 320));
        mapPreview.setMinimumSize(new Dimension(320, 220));
        mapBox.add(mapPreview, BorderLayout.CENTER);
        c.gridx = 0; c.gridy = 0; c.weightx = 1.0; c.weighty = 1.0;
        detail.add(mapBox, c);

        oobPane.setContentType("text/html");
        oobPane.setEditable(false);
        oobPane.setFont(new Font("SansSerif", Font.PLAIN, 12));
        JScrollPane oobScroll = new JScrollPane(oobPane);
        oobScroll.setBorder(BorderFactory.createTitledBorder("Order of battle"));
        oobScroll.setPreferredSize(new Dimension(300, 320));
        oobScroll.setMinimumSize(new Dimension(248, 220));
        oobScroll.setVerticalScrollBarPolicy(
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        oobScroll.setHorizontalScrollBarPolicy(
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        oobScroll.getVerticalScrollBar().setUnitIncrement(14);
        c.gridx = 1; c.weightx = 0.0;
        c.insets = new Insets(0, 0, 6, 0);
        detail.add(oobScroll, c);

        // Historical background, spanning map + OOB.
        backgroundArea.setEditable(false);
        backgroundArea.setLineWrap(true);
        backgroundArea.setWrapStyleWord(true);
        backgroundArea.setFont(new Font("SansSerif", Font.PLAIN, 12));
        JScrollPane backgroundScroll = new JScrollPane(backgroundArea);
        backgroundScroll.setBorder(BorderFactory.createTitledBorder("Historical background"));
        backgroundScroll.setPreferredSize(new Dimension(600, 118));
        backgroundScroll.setMinimumSize(new Dimension(320, 64));
        backgroundScroll.setVerticalScrollBarPolicy(
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        backgroundScroll.setHorizontalScrollBarPolicy(
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        backgroundScroll.getVerticalScrollBar().setUnitIncrement(14);
        c.gridx = 0; c.gridy = 1; c.gridwidth = 2;
        c.weightx = 1.0; c.weighty = 0.35;
        c.insets = new Insets(0, 0, 6, 0);
        detail.add(backgroundScroll, c);

        // Victory rules + special rules.
        victoryArea.setEditable(false);
        victoryArea.setLineWrap(true);
        victoryArea.setWrapStyleWord(true);
        victoryArea.setFont(new Font("SansSerif", Font.PLAIN, 12));
        JScrollPane victoryScroll = new JScrollPane(victoryArea);
        victoryScroll.setBorder(BorderFactory.createTitledBorder(
                "Victory rules & special rules"));
        victoryScroll.setPreferredSize(new Dimension(600, 84));
        victoryScroll.setMinimumSize(new Dimension(320, 52));
        victoryScroll.setVerticalScrollBarPolicy(
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        victoryScroll.setHorizontalScrollBarPolicy(
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        victoryScroll.getVerticalScrollBar().setUnitIncrement(14);
        c.gridy = 2; c.weighty = 0.0;
        detail.add(victoryScroll, c);

        // Bottom: AI alternatives + optional rules left, Start right.
        c.gridy = 3;
        c.insets = new Insets(0, 0, 0, 0);
        detail.add(buildBottomBar(), c);
        return detail;
    }

    private JPanel buildBottomBar() {
        JPanel bottom = new JPanel(new BorderLayout(10, 0));

        JPanel options = new JPanel();
        options.setLayout(new BoxLayout(options, BoxLayout.Y_AXIS));

        JPanel aiRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        aiRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        sideALabel.setFont(new Font("SansSerif", Font.BOLD, 12));
        sideBLabel.setFont(new Font("SansSerif", Font.BOLD, 12));
        aiRow.add(sideALabel);
        aiRow.add(controlBoxA);
        aiRow.add(new JLabel("CAP handicap:"));
        aiRow.add(handicapA);
        aiRow.add(Box.createHorizontalStrut(10));
        aiRow.add(sideBLabel);
        aiRow.add(controlBoxB);
        aiRow.add(new JLabel("CAP handicap:"));
        aiRow.add(handicapB);
        options.add(aiRow);

        JPanel optionalRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        optionalRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        optionalRow.add(new JLabel("Optional rules:"));
        nationalityBox.setToolTipText("Nationality special rules (Player Aid): "
                + "Bayonet Doctrine, Ga Pa, Tenacity, Highland Move, etc. "
                + "Formation/Facing rules are not implemented.");
        combatR1Box.setToolTipText("Units fired on at range 1 may return fire; "
                + "the inactive player chooses to fire first or second "
                + "(second fire gets +1 DRM; 2+ hits suppress return fire).");
        randomizedR1Box.setToolTipText("Instead of choosing, both sides roll "
                + "D6 + nationality modifier to decide who fires first at R1. "
                + "Requires Combat at R1.");
        retreatR1Box.setToolTipText("A unit rolling a natural 0 when firing "
                + "at range 1 must retreat one hex.");
        randomizedR1Box.setEnabled(false);
        combatR1Box.addActionListener(e ->
                randomizedR1Box.setEnabled(combatR1Box.isSelected()));
        optionalRow.add(nationalityBox);
        optionalRow.add(combatR1Box);
        optionalRow.add(randomizedR1Box);
        optionalRow.add(retreatR1Box);
        options.add(optionalRow);

        JPanel miscRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        miscRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        historicalPlanBox.setToolTipText("When on, the AI follows the "
                + "scenario's phase-sequenced historical plan where one "
                + "exists; off = free play.");
        miscRow.add(historicalPlanBox);
        miscRow.add(Box.createHorizontalStrut(8));
        miscRow.add(new JLabel("Seed (blank = random):"));
        miscRow.add(seedField);
        errorLabel.setForeground(new Color(0xB02020));
        miscRow.add(errorLabel);
        options.add(miscRow);

        JLabel note = new JLabel("Both sides AI = spectator mode (pause/step/speed "
                + "in the side panel). CAP handicap adjusts base CAP and changes the scenario.");
        note.setFont(new Font("SansSerif", Font.PLAIN, 11));
        note.setAlignmentX(Component.LEFT_ALIGNMENT);
        options.add(note);
        bottom.add(options, BorderLayout.CENTER);

        JPanel buttons = new JPanel();
        buttons.setLayout(new BoxLayout(buttons, BoxLayout.Y_AXIS));
        startButton.setFont(new Font("SansSerif", Font.BOLD, 16));
        startButton.setAlignmentX(Component.RIGHT_ALIGNMENT);
        startButton.setMaximumSize(new Dimension(190, 44));
        startButton.setPreferredSize(new Dimension(190, 44));
        startButton.addActionListener(e -> startSelected());
        buttons.add(startButton);
        buttons.add(Box.createVerticalStrut(6));
        backButton.setAlignmentX(Component.RIGHT_ALIGNMENT);
        backButton.setMaximumSize(new Dimension(190, 30));
        backButton.setPreferredSize(new Dimension(190, 30));
        backButton.addActionListener(e -> onBack.run());
        buttons.add(backButton);
        bottom.add(buttons, BorderLayout.EAST);
        return bottom;
    }

    /** Map preview follows the game board's display settings. */
    void syncDisplaySettings(BoardPanel board) {
        mapPreview.copyDisplaySettingsFrom(board);
    }

    // -------------------------------------------------------------- behaviour

    /** Preselects a scenario and the current control/handicap settings. */
    void prefill(ScenarioDef scenario, GameController.SideControl[] controls,
                 int[] capHandicaps, boolean gameInProgress) {
        prefill(scenario, controls, capHandicaps, gameInProgress, true);
    }

    void prefill(ScenarioDef scenario, GameController.SideControl[] controls,
                 int[] capHandicaps, boolean gameInProgress,
                 boolean historicalPlan) {
        prefill(scenario, controls, capHandicaps, gameInProgress, historicalPlan,
                OptionalRules.NONE);
    }

    void prefill(ScenarioDef scenario, GameController.SideControl[] controls,
                 int[] capHandicaps, boolean gameInProgress,
                 boolean historicalPlan, OptionalRules optionalRules) {
        controlBoxA.setSelectedIndex(controls[0].ordinal());
        controlBoxB.setSelectedIndex(controls[1].ordinal());
        handicapA.setValue(capHandicaps[0]);
        handicapB.setValue(capHandicaps[1]);
        historicalPlanBox.setSelected(historicalPlan);
        nationalityBox.setSelected(optionalRules.nationalityRules());
        combatR1Box.setSelected(optionalRules.combatAtR1());
        randomizedR1Box.setSelected(optionalRules.randomizedCombatAtR1());
        randomizedR1Box.setEnabled(optionalRules.combatAtR1());
        retreatR1Box.setSelected(optionalRules.retreatInR1Fire());
        backButton.setEnabled(gameInProgress);
        rebuildRows(scenario);
    }

    ScenarioDef selectedScenario() {
        return scenarioList.getSelectedValue();
    }

    private void refilter() {
        rebuildRows(selectedScenario());
    }

    /** Rebuilds the list in the chosen order, keeping {@code keep} selected. */
    private void rebuildRows(ScenarioDef keep) {
        SortOrder order = SortOrder.values()[Math.max(0, sortBox.getSelectedIndex())];
        List<ScenarioDef> sorted = new ArrayList<>(controller.scenarios());
        Comparator<ScenarioDef> comparator = switch (order) {
            case CHRONOLOGICAL -> ScenarioCatalog.CHRONOLOGICAL;
            case NAME -> Comparator.comparing(ScenarioDef::name);
            case CATEGORY -> Comparator.comparing(ScenarioDef::chart)
                    .thenComparing(ScenarioCatalog.CHRONOLOGICAL);
            case TIER -> Comparator
                    .comparingInt((ScenarioDef s) -> {
                        ScenarioCatalog.Tier tier = ScenarioCatalog.tier(s);
                        return tier == null ? 3 : tier.ordinal();
                    })
                    .thenComparing(ScenarioCatalog.CHRONOLOGICAL);
        };
        sorted.sort(comparator);
        String query = searchField.getText().strip().toLowerCase();
        displayed.clear();
        for (ScenarioDef scenario : sorted) {
            if (query.isEmpty()
                    || ScenarioCatalog.displayName(scenario).toLowerCase().contains(query)
                    || ScenarioCatalog.subtitle(scenario).toLowerCase().contains(query)
                    || scenario.sides().stream().anyMatch(
                            s -> InfoText.sideName(s).toLowerCase().contains(query))) {
                displayed.add(scenario);
            }
        }
        listModel.clear();
        displayed.forEach(listModel::addElement);
        if (!displayed.isEmpty()) {
            int select = keep == null ? 0 : Math.max(0, displayed.indexOf(keep));
            scenarioList.setSelectedIndex(select);
            // No scroll-to-selected at startup: the chronological list
            // shows its first rows (the earliest scenario) even when the
            // preselected scenario is further down. When filtering,
            // keep the selection visible.
            if (!query.isEmpty()) scenarioList.ensureIndexIsVisible(select);
        }
        updateDetails();
    }

    private GameState initialState(ScenarioDef scenario) {
        return initialStates.computeIfAbsent(scenario.name(),
                name -> new GameState(scenario, controller.charts()));
    }

    private void updateDetails() {
        ScenarioDef scenario = selectedScenario();
        if (scenario == null) {
            startButton.setEnabled(false);
            backgroundArea.setText("No scenario matches the search.");
            victoryArea.setText("");
            oobPane.setText("<html><body>No scenario selected.</body></html>");
            mapPreview.setPreviewState(null);
            return;
        }
        startButton.setEnabled(true);
        boolean historicalAvailable = controller.historicalPlanAvailable(scenario);
        historicalPlanBox.setEnabled(historicalAvailable);
        historicalPlanBox.setText(historicalAvailable
                ? "Historical plan (AI)"
                : "Historical plan (AI) — none for this scenario");
        sideALabel.setText(InfoText.sideName(scenario.sides().get(0)) + ":");
        sideBLabel.setText(InfoText.sideName(scenario.sides().get(1)) + ":");

        GameState initial = initialState(scenario);
        mapPreview.setPreviewState(initial);
        oobPane.setText(oobHtml(scenario, initial));
        oobPane.setCaretPosition(0);

        StringBuilder background = new StringBuilder();
        background.append(ScenarioCatalog.displayName(scenario));
        if (!ScenarioCatalog.subtitle(scenario).isEmpty()) {
            background.append(" — ").append(ScenarioCatalog.subtitle(scenario));
        }
        background.append(" (").append(ScenarioCatalog.dateText(scenario)).append(")\n\n");
        if (scenario.background() != null) background.append(scenario.background());
        backgroundArea.setText(background.toString());
        backgroundArea.setCaretPosition(0);

        StringBuilder victory = new StringBuilder();
        victory.append(InfoText.chartName(scenario.chart()))
                .append(" · ").append(scenario.turns()).append(" turns · ")
                .append(InfoText.sideName(scenario.firstSide())).append(" moves first\n");
        victory.append(EventText.victoryText(initial).replace("\n", " ").replace('_', ' '));
        victory.append("\nSpecial rules: ")
                .append(EventText.ssrText(initial).replace("\n", " · ").replace('_', ' '));
        victoryArea.setText(victory.toString());
        victoryArea.setCaretPosition(0);
    }

    /** Order of battle per side: CAP, units by type with MP, leaders. */
    private String oobHtml(ScenarioDef scenario, GameState initial) {
        StringBuilder sb = new StringBuilder(
                "<html><body style=\"font-family:sans-serif;font-size:11pt\">");
        for (int i = 0; i < scenario.sides().size(); i++) {
            Side side = scenario.sides().get(i);
            Color colour = BoardPanel.SIDE_COLORS[i % BoardPanel.SIDE_COLORS.length];
            sb.append("<div style=\"background:#")
                    .append(String.format("%06x", colour.getRGB() & 0xFFFFFF))
                    .append(";color:white;padding:3px 6px\"><b>")
                    .append(InfoText.escapeHtml(InfoText.sideName(side)))
                    .append("</b></div>");
            // CAP, including a scheduled change (a side rising 0 -> 2).
            sb.append("Base CAP <b>")
                    .append(scenario.baseCap().getOrDefault(side, 0)).append("</b>");
            if (side.equals(scenario.firstSide())) sb.append(" · moves first");
            for (ScenarioDef.CapSchedule entry : scenario.capSchedule()) {
                if (entry.side().equals(side)) {
                    sb.append(" · CAP ").append(entry.baseCap())
                            .append(" from turn ").append(entry.fromTurn());
                }
            }
            // VP threshold(s) for this side, if any.
            List<String> thresholds = new ArrayList<>();
            for (ScenarioDef.VictoryGroup group : scenario.victoryGroups()) {
                if (!group.side().equals(side)) continue;
                for (ScenarioDef.VictoryCondition condition : group.conditions()) {
                    if (condition instanceof ScenarioDef.VictoryCondition.VpAtLeast v) {
                        thresholds.add(EventText.vp(v.vp()) + " VP");
                    }
                }
            }
            if (!thresholds.isEmpty()) {
                sb.append(" · wins at ").append(String.join(" / ", thresholds));
            }
            sb.append("<br>");

            List<Unit> units = initial.units().stream()
                    .filter(u -> u.side().equals(side)).toList();
            int totalMp = units.stream().mapToInt(Unit::mp).sum();
            double vpPool = units.stream().mapToDouble(Unit::vp).sum();
            Map<String, Integer> nations = new TreeMap<>();
            units.forEach(u -> nations.merge(prettyNation(u.nationality()), 1, Integer::sum));
            sb.append("<b>").append(units.size()).append(" units</b> · ")
                    .append(totalMp).append(" MP · ").append(EventText.vp(vpPool))
                    .append(" VP on counters<br>");
            List<String> nationText = new ArrayList<>();
            nations.forEach((nation, n) -> nationText.add(nation + " " + n));
            sb.append("<i>").append(InfoText.escapeHtml(String.join(", ", nationText)))
                    .append("</i><br>");

            Map<UnitType, List<Unit>> byType = new EnumMap<>(UnitType.class);
            units.forEach(u -> byType.computeIfAbsent(u.type(), t -> new ArrayList<>()).add(u));
            for (Map.Entry<UnitType, List<Unit>> entry : byType.entrySet()) {
                List<Integer> mps = entry.getValue().stream()
                        .map(Unit::mp).sorted(Comparator.reverseOrder()).toList();
                sb.append("&nbsp;&nbsp;<b>").append(entry.getValue().size())
                        .append("× ").append(entry.getKey().code()).append("</b> ")
                        .append(InfoText.escapeHtml(InfoText.unitTypeName(entry.getKey())))
                        .append(" (MP ");
                List<String> mpText = new ArrayList<>();
                mps.forEach(mp -> mpText.add(String.valueOf(mp)));
                sb.append(String.join(", ", mpText)).append(")<br>");
            }

            List<Leader> leaders = initial.leaders().stream()
                    .filter(l -> l.side().equals(side)).toList();
            if (!leaders.isEmpty()) {
                sb.append("<b>Leaders:</b><br>");
                for (Leader leader : leaders) {
                    sb.append("&nbsp;&nbsp;")
                            .append(InfoText.escapeHtml(leader.name().replace('_', ' ')))
                            .append(" ").append(leader.rating())
                            .append(leader.role() == Leader.Role.ARMY_COMMANDER ? " (AC)" : "")
                            .append(leader.charismatic() ? " *" : "")
                            .append(" · ").append(InfoText.escapeHtml(prettyNation(leader.nationality())))
                            .append(" · ").append(HexGrid.label(leader.hex()))
                            .append("<br>");
                }
            }
            long baggage = initial.baggage().stream()
                    .filter(b -> b.side().equals(side)).count();
            if (baggage > 0) {
                sb.append("<b>Baggage:</b> ").append(baggage).append(" train(s)<br>");
            }
            sb.append("<br>");
        }
        sb.append("</body></html>");
        return sb.toString();
    }

    private static String prettyNation(String nationality) {
        if (nationality == null || nationality.isBlank()) return "—";
        StringBuilder sb = new StringBuilder();
        for (String word : nationality.replace('_', ' ').split(" ")) {
            if (word.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(word.charAt(0)))
                    .append(word.substring(1).toLowerCase());
        }
        return sb.toString();
    }

    private void startSelected() {
        ScenarioDef scenario = selectedScenario();
        if (scenario == null) return;
        long seed;
        String seedText = seedField.getText().strip();
        if (seedText.isEmpty()) {
            seed = System.currentTimeMillis();
        } else {
            try {
                seed = Long.parseLong(seedText);
            } catch (NumberFormatException e) {
                errorLabel.setText("Seed must be a whole number: " + seedText);
                return;
            }
        }
        errorLabel.setText("");
        onStart.start(scenario,
                new GameController.SideControl[]{
                        GameController.SideControl.values()[controlBoxA.getSelectedIndex()],
                        GameController.SideControl.values()[controlBoxB.getSelectedIndex()]},
                new int[]{(Integer) handicapA.getValue(), (Integer) handicapB.getValue()},
                seed, historicalPlanBox.isSelected(),
                new OptionalRules(nationalityBox.isSelected(), combatR1Box.isSelected(),
                        randomizedR1Box.isSelected() && combatR1Box.isSelected(),
                        retreatR1Box.isSelected()));
    }
}
