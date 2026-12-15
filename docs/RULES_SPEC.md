# Rules specification

Technical statement of the rules implemented by the engine. No narrative,
examples, or scenario content. Numeric tables are data under `data/charts/`;
scenario setups and victory parameters are data under `data/scenarios/`.
Data syntax: `docs/DATA_FORMAT.md`.

The core rules are roughly mid-18th-century. There are no per-game rule
toggles and no engine knowledge of countries, scenario dates or eras:
earlier/later and army-specific flavour is scenario traits (§13), assigned
in scenario data. Extending the era should mean new trait definitions, not
engine eras or new unit types. One battle table, for regular battles of
roughly 30,000-100,000 men total; Austerlitz-scale and Finnish-War-scale
battles are outside scope.

## 0. Terms and state

- Two sides. Each side has a name, one or more nationalities, a base CAP
  value, and exactly one Army Commander (AC) at setup.
- `MP`: unit strength. `VP`: victory points. `CAP`: activation currency.
  `DRM`: modifier added to a die roll. `SSR`: scenario-scoped modifier set.
  `R1/R2/R3`: hex distance 1/2/3.
- Dice: D6 = 1..6. D10 = 0..9.
- State: turn number, phase (`ACTIVATION | GAME_OVER`), initiative
  holder, turn order, active side, available CAP, stored CAP per side, permanent
  base-CAP reductions, seize attempts used, units, leaders, baggage,
  overstack flags, permanent VP, pending decision, outcome, turn-start
  positions, CAP-reduction use, ambush use.
- Unit: id, type, class, side, nationality, current MP, starting MP, VP,
  hex, acted flag, alive/escaped status.
- Leader: id, name, side, nationality, rating, subordinate rating, role
  (`AC | subordinate`), charismatic flag, hex, acted flag, alive status.
  Rating range 0..4.
- Baggage: id, side, nationality, VP, hex, acted flag, alive status.
- No hidden state. A command is validated before mutation. Resolution may
  pause on exactly one pending decision; no new activation starts until the
  current activation, including reactions, is complete.
- A side plays its whole turn with no input from the opponent, whoever
  controls either side. Defender reactions (§7.3), retreat and withdraw
  destinations, displacement chains, hit-allocation ties, leader
  following/placement and ambush are engine rules. The only pending
  decisions are the active side's own: re-aiming fire, advancing after
  range-1 fire, and Army Commander replacement at the start of its own
  turn.

## 1. Board and terrain

- 113 hexes, columns A-M, rows 1-9. `M2`, `M4`, `M6`, `M8` do not exist.
  Pointy-top, odd-r offset: odd rows A-M, even rows A-L.
- Terrain is scenario data per hex. Absent terrain = `CLEAR`. Terrain does
  not change during play.
- Terrain parameters (`data/charts/terrain.txt`):

  | Terrain | Stack | Stop | Blocks LOS | Combat in | Combat out | Morale |
  |---|---:|---|---|---:|---:|---:|
  | CLEAR | 2 | no | no | 0 | 0 | 0 |
  | HILL | 2 | yes | yes | -1 | 0 | +1 |
  | WOODS | 2 | yes | yes | -1 | 0 | 0 |
  | SWAMP | 1 | yes | yes | -1 | -1 | -1 |
  | RIVER | 1 | yes | no | +1 | -1 | -1 |
  | BRIDGE | 1 | no | no | +1 | -1 | 0 |
  | ENTRENCHMENT | 2 | yes | no | -1 | 0 | +1 |
  | TOWN | 1 | yes | yes | -1 | -1 | 0 |
  | FORT | 1 | yes | yes | -2 | 0 | +2 |

- `Stack`: maximum units plus baggage slots, subject to §4.
- `Stop`: entering ends ordinary movement; charge paths may not pass
  through stop terrain.
- `Blocks LOS`: applies to intervening hexes only, not endpoints.
- Hill combat/morale parameters apply only if both endpoint hexes are HILL,
  unless scenario data sets `hill-effects always`. Hill stacking, stop, and
  LOS blocking are unconditional.
- Entrenchment has facing 0..5. Combat, morale, and stop effects apply only
  across the three hexsides centred on that facing. Stacking is
  unconditional; LOS is never blocked.
