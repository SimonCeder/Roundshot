#!/usr/bin/env python3
"""
slice_cleanroom.py -- slice the clean-room sprite sheets into game-ready
images under assets/cleanroom/ (original art, tracked in the repo), and
slice per-nation uniform-figure matrices (see "figures" below).

The sheets are original artwork generated for this project from
docs/GRAPHICS.md's clean-room brief (unit icons, leader portraits, terrain
hexes). Sheets may be PNG with a transparent background (preferred) or
JPEG on a white background; for each sheet base name (units, terrain,
leaders1..6, leaders-generic) a .png is preferred over .jpg/.jpeg when
both exist. This tool:

  * slices units (4x4 grid, thin grid lines if present), leaders1..6 and
    leaders-generic (4x3 bust portraits) and terrain (5x5 pointy-top
    hexes) in the brief's sprite order,
  * removes the white background by flood fill from the cell edges for
    opaque sheets, so white coats, wigs and pale highlights *inside* a
    sprite survive; transparent PNG sheets keep their alpha, but both
    kinds then go through the same edge treatment (see below), because
    generated sheets of either kind carry a pale halo / white outline
    around the artwork that otherwise shows as a white border on the
    board,
  * trims and pads units/leaders to 256x256 px for the board, and also
    emits full-scale trimmed portraits/icons under leaders/large/ and
    units/large/ for the sidebar; terrain becomes a hex-masked 346x400 px
    (400 px largest dimension, pointy-top aspect) that is fully opaque
    inside the hex, edge to edge,

Edge treatment (the white-border fix; geometry in docs/GRAPHICS.md):
terrain cells are cropped to the bounding box of the *solid* artwork
(opaque and not near-white), so a hex that sits inside its cell with a
transparent or white margin is stretched to fill the tile instead of
leaving a pale rim inside the hex mask; near-white / translucent pixels
in a band along the mask edge are replaced by colours extended from the
tile interior, so no white outline survives at the hex boundary. Sprites
have near-white halo pixels eroded from the silhouette edge. Before any
resize, artwork colours are extended into the transparent surround, so
the resampler cannot mix the (white) RGB of transparent pixels into the
edge; the same extension is left in the output so the Java renderer's
bilinear sampling cannot pull white in either. Alpha is snapped
(<=15 -> 0, >=241 -> 255) before palette quantization, which otherwise
averages alpha down to ~254 across whole interiors and speckles the
transparent surround with faint pixels.
  * writes assets/cleanroom/cleanroom.properties (the key=value map the
    Swing UI loads) and assets/cleanroom/manifest.json.

Usage (from the repository root, sheets in graphics-src/):

    python3 tools/slice_cleanroom.py
    python3 tools/slice_cleanroom.py --src ~/Downloads/sheets
    python3 tools/slice_cleanroom.py --dry-run

Nation uniform figures for the sidebar: one 4-column x 3-row matrix
sheet per nation, cells in the order

    LI EL - GR / - SK - DR / CV HU AR - (retired cells skipped)

sliced into LI.png, EL.png, ... AR.png:

    python3 tools/slice_cleanroom.py figures sweden.png --nation sweden
    python3 tools/slice_cleanroom.py figures sweden.png \
        --out assets/cleanroom/units/sweden

--nation writes to assets/cleanroom/units/vol1/<nation>/ (name
normalised to the lowercase nationality token, spaces become
underscores: ZAPORIZHIAN_HOST -> zaporizhian_host, "Zaporizhian Host"
likewise; --volume vol2 changes the volume level for a future
volume); --out overrides the directory. The sheet may be a
transparent PNG (preferred) or opaque on white (flood-filled like the
other sheets); grid lines are detected and inset-cropped. All twelve
cells are cropped to one common bounding box (the union of the twelve
artwork boxes, in cell coordinates), so relative scale and baseline
are preserved across the matrix instead of each figure being trimmed
to its own size; cells larger than 1024 px are scaled down uniformly.
Baggage stays generic (units/unit_BAGGAGE.png); there is no baggage
cell in the matrix. The sidebar loader looks up
units/vol1/<nation>/<TYPE>.png first, then a generic units/<TYPE>.png,
then the symbolic icon (see docs/GRAPHICS.md).

National flags for the miniatures rendering: one 7-column x 3-row
sheet, cells alphabetical by nation token (america .. zaporizhian_host,
see FLAG_NATIONS), cloth only -- the pole is drawn in code:

    python3 tools/slice_cleanroom.py flags flags.png

writes assets/cleanroom/flags/vol1/<nation>.png (--volume / --out as
for figures); the loader falls back to the code-drawn flag for any
nation not yet generated.

Requirements: Python 3 + Pillow. Idempotent: previous clean-room sheet
output is removed first, but per-nation figure directories under
assets/cleanroom/units/ are preserved. Source sheets stay in
gitignored graphics-src/; the sliced clean-room art under
assets/cleanroom/ is original and tracked.
"""

from __future__ import annotations

import argparse
import json
import re
import shutil
import sys
import tempfile
from collections import deque
from datetime import datetime, timezone
from pathlib import Path

from PIL import Image, ImageDraw

# ===========================================================================
# CONFIG -- sprite order from the clean-room brief (mapping authority).
# ===========================================================================

# units.jpg: 4x4 grid, row-major; last three cells empty.
UNITS = ["LI", "EL", None, "GR",  # None: retired cell, position kept
         None, "SK", None, "DR",  # retired cells
         "CV", "HU", "AR", None,  # retired cell
         "BAGGAGE"]

# Nation figure matrix: 4 columns x 3 rows, same order, no baggage.
FIGURE_TYPES = UNITS[:12]
FIGURE_MAX = 1024          # cap for one sliced figure, largest dimension

