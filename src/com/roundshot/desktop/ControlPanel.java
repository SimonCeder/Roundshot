package com.roundshot.desktop;

import com.roundshot.core.GameState;
import com.roundshot.core.Leader;
import com.roundshot.core.PendingDecision;
import com.roundshot.core.Side;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.util.List;

/**
 * Right-hand side panel: a fixed-layout, context-sensitive column that
 * never scrolls. Zones top to bottom, each with a reserved height that
 * does not depend on game state:
 *
 * <ol>
 *   <li>Header — scenario/turn/phase, a prominent scoreboard (each
 *       side's VP against its victory threshold, the initiative holder
 *       marked with a purple star, and CAP; the active side is a
 *       separate signal, highlighted with a "to act" marker and CAP
 *       pips; full status as tooltip), and
 *       New/Scenario/Tables/Save/Load buttons. Scenario info and
 *       tables live in their own non-modal dialogs, not in this panel.</li>
 *   <li>Prompt — what the game is waiting for (plus any rejection).</li>
 *   <li>Context info ({@link HexInfoPanel}) — the only flexible zone;
 *       it absorbs window-height changes and shows exactly one subject:
 *       armed preview, selected unit/leader/baggage, bare hex,
 *       game-over or nothing-selected summary.</li>
 *   <li>Order grid — reserved area where action-category buttons (or
 *       pending-decision options) appear and disappear; destinations are
 *       still chosen by clicking the map, never from a button list.</li>
 *   <li>Confirm / Cycle / Cancel — always visible in the same place,
 *       enabled only when meaningful.</li>
 *   <li>End Turn / Undo — likewise always visible in the same place.
 *       Whenever a human side meets every seize criterion the End Turn
 *       button itself is marked "Seize Initiative Possible" (live, as
 *       CAP is spent) and clicking it offers the attempt or a plain
 *       end of turn; there is no separate seize phase.</li>
 *   <li>AI strip — plan one-liner(s) and spectator pause/step/speed;
 *       reserved even in hotseat (disabled, labelled as hotseat) so
 *       starting a game against the AI does not shift the layout.</li>
 * </ol>
 *
 * Because every zone except the context area has a fixed height, no
 * button ever moves when the selection or phase changes, at any window
 * size. In short windows (panel below 900 px, e.g. 1280x800) the fixed
 * zones use compact heights and the order buttons shrink, so the
 * context area keeps ~220 px for its figure and text instead of
 * ~140 px; the heights depend only on window height, so the
 * fixed-place guarantee above still holds at every size. The panel runs the full window height; the event log is not
 * part of it and keeps its own bounded strip under the board only
 * (see Main), which is what gives the text zones room to show their
 * full content without clipping.
 */
final class ControlPanel extends JPanel {

    /** Which context the panel is presenting (for tests/diagnostics). */
    enum ContextState {
        NOTHING, UNIT, LEADER, BAGGAGE, HEX, CATEGORY, ARMED,
        PENDING, AI_TURN, GAME_OVER
    }

    static final int PANEL_WIDTH = 408;
    private static final int HEADER_HEIGHT = 156;
    private static final int PROMPT_HEIGHT = 72;
    /** Order zone at normal button size (4 rows); shrinks when tight. */
    private static final int ORDER_HEIGHT = 178;
    private static final int ORDER_BUTTON_NORMAL = 32;
    private static final int ORDER_BUTTON_MIN = 20;
    private static final int CONFIRM_HEIGHT = 36;
    private static final int END_HEIGHT = 38;
    private static final int AI_HEIGHT = 92;
    /** Height of all fixed zones together (context area excluded). */
    static final int FIXED_HEIGHT = HEADER_HEIGHT + PROMPT_HEIGHT + ORDER_HEIGHT
            + CONFIRM_HEIGHT + END_HEIGHT + AI_HEIGHT + 12;

    /*
     * Compact zone heights for short windows (panel below 900 px, e.g.
     * a 1280x800 window gives a 746 px panel). At the normal heights
     * the fixed zones take 584 px and the flexible context zone is
     * left with ~140 px, which shrinks the panel figure to ~39x70 px
     * and clips its text. The compact heights reclaim ~80 px for the
     * context zone (figure ~85x150 px at 800p) from slack that is
     * mostly empty at that size: scoreboard padding, prompt/AI-strip
     * whitespace, and order buttons shrinking first (the existing
     * dynamic-shrink mechanism, now with a taller context target).
     * Zone heights depend only on window height, never on game state,
     * so at any given window size no button moves when the selection
     * or phase changes, and the panel still never scrolls. Long
     * prompt / AI-plan text that no longer fits is in full as a
     * tooltip, as before.
     */
    private static final int COMPACT_BELOW = 900;
    private static final int HEADER_HEIGHT_COMPACT = 142;
    private static final int SCOREBOARD_HEIGHT = 88;
    private static final int SCOREBOARD_HEIGHT_COMPACT = 74;
    private static final int PROMPT_HEIGHT_COMPACT = 68;
    private static final int CONFIRM_HEIGHT_COMPACT = 34;
    private static final int END_HEIGHT_COMPACT = 36;
    private static final int AI_HEIGHT_COMPACT = 66;
    /** Context-zone height the order buttons shrink to protect. */
    private static final int CONTEXT_TARGET_COMPACT = 218;

