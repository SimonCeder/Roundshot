package com.roundshot.desktop;

import com.roundshot.core.ChartData;
import com.roundshot.core.ChartKind;
import com.roundshot.core.CombatKind;
import com.roundshot.core.OptionalRules;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.TerrainType;
import com.roundshot.core.UnitType;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Non-modal reference tables dialog: the three battle charts, the
 * Terrain Effects Chart, action CAP costs / unit data, and the SSR
 * definitions — every cell generated from the loaded chart data
 * ({@code data/charts/}), so the dialog cannot drift from the engine.
 * The current scenario's chart is shown first and marked. Reachable
 * from the Reference menu and the side-panel Tables button.
 */
final class TablesDialog {
    private TablesDialog() {}

    private static JDialog dialog;
    private static JPanel holder;
    private static String shownScenario;
    private static int shownTab;

    static void show(Window owner, GameController controller) {
        if (dialog == null) {
            dialog = new JDialog(owner, "Tables", JDialog.ModalityType.MODELESS);
            holder = new JPanel(new BorderLayout());
            dialog.setContentPane(holder);
            dialog.setSize(820, 600);
            dialog.setLocationRelativeTo(owner);
        }
        refresh(controller, true);
        dialog.setVisible(true);
        dialog.toFront();
    }

    /** Rebuilds only when the scenario changed (tables are otherwise static). */
    static void refreshIfShowing(GameController controller) {
        if (dialog != null && dialog.isShowing()
                && !(controller.scenario().name() + "|" + controller.optionalRules().encode())
                        .equals(shownScenario)) {
            refresh(controller, false);
        }
    }

    private static void refresh(GameController controller, boolean resetTab) {
        if (resetTab) shownTab = 0;
        holder.removeAll();
        JTabbedPane tabs = contentPanel(controller);
        tabs.setSelectedIndex(Math.min(shownTab, tabs.getTabCount() - 1));
        tabs.addChangeListener(e -> shownTab = tabs.getSelectedIndex());
        holder.add(tabs, BorderLayout.CENTER);
        shownScenario = controller.scenario().name() + "|" + controller.optionalRules().encode();
        dialog.setTitle("Tables — " + InfoText.chartName(controller.scenario().chart())
                + " chart (" + ScenarioCatalog.displayName(controller.scenario()) + ")");
        holder.revalidate();
        holder.repaint();
    }

    /** Dialog content as a plain tabbed pane (also rendered headlessly). */
    static JTabbedPane contentPanel(GameController controller) {
        ChartData charts = controller.charts();
        ScenarioDef scenario = controller.scenario();
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Battle charts", battleChartsTab(charts, scenario.chart()));
        tabs.addTab("Terrain", terrainTab(charts, scenario));
        tabs.addTab("Actions & units", actionsTab(charts));
        tabs.addTab("SSRs", ssrTab(charts, scenario));
        tabs.addTab("Optional rules", optionalRulesTab(controller.optionalRules()));
        tabs.setPreferredSize(new Dimension(800, 560));
        return tabs;
    }

    // ------------------------------------------------------------- tabs

    private static JScrollPane battleChartsTab(ChartData charts, ChartKind current) {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        List<ChartKind> order = new ArrayList<>();
        order.add(current);
        for (ChartKind chart : ChartKind.values()) if (chart != current) order.add(chart);
        for (ChartKind chart : order) {
            JLabel heading = new JLabel(InfoText.chartName(chart) + " Chart"
                    + (chart == current ? "  (this scenario)" : "")
                    + " — threshold / dice (blue = max 1 die, — = cannot)");
            heading.setFont(new Font("SansSerif", Font.BOLD, 13));
            heading.setAlignmentX(Component.LEFT_ALIGNMENT);
            panel.add(heading);
            String[] columns = {"Unit", "Fire R1", "Fire R2", "Fire R3",
                    "Close", "Charge", "Charge range", "Move"};
            DefaultTableModel model = new DefaultTableModel(columns, 0) {
                @Override public boolean isCellEditable(int row, int col) { return false; }
            };
            for (UnitType type : UnitType.values()) {
                List<Object> row = new ArrayList<>();
                row.add(type.code() + " " + InfoText.unitTypeName(type));
                for (CombatKind kind : new CombatKind[]{CombatKind.FIRE1, CombatKind.FIRE2,
                        CombatKind.FIRE3, CombatKind.CLOSE, CombatKind.CHARGE}) {
                    row.add(cellText(charts.battleCellOrNull(chart, type, kind)));
                }
                Integer chargeRange = charts.chargeRangeOrNull(chart, type);
                row.add(chargeRange == null ? "—" : String.valueOf(chargeRange));
                Integer move = charts.movementOrNull(type);
                row.add(move == null ? "?" : String.valueOf(move));
                model.addRow(row.toArray());
            }
            panel.add(table(model, new int[]{168, 84, 84, 84, 84, 84, 78, 52}));
        }
        JLabel note = new JLabel("<html><div style='width:560px'>Defensive Fire uses the Fire R1 column; Ambush uses Close;"
                + " Countercharge uses Charge. Dice shown are chart dice before MP/Elite/SSR"
                + " adjustments — the side panel shows a selected unit's actual dice.</div></html>");
        note.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(note);
        return scroll(panel);
    }