# National flag sheet: 7 columns x 3 rows, row-major, alphabetical by
# nation token (the flag brief's fixed order). Sliced to
# assets/cleanroom/flags/<volume>/<nation>.png, which the miniatures
# loader picks up over the code-drawn NationFlags fallback.
FLAG_NATIONS = ["america", "austria", "bavaria", "britain", "denmark",
                "france", "germany",
                None,  # retired flag cell, position kept
                "netherlands", "poland", "portugal",
                "prussia", "rebel", "royalist",
                "russia", "savoy", "saxony", "spain", "sweden",
                "turkey", "zaporizhian_host"]
FLAG_MAX = 512             # cap for one sliced flag cloth, largest dim

# leaders1..6.jpg: 4x3 grids, row-major, brief batches 1-6. Game leader
# names (scenario data tokens). Batch 6 has 11 portraits + empty cell.
LEADER_BATCHES = [
    ["Marlborough", "Monmouth", "Claverhouse", "Sarsfield",
     "Rob_Roy", "Mar", "Argyll", "Mackay",
     "Galway", "Orkney", "Ormonde", "Feversham"],
    ["Luxembourg", "Catinat", "Villars", "Vendome",
     "Berwick", "Boufflers", "Villeroi", "Tallard",
     "Feuquieres", "Marsin", "Orleans", "dArtagnan"],
    ["Charles_XII", "Rehnskold", "Lewenhaupt", "Vellingk",
     "Krassow", "Peter_I", "Menshikov", "Croy",
     "Bauer", "Sobieski", "Augustus_II", "Dessau"],
    ["Eugene", "Charles_V", "Strahemberg", "Max_Emmanuel_II",
     "John_George_III", "William_III", "Ginkell", "Coehoorn",
     "Waldeck", "Orange", "Victor_Amadeus_II", "Schomberg"],
    ["Kara_Mustafa", "Ibrahim", "Minas", "Schuyler",
     "Schulenburg", "Stienau", "Solms", "Seaforth",
     "Murray", "Whetham", "Wightman", "Wade"],
    ["Chassaigne", "Estaing", "Gournay", "Valrennes",
     "Frankenberg", "Gilles", "Valdecanas", "Villarroel",
     "Munro", "Ruth", "Warke"],
]
# Scenario data also spells Victor Amadeus without the suffix once.
LEADER_ALIASES = {"Victor_Amadeus": "Victor_Amadeus_II"}

# terrain.jpg: 5x5 grid, row-major, brief order. As generated, row 3 is
# river straight / bend / bend-mirror / pond / bridge: the two bends are
# 60-degree-class bends in opposite directions (endpoints W->NE and W->SE);
# there is no 120-degree bend, matching the base game.
TERRAIN = [
    "clear_a", "clear_b", "field", "hill_a", "hill_b",
    "woods_a", "woods_b", "woods_c", "swamp_a", "swamp_b",
    "river_straight", "river_bend_ne", "river_bend_se", "river_pond", "bridge",
    "town_a", "town_b", "fort", "entrenchment", "entrenchment_redoubt",
    "road_straight", "road_bend", "wooded_hill", "marshy_river", "ruined",
]

# Terrain properties keys. CLEAR/WOODS: first variant only (owner
# preference). Other types list variants the UI may pick deterministically.
TERRAIN_KEYS = {
    "terrain.CLEAR": ["clear_a"],
    "terrain.WOODS": ["woods_a"],
    "terrain.HILL": ["hill_a", "hill_b", "wooded_hill"],
    "terrain.SWAMP": ["swamp_a", "swamp_b"],
    "terrain.TOWN": ["town_a", "town_b"],
    "terrain.FORT": ["fort"],
    "terrain.ENTRENCHMENT": ["entrenchment"],
    "terrain.BRIDGE": ["bridge"],
    "terrain.RIVER.straight": ["river_straight"],
    "terrain.RIVER.bend": ["river_bend_ne"],
    "terrain.RIVER.bendMirror": ["river_bend_se"],
    "terrain.RIVER.pond": ["river_pond"],
    "terrain.RIVER.marshy": ["marshy_river"],
    "terrain.FIELD": ["field"],
    "terrain.RUINED": ["ruined"],
}

SPRITE_SIZE = 256          # units/leaders, square px
TERRAIN_HEIGHT = 400       # largest dimension, pointy-top hex
TERRAIN_WIDTH = 346        # round(400 * sqrt(3)/2)


# ===========================================================================
# Image helpers
# ===========================================================================

def is_background(px) -> bool:
    """Near-white background pixel (JPEG white / white outline / halo)."""
    r, g, b = px[:3]
    return min(r, g, b) > 238 and max(r, g, b) - min(r, g, b) < 18


def is_pale_fringe(px) -> bool:
    """Pale, low-saturation pixel: background blended into an edge.

    Legitimate pale artwork (grass, sand, a white coat in shade) is
    either darker or more saturated than this; the blend of any outline
    colour with a white background at high coverage is not.
    """
    r, g, b = px[:3]
    return min(r, g, b) > 215 and max(r, g, b) - min(r, g, b) < 40


def remove_background(img: Image.Image) -> Image.Image:
    """Flood-fill near-white from the edges to transparency.

    Interior whites (coats, wigs, highlights) are protected because they
    are not connected to the border. Cleared pixels get black RGB, never
    white: resamplers (Pillow's resize, Java's bilinear drawImage) mix
    the RGB of transparent pixels into the edge, and white RGB there is
    exactly the white fringe seen on the board. defringe() and
    extend_edge_colours() finish the edge afterwards.
    """
    img = img.convert("RGBA")
    w, h = img.size
    px = img.load()
    seen = bytearray(w * h)
    queue = deque()
    for x in range(w):
        queue.append((x, 0)); queue.append((x, h - 1))
    for y in range(h):
        queue.append((0, y)); queue.append((w - 1, y))
    while queue:
        x, y = queue.popleft()
        if x < 0 or y < 0 or x >= w or y >= h or seen[y * w + x]:
            continue
        seen[y * w + x] = 1
        if not is_background(px[x, y]):
            continue
        px[x, y] = (0, 0, 0, 0)
        queue.extend(((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)))
    return img


