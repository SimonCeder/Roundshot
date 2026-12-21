# Graphics: clean-room art, slicing and the UI asset maps

Two graphics modes, selected in `GraphicsAssets`:

| Mode | Flag | Source | When |
|---|---|---|---|
| Clean-room | (default) / `--cleanroom-graphics` | `assets/cleanroom/` | original art, used automatically when present |
| Placeholder | `--placeholder-graphics` | code | forced, and the per-image fallback in every mode |

Equivalents: `-Droundshot.graphicsMode=cleanroom|placeholder` or
`ROUNDSHOT_GRAPHICS_MODE`. The game is fully playable with no `assets/` content
at all; missing images fall back to placeholders per image.

## Clean-room pipeline (default look)

Original sprite sheets generated for this project from a written brief
(unit icons, leader portraits, terrain hexes), kept in gitignored
`graphics-src/`; the sliced art under `assets/cleanroom/` is original
and tracked in the repository. Sheets may be **PNG with transparent background
(preferred)** or JPEG on white; per sheet base name (`units`, `terrain`,
`leaders1`..`leaders6`, `leaders-generic`) the slicer prefers `.png`
over `.jpg`/`.jpeg` when both exist, and reports which source it used
for each sheet (also recorded in `manifest.json`):

```sh
python3 tools/slice_cleanroom.py            # graphics-src/ -> assets/cleanroom/
python3 tools/slice_cleanroom.py --src ~/Downloads/sheets
```

Requirements: Python 3 + Pillow. The tool slices in brief order. For
opaque sheets the white background is removed by flood fill from the
cell edges (interior whites — coats, wigs, highlights — survive);
transparent PNG sheets keep their alpha (a safeguard still flood-fills
cells that are really flattened onto white: opaque near-white corners,
or a cell mostly opaque near-white). Both kinds then get the same edge
treatment (next section), because generated sheets of either kind carry
a pale halo / white outline around the artwork. Grid lines are detected
per sheet (units and leaders): a border counts as a grid line only when
the rows/columns straddling it are a full-length line or almost entirely
uniform-neutral, lines must exist in both orientations (leader busts cut
off at the cell bottom otherwise read as a thick horizontal "line"),
and the inset crop is sized from the measured line thickness — so a
grid-free PNG loses no artwork, and a grey/white grid on transparency
is still removed. Output is trimmed/padded, quantized to 256 colours
(alpha snapped first, no dithering), and written with
`assets/cleanroom/cleanroom.properties` + `manifest.json`:

| Output | Contents | Size each |
|---|---|---|
| `assets/cleanroom/units/unit_<CODE>.png` | 9 icons (LI EL GR SK DR CV HU AR BAGGAGE; existing MI art files serve GR via loader fallback) | 256x256 px |
| `assets/cleanroom/leaders/leader_<name>.png` | 71 named portraits + `leader_generic_<0-4>.png` | 256x256 px |
| `assets/cleanroom/units/large/`, `leaders/large/` | full-scale trimmed icons/portraits for the sidebar | native cell size |
| `assets/cleanroom/terrain/terrain_<name>.png` | 25 hex tiles, hex-masked, opaque edge-to-edge | 346x400 px |
| `assets/cleanroom/units/vol1/<nation>/<CODE>.png` | detailed uniform figure per nation x type (8 per nation, no baggage), sliced from a 4x3 matrix sheet | common crop, at most 1024 px |

Measured: **203 images, 3.7 MiB** (board sprites plus large sidebar
copies). Leader mapping is complete: all 71
named leaders in the 20 scenarios (brief batches 1-6; `Victor_Amadeus`
aliases `Victor_Amadeus_II`) plus generic ratings 0-4.

`cleanroom.properties` schema (paths relative to `assets/cleanroom/`):

```
unit.LI=units/unit_LI.png
unit.LI.large=units/large/unit_LI.png
leader.Marlborough=leaders/leader_marlborough.png
leader.Marlborough.large=leaders/large/leader_marlborough.png
leader.generic.2=leaders/leader_generic_2.png
terrain.CLEAR=terrain/terrain_clear_a.png
terrain.WOODS=terrain/terrain_woods_a.png
terrain.HILL=terrain/terrain_hill_a.png,terrain/terrain_hill_b.png,...
terrain.RIVER.straight=terrain/terrain_river_straight.png
terrain.RIVER.bend=terrain/terrain_river_bend_ne.png
terrain.BRIDGE=terrain/terrain_bridge.png
```

Leader art at runtime: a leader with a named portrait set
(`leader.<name>` in `cleanroom.properties`) uses it; every other
leader uses the shared leader icon `assets/cleanroom/units/unit_leader.png`
(key `unit.leader`, overridable in `cleanroom.properties`; the sidebar
first tries `units/large/unit_leader.png`). The `leader.generic.<rating>`
portraits remain in the asset set but are no longer an automatic
fallback.

