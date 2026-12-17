# Poltava 1709 — first attempt, notes for editing

Clean-room scenario from public historical sources (design brief,
2026-12-15); no published game scenario was consulted. This is a first
attempt for Simon to adjust in the scenario editor, not a balanced
scenario. `provisional false` only because the test suite requires shipped
scenarios to validate clean; every number below is provisional in intent.

## Choices made (all adjustable in the editor)

- No town; the game starts with the morning advance on the redoubts.
- Ten historical works compressed to six entrenchment hexes (E5, G5, I5,
  G6, G7, I6) with passable gaps. Only three garrison units, so E5, G6 and
  I6 start empty; the forward work G7 has the weaker garrison (GR MP2).
  Redoubt GR are immobile all game. Facing 4 in the west/centre, 5 in the
  east, so the southern hexsides are protected either way.
- Camp G2/H2/I2/H3 as entrenchments, no FORT. VP hexes H2 (2), G2, I2, G5.
- Sweden 16 units, infantry mostly MP3 (the starved army), no artillery
  unit for the four light guns. Russia 20 units; Russian counters are much
  larger bodies than Swedish ones.
- Rehnskiold is army commander; Charles XII is a rating-3 subordinate with
  `leader-move-limit 1`.
- Sweden base CAP 5; Russia 2, rising to 4 on turn 4 and 6 on turn 8.
  16 turns.
- Sweden wins by holding H2 with at least 4 VP, or 9 VP outright. Russia
  wins at 11 VP or timeout. The brief's 8 VP was corrected before shipping:
  Russia starts holding 5 VP of hexes, so 8 meant only 3 VP of eliminations
  and Russia won 40/40 by mean turn 5.2.
- Traits: Swedish pikes and BAYONET_DOCTRINE, Russian rigid artillery and
  elusive light horse. AI hints bias Sweden toward the camp and away from
  G7; biases only.

## Measurements (Normal vs Normal, seeds 70000+)

- Shipped version, n=40: Sweden 1, Russia 39, mean end turn 10.7, mean VP
  4.69–11.34. Swedish units got through the redoubt line (row 4 or beyond)
  in 40/40 but never held the camp centre H2 in any game; 7.4 Swedish
  attacks on redoubt hexes per game. The one Swedish win was on VP, not the
  camp. In plain terms: the AI coup does not work yet. A human may do
  better, but do not read this as balanced.
- Variants, n=20, same seeds, none adopted: shock -1 CAP for infantry close
  combat alone (replacing the extra die) Sweden 0/20, VP 4.13–11.78; shock
  -1 CAP plus the extra die 0/20, VP 4.93–11.75, games lasting to turn 12.1;
  Russian VOLLEY_FIRE 0/20, VP 4.63–11.65; Russian superior artillery
  (+1 die FIRE2) 0/20, VP 4.68–11.30. The Russian traits change little
  because Sweden is already losing; shock with the die is the only variant
  that visibly helped Swedish VP and survival.

## Tuning levers, in likely order

1. Swedish start distance (rows 8–9 now) and/or Swedish base CAP.
2. Russian CAP steps later (turns 5 and 9?) or a weaker camp stack
   (guards plus camp artillery in H2 is very hard).
3. Fewer camp infantry, or camp infantry at MP3.
4. Adopt shock -1 CAP plus die as a named trait if the tempo is wanted.
5. Lower the outright Swedish VP threshold if mauling Russia outside the
   camp should be a real path.

Uncertainties: redoubt geometry (T versus V) is reconstruction, garrison
and camp strengths are ranges in the sources, and unit composition is a
design compression. Named units are used where well attested; division
labels are groupings, not exact orders of battle.

## Redux measurements (2026-12-16)