def defringe(img: Image.Image, near_white_iters: int = 8,
             pale_iters: int = 2) -> Image.Image:
    """Erode the white halo from a sprite silhouette.

    Generated sheets (JPEG on white and transparent PNG alike) carry a
    near-white outline / glow outside the artwork's own dark outline
    (a few px on the JPEG sheets; a synthesised transparent sheet with
    a 5 px opaque outline plus translucent glow needs ~8 passes).
    Iteratively clearing edge-adjacent near-white pixels stops at that
    dark outline, so interior whites survive; the iteration cap
    protects the rare legitimately white silhouette edge (stockings, a
    wig) from being eaten wholesale. Semi-transparent near-white pixels
    anywhere are halo, not artwork, and are cleared outright. Remaining
    pale semi-transparent edge pixels are unblended from white, which
    recovers the outline colour the background was mixed into.
    """
    img = img.convert("RGBA")
    w, h = img.size
    px = img.load()
    for y in range(h):
        for x in range(w):
            r, g, b, a = px[x, y]
            if 0 < a < 250 and is_background((r, g, b)):
                px[x, y] = (0, 0, 0, 0)
    # Near-white and pale layers have independent budgets: the pale
    # blend layer sits *under* the white outline, so a shared iteration
    # counter would expire on the outline before reaching it (measured
    # on a synthesised haloed sheet: a pale grey rim survived and the
    # resize then rang it up to pure white).
    near_white_done = pale_done = 0
    for _ in range(near_white_iters + pale_iters):
        clear = []
        cleared_near_white = cleared_pale = False
        for y in range(h):
            for x in range(w):
                r, g, b, a = px[x, y]
                if a == 0:
                    continue
                near_white = near_white_done < near_white_iters \
                    and is_background((r, g, b))
                pale = pale_done < pale_iters and is_pale_fringe((r, g, b))
                if not (near_white or pale):
                    continue
                for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                    nx, ny = x + dx, y + dy
                    if not (0 <= nx < w and 0 <= ny < h) or px[nx, ny][3] < 16:
                        clear.append((x, y))
                        cleared_near_white |= near_white
                        cleared_pale |= pale and not near_white
                        break
        if not clear:
            break
        near_white_done += cleared_near_white
        pale_done += cleared_pale
        for x, y in clear:
            px[x, y] = (0, 0, 0, 0)
    # Unblend pale semi-transparent edge pixels from the white they were
    # composited over: observed = a*fg + (1-a)*255  =>  fg as below.
    # Only pale pixels are touched, so a properly authored transparent
    # PNG (edge RGB already the foreground colour, usually a dark
    # outline) is left alone.
    for y in range(h):
        for x in range(w):
            r, g, b, a = px[x, y]
            if 16 <= a < 250 and min(r, g, b) > 180:
                f = a / 255.0
                px[x, y] = tuple(
                    max(0, min(255, round((c - (1 - f) * 255) / f)))
                    for c in (r, g, b)) + (a,)
    return img


def extend_edge_colours(img: Image.Image, depth: int = 8) -> Image.Image:
    """Copy artwork RGB into the transparent surround (alpha unchanged).

    Neither Pillow's resize nor Java's bilinear drawImage premultiplies,
    so transparent pixels next to an edge contribute their RGB to the
    sampled edge colour. Extending the nearest artwork colour outward
    makes that contribution the artwork colour instead of white/black.
    """
    img = img.convert("RGBA")
    w, h = img.size
    px = img.load()
    frontier = [(x, y) for y in range(h) for x in range(w) if px[x, y][3] >= 16]
    filled = bytearray(w * h)
    for x, y in frontier:
        filled[y * w + x] = 1
    for _ in range(depth):
        nxt = []
        for x, y in frontier:
            r, g, b, _ = px[x, y]
            for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                nx, ny = x + dx, y + dy
                if 0 <= nx < w and 0 <= ny < h and not filled[ny * w + nx]:
                    filled[ny * w + nx] = 1
                    px[nx, ny] = (r, g, b, px[nx, ny][3])
                    nxt.append((nx, ny))
        if not nxt:
            break
        frontier = nxt
    return img


def snap_alpha(img: Image.Image) -> Image.Image:
    """Snap alpha to 0 / 255 at the extremes, coarse steps between.

    Palette quantization averages the alpha of merged colours, which
    turned whole interiors alpha~254 and speckled the transparent
    surround with faint pixels. Snapping first keeps interiors opaque
    and the surround clean while retaining a soft edge ramp.
    """
    img = img.convert("RGBA")
    alpha = img.getchannel("A").point(
        lambda a: 0 if a <= 15 else 255 if a >= 241 else round(a / 16) * 16)
    img.putalpha(alpha)
    return img


def content_bbox(img: Image.Image, terrain: bool = False):
    """Bounding box of the artwork itself, ignoring halo and margins.

    Terrain: opaque pixels that are not near-white, so a white outline
    or a transparent margin around a hex that sits inside its cell does
    not count as artwork (cropping to this box and stretching to the
    tile is what makes the hex fill its board hex). Sprites: pixels
    with real alpha, ignoring semi-transparent near-white halo but
    keeping legitimately opaque white (a wig, a white coat).
    """
    px = img.load()
    min_x, min_y = img.width, img.height
    max_x = max_y = -1
    for y in range(img.height):
        for x in range(img.width):
            r, g, b, a = px[x, y]
            if terrain:
                solid = a >= 128 and not is_background((r, g, b))
            else:
                solid = a > 32 and not (a < 250 and is_background((r, g, b)))
            if solid:
                min_x = min(min_x, x); max_x = max(max_x, x)
                min_y = min(min_y, y); max_y = max(max_y, y)
    if max_x < 0:
        return img.getchannel("A").getbbox()
    return (min_x, min_y, max_x + 1, max_y + 1)