UI rules: unit icons on a nationality-colour disc with type + MP + VP
strip; leader portraits with side-colour border and name/rating strip;
terrain under everything with coordinates centred at the hex bottom.
Nation figures: `python3 tools/slice_cleanroom.py figures <sheet.png>
--nation <nation>` slices a 4-column x 3-row matrix (third cell retired
and skipped; the rest `LI EL - GR / - SK - DR / CV HU AR -`, retired cells skipped) into
`LI.png` ... `AR.png` under
`assets/cleanroom/units/vol1/<nation>/`, where `<nation>` is the
lowercase nationality token (`sweden`, `zaporizhian_host`, ...;
`--volume` changes the volume level, `--out` the directory outright).
All cells share one crop box (union of the artwork boxes), so
relative scale and baseline are preserved. Selecting a unit shows, in
order: `units/vol1/<nation>/<CODE>.png`, a generic `units/<CODE>.png`,
the symbolic icon's `.large` slice, the board icon, else no portrait.
Counter graphics on the board stay the symbolic icons; baggage is
generic (`units/BAGGAGE.png`, else its icon). The properties map is
optional for unit art: icons and figures are also found by the
convention paths above, so a checkout with only the tracked icons
still shows them (terrain/leaders then fall back per image).

Selecting a leader or unit shows its full-scale portrait/icon
(`.large` slice, scaled to sidebar width) at the top of the sidebar's
Selected section with a name caption, above the details text; in
placeholder mode or with assets missing the portrait simply does not
appear.
Clear uses the first grass variant and Woods the first forest variant
everywhere (owner preference); hill/swamp/town variants rotate
deterministically per hex. River tiles rotate so water connects to
neighbouring river/bridge hexes: straight tile endpoints W-E, bend tile
endpoints W-NE (the sheet's two bends are opposite 60-degree-class bends;
rotating one covers every two-step bend, and there is no 120-degree bend,
as generated). Bridge aligns its river the same way;
entrenchment rotates to the scenario facing (works on the three left
hexsides as generated).

### Geometry: no white borders (slicer + renderer)

The board hex is pointy-top with size S=37 board px: bounding box
sqrt(3)*S x 2*S = 64.09x74 px, aspect sqrt(3)/2 = 0.866. The terrain
tile is 346x400 px, aspect 0.865 — the same proportions, so stretching
a tile onto the hex bounding box is a uniform scale. The white borders
seen around hexes and unit pictures had several compounding causes,
each fixed where it originates:

- **Slice margins.** A generated hex may sit inside its sheet cell with
  a transparent margin and/or a white outline ring; trimming to the
  alpha bounding box kept that margin inside the tile, and the pale
  placeholder fill showed through it as a wide light rim. The slicer
  now crops terrain cells to the bounding box of the *solid* artwork
  (opaque, not near-white) and stretches that to the full tile, then
  forces the hex interior opaque: near-white/translucent pixels in a
  band along the mask edge are replaced by colours extended from the
  interior, so river/road/entrenchment art still reaches the hex edge
  in its own colours. The hex mask spans the full tile (it previously
  stopped 1 px short on the right and bottom). Result, measured on the
  JPEG sheets: every tile's alpha bbox is exactly (0,0,346,400) and
  0% of hex-edge pixels are near-white (was 28%).
- **White RGB in transparent pixels.** Flood-fill used to clear the
  background to `(255,255,255,0)`; neither Pillow's resize nor Java's
  bilinear `drawImage` premultiplies, so that white mixed into every
  edge. Cleared pixels are now black, artwork colours are extended
  into the transparent surround before resizing (and left there in the
  output), sprite silhouettes have their near-white halo eroded
  (stopping at the artwork's dark outline, so white coats/wigs
  survive), and alpha is snapped before palette quantization (which
  otherwise averaged interiors to alpha ~254 and speckled the surround).
- **Renderer geometry.** Hex centres sit at fractional board
  coordinates (spacing 64.086 px); integer-rounded hex polygons and an
  integer tile rect offset by truncating the centre left 0-1 board-px
  gaps that the pan/zoom transform magnified. Hexes are now painted as
  exact double-precision paths, the tile is drawn over the exact hex
  bounding box plus 1.5 board px of bleed and clipped to the hex path
  (any residual pale rim in a slice falls outside the clip, rotated
  river/bridge/entrenchment tiles included), the under-fill beneath art
  is the terrain colour darkened rather than pale, and the board
  backdrop is dark brown, never white.
- **Sampling.** Images are drawn bilinearly; the Graphics2D default
  (nearest-neighbour) downscaling a 346 px tile to a 64 px hex picked
  out single pale edge pixels as a white outline.
- **Counter pictures.** The renderer used to draw a white rectangle
  around the fitted unit/leader image — the literal white edge around
  every picture. Counter images are now clipped to the counter's
  rounded shape on a side/nationality-colour fill with no image border
  (selection is the counter outline), and the acted overlay covers the
  whole counter, not the image rectangle.
- **Old slices.** `GraphicsAssets` repeats the trim (and, for
  clean-room sprites, the fringe erosion) on load, so slices from an
  older slicer still fill their hex/counter without regenerating.

Verified against three sheet kinds: the JPEG sheets in `graphics-src/`,
a synthesised transparent-PNG version of them (identical output
metrics), and a synthesised worst case (hexes shrunk to 86% in their
cells with an opaque white outline + translucent glow, figures haloed,
light-grey grid lines on units/leaders) — terrain tiles still come out
opaque edge-to-edge with 0% near-white edge pixels, and the grid inset
measures 2 px on the gridded sheets and 0 on grid-free ones.

Green infantry (GR) art: the binary icon/figure files still carry the old
MI name (`unit_MI.png`, `large/unit_MI.png`, per-nation `MI.png`). The
loader tries GR files first and falls back to MI, and
`cleanroom.properties` maps `unit.GR` to the MI icon, so nothing needs
renaming; newly sliced sheets write GR directly.
