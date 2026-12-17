# Roundshot

An hex-and-counter wargame engine for early-modern battles (roughly
1650–1780), written in Java (JDK 17+, no external dependencies) with
a Swing/Java2D desktop UI. Primarily human vs AI (Normal and Hard);
hotseat two-player and AI-vs-AI spectator mode also exist. A side plays
its whole turn with no input from the opponent: defender reactions,
retreats, ambush and the rest of the bookkeeping are engine rules, the
same for human and AI.

Roundshot is inspired by early-modern hex wargames of the horse-and-musket
era. The combat system owes a lot to Sean Chick's Horse & Musket series.
It is **not affiliated with, endorsed by, or derived from the artwork
or text of any published game**. If you enjoy this style of game, please
support e.g. *Horse & Musket* series: <https://hollandspiele.com> 

## Included scenarios

Two original scenarios ship with the engine: **Kalisz, 29 October
1706** — Mardefelt's Swedish corps and its Polish-Lithuanian allies
behind the Prosna against the Saxon-Russian-Sandomierz coalition — and
**Poltava, 8 July 1709**, the Swedish morning advance through the
Russian redoubts toward the fortified camp. The engine is data-driven: add your own
scenarios as text files under `data/scenarios/` (see `docs/DATA_FORMAT.md`),
or write them in the built-in scenario editor (`./run.sh editor`, or
Game → Scenario editor in the game; see `docs/SCENARIO_EDITOR.md`):
paint terrain and pieces on the board, set sides, CAP, traits, victory
and the special directives in tabs, watch the validator live, then
test-play the draft or run a quick AI-vs-AI batch.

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
./run.sh editor              # scenario editor (or: editor <file.scenario>)
./run.sh ai-bench --a hard --b normal --seeds 5
./run.sh ai-bench --a hard --b oldhard --seeds 10 --budget-ms 250  # new vs legacy Hard
```

`run.sh` compiles `src/` with `javac --release 17` and enforces the layer
rule: the rules engine (`com.roundshot.core`) imports no UI/AI code, and
the AI (`com.roundshot.ai`) imports no UI code.

## How it plays

Command points (CAP) drive every action — move, fire, skirmish, close
combat, charge, rally. Nobody chooses a defender reaction: a reacting
unit rolls D6 plus named modifiers for relative weight, doctrine,
terrain, leaders and scenario traits, and gives way, stands or is firm.
Light troops and horsemen that give way withdraw before combat where
they can, formed infantry is shaken, a firm horseman may countercharge,
and artillery stands in close combat but is shaken by a charge. Retreat
hexes, displacement chains, hit ties, leader placement and ambush are
automatic too, so the only decisions mid-action are the active side's
own: re-aiming fire, advancing after range-1 fire, and replacing its
Army Commander. Exact combat previews show the reaction odds before CAP
is spent, and the log shows every die and modifier.

Initiative is dynamic. The holder, marked with a purple star in the
scoreboard, acts first; when the second side can seize it, the End Turn
button says "Seize Initiative Possible" and offers the attempt (1 CAP
remaining that turn, before storage, attempts limited by the Army
Commander's rating), a plain end of turn, or playing on. Animations,
sound effects, counters/miniatures board styles, save/load by seed +
command replay (format 2; older saves are refused by name), and undo are
built in. The core rules are roughly mid-18th-century; there are no
per-game rule toggles and no engine knowledge of countries or dates —
era and army flavour (pikes, matchlocks, rigid artillery, volley fire,
elusive horse) is scenario traits assigned in scenario data, 15 in the
current catalogue. One battle table, for regular battles of roughly
30,000-100,000 men total.

The AI derives how to win from each scenario's victory data (win model),
plans around a CAP shadow price, and evaluates candidate actions by Monte
Carlo simulation through the real engine. **Hard** is the search-tier AI:
it evaluates a wider candidate set with deterministic sample budgets,
re-ranks the top finalists on an independent sample batch, blends in an
end-of-own-turn continuation value for the top candidates, folds free
CAP-reduction declarations into eligible unit actions, and resolves each
action, automatic reactions included, to completion inside each simulation. Its work tiers
depend only on the budget value, not wall-clock time, so an AI seed
reproduces the same decisions against a deterministic opponent. The
previous Hard is kept for A/B benchmarking as `oldhard` (the harness calls
the new AI `hard`). Per-scenario hint files (`data/ai-hints/`) can bias either AI; hints are never a script. Benchmark protocol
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
- `docs/SCENARIO_EDITOR.md` — the scenario editor
- `docs/GRAPHICS.md` — artwork pipeline
- `tools/` — clean-room art slicer, sound conversion

## Licensing and provenance

Open engine, own content. The engine is MIT-licensed (see `LICENSE`):
source code (`src/`), `tools/`, `run.sh`, the functional chart and rule
data in `data/charts/`, and the technical documentation and file
formats. It can be run and built on without the bundled content.

The bundled content is not MIT: scenarios (`data/scenarios/`), AI hints
(`data/ai-hints/`), scenario texts and research notes (such as
`docs/POLTAVA_NOTES.md`), artwork in `assets/cleanroom/` (generated for
this project from written briefs; no published game's art is included),
and the Roundshot name. You may use it to play the game for your own
purposes, but not redistribute or sell it. Original scenarios of your
own are welcome, including commercial ones. See `CONTENT.md` for the
exact boundary and `CONTRIBUTING.md` for contribution terms.

Sound (`assets/sfx/`) is Pixabay material under the Pixabay Content
License, used as part of the game; see `assets/sfx/README.md`.