- Scenario overrides:
  - `terrain-effects`: replace stop and/or LOS-blocking for one terrain.
  - `impassable <terrain>`: a piece may enter and move within that terrain,
    but may leave only toward its entry side. Applies to movement, forced
    movement, and advance. Initial placement has no entry side; first exit
    is unrestricted.
  - `fortified-city <hex>`: attacks into the hex use 2 fewer dice; Close
    Combat and Charge may not target it. Does not stack with the equivalent
    SSR effect.
  - `ignore-entrenchment`: matching units ignore entrenchment combat,
    morale, and stop effects for themselves. A mixed defending stack keeps
    the Combat-in benefit unless every occupant ignores entrenchment. The
    target's own morale bonus against an ignoring attacker remains.

## 2. Unit types

| Class | Types | Move |
|---|---|---:|
| INFANTRY | EL, LI, GR | 1 |
| LIGHT_FOOTMEN | SK | 2 |
| HORSEMEN | DR, CV, HU | DR/CV 3; HU 4 |
| CANNONS | AR | 1 |

- Infantry quality ladder: EL Elite, LI Line, GR Green (low-quality line
  infantry: militia, newly raised, garrison or poorly drilled regiments).
  SK covers real light infantry.
- Eight unit types, plus leaders and baggage. LIGHT_FOOTMEN and
  CANNONS remain stacking classes with one type each (SK, AR). Heavy
  immobile guns, if ever needed, are AR with a scenario trait.
- Default starting MP/VP: LI 4/1, EL 4/2, CV 3/1, SK/DR/AR 2/1,
  GR/HU 2/0.5.
- Scenario MP is also the unit's maximum MP.
- Leaders move 4. Leaders are not units: no MP, no stacking slot, no LOS
  block, no movement block.

## 3. Turn sequence and CAP

The scenario's first side starts with the initiative. The holder acts
first in every game turn; the order is fixed when the game turn begins.
There is no round-start phase.

1. Initiative holder's turn. Victory check.
2. Other side's turn. It may end that turn with a seize attempt (§11);
   success changes the holder from the next game turn. Victory check.
3. Turn number increments; repeat until victory or the turn limit.

- Turn CAP pool:
  `max(0, scheduled base CAP - permanent reductions) + stored CAP + f(D6)`,
  where `f(1)=1`, `f(2..4)=2`, `f(5..6)=3`. Stored CAP is consumed in full.
- Scenario data may change scheduled base CAP from a stated turn.
  Permanent reductions still subtract from the scheduled value.
- Activations are sequential, in any order, while CAP permits. A unit,
  leader, or baggage may activate at most once in its side's turn.
  Automatic reactions and ambush do not consume the reacting piece's
  activation.
- Acted flags reset at the start of the owning side's turn. Ambush use is
  tracked separately per unit and reset at the start of each side turn.
- Ending a turn with unspent CAP is legal. Unspent pool CAP is lost;
  AC storage (§11) is a separate amount, not a carry-over of the pool.
- CAP reduction: once per turn, one unit that starts the turn in the AC hex
  may reduce the cost of its next CAP-costing action by 1, if the pool is
  at least 1 before payment. Minimum paid cost is 0.

| Action | CAP | Eligible |
|---|---:|---|
| Move | 1 | unit with move > 0 |
| Fire | 1 | unit with a chart cell at the range |
| Skirmish | 2 | SK, HORSEMEN |
| Charge | 2 | HORSEMEN |
| Close Combat | 2 | SK, HORSEMEN |
| Close Combat | 3 | GR, LI, EL |
| Rally | 1; 0 if charismatic | leader |
| Leader Move | 0 | leader |
| Baggage Move | 2 | baggage |
| Escape | 1 | unit on its side's exit hex, move > 0 |
| Ambush | 0 | automatic only, §10 |

- CANNONS cannot Close Combat or Charge. GR cannot Skirmish.
- A scenario trait may replace the Move cost.

## 4. Stacking and movement

- A hex contains at most its terrain stack limit in units plus baggage.
  Two units in one hex must have different classes. Baggage occupies one
  slot and may not stack with INFANTRY.
- Leaders stack without limit and use no slot.
- Opposing units do not voluntarily share a hex. Entry into an enemy unit
  hex occurs only by advance after the hex is vacated, subject to baggage
  capture (§12).