def trim(img: Image.Image, terrain: bool = False) -> Image.Image:
    bbox = content_bbox(img, terrain=terrain)
    return img.crop(bbox) if bbox else img


def fit_square(img: Image.Image, size: int, anchor_bottom: bool = False) -> Image.Image:
    img = extend_edge_colours(trim(img))
    scale = min((size - 8) / img.width, (size - 8) / img.height)
    # Bilinear, not Lanczos: Lanczos ringing at the silhouette overshoots
    # pale edge colours up to pure white (measured alpha-weighted
    # near-white edge pixels 15% Lanczos vs 0.3% bilinear on a haloed
    # sheet; 6% vs 0% on the JPEG sheets). The board sprite is drawn at
    # a fraction of this size anyway; the sidebar uses the large slice.
    img = img.resize((max(1, round(img.width * scale)),
                      max(1, round(img.height * scale))), Image.BILINEAR)
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    x = (size - img.width) // 2
    y = size - img.height - 4 if anchor_bottom else (size - img.height) // 2
    canvas.alpha_composite(img, (x, y))
    return extend_edge_colours(canvas)


def hex_mask(width: int, height: int) -> Image.Image:
    """Pointy-top hexagon mask spanning the full tile, edge to edge.

    Vertices at (w/2, 0), (w, h/4), (w, 3h/4), (w/2, h), (0, 3h/4),
    (0, h/4): the same proportions as the board hex (width sqrt(3)*S,
    height 2*S), so stretching the tile onto the hex bounding box is a
    uniform scale. The previous mask stopped 1 px short on the right
    and bottom, leaving a transparent rim there.
    """
    mask = Image.new("L", (width, height), 0)
    draw = ImageDraw.Draw(mask)
    pts = [(width / 2, 0), (width, height * 0.25), (width, height * 0.75),
           (width / 2, height), (0, height * 0.75), (0, height * 0.25)]
    draw.polygon(pts, fill=255)
    return mask


def make_terrain_tile(cell: Image.Image, transparent: bool) -> Image.Image:
    """One terrain cell -> opaque hex tile filling TERRAIN_WIDTH x HEIGHT.

    Crop to the solid artwork (a hex smaller than its cell, or ringed
    by a white outline, is stretched to fill), resize with edge colours
    extended into the surround, then force the hex interior opaque:
    near-white or translucent pixels in a band along the mask edge are
    replaced by colours extended from the interior (river water, road
    and entrenchment works therefore still reach the hex edge, in their
    own colours), and the transparent corners carry extended RGB so
    renderer sampling/rotation cannot pull white in.
    """
    tile = prepare_cell(cell, transparent, sprite=False)
    tile = trim(tile, terrain=True)
    tile = extend_edge_colours(tile)
    tile = tile.resize((TERRAIN_WIDTH, TERRAIN_HEIGHT), Image.LANCZOS)
    mask = hex_mask(TERRAIN_WIDTH, TERRAIN_HEIGHT)
    w, h = tile.size
    px = tile.load()
    mpx = mask.load()
    # Depth of each in-mask pixel from the mask boundary (BFS).
    depth = [-1] * (w * h)
    queue = deque()
    for y in range(h):
        for x in range(w):
            if mpx[x, y] and (x == 0 or y == 0 or x == w - 1 or y == h - 1
                              or not mpx[x - 1, y] or not mpx[x + 1, y]
                              or not mpx[x, y - 1] or not mpx[x, y + 1]):
                depth[y * w + x] = 0
                queue.append((x, y))
    while queue:
        x, y = queue.popleft()
        for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            nx, ny = x + dx, y + dy
            if 0 <= nx < w and 0 <= ny < h and mpx[nx, ny] \
                    and depth[ny * w + nx] < 0:
                depth[ny * w + nx] = depth[y * w + x] + 1
                queue.append((nx, ny))

    def bad(x: int, y: int) -> bool:
        """In-mask pixel that must not reach the board as-is."""
        r, g, b, a = px[x, y]
        d = depth[y * w + x]
        return a < 200 or (d <= 12 and is_background((r, g, b))) \
            or (d <= 4 and is_pale_fringe((r, g, b)))

    # Multi-source BFS: good in-mask pixels seed their colour into every
    # bad pixel and into the transparent corners (RGB only there).
    filled = bytearray(w * h)
    queue = deque()
    for y in range(h):
        for x in range(w):
            if mpx[x, y] and not bad(x, y):
                filled[y * w + x] = 1
                queue.append((x, y))
    while queue:
        x, y = queue.popleft()
        r, g, b, _ = px[x, y]
        for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            nx, ny = x + dx, y + dy
            if 0 <= nx < w and 0 <= ny < h and not filled[ny * w + nx]:
                filled[ny * w + nx] = 1
                px[nx, ny] = (r, g, b, 255 if mpx[nx, ny] else 0)
                queue.append((nx, ny))
    # Any good pixel the resize left translucent becomes opaque; alpha
    # is then exactly the mask.
    for y in range(h):
        for x in range(w):
            r, g, b, _ = px[x, y]
            px[x, y] = (r, g, b, 255 if mpx[x, y] else 0)
    return tile


def slice_grid(sheet: Image.Image, cols: int, rows: int, inset: int = 0):
    """Yield (index, cell image) row-major."""
    cw, ch = sheet.width / cols, sheet.height / rows
    for i in range(cols * rows):
        col, row = i % cols, i // cols
        box = (round(col * cw) + inset, round(row * ch) + inset,
               round((col + 1) * cw) - inset, round((row + 1) * ch) - inset)
        yield i, sheet.crop(box)


SHEET_BASES = ["units", "terrain", "leaders-generic"] + \
              [f"leaders{i}" for i in range(1, 7)]


def find_sheet(src: Path, base: str) -> Path | None:
    """Sheet file for a base name; transparent PNG preferred over JPEG."""
    for ext in (".png", ".jpg", ".jpeg"):
        candidate = src / f"{base}{ext}"
        if candidate.is_file():
            return candidate
    return None


