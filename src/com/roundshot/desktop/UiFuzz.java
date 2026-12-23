package com.roundshot.desktop;

import com.roundshot.core.BaggageTrain;
import com.roundshot.core.Command;
import com.roundshot.core.GameState;
import com.roundshot.core.Hex;
import com.roundshot.core.Leader;
import com.roundshot.core.PendingDecision;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.Side;
import com.roundshot.core.Unit;
import com.roundshot.data.DataLoader;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

/**
 * Random-agent full games through the UI controller, headlessly.
 *
 * <p>Complements {@code com.roundshot.test.Fuzz} (engine API): this drives the same
 * {@link GameController} / {@link BoardPanel} / {@link ControlPanel} /
 * {@link LogPanel} code the mouse uses. Each step the agent either submits a
 * uniformly chosen legal command through the controller, or (about a third
 * of activation steps) selects a random active unit/leader/baggage train, enumerates its
 * UI actions, picks a random one's category in the panel, clicks the
 * destination/target hex(es) on the map (two clicks for skirmish, in the
 * order the category names), reads the preview text and confirms. The
 * active side's pending decisions are answered randomly, and an eligible
 * second side sometimes ends its turn with (or without) a seize attempt
 * through the same controller call the marked End Turn button uses.
 * A pending decision for anyone but the active side is a failure: a turn
 * must need no opponent input.
 * A few undos and one save/load replay round-trip per game are mixed in,
 * and the board is rendered to an image periodically (checked non-blank).
 * Invariants are checked after every controller submission; a rejected
 * legal/armed command, an invariant violation, a deadlock, a non-blank
 * render failure, or non-termination is a failure.
 *
 * <p>Usage: {@code UiFuzz [dataDir] [gamesPerScenario] [baseSeed]}
 * (run with {@code -Djava.awt.headless=true}; {@code ./run.sh uifuzz} does).
 * Exit code is nonzero iff any failure was found.
 */
final class UiFuzz {
    private UiFuzz() {}

    private static final int MAX_STEPS = 10_000;
    private static final int MAX_UNDOS_PER_GAME = 5;

    private static final class Failure extends RuntimeException {
        Failure(String message) { super(message); }
    }

    public static void main(String[] args) throws Exception {
        Path dataDir = args.length > 0 ? Path.of(args[0]) : Path.of("data");
        int gamesPerScenario = args.length > 1 ? Integer.parseInt(args[1]) : 25;
        long baseSeed = args.length > 2 ? Long.parseLong(args[2]) : 1L;
        DataLoader.LoadedData data = DataLoader.loadAll(dataDir);
        if (data.scenarios().isEmpty()) throw new IllegalStateException("No scenarios in " + dataDir);
        System.out.println("UiFuzz gamesPerScenario=" + gamesPerScenario + " baseSeed=" + baseSeed
                + " scenarios=" + data.scenarios().stream().map(ScenarioDef::name).toList()
                + " graphicsMode=" + GraphicsAssets.load().describe());

        // The scenario editor, driven headlessly on the shipped file:
        // tools, forms, validation, save/reopen, test play, one AI game.
        try {
            System.out.println("   " + EditorSmoke.run(data, dataDir, null));
        } catch (Exception e) {
            System.out.println("FAILURE editor smoke: " + e);
            e.printStackTrace(System.out);
            System.exit(1);
        }
        int totalFailures = 0;
        long started = System.nanoTime();
        for (ScenarioDef scenario : data.scenarios()) {
            int failures = 0;
            long totalSteps = 0;
            int maxSteps = 0;
            Map<String, Integer> outcomes = new TreeMap<>();
            Map<String, Integer> stepKinds = new TreeMap<>();
            for (int i = 0; i < gamesPerScenario; i++) {
                long seed = baseSeed + i;
                try {
                    Result r = playGame(data, scenario, seed, stepKinds);
                    totalSteps += r.steps();
                    maxSteps = Math.max(maxSteps, r.steps());
                    outcomes.merge(r.outcome(), 1, Integer::sum);
                } catch (RuntimeException e) {
                    failures++;
                    System.out.println("FAILURE scenario=" + scenario.name() + " seed=" + seed + ": " + e);
                    e.printStackTrace(System.out);
                }
            }
            totalFailures += failures;
            System.out.printf("== %s: games=%d failures=%d steps avg=%.1f max=%d outcomes=%s%n",
                    scenario.name(), gamesPerScenario - failures, failures,
                    gamesPerScenario == 0 ? 0.0 : (double) totalSteps / gamesPerScenario,
                    maxSteps, outcomes);
            System.out.println("   step kinds: " + stepKinds);
            // One AI-vs-AI spectator game per scenario through the UI
            // controller (Normal vs Normal, small budget): legality,
            // invariants and panel refresh on every AI command.
            try {
                int aiSteps = playSpectatorGame(data, scenario, baseSeed + 777);
                System.out.println("   spectator AI game: " + aiSteps + " commands, ok");
            } catch (RuntimeException e) {
                totalFailures++;
                System.out.println("FAILURE spectator " + scenario.name() + ": " + e);
                e.printStackTrace(System.out);
            }
        }
        System.out.printf("UiFuzz: %s (%d failure(s), %.1f s)%n",
                totalFailures == 0 ? "PASSED" : "FAILED", totalFailures,
                (System.nanoTime() - started) / 1e9);
        if (totalFailures > 0) System.exit(1);
    }

