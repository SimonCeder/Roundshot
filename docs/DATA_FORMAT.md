# Roundshot — Data File Format Specification

Normative, version 1 as implemented. The parser
(`src/com/roundshot/data/DataLoader.java`) is implemented to this spec;
if parser and spec disagree, fix one deliberately. Companion:
`docs/RULES_SPEC.md` (what the data means in game terms).

---

## 1. General rules (all data files)

- Plain text, **UTF-8**, one directive per line.
- `#` starts a comment; everything from `#` to end of line is ignored. Blank lines are ignored.
- Tokens are separated by whitespace (spaces/tabs). Directives are lower-case as shown; enumerated values are upper-case as shown. The parser is case-sensitive: wrong case is an error, not silently corrected.
- Names that would contain spaces use underscores instead: `scenario Kalisz`, leader `Duke_of_Menshikov`. The one quoted string in the format is a unit's display name, `name="..."` on a `unit` line (§2.7); `subtitle`/`background` take the rest of the line as prose.
- Hex labels are a column letter `A`–`M` followed by a row number `1`–`9`, **but the board has 113 hexes, not 117**: the printed map is pointy-top, odd-r offset, with printed even rows shifted right, so **M2, M4, M6 and M8 do not exist and are invalid** (validation error, same as any off-board label). Odd printed rows (1, 3, 5, 7, 9) have A–M; even printed rows (2, 4, 6, 8) have A–L only. See RULES_SPEC §1. Never write M2/M4/M6/M8 in data; the parser rejects them.
- Numbers: integers are written plain (`4`, `-1`); VP values may be fractional with a dot (`0.5`, `1`, `2`). No `+` signs, no thousands separators.
- Unknown directives, wrong token counts, and unknown enumerated values are **errors**, reported with file name and line number. The parser never guesses.
- **Provisional / unknown data** is explicit, never hidden:
  - In chart files, the token `?` in place of a value means "not yet transcribed". The parser accepts it and marks that datum **incomplete**. As of Phase 0, no `?` values remain in the shipped chart files; the mechanism stays for future transcription.
  - In scenario files, `provisional true` means the scenario setup is incomplete/unverified. The validator **warns but accepts**. All 20 shipped scenarios are `provisional false`.
  - A comment should accompany provisional data explaining what is missing.
  - `./run.sh validate` reports every `?`, every provisional scenario, and every incomplete datum it finds, but exits successfully unless there are hard errors. A game must not silently use an incomplete value in play: if a rule needs a `?`/absent value, the engine raises a clear unknown-data error naming the datum. No default/fallback values for `?` — fail loudly.
  - **Blank vs `?` in battle charts is a rules distinction**, not a
    completeness distinction — see §3.3. Do not add `?` lines for blank
    printed cells.

## 2. Scenario files: `data/scenarios/*.scenario`

One file per scenario, conventionally named `NN_name.scenario` (e.g. `01_sedgemoor.scenario`). Directive order is free except that `scenario` should be first for readability; the parser must not depend on order. Each directive below may appear as noted.