def load_sheet(path: Path) -> tuple[Image.Image, bool]:
    """Load a sheet as RGBA; second value = has real transparency.

    A PNG with an alpha channel that actually contains transparent
    pixels is used as-is (no background removal). Opaque sheets (JPEG,
    or PNG flattened onto white) go through flood-fill removal.
    """
    img = Image.open(path)
    has_alpha = img.mode in ("RGBA", "LA") or \
        (img.mode == "P" and "transparency" in img.info)
    img = img.convert("RGBA")
    transparent = has_alpha and img.getchannel("A").getextrema()[0] < 255
    return img, transparent


def strip_grid_remnants(cell: Image.Image) -> Image.Image:
    """Crop straight grid-line remnants off a sprite cell's edges.

    A remnant row/column is almost entirely opaque, neutral and uniform
    (a drawn line), unlike artwork, which never spans a whole cell edge
    in one flat colour. This catches lines the sheet-level inset missed
    (e.g. a light-grey grid on a transparent PNG).
    """
    def is_line(pixels) -> bool:
        solid = [p for p in pixels if p[3] > 200]
        if len(solid) < 0.85 * len(pixels):
            return False
        neutral = [p for p in solid
                   if max(p[:3]) < 215 and max(p[:3]) - min(p[:3]) < 25]
        if len(neutral) < 0.85 * len(pixels):
            return False
        levels = [sum(p[:3]) / 3 for p in neutral]
        return max(levels) - min(levels) < 60

    for _ in range(6):
        px = cell.load()
        w, h = cell.size
        box = [0, 0, w, h]
        if is_line([px[x, 0] for x in range(w)]):
            box[1] += 1
        if is_line([px[x, h - 1] for x in range(w)]):
            box[3] -= 1
        if is_line([px[0, y] for y in range(h)]):
            box[0] += 1
        if is_line([px[w - 1, y] for y in range(h)]):
            box[2] -= 1
        if box == [0, 0, w, h]:
            return cell
        cell = cell.crop(tuple(box))
    return cell


def prepare_cell(cell: Image.Image, transparent: bool,
                 sprite: bool = True, defringe_iters: int = 8) -> Image.Image:
    """Cell ready for trimming, from either sheet kind.

    Opaque sheets get flood-fill white removal. Safeguards for a
    nominally transparent sheet whose cells are really flattened onto
    white (opaque near-white corners, or a cell that is mostly opaque
    near-white): those get flood-fill too. Either way the result is
    defringed, and sprite cells have grid remnants stripped; terrain
    cells skip the strip because hex artwork legitimately touches the
    cell's top and bottom edges.
    """
    flattened = not transparent
    if transparent:
        px = cell.load()
        corners = [px[0, 0], px[cell.width - 1, 0],
                   px[0, cell.height - 1], px[cell.width - 1, cell.height - 1]]
        opaque_white_corners = sum(1 for r, g, b, a in corners
                                   if a > 200 and is_background((r, g, b)))
        white = sum(1 for y in range(cell.height) for x in range(cell.width)
                    if px[x, y][3] > 200 and is_background(px[x, y][:3]))
        flattened = opaque_white_corners >= 3 \
            or white > 0.55 * cell.width * cell.height
    img = remove_background(cell) if flattened else cell.convert("RGBA")
    img = defringe(img, near_white_iters=defringe_iters)
    if sprite:
        img = strip_grid_remnants(img)
    return img


def grid_inset(sheet: Image.Image, cols: int, rows: int,
               transparent: bool) -> int:
    """Inset crop (px) that removes grid lines, or 0 if there are none.

    The original units JPEG has 2 px black lines straddling each
    internal cell border (measured: the two border columns are 100%
    non-white, their neighbours <1%); a transparent PNG re-export may
    have no grid, or a grey/white one. A border counts as a grid line
    when the columns/rows straddling it are mostly line-like along
    their whole length -- artwork touching a border never spans it --
    and the inset is sized from the measured line thickness, so the
    crop applies only when lines are really there and never eats
    artwork. Line-like means opaque non-white on an opaque sheet, and
    simply opaque on a transparent sheet (where the background is
    transparent and even a white grid line stands out).
    """
    px = sheet.load()

    def line_like(x: int, y: int) -> bool:
        r, g, b, a = px[x, y]
        if a <= 200:
            return False
        return transparent or not is_background((r, g, b))

    def profile(border: int, vertical: bool) -> dict[int, tuple[float, float]]:
        """(line-like, uniform-neutral) fractions per offset from a border.

        The uniform-neutral fraction distinguishes a drawn grid line
        (one flat grey/black along the whole border) from artwork that
        merely touches the border (leader busts cut off at the cell
        bottom, halos): the latter is line-like by opacity but varied
        in colour, and must not inflate the measured line thickness.
        """
        length = sheet.height if vertical else sheet.width
        limit = sheet.width if vertical else sheet.height
        fractions = {}
        samples = len(range(0, length, 2))
        for offset in range(-7, 7):
            pos = border + offset
            if not 0 <= pos < limit:
                continue
            hits = uniform = 0
            for t in range(0, length, 2):
                x, y = (pos, t) if vertical else (t, pos)
                if line_like(x, y):
                    hits += 1
                    r, g, b, _ = px[x, y]
                    if max(r, g, b) < 220 and max(r, g, b) - min(r, g, b) < 25:
                        uniform += 1
            fractions[offset] = (hits / samples, uniform / samples)
        return fractions

    # A real grid has lines in both orientations. Requiring both is
    # essential: leader busts are cut off at their cell's bottom edge,
    # so the rows straddling a horizontal leader border are mostly
    # artwork across the sheet width and would otherwise read as a
    # thick "grid line" (measured on leaders1.jpg: horizontal borders
    # >50% non-white, vertical borders <=10%).
    insets = []
    for vertical, count, extent in ((True, cols, sheet.width),
                                    (False, rows, sheet.height)):
        inset = 0
        for index in range(1, count):
            border = round(index * extent / count)
            fractions = profile(border, vertical)

            def is_line(offset: int) -> bool:
                fraction, uniform = fractions.get(offset, (0.0, 0.0))
                # A full-length line counts whatever its colour (black
                # JPEG grid, white grid on transparency: both measure
                # fraction 1.0); a partial one must also be almost
                # entirely uniform-neutral, else it is artwork touching
                # the border, not grid. (Leader bust bottoms measure
                # fraction ~0.94, uniform ~0.5 on a haloed sheet.)
                return fraction >= 0.99 or (fraction >= 0.5 and uniform >= 0.8)

            # The line straddles the border: columns border-1 and border.
            if not (is_line(-1) or is_line(0)):
                continue
            # Thickness: contiguous line offsets around the straddle.
            lo = -1
            while is_line(lo - 1):
                lo -= 1
            hi = 0
            while is_line(hi + 1):
                hi += 1
            # Cells on both sides lose the line plus 1 px of halo.
            inset = max(inset, max(-lo, hi + 1) + 1)
        insets.append(inset)
    if not all(insets):
        return 0
    return min(max(insets), 8)


