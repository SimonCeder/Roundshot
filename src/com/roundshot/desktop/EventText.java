package com.roundshot.desktop;

import com.roundshot.core.BaggageTrain;
import com.roundshot.core.ChartData;
import com.roundshot.core.CombatKind;
import com.roundshot.core.Command;
import com.roundshot.core.Engine;
import com.roundshot.core.Exceptions;
import com.roundshot.core.GameEvent;
import com.roundshot.core.GameState;
import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Leader;
import com.roundshot.core.PendingDecision;
import com.roundshot.core.Reaction;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.Side;
import com.roundshot.core.TerrainType;
import com.roundshot.core.Unit;
import com.roundshot.core.UnitClass;
import com.roundshot.core.UnitType;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Human-readable rendering of engine data for the log, side panel and prompts.
 * Display only: no rules are decided here. The combat preview renders
 * {@link Engine.CombatPreview} from the engine's real modifier pipeline
 * (dice count, named modifiers, threshold, exact probabilities).
 */
final class EventText {
    private EventText() {}

    // ------------------------------------------------------------- names

    static String unitName(GameState state, int unitId) {
        try {
            Unit u = state.unitById(unitId);
            return u.name() == null
                    ? u.type().code() + " #" + u.id() + " (" + u.side() + ")"
                    : u.name() + " (" + u.type().code() + " #" + u.id() + ", " + u.side() + ")";
        } catch (RuntimeException e) {
            return "unit #" + unitId;
        }
    }

    /** Short label without the side: the unit's name when it has one. */
    static String unitLabel(Unit u) {
        return u.name() == null ? u.type().code() + " #" + u.id()
                : u.name() + " (" + u.type().code() + " #" + u.id() + ")";
    }

    static String leaderName(GameState state, int leaderId) {
        try {
            Leader l = state.leaderById(leaderId);
            return l.name() + " (" + l.side() + ")";
        } catch (RuntimeException e) {
            return "leader #" + leaderId;
        }
    }

    static String baggageName(GameState state, int baggageId) {
        try {
            BaggageTrain b = state.baggageById(baggageId);
            return "Baggage train #" + b.id() + " (" + b.side() + ")";
        } catch (RuntimeException e) {
            return "baggage train #" + baggageId;
        }
    }

    static String vp(double v) {
        if (v == Math.rint(v)) return Integer.toString((int) v);
        return String.format(Locale.ROOT, "%.1f", v);
    }

    static String hexLabel(Hex h) {
        return h == null ? "-" : HexGrid.label(h);
    }

    static String pathLabel(List<Hex> path) {
        if (path == null || path.isEmpty()) return "(no move)";
        StringBuilder sb = new StringBuilder();
        for (Hex h : path) {
            if (sb.length() > 0) sb.append(" -> ");
            sb.append(HexGrid.label(h));
        }
        return sb.toString();
    }