    private final GameController controller;
    private final JLabel headerLine1 = new JLabel();
    private final JPanel[] scoreBoxes = {new JPanel(), new JPanel()};
    private final JLabel[] scoreLabels = {new JLabel(), new JLabel()};
    private final JLabel promptLabel = new JLabel();
    private final HexInfoPanel contextPanel;
    private final JLabel orderTitle = new JLabel();
    private final JPanel orderGrid = new JPanel();
    private JPanel orderZone;
    private JComponent headerZone;
    private JComponent promptZone;
    private JComponent confirmZone;
    private JComponent endZone;
    private JComponent aiZone;
    private JPanel scoreboard;
    private boolean compact;
    private int lastPanelHeight = -1;
    private int orderButtonHeight = ORDER_BUTTON_NORMAL;
    private final JLabel orderHint = new JLabel();
    private final JButton confirmButton = new JButton("Confirm action");
    private final JButton cyclePathButton = new JButton("Cycle path");
    private final JButton cancelButton = new JButton("Cancel");
    private final JButton endTurnButton = new JButton("End Turn");
    private final JButton undoButton = new JButton("Undo");
    private Color endTurnDefaultBackground;
    private Color endTurnDefaultForeground;
    private final JLabel aiPlanLabel = new JLabel();
    private final JButton aiPauseButton = new JButton("Pause AI");
    private final JButton aiStepButton = new JButton("Step AI");
    private final JComboBox<String> aiSpeedBox = new JComboBox<>(
            new String[]{"AI speed: Slow", "AI speed: Normal",
                    "AI speed: Fast", "AI speed: Instant"});

    ControlPanel(GameController controller, Runnable onNewGame, Runnable onSave, Runnable onLoad) {
        this(controller, onNewGame, onSave, onLoad, () -> {}, () -> {});
    }

    ControlPanel(GameController controller, Runnable onNewGame, Runnable onSave, Runnable onLoad,
                 Runnable onScenarioInfo, Runnable onTables) {
        this.controller = controller;
        this.contextPanel = new HexInfoPanel(controller, GraphicsAssets.load());
        setLayout(new GridBagLayout());
        setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        setPreferredSize(new Dimension(PANEL_WIDTH, FIXED_HEIGHT + 260));
        setMinimumSize(new Dimension(372, FIXED_HEIGHT + 150));

        int row = 0;
        headerZone = buildHeader(onNewGame, onSave, onLoad, onScenarioInfo, onTables);
        addZone(headerZone, row++, HEADER_HEIGHT);
        promptZone = buildPrompt();
        addZone(promptZone, row++, PROMPT_HEIGHT);
        // The one flexible zone.
        GridBagConstraints contextConstraints = zoneConstraints(row++);
        contextConstraints.weighty = 1.0;
        contextPanel.setMinimumSize(new Dimension(360, 150));
        add(contextPanel, contextConstraints);
        orderZone = buildOrderZone();
        addZone(orderZone, row++, ORDER_HEIGHT);
        confirmZone = buildConfirmRow();
        addZone(confirmZone, row++, CONFIRM_HEIGHT);
        endZone = buildEndZone();
        addZone(endZone, row++, END_HEIGHT);
        aiZone = buildAiStrip();
        addZone(aiZone, row, AI_HEIGHT);
        refresh();
    }

