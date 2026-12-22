package com.roundshot.desktop;

import com.roundshot.ai.AiBench;
import com.roundshot.ai.AiHints;
import com.roundshot.ai.AiWeights;
import com.roundshot.core.ChartData;
import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Leader;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.Side;
import com.roundshot.core.TerrainType;
import com.roundshot.core.UnitType;
import com.roundshot.data.DataLoader;
import com.roundshot.data.ScenarioDraft;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.ButtonGroup;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.ListSelectionModel;
import javax.swing.SwingWorker;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * The scenario editor: a Swing window over {@link ScenarioDraft} for
 * writing battles without hand-editing text. Paint terrain (with
 * entrenchment facing), VP hexes and pieces on the board; edit the
 * header, sides and CAP, trait assignments, victory and timeout, and
 * the remaining scenario directives in tabs beside it; watch the same
 * validation {@code ./run.sh validate} runs, live; then save the
 * .scenario file, test-play the draft exactly as it stands, or run a
 * quick AI-vs-AI batch for a first balance smell.
 *
 * <p>Every directive the engine supports is editable here — overstack,
 * fortified-city and exit hexes on the selected hex, impassable terrain,
 * terrain-effects, immobile, ignore-entrenchment, ambush-achieved,
 * leader-move limits and VP hex groups in the Special rules tab — so
 * opening and re-saving a file loses nothing but comments and directive
 * order (see {@link com.roundshot.data.ScenarioWriter}). Traits
 * themselves are chart data: the editor assigns the catalogue in
 * {@code data/charts/ssr.txt}, it does not define new traits.
 *
 * <p>A draft may be invalid while it is being built. Saving asks before
 * writing a scenario with validation errors (work in progress is a
 * legitimate file) and refuses only what the format cannot say at all;
 * test play and the AI batch need a scenario with no errors.
 */
final class ScenarioEditor {
    private ScenarioEditor() {}

    /** Where a test game goes: the main window, or a window of its own. */
    interface Host {
        void testPlay(ScenarioDef scenario, GameController.SideControl[] controls);
    }

    static JFrame open(DataLoader.LoadedData data, Path dataDir, ScenarioDraft draft,
                       Path file, Host host, boolean exitOnClose) {
        EditorPanel panel = new EditorPanel(data, dataDir, draft, file, host);
        JFrame frame = new JFrame();
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        frame.setLayout(new BorderLayout());
        frame.add(panel, BorderLayout.CENTER);
        panel.setTitleListener(frame::setTitle);
        panel.updateTitle();

        JMenuBar menus = new JMenuBar();
        JMenu fileMenu = new JMenu("File");
        fileMenu.add(item("New scenario", panel::newScenario));
        fileMenu.add(item("Open...", panel::openDialog));
        fileMenu.addSeparator();
        fileMenu.add(item("Save", () -> panel.save(false)));
        fileMenu.add(item("Save As...", () -> panel.save(true)));
        fileMenu.addSeparator();
        fileMenu.add(item("Close editor", () -> {
            if (panel.confirmDiscard("close the editor")) {
                frame.dispose();
                if (exitOnClose) System.exit(0);
            }
        }));
        menus.add(fileMenu);
        JMenu testMenu = new JMenu("Test");
        for (EditorPanel.TestMode mode : EditorPanel.TestMode.values()) {
            testMenu.add(item(mode.label(), () -> panel.testPlay(mode)));
        }
        testMenu.addSeparator();
        testMenu.add(item("Quick AI-vs-AI run (10 games)...", panel::quickAiRunDialog));
        menus.add(testMenu);
        frame.setJMenuBar(menus);

        frame.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent e) {
                if (panel.confirmDiscard("close the editor")) {
                    frame.dispose();
                    if (exitOnClose) System.exit(0);
                }
            }
        });
        frame.setSize(1440, 900);
        frame.setMinimumSize(new Dimension(1080, 700));
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
        return frame;
    }

    private static JMenuItem item(String label, Runnable action) {
        JMenuItem item = new JMenuItem(label);
        item.addActionListener(e -> action.run());
        return item;
    }
}

/**
 * The editor itself, a panel so the headless smoke test can build,
 * drive and render exactly what the window shows.
 */
final class EditorPanel extends JPanel implements PlanEditor.Host {

    enum Tool { SELECT, TERRAIN, VP, UNIT, LEADER, BAGGAGE, ERASE }

    enum TestMode {
        HOTSEAT("Test play: hotseat"),
        FIRST_SIDE("Test play: first-listed side vs AI (Normal)"),
        SECOND_SIDE("Test play: second-listed side vs AI (Normal)"),
        SPECTATOR("Test play: AI vs AI spectator (Normal)");

        private final String label;
        TestMode(String label) { this.label = label; }
        String label() { return label; }
    }

    enum PieceKind { UNIT, LEADER, BAGGAGE }

    /** A piece by its index in the draft's list for that kind. */
    record PieceRef(PieceKind kind, int index) {}

    private final DataLoader.LoadedData data;
    private final Path dataDir;
    private final ScenarioEditor.Host host;
    private ScenarioDraft draft;
    private Path file;
    private ScenarioDef savedSnapshot;
    private Consumer<String> titleListener = t -> {};
    private boolean refreshing;
    private Tool tool = Tool.SELECT;
    private Hex selectedHex = HexGrid.parse("F5");
    private PieceRef movePending;
    /** Field text that does not parse yet (a half-typed date, say). */
    private final Map<String, String> fieldErrors = new LinkedHashMap<>();

    private final EditorBoardPanel board;
    private final PlanEditor planEditor;
    private final JTabbedPane tabs = new JTabbedPane();
    private final Map<Tool, JToggleButton> toolButtons = new LinkedHashMap<>();
    private final CardLayout toolCards = new CardLayout();
    private final JPanel toolCardPanel = new JPanel(toolCards);
    private final JLabel status = new JLabel(" ");
    private final JLabel validationTitle = new JLabel("Validation");
    private final DefaultListModel<String> validationModel = new DefaultListModel<>();
    private DataLoader.ValidationReport lastValidation =
            new DataLoader.ValidationReport(List.of(), List.of());

    /** Every side/nationality combo, so a rename or a new file refills all. */
    private final List<JComboBox<Side>> sideCombos = new ArrayList<>();
    private final List<JComboBox<String>> nationalityCombos = new ArrayList<>();
    private final List<JComboBox<String>> optionalNationalityCombos = new ArrayList<>();
    private final List<JComboBox<String>> leaderCombos = new ArrayList<>();

    // Board tab
    private final JComboBox<TerrainType> terrainChoice =
            EditorForms.combo(List.of(TerrainType.values()), EditorForms::terrainLabel);
    private final JComboBox<Integer> facingChoice =
            EditorForms.combo(List.of(0, 1, 2, 3, 4, 5),
                    d -> d + " — works facing " + HexGrid.directionName(d));
    private final JSpinner vpChoice = EditorForms.vpSpinner(1.0);
    private final JComboBox<String> eraseChoice = new JComboBox<>(
            new String[]{"Pieces", "Terrain", "VP hex", "Everything on the hex"});
    private final EditorForms.UnitForm unitPalette = new EditorForms.UnitForm(true);
    private final EditorForms.LeaderForm leaderPalette = new EditorForms.LeaderForm();
    private final EditorForms.BaggageForm baggagePalette = new EditorForms.BaggageForm();
    private final JLabel hexTitle = new JLabel(" ");
    private final JCheckBox overstackBox = new JCheckBox("Overstack hex");
    private final JCheckBox fortifiedBox = new JCheckBox("Fortified city");
    private final JCheckBox[] exitBoxes = {new JCheckBox(), new JCheckBox()};
    private final DefaultListModel<PieceRef> pieceModel = new DefaultListModel<>();
    private final JList<PieceRef> pieceList = new JList<>(pieceModel);
    private final CardLayout pieceCards = new CardLayout();
    private final JPanel pieceCardPanel = new JPanel(pieceCards);
    private final EditorForms.UnitForm unitEdit = new EditorForms.UnitForm(false);
    private final EditorForms.LeaderForm leaderEdit = new EditorForms.LeaderForm();
    private final EditorForms.BaggageForm baggageEdit = new EditorForms.BaggageForm();

    // Scenario tab
    private final JTextField titleField = new JTextField();
    private final JTextField subtitleField = new JTextField();
    private final JTextField dateField = new JTextField();
    private final JSpinner turnsSpinner = EditorForms.intSpinner(12, 1, 999);
    private final JComboBox<Side> firstSideCombo = new JComboBox<>();
    private final JCheckBox provisionalBox =
            new JCheckBox("Provisional (setup incomplete)");
    private final JComboBox<ScenarioDef.HillEffects> hillCombo = EditorForms.combo(
            List.of(ScenarioDef.HillEffects.values()),
            h -> h == ScenarioDef.HillEffects.ALWAYS
                    ? "Hill effects always" : "Hill effects hill-to-hill (default)");
    private final JTextArea backgroundArea = new JTextArea(7, 30);
    private final JTextField[] sideNameFields = {new JTextField(), new JTextField()};
    private final JSpinner[] baseCapSpinners =
            {EditorForms.intSpinner(4, 0, 99), EditorForms.intSpinner(4, 0, 99)};
    private final DefaultListModel<String> capScheduleModel = new DefaultListModel<>();
    private final JList<String> capScheduleList = new JList<>(capScheduleModel);
    private final JComboBox<Side> capSideCombo = new JComboBox<>();
    private final JSpinner capFromSpinner = EditorForms.intSpinner(2, 1, 999);
    private final JSpinner capValueSpinner = EditorForms.intSpinner(4, 0, 99);

    // Traits tab
    private final DefaultListModel<String> traitModel = new DefaultListModel<>();
    private final JList<String> traitList = new JList<>(traitModel);
    private final JComboBox<Side> traitSideCombo = new JComboBox<>();
    private final JComboBox<String> traitCombo = new JComboBox<>();
    private final JCheckBox traitActiveBox = new JCheckBox("Active", true);
    private final JComboBox<String> traitNationality = EditorForms.nationalityCombo();
    private final EditorForms.CheckSet<UnitType> traitTypes = EditorForms.typeChecks();
    private final EditorForms.CheckSet<TerrainType> traitTerrains =
            EditorForms.terrainChecks();
    private final JTextArea traitDescription = new JTextArea(4, 32);

    // Victory tab
    private record VictoryRow(Side side, boolean all,
                              ScenarioDef.VictoryCondition condition) {}
    private List<VictoryRow> victoryRows = new ArrayList<>();
    private final DefaultListModel<String> victoryModel = new DefaultListModel<>();
    private final JList<String> victoryList = new JList<>(victoryModel);
    private final JComboBox<Side> victorySideCombo = new JComboBox<>();
    private final JComboBox<String> victoryGroupCombo = new JComboBox<>(new String[]{
            "Any one of these wins (victory)", "All of these together (victory-all)"});
    private final JComboBox<String> conditionCombo = new JComboBox<>(new String[]{
            "VP at least", "Eliminate all units of", "Eliminate leader",
            "Leader alive", "Hold hex", "Escaped at least"});
    private final JSpinner conditionValue = EditorForms.vpSpinner(5.0);
    private final JComboBox<Side> conditionSideCombo = new JComboBox<>();
    private final JComboBox<String> conditionLeader = new JComboBox<>();
    private final JTextField conditionHex = new JTextField("F5");
    private final JComboBox<String> conditionType = new JComboBox<>();
    private final JComboBox<String> timeoutCombo = new JComboBox<>(new String[]{
            "Both sides lose", "Draw", "Side wins", "Side wins if leader alive"});
    private final JComboBox<Side> timeoutSideCombo = new JComboBox<>();
    private final JComboBox<String> timeoutLeader = new JComboBox<>();