- Scenario-marked starting overstack is legal until the hex first conforms
  or a piece leaves; no entry is allowed while it remains overstacked.
- Ordinary movement is a path of adjacent hexes, length at most the move
  allowance. Every entered hex must satisfy stacking at entry. Entering
  stop terrain ends the move. No terrain movement-point costs; no zone of
  control.
- Scenario immobility bars movement actions for matching side/type through
  a stated turn; firing is unaffected.
- If a unit enters a hex containing only enemy leader(s), each such leader
  is placed automatically with a nearest friendly unit (§10.3).
- Escape removes the unit from play from its exit hex. It is not an
  elimination, awards no VP, and triggers no ambush.

## 5. Line of sight and range

- LOS is the centre-to-centre segment between endpoint hexes.
- An intervening hex blocks LOS if its terrain blocks LOS or it contains a
  unit. Endpoint hexes do not block. Leaders and baggage do not block.
- If the segment follows a hex spine, LOS is blocked only if both hexes
  sharing that spine block.
- Range is hex distance. Adjacent hexes have LOS.

## 6. Morale

- Effective MP:
  `current MP + terrain morale bonus + highest applicable leader rating`.
  Morale checks are not defender reactions (§7.3): they remain for
  displacement, retreat/withdraw next to an enemy, and traits that name
  one.
- Leader rating applies only to same-nationality units, unless scenario
  data marks the leader foreign-exempt. Only the highest applicable rating
  in the hex counts.
- Roll D6 plus DRM. Fail iff modified roll > effective MP. Natural 6 always
  fails. Natural 1 has no automatic effect.
- EL morale DRM is -1.
- Terrain morale bonus uses the attacker/context hex for hill and
  entrenchment gating (§1).

## 7. Combat

### 7.1 Dice, threshold, hits

- One battle table. Data gives, per attacker type and kind (`FIRE1`,
  `FIRE2`, `FIRE3`, `CLOSE`, `CHARGE`), a
  threshold, base dice, and optional maximum dice. Missing cell = action
  not available.
- Defensive Fire uses `FIRE1`. Ambush uses `CLOSE`. Countercharge uses
  `CHARGE`.
- Dice count:
  `max(0, min(chart maximum if present, base dice + all dice deltas))`.
- Base dice deltas:
  - Reduced MP caps the chart dice at 2: any unit at MP 1, and INFANTRY
    at MP 1-2, before other dice deltas.
  - EL at R1, Defensive Fire or Close Combat: +1 die.
  - Trait, fortified-city, and target effects as stated.
- Each D10 hits iff `roll + net DRM >= threshold`, except natural 9 always
  hits and natural 0 always misses.
- Each hit reduces one target unit by 1 MP. Allocate hits sequentially to
  a currently highest-MP unit in the target hex. Ties are automatic and
  protect valuable units: the tied unit with the lowest
  `100*VP + quality rank + 2*MP` takes the hit (rank EL 60, CV 50, LI 45,
  AR 40, DR 35, SK 25, HU 20, GR 15), then the lowest unit id.
- At MP 0 a unit is eliminated, except EL and SK roll D6: 1-2 leaves the
  unit alive at MP 1 instead.
- Long-range floor: FIRE3 cannot reduce a unit below MP 1.
- Combat preview must expose chart cell, dice deltas, cap/floor, threshold,
  DRM terms, hit probability, expected hits, and hit distribution without
  mutating state. Reaction preview likewise exposes each defender's named
  DRMs and exact band probabilities from the pipeline that rolls it.

### 7.2 Terrain DRM

- FIRE2/FIRE3: `combat-out(attacker hex) + combat-in(target hex)`.
- FIRE1, Close Combat, Charge, Defensive Fire: combat-in of the defending
  side's hex only.
- For Defensive Fire, the defending side is the original attacker, except
  Defensive Fire from ENTRENCHMENT or FORT gives no combat-in benefit to
  the original attacker.
- Hill/entrenchment gating and ignore-entrenchment apply per §1.
- HORSEMEN charging a unit in CLEAR: +1 DRM, unless an SSR removes it.

### 7.3 Automatic defender reactions

