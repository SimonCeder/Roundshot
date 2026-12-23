package com.roundshot.desktop;

import com.roundshot.core.BaggageTrain;
import com.roundshot.core.GameState;
import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Leader;
import com.roundshot.core.Side;
import com.roundshot.core.Unit;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.List;

/**
 * Context-sensitive information area of the right panel: exactly one
 * subject at a time, chosen by game state — armed-action preview, the
 * selected unit (full-scale icon, firepower by range, special rules,
 * terrain of its hex), leader (full-scale portrait), baggage train,
 * a bare hex (terrain art and rules), game-over summary, or a
 * nothing-selected summary. Content is rebuilt from controller/engine
 * state on every refresh; values come from {@link InfoText} (chart and
 * scenario data), and anything clipped by the fixed area is available
 * in full as a tooltip.
 *
 * <p>The panel never scrolls: the selected piece's graphic sits in a
 * column beside the text (board counters keep their symbolic icons;
 * only this panel figure is the detailed nation figure / leader
 * portrait). Images are trimmed to their solid artwork on load (see
 * {@link GraphicsAssets}), so a narrow infantry figure is not shrunk
 * by the transparent margin it shares with horse/cannon cells in its
 * source matrix. The column is up to 128 px wide and the figure up
 * to 216 px tall including its caption, growing with this flexible
 * zone and falling back towards the old 112x150 thumbnail when the
 * window is short, so the text keeps room to show in full.
 * Firepower and terrain effects are compact chips with tooltips, and
 * the stack selector strip at the bottom has a fixed reserved height.
 */
final class HexInfoPanel extends JPanel {
    private final GameController controller;
    private final GraphicsAssets graphics;
    private final JLabel titleLabel = new JLabel();
    private final JPanel body = new JPanel(new BorderLayout(6, 0));
    private final PortraitView portrait = new PortraitView();
    private final JPanel infoColumn = new JPanel();
    private final JPanel stackStrip = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
    private int lastWidth = -1;
    private int lastHeight = -1;
    private boolean rebuilding;