    private record Result(int steps, String outcome) {}

    private static int playSpectatorGame(DataLoader.LoadedData data,
                                         ScenarioDef scenario, long seed) {
        GameController controller = new GameController(data, scenario, seed);
        // Spectator fuzz runs with fast animations (scripts built and
        // auto-finished by the next submit; sequencing must stay safe).
        controller.setAnimationSpeed(Animation.Speed.FAST);
        controller.newGame(scenario, seed,
                new GameController.SideControl[]{
                        GameController.SideControl.AI_NORMAL,
                        GameController.SideControl.AI_NORMAL},
                new int[]{0, 0}, true);
        ControlPanel control = new ControlPanel(controller, () -> {}, () -> {}, () -> {});
        controller.setListener(control::refresh);
        int steps = 0;
        while (controller.state().phase() != GameState.Phase.GAME_OVER) {
            if (++steps > MAX_STEPS) throw new Failure("spectator game did not terminate");
            if (!controller.isAiDeciding()) {
                throw new Failure("spectator: no AI side deciding at step " + steps);
            }
            if (!controller.stepAi(60)) {
                throw new Failure("spectator: AI step failed at step " + steps
                        + " (" + controller.lastError() + ")");
            }
            List<String> problems = controller.state().checkInvariants();
            if (!problems.isEmpty()) {
                throw new Failure("spectator invariants: " + problems);
            }
        }
        if (controller.aiPlanLines().size() != 2) {
            throw new Failure("spectator: expected 2 AI plan lines");
        }
        return steps;
    }