Nobody chooses a reaction. The same table applies to human and AI
defenders, and every roll is logged with its die, named DRMs, total, band
and outcome. Reactions are rolled for fire, Close Combat and Charge only:
defensive fire and ambush dice never provoke one, and re-aimed fire (§7.4)
rolls no second reaction. All reactions in the target hex are rolled first,
in unit-id order, so a leader following one withdrawing unit cannot change
another unit's roll; withdrawals then resolve in the same order.

Who rolls:

- Fire: only SK, HU and DR. CV, formed infantry and AR are not driven off
  by fire alone and have no reaction.
- Close Combat and Charge: every defender, except that AR never rolls and
  an automatic-retreat trait (§13) gives way with no die.
- AR in Close Combat stands; AR against a Charge is shaken with no die.

A rolling defender rolls `R = D6 + DRM`:

| R | Band |
|---|---|
| 2 or less | give way |
| 3-4 | stand |
| 5 or more | firm |

DRMs, all cumulative and named in previews and the log:

- Weight: defender weight minus attacker weight, capped at +/-2.
  Weights: SK/HU 1, DR/GR/AR 2, LI/CV 3, EL 4.
- Doctrine: SK/HU/GR -1, DR 0, LI/EL/CV +1.
- Defender's terrain (the position itself, not the gated combat-DRM
  relation, except entrenchment): HILL +1; WOODS +2, or +3 in total for
  SK; TOWN +2; ENTRENCHMENT +2 only across its three works hexsides and
  not for a unit that ignores entrenchment; FORT +3; SWAMP, RIVER or
  BRIDGE -1; CLEAR -1 only for SK/HU against heavier horsemen.
- Charged by heavier troops: -1. Under fire: -1 for SK/HU/DR.
- Defender at MP 1: -1.
- Best applicable leader in the hex (same nationality, or foreign-exempt):
  rating 1-2 gives +1, rating 3-4 gives +2, rating 0 gives nothing.
- Scenario traits: each applicable `REACTION_DRM` effect (§13), including
  one limited to attacks by horsemen.

What the bands mean:

- Give way, SK/HU/DR/CV: withdraw one hex before combat (§10.2) if a legal
  destination exists. Trapped, the unit is shaken instead; no MP is lost
  for being trapped.
- Give way, GR/LI/EL: shaken. Formed infantry never withdraws before
  combat.
- Shaken in Close Combat or Charge: no defensive fire, and the unit
  retreats after the attacker's dice if it is still alive and still in the
  target hex. If defensive fire eliminates the attacker before those dice,
  shaken defenders stay. Shaken under fire simply stays in the hex.
- Stand and firm: defensive fire where eligible (Close Combat and Charge).
  Firm has no further effect except for horsemen against a Charge: the
  first firm horseman in unit-id order countercharges instead of defensive
  fire, rolling CHARGE dice simultaneously with the charger; any other
  stand/firm defender defensive-fires where eligible.
- Defensive-fire eligibility: the defender is alive and still in the target
  hex, has no no-fire trait, and has a FIRE1 chart cell. Defensive fire
  resolves in unit-id order before the attacker's dice.

### 7.4 Fire

1. Target must be enemy-occupied, in chart range, and in LOS.
2. Non-CANNONS must target a nearest eligible enemy hex; attacker breaks
   distance ties. CANNONS may target any eligible hex.
3. SK/HU/DR in the target hex react (§7.3). If anyone withdrew, the
   attacker re-aims at a currently legal target (the original hex included
   if it is still legal) or cancels with CAP spent; if no legal target
   exists the fire is cancelled. This is the active side's own pending
   decision, and the re-aimed fire provokes no second reaction.
4. Roll dice and allocate hits (§7.1).
5. If FIRE1 empties the target hex, a non-CANNON firer may advance into it
   if the advance itself is legal; staying places any lone leaders there
   automatically (§10.3).

### 7.5 Skirmish

- SK or HORSEMEN: move at most 1 hex and fire once, in either declared
  order, or only one of the two.
- Entering stop terrain does not cancel the fire step.
- Fire legality, nearest target, LOS, and reactions are evaluated when the
  fire step occurs. If a declared target becomes illegal after moving,
  attacker re-aims or cancels the fire step; CAP remains spent.
- Ambush and lone-leader placement resolve automatically during the move
  step. Fire-then-move offers no advance after the fire; move-then-fire
  follows §7.4 step 5.