    private static String modifiers(List<GameEvent.Modifier> mods) {
        if (mods == null || mods.isEmpty()) return "no modifiers";
        StringBuilder sb = new StringBuilder();
        for (GameEvent.Modifier m : mods) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(m.name()).append(' ').append(m.value() >= 0 ? "+" : "").append(m.value());
        }
        return sb.toString();
    }

    private static int modifierSum(List<GameEvent.Modifier> mods) {
        int sum = 0;
        if (mods != null) for (GameEvent.Modifier m : mods) sum += m.value();
        return sum;
    }

    static String signedDrm(int drm) {
        return drm >= 0 ? "+" + drm : String.valueOf(drm);
    }

    static String reactionKindName(Reaction.Kind kind) {
        return switch (kind) {
            case FIRE -> "fire";
            case CLOSE -> "close combat";
            case CHARGE -> "charge";
        };
    }

    static String reactionBandName(Reaction.Band band) {
        return switch (band) {
            case GIVE_WAY -> "GIVE WAY";
            case STAND -> "STAND";
            case FIRM -> "FIRM";
        };
    }

    /** Whole percent, for exact sixths/thirty-sixths shown beside fractions. */
    static String percent(double probability) {
        return String.format(Locale.ROOT, "%.0f%%", probability * 100);
    }

    // ------------------------------------------------------------- events

    static String event(GameState state, GameEvent e) {
        if (e instanceof GameEvent.GameTurnStarted ev) {
            return "=== Game turn " + ev.turn() + " of " + state.scenario().turns() + " ===";
        } else if (e instanceof GameEvent.InitiativeSeizeAttempt ev) {
            return ev.challenger() + " spends 1 remaining CAP to seize the initiative: D6 "
                    + ev.challengerDie() + " + Army Commander rating " + ev.challengerRating()
                    + " = " + (ev.challengerDie() + ev.challengerRating())
                    + " vs holder " + ev.holder() + " D6 " + ev.holderDie()
                    + " + rating " + ev.holderRating()
                    + " = " + (ev.holderDie() + ev.holderRating())
                    + " (tie keeps the holder) - "
                    + (ev.success()
                            ? "SUCCESS, " + ev.challenger()
                                    + " holds the initiative from the next game turn."
                            : "failed, " + ev.holder() + " keeps the initiative.");
        } else if (e instanceof GameEvent.CapRolled ev) {
            return ev.side() + " CAP: base " + ev.baseCap() + " + stored " + ev.storedUsed()
                    + " + die " + ev.die() + " (bonus +" + ev.dieBonus() + ") = " + ev.total() + " CAP available.";
        } else if (e instanceof GameEvent.CapStored ev) {
            return ev.side() + " stores " + ev.amount() + " CAP (Army Commander inactive).";
        } else if (e instanceof GameEvent.CapReductionDeclared ev) {
            return "CAP reduction declared for " + unitName(state, ev.unitId())
                    + ": its next CAP-costing action costs 1 less.";
        } else if (e instanceof GameEvent.TurnEnded ev) {
            return "--- " + ev.side() + " ends its turn. ---";
        } else if (e instanceof GameEvent.UnitMoved ev) {
            return unitName(state, ev.unitId()) + " moves " + HexGrid.label(ev.from())
                    + " -> " + pathLabel(ev.path()) + ".";
        } else if (e instanceof GameEvent.LeaderMoved ev) {
            return leaderName(state, ev.leaderId()) + " moves " + HexGrid.label(ev.from())
                    + " -> " + pathLabel(ev.path()) + ".";
        } else if (e instanceof GameEvent.BaggageMoved ev) {
            return baggageName(state, ev.baggageId()) + " moves " + HexGrid.label(ev.from())
                    + " -> " + pathLabel(ev.path()) + ".";
        } else if (e instanceof GameEvent.BaggageCaptured ev) {
            return baggageName(state, ev.baggageId()) + " CAPTURED at " + HexGrid.label(ev.hex())
                    + " by " + unitName(state, ev.capturedByUnitId()) + ". "
                    + ev.vpAwardedTo() + " gains " + vp(ev.vp()) + " VP.";
        } else if (e instanceof GameEvent.LeaderDisplaced ev) {
            return leaderName(state, ev.leaderId()) + " displaced " + HexGrid.label(ev.from())
                    + " -> " + HexGrid.label(ev.to()) + " (" + ev.reason() + ").";
        } else if (e instanceof GameEvent.MoraleCheck ev) {
            return "Morale check, " + unitName(state, ev.unitId()) + " (" + ev.reason() + "): die "
                    + ev.die() + ", modifiers " + modifiers(ev.modifiers())
                    + " = " + ev.modifiedRoll() + " vs effective MP " + ev.effectiveMp()
                    + " - " + (ev.passed() ? "PASSED." : "FAILED.");
        } else if (e instanceof GameEvent.DefenderReaction ev) {
            // The automatic reaction in full: who, against what, the die
            // (or that none was rolled), every named DRM, the band and
            // what the band means here. Nobody chose this; the log is
            // where the player can audit it.
            StringBuilder sb = new StringBuilder();
            sb.append("Reaction, ").append(unitName(state, ev.defenderUnitId()))
                    .append(" vs ").append(unitName(state, ev.attackerUnitId()))
                    .append(" (").append(reactionKindName(ev.kind())).append("): ");
            if (ev.die() == 0) {
                sb.append("no die rolled");
                if (!ev.modifiers().isEmpty()) {
                    sb.append(" (position DRMs ").append(signedDrm(ev.totalDrm()))
                            .append(": ").append(modifiers(ev.modifiers()))
                            .append(", not rolled)");
                }
            } else {
                sb.append("D6 ").append(ev.die())
                        .append(" + DRM ").append(signedDrm(ev.totalDrm()))
                        .append(" (").append(modifiers(ev.modifiers())).append(")")
                        .append(" = ").append(ev.total())
                        .append(" (<=2 give way, 3-4 stand, >=5 firm)");
            }
            sb.append(" - ").append(reactionBandName(ev.band()))
                    .append(", ").append(ev.outcome()).append('.');
            return sb.toString();
        } else if (e instanceof GameEvent.GiveWayBlocked ev) {
            return unitName(state, ev.unitId()) + " gave way but cannot withdraw ("
                    + ev.reason() + ").";
        } else if (e instanceof GameEvent.DiceRolled ev) {
            int drm = modifierSum(ev.modifiers());
            return unitName(state, ev.attackerUnitId()) + " " + combatKindName(ev.kind())
                    + " at " + HexGrid.label(ev.targetHex()) + ": dice " + ev.dice()
                    + ", DRM " + (drm >= 0 ? "+" : "") + drm + " (" + modifiers(ev.modifiers()) + ")"
                    + ", threshold " + ev.threshold() + " -> " + ev.hits() + " hit(s)."
                    + " (D10: 9 always hits, 0 never, otherwise die+DRM >= threshold.)";
        } else if (e instanceof GameEvent.UnitHit ev) {
            return unitName(state, ev.unitId()) + " hit, MP now " + ev.mpAfter() + ".";
        } else if (e instanceof GameEvent.SurvivalRoll ev) {
            return unitName(state, ev.unitId()) + " survival roll " + ev.die()
                    + " - " + (ev.survived() ? "survives at 1 MP." : "does not survive.");
        } else if (e instanceof GameEvent.UnitEscaped ev) {
            return unitName(state, ev.unitId()) + " ESCAPES off the map via exit hex "
                    + HexGrid.label(ev.exitHex()) + " (removed from play, not eliminated; no VP).";
        } else if (e instanceof GameEvent.UnitEliminated ev) {
            return unitName(state, ev.unitId()) + " ELIMINATED. " + ev.vpAwardedTo()
                    + " gains " + vp(ev.vp()) + " VP.";
        } else if (e instanceof GameEvent.LeaderCasualtyCheck ev) {
            return "Leader casualty check, " + leaderName(state, ev.leaderId()) + ": die " + ev.die()
                    + " - " + (ev.eliminated() ? "ELIMINATED." : "survives.");
        } else if (e instanceof GameEvent.LeaderEliminated ev) {
            return leaderName(state, ev.leaderId()) + " ELIMINATED. " + ev.vpAwardedTo()
                    + " gains " + vp(ev.vp()) + " VP.";
        } else if (e instanceof GameEvent.Withdrew ev) {
            return unitName(state, ev.unitId()) + " withdraws " + HexGrid.label(ev.from())
                    + " -> " + HexGrid.label(ev.to()) + ".";
        } else if (e instanceof GameEvent.Retreated ev) {
            return unitName(state, ev.unitId()) + " retreats " + HexGrid.label(ev.from())
                    + " -> " + HexGrid.label(ev.to()) + ".";
        } else if (e instanceof GameEvent.UnitDisplaced ev) {
            return unitName(state, ev.unitId()) + " displaced by a retreat, "
                    + HexGrid.label(ev.from()) + " -> " + HexGrid.label(ev.to()) + ".";
        } else if (e instanceof GameEvent.LeaderWithdrew ev) {
            return leaderName(state, ev.leaderId()) + " follows the withdrawing unit, "
                    + HexGrid.label(ev.from()) + " -> " + HexGrid.label(ev.to()) + ".";
        } else if (e instanceof GameEvent.AdvanceBlocked ev) {
            return unitName(state, ev.unitId()) + " cannot advance into "
                    + HexGrid.label(ev.into()) + " (" + ev.reason() + ").";
        } else if (e instanceof GameEvent.Advanced ev) {
            return unitName(state, ev.unitId()) + " advances " + HexGrid.label(ev.from())
                    + " -> " + HexGrid.label(ev.to()) + ".";
        } else if (e instanceof GameEvent.Rallied ev) {
            return leaderName(state, ev.leaderId()) + " rallies " + unitName(state, ev.unitId())
                    + ", MP now " + ev.mpAfter() + ".";
        } else if (e instanceof GameEvent.AmbushAttempt ev) {
            return "Ambush by " + unitName(state, ev.ambusherUnitId()) + " on "
                    + unitName(state, ev.movingUnitId())
                    + (ev.die() == 0 ? ": " : ": die " + ev.die() + " - ") + ev.outcome() + ".";
        } else if (e instanceof GameEvent.FireCancelled ev) {
            return unitName(state, ev.attackerUnitId()) + " fire cancelled (" + ev.reason() + ").";
        } else if (e instanceof GameEvent.AcReplaced ev) {
            return leaderName(state, ev.leaderId()) + " becomes the new Army Commander.";
        } else if (e instanceof GameEvent.AcReplacementFailed ev) {
            return "Army Commander replacement attempt by " + leaderName(state, ev.leaderId())
                    + " (" + ev.side() + ") failed, die " + ev.die() + ".";
        } else if (e instanceof GameEvent.DecisionRequested ev) {
            return "Decision for " + ev.decidingSide() + ": " + ev.description()
                    + " Options: " + String.join(" / ", ev.options()) + ".";
        } else if (e instanceof GameEvent.VictoryDeclared ev) {
            return "*** GAME OVER: " + ev.description()
                    + (ev.winner() != null ? " Winner: " + ev.winner() + "." : "") + " ***";
        }
        return String.valueOf(e);
    }

    static String combatKindName(CombatKind kind) {
        return switch (kind) {
            case FIRE1 -> "fire (range 1)";
            case FIRE2 -> "fire (range 2)";
            case FIRE3 -> "fire (range 3)";
            case CLOSE -> "close combat";
            case CHARGE -> "charge combat";
            case DEFENSIVE -> "defensive fire";
        };
    }

    // ------------------------------------------------------------- pieces

    static String unitDetails(GameState state, Unit u) {
        StringBuilder sb = new StringBuilder();
        sb.append(unitLabel(u)).append(" - ").append(u.side());
        if (u.nationality() != null && !u.nationality().isBlank()) sb.append(" (").append(u.nationality()).append(')');
        sb.append('\n').append("Class ").append(u.unitClass())
                .append(", MP ").append(u.mp()).append('/').append(u.startMp())
                .append(", VP ").append(vp(u.vp()))
                .append(", at ").append(HexGrid.label(u.hex()));
        Integer move = state.charts().movementOrNull(u.type());
        sb.append("\nMovement allowance: ").append(move == null ? "unknown (chart)" : move + " hex(es)");
        Integer charge = state.charts().chargeRangeOrNull(u.type());
        if (charge != null) sb.append(", charge range ").append(charge);
        if (u.specific()) sb.append("\nSpecific/named unit.");
        if (u.escaped()) sb.append("\nESCAPED off the map (not eliminated).");
        else if (u.eliminated()) sb.append("\nELIMINATED.");
        else if (u.actedThisTurn()) sb.append("\nHas acted this turn.");
        if (state.capReductionUnitId() != null && state.capReductionUnitId() == u.id()) {
            sb.append("\nCAP reduction active: next action costs 1 CAP less.");
        }
        return sb.toString();
    }

    static String leaderDetails(GameState state, Leader l) {
        StringBuilder sb = new StringBuilder();
        sb.append(l.name()).append(" - ").append(l.side());
        if (l.nationality() != null && !l.nationality().isBlank()) sb.append(" (").append(l.nationality()).append(')');
        sb.append('\n').append(l.isArmyCommander() ? "Army Commander" : "Subordinate leader")
                .append(", rating ").append(l.rating())
                .append(" (AC side ").append(l.armyCommanderRating())
                .append(", subordinate side ").append(l.subordinateRating()).append(')')
                .append(", at ").append(HexGrid.label(l.hex()))
                .append("\nVP value if eliminated: ").append(vp(l.vpValue()));
        if (l.charismatic()) sb.append("\nCharismatic (rallies for 0 CAP).");
        if (l.foreignLeaderExempt()) {
            sb.append("\nIgnores the foreign leaders rule (benefits apply regardless of unit nationality).");
        }
        if (l.eliminated()) sb.append("\nELIMINATED.");
        else if (l.actedThisTurn()) sb.append("\nHas acted this turn.");
        return sb.toString();
    }

    static String baggageDetails(GameState state, BaggageTrain b) {
        StringBuilder sb = new StringBuilder();
        sb.append("Baggage train #").append(b.id()).append(" - ").append(b.side());
        if (b.nationality() != null && !b.nationality().isBlank()) {
            sb.append(" (").append(b.nationality()).append(')');
        }
        sb.append("\nAt ").append(HexGrid.label(b.hex()))
                .append(", worth ").append(vp(b.vp()))
                .append(" VP to the enemy side whose unit enters its hex.")
                .append("\nMoves 1 hex for 2 CAP; may not enter Swamp or River (Bridge allowed);")
                .append("\noccupies one stacking slot and may never stack with Infantry.");
        if (b.destroyed()) sb.append("\nDESTROYED (captured).");
        else if (b.actedThisTurn()) sb.append("\nHas acted this turn.");
        return sb.toString();
    }

    static String hexSummary(GameState state, Hex hex) {
        if (hex == null) return "";
        StringBuilder sb = new StringBuilder();
        sb.append(HexGrid.label(hex)).append(" - ").append(terrainName(state.terrainAt(hex)));
        Double vpHex = state.scenario().vpHexes().get(hex);
        if (vpHex != null) sb.append(", VP hex (").append(vp(vpHex)).append(" VP to holder)");
        ScenarioDef.TerrainPlacement placement = state.scenario().terrain().get(hex);
        if (placement != null && placement.facing() != null) {
            int facing = placement.facing();
            sb.append(", works facing ").append(HexGrid.directionName(facing))
                    .append(" (protected hexsides ")
                    .append(HexGrid.directionName(facing - 1)).append('/')
                    .append(HexGrid.directionName(facing)).append('/')
                    .append(HexGrid.directionName(facing + 1)).append(')');
        }
        if (state.scenario().impassableTerrain().contains(state.terrainAt(hex))) {
            sb.append(", impassable (may enter, may not cross)");
        }
        if (state.scenario().fortifiedCityHexes().contains(hex)) {
            sb.append(", Fortified City (this hex only, whoever occupies it)");
        }
        for (ScenarioDef.ExitHex exit : state.scenario().exitHexes()) {
            if (exit.hex().equals(hex)) {
                sb.append(", exit hex for ").append(exit.side())
                        .append(" (a unit here may escape off the map as a Move action)");
            }
        }
        for (ScenarioDef.VpHexGroup group : state.scenario().vpHexGroups()) {
            if (state.terrainAt(hex) == group.terrain()) {
                sb.append(", counts toward ").append(group.side()).append(" group VP (every ")
                        .append(group.per()).append(' ').append(terrainName(group.terrain()))
                        .append(" hexes held = ").append(vp(group.vp())).append(" VP)");
            }
        }
        List<Unit> units = state.aliveUnitsAt(hex);
        List<Leader> leaders = state.aliveLeadersAt(hex);
        List<BaggageTrain> trains = state.aliveBaggageAt(hex);
        if (units.isEmpty() && leaders.isEmpty() && trains.isEmpty()) {
            sb.append("\nEmpty.");
        } else {
            for (Unit u : units) {
                sb.append('\n').append(unitLabel(u))
                        .append(' ').append(u.side()).append(" MP ").append(u.mp())
                        .append('/').append(u.startMp()).append(" VP ").append(vp(u.vp()))
                        .append(u.actedThisTurn() ? " (acted)" : "");
            }
            for (Leader l : leaders) {
                sb.append('\n').append(l.name()).append(' ').append(l.side())
                        .append(" rating ").append(l.rating())
                        .append(l.isArmyCommander() ? " (Army Commander)" : "")
                        .append(l.actedThisTurn() ? " (acted)" : "");
            }
            for (BaggageTrain b : trains) {
                sb.append('\n').append("Baggage train #").append(b.id()).append(' ').append(b.side())
                        .append(" VP ").append(vp(b.vp()))
                        .append(b.actedThisTurn() ? " (acted)" : "");
            }
        }
        return sb.toString();
    }

    static String terrainName(TerrainType t) {
        return switch (t) {
            case CLEAR -> "Clear";
            case RIVER -> "River";
            case BRIDGE -> "Bridge";
            case WOODS -> "Woods";
            case HILL -> "Hill";
            case SWAMP -> "Swamp";
            case TOWN -> "Town";
            case FORT -> "Fort";
            case ENTRENCHMENT -> "Entrenchment";
        };
    }

    static String terrainAbbrev(TerrainType t) {
        return switch (t) {
            case CLEAR -> "";
            case RIVER -> "River";
            case BRIDGE -> "Bridge";
            case WOODS -> "Woods";
            case HILL -> "Hill";
            case SWAMP -> "Swamp";
            case TOWN -> "Town";
            case FORT -> "Fort";
            case ENTRENCHMENT -> "Entrench";
        };
    }

    // ------------------------------------------------------------- scenario text

    static String victoryText(GameState state) {
        ScenarioDef scenario = state.scenario();
        StringBuilder sb = new StringBuilder();
        for (Side side : scenario.sides()) {
            sb.append(side).append(" wins by");
            List<ScenarioDef.VictoryGroup> groups = new ArrayList<>();
            for (ScenarioDef.VictoryGroup g : scenario.victoryGroups()) {
                if (g.side().equals(side)) groups.add(g);
            }
            if (groups.isEmpty()) {
                sb.append(" (no victory conditions in scenario data)");
            }
            for (int i = 0; i < groups.size(); i++) {
                if (i > 0) sb.append(" OR");
                ScenarioDef.VictoryGroup g = groups.get(i);
                List<String> parts = new ArrayList<>();
                for (ScenarioDef.VictoryCondition c : g.conditions()) parts.add(conditionText(c));
                sb.append(' ').append(String.join(g.all() ? " AND " : " OR ", parts));
            }
            sb.append(".\n");
        }
        sb.append("If turn ").append(scenario.turns()).append(" ends with no winner: ");
        if (scenario.timeout() instanceof ScenarioDef.TimeoutOutcome.SideWins s) {
            sb.append(s.side()).append(" wins.");
        } else if (scenario.timeout() instanceof ScenarioDef.TimeoutOutcome.SideWinsIfLeaderAlive c) {
            sb.append(c.side()).append(" wins if ").append(c.leaderName())
                    .append(" is still alive; otherwise both sides lose.");
        } else if (scenario.timeout() instanceof ScenarioDef.TimeoutOutcome.BothLose) {
            sb.append("both sides lose.");
        } else {
            sb.append("draw.");
        }
        sb.append("\nVictory is checked after each side's turn.");
        return sb.toString();
    }

    private static String conditionText(ScenarioDef.VictoryCondition c) {
        if (c instanceof ScenarioDef.VictoryCondition.VpAtLeast v) {
            return "reaching " + vp(v.vp()) + " VP";
        } else if (c instanceof ScenarioDef.VictoryCondition.EliminateAllUnits e) {
            return "eliminating all " + e.side() + " units";
        } else if (c instanceof ScenarioDef.VictoryCondition.EliminateLeader e) {
            return "eliminating leader " + e.leaderName();
        } else if (c instanceof ScenarioDef.VictoryCondition.LeaderAlive l) {
            return "leader " + l.leaderName() + " surviving";
        } else if (c instanceof ScenarioDef.VictoryCondition.HoldHex h) {
            return "holding hex " + HexGrid.label(h.hex());
        } else if (c instanceof ScenarioDef.VictoryCondition.EscapedAtLeast e) {
            return "escaping at least " + e.count() + " unit(s) off the map"
                    + (e.includingType() == null ? ""
                            : ", including at least one " + e.includingType().code());
        }
        return String.valueOf(c);
    }

    static String ssrText(GameState state) {
        StringBuilder sb = new StringBuilder();
        for (Side side : state.scenario().sides()) {
            List<String> parts = new ArrayList<>();
            for (ScenarioDef.SsrAssignment a : state.scenario().ssrAssignments()) {
                if (!a.side().equals(side) || !a.active()) continue;
                String part = a.name();
                List<String> scope = new ArrayList<>();
                if (!a.scopeTypes().isEmpty()) {
                    List<String> types = new ArrayList<>();
                    for (com.roundshot.core.UnitType t : a.scopeTypes()) types.add(t.code());
                    types.sort(String::compareTo);
                    scope.add(String.join(",", types));
                }
                if (a.nationality() != null) scope.add(a.nationality() + " only");
                if (!a.scopeTerrains().isEmpty()) {
                    List<String> terrains = new ArrayList<>();
                    for (TerrainType t : a.scopeTerrains()) terrains.add(terrainName(t));
                    terrains.sort(String::compareTo);
                    scope.add("from " + String.join("/", terrains) + " only");
                }
                if (!scope.isEmpty()) part += " (" + String.join(", ", scope) + ")";
                parts.add(part);
            }
            sb.append(side).append(" SSR: ")
                    .append(parts.isEmpty() ? "none" : String.join(", ", parts)).append('\n');
        }
        if (state.scenario().hillEffects() == ScenarioDef.HillEffects.ALWAYS) {
            sb.append("Hill effects apply always (scenario override, not only hill-to-hill).\n");
        }
        for (TerrainType t : state.scenario().impassableTerrain()) {
            sb.append(terrainName(t)).append(" hexes are impassable: units may enter but not cross.\n");
        }
        state.scenario().terrainEffectOverrides().forEach((terrain, override) -> {
            List<String> parts = new ArrayList<>();
            if (override.stop() != null) parts.add(override.stop() ? "stops movement" : "does not stop movement");
            if (override.blocksLos() != null) parts.add(override.blocksLos() ? "blocks LOS" : "does not block LOS");
            sb.append(terrainName(terrain)).append(" hexes: ").append(String.join(", ", parts))
                    .append(" (scenario rule; other effects retained).\n");
        });
        for (ScenarioDef.CapSchedule entry : state.scenario().capSchedule()) {
            sb.append(entry.side()).append(" base CAP is ").append(entry.baseCap())
                    .append(" from turn ").append(entry.fromTurn())
                    .append(" (before leader-loss reductions).\n");
        }
        state.scenario().leaderMoveLimits().forEach((name, limit) ->
                sb.append(name).append(" may only move ").append(limit)
                        .append(" hex(es) per turn (Leader Move action).\n"));
        for (Hex hex : state.scenario().fortifiedCityHexes()) {
            sb.append("Hex ").append(HexGrid.label(hex))
                    .append(" is a Fortified City, whoever occupies it (other Town/Fort hexes are not).\n");
        }
        for (ScenarioDef.IgnoreEntrenchment rule : state.scenario().ignoreEntrenchment()) {
            sb.append(rule.side());
            if (rule.nationality() != null) sb.append(' ').append(rule.nationality());
            if (!rule.types().isEmpty()) {
                List<String> types = new ArrayList<>();
                for (com.roundshot.core.UnitType t : rule.types()) types.add(t.code());
                types.sort(String::compareTo);
                sb.append(' ').append(String.join(",", types));
            }
            sb.append(" ignore the effects of entrenchments.\n");
        }
        for (ScenarioDef.VpHexGroup group : state.scenario().vpHexGroups()) {
            sb.append("Every ").append(group.per()).append(' ').append(terrainName(group.terrain()))
                    .append(" hexes held is worth ").append(vp(group.vp())).append(" VP for ")
                    .append(group.side()).append(" only (conditional).\n");
        }
        for (ScenarioDef.ExitHex exit : state.scenario().exitHexes()) {
            sb.append(exit.side()).append(" units on ").append(HexGrid.label(exit.hex()))
                    .append(" may escape off the map as a Move action.\n");
        }
        for (ScenarioDef.AmbushAchieved rule : state.scenario().ambushAchieved()) {
            sb.append("Ambush has been achieved by ").append(rule.side());
            if (!rule.types().isEmpty()) {
                List<String> types = new ArrayList<>();
                for (com.roundshot.core.UnitType t : rule.types()) types.add(t.code());
                types.sort(String::compareTo);
                sb.append(' ').append(String.join(",", types));
            }
            sb.append(" through turn ").append(rule.throughTurn())
                    .append(" (eligible ambushers; the automatic attempt succeeds with no die roll).\n");
        }
        for (ScenarioDef.Immobility im : state.scenario().immobile()) {
            sb.append(im.side()).append(' ').append(im.type().code())
                    .append(" may not move through turn ").append(im.throughTurn())
                    .append(state.turn() <= im.throughTurn() ? " (in effect now)" : " (expired)")
                    .append('.').append('\n');
        }
        return sb.toString().strip();
    }

    // ------------------------------------------------------------- decisions

    /**
     * Enriched prompt for a pending decision, with names instead of raw
     * ids. Only the active side is ever asked anything, and only about
     * its own action: re-aiming fire, advancing after range-1 fire, and
     * Army Commander replacement on its own turn. Defender reactions,
     * retreats, hit ties, leader placement and ambush are engine rules,
     * so no prompt here ever waits for the opponent.
     */
    static String decisionPrompt(GameState state, PendingDecision d) {
        StringBuilder sb = new StringBuilder();
        sb.append(d.decidingSide()).append(" to decide: ");
        if (d instanceof PendingDecision.TargetChoice t) {
            sb.append(unitName(state, t.attackerUnitId()))
                    .append(" re-aims its fire (a defender gave way, or the declared"
                            + " target is no longer legal); the new target rolls no"
                            + " second reaction")
                    .append(t.allowCancel() ? ", or cancel the fire" : "")
                    .append(". Click a highlighted hex.");
        } else if (d instanceof PendingDecision.AdvanceChoice a) {
            sb.append(unitName(state, a.unitId())).append(" may advance into ")
                    .append(HexGrid.label(a.into())).append(". Advance or stay?");
        } else if (d instanceof PendingDecision.AcReplacement a) {
            sb.append("attempt Army Commander replacement")
                    .append(a.retry() ? " again (this attempt costs 1 CAP)" : "")
                    .append(", or decline?");
        } else {
            sb.append(d.description());
        }
        return sb.toString();
    }

    /** Enriched label for one option of a pending decision. */
    static String decisionOptionLabel(GameState state, PendingDecision d, int index) {
        List<String> options = d.options();
        String base = index < options.size() ? options.get(index) : ("Option " + index);
        if (d instanceof PendingDecision.AcReplacement a && index < a.candidateLeaderIds().size()) {
            int id = a.candidateLeaderIds().get(index);
            try {
                Leader l = state.leaderById(id);
                return "Attempt with " + l.name() + " (rating " + l.rating() + ", " + l.nationality() + ")"
                        + (a.retry() ? " - costs 1 CAP" : "");
            } catch (RuntimeException ignored) {
                return base;
            }
        }
        Hex hex = decisionOptionHex(d, index);
        if (hex != null) {
            return HexGrid.label(hex) + " - " + terrainName(state.terrainAt(hex))
                    + occupantsSuffix(state, hex);
        }
        return base;
    }

    private static String occupantsSuffix(GameState state, Hex hex) {
        List<Unit> units = state.aliveUnitsAt(hex);
        List<Leader> leaders = state.aliveLeadersAt(hex);
        if (units.isEmpty() && leaders.isEmpty()) return " (empty)";
        StringBuilder sb = new StringBuilder(" (");
        boolean first = true;
        for (Unit u : units) {
            if (!first) sb.append(", ");
            sb.append(unitLabel(u)).append(' ').append(u.side());
            first = false;
        }
        for (Leader l : leaders) {
            if (!first) sb.append(", ");
            sb.append(l.name());
            first = false;
        }
        return sb.append(')').toString();
    }

    /** The board hex an option refers to, or null if the option is not a hex choice. */
    static Hex decisionOptionHex(PendingDecision d, int index) {
        if (d instanceof PendingDecision.TargetChoice t) {
            return index < t.candidateHexes().size() ? t.candidateHexes().get(index) : null;
        } else if (d instanceof PendingDecision.AdvanceChoice a) {
            return index == 0 ? a.into() : null;
        }
        return null;
    }

    // ------------------------------------------------------------- commands / preview

    static String commandLabel(GameState state, Command command) {
        if (command instanceof Command.MoveUnit c) {
            return "Move " + unitName(state, c.unitId()) + " to "
                    + HexGrid.label(c.path().get(c.path().size() - 1)) + " via " + pathLabel(c.path());
        }
        if (command instanceof Command.EscapeUnit c) {
            return "Escape " + unitName(state, c.unitId()) + " off the map via "
                    + HexGrid.label(state.unitById(c.unitId()).hex());
        }
        if (command instanceof Command.Fire c) {
            return "Fire " + unitName(state, c.unitId()) + " at " + HexGrid.label(c.targetHex());
        }
        if (command instanceof Command.Skirmish c) {
            return "Skirmish " + unitName(state, c.unitId())
                    + (c.fireFirst() ? " (fire first, then move)" : " (move first, then fire)")
                    + " path " + pathLabel(c.path())
                    + (c.targetHex() != null ? ", target " + HexGrid.label(c.targetHex()) : ", no fire");
        }
        if (command instanceof Command.CloseCombat c) {
            return "Close combat " + unitName(state, c.unitId()) + " into " + HexGrid.label(c.targetHex());
        }
        if (command instanceof Command.Charge c) {
            return "Charge " + unitName(state, c.unitId()) + " at " + HexGrid.label(c.targetHex())
                    + " via " + pathLabel(c.path());
        }
        if (command instanceof Command.MoveLeader c) {
            return "Move leader " + leaderName(state, c.leaderId()) + " to "
                    + HexGrid.label(c.path().get(c.path().size() - 1)) + " via " + pathLabel(c.path());
        }
        if (command instanceof Command.MoveBaggage c) {
            return "Move " + baggageName(state, c.baggageId()) + " to "
                    + HexGrid.label(c.path().get(c.path().size() - 1)) + " via " + pathLabel(c.path());
        }
        if (command instanceof Command.Rally c) {
            return "Rally " + unitName(state, c.unitId()) + " with " + leaderName(state, c.leaderId());
        }
        if (command instanceof Command.UseCapReduction c) {
            return "Declare CAP reduction for " + unitName(state, c.unitId());
        }
        if (command instanceof Command.EndTurn c) {
            return c.attemptSeize() ? "Attempt to seize initiative, then end turn" : "End turn";
        }
        if (command instanceof Command.ResolveDecision c) return "Resolve decision, option " + c.optionIndex();
        return String.valueOf(command);
    }

    /**
     * Combat preview from the engine's real modifier pipeline
     * ({@link Engine#previewCombatFrom}): battle-table base, every dice-count and
     * DRM modifier with its source, final dice/threshold and exact
     * probabilities. {@code fromHex} is where the attacker fires from (the
     * destination hex for skirmish move-then-fire; a charge is priced
     * from the hex it will strike from). Before the dice pool it shows
     * each defender's automatic reaction from
     * {@link Engine#previewReaction}: named DRMs and exact band odds,
     * so a light screen that will probably give way is visible before
     * CAP is spent. Unknown chart data and
     * blank cells are reported as the engine refusing the combat, never
     * guessed around.
     */
    static String combatPreview(Engine engine, Unit attacker, CombatKind kind, Hex fromHex,
                                Hex targetHex, String actionName) {
        GameState state = engine.state();
        StringBuilder sb = new StringBuilder();
        sb.append(unitLabel(attacker))
                .append(' ').append(combatKindName(kind))
                .append(" at ").append(HexGrid.label(targetHex))
                .append(" (").append(terrainName(state.terrainAt(targetHex))).append("), range ")
                .append(HexGrid.distance(fromHex, targetHex)).append('.');
        List<Unit> targets = state.aliveUnitsAt(targetHex);
        if (!targets.isEmpty()) {
            sb.append("\nTargets:");
            for (Unit t : targets) {
                sb.append(' ').append(unitLabel(t))
                        .append(" MP ").append(t.mp()).append('/').append(t.startMp())
                        .append(" VP ").append(vp(t.vp())).append(';');
            }
        }
        Integer cost = InfoText.actionCap(state, actionName, attacker);
        if (cost != null) {
            int shown = cost;
            if (state.capReductionUnitId() != null && state.capReductionUnitId() == attacker.id()) {
                shown = Math.max(0, shown - 1);
            }
            sb.append("\nCAP cost: ").append(shown)
                    .append(shown != cost ? " (" + cost + " before the CAP reduction)" : "")
                    .append(" of ").append(state.capAvailable()).append(" available.");
        }
        sb.append(reactionPreviewText(engine, attacker, kind, fromHex, targetHex));
        Engine.CombatPreview preview;
        try {
            preview = engine.previewCombatFrom(attacker.id(), kind, fromHex, targetHex);
        } catch (Exceptions.UnknownDataException | Exceptions.IllegalCommandException e) {
            sb.append("\nEngine preview unavailable: ").append(e.getMessage());
            return sb.toString();
        }
        sb.append("\nIf combat proceeds, battle table base (")
                .append(attacker.type().code()).append(' ').append(kind)
                .append("): threshold ").append(preview.chartThreshold())
                .append(", ").append(preview.chartDice()).append(" dice.");
        if (!preview.diceModifiers().isEmpty()) {
            sb.append("\nDice modifiers: ").append(modifiers(preview.diceModifiers())).append('.');
        }
        sb.append("\nDice rolled: ").append(preview.diceCount())
                .append(", threshold ").append(preview.threshold())
                .append(", DRM ").append(preview.totalDrm() >= 0 ? "+" : "").append(preview.totalDrm())
                .append(" (").append(modifiers(preview.drmModifiers())).append(").");
        double p = preview.hitChancePerDie();
        sb.append("\nEach die hits with probability ")
                .append(String.format(Locale.ROOT, "%.0f%%", p * 100))
                .append(" (9 always hits, 0 never); expected hits ")
                .append(String.format(Locale.ROOT, "%.2f", preview.expectedHits()))
                .append(", at least one hit ")
                .append(String.format(Locale.ROOT, "%.0f%%", preview.probabilityAtLeastOneHit() * 100))
                .append('.');
        List<Double> distribution = preview.hitDistribution();
        sb.append("\nHit distribution:");
        for (int k = 0; k < distribution.size(); k++) {
            sb.append(' ').append(k).append(" hit(s) ")
                    .append(String.format(Locale.ROOT, "%.0f%%", distribution.get(k) * 100))
                    .append(k + 1 < distribution.size() ? "," : ".");
        }
        return sb.toString();
    }

    /**
     * Automatic defender reactions for one armed attack, exact and
     * named. Defensive fire provokes no reaction. Under fire only
     * SK/HU/DR roll; in close combat and charge every defender reacts,
     * artillery and an automatic-retreat trait without a die. The odds
     * are the engine's own preview, never recomputed here.
     */
    static String reactionPreviewText(Engine engine, Unit attacker, CombatKind kind,
                                      Hex fromHex, Hex targetHex) {
        Reaction.Kind reactionKind = switch (kind) {
            case FIRE1, FIRE2, FIRE3 -> Reaction.Kind.FIRE;
            case CLOSE -> Reaction.Kind.CLOSE;
            case CHARGE -> Reaction.Kind.CHARGE;
            case DEFENSIVE -> null;
        };
        if (reactionKind == null) return "";
        List<Unit> defenders = new ArrayList<>(engine.state().aliveUnitsAt(targetHex).stream()
                .filter(u -> !u.side().equals(attacker.side())).toList());
        if (defenders.isEmpty()) return "";
        defenders.sort((a, b) -> Integer.compare(a.id(), b.id()));
        StringBuilder sb = new StringBuilder();
        sb.append("\nReactions (automatic):");
        for (Unit defender : defenders) {
            Reaction.Preview preview = engine.previewReaction(
                    defender.id(), attacker.id(), reactionKind, fromHex);
            sb.append("\n ").append(unitLabel(defender))
                    .append(": ");
            boolean fireScreen = defender.type() == UnitType.SK
                    || defender.type() == UnitType.HU || defender.type() == UnitType.DR;
            if (reactionKind == Reaction.Kind.FIRE && !fireScreen) {
                sb.append("no reaction to fire.");
            } else if (!preview.rolls()) {
                sb.append("no die - ").append(reactionBandName(preview.automaticBand()));
                if (defender.type() == UnitType.AR) {
                    sb.append(reactionKind == Reaction.Kind.CHARGE
                            ? " (shaken: no defensive fire, retreats after the charge dice if alive)."
                            : " (artillery stands; defensive fire where eligible).");
                } else {
                    sb.append(" (automatic retreat from infantry close combat).");
                }
            } else {
                // Odds first, so they stay visible even where the fixed
                // context zone clips the tail (full text is the tooltip).
                sb.append("give way ").append(percent(preview.giveWayProbability()))
                        .append(", stand ").append(percent(preview.standProbability()))
                        .append(", firm ").append(percent(preview.firmProbability()))
                        .append(" [D6 ").append(signedDrm(preview.totalDrm()))
                        .append(": ").append(modifiers(preview.modifiers())).append("]");
                if (reactionKind == Reaction.Kind.CHARGE
                        && defender.unitClass() == UnitClass.HORSEMEN
                        && preview.firmProbability() > 0) {
                    sb.append(" (firm may countercharge)");
                }
                sb.append('.');
            }
        }
        sb.append(switch (reactionKind) {
            case FIRE -> "\nGive way withdraws if able; any withdrawal lets you re-aim/cancel.";
            case CLOSE -> "\nSK/HU/DR/CV withdraw if able; infantry/trapped shaken."
                    + " Stand/firm may defensive-fire.";
            case CHARGE -> "\nSK/HU/DR/CV withdraw if able; infantry/trapped shaken."
                    + " A firm horseman may countercharge.";
        });
        return sb.toString();
    }

}