    private static Result playGame(DataLoader.LoadedData data, ScenarioDef scenario, long seed,
                                   Map<String, Integer> stepKinds) {
        GameController controller = new GameController(data, scenario, seed);
        // Alternate fast animations / off by seed parity.
        controller.setAnimationSpeed(seed % 2 == 0
                ? Animation.Speed.FAST : Animation.Speed.OFF);
        BoardPanel board = new BoardPanel(controller);
        ControlPanel control = new ControlPanel(controller, () -> {}, () -> {}, () -> {});
        LogPanel log = new LogPanel(controller);
        controller.setListener(() -> {
            board.repaint();
            control.refresh();
            log.refresh();
        });
        List<String> geometry = BoardPanel.verifyGeometry();
        if (!geometry.isEmpty()) throw new Failure("geometry check failed: " + geometry);

        Random agent = new Random(seed * 0x2545F4914F6CDD1DL + 0x9E3779B9L);
        int steps = 0;
        int undos = 0;
        boolean saveLoadDone = false;
        int saveLoadAtStep = 20 + agent.nextInt(40);
        checkInvariants(controller, scenario, "initial state");
        renderCheck(board, "initial board");

        while (controller.state().phase() != GameState.Phase.GAME_OVER) {
            if (steps >= MAX_STEPS) {
                throw new Failure("non-termination after " + MAX_STEPS + " steps, turn "
                        + controller.state().turn() + "/" + scenario.turns()
                        + ", pending " + controller.state().pending());
            }
            if (!saveLoadDone && steps >= saveLoadAtStep && controller.historySize() > 0) {
                saveLoadDone = true;
                saveLoadRoundTrip(data, scenario, controller);
                stepKinds.merge("saveLoadRoundTrip", 1, Integer::sum);
            }
            if (undos < MAX_UNDOS_PER_GAME && controller.canUndo()
                    && controller.state().pending() == null && agent.nextInt(50) == 0) {
                if (!controller.undo()) throw new Failure("undo reported failure");
                undos++;
                steps++;
                stepKinds.merge("undo", 1, Integer::sum);
                checkInvariants(controller, scenario, "after undo");
                continue;
            }

            GameState state = controller.state();
            if (state.pending() != null
                    && !state.pending().decidingSide().equals(state.activeSide())) {
                throw new Failure("pending decision for the non-active side: "
                        + state.pending() + ", active " + state.activeSide());
            }
            if (controller.seizePossibleForHuman() && agent.nextInt(8) == 0) {
                boolean attempt = agent.nextBoolean();
                GameController.SubmitResult r = controller.endTurn(attempt);
                stepKinds.merge(attempt ? "endTurnSeize" : "endTurnPlainEligible",
                        1, Integer::sum);
                requireOk(r, "end turn, seize attempt=" + attempt);
            } else if (state.pending() != null) {
                PendingDecision pending = state.pending();
                int option = agent.nextInt(pending.options().size());
                GameController.SubmitResult r = controller.resolveDecision(option);
                stepKinds.merge("decision:" + pending.getClass().getSimpleName(), 1, Integer::sum);
                requireOk(r, "decision " + pending.description() + " -> " + pending.options().get(option));
            } else if (agent.nextInt(3) == 0 && selectCategoryAndClick(controller, agent, stepKinds)) {
                // Category/map-click path already submitted inside.
            } else {
                List<Command> legal = controller.legalCommands();
                if (controller.legalCommandsError() != null) {
                    throw new Failure("legalCommands enumeration error: "
                            + controller.legalCommandsError());
                }
                if (legal.isEmpty()) {
                    throw new Failure("deadlock: controller has no legal commands, turn "
                            + state.turn() + ", phase " + state.phase());
                }
                Command command = legal.get(agent.nextInt(legal.size()));
                GameController.SubmitResult r = controller.submit(command);
                stepKinds.merge("submit:" + command.getClass().getSimpleName(), 1, Integer::sum);
                requireOk(r, "legal command " + command);
            }
            steps++;
            // Exercise the text paths the panels show every refresh.
            controller.promptText();
            controller.selectionNote();
            checkInvariants(controller, scenario, "after step " + steps);
            if (steps % 25 == 0) renderCheck(board, "board at step " + steps);
        }

        GameState end = controller.state();
        if (end.turn() > scenario.turns()) {
            throw new Failure("game ended after the turn limit: turn " + end.turn());
        }
        if (end.pending() != null) throw new Failure("game over with pending decision: " + end.pending());
        renderCheck(board, "final board");
        control.refresh();
        log.refresh();
        String outcome = end.winner() != null ? end.winner() + " wins" : end.outcomeDescription();
        return new Result(steps, outcome);
    }

