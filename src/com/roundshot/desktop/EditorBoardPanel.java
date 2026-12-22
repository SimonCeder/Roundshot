package com.roundshot.desktop;

import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Leader;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.Side;
import com.roundshot.core.TerrainType;
import com.roundshot.data.ScenarioDraft;

import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * The scenario editor's board: the game board's geometry, terrain art,
 * placeholder marks, counter cells and colours ({@link BoardPanel},
 * {@link GraphicsAssets}) drawn from a {@link ScenarioDraft} instead of a
 * GameState, because a draft under construction may be invalid (no Army
 * Commander yet, an overstacked hex) and so may have no game state at
 * all. Everything the file can place on a hex is visible: terrain with
 * entrenchment facing, VP value, exit / fortified-city / overstack
 * markers, and every unit, leader and baggage train (a "+n" counter
 * past six pieces, the full hex always listed beside the board).
 *
 * <p>The view starts fitted to the whole 113-hex board; the mouse wheel
 * zooms in on the cursor (up to {@value #MAX_ZOOM}x, never out past the
 * fit) and dragging with the middle button pans. Clicks and drags are
 * reported as hexes and the editor decides what the current tool does;
 * hex picking goes through the same transform, so it stays exact at
 * every zoom level.
 */
final class EditorBoardPanel extends JPanel {

    interface Listener {
        /** @param drag true for hexes entered with the button held down */
        void hexTouched(Hex hex, boolean rightButton, boolean drag);
    }

    private static final Color BACKGROUND = new Color(0x2E2A24);
    private static final Color HEX_OUTLINE = new Color(0x544A38);
    private static final double TERRAIN_BLEED = 1.5;

    static final double MAX_ZOOM = 8.0;

    private final Supplier<ScenarioDraft> draft;
    private final Supplier<Hex> selectedHex;
    private final Listener listener;
    private final GraphicsAssets graphics = GraphicsAssets.load();
    private double scale = 1.0;
    private double offsetX;
    private double offsetY;
    private Hex lastDragHex;
    /** 1.0 fits the whole board; the wheel raises it, anchored on the cursor. */
    private double zoom = 1.0;
    /** Pan in screen pixels, on top of the centred fit; zero at zoom 1. */
    private double panX;
    private double panY;
    private boolean panning;
    private int panDragX;
    private int panDragY;

    EditorBoardPanel(Supplier<ScenarioDraft> draft, Supplier<Hex> selectedHex,
                     Listener listener) {
        this.draft = draft;
        this.selectedHex = selectedHex;
        this.listener = listener;
        setBackground(BACKGROUND);
        setOpaque(true);
        setPreferredSize(BoardPanel.preferredBoardSize());
        setToolTipText("");
        MouseAdapter mouse = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) {
                if (SwingUtilities.isMiddleMouseButton(e)) {
                    panning = true;
                    panDragX = e.getX();
                    panDragY = e.getY();
                    setCursor(java.awt.Cursor.getPredefinedCursor(
                            java.awt.Cursor.MOVE_CURSOR));
                    return;
                }
                Hex hex = hexAt(e.getX(), e.getY());
                lastDragHex = hex;
                if (hex != null) {
                    listener.hexTouched(hex, SwingUtilities.isRightMouseButton(e), false);
                }
            }
            @Override public void mouseDragged(MouseEvent e) {
                if (panning) {
                    panBy(e.getX() - panDragX, e.getY() - panDragY);
                    panDragX = e.getX();
                    panDragY = e.getY();
                    return;
                }
                Hex hex = hexAt(e.getX(), e.getY());
                if (hex != null && !hex.equals(lastDragHex)) {
                    lastDragHex = hex;
                    listener.hexTouched(hex, SwingUtilities.isRightMouseButton(e), true);
                }
            }
            @Override public void mouseReleased(MouseEvent e) {
                lastDragHex = null;
                if (panning) {
                    panning = false;
                    setCursor(null);
                }
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        addMouseWheelListener(e -> {
            zoomAt(e.getX(), e.getY(),
                    Math.exp(-e.getPreciseWheelRotation() * 0.12));
            e.consume();
        });
    }

    double zoom() { return zoom; }
    double panX() { return panX; }
    double panY() { return panY; }

    /** Back to the fitted whole-board view. */
    void resetView() {
        zoom = 1.0;
        panX = 0;
        panY = 0;
        repaint();
    }

    /**
     * Zooms by {@code factor} around a panel pixel, so the hex under the
     * cursor stays under the cursor. Zooming back out to the fit recentres.
     */
    void zoomAt(int x, int y, double factor) {
        computeView();
        double boardX = (x - offsetX) / scale;
        double boardY = (y - offsetY) / scale;
        double newZoom = Math.max(1.0, Math.min(MAX_ZOOM, zoom * factor));
        if (newZoom == zoom) return;
        zoom = newZoom;
        if (zoom == 1.0) {
            panX = 0;
            panY = 0;
        }
        computeView();
        panX += x - (offsetX + boardX * scale);
        panY += y - (offsetY + boardY * scale);
        clampPan();
        repaint();
    }

    /** Pans by a screen-pixel delta (middle-button drag); a fitted board cannot pan. */
    void panBy(int dx, int dy) {
        if (zoom == 1.0) return;
        panX += dx;
        panY += dy;
        clampPan();
        repaint();
    }

    private void clampPan() {
        Dimension board = BoardPanel.preferredBoardSize();
        computeView();
        double maxX = board.width * scale;
        double maxY = board.height * scale;
        panX = Math.max(-maxX, Math.min(maxX, panX));
        panY = Math.max(-maxY, Math.min(maxY, panY));
    }

    /** Hex under a panel pixel, or null off the board. */
    Hex hexAt(int x, int y) {
        computeView();
        return BoardPanel.hexAtPoint((int) Math.round((x - offsetX) / scale),
                (int) Math.round((y - offsetY) / scale));
    }

    private void computeView() {
        Dimension board = BoardPanel.preferredBoardSize();
        int w = Math.max(1, getWidth());
        int h = Math.max(1, getHeight());
        scale = Math.min(w / (double) board.width, h / (double) board.height) * zoom;
        offsetX = (w - board.width * scale) / 2.0 + panX;
        offsetY = (h - board.height * scale) / 2.0 + panY;
    }

    @Override public String getToolTipText(MouseEvent e) {
        Hex hex = hexAt(e.getX(), e.getY());
        if (hex == null) return null;
        ScenarioDraft d = draft.get();
        StringBuilder sb = new StringBuilder("<html><b>")
                .append(HexGrid.label(hex)).append("</b> ")
                .append(title(d.terrainAt(hex).name()));
        ScenarioDef.TerrainPlacement p = d.terrain().get(hex);
        if (p != null && p.facing() != null) {
            sb.append(", works facing ").append(HexGrid.directionName(p.facing()));
        }
        Double vp = d.vpHexes().get(hex);
        if (vp != null) sb.append(", ").append(EventText.vp(vp)).append(" VP hex");
        if (d.overstackHexes().contains(hex)) sb.append(", overstack");
        if (d.fortifiedCityHexes().contains(hex)) sb.append(", fortified city");
        for (ScenarioDef.ExitHex exit : d.exitHexes()) {
            if (exit.hex().equals(hex)) sb.append(", exit hex for ").append(exit.side());
        }
        for (ScenarioDef.UnitSpec u : d.unitsAt(hex)) {
            sb.append("<br>").append(escape(unitLabel(u)));
        }
        for (ScenarioDef.LeaderSpec l : d.leadersAt(hex)) {
            sb.append("<br>").append(escape(leaderLabel(l)));
        }
        for (ScenarioDef.BaggageSpec b : d.baggageAt(hex)) {
            sb.append("<br>").append(escape(baggageLabel(b)));
        }
        return sb.append("</html>").toString();
    }

    static String unitLabel(ScenarioDef.UnitSpec u) {
        return u.side() + " " + u.type().code() + " MP " + u.mp()
                + " VP " + EventText.vp(u.vp()) + " " + u.nationality()
                + (u.name() == null ? "" : " — " + u.name())
                + (u.specific() ? " (specific)" : "");
    }

    static String leaderLabel(ScenarioDef.LeaderSpec l) {
        return l.side() + " " + l.name().replace('_', ' ')
                + (l.role() == Leader.Role.ARMY_COMMANDER ? " (Army Commander" : " (subordinate")
                + " " + l.rating() + "/" + l.subordinateRating() + ", " + l.nationality()
                + (l.charismatic() ? ", charismatic" : "")
                + (l.foreignLeaderExempt() ? ", foreign-leader exempt" : "") + ")";
    }

    static String baggageLabel(ScenarioDef.BaggageSpec b) {
        return b.side() + " baggage train VP " + EventText.vp(b.vp()) + " " + b.nationality();
    }

    private static String title(String token) {
        String lower = token.toLowerCase().replace('_', ' ');
        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // ------------------------------------------------------------- painting

    @Override protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            computeView();
            g2.translate(offsetX, offsetY);
            g2.scale(scale, scale);
            ScenarioDraft d = draft.get();
            for (Hex hex : HexGrid.allHexes()) drawHex(g2, d, hex);
            for (Hex hex : HexGrid.allHexes()) drawPieces(g2, d, hex);
            Hex selected = selectedHex.get();
            if (selected != null && HexGrid.onBoard(selected)) {
                Point2D.Double c = BoardPanel.centre(selected);
                g2.setColor(new Color(0xFFD23C));
                g2.setStroke(new BasicStroke(3f));
                g2.draw(BoardPanel.hexPath(c.x, c.y, BoardPanel.HEX_SIZE - 1.5));
            }
        } finally {
            g2.dispose();
        }
    }

    private void drawHex(Graphics2D g2, ScenarioDraft d, Hex hex) {
        Point2D.Double c = BoardPanel.centre(hex);
        Path2D.Double path = BoardPanel.hexPath(c.x, c.y, BoardPanel.HEX_SIZE);
        TerrainType terrain = d.terrainAt(hex);
        ScenarioDef.TerrainPlacement placement = d.terrain().get(hex);
        Integer facing = placement == null ? null : placement.facing();
        GraphicsAssets.TerrainArt art = graphics.terrainArt(d::terrainAt, facing, hex);
        Color underFill = BoardPanel.terrainColour(terrain);
        g2.setColor(art == null ? underFill : underFill.darker());
        g2.fill(path);
        if (art != null) {
            // As the game board: tile over the exact hex box plus bleed,
            // clipped to the hex, rotated for rivers and entrenchments.
            Shape oldClip = g2.getClip();
            g2.clip(path);
            BufferedImage tile = art.image();
            double w = Math.sqrt(3) * BoardPanel.HEX_SIZE + 2 * TERRAIN_BLEED;
            double h = 2 * BoardPanel.HEX_SIZE + 2 * TERRAIN_BLEED;
            AffineTransform transform = new AffineTransform();
            transform.translate(c.x, c.y);
            transform.rotate(Math.toRadians(art.rotationDegrees()));
            transform.scale(w / tile.getWidth(), h / tile.getHeight());
            transform.translate(-tile.getWidth() / 2.0, -tile.getHeight() / 2.0);
            g2.drawImage(tile, transform, null);
            g2.setClip(oldClip);
            if (terrain == TerrainType.ENTRENCHMENT && facing != null) {
                BoardPanel.drawEntrenchmentSides(g2, c, facing);
            }
        } else {
            BoardPanel.drawTerrainMarks(g2, path, c, terrain, facing);
        }
        g2.setColor(HEX_OUTLINE);
        g2.setStroke(new BasicStroke(1.1f));
        g2.draw(path);

        // Coordinate, and the terrain word above it on non-clear hexes:
        // in the editor the terrain must read even where the art is busy.
        String label = HexGrid.label(hex);
        String abbrev = EventText.terrainAbbrev(terrain);
        g2.setFont(new Font("SansSerif", Font.BOLD, 10));
        int width = g2.getFontMetrics().stringWidth(label);
        if (!abbrev.isEmpty()) {
            g2.setFont(new Font("SansSerif", Font.BOLD, 9));
            width = Math.max(width, g2.getFontMetrics().stringWidth(abbrev));
        }
        int top = (int) Math.round(c.y) + (abbrev.isEmpty() ? 23 : 12);
        Shape labelClip = g2.getClip();
        g2.clip(path);
        g2.setColor(new Color(255, 252, 240, 205));
        g2.fillRoundRect((int) Math.round(c.x - (width + 6) / 2.0), top,
                width + 6, (int) Math.round(c.y) + 35 - top, 6, 6);
        g2.setClip(labelClip);
        g2.setColor(new Color(0x33291A));
        if (!abbrev.isEmpty()) {
            g2.setFont(new Font("SansSerif", Font.BOLD, 9));
            centred(g2, abbrev, c.x, c.y + 21);
        }
        g2.setFont(new Font("SansSerif", Font.BOLD, 10));
        centred(g2, label, c.x, c.y + 32);

        Double vp = d.vpHexes().get(hex);
        if (vp != null) {
            int mx = (int) c.x + 13;
            int my = (int) c.y - 28;
            g2.setColor(new Color(0xD9A91F));
            g2.fillOval(mx, my, 17, 15);
            g2.setColor(new Color(0x5A4300));
            g2.setStroke(new BasicStroke(1.2f));
            g2.drawOval(mx, my, 17, 15);
            g2.setFont(new Font("SansSerif", Font.BOLD, 9));
            centred(g2, EventText.vp(vp), mx + 8.5, my + 11);
        }
        List<String> markers = new ArrayList<>();
        if (d.exitHexes().stream().anyMatch(e -> e.hex().equals(hex))) markers.add("EXIT");
        if (d.fortifiedCityHexes().contains(hex)) markers.add("FORT. CITY");
        if (d.overstackHexes().contains(hex)) markers.add("OVERSTACK");
        int my = (int) c.y - 28;
        for (String marker : markers) {
            g2.setFont(new Font("SansSerif", Font.BOLD, 7));
            int w = g2.getFontMetrics().stringWidth(marker) + 5;
            int mx = (int) c.x - 31;
            g2.setColor(new Color(0xFFF3C4));
            g2.fillRoundRect(mx, my, w, 11, 4, 4);
            g2.setColor(new Color(0x5A4300));
            g2.setStroke(new BasicStroke(1f));
            g2.drawRoundRect(mx, my, w, 11, 4, 4);
            g2.drawString(marker, mx + 2, my + 9);
            my += 12;
        }
    }

    private void drawPieces(Graphics2D g2, ScenarioDraft d, Hex hex) {
        List<Object> pieces = new ArrayList<>();
        pieces.addAll(d.unitsAt(hex));
        pieces.addAll(d.leadersAt(hex));
        pieces.addAll(d.baggageAt(hex));
        if (pieces.isEmpty()) return;
        Point2D.Double c = BoardPanel.centre(hex);
        List<Rectangle> cells = BoardPanel.counterCells(pieces.size());
        int shown = Math.min(pieces.size(), cells.size());
        for (int i = 0; i < shown; i++) {
            Rectangle cell = cells.get(i);
            Rectangle r = new Rectangle((int) c.x + cell.x, (int) c.y + cell.y,
                    cell.width, cell.height);
            if (i == cells.size() - 1 && pieces.size() > cells.size()) {
                g2.setColor(new Color(0x3A332A));
                g2.fillRoundRect(r.x, r.y, r.width, r.height, 7, 7);
                g2.setColor(Color.WHITE);
                g2.setFont(new Font("SansSerif", Font.BOLD, 11));
                centred(g2, "+" + (pieces.size() - i), r.x + r.width / 2.0,
                        r.y + r.height / 2.0 + 4);
            } else if (pieces.get(i) instanceof ScenarioDef.UnitSpec u) {
                drawCounter(g2, d, r, u.side(), u.nationality(), graphics.counter(u.type()),
                        u.type().code(), u.type().code() + " " + u.mp()
                                + (r.width >= 29 ? " · " + EventText.vp(u.vp()) : ""),
                        u.name() != null);
            } else if (pieces.get(i) instanceof ScenarioDef.LeaderSpec l) {
                drawCounter(g2, d, r, l.side(), l.nationality(),
                        graphics.leaderCounter(l.name(), l.rating()),
                        initials(l.name()),
                        (l.role() == Leader.Role.ARMY_COMMANDER ? "★" : "") + l.rating()
                                + (r.width >= 40 ? " " + shorten(l.name().replace('_', ' '), 9) : ""),
                        false);
            } else if (pieces.get(i) instanceof ScenarioDef.BaggageSpec b) {
                drawCounter(g2, d, r, b.side(), b.nationality(), graphics.baggageImage(),
                        "BAG", "BAG " + EventText.vp(b.vp()), false);
            }
        }
    }

    /**
     * One counter in the game board's language: nationality colour, the
     * clean-room icon or portrait, a readable strip underneath (the art
     * never costs legibility), side-colour border. A gold dot marks a
     * named unit, whose name is in the tooltip and the hex list.
     */
    private void drawCounter(Graphics2D g2, ScenarioDraft d, Rectangle r, Side side,
                             String nationality, BufferedImage image, String fallback,
                             String strip, boolean named) {
        Color sideColour = sideColour(d, side);
        Color fill = BoardPanel.nationalityColour(nationality, sideColour);
        g2.setColor(fill);
        g2.fillRoundRect(r.x, r.y, r.width, r.height, 7, 7);
        int stripHeight = 11;
        if (image != null) {
            Shape oldClip = g2.getClip();
            g2.clip(new java.awt.geom.RoundRectangle2D.Double(
                    r.x, r.y, r.width, r.height - stripHeight + 3, 7, 7));
            double boxW = r.width;
            double boxH = r.height - stripHeight + 3;
            double fit = Math.min(boxW / image.getWidth(), boxH / image.getHeight());
            int w = Math.max(1, (int) Math.round(image.getWidth() * fit));
            int h = Math.max(1, (int) Math.round(image.getHeight() * fit));
            g2.drawImage(image, r.x + (r.width - w) / 2, r.y + (int) (boxH - h) / 2,
                    w, h, null);
            g2.setClip(oldClip);
        } else {
            g2.setColor(BoardPanel.readableTextOn(fill));
            g2.setFont(new Font("SansSerif", Font.BOLD, r.width >= 29 ? 12 : 9));
            centred(g2, fallback, r.x + r.width / 2.0,
                    r.y + (r.height - stripHeight) / 2.0 + 4);
        }
        g2.setColor(new Color(255, 252, 240, 235));
        g2.fillRoundRect(r.x + 1, r.y + r.height - stripHeight, r.width - 2,
                stripHeight - 1, 5, 5);
        g2.setColor(new Color(0x241C10));
        g2.setFont(new Font("SansSerif", Font.BOLD, r.width >= 29 ? 9 : 7));
        centred(g2, fit(g2, strip, r.width - 3), r.x + r.width / 2.0, r.y + r.height - 2.5);
        g2.setColor(sideColour);
        g2.setStroke(new BasicStroke(2f));
        g2.drawRoundRect(r.x, r.y, r.width, r.height, 7, 7);
        if (named) {
            g2.setColor(new Color(0xD9A91F));
            g2.fillOval(r.x + r.width - 7, r.y + 1, 6, 6);
            g2.setColor(new Color(0x5A4300));
            g2.setStroke(new BasicStroke(1f));
            g2.drawOval(r.x + r.width - 7, r.y + 1, 6, 6);
        }
    }

    private static Color sideColour(ScenarioDraft d, Side side) {
        int index = d.sides().indexOf(side);
        return BoardPanel.SIDE_COLORS[(index < 0 ? 0 : index) % BoardPanel.SIDE_COLORS.length];
    }

    private static String initials(String name) {
        StringBuilder out = new StringBuilder();
        for (String part : name.replace('_', ' ').split(" ")) {
            if (!part.isEmpty() && Character.isUpperCase(part.charAt(0))) {
                out.append(part.charAt(0));
                if (out.length() == 2) break;
            }
        }
        return out.length() == 0 ? "L" : out.toString();
    }

    private static String shorten(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }

    private static String fit(Graphics2D g2, String text, int width) {
        FontMetrics fm = g2.getFontMetrics();
        String out = text;
        while (out.length() > 1 && fm.stringWidth(out) > width) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    private static void centred(Graphics2D g2, String text, double cx, double baseline) {
        g2.drawString(text, (int) Math.round(cx - g2.getFontMetrics().stringWidth(text) / 2.0),
                (int) Math.round(baseline));
    }
}
