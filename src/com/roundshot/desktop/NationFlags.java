package com.roundshot.desktop;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Code-drawn national flags, c.1683-1719, for the experimental
 * miniatures backdrop (owner idea 2026-12-14: "de flesta flaggor är
 * enkla"). Data-driven: each nation is a {@link Spec} of simple
 * primitives (field, stripes, crosses, saltires, lozenges, crescent,
 * stylised eagle, fleur-de-lis, quinas, union canton) rendered to a
 * cached image at the requested size, so no flag artwork files are
 * needed and a generated flag sheet could replace this later behind
 * the same seam.
 *
 * <p>Historical basis, honestly graded:
 * <ul>
 *   <li>Solid period flags/colours: Sweden (blue/yellow cross),
 *       Denmark (Dannebrog), Britain (1606 Union: St George over
 *       St Andrew, no St Patrick saltire before 1801), Spain (white
 *       with red Burgundy saltire), Netherlands (red-white-blue
 *       Statenvlag), Russia (Peter's white-blue-red tricolour),
 *       Bavaria (Wittelsbach blue/white lozenges), Savoy (white cross
 *       on red), Royalist/England (St George), France (white Bourbon
 *       field with gold fleurs-de-lis; regimental colours varied),
 *       Portugal (white with blue quinas), Turkey (red with white
 *       crescent), Prussia (black eagle on white, kingdom from 1701),
 *       Germany/Imperial (black eagle on gold), America/colonial
 *       (red ensign with Union canton), Jacobite/Scotland (St Andrew
 *       saltire; the white cockade was the Jacobite badge).</li>
 *   <li>Arms-based simplifications: Austria (Habsburg black over
 *       gold; regiments carried varied colours), Saxony (Wettin arms:
 *       black/gold stripes with green crancelin), Poland (white eagle
 *       on red, the Commonwealth banner charge), Zaporizhian Host
 *       (crimson Cossack banner with gold cross; actual banners
 *       varied with crosses and saints).</li>
 *   <li>Invented marker: Rebel (Monmouth's men had no standard
 *       national flag; plain dark green with a gold disc is a
 *       readable placeholder, not a historical claim).</li>
 * </ul>
 * Eagles and fleurs-de-lis are deliberately stylised silhouettes,
 * readable at board scale rather than heraldically exact.
 */
final class NationFlags {

    private NationFlags() {}

    enum Pattern {
        FIELD, HSTRIPES, NORDIC, CROSS, SALTIRE, BURGUNDY, LOZENGES,
        UNION, RED_ENSIGN, CRANCELIN
    }

    enum Emblem { NONE, CRESCENT, EAGLE, FLEURS, QUINAS, DISC, CROSS }

    /** colours: field first, then pattern/emblem colours in draw order. */
    record Spec(Pattern pattern, Emblem emblem, Color... colours) {}

    private static Color c(int rgb) { return new Color(rgb); }

    private static final Color WHITE = c(0xF4F1E8);
    private static final Color GOLD = c(0xE3B93C);
    private static final Color BLACK = c(0x1E1E24);

    private static final Map<String, Spec> SPECS = Map.ofEntries(
            Map.entry("SWEDEN", new Spec(Pattern.NORDIC, Emblem.NONE,
                    c(0x1D5FA8), GOLD)),
            Map.entry("DENMARK", new Spec(Pattern.NORDIC, Emblem.NONE,
                    c(0xC8102E), WHITE)),
            Map.entry("BRITAIN", new Spec(Pattern.UNION, Emblem.NONE,
                    c(0x1D3A7A), WHITE, c(0xC8102E))),
            Map.entry("FRANCE", new Spec(Pattern.FIELD, Emblem.FLEURS,
                    WHITE, GOLD)),
            Map.entry("SPAIN", new Spec(Pattern.BURGUNDY, Emblem.NONE,
                    WHITE, c(0xA6192E))),
            Map.entry("AUSTRIA", new Spec(Pattern.HSTRIPES, Emblem.NONE,
                    BLACK, GOLD)),
            Map.entry("NETHERLANDS", new Spec(Pattern.HSTRIPES, Emblem.NONE,
                    c(0xAE1C28), WHITE, c(0x21468B))),
            Map.entry("RUSSIA", new Spec(Pattern.HSTRIPES, Emblem.NONE,
                    WHITE, c(0x0039A6), c(0xD52B1E))),
            Map.entry("POLAND", new Spec(Pattern.FIELD, Emblem.EAGLE,
                    c(0xB51F2D), WHITE)),
            Map.entry("TURKEY", new Spec(Pattern.FIELD, Emblem.CRESCENT,
                    c(0xC8102E), WHITE)),
            Map.entry("SAXONY", new Spec(Pattern.CRANCELIN, Emblem.NONE,
                    BLACK, GOLD, c(0x1E7A34))),
            Map.entry("BAVARIA", new Spec(Pattern.LOZENGES, Emblem.NONE,
                    c(0x6FA8D8), WHITE)),
            Map.entry("PRUSSIA", new Spec(Pattern.FIELD, Emblem.EAGLE,
                    WHITE, BLACK)),
            Map.entry("SAVOY", new Spec(Pattern.CROSS, Emblem.NONE,
                    c(0xC8102E), WHITE)),
            Map.entry("PORTUGAL", new Spec(Pattern.FIELD, Emblem.QUINAS,
                    WHITE, c(0x1D3A7A))),
            Map.entry("AMERICA", new Spec(Pattern.RED_ENSIGN, Emblem.NONE,
                    c(0xB51F2D), c(0x1D3A7A), WHITE, c(0xC8102E))),
            Map.entry("REBEL", new Spec(Pattern.FIELD, Emblem.DISC,
                    c(0x2E4A2E), GOLD)),
            Map.entry("ROYALIST", new Spec(Pattern.CROSS, Emblem.NONE,
                    WHITE, c(0xC8102E))),
            Map.entry("JACOBITE", new Spec(Pattern.SALTIRE, Emblem.NONE,
                    WHITE, c(0x1D5FA8))),
            Map.entry("GERMANY", new Spec(Pattern.FIELD, Emblem.EAGLE,
                    GOLD, BLACK)),
            Map.entry("ZAPORIZHIAN_HOST", new Spec(Pattern.FIELD, Emblem.CROSS,
                    c(0x8E1F2F), GOLD)));

    /** All nation tokens with a flag spec, for sheets/tests. */
    static java.util.Set<String> nations() { return SPECS.keySet(); }

    static boolean hasFlag(String nationality) {
        return nationality != null && SPECS.containsKey(nationality.toUpperCase());
    }

    private static final Map<String, BufferedImage> CACHE =
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override protected boolean removeEldestEntry(
                        Map.Entry<String, BufferedImage> eldest) {
                    return size() > 128;
                }
            };

    /** Cached flag image for a nationality token, or null if unknown. */
    static BufferedImage flag(String nationality, int w, int h) {
        if (!hasFlag(nationality) || w < 4 || h < 4) return null;
        String key = nationality.toUpperCase() + ":" + w + "x" + h;
        BufferedImage img = CACHE.get(key);
        if (img != null) return img;
        img = render(SPECS.get(nationality.toUpperCase()), w, h);
        CACHE.put(key, img);
        return img;
    }

    private static BufferedImage render(Spec spec, int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON);
        Color[] col = spec.colours();
        g.setColor(col[0]);
        g.fillRect(0, 0, w, h);
        switch (spec.pattern()) {
            case FIELD -> { }
            case HSTRIPES -> {
                int n = col.length;
                for (int i = 0; i < n; i++) {
                    g.setColor(col[i]);
                    g.fillRect(0, h * i / n, w, h * (i + 1) / n - h * i / n);
                }
            }
            case NORDIC -> {
                g.setColor(col[1]);
                int t = Math.max(2, h / 5);
                int vx = w * 2 / 5;
                g.fillRect(vx - t / 2, 0, t, h);
                g.fillRect(0, h / 2 - t / 2, w, t);
            }
            case CROSS -> {
                g.setColor(col[1]);
                int t = Math.max(2, h / 4);
                g.fillRect(w / 2 - t / 2, 0, t, h);
                g.fillRect(0, h / 2 - t / 2, w, t);
            }
            case SALTIRE, BURGUNDY -> {
                g.setColor(col[1]);
                double t = Math.max(2.0, h / (spec.pattern() == Pattern.BURGUNDY ? 7.0 : 5.0));
                saltire(g, 0, 0, w, h, t);
                if (spec.pattern() == Pattern.BURGUNDY) {
                    // Ragged knots along the Burgundy saltire: small
                    // stubs perpendicular to each diagonal.
                    double len = Math.hypot(w, h);
                    for (double f = 0.16; f < 0.9; f += 0.14) {
                        stub(g, w * f, h * f, -h / len, w / len, t * 0.62);
                        stub(g, w * f, h * (1 - f), h / len, w / len, t * 0.62);
                    }
                }
            }
            case LOZENGES -> {
                // Wittelsbach lozenges: a checkerboard rotated and
                // stretched, clipped to the flag by the image bounds.
                java.awt.geom.AffineTransform old = g.getTransform();
                g.translate(w / 2.0, h / 2.0);
                g.scale(1.35, 1.0);
                g.rotate(Math.toRadians(30));
                double s = h / 3.4;
                int n = (int) Math.ceil(Math.hypot(w, h) / s) + 2;
                for (int r = -n; r <= n; r++) {
                    for (int cc = -n; cc <= n; cc++) {
                        g.setColor(((r + cc) & 1) == 0 ? col[0] : col[1]);
                        g.fillRect((int) (cc * s), (int) (r * s),
                                (int) Math.ceil(s), (int) Math.ceil(s));
                    }
                }
                g.setTransform(old);
            }
            case UNION -> union(g, 0, 0, w, h, col[0], col[1], col[2]);
            case RED_ENSIGN -> union(g, 0, 0, w / 2, h / 2, col[1], col[2], col[3]);
            case CRANCELIN -> {
                int stripes = 5;
                for (int i = 0; i < stripes; i++) {
                    g.setColor(i % 2 == 0 ? col[0] : col[1]);
                    g.fillRect(0, h * i / stripes, w, h * (i + 1) / stripes - h * i / stripes);
                }
                // Green diagonal band (the Wettin crancelin), simplified.
                g.setColor(col[2]);
                double t = h * 0.30;
                Path2D band = new Path2D.Double();
                band.moveTo(0, h);
                band.lineTo(w, 0);
                band.lineTo(w, t);
                band.lineTo(t * w / h, h);
                band.closePath();
                g.fill(band);
            }
        }
        switch (spec.emblem()) {
            case NONE -> { }
            case CRESCENT -> {
                double d = h * 0.62;
                double cx = w * 0.44, cy = h / 2.0;
                g.setColor(col[1]);
                g.fill(new Ellipse2D.Double(cx - d / 2, cy - d / 2, d, d));
                g.setColor(col[0]);
                double d2 = d * 0.82;
                g.fill(new Ellipse2D.Double(cx - d2 / 2 + d * 0.16,
                        cy - d2 / 2, d2, d2));
            }
            case EAGLE -> eagle(g, w / 2.0, h / 2.0, h * 0.40, col[1]);
            case FLEURS -> {
                fleur(g, w * 0.32, h * 0.34, h * 0.20, col[1]);
                fleur(g, w * 0.68, h * 0.34, h * 0.20, col[1]);
                fleur(g, w * 0.50, h * 0.70, h * 0.20, col[1]);
            }
            case QUINAS -> {
                double s = h * 0.20;
                shield(g, w / 2.0, h / 2.0, s, col[1]);
                shield(g, w / 2.0, h / 2.0 - s * 1.25, s, col[1]);
                shield(g, w / 2.0, h / 2.0 + s * 1.25, s, col[1]);
                shield(g, w / 2.0 - s * 1.25, h / 2.0, s, col[1]);
                shield(g, w / 2.0 + s * 1.25, h / 2.0, s, col[1]);
            }
            case DISC -> {
                double d = h * 0.44;
                g.setColor(col[1]);
                g.fill(new Ellipse2D.Double(w / 2.0 - d / 2, h / 2.0 - d / 2, d, d));
            }
            case CROSS -> {
                g.setColor(col[1]);
                int t = Math.max(2, h / 8);
                g.fillRect(w / 2 - t / 2, h / 6, t, h * 2 / 3);
                g.fillRect(w / 2 - h / 5, h / 2 - t / 2, h * 2 / 5, t);
            }
        }
        g.dispose();
        return img;
    }

    /** 1606 Union: blue field, white St Andrew saltire, red St George
     *  cross fimbriated white. */
    private static void union(Graphics2D g, int x, int y, int w, int h,
                              Color blue, Color white, Color red) {
        g.setColor(blue);
        g.fillRect(x, y, w, h);
        g.setColor(white);
        saltire(g, x, y, w, h, Math.max(2.0, h / 5.0));
        int tWhite = Math.max(3, h / 3);
        int tRed = Math.max(2, h / 5);
        g.setColor(white);
        g.fillRect(x + w / 2 - tWhite / 2, y, tWhite, h);
        g.fillRect(x, y + h / 2 - tWhite / 2, w, tWhite);
        g.setColor(red);
        g.fillRect(x + w / 2 - tRed / 2, y, tRed, h);
        g.fillRect(x, y + h / 2 - tRed / 2, w, tRed);
    }

    private static void saltire(Graphics2D g, double x, double y,
                                double w, double h, double thickness) {
        double len = Math.hypot(w, h);
        double nx = -h / len * thickness / 2, ny = w / len * thickness / 2;
        Path2D p = new Path2D.Double();
        p.moveTo(x + nx, y + ny);
        p.lineTo(x + w + nx, y + h + ny);
        p.lineTo(x + w - nx, y + h - ny);
        p.lineTo(x - nx, y - ny);
        p.closePath();
        g.fill(p);
        Path2D q = new Path2D.Double();
        q.moveTo(x + w - nx, y + ny);
        q.lineTo(x + nx, y + h + ny);
        q.lineTo(x - nx, y + h - ny);
        q.lineTo(x + w + nx, y - ny);
        q.closePath();
        g.fill(q);
    }

    private static void stub(Graphics2D g, double cx, double cy,
                             double nx, double ny, double half) {
        g.setStroke(new java.awt.BasicStroke((float) Math.max(1.2, half * 0.45)));
        g.drawLine((int) (cx - nx * half), (int) (cy - ny * half),
                (int) (cx + nx * half), (int) (cy + ny * half));
    }

    /** Stylised heraldic eagle silhouette: spread wings, body, tail,
     *  head turned to its right. Readable at 30 px, not exact. */
    private static void eagle(Graphics2D g, double cx, double cy,
                              double r, Color colour) {
        g.setColor(colour);
        // Wings: two swept polygons with feather notches.
        for (int side = -1; side <= 1; side += 2) {
            Path2D wing = new Path2D.Double();
            wing.moveTo(cx + side * r * 0.12, cy - r * 0.45);
            wing.lineTo(cx + side * r * 1.05, cy - r * 0.95);
            wing.lineTo(cx + side * r * 0.92, cy - r * 0.45);
            wing.lineTo(cx + side * r * 1.00, cy - r * 0.30);
            wing.lineTo(cx + side * r * 0.78, cy - r * 0.05);
            wing.lineTo(cx + side * r * 0.85, cy + r * 0.12);
            wing.lineTo(cx + side * r * 0.45, cy + r * 0.28);
            wing.lineTo(cx + side * r * 0.14, cy + r * 0.30);
            wing.closePath();
            g.fill(wing);
            // Legs.
            g.setStroke(new java.awt.BasicStroke((float) Math.max(1.2, r * 0.10)));
            g.drawLine((int) (cx + side * r * 0.18), (int) (cy + r * 0.55),
                    (int) (cx + side * r * 0.48), (int) (cy + r * 0.92));
        }
        // Body and tail fan.
        Path2D body = new Path2D.Double();
        body.moveTo(cx - r * 0.20, cy - r * 0.55);
        body.lineTo(cx + r * 0.20, cy - r * 0.55);
        body.lineTo(cx + r * 0.30, cy + r * 0.95);
        body.lineTo(cx + r * 0.10, cy + r * 0.78);
        body.lineTo(cx, cy + r * 1.0);
        body.lineTo(cx - r * 0.10, cy + r * 0.78);
        body.lineTo(cx - r * 0.30, cy + r * 0.95);
        body.closePath();
        g.fill(body);
        // Head with beak.
        double hd = r * 0.34;
        g.fill(new Ellipse2D.Double(cx - hd / 2 + r * 0.05,
                cy - r * 0.62 - hd / 2, hd, hd));
        Polygon beak = new Polygon(
                new int[]{(int) (cx + r * 0.20), (int) (cx + r * 0.42),
                        (int) (cx + r * 0.18)},
                new int[]{(int) (cy - r * 0.72), (int) (cy - r * 0.62),
                        (int) (cy - r * 0.52)}, 3);
        g.fillPolygon(beak);
    }

    /** Stylised fleur-de-lis: centre petal, side petals, band, foot. */
    private static void fleur(Graphics2D g, double cx, double cy,
                              double r, Color colour) {
        g.setColor(colour);
        petal(g, cx, cy - r * 0.15, r * 0.34, r * 0.95, 0);
        petal(g, cx - r * 0.42, cy + r * 0.05, r * 0.28, r * 0.72, -0.7);
        petal(g, cx + r * 0.42, cy + r * 0.05, r * 0.28, r * 0.72, 0.7);
        g.fillRect((int) (cx - r * 0.52), (int) (cy + r * 0.38),
                (int) (r * 1.04), Math.max(2, (int) (r * 0.20)));
        Polygon foot = new Polygon(
                new int[]{(int) (cx - r * 0.22), (int) (cx + r * 0.22),
                        (int) cx},
                new int[]{(int) (cy + r * 0.58), (int) (cy + r * 0.58),
                        (int) (cy + r * 1.0)}, 3);
        g.fillPolygon(foot);
    }

    private static void petal(Graphics2D g, double cx, double cy,
                              double w, double h, double tilt) {
        java.awt.geom.AffineTransform old = g.getTransform();
        g.translate(cx, cy);
        g.rotate(tilt);
        Path2D p = new Path2D.Double();
        p.moveTo(0, -h / 2);
        p.curveTo(w, -h * 0.15, w * 0.7, h * 0.35, 0, h / 2);
        p.curveTo(-w * 0.7, h * 0.35, -w, -h * 0.15, 0, -h / 2);
        g.fill(p);
        g.setTransform(old);
    }

    private static void shield(Graphics2D g, double cx, double cy,
                               double s, Color colour) {
        g.setColor(colour);
        Path2D p = new Path2D.Double();
        p.moveTo(cx - s / 2, cy - s / 2);
        p.lineTo(cx + s / 2, cy - s / 2);
        p.lineTo(cx + s / 2, cy + s * 0.1);
        p.curveTo(cx + s / 2, cy + s * 0.42, cx + s * 0.2, cy + s * 0.5,
                cx, cy + s * 0.62);
        p.curveTo(cx - s * 0.2, cy + s * 0.5, cx - s / 2, cy + s * 0.42,
                cx - s / 2, cy + s * 0.1);
        p.closePath();
        g.fill(p);
        g.setColor(WHITE);
        double d = Math.max(1.5, s * 0.16);
        g.fill(new Ellipse2D.Double(cx - d / 2, cy - d / 2, d, d));
    }
}
