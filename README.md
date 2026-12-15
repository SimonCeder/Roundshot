# Roundshot

An unofficial, fan-made hex-and-counter wargame engine for early-modern
battles (roughly 1680–1720), written in Java (JDK 17+, no external
dependencies) with a Swing/Java2D desktop UI. Primarily human vs AI (Normal and Hard);
hotseat two-player and AI-vs-AI spectator mode also exist. The design
target is an AI turn that runs without player input (reaction
bookkeeping automated); that policy layer is a planned follow-up.

Roundshot is inspired by early-modern hex wargames of the horse-and-musket
era. It is **not affiliated with, endorsed by, or derived from the artwork
or text of any published game**. If you enjoy this style of game, please
support the original publishers — e.g. Hollandspiele's *Horse & Musket*
series: <https://hollandspiele.com> 

## Included scenario

One original
test scenario ships with the engine: **Kalisz, 29 October 1706** — Mardefelt's Swedish corps and
its Polish-Lithuanian allies behind the Prosna against the
Saxon-Russian-Sandomierz coalition. The engine is data-driven: add your own
scenarios as text files under `data/scenarios/` (see `docs/DATA_FORMAT.md`).

## Build and run

Requires JDK 17 or newer. No build tool, no dependencies.

```sh
./run.sh                     # scenario list (clean-room graphics)
./run.sh --scenario Kalisz   # start Kalisz directly
./run.sh --placeholder-graphics
./run.sh selftest            # engine + AI test suites
./run.sh validate            # validate scenario/chart data
./run.sh fuzz                # random-agent fuzz games
./run.sh uifuzz              # headless UI-controller fuzz
./run.sh ai-bench --a hard --b normal --seeds 5
./run.sh ai-bench --a hard --b oldhard --seeds 10 --budget-ms 250  # new vs legacy Hard
```

`run.sh` compiles `src/` with `javac --release 17` and enforces the layer
rule: the rules engine (`com.roundshot.core`) imports no UI/AI code, and
the AI (`com.roundshot.ai`) imports no UI code.

## How it plays

Command points (CAP) drive every action — move, fire, skirmish, close
combat, charge, rally — with reactions (defensive fire, withdraw, ambush)
as explicit pending decisions. Exact combat previews show dice, modifiers
and hit probabilities before you confirm. Animations, sound effects,
counters/miniatures board styles, save/load by seed + command replay, and
undo are built in. The core rules are roughly mid-18th-century; there are
no per-game rule toggles and no engine knowledge of countries or dates —
era and army flavour (pikes, matchlocks, rigid artillery, volley fire,
shock doctrines) is scenario traits assigned in scenario data. One battle
table, for regular battles of roughly 30,000-100,000 men total.

The AI derives how to win from each scenario's victory data (win model),
plans around a CAP shadow price, and evaluates candidate actions by Monte
Carlo simulation through the real engine. **Hard** is the search-tier AI:
it evaluates a wider candidate set with deterministic sample budgets,
re-ranks the top finalists on an independent sample batch, blends in an
end-of-own-turn continuation value for the top candidates, folds free
CAP-reduction declarations into eligible unit actions, and resolves every
pending reaction to completion inside each simulation. Its work tiers
depend only on the budget value, not wall-clock time, so an AI seed
reproduces the same decisions against a deterministic opponent. The
previous Hard is kept for A/B benchmarking as `oldhard` (the harness calls
the new AI `hard`). Per-scenario hint files (`data/ai-hints/`, none
shipped) can bias either AI; hints are never a script. Benchmark protocol
and holdout evidence are in `docs/AI_RESULTS.md`.

## Repository layout

- `src/com/roundshot/core/` — headless rules engine (commands in, events out)
- `src/com/roundshot/ai/` — AI opponent and benchmark harness
- `src/com/roundshot/desktop/` — Swing UI
- `src/com/roundshot/data/` — data loading and validation
- `src/com/roundshot/test/` — SelfTest, AiSelfTest, fuzzers
- `data/scenarios/`, `data/charts/` — scenario and chart data (text)
- `assets/cleanroom/` — original generated artwork; `assets/sfx/` — sound
- `docs/RULES_SPEC.md` — technical statement of the implemented rules
- `docs/DATA_FORMAT.md` — scenario/chart/hints file formats
- `docs/GRAPHICS.md` — artwork pipeline
- `tools/` — clean-room art slicer, sound conversion

## Licensing and provenance

Code is MIT-licensed (see `LICENSE`). Data, graphics and sound have
separate terms:

- **Graphics** (`assets/cleanroom/`): original artwork generated for this
  project from written briefs; no published game's art is included.
- **Sound** (`assets/sfx/`): Pixabay, under the Pixabay Content License,
  used as part of the game; see `assets/sfx/README.md`.
- **Scenario/chart data** (`data/`): the Kalisz scenario is original to
  this project. Chart values are functional game data.