## 8. Close Combat

- Target is an adjacent enemy-occupied hex, not a fortified-city hex.
  Attacker pays the §3 cost; CANNONS cannot declare it.
- Every defender reacts (§7.3); those that gave way and can withdraw do so
  before any dice. If the hex is vacated, the attacker advances and no
  combat dice are rolled.
- Otherwise: eligible stand/firm defenders defensive-fire in unit-id order;
  then, if the attacker is alive and defenders remain, the attacker rolls
  CLOSE dice; then surviving shaken defenders still in the hex retreat
  (§10.2).
- If the target hex is vacated, the attacker must advance, unless advance
  is barred by impassable terrain or stacking.

## 9. Charge

- Charger: HORSEMEN. At declaration it is adjacent to no enemy unit,
  has LOS to the target hex, and has a path of at most its charge
  range in entered hexes ending adjacent to the target.
- Charge ranges: CV 1; DR/HU 2.
- Path hexes must satisfy stacking. Stop terrain may not be traversed
  (the final adjacent hex may be stop terrain), subject to §1 overrides.
  Fortified-city hexes may not be targeted.
- The charger moves along the path; automatic ambush may trigger (§10.1).
  If the target has been vacated meanwhile, an adjacent charger advances.
- Every defender then reacts (§7.3) and withdrawals resolve. If defenders
  remain, eligible stand/firm defenders other than the countercharger
  defensive-fire; then the charger rolls CHARGE dice, simultaneously with
  a firm horseman's countercharge if there is one (both pools rolled before
  either side's hits are allocated); then surviving shaken defenders still
  in the hex retreat.
- If the target hex is vacated, the charger must advance, subject to the
  §8 limits.

## 10. Ambush, retreat, withdraw, displacement

### 10.1 Ambush

- Trigger: an enemy unit moves, skirmish-moves or charges into a hex
  adjacent to an eligible ambusher in WOODS, HILL, or SWAMP. A
  fortified-city hex cannot be ambushed into. Retreat, withdraw, advance,
  leader and baggage movement and escape trigger no ambush.
- Eligible: SK and HU, plus units covered by `ambush-achieved`. Once per
  ambusher per side turn. A qualified ambusher always attempts it: there is
  no decline, and the attempt consumes its allowance. After one attempt,
  another qualified ambusher adjacent to the same hex attempts in turn
  before the mover continues.
- Attempt: D6 1-2 = ambusher rolls CLOSE dice against the mover's hex;
  3-5 = no effect; 6 = ambusher loses 1 MP.
- No reaction roll, morale check or Defensive Fire for the mover: the
  ambush is the reaction. The mover continues its path and any charge or
  skirmish continuation if alive.
- Scenario `ambush-achieved` may make matching units eligible through a
  stated turn and their automatic attempts succeed with no D6. Qualifying
  terrain, adjacency and once-per-turn still apply.

### 10.2 Retreat and withdraw

Destinations are scored by the engine, never chosen by a player, for
withdrawal before combat, forced retreat and every displacement step.

- A legal destination is an adjacent hex strictly farther from the attacker
  hex than the unit's current hex, with no enemy units, satisfying stacking
  and impassable-terrain limits, subject to displacement below, and not
  already in the current chain.
- Score: terrain safety (FORT 120, ENTRENCHMENT 90, TOWN 80, WOODS 70 or
  100 for SK, HILL 60, CLEAR 0, BRIDGE -60, SWAMP -70, RIVER -80), plus
  20 per hex of distance from the attacker, minus enemy exposure (300 per
  enemy unit at distance 1, 60 at 2, 15 at 3); plus VP-hex value times 150
  (30 if a friendly unit already holds it), 100 times the VP of enemy
  baggage there, 40 per friendly unit in the hex, 25 per friendly unit
  next to it, 50 per friendly leader in it, minus 8 per hex to the nearest
  friendly leader; minus `600 + unit value` (§7.1) for displacing a
  friendly unit, or `10000 + unit value` if the displacement would destroy
  it. Highest score wins; exact ties go to the earliest hex label, then the
  lowest displaced unit id, a plain move first.
- No legal destination: a withdrawal does not happen and the unit is shaken
  (§7.3); a forced retreat loses 1 MP and the unit remains in place.
