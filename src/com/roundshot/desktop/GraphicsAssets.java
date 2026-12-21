package com.roundshot.desktop;

import com.roundshot.core.GameState;
import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Leader;
import com.roundshot.core.TerrainType;
import com.roundshot.core.Unit;
import com.roundshot.core.UnitType;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.Function;

/**
 * Board graphics: original clean-room artwork under
 * {@code assets/cleanroom/} (default when present), with code-drawn
 * placeholders forced by {@code --placeholder-graphics} and used as the
 * per-image fallback whenever an asset is missing. The game never
 * depends on assets. See docs/GRAPHICS.md.
 */
final class GraphicsAssets {
    enum Mode { PLACEHOLDER, CLEANROOM }

    /** Terrain image plus the rotation (degrees, screen-clockwise) to apply. */
    record TerrainArt(BufferedImage image, double rotationDegrees) {}

    private final Path assetsDir;
    private final Mode mode;
    private final Properties properties = new Properties();
    private final Map<String, BufferedImage> cache = new HashMap<>();
    private final boolean present;

    private GraphicsAssets(Path assetsDir, Mode mode, boolean present) {
        this.assetsDir = assetsDir;
        this.mode = mode;
        this.present = present;
    }

    static Mode requestedMode() {
        String value = System.getProperty("roundshot.graphicsMode");
        if (value == null || value.isBlank()) value = System.getenv("ROUNDSHOT_GRAPHICS_MODE");
        return value != null && value.trim().equalsIgnoreCase("placeholder")
                ? Mode.PLACEHOLDER : Mode.CLEANROOM;
    }

    static GraphicsAssets load() {
        Mode mode = requestedMode();
        if (mode == Mode.PLACEHOLDER) {
            return new GraphicsAssets(Path.of("assets"), mode, false);
        }
        String sub = "cleanroom";
        String propsName = "cleanroom.properties";
        for (Path base : new Path[]{Path.of("assets"), Path.of("..", "assets")}) {
            Path dir = base.resolve(sub);
            Path props = dir.resolve(propsName);
            if (Files.isRegularFile(props)) {
                GraphicsAssets assets = new GraphicsAssets(dir, mode, true);
                try (InputStream in = Files.newInputStream(props)) {
                    assets.properties.load(in);
                    return assets;
                } catch (IOException e) {
                    return new GraphicsAssets(dir, mode, false);
                }
            }
            // No properties map, but convention-named clean-room unit
            // art on disk (e.g. a fresh clone with only the tracked
            // symbolic icons / nation figures): load what is there,
            // everything else falls back per image.
            if (mode == Mode.CLEANROOM
                    && Files.isDirectory(dir.resolve("units"))) {
                return new GraphicsAssets(dir, mode, true);
            }
        }
        return new GraphicsAssets(Path.of("assets"), mode, false);
    }

    boolean present() { return present; }
    Mode mode() { return present ? mode : Mode.PLACEHOLDER; }

    String describe() {
        if (mode == Mode.PLACEHOLDER) return "placeholder (forced)";
        if (!present) return "placeholder (no " + mode.name().toLowerCase() + " assets found)";
        return switch (mode) {
            case CLEANROOM -> "clean-room art (default)";
            case PLACEHOLDER -> "placeholder (forced)";
        };
    }

    private BufferedImage image(String key) {
        if (!present || key == null) return null;
        if (cache.containsKey(key)) return cache.get(key);
        BufferedImage image = null;
        String rel = properties.getProperty(key);
        if (rel != null) image = readFile(rel.trim(), key.startsWith("terrain."));
        if (image == null && mode == Mode.CLEANROOM && key.startsWith("unit.")) {
            // Convention path, so icons work without cleanroom.properties.
            // GR (Green) falls back to the old MI binary art files.
            String code = key.substring("unit.".length());
            boolean large = code.endsWith(".large");
            if (large) code = code.substring(0, code.length() - ".large".length());
            for (String c : assetCodes(code)) {
                image = readFile((large ? "units/large/unit_" : "units/unit_")
                        + c + ".png", false);
                if (image != null) break;
            }
        }
        cache.put(key, image);
        return image;
    }

    private BufferedImage readFile(String rel, boolean terrain) {
        String key = "file:" + rel + (terrain ? "#terrain" : "#sprite");
        if (cache.containsKey(key)) return cache.get(key);
        BufferedImage image = null;
        try {
            image = ImageIO.read(assetsDir.resolve(rel).toFile());
        } catch (IOException | RuntimeException e) {
            image = null; // fall back to placeholders
        }
        if (image != null) image = prepare(image, terrain);
        cache.put(key, image);
        return image;
    }