def nation_slug(name: str) -> str:
    """Folder name for a nation: the lowercase nationality token,
    SWEDEN -> sweden, ZAPORIZHIAN_HOST / "Zaporizhian Host" ->
    zaporizhian_host. The Java loader applies the same rule to the
    scenario nationality token."""
    return re.sub(r"[^a-z0-9]+", "_", name.strip().lower()).strip("_")


def slice_figures(sheet_path: Path, out_dir: Path) -> int:
    """Slice one nation's 4x3 uniform-figure matrix into <TYPE>.png files.

    Cells are FIGURE_TYPES row-major. Background handling, grid-line
    inset and defringing match the sprite sheets. All twelve cells are
    cropped to the union of their artwork bounding boxes (one common
    box in cell coordinates), preserving relative scale and baseline
    across the matrix; oversized cells scale down uniformly.
    """
    if not sheet_path.is_file():
        print(f"No such sheet: {sheet_path}", file=sys.stderr)
        return 1
    sheet, transparent = load_sheet(sheet_path)
    kind = "transparent PNG" if transparent else "opaque (white removed)"
    inset = grid_inset(sheet, 4, 3, transparent)
    print(f"  {sheet_path.name}: {kind}, {sheet.width}x{sheet.height}, "
          f"grid lines: {f'detected, inset {inset} px' if inset else 'none'}")
    cells = [prepare_cell(cell, transparent)
             for _, cell in slice_grid(sheet, 4, 3, inset=inset)]
    boxes = [content_bbox(cell) for cell in cells]
    present = [b for b in boxes if b]
    if not present:
        print("No artwork found in any cell; nothing written.",
              file=sys.stderr)
        return 1
    union = (min(b[0] for b in present), min(b[1] for b in present),
             max(b[2] for b in present), max(b[3] for b in present))
    # Small uniform margin so silhouettes do not touch the image edge.
    margin = max(2, round(0.01 * max(union[2] - union[0],
                                     union[3] - union[1])))
    cell_w = min(c.width for c in cells)
    cell_h = min(c.height for c in cells)
    union = (max(0, union[0] - margin), max(0, union[1] - margin),
             min(cell_w, union[2] + margin), min(cell_h, union[3] + margin))
    out_dir.mkdir(parents=True, exist_ok=True)
    total = 0
    for code, cell, box in zip(FIGURE_TYPES, cells, boxes):
        if code is None:
            continue
        if not box:
            print(f"  warning: cell {code} looks empty; writing blank",
                  file=sys.stderr)
        figure = extend_edge_colours(cell.crop(union))
        if max(figure.size) > FIGURE_MAX:
            scale = FIGURE_MAX / max(figure.size)
            figure = figure.resize(
                (max(1, round(figure.width * scale)),
                 max(1, round(figure.height * scale))), Image.BILINEAR)
            figure = extend_edge_colours(figure)
        path = out_dir / f"{code}.png"
        snap_alpha(figure).quantize(colors=256, method=Image.FASTOCTREE,
                                     dither=Image.NONE).save(path,
                                                              optimize=True)
        total += path.stat().st_size
    written = [c for c in FIGURE_TYPES if c]
    print(f"Sliced {len(written)} figures "
          f"({', '.join(written)}) -> {out_dir}/ "
          f"({figure.width}x{figure.height} px each, "
          f"{total / 1024:.0f} KiB total)")
    return 0


def figures_main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(
        prog="slice_cleanroom.py figures",
        description="Slice a 4x3 nation uniform-figure matrix "
                    "(LI EL - GR / - SK - DR / CV HU AR - (retired cells skipped)) into "
                    "LI.png, EL.png, ... AR.png.")
    ap.add_argument("sheet", help="matrix sheet image (transparent PNG "
                                  "preferred; opaque-on-white also works)")
    ap.add_argument("--nation", help="nation name; writes to "
                                     "assets/cleanroom/units/<volume>/<nation>/")
    ap.add_argument("--volume", default="vol1",
                    help="volume level under units/ (default vol1)")
    ap.add_argument("--out", help="output directory (overrides --nation)")
    args = ap.parse_args(argv)
    if args.out:
        out_dir = Path(args.out)
    elif args.nation:
        out_dir = Path("assets/cleanroom/units") / args.volume \
            / nation_slug(args.nation)
    else:
        ap.error("give --nation <name> or --out <directory>")
    return slice_figures(Path(args.sheet), out_dir)