- If the destination is adjacent to any enemy unit, morale-check after
  moving; failure loses 1 MP. The move still occurs.
- Displacement: a destination that would violate stacking may instead
  displace one friendly unit there. That unit retreats recursively under
  the same rules and scoring. Only viable options exist: a displacement
  counts only if the displaced unit itself has a legal retreat, checked
  recursively, unless it is destroyed instead of retreating. A unit/hex
  already in the chain cannot repeat; maximum depth 16.
- Order per displacement step: the moving unit morale-checks, failure
  -1 MP and abort if eliminated; a retreat-destroyed displaced unit is
  eliminated, otherwise it morale-checks, failure -1 MP but still moves;
  the displaced unit retreats first; the moving unit enters; enemy-adjacency
  checks follow each move.
- A unit with a retreat-destroyed effect is eliminated instead of a forced
  retreat, and instead of retreating when displaced. It defensive-fires
  only where its reaction allows it (AR stands in Close Combat and is
  shaken by a Charge).

### 10.3 Leaders following and placement

- Leaders stacked with a withdrawing unit follow it automatically, if no
  friendly unit remains in the hex and they may cross into the destination.
  Displaced units do not take leaders with them.
- A leader left without a friendly unit is placed with a nearest friendly
  unit after the chain or combat completes. Distance ties are scored:
  terrain safety (§10.2, no SK woods bonus), plus 100 times VP-hex value,
  minus enemy exposure, plus the value (§7.1) of friendly units there in
  full for units the leader can benefit and a quarter otherwise; the
  earliest hex label breaks exact ties. With no friendly unit anywhere the
  leader stays put.

## 11. Leaders, storage, initiative, replacement

- Leader action: Move up to 4 hexes for 0 CAP, or Rally for §3 cost.
  Scenario data may cap a named leader's Move path length.
- Rally target: friendly non-CANNON unit below starting MP; leader and unit
  start and end the turn in the same hex; unit does not activate that turn;
  hex is adjacent to no enemy unit. Effect: +1 MP, at most once per unit
  per turn, not above starting MP.
- Leader casualty: if a leader is in a hex when combat dice are rolled
  against that hex and either any natural 5 is rolled or all units there
  are eliminated, roll D6 once per such leader. On 1, leader is eliminated.
- Eliminated leader: permanent base-CAP reduction +1 for its side and VP
  per §12. A surviving lone leader is placed per §4.
- Storage: at the end of its side's turn, if the AC is alive and neither
  moved, rallied, nor fought that turn (fought = in the attacking or target
  hex when combat dice were rolled), store CAP equal to the AC rating. The
  amount does not depend on unspent pool CAP, and a seize attempt neither
  reduces it nor counts as fighting.
- Seize initiative: an option on ending the second side's turn, never a
  separate phase and never an opponent decision. It is legal only when the
  other side held the initiative this game turn, a next game turn exists, at
  least 1 CAP remains in the current pool, the ending side's AC is alive,
  and that commander has attempts left. The attempt spends 1 of the
  remaining current CAP before any storage, so stored CAP never pays for it;
  then storage and the victory check resolve as usual. Both sides roll
  D6 + AC rating (a dead holder AC rates 0); the challenger must exceed the
  holder, a tie keeps the holder, and success changes the holder from the
  next game turn. Attempts per commander are limited to the AC rating, so
  a rating-0 commander cannot attempt one: 1 leftover CAP is often nearly
  free, and the CAP cost alone would allow fishing every turn.
