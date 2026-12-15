# Rules specification

Technical statement of the rules implemented by the engine. No narrative,
examples, or scenario content. Numeric tables are data under `data/charts/`;
scenario setups and victory parameters are data under `data/scenarios/`.
Data syntax: `docs/DATA_FORMAT.md`.

## 0. Terms and state

- Two sides. Each side has a name, one or more nationalities, a base CAP
  value, and exactly one Army Commander (AC) at setup.
- `MP`: unit strength. `VP`: victory points. `CAP`: activation currency.
  `DRM`: modifier added to a die roll. `SSR`: scenario-scoped modifier set.
  `R1/R2/R3`: hex distance 1/2/3.
- Dice: D6 = 1..6. D10 = 0..9.
- State: turn number, phase (`SEIZE_INITIATIVE | ACTIVATION | GAME_OVER`),
  turn order, active side, available CAP, stored CAP per side, permanent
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
| INFANTRY | LI, EL | 1 |
| LIGHT_FOOTMEN | HL, MI, IR, SK, NT | HL/MI/IR 1; SK/NT 2 |
| HORSEMEN | DR, CV, HU | DR/CV 3; HU 4 |
| CANNONS | AR, SA | AR 1; SA 0 |

- Default starting MP/VP: LI 4/1, EL 4/2, CV 3/1, HL/SK/NT/DR/AR 2/1,
  MI/IR/HU 2/0.5. SA default MP/VP are not defined; scenario data must
  state them.
- Scenario MP is also the unit's maximum MP.
- Leaders move 4. Leaders are not units: no MP, no stacking slot, no LOS
  block, no movement block.

## 3. Turn sequence and CAP

1. Optional seize-initiative attempt by the side scheduled second (§11).
2. First side turn. Victory check.
3. Second side turn. Victory check.
4. Turn number increments; repeat until victory or turn limit.

- Turn CAP pool:
  `max(0, scheduled base CAP - permanent reductions) + stored CAP + f(D6)`,
  where `f(1)=1`, `f(2..4)=2`, `f(5..6)=3`. Stored CAP is consumed in full.
- Scenario data may change scheduled base CAP from a stated turn.
  Permanent reductions still subtract from the scheduled value.
- Activations are sequential, in any order, while CAP permits. A unit,
  leader, or baggage may activate at most once in its side's turn.
  Reactions do not consume the reacting piece's activation.
- Acted flags reset at the start of the owning side's turn. Ambush use is
  tracked separately per unit and turn.
- Ending a turn with unspent CAP is legal. Unspent pool CAP is lost except
  AC storage (§11).
- CAP reduction: once per turn, one unit that starts the turn in the AC hex
  may reduce the cost of its next CAP-costing action by 1, if the pool is
  at least 1 before payment. Minimum paid cost is 0.

| Action | CAP | Eligible |
|---|---:|---|
| Move | 1 | unit with move > 0 |
| Fire | 1 | unit with a chart cell at the range |
| Skirmish | 2 | SK, IR, HL, HORSEMEN |
| Charge | 2 | HL, HORSEMEN |
| Close Combat | 2 | SK, IR, NT, HL, HORSEMEN |
| Close Combat | 3 | MI, LI, EL |
| Rally | 1; 0 if charismatic | leader |
| Leader Move | 0 | leader |
| Baggage Move | 2 | baggage |
| Escape | 1 | unit on its side's exit hex, move > 0 |
| Ambush | 0 | reaction only, §10 |
| Highland Move | 4 | optional rule only, §14 |

- CANNONS cannot Close Combat or Charge. NT and MI cannot Skirmish.
- SSR and optional rules may replace a listed cost.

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
  moves to a nearest hex containing a friendly unit; owner breaks ties.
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
  `current MP + terrain morale bonus + highest applicable leader rating`,
  unless a reaction substitutes a stated MP value.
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

- Scenario selects chart `SMALL | BATTLES | GRAND`. Chart data gives, per
  attacker type and kind (`FIRE1`, `FIRE2`, `FIRE3`, `CLOSE`, `CHARGE`), a
  threshold, base dice, and optional maximum dice. Missing cell = action
  not available.
- Defensive Fire uses `FIRE1`. Ambush uses `CLOSE`. Countercharge uses
  `CHARGE`.
