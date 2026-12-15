# Assets

- `cleanroom/` — original clean-room art generated for this project:
  symbolic unit icons (`units/unit_<CODE>.png` + `units/large/`),
  per-nation uniform figures (`units/vol1/<nation>/<CODE>.png`),
  leader portraits, terrain hexes, flags, `cleanroom.properties`.
  Sliced by `tools/slice_cleanroom.py` from source sheets kept outside
  the repo. This is the game's default look; the loader also finds
  icons/figures by convention path.
- `sfx/` — nine sound effects sourced from Pixabay under the Pixabay
  Content License, used as part of the game; see `sfx/README.md`.

Missing images fall back per image to code-drawn placeholders (force
them with `./run.sh --placeholder-graphics`). See `docs/GRAPHICS.md`.