- AC replacement: if no AC is alive, after the CAP roll and before
  activations, one candidate leader attempts D6 <= its Army Commander
  rating, or the side declines. Candidates are the leaders with the most
  units of their nationality (a foreign-exempt leader counts all of the
  side's units); the active side breaks ties. After a failed attempt, the
  side may pay 1 CAP for one further attempt that turn. Success makes that
  leader AC and resets the side's seize attempts, so a replacement has
  fresh attempts equal to its rating.

## 12. Victory and baggage

- Check victory after each side turn, not during an activation.
- Permanent VP: eliminated unit VP; eliminated leader 2 VP if rating 3-4,
  otherwise 1 VP; captured baggage VP.
- Conditional VP: scenario VP hexes score while occupied by a friendly unit.
  VP-hex groups score `floor(distinct occupied hexes of terrain / per) * vp`
  for the named side only.
- Total VP = permanent VP + currently held conditional VP.
- Victory conditions are scenario data, combined as all-of or any-of:
  VP at least N; eliminate all units of a side; eliminate named leader;
  named leader alive; hold hex; escaped at least N, optionally including a
  stated type.
- A failed leader-alive condition makes its all-of group unsatisfiable; it
  does not by itself end the game.
- At the turn limit, scenario timeout outcome applies: named side wins,
  both lose, draw, or named side wins only if a named leader is alive.
- Baggage move: exactly 1 adjacent hex, 2 CAP, once per turn. May not enter
  SWAMP or RIVER, enemy-occupied hexes, or violate §4 stacking. Baggage
  does not capture baggage.
- An enemy unit entering a baggage hex captures it: baggage is eliminated
  and the entering unit's side gains its VP permanently. Leaders do not
  capture baggage.

## 13. Scenario traits (SSR effects)

- Trait assignments are per side, optionally scoped by unit types,
  nationality data token and/or terrains. Inactive assignments have no
  effect. One catalogue holds era traits (pikes, matchlocks, rigid
  artillery, volley fire) and doctrine/quality traits alike; a scenario
  simply assigns what its armies and period call for. Irregulars of any
  stripe are SK/GR plus traits, not a dedicated unit type.
- Effects are modifier-pipeline entries. Dice deltas, DRM, cost changes,
  prohibitions, and retreat effects accumulate unless a cap/floor in §7.1
  applies.
- Effect codes: dice deltas and DRM for the attacker, a dice delta for
  attacks on a held hex, no clear-charge bonus, no fire, no Close
  Combat/Charge into named terrain, a replacement Move cost, retreat
  destroys, `REACTION_DRM` (a defender reaction DRM, optionally only
  against horsemen), automatic retreat from infantry Close Combat, and a
  morale check to charge. An unknown or removed trait or effect code fails
  by name rather than being guessed around.
- The catalogue has 15 trait definitions (`data/charts/ssr.txt`):
  - `BAYONET_DOCTRINE`: INFANTRY +1 CLOSE die.
  - `FORTIFIED_CITY`: attacks into held TOWN/FORT use -2 dice; Close
    Combat/Charge may not target those hexes.
  - `INFANTRY_WITH_PIKES`: INFANTRY -1 DRM on FIRE1/FIRE2/Defensive Fire;
    no clear-charge bonus against them; +2 reaction DRM against horsemen.
  - `INFERIOR_ARTILLERY`: AR -1 die on fire and Defensive Fire.
  - `INFERIOR_HORSEMEN`: HORSEMEN -1 die in all combat.
  - `INFERIOR_INFANTRY`: INFANTRY -1 die on fire, Defensive Fire, Close.
  - `MATCHLOCK_INFANTRY`: INFANTRY -1 die on FIRE1/FIRE2/Close/
    Defensive Fire.
  - `RIGID_ARTILLERY`: AR Move costs 2 CAP; forced retreat destroys AR.
  - `SUPERIOR_CHARGING_CAVALRY`: CV cannot fire or Defensive Fire;
    +1 CLOSE/CHARGE die.
  - `SUPERIOR_HORSEMEN`: HORSEMEN +1 die in all combat.
  - `VOLLEY_FIRE`: INFANTRY at MP >= 3 gets +1 FIRE1/Defensive Fire die.
  - `ELUSIVE_HORSEMEN` / `VERY_ELUSIVE_HORSEMEN`: HORSEMEN reaction
    DRM -1 / -2, so they give way rather than stand.
  - `ELUSIVE_LIGHT_HORSE`: HU reaction DRM -2; HU gives way with no die
    when targeted by Infantry Close Combat.
  - `UNWIELDY_CAVALRY`: CV morale-checks when charging; failure inflicts
    1 hit.

  New traits are added as a scenario needs them, as data where an existing
  effect code covers them.

## 14. Saves

- A save is the scenario, seed, side controls and command list, replayed
  through the engine on load; dice are deterministic from the seed. The
  current format is `format 2`, and an end of turn records whether it
  included a seize attempt. Earlier saves are refused by name: they replay
  opponent reaction decisions and round-start seize commands that no longer
  exist.

Formation/facing are not implemented.