    // Special rules tab
    private final EditorForms.CheckSet<TerrainType> impassableChecks =
            EditorForms.terrainChecks();
    private final JComboBox<String> directiveCombo = new JComboBox<>(new String[]{
            "Immobile", "Ignore entrenchment", "Ambush achieved",
            "Leader move limit", "VP hex group", "Terrain effects"});
    private final DefaultListModel<String> directiveModel = new DefaultListModel<>();
    private final JList<String> directiveList = new JList<>(directiveModel);
    /** Keys behind the directive list rows (indices, leader names, terrains). */
    private List<Object> directiveKeys = new ArrayList<>();
    private final JComboBox<Side> directiveSideCombo = new JComboBox<>();
    private final JComboBox<UnitType> directiveTypeCombo =
            EditorForms.combo(EditorForms.UNIT_ORDER, EditorForms::unitTypeLabel);
    private final EditorForms.CheckSet<UnitType> directiveTypes = EditorForms.typeChecks();
    private final JComboBox<String> directiveNationality = EditorForms.nationalityCombo();
    private final JComboBox<TerrainType> directiveTerrainCombo =
            EditorForms.combo(List.of(TerrainType.values()), EditorForms::terrainLabel);
    private final JSpinner directiveNumber = EditorForms.intSpinner(1, 0, 999);
    private final JSpinner directiveVp = EditorForms.vpSpinner(1.0);
    private final JComboBox<String> directiveLeader = new JComboBox<>();
    private final JComboBox<String> directiveStop =
            new JComboBox<>(new String[]{"(chart value)", "yes", "no"});
    private final JComboBox<String> directiveLos =
            new JComboBox<>(new String[]{"(chart value)", "yes", "no"});
    private final JTextArea directiveHelp = new JTextArea(4, 32);

