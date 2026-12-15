#!/usr/bin/env bash
# Convert the owner's MP3 sound effects in assets/sfx/ to the WAV
# files the game plays (javax.sound.sampled cannot decode MP3, and
# the game carries no decoder dependency). Mono 44.1 kHz 16-bit:
# ~2.4 MB for the nine effects. Requires ffmpeg.
set -euo pipefail
cd "$(dirname "$0")/.."
for mp3 in assets/sfx/*.mp3; do
  ffmpeg -y -v error -i "$mp3" -ac 1 -ar 44100 -sample_fmt s16 "${mp3%.mp3}.wav"
  echo "${mp3%.mp3}.wav"
done
