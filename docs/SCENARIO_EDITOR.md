# Scenario editor

A Swing editor for writing Roundshot battles without hand-editing text.
It edits a `ScenarioDraft` and saves the same `.scenario` format the
engine loads (`docs/DATA_FORMAT.md`), so anything it saves can also be
read, diffed and finished by hand.

```sh
./run.sh editor                                  # a blank battle
./run.sh editor data/scenarios/01_kalisz.scenario
```

Or **Game → Scenario editor...** in the game, which opens the scenario
you are looking at, as loaded and with no file attached — Save asks
where, so the shipped file cannot be overwritten by reflex.

## The board

Tools across the top; the board fits the whole 113-hex map, with
the game's terrain art and counters, hex coordinates, terrain words, VP
values and exit / fortified-city / overstack markers. A tooltip names
everything on a hex. The mouse wheel zooms in on the hex under the
cursor (up to 8x; zooming back out recentres), dragging with the
middle button pans, and right-click is the universal cancel: it stops
a hex pick or a pending move, and in any tool but Select it returns to
Select without editing anything.

- **Select** — click a hex. Its pieces are listed beside the board;
  select one to edit every field it has, move it (Move to hex..., then
  click the destination — only its hex changes; right-click or Esc
  cancels), duplicate or remove it. Overstack, fortified-city
  and per-side exit hexes are ticked here.
- **Terrain** — click or drag to paint; paint with Clear to clear a
  hex. Entrenchment takes a facing: the centre direction of its three
  protected hexsides, drawn on the hex.
- **VP hex** — click or drag to set a value; the Erase tool removes it.
- **Unit / Leader / Baggage** — fill in the palette, click to place.
  Units are EL/LI/GR/SK/CV/DR/HU/AR with side, MP, VP, nationality, an
  optional display name (free text, spaces and Unicode) and the
  specific-counter flag. Leaders have name, rating, subordinate rating,
  role, nationality, charismatic and foreign-leader-exempt; a name
  already in use gets a number. Choosing a unit type offers that type's
  usual MP/VP as a starting point only.
- **Erase** — pieces, terrain, VP, or everything on the hex.

## The tabs

- **Scenario** — title (one token), subtitle, date, turns, who acts
  first, hill effects, provisional, background paragraphs, the two
  sides and their base CAP, and the CAP schedule. Renaming a side
  carries every reference in the scenario with it, swaps included.
- **Traits** — assignments from the catalogue in `data/charts/ssr.txt`,
  each described in words from its own effect lines, scoped by side and
  optionally by nationality, types and terrains, active or inactive.
- **Victory** — one row per condition, all six forms (VP at least,
  eliminate all units, eliminate leader, leader alive, hold hex,
  escaped at least including a type), as separate ways to win or as a
  side's all-together conjunction, plus the turn-limit outcome in all
  four forms.
- **Special rules** — impassable terrain, and the remaining directives:
  immobile, ignore entrenchment, ambush achieved, leader move limits,
  VP hex groups and terrain-effects overrides.
- **AI plan** — the scenario's embedded AI plan (`plan` directives,
  `docs/DATA_FORMAT.md` section 5) as labelled fields with plain-language
  explanations: per side (or for both sides at once) the plain hints —
  aggression, main-effort / key / avoid hexes, leaders to protect or
  hunt — and the phase-by-phase historical plan (name, until-turn,
  deadline, until-hex-cleared, loss budget, per-phase biases). Hex
  lists are picked by clicking the board, never typed. Saving the
  scenario saves the plan with it.

Every directive the engine supports is editable, so opening a file and
saving it again loses only comments and directive order. Output is
deterministically ordered, which keeps re-saves a stable diff.

## Validation, saving, testing

Under the board is the live report: the same checks `./run.sh validate`
runs, plus anything the file format cannot say (an identifier with
spaces, a `#` in prose) and field text that does not parse yet, as
errors; legal-but-suspect things (a trait that can never apply, a
missing date) as warnings. A draft may be invalid while it is being
built.

- **Save / Save As** asks before writing a scenario with errors — work
  in progress is a legitimate file — and refuses only what the format
  cannot represent. New, Open and closing the window guard unsaved
  changes.
- **Test play** starts the draft exactly as it stands, unsaved or not:
  hotseat, either side against the Normal AI, or an AI-vs-AI spectator
  game. It needs no errors; warnings are fine. From the game it replaces
  that window's game, from `./run.sh editor` it opens a game window of
  its own. No hint files and no CAP handicap are applied, so an edited
  battle is tested as written.
- **AI-vs-AI ×10** runs ten Normal-vs-Normal games at a 60 ms budget on
  fixed seeds (7000-7009) and reports wins, mean VP margin and final
  turn. That is a first balance smell, not a measurement — the AI may
  play one side better than the other; `./run.sh ai-bench` is where
  numbers worth tuning on come from.

## What it does not do

- **Define traits or edit charts.** Traits, terrain values, the battle
  table and action CAP costs are data in `data/charts/`; the editor
  assigns the trait catalogue as it stands. A new trait is a line or two
  in `ssr.txt` (the effect codes are listed in `docs/DATA_FORMAT.md`),
  after which it appears in the Traits tab.
- **Legacy hint files, graphics, or comments.** The AI plan embedded
  in the scenario is edited in the AI plan tab, but the separate
  `data/ai-hints/*.hints` fallback files stay hand-written; artwork
  comes from the pipeline in `docs/GRAPHICS.md`; comments in a
  scenario file are not part of the scenario and do not survive a save.
- **Undo.** Save early; validation will tell you what a stray drag did.