    private static String cellText(ChartData.BattleCell cell) {
        if (cell == null) return "—";
        if (cell.threshold() == null || cell.dice() == null) return "?";
        String text = "≥" + cell.threshold() + " · " + cell.dice() + "d";
        if (cell.maxDice() != null) text += " (blue, max " + cell.maxDice() + ")";
        return text;
    }

    private static JScrollPane terrainTab(ChartData charts, ScenarioDef scenario) {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        JLabel heading = new JLabel("Terrain Effects Chart");
        heading.setFont(new Font("SansSerif", Font.BOLD, 13));
        heading.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(heading);
        String[] columns = {"Terrain", "Stacking", "Stops move", "Blocks LOS",
                "Combat In", "Combat Out", "Morale bonus", "In this scenario"};
        DefaultTableModel model = new DefaultTableModel(columns, 0) {
            @Override public boolean isCellEditable(int row, int col) { return false; }
        };
        for (TerrainType terrain : TerrainType.values()) {
            ChartData.TerrainDef def = charts.hasTerrain(terrain)
                    ? charts.terrainDef(terrain) : null;
            ScenarioDef.TerrainEffectOverride override =
                    scenario.terrainEffectOverrides().get(terrain);
            long count = scenario.terrain().values().stream()
                    .filter(p -> p.type() == terrain).count();
            List<String> scenarioNotes = new ArrayList<>();
            if (terrain == TerrainType.CLEAR) scenarioNotes.add("all unlisted hexes");
            else if (count > 0) scenarioNotes.add(count + " hex(es)");
            if (override != null) {
                if (override.stop() != null) {
                    scenarioNotes.add(override.stop() ? "stops move (override)"
                            : "does not stop move (override)");
                }
                if (override.blocksLos() != null) {
                    scenarioNotes.add(override.blocksLos() ? "blocks LOS (override)"
                            : "does not block LOS (override)");
                }
            }
            if (scenario.impassableTerrain().contains(terrain)) {
                scenarioNotes.add("impassable: enter, never cross");
            }
            model.addRow(new Object[]{
                    EventText.terrainName(terrain),
                    def == null || def.stacking() == null ? "?" : def.stacking(),
                    def == null || def.stop() == null ? "?" : def.stop() ? "yes (red X)" : "no",
                    def == null || def.blocksLos() == null ? "?"
                            : def.blocksLos() ? "yes (black border)" : "no",
                    def == null || def.combatIn() == null ? "?" : InfoText.signed(def.combatIn()),
                    def == null || def.combatOut() == null ? "?" : InfoText.signed(def.combatOut()),
                    def == null || def.moraleBonus() == null ? "?"
                            : InfoText.signed(def.moraleBonus()),
                    String.join("; ", scenarioNotes)});
        }
        panel.add(table(model, new int[]{112, 70, 96, 122, 82, 88, 88, 170}));
        JLabel note = new JLabel("<html><div style='width:560px'>Combat In applies to R1/Close/Charge/Defensive dice into the hex;"
                + " at R2/R3 Combat Out of the firer hex is netted with Combat In of the target."
                + " Entrenchment effects apply only across its three works hexsides;"
                + " Hill effects apply hill-to-hill unless the scenario overrides."
                + " Defensive Fire gets no benefit from Entrenchment/Fort.</div></html>");
        note.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(note);
        return scroll(panel);
    }

