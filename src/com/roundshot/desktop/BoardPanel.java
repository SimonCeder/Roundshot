package com.roundshot.desktop;

import com.roundshot.core.BaggageTrain;
import com.roundshot.core.GameState;
import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Leader;
import com.roundshot.core.PendingDecision;
import com.roundshot.core.Side;
import com.roundshot.core.TerrainType;
import com.roundshot.core.Unit;

import javax.swing.JPanel;
import javax.swing.Timer;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * The 113-hex board with placeholder counters drawn in code.
 *
 * <p>Geometry: core uses odd-r offset coordinates (HexGrid, VERIFIED against
 * map PDF 2026-12-12), the pointy-top hex layout: printed odd rows hold
 * A..M, printed even rows are shifted right by half a hex and hold A..L
 * only (M2/M4/M6/M8 do not exist and are not drawn). Centres are
 * x = ORIGIN_X + sqrt(3)*S*(col + 0.5*(row&1)), y = ORIGIN_Y + 1.5*S*row
 * with col/row zero-based from HexGrid, so every core neighbour is exactly
 * sqrt(3)*S pixels away and the pointy-top polygons tile without gaps.
 * --render-test verifies neighbour distances, click round-trips, the
 * 113-hex count and that the would-be M2 centre clicks as no hex.
 *
 * <p>Terrain art fills its hex edge to edge at every zoom: hexes are
 * painted as exact double-precision paths (integer-rounded polygons
 * left 0-1 board-px gaps between neighbours, which the pan/zoom
 * transform then magnified), the tile image is drawn over the hex
 * bounding box plus a small bleed and clipped to the hex path (so any
 * pale rim in a slice falls outside the clip), images are sampled
 * bilinearly (the Graphics2D default, nearest-neighbour, picked out
 * single pale edge pixels when downscaling a 346 px tile to a 64 px
 * hex), and the board backdrop is dark, never white.
 *
 * <p>Clean-room graphics (original art sliced into assets/cleanroom/) are
 * the default look when present; code-drawn
 * placeholders are forced with --placeholder-graphics and remain the
 * per-image fallback (see GraphicsAssets / docs/GRAPHICS.md). Readability
 * is kept in every mode: type code + MP badge on unit counters, name +
 * rating on leaders, and a light-backed label block centred at the bottom
 * of every hex holding the terrain abbreviation (when the hex is not
 * clear) directly above the high-contrast hex coordinate.
 */
final class BoardPanel extends JPanel {
    static final double HEX_SIZE = 37.0;
    private static final double ORIGIN_X = 50.0;
    private static final double ORIGIN_Y = 50.0;
    /** Board backdrop around the hex field: dark, so gaps never read white. */
    private static final Color BACKGROUND = new Color(0x2E2A24);
    private static final Color HEX_OUTLINE = new Color(0x544A38);
    /**
     * How far (board px) a terrain tile is drawn past its hex bounding
     * box before being clipped to the hex path. Covers antialiasing at
     * the shared edge and pushes any residual pale rim in a slice
     * outside the clip, at any zoom.
     */
    private static final double TERRAIN_BLEED = 1.5;

    /**
     * Interactive viewport: the board is drawn through a pan/zoom transform
     * instead of a JScrollPane, so no scrollbars can appear. The view fits
     * the whole board on first paint and is then panned by dragging and
     * zoomed around the mouse pointer with the wheel.
     */
    private static final double MIN_ZOOM = 0.3;
    private static final double MAX_ZOOM = 4.0;
    private static final double WHEEL_ZOOM_BASE = 1.15;
    private static final int FIT_PADDING = 12;
    private static final int DRAG_THRESHOLD = 3;
    private static final double PAN_MARGIN = 80.0;

    /**
     * Bottom label block geometry, as offsets from the hex centre. The
     * coordinate baseline sits just above the bottom vertex (centre + 37):
     * at +32 the narrowing pointy-top hex is still ~17 px wide, enough for
     * the widest two-character coordinate at 10 pt bold, and the glyph tops
     * (~+25) clear the bottom edge (+22) of even a 3-6 piece counter stack,
     * so the coordinate stays readable under any stack. The terrain
     * abbreviation is centred on the line directly above it; its glyph tops
     * (~+14) clear a single counter's bottom edge (+14, see counterCells).
     * verifyGeometry locks these relationships in.
     */
    private static final int COORD_BASELINE_DY = 32;
    private static final int TERRAIN_BASELINE_DY = 21;
    private static final int LABEL_BLOCK_BOTTOM_DY = 35;
    private static final int LABEL_BLOCK_TOP_PAD = 9;

    /** Counter colours by scenario side index (first side, second side, ...). */
    static final Color[] SIDE_COLORS = {
            new Color(0x8A3324), // rust red
            new Color(0x2E4A7A), // blue
            new Color(0x3E6B35), // green
            new Color(0x5B3A7A), // purple
    };

    private final GameController controller;
    private final GraphicsAssets graphics = GraphicsAssets.load();
    /** ~60 fps animation clock; idle (no repaint) when nothing plays. */
    private final Timer animationTimer;
    private long lastAnimationTick;
    /** Cached static terrain layer (hexes, tiles, labels) at the
     *  current zoom: repainting 113 bilinear-scaled 346x400 tiles
     *  every animation frame was the frame-time bottleneck. */
    private BufferedImage terrainLayer;
    private String terrainLayerKey;
    private Hex hoverHex;

    // Display settings (View -> Settings..., persisted by Main).
    // Defaults are the historical behaviour: counters, hex grid,
    // hex numbers and terrain labels all on. -Droundshot.miniatures=true
    // remains as an initial override for the board style.
    private boolean miniatures = Boolean.getBoolean("roundshot.miniatures");
    private boolean showGrid = true;
    private boolean showHexNumbers = true;
    private boolean showTerrainLabels = true;

    boolean miniatures() { return miniatures; }
    boolean showGrid() { return showGrid; }
    boolean showHexNumbers() { return showHexNumbers; }
    boolean showTerrainLabels() { return showTerrainLabels; }

    void setMiniatures(boolean on) {
        if (miniatures != on) { miniatures = on; repaint(); }
    }
    void setShowGrid(boolean on) {
        if (showGrid != on) { showGrid = on; terrainLayerKey = null; repaint(); }
    }
    void setShowHexNumbers(boolean on) {
        if (showHexNumbers != on) {
            showHexNumbers = on; terrainLayerKey = null; repaint();
        }
    }
    void setShowTerrainLabels(boolean on) {
        if (showTerrainLabels != on) {
            showTerrainLabels = on; terrainLayerKey = null; repaint();
        }
    }

    /**
     * Scenario-list map preview: when set, this panel renders the given
     * (initial) state instead of the controller's live game, stripped
     * for legibility at the preview's small size regardless of the
     * display settings: no terrain labels, hex numbers or text
     * markers, a faint hex grid, and simplified counters (icon or
     * portrait on the nationality colour, side-colour border, no
     * MP/VP/name/rating text) even in miniatures board style. No
     * highlights, paths, animation or mouse interaction; the view
     * always fits the whole board.
     */
    private GameState previewState;

    void setPreviewState(GameState state) {
        previewState = state;
        hoverHex = null;
        setToolTipText(null);
        viewInitialized = false;
        userAdjustedView = false;
        repaint();
    }

    boolean isPreview() { return previewState != null; }

    /** Copies another board's display settings (preview follows the game board). */
    void copyDisplaySettingsFrom(BoardPanel other) {
        setMiniatures(other.miniatures());
        setShowGrid(other.showGrid());
        setShowHexNumbers(other.showHexNumbers());
        setShowTerrainLabels(other.showTerrainLabels());
    }

    private double zoom = 1.0;
    private double panX;
    private double panY;
    private boolean viewInitialized;
    private boolean userAdjustedView;
    private boolean panning;
    private boolean dragMoved;
    private int dragStartX;
    private int dragStartY;
    private double dragStartPanX;
    private double dragStartPanY;

    BoardPanel(GameController controller) {
        this.controller = controller;
        this.animationTimer = new Timer(16, e -> {
            long now = System.nanoTime();
            long dt = lastAnimationTick == 0 ? 16
                    : Math.min(500, (now - lastAnimationTick) / 1_000_000);
            lastAnimationTick = now;
            if (controller.animationPlaying()) {
                // Real elapsed time, not a fixed 16 ms: when painting
                // takes longer than the tick, frames drop instead of
                // the whole animation stretching (owner report:
                // animations much slower on his machine than preview).
                controller.advanceAnimation(Math.max(1, dt));
                repaint();
            }
        });
        setBackground(BACKGROUND);
        setOpaque(true);
        setFocusable(true);
        setPreferredSize(preferredBoardSize());
        addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) {
                if (previewState != null) return;
                requestFocusInWindow();
                ensureViewInitialized();
                dragMoved = false;
                panning = e.getButton() == MouseEvent.BUTTON1
                        || e.getButton() == MouseEvent.BUTTON2;
                if (panning) {
                    dragStartX = e.getX();
                    dragStartY = e.getY();
                    dragStartPanX = panX;
                    dragStartPanY = panY;
                }
            }

            @Override public void mouseReleased(MouseEvent e) {
                if (panning) {
                    panning = false;
                    setCursor(Cursor.getDefaultCursor());
                }
            }

            @Override public void mouseClicked(MouseEvent e) {
                if (previewState != null) return;
                requestFocusInWindow();
                if (dragMoved) {
                    // The press was a pan gesture, not a board click.
                    dragMoved = false;
                    return;
                }
                if (controller.animationPlaying()
                        && e.getButton() == MouseEvent.BUTTON1) {
                    // Click skips the current animation step instead of
                    // selecting through it; pan-drag still works.
                    controller.skipAnimationStep();
                    repaint();
                    return;
                }
                Hex hex = hexAtViewPoint(e.getX(), e.getY());
                if (e.getButton() == MouseEvent.BUTTON3) {
                    // One right-click deselects everything at once: armed
                    // action, chosen category (even mid-skirmish) and the
                    // piece selection.
                    controller.clearSelection();
                    return;
                }
                if (hex != null) controller.clickHex(hex);
            }