    private GridBagConstraints zoneConstraints(int row) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.gridy = row;
        c.weightx = 1.0;
        c.fill = GridBagConstraints.BOTH;
        c.insets = new Insets(1, 0, 1, 0);
        return c;
    }

    /** Adds a zone whose height is reserved regardless of its content. */
    private void addZone(JComponent zone, int row, int height) {
        setZoneHeight(zone, height);
        add(zone, zoneConstraints(row));
    }

    private static void setZoneHeight(JComponent zone, int height) {
        zone.setPreferredSize(new Dimension(PANEL_WIDTH - 8, height));
        zone.setMinimumSize(new Dimension(360, height));
        zone.setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
    }

    /**
     * Applies normal or compact fixed-zone heights for the current
     * panel height. Called from doLayout (like HexInfoPanel's resize
     * rebuild) so headless renders are deterministic. Only the window
     * height decides; game state never moves a zone.
     */
    private void applyZoneHeights() {
        int height = getHeight();
        if (height <= 0 || Math.abs(height - lastPanelHeight) <= 8) return;
        lastPanelHeight = height;
        // Re-size the order zone on every real height change too: it
        // was first sized before the panel had a height, and its
        // reserved height must match this window size from the start
        // so Confirm/Cancel never shift on the first refresh.
        compact = height < COMPACT_BELOW;
        setZoneHeight(headerZone, compact ? HEADER_HEIGHT_COMPACT : HEADER_HEIGHT);
        setZoneHeight(promptZone, compact ? PROMPT_HEIGHT_COMPACT : PROMPT_HEIGHT);
        setZoneHeight(confirmZone, compact ? CONFIRM_HEIGHT_COMPACT : CONFIRM_HEIGHT);
        setZoneHeight(endZone, compact ? END_HEIGHT_COMPACT : END_HEIGHT);
        setZoneHeight(aiZone, compact ? AI_HEIGHT_COMPACT : AI_HEIGHT);
        int sb = compact ? SCOREBOARD_HEIGHT_COMPACT : SCOREBOARD_HEIGHT;
        scoreboard.setPreferredSize(new Dimension(10, sb));
        scoreboard.setMinimumSize(new Dimension(10, sb));
        // Order buttons re-shrink against the new fixed heights.
        refreshOrderZone(controller.state());
        revalidate();
    }

    @Override public void doLayout() {
        applyZoneHeights();
        super.doLayout();
    }

    /** Fixed-zone height total (order zone excluded) at current size. */
    private int fixedHeightExcludingOrder() {
        return (compact ? HEADER_HEIGHT_COMPACT + PROMPT_HEIGHT_COMPACT
                        + CONFIRM_HEIGHT_COMPACT + END_HEIGHT_COMPACT + AI_HEIGHT_COMPACT
                        : HEADER_HEIGHT + PROMPT_HEIGHT + CONFIRM_HEIGHT
                        + END_HEIGHT + AI_HEIGHT) + 12;
    }

    // ------------------------------------------------------------- zones

    private JPanel buildHeader(Runnable onNewGame, Runnable onSave, Runnable onLoad,
                               Runnable onScenarioInfo, Runnable onTables) {
        JPanel header = new JPanel(new BorderLayout(0, 2));
        header.setBorder(zoneBorder());
        headerLine1.setFont(new Font("SansSerif", Font.BOLD, 13));
        header.add(headerLine1, BorderLayout.NORTH);
        // Scoreboard: one box per side, VP vs threshold and CAP large.
        scoreboard = new JPanel(new GridLayout(1, 2, 4, 0));
        scoreboard.setPreferredSize(new Dimension(10, SCOREBOARD_HEIGHT));
        scoreboard.setMinimumSize(new Dimension(10, SCOREBOARD_HEIGHT));
        for (int i = 0; i < 2; i++) {
            scoreBoxes[i].setLayout(new BorderLayout());
            scoreBoxes[i].setOpaque(true);
            scoreLabels[i].setHorizontalAlignment(JLabel.CENTER);
            scoreLabels[i].setVerticalAlignment(JLabel.CENTER);
            scoreBoxes[i].add(scoreLabels[i], BorderLayout.CENTER);
            scoreboard.add(scoreBoxes[i]);
        }
        header.add(scoreboard, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 1));
        buttons.add(smallButton("New Game", "Back to the scenario list", onNewGame));
        buttons.add(smallButton("Scenario", "Scenario info: victory, SSRs, setup (Reference menu)",
                onScenarioInfo));
        buttons.add(smallButton("Tables", "Battle table, terrain, actions/CAP, SSRs (Reference menu)",
                onTables));
        buttons.add(smallButton("Save", "Save scenario + seed + commands", onSave));
        buttons.add(smallButton("Load", "Load and replay a save", onLoad));
        header.add(buttons, BorderLayout.SOUTH);
        return header;
    }

    private JPanel buildPrompt() {
        JPanel prompt = new JPanel(new BorderLayout());
        prompt.setBorder(zoneBorder());
        promptLabel.setFont(new Font("SansSerif", Font.BOLD, 11));
        promptLabel.setVerticalAlignment(JLabel.TOP);
        prompt.add(promptLabel, BorderLayout.CENTER);
        return prompt;
    }

    private JPanel buildOrderZone() {
        JPanel zone = new JPanel(new BorderLayout(0, 2));
        zone.setBorder(zoneBorder());
        orderTitle.setFont(new Font("SansSerif", Font.BOLD, 12));
        zone.add(orderTitle, BorderLayout.NORTH);
        orderGrid.setLayout(new GridLayout(0, 2, 4, 4));
        zone.add(orderGrid, BorderLayout.CENTER);
        orderHint.setFont(new Font("SansSerif", Font.PLAIN, 11));
        orderHint.setForeground(new Color(0x555555));
        zone.add(orderHint, BorderLayout.SOUTH);
        return zone;
    }

    private JPanel buildConfirmRow() {
        JPanel rowPanel = new JPanel(new GridLayout(1, 3, 4, 0));
        confirmButton.setFont(new Font("SansSerif", Font.BOLD, 12));
        confirmButton.setToolTipText("Execute the armed action (Enter, or click its hex again)");
        confirmButton.addActionListener(e -> controller.confirmArmed());
        cyclePathButton.setToolTipText("Choose another path/variant for the armed action (V)");
        cyclePathButton.addActionListener(e -> controller.cycleArmedPath());
        cancelButton.setToolTipText("Back out one step (Esc / right-click on the map does the same)");
        cancelButton.addActionListener(e -> controller.cancelArmed());
        rowPanel.add(confirmButton);
        rowPanel.add(cyclePathButton);
        rowPanel.add(cancelButton);
        return rowPanel;
    }

    private JPanel buildEndZone() {
        // One row: a wide End Turn button (wide enough for the exact
        // "Seize Initiative Possible" marking at normal size) and Undo.
        JPanel zone = new JPanel(new BorderLayout(4, 0));
        endTurnButton.setFont(new Font("SansSerif", Font.BOLD, 13));
        endTurnButton.setToolTipText("End the active side's turn (T)");
        endTurnButton.addActionListener(e -> requestEndTurn(this, controller));
        endTurnDefaultBackground = endTurnButton.getBackground();
        endTurnDefaultForeground = endTurnButton.getForeground();
        undoButton.setToolTipText("Take back the last command, dice included (Ctrl+Z)");
        undoButton.addActionListener(e -> controller.undo());
        undoButton.setPreferredSize(new Dimension(112, END_HEIGHT));
        zone.add(endTurnButton, BorderLayout.CENTER);
        zone.add(undoButton, BorderLayout.EAST);
        return zone;
    }

    /**
     * The one end-turn entry point, for the button and the T shortcut.
     * With no seize available it simply ends the turn. When the button
     * is marked "Seize Initiative Possible" it asks an unambiguous
     * three-way question -- attempt and end, end without attempting, or
     * keep playing -- with the exact cost, dice, success chance and
     * attempts left, so a click can never spend CAP by surprise.
     */
    static void requestEndTurn(Component parent, GameController controller) {
        GameController.SeizeInfo info = controller.seizePossibleForHuman()
                ? controller.seizeInfo() : null;
        if (info == null) {
            controller.endTurn();
            return;
        }
        String holderCommander = info.holderCommander() == null
                ? "no Army Commander" : info.holderCommander();
        int winningPairs = (int) Math.round(info.successProbability() * 36);
        String message = InfoText.sideName(info.holder()) + " holds the initiative and acted"
                + " first this game turn.\n"
                + InfoText.sideName(info.challenger()) + " can try to seize it for the next"
                + " game turn.\n\n"
                + "Cost: 1 of the " + info.capAvailable() + " CAP remaining this turn,"
                + " spent before any CAP storage (stored CAP never pays).\n"
                + "Roll: D6 + " + info.challengerRating() + " (" + info.challengerCommander()
                + ") must exceed D6 + " + info.holderRating() + " (" + holderCommander
                + "); a tie keeps the holder.\n"
                + "Success chance: " + EventText.percent(info.successProbability())
                + " (" + winningPairs + " of 36 die pairs).\n"
                + "Attempts: " + info.attemptsUsed() + " of " + info.attemptsLimit()
                + " used by this Army Commander, " + info.attemptsLeft() + " left"
                + " including this one.\n\n"
                + "Success: " + InfoText.sideName(info.challenger())
                + " acts first next game turn. Failure: the order is unchanged.\n"
                + "Either ending choice ends the turn now; Cancel keeps playing.";
        Object[] options = {"Attempt seize, then end turn",
                "End turn without seizing", "Cancel"};
        int choice = JOptionPane.showOptionDialog(parent, message,
                "Seize Initiative Possible", JOptionPane.DEFAULT_OPTION,
                JOptionPane.QUESTION_MESSAGE, null, options, options[2]);
        if (choice == 0) controller.endTurn(true);
        else if (choice == 1) controller.endTurn(false);
        // Cancel / dialog closed: nothing spent, turn continues.
    }

    /** Test/diagnostic hooks for the exact seize marking. */
    String endTurnButtonText() { return endTurnButton.getText(); }
    boolean endTurnButtonEnabled() { return endTurnButton.isEnabled(); }

    private JPanel buildAiStrip() {
        JPanel strip = new JPanel(new BorderLayout(4, 1));
        strip.setBorder(zoneBorder());
        aiPlanLabel.setFont(new Font("SansSerif", Font.PLAIN, 10));
        aiPlanLabel.setVerticalAlignment(JLabel.TOP);
        strip.add(aiPlanLabel, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 1));
        aiPauseButton.setMargin(new Insets(1, 6, 1, 6));
        aiPauseButton.addActionListener(e -> controller.setAiPaused(!controller.aiPaused()));
        aiStepButton.setMargin(new Insets(1, 6, 1, 6));
        aiStepButton.addActionListener(e -> controller.requestAiStep());
        aiSpeedBox.setSelectedIndex(1);
        aiSpeedBox.addActionListener(e -> controller.setAiSpeedMillis(
                switch (aiSpeedBox.getSelectedIndex()) {
                    case 0 -> 1000;
                    case 2 -> 150;
                    case 3 -> 0;
                    default -> 500;
                }));
        buttons.add(aiPauseButton);
        buttons.add(aiStepButton);
        buttons.add(aiSpeedBox);
        strip.add(buttons, BorderLayout.SOUTH);
        return strip;
    }

    private static javax.swing.border.Border zoneBorder() {
        return BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(0xC8C8C8)),
                BorderFactory.createEmptyBorder(2, 6, 2, 6));
    }

    private static JButton smallButton(String text, String tooltip, Runnable action) {
        JButton button = new JButton(text);
        button.setFont(new Font("SansSerif", Font.PLAIN, 11));
        button.setMargin(new Insets(2, 7, 2, 7));
        button.setToolTipText(tooltip);
        button.addActionListener(e -> action.run());
        return button;
    }

    // ------------------------------------------------------------- state

    ContextState contextState() {
        GameState state = controller.state();
        if (state.phase() == GameState.Phase.GAME_OVER) return ContextState.GAME_OVER;
        if (controller.isAiDeciding()) return ContextState.AI_TURN;
        if (state.pending() != null) return ContextState.PENDING;
        if (controller.armed() != null) return ContextState.ARMED;
        if (controller.selectedCategory() != null) return ContextState.CATEGORY;
        if (controller.selectedUnit() != null) return ContextState.UNIT;
        if (controller.selectedLeader() != null) return ContextState.LEADER;
        if (controller.selectedBaggage() != null) return ContextState.BAGGAGE;
        if (controller.selectedHex() != null) return ContextState.HEX;
        return ContextState.NOTHING;
    }

    // ------------------------------------------------------------- refresh

    void refresh() {
        GameState state = controller.state();
        refreshHeader(state);
        refreshPrompt(state);
        contextPanel.refresh();
        refreshOrderZone(state);
        refreshFixedButtons(state);
        refreshAiStrip(state);
        revalidate();
        repaint();
    }

    private void refreshHeader(GameState state) {
        String phase = state.phase() == GameState.Phase.GAME_OVER ? "game over"
                : state.pending() != null
                        ? "decision: " + InfoText.sideName(state.pending().decidingSide())
                        : InfoText.sideName(state.activeSide()) + " to act";
        headerLine1.setText("<html><div style='width:300px'>"
                + InfoText.escapeHtml(ScenarioCatalog.displayName(state.scenario())
                        + " · Turn " + state.turn() + "/" + state.scenario().turns()
                        + " · " + phase)
                + "</div></html>");
        String tooltip = "<html><div style='width:340px'>"
                + InfoText.escapeHtml(statusText(state)).replace("\n", "<br>") + "</div></html>";
        headerLine1.setToolTipText(tooltip);
        int[] handicaps = controller.capHandicaps();
        List<Side> sides = state.scenario().sides();
        for (int i = 0; i < 2; i++) {
            if (i >= sides.size()) {
                scoreBoxes[i].setVisible(false);
                continue;
            }
            scoreBoxes[i].setVisible(true);
            Side side = sides.get(i);
            boolean active = side.equals(state.activeSide())
                    && state.phase() != GameState.Phase.GAME_OVER;
            Color colour = sideColour(state, side);
            scoreBoxes[i].setBackground(active ? new Color(0xFFF3CD) : new Color(0xF2F2F2));
            scoreBoxes[i].setBorder(BorderFactory.createLineBorder(colour, active ? 3 : 1));
            Double threshold = vpThreshold(state, side);
            String vp = EventText.vp(state.totalVp(side))
                    + (threshold != null ? " / " + EventText.vp(threshold) : "") + " VP";
            String capLine;
            if (active) {
                int cap = state.capAvailable();
                capLine = "<b>CAP " + cap + "</b> " + capPips(cap, state.baseCap(side)
                        + state.capStored(side));
            } else {
                capLine = "base CAP " + state.baseCap(side)
                        + " · stored " + state.capStored(side);
            }
            if (handicaps[i] != 0) {
                capLine += " · handicap " + InfoText.signed(handicaps[i]);
            }
            // Initiative is its own line between VP and CAP, in purple
            // with a star: deliberately not the yellow "to act"
            // highlight, because the holder is often not the side acting.
            boolean holder = side.equals(state.initiativeHolder());
            String initiativeLine = holder
                    ? "<font color='#5E2A84'><b>\u2605 Initiative</b></font>"
                    : "&nbsp;";
            scoreLabels[i].setText("<html><center>"
                    + "<font color='" + hexColour(colour) + "'><b>"
                    + InfoText.escapeHtml(InfoText.sideName(side)) + "</b></font>"
                    + (active ? " <b>\u25c0 to act</b>" : "")
                    + "<br><font size='+2'><b>" + vp + "</b></font>"
                    + "<br>" + initiativeLine
                    + "<br>" + capLine
                    + "</center></html>");
            scoreLabels[i].setToolTipText(tooltip);
            scoreBoxes[i].setToolTipText(tooltip);
        }
    }

    /** Lowest VP victory threshold for a side, or null if it has none. */
    private static Double vpThreshold(GameState state, Side side) {
        Double best = null;
        for (com.roundshot.core.ScenarioDef.VictoryGroup g : state.scenario().victoryGroups()) {
            if (!g.side().equals(side)) continue;
            for (com.roundshot.core.ScenarioDef.VictoryCondition c : g.conditions()) {
                if (c instanceof com.roundshot.core.ScenarioDef.VictoryCondition.VpAtLeast v) {
                    if (best == null || v.vp() < best) best = v.vp();
                }
            }
        }
        return best;
    }

    /** CAP pips: filled = remaining, hollow = already spent this turn. */
    private static String capPips(int remaining, int total) {
        int slots = Math.max(remaining, Math.min(total, 10));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < slots; i++) sb.append(i < remaining ? "●" : "○");
        return sb.toString();
    }

    /** Same side colours as the board counters (BoardPanel palette). */
    private Color sideColour(GameState state, Side side) {
        String name = side.name().toUpperCase();
        if (name.contains("REBEL")) return new Color(0x2B2B2B);
        if (name.contains("ROYAL")) return new Color(0x9E2A22);
        return BoardPanel.SIDE_COLORS[controller.sideIndex(side) % BoardPanel.SIDE_COLORS.length];
    }

    private static String hexColour(Color c) {
        return String.format("#%02X%02X%02X", c.getRed(), c.getGreen(), c.getBlue());
    }

    private void refreshPrompt(GameState state) {
        String prompt = controller.promptText();
        String error = controller.lastError();
        StringBuilder html = new StringBuilder("<html><div style='width:300px'>");
        html.append(InfoText.escapeHtml(prompt).replace("\n", "<br>"));
        if (error != null) {
            html.append("<br><font color='#B02020'>Rejected: ")
                    .append(InfoText.escapeHtml(error)).append("</font>");
        }
        html.append("</div></html>");
        promptLabel.setText(html.toString());
        promptLabel.setToolTipText("<html><div style='width:340px'>"
                + InfoText.escapeHtml(prompt).replace("\n", "<br>") + "</div></html>");
    }

    /**
     * The reserved order area: pending-decision options when a decision
     * is waiting, otherwise the selected piece's action categories,
     * otherwise a hint explaining why there are no orders. Buttons are
     * rebuilt inside the fixed area; nothing outside it moves.
     */
    /**
     * Order buttons are normal-sized (32 px, 13 pt) by default and
     * shrink dynamically — height, font, padding — when the window is
     * short, so the reserved order area always fits without scrolling
     * or pushing other zones around. The context area (flexible zone)
     * absorbs the difference.
     */
    private void sizeOrderZone(int optionCount) {
        int rows = Math.max(4, (optionCount + 1) / 2);
        int panelHeight = getHeight() > 0 ? getHeight() : 1026;
        int otherFixed = fixedHeightExcludingOrder();
        int contextTarget = compact || panelHeight < COMPACT_BELOW
                ? CONTEXT_TARGET_COMPACT : 150;
        int available = panelHeight - otherFixed - contextTarget;
        int chrome = 40; // title + hint + gaps/border
        int buttonHeight = rows == 0 ? ORDER_BUTTON_NORMAL
                : (available - chrome - (rows - 1) * 4) / rows;
        orderButtonHeight = Math.max(ORDER_BUTTON_MIN,
                Math.min(ORDER_BUTTON_NORMAL, buttonHeight));
        int zoneHeight = chrome + rows * orderButtonHeight + (rows - 1) * 4;
        if (orderZone != null) {
            Dimension size = new Dimension(PANEL_WIDTH - 8, zoneHeight);
            orderZone.setPreferredSize(size);
            orderZone.setMinimumSize(new Dimension(360, zoneHeight));
            orderZone.setMaximumSize(new Dimension(Integer.MAX_VALUE, zoneHeight));
        }
    }

    private void styleOrderButton(JButton button, boolean selected) {
        int fontSize = orderButtonHeight >= 30 ? 13
                : orderButtonHeight >= 25 ? 12 : 11;
        button.setFont(new Font("SansSerif",
                selected ? Font.BOLD : Font.PLAIN, fontSize));
        int vPad = orderButtonHeight >= 30 ? 5
                : orderButtonHeight >= 25 ? 3 : 1;
        button.setMargin(new Insets(vPad, 6, vPad, 6));
    }

    private void refreshOrderZone(GameState state) {
        PendingDecision pendingCount = state.pending();
        sizeOrderZone(pendingCount != null ? pendingCount.options().size()
                : controller.categories().size());
        orderGrid.removeAll();
        PendingDecision pending = state.pending();
        int optionCount = pending != null ? pending.options().size()
                : controller.categories().size();
        // Fixed 4-row grid inside the reserved area (more rows only for
        // a decision with many options, buttons shrink to fit).
        orderGrid.setLayout(new GridLayout(Math.max(4, (optionCount + 1) / 2), 2, 4, 4));
        if (pending != null) {
            orderTitle.setText("Decision — " + InfoText.sideName(pending.decidingSide())
                    + " to decide");
            for (int i = 0; i < pending.options().size(); i++) {
                int index = i;
                JButton button = new JButton((i + 1) + ". "
                        + EventText.decisionOptionLabel(state, pending, i));
                styleOrderButton(button, false);
                button.setToolTipText(button.getText()
                        + " (or click the yellow numbered hex on the map)");
                button.setEnabled(!controller.isAiDeciding() && !controller.animationPlaying());
                button.addActionListener(e -> controller.resolveDecision(index));
                orderGrid.add(button);
            }
            orderHint.setText(wrap(controller.isAiDeciding()
                    ? "The AI is deciding; you can inspect hexes meanwhile."
                    : "Click an option or its yellow numbered hex on the map."));
        } else {
            List<GameController.CategoryInfo> categories = controller.categories();
            if (!categories.isEmpty()) {
                orderTitle.setText("Orders — choose a category, then click the map");
                for (GameController.CategoryInfo info : categories) {
                    JButton button = new JButton("[" + info.category().shortcut()
                            + "] " + info.label());
                    button.setMnemonic(info.category().shortcut());
                    styleOrderButton(button,
                            info.category() == controller.selectedCategory());
                    if (info.category() == controller.selectedCategory()) {
                        button.setBackground(new Color(0xF2D16B));
                        button.setOpaque(true);
                    }
                    button.setToolTipText(info.label() + " — shortcut "
                            + info.category().shortcut() + "; " + info.actionCount()
                            + " legal destination/target hex(es) will be highlighted");
                    button.addActionListener(e -> controller.selectCategory(info.category()));
                    orderGrid.add(button);
                }
                orderHint.setText(wrap(controller.selectedCategory() == null
                        ? "Then click a highlighted hex on the map."
                        : "Click a highlighted hex (category again to cancel)."));
            } else {
                orderTitle.setText("Orders");
                orderHint.setText(wrap(noOrdersHint(state)));
            }
        }
        // Fill remaining cells: GridLayout derives columns from the row
        // count and component count, so without fillers a single button
        // would stretch across the whole reserved area.
        int cells = Math.max(4, (optionCount + 1) / 2) * 2;
        while (orderGrid.getComponentCount() < cells) orderGrid.add(new JPanel());
        orderGrid.revalidate();
        orderGrid.repaint();
    }

    /** Wraps a one-zone label to the panel width instead of clipping. */
    private static String wrap(String text) {
        return "<html><div style='width:300px'>" + InfoText.escapeHtml(text) + "</div></html>";
    }

    private String noOrdersHint(GameState state) {
        if (controller.legalCommandsError() != null) {
            return "Action enumeration hit unknown chart data: " + controller.legalCommandsError();
        }
        return switch (contextState()) {
            case GAME_OVER -> "Game over — New Game for the scenario list, or Undo to play on.";
            case AI_TURN -> InfoText.sideName(controller.decidingSide())
                    + " is AI-controlled; inspect hexes while it thinks.";
            case NOTHING, HEX -> "Select an active unit, leader or baggage train to see its orders.";
            default -> "No legal actions for the selected piece right now.";
        };
    }

    /** Confirm/Cancel and End/undo: same place always, enable/disable only. */
    private void refreshFixedButtons(GameState state) {
        GameController.Action armed = controller.armed();
        boolean ai = controller.isAiDeciding() || controller.animationPlaying();
        confirmButton.setEnabled(armed != null && !ai);
        confirmButton.setText(armed == null ? "Confirm action" : "Confirm");
        cyclePathButton.setEnabled(armed != null && !ai && controller.armedVariantCount() > 1);
        String cycleWhat = armed != null && armed.kind() == GameController.ActionKind.RALLY
                ? "Cycle unit" : "Cycle path";
        cyclePathButton.setText(armed != null && controller.armedVariantCount() > 1
                ? cycleWhat + " (" + (controller.armedVariantIndex() + 1) + "/"
                        + controller.armedVariantCount() + ")"
                : cycleWhat);
        cancelButton.setEnabled(!ai && (armed != null
                || controller.selectedCategory() != null
                || controller.skirmishStepHex() != null));

        boolean canEnd = controller.canEndTurn() && !ai;
        // Marked whenever the human side meets the criteria, even while
        // an animation briefly disables the button; refresh() runs after
        // every submission, so spending or undoing CAP updates it live.
        boolean seizePossible = controller.seizePossibleForHuman();
        endTurnButton.setEnabled(canEnd);
        if (seizePossible) {
            endTurnButton.setText("Seize Initiative Possible");
            endTurnButton.setBackground(new Color(0xE4D5F2));
            endTurnButton.setForeground(new Color(0x3D1459));
            endTurnButton.setOpaque(true);
            GameController.SeizeInfo info = controller.seizeInfo();
            endTurnButton.setToolTipText(info == null
                    ? "Seize Initiative Possible"
                    : "Seize Initiative Possible: click to attempt the seize"
                            + " (1 of " + info.capAvailable() + " remaining CAP, "
                            + EventText.percent(info.successProbability()) + " success, "
                            + info.attemptsLeft() + " attempt(s) left), end the turn"
                            + " without seizing, or keep playing (T)");
        } else {
            endTurnButton.setBackground(endTurnDefaultBackground);
            endTurnButton.setForeground(endTurnDefaultForeground);
            endTurnButton.setText(canEnd
                    ? "End turn" + (state.capAvailable() > 0
                            ? " \u00b7 " + state.capAvailable() + " CAP left" : "")
                    : "End Turn");
            endTurnButton.setToolTipText(canEnd
                    ? "End " + InfoText.sideName(state.activeSide()) + "'s turn"
                            + (state.capAvailable() > 0
                                    ? " with " + state.capAvailable() + " CAP unspent (lost,"
                                            + " except CAP an inactive Army Commander stores)" : "")
                            + (controller.seizeIneligibilityReason() == null ? ""
                                    : ". No seize: " + controller.seizeIneligibilityReason() + ".")
                    : "End the active side's turn");
        }
        undoButton.setEnabled(controller.canUndo() && !controller.animationPlaying());
        undoButton.setText("Undo (" + controller.historySize() + ")");
    }

    private void refreshAiStrip(GameState state) {
        if (!controller.anyAi()) {
            aiPlanLabel.setText(wrap("Hotseat — both sides human"));
            aiPlanLabel.setToolTipText("AI plan and spectator controls appear here"
                    + " when a side is AI-controlled.");
            aiPauseButton.setEnabled(false);
            aiStepButton.setEnabled(false);
            aiSpeedBox.setEnabled(false);
            return;
        }
        List<String> lines = controller.aiPlanLines();
        String plan = lines.isEmpty() ? "AI: (no plan yet)" : String.join("  ·  ", lines);
        if (controller.spectator()) plan = "Spectator · " + plan;
        aiPlanLabel.setText(wrap(plan));
        aiPlanLabel.setToolTipText("<html><div style='width:340px'>"
                + InfoText.escapeHtml(String.join("\n", lines)).replace("\n", "<br>")
                + "</div></html>");
        aiPauseButton.setEnabled(true);
        aiPauseButton.setText(controller.aiPaused() ? "Resume AI" : "Pause AI");
        aiStepButton.setEnabled(controller.isAiDeciding());
        aiSpeedBox.setEnabled(true);
    }

    /** Full status for the header tooltip (the old always-visible status text). */
    private String statusText(GameState state) {
        StringBuilder sb = new StringBuilder();
        sb.append(state.scenario().name())
                .append(state.scenario().provisional() ? " (PROVISIONAL setup)" : "")
                .append(" — ").append(ScenarioCatalog.dateText(state.scenario()))
                .append(", seed ").append(controller.seed()).append('\n');
        sb.append("Game turn ").append(state.turn()).append(" / ").append(state.scenario().turns())
                .append("\nActive side: ").append(state.activeSide())
                .append(" — CAP available: ").append(state.capAvailable())
                .append("\nInitiative holder: ").append(state.initiativeHolder())
                .append("\nTurn order this game turn: ").append(state.turnOrder())
                .append(" (").append(state.turnOrderIndex() == 0 ? "first" : "second").append(" to act)");
        int[] handicaps = controller.capHandicaps();
        for (int i = 0; i < state.scenario().sides().size(); i++) {
            Side side = state.scenario().sides().get(i);
            double total = state.totalVp(side);
            double elim = state.vpFromEliminations(side);
            Leader ac = state.armyCommander(side);
            long unitsAlive = state.units().stream()
                    .filter(u -> u.alive() && u.side().equals(side)).count();
            sb.append('\n').append(side).append(": base CAP ").append(state.baseCap(side));
            if (handicaps[i] != 0) {
                sb.append(" (includes CAP handicap ").append(InfoText.signed(handicaps[i])).append(')');
            }
            if (state.scheduledBaseCap(side) != state.scenario().baseCap().getOrDefault(side, 0)
                    || state.baseCapReductions(side) > 0) {
                sb.append(" (scheduled ").append(state.scheduledBaseCap(side))
                        .append(" - leader losses ").append(state.baseCapReductions(side)).append(')');
            }
            sb.append(", stored CAP ").append(state.capStored(side))
                    .append(", VP ").append(EventText.vp(total))
                    .append(" (scored ").append(EventText.vp(elim))
                    .append(" + held VP hexes/groups ").append(EventText.vp(total - elim)).append(')');
            if (!state.escapedUnits(side).isEmpty()) {
                sb.append(", escaped ").append(state.escapedUnits(side).size()).append(" unit(s)");
            }
            sb.append("\n  Army Commander: ")
                    .append(ac == null ? "none (replacement may be attempted)"
                            : ac.name() + " rating " + ac.rating() + " at " + ac.hex())
                    .append(ac == null ? "" : ", seize attempts "
                            + state.seizeAttemptsUsed(side) + "/" + ac.rating() + " used")
                    .append(", units alive ").append(unitsAlive)
                    .append(", control ").append(controller.controlFor(side).label());
        }
        if (state.phase() == GameState.Phase.GAME_OVER) {
            sb.append("\nGAME OVER: ").append(state.outcomeDescription());
        }
        return sb.toString();
    }
}