    private static JScrollPane actionsTab(ChartData charts) {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        JLabel heading = new JLabel("Actions Table — CAP costs");
        heading.setFont(new Font("SansSerif", Font.BOLD, 13));
        heading.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(heading);
        String[] columns = {"Action", "CAP", "Per-type overrides"};
        DefaultTableModel model = new DefaultTableModel(columns, 0) {
            @Override public boolean isCellEditable(int row, int col) { return false; }
        };
        List<String> actionOrder = new ArrayList<>(List.of(
                "MOVE", "FIRE", "SKIRMISH", "CLOSE", "CHARGE", "RALLY",
                "LEADER_MOVE", "AMBUSH", "BAGGAGE_MOVE"));
        for (String action : charts.actionCaps().keySet()) {
            if (!actionOrder.contains(action)) actionOrder.add(action);
        }
        for (String action : actionOrder) {
            Integer cap = charts.actionCapOrNull(action);
            if (cap == null && !charts.actionCapOverrides().containsKey(action)) continue;
            List<String> overrides = new ArrayList<>();
            Map<UnitType, Integer> byType = charts.actionCapOverrides().get(action);
            if (byType != null) {
                byType.entrySet().stream()
                        .sorted(Map.Entry.comparingByKey())
                        .forEach(e -> overrides.add(e.getKey().code() + " " + e.getValue()));
            }
            model.addRow(new Object[]{actionName(action),
                    cap == null ? "?" : cap, String.join(", ", overrides)});
        }
        panel.add(table(model, new int[]{220, 80, 320}));
        JLabel note = new JLabel("<html><div style='width:560px'>Eligibility and exceptions (engine rules): Skirmish — SK/IR/HL/Horsemen;"
                + " Charge — HL/Horsemen; Close Combat — not Cannons; Ambush — inactive player,"
                + " SK/IR/NT/HL/HU, 0 CAP; Rally 0 CAP for a Charismatic leader;"
                + " SSR move-cost overrides (e.g. Rigid Artillery) replace the Move cost."
                + " Seize Initiative pays 1 stored CAP, not pool CAP.</div></html>");
        note.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(note);

        JLabel unitsHeading = new JLabel("Units — class, movement, charge ranges");
        unitsHeading.setFont(new Font("SansSerif", Font.BOLD, 13));
        unitsHeading.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(unitsHeading);
        String[] unitColumns = {"Unit", "Class", "Move",
                "Charge (Small)", "Charge (Battles)", "Charge (Grand)"};
        DefaultTableModel unitModel = new DefaultTableModel(unitColumns, 0) {
            @Override public boolean isCellEditable(int row, int col) { return false; }
        };
        for (UnitType type : UnitType.values()) {
            Integer move = charts.movementOrNull(type);
            unitModel.addRow(new Object[]{
                    type.code() + " " + InfoText.unitTypeName(type),
                    type.unitClass().toString().replace('_', ' '),
                    move == null ? "?" : move,
                    chargeText(charts, ChartKind.SMALL, type),
                    chargeText(charts, ChartKind.BATTLES, type),
                    chargeText(charts, ChartKind.GRAND, type)});
        }
        panel.add(table(unitModel, new int[]{220, 150, 80, 120, 130, 120}));
        return scroll(panel);
    }

    private static String chargeText(ChartData charts, ChartKind chart, UnitType type) {
        Integer range = charts.chargeRangeOrNull(chart, type);
        return range == null ? "—" : String.valueOf(range);
    }

    private static String actionName(String action) {
        return switch (action) {
            case "MOVE" -> "Move";
            case "FIRE" -> "Fire";
            case "SKIRMISH" -> "Skirmish (Move + Fire, either order)";
            case "CLOSE" -> "Close Combat";
            case "CHARGE" -> "Charge";
            case "RALLY" -> "Rally";
            case "LEADER_MOVE" -> "Move leader";
            case "AMBUSH" -> "Ambush (reaction)";
            case "BAGGAGE_MOVE" -> "Move baggage train";
            default -> action;
        };
    }

    private static JScrollPane ssrTab(ChartData charts, ScenarioDef scenario) {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        JLabel heading = new JLabel("Special Scenario Rules (definitions from chart data)");
        heading.setFont(new Font("SansSerif", Font.BOLD, 13));
        heading.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(heading);
        String[] columns = {"SSR", "Effect", "In this scenario"};
        DefaultTableModel model = new DefaultTableModel(columns, 0) {
            @Override public boolean isCellEditable(int row, int col) { return false; }
        };
        List<String> names = new ArrayList<>(charts.ssrDefs().keySet());
        names.sort(String::compareTo);
        for (String name : names) {
            List<String> effects = new ArrayList<>();
            for (ChartData.SsrDef def : charts.ssrEffects(name)) {
                effects.add(InfoText.ssrEffectSummary(def));
            }
            List<String> assignments = new ArrayList<>();
            for (ScenarioDef.SsrAssignment a : scenario.ssrAssignments()) {
                if (a.name().equals(name)) {
                    assignments.add(InfoText.sideName(a.side())
                            + InfoText.assignmentScopeText(a));
                }
            }
            model.addRow(new Object[]{InfoText.prettySsrName(name),
                    String.join("; ", effects) + ".",
                    assignments.isEmpty() ? "—" : String.join("; ", assignments)});
        }
        panel.add(table(model, new int[]{176, 392, 204}, 36));
        return scroll(panel);
    }

