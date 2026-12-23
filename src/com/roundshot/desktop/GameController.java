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
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.SeededRng;
import com.roundshot.core.Side;
import com.roundshot.core.Unit;
import com.roundshot.core.UnitClass;
import com.roundshot.core.UnitType;
import com.roundshot.ai.AiDifficulty;
import com.roundshot.ai.AiHints;
import com.roundshot.ai.AiPlayer;
import com.roundshot.ai.AiWeights;
import com.roundshot.ai.RoundshotAi;
import com.roundshot.ai.SearchAi;
import com.roundshot.ai.PhaseTracker;
import com.roundshot.data.DataLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * UI-side controller: owns the Engine, selection, armed action, undo stack,
 * command history (for save-by-replay) and the rendered event log. It has no
 * dependency on JFrame, so the headless --render-test smoke mode exercises
 * exactly the same code paths as mouse clicks.
 *
 * <p>Legality always comes from the engine. Actions for the selected piece
 * start from {@link Engine#legalCommands()}; because that enumeration does
 * includes Charge/Skirmish commands and gives only one path per move
 * destination, the controller additionally generates <em>candidate</em>
 * commands geometrically (simple paths, enemy target hexes) and keeps only
 * those the engine accepts when trial-submitted on a copied state with a
 * copied RNG. The UI therefore never decides a rule itself.
 *
 * <p>Undo and save/load: the engine has no serialization, but GameState.copy()
 * plus SeededRng.copy() make undo trivial, and a save file is the scenario
 * name + seed + command list, replayed through the engine on load (the same
 * replay property the event log documents). A rejected command restores the
 * pre-command snapshot, so the visible state is untouched even if the engine
 * throws UnknownData/Unimplemented part-way through a resolution.
 */
final class GameController {

    enum ActionKind { MOVE, ESCAPE, FIRE, CLOSE, CHARGE, SKIRMISH, LEADER_MOVE, RALLY, CAP_REDUCTION, BAGGAGE_MOVE }

    /**
     * Action categories shown as buttons in the side panel. The panel lists
     * only categories (never per-destination buttons); choosing one
     * highlights its legal destination/target hexes on the board, and the
     * player clicks a hex to arm the action. Skirmish is split by order
     * because the two map clicks happen in that order. Leader moves share
     * the MOVE category (a leader move is a kind of move); the selected
     * piece decides what Move offers.
     */
    enum Category {
        MOVE("Move", 'M'), FIRE("Fire", 'F'),
        SKIRMISH_MOVE_FIRE("Skirmish (Move + Fire)", 'S'),
        SKIRMISH_FIRE_MOVE("Skirmish (Fire + Move)", 'D'),
        CLOSE_COMBAT("Close Combat", 'C'), CHARGE("Charge", 'H'),
        ESCAPE("Escape", 'E'),
        RALLY("Rally", 'R'), CAP_REDUCTION("CAP reduction", 'P'),
        BAGGAGE_MOVE("Move baggage train", 'B');

        private final String displayName;
        private final char shortcut;
        Category(String displayName, char shortcut) {
            this.displayName = displayName;
            this.shortcut = shortcut;
        }
        String displayName() { return displayName; }
        /** Keyboard shortcut (shown on the order button). */
        char shortcut() { return shortcut; }
    }

    /** One category button: label includes the CAP cost when uniform. */
    record CategoryInfo(Category category, String label, int actionCount) {}

    /**
     * One legal action for the selected piece. boardHex is the destination
     * (moves) or target (combat) hex. Several Actions may share a groupKey
     * when they differ only by path; the UI cycles those variants.
     * capCost is the CAP cost shown in the UI, or null when not applicable.
     */
    record Action(ActionKind kind, Command command, Hex boardHex, List<Hex> path,
                  String label, String groupKey, Integer capCost) {
        Action { path = path == null ? List.of() : List.copyOf(path); }
        boolean isCombat() {
            return kind == ActionKind.FIRE || kind == ActionKind.CLOSE
                    || kind == ActionKind.CHARGE || kind == ActionKind.SKIRMISH;
        }
        Category category() {
            return switch (kind) {
                case MOVE -> Category.MOVE;
                case FIRE -> Category.FIRE;
                case SKIRMISH -> command instanceof Command.Skirmish sk && sk.fireFirst()
                        ? Category.SKIRMISH_FIRE_MOVE : Category.SKIRMISH_MOVE_FIRE;
                case CLOSE -> Category.CLOSE_COMBAT;
                case CHARGE -> Category.CHARGE;
                case ESCAPE -> Category.ESCAPE;
                case RALLY -> Category.RALLY;
                case CAP_REDUCTION -> Category.CAP_REDUCTION;
                case LEADER_MOVE -> Category.MOVE;
                case BAGGAGE_MOVE -> Category.BAGGAGE_MOVE;
            };
        }
    }

    record SubmitResult(boolean ok, List<GameEvent> events, String error) {}

    /** Who controls a side: hotseat human, or the AI at a difficulty. */
    enum SideControl {
        HUMAN("Human"), AI_NORMAL("AI (Normal)"), AI_HARD("AI (Hard)"),
        AI_MASTER("AI (Master, experimental)");
        private final String label;
        SideControl(String label) { this.label = label; }
        String label() { return label; }
        boolean isAi() { return this != HUMAN; }
        AiDifficulty difficulty() {
            return this == AI_MASTER ? AiDifficulty.MASTER
                    : this == AI_HARD ? AiDifficulty.HARD : AiDifficulty.NORMAL;
        }
    }

    private record Snapshot(GameState state, SeededRng rng, List<Command> history,
                            List<String> logLines, long seed, ScenarioDef scenario,
                            String[] aiPhaseStates) {}

    private final DataLoader.LoadedData data;
    private ScenarioDef scenario;
    private Engine engine;
    private SeededRng rng;
    private long seed;
    private List<Command> history = new ArrayList<>();
    private final Deque<Snapshot> undoStack = new ArrayDeque<>();
    private List<String> logLines = new ArrayList<>();
    private String lastError;
    private String legalCommandsError;

    private Hex selectedHex;
    private Integer selectedUnitId;
    private Integer selectedLeaderId;
    private Integer selectedBaggageId;
    private Action armed;
    private Category selectedCategory;
    private Hex skirmishStepHex;
    private Hex armedClickHex;
    /** Board hover hex (reported by BoardPanel); drives the hover preview. */
    private Hex hoverHex;

    private SideControl[] controls = {SideControl.HUMAN, SideControl.HUMAN};
    private int[] capHandicaps = {0, 0};
    /** Historical-plan toggle: AI follows phase-sequenced historical
     *  hint plans where a scenario defines one. */
    private boolean historicalPlan = true;
    private AiPlayer[] aiPlayers = new AiPlayer[2];
    private boolean aiPaused;
    private boolean aiStepRequested;
    private int aiSpeedMillis = 500;
    private static AiHints hintsCache;

    private Animation.Speed animationSpeed = Animation.Speed.NORMAL;
    private final Animation.Player animationPlayer = new Animation.Player();
    /** Graphical positions carried across a pending-decision split
     *  (for example an attacker held at a lunge border while its own
     *  advance choice is decided in a later submission). */
    private java.util.Map<String, Animation.Placed> animationCarry = java.util.Map.of();
    /** False only while replaying a save (its history already contains
     *  the auto-resolved ResolveDecision commands). */
    private boolean autoResolveSingleOption = true;

    private int version;
    private List<Command> cachedLegal;
    private int cachedLegalVersion = -1;
    private List<Action> cachedActions;
    private String cachedActionsKey;
    private Runnable listener = () -> {};

    GameController(DataLoader.LoadedData data, ScenarioDef scenario, long seed) {
        this.data = data;
        newGame(scenario, seed);
    }

    void setListener(Runnable listener) {
        this.listener = listener == null ? () -> {} : listener;
    }

    private void changed() {
        version++;
        listener.run();
    }

    // ------------------------------------------------------------- lifecycle

    void newGame(ScenarioDef newScenario, long newSeed) {
        newGame(newScenario, newSeed, controls, capHandicaps, historicalPlan);
    }

    /**
     * Starts a game with per-side control (Human / AI Normal / AI Hard;
     * both AI = spectator mode) and per-side CAP handicaps (base CAP
     * adjustment, explicitly labelled in the UI; it changes the scenario).
     */
    void newGame(ScenarioDef newScenario, long newSeed,
                 SideControl[] newControls, int[] newHandicaps) {
        newGame(newScenario, newSeed, newControls, newHandicaps, historicalPlan);
    }

    void newGame(ScenarioDef newScenario, long newSeed,
                 SideControl[] newControls, int[] newHandicaps,
                 boolean newHistoricalPlan) {
        this.controls = newControls.clone();
        this.capHandicaps = newHandicaps.clone();
        this.historicalPlan = newHistoricalPlan;
        this.scenario = withCapHandicap(newScenario, capHandicaps);
        this.seed = newSeed;
        this.rng = new SeededRng(newSeed);
        this.engine = new Engine(scenario, data.charts(), rng);
        aiPlayers = new AiPlayer[2];
        for (int i = 0; i < 2; i++) {
            if (controls[i].isAi()) {
                aiPlayers[i] = controls[i].difficulty() != com.roundshot.ai.AiDifficulty.NORMAL
                        ? new SearchAi(scenario.sides().get(i),
                                controls[i].difficulty(), newSeed,
                                AiWeights.defaults(), hintsFor(this.scenario), historicalPlan)
                        : new RoundshotAi(scenario.sides().get(i),
                                controls[i].difficulty(), newSeed,
                                AiWeights.defaults(), hintsFor(this.scenario), historicalPlan);
            }
        }
        aiStepRequested = false;
        animationPlayer.cancel();
        animationCarry = java.util.Map.of();
        this.history = new ArrayList<>();
        this.undoStack.clear();
        this.logLines = new ArrayList<>();
        this.lastError = null;
        this.selectedHex = null;
        this.selectedUnitId = null;
        this.selectedLeaderId = null;
        this.selectedBaggageId = null;
        this.hoverHex = null;
        clearActionSelection();
        logLines.add("New game: " + newScenario.name()
                + (newScenario.provisional() ? " (PROVISIONAL setup data)" : "")
                + ", " + newScenario.turns() + " game turns, seed " + newSeed
                + ".");
        for (GameEvent e : state().eventLog()) logLines.add(EventText.event(state(), e));
        changed();
    }

    GameState state() { return engine.state(); }
    ScenarioDef scenario() { return scenario; }
    ChartData charts() { return data.charts(); }
    DataLoader.LoadedData data() { return data; }
    List<ScenarioDef> scenarios() { return data.scenarios(); }
    long seed() { return seed; }
    List<String> logLines() { return List.copyOf(logLines); }
    String lastError() { return lastError; }
    Hex selectedHex() { return selectedHex; }
    Action armed() { return armed; }
    Category selectedCategory() { return selectedCategory; }
    Hex skirmishStepHex() { return skirmishStepHex; }
    Hex armedClickHex() { return armedClickHex; }

    /** Clears category / skirmish step / armed action (piece selection kept). */
    private void clearActionSelection() {
        armed = null;
        selectedCategory = null;
        skirmishStepHex = null;
        armedClickHex = null;
    }
    boolean canUndo() { return !undoStack.isEmpty(); }
    int historySize() { return history.size(); }

    Unit selectedUnit() {
        if (selectedUnitId == null) return null;
        try { return state().unitById(selectedUnitId); } catch (RuntimeException e) { return null; }
    }

    Leader selectedLeader() {
        if (selectedLeaderId == null) return null;
        try { return state().leaderById(selectedLeaderId); } catch (RuntimeException e) { return null; }
    }

    BaggageTrain selectedBaggage() {
        if (selectedBaggageId == null) return null;
        try { return state().baggageById(selectedBaggageId); } catch (RuntimeException e) { return null; }
    }

    int sideIndex(Side side) {
        int i = scenario.sides().indexOf(side);
        return i < 0 ? 0 : i;
    }

    private static AiHints hints() {
        if (hintsCache == null) hintsCache = AiHints.loadDefault();
        return hintsCache;
    }

    /**
     * The hints a game of this scenario plays with: the scenario's
     * embedded plan section when it carries one, the .hints file
     * otherwise (the fallback {@link AiHints#withEmbeddedPlan} applies).
     */
    private AiHints hintsFor(ScenarioDef def) {
        return hints().withEmbeddedPlan(def.name(), def.planLines());
    }

    /** Scenario copy with base CAP adjusted by the per-side handicaps. */
    private static ScenarioDef withCapHandicap(ScenarioDef base, int[] handicaps) {
        if (handicaps[0] == 0 && handicaps[1] == 0) return base;
        Map<Side, Integer> baseCap = new LinkedHashMap<>(base.baseCap());
        for (int i = 0; i < 2; i++) {
            Side side = base.sides().get(i);
            baseCap.put(side, Math.max(0,
                    baseCap.getOrDefault(side, 0) + handicaps[i]));
        }
        return new ScenarioDef(base.name(), base.turns(),
                base.firstSide(), base.provisional(), base.sides(), baseCap,
                base.terrain(), base.vpHexes(), base.ssrAssignments(),
                base.leaders(), base.units(), base.overstackHexes(),
                base.victoryGroups(), base.timeout(), base.immobile(),
                base.hillEffects(), base.impassableTerrain(), base.baggage(),
                base.terrainEffectOverrides(), base.capSchedule(),
                base.leaderMoveLimits(), base.fortifiedCityHexes(),
                base.ignoreEntrenchment(), base.vpHexGroups(), base.exitHexes(),
                base.ambushAchieved(), base.date(), base.subtitle(), base.background(),
                base.planLines());
    }

    SideControl controlFor(Side side) { return controls[sideIndex(side)]; }
    SideControl[] controls() { return controls.clone(); }
    int[] capHandicaps() { return capHandicaps.clone(); }
    boolean anyAi() { return controls[0].isAi() || controls[1].isAi(); }
    boolean spectator() { return controls[0].isAi() && controls[1].isAi(); }
    boolean historicalPlan() { return historicalPlan; }
    boolean historicalPlanAvailable(ScenarioDef forScenario) {
        return hints().hasHistoricalPlan(forScenario.name(), forScenario.sides());
    }

    /** Side that must decide next (pending decider, else active side). */
    Side decidingSide() {
        return state().pending() != null
                ? state().pending().decidingSide() : state().activeSide();
    }

    boolean isAiDeciding() {
        return state().phase() != GameState.Phase.GAME_OVER
                && controlFor(decidingSide()).isAi();
    }

    boolean aiPaused() { return aiPaused; }
    void setAiPaused(boolean paused) { aiPaused = paused; changed(); }
    int aiSpeedMillis() { return aiSpeedMillis; }
    void setAiSpeedMillis(int millis) { aiSpeedMillis = millis; }
    void requestAiStep() { aiStepRequested = true; }
    Animation.Speed animationSpeed() { return animationSpeed; }
    void setAnimationSpeed(Animation.Speed speed) {
        animationSpeed = speed == null ? Animation.Speed.NORMAL : speed;
        if (animationSpeed == Animation.Speed.OFF) animationPlayer.cancel();
        changed();
    }
    boolean animationPlaying() { return animationPlayer.playing(); }
    Animation.Step currentAnimationStep() { return animationPlayer.current(); }
    java.util.List<Animation.Placed> currentAnimationHeld() {
        if (animationPlayer.playing()) return animationPlayer.currentHeld();
        // Between decision submissions the attacker stays drawn at
        // the lunge border instead of snapping home.
        return java.util.List.copyOf(animationCarry.values());
    }
    java.util.List<Animation.MoraleHit> currentAnimationMorale() {
        return animationPlayer.currentMorale();
    }
    double animationProgress() { return animationPlayer.progress(); }
    /** Board timer tick; refreshes the UI when the script finishes. */
    void advanceAnimation(long dtMillis) {
        if (animationPlayer.advance(dtMillis)) changed();
    }
    void skipAnimationStep() {
        animationPlayer.skipCurrent();
        changed();
    }
    void finishAnimation() {
        if (animationPlayer.playing()) {
            animationPlayer.finishAll();
            changed();
        }
    }
    void setAnimationCueListener(Animation.CueListener listener) {
        animationPlayer.setCueListener(listener);
    }

    /**
     * Sound effects, injected by the frame only: headless tests,
     * fuzz and save-replay controllers never get one and stay
     * silent. Animation cues fire through the player (so Animations
     * Off is silent except the new-turn drumroll, a turn signal).
     */
    private SoundPlayer soundPlayer;

    void setSoundPlayer(SoundPlayer player) {
        this.soundPlayer = player;
        if (player != null) {
            animationPlayer.setCueListener(player::onCue);
        }
    }

    SoundPlayer soundPlayer() { return soundPlayer; }

    /** Drumroll for game start; called by the frame, not newGame,
     *  so scenario-list browsing and replay stay silent. */
    void playGameStartSound() {
        if (soundPlayer != null) soundPlayer.newTurn();
    }
    /** Test/render hook: start a script directly and seek within it. */
    void playAnimationForTest(Animation.Script script, double progress) {
        animationPlayer.start(script, Animation.Speed.NORMAL);
        animationPlayer.seek(progress);
    }

    boolean consumeAiStepRequest() {
        boolean requested = aiStepRequested;
        aiStepRequested = false;
        return requested;
    }
    int version() { return version; }

    /** Sidebar plan one-liners for AI sides (debugging/transparency). */
    List<String> aiPlanLines() {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            if (aiPlayers[i] != null) {
                lines.add(aiPlayers[i].planOneLiner(state()));
            }
        }
        return lines;
    }

    /**
     * Computes and submits one AI command synchronously (headless tests /
     * spectator stepping). The Swing UI computes on a background thread
     * instead and submits through {@link #submitAiCommand}.
     */
    boolean stepAi() { return stepAi(-1); }

    boolean stepAi(long budgetOverrideMillis) {
        if (!isAiDeciding()) return false;
        Side decider = decidingSide();
        AiPlayer player = aiPlayers[sideIndex(decider)];
        if (player == null) return false;
        List<Command> legal = legalCommands();
        if (legal.isEmpty()) return false;
        long budget = budgetOverrideMillis > 0 ? budgetOverrideMillis
                : state().pending() != null ? 400
                : controlFor(decider).difficulty().defaultBudgetMillis();
        Command choice = player.choose(state().copyForSimulation(), legal, budget);
        return submitAiCommand(choice).ok();
    }

    /**
     * Computes an AI command on a state copy (background-thread safe: the
     * AI player only reads the copy; plan cache is confined to this call
     * path because the scheduler serialises AI computation).
     */
    Command computeAiCommand(Side decider, GameState stateCopy,
                             List<Command> legal, long budgetMillis) {
        AiPlayer player = aiPlayers[sideIndex(decider)];
        if (player == null || legal.isEmpty()) return null;
        return player.choose(stateCopy, legal, budgetMillis);
    }

    /** Submits an AI-chosen command, highlighting its hex for the human. */
    SubmitResult submitAiCommand(Command choice) {
        Hex highlight = commandHex(choice);
        SubmitResult result = submit(choice);
        if (result.ok() && highlight != null) {
            selectedHex = highlight;
            changed();
        }
        return result;
    }

    /** Destination/target hex of a command, for AI-move highlighting. */
    Hex commandHex(Command command) {
        try {
            if (command instanceof Command.MoveUnit m) return m.path().get(m.path().size() - 1);
            if (command instanceof Command.Fire f) return f.targetHex();
            if (command instanceof Command.CloseCombat c) return c.targetHex();
            if (command instanceof Command.Charge c) return c.targetHex();
            if (command instanceof Command.Skirmish sk) return sk.targetHex();
            if (command instanceof Command.MoveLeader m) return m.path().get(m.path().size() - 1);
            if (command instanceof Command.MoveBaggage m) return m.path().get(m.path().size() - 1);
            if (command instanceof Command.EscapeUnit e) return state().unitById(e.unitId()).hex();
            if (command instanceof Command.Rally r) return state().unitById(r.unitId()).hex();
        } catch (RuntimeException ignored) { }
        return null;
    }

    // ------------------------------------------------------------- submission

    private static PhaseTracker phaseTrackerOf(AiPlayer player) {
        if (player instanceof RoundshotAi hm) return hm.phaseTracker();
        if (player instanceof SearchAi sa) return sa.phaseTracker();
        return null;
    }

    private Snapshot snapshot() {
        String[] phaseStates = new String[2];
        for (int i = 0; i < 2; i++) {
            PhaseTracker tracker = phaseTrackerOf(aiPlayers[i]);
            phaseStates[i] = tracker == null ? null : tracker.exportState();
        }
        return new Snapshot(state().copy(), rng.copy(), new ArrayList<>(history),
                new ArrayList<>(logLines), seed, scenario, phaseStates);
    }

    private void restore(Snapshot snap) {
        this.scenario = snap.scenario();
        this.seed = snap.seed();
        this.rng = snap.rng();
        this.engine = new Engine(snap.state(), snap.rng());
        this.history = new ArrayList<>(snap.history());
        this.logLines = new ArrayList<>(snap.logLines());
        if (snap.aiPhaseStates() != null) {
            for (int i = 0; i < 2; i++) {
                PhaseTracker tracker = phaseTrackerOf(aiPlayers[i]);
                if (tracker != null && snap.aiPhaseStates()[i] != null) {
                    tracker.importState(snap.aiPhaseStates()[i]);
                }
            }
        }
        // A remembered CAP-reduction follow-through belongs to the state
        // it was declared in; never let it fire after undo/redo.
        for (AiPlayer player : aiPlayers) {
            if (player instanceof SearchAi sa) sa.clearPendingReducedAction();
        }
        clearActionSelection();
    }

    /**
     * Submits a command through the engine; never throws for engine
     * rejections. A pending decision with exactly one legal option is
     * not presented as a choice (owner request): it is resolved
     * automatically as part of the same submission -- same undo
     * snapshot, same animation script -- with a log line naming the
     * forced option, and the ResolveDecision recorded in history so
     * save/replay reproduces it exactly. Multi-option decisions are
     * untouched. Applies to human and AI submissions alike.
     */
    SubmitResult submit(Command command) {
        // A new command never queues behind a playing animation: the
        // previous script finishes instantly (rapid input, fuzz, replay
        // stay safe; the UI locks buttons and board clicks skip instead).
        animationPlayer.finishAll();
        int turnBefore = state().turn();
        Snapshot before = snapshot();
        Side activeBefore = state().activeSide();
        List<GameEvent> events = new ArrayList<>();
        List<Command> chain = new ArrayList<>();
        List<String> autoLog = new ArrayList<>();
        Command next = command;
        while (next != null) {
            List<GameEvent> stepEvents;
            try {
                stepEvents = engine.submit(next);
            } catch (Exceptions.IllegalCommandException | Exceptions.UnknownDataException
                     | Exceptions.UnimplementedRuleException e) {
                restore(before);
                lastError = e.getMessage();
                logLines.add("Rejected (" + EventText.commandLabel(state(), command) + "): " + e.getMessage());
                changed();
                return new SubmitResult(false, List.of(), e.getMessage());
            }
            chain.add(next);
            events.addAll(stepEvents);
            next = null;
            PendingDecision pending = state().pending();
            if (autoResolveSingleOption && pending != null
                    && pending.options().size() == 1) {
                autoLog.add("Only one option (" + pending.description()
                        + "): " + pending.options().get(0)
                        + " -- chosen automatically.");
                next = new Command.ResolveDecision(0);
            }
        }
        undoStack.push(before);
        history.addAll(chain);
        lastError = null;
        clearActionSelection();
        for (GameEvent e : events) logLines.add(EventText.event(state(), e));
        logLines.addAll(autoLog);
        // Keep the selection only while it still belongs to the side to act.
        Unit u = selectedUnit();
        Leader l = selectedLeader();
        BaggageTrain b = selectedBaggage();
        if (u != null && (!u.alive() || !state().activeSide().equals(activeBefore))) {
            selectedUnitId = null;
            if (u.alive()) selectedHex = u.hex();
        }
        if (l != null && (!l.alive() || !state().activeSide().equals(activeBefore))) {
            selectedLeaderId = null;
            if (l.alive()) selectedHex = l.hex();
        }
        if (b != null && (!b.alive() || !state().activeSide().equals(activeBefore))) {
            selectedBaggageId = null;
            if (b.alive()) selectedHex = b.hex();
        }
        if (animationSpeed != Animation.Speed.OFF) {
            Animation.Script script = Animation.build(command, events,
                    before.state(), state(), animationCarry);
            animationPlayer.start(script, animationSpeed);
            // Keep graphical positions only while a decision split
            // is in flight; otherwise the board is simply final.
            animationCarry = state().pending() != null
                    ? script.endPositions() : java.util.Map.of();
        } else {
            animationCarry = java.util.Map.of();
        }
        if (soundPlayer != null && state().turn() > turnBefore
                && state().phase() != GameState.Phase.GAME_OVER) {
            soundPlayer.newTurn();
        }
        changed();
        return new SubmitResult(true, events, null);
    }

    /**
     * If the current state already waits on a single-option decision
     * (e.g. an old save), resolve it now through the normal submit
     * path. Returns true when a decision was auto-resolved.
     */
    boolean autoResolveSingleOptionIfNeeded() {
        PendingDecision pending = state().pending();
        if (pending == null || pending.options().size() != 1) return false;
        String note = "Only one option (" + pending.description()
                + "): " + pending.options().get(0)
                + " -- chosen automatically.";
        boolean ok = submit(new Command.ResolveDecision(0)).ok();
        if (ok) logLines.add(note);
        return ok;
    }

    private SubmitResult aiGuard() {
        return new SubmitResult(false, List.of(),
                decidingSide() + " is AI-controlled; please wait for the AI.");
    }

    /** Keyboard shortcut 1-9: pick a pending-decision option by index. */
    boolean choosePendingOption(int index) {
        PendingDecision pending = state().pending();
        if (pending == null || isAiDeciding() || animationPlaying()) {
            return false;
        }
        if (index < 0 || index >= pending.options().size()) return false;
        resolveDecision(index);
        return true;
    }

    SubmitResult endTurn() { return endTurn(false); }

    /**
     * Ends the human side's turn, optionally spending 1 of its remaining
     * current CAP on a seize attempt first. There is no separate seize
     * phase or opponent answer: both are the one engine command the
     * player picks between when the End Turn button is marked
     * "Seize Initiative Possible".
     */
    SubmitResult endTurn(boolean attemptSeize) {
        return isAiDeciding() ? aiGuard()
                : submit(new Command.EndTurn(attemptSeize));
    }

    /** Everything the end-turn choice dialog shows, from the engine. */
    record SeizeInfo(Side challenger, Side holder,
                     String challengerCommander, int challengerRating,
                     String holderCommander, int holderRating,
                     int capAvailable, int attemptsUsed, int attemptsLimit,
                     double successProbability) {
        int attemptsLeft() { return attemptsLimit - attemptsUsed; }
    }

    /** Engine eligibility for a seize attempt by the active side now. */
    boolean canAttemptSeize() { return engine.canAttemptSeize(); }

    /**
     * True exactly while a human active side meets every seize criterion.
     * Recomputed on every refresh, so the End Turn marking appears and
     * disappears live as CAP is spent (spending the last CAP removes it;
     * undoing that action brings it back).
     */
    boolean seizePossibleForHuman() {
        return !isAiDeciding() && canAttemptSeize();
    }

    String seizeIneligibilityReason() { return engine.seizeIneligibilityReason(); }

    /** Seize dialog data, or null when no attempt is legal now. */
    SeizeInfo seizeInfo() {
        if (!canAttemptSeize()) return null;
        GameState state = state();
        Side challenger = state.activeSide();
        Side holder = state.initiativeHolder();
        Leader challengerAc = state.armyCommander(challenger);
        Leader holderAc = state.armyCommander(holder);
        return new SeizeInfo(challenger, holder,
                challengerAc.name().replace('_', ' '), challengerAc.rating(),
                holderAc == null ? null : holderAc.name().replace('_', ' '),
                holderAc == null ? 0 : holderAc.rating(),
                state.capAvailable(), state.seizeAttemptsUsed(challenger),
                challengerAc.rating(), engine.seizeSuccessProbability());
    }
    SubmitResult resolveDecision(int optionIndex) {
        return isAiDeciding() ? aiGuard()
                : submit(new Command.ResolveDecision(optionIndex));
    }

    boolean undo() {
        animationPlayer.cancel();
        animationCarry = java.util.Map.of();
        if (undoStack.isEmpty()) return false;
        Snapshot snap = undoStack.pop();
        restore(snap);
        lastError = null;
        selectedUnitId = null;
        selectedLeaderId = null;
        selectedBaggageId = null;
        logLines.add("Undid the last command. (" + history.size() + " command(s) in the game so far.)");
        changed();
        return true;
    }

    // ------------------------------------------------------------- legal commands / actions

    List<Command> legalCommands() {
        if (cachedLegal != null && cachedLegalVersion == version) return cachedLegal;
        try {
            cachedLegal = engine.legalCommands();
            legalCommandsError = null;
        } catch (RuntimeException e) {
            // Enumeration can hit an unknown chart value (e.g. rally CAP cost).
            cachedLegal = List.of();
            legalCommandsError = e.getMessage();
        }
        cachedLegalVersion = version;
        return cachedLegal;
    }

    String legalCommandsError() { return legalCommandsError; }

    boolean canEndTurn() {
        return legalCommands().stream().anyMatch(c -> c instanceof Command.EndTurn);
    }

    /** Legal actions for the currently selected unit/leader (cached per state version). */
    List<Action> actionsForSelection() {
        String key = version + "|" + selectedUnitId + "|" + selectedLeaderId + "|" + selectedBaggageId;
        if (cachedActions != null && key.equals(cachedActionsKey)) return cachedActions;
        List<Action> actions = computeActions();
        cachedActions = actions;
        cachedActionsKey = key;
        return actions;
    }

    /** Actions grouped by groupKey, in display order; each group holds path variants. */
    Map<String, List<Action>> actionGroups() {
        Map<String, List<Action>> groups = new LinkedHashMap<>();
        for (Action a : actionsForSelection()) {
            groups.computeIfAbsent(a.groupKey(), k -> new ArrayList<>()).add(a);
        }
        return groups;
    }

    List<List<Action>> actionGroupsAt(Hex hex) {
        List<List<Action>> out = new ArrayList<>();
        if (hex == null) return out;
        for (List<Action> group : actionGroups().values()) {
            if (hex.equals(group.get(0).boardHex())) out.add(group);
        }
        return out;
    }

    /** Legal actions of the selected piece in one category. */
    List<Action> actionsInCategory(Category category) {
        List<Action> out = new ArrayList<>();
        for (Action a : actionsForSelection()) {
            if (a.category() == category) out.add(a);
        }
        return out;
    }

    /**
     * The canonical action among same-kind candidates for one destination
     * hex: shortest path, then fewest path steps adjacent to a living
     * enemy unit, then label. Every map interaction that picks an action
     * for a hex — highlight, hover preview, arming in the explicit flow
     * and the click flow — uses this one action per destination, so the
     * route previewed is the route executed. (The side-panel action list
     * still shows every path variant; Cycle path still cycles them.)
     */
    private Action canonicalAction(List<Action> candidates) {
        Action best = null;
        for (Action a : candidates) {
            if (best == null || compareCanonical(a, best) < 0) best = a;
        }
        return best;
    }

    private int compareCanonical(Action a, Action b) {
        int c = Integer.compare(a.path().size(), b.path().size());
        if (c != 0) return c;
        c = Integer.compare(enemyAdjacentSteps(a), enemyAdjacentSteps(b));
        if (c != 0) return c;
        return a.label().compareTo(b.label());
    }

    /** Path steps that border a living enemy unit (of the side not acting). */
    private int enemyAdjacentSteps(Action action) {
        if (action.path().isEmpty()) return 0;
        GameState state = state();
        int count = 0;
        for (Hex step : action.path()) {
            for (Unit u : state.units()) {
                if (u.alive() && !u.side().equals(state.activeSide())
                        && HexGrid.adjacent(step, u.hex())) {
                    count++;
                    break;
                }
            }
        }
        return count;
    }

    /**
     * The click-flow action for a hex, or null: with a piece selected and
     * no action category chosen, a unit offers its MOVE destinations and
     * FIRE targets, and a leader its leader-move destinations, for direct
     * execution by a single board click. Every other action kind stays in
     * the explicit category flow.
     */
    Action clickFlowAction(Hex hex) {
        if (hex == null || selectedCategory != null || armed != null) return null;
        boolean leader = selectedLeader() != null;
        if (!leader && selectedUnit() == null) return null;
        List<Action> matches = new ArrayList<>();
        for (Action a : actionsForSelection()) {
            if (!hex.equals(a.boardHex())) continue;
            if (leader ? a.kind() == ActionKind.LEADER_MOVE
                    : a.kind() == ActionKind.MOVE || a.kind() == ActionKind.FIRE) {
                matches.add(a);
            }
        }
        return canonicalAction(matches);
    }

    /**
     * The action a board hover over {@code hex} previews, or null: with a
     * category chosen, the canonical action of that category for the hex;
     * with none chosen, the click-flow action. Skirmish categories keep
     * their two-step hover (handled by the board from the step hexes).
     */
    Action hoverAction(Hex hex) {
        if (hex == null) return null;
        if (selectedCategory != null) {
            if (isSkirmishCategory(selectedCategory)) return null;
            List<Action> matches = new ArrayList<>();
            for (Action a : actionsInCategory(selectedCategory)) {
                if (hex.equals(a.boardHex())) matches.add(a);
            }
            return canonicalAction(matches);
        }
        return clickFlowAction(hex);
    }

    /** The action the current board hover previews, or null. */
    Action hoverAction() {
        return hoverHex == null ? null : hoverAction(hoverHex);
    }

    /** Preview text for the hovered action (the armed preview text of that action). */
    String hoverPreviewText() {
        Action a = hoverAction();
        return a == null ? "" : previewTextFor(a);
    }

    /**
     * Records the board hover hex (BoardPanel reports it). Not a state
     * change — the version-keyed caches stay valid; the listener runs
     * only when the previewed action actually changes, so the side panel
     * can show the hover preview.
     */
    void setHoverHex(Hex hex) {
        if (java.util.Objects.equals(hex, hoverHex)) return;
        Action before = hoverAction();
        hoverHex = hex;
        if (!java.util.Objects.equals(before, hoverAction())) listener.run();
    }

    /**
     * Category buttons for the selected piece: one per category with at
     * least one legal action, in Category order. The label carries the CAP
     * cost when every action in the category costs the same.
     */
    List<CategoryInfo> categories() {
        List<CategoryInfo> out = new ArrayList<>();
        if (isAiDeciding()) return out;
        for (Category category : Category.values()) {
            List<Action> actions = actionsInCategory(category);
            if (actions.isEmpty()) continue;
            Integer cost = actions.get(0).capCost();
            boolean uniform = cost != null
                    && actions.stream().allMatch(a -> cost.equals(a.capCost()));
            String label = category.displayName()
                    + (uniform ? " (" + cost + " CAP)" : "");
            out.add(new CategoryInfo(category, label, actions.size()));
        }
        return out;
    }

    boolean isSkirmishCategory(Category category) {
        return category == Category.SKIRMISH_MOVE_FIRE
                || category == Category.SKIRMISH_FIRE_MOVE;
    }

    /** First map click of a skirmish action (move hex or fire target). */
    private Hex skirmishFirstHex(Action action) {
        Command.Skirmish sk = (Command.Skirmish) action.command();
        Hex step = sk.path().isEmpty() ? selectedUnit().hex() : sk.path().get(0);
        return sk.fireFirst() ? sk.targetHex() : step;
    }

    /** Second map click of a skirmish action (fire target or move hex). */
    private Hex skirmishSecondHex(Action action) {
        Command.Skirmish sk = (Command.Skirmish) action.command();
        Hex step = sk.path().isEmpty() ? selectedUnit().hex() : sk.path().get(0);
        return sk.fireFirst() ? step : sk.targetHex();
    }

    /**
     * Hexes to highlight, mapped to the action kind (for colour). With a
     * category chosen, that category's hexes (for skirmish the first-step
     * hexes, then the second-step hexes once the first step is picked;
     * they stay visible while an action is armed so another hex can be
     * clicked to re-arm). With no category chosen, the click-flow hexes
     * of the selected piece: a unit's MOVE destinations and FIRE targets,
     * or a leader's leader-move destinations.
     */
    Map<Hex, ActionKind> highlightKinds() {
        Map<Hex, ActionKind> out = new LinkedHashMap<>();
        if (selectedCategory == null) {
            boolean leader = selectedLeader() != null;
            if (!leader && selectedUnit() == null) return out;
            for (Action a : actionsForSelection()) {
                boolean clickFlow = leader
                        ? a.kind() == ActionKind.LEADER_MOVE
                        : a.kind() == ActionKind.MOVE || a.kind() == ActionKind.FIRE;
                if (clickFlow && a.boardHex() != null) {
                    out.putIfAbsent(a.boardHex(), a.kind());
                }
            }
            return out;
        }
        for (Action a : actionsInCategory(selectedCategory)) {
            Hex hex;
            if (isSkirmishCategory(selectedCategory)) {
                if (skirmishStepHex == null) {
                    hex = skirmishFirstHex(a);
                } else {
                    if (!skirmishStepHex.equals(skirmishFirstHex(a))) continue;
                    hex = skirmishSecondHex(a);
                }
            } else {
                hex = a.boardHex();
            }
            if (hex != null) out.putIfAbsent(hex, a.kind());
        }
        return out;
    }

    /**
     * Chooses an action category (side-panel button). Choosing the current
     * category again disarms it. Rally / CAP reduction with a single legal
     * action execute immediately (no destination to pick); Escape arms
     * directly (its hex is the piece's own). Everything else waits for a
     * map click on a highlighted hex.
     */
    boolean selectCategory(Category category) {
        if (isAiDeciding() || animationPlaying()) return false;
        List<Action> actions = actionsInCategory(category);
        if (actions.isEmpty()) return false;
        if (category == selectedCategory) {
            clearActionSelection();
            changed();
            return true;
        }
        clearActionSelection();
        selectedCategory = category;
        if ((category == Category.RALLY || category == Category.CAP_REDUCTION)
                && actions.size() == 1) {
            submit(actions.get(0).command());
            return true;
        }
        if (category == Category.ESCAPE) {
            armed = actions.get(0);
            armedClickHex = armed.boardHex();
            if (armed.boardHex() != null) selectedHex = armed.boardHex();
        }
        changed();
        return true;
    }

    private List<Action> computeActions() {
        List<Action> out = new ArrayList<>();
        GameState state = state();
        if (state.phase() != GameState.Phase.ACTIVATION || state.pending() != null) return out;
        Unit unit = selectedUnit();
        Leader leader = selectedLeader();
        BaggageTrain baggage = selectedBaggage();
        if (unit != null) {
            if (!unit.alive() || !unit.side().equals(state.activeSide()) || unit.actedThisTurn()) return out;
            computeUnitActions(unit, out);
        } else if (leader != null) {
            if (!leader.alive() || !leader.side().equals(state.activeSide()) || leader.actedThisTurn()) return out;
            computeLeaderActions(leader, out);
        } else if (baggage != null) {
            if (!baggage.alive() || !baggage.side().equals(state.activeSide())
                    || baggage.actedThisTurn()) return out;
            computeBaggageActions(baggage, out);
        } else {
            return out;
        }
        out.sort(Comparator.comparingInt((Action a) -> a.kind().ordinal())
                .thenComparing(a -> a.boardHex() == null ? "" : HexGrid.label(a.boardHex()))
                .thenComparingInt(a -> a.path().size())
                .thenComparing(Action::label));
        return out;
    }

    private void computeUnitActions(Unit unit, List<Action> out) {
        GameState state = state();
        Set<List<Hex>> enumeratedMovePaths = new HashSet<>();
        for (Command c : legalCommands()) {
            if (c instanceof Command.MoveUnit m && m.unitId() == unit.id()) {
                enumeratedMovePaths.add(m.path());
                out.add(moveAction(unit, m));
            } else if (c instanceof Command.EscapeUnit esc && esc.unitId() == unit.id()) {
                out.add(new Action(ActionKind.ESCAPE, esc, unit.hex(), List.of(),
                        "Escape off the map via " + HexGrid.label(unit.hex())
                                + " (Move action)" + costSuffix("MOVE", unit),
                        "ESCAPE|" + HexGrid.label(unit.hex()), effectiveCap("MOVE", unit)));
            } else if (c instanceof Command.Fire f && f.unitId() == unit.id()) {
                out.add(new Action(ActionKind.FIRE, f, f.targetHex(), List.of(),
                        "Fire at " + HexGrid.label(f.targetHex()) + costSuffix("FIRE", unit),
                        "FIRE|" + HexGrid.label(f.targetHex()), effectiveCap("FIRE", unit)));
            } else if (c instanceof Command.CloseCombat cc && cc.unitId() == unit.id()) {
                out.add(new Action(ActionKind.CLOSE, cc, cc.targetHex(), List.of(),
                        "Close combat into " + HexGrid.label(cc.targetHex()) + costSuffix("CLOSE", unit),
                        "CLOSE|" + HexGrid.label(cc.targetHex()), effectiveCap("CLOSE", unit)));
            } else if (c instanceof Command.Charge ch && ch.unitId() == unit.id()) {
                out.add(new Action(ActionKind.CHARGE, ch, ch.targetHex(), ch.path(),
                        "Charge " + HexGrid.label(ch.targetHex()) + " via "
                                + EventText.pathLabel(ch.path()) + costSuffix("CHARGE", unit),
                        "CHARGE|" + HexGrid.label(ch.targetHex()), effectiveCap("CHARGE", unit)));
            } else if (c instanceof Command.Skirmish sk && sk.unitId() == unit.id()) {
                Hex step = sk.path().isEmpty() ? unit.hex() : sk.path().get(0);
                out.add(new Action(ActionKind.SKIRMISH, sk, sk.targetHex(), sk.path(),
                        "Skirmish " + (sk.fireFirst() ? "fire first" : "move first") + ": "
                                + (sk.fireFirst()
                                        ? "fire at " + HexGrid.label(sk.targetHex())
                                                + ", then move to " + HexGrid.label(step)
                                        : "move to " + HexGrid.label(step)
                                                + ", then fire at " + HexGrid.label(sk.targetHex()))
                                + costSuffix("SKIRMISH", unit),
                        "SKIRMISH|" + HexGrid.label(sk.targetHex()) + "|" + HexGrid.label(step)
                                + "|" + sk.fireFirst(), effectiveCap("SKIRMISH", unit)));
            } else if (c instanceof Command.Rally r && r.unitId() == unit.id()) {
                out.add(rallyAction(r));
            } else if (c instanceof Command.UseCapReduction u && u.unitId() == unit.id()) {
                out.add(new Action(ActionKind.CAP_REDUCTION, u, unit.hex(), List.of(),
                        "Declare CAP reduction for this unit (next action -1 CAP)",
                        "CAP_REDUCTION|" + unit.id(), null));
            }
        }
        // Alternative move paths to the same destinations (engine trial decides).
        Integer allowance = charts().movementOrNull(unit.type());
        if (allowance != null && allowance >= 1 && allowance <= 5
                && affordable("MOVE", unit)) {
            for (List<Hex> path : simplePaths(unit.hex(), allowance)) {
                if (enumeratedMovePaths.contains(path)) continue;
                Command.MoveUnit candidate = new Command.MoveUnit(unit.id(), path);
                if (trialLegal(candidate)) out.add(moveAction(unit, candidate));
            }
        }
    }

    private void computeLeaderActions(Leader leader, List<Action> out) {
        Set<List<Hex>> enumerated = new HashSet<>();
        for (Command c : legalCommands()) {
            if (c instanceof Command.MoveLeader m && m.leaderId() == leader.id()) {
                enumerated.add(m.path());
                out.add(leaderMoveAction(leader, m));
            } else if (c instanceof Command.Rally r && r.leaderId() == leader.id()) {
                out.add(rallyAction(r));
            }
        }
        for (List<Hex> path : simplePaths(leader.hex(), Engine.LEADER_MOVE_ALLOWANCE)) {
            if (enumerated.contains(path)) continue;
            Command.MoveLeader candidate = new Command.MoveLeader(leader.id(), path);
            if (trialLegal(candidate)) out.add(leaderMoveAction(leader, candidate));
        }
    }

    private void computeBaggageActions(BaggageTrain baggage, List<Action> out) {
        Integer cost = charts().actionCapOrNull("BAGGAGE_MOVE");
        String suffix = cost == null ? " (CAP cost unknown)" : " (" + cost + " CAP)";
        for (Command c : legalCommands()) {
            if (c instanceof Command.MoveBaggage m && m.baggageId() == baggage.id()) {
                Hex dest = m.path().get(m.path().size() - 1);
                out.add(new Action(ActionKind.BAGGAGE_MOVE, m, dest, m.path(),
                        "Move baggage train to " + HexGrid.label(dest) + " via "
                                + EventText.pathLabel(m.path()) + suffix,
                        "BAGGAGE_MOVE|" + HexGrid.label(dest), cost));
            }
        }
    }

    private Action moveAction(Unit unit, Command.MoveUnit m) {
        Hex dest = m.path().get(m.path().size() - 1);
        return new Action(ActionKind.MOVE, m, dest, m.path(),
                "Move to " + HexGrid.label(dest) + " via " + EventText.pathLabel(m.path())
                        + costSuffix("MOVE", unit),
                "MOVE|" + HexGrid.label(dest), effectiveCap("MOVE", unit));
    }

    private Action leaderMoveAction(Leader leader, Command.MoveLeader m) {
        Hex dest = m.path().get(m.path().size() - 1);
        return new Action(ActionKind.LEADER_MOVE, m, dest, m.path(),
                "Move leader to " + HexGrid.label(dest) + " via " + EventText.pathLabel(m.path()),
                "LEADER_MOVE|" + HexGrid.label(dest), 0);
    }

    private Action rallyAction(Command.Rally r) {
        Unit unit = state().unitById(r.unitId());
        Leader leader = state().leaderById(r.leaderId());
        Integer cost = leader.charismatic() ? 0 : charts().actionCapOrNull("RALLY");
        return new Action(ActionKind.RALLY, r, unit.hex(), List.of(),
                "Rally " + EventText.unitName(state(), r.unitId())
                        + " with " + EventText.leaderName(state(), r.leaderId())
                        + " (+1 MP)",
                "RALLY|" + r.leaderId() + "|" + r.unitId(), cost);
    }

    /** CAP cost as shown in the UI (SSR/trait overrides and CAP reduction applied). */
    private Integer effectiveCap(String action, Unit unit) {
        Integer cost = InfoText.actionCap(state(), action, unit);
        if (cost == null) return null;
        if (state().capReductionUnitId() != null && state().capReductionUnitId() == unit.id()) {
            return Math.max(0, cost - 1);
        }
        return cost;
    }

    private String costSuffix(String action, Unit unit) {
        Integer cost = effectiveCap(action, unit);
        return cost == null ? " (CAP cost unknown)" : " (" + cost + " CAP)";
    }

    private boolean affordable(String action, Unit unit) {
        Integer cost = effectiveCap(action, unit);
        if (cost == null) return true; // let the engine trial decide / refuse
        return state().capAvailable() >= cost;
    }

    private List<Hex> enemyHexes(Side side) {
        Set<Hex> hexes = new HashSet<>();
        for (Unit u : state().units()) {
            if (u.alive() && !u.side().equals(side)) hexes.add(u.hex());
        }
        List<Hex> out = new ArrayList<>(hexes);
        out.sort(Comparator.comparing(HexGrid::label));
        return out;
    }

    /** All simple (non-revisiting) paths of length 1..maxLength from start. Geometry only. */
    static List<List<Hex>> simplePaths(Hex start, int maxLength) {
        List<List<Hex>> out = new ArrayList<>();
        Deque<List<Hex>> stack = new ArrayDeque<>();
        for (Hex n : HexGrid.neighbors(start)) stack.push(List.of(n));
        while (!stack.isEmpty()) {
            List<Hex> path = stack.pop();
            out.add(path);
            if (path.size() >= maxLength) continue;
            Hex at = path.get(path.size() - 1);
            for (Hex n : HexGrid.neighbors(at)) {
                if (n.equals(start) || path.contains(n)) continue;
                List<Hex> next = new ArrayList<>(path);
                next.add(n);
                stack.push(next);
            }
        }
        return out;
    }

    /** True if the engine accepts this command on a copied state/RNG. No side effects. */
    boolean trialLegal(Command candidate) {
        try {
            Engine copy = new Engine(state().copy(), rng.copy());
            copy.submit(candidate);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ------------------------------------------------------------- selection / clicking

    void selectUnit(int unitId) {
        Unit u = state().unitById(unitId);
        selectedUnitId = unitId;
        selectedLeaderId = null;
        selectedBaggageId = null;
        selectedHex = u.hex();
        clearActionSelection();
        changed();
    }

    void selectLeader(int leaderId) {
        Leader l = state().leaderById(leaderId);
        selectedLeaderId = leaderId;
        selectedUnitId = null;
        selectedBaggageId = null;
        selectedHex = l.hex();
        clearActionSelection();
        changed();
    }

    void selectBaggage(int baggageId) {
        BaggageTrain b = state().baggageById(baggageId);
        selectedBaggageId = baggageId;
        selectedUnitId = null;
        selectedLeaderId = null;
        selectedHex = b.hex();
        clearActionSelection();
        changed();
    }

    void clearSelection() {
        selectedUnitId = null;
        selectedLeaderId = null;
        selectedBaggageId = null;
        clearActionSelection();
        changed();
    }

    /** Arms a complete action directly (tests / scripted paths). */
    void armAction(Action action) {
        clearActionSelection();
        if (action == null) {
            changed();
            return;
        }
        selectedCategory = action.category();
        if (isSkirmishCategory(selectedCategory)) {
            skirmishStepHex = skirmishFirstHex(action);
        }
        armed = action;
        armedClickHex = action.boardHex();
        if (action.boardHex() != null) selectedHex = action.boardHex();
        changed();
    }

    private void armFromMap(Action action, Hex clickHex) {
        armed = action;
        armedClickHex = clickHex;
        selectedHex = clickHex;
        changed();
    }

    /**
     * Backs out one step: armed action first (category and skirmish first
     * step stay, so another destination can be clicked), then the skirmish
     * first step, then the category itself. Esc / Cancel. (A board
     * right-click instead clears the whole selection at once.)
     */
    void cancelArmed() {
        if (armed != null) {
            armed = null;
            armedClickHex = null;
        } else if (skirmishStepHex != null) {
            skirmishStepHex = null;
        } else {
            selectedCategory = null;
        }
        changed();
    }

    /**
     * Variants of the armed action the player can cycle through: path
     * variants to the same destination, or (Rally) the units that could be
     * rallied in the same hex.
     */
    List<Action> armedVariants() {
        if (armed == null) return List.of();
        List<Action> out = new ArrayList<>();
        for (Action a : actionsInCategory(armed.category())) {
            boolean same = isSkirmishCategory(armed.category())
                    ? a.groupKey().equals(armed.groupKey())
                    : a.boardHex() != null && a.boardHex().equals(armed.boardHex());
            if (same) out.add(a);
        }
        return out.isEmpty() ? List.of(armed) : out;
    }

    /** Cycles the armed action among its variants. */
    boolean cycleArmedPath() {
        if (armed == null) return false;
        List<Action> variants = armedVariants();
        if (variants.size() <= 1) return false;
        int i = variants.indexOf(armed);
        armed = variants.get((i + 1) % variants.size());
        changed();
        return true;
    }

    int armedVariantCount() {
        return armed == null ? 0 : armedVariants().size();
    }

    int armedVariantIndex() {
        return armed == null ? -1 : armedVariants().indexOf(armed);
    }

    SubmitResult confirmArmed() {
        if (isAiDeciding()) return aiGuard();
        if (armed == null) return new SubmitResult(false, List.of(), "No action armed.");
        return submit(armed.command());
    }

    /**
     * Board click handling, shared by the mouse listener and the smoke test.
     * Returns a short description of what happened.
     */
    String clickHex(Hex hex) {
        if (hex == null) return "No hex.";
        GameState state = state();
        if (isAiDeciding()) {
            // Inspection only while the AI decides; never answer for it.
            selectedHex = hex;
            selectFirstPieceAt(hex, false);
            changed();
            return "Inspecting " + HexGrid.label(hex) + " (AI to act).";
        }
        PendingDecision pending = state().pending();
        if (pending != null) {
            for (int i = 0; i < pending.options().size(); i++) {
                if (hex.equals(EventText.decisionOptionHex(pending, i))) {
                    selectedHex = hex;
                    SubmitResult r = resolveDecision(i);
                    return r.ok() ? "Resolved decision: " + pending.options().get(i)
                            : "Decision rejected: " + r.error();
                }
            }
            selectedHex = hex;
            changed();
            return "Inspecting " + HexGrid.label(hex) + " (decision still pending).";
        }
        if (state.phase() != GameState.Phase.ACTIVATION) {
            selectedHex = hex;
            selectFirstPieceAt(hex, false);
            changed();
            return "Inspecting " + HexGrid.label(hex) + ".";
        }
        if (armed != null && hex.equals(armedClickHex)) {
            String label = armed.label();
            SubmitResult r = confirmArmed();
            return r.ok() ? "Executed: " + label : "Rejected: " + r.error();
        }
        if (selectedCategory == null) {
            // Click flow: a highlighted move/fire hex of the selected
            // piece executes at once (no arm/confirm step). Any other
            // hex falls through to piece selection below — including a
            // friendly-occupied hex that is not a destination.
            Action flow = clickFlowAction(hex);
            if (flow != null) {
                String label = flow.label();
                SubmitResult r = submit(flow.command());
                return r.ok() ? "Executed: " + label : "Rejected: " + r.error();
            }
        }
        if (selectedCategory != null) {
            String handled = clickCategoryHex(hex);
            if (handled != null) return handled;
        }
        // Select / cycle pieces in the clicked hex.
        selectedHex = hex;
        clearActionSelection();
        String what = cyclePieceAt(hex);
        changed();
        return what;
    }

    /**
     * Map click while an action category is chosen: arms the action for the
     * clicked highlighted hex (re-arming if one was already armed), or
     * advances the two-step skirmish choice. Returns null when the hex is
     * not part of the category choice, so the caller falls through to piece
     * selection (which resets the category).
     */
    private String clickCategoryHex(Hex hex) {
        List<Action> actions = actionsInCategory(selectedCategory);
        if (isSkirmishCategory(selectedCategory)) {
            boolean moveFirst = selectedCategory == Category.SKIRMISH_MOVE_FIRE;
            if (skirmishStepHex != null) {
                for (Action a : actions) {
                    if (skirmishStepHex.equals(skirmishFirstHex(a))
                            && hex.equals(skirmishSecondHex(a))) {
                        armFromMap(a, hex);
                        return "Armed: " + a.label() + " (click again or Confirm to execute).";
                    }
                }
            }
            List<Action> matching = new ArrayList<>();
            for (Action a : actions) {
                if (hex.equals(skirmishFirstHex(a))) matching.add(a);
            }
            if (matching.isEmpty()) return null;
            skirmishStepHex = hex;
            if (matching.size() == 1) {
                armFromMap(matching.get(0), hex);
                return "Armed: " + matching.get(0).label()
                        + " (click again or Confirm to execute).";
            }
            armed = null;
            armedClickHex = null;
            selectedHex = hex;
            changed();
            return selectedCategory.displayName() + ": "
                    + (moveFirst ? "moving to " : "firing at ") + HexGrid.label(hex)
                    + " - now click a highlighted "
                    + (moveFirst ? "fire target." : "move destination.");
        }
        List<Action> matches = new ArrayList<>();
        for (Action a : actions) {
            if (hex.equals(a.boardHex())) matches.add(a);
        }
        Action canonical = canonicalAction(matches);
        if (canonical != null) {
            armFromMap(canonical, hex);
            return "Armed: " + canonical.label() + " (click again or Confirm to execute).";
        }
        return null;
    }

    /** Pieces at a hex, active side's un-acted pieces first. Entries are "U<id>", "L<id>", "B<id>". */
    List<String> piecesAt(Hex hex) {
        List<String> out = new ArrayList<>();
        List<Unit> units = new ArrayList<>(state().aliveUnitsAt(hex));
        List<Leader> leaders = new ArrayList<>(state().aliveLeadersAt(hex));
        List<BaggageTrain> trains = new ArrayList<>(state().aliveBaggageAt(hex));
        Comparator<Unit> unitOrder = Comparator
                .comparingInt((Unit u) -> piecePriority(u.side(), u.actedThisTurn()))
                .thenComparingInt(Unit::id);
        Comparator<Leader> leaderOrder = Comparator
                .comparingInt((Leader l) -> piecePriority(l.side(), l.actedThisTurn()))
                .thenComparingInt(Leader::id);
        units.sort(unitOrder);
        leaders.sort(leaderOrder);
        // Interleave by priority: units and leaders of the active side first.
        List<String> active = new ArrayList<>();
        List<String> rest = new ArrayList<>();
        for (Unit u : units) {
            (piecePriority(u.side(), u.actedThisTurn()) == 0 ? active : rest).add("U" + u.id());
        }
        for (Leader l : leaders) {
            (piecePriority(l.side(), l.actedThisTurn()) == 0 ? active : rest).add("L" + l.id());
        }
        trains.sort(Comparator
                .comparingInt((BaggageTrain b) -> piecePriority(b.side(), b.actedThisTurn()))
                .thenComparingInt(BaggageTrain::id));
        for (BaggageTrain b : trains) {
            (piecePriority(b.side(), b.actedThisTurn()) == 0 ? active : rest).add("B" + b.id());
        }
        out.addAll(active);
        out.addAll(rest);
        return out;
    }

    private int piecePriority(Side side, boolean acted) {
        if (side.equals(state().activeSide()) && !acted
                && state().phase() == GameState.Phase.ACTIVATION && state().pending() == null) return 0;
        if (side.equals(state().activeSide())) return 1;
        return 2;
    }

    private boolean selectFirstPieceAt(Hex hex, boolean notify) {
        List<String> pieces = piecesAt(hex);
        if (pieces.isEmpty()) {
            selectedUnitId = null;
            selectedLeaderId = null;
            selectedBaggageId = null;
            return false;
        }
        applyPieceSelection(pieces.get(0));
        return true;
    }

    private String cyclePieceAt(Hex hex) {
        List<String> pieces = piecesAt(hex);
        if (pieces.isEmpty()) {
            selectedUnitId = null;
            selectedLeaderId = null;
            selectedBaggageId = null;
            return "Selected empty hex " + HexGrid.label(hex) + ".";
        }
        String current = selectedUnitId != null ? "U" + selectedUnitId
                : selectedLeaderId != null ? "L" + selectedLeaderId
                : selectedBaggageId != null ? "B" + selectedBaggageId : null;
        int i = current == null ? -1 : pieces.indexOf(current);
        String next = pieces.get((i + 1) % pieces.size());
        applyPieceSelection(next);
        return "Selected " + (next.startsWith("U")
                ? EventText.unitName(state(), Integer.parseInt(next.substring(1)))
                : next.startsWith("B")
                        ? EventText.baggageName(state(), Integer.parseInt(next.substring(1)))
                        : EventText.leaderName(state(), Integer.parseInt(next.substring(1))))
                + " at " + HexGrid.label(hex)
                + (pieces.size() > 1 ? " (click the hex again to cycle the stack)." : ".");
    }

    private void applyPieceSelection(String piece) {
        int id = Integer.parseInt(piece.substring(1));
        selectedUnitId = piece.startsWith("U") ? id : null;
        selectedLeaderId = piece.startsWith("L") ? id : null;
        selectedBaggageId = piece.startsWith("B") ? id : null;
    }

    // ------------------------------------------------------------- prompts / preview

    String promptText() {
        GameState state = state();
        if (state.phase() == GameState.Phase.GAME_OVER) {
            return "Game over: " + (state.outcomeDescription() == null ? "" : state.outcomeDescription())
                    + "\nStart a new game, or undo to keep playing from before the last command.";
        }
        if (isAiDeciding()) {
            return decidingSide() + " is " + controlFor(decidingSide()).label()
                    + (aiPaused ? " (paused - Step or Resume in the AI section)."
                            : " - thinking...")
                    + (state.pending() != null
                            ? "\n" + EventText.decisionPrompt(state, state.pending())
                            : "");
        }
        if (state.pending() != null) {
            return EventText.decisionPrompt(state, state.pending());
        }
        if (armed != null) {
            StringBuilder sb = new StringBuilder();
            sb.append("Confirm: ").append(armed.label()).append('.');
            int variants = armedVariantCount();
            if (variants > 1) {
                sb.append("\nPath ").append(armedVariantIndex() + 1).append(" of ").append(variants)
                        .append(" to this hex - use Cycle path to choose another route.");
            }
            sb.append("\nClick the same hex again, or press Confirm. Click another highlighted"
                    + " hex to change destination; Cancel/Esc backs out one step,"
                    + " right-click clears the selection.");
            return sb.toString();
        }
        if (selectedCategory != null) {
            if (isSkirmishCategory(selectedCategory)) {
                boolean moveFirst = selectedCategory == Category.SKIRMISH_MOVE_FIRE;
                if (skirmishStepHex == null) {
                    return selectedCategory.displayName() + ": click a highlighted "
                            + (moveFirst ? "move destination hex." : "fire target hex.");
                }
                return selectedCategory.displayName() + ": "
                        + (moveFirst ? "moving to " : "firing at ")
                        + HexGrid.label(skirmishStepHex) + " - now click a highlighted "
                        + (moveFirst ? "fire target hex." : "move destination hex.")
                        + " Cancel/Esc backs out.";
            }
            return selectedCategory.displayName()
                    + ": click a highlighted destination/target hex on the map."
                    + " Click the category again or Cancel/Esc to back out.";
        }
        Unit u = selectedUnit();
        Leader l = selectedLeader();
        BaggageTrain b = selectedBaggage();
        if (u != null || l != null || b != null) {
            if (actionsForSelection().isEmpty()) {
                return selectionNote();
            }
            return (u != null ? EventText.unitName(state, u.id())
                    : l != null ? EventText.leaderName(state, l.id())
                    : EventText.baggageName(state, b.id()))
                    + " selected. Click a highlighted hex to move or fire at once"
                    + " (hover previews it), or choose an action category in the"
                    + " side panel for the other orders.";
        }
        return state.activeSide() + " to act with " + state.capAvailable()
                + " CAP. Click one of its units, leaders or baggage trains (un-acted pieces are bright;"
                + " acted pieces are dimmed). End Turn when done - unused CAP is lost,"
                + " but an inactive Army Commander stores CAP for next turn.";
    }

    String selectionNote() {
        GameState state = state();
        Unit u = selectedUnit();
        Leader l = selectedLeader();
        if (u != null) {
            if (u.escaped()) return EventText.unitName(state, u.id()) + " has escaped off the map.";
            if (!u.alive()) return EventText.unitName(state, u.id()) + " is eliminated.";
            if (!u.side().equals(state.activeSide())) {
                return EventText.unitName(state, u.id()) + " belongs to " + u.side()
                        + "; " + state.activeSide() + " is acting.";
            }
            if (u.actedThisTurn()) return EventText.unitName(state, u.id()) + " has already acted this turn.";
            return EventText.unitName(state, u.id()) + " has no legal actions"
                    + " (CAP, range/LOS, stacking, or unknown chart data). Try another piece or End Turn.";
        }
        if (l != null) {
            if (!l.alive()) return EventText.leaderName(state, l.id()) + " is eliminated.";
            if (!l.side().equals(state.activeSide())) {
                return EventText.leaderName(state, l.id()) + " belongs to " + l.side()
                        + "; " + state.activeSide() + " is acting.";
            }
            if (l.actedThisTurn()) return EventText.leaderName(state, l.id()) + " has already acted this turn.";
            return EventText.leaderName(state, l.id()) + " has no legal actions right now.";
        }
        BaggageTrain b = selectedBaggage();
        if (b != null) {
            if (!b.alive()) return EventText.baggageName(state, b.id()) + " is destroyed.";
            if (!b.side().equals(state.activeSide())) {
                return EventText.baggageName(state, b.id()) + " belongs to " + b.side()
                        + "; " + state.activeSide() + " is acting.";
            }
            if (b.actedThisTurn()) {
                return EventText.baggageName(state, b.id()) + " has already acted this turn.";
            }
            return EventText.baggageName(state, b.id()) + " has no legal moves right now"
                    + " (2 CAP, 1 hex, no Swamp/River, never stacks with Infantry).";
        }
        return "";
    }

    /** Preview text for the armed action (combat chart values, move path, etc.). */
    String armedPreviewText() {
        return armed == null ? "" : previewTextFor(armed);
    }

    /** Preview text for one action (combat chart values, move path, etc.). */
    private String previewTextFor(Action action) {
        GameState state = state();
        Command c = action.command();
        if (c instanceof Command.Fire f) {
            Unit attacker = state.unitById(f.unitId());
            int range = HexGrid.distance(attacker.hex(), f.targetHex());
            return EventText.combatPreview(engine, attacker, CombatKind.fireAtRange(range),
                    attacker.hex(), f.targetHex(), "FIRE");
        }
        if (c instanceof Command.CloseCombat cc) {
            Unit attacker = state.unitById(cc.unitId());
            return EventText.combatPreview(engine, attacker,
                    CombatKind.CLOSE, attacker.hex(), cc.targetHex(), "CLOSE");
        }
        if (c instanceof Command.Charge ch) {
            Unit charger = state.unitById(ch.unitId());
            Hex chargeFrom = ch.path().isEmpty() ? charger.hex() : ch.path().get(ch.path().size() - 1);
            return EventText.combatPreview(engine, charger,
                    CombatKind.CHARGE, chargeFrom, ch.targetHex(), "CHARGE")
                    + "\nCharge path: " + EventText.pathLabel(ch.path())
                    + ". The approach may trigger an automatic ambush; the reaction"
                    + " odds above assume the board is unchanged at contact.";
        }
        if (c instanceof Command.Skirmish s) {
            Unit attacker = state.unitById(s.unitId());
            Hex firingHex = s.fireFirst() || s.path().isEmpty() ? attacker.hex() : s.path().get(0);
            int range = HexGrid.distance(firingHex, s.targetHex());
            String preview = range >= 1 && range <= 3
                    ? EventText.combatPreview(engine, attacker, CombatKind.fireAtRange(range),
                            firingHex, s.targetHex(), "SKIRMISH")
                    : "Skirmish target out of fire range from the firing hex.";
            return preview + "\nSkirmish: " + (s.fireFirst()
                    ? "fire first, then move " + EventText.pathLabel(s.path()) + "."
                    : "move " + EventText.pathLabel(s.path()) + " first, then fire."
                            + " The move may trigger an automatic ambush; the odds"
                            + " above assume the board is unchanged when firing.");
        }
        if (c instanceof Command.MoveUnit m) {
            Unit unit = state.unitById(m.unitId());
            return EventText.unitName(state, m.unitId()) + " moves "
                    + HexGrid.label(unit.hex()) + " -> " + EventText.pathLabel(m.path())
                    + costSuffix("MOVE", unit) + "."
                    + "\nDestination: " + EventText.hexSummary(state, action.boardHex()).replace('\n', ' ');
        }
        if (c instanceof Command.EscapeUnit esc) {
            Unit unit = state.unitById(esc.unitId());
            return EventText.unitName(state, esc.unitId()) + " escapes off the map via exit hex "
                    + HexGrid.label(unit.hex()) + costSuffix("MOVE", unit)
                    + ". The unit is removed from play, not eliminated (no VP to the enemy);"
                    + " the exit step enters no hex and triggers no ambush.";
        }
        if (c instanceof Command.MoveLeader m) {
            Leader leader = state.leaderById(m.leaderId());
            return EventText.leaderName(state, m.leaderId()) + " moves "
                    + HexGrid.label(leader.hex()) + " -> " + EventText.pathLabel(m.path()) + "."
                    + "\nDestination: " + EventText.hexSummary(state, action.boardHex()).replace('\n', ' ');
        }
        if (c instanceof Command.MoveBaggage m) {
            BaggageTrain baggage = state.baggageById(m.baggageId());
            Integer cost = charts().actionCapOrNull("BAGGAGE_MOVE");
            return EventText.baggageName(state, m.baggageId()) + " moves "
                    + HexGrid.label(baggage.hex()) + " -> " + EventText.pathLabel(m.path())
                    + (cost == null ? "" : " (" + cost + " CAP)") + "."
                    + "\nDestination: " + EventText.hexSummary(state, action.boardHex()).replace('\n', ' ');
        }
        if (c instanceof Command.Rally r) {
            return EventText.leaderName(state, r.leaderId()) + " rallies "
                    + EventText.unitName(state, r.unitId()) + " (+1 MP, both count as acted).";
        }
        if (c instanceof Command.UseCapReduction u) {
            return "The next CAP-costing action of " + EventText.unitName(state, u.unitId())
                    + " this turn costs 1 CAP less (once per turn, unit began the turn"
                    + " in the Army Commander's hex).";
        }
        return armed.label();
    }

    // ------------------------------------------------------------- save / load (replay)

    void save(Path file) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("# Roundshot save: scenario + seed + command replay.\n");
        sb.append("# Loading replays every command through the engine; dice are deterministic from the seed.\n");
        sb.append("format 2\n"); // no-input reactions + dynamic initiative
        sb.append("scenario ").append(scenario.name()).append('\n');
        sb.append("seed ").append(seed).append('\n');
        for (int i = 0; i < 2; i++) {
            sb.append("control ").append(i).append(' ').append(controls[i].name())
                    .append('\n');
            sb.append("handicap ").append(i).append(' ').append(capHandicaps[i])
                    .append('\n');
            PhaseTracker tracker = phaseTrackerOf(aiPlayers[i]);
            if (tracker != null) {
                sb.append("ai-phase ").append(i).append(' ')
                        .append(tracker.exportState()).append('\n');
            }
        }
        sb.append("historical-plan ").append(historicalPlan ? "on" : "off")
                .append('\n');
        for (Command c : history) sb.append("command ").append(encodeCommand(c)).append('\n');
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
    }

    void load(Path file) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        String scenarioName = null;
        Long loadSeed = null;
        SideControl[] loadControls = {SideControl.HUMAN, SideControl.HUMAN};
        int[] loadHandicaps = {0, 0};
        boolean loadHistoricalPlan = true;
        String[] loadPhaseStates = new String[2];
        List<Command> commands = new ArrayList<>();
        // Old saves replayed opponent reaction decisions and round-start
        // seize commands that no longer exist; refuse them by name rather
        // than failing halfway through a replay.
        if (lines.stream().noneMatch(l -> l.strip().equals("format 2"))) {
            throw new IOException("Save file predates the no-input turn (automatic "
                    + "reactions, dynamic initiative) and cannot be replayed; "
                    + "start a new game.");
        }
        for (String raw : lines) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.equals("format 2")) {
                // checked above
            } else if (line.startsWith("scenario ")) {
                scenarioName = line.substring("scenario ".length()).strip();
            } else if (line.startsWith("seed ")) {
                try {
                    loadSeed = Long.parseLong(line.substring("seed ".length()).strip());
                } catch (NumberFormatException e) {
                    throw new IOException("Bad seed in save file: " + line);
                }
            } else if (line.startsWith("control ")) {
                String[] parts = line.split("\\s+");
                try {
                    loadControls[Integer.parseInt(parts[1])] =
                            SideControl.valueOf(parts[2]);
                } catch (RuntimeException e) {
                    throw new IOException("Bad control line in save file: " + line);
                }
            } else if (line.startsWith("handicap ")) {
                String[] parts = line.split("\\s+");
                try {
                    loadHandicaps[Integer.parseInt(parts[1])] =
                            Integer.parseInt(parts[2]);
                } catch (RuntimeException e) {
                    throw new IOException("Bad handicap line in save file: " + line);
                }
            } else if (line.startsWith("historical-plan ")) {
                loadHistoricalPlan = line.endsWith("on");
            } else if (line.startsWith("optional-rules")) {
                // Saves from before the optional rules were removed carry
                // this line; there are no toggles left to restore, so it
                // is ignored and the commands replay under the current
                // rules (a replay that depended on a removed rule fails
                // at the command that no longer works, below).
            } else if (line.startsWith("ai-phase ")) {
                String[] parts = line.split("\\s+", 3);
                try {
                    loadPhaseStates[Integer.parseInt(parts[1])] = parts[2];
                } catch (RuntimeException e) {
                    throw new IOException("Bad ai-phase line in save file: " + line);
                }
            } else if (line.startsWith("command ")) {
                commands.add(decodeCommand(line.substring("command ".length()).strip()));
            } else {
                throw new IOException("Unrecognised save line: " + line);
            }
        }
        if (scenarioName == null || loadSeed == null) {
            throw new IOException("Save file is missing scenario/seed lines.");
        }
        ScenarioDef found = null;
        for (ScenarioDef s : data.scenarios()) {
            if (s.name().equals(scenarioName)) found = s;
        }
        if (found == null) {
            throw new IOException("Scenario '" + scenarioName + "' not found in the loaded data.");
        }
        // Replay into a throwaway controller first: a bad save must not
        // destroy the game in progress.
        GameController replay = new GameController(data, found, loadSeed);
        replay.setAnimationSpeed(Animation.Speed.OFF); // replay is instant
        replay.autoResolveSingleOption = false; // history holds the auto-choices
        replay.newGame(found, loadSeed, loadControls, loadHandicaps, loadHistoricalPlan);
        for (int i = 0; i < commands.size(); i++) {
            SubmitResult r = replay.submit(commands.get(i));
            if (!r.ok()) {
                throw new IOException("Save replay failed at command " + (i + 1)
                        + " (" + EventText.commandLabel(replay.state(), commands.get(i)) + "): " + r.error());
            }
        }
        this.scenario = replay.scenario;
        this.controls = replay.controls;
        this.capHandicaps = replay.capHandicaps;
        this.historicalPlan = replay.historicalPlan;
        this.aiPlayers = replay.aiPlayers;
        for (int i = 0; i < 2; i++) {
            if (aiPlayers[i] instanceof SearchAi sa) {
                sa.clearPendingReducedAction();
            }
            PhaseTracker tracker = phaseTrackerOf(aiPlayers[i]);
            if (tracker != null && loadPhaseStates[i] != null) {
                tracker.importState(loadPhaseStates[i]);
            }
        }
        this.seed = replay.seed;
        this.rng = replay.rng;
        this.engine = replay.engine;
        this.history = replay.history;
        this.undoStack.clear();
        this.undoStack.addAll(replay.undoStack);
        this.logLines = replay.logLines;
        this.logLines.add("Loaded save from " + file.getFileName() + " (" + commands.size() + " commands replayed).");
        this.lastError = null;
        this.selectedHex = null;
        this.selectedUnitId = null;
        this.selectedLeaderId = null;
        this.selectedBaggageId = null;
        this.hoverHex = null;
        clearActionSelection();
        animationPlayer.cancel();
        animationCarry = java.util.Map.of();
        changed();
        // An old save may wait on a decision that now has one option.
        autoResolveSingleOptionIfNeeded();
    }

    private static String encodePath(List<Hex> path) {
        if (path.isEmpty()) return "-";
        StringBuilder sb = new StringBuilder();
        for (Hex h : path) {
            if (sb.length() > 0) sb.append(',');
            sb.append(HexGrid.label(h));
        }
        return sb.toString();
    }

    private static List<Hex> decodePath(String text) throws IOException {
        if (text.equals("-")) return List.of();
        List<Hex> out = new ArrayList<>();
        for (String label : text.split(",")) {
            try {
                out.add(HexGrid.parse(label.strip()));
            } catch (IllegalArgumentException e) {
                throw new IOException("Bad hex in save file: " + label);
            }
        }
        return out;
    }

    private static Hex decodeHex(String text) throws IOException {
        try {
            return HexGrid.parse(text);
        } catch (IllegalArgumentException e) {
            throw new IOException("Bad hex in save file: " + text);
        }
    }

    static String encodeCommand(Command c) {
        if (c instanceof Command.EndTurn e) return e.attemptSeize() ? "END_TURN seize" : "END_TURN";
        if (c instanceof Command.ResolveDecision r) return "RESOLVE " + r.optionIndex();
        if (c instanceof Command.MoveUnit m) return "MOVE " + m.unitId() + " " + encodePath(m.path());
        if (c instanceof Command.EscapeUnit esc) return "ESCAPE " + esc.unitId();
        if (c instanceof Command.Fire f) return "FIRE " + f.unitId() + " " + HexGrid.label(f.targetHex());
        if (c instanceof Command.Skirmish s) {
            return "SKIRMISH " + s.unitId() + " " + s.fireFirst() + " " + encodePath(s.path())
                    + " " + (s.targetHex() == null ? "-" : HexGrid.label(s.targetHex()));
        }
        if (c instanceof Command.CloseCombat cc) {
            return "CLOSE " + cc.unitId() + " " + HexGrid.label(cc.targetHex());
        }
        if (c instanceof Command.Charge ch) {
            return "CHARGE " + ch.unitId() + " " + HexGrid.label(ch.targetHex()) + " " + encodePath(ch.path());
        }
        if (c instanceof Command.MoveLeader m) return "MOVE_LEADER " + m.leaderId() + " " + encodePath(m.path());
        if (c instanceof Command.MoveBaggage m) return "MOVE_BAGGAGE " + m.baggageId() + " " + encodePath(m.path());
        if (c instanceof Command.Rally r) return "RALLY " + r.leaderId() + " " + r.unitId();
        if (c instanceof Command.UseCapReduction u) return "CAP_REDUCTION " + u.unitId();
        throw new IllegalArgumentException("Cannot encode command " + c);
    }

    static Command decodeCommand(String text) throws IOException {
        String[] parts = text.split("\\s+");
        try {
            return switch (parts[0]) {
                case "END_TURN" -> new Command.EndTurn(parts.length > 1 && parts[1].equals("seize"));
                case "RESOLVE" -> new Command.ResolveDecision(Integer.parseInt(parts[1]));
                case "MOVE" -> new Command.MoveUnit(Integer.parseInt(parts[1]), decodePath(parts[2]));
                case "ESCAPE" -> new Command.EscapeUnit(Integer.parseInt(parts[1]));
                case "FIRE" -> new Command.Fire(Integer.parseInt(parts[1]), decodeHex(parts[2]));
                case "SKIRMISH" -> new Command.Skirmish(Integer.parseInt(parts[1]),
                        Boolean.parseBoolean(parts[2]), decodePath(parts[3]),
                        parts[4].equals("-") ? null : decodeHex(parts[4]));
                case "CLOSE" -> new Command.CloseCombat(Integer.parseInt(parts[1]), decodeHex(parts[2]));
                case "CHARGE" -> new Command.Charge(Integer.parseInt(parts[1]), decodeHex(parts[2]),
                        decodePath(parts[3]));
                case "MOVE_LEADER" -> new Command.MoveLeader(Integer.parseInt(parts[1]), decodePath(parts[2]));
                case "MOVE_BAGGAGE" -> new Command.MoveBaggage(Integer.parseInt(parts[1]), decodePath(parts[2]));
                case "RALLY" -> new Command.Rally(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
                case "CAP_REDUCTION" -> new Command.UseCapReduction(Integer.parseInt(parts[1]));
                case "HIGHLAND_MOVE" -> throw new IOException(
                        "Save file uses the removed HIGHLAND_MOVE command and cannot be replayed: " + text);
                default -> throw new IOException("Unknown command in save file: " + text);
            };
        } catch (IndexOutOfBoundsException | NumberFormatException e) {
            throw new IOException("Malformed command in save file: " + text);
        }
    }
}