    EditorPanel(DataLoader.LoadedData data, Path dataDir, ScenarioDraft draft,
                Path file, ScenarioEditor.Host host) {
        this.data = data;
        this.dataDir = dataDir;
        this.host = host;
        this.draft = draft;
        this.file = file;
        this.savedSnapshot = draft.toScenarioDef();
        this.board = new EditorBoardPanel(() -> this.draft, () -> selectedHex,
                this::hexTouched);
        this.planEditor = new PlanEditor(this);
        registerCombos();
        setLayout(new BorderLayout());
        add(toolbar(), BorderLayout.NORTH);

        tabs.addTab("Board", scroll(boardTab()));
        tabs.addTab("Scenario", scroll(scenarioTab()));
        tabs.addTab("Traits", scroll(traitsTab()));
        tabs.addTab("Victory", scroll(victoryTab()));
        tabs.addTab("Special rules", scroll(specialTab()));
        tabs.addTab("AI plan", scroll(planEditor));
        tabs.setPreferredSize(new Dimension(440, 600));

        JPanel boardColumn = new JPanel(new BorderLayout());
        boardColumn.add(board, BorderLayout.CENTER);
        boardColumn.add(validationPanel(), BorderLayout.SOUTH);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, boardColumn, tabs);
        split.setResizeWeight(1.0);
        split.setBorder(BorderFactory.createEmptyBorder());
        add(split, BorderLayout.CENTER);
        status.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        add(status, BorderLayout.SOUTH);
        getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
                .put(javax.swing.KeyStroke.getKeyStroke("ESCAPE"), "cancelPending");
        getActionMap().put("cancelPending", new javax.swing.AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent e) {
                cancelPending();
            }
        });
        refreshAll();
        setTool(Tool.SELECT);
        setStatus("Pick a tool, then click the board. The wheel zooms, the "
                + "middle button pans, right-click returns to Select.");
    }

    /** Esc: drop whatever is armed (a piece move, a plan hex pick). */
    void cancelPending() {
        if (planEditor != null && planEditor.isPicking()) {
            planEditor.cancelPick();
        } else if (movePending != null) {
            movePending = null;
            setStatus("Move cancelled.");
        }
    }

    @Override public void planChanged() {
        board.repaint();
        refreshValidation();
    }

    private void registerCombos() {
        sideCombos.addAll(List.of(unitPalette.side, leaderPalette.side, baggagePalette.side,
                unitEdit.side, leaderEdit.side, baggageEdit.side, firstSideCombo,
                capSideCombo, traitSideCombo, victorySideCombo, conditionSideCombo,
                timeoutSideCombo, directiveSideCombo));
        nationalityCombos.addAll(List.of(unitPalette.nationality, leaderPalette.nationality,
                baggagePalette.nationality, unitEdit.nationality, leaderEdit.nationality,
                baggageEdit.nationality));
        optionalNationalityCombos.addAll(List.of(traitNationality, directiveNationality));
        for (JComboBox<String> combo : List.of(conditionLeader, timeoutLeader,
                directiveLeader)) {
            combo.setEditable(true);
            leaderCombos.add(combo);
        }
        conditionType.addItem("");
        EditorForms.UNIT_ORDER.forEach(t -> conditionType.addItem(t.code()));
    }

    private static JScrollPane scroll(JComponent content) {
        JScrollPane pane = new JScrollPane(content);
        pane.setBorder(BorderFactory.createEmptyBorder());
        pane.getVerticalScrollBar().setUnitIncrement(16);
        return pane;
    }

    /** Parts at their natural height, spare room at the bottom. */
    private static JPanel column(JComponent... parts) {
        JPanel panel = new JPanel(new java.awt.GridBagLayout());
        int row = 0;
        for (JComponent part : parts) {
            java.awt.GridBagConstraints c = new java.awt.GridBagConstraints();
            c.gridx = 0;
            c.gridy = row++;
            c.weightx = 1;
            c.fill = java.awt.GridBagConstraints.HORIZONTAL;
            c.anchor = java.awt.GridBagConstraints.NORTH;
            panel.add(part, c);
        }
        java.awt.GridBagConstraints glue = new java.awt.GridBagConstraints();
        glue.gridx = 0;
        glue.gridy = row;
        glue.weighty = 1;
        glue.fill = java.awt.GridBagConstraints.BOTH;
        panel.add(Box.createVerticalGlue(), glue);
        return panel;
    }

    /** Shows a card and sizes the deck to it, not to its tallest card. */
    private static void showCard(CardLayout cards, JPanel deck, String name) {
        cards.show(deck, name);
        for (Component child : deck.getComponents()) {
            if (child.isVisible()) deck.setPreferredSize(child.getPreferredSize());
        }
        deck.revalidate();
        if (deck.getParent() != null) deck.getParent().revalidate();
    }

    private static JPanel buttons(JButton... buttons) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        for (JButton button : buttons) panel.add(button);
        return panel;
    }

    private static JButton button(String label, Runnable action) {
        JButton button = new JButton(label);
        button.addActionListener(e -> action.run());
        return button;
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

    private JPanel toolbar() {
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 4));
        bar.add(button("New", this::newScenario));
        bar.add(button("Open...", this::openDialog));
        bar.add(button("Save", () -> save(false)));
        bar.add(button("Save As...", () -> save(true)));
        bar.add(new javax.swing.JSeparator(javax.swing.SwingConstants.VERTICAL));
        ButtonGroup group = new ButtonGroup();
        Map<Tool, String> labels = new LinkedHashMap<>();
        labels.put(Tool.SELECT, "Select");
        labels.put(Tool.TERRAIN, "Terrain");
        labels.put(Tool.VP, "VP hex");
        labels.put(Tool.UNIT, "Unit");
        labels.put(Tool.LEADER, "Leader");
        labels.put(Tool.BAGGAGE, "Baggage");
        labels.put(Tool.ERASE, "Erase");
        labels.forEach((t, label) -> {
            JToggleButton toggle = new JToggleButton(label);
            toggle.addActionListener(e -> setTool(t));
            group.add(toggle);
            toolButtons.put(t, toggle);
            bar.add(toggle);
        });
        bar.add(new javax.swing.JSeparator(javax.swing.SwingConstants.VERTICAL));
        JButton test = new JButton("Test play ▾");
        test.addActionListener(e -> {
            JPopupMenu menu = new JPopupMenu();
            for (TestMode mode : TestMode.values()) {
                JMenuItem entry = new JMenuItem(testLabel(mode));
                entry.addActionListener(a -> testPlay(mode));
                menu.add(entry);
            }
            menu.show(test, 0, test.getHeight());
        });
        bar.add(test);
        bar.add(button("AI-vs-AI ×10", this::quickAiRunDialog));
        return bar;
    }

    private String testLabel(TestMode mode) {
        return switch (mode) {
            case HOTSEAT -> "Hotseat (both sides human)";
            case FIRST_SIDE -> "Play " + sideName(0) + " vs AI (Normal)";
            case SECOND_SIDE -> "Play " + sideName(1) + " vs AI (Normal)";
            case SPECTATOR -> "AI vs AI spectator (Normal)";
        };
    }

    private String sideName(int index) {
        return index < draft.sides().size() ? draft.sides().get(index).name()
                : "side " + (index + 1);
    }

    private JPanel validationPanel() {
        JPanel panel = new JPanel(new BorderLayout());
        validationTitle.setBorder(BorderFactory.createEmptyBorder(4, 8, 2, 8));
        panel.add(validationTitle, BorderLayout.NORTH);
        JList<String> list = new JList<>(validationModel);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object value,
                    int index, boolean selected, boolean focus) {
                Component c = super.getListCellRendererComponent(l, value, index, selected,
                        focus);
                String text = String.valueOf(value);
                if (!selected) {
                    c.setForeground(text.startsWith("ERROR")
                            ? new java.awt.Color(0xA01810)
                            : text.startsWith("Warning")
                                    ? new java.awt.Color(0x7A5A00) : l.getForeground());
                }
                return c;
            }
        });
        JScrollPane pane = new JScrollPane(list);
        pane.setPreferredSize(new Dimension(600, 104));
        panel.add(pane, BorderLayout.CENTER);
        return panel;
    }

    // ------------------------------------------------------------- board tab

    private JPanel boardTab() {
        terrainChoice.setSelectedItem(TerrainType.WOODS);
        facingChoice.setSelectedItem(3);
        Runnable facingEnabled = () -> facingChoice.setEnabled(
                terrainChoice.getSelectedItem() == TerrainType.ENTRENCHMENT);
        terrainChoice.addActionListener(e -> facingEnabled.run());
        facingEnabled.run();

        toolCardPanel.add(EditorForms.section("Select", note(
                "Click a hex to inspect it. Its pieces are listed below; "
                + "select one to edit, move, duplicate or remove it. "
                + "Right-click in any other tool comes back here.")), Tool.SELECT.name());
        toolCardPanel.add(EditorForms.section("Paint terrain", column(
                new EditorForms.Form().add("Terrain", terrainChoice)
                        .add("Entrenchment facing", facingChoice).panel,
                note("Click or drag to paint; paint with Clear to clear a hex. "
                        + "The facing is the centre direction of the three "
                        + "protected hexsides."))), Tool.TERRAIN.name());
        toolCardPanel.add(EditorForms.section("VP hex", column(
                new EditorForms.Form().add("VP", vpChoice).panel,
                note("Click or drag to set the hex's VP value; the Erase "
                        + "tool removes it."))), Tool.VP.name());
        toolCardPanel.add(EditorForms.section("Place unit", column(unitPalette.panel,
                note("Click a hex to place this unit. A name is optional and "
                        + "display only."))), Tool.UNIT.name());
        toolCardPanel.add(EditorForms.section("Place leader", column(leaderPalette.panel,
                note("Click a hex to place this leader. A name already in use "
                        + "gets a number, so names stay unique."))), Tool.LEADER.name());
        toolCardPanel.add(EditorForms.section("Place baggage train",
                column(baggagePalette.panel,
                        note("Click a hex to place this baggage train."))),
                Tool.BAGGAGE.name());
        toolCardPanel.add(EditorForms.section("Erase", column(
                new EditorForms.Form().add("Erase", eraseChoice).panel,
                note("Click or drag over hexes to erase."))), Tool.ERASE.name());

        overstackBox.addActionListener(e -> {
            if (refreshing) return;
            if (overstackBox.isSelected()) draft.overstackHexes().add(selectedHex);
            else draft.overstackHexes().remove(selectedHex);
            afterBoardEdit(false);
        });
        fortifiedBox.addActionListener(e -> {
            if (refreshing) return;
            if (fortifiedBox.isSelected()) draft.fortifiedCityHexes().add(selectedHex);
            else draft.fortifiedCityHexes().remove(selectedHex);
            afterBoardEdit(false);
        });
        for (int i = 0; i < exitBoxes.length; i++) {
            int index = i;
            exitBoxes[i].addActionListener(e -> {
                if (refreshing || index >= draft.sides().size()) return;
                ScenarioDef.ExitHex exit =
                        new ScenarioDef.ExitHex(draft.sides().get(index), selectedHex);
                if (exitBoxes[index].isSelected()) {
                    if (!draft.exitHexes().contains(exit)) draft.exitHexes().add(exit);
                } else {
                    draft.exitHexes().remove(exit);
                }
                afterBoardEdit(false);
            });
        }

        pieceList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        pieceList.setVisibleRowCount(6);
        pieceList.setCellRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object value,
                    int index, boolean selected, boolean focus) {
                return super.getListCellRendererComponent(l,
                        value instanceof PieceRef ref ? pieceLabel(ref) : "",
                        index, selected, focus);
            }
        });
        pieceList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && !refreshing) loadPieceEditor();
        });
        pieceCardPanel.add(note("No piece selected."), "NONE");
        pieceCardPanel.add(unitEdit.panel, PieceKind.UNIT.name());
        pieceCardPanel.add(leaderEdit.panel, PieceKind.LEADER.name());
        pieceCardPanel.add(baggageEdit.panel, PieceKind.BAGGAGE.name());

        JPanel hexChecks = new JPanel(new java.awt.GridLayout(0, 2, 2, 0));
        hexChecks.add(overstackBox);
        hexChecks.add(fortifiedBox);
        hexChecks.add(exitBoxes[0]);
        hexChecks.add(exitBoxes[1]);

        return column(toolCardPanel,
                EditorForms.section("Hex", column(hexTitle, hexChecks)),
                EditorForms.section("Pieces on the hex", column(
                        new JScrollPane(pieceList), pieceCardPanel,
                        buttons(button("Apply", this::applyPiece),
                                moveButton(),
                                button("Duplicate", this::duplicatePiece),
                                button("Remove", this::removePiece)))));
    }

    private String pieceLabel(PieceRef ref) {
        return switch (ref.kind()) {
            case UNIT -> ref.index() < draft.units().size()
                    ? EditorBoardPanel.unitLabel(draft.units().get(ref.index())) : "";
            case LEADER -> ref.index() < draft.leaders().size()
                    ? EditorBoardPanel.leaderLabel(draft.leaders().get(ref.index())) : "";
            case BAGGAGE -> ref.index() < draft.baggage().size()
                    ? EditorBoardPanel.baggageLabel(draft.baggage().get(ref.index())) : "";
        };
    }

    void setTool(Tool newTool) {
        tool = newTool;
        movePending = null;
        if (planEditor != null) planEditor.cancelPick();
        toolButtons.forEach((t, b) -> b.setSelected(t == newTool));
        showCard(toolCards, toolCardPanel, newTool.name());
        tabs.setSelectedIndex(0);
    }

    Tool tool() { return tool; }
    Hex selectedHex() { return selectedHex; }
    @Override public ScenarioDraft draft() { return draft; }
    EditorBoardPanel boardPanel() { return board; }
    void selectTab(int index) { tabs.setSelectedIndex(index); }
    DataLoader.ValidationReport validation() { return lastValidation; }

    void selectHex(Hex hex) {
        selectedHex = hex;
        refreshHex();
        board.repaint();
    }

    /**
     * One click or drag step on the board, as the current tool reads it.
     *
     * <p>Right-click is the editor's cancel: with a plan hex pick armed
     * it stops the pick, with a piece move armed it cancels the move, and
     * in any tool but Select it returns to Select without editing. The
     * old right-click shortcuts (clear terrain, remove VP) went away
     * with it — the same edits live on as painting with the Clear
     * terrain and as the Erase tool's Terrain / VP hex choices. In
     * Select itself the right button just inspects, like the left.
     */
    void hexTouched(Hex hex, boolean rightButton, boolean drag) {
        if (planEditor.isPicking()) {
            if (drag) return;
            if (rightButton) {
                planEditor.cancelPick();
            } else {
                planEditor.pickHex(hex);
                selectedHex = hex;
                board.repaint();
            }
            return;
        }
        if (rightButton) {
            if (drag) return;
            if (movePending != null) {
                movePending = null;
                setStatus("Move cancelled.");
                return;
            }
            if (tool != Tool.SELECT) {
                setTool(Tool.SELECT);
                setStatus("Back to Select.");
                return;
            }
        }
        if (movePending != null) {
            if (!drag) {
                PieceRef ref = movePending;
                movePending = null;
                movePiece(ref, hex);
                selectedHex = hex;
                setStatus("Moved to " + HexGrid.label(hex) + ".");
                afterBoardEdit(true);
            }
            return;
        }
        selectedHex = hex;
        switch (tool) {
            case SELECT -> { if (!drag) refreshHex(); }
            case TERRAIN -> {
                draft.setTerrain(hex, (TerrainType) terrainChoice.getSelectedItem(),
                        (Integer) facingChoice.getSelectedItem());
                afterBoardEdit(false);
                return;
            }
            case VP -> {
                draft.vpHexes().put(hex, EditorForms.doubleValue(vpChoice));
                afterBoardEdit(false);
                return;
            }
            case UNIT -> {
                if (!drag && !rightButton) draft.units().add(unitPalette.read(hex));
                afterBoardEdit(true);
                return;
            }
            case LEADER -> {
                if (!drag && !rightButton) {
                    ScenarioDef.LeaderSpec leader = leaderPalette.read(hex);
                    draft.leaders().add(new ScenarioDef.LeaderSpec(leader.side(),
                            uniqueLeaderName(leader.name()), leader.rating(),
                            leader.subordinateRating(), leader.role(), leader.nationality(),
                            leader.charismatic(), hex, leader.foreignLeaderExempt()));
                    refreshLeaderCombos();
                }
                afterBoardEdit(true);
                return;
            }
            case BAGGAGE -> {
                if (!drag && !rightButton) draft.baggage().add(baggagePalette.read(hex));
                afterBoardEdit(true);
                return;
            }
            case ERASE -> {
                String what = (String) eraseChoice.getSelectedItem();
                if (what.startsWith("Pieces") || what.startsWith("Everything")) {
                    draft.clearPiecesAt(hex);
                }
                if (what.startsWith("Terrain") || what.startsWith("Everything")) {
                    draft.setTerrain(hex, TerrainType.CLEAR, null);
                }
                if (what.startsWith("VP") || what.startsWith("Everything")) {
                    draft.vpHexes().remove(hex);
                }
                if (what.startsWith("Everything")) {
                    draft.overstackHexes().remove(hex);
                    draft.fortifiedCityHexes().remove(hex);
                    draft.exitHexes().removeIf(e -> e.hex().equals(hex));
                }
                afterBoardEdit(true);
                return;
            }
        }
        board.repaint();
    }

    private String uniqueLeaderName(String wanted) {
        String base = wanted == null || wanted.isBlank() ? "New_Leader" : wanted;
        Set<String> used = new LinkedHashSet<>();
        draft.leaders().forEach(l -> used.add(l.name()));
        if (!used.contains(base)) return base;
        for (int i = 2; ; i++) {
            if (!used.contains(base + "_" + i)) return base + "_" + i;
        }
    }

    private void movePiece(PieceRef ref, Hex hex) {
        int size = switch (ref.kind()) {
            case UNIT -> draft.units().size();
            case LEADER -> draft.leaders().size();
            case BAGGAGE -> draft.baggage().size();
        };
        if (ref.index() < 0 || ref.index() >= size) return;
        switch (ref.kind()) {
            case UNIT -> {
                ScenarioDef.UnitSpec u = draft.units().get(ref.index());
                draft.units().set(ref.index(), new ScenarioDef.UnitSpec(u.side(), u.type(),
                        u.mp(), u.vp(), u.nationality(), hex, u.specific(), u.name()));
            }
            case LEADER -> {
                ScenarioDef.LeaderSpec l = draft.leaders().get(ref.index());
                draft.leaders().set(ref.index(), new ScenarioDef.LeaderSpec(l.side(),
                        l.name(), l.rating(), l.subordinateRating(), l.role(),
                        l.nationality(), l.charismatic(), hex, l.foreignLeaderExempt()));
            }
            case BAGGAGE -> {
                ScenarioDef.BaggageSpec b = draft.baggage().get(ref.index());
                draft.baggage().set(ref.index(),
                        new ScenarioDef.BaggageSpec(b.side(), b.nationality(), b.vp(), hex));
            }
        }
    }

    private JButton moveButton() {
        JButton button = button("Move to hex...", this::beginMovePiece);
        button.setToolTipText("Move the selected unit, leader or baggage "
                + "train: click its destination hex. Only its hex changes — "
                + "every other field stays as it is. Right-click or Esc "
                + "cancels. Stacking is the validation report's business, "
                + "as with placing a piece.");
        return button;
    }

    void beginMovePiece() {
        PieceRef ref = pieceList.getSelectedValue();
        if (ref == null) {
            setStatus("Select a piece first.");
            return;
        }
        planEditor.cancelPick();
        movePending = ref;
        setStatus("Click the destination hex for " + pieceLabel(ref)
                + " (right-click or Esc to cancel).");
    }

    void applyPiece() {
        PieceRef ref = pieceList.getSelectedValue();
        if (ref == null) return;
        switch (ref.kind()) {
            case UNIT -> draft.units().set(ref.index(), unitEdit.read(selectedHex));
            case LEADER -> {
                draft.leaders().set(ref.index(), leaderEdit.read(selectedHex));
                refreshLeaderCombos();
            }
            case BAGGAGE -> draft.baggage().set(ref.index(), baggageEdit.read(selectedHex));
        }
        afterBoardEdit(true);
        pieceList.setSelectedValue(ref, true);
        loadPieceEditor();
    }

    void duplicatePiece() {
        PieceRef ref = pieceList.getSelectedValue();
        if (ref == null) return;
        switch (ref.kind()) {
            case UNIT -> draft.units().add(draft.units().get(ref.index()));
            case LEADER -> {
                ScenarioDef.LeaderSpec l = draft.leaders().get(ref.index());
                draft.leaders().add(new ScenarioDef.LeaderSpec(l.side(),
                        uniqueLeaderName(l.name()), l.rating(), l.subordinateRating(),
                        l.role(), l.nationality(), l.charismatic(), l.hex(),
                        l.foreignLeaderExempt()));
                refreshLeaderCombos();
            }
            case BAGGAGE -> draft.baggage().add(draft.baggage().get(ref.index()));
        }
        afterBoardEdit(true);
    }

    void removePiece() {
        PieceRef ref = pieceList.getSelectedValue();
        if (ref == null) return;
        movePending = null;
        switch (ref.kind()) {
            case UNIT -> draft.units().remove(ref.index());
            case LEADER -> {
                draft.leaders().remove(ref.index());
                refreshLeaderCombos();
            }
            case BAGGAGE -> draft.baggage().remove(ref.index());
        }
        afterBoardEdit(true);
    }

    private void loadPieceEditor() {
        PieceRef ref = pieceList.getSelectedValue();
        if (ref == null) {
            showCard(pieceCards, pieceCardPanel, "NONE");
            return;
        }
        switch (ref.kind()) {
            case UNIT -> unitEdit.load(draft.units().get(ref.index()));
            case LEADER -> leaderEdit.load(draft.leaders().get(ref.index()));
            case BAGGAGE -> baggageEdit.load(draft.baggage().get(ref.index()));
        }
        showCard(pieceCards, pieceCardPanel, ref.kind().name());
    }

    /** The hex section and piece list, from the draft. */
    private void refreshHex() {
        boolean was = refreshing;
        refreshing = true;
        try {
            ScenarioDef.TerrainPlacement p = draft.terrain().get(selectedHex);
            Double vp = draft.vpHexes().get(selectedHex);
            hexTitle.setText("<html><b>" + HexGrid.label(selectedHex) + "</b> — "
                    + EditorForms.terrainLabel(draft.terrainAt(selectedHex))
                    + (p != null && p.facing() != null
                            ? ", works facing " + HexGrid.directionName(p.facing()) : "")
                    + (vp == null ? "" : ", " + EventText.vp(vp) + " VP") + "</html>");
            overstackBox.setSelected(draft.overstackHexes().contains(selectedHex));
            fortifiedBox.setSelected(draft.fortifiedCityHexes().contains(selectedHex));
            for (int i = 0; i < exitBoxes.length; i++) {
                exitBoxes[i].setText("Exit hex: " + sideName(i));
                exitBoxes[i].setEnabled(i < draft.sides().size());
                exitBoxes[i].setSelected(i < draft.sides().size() && draft.exitHexes()
                        .contains(new ScenarioDef.ExitHex(draft.sides().get(i), selectedHex)));
            }
            PieceRef keep = pieceList.getSelectedValue();
            pieceModel.clear();
            for (int i = 0; i < draft.units().size(); i++) {
                if (draft.units().get(i).hex().equals(selectedHex)) {
                    pieceModel.addElement(new PieceRef(PieceKind.UNIT, i));
                }
            }
            for (int i = 0; i < draft.leaders().size(); i++) {
                if (draft.leaders().get(i).hex().equals(selectedHex)) {
                    pieceModel.addElement(new PieceRef(PieceKind.LEADER, i));
                }
            }
            for (int i = 0; i < draft.baggage().size(); i++) {
                if (draft.baggage().get(i).hex().equals(selectedHex)) {
                    pieceModel.addElement(new PieceRef(PieceKind.BAGGAGE, i));
                }
            }
            if (keep != null && pieceModel.contains(keep)) {
                pieceList.setSelectedValue(keep, true);
            } else if (!pieceModel.isEmpty()) {
                pieceList.setSelectedIndex(0);
            }
        } finally {
            refreshing = was;
        }
        loadPieceEditor();
    }

    // ------------------------------------------------------------- scenario tab

    private void onText(JTextField field, Runnable action) {
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { run(); }
            @Override public void removeUpdate(DocumentEvent e) { run(); }
            @Override public void changedUpdate(DocumentEvent e) { run(); }
            private void run() { if (!refreshing) action.run(); }
        });
    }

    private void onText(JTextArea field, Runnable action) {
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { run(); }
            @Override public void removeUpdate(DocumentEvent e) { run(); }
            @Override public void changedUpdate(DocumentEvent e) { run(); }
            private void run() { if (!refreshing) action.run(); }
        });
    }

    private JPanel scenarioTab() {
        titleField.setToolTipText("One token: underscores, no spaces");
        dateField.setToolTipText("yyyy-MM-dd, or blank");
        backgroundArea.setLineWrap(true);
        backgroundArea.setWrapStyleWord(true);
        onText(titleField, () -> {
            draft.setName(titleField.getText().strip());
            afterFieldEdit();
        });
        onText(subtitleField, () -> {
            String text = subtitleField.getText().strip();
            draft.setSubtitle(text.isEmpty() ? null : text);
            afterFieldEdit();
        });
        onText(dateField, () -> {
            String text = dateField.getText().strip();
            if (text.isEmpty()) {
                fieldErrors.remove("date");
                draft.setDate(null);
            } else {
                try {
                    draft.setDate(LocalDate.parse(text));
                    fieldErrors.remove("date");
                } catch (DateTimeParseException e) {
                    fieldErrors.put("date", "date '" + text
                            + "' is not a yyyy-MM-dd date");
                }
            }
            afterFieldEdit();
        });
        onText(backgroundArea, () -> {
            String text = backgroundArea.getText().strip();
            draft.setBackground(text.isEmpty() ? null : text);
            afterFieldEdit();
        });
        turnsSpinner.addChangeListener(e -> {
            if (refreshing) return;
            draft.setTurns(EditorForms.intValue(turnsSpinner));
            afterFieldEdit();
        });
        firstSideCombo.addActionListener(e -> {
            if (refreshing || firstSideCombo.getSelectedItem() == null) return;
            draft.setFirstSide((Side) firstSideCombo.getSelectedItem());
            afterFieldEdit();
        });
        provisionalBox.addActionListener(e -> {
            if (refreshing) return;
            draft.setProvisional(provisionalBox.isSelected());
            afterFieldEdit();
        });
        hillCombo.addActionListener(e -> {
            if (refreshing || hillCombo.getSelectedItem() == null) return;
            draft.setHillEffects((ScenarioDef.HillEffects) hillCombo.getSelectedItem());
            afterFieldEdit();
        });
        for (int i = 0; i < baseCapSpinners.length; i++) {
            int index = i;
            baseCapSpinners[i].addChangeListener(e -> {
                if (refreshing || index >= draft.sides().size()) return;
                draft.baseCap().put(draft.sides().get(index),
                        EditorForms.intValue(baseCapSpinners[index]));
                afterFieldEdit();
            });
            sideNameFields[i].setToolTipText("One token: underscores, no spaces. "
                    + "Renaming carries every reference with it.");
        }

        capScheduleList.setVisibleRowCount(4);
        capScheduleList.addListSelectionListener(e -> {
            int i = capScheduleList.getSelectedIndex();
            if (e.getValueIsAdjusting() || refreshing || i < 0
                    || i >= draft.capSchedule().size()) return;
            ScenarioDef.CapSchedule entry = draft.capSchedule().get(i);
            capSideCombo.setSelectedItem(entry.side());
            capFromSpinner.setValue(entry.fromTurn());
            capValueSpinner.setValue(entry.baseCap());
        });

        EditorForms.Form sides = new EditorForms.Form()
                .add("First-listed side", sideNameFields[0])
                .add("Its base CAP", baseCapSpinners[0])
                .add("Second-listed side", sideNameFields[1])
                .add("Its base CAP", baseCapSpinners[1])
                .addWide(buttons(button("Apply side names", this::applySideNames)));
        return column(
                EditorForms.section("Battle", new EditorForms.Form()
                        .add("Title (token)", titleField)
                        .add("Subtitle", subtitleField)
                        .add("Date", dateField)
                        .add("Turns", turnsSpinner)
                        .add("Acts first", firstSideCombo)
                        .add("Hills", hillCombo)
                        .add("", provisionalBox).panel),
                EditorForms.section("Background (blank line between paragraphs)",
                        new JScrollPane(backgroundArea)),
                EditorForms.section("Sides", sides.panel),
                EditorForms.section("CAP schedule", column(
                        note("From a turn on, a side's scheduled base CAP changes "
                                + "(reinforcements, a commander arriving). Leader-loss "
                                + "reductions still apply on top."),
                        new JScrollPane(capScheduleList),
                        new EditorForms.Form().add("Side", capSideCombo)
                                .add("From turn", capFromSpinner)
                                .add("Base CAP", capValueSpinner).panel,
                        buttons(button("Add", () -> editCapSchedule(true)),
                                button("Update", () -> editCapSchedule(false)),
                                button("Remove", this::removeCapSchedule)))));
    }

    private void editCapSchedule(boolean add) {
        ScenarioDef.CapSchedule entry = new ScenarioDef.CapSchedule(
                (Side) capSideCombo.getSelectedItem(),
                EditorForms.intValue(capFromSpinner),
                EditorForms.intValue(capValueSpinner));
        int i = capScheduleList.getSelectedIndex();
        if (add || i < 0 || i >= draft.capSchedule().size()) draft.capSchedule().add(entry);
        else draft.capSchedule().set(i, entry);
        refreshCapSchedule();
        afterFieldEdit();
    }

    private void removeCapSchedule() {
        int i = capScheduleList.getSelectedIndex();
        if (i >= 0 && i < draft.capSchedule().size()) draft.capSchedule().remove(i);
        refreshCapSchedule();
        afterFieldEdit();
    }

    private void refreshCapSchedule() {
        capScheduleModel.clear();
        draft.capSchedule().forEach(e -> capScheduleModel.addElement(e.side()
                + ": from turn " + e.fromTurn() + ", base CAP " + e.baseCap()));
    }

    private void applySideNames() {
        String error = renameSides(sideNameFields[0].getText().strip(),
                sideNameFields[1].getText().strip());
        if (error != null) {
            JOptionPane.showMessageDialog(this, error, "Side names",
                    JOptionPane.ERROR_MESSAGE);
            refreshScenarioFields();
        } else {
            refreshAll();
            setStatus("Sides renamed; every reference followed.");
        }
    }

    /**
     * Renames the two sides, carrying every reference in the draft with
     * them. Returns an error message, or null on success. A straight swap
     * works (through a temporary token).
     */
    String renameSides(String first, String second) {
        if (draft.sides().size() != 2) return "The draft does not have exactly two sides.";
        for (String name : List.of(first, second)) {
            if (name.isBlank() || name.indexOf('#') >= 0
                    || name.chars().anyMatch(Character::isWhitespace)) {
                return "'" + name + "' is not one token (no spaces or '#'; "
                        + "use underscores).";
            }
        }
        if (first.equals(second)) return "The two sides need different names.";
        Side oldFirst = draft.sides().get(0);
        Side oldSecond = draft.sides().get(1);
        if (first.equals(oldSecond.name()) && !first.equals(oldFirst.name())) {
            renameSide(oldFirst, new Side(uniqueSideToken()));
            oldFirst = draft.sides().get(0);
        }
        if (!second.equals(oldSecond.name())) renameSide(oldSecond, new Side(second));
        if (!first.equals(oldFirst.name())) renameSide(oldFirst, new Side(first));
        return null;
    }

    private String uniqueSideToken() {
        for (int i = 1; ; i++) {
            String token = "RENAMING_" + i;
            if (draft.sides().stream().noneMatch(s -> s.name().equals(token))) return token;
        }
    }

    /** One side's new name, in every directive that mentions a side. */
    private void renameSide(Side old, Side now) {
        java.util.function.Function<Side, Side> map = s -> s.equals(old) ? now : s;
        draft.sides().replaceAll(map::apply);
        draft.setFirstSide(map.apply(draft.firstSide()));
        Integer cap = draft.baseCap().remove(old);
        if (cap != null) draft.baseCap().put(now, cap);
        draft.capSchedule().replaceAll(e -> new ScenarioDef.CapSchedule(
                map.apply(e.side()), e.fromTurn(), e.baseCap()));
        draft.ssrAssignments().replaceAll(a -> new ScenarioDef.SsrAssignment(
                map.apply(a.side()), a.name(), a.active(), a.scopeTypes(),
                a.nationality(), a.scopeTerrains()));
        draft.leaders().replaceAll(l -> new ScenarioDef.LeaderSpec(map.apply(l.side()),
                l.name(), l.rating(), l.subordinateRating(), l.role(), l.nationality(),
                l.charismatic(), l.hex(), l.foreignLeaderExempt()));
        draft.units().replaceAll(u -> new ScenarioDef.UnitSpec(map.apply(u.side()),
                u.type(), u.mp(), u.vp(), u.nationality(), u.hex(), u.specific(), u.name()));
        draft.baggage().replaceAll(b -> new ScenarioDef.BaggageSpec(map.apply(b.side()),
                b.nationality(), b.vp(), b.hex()));
        draft.immobile().replaceAll(im -> new ScenarioDef.Immobility(map.apply(im.side()),
                im.type(), im.throughTurn()));
        draft.ignoreEntrenchment().replaceAll(r -> new ScenarioDef.IgnoreEntrenchment(
                map.apply(r.side()), r.nationality(), r.types()));
        draft.ambushAchieved().replaceAll(r -> new ScenarioDef.AmbushAchieved(
                map.apply(r.side()), r.types(), r.throughTurn()));
        draft.vpHexGroups().replaceAll(g -> new ScenarioDef.VpHexGroup(map.apply(g.side()),
                g.terrain(), g.per(), g.vp()));
        draft.exitHexes().replaceAll(e ->
                new ScenarioDef.ExitHex(map.apply(e.side()), e.hex()));
        draft.victoryGroups().replaceAll(g -> new ScenarioDef.VictoryGroup(
                map.apply(g.side()), g.all(), g.conditions().stream()
                        .map(c -> c instanceof ScenarioDef.VictoryCondition.EliminateAllUnits e
                                ? new ScenarioDef.VictoryCondition.EliminateAllUnits(
                                        map.apply(e.side()))
                                : c)
                        .toList()));
        if (draft.timeout() instanceof ScenarioDef.TimeoutOutcome.SideWins w) {
            draft.setTimeout(new ScenarioDef.TimeoutOutcome.SideWins(map.apply(w.side())));
        } else if (draft.timeout()
                instanceof ScenarioDef.TimeoutOutcome.SideWinsIfLeaderAlive w) {
            draft.setTimeout(new ScenarioDef.TimeoutOutcome.SideWinsIfLeaderAlive(
                    map.apply(w.side()), w.leaderName()));
        }
        // Plan lines name sides as text: carry the token too, or the
        // renamed side's plan would silently stop applying.
        List<String> plan = draft.planLines();
        for (int i = 0; i < plan.size(); i++) {
            String[] tokens = plan.get(i).split("\\s+");
            if (tokens.length >= 2 && tokens[0].equals("side")
                    && AiHints.normalize(tokens[1]).equals(AiHints.normalize(old.name()))) {
                tokens[1] = now.name();
                plan.set(i, String.join(" ", tokens));
            }
        }
    }

    // ------------------------------------------------------------- traits tab

    private JPanel traitsTab() {
        traitList.setVisibleRowCount(7);
        traitDescription.setEditable(false);
        traitDescription.setLineWrap(true);
        traitDescription.setWrapStyleWord(true);
        traitDescription.setOpaque(false);
        traitList.addListSelectionListener(e -> {
            int i = traitList.getSelectedIndex();
            if (e.getValueIsAdjusting() || refreshing || i < 0
                    || i >= draft.ssrAssignments().size()) return;
            ScenarioDef.SsrAssignment a = draft.ssrAssignments().get(i);
            traitSideCombo.setSelectedItem(a.side());
            traitCombo.setSelectedItem(a.name());
            traitActiveBox.setSelected(a.active());
            traitNationality.setSelectedItem(a.nationality() == null ? "" : a.nationality());
            traitNationality.getEditor().setItem(
                    a.nationality() == null ? "" : a.nationality());
            traitTypes.set(a.scopeTypes());
            traitTerrains.set(a.scopeTerrains());
            describeTrait();
        });
        traitCombo.addActionListener(e -> describeTrait());
        return column(EditorForms.section("Trait assignments", column(
                note("Era and army flavour is scenario data: assign a trait from "
                        + "the catalogue in data/charts/ssr.txt to a side, narrowed "
                        + "where needed. No types ticked keeps the trait's own scope; "
                        + "no terrains ticked keeps its own terrain condition; a "
                        + "blank nationality is every nationality of the side."),
                new JScrollPane(traitList),
                new EditorForms.Form().add("Side", traitSideCombo)
                        .add("Trait", traitCombo)
                        .add("", traitActiveBox)
                        .add("Nationality", traitNationality)
                        .add("Types", traitTypes.panel)
                        .add("Terrains", traitTerrains.panel).panel,
                traitDescription,
                buttons(button("Add", () -> editTrait(true)),
                        button("Update", () -> editTrait(false)),
                        button("Remove", this::removeTrait)))));
    }

    private void describeTrait() {
        String name = (String) traitCombo.getSelectedItem();
        if (name == null) {
            traitDescription.setText("");
            return;
        }
        List<ChartData.SsrDef> effects = data.charts().ssrEffects(name);
        if (effects.isEmpty()) {
            traitDescription.setText(name + " is not in data/charts/ssr.txt; "
                    + "validation will refuse it.");
            return;
        }
        List<String> lines = new ArrayList<>();
        effects.forEach(def -> lines.add(InfoText.ssrEffectSummary(def)));
        traitDescription.setText(InfoText.prettySsrName(name) + ": "
                + String.join("; ", lines) + ".");
    }

    private void editTrait(boolean add) {
        String nationality = EditorForms.comboText(traitNationality);
        ScenarioDef.SsrAssignment assignment = new ScenarioDef.SsrAssignment(
                (Side) traitSideCombo.getSelectedItem(),
                (String) traitCombo.getSelectedItem(), traitActiveBox.isSelected(),
                traitTypes.selected(), nationality.isEmpty() ? null : nationality,
                traitTerrains.selected());
        int i = traitList.getSelectedIndex();
        if (add || i < 0 || i >= draft.ssrAssignments().size()) {
            draft.ssrAssignments().add(assignment);
        } else {
            draft.ssrAssignments().set(i, assignment);
        }
        refreshTraits();
        afterFieldEdit();
    }

    private void removeTrait() {
        int i = traitList.getSelectedIndex();
        if (i >= 0 && i < draft.ssrAssignments().size()) draft.ssrAssignments().remove(i);
        refreshTraits();
        afterFieldEdit();
    }

    private void refreshTraits() {
        String keep = (String) traitCombo.getSelectedItem();
        Set<String> names = new TreeSet<>(data.charts().ssrDefs().keySet());
        draft.ssrAssignments().forEach(a -> names.add(a.name()));
        traitCombo.removeAllItems();
        names.forEach(traitCombo::addItem);
        if (keep != null && names.contains(keep)) traitCombo.setSelectedItem(keep);
        traitModel.clear();
        for (ScenarioDef.SsrAssignment a : draft.ssrAssignments()) {
            StringBuilder sb = new StringBuilder();
            sb.append(a.side()).append(": ").append(InfoText.prettySsrName(a.name()));
            if (!a.active()) sb.append(" (inactive)");
            if (a.nationality() != null) sb.append(", ").append(a.nationality());
            if (!a.scopeTypes().isEmpty()) {
                sb.append(", types ");
                List<String> codes = new ArrayList<>();
                EditorForms.UNIT_ORDER.stream().filter(a.scopeTypes()::contains)
                        .forEach(t -> codes.add(t.code()));
                sb.append(String.join(",", codes));
            }
            if (!a.scopeTerrains().isEmpty()) {
                List<String> terrains = new ArrayList<>();
                a.scopeTerrains().stream().sorted(Comparator.comparingInt(TerrainType::ordinal))
                        .forEach(t -> terrains.add(EditorForms.terrainLabel(t)));
                sb.append(", ").append(String.join(",", terrains));
            }
            traitModel.addElement(sb.toString());
        }
        describeTrait();
    }

    // ------------------------------------------------------------- victory tab

    private JPanel victoryTab() {
        victoryList.setVisibleRowCount(7);
        victoryList.addListSelectionListener(e -> {
            int i = victoryList.getSelectedIndex();
            if (e.getValueIsAdjusting() || refreshing || i < 0
                    || i >= victoryRows.size()) return;
            loadVictoryRow(victoryRows.get(i));
        });
        conditionCombo.addActionListener(e -> enableConditionFields());
        timeoutCombo.addActionListener(e -> {
            enableTimeoutFields();
            applyTimeout();
        });
        timeoutSideCombo.addActionListener(e -> applyTimeout());
        timeoutLeader.addActionListener(e -> applyTimeout());
        enableConditionFields();
        return column(
                EditorForms.section("Victory conditions", column(
                        note("One row per condition. \"Any one\" rows are separate "
                                + "ways to win; a side's \"all of these\" rows must "
                                + "hold together (a VP target and a leader alive, "
                                + "say). Victory is checked as the engine checks it; "
                                + "the timeout below decides an unfinished battle."),
                        new JScrollPane(victoryList),
                        new EditorForms.Form().add("Side", victorySideCombo)
                                .add("Grouping", victoryGroupCombo)
                                .add("Condition", conditionCombo)
                                .add("VP / count", conditionValue)
                                .add("Target side", conditionSideCombo)
                                .add("Leader", conditionLeader)
                                .add("Hex", conditionHex)
                                .add("Including type", conditionType).panel,
                        buttons(button("Add", () -> editVictory(true)),
                                button("Update", () -> editVictory(false)),
                                button("Remove", this::removeVictory),
                                button("Use selected hex", () ->
                                        conditionHex.setText(HexGrid.label(selectedHex)))))),
                EditorForms.section("At the turn limit", new EditorForms.Form()
                        .add("Outcome", timeoutCombo)
                        .add("Side", timeoutSideCombo)
                        .add("Leader", timeoutLeader).panel));
    }

    private void enableConditionFields() {
        int kind = conditionCombo.getSelectedIndex();
        conditionValue.setEnabled(kind == 0 || kind == 5);
        conditionSideCombo.setEnabled(kind == 1);
        conditionLeader.setEnabled(kind == 2 || kind == 3);
        conditionHex.setEnabled(kind == 4);
        conditionType.setEnabled(kind == 5);
    }

    private void enableTimeoutFields() {
        int kind = timeoutCombo.getSelectedIndex();
        timeoutSideCombo.setEnabled(kind >= 2);
        timeoutLeader.setEnabled(kind == 3);
    }

    private void loadVictoryRow(VictoryRow row) {
        victorySideCombo.setSelectedItem(row.side());
        victoryGroupCombo.setSelectedIndex(row.all() ? 1 : 0);
        ScenarioDef.VictoryCondition c = row.condition();
        if (c instanceof ScenarioDef.VictoryCondition.VpAtLeast v) {
            conditionCombo.setSelectedIndex(0);
            conditionValue.setValue(v.vp());
        } else if (c instanceof ScenarioDef.VictoryCondition.EliminateAllUnits e) {
            conditionCombo.setSelectedIndex(1);
            conditionSideCombo.setSelectedItem(e.side());
        } else if (c instanceof ScenarioDef.VictoryCondition.EliminateLeader e) {
            conditionCombo.setSelectedIndex(2);
            setLeaderCombo(conditionLeader, e.leaderName());
        } else if (c instanceof ScenarioDef.VictoryCondition.LeaderAlive e) {
            conditionCombo.setSelectedIndex(3);
            setLeaderCombo(conditionLeader, e.leaderName());
        } else if (c instanceof ScenarioDef.VictoryCondition.HoldHex e) {
            conditionCombo.setSelectedIndex(4);
            conditionHex.setText(HexGrid.label(e.hex()));
        } else if (c instanceof ScenarioDef.VictoryCondition.EscapedAtLeast e) {
            conditionCombo.setSelectedIndex(5);
            conditionValue.setValue((double) e.count());
            conditionType.setSelectedItem(
                    e.includingType() == null ? "" : e.includingType().code());
        }
        enableConditionFields();
    }

    private static void setLeaderCombo(JComboBox<String> combo, String name) {
        combo.setSelectedItem(name);
        combo.getEditor().setItem(name);
    }

    /** The condition the form describes, or null with the reason shown. */
    private ScenarioDef.VictoryCondition readCondition() {
        String leader = EditorForms.comboText(conditionLeader);
        return switch (conditionCombo.getSelectedIndex()) {
            case 0 -> new ScenarioDef.VictoryCondition.VpAtLeast(
                    EditorForms.doubleValue(conditionValue));
            case 1 -> new ScenarioDef.VictoryCondition.EliminateAllUnits(
                    (Side) conditionSideCombo.getSelectedItem());
            case 2 -> new ScenarioDef.VictoryCondition.EliminateLeader(leader);
            case 3 -> new ScenarioDef.VictoryCondition.LeaderAlive(leader);
            case 4 -> {
                Hex hex;
                try {
                    hex = HexGrid.parse(conditionHex.getText().strip().toUpperCase());
                } catch (RuntimeException e) {
                    JOptionPane.showMessageDialog(this,
                            "'" + conditionHex.getText() + "' is not a hex on the board "
                                    + "(A1-M9, without M2/M4/M6/M8).",
                            "Hold hex", JOptionPane.ERROR_MESSAGE);
                    yield null;
                }
                yield new ScenarioDef.VictoryCondition.HoldHex(hex);
            }
            default -> {
                String type = (String) conditionType.getSelectedItem();
                yield new ScenarioDef.VictoryCondition.EscapedAtLeast(
                        (int) Math.round(EditorForms.doubleValue(conditionValue)),
                        type == null || type.isEmpty() ? null : UnitType.fromCode(type));
            }
        };
    }

    private void editVictory(boolean add) {
        ScenarioDef.VictoryCondition condition = readCondition();
        if (condition == null) return;
        VictoryRow row = new VictoryRow((Side) victorySideCombo.getSelectedItem(),
                victoryGroupCombo.getSelectedIndex() == 1, condition);
        int i = victoryList.getSelectedIndex();
        if (add || i < 0 || i >= victoryRows.size()) victoryRows.add(row);
        else victoryRows.set(i, row);
        writeVictoryRows();
        refreshVictory();
        afterFieldEdit();
    }

    private void removeVictory() {
        int i = victoryList.getSelectedIndex();
        if (i >= 0 && i < victoryRows.size()) victoryRows.remove(i);
        writeVictoryRows();
        refreshVictory();
        afterFieldEdit();
    }

    /**
     * Rows back into groups: one OR group per "any one" row (the same win
     * routes as a multi-condition OR group, and what the file format
     * writes), one conjunction per side.
     */
    private void writeVictoryRows() {
        draft.victoryGroups().clear();
        for (VictoryRow row : victoryRows) {
            if (!row.all()) {
                draft.victoryGroups().add(new ScenarioDef.VictoryGroup(
                        row.side(), false, List.of(row.condition())));
            }
        }
        for (Side side : draft.sides()) {
            List<ScenarioDef.VictoryCondition> all = victoryRows.stream()
                    .filter(r -> r.all() && r.side().equals(side))
                    .map(VictoryRow::condition).toList();
            if (!all.isEmpty()) {
                draft.victoryGroups().add(new ScenarioDef.VictoryGroup(side, true, all));
            }
        }
        // A conjunction for a side the draft no longer declares is kept,
        // for validation to name rather than the editor to drop.
        victoryRows.stream().filter(r -> r.all() && !draft.sides().contains(r.side()))
                .map(VictoryRow::side).distinct().forEach(side -> draft.victoryGroups().add(
                        new ScenarioDef.VictoryGroup(side, true, victoryRows.stream()
                                .filter(r -> r.all() && r.side().equals(side))
                                .map(VictoryRow::condition).toList())));
    }

    static String conditionLabel(ScenarioDef.VictoryCondition c) {
        if (c instanceof ScenarioDef.VictoryCondition.VpAtLeast v) {
            return "at least " + EventText.vp(v.vp()) + " VP";
        }
        if (c instanceof ScenarioDef.VictoryCondition.EliminateAllUnits e) {
            return "eliminate all " + e.side() + " units";
        }
        if (c instanceof ScenarioDef.VictoryCondition.EliminateLeader e) {
            return "eliminate " + e.leaderName().replace('_', ' ');
        }
        if (c instanceof ScenarioDef.VictoryCondition.LeaderAlive e) {
            return e.leaderName().replace('_', ' ') + " alive";
        }
        if (c instanceof ScenarioDef.VictoryCondition.HoldHex e) {
            return "hold " + HexGrid.label(e.hex());
        }
        if (c instanceof ScenarioDef.VictoryCondition.EscapedAtLeast e) {
            return "at least " + e.count() + " unit(s) escaped"
                    + (e.includingType() == null ? ""
                            : ", including a " + e.includingType().code());
        }
        return String.valueOf(c);
    }

    private void refreshVictory() {
        victoryRows = new ArrayList<>();
        for (ScenarioDef.VictoryGroup group : draft.victoryGroups()) {
            group.conditions().forEach(c ->
                    victoryRows.add(new VictoryRow(group.side(), group.all(), c)));
        }
        victoryModel.clear();
        victoryRows.forEach(row -> victoryModel.addElement(row.side()
                + (row.all() ? " (all together): " : ": ")
                + conditionLabel(row.condition())));
        boolean was = refreshing;
        refreshing = true;
        try {
            ScenarioDef.TimeoutOutcome t = draft.timeout();
            if (t instanceof ScenarioDef.TimeoutOutcome.Draw) {
                timeoutCombo.setSelectedIndex(1);
            } else if (t instanceof ScenarioDef.TimeoutOutcome.SideWins w) {
                timeoutCombo.setSelectedIndex(2);
                timeoutSideCombo.setSelectedItem(w.side());
            } else if (t instanceof ScenarioDef.TimeoutOutcome.SideWinsIfLeaderAlive w) {
                timeoutCombo.setSelectedIndex(3);
                timeoutSideCombo.setSelectedItem(w.side());
                setLeaderCombo(timeoutLeader, w.leaderName());
            } else {
                timeoutCombo.setSelectedIndex(0);
            }
        } finally {
            refreshing = was;
        }
        enableTimeoutFields();
    }

    private void applyTimeout() {
        if (refreshing) return;
        Side side = (Side) timeoutSideCombo.getSelectedItem();
        draft.setTimeout(switch (timeoutCombo.getSelectedIndex()) {
            case 1 -> new ScenarioDef.TimeoutOutcome.Draw();
            case 2 -> new ScenarioDef.TimeoutOutcome.SideWins(side);
            case 3 -> new ScenarioDef.TimeoutOutcome.SideWinsIfLeaderAlive(
                    side, EditorForms.comboText(timeoutLeader));
            default -> new ScenarioDef.TimeoutOutcome.BothLose();
        });
        afterFieldEdit();
    }

    // ------------------------------------------------------------- special rules

    private static final String[] DIRECTIVE_HELP = {
            "Units of this side and type may not move through the given turn "
                    + "(a wing that has not arrived, guns already laid).",
            "Matching units ignore Entrenchment effects. No types ticked is "
                    + "every type; a blank nationality is every nationality.",
            "Ambush attempts by matching units succeed automatically through "
                    + "the given turn. No types ticked is every eligible type.",
            "This leader may move at most this many hexes per Leader Move.",
            "VP for holding hexes of a terrain: every full \"per\" hexes "
                    + "occupied by the side score the VP, lost when vacated.",
            "This scenario's override of a terrain's stop-movement and "
                    + "line-of-sight chart values; combat, morale and stacking "
                    + "are never overridden. At least one must be set.",
    };

    private JPanel specialTab() {
        directiveList.setVisibleRowCount(6);
        directiveHelp.setEditable(false);
        directiveHelp.setLineWrap(true);
        directiveHelp.setWrapStyleWord(true);
        directiveHelp.setOpaque(false);
        impassableChecks.onChange(() -> {
            if (refreshing) return;
            draft.impassableTerrain().clear();
            draft.impassableTerrain().addAll(impassableChecks.selected());
            afterFieldEdit();
        });
        directiveCombo.addActionListener(e -> refreshDirectives());
        directiveList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && !refreshing) loadDirective();
        });
        return column(
                EditorForms.section("On the board", note(
                        "Overstack, fortified-city and exit hexes are ticked on "
                                + "the selected hex in the Board tab.")),
                EditorForms.section("Impassable terrain", impassableChecks.panel),
                EditorForms.section("Scenario directives", column(
                        new EditorForms.Form().add("Directive", directiveCombo).panel,
                        directiveHelp,
                        new JScrollPane(directiveList),
                        new EditorForms.Form().add("Side", directiveSideCombo)
                                .add("Type", directiveTypeCombo)
                                .add("Types", directiveTypes.panel)
                                .add("Nationality", directiveNationality)
                                .add("Terrain", directiveTerrainCombo)
                                .add("Turn / per / limit", directiveNumber)
                                .add("VP", directiveVp)
                                .add("Leader", directiveLeader)
                                .add("Stops movement", directiveStop)
                                .add("Blocks line of sight", directiveLos).panel,
                        buttons(button("Add", () -> editDirective(true)),
                                button("Update", () -> editDirective(false)),
                                button("Remove", this::removeDirective)))));
    }

    private void enableDirectiveFields() {
        int kind = directiveCombo.getSelectedIndex();
        directiveHelp.setText(DIRECTIVE_HELP[kind]);
        directiveSideCombo.setEnabled(kind != 3 && kind != 5);
        directiveTypeCombo.setEnabled(kind == 0);
        directiveTypes.setEnabled(kind == 1 || kind == 2);
        directiveNationality.setEnabled(kind == 1);
        directiveTerrainCombo.setEnabled(kind == 4 || kind == 5);
        directiveNumber.setEnabled(kind != 5);
        directiveVp.setEnabled(kind == 4);
        directiveLeader.setEnabled(kind == 3);
        directiveStop.setEnabled(kind == 5);
        directiveLos.setEnabled(kind == 5);
    }

    private void refreshDirectives() {
        enableDirectiveFields();
        directiveKeys = new ArrayList<>();
        directiveModel.clear();
        switch (directiveCombo.getSelectedIndex()) {
            case 0 -> {
                for (int i = 0; i < draft.immobile().size(); i++) {
                    ScenarioDef.Immobility im = draft.immobile().get(i);
                    directiveKeys.add(i);
                    directiveModel.addElement(im.side() + " " + im.type().code()
                            + " immobile through turn " + im.throughTurn());
                }
            }
            case 1 -> {
                for (int i = 0; i < draft.ignoreEntrenchment().size(); i++) {
                    ScenarioDef.IgnoreEntrenchment r = draft.ignoreEntrenchment().get(i);
                    directiveKeys.add(i);
                    directiveModel.addElement(r.side() + " ignores entrenchment"
                            + scopeSuffix(r.nationality(), r.types()));
                }
            }
            case 2 -> {
                for (int i = 0; i < draft.ambushAchieved().size(); i++) {
                    ScenarioDef.AmbushAchieved r = draft.ambushAchieved().get(i);
                    directiveKeys.add(i);
                    directiveModel.addElement(r.side() + " ambush achieved through turn "
                            + r.throughTurn() + scopeSuffix(null, r.types()));
                }
            }
            case 3 -> draft.leaderMoveLimits().entrySet().stream()
                    .sorted(Map.Entry.comparingByKey()).forEach(e -> {
                        directiveKeys.add(e.getKey());
                        directiveModel.addElement(e.getKey().replace('_', ' ')
                                + " moves at most " + e.getValue() + " hex(es)");
                    });
            case 4 -> {
                for (int i = 0; i < draft.vpHexGroups().size(); i++) {
                    ScenarioDef.VpHexGroup g = draft.vpHexGroups().get(i);
                    directiveKeys.add(i);
                    directiveModel.addElement(g.side() + ": " + EventText.vp(g.vp())
                            + " VP per " + g.per() + " "
                            + EditorForms.terrainLabel(g.terrain()) + " hexes held");
                }
            }
            default -> {
                for (TerrainType t : TerrainType.values()) {
                    ScenarioDef.TerrainEffectOverride o =
                            draft.terrainEffectOverrides().get(t);
                    if (o == null) continue;
                    directiveKeys.add(t);
                    directiveModel.addElement(EditorForms.terrainLabel(t)
                            + (o.stop() == null ? "" : ", stops movement " + yesNo(o.stop()))
                            + (o.blocksLos() == null ? ""
                                    : ", blocks line of sight " + yesNo(o.blocksLos())));
                }
            }
        }
    }

    private static String yesNo(boolean value) { return value ? "yes" : "no"; }

    private static String scopeSuffix(String nationality, Set<UnitType> types) {
        StringBuilder sb = new StringBuilder();
        if (nationality != null) sb.append(", ").append(nationality);
        if (!types.isEmpty()) {
            List<String> codes = new ArrayList<>();
            EditorForms.UNIT_ORDER.stream().filter(types::contains)
                    .forEach(t -> codes.add(t.code()));
            sb.append(", types ").append(String.join(",", codes));
        }
        return sb.toString();
    }

    private void loadDirective() {
        int i = directiveList.getSelectedIndex();
        if (i < 0 || i >= directiveKeys.size()) return;
        Object key = directiveKeys.get(i);
        switch (directiveCombo.getSelectedIndex()) {
            case 0 -> {
                ScenarioDef.Immobility im = draft.immobile().get((Integer) key);
                directiveSideCombo.setSelectedItem(im.side());
                directiveTypeCombo.setSelectedItem(im.type());
                directiveNumber.setValue(im.throughTurn());
            }
            case 1 -> {
                ScenarioDef.IgnoreEntrenchment r =
                        draft.ignoreEntrenchment().get((Integer) key);
                directiveSideCombo.setSelectedItem(r.side());
                directiveTypes.set(r.types());
                directiveNationality.setSelectedItem(
                        r.nationality() == null ? "" : r.nationality());
                directiveNationality.getEditor().setItem(
                        r.nationality() == null ? "" : r.nationality());
            }
            case 2 -> {
                ScenarioDef.AmbushAchieved r = draft.ambushAchieved().get((Integer) key);
                directiveSideCombo.setSelectedItem(r.side());
                directiveTypes.set(r.types());
                directiveNumber.setValue(r.throughTurn());
            }
            case 3 -> {
                setLeaderCombo(directiveLeader, (String) key);
                directiveNumber.setValue(draft.leaderMoveLimits().get(key));
            }
            case 4 -> {
                ScenarioDef.VpHexGroup g = draft.vpHexGroups().get((Integer) key);
                directiveSideCombo.setSelectedItem(g.side());
                directiveTerrainCombo.setSelectedItem(g.terrain());
                directiveNumber.setValue(g.per());
                directiveVp.setValue(g.vp());
            }
            default -> {
                TerrainType t = (TerrainType) key;
                ScenarioDef.TerrainEffectOverride o = draft.terrainEffectOverrides().get(t);
                directiveTerrainCombo.setSelectedItem(t);
                directiveStop.setSelectedIndex(
                        o.stop() == null ? 0 : o.stop() ? 1 : 2);
                directiveLos.setSelectedIndex(
                        o.blocksLos() == null ? 0 : o.blocksLos() ? 1 : 2);
            }
        }
    }

    private void editDirective(boolean add) {
        int i = directiveList.getSelectedIndex();
        Object key = !add && i >= 0 && i < directiveKeys.size() ? directiveKeys.get(i) : null;
        Side side = (Side) directiveSideCombo.getSelectedItem();
        int number = EditorForms.intValue(directiveNumber);
        switch (directiveCombo.getSelectedIndex()) {
            case 0 -> {
                ScenarioDef.Immobility value = new ScenarioDef.Immobility(side,
                        (UnitType) directiveTypeCombo.getSelectedItem(), number);
                if (key == null) draft.immobile().add(value);
                else draft.immobile().set((Integer) key, value);
            }
            case 1 -> {
                String nationality = EditorForms.comboText(directiveNationality);
                ScenarioDef.IgnoreEntrenchment value = new ScenarioDef.IgnoreEntrenchment(
                        side, nationality.isEmpty() ? null : nationality,
                        directiveTypes.selected());
                if (key == null) draft.ignoreEntrenchment().add(value);
                else draft.ignoreEntrenchment().set((Integer) key, value);
            }
            case 2 -> {
                ScenarioDef.AmbushAchieved value = new ScenarioDef.AmbushAchieved(
                        side, directiveTypes.selected(), number);
                if (key == null) draft.ambushAchieved().add(value);
                else draft.ambushAchieved().set((Integer) key, value);
            }
            case 3 -> {
                if (key != null) draft.leaderMoveLimits().remove(key);
                draft.leaderMoveLimits().put(EditorForms.comboText(directiveLeader), number);
            }
            case 4 -> {
                ScenarioDef.VpHexGroup value = new ScenarioDef.VpHexGroup(side,
                        (TerrainType) directiveTerrainCombo.getSelectedItem(), number,
                        EditorForms.doubleValue(directiveVp));
                if (key == null) draft.vpHexGroups().add(value);
                else draft.vpHexGroups().set((Integer) key, value);
            }
            default -> {
                if (key != null) draft.terrainEffectOverrides().remove(key);
                draft.terrainEffectOverrides().put(
                        (TerrainType) directiveTerrainCombo.getSelectedItem(),
                        new ScenarioDef.TerrainEffectOverride(
                                triState(directiveStop), triState(directiveLos)));
            }
        }
        refreshDirectives();
        afterFieldEdit();
    }

    private static Boolean triState(JComboBox<String> combo) {
        return switch (combo.getSelectedIndex()) {
            case 1 -> Boolean.TRUE;
            case 2 -> Boolean.FALSE;
            default -> null;
        };
    }

    private void removeDirective() {
        int i = directiveList.getSelectedIndex();
        if (i < 0 || i >= directiveKeys.size()) return;
        Object key = directiveKeys.get(i);
        switch (directiveCombo.getSelectedIndex()) {
            case 0 -> draft.immobile().remove((int) (Integer) key);
            case 1 -> draft.ignoreEntrenchment().remove((int) (Integer) key);
            case 2 -> draft.ambushAchieved().remove((int) (Integer) key);
            case 3 -> draft.leaderMoveLimits().remove(key);
            case 4 -> draft.vpHexGroups().remove((int) (Integer) key);
            default -> draft.terrainEffectOverrides().remove(key);
        }
        refreshDirectives();
        afterFieldEdit();
    }

    // ------------------------------------------------------------- refresh

    void refreshAll() {
        refreshing = true;
        try {
            sideCombos.forEach(c -> EditorForms.setSides(c, draft.sides()));
            firstSideCombo.setSelectedItem(draft.firstSide());
            Set<String> nations = new TreeSet<>(NationFlags.nations());
            draft.units().forEach(u -> nations.add(u.nationality()));
            draft.leaders().forEach(l -> nations.add(l.nationality()));
            draft.baggage().forEach(b -> nations.add(b.nationality()));
            nations.remove("");
            nationalityCombos.forEach(c -> EditorForms.setNationalities(c, nations, false));
            optionalNationalityCombos.forEach(
                    c -> EditorForms.setNationalities(c, nations, true));
            String home = !draft.units().isEmpty() ? draft.units().get(0).nationality()
                    : !draft.leaders().isEmpty() ? draft.leaders().get(0).nationality() : "";
            for (JComboBox<String> combo : List.of(unitPalette.nationality,
                    leaderPalette.nationality, baggagePalette.nationality)) {
                if (EditorForms.comboText(combo).isEmpty() && !home.isEmpty()) {
                    combo.setSelectedItem(home);
                    combo.getEditor().setItem(home);
                }
            }
            refreshLeaderCombos();
            refreshScenarioFields();
            refreshCapSchedule();
            refreshTraits();
            refreshVictory();
            impassableChecks.set(draft.impassableTerrain());
            refreshDirectives();
        } finally {
            refreshing = false;
        }
        if (planEditor != null) planEditor.reload();
        refreshHex();
        board.repaint();
        refreshValidation();
    }

    private void refreshScenarioFields() {
        boolean was = refreshing;
        refreshing = true;
        try {
            titleField.setText(draft.name());
            subtitleField.setText(draft.subtitle() == null ? "" : draft.subtitle());
            dateField.setText(draft.date() == null ? "" : draft.date().toString());
            turnsSpinner.setValue(draft.turns());
            firstSideCombo.setSelectedItem(draft.firstSide());
            provisionalBox.setSelected(draft.provisional());
            hillCombo.setSelectedItem(draft.hillEffects());
            backgroundArea.setText(draft.background() == null ? "" : draft.background());
            backgroundArea.setCaretPosition(0);
            for (int i = 0; i < 2; i++) {
                boolean present = i < draft.sides().size();
                sideNameFields[i].setText(present ? draft.sides().get(i).name() : "");
                sideNameFields[i].setEnabled(present);
                baseCapSpinners[i].setEnabled(present);
                if (present) {
                    baseCapSpinners[i].setValue(
                            draft.baseCap().getOrDefault(draft.sides().get(i), 0));
                }
            }
        } finally {
            refreshing = was;
        }
    }

    private void refreshLeaderCombos() {
        List<String> names = draft.leaders().stream()
                .map(ScenarioDef.LeaderSpec::name).toList();
        for (JComboBox<String> combo : leaderCombos) {
            String current = EditorForms.comboText(combo);
            combo.removeAllItems();
            names.forEach(combo::addItem);
            combo.setSelectedItem(current);
            combo.getEditor().setItem(current);
        }
    }

    private void afterBoardEdit(boolean piecesChanged) {
        if (piecesChanged) refreshLeaderCombos();
        refreshHex();
        board.repaint();
        refreshValidation();
    }

    private void afterFieldEdit() {
        board.repaint();
        refreshValidation();
    }

    /** The live check: unparseable field text, then the draft's own report. */
    void refreshValidation() {
        DataLoader.ValidationReport report;
        try {
            report = draft.validate(data.charts());
        } catch (RuntimeException e) {
            report = new DataLoader.ValidationReport(
                    List.of("validation itself failed: " + e.getMessage()), List.of());
        }
        List<String> errors = new ArrayList<>(fieldErrors.values());
        errors.addAll(report.errors());
        lastValidation = new DataLoader.ValidationReport(
                List.copyOf(errors), report.warnings());
        validationModel.clear();
        errors.forEach(e -> validationModel.addElement("ERROR: " + e));
        report.warnings().forEach(w -> validationModel.addElement("Warning: " + w));
        if (validationModel.isEmpty()) {
            validationModel.addElement("No errors or warnings. The scenario is "
                    + "ready to save and play.");
        }
        validationTitle.setText("Validation — " + errors.size() + " error(s), "
                + report.warnings().size() + " warning(s)"
                + "   ·   " + draft.units().size() + " units, "
                + draft.leaders().size() + " leaders, "
                + draft.baggage().size() + " baggage, "
                + draft.terrain().size() + " terrain hexes");
        updateTitle();
    }

    @Override public void setStatus(String text) { status.setText(text); }
    void setTitleListener(Consumer<String> listener) { titleListener = listener; }

    void updateTitle() {
        titleListener.accept("Roundshot scenario editor — "
                + (draft.name() == null || draft.name().isBlank() ? "Untitled" : draft.name())
                + (file == null ? "" : "  [" + file.getFileName() + "]")
                + (isDirty() ? " *" : ""));
    }

    boolean isDirty() {
        return !fieldErrors.isEmpty() || !draft.toScenarioDef().equals(savedSnapshot);
    }

    Path file() { return file; }

    // ------------------------------------------------------------- files

    void newScenario() {
        if (!confirmDiscard("start a new scenario")) return;
        draft = ScenarioDraft.blank();
        file = null;
        savedSnapshot = draft.toScenarioDef();
        fieldErrors.clear();
        movePending = null;
        refreshAll();
        setStatus("New battle: two placeholder sides, a clear board. Name the "
                + "sides in the Scenario tab, paint, and place an Army Commander "
                + "and units for each side.");
    }

    void loadFile(Path path) throws IOException {
        ScenarioDraft loaded = ScenarioDraft.load(path);
        draft = loaded;
        file = path;
        savedSnapshot = draft.toScenarioDef();
        fieldErrors.clear();
        movePending = null;
        refreshAll();
        setStatus("Opened " + path.getFileName() + ". Comments and directive order "
                + "are not part of a scenario and will not survive a save.");
    }

    void openDialog() {
        if (!confirmDiscard("open another scenario")) return;
        JFileChooser chooser = scenarioChooser();
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try {
            loadFile(chooser.getSelectedFile().toPath());
        } catch (IOException | RuntimeException e) {
            JOptionPane.showMessageDialog(this,
                    "Could not open the scenario (the draft is untouched):\n"
                            + e.getMessage(), "Open", JOptionPane.ERROR_MESSAGE);
        }
    }

    private JFileChooser scenarioChooser() {
        Path dir = file != null && file.getParent() != null ? file.getParent()
                : dataDir.resolve("scenarios");
        JFileChooser chooser = new JFileChooser(dir.toFile());
        chooser.setFileFilter(new FileNameExtensionFilter(
                "Roundshot scenarios (*.scenario)", "scenario"));
        return chooser;
    }

    /** Writes the draft; semantic errors may be saved, unparseable text may not. */
    void saveTo(Path path) throws IOException {
        if (!fieldErrors.isEmpty()) {
            throw new IOException(String.join("; ", fieldErrors.values()));
        }
        draft.save(path);
        file = path;
        savedSnapshot = draft.toScenarioDef();
        refreshValidation();
    }

    boolean save(boolean saveAs) {
        refreshValidation();
        if (!fieldErrors.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Fix the field text first:\n" + String.join("\n", fieldErrors.values()),
                    "Save", JOptionPane.ERROR_MESSAGE);
            return false;
        }
        if (!lastValidation.errors().isEmpty()) {
            int answer = JOptionPane.showConfirmDialog(this,
                    "The scenario has " + lastValidation.errors().size()
                            + " validation error(s) (listed under the board). "
                            + "Save it as work in progress anyway?",
                    "Save", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (answer != JOptionPane.YES_OPTION) return false;
        }
        Path target = file;
        if (saveAs || target == null) {
            JFileChooser chooser = scenarioChooser();
            chooser.setSelectedFile(new java.io.File(
                    (draft.name() == null || draft.name().isBlank()
                            ? "untitled" : draft.name().toLowerCase()) + ".scenario"));
            if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return false;
            target = chooser.getSelectedFile().toPath();
            if (!target.getFileName().toString().endsWith(".scenario")) {
                target = target.resolveSibling(target.getFileName() + ".scenario");
            }
            if (java.nio.file.Files.exists(target) && !target.equals(file)) {
                int answer = JOptionPane.showConfirmDialog(this,
                        target.getFileName() + " already exists. Overwrite it?",
                        "Save", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
                if (answer != JOptionPane.YES_OPTION) return false;
            }
        }
        try {
            saveTo(target);
            setStatus("Saved " + target + ".");
            return true;
        } catch (IOException | RuntimeException e) {
            JOptionPane.showMessageDialog(this, "Could not save:\n" + e.getMessage(),
                    "Save", JOptionPane.ERROR_MESSAGE);
            return false;
        }
    }

    /** Unsaved-changes guard for New, Open and closing the window. */
    boolean confirmDiscard(String action) {
        if (!isDirty()) return true;
        int answer = JOptionPane.showOptionDialog(this,
                "The scenario has unsaved changes. Save them before you " + action + "?",
                "Unsaved changes", JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE, null,
                new String[]{"Save", "Discard", "Cancel"}, "Save");
        if (answer == 0) return save(false);
        return answer == 1;
    }

    // ------------------------------------------------------------- testing

    /** The draft as a playable scenario, or null with the errors pointed at. */
    ScenarioDef playable(String what) {
        refreshValidation();
        if (!lastValidation.errors().isEmpty()) {
            setStatus(what + " needs a scenario with no errors: "
                    + lastValidation.errors().size() + " listed under the board.");
            JOptionPane.showMessageDialog(this,
                    what + " needs a scenario with no validation errors.\n\n"
                            + String.join("\n", lastValidation.errors().stream()
                                    .limit(12).toList())
                            + (lastValidation.errors().size() > 12
                                    ? "\n… and " + (lastValidation.errors().size() - 12)
                                            + " more, listed under the board." : ""),
                    what, JOptionPane.ERROR_MESSAGE);
            return null;
        }
        return draft.toScenarioDef();
    }

    void testPlay(TestMode mode) {
        if (host == null) return;
        ScenarioDef scenario = playable("Test play");
        if (scenario == null) return;
        GameController.SideControl human = GameController.SideControl.HUMAN;
        GameController.SideControl ai = GameController.SideControl.AI_NORMAL;
        GameController.SideControl[] controls = switch (mode) {
            case HOTSEAT -> new GameController.SideControl[]{human, human};
            case FIRST_SIDE -> new GameController.SideControl[]{human, ai};
            case SECOND_SIDE -> new GameController.SideControl[]{ai, human};
            case SPECTATOR -> new GameController.SideControl[]{ai, ai};
        };
        setStatus("Test game started from the draft as it stands; the editor "
                + "keeps your unsaved work.");
        host.testPlay(scenario, controls);
    }

    /**
     * A first balance smell, not a measurement: Normal against itself at a
     * small budget, no hint files (an edited battle must not inherit the
     * hints of the scenario it was opened from), fixed seeds so two drafts
     * can be compared on the same dice.
     */
    String quickAiRun(ScenarioDef scenario, int games, long seedBase) {
        Side first = scenario.sides().get(0);
        Side second = scenario.sides().get(1);
        int firstWins = 0;
        int secondWins = 0;
        int neither = 0;
        double margin = 0;
        double turns = 0;
        long started = System.nanoTime();
        for (int i = 0; i < games; i++) {
            AiBench.GameResult result = AiBench.playGame(data, scenario, first,
                    AiBench.Kind.NORMAL, AiBench.Kind.NORMAL, seedBase + i, 60,
                    AiWeights.defaults(), AiWeights.defaults(),
                    AiHints.none(), AiHints.none(), false, false);
            if (result.outcome() > 0) firstWins++;
            else if (result.outcome() < 0) secondWins++;
            else neither++;
            margin += result.vpMargin();
            turns += result.turns();
        }
        return String.format(java.util.Locale.ROOT,
                "%s: %d AI-vs-AI games (Normal vs Normal, 60 ms budget, no hints, "
                        + "seeds %d-%d, %.1f s)%n"
                        + "%s won %d, %s won %d, draw/both lose %d.%n"
                        + "Mean VP margin for %s %+.2f, mean final turn %.1f of %d.%n%n"
                        + "A smell, not a balance measurement: %d games at a small "
                        + "budget, and the AI may play one side better than the other. "
                        + "Use ./run.sh ai-bench for numbers worth tuning on.",
                scenario.name(), games, seedBase, seedBase + games - 1,
                (System.nanoTime() - started) / 1e9,
                first, firstWins, second, secondWins, neither,
                first, margin / games, turns / games, scenario.turns(), games);
    }

    void quickAiRunDialog() {
        ScenarioDef scenario = playable("The AI-vs-AI run");
        if (scenario == null) return;
        setStatus("Running 10 AI-vs-AI games…");
        new SwingWorker<String, Void>() {
            @Override protected String doInBackground() {
                return quickAiRun(scenario, 10, 7000L);
            }
            @Override protected void done() {
                try {
                    String report = get();
                    setStatus(report.lines().skip(1).findFirst().orElse("AI run done."));
                    JOptionPane.showMessageDialog(EditorPanel.this, report,
                            "Quick AI-vs-AI run", JOptionPane.INFORMATION_MESSAGE);
                } catch (Exception e) {
                    setStatus("AI-vs-AI run failed.");
                    JOptionPane.showMessageDialog(EditorPanel.this,
                            "The AI-vs-AI run failed:\n"
                                    + (e.getCause() == null ? e.getMessage()
                                            : e.getCause().getMessage()),
                            "Quick AI-vs-AI run", JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    // ------------------------------------------------- smoke-test access

    EditorForms.UnitForm unitPaletteForm() { return unitPalette; }
    EditorForms.LeaderForm leaderPaletteForm() { return leaderPalette; }
    EditorForms.BaggageForm baggagePaletteForm() { return baggagePalette; }
    EditorForms.UnitForm unitEditForm() { return unitEdit; }
    JList<PieceRef> pieceList() { return pieceList; }
    JComboBox<TerrainType> terrainChoice() { return terrainChoice; }
    JComboBox<Integer> facingChoice() { return facingChoice; }
    JSpinner vpChoice() { return vpChoice; }
    JComboBox<String> eraseChoice() { return eraseChoice; }
    JTextField titleField() { return titleField; }
    JTextField dateField() { return dateField; }
    JComboBox<Side> traitSideCombo() { return traitSideCombo; }
    JComboBox<String> traitCombo() { return traitCombo; }
    JComboBox<String> traitNationality() { return traitNationality; }
    EditorForms.CheckSet<UnitType> traitTypes() { return traitTypes; }
    EditorForms.CheckSet<TerrainType> traitTerrains() { return traitTerrains; }
    JList<String> victoryList() { return victoryList; }
    JComboBox<String> directiveCombo() { return directiveCombo; }
    JList<String> directiveList() { return directiveList; }
    void addTraitFromForm() { editTrait(true); }
    void addDirectiveFromForm() { editDirective(true); }
    void addVictoryFromForm() { editVictory(true); }
    JComboBox<Side> victorySideCombo() { return victorySideCombo; }
    JComboBox<String> victoryGroupCombo() { return victoryGroupCombo; }
    JComboBox<String> conditionCombo() { return conditionCombo; }
    JTextField conditionHex() { return conditionHex; }
    JComboBox<Side> directiveSideCombo() { return directiveSideCombo; }
    JComboBox<UnitType> directiveTypeCombo() { return directiveTypeCombo; }
    JSpinner directiveNumber() { return directiveNumber; }
    PlanEditor planEditor() { return planEditor; }
    JCheckBox overstackBox() { return overstackBox; }
    JCheckBox[] exitBoxes() { return exitBoxes; }
}