    /**
     * Selects a random active piece and drives one random legal action
     * through the real UI flow: choose its category (side-panel button),
     * then click the destination/target hex on the map — two clicks for
     * skirmish, in category order — read the preview, maybe cycle variants,
     * and confirm. Rally/CAP-reduction categories with a single action
     * execute on the category click itself. Returns false when no
     * selectable piece had actions, so the caller falls back to a plain
     * legal-command submission.
     */
    private static boolean selectCategoryAndClick(GameController controller, Random agent,
                                                  Map<String, Integer> stepKinds) {
        // Like a player skipping the animation before choosing orders:
        // category selection is locked while a script plays.
        controller.finishAnimation();
        GameState state = controller.state();
        Side active = state.activeSide();
        List<Unit> units = state.units().stream()
                .filter(u -> u.alive() && u.side().equals(active) && !u.actedThisTurn()).toList();
        List<Leader> leaders = state.leaders().stream()
                .filter(l -> l.alive() && l.side().equals(active) && !l.actedThisTurn()).toList();
        List<BaggageTrain> trains = state.baggage().stream()
                .filter(b -> b.alive() && b.side().equals(active) && !b.actedThisTurn()).toList();
        int pieces = units.size() + leaders.size() + trains.size();
        if (pieces == 0) return false;
        for (int attempt = 0; attempt < pieces; attempt++) {
            int pick = agent.nextInt(pieces);
            if (pick < units.size()) controller.selectUnit(units.get(pick).id());
            else if (pick < units.size() + leaders.size()) {
                controller.selectLeader(leaders.get(pick - units.size()).id());
            } else {
                controller.selectBaggage(trains.get(pick - units.size() - leaders.size()).id());
            }
            List<GameController.Action> actions = controller.actionsForSelection();
            if (actions.isEmpty()) continue;
            if (controller.categories().isEmpty()) {
                throw new Failure("actions exist but no categories for selected piece");
            }
            // Before a category is chosen, exactly the click-flow hexes
            // (move/fire of the selected piece) may be highlighted.
            for (Map.Entry<Hex, GameController.ActionKind> e
                    : controller.highlightKinds().entrySet()) {
                if (controller.clickFlowAction(e.getKey()) == null
                        || controller.clickFlowAction(e.getKey()).kind() != e.getValue()) {
                    throw new Failure("non-click-flow hex highlighted before a category"
                            + " was chosen: " + e.getKey() + " -> " + e.getValue());
                }
            }
            GameController.Action action = actions.get(agent.nextInt(actions.size()));
            GameController.Category category = action.category();
            int historyBefore = controller.historySize();
            if (!controller.selectCategory(category)) {
                throw new Failure("selectCategory refused " + category + " for " + action.label());
            }
            stepKinds.merge("category:" + category, 1, Integer::sum);
            if (controller.historySize() > historyBefore) {
                // Single-action Rally / CAP reduction executed on the click.
                if (controller.armed() != null || controller.selectedCategory() != null) {
                    throw new Failure("direct category execution left stale selection state");
                }
                return true;
            }
            if (controller.selectedCategory() != category) {
                throw new Failure("category not selected after selectCategory: " + category);
            }
            // Occasionally back out and re-choose, exercising cancel layers.
            if (agent.nextInt(6) == 0 && controller.armed() == null) {
                controller.cancelArmed();
                if (controller.selectedCategory() != null) {
                    throw new Failure("cancel did not clear the category");
                }
                if (!controller.selectCategory(category)) {
                    throw new Failure("re-selectCategory refused " + category);
                }
            }
            if (controller.armed() == null) {
                // Map clicks: skirmish takes two, in category order.
                if (action.command() instanceof Command.Skirmish sk) {
                    Hex step = sk.path().isEmpty()
                            ? controller.selectedUnit().hex() : sk.path().get(0);
                    Hex first = sk.fireFirst() ? sk.targetHex() : step;
                    Hex second = sk.fireFirst() ? step : sk.targetHex();
                    if (!controller.highlightKinds().containsKey(first)) {
                        throw new Failure("skirmish first-step hex not highlighted: "
                                + first + " for " + action.label());
                    }
                    String clicked = controller.clickHex(first);
                    if (clicked.startsWith("Rejected:")) {
                        throw new Failure("skirmish first click rejected: " + clicked);
                    }
                    if (controller.armed() == null) {
                        if (!controller.highlightKinds().containsKey(second)) {
                            throw new Failure("skirmish second-step hex not highlighted: "
                                    + second + " for " + action.label());
                        }
                        clicked = controller.clickHex(second);
                        if (clicked.startsWith("Rejected:")) {
                            throw new Failure("skirmish second click rejected: " + clicked);
                        }
                    }
                } else {
                    Hex hex = action.boardHex();
                    if (hex == null || !controller.highlightKinds().containsKey(hex)) {
                        throw new Failure("destination hex not highlighted: "
                                + hex + " for " + action.label());
                    }
                    String clicked = controller.clickHex(hex);
                    if (clicked.startsWith("Rejected:")) {
                        throw new Failure("destination click rejected: " + clicked);
                    }
                }
            }
            if (controller.armed() == null) {
                throw new Failure("map clicks left nothing armed for " + action.label());
            }
            controller.armedPreviewText();
            controller.promptText();
            if (controller.armedVariantCount() > 1 && agent.nextBoolean()) {
                controller.cycleArmedPath();
                controller.armedPreviewText();
            }
            GameController.SubmitResult r = controller.confirmArmed();
            stepKinds.merge("armed:" + action.kind(), 1, Integer::sum);
            requireOk(r, "armed action " + action.label() + " (" + action.command() + ")");
            if (controller.selectedCategory() != null || controller.armed() != null) {
                throw new Failure("stale category/armed state after confirm");
            }
            return true;
        }
        return false;
    }