            @Override public void mouseExited(MouseEvent e) {
                hoverHex = null;
                if (previewState == null) controller.setHoverHex(null);
                repaint();
            }
        });
        addMouseMotionListener(new MouseAdapter() {
            @Override public void mouseMoved(MouseEvent e) {
                if (previewState != null) return;
                updateHover(e.getX(), e.getY());
            }

            @Override public void mouseDragged(MouseEvent e) {
                if (!panning) return;
                int dx = e.getX() - dragStartX;
                int dy = e.getY() - dragStartY;
                if (!dragMoved && Math.hypot(dx, dy) < DRAG_THRESHOLD) return;
                if (!dragMoved) {
                    dragMoved = true;
                    hoverHex = null;
                    controller.setHoverHex(null);
                    setToolTipText(null);
                    setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
                }
                panX = dragStartPanX + dx;
                panY = dragStartPanY + dy;
                userAdjustedView = true;
                clampPan();
                repaint();
            }
        });
        addMouseWheelListener(e -> {
            if (previewState != null) return;
            double rotation = e.getPreciseWheelRotation();
            if (rotation == 0) return;
            zoomAt(Math.pow(WHEEL_ZOOM_BASE, -rotation), e.getX(), e.getY());
            updateHover(e.getX(), e.getY());
            e.consume();
        });
        addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent e) {
                if (!viewInitialized) return;
                if (userAdjustedView) {
                    clampPan();
                } else {
                    fitBoardToViewport();
                }
                repaint();
            }
        });
        addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent e) {
                if (previewState != null) return;
                switch (e.getKeyCode()) {
                    case KeyEvent.VK_ESCAPE -> controller.cancelArmed();
                    case KeyEvent.VK_ENTER -> {
                        if (controller.armed() != null) controller.confirmArmed();
                    }
                    case KeyEvent.VK_V -> controller.cycleArmedPath();
                    case KeyEvent.VK_SPACE -> {
                        if (controller.animationPlaying()) {
                            controller.skipAnimationStep();
                            repaint();
                        }
                    }
                    default -> { }
                }
            }
        });
    }

    /**
     * Starts the animation clock. Called only by the real frame: the
     * Swing timer thread is non-daemon, so headless render tests (which
     * seek frames deterministically) must never start it.
     */
    void startAnimationClock() {
        if (!animationTimer.isRunning()) animationTimer.start();
    }

    private static String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // ------------------------------------------------------------- viewport

    /** Pixel bounds of the drawn board in board coordinates. */
    private static Rectangle2D boardBounds() {
        double halfWidth = Math.sqrt(3) / 2 * HEX_SIZE;
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        for (Hex h : HexGrid.allHexes()) {
            Point2D.Double c = centre(h);
            minX = Math.min(minX, c.x - halfWidth);
            maxX = Math.max(maxX, c.x + halfWidth);
            minY = Math.min(minY, c.y - HEX_SIZE);
            maxY = Math.max(maxY, c.y + HEX_SIZE);
        }
        return new Rectangle2D.Double(minX, minY, maxX - minX, maxY - minY);
    }

    private void ensureViewInitialized() {
        if (viewInitialized || getWidth() <= 0 || getHeight() <= 0) return;
        fitBoardToViewport();
    }

    /** Fits the whole board in the viewport with a small margin, centred. */
    private void fitBoardToViewport() {
        Rectangle2D bounds = boardBounds();
        double availableWidth = Math.max(1, getWidth() - 2.0 * FIT_PADDING);
        double availableHeight = Math.max(1, getHeight() - 2.0 * FIT_PADDING);
        zoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM,
                Math.min(availableWidth / bounds.getWidth(),
                        availableHeight / bounds.getHeight())));
        panX = (getWidth() - bounds.getWidth() * zoom) / 2.0 - bounds.getX() * zoom;
        panY = (getHeight() - bounds.getHeight() * zoom) / 2.0 - bounds.getY() * zoom;
        viewInitialized = true;
        userAdjustedView = false;
        clampPan();
    }

    /**
     * Keeps at least a margin of the board inside the viewport, so a drag
     * cannot lose the map completely off-screen.
     */
    private void clampPan() {
        if (getWidth() <= 0 || getHeight() <= 0) return;
        Rectangle2D bounds = boardBounds();
        double marginX = Math.min(PAN_MARGIN, getWidth() / 3.0);
        double marginY = Math.min(PAN_MARGIN, getHeight() / 3.0);
        double minPanX = marginX - (bounds.getX() + bounds.getWidth()) * zoom;
        double maxPanX = getWidth() - marginX - bounds.getX() * zoom;
        double minPanY = marginY - (bounds.getY() + bounds.getHeight()) * zoom;
        double maxPanY = getHeight() - marginY - bounds.getY() * zoom;
        panX = Math.max(minPanX, Math.min(maxPanX, panX));
        panY = Math.max(minPanY, Math.min(maxPanY, panY));
    }

    /** Zooms by {@code factor}, keeping the board point under (x, y) fixed. */
    private void zoomAt(double factor, int x, int y) {
        if (factor <= 0) return;
        ensureViewInitialized();
        double worldX = (x - panX) / zoom;
        double worldY = (y - panY) / zoom;
        double nextZoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, zoom * factor));
        if (Math.abs(nextZoom - zoom) < 1e-9) return;
        zoom = nextZoom;
        panX = x - worldX * zoom;
        panY = y - worldY * zoom;
        viewInitialized = true;
        userAdjustedView = true;
        clampPan();
        repaint();
    }

    private Hex hexAtViewPoint(int x, int y) {
        ensureViewInitialized();
        int worldX = (int) Math.round((x - panX) / zoom);
        int worldY = (int) Math.round((y - panY) / zoom);
        return hexAtPoint(worldX, worldY);
    }

    private void updateHover(int x, int y) {
        Hex hex = hexAtViewPoint(x, y);
        if (hex == null ? hoverHex != null : !hex.equals(hoverHex)) {
            hoverHex = hex;
            controller.setHoverHex(hex);
            setToolTipText(hex == null ? null
                    : "<html>" + escapeHtml(EventText.hexSummary(controller.state(), hex))
                            .replace("\n", "<br>") + "</html>");
            repaint();
        }
    }

    /**
     * Viewport self-check for the smoke/fuzz harnesses: the fitted view maps
     * every hex centre back to that hex, wheel zoom keeps the board point
     * under the pointer fixed, and painting never escapes the component
     * bounds even when the supplied Graphics has no clip. Restores the
     * previous view before returning.
     */
    List<String> verifyViewport() {
        List<String> problems = new ArrayList<>();
        int oldWidth = getWidth();
        int oldHeight = getHeight();
        double oldZoom = zoom;
        double oldPanX = panX;
        double oldPanY = panY;
        boolean oldInitialized = viewInitialized;
        boolean oldAdjusted = userAdjustedView;
        try {
            setSize(900, 700);
            viewInitialized = false;
            userAdjustedView = false;
            zoom = 1.0;
            panX = 0;
            panY = 0;
            ensureViewInitialized();
            for (Hex h : HexGrid.allHexes()) {
                Point2D.Double c = centre(h);
                int x = (int) Math.round(c.x * zoom + panX);
                int y = (int) Math.round(c.y * zoom + panY);
                Hex hit = hexAtViewPoint(x, y);
                if (!h.equals(hit)) {
                    problems.add("centre of " + HexGrid.label(h) + " clicks as "
                            + (hit == null ? "null" : HexGrid.label(hit)) + " after fit");
                }
            }
            Hex anchor = HexGrid.parse("G5");
            Point2D.Double c = centre(anchor);
            int ax = (int) Math.round(c.x * zoom + panX);
            int ay = (int) Math.round(c.y * zoom + panY);
            double worldX = (ax - panX) / zoom;
            double worldY = (ay - panY) / zoom;
            double zoomBefore = zoom;
            zoomAt(1.25, ax, ay);
            if (zoom <= zoomBefore) {
                problems.add("wheel zoom did not increase zoom above " + zoomBefore);
            }
            if (Math.abs((ax - panX) / zoom - worldX) > 1.0
                    || Math.abs((ay - panY) / zoom - worldY) > 1.0) {
                problems.add("wheel zoom moved the board point under the pointer");
            }
            if (!anchor.equals(hexAtViewPoint(ax, ay))) {
                problems.add("hex under the pointer changed after wheel zoom");
            }

            // Paint into a larger, unclipped image with a small component
            // size so the board would spill if paintComponent trusted the
            // supplied clip (the deiconify artifact on XWayland).
            setSize(160, 160);
            viewInitialized = false;
            userAdjustedView = false;
            zoom = 1.0;
            panX = 0;
            panY = 0;
            int probeSize = 400;
            BufferedImage probe = new BufferedImage(probeSize, probeSize,
                    BufferedImage.TYPE_INT_ARGB);
            Graphics2D probeGraphics = probe.createGraphics();
            try {
                probeGraphics.setColor(new Color(0xFF00FF));
                probeGraphics.fillRect(0, 0, probeSize, probeSize);
                paintComponent(probeGraphics);
            } finally {
                probeGraphics.dispose();
            }
            int sentinel = 0xFFFF00FF;
            int[] pixels = probe.getRGB(0, 0, probeSize, probeSize, null, 0, probeSize);
            int leaked = 0;
            for (int y = 0; y < probeSize; y++) {
                for (int x = 0; x < probeSize; x++) {
                    if ((x >= getWidth() || y >= getHeight())
                            && pixels[y * probeSize + x] != sentinel) {
                        leaked++;
                    }
                }
            }
            if (leaked > 0) {
                problems.add("paint leaked " + leaked
                        + " px outside the " + getWidth() + "x" + getHeight()
                        + " board viewport");
            }
        } finally {
            zoom = oldZoom;
            panX = oldPanX;
            panY = oldPanY;
            viewInitialized = oldInitialized;
            userAdjustedView = oldAdjusted;
            setSize(oldWidth, oldHeight);
        }
        return problems;
    }

    static Dimension preferredBoardSize() {
        double maxX = 0;
        double maxY = 0;
        for (Hex h : HexGrid.allHexes()) {
            Point2D.Double c = centre(h);
            maxX = Math.max(maxX, c.x + Math.sqrt(3) / 2 * HEX_SIZE);
            maxY = Math.max(maxY, c.y + HEX_SIZE);
        }
        return new Dimension((int) Math.ceil(maxX + 16), (int) Math.ceil(maxY + 16));
    }

    /**
     * Pointy-top odd-r layout; matches HexGrid adjacency exactly.
     * x = sqrt(3)*S*(col + 0.5*(row&1)), y = 1.5*S*row (plus origin), with
     * col = 0 for A and row = 0 for printed row 1; printed even rows
     * (odd zero-based row) are shifted right by half a hex width.
     */
    static Point2D.Double centre(Hex h) {
        int col = HexGrid.column(h);
        int row = HexGrid.row(h);
        double x = ORIGIN_X + Math.sqrt(3) * HEX_SIZE * (col + 0.5 * (row & 1));
        double y = ORIGIN_Y + 1.5 * HEX_SIZE * row;
        return new Point2D.Double(x, y);
    }

    static Polygon hexPolygon(double cx, double cy, double size) {
        Polygon p = new Polygon();
        for (int i = 0; i < 6; i++) {
            double angle = Math.toRadians(60.0 * i - 30.0); // pointy top: vertices at -30,30,90,...
            p.addPoint((int) Math.round(cx + size * Math.cos(angle)),
                    (int) Math.round(cy + size * Math.sin(angle)));
        }
        return p;
    }

    /**
     * Exact pointy-top hex path for painting. Centres sit at fractional
     * board coordinates (spacing sqrt(3)*37 = 64.086 px), so the
     * integer-rounded polygon used for hit-testing leaves 0-1 px gaps
     * between neighbouring hexes when filled/clipped/stroked; under the
     * pan/zoom transform those gaps (and any pale tile rim inside them)
     * grow with zoom. Painting therefore uses double-precision vertices:
     * width sqrt(3)*size, height 2*size, matching the terrain tile
     * aspect (346x400) so the tile stretches uniformly onto the hex.
     */
    static Path2D.Double hexPath(double cx, double cy, double size) {
        Path2D.Double path = new Path2D.Double();
        for (int i = 0; i < 6; i++) {
            double angle = Math.toRadians(60.0 * i - 30.0);
            double x = cx + size * Math.cos(angle);
            double y = cy + size * Math.sin(angle);
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
        path.closePath();
        return path;
    }

    /** Hex containing a pixel point, or null off-board. Nearest centre + polygon test. */
    static Hex hexAtPoint(int x, int y) {
        Hex best = null;
        double bestDist = Double.MAX_VALUE;
        for (Hex h : HexGrid.allHexes()) {
            Point2D.Double c = centre(h);
            double d = Math.hypot(x - c.x, y - c.y);
            if (d < bestDist) {
                bestDist = d;
                best = h;
            }
        }
        if (best == null) return null;
        Point2D.Double c = centre(best);
        return hexPolygon(c.x, c.y, HEX_SIZE).contains(x, y) ? best : null;
    }

    /** Geometry self-check for the smoke test: adjacency distances + click round-trip. */
    static List<String> verifyGeometry() {
        List<String> problems = new ArrayList<>();
        double expected = Math.sqrt(3) * HEX_SIZE;
        if (HexGrid.allHexes().size() != 113) {
            problems.add("board has " + HexGrid.allHexes().size() + " hexes, expected 113");
        }
        for (String label : new String[]{"M2", "M4", "M6", "M8"}) {
            if (HexGrid.allHexes().stream().anyMatch(h -> HexGrid.label(h).equals(label))) {
                problems.add("nonexistent hex " + label + " is drawn");
            }
        }
        // Printed even rows shifted right by half a hex width vs odd rows.
        double shift = centre(HexGrid.parse("A2")).x - centre(HexGrid.parse("A1")).x;
        if (Math.abs(shift - Math.sqrt(3) / 2 * HEX_SIZE) > 0.01) {
            problems.add("even-row rightward shift is " + shift
                    + ", expected " + (Math.sqrt(3) / 2 * HEX_SIZE));
        }
        // The would-be centre of nonexistent M2 (col 12, printed row 2)
        // must not click as any hex.
        int m2x = (int) Math.round(ORIGIN_X + Math.sqrt(3) * HEX_SIZE * 12.5);
        int m2y = (int) Math.round(ORIGIN_Y + 1.5 * HEX_SIZE);
        Hex m2Click = hexAtPoint(m2x, m2y);
        if (m2Click != null) {
            problems.add("would-be M2 centre clicks as " + HexGrid.label(m2Click));
        }
        for (Hex h : HexGrid.allHexes()) {
            Point2D.Double c = centre(h);
            Hex roundTrip = hexAtPoint((int) Math.round(c.x), (int) Math.round(c.y));
            if (!h.equals(roundTrip)) {
                problems.add("centre of " + HexGrid.label(h) + " clicks as "
                        + (roundTrip == null ? "null" : HexGrid.label(roundTrip)));
            }
            for (Hex n : HexGrid.neighbors(h)) {
                Point2D.Double nc = centre(n);
                double d = Math.hypot(nc.x - c.x, nc.y - c.y);
                if (Math.abs(d - expected) > 0.01) {
                    problems.add("neighbour distance " + HexGrid.label(h) + "->" + HexGrid.label(n)
                            + " is " + d + ", expected " + expected);
                }
            }
        }
        // Bottom label block: coordinate centred at the hex bottom, terrain
        // line above it, neither hidden by the counter stack above them.
        // Glyph cap height is ~7 px at the label font sizes.
        if (TERRAIN_BASELINE_DY >= COORD_BASELINE_DY) {
            problems.add("terrain label baseline +" + TERRAIN_BASELINE_DY
                    + " is not above coordinate baseline +" + COORD_BASELINE_DY);
        }
        if (COORD_BASELINE_DY >= HEX_SIZE || LABEL_BLOCK_BOTTOM_DY > HEX_SIZE) {
            problems.add("coordinate label block reaches +" + LABEL_BLOCK_BOTTOM_DY
                    + ", past the bottom vertex at +" + HEX_SIZE);
        }
        // Hex half-width at the coordinate baseline must fit the widest
        // coordinate ("M9" ~15 px at 10 pt bold, so half-width >= 8).
        double halfWidthAtCoord = Math.sqrt(3) / 2 * HEX_SIZE
                * (HEX_SIZE - COORD_BASELINE_DY) / (HEX_SIZE / 2);
        if (halfWidthAtCoord < 8.0) {
            problems.add("hex is only " + (2 * halfWidthAtCoord)
                    + " px wide at the coordinate baseline, coordinate would spill");
        }
        int singleCounterBottom = counterCells(1).get(0).y + counterCells(1).get(0).height;
        if (TERRAIN_BASELINE_DY - 7 < singleCounterBottom) {
            problems.add("terrain glyph tops at +" + (TERRAIN_BASELINE_DY - 7)
                    + " hide behind a single counter ending at +" + singleCounterBottom);
        }
        int stackBottom = counterCells(6).stream()
                .mapToInt(cell -> cell.y + cell.height).max().orElse(0);
        if (COORD_BASELINE_DY - 7 < stackBottom) {
            problems.add("coordinate glyph tops at +" + (COORD_BASELINE_DY - 7)
                    + " hide behind a counter stack ending at +" + stackBottom);
        }
        // Painted hex path: exact bounding box sqrt(3)*S x 2*S (the
        // terrain tile aspect), and the tile draw rect must cover it
        // plus bleed so no pale rim or backdrop can show at the edge.
        Rectangle2D hexBounds = hexPath(100, 100, HEX_SIZE).getBounds2D();
        if (Math.abs(hexBounds.getWidth() - Math.sqrt(3) * HEX_SIZE) > 0.01
                || Math.abs(hexBounds.getHeight() - 2 * HEX_SIZE) > 0.01) {
            problems.add("hex path bounds " + hexBounds.getWidth() + "x"
                    + hexBounds.getHeight() + ", expected "
                    + (Math.sqrt(3) * HEX_SIZE) + "x" + (2 * HEX_SIZE));
        }
        if (TERRAIN_BLEED <= 0) {
            problems.add("terrain tile bleed is " + TERRAIN_BLEED
                    + ", tile rim could show inside the hex clip");
        }
        return problems;
    }

    /** Renders the board to an image; works headless (no Window involved). */
    BufferedImage renderToImage() {
        Dimension size = getPreferredSize();
        if (getWidth() == 0 || getHeight() == 0) setSize(size);
        BufferedImage image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = image.createGraphics();
        try {
            paintComponent(g2);
        } finally {
            g2.dispose();
        }
        return image;
    }

    // ------------------------------------------------------------- painting

    @Override protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            // Never draw outside the board viewport. The board used to sit
            // inside a JScrollPane, whose viewport clipped it for free; as a
            // direct BorderLayout child it relies on the clip Swing supplies.
            // After deiconify on XWayland that clip can be too large (or the
            // component bounds momentarily stale), painting board pixels over
            // the side panel and log. Clipping here makes the paint correct
            // regardless of the supplied clip; clipRect intersects it.
            g2.clipRect(0, 0, getWidth(), getHeight());
            super.paintComponent(g2);
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            // Bilinear image sampling: the default nearest-neighbour
            // downscale of a 346x400 tile / 256 px sprite to board size
            // picks out single pale edge pixels as a white outline and
            // aliases the artwork; bilinear averages them away.
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g2.setRenderingHint(RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_QUALITY);
            g2.setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION,
                    RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY);
            g2.setColor(BACKGROUND);
            g2.fillRect(0, 0, getWidth(), getHeight());
            ensureViewInitialized();
            GameState state = previewState != null ? previewState : controller.state();
            drawTerrainLayer(g2, state);
            g2.translate(panX, panY);
            g2.scale(zoom, zoom);
            if (previewState == null) {
                drawHighlights(g2, state);
                drawPaths(g2, state);
            }
            drawCounters(g2, state);
            if (previewState == null) drawAnimation(g2, state);
        } finally {
            g2.dispose();
        }
    }

    /**
     * Draws the static terrain from a cached offscreen layer rendered
     * once per scenario/terrain/zoom/graphics-mode. Animation frames
     * then cost one image blit plus counters/effects instead of 113
     * clipped, bilinear-rescaled terrain tiles with labels.
     */
    private void drawTerrainLayer(Graphics2D g2, GameState state) {
        StringBuilder key = new StringBuilder(state.scenario().name())
                .append('|').append(graphics.mode())
                .append('|').append(Math.round(zoom * 100))
                .append('|').append(previewState != null ? 'P' : '-')
                .append(showGrid ? 'G' : '-')
                .append(showHexNumbers ? 'N' : '-')
                .append(showTerrainLabels ? 'T' : '-');
        for (Hex h : HexGrid.allHexes()) {
            key.append(state.terrainAt(h).ordinal()).append(',')
               .append(state.scenario().facingAt(h)).append(';');
        }
        String k = key.toString();
        if (terrainLayer == null || !k.equals(terrainLayerKey)) {
            Dimension board = preferredBoardSize();
            int w = Math.max(1, (int) Math.ceil(board.width * zoom));
            int h = Math.max(1, (int) Math.ceil(board.height * zoom));
            terrainLayer = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D lg = terrainLayer.createGraphics();
            try {
                lg.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                        RenderingHints.VALUE_ANTIALIAS_ON);
                lg.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                        RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                lg.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                        RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                lg.setRenderingHint(RenderingHints.KEY_RENDERING,
                        RenderingHints.VALUE_RENDER_QUALITY);
                lg.setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION,
                        RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY);
                lg.scale(zoom, zoom);
                drawHexes(lg, state);
            } finally {
                lg.dispose();
            }
            terrainLayerKey = k;
        }
        g2.drawImage(terrainLayer, (int) Math.round(panX),
                (int) Math.round(panY), null);
    }

    private void drawHexes(Graphics2D g2, GameState state) {
        for (Hex h : HexGrid.allHexes()) {
            Point2D.Double c = centre(h);
            Path2D.Double p = hexPath(c.x, c.y, HEX_SIZE);
            TerrainType terrain = state.terrainAt(h);
            GraphicsAssets.TerrainArt terrainArt = graphics.terrainArt(state, h);
            // Under-fill: the placeholder terrain colour, darkened when
            // art will cover it so that any translucent pixel in a slice
            // shows a muted terrain tone rather than a pale rim. (The
            // previous pale fill, integer draw rect offset by truncating
            // the fractional centre, and integer polygon together left
            // a light border inside every hex.)
            Color underFill = terrainColour(terrain);
            if (terrainArt != null) underFill = underFill.darker();
            g2.setColor(underFill);
            g2.fill(p);
            if (terrainArt != null) {
                // Stretch the tile over the exact hex bounding box
                // (sqrt(3)*S x 2*S, the tile's own aspect) plus bleed,
                // clipped to the exact hex path: the artwork fills the
                // hex edge to edge at any zoom, and any pale rim left in
                // a slice falls outside the clip. Rotation aligns
                // entrenchment works to the scenario facing and clean-room
                // river/bridge water to neighbouring river hexes; the
                // bleed is in the rotated frame too, so rotated tiles
                // (river bends, bridges) still cover the hex corners.
                Shape oldClip = g2.getClip();
                g2.clip(p); // intersect, never widen the viewport clip
                BufferedImage tile = terrainArt.image();
                double w = Math.sqrt(3) * HEX_SIZE + 2 * TERRAIN_BLEED;
                double hh = 2 * HEX_SIZE + 2 * TERRAIN_BLEED;
                AffineTransform transform = new AffineTransform();
                transform.translate(c.x, c.y);
                transform.rotate(Math.toRadians(terrainArt.rotationDegrees()));
                transform.scale(w / tile.getWidth(), hh / tile.getHeight());
                transform.translate(-tile.getWidth() / 2.0, -tile.getHeight() / 2.0);
                g2.drawImage(tile, transform, null);
                g2.setClip(oldClip);
                Integer facing = state.scenario().facingAt(h);
                if (terrain == TerrainType.ENTRENCHMENT && facing != null) {
                    drawEntrenchmentSides(g2, c, facing);
                }
            } else {
                drawTerrainMarks(g2, p, c, terrain, state.scenario().facingAt(h));
            }
            if (showGrid || previewState != null) {
                // Preview keeps a faint grid even when the game board
                // has it off: at preview size it is what separates
                // neighbouring stacks and terrain hexes.
                g2.setColor(previewState != null
                        ? new Color(0x54, 0x4A, 0x38, 110) : HEX_OUTLINE);
                g2.setStroke(new BasicStroke(previewState != null ? 0.8f : 1.1f));
                g2.draw(p);
            }
            // Label block centred at the bottom of the hex: terrain
            // abbreviation (non-clear hexes only) on the upper line and the
            // hex coordinate centred below it, just above the bottom
            // vertex, both on one light backing so they stay readable over
            // dark terrain marks alike. Stacking the two
            // centred lines keeps them from colliding with each other; the
            // backing is clipped to the hex polygon because the pointy-top
            // bottom narrows and its lower corners would otherwise spill
            // onto the hexes below (the glyphs themselves fit inside, see
            // COORD_BASELINE_DY). Counters are drawn later and may cover
            // the terrain line in a tall stack, which is acceptable; the
            // coordinate glyphs sit below every stack's bottom edge.
            String label = HexGrid.label(h);
            String abbrev = EventText.terrainAbbrev(terrain);
            boolean hasTerrain = previewState == null && showTerrainLabels && !abbrev.isEmpty();
            boolean hasCoord = previewState == null && showHexNumbers;
            if (hasTerrain || hasCoord) {
                g2.setFont(new Font("SansSerif", Font.BOLD, 10));
                int coordWidth = hasCoord
                        ? g2.getFontMetrics().stringWidth(label) : 0;
                int terrainWidth = 0;
                if (hasTerrain) {
                    g2.setFont(new Font("SansSerif", Font.BOLD, 9));
                    terrainWidth = g2.getFontMetrics().stringWidth(abbrev);
                }
                int blockWidth = Math.max(coordWidth, terrainWidth) + 6;
                int topBaseline = hasTerrain
                        ? TERRAIN_BASELINE_DY : COORD_BASELINE_DY;
                int blockTop = (int) Math.round(c.y) + topBaseline
                        - LABEL_BLOCK_TOP_PAD;
                // Terrain-only block ends just under its own line instead
                // of stretching to the (hidden) coordinate line.
                int blockBottom = (int) Math.round(c.y) + (hasCoord
                        ? LABEL_BLOCK_BOTTOM_DY : TERRAIN_BASELINE_DY + 4);
                Shape labelClip = g2.getClip();
                g2.clip(p); // intersect, never widen the viewport clip
                g2.setColor(new Color(255, 252, 240, 205));
                g2.fillRoundRect((int) Math.round(c.x - blockWidth / 2.0),
                        blockTop, blockWidth, blockBottom - blockTop, 6, 6);
                g2.setClip(labelClip);
                if (hasTerrain) {
                    g2.setFont(new Font("SansSerif", Font.BOLD, 9));
                    g2.setColor(new Color(0x2E2413));
                    g2.drawString(abbrev,
                            (int) Math.round(c.x - terrainWidth / 2.0),
                            (int) Math.round(c.y) + TERRAIN_BASELINE_DY);
                }
                if (hasCoord) {
                    g2.setFont(new Font("SansSerif", Font.BOLD, 10));
                    g2.setColor(new Color(0x33291A));
                    g2.drawString(label,
                            (int) Math.round(c.x - coordWidth / 2.0),
                            (int) Math.round(c.y) + COORD_BASELINE_DY);
                }
                // Redraw the outline over the backing's clipped lower
                // corners so the hex border stays crisp where the block
                // meets it (grid setting permitting).
                if (showGrid) {
                    g2.setColor(HEX_OUTLINE);
                    g2.setStroke(new BasicStroke(1.1f));
                    g2.draw(p);
                }
            }
            // VP hex marker, top-right.
            Double vp = state.scenario().vpHexes().get(h);
            if (vp != null) {
                int mx = (int) c.x + 13;
                int my = (int) c.y - 28;
                g2.setColor(new Color(0xD9A91F));
                g2.fillOval(mx, my, 17, 15);
                g2.setColor(new Color(0x5A4300));
                g2.setStroke(new BasicStroke(1.2f));
                g2.drawOval(mx, my, 17, 15);
                if (previewState == null) {
                    g2.setFont(new Font("SansSerif", Font.BOLD, 9));
                    String text = EventText.vp(vp);
                    FontMetrics fm = g2.getFontMetrics();
                    g2.drawString(text, mx + (17 - fm.stringWidth(text)) / 2, my + 11);
                }
            }
            // Exit-hex and fortified-city markers, top-left.
            String marker = null;
            if (state.scenario().exitHexes().stream().anyMatch(e -> e.hex().equals(h))) {
                marker = "EXIT";
            } else if (state.scenario().fortifiedCityHexes().contains(h)) {
                marker = "FORT. CITY";
            }
            if (marker != null && previewState == null) {
                g2.setFont(new Font("SansSerif", Font.BOLD, 8));
                int w = g2.getFontMetrics().stringWidth(marker) + 6;
                int mx = (int) c.x - 30;
                int my = (int) c.y - 28;
                g2.setColor(new Color(0xFFF3C4));
                g2.fillRoundRect(mx, my, w, 13, 4, 4);
                g2.setColor(new Color(0x5A4300));
                g2.setStroke(new BasicStroke(1f));
                g2.drawRoundRect(mx, my, w, 13, 4, 4);
                g2.drawString(marker, mx + 3, my + 10);
            }
        }
    }

    /** Thick lines on the three protected entrenchment hexsides. */
    static void drawEntrenchmentSides(Graphics2D g2, Point2D.Double c, int facing) {
        g2.setColor(new Color(0x5A4A2A));
        g2.setStroke(new BasicStroke(4f));
        for (int dir = facing - 1; dir <= facing + 1; dir++) {
            double bearing = Math.toRadians(HexGrid.directionBearingDegrees(dir));
            double a1 = bearing - Math.toRadians(30);
            double a2 = bearing + Math.toRadians(30);
            double inset = HEX_SIZE - 3;
            g2.drawLine((int) Math.round(c.x + inset * Math.cos(a1)),
                    (int) Math.round(c.y + inset * Math.sin(a1)),
                    (int) Math.round(c.x + inset * Math.cos(a2)),
                    (int) Math.round(c.y + inset * Math.sin(a2)));
        }
    }

    static void drawTerrainMarks(Graphics2D g2, Shape hexShape, Point2D.Double c,
                                  TerrainType terrain, Integer facing) {
        Shape oldClip = g2.getClip();
        g2.clip(hexShape); // intersect, never widen the viewport clip
        int cx = (int) c.x;
        int cy = (int) c.y;
        switch (terrain) {
            case WOODS -> {
                g2.setColor(new Color(0x4E6B38));
                for (int[] o : new int[][]{{-18, -8}, {0, -14}, {18, -8}, {-9, 6}, {10, 8}}) {
                    g2.fillOval(cx + o[0] - 7, cy + o[1] - 9, 14, 16);
                }
            }
            case HILL -> {
                g2.setColor(new Color(0x9A7F52));
                g2.setStroke(new BasicStroke(2f));
                g2.drawArc(cx - 20, cy - 4, 40, 26, 15, 150);
                g2.drawArc(cx - 13, cy - 12, 26, 20, 15, 150);
            }
            case RIVER -> {
                g2.setColor(new Color(0x4A7AA5));
                g2.setStroke(new BasicStroke(3f));
                for (int row = -1; row <= 1; row++) {
                    int y = cy + row * 13;
                    g2.drawArc(cx - 34, y - 6, 34, 12, 0, 180);
                    g2.drawArc(cx, y - 6, 34, 12, 180, 180);
                }
            }
            case BRIDGE -> {
                g2.setColor(new Color(0x7A5F3A));
                g2.fillRect(cx - 30, cy - 6, 60, 12);
                g2.setColor(new Color(0x5A4528));
                g2.setStroke(new BasicStroke(1.5f));
                for (int x = -24; x <= 24; x += 8) g2.drawLine(cx + x, cy - 6, cx + x, cy + 6);
                g2.drawLine(cx - 30, cy - 6, cx + 30, cy - 6);
                g2.drawLine(cx - 30, cy + 6, cx + 30, cy + 6);
            }
            case SWAMP -> {
                g2.setColor(new Color(0x5F7350));
                g2.setStroke(new BasicStroke(1.8f));
                for (int[] o : new int[][]{{-18, 4}, {-6, -2}, {6, 5}, {18, -3}}) {
                    g2.drawLine(cx + o[0], cy + o[1] + 8, cx + o[0] - 3, cy + o[1] - 8);
                    g2.drawLine(cx + o[0] + 4, cy + o[1] + 8, cx + o[0] + 7, cy + o[1] - 7);
                }
            }
            case TOWN -> {
                g2.setColor(new Color(0x8A4A3A));
                for (int[] o : new int[][]{{-16, -10}, {2, -14}, {-6, 2}, {12, 0}}) {
                    g2.fillRect(cx + o[0], cy + o[1], 13, 11);
                    g2.setColor(new Color(0x6B3527));
                    g2.fillPolygon(new int[]{cx + o[0] - 1, cx + o[0] + 6, cx + o[0] + 14},
                            new int[]{cy + o[1], cy + o[1] - 6, cy + o[1]}, 3);
                    g2.setColor(new Color(0x8A4A3A));
                }
            }
            case FORT -> {
                g2.setColor(new Color(0x6B5B45));
                g2.setStroke(new BasicStroke(3f));
                g2.drawRect(cx - 16, cy - 13, 32, 26);
                g2.drawLine(cx - 16, cy - 13, cx + 16, cy + 13);
                g2.drawLine(cx + 16, cy - 13, cx - 16, cy + 13);
            }
            case ENTRENCHMENT -> {
                // Works on the three protected hexsides (facing centre +/- 1);
                // facing is required data for entrenchment, default west only
                // as a drawing fallback for programmatically built states.
                drawEntrenchmentSides(g2, c, facing == null ? 3 : facing);
                g2.setColor(new Color(0x7A6A45));
                g2.setStroke(new BasicStroke(1.5f));
                for (int i = 0; i < 5; i++) {
                    int x = cx - 20 + i * 10;
                    g2.drawLine(x, cy + 12, x + 4, cy + 4);
                }
            }
            case CLEAR -> { }
        }
        g2.setClip(oldClip);
    }

    static Color terrainColour(TerrainType t) {
        return switch (t) {
            case CLEAR -> new Color(0xE8E0C8);
            case RIVER -> new Color(0x9FC2DE);
            case BRIDGE -> new Color(0xCBB98E);
            case WOODS -> new Color(0xA9BE8A);
            case HILL -> new Color(0xDCC49A);
            case SWAMP -> new Color(0xB3BE9C);
            case TOWN -> new Color(0xDEB09E);
            case FORT -> new Color(0xBCA98E);
            case ENTRENCHMENT -> new Color(0xD3C49A);
        };
    }

    private static Color actionColour(GameController.ActionKind kind) {
        return switch (kind) {
            case MOVE, ESCAPE, LEADER_MOVE, BAGGAGE_MOVE -> new Color(0x2E8B3A);
            case FIRE -> new Color(0xC0271B);
            case CLOSE -> new Color(0xE07B1F);
            case CHARGE -> new Color(0x7A2EA0);
            case SKIRMISH -> new Color(0xC04A7A);
            case RALLY, CAP_REDUCTION -> new Color(0x1F7A8C);
        };
    }

    private void ring(Graphics2D g2, Hex hex, Color colour, float width, double inset) {
        Point2D.Double c = centre(hex);
        g2.setColor(colour);
        g2.setStroke(new BasicStroke(width));
        g2.draw(hexPath(c.x, c.y, HEX_SIZE - inset));
    }

    private void drawHighlights(Graphics2D g2, GameState state) {
        // Destination/target hexes of the chosen action category — or,
        // with no category chosen, the selected piece's click-flow hexes
        // (move destinations and fire targets).
        for (Map.Entry<Hex, GameController.ActionKind> e : controller.highlightKinds().entrySet()) {
            ring(g2, e.getKey(), actionColour(e.getValue()), 3.2f, 2.5);
            // Small kind letter badge at the top-left of the hex, clear of
            // the bottom label block (coordinate + terrain) and of the VP
            // marker at the top-right.
            Point2D.Double c = centre(e.getKey());
            String letters = switch (e.getValue()) {
                case MOVE, LEADER_MOVE, BAGGAGE_MOVE -> "M";
                case ESCAPE -> "Esc";
                case FIRE -> "F";
                case CLOSE -> "C";
                case CHARGE -> "Ch";
                case SKIRMISH -> "S";
                case RALLY -> "R";
                case CAP_REDUCTION -> "-1";
            };
            g2.setFont(new Font("SansSerif", Font.BOLD, 9));
            FontMetrics fm = g2.getFontMetrics();
            int w = fm.stringWidth(letters) + 6;
            g2.setColor(new Color(0x2E2A24));
            g2.fillRoundRect((int) c.x - 30, (int) c.y - 30, w, 13, 5, 5);
            g2.setColor(Color.WHITE);
            g2.drawString(letters, (int) c.x - 27, (int) c.y - 20);
        }
        // Pending decision hex options: yellow rings with option numbers.
        PendingDecision pending = state.pending();
        if (pending != null) {
            for (int i = 0; i < pending.options().size(); i++) {
                Hex hex = EventText.decisionOptionHex(pending, i);
                if (hex == null) continue;
                ring(g2, hex, new Color(0xE8C81F), 4.5f, 2.0);
                Point2D.Double c = centre(hex);
                g2.setColor(new Color(0xE8C81F));
                g2.fillOval((int) c.x - 9, (int) c.y - 34, 18, 18);
                g2.setColor(Color.BLACK);
                g2.setFont(new Font("SansSerif", Font.BOLD, 11));
                String n = Integer.toString(i + 1);
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(n, (int) c.x - fm.stringWidth(n) / 2, (int) c.y - 21);
            }
        }
        if (controller.skirmishStepHex() != null) {
            ring(g2, controller.skirmishStepHex(), Color.WHITE, 2.5f, 7.0);
        }
        if (controller.armed() != null && controller.armed().boardHex() != null) {
            ring(g2, controller.armed().boardHex(),
                    actionColour(controller.armed().kind()), 3.0f, 10.5);
            Hex clickHex = controller.armedClickHex() != null
                    ? controller.armedClickHex() : controller.armed().boardHex();
            ring(g2, clickHex, Color.WHITE, 3.0f, 6.5);
        }
        if (controller.selectedHex() != null) {
            ring(g2, controller.selectedHex(), new Color(0xF5F0DC), 2.0f, 1.2);
        }
        if (hoverHex != null) {
            ring(g2, hoverHex, new Color(255, 255, 255, 140), 1.8f, 4.0);
        }
    }

    private void drawPaths(Graphics2D g2, GameState state) {
        GameController.Action armed = controller.armed();
        if (armed != null && !armed.path().isEmpty()) {
            Hex from = controller.selectedUnit() != null ? controller.selectedUnit().hex()
                    : controller.selectedLeader() != null ? controller.selectedLeader().hex()
                    : controller.selectedBaggage() != null ? controller.selectedBaggage().hex() : null;
            if (from != null) {
                drawPathLine(g2, from, armed.path(), actionColour(armed.kind()));
                if (armed.kind() == GameController.ActionKind.CHARGE && armed.boardHex() != null) {
                    Point2D.Double end = centre(armed.path().get(armed.path().size() - 1));
                    Point2D.Double target = centre(armed.boardHex());
                    g2.setColor(actionColour(armed.kind()));
                    g2.setStroke(new BasicStroke(2.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                            10f, new float[]{5f, 4f}, 0f));
                    g2.drawLine((int) end.x, (int) end.y, (int) target.x, (int) target.y);
                }
            }
            return;
        }
        // Hover preview: the path of the action for the hovered
        // highlighted hex. Outside the skirmish two-step choice this is
        // the canonical action for the hovered destination (the chosen
        // category's, or the click flow's when no category is chosen) —
        // matched on the destination only, never on a path step, so the
        // line always belongs to the hex under the pointer.
        if (hoverHex != null && controller.highlightKinds().containsKey(hoverHex)) {
            Hex from = controller.selectedUnit() != null ? controller.selectedUnit().hex()
                    : controller.selectedLeader() != null ? controller.selectedLeader().hex()
                    : controller.selectedBaggage() != null ? controller.selectedBaggage().hex() : null;
            if (from == null) return;
            if (controller.selectedCategory() != null
                    && controller.isSkirmishCategory(controller.selectedCategory())) {
                for (GameController.Action a
                        : controller.actionsInCategory(controller.selectedCategory())) {
                    if (a.path().isEmpty()) continue;
                    boolean matches = hoverHex.equals(a.boardHex())
                            || hoverHex.equals(a.path().get(a.path().size() - 1))
                            || hoverHex.equals(a.path().get(0));
                    if (!matches) continue;
                    drawPathLine(g2, from, a.path(), actionColour(a.kind()));
                    break;
                }
                return;
            }
            GameController.Action a = controller.hoverAction(hoverHex);
            if (a != null && !a.path().isEmpty()) {
                drawPathLine(g2, from, a.path(), actionColour(a.kind()));
            }
        }
    }

    private void drawPathLine(Graphics2D g2, Hex from, List<Hex> path, Color colour) {
        g2.setColor(colour);
        g2.setStroke(new BasicStroke(3.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        Point2D.Double prev = centre(from);
        for (Hex step : path) {
            Point2D.Double c = centre(step);
            g2.drawLine((int) prev.x, (int) prev.y, (int) c.x, (int) c.y);
            g2.fillOval((int) c.x - 4, (int) c.y - 4, 8, 8);
            prev = c;
        }
    }

    // ------------------------------------------------------------- counters

    private record Piece(Unit unit, Leader leader, BaggageTrain baggage) {}

    /** Miniature labels deferred until every stack piece is drawn, so a
     *  bottom-row figure never paints over a top-row label. */
    private final java.util.List<Runnable> deferredMiniatureLabels = new java.util.ArrayList<>();
    private boolean deferringMiniatureLabels;

    private void drawCounters(Graphics2D g2, GameState state) {
        deferredMiniatureLabels.clear();
        deferringMiniatureLabels = true;
        Animation.Step anim = controller.currentAnimationStep();
        // Pieces animated or held at a graphical position are drawn by
        // the animation layer instead of at their final-state counter.
        java.util.Set<String> animatedKeys = new java.util.HashSet<>();
        for (Animation.Placed held : controller.currentAnimationHeld()) {
            animatedKeys.add(held.piece().key());
        }
        if (anim != null) {
            for (int id : anim.hiddenUnits()) animatedKeys.add("u" + id);
            for (int id : anim.hiddenLeaders()) animatedKeys.add("l" + id);
            for (int id : anim.hiddenBaggage()) animatedKeys.add("b" + id);
            for (Animation.Placed held : controller.currentAnimationHeld()) {
                animatedKeys.add(held.piece().key());
            }
            if (anim instanceof Animation.Fire fire) {
                for (Animation.Placed ghost : fire.ghosts()) {
                    animatedKeys.add(ghost.piece().key());
                }
            }
            if (anim instanceof Animation.Lunge lunge) {
                for (Animation.Placed ghost : lunge.ghosts()) {
                    animatedKeys.add(ghost.piece().key());
                }
            }
        }
        for (Hex hex : HexGrid.allHexes()) {
            // Hidden pieces stay in the stack layout (their cell is
            // simply not drawn) so stack mates do not shift mid-step.
            List<Piece> pieces = new ArrayList<>();
            for (Unit u : state.aliveUnitsAt(hex)) pieces.add(new Piece(u, null, null));
            for (Leader l : state.aliveLeadersAt(hex)) pieces.add(new Piece(null, l, null));
            for (BaggageTrain b : state.aliveBaggageAt(hex)) pieces.add(new Piece(null, null, b));
            if (pieces.isEmpty()) continue;
            Point2D.Double c = centre(hex);
            List<Rectangle> cells = counterCells(pieces.size());
            int shown = Math.min(pieces.size(), cells.size());
            for (int i = 0; i < shown; i++) {
                Piece stackPiece = pieces.get(i);
                String key = stackPiece.unit() != null ? "u" + stackPiece.unit().id()
                        : stackPiece.leader() != null ? "l" + stackPiece.leader().id()
                        : "b" + stackPiece.baggage().id();
                if (animatedKeys.contains(key)) continue;
                Rectangle cell = cells.get(i);
                Rectangle r = new Rectangle((int) c.x + cell.x, (int) c.y + cell.y, cell.width, cell.height);
                Piece piece = pieces.get(i);
                if (i == cells.size() - 1 && pieces.size() > cells.size()) {
                    drawOverflowCounter(g2, r, pieces.size() - i);
                } else if (piece.unit() != null) {
                    drawUnitCounter(g2, state, piece.unit(), r, i, pieces.size());
                } else if (piece.baggage() != null) {
                    drawBaggageCounter(g2, state, piece.baggage(), r);
                } else {
                    drawLeaderCounter(g2, state, piece.leader(), r);
                }
            }
        }
        for (Runnable label : deferredMiniatureLabels) label.run();
        deferredMiniatureLabels.clear();
        deferringMiniatureLabels = false;
    }

    /**
     * Counter rectangles (relative to hex centre) for a stack. Every piece
     * stays visible: 1 large, 2 side by side, 3-4 in a 2x2 mini-grid,
     * 5-6 in a 3x2 mini-grid, more than 6 shows 5 plus a "+n" counter
     * (full contents are always listed in the side panel).
     */
    static List<Rectangle> counterCells(int n) {
        List<Rectangle> cells = new ArrayList<>();
        // Pointy-top hex is sqrt(3)*37 ~= 64 px wide, 74 px tall; keep
        // counter rectangles inside that width. Stacks sit 2 px above the
        // hex centre so their bottom edges clear the bottom label block:
        // a single counter ends at +14 (terrain glyph tops), a 3-6 piece
        // grid at +22 (above the coordinate glyphs at ~+25).
        if (n <= 1) {
            cells.add(new Rectangle(-23, -18, 46, 32));
        } else if (n == 2) {
            cells.add(new Rectangle(-30, -17, 29, 30));
            cells.add(new Rectangle(1, -17, 29, 30));
        } else if (n <= 4) {
            for (int row = 0; row < 2; row++) {
                for (int col = 0; col < 2; col++) {
                    cells.add(new Rectangle(-30 + col * 31, -27 + row * 25, 29, 24));
                }
            }
            while (cells.size() > n) cells.remove(cells.size() - 1);
        } else {
            for (int row = 0; row < 2; row++) {
                for (int col = 0; col < 3; col++) {
                    cells.add(new Rectangle(-30 + col * 20, -27 + row * 25, 19, 24));
                }
            }
        }
        return cells;
    }

    private Color sideColour(GameState state, Side side) {
        // Match the physical counters where the side name says so
        // (side colours are scenario-independent);
        // otherwise fall back to the palette by scenario side order.
        String name = side.name().toUpperCase();
        if (name.contains("REBEL")) return new Color(0x2B2B2B);
        if (name.contains("ROYAL")) return new Color(0x9E2A22);
        int index = state.scenario().sides().indexOf(side);
        return SIDE_COLORS[(index < 0 ? 0 : index) % SIDE_COLORS.length];
    }

    /** Approximate historical coat colour per nationality (clean-room disc). */
    private Color nationalityColour(String nationality, GameState state, Side side) {
        return nationalityColour(nationality, sideColour(state, side));
    }

    /** Nationality coat colour, shared with the sidebar leader/baggage portrait. */
    static Color nationalityColour(String nationality, Color fallback) {
        return switch (nationality == null ? "" : nationality.toUpperCase()) {
            case "FRANCE" -> new Color(0x7FA8C9);
            case "BRITAIN", "ROYALIST" -> new Color(0xB03A2E);
            case "AUSTRIA" -> new Color(0xE8E4DA);
            case "SWEDEN", "PRUSSIA", "PORTUGAL", "AMERICA" -> new Color(0x2E4A7A);
            case "RUSSIA" -> new Color(0x3E6B35);
            case "NETHERLANDS" -> new Color(0xD97B29);
            case "SPAIN" -> new Color(0xE3C33C);
            case "SAXONY" -> new Color(0x8A8D91);
            case "BAVARIA" -> new Color(0x9FC2DE);
            case "DENMARK", "TURKEY" -> new Color(0x7A4A8C);
            case "POLAND", "SAVOY" -> new Color(0xD98CA6);
            case "GERMANY", "REBEL", "ZAPORIZHIAN_HOST" -> new Color(0x2B2B2B);
            default -> fallback;
        };
    }

    /** Black or white text, whichever reads on the given background. */
    static Color readableTextOn(Color background) {
        double luminance = 0.299 * background.getRed()
                + 0.587 * background.getGreen() + 0.114 * background.getBlue();
        return luminance > 150 ? Color.BLACK : Color.WHITE;
    }

    /**
     * Miniatures look (owner idea 2026-12-14; View -> Settings ->
     * Board style, or {@code -Droundshot.miniatures=true} as an initial
     * override; counters remain the default): draws the
     * per-nation uniform figure standing on the hex with a soft
     * nation-colour glow pool under it instead of a counter tile,
     * where a figure exists; other pieces keep their symbolic-icon
     * counters but get the same glow pool so ownership still reads.
     * The label shows type + MP + VP (two short lines in stacks).
     * {@code -Droundshot.miniatureLabels=false} drops the label. Units draw
     * as miniature groups (see drawMiniature); leaders and baggage
     * keep their counters on the same glow pool.
     */
    /**
     * Miniature groups (owner idea 2026-12-14): a unit is drawn as a
     * whole group standing in two ranks, partially overlapping so it
     * fits the hex — two figures per MP for foot types (INFANTRY and
     * LIGHT_FOOTMEN), one figure per MP for HORSEMEN and CANNONS (a
     * horse/cannon figure is much wider). Figure size is normalised
     * by the human in the image, not the image box: each type has a
     * measured human-height fraction of its trimmed figure (the
     * Sweden sheet's humans are all ~220 px of a ~257 px slice;
     * muskets, horses and cannons make up the rest), so a dragoon, a
     * gunner and a line infantryman all stand the same height.
     * Alternate foot figures are mirrored for variety; horses and
     * cannons all face the same way, like a regiment on parade. Scaled sprites are
     * cached, so a board full of groups is plain drawImage blits.
     * {@code -Droundshot.miniatureGroups=false} falls back to one figure.
     */
    private void drawMiniature(Graphics2D g2, GameState state, Unit u,
                               Rectangle r, BufferedImage figure,
                               int stackIndex, int stackCount) {
        if ("false".equalsIgnoreCase(System.getProperty("roundshot.miniatureGroups"))) {
            drawMiniatureSingle(g2, state, u, r, figure, stackIndex, stackCount);
            return;
        }
        boolean selected = previewState == null && controller.selectedUnit() != null
                && controller.selectedUnit().id() == u.id();
        boolean foot = switch (u.type().unitClass()) {
            case INFANTRY, LIGHT_FOOTMEN -> true;
            case HORSEMEN, CANNONS -> false;
        };
        int count = Math.max(1, u.mp() * (foot ? 2 : 1));
        int backCount = (count + 1) / 2;
        int frontCount = count - backCount;

        // Target human height (board px) by stack size; a lone unit
        // gets the full hex, stack mates shrink so groups stay apart.
        double humanH = stackCount <= 1 ? 36 : stackCount == 2 ? 27
                : stackCount <= 4 ? 21 : 17;
        double maxW = stackCount <= 1 ? 88 : stackCount == 2 ? 68 : 54;
        double maxH = stackCount <= 1 ? 64 : stackCount == 2 ? 50 : 42;
        double humanFrac = humanHeightFraction(u.type().code());
        // Image size at that human height, and rank spacing: figures
        // overlap by roughly half their width.
        double imgH = humanH / humanFrac;
        double imgW = figure.getWidth() * imgH / figure.getHeight();
        double dx = Math.max(6.0, imgW * (foot ? 0.50 : 0.55));
        double rankRise = humanH * 0.30;
        double groupW = imgW + (Math.max(backCount, frontCount) - 1) * dx
                + (frontCount > 0 ? dx / 2 : 0);
        double groupH = imgH + (frontCount > 0 ? rankRise : 0);
        double fit = Math.min(1.0, Math.min(maxW / groupW, maxH / groupH));
        humanH *= fit; imgH *= fit; imgW *= fit; dx *= fit; rankRise *= fit;
        groupW *= fit; groupH *= fit;

        int cx = r.x + r.width / 2;
        int bottom = r.y + r.height + (stackCount <= 1 ? 12 : 8);
        drawMiniatureBackdrop(g2, state, u.nationality(), u.side(), cx, bottom,
                (int) Math.round(groupW) + 18, (int) Math.round(groupH),
                u.actedThisTurn());

        java.awt.Composite old = g2.getComposite();
        if (u.actedThisTurn()) {
            g2.setComposite(java.awt.AlphaComposite.getInstance(
                    java.awt.AlphaComposite.SRC_OVER, 0.55f));
        }
        double humanCentre = humanCentreFraction(u.type().code());
        // Back rank first (slightly smaller, raised), then front rank
        // offset half a spacing so heads show between front figures.
        drawMiniatureRank(g2, figure, backCount, cx, bottom - rankRise,
                imgW * 0.94, imgH * 0.94, dx, humanCentre, 0, foot);
        if (frontCount > 0) {
            drawMiniatureRank(g2, figure, frontCount, cx + dx / 2, bottom,
                    imgW, imgH, dx, humanCentre, 1, foot);
        }
        g2.setComposite(old);
        if (selected) {
            g2.setColor(Color.YELLOW);
            g2.setStroke(new BasicStroke(2.2f));
            int ringW = (int) Math.round(groupW) + 8;
            g2.drawOval(cx - ringW / 2, bottom - 7, ringW, 14);
        }
        if (!"false".equalsIgnoreCase(System.getProperty("roundshot.miniatureLabels"))) {
            int stagger = stackCount >= 5 && (stackIndex % 3) == 1 ? 9 : 0;
            int labelBottom = bottom + stagger;
            boolean twoLines = stackCount >= 2;
            if (deferringMiniatureLabels) {
                deferredMiniatureLabels.add(() -> drawMiniatureLabel(
                        g2, u, cx, labelBottom, twoLines, stackCount >= 5));
            } else {
                drawMiniatureLabel(g2, u, cx, labelBottom, twoLines, stackCount >= 5);
            }
        }
        if (previewState == null && state.capReductionUnitId() != null && state.capReductionUnitId() == u.id()) {
            int badgeX = cx + (int) Math.round(groupW / 2) - 8;
            int badgeY = bottom - (int) Math.round(groupH) - 4;
            g2.setColor(new Color(0xE8C81F));
            g2.fillOval(badgeX, badgeY, 16, 13);
            g2.setColor(Color.BLACK);
            g2.setFont(new Font("SansSerif", Font.BOLD, 8));
            g2.drawString("-1", badgeX + 3, badgeY + 10);
        }
    }

    /** One rank of a miniature group, centred on the humans' centres. */
    private void drawMiniatureRank(Graphics2D g2, BufferedImage figure, int n,
                                   double cx, double bottom, double imgW, double imgH,
                                   double dx, double humanCentre, int parity, boolean mirror) {
        int w = Math.max(1, (int) Math.round(imgW));
        int h = Math.max(1, (int) Math.round(imgH));
        double firstCentre = cx - (n - 1) * dx / 2.0;
        for (int i = 0; i < n; i++) {
            boolean flip = mirror && ((i + parity) % 2) == 1;
            BufferedImage sprite = scaledSprite(figure, w, h, flip);
            double humanX = firstCentre + i * dx;
            double frac = flip ? 1.0 - humanCentre : humanCentre;
            int x = (int) Math.round(humanX - frac * w);
            int y = (int) Math.round(bottom - h);
            g2.drawImage(sprite, x, y, null);
        }
    }

    /** Scaled (and optionally mirrored) figure sprites, cached by size. */
    private final java.util.Map<String, BufferedImage> miniatureSpriteCache =
            new java.util.LinkedHashMap<>(128, 0.75f, true) {
                @Override protected boolean removeEldestEntry(
                        java.util.Map.Entry<String, BufferedImage> eldest) {
                    return size() > 256;
                }
            };

    private BufferedImage scaledSprite(BufferedImage figure, int w, int h, boolean flip) {
        String key = System.identityHashCode(figure) + ":" + w + "x" + h + (flip ? "f" : "");
        BufferedImage sprite = miniatureSpriteCache.get(key);
        if (sprite != null) return sprite;
        sprite = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D sg = sprite.createGraphics();
        sg.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        if (flip) {
            sg.drawImage(figure, w, 0, -w, h, null);
        } else {
            sg.drawImage(figure, 0, 0, w, h, null);
        }
        sg.dispose();
        miniatureSpriteCache.put(key, sprite);
        return sprite;
    }

    /**
     * Human height as a fraction of the trimmed figure height, measured
     * on the Sweden sheet (head/hat top to feet over slice height).
     * The matrix brief fixes pose and scale across nations, so one
     * table serves every nation's sheet; refine per type if a sheet
     * deviates.
     */
    private static double humanHeightFraction(String code) {
        return switch (code) {
            case "LI" -> 0.88;
            case "EL" -> 0.87;
            case "GR", "AR" -> 0.87;
            case "SK", "CV", "HU" -> 0.86;
            case "DR" -> 0.85;
            default -> 0.86;
        };
    }

    /** Human centre x as a fraction of trimmed figure width (Sweden). */
    private static double humanCentreFraction(String code) {
        return switch (code) {
            case "DR" -> 0.84;
            case "HU" -> 0.62;
            case "CV" -> 0.61;
            case "AR" -> 0.58;
            case "EL", "GR" -> 0.52;
            case "SK" -> 0.44;
            default -> 0.50;
        };
    }

    private void drawMiniatureSingle(Graphics2D g2, GameState state, Unit u,
                               Rectangle r, BufferedImage figure,
                               int stackIndex, int stackCount) {
        boolean selected = previewState == null && controller.selectedUnit() != null
                && controller.selectedUnit().id() == u.id();
        int boxW = (int) (r.width * 1.6);
        int boxH = (int) (r.height * 1.9);
        int cx = r.x + r.width / 2;
        int bottom = r.y + r.height + 8;
        drawMiniatureBackdrop(g2, state, u.nationality(), u.side(), cx, bottom,
                boxW + 16, boxH, u.actedThisTurn());
        double scale = Math.min((double) boxW / figure.getWidth(),
                (double) boxH / figure.getHeight());
        int w = Math.max(1, (int) Math.round(figure.getWidth() * scale));
        int h = Math.max(1, (int) Math.round(figure.getHeight() * scale));
        java.awt.Composite old = g2.getComposite();
        if (u.actedThisTurn()) {
            g2.setComposite(java.awt.AlphaComposite.getInstance(
                    java.awt.AlphaComposite.SRC_OVER, 0.55f));
        }
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g2.drawImage(figure, cx - w / 2, bottom - h, w, h, null);
        g2.setComposite(old);
        if (selected) {
            g2.setColor(Color.YELLOW);
            g2.setStroke(new BasicStroke(2.2f));
            g2.drawOval(cx - boxW / 2, bottom - 7, boxW, 14);
        }
        if (!"false".equalsIgnoreCase(System.getProperty("roundshot.miniatureLabels"))) {
            // Defer: labels paint after every stack piece, so figures in
            // the row below cannot cover a top-row label. In 5-6 stacks
            // the columns are only 20 px apart, so alternate columns
            // stagger their label down a few px to limit overlap.
            int stagger = stackCount >= 5 && (stackIndex % 3) == 1 ? 9 : 0;
            int labelBottom = bottom + stagger;
            boolean twoLines = stackCount >= 2;
            if (deferringMiniatureLabels) {
                deferredMiniatureLabels.add(() -> drawMiniatureLabel(
                        g2, u, cx, labelBottom, twoLines, stackCount >= 5));
            } else {
                // Animation ghost: no stack pass to defer to.
                drawMiniatureLabel(g2, u, cx, labelBottom, twoLines, stackCount >= 5);
            }
        }
        if (previewState == null && state.capReductionUnitId() != null && state.capReductionUnitId() == u.id()) {
            g2.setColor(new Color(0xE8C81F));
            g2.fillOval(cx + boxW / 2 - 8, bottom - h - 4, 16, 13);
            g2.setColor(Color.BLACK);
            g2.setFont(new Font("SansSerif", Font.BOLD, 8));
            g2.drawString("-1", cx + boxW / 2 - 5, bottom - h + 6);
        }
    }

    /** Type + MP + VP pill at the figure's feet. */
    private void drawMiniatureLabel(Graphics2D g2, Unit u, int cx,
                                    int bottom, boolean twoLines, boolean compact) {
        // 5-6 stacks have 20 px columns: drop the spaces and a point
        // of font so neighbouring labels overlap as little as possible.
        String line1 = compact ? u.type().code() + u.mp()
                : u.type().code() + " " + u.mp();
        String line2 = compact ? "VP" + EventText.vp(u.vp())
                : "VP " + EventText.vp(u.vp());
        g2.setFont(new Font("SansSerif", Font.BOLD, compact ? 7 : twoLines ? 8 : 9));
        FontMetrics fm = g2.getFontMetrics();
        if (twoLines) {
            int tw = Math.max(fm.stringWidth(line1), fm.stringWidth(line2));
            g2.setColor(new Color(0, 0, 0, 175));
            g2.fillRoundRect(cx - tw / 2 - 3, bottom - 3, tw + 6, compact ? 18 : 20, 6, 6);
            g2.setColor(Color.WHITE);
            g2.drawString(line1, cx - fm.stringWidth(line1) / 2, bottom + (compact ? 5 : 6));
            g2.drawString(line2, cx - fm.stringWidth(line2) / 2, bottom + (compact ? 13 : 15));
        } else {
            String label = line1 + " \u00b7 " + line2;
            int tw = fm.stringWidth(label);
            g2.setColor(new Color(0, 0, 0, 185));
            g2.fillRoundRect(cx - tw / 2 - 4, bottom - 2, tw + 8, 13, 6, 6);
            g2.setColor(Color.WHITE);
            g2.drawString(label, cx - tw / 2, bottom + 8);
        }
    }

    /**
     * Soft glow pool: layered translucent ellipses, strongest at the
     * centre, plus a faint rim so the owning colour reads at board
     * scale without a hard disc edge. Kept deliberately weak (owner
     * feedback 2026-12-14: the first version's pool competed with the
     * figures and the small pole flag, which now carry ownership).
     * Acted pieces glow dimmer still.
     */
    private void drawGlowPool(Graphics2D g2, Color glow, int cx, int bottom,
                              int width, boolean acted) {
        double dim = acted ? 0.45 : 1.0;
        for (int i = 6; i >= 1; i--) {
            int alpha = (int) ((6 + (6 - i) * 7) * dim);
            g2.setColor(new Color(glow.getRed(), glow.getGreen(), glow.getBlue(),
                    Math.min(255, alpha)));
            int gw = width * i / 6 + 8;
            int gh = Math.max(9, width / 4) * i / 6 + 4;
            g2.fillOval(cx - gw / 2, bottom - gh / 2, gw, gh);
        }
        g2.setColor(new Color(glow.getRed(), glow.getGreen(), glow.getBlue(),
                (int) (80 * dim)));
        g2.setStroke(new BasicStroke(1.2f));
        int rw = width * 2 / 3;
        g2.drawOval(cx - rw / 2, bottom - 6, rw, 12);
    }

    /**
     * Miniature backdrop (owner idea 2026-12-14): by default a small
     * national flag on a pole behind the group over a nation-colour
     * glow pool (owner choice: pole + glow, flags much smaller than
     * the first experiment). {@code -Droundshot.miniatureBackdrop=glow}
     * drops the flag, {@code =flag} drops the glow. Flag presentation
     * via {@code -Droundshot.miniatureFlagStyle=banner|ground|pole} (default
     * pole). Generated flag cloth at
     * {@code assets/cleanroom/flags/vol1/<nation>.png} replaces the
     * code-drawn flag (see NationFlags) when present; unknown nations
     * fall back to glow.
     */
    private void drawMiniatureBackdrop(Graphics2D g2, GameState state,
                                       String nationality, Side side,
                                       int cx, int bottom, int width,
                                       int height, boolean acted) {
        String mode = System.getProperty("roundshot.miniatureBackdrop", "both")
                .toLowerCase();
        boolean flag = mode.equals("flag") || mode.equals("both");
        if (!flag || !NationFlags.hasFlag(nationality)) {
            drawGlowPool(g2, glowColour(state, nationality, side),
                    cx, bottom, width, acted);
            return;
        }
        if (mode.equals("both")) {
            drawGlowPool(g2, glowColour(state, nationality, side),
                    cx, bottom, width + 10, acted);
        }
        String style = System.getProperty("roundshot.miniatureFlagStyle", "pole")
                .toLowerCase();
        switch (style) {
            case "ground" -> drawFlagGround(g2, nationality, cx, bottom, width, acted);
            case "pole" -> drawFlagPole(g2, nationality, cx, bottom, width, height, acted);
            default -> drawFlagBanner(g2, nationality, cx, bottom, width, height, acted);
        }
    }

    /** Generated flag cloth if present, else the code-drawn flag. */
    private BufferedImage flagCloth(String nationality, int w, int h) {
        BufferedImage generated = graphics.flagImage(nationality);
        return generated != null ? generated
                : NationFlags.flag(nationality, w, h);
    }

    /** Soft rectangular banner behind the group, slight wave shading. */
    private void drawFlagBanner(Graphics2D g2, String nationality, int cx,
                                int bottom, int width, int height, boolean acted) {
        int w = Math.max(24, width);
        int h = Math.max(20, (int) Math.round(height * 0.98));
        int x = cx - w / 2, y = bottom - h + 5;
        BufferedImage flag = flagCloth(nationality, w, h);
        if (flag == null) return;
        java.awt.Composite old = g2.getComposite();
        g2.setComposite(java.awt.AlphaComposite.getInstance(
                java.awt.AlphaComposite.SRC_OVER, acted ? 0.50f : 0.90f));
        Shape oldClip = g2.getClip();
        g2.clip(new java.awt.geom.RoundRectangle2D.Double(x, y, w, h, 6, 6));
        g2.drawImage(flag, x, y, w, h, null);
        waveShading(g2, x, y, w, h);
        g2.setClip(oldClip);
        g2.setColor(new Color(30, 26, 20, 170));
        g2.setStroke(new BasicStroke(1.1f));
        g2.drawRoundRect(x, y, w, h, 6, 6);
        g2.setComposite(old);
    }

    /** Flag cloth spread on the ground: flag clipped to a flat oval
     *  under the group's feet, like a regimental colour laid down. */
    private void drawFlagGround(Graphics2D g2, String nationality, int cx,
                                int bottom, int width, boolean acted) {
        int w = Math.max(30, width + 14);
        int h = Math.max(14, (int) Math.round(w * 0.42));
        int x = cx - w / 2, y = bottom - h / 2 - 1;
        BufferedImage flag = flagCloth(nationality, w, h);
        if (flag == null) return;
        java.awt.Composite old = g2.getComposite();
        g2.setComposite(java.awt.AlphaComposite.getInstance(
                java.awt.AlphaComposite.SRC_OVER, acted ? 0.50f : 0.92f));
        Shape oldClip = g2.getClip();
        g2.clip(new java.awt.geom.Ellipse2D.Double(x, y, w, h));
        g2.drawImage(flag, x, y, w, h, null);
        // Ground shading: darker towards the near edge.
        for (int i = 0; i < 5; i++) {
            g2.setColor(new Color(0, 0, 0, 10 + i * 9));
            g2.fillRect(x, y + h * (i + 1) / 5 - h / 10, w, h / 10 + 1);
        }
        g2.setClip(oldClip);
        g2.setColor(new Color(30, 26, 20, 160));
        g2.setStroke(new BasicStroke(1.1f));
        g2.drawOval(x, y, w, h);
        g2.setComposite(old);
    }

    /** Small flag on a pole behind the group's left flank. */
    private void drawFlagPole(Graphics2D g2, String nationality, int cx,
                              int bottom, int width, int height, boolean acted) {
        int poleX = cx - Math.max(18, width / 2) + 3;
        int fw = Math.min(22, Math.max(13, (int) Math.round(width * 0.30)));
        int fh = Math.max(8, fw * 3 / 5);
        int top = bottom - Math.max(30, height + 4);
        BufferedImage flag = flagCloth(nationality, fw, fh);
        if (flag == null) return;
        java.awt.Composite old = g2.getComposite();
        g2.setComposite(java.awt.AlphaComposite.getInstance(
                java.awt.AlphaComposite.SRC_OVER, acted ? 0.55f : 0.95f));
        // Waving cloth: sine top/bottom edges, flag image clipped in.
        Path2D cloth = new Path2D.Double();
        int steps = 16;
        for (int i = 0; i <= steps; i++) {
            double fx = poleX + (double) fw * i / steps;
            double fy = top + Math.sin(i * 0.85) * fh * 0.07;
            if (i == 0) cloth.moveTo(fx, fy); else cloth.lineTo(fx, fy);
        }
        for (int i = steps; i >= 0; i--) {
            double fx = poleX + (double) fw * i / steps;
            double fy = top + fh + Math.sin(i * 0.85 + 0.6) * fh * 0.07;
            cloth.lineTo(fx, fy);
        }
        cloth.closePath();
        Shape oldClip = g2.getClip();
        g2.clip(cloth);
        g2.drawImage(flag, poleX, top - fh / 8, fw, fh + fh / 4, null);
        waveShading(g2, poleX, top - fh / 8, fw, fh + fh / 4);
        g2.setClip(oldClip);
        g2.setColor(new Color(30, 26, 20, 150));
        g2.setStroke(new BasicStroke(1.0f));
        g2.draw(cloth);
        // Pole and finial.
        g2.setColor(new Color(74, 54, 36));
        g2.setStroke(new BasicStroke(1.6f));
        g2.drawLine(poleX, top - 2, poleX, bottom + 2);
        g2.setColor(new Color(227, 185, 60));
        g2.fillOval(poleX - 2, top - 5, 4, 4);
        g2.setComposite(old);
    }

    /** Vertical soft bands simulating cloth folds. */
    private void waveShading(Graphics2D g2, int x, int y, int w, int h) {
        int bands = 14;
        for (int i = 0; i < bands; i++) {
            double s = Math.sin(i * 1.35);
            if (s > 0) {
                g2.setColor(new Color(255, 255, 255, (int) (s * 34)));
            } else {
                g2.setColor(new Color(0, 0, 0, (int) (-s * 42)));
            }
            g2.fillRect(x + w * i / bands, y,
                    w * (i + 1) / bands - w * i / bands + 1, h);
        }
    }

    /**
     * Deliberate glow colour per nationality (coat colour, brightened
     * so it reads as a glow on the pale map) — never palette order, so
     * Sweden is blue even when it is the first side. If the colour
     * would be hard to tell from the opposing side's dominant
     * nationality colour, the non-Swedish side shifts to a contrasting
     * colour instead (Sweden always keeps its blue).
     */
    private Color glowColour(GameState state, String nationality, Side side) {
        Color own = nationalityGlow(nationality, state, side);
        Color opponent = dominantGlow(state, side);
        if (opponent == null || colourDistance(own, opponent) >= 110) return own;
        if ("SWEDEN".equalsIgnoreCase(nationality == null ? "" : nationality)) return own;
        // Only shift when this side is not the one carrying the colour
        // the opponent also carries as its dominant nationality, or
        // when Sweden is opposite: the shifted side takes the first
        // contrast colour far from the opponent's.
        for (Color contrast : new Color[]{new Color(0xC0392B), new Color(0xE67E22),
                new Color(0x8E44AD), new Color(0x148F77), new Color(0x2E6BD8)}) {
            if (colourDistance(contrast, opponent) >= 140) return contrast;
        }
        return own;
    }

    /** Most common nationality glow among the other sides' alive units. */
    private Color dominantGlow(GameState state, Side side) {
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        String best = null;
        for (Unit u : state.units()) {
            if (!u.alive() || u.side().equals(side)) continue;
            int n = counts.merge(u.nationality(), 1, Integer::sum);
            if (best == null || n > counts.get(best)) best = u.nationality();
        }
        return best == null ? null : nationalityGlow(best, state, side);
    }

    private static double colourDistance(Color a, Color b) {
        int dr = a.getRed() - b.getRed();
        int dg = a.getGreen() - b.getGreen();
        int db = a.getBlue() - b.getBlue();
        return Math.sqrt(dr * dr + dg * dg + db * db);
    }

    /** Coat colour per nationality, brightened for use as a glow. */
    private Color nationalityGlow(String nationality, GameState state, Side side) {
        return switch (nationality == null ? "" : nationality.toUpperCase()) {
            case "SWEDEN" -> new Color(0x2563C9);          // Carolean blue
            case "SAXONY" -> new Color(0xC0392B);          // Saxon red coat
            case "FRANCE" -> new Color(0x5B9BD5);          // light blue
            case "BRITAIN", "ROYALIST", "DENMARK" -> new Color(0xC0392B);
            case "AUSTRIA" -> new Color(0xD9B45B);         // white coat -> pale gold glow
            case "PRUSSIA", "PORTUGAL", "AMERICA" -> new Color(0x1F4E9E);
            case "RUSSIA", "TURKEY" -> new Color(0x2E9E4F);
            case "NETHERLANDS" -> new Color(0xE67E22);
            case "SPAIN" -> new Color(0xE3C33C);
            case "BAVARIA" -> new Color(0x7FB3D5);
            case "POLAND", "SAVOY" -> new Color(0xD95F8E);
            case "GERMANY", "REBEL", "ZAPORIZHIAN_HOST" ->
                    new Color(0x5A5A6E);                   // black coat -> slate
            default -> sideColour(state, side);
        };
    }


    /**
     * Simplified scenario-preview counter: icon (unit/baggage) or
     * portrait (leader) filling the counter on the nationality
     * colour with a side-colour border — no MP/VP strip, name or
     * rating, so the piece reads at preview size. Without a usable
     * image (placeholder mode) the type code / leader
     * initials / "BAG" stands in for the icon, still without numbers.
     */
    private void drawPreviewCounter(Graphics2D g2, GameState state, Rectangle r,
                                    String nationality, Side side,
                                    BufferedImage image, String fallbackText) {
        Color fill = nationalityColour(nationality, state, side);
        g2.setColor(fill);
        g2.fillRoundRect(r.x, r.y, r.width, r.height, 7, 7);
        if (image != null) {
            Shape oldClip = clipCounter(g2, r, 7);
            drawCounterImage(g2, image, r, false);
            g2.setClip(oldClip);
        } else {
            g2.setColor(readableTextOn(fill));
            drawFitted(g2, fallbackText, r, r.y + r.height / 2 + 5, 15, true);
        }
        g2.setColor(sideColour(state, side));
        g2.setStroke(new BasicStroke(2f));
        g2.drawRoundRect(r.x, r.y, r.width, r.height, 7, 7);
    }

    private static String leaderInitials(String name) {
        StringBuilder initials = new StringBuilder();
        for (String part : name.replace('_', ' ').split(" ")) {
            if (!part.isEmpty() && Character.isUpperCase(part.charAt(0))) {
                initials.append(part.charAt(0));
                if (initials.length() == 2) break;
            }
        }
        return initials.length() == 0 ? "L" : initials.toString();
    }

    private void drawUnitCounter(Graphics2D g2, GameState state, Unit u, Rectangle r) {
        drawUnitCounter(g2, state, u, r, 0, 1);
    }

    private void drawUnitCounter(Graphics2D g2, GameState state, Unit u, Rectangle r,
                                 int stackIndex, int stackCount) {
        if (previewState != null) {
            drawPreviewCounter(g2, state, r, u.nationality(), u.side(),
                    graphics.mode() == GraphicsAssets.Mode.CLEANROOM
                            ? graphics.counter(u) : null,
                    u.type().code());
            return;
        }
        if (miniatures) {
            BufferedImage figure = graphics.figureImage(u);
            if (figure != null) {
                drawMiniature(g2, state, u, r, figure, stackIndex, stackCount);
                return;
            }
            // No figure for this nation yet: symbolic counter, but on
            // the same nation-colour glow pool as the miniatures.
            drawMiniatureBackdrop(g2, state, u.nationality(), u.side(),
                    r.x + r.width / 2, r.y + r.height + 6,
                    (int) (r.width * 1.5), r.height + 12, u.actedThisTurn());
        }
        BufferedImage image = graphics.counter(u);
        boolean selected = previewState == null && controller.selectedUnit() != null
                && controller.selectedUnit().id() == u.id();
        if (image != null && graphics.mode() == GraphicsAssets.Mode.CLEANROOM) {
            // Nationality-colour disc, icon, and a readable type+MP strip:
            // the art must never cost legibility (owner decision).
            g2.setColor(nationalityColour(u.nationality(), state, u.side()));
            g2.fillRoundRect(r.x, r.y, r.width, r.height, 7, 7);
            int strip = r.height >= 25 ? 11 : 0;
            // Clip the icon to the counter shape: no part of the slice
            // (fringe, grid remnant) can spill past the disc edge.
            Shape oldClip = clipCounter(g2, r, 7);
            drawCounterImage(g2, image,
                    new Rectangle(r.x, r.y, r.width, r.height - strip),
                    u.actedThisTurn());
            g2.setClip(oldClip);
            g2.setColor(selected ? Color.YELLOW : sideColour(state, u.side()));
            g2.setStroke(new BasicStroke(selected ? 3f : 2f));
            g2.drawRoundRect(r.x, r.y, r.width, r.height, 7, 7);
            if (strip > 0) {
                g2.setColor(new Color(0, 0, 0, 185));
                g2.fillRect(r.x, r.y + r.height - strip, r.width, strip);
                g2.setColor(Color.WHITE);
                drawFitted(g2, u.type().code() + " " + u.mp()
                                + "  VP " + EventText.vp(u.vp()),
                        r, r.y + r.height - 2, 9, true);
            } else {
                g2.setColor(new Color(0x2E2A24));
                g2.fillOval(r.x + r.width - 14, r.y + r.height - 14, 14, 14);
                g2.setColor(Color.WHITE);
                g2.setFont(new Font("SansSerif", Font.BOLD, 10));
                String mp = Integer.toString(u.mp());
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(mp, r.x + r.width - 14 + (14 - fm.stringWidth(mp)) / 2,
                        r.y + r.height - 3);
            }
            if (previewState == null && state.capReductionUnitId() != null && state.capReductionUnitId() == u.id()) {
                g2.setColor(new Color(0xE8C81F));
                g2.fillOval(r.x + r.width - 15, r.y - 6, 16, 13);
                g2.setColor(Color.BLACK);
                g2.setFont(new Font("SansSerif", Font.BOLD, 8));
                g2.drawString("-1", r.x + r.width - 12, r.y + 4);
            }
            return;
        }
        if (image != null) {
            // Counter image on a side-colour counter shape, clipped to it.
            g2.setColor(sideColour(state, u.side()).darker());
            g2.fillRoundRect(r.x, r.y, r.width, r.height, 7, 7);
            Shape oldClip = clipCounter(g2, r, 7);
            drawCounterImage(g2, image, r, u.actedThisTurn());
            g2.setClip(oldClip);
            g2.setColor(selected ? Color.YELLOW : new Color(0x2E2A24));
            g2.setStroke(new BasicStroke(selected ? 3f : 1.4f));
            g2.drawRoundRect(r.x, r.y, r.width, r.height, 7, 7);
            // Current MP badge (printed MP on the slice may differ when the
            // nearest printed value had to be used).
            g2.setColor(new Color(0x2E2A24));
            g2.fillOval(r.x + r.width - 14, r.y + r.height - 14, 14, 14);
            g2.setColor(Color.WHITE);
            g2.setFont(new Font("SansSerif", Font.BOLD, 10));
            String mp = Integer.toString(u.mp());
            FontMetrics fm = g2.getFontMetrics();
            g2.drawString(mp, r.x + r.width - 14 + (14 - fm.stringWidth(mp)) / 2,
                    r.y + r.height - 3);
            if (previewState == null && state.capReductionUnitId() != null && state.capReductionUnitId() == u.id()) {
                g2.setColor(new Color(0xE8C81F));
                g2.fillOval(r.x + r.width - 15, r.y - 6, 16, 13);
                g2.setColor(Color.BLACK);
                g2.setFont(new Font("SansSerif", Font.BOLD, 8));
                g2.drawString("-1", r.x + r.width - 12, r.y + 4);
            }
            return;
        }
        Color fill = sideColour(state, u.side());
        g2.setColor(fill);
        g2.fillRoundRect(r.x, r.y, r.width, r.height, 7, 7);
        if (u.actedThisTurn()) {
            g2.setColor(new Color(0, 0, 0, 110));
            g2.fillRoundRect(r.x, r.y, r.width, r.height, 7, 7);
        }
        g2.setColor(selected ? Color.YELLOW : Color.WHITE);
        g2.setStroke(new BasicStroke(selected ? 3f : 1.4f));
        g2.drawRoundRect(r.x, r.y, r.width, r.height, 7, 7);
        g2.setColor(Color.WHITE);
        boolean twoLines = r.height >= 25;
        // Type code and current MP are the two things read constantly;
        // make them as large as the cell allows.
        drawFitted(g2, u.type().code() + " " + u.mp(), r,
                twoLines ? r.y + 16 : r.y + r.height / 2 + 5, 16, true);
        if (twoLines) {
            drawFitted(g2, "VP " + EventText.vp(u.vp()) + " #" + u.id(), r, r.y + r.height - 4, 9, true);
        }
        if (previewState == null && state.capReductionUnitId() != null && state.capReductionUnitId() == u.id()) {
            g2.setColor(new Color(0xE8C81F));
            g2.fillOval(r.x + r.width - 15, r.y - 6, 16, 13);
            g2.setColor(Color.BLACK);
            g2.setFont(new Font("SansSerif", Font.BOLD, 8));
            g2.drawString("-1", r.x + r.width - 12, r.y + 4);
        }
        if (u.actedThisTurn()) {
            g2.setColor(new Color(255, 255, 255, 190));
            g2.setFont(new Font("SansSerif", Font.BOLD, 8));
            g2.drawString("acted", r.x + 3, r.y + 9);
        }
    }

    private void drawLeaderCounter(Graphics2D g2, GameState state, Leader l, Rectangle r) {
        if (previewState != null) {
            drawPreviewCounter(g2, state, r, l.nationality(), l.side(),
                    graphics.counter(l), leaderInitials(l.name()));
            return;
        }
        boolean selected = previewState == null && controller.selectedLeader() != null && controller.selectedLeader().id() == l.id();
        if (miniatures) {
            drawMiniatureBackdrop(g2, state, l.nationality(), l.side(),
                    r.x + r.width / 2, r.y + r.height + 6,
                    (int) (r.width * 1.5), r.height + 12, l.actedThisTurn());
        }
        BufferedImage image = graphics.counter(l);
        if (image != null && graphics.mode() == GraphicsAssets.Mode.CLEANROOM) {
            // Portrait on the leader's nationality colour (same palette
            // as the unit counters); side-colour border for ownership,
            // name + rating (+ AC / charismatic star) on a bottom strip.
            g2.setColor(nationalityColour(l.nationality(), state, l.side()));
            g2.fillRoundRect(r.x, r.y, r.width, r.height, 9, 9);
            Shape oldClip = clipCounter(g2, r, 9);
            drawCounterImage(g2, image, r, l.actedThisTurn());
            g2.setClip(oldClip);
            g2.setColor(selected ? Color.YELLOW : sideColour(state, l.side()));
            g2.setStroke(new BasicStroke(selected ? 3.2f : 2.6f));
            g2.drawRoundRect(r.x, r.y, r.width, r.height, 9, 9);
            if (r.height >= 25) {
                g2.setColor(new Color(0, 0, 0, 185));
                g2.fillRect(r.x, r.y + r.height - 11, r.width, 11);
                g2.setColor(Color.WHITE);
                drawFitted(g2, l.name().replace('_', ' ') + " " + l.rating()
                                + (l.charismatic() ? "*" : "")
                                + (l.isArmyCommander() ? " AC" : ""),
                        r, r.y + r.height - 2, 8, true);
            } else {
                g2.setColor(new Color(0xE8D44D));
                g2.fillOval(r.x + r.width - 14, r.y + r.height - 14, 14, 14);
                g2.setColor(Color.BLACK);
                g2.setFont(new Font("SansSerif", Font.BOLD, 10));
                String rating = Integer.toString(l.rating());
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(rating, r.x + r.width - 14 + (14 - fm.stringWidth(rating)) / 2,
                        r.y + r.height - 3);
            }
            return;
        }
        if (image != null) {
            g2.setColor(nationalityColour(l.nationality(), state, l.side()));
            g2.fillRoundRect(r.x, r.y, r.width, r.height, 9, 9);
            Shape oldClip = clipCounter(g2, r, 9);
            drawCounterImage(g2, image, r, l.actedThisTurn());
            g2.setClip(oldClip);
            g2.setColor(selected ? Color.YELLOW : sideColour(state, l.side()));
            g2.setStroke(new BasicStroke(selected ? 3.2f : 1.6f));
            g2.drawRoundRect(r.x, r.y, r.width, r.height, 9, 9);
            if (r.height >= 25) {
                g2.setColor(new Color(0, 0, 0, 170));
                g2.fillRect(r.x, r.y + r.height - 12, r.width, 12);
                g2.setColor(Color.WHITE);
                drawFitted(g2, l.name(), r, r.y + r.height - 3, 9, true);
            }
            return;
        }
        Color leaderFill = nationalityColour(l.nationality(), state, l.side());
        g2.setColor(leaderFill);
        g2.fillRoundRect(r.x, r.y, r.width, r.height, 9, 9);
        if (l.actedThisTurn()) {
            g2.setColor(new Color(0, 0, 0, 90));
            g2.fillRoundRect(r.x, r.y, r.width, r.height, 9, 9);
        }
        // Side colour as a thick border so ownership is unambiguous.
        g2.setColor(selected ? Color.YELLOW : sideColour(state, l.side()));
        g2.setStroke(new BasicStroke(selected ? 3.2f : 2.6f));
        g2.drawRoundRect(r.x, r.y, r.width, r.height, 9, 9);
        g2.setColor(readableTextOn(leaderFill));
        boolean twoLines = r.height >= 25;
        if (twoLines) {
            drawFitted(g2, l.name(), r, r.y + 14, 12, true);
            drawFitted(g2, (l.isArmyCommander() ? "AC " : "") + "rating " + l.rating()
                            + (l.charismatic() ? " *" : ""),
                    r, r.y + r.height - 4, 9, true);
        } else {
            drawFitted(g2, l.name() + " " + l.rating(), r, r.y + r.height / 2 + 4, 11, true);
        }
    }

    /**
     * Baggage train counter: wagon / "BAG" + VP on the train's
     * nationality colour (like leaders), side-colour border for
     * ownership (yellow when selected).
     */
    private void drawBaggageCounter(Graphics2D g2, GameState state, BaggageTrain b, Rectangle r) {
        boolean selected = previewState == null && controller.selectedBaggage() != null
                && controller.selectedBaggage().id() == b.id();
        if (previewState != null) {
            drawPreviewCounter(g2, state, r, b.nationality(), b.side(),
                    graphics.baggageImage(), "BAG");
            return;
        }
        if (miniatures) {
            drawMiniatureBackdrop(g2, state, b.nationality(), b.side(),
                    r.x + r.width / 2, r.y + r.height + 6,
                    (int) (r.width * 1.5), r.height + 12, b.actedThisTurn());
        }
        Color baggageFill = nationalityColour(b.nationality(), state, b.side());
        BufferedImage image = graphics.baggageImage();
        if (image != null) {
            g2.setColor(baggageFill);
            g2.fillRoundRect(r.x, r.y, r.width, r.height, 7, 7);
            int strip = r.height >= 25 ? 11 : 0;
            Shape oldClip = clipCounter(g2, r, 7);
            drawCounterImage(g2, image,
                    new Rectangle(r.x, r.y, r.width, r.height - strip),
                    b.actedThisTurn());
            g2.setClip(oldClip);
            g2.setColor(selected ? Color.YELLOW : sideColour(state, b.side()));
            g2.setStroke(new BasicStroke(selected ? 3f : 2f));
            g2.drawRoundRect(r.x, r.y, r.width, r.height, 7, 7);
            if (strip > 0) {
                g2.setColor(new Color(0, 0, 0, 185));
                g2.fillRect(r.x, r.y + r.height - strip, r.width, strip);
                g2.setColor(Color.WHITE);
                drawFitted(g2, "BAG VP " + EventText.vp(b.vp()), r,
                        r.y + r.height - 2, 9, true);
            }
            return;
        }
        g2.setColor(baggageFill);
        g2.fillRoundRect(r.x, r.y, r.width, r.height, 7, 7);
        // Contrasting band across the middle so it never reads as a
        // unit counter: pale on dark nationality fills, dark on light
        // ones (e.g. Austria white, Spain yellow) where pale would vanish.
        Color textOnFill = readableTextOn(baggageFill);
        Color band = textOnFill == Color.WHITE
                ? new Color(0xE8DCC0) : new Color(0x2E2A24);
        g2.setColor(band);
        g2.fillRect(r.x + 2, r.y + r.height / 2 - 5, r.width - 4, 10);
        if (b.actedThisTurn()) {
            g2.setColor(new Color(0, 0, 0, 110));
            g2.fillRoundRect(r.x, r.y, r.width, r.height, 7, 7);
        }
        g2.setColor(selected ? Color.YELLOW : sideColour(state, b.side()));
        g2.setStroke(new BasicStroke(selected ? 3f : 2f));
        g2.drawRoundRect(r.x, r.y, r.width, r.height, 7, 7);
        boolean twoLines = r.height >= 25;
        // In a short cell "BAG" sits on the middle band, not the fill.
        g2.setColor(twoLines ? textOnFill : readableTextOn(band));
        drawFitted(g2, "BAG", r, twoLines ? r.y + 13 : r.y + r.height / 2 + 4, 13, true);
        if (twoLines) {
            g2.setColor(readableTextOn(band));
            drawFitted(g2, "VP " + EventText.vp(b.vp()), r, r.y + r.height / 2 + 4, 9, true);
            g2.setColor(textOnFill);
            drawFitted(g2, "#" + b.id(), r, r.y + r.height - 3, 8, true);
        }
        if (b.actedThisTurn()) {
            g2.setColor(new Color(textOnFill.getRed(), textOnFill.getGreen(),
                    textOnFill.getBlue(), 210));
            g2.setFont(new Font("SansSerif", Font.BOLD, 8));
            g2.drawString("acted", r.x + 3, r.y + 9);
        }
    }

    /** Clips to the counter's rounded shape (intersect only); returns old clip. */
    private Shape clipCounter(Graphics2D g2, Rectangle r, int arc) {
        Shape oldClip = g2.getClip();
        g2.clip(new java.awt.geom.RoundRectangle2D.Double(
                r.x, r.y, r.width, r.height, arc, arc));
        return oldClip;
    }

    /**
     * Draws a sliced counter image contain-fitted into the cell. No
     * border is drawn around the image itself: the previous white
     * rectangle around the fitted image was the "white edge" around
     * every unit/leader picture. The caller fills and outlines the
     * counter shape (side/nationality colour) and clips to it; the
     * acted overlay covers the whole cell, not the image rectangle, so
     * it cannot leave a visible square edge either.
     */
    private void drawCounterImage(Graphics2D g2, BufferedImage image, Rectangle r,
                                  boolean acted) {
        double scale = Math.min((double) r.width / image.getWidth(),
                (double) r.height / image.getHeight());
        double w = image.getWidth() * scale;
        double h = image.getHeight() * scale;
        AffineTransform transform = new AffineTransform();
        transform.translate(r.x + (r.width - w) / 2, r.y + (r.height - h) / 2);
        transform.scale(scale, scale);
        g2.drawImage(image, transform, null);
        if (acted) {
            g2.setColor(new Color(0, 0, 0, 110));
            g2.fillRect(r.x, r.y, r.width, r.height);
        }
    }

    private void drawOverflowCounter(Graphics2D g2, Rectangle r, int hidden) {
        g2.setColor(new Color(0x44403A));
        g2.fillRoundRect(r.x, r.y, r.width, r.height, 7, 7);
        g2.setColor(Color.WHITE);
        g2.setStroke(new BasicStroke(1.4f));
        g2.drawRoundRect(r.x, r.y, r.width, r.height, 7, 7);
        drawFitted(g2, "+" + hidden, r, r.y + r.height / 2 + 5, 13, true);
    }

    /** Draws centred text, shrinking the font (then truncating) to fit the counter. */
    private void drawFitted(Graphics2D g2, String text, Rectangle r, int baselineY,
                            int startSize, boolean bold) {
        String shown = text;
        for (int size = startSize; size >= 7; size--) {
            g2.setFont(new Font("SansSerif", bold ? Font.BOLD : Font.PLAIN, size));
            if (g2.getFontMetrics().stringWidth(shown) <= r.width - 4) break;
            if (size == 7) {
                while (shown.length() > 1
                        && g2.getFontMetrics().stringWidth(shown + ".") > r.width - 4) {
                    shown = shown.substring(0, shown.length() - 1);
                }
                if (!shown.equals(text)) shown = shown + ".";
            }
        }
        FontMetrics fm = g2.getFontMetrics();
        g2.drawString(shown, r.x + (r.width - fm.stringWidth(shown)) / 2, baselineY);
    }

    // ------------------------------------------------------------- animation

    /**
     * Renders the current animation step over the final state. All
     * geometry is in board coordinates, so pan/zoom applies uniformly.
     * Particles are deterministic per step seed (same frame every
     * repaint, capped counts, no allocation-heavy pooling needed at
     * this scale).
     */
    private void drawAnimation(Graphics2D g2, GameState state) {
        Animation.Step step = controller.currentAnimationStep();
        if (step == null) {
            // Between decision submissions: carried pieces (attacker
            // at the lunge border) stay drawn where they were.
            for (Animation.Placed held : controller.currentAnimationHeld()) {
                drawGhostCounter(g2, state, held.piece(),
                        new Point2D.Double(held.x(), held.y()), 1.0,
                        held.w(), held.h());
            }
            return;
        }
        double t = controller.animationProgress();
        // Pieces whose step has not come yet stay where they were
        // drawn before the command (no jump to the final hex).
        for (Animation.Placed held : controller.currentAnimationHeld()) {
            drawGhostCounter(g2, state, held.piece(),
                    new Point2D.Double(held.x(), held.y()), 1.0,
                    held.w(), held.h());
        }
        if (step instanceof Animation.Move move) {
            Point2D.Double pos = movePosition(move, t);
            drawGhostCounter(g2, state, move.piece(), pos, 1.0);
        } else if (step instanceof Animation.Parallel parallel) {
            // Defender flees while the attacker advances in behind it.
            for (Animation.Move move : parallel.moves()) {
                double mt = Math.min(1.0, t * step.durationMillis()
                        / Math.max(1, move.durationMillis()));
                drawGhostCounter(g2, state, move.piece(),
                        movePosition(move, mt), 1.0);
            }
        } else if (step instanceof Animation.Shake shake) {
            drawGhostCounter(g2, state, shake.placed().piece(),
                    new Point2D.Double(shake.placed().x(), shake.placed().y()),
                    1.0, shake.placed().w(), shake.placed().h());
        } else if (step instanceof Animation.Fire fire) {
            drawGhosts(g2, state, fire.ghosts(), fire.target(), fire.hits(), t);
            drawFire(g2, fire, t);
        } else if (step instanceof Animation.Lunge lunge) {
            drawGhosts(g2, state, lunge.ghosts(), lunge.target(), lunge.hits(), t);
            // From the attacker's graphical position to the attacked
            // hex's border; stays there when a following step (advance
            // or its own retreat) continues from the border.
            Point2D.Double start = new Point2D.Double(lunge.fx(), lunge.fy());
            Point2D.Double clash = lunge.borderPoint();
            double phase = t < 0.35 ? easeOut(t / 0.35)
                    : t < 0.72 || lunge.stayAtBorder() ? 1.0
                    : 1.0 - easeInOut((t - 0.72) / 0.28);
            Point2D.Double pos = new Point2D.Double(
                    start.x + (clash.x - start.x) * phase,
                    start.y + (clash.y - start.y) * phase);
            drawGhostCounter(g2, state, lunge.attacker(), pos, 1.0);
            if (t >= 0.32 && t <= 0.85) {
                double clashT = (t - 0.32) / 0.53;
                drawSmokeBurst(g2, clash, clashT, lunge.hits(), lunge.seed(), 14);
                if (lunge.hits() > 0 && clashT < 0.35) {
                    drawFlash(g2, clash, 16 * (1 - clashT / 0.35));
                }
            }
        } else if (step instanceof Animation.Pulse pulse) {
            Point2D.Double c = centre(pulse.hex());
            double radius = 8 + 26 * easeOut(t);
            g2.setColor(new Color(0xE8C81F));
            g2.setStroke(new BasicStroke(3f));
            g2.drawOval((int) (c.x - radius), (int) (c.y - radius * 0.8),
                    (int) (radius * 2), (int) (radius * 1.6));
            g2.setFont(new Font("SansSerif", Font.BOLD, 16));
            g2.drawString("+", (int) c.x - 5, (int) c.y - 14 - (int) (10 * t));
        } else if (step instanceof Animation.Burst burst) {
            if (burst.ghost() != null && t < 0.7) {
                drawGhostCounter(g2, state, burst.ghost().piece(),
                        new Point2D.Double(burst.ghost().x(), burst.ghost().y()),
                        1.0 - t / 0.7, burst.ghost().w(), burst.ghost().h());
            }
            drawSmokeBurst(g2, centre(burst.hex()), t, 2, burst.seed(), 16);
        } else if (step instanceof Animation.Fade fade) {
            Point2D.Double c = new Point2D.Double(fade.fx(), fade.fy());
            c.y -= 14 * t;
            drawGhostCounter(g2, state, fade.piece(), c, 1.0 - t);
        }
        drawMoraleHits(g2, state, t);
    }

    /**
     * Morale loss feedback (owner request): the unit shakes a little
     * and flashes red when it loses a morale point. Tied to the
     * engine's UnitHit events; stronger with more points lost, and
     * timed to the impact part of the causing step.
     */
    private void drawMoraleHits(Graphics2D g2, GameState state, double t) {
        var hits = controller.currentAnimationMorale();
        if (hits.isEmpty() || t < 0.22) return;
        double local = Math.min(1.0, (t - 0.22) / 0.73);
        for (Animation.MoraleHit hit : hits) {
            Animation.Placed placed = hit.placed();
            double amp = Math.min(4.0, 1.6 + hit.losses()) * (1 - local);
            double dx = Math.sin(local * 55) * amp;
            double dy = Math.cos(local * 47) * amp * 0.4;
            Point2D.Double pos = new Point2D.Double(
                    placed.x() + dx, placed.y() + dy);
            drawGhostCounter(g2, state, placed.piece(), pos, 1.0,
                    placed.w(), placed.h());
            int alpha = (int) ((90 + 80 * Math.abs(Math.sin(local * 18)))
                    * (1 - local * 0.55));
            g2.setColor(new Color(205, 35, 25, Math.max(0, Math.min(200, alpha))));
            int w = placed.w(), h = placed.h();
            g2.fillRoundRect((int) Math.round(pos.x - w / 2.0),
                    (int) Math.round(pos.y - h / 2.0), w, h, 8, 8);
            g2.setColor(new Color(255, 90, 70, Math.max(0, alpha)));
            g2.setStroke(new BasicStroke(2f));
            g2.drawRoundRect((int) Math.round(pos.x - w / 2.0),
                    (int) Math.round(pos.y - h / 2.0), w, h, 8, 8);
        }
    }

    private Point2D.Double movePosition(Animation.Move move, double t) {
        List<Hex> waypoints = move.waypoints();
        // Graphical endpoints: start where the piece was last drawn
        // (stack cell, lunge border), end on its destination cell;
        // intermediate hexes pass through their centres.
        List<Point2D.Double> points = new ArrayList<>();
        points.add(new Point2D.Double(move.fx(), move.fy()));
        for (int i = 1; i < waypoints.size() - 1; i++) {
            points.add(centre(waypoints.get(i)));
        }
        if (waypoints.size() > 1) {
            points.add(new Point2D.Double(move.tx(), move.ty()));
        }
        if (points.size() == 1) return points.get(0);
        double eased = switch (move.tempo()) {
            // Charge accelerates: slow start, fast arrival.
            case CHARGE -> t * t * (0.55 + 0.45 * t);
            case RETREAT -> easeOut(t);
            case NORMAL, ADVANCE -> easeInOut(t);
        };
        double total = points.size() - 1;
        double at = Math.min(total - 1e-9, eased * total);
        int segment = (int) at;
        double frac = at - segment;
        Point2D.Double a = points.get(segment);
        Point2D.Double b = points.get(segment + 1);
        return new Point2D.Double(a.x + (b.x - a.x) * frac,
                a.y + (b.y - a.y) * frac);
    }

    private static double easeInOut(double t) {
        t = Math.max(0, Math.min(1, t));
        return t * t * (3 - 2 * t);
    }

    private static double easeOut(double t) {
        t = Math.max(0, Math.min(1, t));
        return 1 - (1 - t) * (1 - t);
    }

    /** Eliminated pieces stay visible (shaking when hit) until impact. */
    private void drawGhosts(Graphics2D g2, GameState state,
                            List<Animation.Placed> ghosts, Hex hex,
                            int hits, double t) {
        if (ghosts.isEmpty()) return;
        double shake = hits > 0 && t > 0.25
                ? Math.sin(t * 70) * 2.2 * (1 - t) : 0;
        for (Animation.Placed ghost : ghosts) {
            Point2D.Double pos = new Point2D.Double(ghost.x() + shake, ghost.y());
            drawGhostCounter(g2, state, ghost.piece(), pos,
                    t > 0.8 ? 1 - (t - 0.8) / 0.2 : 1.0, ghost.w(), ghost.h());
        }
    }

    private void drawGhostCounter(Graphics2D g2, GameState state,
                                  Animation.Piece piece, Point2D.Double pos,
                                  double alpha) {
        drawGhostCounter(g2, state, piece, pos, alpha, 46, 32);
    }

    private void drawGhostCounter(Graphics2D g2, GameState state,
                                  Animation.Piece piece, Point2D.Double pos,
                                  double alpha, int w, int h) {
        if (piece == null || alpha <= 0) return;
        Rectangle r = new Rectangle((int) Math.round(pos.x - w / 2.0),
                (int) Math.round(pos.y - h / 2.0), w, h);
        java.awt.Composite old = g2.getComposite();
        if (alpha < 1.0) {
            g2.setComposite(java.awt.AlphaComposite.getInstance(
                    java.awt.AlphaComposite.SRC_OVER, (float) alpha));
        }
        // Soft shadow so the moving counter reads above the hexes.
        g2.setColor(new Color(0, 0, 0, 70));
        g2.fillRoundRect(r.x + 3, r.y + 4, r.width, r.height, 8, 8);
        if (piece.unit() != null) drawUnitCounter(g2, state, piece.unit(), r);
        else if (piece.leader() != null) drawLeaderCounter(g2, state, piece.leader(), r);
        else if (piece.baggage() != null) drawBaggageCounter(g2, state, piece.baggage(), r);
        g2.setComposite(old);
    }

    /**
     * Fire effects by style. Line infantry volleys in two synchronised
     * ranks; other foot sporadically; cavalry the same distinction
     * with fewer, smaller puffs; cannons fire three heavy shots with
     * visible cannonballs and impact bursts. Hits (engine outcome)
     * make everything denser/larger with impact smoke, flash and
     * target shake; no effect is thin smoke only.
     */
    private void drawFire(Graphics2D g2, Animation.Fire fire, double t) {
        Point2D.Double from = new Point2D.Double(fire.fx(), fire.fy());
        Point2D.Double target = centre(fire.target());
        double dx = target.x - from.x;
        double dy = target.y - from.y;
        double dist = Math.max(1, Math.hypot(dx, dy));
        double ux = dx / dist;
        double uy = dy / dist;
        double px = -uy;
        double py = ux;
        int hits = fire.hits();
        double intensity = hits <= 0 ? 0.62 : hits == 1 ? 1.12 : 1.38;
        Random rng = new Random(fire.seed());

        switch (fire.style()) {
            case VOLLEY -> {
                // Two ranks, each firing as one: spawn times cluster.
                for (int rank = 0; rank < 2; rank++) {
                    double spawn = rank == 0 ? 0.10 : 0.42;
                    for (int i = 0; i < 7; i++) {
                        double lateral = -19 + i * 6.3;
                        double jitter = (rng.nextDouble() - 0.5) * 0.03;
                        Point2D.Double muzzle = new Point2D.Double(
                                from.x + ux * (15 + rank * 8) + px * lateral,
                                from.y + uy * (15 + rank * 8) + py * lateral);
                        drawPuff(g2, muzzle, ux, uy, t, spawn + jitter, 0.5,
                                16 * intensity, rng);
                    }
                }
            }
            case SPORADIC -> {
                for (int i = 0; i < 13; i++) {
                    double lateral = (rng.nextDouble() - 0.5) * 42;
                    double forward = 9 + rng.nextDouble() * 17;
                    double spawn = rng.nextDouble() * 0.68;
                    Point2D.Double muzzle = new Point2D.Double(
                            from.x + ux * forward + px * lateral,
                            from.y + uy * forward + py * lateral);
                    drawPuff(g2, muzzle, ux, uy, t, spawn, 0.42,
                            13 * intensity, rng);
                }
            }
            case CAVALRY_ORDERED -> {
                for (int i = 0; i < 5; i++) {
                    double lateral = -15 + i * 7.5;
                    double jitter = (rng.nextDouble() - 0.5) * 0.04;
                    Point2D.Double muzzle = new Point2D.Double(
                            from.x + ux * 17 + px * lateral,
                            from.y + uy * 17 + py * lateral);
                    drawPuff(g2, muzzle, ux, uy, t, 0.16 + jitter, 0.46,
                            11 * intensity, rng);
                }
            }
            case CAVALRY_SPORADIC -> {
                for (int i = 0; i < 7; i++) {
                    double lateral = (rng.nextDouble() - 0.5) * 36;
                    double forward = 11 + rng.nextDouble() * 13;
                    double spawn = rng.nextDouble() * 0.62;
                    Point2D.Double muzzle = new Point2D.Double(
                            from.x + ux * forward + px * lateral,
                            from.y + uy * forward + py * lateral);
                    drawPuff(g2, muzzle, ux, uy, t, spawn, 0.4,
                            10.5 * intensity, rng);
                }
            }
            case CANNON -> {
                // Three shots 300 ms apart (at Normal speed; the step
                // duration scales with the speed setting), flights
                // overlapping: the next shot fires before the previous
                // ball lands.
                double duration = fire.durationMillis();
                double interval = Animation.Fire.CANNON_SHOT_INTERVAL_MS / duration;
                double flightSpan = Animation.Fire.CANNON_FLIGHT_MS / duration;
                double impactSpan = Animation.Fire.CANNON_IMPACT_MS / duration;
                for (int shot = 0; shot < 3; shot++) {
                    double spawn = shot * interval;
                    double lateral = (shot - 1) * 9.0;
                    Point2D.Double muzzle = new Point2D.Double(
                            from.x + ux * 19 + px * lateral,
                            from.y + uy * 19 + py * lateral);
                    Point2D.Double impact = new Point2D.Double(
                            target.x + px * lateral * 0.7 + (rng.nextDouble() - 0.5) * 8,
                            target.y + py * lateral * 0.7 + (rng.nextDouble() - 0.5) * 8);
                    // Heavy muzzle smoke + flash.
                    drawPuff(g2, muzzle, ux, uy, t, spawn, 0.55,
                            22 * intensity, rng);
                    if (t >= spawn && t < spawn + 0.05) {
                        drawFlash(g2, muzzle, 17 * intensity);
                    }
                    // Fast cannonball with a short trail.
                    double flight = (t - spawn) / flightSpan;
                    if (flight >= 0 && flight <= 1) {
                        for (int trail = 3; trail >= 0; trail--) {
                            double f = Math.max(0, flight - trail * 0.045);
                            double bx = muzzle.x + (impact.x - muzzle.x) * f;
                            double by = muzzle.y + (impact.y - muzzle.y) * f
                                    - Math.sin(f * Math.PI) * 5;
                            int radius = trail == 0 ? 4 : 2;
                            g2.setColor(trail == 0
                                    ? new Color(0x1C1A17)
                                    : new Color(60, 55, 48, 130 - trail * 35));
                            g2.fillOval((int) bx - radius, (int) by - radius,
                                    radius * 2, radius * 2);
                        }
                    }
                    // Impact: dust/smoke burst, bigger when it hits.
                    double impactAt = spawn + flightSpan;
                    if (t >= impactAt) {
                        double it = (t - impactAt) / impactSpan;
                        if (it <= 1) {
                            drawSmokeBurst(g2, impact, it,
                                    hits > 0 ? hits : 0, fire.seed() + shot,
                                    hits > 0 ? 13 : 7);
                        }
                    }
                }
            }
        }
        // Musketry impact: only when the fire actually had an effect.
        if (fire.style() != Animation.FireStyle.CANNON && hits > 0 && t > 0.3) {
            double it = (t - 0.3) / 0.62;
            if (it <= 1) {
                drawSmokeBurst(g2, target, it, hits, fire.seed() + 99, 10 + hits * 3);
            }
            if (t < 0.42) drawFlash(g2, target, 13 * intensity);
        }
    }

    /** One smoke puff: grows, drifts downrange/up, fades. */
    private void drawPuff(Graphics2D g2, Point2D.Double origin,
                          double ux, double uy, double t, double spawn,
                          double life, double maxRadius, Random rng) {
        double age = (t - spawn) / life;
        if (age < 0 || age > 1) return;
        double drift = 13 * age;
        double cx = origin.x + ux * drift;
        double cy = origin.y + uy * drift - 6 * age;
        double radius = maxRadius * (0.35 + 0.85 * easeOut(age));
        int alpha = (int) (238 * (1 - age) * Math.min(1, age * 6 + 0.25));
        for (int i = 0; i < 3; i++) {
            double ox = (rng.nextDouble() - 0.5) * radius * 0.9;
            double oy = (rng.nextDouble() - 0.5) * radius * 0.7;
            double r = radius * (0.62 + rng.nextDouble() * 0.4);
            g2.setColor(new Color(232, 229, 222, Math.max(0, alpha - i * 45)));
            g2.fillOval((int) (cx + ox - r), (int) (cy + oy - r),
                    (int) (r * 2), (int) (r * 2));
        }
        // Darker core so smoke reads over pale terrain.
        g2.setColor(new Color(96, 92, 86, Math.max(0, alpha / 2)));
        double core = radius * 0.55;
        g2.fillOval((int) (cx - core), (int) (cy - core),
                (int) (core * 2), (int) (core * 2));
    }

    private void drawSmokeBurst(Graphics2D g2, Point2D.Double centre,
                                double t, int hits, long seed, int puffs) {
        Random rng = new Random(seed);
        int count = hits <= 0 ? Math.max(3, puffs / 2) : puffs + hits * 3;
        for (int i = 0; i < count; i++) {
            double angle = rng.nextDouble() * Math.PI * 2;
            double spawn = rng.nextDouble() * 0.25;
            Point2D.Double origin = new Point2D.Double(
                    centre.x + Math.cos(angle) * 7,
                    centre.y + Math.sin(angle) * 6);
            drawPuff(g2, origin, Math.cos(angle), Math.sin(angle),
                    t, spawn, 0.75, (hits > 0 ? 15 : 10), rng);
        }
        if (hits > 0) {
            // Dirt/debris specks kicked up by effective fire.
            for (int i = 0; i < 10 + hits * 6; i++) {
                double angle = rng.nextDouble() * Math.PI * 2;
                double speed = 12 + rng.nextDouble() * 22;
                double x = centre.x + Math.cos(angle) * speed * t;
                double y = centre.y + Math.sin(angle) * speed * t
                        + 18 * t * t;
                g2.setColor(new Color(0x5A4632));
                g2.fillOval((int) x - 2, (int) y - 2, 4, 4);
            }
        }
    }

    private void drawFlash(Graphics2D g2, Point2D.Double centre, double radius) {
        if (radius <= 0) return;
        g2.setColor(new Color(255, 190, 70, 190));
        g2.fillOval((int) (centre.x - radius), (int) (centre.y - radius),
                (int) (radius * 2), (int) (radius * 2));
        g2.setColor(new Color(255, 240, 190, 220));
        double inner = radius * 0.5;
        g2.fillOval((int) (centre.x - inner), (int) (centre.y - inner),
                (int) (inner * 2), (int) (inner * 2));
    }
}