def slice_flags(sheet_path: Path, out_dir: Path) -> int:
    """Slice the 7x3 national-flag sheet into <nation>.png cloth files.

    Cells are FLAG_NATIONS row-major (the flag brief's fixed order).
    Background handling and grid-line inset match the figure matrices,
    with two flag-specific safeguards: defringing is gentler, because
    several cloths are legitimately white-fielded (France, Royalist,
    Savoy) and only their thin dark outline separates field from halo;
    and all cells crop to the union artwork box, so every cloth keeps
    the same size and hoist alignment on the code-drawn pole. A cell
    whose artwork aspect is far from the brief's 3:2 is warned about
    but still written -- the loader scales to the pole either way.
    """
    if not sheet_path.is_file():
        print(f"No such sheet: {sheet_path}", file=sys.stderr)
        return 1
    sheet, transparent = load_sheet(sheet_path)
    kind = "transparent PNG" if transparent else "opaque (white removed)"
    inset = grid_inset(sheet, 7, 3, transparent)
    print(f"  {sheet_path.name}: {kind}, {sheet.width}x{sheet.height}, "
          f"grid lines: {f'detected, inset {inset} px' if inset else 'none'}")
    cells = [prepare_cell(cell, transparent, defringe_iters=2)
             for _, cell in slice_grid(sheet, 7, 3, inset=inset)]
    boxes = [content_bbox(cell) for cell in cells]
    present = [b for b in boxes if b]
    if not present:
        print("No artwork found in any cell; nothing written.",
              file=sys.stderr)
        return 1
    union = (min(b[0] for b in present), min(b[1] for b in present),
             max(b[2] for b in present), max(b[3] for b in present))
    margin = max(2, round(0.01 * max(union[2] - union[0],
                                     union[3] - union[1])))
    cell_w = min(c.width for c in cells)
    cell_h = min(c.height for c in cells)
    union = (max(0, union[0] - margin), max(0, union[1] - margin),
             min(cell_w, union[2] + margin), min(cell_h, union[3] + margin))
    out_dir.mkdir(parents=True, exist_ok=True)
    total = 0
    size = None
    for nation, cell, box in zip(FLAG_NATIONS, cells, boxes):
        if nation is None:
            continue
        if not box:
            print(f"  warning: cell {nation} looks empty; writing blank",
                  file=sys.stderr)
        else:
            aspect = (box[2] - box[0]) / max(1, box[3] - box[1])
            if not 1.2 <= aspect <= 1.8:
                print(f"  warning: {nation} cloth aspect {aspect:.2f} "
                      f"is far from the brief's 3:2", file=sys.stderr)
        cloth = extend_edge_colours(cell.crop(union))
        if max(cloth.size) > FLAG_MAX:
            scale = FLAG_MAX / max(cloth.size)
            cloth = cloth.resize(
                (max(1, round(cloth.width * scale)),
                 max(1, round(cloth.height * scale))), Image.BILINEAR)
            cloth = extend_edge_colours(cloth)
        size = cloth.size
        path = out_dir / f"{nation}.png"
        snap_alpha(cloth).quantize(colors=256, method=Image.FASTOCTREE,
                                   dither=Image.NONE).save(path,
                                                           optimize=True)
        total += path.stat().st_size
    print(f"Sliced {sum(1 for n in FLAG_NATIONS if n)} flags -> {out_dir}/ "
          f"({size[0]}x{size[1]} px each, {total / 1024:.0f} KiB total)")
    return 0


def flags_main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(
        prog="slice_cleanroom.py flags",
        description="Slice a 7x3 national-flag sheet (alphabetical "
                    "nation order, see FLAG_NATIONS) into "
                    "<nation>.png cloth files.")
    ap.add_argument("sheet", help="flag sheet image (transparent PNG "
                                  "preferred; opaque-on-white also works)")
    ap.add_argument("--volume", default="vol1",
                    help="volume level under flags/ (default vol1)")
    ap.add_argument("--out", help="output directory "
                                  "(default assets/cleanroom/flags/<volume>)")
    args = ap.parse_args(argv)
    out_dir = Path(args.out) if args.out else \
        Path("assets/cleanroom/flags") / args.volume
    return slice_flags(Path(args.sheet), out_dir)


# ===========================================================================
# Main slicing
# ===========================================================================