`ScenarioWriter` (data layer) writes a `ScenarioDef` back in this format — every directive below, deterministically ordered, so a parsed scenario round-trips equal and re-saving is a stable diff. What the format cannot say (an identifier with spaces, `#` in prose, two `victory-all` groups for one side, an off-board hex, a duplicate the parser rejects) is reported as a problem list with no text, never dropped; subtitle/background whitespace is collapsed per paragraph exactly as the parser does, and a multi-condition OR group becomes one `victory` line per condition. Comments and original directive order are not part of a `ScenarioDef`. `ScenarioDraft` is the mutable editor working copy (blank/from/load, live collections, `validate(charts)` combining `DataLoader.validateScenario` with the writer's problems, `save`). The Swing scenario editor over it (`./run.sh editor`) edits every directive below and is documented in `docs/SCENARIO_EDITOR.md`; trait definitions and charts stay hand-written data.

### 2.1 Header directives

```
scenario <Name>
turns <int>
first <SIDE>
provisional <true|false>
date <yyyy-MM-dd>
subtitle <free text...>
background <free text paragraph...>
```

- `scenario` — display name, underscores for spaces. Exactly once, required.
- There is no chart selection: one battle table, for regular battles of roughly 30,000-100,000 men total. An old `chart BATTLES` line is accepted and ignored; `chart SMALL`/`chart GRAND` are rejected with a clear error (those scenarios were balanced on removed tables). The old unit code `MI` is accepted as an alias for `GR` (Green).
- `turns` — Game Turn limit. Exactly once, required. (All 20 catalogued scenarios have a turn limit; no `turns none` form exists — do not invent one without a format revision.)
- `first` — the side that starts with the initiative, so it acts first in the first Game Turn. Initiative is dynamic after that: the second side may end its turn with a seize attempt (RULES_SPEC §11), and success changes who acts first from the next Game Turn. Exactly once, required. `<SIDE>` must match a `side` directive (§2.2).
- `provisional` — `true` = incomplete/unverified data; validator warns but accepts. `false` (or absent) = setup verified against the scenario book. At most once.
- `date` — battle date, ISO `yyyy-MM-dd`. Display metadata and the chronological sort key for the scenario list; no rules effect. At most once; absent = validator warns and the scenario sorts after dated ones. (the example/the example use the New Style dates 19 Jul 1702 / 13 Feb 1706 in the approved clean-room texts, where the scenario-book transcription comments give the Old Style 9 Jul / 2 Feb.)
- `subtitle` — clean-room descriptive subtitle, free text to end of line (the rest of the line is taken verbatim, single-spaced; `#` still starts a comment, so subtitles must not contain `#`). Display only. At most once; absent = validator warns.
- `background` — clean-room background/battle description, free text to end of line as for `subtitle`. May appear multiple times; each line is one paragraph, joined with blank lines in order. Display only (scenario list detail and the in-game scenario-info dialog). Absent = validator warns.

### 2.2 Sides

```
side <SIDE> baseCap <int>
```

- One line per side; exactly two sides. `<SIDE>` is an upper-case identifier with underscores if needed (`SWEDISH_ALLIES`, `COALITION`). All later directives refer to sides by this identifier.
- `baseCap` is the side's starting base CAP before leader-loss reductions.

```
cap-schedule <SIDE> fromTurn <int> baseCap <int>
```

- From Game Turn `<int>` (inclusive) on, the side's **scheduled** base CAP is the given value instead of the `side` line's `baseCap`, until a later `cap-schedule` entry for the same side takes over. Multiple entries per side accumulate; two entries for the same side and `fromTurn` are an error, as are `fromTurn < 1`, negative `baseCap`, unknown keys, and an undeclared side. An entry after the turn limit warns (it would never apply).
- **Interaction with leader elimination:** the effective base CAP each turn is `max(0, scheduled base CAP for that turn - accumulated permanent leader-elimination reductions)`. A scheduled rise therefore does **not** erase reductions already suffered. Example (the example, "0 CAP for the first three turns, and 2 CAP thereafter"):
  ```
  side RUSSIA baseCap 0
  cap-schedule RUSSIA fromTurn 4 baseCap 2
  ```
  AC CAP storage is unaffected; a seize attempt needs 1 CAP remaining in the resulting pool.

### 2.3 Terrain and VP hexes

```
terrain <HEX> <TERRAIN_TYPE> [facing <int 0-5>]
vphex <HEX> <vpValue>
overstack <HEX>
hill-effects <hill-to-hill|always>
impassable <TERRAIN_TYPE>
terrain-effects <TERRAIN_TYPE> [stop <true|false>] [blocksLos <true|false>]
fortified-city <HEX>
vphex-group <SIDE> terrain <TERRAIN_TYPE> per <int> vp <number>
```

- `terrain` — place a terrain tile on a hex. Hexes with no `terrain` line are Clear. At most one `terrain` line per hex. `<TERRAIN_TYPE>` must be defined in `data/charts/terrain.txt` (§3.1); unknown types are errors. Final terrain list: `CLEAR HILL WOODS SWAMP RIVER BRIDGE ENTRENCHMENT TOWN FORT`.
- `facing <0-5>` — **required for Entrenchment, forbidden otherwise** (both are parse errors). Entrenchment effects apply only across its three works hexsides; `facing` is the **centre direction** of those three sides (`facing-1`, `facing`, `facing+1` mod 6). Direction numbering follows the axial neighbour order on the pointy-top board: **0=E, 1=NE, 2=NW, 3=W, 4=SW, 5=SE** (there is no due-north hexside; the north vertex lies between NE and NW). The entrenchment tile art carries its works on the three left (west) hexsides (`facing 3` unrotated); the UI rotates the art and draws the protected sides for other facings. Gated effects: Combat In, Combat Out, Morale Bonus, and stop-movement on entry (only when entering across the works). Stacking limit and LOS behaviour are intrinsic (entrenchment never blocks LOS). For non-adjacent combat the centre-to-centre bearing decides which side the line crosses; a line exactly along a vertex counts for both neighbouring sides. The combat preview/log names a withheld modifier (e.g. "unprotected hexside") instead of silently dropping it.
- `hill-effects hill-to-hill|always` — optional, at most once (duplicate/unknown value is an error). Default `hill-to-hill`: Hill Combat In/Out and Morale Bonus apply only when the counterpart hex is also Hill, per the rulebook's "unless the scenario specifies otherwise". `always` is that scenario override. Stacking, stop-movement and LOS blocking by hills are intrinsic and never gated.
- `impassable <TERRAIN_TYPE>` — scenario rule (e.g. `impassable RIVER`: units may enter the hex but not cross it). Multiple terrain types may be listed, one line each; duplicates and unknown types are errors. Semantics as implemented: a piece may **enter** impassable terrain and **move along** a chain of it, but may only **leave** to the entry side — the exact entry hex or a hex adjacent to it (same bank). The entry hex is remembered while moving along the chain, so moving along cannot leak to the far side. A piece that **starts** the scenario in impassable terrain has no entry side; its first exit is unrestricted. Applies to units and leaders, voluntary and forced movement alike (Move, Skirmish, Charge path, Retreat/Withdraw/displacement destinations, Advance, leader movement and a leader following a withdrawing unit); a mandatory advance that would cross is withheld and logged (`AdvanceBlocked`). Lone-leader placement is not movement through hexes and is exempt. LOS and combat modifiers are unchanged. A baggage train (§2.8) obeys this rule in addition to its core Swamp/River restriction.
- `vphex` — occupying this hex grants `<vpValue>` conditional VP while held (usually `1`). At most one per hex. A baggage train (§2.8) is a different mechanism: a movable entity whose VP is scored permanently on capture, not a held-hex marker.
- `terrain-effects` — scenario override of the chart `stop` and/or `blocksLos` values for **one terrain type** in this scenario (the example: `terrain-effects SWAMP stop false blocksLos false`, "Swamp hexes do not effect movement, cavalry charges, or block line of sight. They retain all other effects."). At least one of `stop`/`blocksLos` is required; any other key is an error (Combat In/Out, morale bonus and stacking can never be overridden this way and are retained, as are terrain-type-keyed rules such as the baggage Swamp/River ban, ambush qualifying terrain and SSR FROM_TERRAIN). A duplicate directive for the same terrain type is an error; overriding a terrain type no hex has warns. With `stop false`, ordinary movement, leader movement and charge paths may pass through the terrain; with `blocksLos false` it does not block LOS (units in the hex still block). Entrenchment hexside gating still applies on top of an overridden `stop true`.
- `fortified-city <HEX>` — **this hex alone** is a Fortified City, whoever occupies it (e.g. `fortified-city B7`; Town hexes do **not** count). Attacks on units in the hex roll 2 fewer dice and it cannot be targeted by Close Combat or Charge (Ambush included), exactly as the `FORTIFIED_CITY` SSR does for Town/Fort hexes held by an assigned side. The two forms do not stack: if an SSR assignment already gives the -2 for that hex, the hex property does not add a second -2. Any hex may be named (the terrain type is not restricted); a duplicate hex is an error. Almansa/the example keep the both-sides `ssr ... FORTIFIED_CITY` form, where every Town/Fort hex counts for whoever holds it.
- `vphex-group` — conditional **group VP** for the named side only (the example: `vphex-group COALITION terrain TOWN per 2 vp 1`, "Every 2 town hexes is worth 1 VP for the Holy League"). The side scores `floor(hexes of that terrain it currently occupies / per) * vp`; each occupied hex counts once however many of the side's units are stacked in it, the VP is lost when hexes are vacated, and it counts in total VP (hence in `vp-at-least` and the UI VP display). `per` must be ≥ 1 and `vp` positive; a duplicate group for the same side and terrain is an error, an undeclared side is an error, and fewer hexes of the terrain than `per` warns (it can never score). This replaces any fractional-`vphex` approximation: 1 town = 0 VP, 3 towns = 1 VP.
- `overstack` — this hex **starts legally overstacked** (over the terrain stacking limit and/or class rule). The exception lasts until a unit moves out, after which the hex must conform (RULES_SPEC §4.1). Without this line, starting stacking violations are validation errors.

### 2.4 Scenario trait (SSR) assignment

```
ssr <SIDE> <SSR_NAME> [types=<CODE,CODE,...>] [nationality=<NAT>] [terrains=<TYPE,TYPE,...>] [<SSR_NAME> ...]
ssr-inactive <SIDE> <SSR_NAME> [types=<CODE,CODE,...>] [nationality=<NAT>] [terrains=<TYPE,TYPE,...>] [...]
```

- `ssr` — Special Scenario Rules that **apply** to the side. One or more names per line; multiple `ssr` lines per side are allowed and accumulate.
- `ssr-inactive` — SSR listed for the scenario that do **not** apply to this battle (tinkering/design variants). Recorded for completeness and UI display; no game effect. Same accumulation rules.
- **`types=` scope (implemented):** a `types=<CODE,CODE,...>` token immediately after an SSR name scopes **that assignment** to those unit types, narrowing/overriding the scope in the SSR definition (§3.4). It must follow an SSR name for the same side on the same line; a stray `types=` is an error. Example from Kalisz, where only the low-quality foot should carry the traits:
  ```
  ssr SWEDISH_ALLIES MATCHLOCK_INFANTRY types=GR
  ssr SWEDISH_ALLIES INFANTRY_WITH_PIKES types=GR
  ssr SWEDISH_ALLIES INFERIOR_HORSEMEN INFERIOR_ARTILLERY
  ssr COALITION INFANTRY_WITH_PIKES
  ```
  Without `types=`, the definition's own scope applies (Infantry = EL/LI/GR).
- **`nationality=` scope (implemented):** a `nationality=<NAT>` token immediately after an SSR name (before or after a `types=` token; the two compose) restricts **that assignment** to units of that nationality within the side. Example from the example, where only the Russian contingent on the Saxon side has Pikes:
  ```
  ssr SAXONS INFANTRY_WITH_PIKES nationality=RUSSIA
  ```
  The check applies wherever the assignment is evaluated against a unit: attacker-side effects (dice/DRM, Move cost, retreat-destroys) test the acting unit, and target-side and defender effects (`TARGET_DICE_DELTA`, `NO_CLEAR_CHARGE_BONUS`, `NO_CLOSE_OR_CHARGE_INTO`, `REACTION_DRM`, automatic retreat) test the occupying/defending units. Without `nationality=`, the assignment covers every nationality of the side. A stray `nationality=` (not following an SSR name on the same line) or a duplicate `types=`/`nationality=` for one assignment is an error. If the named nationality matches no unit of the side, the validator warns (the SSR would never apply).
- **`terrains=` scope (implemented):** a `terrains=<TYPE,TYPE,...>` token immediately after an SSR name **replaces the terrain list** of the definition's `FROM_TERRAIN=`/`TARGET_TERRAIN=` condition for that assignment only, composing with `types=`/`nationality=`. Without `terrains=`, the definition's own terrain list applies. No shipped trait needs the override; it exists so a scenario can narrow a terrain-conditioned definition it adds or reuses. A stray or duplicate `terrains=`, or an unknown terrain type, is an error; `terrains=` on an SSR whose definition has no terrain condition warns (it would never apply).
- Every `<SSR_NAME>` must be defined in `data/charts/ssr.txt` (§3.4); unknown names are errors. Listing the same SSR as both active and inactive for one side is an error.

### 2.5 Immobility, ambush-achieved, ignore-entrenchment (scenario special rules)

```
immobile <SIDE> <TYPE_CODE> throughTurn <int>
ambush-achieved <SIDE> [types=<CODE,CODE,...>] throughTurn <int>
ignore-entrenchment <SIDE> [nationality=<NAT>] [types=<CODE,CODE,...>]
```

- Units of `<TYPE_CODE>` belonging to `<SIDE>` **cannot move** on Game Turns 1 through `<int>` inclusive. This is scenario data, not an SSR effect. It restricts movement only as written in the scenario book; it does not by itself forbid firing or other actions. (Whether it also bars charge/other move-like actions is not stated for Kalisz — RULES_QUESTIONS §G; engine treats it as a Move restriction.)
- Example (immobile low-quality infantry, turns 1-2):
  ```
  immobile COALITION GR throughTurn 2
  ```
- `<SIDE>` must be declared; `throughTurn` must be ≥ 1. Multiple `immobile` lines accumulate.
- `ambush-achieved` — through Game Turn `<int>` inclusive, matching units of the side are **eligible ambushers** (even types that normally cannot ambush, e.g. Green infantry) and their ambush **attempts automatically succeed**: no D6 is rolled, so there are no failure or ambusher-loses-1-MP outcomes. Qualifying terrain (Woods/Hill/Swamp), adjacency to the mover and the once-per-ambusher-per-side-turn limit otherwise apply as normal. Ambush is always automatic (RULES_SPEC §10.1): a qualified ambusher attempts it with no player choice, with or without this directive. Omitting `types=` covers every type of the side. Example (the example, ambush achieved by one side's Green infantry and Skirmishers on turn 1):
  ```
  ambush-achieved SWEDISH_ALLIES types=GR,SK throughTurn 1
  ```
  `throughTurn < 1`, unknown type codes, a missing `throughTurn`, and an undeclared side are errors; a scope matching no unit of the side warns.
- `ignore-entrenchment` — matching units **ignore Entrenchment effects for themselves** (the example: `ignore-entrenchment COALITION nationality=POLAND types=CV`, "Polish Cavalry ignore the effects of entrenchments"). Precisely: attacking into an Entrenchment, its Combat In is withheld; firing/combating out of one, its Combat Out is withheld; defending in one, the Combat In benefit and the morale bonus are forgone (Combat In is withheld only when **every** occupant ignores Entrenchment — a mixed stack keeps the benefit); entering one does not stop their movement, and charge paths may pass through it. The **defender's own morale bonus and +2 reaction DRM** against such a unit's attack are retained: those are the defender's effects, not the attacker's. A defending unit that itself ignores Entrenchment gets no reaction DRM from the works. Withheld modifiers are named in combat previews/logs ("ENTRENCHMENT, ignored"), not silently dropped. Omitting `nationality=`/`types=` widens the scope (bare `ignore-entrenchment <SIDE>` covers the whole side); duplicate scope tokens, unknown type codes and an undeclared side are errors; a scope matching no unit, or a scenario with no Entrenchment hex, warns.

### 2.6 Leaders

```
leader <SIDE> <Name> rating <int> subordinateRating <int> role <ARMY_COMMANDER|SUBORDINATE> nationality <NAT> charismatic <true|false> [foreignLeaderExempt <true|false>] at <HEX>
```

- One line per leader. `<Name>` uses underscores for spaces and must be unique in the scenario (victory conditions refer to leaders by name).
- `rating` is the Army Commander (black-number) value, 0–4. `subordinateRating` is the Subordinate (white-number) value, 0–4. Both are always given, even for the starting AC, so promotion needs no extra data. On Volume I counters the two numbers are in fact always equal (counters transcription); data still records both.
- `role` is the starting role. Exactly one `ARMY_COMMANDER` per side; validation error otherwise.
- `nationality <NAT>` — upper-case identifier (`SWEDEN`, `POLAND`, `FRANCE`, …). Nationality is distinct from side: a side may contain several nationalities, and leader benefits are nationality-scoped (RULES_SPEC §11.1). Kalisz uses `SWEDEN`/`COALITION`, matching units to leaders for the morale bonus. Counter-colour mapping beyond Rebel=BK / Britain-Royalist=RD is not yet established (RULES_QUESTIONS §G11) and is not encoded in scenario data.
- `charismatic` — white star on the counter; Rally costs 0 CAP. Kalisz: Mardefelt and Menshikov are Charismatic; Sapieha/Wade/Warke are not.
- `foreignLeaderExempt` (optional, default `false`) — the scenario exempts this leader from the foreign-leaders rule (the example: "Augustus II ignores the foreign leaders rule", a Polish leader commanding Saxon units). An exempt leader confers benefits regardless of unit nationality: concretely the morale-check and defender-reaction leader bonuses and Army-Commander-replacement candidate counting (an exempt candidate counts all of the side's units). Rally, CAP reduction, CAP storage and Seize Initiative have no nationality gate in the engine, so the exemption does not change them. Unknown keys on a `leader` line are errors, so a misspelt optional key cannot be silently dropped.
- `at <HEX>` — starting hex (must exist: no M2/M4/M6/M8). Leaders stack without limit, so no stacking validation applies to them.

```
leader-move-limit <LeaderName> <int>
```

- The named leader's **Leader Move action** path is at most `<int>` hexes (the example: `leader-move-limit Charles_XII 1`, "Charles XII may only move 1 hex per turn"), capped by the general leader allowance of 4. **Forced movement is exempt**: lone-leader placement and following a withdrawing unit are not Leader Move actions and are not limited. A negative limit, a duplicate directive for one leader, and naming an unknown leader are errors; a limit above 4 warns (it would never bind). `legalCommands` enumerates only paths within the limit.

### 2.7 Units

```
unit <SIDE> <TYPE_CODE> mp <int> vp <number> nationality <NAT> at <HEX> [specific] [name="<free text>"]
```

- One line per unit. `<TYPE_CODE>` is one of `EL LI GR SK DR CV HU AR` (eight types, plus leaders and baggage) (Elite / Line / Green infantry; SK is the light infantry) (RULES_SPEC §2.1) and must exist in `data/charts/units.txt`.
- `mp` is the unit's **starting MP for this battle** (scenario-book notation like "EL3" becomes `unit ... EL mp 3 ...`). It is also the Rally ceiling — a unit starting reduced can never exceed that MP.
- `vp` is the elimination VP value: `0.5`, `1`, or `2` (other values parse but the validator warns). Counter defaults (Phase 0): LI 4 MP/1 VP, EL 4/2, CV 3/1, SK/DR/AR 2/1, GR/HU 2/0.5.
- `nationality` as for leaders.
- `specific` (optional trailing token) marks a specific/asterisk counter (named counter identity; no separate mechanical effect established).
- `name="..."` (optional) is the **display name** of the regiment/formation the counter represents, e.g. `name="Västgöta regemente"`. Free Unicode text kept verbatim — spaces and `#` included — with `\"` and `\\` as the only escapes; a one-token name may also be written unquoted (`name=Jägare`). Blank, control characters, a duplicate `name=`, an unterminated quote or an unknown unit key are parse errors. **Display only**: no rule, command or AI evaluation keys off it, it need not be unique (the validator warns when two units of a side share one, since the log cannot tell them apart by name), and it is independent of `specific`. Shown in the side panel, hex tooltip, event/reaction log, scenario info and the scenario list's order of battle; unnamed units keep the generic `EL #3` label. Saves replay scenario + commands, so names survive save/load without a save-format change.
- Starting stacking is validated: terrain limit + different-classes rule, except hexes marked `overstack`. Units of opposing sides may not start in the same hex.

### 2.8 Baggage / Supply Train

```
baggage <SIDE> at <HEX> vp <number> nationality <NAT>
```

- One line per baggage train; several per scenario are allowed. `<SIDE>` must be declared; `at <HEX>` is the starting hex; `vp` is the VP scored permanently by the enemy side whose unit captures it (must be positive); `nationality` is **required**, as for units/leaders (it is recorded for display/identity; no rule currently keys off baggage nationality). Unknown keys on a `baggage` line are errors. Example (the example):
  ```
  baggage SAXONY at E7 vp 1 nationality SAXONY
  ```
- Semantics, as implemented exactly: the train is neither a unit nor a leader. On its owner's turn it may move **1 hex for the `BAGGAGE_MOVE` CAP cost** (Actions Table: 2 CAP, §3.2), once per turn. It **may not enter Swamp or River** (Bridge is allowed) and obeys scenario `impassable` crossing rules like a unit. Starting in Swamp/River is a validation error.
- **Stacking:** the train occupies **one stacking slot** in its hex and **may never stack with Infantry-class units** (EL/LI/GR), friendly or enemy. It may stack with other classes (and other trains) within the terrain limit, and leaders stack with it without limit. Friendly unit movement/retreat/displacement/advance into the train's hex and train movement into a unit's hex must respect the slot and the Infantry ban; starting violations are validation errors (the slot limit, but not the Infantry/enemy bans, is exempt in an `overstack` hex). The train may not move into an enemy-occupied hex.
- **Capture:** when an enemy **unit** enters the train's hex by any means (Move, Skirmish move, Charge approach, Close/Fire advance, Retreat/Withdraw/displacement), the train is destroyed and the entering unit's side scores its `vp` permanently. An enemy **leader** entering does not capture it. The train is not a combat target (Fire/Close/Charge still require enemy units in the hex), does not block LOS, does not trigger Ambush, and its own movement does not displace lone leaders or capture anything.

### 2.9 Victory and timeout

```
victory <SIDE> vp-at-least <number>
victory <SIDE> eliminate-all-units <SIDE>
victory <SIDE> eliminate-leader <Name>
victory <SIDE> hold-hex <HEX>
victory <SIDE> leader-alive <Name>
victory <SIDE> escaped-at-least <int> [including-type <TYPE_CODE>]
victory-all <SIDE> <condition...>
timeout <SIDE|BOTH_LOSE|DRAW>
timeout <SIDE> leader-alive <Name>
exit-hex <SIDE> <HEX>
```

Semantics, as implemented exactly:

- Each `victory` / `victory-all` line is one **condition** for the named side. The six condition forms:
  - `vp-at-least <number>` — the side's total VP (elimination VP accumulated + conditional hex VP currently held) is at least the number.
  - `eliminate-all-units <SIDE>` — every unit of the named (enemy) side is eliminated. Leaders do not count.
  - `eliminate-leader <Name>` — the named leader is eliminated.
  - `hold-hex <HEX>` — the side currently occupies the hex with at least one unit (leader-only occupation is assumed not sufficient).
  - `escaped-at-least <int> [including-type <CODE>]` — at least `<int>` of the side's units have **escaped off the map** (see `exit-hex` below); with `including-type`, at least one escaped unit must be of that type. Count < 1 or an unknown type code is an error. An `escaped-at-least` condition for a side with no `exit-hex` is an error (warning if `provisional true`).
  - `leader-alive <Name>` — the named leader is alive at the victory check. Do not encode such a survival requirement as `eliminate-leader` for the other side.
- **OR rule (`victory`):** each `victory` line is its own alternative group — satisfying **any one** `victory` condition for the side wins via that route. Two `victory` lines for a side are alternatives; either suffices.
- **AND rule (`victory-all`):** all `victory-all` lines for a side together form **one** conjunction group — the side wins via this route only when **all** its `victory-all` conditions hold simultaneously. Individual `victory-all` lines are not sufficient. A side may have both `victory` (OR) lines and a `victory-all` (AND) group; it wins if any OR condition holds **or** the whole AND group holds. There is exactly one AND group per side; needing two distinct AND routes requires a format revision.
- Victory is checked after each player turn (RULES_SPEC §12). If both sides satisfy victory at the same check, the engine declares both sides as meeting victory conditions (no single winner) — tie handling remains an open interpretation, so scenario authors should not rely on a tie-break.
- `timeout` — result if the turn limit (`turns`) is reached with no victory: the named side wins, or `BOTH_LOSE`, or `DRAW`. Exactly once (a duplicate `timeout` line is an error). E.g. `timeout BOTH_LOSE`.
- `timeout <SIDE> leader-alive <Name>` — **conditional timeout**: the named side wins on time only if the named leader is still alive at the limit; otherwise **both sides lose**. E.g. `timeout SAXONY leader-alive Augustus_II`. The side must be declared and the leader must exist (validation error, or warning if `provisional true`).
- `plan` — one AI-plan line, as many as the plan needs (§5). Everything
  after the `plan` keyword is one line of the AI hints grammar, kept
  verbatim in the parsed `ScenarioDef` and written back in place by
  `ScenarioWriter`; a scenario without plan lines has no plan. The
  scenario editor's AI plan tab edits these lines as a form.
- Every side named in victory/timeout lines must be a declared `side`; every leader named must exist; every hex must be on the board (no M2/M4/M6/M8).
- `exit-hex <SIDE> <HEX>` — a unit of the side **on that hex** may **escape off the map** as its action: a Move action at the normal Move CAP cost (including any `MOVE_CAP_COST` SSR and CAP reduction), counting as the unit's action for the turn. Immobility bars escape, and a movement-allowance-0 unit cannot escape. The escaped unit is **removed from play, not eliminated**: no VP to the enemy, it does not satisfy `eliminate-all-units`, and it is recorded per side with its type for `escaped-at-least`. The exit step enters no hex, so it **triggers no Ambush** and captures no baggage; ambush/reactions on the way to the exit hex are normal, and leaders/baggage in the hex stay where they are. Several exit hexes per side may be declared; a duplicate side+hex pair or an undeclared side is an error. `legalCommands` enumerates the escape (`Command.EscapeUnit`, saved/replayed as `ESCAPE <unitId>`), and the UI offers it as an action of a unit on the exit hex.

### 2.10 Worked example (Kalisz header, abridged)

The shipped file is `data/scenarios/01_kalisz.scenario`
(`provisional false`, complete setup). Header/SSR/victory excerpt:

```
scenario Kalisz
turns 16
first COALITION
provisional false
side SWEDISH_ALLIES baseCap 3
side COALITION baseCap 4
ssr SWEDISH_ALLIES INFANTRY_WITH_PIKES nationality=SWEDEN
ssr COALITION INFERIOR_HORSEMEN nationality=POLAND
terrain F5 BRIDGE
terrain B5 TOWN
leader SWEDISH_ALLIES Mardefelt rating 2 subordinateRating 2 role ARMY_COMMANDER nationality SWEDEN charismatic false at E5
victory COALITION vp-at-least 4.5
victory SWEDISH_ALLIES vp-at-least 5
timeout SWEDISH_ALLIES
```

## 3. Chart files: `data/charts/*.txt`

Same general rules (§1). `?` marks an untranscribed value and makes the datum incomplete. Chart files are shared by all scenarios. As shipped after Phase 0 they contain no `?` values.

### 3.1 `terrain.txt`

```
terrain <TYPE> stacking <int|?> stop <true|false|?> blocksLos <true|false|?> combatIn <int|?> combatOut <int|?> moraleBonus <int|?>
```

- One line per terrain type, including `CLEAR`. **Final list (9 types):** `CLEAR`, `HILL`, `WOODS`, `SWAMP`, `RIVER`, `BRIDGE`, `ENTRENCHMENT`, `TOWN`, `FORT`. No Road/Marsh/etc. types exist on the Terrain Effects Chart.
- `stacking` — unit stacking limit (flags). `stop` — entering ends movement (red X). `blocksLos` — blocks ranged fire through the hex (black border). `combatIn` / `combatOut` — combat DRM into/out of the hex (RULES_SPEC §7.2). `moraleBonus` — added to the MP value a morale check is compared against (positive helps the defender).
- Transcribed values (summary; data file is authoritative):

  | Terrain | Stacking | Stop | Blocks LOS | Combat In | Combat Out | Morale |
  |---|---|---|---|---|---|---|
  | CLEAR | 2 | false | false | 0 | 0 | 0 |
  | HILL | 2 | true | true | -1 | 0 | +1 |
  | WOODS | 2 | true | true | -1 | 0 | 0 |
  | SWAMP | 1 | true | true | -1 | -1 | -1 |
  | RIVER | 1 | true | false | +1 | -1 | -1 |
  | BRIDGE | 1 | false | false | +1 | -1 | 0 |
  | ENTRENCHMENT | 2 | true | false | -1 | 0 | +1 |
  | TOWN | 1 | true | true | -1 | -1 | 0 |
  | FORT | 1 | true | true | -2 | 0 | +2 |

- Clear stacking is 2; other values are implied defaults. Directional restrictions (entrenchment hexsides via `facing`, hill-to-hill via `hill-effects`) are applied by the engine on top of these values (§2.3); the data values themselves are final.

### 3.2 `units.txt`

```
unit <TYPE_CODE> class <CLASS> move <int|?>
action <NAME> cap <int|?> [types <CODE,CODE,...>]
charge <TYPE_CODE> range <int|?>
```

- `unit` — one line per type code. `<CLASS>` is `INFANTRY`, `LIGHT_FOOTMEN`, `HORSEMEN`, or `CANNONS`. `move` is the movement allowance in hexes: HU 4; DR/CV 3; SK 2; EL/LI/GR/AR 1. Leader allowance (4) is an engine constant, not data.
- `action` — CAP cost per action. Final action set and base costs as shipped: `MOVE` 1, `FIRE` 1, `SKIRMISH` 2, `CLOSE` 2, `CHARGE` 2, `RALLY` 1 (0 if Charismatic — engine rule), `LEADER_MOVE` 0, `AMBUSH` 0, `BAGGAGE_MOVE` 2. Eligibility by type/class is engine rules from the Actions Table (RULES_SPEC §3), not data.
  - **Per-type override `types` (implemented):** `action <NAME> cap <int> types <CODE,CODE,...>` sets the cost **only for those unit types**, overriding the base `action <NAME> cap <int>` line for them. Note the syntax difference from SSR assignment: here it is `types GR,LI,EL` (two tokens, no `=`); in scenario SSR lines it is `types=GR,SK` (one token with `=`). Shipped example:
    ```
    action CLOSE cap 2
    action CLOSE cap 3 types GR,LI,EL
    ```
    i.e. Close Combat costs 2 CAP generally, 3 CAP for Infantry (EL/LI/GR). A type with an override uses it; all other types use the base cost. An override without a base line leaves other types with no cost (incomplete datum).
  - The parser accepts any action name the engine asks for; a missing action line is an incomplete datum, same as `cap ?`.
- `charge` — charge range in hexes traversed to become adjacent (RULES_SPEC §9): `charge <TYPE_CODE> range <int>`. Shipped values: CV 1; DR/HU 2. A type with no `charge` line cannot charge.

### 3.3 `battle-charts.txt`

```
chart <TYPE_CODE> <FIRE1|FIRE2|FIRE3|CLOSE|CHARGE> threshold <int|?> dice <int|?> [maxDice <int>]
```

- The single battle table (regular battles, roughly 30,000-100,000 men total; Austerlitz-scale and Finnish-War-scale battles are outside scope). One line per (attacker type, combat type) combination that **exists**. `FIRE1/2/3` = Fire Combat at range 1/2/3; `CLOSE` = Close Combat; `CHARGE` = Charge (including Countercharge).
- **There is no `DEFENSIVE` column and no `DEFENSIVE` chart line.** Defensive Fire uses the **FIRE1 (R1)** column; Ambush uses `CLOSE`; Countercharge uses `CHARGE`. The parser **rejects** a `chart ... DEFENSIVE ...` line with an explanatory error. (`DEFENSIVE` still exists as a combat *kind* for SSR effect scoping, §3.4, because R1-scoped effects must state whether they include Defensive Fire.)
- `threshold` — minimum modified D10 roll to hit. `dice` — base dice count before adjustments; **3 for every printed cell** as transcribed (MP reduction, Elite +1 at R1/Close, SSR deltas etc. are engine rules, RULES_SPEC §7.1).
- `maxDice <int>` (optional) — hard cap on dice after all adjustments; used for blue-shaded printed cells (`maxDice 1` = only 1 die regardless). Absent = no cap. No red/grey cells exist in this volume. LI and EL share one printed row and are split into two identical-threshold rows in data.
- **Absent line (blank) vs `?` — the distinction is final and matters:**
  - An **absent** line means the printed cell is **blank**: the type **cannot perform** that combat (e.g. no `FIRE3` line = cannot fire at range 3; AR has no `CLOSE`/`CHARGE` lines = cannot Close Combat or Charge). This is a rules fact, not missing data, and the validator does not warn.
  - A line present with `?` values means the combat **exists but its numbers are not yet transcribed**; the datum is incomplete, the validator warns, and using it in play raises the incomplete-data error (§1).
  - Therefore: omit blank cells entirely; use `?` only for a cell known to exist whose numbers are unknown. A spurious `?` warns; a wrongly absent line silently forbids a legal action. As shipped, the table has no `?` lines.

### 3.4 `ssr.txt`

```
ssr <NAME> effect <EFFECT_CODE> [params...]
```

- One effect per line. **One SSR may have several effect lines; they accumulate** (e.g. Fortified City, Infantry with Pikes, Rigid Artillery, Superior Charging Cavalry each have 2–3 lines). A scenario referencing an undefined SSR is an error; a defined SSR used by no scenario is fine.
- The catalogue has 15 definitions: `BAYONET_DOCTRINE`, `FORTIFIED_CITY`,
  `INFANTRY_WITH_PIKES`, `INFERIOR_ARTILLERY`, `INFERIOR_HORSEMEN`,
  `INFERIOR_INFANTRY`, `MATCHLOCK_INFANTRY`, `RIGID_ARTILLERY`,
  `SUPERIOR_CHARGING_CAVALRY`, `SUPERIOR_HORSEMEN`, `VOLLEY_FIRE`,
  `ELUSIVE_HORSEMEN`, `VERY_ELUSIVE_HORSEMEN`, `ELUSIVE_LIGHT_HORSE` and
  `UNWIELDY_CAVALRY` (effects in RULES_SPEC §13). There are no per-game rule
  toggles and no engine knowledge of countries, scenario dates or eras: the
  core rules read as roughly mid-18th-century, and earlier/later or
  army-specific flavour — pike and matchlock infantry at the start of the
  era, rigid artillery, volley fire, elusive horse — is expressed by
  assigning traits in scenario data, scoped by side and, where needed,
  `types=`/`nationality=`/`terrains=` data tokens. Extending the era should
  mean new trait definitions, not engine eras or new unit types. New traits
  are added as a scenario needs them.
- The defender reaction table itself (who rolls, weights, doctrine,
  terrain, leaders, bands and outcomes, RULES_SPEC §7.3) is an engine rule,
  not chart data. Data reaches it only through trait effects:
  `REACTION_DRM` and `AUTO_RETREAT_FROM_INFANTRY_CLOSE`, plus the scenario
  scopes above.
- Shared parameter grammar:
  - `<scope>` = `ALL`, a unit class (`INFANTRY`, `LIGHT_FOOTMEN`, `HORSEMEN`, `CANNONS`), a type code, or a comma list mixing them (e.g. `INFANTRY,SK`). INFANTRY is EL/LI/GR. An assignment-level `types=` in the scenario (§2.4) overrides this scope for that assignment, and `nationality=` (§2.4) further restricts it to one nationality.
  - `<kinds>` = `ALL` or a comma list of `FIRE` (meaning FIRE1–FIRE3), `FIRE1`, `FIRE2`, `FIRE3`, `CLOSE`, `CHARGE`, `DEFENSIVE`. Defensive Fire uses the FIRE1 column, so R1-scoped effects list `DEFENSIVE` explicitly where they apply to it.
  - `<terrainList>` = comma list of terrain types (e.g. `TOWN,FORT`). An assignment-level `terrains=` in the scenario (§2.4) replaces this list for that assignment.
- **Final effect-code list (as implemented in `ChartData`/`Engine`):**
  - `DICE_DELTA <int> <scope> <kinds> [MP_AT_LEAST_<n>] [FROM_TERRAIN=<terrainList>]` — attacker-side dice added/removed. Optional `MP_AT_LEAST_<n>` restricts to attackers at ≥ n MP (Volley Fire); optional `FROM_TERRAIN=` restricts to firing from those terrains (no shipped trait uses it).
  - `DICE_DRM <int> <scope> <kinds>` — attacker-side per-die DRM, named in the modifier pipeline (Infantry with Pikes).
  - `TARGET_DICE_DELTA <int> <scope> <kinds> [TARGET_TERRAIN=<terrainList>] [ATTACKER=<scope>]` — dice added/removed for attacks **on** a hex held by this side; `<scope>` = occupant types that must be present (Fortified City: -2 dice vs Town/Fort hexes). Optional `ATTACKER=` restricts to attackers of that scope (no shipped trait uses it).
  - `NO_CLEAR_CHARGE_BONUS <scope>` — Horsemen charging a hex holding such a unit in Clear terrain do not get the +1 clear-terrain charge DRM (Pikes).
  - `NO_FIRE <scope>` — such units cannot fire at all, including Defensive Fire (Superior Charging Cavalry, CV).
  - `NO_CLOSE_OR_CHARGE_INTO <terrainList>` — hexes of these terrains held by this side cannot be targeted by Close Combat or Charge at all (Fortified City: `TOWN,FORT`).
  - `MOVE_CAP_COST <int> <scope>` — Move action costs this many CAP instead of the base cost (Rigid Artillery: AR move costs 2).
  - `CAP_COST_AT_MOST <action> <int> <scope>` — that unit action (`MOVE`/`FIRE`/`SKIRMISH`/`CLOSE`/`CHARGE`; anything else is a validation error, as is a negative cap) costs at most this many CAP for such units, applied after any `MOVE_CAP_COST` override and before a declared CAP reduction; several applicable caps take the lowest. The effect code is supported and tested for future trait data (a shock-infantry-style trait, say), but no shipped trait uses it and the catalogue is unchanged.
  - `RETREAT_DESTROYS <scope>` — such a unit forced to retreat, or displaced, is destroyed instead; defensive fire only where its reaction allows it (Rigid Artillery: AR stands in Close Combat, is shaken by a Charge).
  - `REACTION_DRM <int> <scope> [VS_HORSEMEN]` — DRM on the automatic defender reaction roll (RULES_SPEC §7.3), optionally only against horsemen. Negative gives way more easily (Elusive Horsemen -1, Very Elusive Horsemen and Elusive Light Horse -2); positive stands firmer (Infantry with Pikes +2 `VS_HORSEMEN`). Several applicable effects accumulate, and each is named in the reaction preview and log. Any other third token is a validation error.
  - `AUTO_RETREAT_FROM_INFANTRY_CLOSE <scope>` — gives way with no reaction die when targeted by Infantry Close Combat, withdrawing if a legal hex exists and otherwise shaken (Elusive Light Horse, HU).
  - `UNWIELDY_CHARGE <scope>` — morale-checks when charging; failure inflicts 1 hit (Unwieldy Cavalry, CV).
- Removed traits and effect codes are not aliases: an undefined trait name is an error at load, and an unknown effect code is a validation error, so old data fails by name instead of playing under silently different rules.
- Dice-modifier stacking is an engine interpretation, not data: all deltas apply, then the blue-cell `maxDice` cap, floor 0 (RULES_QUESTIONS §G5).
- Adding a new effect code requires engine support in the modifier pipeline; unknown codes must fail loudly, not be ignored. (Earlier provisional codes such as `dice-mod`/`dice-set`/`drm`/`morale-drm`/`move-mod` were never shipped and do not exist in the implemented format.)

## 4. Validation summary (`./run.sh validate`)

Hard errors (fail): unparseable lines; unknown directives/values; duplicate singleton directives (including `timeout`); hexes off-board (**including M2/M4/M6/M8**); undeclared sides/leaders/terrain/SSR/type codes; not exactly two sides / one AC per side; starting stacking violations without `overstack` (baggage slot included); opposing units starting in one hex; baggage starting stacked with Infantry, with enemy units, or in Swamp/River, or with non-positive VP; unknown keys on `leader`/`baggage` lines; `facing` misuse; duplicate/unknown `hill-effects`; duplicate/unknown `impassable`; `leader-alive`/`eliminate-leader`/conditional-`timeout` naming an unknown leader; SSR both active and inactive; `DEFENSIVE` battle-chart lines; stray or duplicate SSR `types=`/`nationality=`/`terrains=` tokens; `immobile` for undeclared side or `throughTurn < 1`; malformed `terrain-effects` (unknown key, no key, duplicate terrain), `cap-schedule` (`fromTurn < 1`, negative `baseCap`, duplicate side+fromTurn, undeclared side), `leader-move-limit` (negative, duplicate, unknown leader), `fortified-city` (duplicate hex), `ignore-entrenchment`/`ambush-achieved` (bad scope tokens, undeclared side, `throughTurn < 1`), `vphex-group` (`per < 1`, non-positive VP, duplicate side+terrain, undeclared side), `exit-hex` (duplicate, undeclared side), and `escaped-at-least` (count < 1, unknown `including-type`, no `exit-hex` for the side).

Warnings (accept): `provisional true` scenarios; any `?` value; missing `action` lines; unusual VP values; defined-but-unused SSR/terrain; scenarios with no victory conditions; an SSR `nationality=` scope matching no unit of the side; an SSR `terrains=` scope on a definition with no terrain condition; a `terrain-effects` override for a terrain no hex has; a `cap-schedule` entry after the turn limit; a `leader-move-limit` above the leader allowance; an `ignore-entrenchment`/`ambush-achieved` scope matching no unit (or no Entrenchment hex in the scenario); a `vphex-group` with fewer hexes of its terrain than `per`.

The validator prints a per-file report and a summary count of incomplete data, so transcription progress is visible at a glance. As shipped: the shipped Kalisz scenario validates complete (`provisional false`, no `?` chart values, 0 warnings).

## 5. The AI plan: embedded `plan` directives (and the legacy hints file)

Optional per-scenario biases for the AI plan layer, carried inside the
scenario file itself: each plan line is a `plan` directive (§2.9) whose
remainder is one line of the hints grammar below. Every field is
optional; no plan lines means fully auto-derived defaults, and new
scenarios work with no plan. Hints are scoring biases, never scripted
moves. A line is global or side-scoped with a `side <SIDE>` prefix;
side scalars override global ones when set away from default, hex
lists accumulate:

```
plan aggression 1.2                  # pace-pressure multiplier
plan lambda-scale 0.8                # CAP shadow-price multiplier
plan pace-scale 1.1                  # pace-pressure multiplier (tuning hook)
plan main-effort-hexes F5 G5         # preferred attack sector
plan key-hexes I5 F7                 # terrain worth holding beyond VP
plan avoid-hexes C9 D7               # hexes to stay out of
plan protect-leader Mardefelt        # extra caution beyond conjuncts
plan target-leader Menshikov         # extra hunt weight
plan side SWEDISH_ALLIES key-hexes I5 D7     # side-scoped form
plan notes "free text, ignored by the AI"
```

Unknown keys/hexes are load warnings (printed by `ai-bench`, checked
in AiSelfTest), never errors. The scenario editor's **AI plan** tab
edits the embedded plan as labelled form fields, including board
picking for the hex lists; saving the scenario saves the plan with it.

**Legacy fallback.** A scenario with no embedded plan still reads
`data/ai-hints/<scenario>.hints` (file name = scenario name
lower-cased with underscores, e.g. `kalisz.hints`), in exactly the
same grammar minus the `plan` keyword. When both exist the embedded
plan wins for that scenario. The fallback exists so local test data
written against the old layout keeps working; new plans belong in
the scenario file. `ai-bench --hints-a/--hints-b <dir>` remains a
full experiment override and suppresses the embedded plans for that
run, so A/B comparisons stay clean.

### Historical phase plans

A side may also define an ordered, phase-sequenced historical plan.
It only applies while the in-game **Historical plan (AI)** toggle is
on (scenario list screen; persisted in saves); with the toggle off,
only the plain hints above apply. Scenarios without phases are
unaffected.

```
plan side SWEDEN phase 1 name redoubts until-hex-cleared G5 deadline-turn 5 max-loss-vp 2.5
plan side SWEDEN phase 1 main-effort-hexes G5
plan side SWEDEN phase 1 aggression 1.35
plan side SWEDEN phase 2 name deploy key-hexes H8
plan side SWEDEN phase 2 avoid-hexes I8 J8 K8
plan side SWEDEN phase fallback name consolidate aggression 0.95
```

Each phase carries its own biases (same keys as plain hints; scalars
override when set, non-empty hex lists replace the plain lists) and
exit conditions, checked success-first:

- **Success**: `until-turn N` (active through turn N) and/or
  `until-hex-cleared H` (no living enemy unit on H) — advance to the
  next phase.
- **Abandonment**: `deadline-turn N` passed or `max-loss-vp X`
  reached (opponent VP from eliminations since the phase started)
  before success — drop to the `fallback` phase if defined, else the
  next phase. Abandoned phases are never re-entered (hysteresis).

`avoid-hexes` (plain or phase) penalise occupying/entering those
hexes in plan scoring, evaluation and move prescoring — a strong
bias, not a wall. The active phase shows in the sidebar AI plan
one-liner. Holowczyn ships with a phase plan (currently in the
legacy hints-file form).

## 6. Saves

A save is not scenario data, but its format is versioned here because old
files must fail clearly. It records `format 2`, the scenario name, seed,
per-side control and CAP handicap, the historical-plan toggle, any AI phase
state, and one `command ...` line per submitted command; loading replays
the commands through the engine, so dice are deterministic from the seed
and no board state is stored. Ending a turn is `END_TURN`, or
`END_TURN seize` when that same command included a seize attempt; the only
`RESOLVE <index>` lines answer the active side's own pending decisions
(re-aiming fire, advancing after range-1 fire, Army Commander replacement).

A file without `format 2` is refused by name and the game in progress is
left untouched: earlier saves replay opponent reaction decisions and
round-start seize commands that no longer exist, so they cannot be replayed
under the no-input turn.