    private static JScrollPane optionalRulesTab(OptionalRules rules) {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        JLabel heading = new JLabel("Optional rules (chosen at scenario setup; "
                + "Formation/Facing not implemented)");
        heading.setFont(new Font("SansSerif", Font.BOLD, 13));
        heading.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(heading);
        String[] columns = {"Rule", "Effect", "In this game"};
        DefaultTableModel model = new DefaultTableModel(columns, 0) {
            @Override public boolean isCellEditable(int row, int col) { return false; }
        };
        String nat = rules.nationalityRules() ? "ON" : "off";
        model.addRow(new Object[]{"Nationality Rules", "Per-nation traits below (Player Aid).", nat});
        String[][] nationRows = {
            {"Austria: Horsemen Withdrawal", "Horsemen -1 on withdrawal die roll."},
            {"Bavaria/Britain/Spain: Bayonet Doctrine", "Infantry +1 die in Close Combat."},
            {"Britain/Russia: Tenacity", "Line Infantry destroyed: D6, on 1 remains at 1 MP."},
            {"France: Improved Bayonet Doctrine", "From 1693: Infantry +1 die Close, 2 CAP to initiate (3 CAP before)."},
            {"France: Limited Formation", "Infantry Column only (no Formation rules here); charging Horsemen -1 die."},
            {"Jacobite: Charismatic Leadership", "Leader stacked with Highlander: morale +2."},
            {"Jacobite: Highland Move", "4 CAP: all Highlanders may move 1 hex (hard limit)."},
            {"Jacobite: Highland Tactics vs Volley", "Volley Fire bonus lost against Highlanders."},
            {"Russia: Hussars Withdrawal", "Hussars -2 withdrawal; auto-retreat vs Infantry Close Combat."},
            {"Russia: Dragoon Fire", "Dragoons use Line Infantry row firing at R1-R2."},
            {"Spain: Limited Formation", "Infantry Column only (inert without Formation rules)."},
            {"Spain: Unwieldy Cavalry", "Charging Cavalry morale check; fail = 1 hit."},
            {"Sweden: Ga Pa", "+1 die Close Combat and Charges; Close costs 2 CAP."},
            {"Turkey: Horsemen Withdrawal", "Horsemen -2 on withdrawal die roll."},
            {"Turkey: Fierce Charge", "+1 die Close/Charges; 1 automatic hit when opponent passes induced morale check."},
        };
        for (String[] row : nationRows) model.addRow(new Object[]{row[0], row[1], nat});
        model.addRow(new Object[]{"Combat at R1",
                "Return fire at range 1; inactive chooses order; 2+ hits suppress, second fire +1 DRM.",
                rules.combatAtR1() ? "ON" : "off"});
        model.addRow(new Object[]{"Randomized Combat at R1",
                "D6 + nationality modifier decides R1 fire order (tie: inactive first).",
                rules.randomizedCombatAtR1() ? "ON" : "off"});
        model.addRow(new Object[]{"Retreat in R1 Fire Combat",
                "Natural 0 firing at range 1: retreat 1 hex (only first firer if both roll 0).",
                rules.retreatInR1Fire() ? "ON" : "off"});
        panel.add(table(model, new int[]{220, 420, 90}, 32));
        return scroll(panel);
    }

    // ------------------------------------------------------------- helpers

    /** A table with its header, sized to content inside the tab scroll pane. */
    private static JPanel table(DefaultTableModel model, int[] widths) {
        return table(model, widths, 20);
    }

    private static JPanel table(DefaultTableModel model, int[] widths, int rowHeight) {
        JTable table = new JTable(model);
        table.setFont(new Font("SansSerif", Font.PLAIN, 12));
        table.getTableHeader().setFont(new Font("SansSerif", Font.BOLD, 12));
        table.setRowHeight(rowHeight);
        DefaultTableCellRenderer wrap = new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object value,
                    boolean selected, boolean focus, int row, int col) {
                JLabel label = (JLabel) super.getTableCellRendererComponent(
                        t, value, selected, focus, row, col);
                label.setText("<html>" + InfoText.escapeHtml(String.valueOf(value)) + "</html>");
                label.setVerticalAlignment(JLabel.CENTER);
                return label;
            }
        };
        int total = 0;
        for (int i = 0; i < widths.length && i < table.getColumnCount(); i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
            table.getColumnModel().getColumn(i).setCellRenderer(wrap);
            total += widths[i];
        }
        int height = model.getRowCount() * rowHeight
                + table.getTableHeader().getPreferredSize().height;
        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.setAlignmentX(Component.LEFT_ALIGNMENT);
        wrapper.add(table.getTableHeader(), BorderLayout.NORTH);
        wrapper.add(table, BorderLayout.CENTER);
        wrapper.setPreferredSize(new Dimension(total, height));
        wrapper.setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
        return wrapper;
    }

    private static JScrollPane scroll(JPanel panel) {
        JScrollPane scroll = new JScrollPane(panel);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        return scroll;
    }
}
