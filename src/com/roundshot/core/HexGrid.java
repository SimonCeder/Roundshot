package com.roundshot.core;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Board geometry: pointy-top hexes in offset rows, axial coordinates internally.
 * Printed labels: columns A..M left to right, rows 1..9 top to bottom. Printed
 * odd rows (1,3,5,7,9) hold A..M (13 hexes); printed even rows (2,4,6,8) are
 * shifted right by half a hex and hold A..L only (12 hexes) -- M2, M4, M6 and
 * M8 do not exist. The board has 5*13 + 4*12 = 113 hexes, not a 13x9 rectangle.
 *
 * <p><b>CONFIGURATION POINT -- VERIFIED against map PDF 2026-12-12.</b> The single
 * place that encodes the board orientation is {@link #ORIENTATION} together with
 * {@link #toAxial(int, int)} / {@link #column(Hex)} / {@link #row(Hex)} /
 * {@link #columnsInRow(int)}. The convention is "odd-r" offset for pointy-top
 * hexes: with col = 0 for A and row = 0 for printed row 1, axial
 * q = col - (row - (row &amp; 1)) / 2, r = row (odd zero-based rows, i.e. printed
 * even rows, are offset right). This matches the printed-map neighbour sets
 * (e.g. B3: A3 C3 A2 B2 A4 B4; F4: E4 G4 F3 G3 F5 G5; M3: L3 L2 L4 only),
 * which SelfTest locks in, as well as every adjacency in the rulebook play
 * example (G4-G5, H4-H5, I4-I5, E3-D4, E7-D7, D8-C8, G9-H9, H9-H8, H8-H7,
 * E9-E8, H6-I5).
 */
public final class HexGrid {
    private HexGrid() {}

    public enum OffsetConvention { ODD_R }

    /** Board orientation: odd-r offset, pointy-top. VERIFIED against map PDF 2026-12-12. */
    public static final OffsetConvention ORIENTATION = OffsetConvention.ODD_R;

    /** Widest row: printed odd rows hold A..M. Printed even rows hold A..L only. */
    public static final int COLUMNS = 13; // A..M
    public static final int ROWS = 9;     // printed rows 1..9

    /** Total on-board hexes: 5 printed odd rows of 13 + 4 printed even rows of 12. */
    public static final int HEX_COUNT = 113;

    /** Hexes in a zero-based row: 13 on printed odd rows, 12 on printed even rows. */
    public static int columnsInRow(int row) {
        return (row & 1) == 0 ? COLUMNS : COLUMNS - 1;
    }

    private static final int[][] DIRS = {{1, 0}, {1, -1}, {0, -1}, {-1, 0}, {-1, 1}, {0, 1}};

    /**
     * Hexside/direction numbering used everywhere (scenario {@code facing},
     * entrenchment hexsides, UI rotation): the index into the axial direction
     * table above, i.e. 0 = east, 1 = north-east, 2 = north-west, 3 = west,
     * 4 = south-west, 5 = south-east, on the printed pointy-top board (north
     * is the top of the page; there is no due-north hexside, the north vertex
     * lies between directions 1 and 2). Directions increase counter-clockwise
     * as printed. The three left (west) hexsides of a hex are directions
     * 2, 3 and 4, centred on 3.
     */
    public static final String[] DIRECTION_NAMES = {"E", "NE", "NW", "W", "SW", "SE"};

    public static String directionName(int direction) {
        return DIRECTION_NAMES[Math.floorMod(direction, 6)];
    }

    /** Neighbour of {@code h} in direction 0..5 (may be off-board). */
    public static Hex neighborInDirection(Hex h, int direction) {
        int[] d = DIRS[Math.floorMod(direction, 6)];
        return new Hex(h.q() + d[0], h.r() + d[1]);
    }

    /** Direction from {@code from} to an adjacent {@code to}, or -1 if not adjacent. */
    public static int directionBetween(Hex from, Hex to) {
        for (int dir = 0; dir < 6; dir++) {
            if (neighborInDirection(from, dir).equals(to)) return dir;
        }
        return -1;
    }

    /**
     * True if {@code other} lies across one of the three hexsides centred on
     * {@code facing} (facing-1, facing, facing+1) of {@code hex}. For a
     * non-adjacent {@code other} the centre-to-centre line's sector decides:
     * the line crosses a protected side if its bearing is within 30 degrees
     * of a protected direction (a line exactly along a vertex/spine counts
     * for both neighbouring sides, mirroring the spine LOS rule).
     */
    public static boolean acrossHexsides(Hex hex, int facing, Hex other) {
        if (hex.equals(other)) return false;
        double[] a = pixel(hex), b = pixel(other);
        double bearing = Math.toDegrees(Math.atan2(b[1] - a[1], b[0] - a[0]));
        for (int dir = facing - 1; dir <= facing + 1; dir++) {
            double centre = directionBearingDegrees(dir);
            double diff = Math.abs(((bearing - centre + 540.0) % 360.0) - 180.0);
            if (diff <= 30.0 + 1e-9) return true;
        }
        return false;
    }

    /** Bearing of a direction in screen coordinates (0 = east, -90 = north). */
    public static double directionBearingDegrees(int direction) {
        return switch (Math.floorMod(direction, 6)) {
            case 0 -> 0.0;      // E
            case 1 -> -60.0;    // NE
            case 2 -> -120.0;   // NW
            case 3 -> 180.0;    // W
            case 4 -> 120.0;    // SW
            default -> 60.0;    // SE
        };
    }

    /** Pointy-top axial layout coordinates (unit hex size), y down. */
    private static double[] pixel(Hex h) {
        return new double[]{Math.sqrt(3.0) * (h.q() + h.r() / 2.0), 1.5 * h.r()};
    }

    /** Offset (col A=0, row printed-1) to axial, odd-r: q = col - (row - (row&1))/2, r = row. */
    public static Hex toAxial(int column, int row) {
        return switch (ORIENTATION) {
            case ODD_R -> new Hex(column - (row - (row & 1)) / 2, row);
        };
    }

    public static int column(Hex h) {
        return switch (ORIENTATION) {
            case ODD_R -> h.q() + (h.r() - (h.r() & 1)) / 2;
        };
    }

    public static int row(Hex h) {
        return switch (ORIENTATION) {
            case ODD_R -> h.r();
        };
    }

    public static boolean onBoard(Hex h) {
        int c = column(h), r = row(h);
        return r >= 0 && r < ROWS && c >= 0 && c < columnsInRow(r);
    }

    public static String label(Hex h) {
        return "" + (char) ('A' + column(h)) + (row(h) + 1);
    }

    /**
     * Parses a label like "G5". Throws IllegalArgumentException on malformed or
     * off-board labels, including the nonexistent M2/M4/M6/M8.
     */
    public static Hex parse(String label) {
        if (label == null || label.length() < 2) throw new IllegalArgumentException("Bad hex label: " + label);
        int col = Character.toUpperCase(label.charAt(0)) - 'A';
        int row;
        try { row = Integer.parseInt(label.substring(1)) - 1; }
        catch (NumberFormatException e) { throw new IllegalArgumentException("Bad hex label: " + label); }
        Hex h = toAxial(col, row);
        if (!onBoard(h)) throw new IllegalArgumentException("Hex off board: " + label);
        return h;
    }

    public static List<Hex> neighbors(Hex h) {
        List<Hex> out = new ArrayList<>(6);
        for (int[] d : DIRS) {
            Hex n = new Hex(h.q() + d[0], h.r() + d[1]);
            if (onBoard(n)) out.add(n);
        }
        return out;
    }

    /** All six axial neighbours, including off-board ones (for geometry tests). */
    public static List<Hex> neighborsUnbounded(Hex h) {
        List<Hex> out = new ArrayList<>(6);
        for (int[] d : DIRS) out.add(new Hex(h.q() + d[0], h.r() + d[1]));
        return out;
    }

    public static boolean adjacent(Hex a, Hex b) { return distance(a, b) == 1; }

    public static int distance(Hex a, Hex b) {
        int dq = a.q() - b.q(), dr = a.r() - b.r();
        return (Math.abs(dq) + Math.abs(dr) + Math.abs(dq + dr)) / 2;
    }

    /** All 113 on-board hexes, row by row (printed row 1 first, A..M / A..L). */
    public static List<Hex> allHexes() {
        List<Hex> out = new ArrayList<>(HEX_COUNT);
        for (int r = 0; r < ROWS; r++) {
            for (int c = 0; c < columnsInRow(r); c++) out.add(toAxial(c, r));
        }
        return out;
    }

    // Cube-coordinate line drawing. Two epsilon nudges give the two candidate paths;
    // when the true line runs along a hex spine the nudges select opposite spine hexes.
    private static Hex cubeRound(double x, double y, double z) {
        long rx = Math.round(x), ry = Math.round(y), rz = Math.round(z);
        double dx = Math.abs(rx - x), dy = Math.abs(ry - y), dz = Math.abs(rz - z);
        if (dx > dy && dx > dz) rx = -ry - rz;
        else if (dy > dz) ry = -rx - rz;
        else rz = -rx - ry;
        return new Hex((int) rx, (int) rz);
    }

    private static List<Hex> lineNudged(Hex a, Hex b, double eps) {
        int n = distance(a, b);
        List<Hex> out = new ArrayList<>();
        if (n == 0) { out.add(a); return out; }
        double ax = a.q() + eps, az = a.r() + eps, ay = -ax - az;
        double bx = b.q() + eps, bz = b.r() + eps, by = -bx - bz;
        for (int i = 0; i <= n; i++) {
            double t = (double) i / n;
            out.add(cubeRound(ax + (bx - ax) * t, ay + (by - ay) * t, az + (bz - az) * t));
        }
        return out;
    }

    /** Intermediate hexes on the centre-to-centre line (endpoints excluded), one candidate path. */
    public static List<Hex> lineIntermediates(Hex a, Hex b) {
        List<Hex> line = lineNudged(a, b, 1e-6);
        if (line.size() <= 2) return List.of();
        return List.copyOf(line.subList(1, line.size() - 1));
    }

    /**
     * Line of sight with the spine rule: the line is blocked only if every candidate
     * path has a blocking intermediate hex. When the line runs exactly along a hex
     * spine, the two candidates pass through opposite spine hexes, so LOS is blocked
     * only if both spine hexes block. Endpoints never block their own LOS.
     */
    public static boolean hasLineOfSight(Hex a, Hex b, Predicate<Hex> blocks) {
        if (distance(a, b) <= 1) return true;
        for (double eps : new double[]{1e-6, -1e-6}) {
            List<Hex> line = lineNudged(a, b, eps);
            boolean clear = true;
            for (int i = 1; i < line.size() - 1; i++) {
                if (blocks.test(line.get(i))) { clear = false; break; }
            }
            if (clear) return true;
        }
        return false;
    }
}