- Dice count:
  `max(0, min(chart maximum if present, base dice + all dice deltas))`.
- Base dice deltas:
  - MP 1: -1 die. INFANTRY at MP 1-2: -1 die. HL exempt.
  - EL at R1 or Close Combat: +1 die.
  - SSR, optional-rule, fortified-city, and target effects as stated.
- Each D10 hits iff `roll + net DRM >= threshold`, except natural 9 always
  hits and natural 0 always misses.
- Each hit reduces one target unit by 1 MP. Allocate hits sequentially to
  a currently highest-MP unit in the target hex; owner breaks ties.
- At MP 0 a unit is eliminated, except EL and SK roll D6: 1-2 leaves the
  unit alive at MP 1 instead.
- Long-range floor: FIRE3, or FIRE2 on GRAND, cannot reduce a unit below
  MP 1.
- Combat preview must expose chart cell, dice deltas, cap/floor, threshold,
  DRM terms, hit probability, expected hits, and hit distribution without
  mutating state.

### 7.2 Terrain DRM

- FIRE2/FIRE3: `combat-out(attacker hex) + combat-in(target hex)`.
- FIRE1, Close Combat, Charge, Defensive Fire: combat-in of the defending
  side's hex only.
- For Defensive Fire, the defending side is the original attacker, except
  Defensive Fire from ENTRENCHMENT or FORT gives no combat-in benefit to
  the original attacker.
- Hill/entrenchment gating and ignore-entrenchment apply per §1.
- HORSEMEN charging a unit in CLEAR: +1 DRM, unless an SSR removes it.

### 7.3 Fire

1. Target must be enemy-occupied, in chart range, and in LOS.
2. Non-CANNONS must target a nearest eligible enemy hex; attacker breaks
   distance ties. CANNONS may target any eligible hex.
3. DR/HU in the target hex may attempt withdraw (§10) before dice.
   If it leaves, attacker may fire at it if still eligible, or select
   another eligible target, or cancel with CAP spent. No second withdraw
   against the same Fire action.
4. Roll dice and allocate hits (§7.1).
5. If FIRE1 empties the target hex, a non-CANNON firer may advance into it.

### 7.4 Skirmish

- Move exactly 1 hex and fire once, in either declared order.
- Entering stop terrain does not cancel the fire step.
- Fire legality, nearest target, LOS, and withdraw are evaluated when the
  fire step occurs. If a declared target becomes illegal after moving,
  attacker re-aims or cancels the fire step; CAP remains spent.
- Ambush and lone-leader placement resolve during the move step.

## 8. Close Combat

- Target is an adjacent enemy-occupied hex. Attacker pays §3 cost.
- Withdraw-eligible defenders (LIGHT_FOOTMEN/HORSEMEN against INFANTRY)
  choose withdraw or stand before morale checks.
  - Withdraw uses §10. DR/HU use effective MP 4 for the check.
  - Success: defender moves; if the hex is vacated, attacker advances and
    the action ends.
  - Failure: no Defensive Fire; defender retreats after attacker dice if
    alive.
- Standing sequence:
  1. Each defender morale-checks. Exception: INFANTRY stacked with CANNON:
     infantry checks first; pass makes the cannon pass; fail makes the
     cannon check separately.
  2. Each defender that passed may Defensive Fire at the attacker.
     HL that passed also rolls CLOSE dice simultaneously with the attacker.
  3. Attacker rolls CLOSE dice.
  4. Each surviving defender that failed morale retreats (§10).
  5. If the target hex is vacated, attacker must advance, unless advance
     is barred by impassable terrain or stacking.
- Simultaneous dice are rolled before hit allocation from either side.

## 9. Charge

- Charger: HL or HORSEMEN. At declaration it is adjacent to no enemy unit,
  has LOS to the target hex, and has a path of at most its chart charge
  range in entered hexes ending adjacent to the target.
- Charge ranges: HL/CV 1 on BATTLES/GRAND, 2 on SMALL; DR/HU 2 on
  BATTLES/GRAND, 3 on SMALL.
- Path hexes must satisfy stacking. Stop terrain may not be traversed,
  subject to §1 overrides. Fortified-city hexes may not be targeted.