    HexInfoPanel(GameController controller, GraphicsAssets graphics) {
        this.controller = controller;
        this.graphics = graphics;
        setLayout(new BorderLayout(0, 2));
        setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(0x9A9A9A)),
                BorderFactory.createEmptyBorder(3, 6, 3, 6)));
        titleLabel.setFont(new Font("SansSerif", Font.BOLD, 13));
        add(titleLabel, BorderLayout.NORTH);
        infoColumn.setLayout(new BoxLayout(infoColumn, BoxLayout.Y_AXIS));
        body.add(portrait, BorderLayout.WEST);
        body.add(infoColumn, BorderLayout.CENTER);
        add(body, BorderLayout.CENTER);
        stackStrip.setPreferredSize(new Dimension(10, 24));
        stackStrip.setMinimumSize(new Dimension(10, 24));
        add(stackStrip, BorderLayout.SOUTH);
        refresh();
    }

    /**
     * Portrait size and HTML wrap width depend on the allotted size, so
     * rebuild synchronously when this flexible zone is resized (window
     * resize). Doing it in doLayout rather than a component listener
     * keeps headless renders deterministic: no async rebuild can land
     * in the middle of a manual paint.
     */
    @Override public void doLayout() {
        if (!rebuilding && getWidth() > 0
                && (Math.abs(getWidth() - lastWidth) > 8
                        || Math.abs(getHeight() - lastHeight) > 8)) {
            refresh();
        }
        super.doLayout();
    }

    /** Width available for wrapped info text at the current panel size. */
    private int infoTextWidth(boolean withPortrait) {
        int width = getWidth() > 0 ? getWidth() : 408;
        int portraitWidth = withPortrait ? portraitWidth() + 6 : 0;
        return Math.max(150, width - portraitWidth - 24);
    }

    /** Figure column width cap; text keeps the rest of the panel. */
    private static final int PORTRAIT_MAX_WIDTH = 128;
    /** Figure height cap including caption (~200 px of figure). */
    private static final int PORTRAIT_MAX_HEIGHT = 216;
    /** Old thumbnail height, the fallback at low window heights. */
    private static final int PORTRAIT_MIN_HEIGHT = 150;

    /**
     * Figure column width: 128 px when this flexible zone is tall
     * enough to use it, shrinking towards the old thumbnail width as
     * the window gets short so the text column keeps its room.
     */
    private int portraitWidth() {
        int height = getHeight() > 0 ? getHeight() : 250;
        return Math.max(64, Math.min(PORTRAIT_MAX_WIDTH,
                (int) (height * 0.57)));
    }

    /**
     * Figure height cap (including caption): grows with this flexible
     * zone up to 216 px, never below the old 150 px thumbnail. The
     * body row (zone minus title and stack strip) bounds it in
     * practice at short window heights.
     */
    private int portraitHeight() {
        int height = getHeight() > 0 ? getHeight() : 250;
        return Math.max(PORTRAIT_MIN_HEIGHT,
                Math.min(PORTRAIT_MAX_HEIGHT, height - 55));
    }

    void refresh() {
        if (rebuilding) return;
        rebuilding = true;
        try {
            lastWidth = getWidth();
            lastHeight = getHeight();
            GameState state = controller.state();
            infoColumn.removeAll();
            portrait.clear();
            String badge = state.phase() == GameState.Phase.GAME_OVER ? ""
                    : controller.isAiDeciding() ? "  ·  AI thinking"
                    : state.pending() != null ? "  ·  decision pending"
                    : controller.seizePossibleForHuman() ? "  ·  Seize Initiative Possible" : "";

            if (state.phase() == GameState.Phase.GAME_OVER) {
                buildGameOver(state);
            } else if (controller.armed() != null) {
                buildArmed(state, badge);
            } else if (controller.hoverAction() != null) {
                buildHover(state, badge);
            } else if (controller.selectedUnit() != null) {
                buildUnit(state, controller.selectedUnit(), badge);
            } else if (controller.selectedLeader() != null) {
                buildLeader(state, controller.selectedLeader(), badge);
            } else if (controller.selectedBaggage() != null) {
                buildBaggage(state, controller.selectedBaggage(), badge);
            } else if (controller.selectedHex() != null) {
                buildHex(state, controller.selectedHex(), badge);
            } else {
                buildNothing(state, badge);
            }
            rebuildStackStrip(state);
            revalidate();
            repaint();
        } finally {
            rebuilding = false;
        }
    }

    // ------------------------------------------------------------- subjects

    private void buildGameOver(GameState state) {
        setTitle("Game over — " + state.scenario().name());
        StringBuilder sb = new StringBuilder();
        sb.append(state.outcomeDescription() == null ? "" : state.outcomeDescription());
        sb.append("\n\nFinal VP:");
        for (Side side : state.scenario().sides()) {
            sb.append('\n').append(InfoText.sideName(side)).append(": ")
                    .append(EventText.vp(state.totalVp(side))).append(" VP");
        }
        sb.append("\n\n").append(InfoText.victoryBrief(state.scenario()));
        sb.append("\n\nStart a new game from the scenario list, or Undo to play on.");
        addInfoText(sb.toString(), false, 12);
    }

    private void buildArmed(GameState state, String badge) {
        GameController.Action armed = controller.armed();
        setTitle("Preview — " + armed.label() + badge);
        boolean withPortrait = showSelectedPortrait();
        addInfoText(controller.armedPreviewText(), withPortrait, 12);
        Hex target = armed.boardHex();
        if (target != null) addTerrainChips(state, target);
    }

    /** Hover preview: the same preview as arming the hovered action would show. */
    private void buildHover(GameState state, String badge) {
        GameController.Action hover = controller.hoverAction();
        setTitle("Preview — " + hover.label() + badge);
        boolean withPortrait = showSelectedPortrait();
        addInfoText(controller.hoverPreviewText(), withPortrait, 12);
        Hex target = hover.boardHex();
        if (target != null) addTerrainChips(state, target);
    }

    private void buildUnit(GameState state, Unit unit, String badge) {
        setTitle((unit.name() == null ? "" : unit.name() + " — ")
                + InfoText.unitTypeName(unit.type()) + " (" + unit.type().code()
                + " #" + unit.id() + ") — " + InfoText.sideName(unit.side()) + badge);
        boolean withPortrait = showPortrait(graphics.sidebarImage(unit),
                unit.type().code() + " · MP " + unit.mp() + "/" + unit.startMp());
        StringBuilder sub = new StringBuilder();
        sub.append(unit.unitClass().toString().replace('_', ' '))
                .append(" · MP ").append(unit.mp()).append('/').append(unit.startMp())
                .append(" · VP ").append(EventText.vp(unit.vp()))
                .append(" · at ").append(HexGrid.label(unit.hex()));
        if (unit.nationality() != null && !unit.nationality().isBlank()) {
            sub.append(" · ").append(unit.nationality());
        }
        Integer move = state.charts().movementOrNull(unit.type());
        sub.append("\nMove ").append(move == null ? "?" : move).append(" hex(es)");
        Integer charge = state.charts().chargeRangeOrNull(unit.type());
        if (charge != null) sub.append(" · charge range ").append(charge);
        String capCosts = InfoText.unitCapCosts(state, unit);
        if (!capCosts.isEmpty()) sub.append(" · ").append(capCosts);
        if (unit.escaped()) sub.append("\nESCAPED off the map.");
        else if (unit.eliminated()) sub.append("\nELIMINATED.");
        else if (unit.actedThisTurn()) sub.append("\nHas acted this turn.");
        addInfoText(sub.toString(), withPortrait, 12);
        addFirepowerChips(state, unit);
        List<String> rules = InfoText.unitSpecialRules(state, unit);
        if (!rules.isEmpty()) {
            addInfoText("Special: " + String.join(" ", rules), withPortrait, 11, 2);
        }
        addTerrainChips(state, unit.hex());
    }

    private void buildLeader(GameState state, Leader leader, String badge) {
        setTitle(leader.name().replace('_', ' ')
                + (leader.charismatic() ? " *" : "")
                + (leader.isArmyCommander() ? " (Army Commander)" : "")
                + " — " + InfoText.sideName(leader.side()) + badge);
        boolean withPortrait = showPortrait(graphics.sidebarImage(leader),
                "Rating " + leader.rating(),
                BoardPanel.nationalityColour(leader.nationality(), null));
        StringBuilder sub = new StringBuilder();
        sub.append("Rating ").append(leader.rating())
                .append(" (AC side ").append(leader.armyCommanderRating())
                .append(", subordinate ").append(leader.subordinateRating()).append(')')
                .append(" · VP if eliminated ").append(EventText.vp(leader.vpValue()))
                .append(" · at ").append(HexGrid.label(leader.hex()));
        if (leader.nationality() != null && !leader.nationality().isBlank()) {
            sub.append(" · ").append(leader.nationality());
        }
        sub.append('\n').append(InfoText.leaderMoveText(state, leader));
        Leader ac = state.armyCommander(leader.side());
        if (!leader.isArmyCommander() && ac != null) {
            sub.append("\nArmy Commander: ").append(ac.name().replace('_', ' '))
                    .append(" at ").append(HexGrid.label(ac.hex()));
        }
        if (leader.eliminated()) sub.append("\nELIMINATED.");
        else if (leader.actedThisTurn()) sub.append("\nHas acted this turn.");
        addInfoText(sub.toString(), withPortrait, 12);
        List<String> rules = InfoText.leaderSpecialRules(state, leader);
        if (!rules.isEmpty()) addInfoText("Special: " + String.join(" ", rules), withPortrait, 11, 2);
        addTerrainChips(state, leader.hex());
    }

    private void buildBaggage(GameState state, BaggageTrain baggage, String badge) {
        setTitle("Baggage train #" + baggage.id()
                + " — " + InfoText.sideName(baggage.side()) + badge);
        boolean withPortrait = showPortrait(graphics.sidebarBaggageImage(),
                "VP " + EventText.vp(baggage.vp()),
                BoardPanel.nationalityColour(baggage.nationality(), null));
        StringBuilder sub = new StringBuilder();
        sub.append("At ").append(HexGrid.label(baggage.hex()))
                .append(" · worth ").append(EventText.vp(baggage.vp())).append(" VP to the enemy");
        if (baggage.nationality() != null && !baggage.nationality().isBlank()) {
            sub.append(" · ").append(baggage.nationality());
        }
        if (baggage.destroyed()) sub.append("\nDESTROYED (captured).");
        else if (baggage.actedThisTurn()) sub.append("\nHas acted this turn.");
        addInfoText(sub.toString(), withPortrait, 12);
        addInfoText("Special: " + String.join(" ", InfoText.baggageSpecialRules(state, baggage)),
                withPortrait, 11, 2);
        addTerrainChips(state, baggage.hex());
    }

    private void buildHex(GameState state, Hex hex, String badge) {
        setTitle(HexGrid.label(hex) + " — "
                + EventText.terrainName(state.terrainAt(hex)) + badge);
        GraphicsAssets.TerrainArt art = graphics.terrainArt(state, hex);
        boolean withPortrait = art != null
                && showPortrait(art.image(), art.rotationDegrees(),
                        EventText.terrainName(state.terrainAt(hex)));
        addInfoText(EventText.hexSummary(state, hex), withPortrait, 12);
        addTerrainChips(state, hex);
        addInfoText("Click a counter here (or a stack button below) for its firepower and rules.",
                withPortrait, 11);
    }

    private void buildNothing(GameState state, String badge) {
        setTitle(state.scenario().name() + " — nothing selected" + badge);
        StringBuilder sb = new StringBuilder();
        sb.append("Turn ").append(state.turn()).append('/').append(state.scenario().turns())
                .append(" · ").append(InfoText.sideName(state.activeSide())).append(" to act with ")
                .append(state.capAvailable()).append(" CAP");
        for (Side side : state.scenario().sides()) {
            Leader ac = state.armyCommander(side);
            long alive = state.units().stream()
                    .filter(u -> u.alive() && u.side().equals(side)).count();
            sb.append('\n').append(InfoText.sideName(side)).append(": VP ")
                    .append(EventText.vp(state.totalVp(side)))
                    .append(", base CAP ").append(state.baseCap(side))
                    .append(", stored ").append(state.capStored(side))
                    .append(", ").append(alive).append(" units")
                    .append(", AC ").append(ac == null ? "none"
                            : ac.name().replace('_', ' ') + " " + ac.rating()
                                    + " at " + HexGrid.label(ac.hex()));
        }
        sb.append("\n\nVictory: ").append(InfoText.victoryBrief(state.scenario()));
        sb.append("\n\nClick a unit, leader, baggage train or hex to inspect it here:"
                + " firepower by range, special rules and terrain rules."
                + " Scenario info and tables are in the Reference menu (and the buttons above).");
        addInfoText(sb.toString(), false, 12);
    }

    /** Title wraps instead of clipping long leader/scenario names. */
    private void setTitle(String text) {
        int width = getWidth() > 0 ? getWidth() : 408;
        titleLabel.setText("<html><div style='width:" + ((width - 24) * 10 / 13) + "px'>"
                + InfoText.escapeHtml(text) + "</div></html>");
        titleLabel.setToolTipText(text);
    }

    // ------------------------------------------------------------- pieces

    private boolean showSelectedPortrait() {
        if (controller.selectedLeader() != null) {
            Leader leader = controller.selectedLeader();
            return showPortrait(graphics.sidebarImage(leader), "Rating " + leader.rating(),
                    BoardPanel.nationalityColour(leader.nationality(), null));
        }
        if (controller.selectedUnit() != null) {
            Unit unit = controller.selectedUnit();
            return showPortrait(graphics.sidebarImage(unit),
                    unit.type().code() + " · MP " + unit.mp() + "/" + unit.startMp());
        }
        if (controller.selectedBaggage() != null) {
            return showPortrait(graphics.sidebarBaggageImage(), "Baggage train",
                    BoardPanel.nationalityColour(
                            controller.selectedBaggage().nationality(), null));
        }
        return false;
    }

    private boolean showPortrait(BufferedImage image, String caption) {
        return showPortrait(image, caption, null);
    }

    /**
     * Portrait on a backdrop colour (leader/baggage nationality colour;
     * null for an unknown nationality, which PortraitView skips).
     */
    private boolean showPortrait(BufferedImage image, String caption, Color backdrop) {
        return showPortrait(image, 0, caption, backdrop);
    }

    /** Shows the full-scale image scaled to the column; false if no image. */
    private boolean showPortrait(BufferedImage image, double rotationDegrees, String caption) {
        return showPortrait(image, rotationDegrees, caption, null);
    }

    private boolean showPortrait(BufferedImage image, double rotationDegrees,
                                 String caption, Color backdrop) {
        if (image == null) {
            portrait.clear();
            return false;
        }
        portrait.setImage(image, rotationDegrees, caption, backdrop);
        // Bounded height as well as width, top-aligned in its column
        // (BorderLayout WEST stretches it, paint caps it).
        int height = portraitHeight();
        portrait.setHeightCap(height);
        portrait.setPreferredSize(new Dimension(portraitWidth(), height));
        portrait.setMinimumSize(new Dimension(portraitWidth(), 10));
        portrait.setMaximumSize(new Dimension(portraitWidth(), height));
        portrait.setVisible(true);
        return true;
    }

    /** Wrapped info text; full text also as tooltip in case of clipping. */
    private void addInfoText(String text, boolean withPortrait, int fontSize) {
        addInfoText(text, withPortrait, fontSize, Integer.MAX_VALUE);
    }

    /**
     * As above. Text is shown in full (the thumbnail is small and the
     * panel runs the full window height, so there is room); the
     * {@code maxLines} parameter is retained for call-site compatibility
     * but no longer truncates. Full text is also the tooltip.
     */
    private void addInfoText(String text, boolean withPortrait, int fontSize, int maxLines) {
        if (text == null || text.isBlank()) return;
        int width = infoTextWidth(withPortrait);
        String display = text;
        // Swing HTML scales CSS px by ~1.3 (96/72), hence the division.
        JLabel label = new JLabel("<html><div style='width:" + (width * 10 / 13) + "px'>"
                + InfoText.escapeHtml(display).replace("\n", "<br>") + "</div></html>");
        label.setFont(new Font("SansSerif", Font.PLAIN, fontSize));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        label.setToolTipText("<html><div style='width:340px'>"
                + InfoText.escapeHtml(text).replace("\n", "<br>") + "</div></html>");
        infoColumn.add(label);
        infoColumn.add(Box.createVerticalStrut(3));
    }

    /** Firepower by range as five chips (R1/R2/R3/Close/Charge) with tooltips. */
    private void addFirepowerChips(GameState state, Unit unit) {
        JLabel heading = new JLabel("Firepower (" + unit.mp() + " MP):");
        heading.setToolTipText("Dice and hit threshold by range at current MP;"
                + " hover a chip for its sources. Before terrain/target modifiers.");
        heading.setFont(new Font("SansSerif", Font.BOLD, 11));
        heading.setAlignmentX(Component.LEFT_ALIGNMENT);
        infoColumn.add(heading);
        JPanel chips = new JPanel(new GridLayout(1, 5, 3, 0));
        chips.setAlignmentX(Component.LEFT_ALIGNMENT);
        chips.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        for (InfoText.FirepowerRow row : InfoText.firepower(state, unit)) {
            String shortLabel = switch (row.kind()) {
                case FIRE1 -> "R1";
                case FIRE2 -> "R2";
                case FIRE3 -> "R3";
                case CLOSE -> "Close";
                case CHARGE -> "Charge";
                case DEFENSIVE -> "Def";
            };
            JLabel chip = new JLabel("<html><center><b>" + shortLabel + "</b><br>"
                    + InfoText.escapeHtml(row.cellText()) + "</center></html>", JLabel.CENTER);
            chip.setFont(new Font("SansSerif", Font.PLAIN, 11));
            chip.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(new Color(0xB0B0B0)),
                    BorderFactory.createEmptyBorder(2, 1, 2, 1)));
            chip.setOpaque(true);
            chip.setBackground(row.possible() ? new Color(0xF4EFE2) : new Color(0xE8E8E8));
            if (!row.possible()) chip.setForeground(new Color(0x777777));
            chip.setToolTipText(row.tooltip());
            chips.add(chip);
        }
        infoColumn.add(chips);
        infoColumn.add(Box.createVerticalStrut(3));
    }

    /** Terrain-effect chips for a hex, each with an explanatory tooltip. */
    private void addTerrainChips(GameState state, Hex hex) {
        JPanel chips = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 2));
        chips.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel heading = new JLabel(HexGrid.label(hex) + " "
                + EventText.terrainName(state.terrainAt(hex)) + ":");
        heading.setFont(new Font("SansSerif", Font.BOLD, 11));
        chips.add(heading);
        for (InfoText.TerrainChip chipData : InfoText.terrainChips(state, hex)) {
            JLabel chip = new JLabel(chipData.label());
            chip.setFont(new Font("SansSerif", Font.PLAIN, 10));
            chip.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(new Color(0xB0B0B0)),
                    BorderFactory.createEmptyBorder(0, 3, 0, 3)));
            chip.setOpaque(true);
            chip.setBackground(new Color(0xEAF0E4));
            chip.setToolTipText("<html><div style='width:230px'>"
                    + InfoText.escapeHtml(chipData.tooltip()) + "</div></html>");
            chips.add(chip);
        }
        infoColumn.add(chips);
    }

    /**
     * Fixed-height strip under the info: stack selector buttons when the
     * selected hex holds several pieces, otherwise a one-line occupant
     * summary / hint. Height never changes, so nothing below shifts.
     */
    private void rebuildStackStrip(GameState state) {
        stackStrip.removeAll();
        Hex hex = controller.selectedHex();
        if (hex == null && controller.selectedUnit() != null) hex = controller.selectedUnit().hex();
        if (hex == null && controller.selectedLeader() != null) hex = controller.selectedLeader().hex();
        if (hex == null && controller.selectedBaggage() != null) hex = controller.selectedBaggage().hex();
        if (hex == null) {
            stackStrip.add(hintLabel("Stack: —"));
            return;
        }
        List<String> pieces = controller.piecesAt(hex);
        if (pieces.size() <= 1) {
            stackStrip.add(hintLabel(pieces.isEmpty()
                    ? "Stack at " + HexGrid.label(hex) + ": empty"
                    : "Stack at " + HexGrid.label(hex) + ": 1 piece"));
            return;
        }
        stackStrip.add(hintLabel("Stack " + HexGrid.label(hex) + ":"));
        for (String piece : pieces) {
            int id = Integer.parseInt(piece.substring(1));
            String text;
            boolean isSelected;
            if (piece.startsWith("U")) {
                Unit u = state.unitById(id);
                text = (u.name() == null ? u.type().code() + " #" + id : u.name())
                        + " MP" + u.mp()
                        + (u.actedThisTurn() ? " ✓" : "");
                isSelected = controller.selectedUnit() != null && controller.selectedUnit().id() == id;
            } else if (piece.startsWith("B")) {
                text = "Baggage #" + id;
                isSelected = controller.selectedBaggage() != null
                        && controller.selectedBaggage().id() == id;
            } else {
                Leader l = state.leaderById(id);
                text = l.name().replace('_', ' ') + " " + l.rating()
                        + (l.actedThisTurn() ? " ✓" : "");
                isSelected = controller.selectedLeader() != null
                        && controller.selectedLeader().id() == id;
            }
            JButton button = new JButton(text);
            button.setFont(new Font("SansSerif", Font.PLAIN, 11));
            button.setMargin(new java.awt.Insets(1, 5, 1, 5));
            button.setEnabled(!isSelected);
            button.setToolTipText("Select this piece (or click the hex again to cycle the stack)");
            button.addActionListener(e -> {
                if (piece.startsWith("U")) controller.selectUnit(id);
                else if (piece.startsWith("B")) controller.selectBaggage(id);
                else controller.selectLeader(id);
            });
            stackStrip.add(button);
        }
    }

    private static JLabel hintLabel(String text) {
        JLabel label = new JLabel(text);
        label.setFont(new Font("SansSerif", Font.PLAIN, 11));
        label.setForeground(new Color(0x555555));
        return label;
    }

    /**
     * Full-scale portrait/icon/terrain image, scaled to fit its column
     * (never cropped), with a caption. Hidden entirely when no image is
     * available (placeholder mode), giving the text the full width.
     */
    private static final class PortraitView extends JComponent {
        private BufferedImage image;
        private Color backdrop;
        private double rotationDegrees;
        private int heightCap = PORTRAIT_MIN_HEIGHT;
        private final JLabel caption = new JLabel("", JLabel.CENTER);

        void setHeightCap(int heightCap) {
            this.heightCap = heightCap;
        }

        PortraitView() {
            // Caption is painted directly under the thumbnail (the
            // column stretches to the context height, so a SOUTH label
            // would end up far below the image).
            caption.setFont(new Font("SansSerif", Font.BOLD, 11));
            setVisible(false);
        }

        void setImage(BufferedImage image, double rotationDegrees, String captionText,
                      Color backdrop) {
            this.image = image;
            this.backdrop = backdrop;
            this.rotationDegrees = rotationDegrees;
            caption.setText(captionText);
            repaint();
        }

        void clear() {
            image = null;
            backdrop = null;
            setVisible(false);
            setPreferredSize(new Dimension(0, 0));
            setMinimumSize(new Dimension(0, 0));
        }

        @Override protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (image == null) return;
            int captionHeight = caption.getPreferredSize().height;
            int boxW = getWidth();
            int boxH = Math.max(1, Math.min(getHeight(), heightCap) - captionHeight);
            // Rotated terrain tiles need the diagonal to fit.
            double rad = Math.toRadians(rotationDegrees);
            double cos = Math.abs(Math.cos(rad)), sin = Math.abs(Math.sin(rad));
            double rotatedW = image.getWidth() * cos + image.getHeight() * sin;
            double rotatedH = image.getWidth() * sin + image.getHeight() * cos;
            double scale = Math.min((double) boxW / rotatedW, (double) boxH / rotatedH);
            int w = Math.max(1, (int) Math.round(image.getWidth() * scale));
            int h = Math.max(1, (int) Math.round(image.getHeight() * scale));
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                if (backdrop != null) {
                    // Nationality-colour backdrop behind the portrait,
                    // matching the leader/baggage counter on the board.
                    g2.setColor(backdrop);
                    g2.fillRoundRect(0, 0, boxW, boxH, 10, 10);
                }
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                        RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g2.translate(boxW / 2.0, boxH / 2.0);
                g2.rotate(rad);
                g2.drawImage(image, -w / 2, -h / 2, w, h, null);
                g2.rotate(-rad);
                g2.translate(-boxW / 2.0, -boxH / 2.0);
                g2.setFont(caption.getFont());
                g2.setColor(getForeground());
                String text = caption.getText();
                int textW = g2.getFontMetrics().stringWidth(text);
                g2.drawString(text, Math.max(0, (boxW - textW) / 2),
                        boxH + captionHeight - 3);
            } finally {
                g2.dispose();
            }
        }
    }
}