    private static void saveLoadRoundTrip(DataLoader.LoadedData data, ScenarioDef scenario,
                                          GameController controller) {
        Path save = null;
        try {
            save = Files.createTempFile("roundshot-uifuzz-", ".roundshot");
            controller.save(save);
            GameController reloaded = new GameController(data, scenario, 999_999L);
            reloaded.load(save);
            if (reloaded.historySize() != controller.historySize()) {
                throw new Failure("save/load history size diverged: " + reloaded.historySize()
                        + " vs " + controller.historySize());
            }
            String a = signature(controller.state());
            String b = signature(reloaded.state());
            if (!a.equals(b)) {
                throw new Failure("save/load state diverged:\n  original: " + a + "\n  reloaded: " + b);
            }
        } catch (java.io.IOException e) {
            throw new Failure("save/load round-trip IO failure: " + e);
        } finally {
            if (save != null) {
                try { Files.deleteIfExists(save); } catch (java.io.IOException ignored) { }
            }
        }
    }

    private static String signature(GameState state) {
        StringBuilder sb = new StringBuilder();
        sb.append(state.turn()).append('|').append(state.phase()).append('|')
                .append(state.activeSide()).append('|').append(state.capAvailable())
                .append('|').append(state.pending() == null ? "-" : state.pending().description());
        for (Unit u : state.units()) {
            sb.append("|U").append(u.id()).append('@').append(u.hex())
                    .append(",mp").append(u.mp()).append(u.escaped() ? ",escaped" : u.alive() ? "" : ",dead");
        }
        for (Leader l : state.leaders()) {
            sb.append("|L").append(l.id()).append('@').append(l.hex())
                    .append(',').append(l.role()).append(l.alive() ? "" : ",dead");
        }
        for (BaggageTrain b : state.baggage()) {
            sb.append("|B").append(b.id()).append('@').append(b.hex())
                    .append(b.alive() ? "" : ",destroyed");
        }
        return sb.toString();
    }

    private static void requireOk(GameController.SubmitResult r, String what) {
        if (!r.ok()) throw new Failure("controller rejected " + what + ": " + r.error());
    }

    private static void checkInvariants(GameController controller, ScenarioDef scenario, String where) {
        GameState state = controller.state();
        List<String> problems = new ArrayList<>(state.checkInvariants());
        if (state.turn() < 1 || state.turn() > scenario.turns()) {
            problems.add("turn " + state.turn() + " outside 1.." + scenario.turns());
        }
        if (state.capAvailable() < 0) problems.add("capAvailable negative");
        if (state.pending() != null && state.pending().options().isEmpty()) {
            problems.add("pending decision with no options");
        }
        Set<Integer> seenUnits = new HashSet<>();
        for (Unit u : state.units()) if (!seenUnits.add(u.id())) problems.add("duplicate unit id " + u.id());
        if (!problems.isEmpty()) {
            throw new Failure("invariant violation(s) " + where + ": " + problems);
        }
    }

    private static void renderCheck(BoardPanel board, String what) {
        BufferedImage image = board.renderToImage();
        if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
            throw new Failure("render of " + what + " produced no image");
        }
        Set<Integer> colours = new HashSet<>();
        for (int y = 0; y < image.getHeight(); y += 7) {
            for (int x = 0; x < image.getWidth(); x += 7) {
                colours.add(image.getRGB(x, y));
                if (colours.size() > 8) return; // clearly not blank
            }
        }
        throw new Failure("render of " + what + " looks blank (" + colours.size() + " colours sampled)");
    }
}