- Charger moves along the path; ambush may trigger (§10). Then reactions:
  - INFANTRY: morale; Defensive Fire if pass; retreat if fail and alive.
  - HL: stand or withdraw. Standing HL: Defensive Fire if morale passes,
    plus simultaneous dice hitting on modified roll >= 7. Withdraw uses
    effective MP 4.
  - Other LIGHT_FOOTMEN and CANNONS: automatic morale failure, no
    Defensive Fire, retreat if alive after charger dice.
  - HORSEMEN: choose withdraw or countercharge, then morale-check.
    DR/HU withdraw uses effective MP 4 and DRM -1/-2 respectively; exact
    equality between modified roll and effective MP inflicts 1 hit before
    a successful DR/HU withdraw. Successful countercharge rolls CHARGE
    dice simultaneously with the charger. Failure: retreat if alive.
- Two defenders: morale/reaction choices first, Defensive Fire next,
  withdraw movement next, simultaneous dice next, retreats last.
- If the target hex is vacated, charger must advance, subject to §8 limits.

## 10. Ambush, retreat, withdraw, displacement

### 10.1 Ambush

- Trigger: enemy unit moves or charges into a hex adjacent to an eligible
  ambusher in WOODS, HILL, or SWAMP.
- Eligible: LIGHT_FOOTMEN except MI, and HU. Once per unit per turn;
  owner may decline. Only an attempt consumes the allowance.
- Attempt: D6 1-2 = ambusher rolls CLOSE dice against the mover;
  3-5 = no effect; 6 = ambusher loses 1 MP.
- No morale check or Defensive Fire for the mover. Mover continues if alive.
- Scenario `ambush-achieved` may make matching units eligible through a
  stated turn and their attempts automatic successes with no D6.

### 10.2 Retreat and withdraw

- Move 1 hex to a destination that increases distance from the attacker
  hex if such a legal destination exists; otherwise a legal destination
  that does not decrease distance.
- Destination may not contain enemy units. Stacking and impassable-terrain
  limits apply, subject to displacement below.
- If destination is adjacent to any enemy unit, morale-check after moving;
  failure loses 1 MP. The move still occurs.
- If no legal destination exists, lose 1 MP and remain in place if alive.
- Displacement: a destination that would violate stacking may instead
  displace one friendly unit there. That unit retreats recursively under
  the same rules. Only chains that can complete are offered. A unit/hex
  already in the chain cannot repeat; maximum depth 16.
- Order per displacement step: choose destination; moving unit morale
  check for the displacement, failure -1 MP and abort if eliminated;
  displaced unit check, failure -1 MP but still moves; displaced unit
  retreats; moving unit enters; enemy-adjacency checks after each move.
- A unit with a retreat-destroyed effect is eliminated instead of
  retreating; it still Defensive Fires where §8/§9 allows.
- Leaders stacked with a withdrawing unit may each move with it at no cost
  or remain. Leaders left without friendly units are placed per §4 after
  the chain completes.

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
- Storage: if the AC neither moves, rallies, nor remains in a hex where its
  side attacks or is attacked during its side's turn, store CAP equal to AC
  rating at end of turn.
- Seize initiative: before the scheduled first side's CAP roll, the other
  side may spend 1 stored CAP. Both roll D6 + AC rating. Higher total acts
  first that game turn; tie keeps scheduled order. Attempts per AC are
  limited to AC rating. Spent CAP is lost either way.
- AC replacement: if no AC is alive, after the CAP roll and before
  activations, one candidate leader attempts D6 <= rating. Candidate is a
  leader with the most same-nationality units; owner breaks ties. After a
  failed attempt, the side may pay 1 CAP for one further attempt that turn.
  Success makes that leader AC. A replacement AC has fresh seize attempts
  equal to its rating.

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

## 13. SSR effects

- SSR assignments are per side, optionally scoped by unit types and/or
  terrains. Inactive assignments have no effect.
- Effects are modifier-pipeline entries. Dice deltas, DRM, cost changes,
  prohibitions, and retreat effects accumulate unless a cap/floor in §7.1
  applies.
