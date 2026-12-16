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