def main() -> int:
    if len(sys.argv) > 1 and sys.argv[1] == "figures":
        return figures_main(sys.argv[2:])
    if len(sys.argv) > 1 and sys.argv[1] == "flags":
        return flags_main(sys.argv[2:])
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[1])
    ap.add_argument("--src", default="graphics-src",
                    help="directory holding the sheets, PNG (transparent, "
                         "preferred) or JPEG (default graphics-src/)")
    ap.add_argument("--out", default="assets/cleanroom",
                    help="output directory (default assets/cleanroom/)")
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()
    src, out = Path(args.src), Path(args.out)
    sheets = {base: find_sheet(src, base) for base in SHEET_BASES}
    missing = [f"{base}.png/.jpg" for base, path in sheets.items() if path is None]
    if missing:
        print(f"Missing sheets in {src}/: {', '.join(missing)}", file=sys.stderr)
        return 1
    if args.dry_run:
        for base in SHEET_BASES:
            print(f"  {base}: {sheets[base].name}")
        print(f"Would slice {len(SHEET_BASES)} sheets from {src}/ into {out}/")
        return 0
    # Per-nation figure directories (units/vol1/<nation>/ etc.) are sliced
    # separately with the figures subcommand; preserve them.
    preserved = {}
    for sub in ("units", "flags"):
        sub_dir = out / sub
        if sub_dir.is_dir():
            for child in sorted(sub_dir.iterdir()):
                if child.is_dir() and child.name != "large":
                    stash = Path(tempfile.mkdtemp(prefix="hm-figures-"))
                    shutil.copytree(child, stash / child.name)
                    preserved[(sub, child.name)] = stash / child.name
    if out.exists():
        shutil.rmtree(out)
    (out / "units" / "large").mkdir(parents=True)
    for (sub, name), stash in preserved.items():
        (out / sub).mkdir(parents=True, exist_ok=True)
        shutil.copytree(stash, out / sub / name)
        shutil.rmtree(stash.parent)
        print(f"  preserved nation art: {sub}/{name}/")
    (out / "leaders" / "large").mkdir(parents=True)
    (out / "terrain").mkdir()

    props: dict[str, str] = {}
    manifest = {"generated_at": datetime.now(timezone.utc).isoformat(),
                "tool": "tools/slice_cleanroom.py", "sources": {}, "files": []}

    def load(base: str) -> tuple[Image.Image, bool]:
        path = sheets[base]
        img, transparent = load_sheet(path)
        kind = "transparent PNG" if transparent else \
            ("PNG (opaque)" if path.suffix.lower() == ".png" else "JPEG")
        manifest["sources"][base] = {"file": path.name, "format": kind,
                                     "width": img.width, "height": img.height}
        print(f"  {base}: {path.name} ({kind}, {img.width}x{img.height})")
        return img, transparent

    def save(img: Image.Image, rel: str, identity: str):
        # 256-colour quantization, photographic
        # portraits otherwise dominate the size. Alpha is snapped first
        # (see snap_alpha) and dithering is off, so quantization cannot
        # average alpha across interiors or speckle the surround.
        snap_alpha(img).quantize(colors=256, method=Image.FASTOCTREE,
                                 dither=Image.NONE).save(out / rel, optimize=True)
        manifest["files"].append({"file": rel, "identity": identity,
                                  "width": img.width, "height": img.height})
        return rel

    # Units: 4x4; inset crop only when grid lines are actually present,
    # sized from the measured line thickness.
    sheet, transparent = load("units")
    inset = grid_inset(sheet, 4, 4, transparent)
    print(f"  units grid lines: {f'detected, inset {inset} px' if inset else 'none'}")
    for i, cell in slice_grid(sheet, 4, 4, inset=inset):
        if i >= len(UNITS):
            break
        if UNITS[i] is None:
            continue
        prepared = prepare_cell(cell, transparent)
        sprite = fit_square(prepared, SPRITE_SIZE, anchor_bottom=True)
        props[f"unit.{UNITS[i]}"] = save(sprite, f"units/unit_{UNITS[i]}.png",
                                         f"unit {UNITS[i]}")
        props[f"unit.{UNITS[i]}.large"] = save(
            extend_edge_colours(trim(prepared)),
            f"units/large/unit_{UNITS[i]}.png",
            f"unit {UNITS[i]} (full scale)")

    # Leaders: 6 batches of 12 (batch 6: 11) + generic ratings 0-4
    # (top row left-to-right, then the one below-left). Same grid inset
    # detection as units (the JPEG batches have no grid; a PNG re-export
    # might).
    leader_count = 0
    for batch_no, names in enumerate(LEADER_BATCHES, start=1):
        sheet, transparent = load(f"leaders{batch_no}")
        inset = grid_inset(sheet, 4, 3, transparent)
        if inset:
            print(f"  leaders{batch_no} grid lines: detected, inset {inset} px")
        for i, cell in slice_grid(sheet, 4, 3, inset=inset):
            if i >= len(names):
                break
            prepared = prepare_cell(cell, transparent)
            sprite = fit_square(prepared, SPRITE_SIZE, anchor_bottom=True)
            props[f"leader.{names[i]}"] = save(
                sprite, f"leaders/leader_{names[i].lower()}.png", f"leader {names[i]}")
            props[f"leader.{names[i]}.large"] = save(
                extend_edge_colours(trim(prepared)),
                f"leaders/large/leader_{names[i].lower()}.png",
                f"leader {names[i]} (full scale)")
            leader_count += 1
    for alias, target in LEADER_ALIASES.items():
        props[f"leader.{alias}"] = props[f"leader.{target}"]
        props[f"leader.{alias}.large"] = props[f"leader.{target}.large"]
    sheet, transparent = load("leaders-generic")
    inset = grid_inset(sheet, 4, 3, transparent)
    if inset:
        print(f"  leaders-generic grid lines: detected, inset {inset} px")
    cells = [cell for _, cell in slice_grid(sheet, 4, 3, inset=inset)]
    for rating, cell in enumerate(cells[:5]):
        prepared = prepare_cell(cell, transparent)
        sprite = fit_square(prepared, SPRITE_SIZE, anchor_bottom=True)
        props[f"leader.generic.{rating}"] = save(
            sprite, f"leaders/leader_generic_{rating}.png", f"generic leader rating {rating}")
        props[f"leader.generic.{rating}.large"] = save(
            extend_edge_colours(trim(prepared)),
            f"leaders/large/leader_generic_{rating}.png",
            f"generic leader rating {rating} (full scale)")

    # Terrain: 5x5 hexes; each tile opaque edge-to-edge (make_terrain_tile).
    sheet, transparent = load("terrain")
    for i, cell in slice_grid(sheet, 5, 5):
        name = TERRAIN[i]
        save(make_terrain_tile(cell, transparent),
             f"terrain/terrain_{name}.png", f"terrain {name}")
    for key, variants in TERRAIN_KEYS.items():
        props[key] = ",".join(f"terrain/terrain_{v}.png" for v in variants)

    with open(out / "cleanroom.properties", "w", encoding="utf-8") as fh:
        fh.write("# Clean-room graphics map; generated by tools/slice_cleanroom.py.\n")
        fh.write("# Paths are relative to assets/cleanroom/.\n")
        for key in sorted(props):
            fh.write(f"{key}={props[key]}\n")
    with open(out / "manifest.json", "w", encoding="utf-8") as fh:
        json.dump(manifest, fh, indent=1)
    total = sum(p.stat().st_size for p in out.rglob("*") if p.is_file())
    print(f"Sliced {sum(1 for u in UNITS if u)} units, {leader_count} leaders + 5 generic, "
          f"{len(TERRAIN)} terrain tiles -> {out}/ "
          f"({len(manifest['files'])} images, {total / 1048576:.1f} MiB)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