- Implemented SSR definitions (`data/charts/ssr.txt`):
  - `BAYONET_DOCTRINE`: INFANTRY +1 CLOSE die.
  - `FORTIFIED_CITY`: attacks into held TOWN/FORT use -2 dice; Close
    Combat/Charge may not target those hexes.
  - `INFANTRY_WITH_PIKES`: INFANTRY -1 DRM on FIRE1/FIRE2/Defensive Fire;
    no clear-charge bonus against them; flank-die effect is inert because
    no flank die is implemented.
  - `INFERIOR_ARTILLERY`: AR -1 die on fire and Defensive Fire.
  - `INFERIOR_HORSEMEN`: HORSEMEN -1 die in all combat.
  - `INFERIOR_INFANTRY`: INFANTRY -1 die on fire, Defensive Fire, Close.
  - `MATCHLOCK_INFANTRY`: INFANTRY/MI -1 die on FIRE1/FIRE2/Close/
    Defensive Fire.
  - `RIGID_ARTILLERY`: AR Move costs 2 CAP; forced retreat destroys AR.
  - `ROUGH_TERRAIN_MASTERY`: +1 fire/Defensive Fire die from WOODS, SWAMP,
    or TOWN, subject to assignment terrain scope.
  - `SUPERIOR_CHARGING_CAVALRY`: CV cannot fire or Defensive Fire;
    +1 CLOSE/CHARGE die.
  - `SUPERIOR_HORSEMEN`: HORSEMEN +1 die in all combat.
  - `VOLLEY_FIRE`: INFANTRY at MP >= 3 gets +1 FIRE1/Defensive Fire die.

## 14. Optional rules

Four independent toggles, all default off, stored per game:
`nationality`, `combat-r1`, `randomized-r1`, `retreat-r1`.
`randomized-r1` implies `combat-r1`. Formation/facing and all other
optional rules are not implemented.

### 14.1 Nationality rules

Applied by unit nationality. Scenario `optional-exception` removes a named
rule for a nationality in that scenario.

- Austria: HORSEMEN withdraw DRM -1.
- Bavaria, Britain, Spain: INFANTRY +1 CLOSE die.
- Britain, Russia: LI that would be eliminated rolls D6; on 1, remains at
  MP 1.
- France, scenario date >= 1693-10-04: INFANTRY +1 CLOSE die and Close
  Combat cost 2. Before that date: French INFANTRY Close Combat cost 3.
- France: HORSEMEN charging French INFANTRY roll 1 fewer die. Column-only
  part is inert.
- Jacobite: leader stacked with HL adds +2 to HL effective MP.
  Highland Move costs 4 CAP; each HL may move 1 hex. Volley Fire bonus
  does not apply against HL.
- Russia: HU withdraw DRM -2 and automatically retreats from INFANTRY
  Close Combat. DR uses LI chart row for FIRE1/FIRE2 and Defensive Fire.
- Spain: charging CV morale-checks; failure inflicts 1 hit. Column-only
  part is inert.
- Sweden: +1 CLOSE/CHARGE die; Close Combat cost 2.
- Turkey: HORSEMEN withdraw DRM -2. +1 CLOSE/CHARGE die; each opponent
  morale pass induced by that Close Combat/Charge inflicts 1 automatic hit
  on the opponent.

### 14.2 Range-1 fire rules

- Combat at R1: INFANTRY, LIGHT_FOOTMEN, or HORSEMEN firing at R1 may
  receive return fire from both units in the target hex. CANNON defenders
  may return fire; a CANNON attacker receives none.
- Inactive side chooses firing order. If the first side inflicts at least
  2 hits, return fire is suppressed. Otherwise the second side fires with
  +1 DRM.
- NT/SK in SWAMP, WOODS, HILL, or TOWN firing at R1 receive no return fire
  unless the target contains NT, SK, or HU.
- Applies to Fire and Skirmish fire at R1. Does not apply to Defensive
  Fire in Close Combat/Charge. Facing-dependent clauses are inert.
- Randomized order: each side rolls D6 plus nationality modifier; higher
  total fires first; tie = inactive side first. Modifiers: +1 Britain,
  Netherlands, Prussia; 0 Austria, Denmark, France, Savoy, Saxony and
  unlisted nationalities; -1 Bavaria, Germany, Jacobite, Poland, Spain,
  Sweden; -2 Portugal, Rebel, Russia, Turkey. Multiple nationalities in
  the target hex sum.
- Retreat in R1 fire: a firer rolling any natural 0 at R1 retreats 1 hex
  under §10.2. With Combat at R1, second-side fire resolves before that
  retreat. If both sides roll natural 0, only the first firer retreats.