    /** Deterministic variant pick from a comma-separated properties value. */
    private BufferedImage variant(String key, Hex hex) {
        String variants = properties.getProperty(key);
        if (variants == null || variants.isBlank()) return null;
        String[] files = variants.split(",");
        int pick = Math.floorMod(HexGrid.label(hex).hashCode(), files.length);
        return readFile(files[pick].trim(), key.startsWith("terrain."));
    }

    private static boolean nearWhite(int rgb) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        int min = Math.min(r, Math.min(g, b));
        int max = Math.max(r, Math.max(g, b));
        return min > 238 && max - min < 18;
    }

    /**
     * Trims a loaded slice to its solid artwork and, for clean-room
     * sprites, erodes near-white fringe from the silhouette edge.
     */
    private BufferedImage prepare(BufferedImage image, boolean terrain) {
        BufferedImage work = image;
        if (!terrain && mode == Mode.CLEANROOM) {
            work = new BufferedImage(image.getWidth(), image.getHeight(),
                    BufferedImage.TYPE_INT_ARGB);
            java.awt.Graphics2D g2 = work.createGraphics();
            try {
                g2.drawImage(image, 0, 0, null);
            } finally {
                g2.dispose();
            }
            cleanSpriteEdge(work);
        }
        int w = work.getWidth();
        int h = work.getHeight();
        int minX = w;
        int minY = h;
        int maxX = -1;
        int maxY = -1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int argb = work.getRGB(x, y);
                int alpha = argb >>> 24;
                boolean solid = terrain
                        ? alpha >= 128 && !nearWhite(argb)
                        : alpha > 32 && !(alpha < 250 && nearWhite(argb));
                if (solid) {
                    minX = Math.min(minX, x);
                    maxX = Math.max(maxX, x);
                    minY = Math.min(minY, y);
                    maxY = Math.max(maxY, y);
                }
            }
        }
        if (maxX < 0 || (minX == 0 && minY == 0 && maxX == w - 1 && maxY == h - 1)) {
            return work;
        }
        return work.getSubimage(minX, minY, maxX - minX + 1, maxY - minY + 1);
    }

    private static boolean paleFringe(int rgb) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        int min = Math.min(r, Math.min(g, b));
        int max = Math.max(r, Math.max(g, b));
        return min > 215 && max - min < 40;
    }

    /**
     * Clears semi-transparent near-white halo anywhere, erodes opaque
     * near-white and pale pixels adjacent to transparency (independent
     * pass budgets, since the pale blend layer sits under the white
     * outline; stopping at the artwork's dark outline), then extends
     * artwork RGB into the transparent surround so bilinear sampling
     * cannot pull white in.
     */
    private static void cleanSpriteEdge(BufferedImage image) {
        int w = image.getWidth();
        int h = image.getHeight();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int argb = image.getRGB(x, y);
                int alpha = argb >>> 24;
                if (alpha > 0 && alpha < 250 && nearWhite(argb)) {
                    image.setRGB(x, y, 0);
                }
            }
        }
        int nearWhiteDone = 0;
        int paleDone = 0;
        for (int pass = 0; pass < 8; pass++) {
            List<Integer> clear = new ArrayList<>();
            boolean clearedNearWhite = false;
            boolean clearedPale = false;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int argb = image.getRGB(x, y);
                    if ((argb >>> 24) == 0) continue;
                    boolean nearWhite = nearWhiteDone < 6 && nearWhite(argb);
                    boolean pale = paleDone < 2 && paleFringe(argb);
                    if (!nearWhite && !pale) continue;
                    boolean edge = x == 0 || y == 0 || x == w - 1 || y == h - 1
                            || (image.getRGB(x - 1, y) >>> 24) < 16
                            || (image.getRGB(x + 1, y) >>> 24) < 16
                            || (image.getRGB(x, y - 1) >>> 24) < 16
                            || (image.getRGB(x, y + 1) >>> 24) < 16;
                    if (edge) {
                        clear.add(y * w + x);
                        clearedNearWhite |= nearWhite;
                        clearedPale |= pale && !nearWhite;
                    }
                }
            }
            if (clear.isEmpty()) break;
            if (clearedNearWhite) nearWhiteDone++;
            if (clearedPale) paleDone++;
            for (int index : clear) image.setRGB(index % w, index / w, 0);
        }
        boolean[] filled = new boolean[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                filled[y * w + x] = (image.getRGB(x, y) >>> 24) >= 16;
            }
        }
        for (int pass = 0; pass < 6; pass++) {
            boolean[] next = filled.clone();
            boolean changed = false;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    if (filled[y * w + x]) continue;
                    int neighbour = -1;
                    if (x > 0 && filled[y * w + x - 1]) neighbour = image.getRGB(x - 1, y);
                    else if (x < w - 1 && filled[y * w + x + 1]) neighbour = image.getRGB(x + 1, y);
                    else if (y > 0 && filled[(y - 1) * w + x]) neighbour = image.getRGB(x, y - 1);
                    else if (y < h - 1 && filled[(y + 1) * w + x]) neighbour = image.getRGB(x, y + 1);
                    if (neighbour >= 0) {
                        image.setRGB(x, y, neighbour & 0xFFFFFF);
                        next[y * w + x] = true;
                        changed = true;
                    }
                }
            }
            filled = next;
            if (!changed) break;
        }
    }

    /**
     * Terrain art for a hex, rotated to fit: entrenchment works face the
     * scenario facing; clean-room river/bridge tiles rotate so the water
     * connects to neighbouring river/bridge hexes. Null means placeholder.
     */
    TerrainArt terrainArt(GameState state, Hex hex) {
        return terrainArt(state::terrainAt, state.scenario().facingAt(hex), hex);
    }

    /**
     * The same terrain art for a board that is not a game yet (the scenario
     * editor's draft, which may be invalid and so has no GameState):
     * terrain by lookup, the hex's entrenchment facing given directly.
     */
    TerrainArt terrainArt(Function<Hex, TerrainType> terrainAt, Integer facing, Hex hex) {
        if (!present) return null;
        TerrainType terrain = terrainAt.apply(hex);
        switch (terrain) {
            case RIVER -> {
                List<Integer> dirs = riverNeighbourDirs(terrainAt, hex);
                if (dirs.size() >= 2) {
                    int a = dirs.get(0), b = dirs.get(1);
                    int separation = Math.floorMod(b - a, 6);
                    if (separation == 3) {
                        BufferedImage img = image("terrain.RIVER.straight");
                        return img == null ? null : new TerrainArt(img, rotationTo(0, a));
                    }
                    if (separation == 2 || separation == 4) {
                        // Bend tile endpoints are W(3) and NE(1); rotate the
                        // pair onto (a, b) in whichever orientation fits.
                        BufferedImage img = image("terrain.RIVER.bend");
                        if (img == null) return null;
                        for (int step = 0; step < 6; step++) {
                            int e1 = Math.floorMod(3 + step, 6);
                            int e2 = Math.floorMod(1 + step, 6);
                            if ((e1 == a && e2 == b) || (e1 == b && e2 == a)) {
                                return new TerrainArt(img, rotationTo(3, e1));
                            }
                        }
                        return new TerrainArt(img, rotationTo(3, a));
                    }
                    // Adjacent-side junction (60 degrees): no such tile in
                    // the base game either; align the bend to one neighbour.
                    BufferedImage img = image("terrain.RIVER.bend");
                    return img == null ? null : new TerrainArt(img, rotationTo(3, a));
                }
                BufferedImage img = image("terrain.RIVER.straight");
                if (img == null) return null;
                return new TerrainArt(img, dirs.isEmpty() ? 0 : rotationTo(0, dirs.get(0)));
            }
            case BRIDGE -> {
                BufferedImage img = variant("terrain.BRIDGE", hex);
                if (img == null) return null;
                List<Integer> dirs = riverNeighbourDirs(terrainAt, hex);
                return new TerrainArt(img, dirs.isEmpty() ? 0 : rotationTo(0, dirs.get(0)));
            }
            case ENTRENCHMENT -> {
                BufferedImage img = variant("terrain.ENTRENCHMENT", hex);
                if (img == null) return null;
                double rotation = facing == null ? 0
                        : HexGrid.directionBearingDegrees(facing)
                                - HexGrid.directionBearingDegrees(3);
                return new TerrainArt(img, rotation);
            }
            default -> {
                BufferedImage img = variant("terrain." + terrain, hex);
                return img == null ? null : new TerrainArt(img, 0);
            }
        }
    }

    /** Screen-clockwise rotation carrying hexside {@code from} onto {@code to}. */
    private static double rotationTo(int from, int to) {
        return HexGrid.directionBearingDegrees(to) - HexGrid.directionBearingDegrees(from);
    }

    private static List<Integer> riverNeighbourDirs(
            Function<Hex, TerrainType> terrainAt, Hex hex) {
        List<Integer> dirs = new ArrayList<>();
        for (int dir = 0; dir < 6; dir++) {
            Hex n = HexGrid.neighborInDirection(hex, dir);
            if (!HexGrid.onBoard(n)) continue;
            TerrainType t = terrainAt.apply(n);
            if (t == TerrainType.RIVER || t == TerrainType.BRIDGE) dirs.add(dir);
        }
        return dirs;
    }

    /** Unit image: clean-room icon by type. */
    BufferedImage counter(Unit unit) { return counter(unit.type()); }

    /** Unit icon by type alone (editor drafts have specs, not units). */
    BufferedImage counter(UnitType type) {
        if (!present) return null;
        return image("unit." + type.code());
    }

    /** Leader image: clean-room portrait by name, else the shared leader icon. */
    BufferedImage counter(Leader leader) {
        return leaderCounter(leader.name(), leader.rating());
    }

    /**
     * Leader portrait by name/rating alone (editor drafts have specs).
     * A leader with a named portrait set ({@code leader.<name>} in
     * cleanroom.properties) uses it; every other leader uses the shared
     * leader icon — {@code unit.leader}, which by convention is
     * {@code units/unit_leader.png} and can be pointed elsewhere in
     * cleanroom.properties. The rating no longer selects art.
     */
    BufferedImage leaderCounter(String name, int rating) {
        if (!present) return null;
        BufferedImage named = image("leader." + name);
        if (named != null) return named;
        return image("unit.leader");
    }

    /** Baggage wagon icon. */
    BufferedImage baggageImage() {
        if (!present || mode != Mode.CLEANROOM) return null;
        return image("unit.BAGGAGE");
    }

    /**
     * Full-scale image for the sidebar portrait of the selected piece:
     * the clean-room large slice (native cell resolution) when present,
     * else the board image. Null in placeholder mode / missing assets,
     * in which case the sidebar simply shows no portrait.
     */
    BufferedImage sidebarImage(Unit unit) {
        if (!present) return null;
        if (mode == Mode.CLEANROOM) {
            String code = unit.type().code();
            // Detailed uniform figure for this nation, sliced from its
            // 4x3 matrix by tools/slice_cleanroom.py figures; then a
            // generic figure, then the symbolic icon at full scale.
            for (String c : assetCodes(code)) {
                BufferedImage figure = readFile(
                        "units/" + FIGURE_VOLUME + "/"
                                + nationFolder(unit.nationality())
                                + "/" + c + ".png", false);
                if (figure != null) return figure;
                figure = readFile("units/" + c + ".png", false);
                if (figure != null) return figure;
            }
            BufferedImage large = image("unit." + code + ".large");
            if (large != null) return large;
        }
        return counter(unit);
    }

    /**
     * Detailed per-nation uniform figure only (no icon fallback), or
     * null when that nation has no figure sheet yet. Used by the
     * experimental miniatures board rendering.
     */
    BufferedImage figureImage(Unit unit) {
        if (!present || mode != Mode.CLEANROOM) return null;
        for (String c : assetCodes(unit.type().code())) {
            BufferedImage figure = readFile("units/" + FIGURE_VOLUME + "/"
                    + nationFolder(unit.nationality())
                    + "/" + c + ".png", false);
            if (figure != null) return figure;
        }
        return null;
    }

    /**
     * Generated flag cloth for a nationality
     * ({@code flags/<volume>/<nation>.png}, cloth only — the pole is
     * drawn in code), or null when none has been generated yet, in
     * which case the code-drawn NationFlags design is used.
     */
    BufferedImage flagImage(String nationality) {
        if (!present || mode != Mode.CLEANROOM || nationality == null) {
            return null;
        }
        return readFile("flags/" + FIGURE_VOLUME + "/"
                + nationFolder(nationality) + ".png", false);
    }

    /** Art file codes to try: GR falls back to the old MI binary files. */
    private static java.util.List<String> assetCodes(String code) {
        return code.equals("GR") ? java.util.List.of("GR", "MI") : java.util.List.of(code);
    }

    /** Volume level holding the nation figure folders under units/. */
    private static final String FIGURE_VOLUME =
            System.getProperty("roundshot.figureVolume", "vol1");

    /**
     * Folder under {@code units/<volume>/} for a nationality token:
     * the lowercase token (SWEDEN -> sweden, ZAPORIZHIAN_HOST ->
     * zaporizhian_host). The slicer's --nation normalisation applies
     * the same rule.
     */
    static String nationFolder(String nationality) {
        return nationality.toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
    }

    BufferedImage sidebarImage(Leader leader) {
        if (!present) return null;
        if (mode == Mode.CLEANROOM) {
            BufferedImage large = image("leader." + leader.name() + ".large");
            if (large == null) large = image("unit.leader.large");
            if (large != null) return large;
        }
        return counter(leader);
    }

    BufferedImage sidebarBaggageImage() {
        if (!present || mode != Mode.CLEANROOM) return null;
        BufferedImage figure = readFile("units/BAGGAGE.png", false);
        if (figure != null) return figure;
        BufferedImage large = image("unit.BAGGAGE.large");
        return large != null ? large : baggageImage();
    }
}