Simon's redux map and forces were kept as designed. Three AI defects were
found first: the editor's "Sweden" did not match the hints file's "SWEDEN"
(case-sensitive lookup, so the historical plan was silently off, and its
phase 2 still named the old map's H2); a standalone OR hold-hex got no
distance gradient, only a victory-all conjunct did; and distance gradients
were capped at 9 activations while the camp is 10-12 from the Swedish
infantry, so the first marches scored nothing. Hints now march past the
redoubts toward H6, then K4 with a turn-15 deadline and loss budgets.

Normal mirror, camp hexes K4/L3/L4/L5/M3/M5. Baseline n=40 (seeds 81000+):
Sweden 0, both lose 32, Russia 8, camp attacks in 0 games. Hard baseline
n=20: 0/17/3, camp attacks 0. Hints alone: camp attacks 5/40. Generic AI
fixes plus hints: camp attacks 18/40, but Sweden 3, both 13, Russia 24 at
the original 7/10 VP thresholds. The only scenario change is therefore the
thresholds, Sweden 6 VP and Russia 11 VP (K4 alone still wins): screening
n=40 Sweden 15, both 14, Russia 11, camp attacks 20/40; held-out n=60
(seeds 83000+) Sweden 24, both 21, Russia 15, Swedish share 0.575
[0.449, 0.692], camp attacks 25/60, first camp attack mean turn 12.6,
infantry marches 31.6/game. K4 itself was rarely taken (0/60 held-out);
most Swedish wins are VP wins in games where the camp is threatened late.
Hard remains Russian-leaning in a small control (n=12: Sweden 1, both 3,
Russia 8, camp attacks 4/12), so the balance claim is for Normal mirror,
not every tier or a human.

## Russian counterstroke (2026-12-16)

Simon observed in AI-vs-AI that the Russians also stayed in the camp too
much. He was right about the camp, not the whole army: Normal mirror n=40
(seeds 85000+) the dragoons and redoubts fought (51.6 Russian attacks and
12.1 close/charge commands per game), but of the 8 camp-start units only
0.43 per game ever voluntarily left, in 13/40 games, first exit mean turn
13.2; 6.68 camp units per game never moved, artillery never left, CAP left
at Russian turn end 1.66. Baseline on those seeds: Sweden 10, both 19,
Russia 11, Swedish camp attacks 23/40.

Cause: Russia is MUTUAL (attacker-like, 11 VP, both lose on timeout) and
had no phases, only camp key hexes. Worse, the evaluator paid the full
entrenchment bonus if any enemy lay across the protected hexsides, at any
distance, on top of the key-hex bonus: leaving the works lost more than a
march toward the main effort repaid. Hints alone (counterstroke from turn
8 toward H6) only reached 0.73 exits/game; stronger aggression reached
0.68 and made Sweden 0.700. The generic fix pays full entrenchment cover
only against an enemy within 3 hexes. With the counterstroke phase
(deadline, 4 VP loss budget, camp fallback; biases only): screening n=40
Sweden 17, both 8, Russia 15, share 0.525, 4.38 camp infantry out per
game in 40/40, first exit turn 7.3, camp-unit attacks outside 4.08/game,
artillery stays. Held-out n=60 (seeds 86000+): Sweden 28, both 11, Russia
21, share 0.558 [0.433, 0.677], exits 4.30/game in 59/60, first exit 7.4,
CAP left 0.67, garrison at end 3.72.

Trade-off, plainly: Swedish attacks on camp hexes fall to 3/60 held-out,
because the Russian infantry meets them in front of the camp instead of
waiting in it; K4 was entered in 2/60. A later sortie (turn 12) was
measured and rejected: both lose in 34/40. Hard n=12 is Swedish-leaning
(7/3/2, exits 4.08/game). Kalisz has no entrenchment, so the generic term
cannot affect it (17-7 on the screening seeds). No scenario data changed.

## West side shifted one column east (2026-12-17)

At Simon's request the whole left/west side of the board moved one
column east (same row, the east neighbour), internal geometry
preserved: the Swedish main body with leaders and overstack hexes,
the five redoubts (C4/D6/D7/E5/F6 to D4/E6/E7/F5/G6, facing 4 kept)
with their GR/AR garrisons, the five dragoons behind/between them
(D3/D4/E4/F5/G5 to E3/E4/F4/G5/H5), and the north-west woods/swamp
cluster with the Russian HU (C1 to D1). The camp (K4/L3/L4/L5/M3/M5),
the southern/eastern forest belt, the town and the river did not
move, and neither did Valacker at K9: L9 is impassable river, and it
belongs to the right side anyway. No destination collisions: G6 is
clear ground just north of the G7/H7 woods, F9 is clear west of the
G9 woods, D3 woods ends empty. Vacated hexes are clear. Swedish
infantry is now 9-11 hexes from K4, was 10-12. Hints: avoid-hexes
and the VP fallback follow the redoubts (fallback G6), the Swedish
phase-1 waypoint shifted with the line (H6 to I6, two hexes clear of
G6), the Russian counterstroke keeps H6 because the camp did not
move. Thresholds (6/11), CAP, forces and AI code unchanged.

Normal mirror, same seeds 87000+, n=60 each, camp attacks as before
(Swedish attack commands targeting K4/L3/L4/L5/M3/M5), share =
(Sweden + half of both-lose) / n. Before: Sweden 29, both 10, Russia
21, share 0.567 [0.441, 0.684], VP 5.31-8.45, camp attacks in 1/60
(first turn 15), K4 entered 0/60. After: Sweden 28, both 17, Russia
15, share 0.608 [0.482, 0.722], VP 5.15-8.02, camp attacks in 1/60
(first turn 11), K4 entered 0/60. Plainly: the shift did not make
the AI storm the camp; the Russian counterstroke still meets Sweden
in front of it (4.08 camp units out per game, was 4.43), both-lose
rose, and the Swedish share moved up within wide intervals. Swedish
units ever in columns A-C, rows 1-5 (round the north-west end) fell
from 0.63/game in 30/60 to 0.22/game in 11/60: the AI uses the extra
western room less, not more, because everything it marches toward
also moved east. A human may use the flank differently; no tuning
was done to hide this.

## 18 turns, Swedish base CAP 6, bypassing the redoubts (2026-12-17)

Simon's correction first: the G6 GR is 0 VP like every other redoubt
garrison (his mistake, he said); the shift measurement above had 1 VP
there. VP arithmetic then: VP is eliminations only, no hex VP in this
scenario. West of the camp Russia offers 5.5 VP in total -- five
dragoons at 1, the HU at 0.5, five GR and two AR in the redoubts at 0.
The camp offers 9 (EL 2, five LI, two AR) plus leaders 4. So the
existing Swedish threshold of 6 already cannot be reached by breaking
through alone: at least 0.5 VP must come from camp units or leaders,
in practice a whole camp unit, and in every measured Swedish win camp
VP killed was above zero. Raising it to 7 or 8 was measured and mostly
converted Swedish wins into both-lose, so 6 stays.

Diagnosis that mattered more than the clock: the AI was not bypassing
the 0-VP redoubts. Corrected 16-turn baseline, Normal mirror n=30
seeds 87000+: 16.0 of 36.4 Swedish attack commands per game targeted
the five redoubt hexes, 27.0 CAP per game. Avoid-hexes priced only
occupying a hex, never attacking it; the material term barely values
a 0-VP unit, but reducing exact threat and enemy position terms still
paid more than a march at a CAP shadow price around 0.05. Generic fix,
reported separately: Plan.avoidAttackPenalty (2.0, a strong bias, not
a wall) in both tacticians, avoid-hexes in all Swedish phases, and the
VP fallback no longer points at G6 redoubt but K4. Penalties 0.35 and
0.85 were measured first and were too weak. Kalisz has no hints file
and no avoid hexes, so the term cannot fire there (control n=12,
6-6). Some redoubt-hex attacks remain; the probe counts hexes, and
valuable Russian units also move through them.

Screening, same seeds, n=30, Sweden/both/Russia, camp-attack games,
redoubt attacks/game: corrected 16/5/6 VP 7/13/10, share 0.450,
camp 1, redoubts 16.0. 18 turns alone 7/7/16, 0.350 -- the extra
turns mostly gave Russia time to reach 11 (Russian win turn 16.1).
18+CAP 6: 6/6/18, 0.300. 18+CAP 6+7 VP: 3/10/17. 8 VP: 0/16/14.
With the bypass fix: 16 turns 0/29/1; 18/CAP 5 3/24/3, 0.500, camp 1;
18/CAP 6 penalty 0.35 5/20/5, 0.500, camp 5, redoubts 9.2; penalty
2.0 4/23/3, 0.517, camp 4, redoubts 5.6, 11.0 CAP, infantry marches
32.5/game, 6.9 units past the line, 5.5 of them without attacking a
redoubt. Russian threshold and CAP schedule unchanged: after the
bypass fix Russia no longer collects free wins on time.

Chosen: 18 turns, Swedish base CAP 6, thresholds 6/11, deadlines
Swedish phase 2 turn 17, Russian counterstroke 18. Held-out Normal
n=60, fresh seeds 88000+: Sweden 8, both 43, Russia 9, share 0.492
[0.370, 0.615], VP 3.80-7.90, camp attacks in 5/60 (first mean turn
15.4), K4 entered 0/60, redoubt attacks 6.8/game and 13.8 CAP,
6.4 units past the line, 5.0 without attacking a redoubt, infantry
marches 28.9/game, 0.18 Swedish units never move, 4.01 CAP left at
Swedish turn end (orders are not the binding constraint; acted units
and threat are). Plainly: share is near even but mostly by both-lose,
the counterstroke still meets Sweden in front of the camp (3.72 camp
units out per game), camp-area games only 7/60, and K4 is still never
entered. That may be the right battle -- the historical one was lost
in front of the camp -- but it is not a storming scenario yet.

## Swedish MP, unit strength (2026-12-17)

Simon's test: strengthen Sweden to 4 MP and see whether both-lose
falls. Normal mirror, same seeds 88000+, n=60 each, thresholds 6/11
unless stated, map/Russian forces/CAP/time unchanged.
Baseline (EL 4/3, LI 3, CV 3, DR/HU 2): Sweden 8, both 43, Russia 9,
share 0.492 [0.370, 0.615], VP 3.80-7.90, camp attacks 5/60, K4 0,
redoubt attacks 6.83/game, 6.37 units past the line.
Literally all Swedish units 4 MP: 38/16/6, share 0.767
[0.646, 0.856], VP 5.41-5.98, camp attacks 15/60, K4 entered and held
at end 7/60, redoubts 4.57/game, 7.88 past the line, Swedish win turn
16.2, Russian 17.0. Both-lose falls sharply, but mostly by making
Sweden much too strong; the DR/HU jump from 2 to 4 is a large part of it.
Infantry only 4 (EL/LI): 10/34/16, share 0.450, camp 10/60, K4 0.
Infantry+CV 4, DR/HU 2: 8/51/1, share 0.558 -- worse both-lose, tougher
CV seems to suppress Russian scoring without converting Swedish wins.
All 4 with Swedish threshold 7 (separate threshold variant): 18/34/8,
share 0.583 [0.457, 0.699], camp attacks 24/60, K4 3/60.
Chosen locally: EL/LI 4, CV 3 unchanged, DR/HU 3. Same seeds:
13/27/20, share 0.442 [0.323, 0.567], VP 3.93-8.72, camp attacks
12/60 (first mean turn 14.2), K4 4/60 and held at end 4, redoubt
attacks 3.90/game, 7.42 units past the line (6.17 without attacking a
redoubt), end turn 16.9, Swedish win turn 16.2, Russian 15.9.
Held-out fresh seeds 89000+, n=60: 14/24/22, share 0.433
[0.316, 0.559], VP 4.17-8.53, camp attacks 16/60 (first mean 13.0),
K4 4/60 held at end, camp-area games 26/60, redoubts 4.18/game, 7.65
past the line. Plainly: both-lose roughly halves (43/60 baseline to
27 and 24/60), and the new decisive games go to both sides, somewhat
more to Russia; share leans Russian but the interval includes even.
Tougher Swedish units survive into the fight and the camp area far more often, but
storming K4 is still uncommon (4/60), and many Swedish wins still come
from killing camp units in front of the works.
