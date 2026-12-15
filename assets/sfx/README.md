# Sound effects — provenance and licence

The nine sound effects in this directory were sourced from
[Pixabay](https://pixabay.com/) and are used under the
[Pixabay Content License](https://pixabay.com/service/license-summary/).

| File | Used for |
|---|---|
| `cannon` | Cannon fire |
| `cavalrycharge` | Cavalry charge / close combat |
| `drumroll` | New turn, rally |
| `galopp` | Horse movement |
| `highlandcharge` | Highlander charge / close combat |
| `march` | Infantry movement |
| `skirmish` | Unorganised fire (light infantry / cavalry) |
| `volley` | Organised fire (line / elite infantry) |
| `wagon` | Supply wagon / artillery movement |

Each effect is present twice:

- `<name>.mp3` — the file as downloaded from Pixabay.
- `<name>.wav` — a derived conversion (mono, 44.1 kHz, 16-bit) made for
  playback through `javax.sound.sampled`, which cannot decode MP3.
  Regenerate with `tools/convert_sfx.sh` (requires ffmpeg).

## Licence basis

The Pixabay Content License permits free use of the content, including
modification and adaptation into new works, without requiring attribution
to the author. These effects are used as part of this game — a larger
creative work — not distributed as standalone sound files. Please do not
extract and redistribute them separately from the game; get them from
Pixabay instead.

Individual source-page URLs and contributor names were not recorded when
the files were downloaded; they can be added here if identified later.
