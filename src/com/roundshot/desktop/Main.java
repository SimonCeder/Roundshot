package com.roundshot.desktop;

import com.roundshot.core.BaggageTrain;
import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.GameState;
import com.roundshot.core.Leader;
import com.roundshot.core.PendingDecision;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.Unit;
import com.roundshot.data.DataLoader;
import com.roundshot.data.ScenarioDraft;

import javax.imageio.ImageIO;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.ButtonGroup;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.Timer;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.Frame;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Roundshot desktop UI (Swing). Opens at the scenario list;
 * {@code --scenario <name>} starts a scenario directly.
 * {@code --placeholder-graphics} forces code-drawn placeholders.
 * {@code Main [dataDir] --render-test <png> [--seed n]} runs headlessly
 * for tests/screenshots; {@code --smoke} is --render-test with a
 * default PNG path in /tmp. {@code --editor [file.scenario]} opens the
 * scenario editor instead of the game (also Game -> Scenario editor).
 */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        Path dataDir = Path.of("data");
        Path renderPath = null;
        String scenarioName = null;
        long seed = 1L;
        boolean seedGiven = false;
        boolean editor = false;
        Path editorFile = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--render-test" -> {
                    if (i + 1 >= args.length) {
                        System.err.println("--render-test needs a PNG path");
                        System.exit(2);
                    }
                    renderPath = Path.of(args[++i]);
                }
                case "--smoke" -> renderPath = Path.of("/tmp/roundshot-board.png");
                case "--scenario" -> {
                    if (i + 1 >= args.length) {
                        System.err.println("--scenario needs a scenario name");
                        System.exit(2);
                    }
                    scenarioName = args[++i];
                }
                case "--seed" -> {
                    if (i + 1 >= args.length) {
                        System.err.println("--seed needs a number");
                        System.exit(2);
                    }
                    seed = Long.parseLong(args[++i]);
                    seedGiven = true;
                }
                case "--editor" -> {
                    editor = true;
                    if (i + 1 < args.length && !args[i + 1].startsWith("--")) {
                        editorFile = Path.of(args[++i]);
                    }
                }
                case "--cleanroom-graphics" ->
                        System.setProperty("roundshot.graphicsMode", "cleanroom");
                case "--placeholder-graphics" ->
                        System.setProperty("roundshot.graphicsMode", "placeholder");
                case "--help" -> {
                    System.out.println("Usage: Main [dataDir] [--render-test <png>] [--smoke] [--seed n] "
                            + "[--scenario <name>] [--editor [file.scenario]] "
                            + "[--cleanroom-graphics|--placeholder-graphics]");
                    System.out.println("Without --scenario the game opens at the scenario list"
                            + " (chronological); --scenario <name> starts that scenario directly.");
                    System.out.println("Graphics: clean-room art from assets/cleanroom/ by default; "
                            + "--placeholder-graphics forces code-drawn placeholders.");
                    return;
                }
                default -> dataDir = Path.of(args[i]);
            }
        }

        if (renderPath != null) {
            try {
                runRenderTest(dataDir, renderPath, seed, scenarioName);
            } catch (Exception e) {
                System.err.println("Render test FAILED: " + e);
                e.printStackTrace(System.err);
                System.exit(1);
            }
            return;
        }

        if (GraphicsEnvironment.isHeadless()) {
            System.out.println("Roundshot: no display available (headless). "
                    + "Use ./run.sh selftest, ./run.sh validate, or "
                    + "java -cp out com.roundshot.desktop.Main data --render-test /tmp/roundshot-board.png");
            return;
        }

        DataLoader.LoadedData data = DataLoader.loadAll(dataDir);
        if (editor) {
            // The editor needs the charts, not a shipped scenario: a blank
            // battle, or the file named on the command line.
            ScenarioDraft draft = editorFile == null
                    ? ScenarioDraft.blank() : ScenarioDraft.load(editorFile);
            Path requestedDir = dataDir;
            Path requestedFile = editorFile;
            SwingUtilities.invokeLater(() -> ScenarioEditor.open(data, requestedDir,
                    draft, requestedFile, (scenario, controls) -> {
                        GameController test = new GameController(data, scenario,
                                System.currentTimeMillis());
                        test.setAnimationSpeed(loadAnimationSpeed());
                        test.newGame(scenario, test.seed(), controls,
                                new int[]{0, 0}, false);
                        buildFrame(test, false, requestedDir, JFrame.DISPOSE_ON_CLOSE);
                    }, true));
            return;
        }
        if (data.scenarios().isEmpty()) {
            System.out.println("No scenarios found in " + dataDir);
            return;
        }
        String requestedScenario = scenarioName;
        Path requestedDataDir = dataDir;
        ScenarioDef scenario = requestedScenario == null ? pickDefaultScenario(data.scenarios())
                : data.scenarios().stream()
                        .filter(sc -> sc.name().equalsIgnoreCase(requestedScenario)
                                || sc.name().replace('_', ' ').equalsIgnoreCase(requestedScenario))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException(
                                "No scenario named '" + requestedScenario + "' in " + requestedDataDir));
        long gameSeed = seedGiven ? seed : System.currentTimeMillis();
        GameController controller = new GameController(data, scenario, gameSeed);
        controller.setAnimationSpeed(loadAnimationSpeed());
        boolean startInList = scenarioName == null;
        SwingUtilities.invokeLater(() -> buildFrame(controller, startInList,
                requestedDataDir, JFrame.EXIT_ON_CLOSE));
    }

    private static ScenarioDef pickDefaultScenario(List<ScenarioDef> scenarios) {
        for (ScenarioDef s : scenarios) {
            if (s.name().toLowerCase().contains("sedgemoor")) return s;
        }
        return scenarios.get(0);
    }

    // ------------------------------------------------------------- frame

    /**
     * Main window: two cards — the scenario list (startup and New Game)
     * and the game itself (board + bounded log strip under the board,
     * fixed right panel running the full window height). The right
     * panel has no scroll pane: its zones have reserved heights and
     * only the context area flexes with window height, so it fits
     * 1280x800 and 1920x1080 without scrolling. The event log keeps its
     * own internal scroll inside a fixed-height strip under the board
     * only; it no longer shortens the right panel.
     */

    /**
     * Keyboard shortcuts for orders. Category keys match the [X]
     * prefixes on the order buttons; they act only when that order is
     * currently available, never while typing in a text field or
     * using a combo box, and never while a dialog is the active
     * window (the bindings live on the main frame only). Enter
     * confirms, Esc cancels, T ends the turn (offering the seize
     * choice when one is possible), Ctrl+Z undoes, V cycles
     * the armed path, 1-9 pick a
     * pending-decision option, Space skips the current animation step.
     */
    private static void installKeyboardShortcuts(JFrame frame,
            GameController controller) {
        javax.swing.JComponent root = frame.getRootPane();
        javax.swing.InputMap input = root.getInputMap(
                javax.swing.JComponent.WHEN_IN_FOCUSED_WINDOW);
        javax.swing.ActionMap actions = root.getActionMap();
        java.util.function.BiConsumer<String, Runnable> bind = (key, action) -> {
            input.put(javax.swing.KeyStroke.getKeyStroke(key), "hm-" + key);
            actions.put("hm-" + key, new javax.swing.AbstractAction() {
                @Override public void actionPerformed(java.awt.event.ActionEvent e) {
                    java.awt.Component focus = java.awt.KeyboardFocusManager
                            .getCurrentKeyboardFocusManager().getFocusOwner();
                    if (focus instanceof javax.swing.text.JTextComponent
                            || focus instanceof javax.swing.JComboBox) {
                        return;
                    }
                    action.run();
                }
            });
        };
        for (GameController.Category category
                : GameController.Category.values()) {
            bind.accept(String.valueOf(category.shortcut()),
                    () -> controller.selectCategory(category));
        }
        bind.accept("ENTER", controller::confirmArmed);
        bind.accept("ESCAPE", controller::cancelArmed);
        bind.accept("V", controller::cycleArmedPath);
        bind.accept("T", () -> {
            if (!controller.animationPlaying()) {
                ControlPanel.requestEndTurn(frame, controller);
            }
        });
        bind.accept("ctrl Z", controller::undo);
        bind.accept("SPACE", controller::skipAnimationStep);
        for (int i = 1; i <= 9; i++) {
            int index = i - 1;
            bind.accept(String.valueOf(i),
                    () -> controller.choosePendingOption(index));
        }
    }

    private static void buildFrame(GameController controller, boolean startInList,
                                   Path dataDir, int closeOperation) {
        SoundPlayer soundPlayer = SoundPlayer.load();
        soundPlayer.setVolume(loadSoundVolume());
        controller.setSoundPlayer(soundPlayer);
        JFrame frame = new JFrame();
        frame.setDefaultCloseOperation(closeOperation);
        frame.setLayout(new BorderLayout());

        BoardPanel board = new BoardPanel(controller);
        // Display settings (View -> Settings...): remembered between
        // runs; -Droundshot.miniatures, when given, overrides the remembered
        // board style for this launch only.
        if (System.getProperty("roundshot.miniatures") == null) {
            board.setMiniatures(loadBooleanPref("boardMiniatures", false));
        }
        board.setShowGrid(loadBooleanPref("showGrid", true));
        board.setShowHexNumbers(loadBooleanPref("showHexNumbers", true));
        board.setShowTerrainLabels(loadBooleanPref("showTerrainLabels", true));
        board.startAnimationClock();
        installKeyboardShortcuts(frame, controller);
        LogPanel log = new LogPanel(controller);
        log.setPreferredSize(new Dimension(900, 112));
        log.setMinimumSize(new Dimension(400, 72));

        CardLayout cards = new CardLayout();
        JPanel cardPanel = new JPanel(cards);
        boolean[] inList = {startInList};
        boolean[] gameStarted = {!startInList};

        // Forward declarations for the mutually referencing actions.
        Runnable[] showList = new Runnable[1];
        Runnable[] showGame = new Runnable[1];
        Runnable[] refreshHolder = {() -> {}};

        ControlPanel control = new ControlPanel(controller,
                () -> showList[0].run(),
                () -> showSaveDialog(frame, controller),
                () -> showLoadDialog(frame, controller, () -> showGame[0].run()),
                () -> ScenarioInfoDialog.show(frame, controller),
                () -> TablesDialog.show(frame, controller));

        ScenarioListPanel scenarioList = new ScenarioListPanel(controller,
                (scenario, controls, handicaps, seed, historical) -> {
                    controller.newGame(scenario, seed, controls, handicaps,
                            historical);
                    controller.playGameStartSound();
                    gameStarted[0] = true;
                    showGame[0].run();
                },
                () -> showGame[0].run());

        JPanel gamePanel = new JPanel(new BorderLayout());
        // The board is its own pan/zoom viewport (drag to pan, wheel to
        // zoom); no scroll pane means no scrollbars over the map. The
        // control panel likewise never scrolls (fixed zones).
        JPanel boardColumn = new JPanel(new BorderLayout());
        boardColumn.add(board, BorderLayout.CENTER);
        boardColumn.add(log, BorderLayout.SOUTH);
        gamePanel.add(boardColumn, BorderLayout.CENTER);
        // Right panel runs the full height of the window.
        gamePanel.add(control, BorderLayout.EAST);

        cardPanel.add(scenarioList, "scenarios");
        cardPanel.add(gamePanel, "game");
        frame.add(cardPanel, BorderLayout.CENTER);

        showList[0] = () -> {
            inList[0] = true;
            scenarioList.syncDisplaySettings(board);
            scenarioList.prefill(controller.scenario(), controller.controls(),
                    controller.capHandicaps(), gameStarted[0],
                    controller.historicalPlan());
            cards.show(cardPanel, "scenarios");
            frame.setTitle("Roundshot - choose a scenario");
        };
        showGame[0] = () -> {
            inList[0] = false;
            cards.show(cardPanel, "game");
            board.requestFocusInWindow();
            refreshHolder[0].run();
        };

        // On XWayland a deiconified/unmaximized window can come back with
        // stale child bounds or clipping, which leaves old board pixels over
        // the side panel/log. Revalidate and repaint the whole content pane
        // once the WM's final geometry has arrived.
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowDeiconified(WindowEvent e) {
                refreshAfterWindowStateChange(frame);
            }
        });
        frame.addWindowStateListener(e -> {
            int oldState = e.getOldState();
            int newState = e.getNewState();
            if ((oldState & Frame.ICONIFIED) != 0
                    || (oldState & Frame.MAXIMIZED_BOTH) != (newState & Frame.MAXIMIZED_BOTH)) {
                refreshAfterWindowStateChange(frame);
            }
        });

        JMenuBar menuBar = new JMenuBar();
        JMenu gameMenu = new JMenu("Game");
        JMenuItem listItem = new JMenuItem("Scenario list / New Game...");
        listItem.addActionListener(e -> showList[0].run());
        JMenuItem saveItem = new JMenuItem("Save (seed + commands)...");
        saveItem.addActionListener(e -> showSaveDialog(frame, controller));
        JMenuItem loadItem = new JMenuItem("Load...");
        loadItem.addActionListener(e ->
                showLoadDialog(frame, controller, () -> showGame[0].run()));
        JMenuItem undoItem = new JMenuItem("Undo last command");
        undoItem.addActionListener(e -> controller.undo());
        JMenuItem editorItem = new JMenuItem("Scenario editor...");
        editorItem.addActionListener(e -> {
            // The scenario as loaded, not the CAP-handicapped copy a game
            // may be running, and with no file attached: Save asks where,
            // so opening the editor can never overwrite the shipped file
            // by reflex. A test game replaces this window's game.
            ScenarioDef current = controller.data().scenarios().stream()
                    .filter(sc -> sc.name().equals(controller.scenario().name()))
                    .findFirst().orElse(controller.scenario());
            ScenarioEditor.open(controller.data(), dataDir,
                    ScenarioDraft.from(current), null, (scenario, controls) -> {
                        controller.newGame(scenario, System.currentTimeMillis(),
                                controls, new int[]{0, 0}, false);
                        gameStarted[0] = true;
                        showGame[0].run();
                        frame.toFront();
                    }, false);
        });
        JMenuItem quitItem = new JMenuItem("Quit");
        quitItem.addActionListener(e -> frame.dispose());
        gameMenu.add(listItem);
        gameMenu.add(saveItem);
        gameMenu.add(loadItem);
        gameMenu.add(undoItem);
        gameMenu.addSeparator();
        gameMenu.add(editorItem);
        gameMenu.addSeparator();
        gameMenu.add(quitItem);
        menuBar.add(gameMenu);

        JMenu viewMenu = new JMenu("View");
        JMenu animationMenu = new JMenu("Animations");
        ButtonGroup animationGroup = new ButtonGroup();
        for (Animation.Speed speed : Animation.Speed.values()) {
            JRadioButtonMenuItem item = new JRadioButtonMenuItem(speed.label());
            item.setSelected(controller.animationSpeed() == speed);
            item.addActionListener(e -> {
                controller.setAnimationSpeed(speed);
                saveAnimationSpeed(speed);
            });
            animationGroup.add(item);
            animationMenu.add(item);
        }
        viewMenu.add(animationMenu);
        JMenu soundMenu = new JMenu("Sound");
        ButtonGroup soundGroup = new ButtonGroup();
        // Last non-off volume, so Settings' sound on/off restores the
        // level the player chose here instead of always Medium.
        SoundPlayer.Volume[] lastNonOffVolume = {
                soundPlayer.volume() != SoundPlayer.Volume.OFF
                        ? soundPlayer.volume() : loadLastSoundVolume()};
        java.util.Map<SoundPlayer.Volume, JRadioButtonMenuItem> soundItems =
                new java.util.EnumMap<>(SoundPlayer.Volume.class);
        for (SoundPlayer.Volume volume : SoundPlayer.Volume.values()) {
            JRadioButtonMenuItem item = new JRadioButtonMenuItem(volume.label());
            item.setSelected(soundPlayer.volume() == volume);
            item.addActionListener(e -> {
                soundPlayer.setVolume(volume);
                saveSoundVolume(volume);
                if (volume != SoundPlayer.Volume.OFF) {
                    lastNonOffVolume[0] = volume;
                    soundPlayer.newTurn(); // audible confirmation
                }
            });
            soundGroup.add(item);
            soundMenu.add(item);
            soundItems.put(volume, item);
        }
        viewMenu.add(soundMenu);
        viewMenu.addSeparator();
        JMenuItem settingsItem = new JMenuItem("Settings...");
        settingsItem.addActionListener(e -> SettingsDialog.show(frame, board,
                soundPlayer.volume() != SoundPlayer.Volume.OFF,
                new SettingsDialog.Listener() {
                    @Override public void boardStyle(boolean miniatures) {
                        saveBooleanPref("boardMiniatures", miniatures);
                    }
                    @Override public void sound(boolean on) {
                        SoundPlayer.Volume volume = on
                                ? lastNonOffVolume[0]
                                : SoundPlayer.Volume.OFF;
                        soundPlayer.setVolume(volume);
                        saveSoundVolume(volume);
                        soundItems.get(volume).setSelected(true);
                        if (on) soundPlayer.newTurn();
                    }
                    @Override public void grid(boolean on) {
                        saveBooleanPref("showGrid", on);
                    }
                    @Override public void hexNumbers(boolean on) {
                        saveBooleanPref("showHexNumbers", on);
                    }
                    @Override public void terrainLabels(boolean on) {
                        saveBooleanPref("showTerrainLabels", on);
                    }
                }));
        viewMenu.add(settingsItem);
        menuBar.add(viewMenu);

        JMenu referenceMenu = new JMenu("Reference");
        JMenuItem scenarioItem = new JMenuItem("Scenario info...");
        scenarioItem.addActionListener(e -> ScenarioInfoDialog.show(frame, controller));
        JMenuItem tablesItem = new JMenuItem("Tables...");
        tablesItem.addActionListener(e -> TablesDialog.show(frame, controller));
        JMenuItem howItem = new JMenuItem("How to play");
        howItem.addActionListener(e -> JOptionPane.showMessageDialog(frame, HOW_TO_PLAY,
                "How to play", JOptionPane.INFORMATION_MESSAGE));
        referenceMenu.add(scenarioItem);
        referenceMenu.add(tablesItem);
        referenceMenu.addSeparator();
        referenceMenu.add(howItem);
        menuBar.add(referenceMenu);
        frame.setJMenuBar(menuBar);

        boolean[] wasGameOver = {false};
        Runnable refresh = () -> {
            board.repaint();
            control.refresh();
            log.refresh();
            ScenarioInfoDialog.refreshIfShowing(controller);
            TablesDialog.refreshIfShowing(controller);
            GameState state = controller.state();
            if (!inList[0]) {
                frame.setTitle("Roundshot - " + ScenarioCatalog.displayName(state.scenario())
                        + " - turn " + state.turn() + "/" + state.scenario().turns()
                        + ", " + state.activeSide() + " to act, " + state.capAvailable() + " CAP"
                        + (state.pending() != null
                                ? " - decision for " + state.pending().decidingSide() : "")
                        + (state.phase() == GameState.Phase.GAME_OVER ? " - GAME OVER" : ""));
            }
            boolean gameOver = state.phase() == GameState.Phase.GAME_OVER;
            if (gameOver && !wasGameOver[0] && !inList[0]) {
                wasGameOver[0] = true;
                StringBuilder message = new StringBuilder();
                message.append(state.outcomeDescription()).append("\n\nFinal VP:\n");
                for (com.roundshot.core.Side side : state.scenario().sides()) {
                    message.append(side).append(": ").append(EventText.vp(state.totalVp(side)))
                            .append(" VP\n");
                }
                message.append("\nStart a new game from the scenario list, or Undo to play on.");
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(
                        frame, message.toString(), "Game over", JOptionPane.INFORMATION_MESSAGE));
            } else if (!gameOver) {
                wasGameOver[0] = false;
            }
        };
        refreshHolder[0] = refresh;
        controller.setListener(refresh);
        if (startInList) {
            showList[0].run();
        } else {
            cards.show(cardPanel, "game");
        }
        refresh.run();
        startAiScheduler(controller);

        frame.setSize(1280, 800);
        frame.setMinimumSize(new Dimension(1000, 700));
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
        if (!startInList) {
            board.requestFocusInWindow();
            controller.playGameStartSound();
        }
    }

    private static Animation.Speed loadAnimationSpeed() {
        try {
            String saved = java.util.prefs.Preferences
                    .userNodeForPackage(Main.class)
                    .get("animationSpeed", Animation.Speed.NORMAL.name());
            return Animation.Speed.valueOf(saved);
        } catch (RuntimeException e) {
            return Animation.Speed.NORMAL;
        }
    }

    private static SoundPlayer.Volume loadSoundVolume() {
        try {
            String saved = java.util.prefs.Preferences
                    .userNodeForPackage(Main.class)
                    .get("soundVolume", SoundPlayer.Volume.MEDIUM.name());
            return SoundPlayer.Volume.valueOf(saved);
        } catch (RuntimeException e) {
            return SoundPlayer.Volume.MEDIUM;
        }
    }

    private static void saveSoundVolume(SoundPlayer.Volume volume) {
        try {
            java.util.prefs.Preferences prefs =
                    java.util.prefs.Preferences.userNodeForPackage(Main.class);
            prefs.put("soundVolume", volume.name());
            if (volume != SoundPlayer.Volume.OFF) {
                prefs.put("lastSoundVolume", volume.name());
            }
        } catch (RuntimeException ignored) {
            // Preference storage is best-effort; the menu still works.
        }
    }

    private static void saveAnimationSpeed(Animation.Speed speed) {
        try {
            java.util.prefs.Preferences.userNodeForPackage(Main.class)
                    .put("animationSpeed", speed.name());
        } catch (RuntimeException ignored) {
            // Preference storage is best-effort; the menu still works.
        }
    }

    private static SoundPlayer.Volume loadLastSoundVolume() {
        try {
            String saved = java.util.prefs.Preferences
                    .userNodeForPackage(Main.class)
                    .get("lastSoundVolume", SoundPlayer.Volume.MEDIUM.name());
            SoundPlayer.Volume volume = SoundPlayer.Volume.valueOf(saved);
            return volume == SoundPlayer.Volume.OFF
                    ? SoundPlayer.Volume.MEDIUM : volume;
        } catch (RuntimeException e) {
            return SoundPlayer.Volume.MEDIUM;
        }
    }

    private static boolean loadBooleanPref(String key, boolean fallback) {
        try {
            return java.util.prefs.Preferences.userNodeForPackage(Main.class)
                    .getBoolean(key, fallback);
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static void saveBooleanPref(String key, boolean value) {
        try {
            java.util.prefs.Preferences.userNodeForPackage(Main.class)
                    .putBoolean(key, value);
        } catch (RuntimeException ignored) {
            // Preference storage is best-effort; the dialog still works.
        }
    }

    private static final String HOW_TO_PLAY =
            "The game opens at the scenario list (chronological by battle date;\n"
            + "beginner scenarios are starred). Pick a scenario, per-side control\n"
            + "(Human / AI Normal / AI Hard) and optional CAP handicaps, then Start.\n"
            + "Game -> Scenario list returns there without restarting; --scenario\n"
            + "<name> on the command line starts a scenario directly.\n\n"
            + "Hotseat (two humans, one mouse), vs the AI, or AI-vs-AI spectator.\n"
            + "The AI plan one-liner and spectator pause/step/speed controls are in\n"
            + "the AI strip at the bottom of the side panel. The active side acts,\n"
            + "then End Turn passes play. Scenario info and tables are in the\n"
            + "Reference menu (non-modal dialogs) and the panel buttons.\n\n"
            + "1. Click a bright (un-acted) unit or leader of the active side. The\n"
            + "   side panel shows its firepower by range, special rules and terrain\n"
            + "   rules; clicking any hex inspects it the same way.\n"
            + "2. The selected piece's move destinations and fire targets are\n"
            + "   already highlighted: hover to preview the route and the combat\n"
            + "   odds, click to act at once. For the other orders, choose an\n"
            + "   action category in the order grid (Move, Fire, Skirmish, ...);\n"
            + "   its legal hexes are highlighted: green move, red fire, orange\n"
            + "   close combat, purple charge, pink skirmish, cyan rally/CAP reduction.\n"
            + "3. In the category flow, click a highlighted hex to arm the action\n"
            + "   and see its preview (dice, modifiers, threshold, hit\n"
            + "   probabilities for combat), then click again or Confirm (always\n"
            + "   in the same place). Cycle path chooses another route;\n"
            + "   Cancel/Esc backs out one step, right-click clears the selection.\n"
            + "   Drag the map to pan and scroll the wheel to zoom in/out; the board\n"
            + "   fits the window on first show, and the map has no scrollbars.\n"
            + "4. A turn needs no input from the opponent. Defender reactions\n"
            + "   (D6 + named DRMs: give way, stand or firm), retreat hexes, hit\n"
            + "   ties, leader placement and ambush are automatic for human and AI\n"
            + "   alike; combat previews show the reaction odds and the log shows\n"
            + "   every roll. Yellow numbered hexes/buttons are only the active\n"
            + "   side's own choices: re-aiming fire, advancing after range-1 fire,\n"
            + "   or Army Commander replacement. The purple star in the scoreboard\n"
            + "   is the initiative holder, who acts first. When the second side can\n"
            + "   seize it, the End Turn button says Seize Initiative Possible and\n"
            + "   clicking it offers the attempt, a plain end of turn, or playing on.\n"
            + "5. Stacked hexes: click again to cycle pieces, or use the stack\n"
            + "   buttons under the context info.\n"
            + "6. Undo takes back the last command including its dice. Save stores\n"
            + "   the seed + command list and replays it on load.\n\n"
            + "Movement and combat are animated (volleys, sporadic light-infantry\n"
            + "fire, cannonballs, charge/close-combat lunges to the hex border;\n"
            + "effective fire looks heavier than fire with no effect). Click the\n"
            + "board or press Space to skip a step; View -> Animations sets\n"
            + "Off/Slow/Normal/Fast (remembered between runs). View ->\n"
            + "Settings switches counters/miniatures, sound on/off, and the\n"
            + "hex grid, hex numbers and terrain labels (also remembered).\n\n"
            + "Counters show type code + MP and VP (leaders: name + rating, gold with a\n"
            + "side-coloured border; AC = Army Commander). Dimmed = already acted.";

    /**
     * AI scheduling: a Swing timer polls for AI decisions; computation runs
     * on a single background thread (never the EDT), the chosen command is
     * submitted back on the EDT through the normal controller path, paced
     * by the AI speed setting so the human can follow. Stale results
     * (undo/new game/load meanwhile) are discarded by version check.
     * Spectator mode (both sides AI) uses the same loop with pause/step.
     */
    private static void startAiScheduler(GameController controller) {
        java.util.concurrent.ExecutorService executor =
                java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "hm-ai");
                    t.setDaemon(true);
                    return t;
                });
        boolean[] computing = {false};
        long[] nextAiAt = {0L};
        Timer timer = new Timer(90, e -> {
            if (computing[0] || controller.animationPlaying()
                    || !controller.isAiDeciding()) return;
            boolean step = controller.consumeAiStepRequest();
            if (controller.aiPaused() && !step) return;
            if (!step && System.currentTimeMillis() < nextAiAt[0]) return;
            computing[0] = true;
            int versionAtStart = controller.version();
            com.roundshot.core.Side decider = controller.decidingSide();
            var legal = controller.legalCommands();
            var stateCopy = controller.state().copyForSimulation();
            long budget = controller.state().pending() != null ? 400
                    : controller.controlFor(decider).difficulty()
                            .defaultBudgetMillis();
            executor.submit(() -> {
                com.roundshot.core.Command choice = controller.computeAiCommand(
                        decider, stateCopy, legal, budget);
                SwingUtilities.invokeLater(() -> {
                    computing[0] = false;
                    if (choice == null || controller.version() != versionAtStart
                            || !controller.isAiDeciding()) {
                        return; // stale: undo/new game/load happened
                    }
                    controller.submitAiCommand(choice);
                    nextAiAt[0] = System.currentTimeMillis()
                            + controller.aiSpeedMillis();
                });
            });
        });
        timer.start();
    }

    /**
     * Forces layout and a full content-pane repaint after a window state
     * change. One extra EDT turn lets the window manager's final configure
     * event land before the paint that clears stale pixels.
     */
    private static void refreshAfterWindowStateChange(JFrame frame) {
        SwingUtilities.invokeLater(() -> {
            frame.invalidate();
            frame.getContentPane().invalidate();
            frame.validate();
            frame.getContentPane().repaint();
            SwingUtilities.invokeLater(frame.getContentPane()::repaint);
        });
    }

    private static void showSaveDialog(JFrame frame, GameController controller) {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Save game (scenario + seed + command replay)");
        chooser.setFileFilter(new FileNameExtensionFilter("Roundshot save (*.roundshot, *.txt)",
                "roundshot", "txt"));
        chooser.setSelectedFile(new File(controller.scenario().name().replaceAll("\\s+", "-")
                + "-turn" + controller.state().turn() + ".roundshot"));
        if (chooser.showSaveDialog(frame) != JFileChooser.APPROVE_OPTION) return;
        try {
            controller.save(chooser.getSelectedFile().toPath());
            JOptionPane.showMessageDialog(frame,
                    "Saved " + controller.historySize() + " command(s) to "
                            + chooser.getSelectedFile().getName()
                            + ".\nLoading replays them from the seed, so the dice match exactly.",
                    "Save", JOptionPane.INFORMATION_MESSAGE);
        } catch (Exception e) {
            JOptionPane.showMessageDialog(frame, "Save failed: " + e.getMessage(),
                    "Save", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static void showLoadDialog(JFrame frame, GameController controller, Runnable onLoaded) {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Load game (replays seed + commands)");
        chooser.setFileFilter(new FileNameExtensionFilter("Roundshot save (*.roundshot, *.txt)",
                "roundshot", "txt"));
        if (chooser.showOpenDialog(frame) != JFileChooser.APPROVE_OPTION) return;
        try {
            controller.load(chooser.getSelectedFile().toPath());
            onLoaded.run();
        } catch (Exception e) {
            JOptionPane.showMessageDialog(frame,
                    "Load failed (current game untouched): " + e.getMessage(),
                    "Load", JOptionPane.ERROR_MESSAGE);
        }
    }

    // ------------------------------------------------------------- headless smoke / render test

    private static void runRenderTest(Path dataDir, Path pngPath, long seed, String scenarioName) throws Exception {
        DataLoader.LoadedData data = DataLoader.loadAll(dataDir);
        if (data.scenarios().isEmpty()) throw new IllegalStateException("No scenarios in " + dataDir);
        System.out.println("Scenarios available: "
                + data.scenarios().stream().map(ScenarioDef::name).toList());
        System.out.println("Graphics mode: " + GraphicsAssets.load().describe());
        ScenarioDef scenario = scenarioName == null ? pickDefaultScenario(data.scenarios())
                : data.scenarios().stream()
                        .filter(sc -> sc.name().equalsIgnoreCase(scenarioName))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException(
                                "No scenario named '" + scenarioName + "' in " + dataDir));
        GameController controller = new GameController(data, scenario, seed);
        BoardPanel board = new BoardPanel(controller);
        // Constructing the real panels headlessly exercises their layout code
        // (only Window/Frame/Dialog are unavailable without a display).
        ControlPanel control = new ControlPanel(controller, () -> {}, () -> {}, () -> {});
        LogPanel log = new LogPanel(controller);
        controller.setListener(() -> {
            board.repaint();
            control.refresh();
            log.refresh();
        });

        List<String> geometryProblems = BoardPanel.verifyGeometry();
        System.out.println("Geometry check (odd-r pointy-top, 113 hexes, neighbour distance + click round-trip): "
                + (geometryProblems.isEmpty() ? "PASS" : "FAIL " + geometryProblems));
        if (!geometryProblems.isEmpty()) throw new IllegalStateException("Geometry check failed");
        List<String> viewportProblems = board.verifyViewport();
        System.out.println("Viewport check (fit + zoom anchor + click round-trip + paint clip): "
                + (viewportProblems.isEmpty() ? "PASS" : "FAIL " + viewportProblems));
        if (!viewportProblems.isEmpty()) throw new IllegalStateException("Viewport check failed");

        System.out.println("Loaded scenario: " + scenario.name()
                + (scenario.provisional() ? " (provisional)" : "")
                + ", sides " + scenario.sides() + ", seed " + seed);
        printStateSummary("Initial", controller);

        writePng(board.renderToImage(), pngPath);
        System.out.println("Rendered initial board: " + pngPath + " (" + Files.size(pngPath) + " bytes)");

        renderAnimationFrames(controller, board, pngPath);
        settleDecisions(controller);
        renderCategorySelection(controller, board, pngPath);
        scriptedMove(controller);
        if (controller.canEndTurn()) {
            GameController.SubmitResult r = controller.endTurn();
            System.out.println("Scripted End Turn: " + (r.ok() ? "ok, " + r.events().size() + " event(s)"
                    : "rejected: " + r.error()));
        }
        settleDecisions(controller);
        checkSeizeMarking(controller, control, pngPath);
        if (controller.canEndTurn()) {
            GameController.SubmitResult r = controller.endTurn();
            System.out.println("Scripted End Turn (second side): "
                    + (r.ok() ? "ok, " + r.events().size() + " event(s)" : "rejected: " + r.error()));
        }
        settleDecisions(controller);
        printStateSummary("After scripted commands", controller);
        System.out.println("Commands in history: " + controller.historySize()
                + ", log lines: " + controller.logLines().size()
                + ", legal commands now: " + controller.legalCommands().size());

        Path afterPath = siblingPng(pngPath, "-after");
        writePng(board.renderToImage(), afterPath);
        System.out.println("Rendered board after commands: " + afterPath
                + " (" + Files.size(afterPath) + " bytes)");

        Path panelPath = siblingPng(pngPath, "-panel");
        writePng(renderPanel(control), panelPath);
        System.out.println("Rendered control panel: " + panelPath
                + " (" + Files.size(panelPath) + " bytes)");

        // Sidebar full-scale portrait: leader selected, then unit selected.
        GameState panelState = controller.state();
        if (!panelState.leaders().isEmpty()) {
            controller.selectLeader(panelState.leaders().get(0).id());
            control.refresh();
            Path leaderPanelPath = siblingPng(pngPath, "-panel-leader");
            writePng(renderPanel(control), leaderPanelPath);
            System.out.println("Rendered control panel with leader portrait ("
                    + panelState.leaders().get(0).name() + "): " + leaderPanelPath
                    + " (" + Files.size(leaderPanelPath) + " bytes)");
        }
        if (!panelState.units().isEmpty()) {
            controller.selectUnit(panelState.units().get(0).id());
            control.refresh();
            Path unitPanelPath = siblingPng(pngPath, "-panel-unit");
            writePng(renderPanel(control), unitPanelPath);
            System.out.println("Rendered control panel with unit icon ("
                    + panelState.units().get(0).type().code() + "): " + unitPanelPath
                    + " (" + Files.size(unitPanelPath) + " bytes)");
        }
        controller.clearSelection();
        control.refresh();

        // Right-panel states at both window heights (fixed zones, no
        // scrolling): nothing selected, bare hex, armed preview; plus the
        // scenario list and the two reference dialogs' contents.
        renderPanelStates(controller, control, pngPath);
        ScenarioListPanel scenarioList = new ScenarioListPanel(controller,
                (sc, controls, handicaps, sd, hist) -> {}, () -> {});
        scenarioList.prefill(scenario, controller.controls(),
                controller.capHandicaps(), false);
        Path list800 = siblingPng(pngPath, "-scenario-list-800");
        writePng(renderComponent(scenarioList, 1280, 746), list800);
        System.out.println("Rendered scenario list 1280x800: " + list800
                + " (" + Files.size(list800) + " bytes), selected "
                + scenarioList.selectedScenario().name());
        Path list1080 = siblingPng(pngPath, "-scenario-list-1080");
        writePng(renderComponent(scenarioList, 1920, 1026), list1080);
        System.out.println("Rendered scenario list 1920x1080: " + list1080
                + " (" + Files.size(list1080) + " bytes)");
        Path scenarioInfoPath = siblingPng(pngPath, "-scenario-info");
        writePng(renderComponent(ScenarioInfoDialog.contentPanel(controller), 640, 620),
                scenarioInfoPath);
        System.out.println("Rendered scenario info dialog content: " + scenarioInfoPath
                + " (" + Files.size(scenarioInfoPath) + " bytes)");
        Path tablesPath = siblingPng(pngPath, "-tables");
        writePng(renderComponent(TablesDialog.contentPanel(controller), 820, 600), tablesPath);
        System.out.println("Rendered tables dialog content: " + tablesPath
                + " (" + Files.size(tablesPath) + " bytes)");

        // Settings dialog content + display toggles (miniatures style,
        // grid/numbers/labels off), rendered headlessly; defaults are
        // counters with grid, numbers and labels on.
        if (board.miniatures() && System.getProperty("roundshot.miniatures") == null) {
            throw new IllegalStateException("miniatures on by default");
        }
        Path settingsPath = siblingPng(pngPath, "-settings");
        writePng(renderComponent(SettingsDialog.contentPanel(board, true,
                new SettingsDialog.Listener() {
                    @Override public void boardStyle(boolean m) {}
                    @Override public void sound(boolean on) {}
                    @Override public void grid(boolean on) {}
                    @Override public void hexNumbers(boolean on) {}
                    @Override public void terrainLabels(boolean on) {}
                }, () -> {}), 400, 410), settingsPath);
        System.out.println("Rendered settings dialog content: " + settingsPath
                + " (" + Files.size(settingsPath) + " bytes)");
        board.setMiniatures(true);
        board.setShowGrid(false);
        board.setShowHexNumbers(false);
        board.setShowTerrainLabels(false);
        if (!board.miniatures() || board.showGrid()
                || board.showHexNumbers() || board.showTerrainLabels()) {
            throw new IllegalStateException("display settings did not apply");
        }
        Path cleanBoardPath = siblingPng(pngPath, "-board-miniatures-clean");
        writePng(board.renderToImage(), cleanBoardPath);
        System.out.println("Rendered miniatures board, grid/numbers/labels off: "
                + cleanBoardPath + " (" + Files.size(cleanBoardPath) + " bytes)");
        board.setMiniatures(
                Boolean.getBoolean("roundshot.miniatures"));
        board.setShowGrid(true);
        board.setShowHexNumbers(true);
        board.setShowTerrainLabels(true);
        System.out.println("Display settings check: PASS");

        // AI smoke: spectator game (both sides AI Normal) stepped headlessly
        // through the same controller the UI scheduler uses.
        GameController aiController = new GameController(data, scenario, seed + 12345);
        aiController.newGame(scenario, seed + 12345,
                new GameController.SideControl[]{
                        GameController.SideControl.AI_NORMAL,
                        GameController.SideControl.AI_NORMAL},
                new int[]{0, 0});
        int aiSteps = 0;
        while (aiSteps < 40 && aiController.isAiDeciding()
                && aiController.stepAi()) {
            aiSteps++;
        }
        System.out.println("AI spectator smoke: " + aiSteps + " AI command(s), plan: "
                + aiController.aiPlanLines());
        if (aiSteps == 0) throw new IllegalStateException("AI made no progress");
        ControlPanel aiControl = new ControlPanel(aiController, () -> {}, () -> {}, () -> {});
        aiControl.refresh();
        Path aiPanelPath = siblingPng(pngPath, "-panel-ai");
        writePng(renderPanel(aiControl), aiPanelPath);
        System.out.println("Rendered control panel in AI spectator state ("
                + aiControl.contextState() + "): " + aiPanelPath
                + " (" + Files.size(aiPanelPath) + " bytes)");

        // Save/load replay + undo round-trip on a throwaway controller.
        Path savePath = Files.createTempFile("roundshot-smoke-", ".roundshot");
        try {
            controller.save(savePath);
            GameController reloaded = new GameController(data, scenario, 999L);
            reloaded.load(savePath);
            boolean same = reloaded.historySize() == controller.historySize()
                    && stateSignature(reloaded.state()).equals(stateSignature(controller.state()));
            System.out.println("Save/load replay check: " + (same ? "PASS" : "FAIL")
                    + " (" + reloaded.historySize() + " commands replayed)");
            if (!same) throw new IllegalStateException("Save/load replay diverged");
            boolean undone = reloaded.undo();
            System.out.println("Undo check: " + (undone && reloaded.historySize() == controller.historySize() - 1
                    ? "PASS" : "FAIL"));
            if (!undone) throw new IllegalStateException("Undo failed");
        } finally {
            Files.deleteIfExists(savePath);
        }
        System.out.println("Render test PASSED");
    }


    /**
     * Renders the right panel in nothing-selected, bare-hex and armed
     * states at the panel heights of 1280x800 and 1920x1080 windows.
     */
    private static void renderPanelStates(GameController controller, ControlPanel control,
                                          Path pngPath) throws Exception {
        controller.clearSelection();
        // clearSelection keeps the hex; click an empty hex then clear via
        // a fresh selection cycle is not possible, so render the hex state
        // first and label the nothing state from a fresh controller state
        // only when no hex is selected.
        GameState state = controller.state();
        Hex emptyHex = null;
        for (String label : new String[]{"A1", "A2", "B1", "M1", "A9", "M9"}) {
            Hex hex = HexGrid.parse(label);
            if (controller.piecesAt(hex).isEmpty()) {
                emptyHex = hex;
                if (state.terrainAt(hex) != com.roundshot.core.TerrainType.CLEAR) break;
            }
        }
        if (emptyHex != null) {
            controller.clickHex(emptyHex);
            control.refresh();
            for (int height : new int[]{PANEL_HEIGHT_800, PANEL_HEIGHT_1080}) {
                Path path = siblingPng(pngPath, "-panel-hex-" + height);
                writePng(renderPanel(control, height), path);
                System.out.println("Rendered control panel hex state " + emptyHex
                        + " at height " + height + ": " + path
                        + " (" + Files.size(path) + " bytes)");
            }
        }
        // Armed preview: first active unit with a Move, category + map click.
        boolean armedRendered = false;
        for (Unit unit : state.units()) {
            if (!unit.alive() || !unit.side().equals(state.activeSide())
                    || unit.actedThisTurn()) continue;
            controller.selectUnit(unit.id());
            GameController.Action move = null;
            for (GameController.Action a : controller.actionsForSelection()) {
                if (a.kind() == GameController.ActionKind.MOVE) { move = a; break; }
            }
            if (move == null) continue;
            controller.selectCategory(GameController.Category.MOVE);
            controller.clickHex(move.boardHex());
            if (controller.armed() == null) continue;
            control.refresh();
            for (int height : new int[]{PANEL_HEIGHT_800, PANEL_HEIGHT_1080}) {
                Path path = siblingPng(pngPath, "-panel-armed-" + height);
                writePng(renderPanel(control, height), path);
                System.out.println("Rendered control panel armed state ("
                        + controller.armed().label() + ") at height " + height + ": " + path
                        + " (" + Files.size(path) + " bytes)");
            }
            controller.cancelArmed();
            armedRendered = true;
            break;
        }
        if (!armedRendered) {
            System.out.println("Armed panel render: no active unit with a Move found.");
        }
        controller.clearSelection();
        control.refresh();
        Path nothingPath = siblingPng(pngPath, "-panel-nothing-" + PANEL_HEIGHT_1080);
        writePng(renderPanel(control, PANEL_HEIGHT_1080), nothingPath);
        System.out.println("Rendered control panel at height " + PANEL_HEIGHT_1080
                + " (" + control.contextState() + "): " + nothingPath
                + " (" + Files.size(nothingPath) + " bytes)");
    }


    /**
     * Deterministic animation frames: synthetic scripts from real units
     * of the loaded scenario, seeked to fixed progress fractions and
     * rendered. Also checks fire-style classification and skip/finish.
     */
    private static void setHexForTest(Unit unit, Hex hex) {
        try {
            var m = Unit.class.getDeclaredMethod("setHex", Hex.class);
            m.setAccessible(true);
            m.invoke(unit, hex);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void renderAnimationFrames(GameController controller,
                                              BoardPanel board, Path pngPath) throws Exception {
        GameState state = controller.state();
        java.util.Map<com.roundshot.core.UnitType, Unit> byType = new java.util.EnumMap<>(com.roundshot.core.UnitType.class);
        for (Unit u : state.units()) byType.putIfAbsent(u.type(), u);
        // Classification checks (data-driven, not name-based).
        java.util.Map<com.roundshot.core.UnitType, Animation.FireStyle> expected = java.util.Map.of(
                com.roundshot.core.UnitType.LI, Animation.FireStyle.VOLLEY,
                com.roundshot.core.UnitType.EL, Animation.FireStyle.VOLLEY,
                com.roundshot.core.UnitType.SK, Animation.FireStyle.SPORADIC,
                com.roundshot.core.UnitType.CV, Animation.FireStyle.CAVALRY_ORDERED,
                com.roundshot.core.UnitType.HU, Animation.FireStyle.CAVALRY_SPORADIC,
                com.roundshot.core.UnitType.DR, Animation.FireStyle.CAVALRY_SPORADIC,
                com.roundshot.core.UnitType.AR, Animation.FireStyle.CANNON);
        for (var entry : expected.entrySet()) {
            if (Animation.fireStyle(entry.getKey()) != entry.getValue()) {
                throw new IllegalStateException("Fire style for " + entry.getKey()
                        + " is " + Animation.fireStyle(entry.getKey())
                        + ", expected " + entry.getValue());
            }
        }
        System.out.println("Animation fire-style classification: PASS");

        // Cannon stagger: shots every 300 ms, flights overlapping.
        if (Animation.Fire.CANNON_SHOT_INTERVAL_MS != 300
                || Animation.Fire.CANNON_FLIGHT_MS
                        <= Animation.Fire.CANNON_SHOT_INTERVAL_MS) {
            throw new IllegalStateException("Cannon shots must stagger 300 ms "
                    + "with overlapping flights");
        }
        System.out.println("Animation cannon stagger check: PASS");

        // Continuity: lunge -> defender retreats -> attacker advances.
        // The defender must be held at its stack cell during the lunge
        // (not shown at its final hex), its retreat must start there,
        // the attacker must stay at the lunge border during the
        // retreat, and the advance must start at that border point.
        {
            GameState before = state.copy();
            java.util.List<Unit> units = before.units();
            Unit attacker = units.get(0);
            Unit defender = units.stream()
                    .filter(u -> !u.side().equals(attacker.side()))
                    .findFirst().orElseThrow();
            Unit stackMate = units.stream()
                    .filter(u -> u.side().equals(defender.side()) && u.id() != defender.id())
                    .findFirst().orElseThrow();
            Hex aHex = com.roundshot.core.HexGrid.parse("F5");
            Hex bHex = com.roundshot.core.HexGrid.neighbors(aHex).get(0);
            Hex cHex = com.roundshot.core.HexGrid.neighbors(bHex).stream()
                    .filter(h -> !h.equals(aHex)).findFirst().orElseThrow();
            setHexForTest(attacker, aHex);
            setHexForTest(defender, bHex);
            setHexForTest(stackMate, bHex);
            GameState after = before.copy();
            Unit afterDefender = after.unitById(defender.id());
            Unit afterAttacker = after.unitById(attacker.id());
            setHexForTest(afterDefender, cHex);
            setHexForTest(afterAttacker, bHex);
            Animation.Script script = Animation.build(null, java.util.List.of(
                    new com.roundshot.core.GameEvent.DiceRolled(attacker.id(),
                            com.roundshot.core.CombatKind.CLOSE, bHex,
                            java.util.List.of(6), java.util.List.of(), 4, 1),
                    new com.roundshot.core.GameEvent.UnitHit(defender.id(), 3),
                    new com.roundshot.core.GameEvent.Retreated(defender.id(), bHex, cHex),
                    new com.roundshot.core.GameEvent.Advanced(attacker.id(), aHex, bHex)),
                    before, after);
            // Retreat + advance play simultaneously: the attacker
            // follows the fleeing defender straight in.
            if (script.steps().size() != 2
                    || !(script.steps().get(0) instanceof Animation.Lunge lunge)
                    || !(script.steps().get(1) instanceof Animation.Parallel parallel)
                    || parallel.moves().size() != 2) {
                throw new IllegalStateException("Continuity script shape: " + script.steps());
            }
            Animation.Move retreat = parallel.moves().get(0);
            Animation.Move advance = parallel.moves().get(1);
            if (script.moraleAt(0).size() != 1
                    || script.moraleAt(0).get(0).placed().piece().unitId() != defender.id()
                    || script.moraleAt(0).get(0).losses() != 1) {
                throw new IllegalStateException("Morale hit not attached to lunge: "
                        + script.moraleAt(0));
            }
            System.out.println("Animation morale-hit (shake/red flash) check: PASS");
            Animation.Placed heldDefender = script.heldAt(0).stream()
                    .filter(h -> h.piece().unitId() == defender.id())
                    .findFirst().orElseThrow(() -> new IllegalStateException(
                            "Defender not held at graphical position during lunge"));
            if (Math.abs(retreat.fx() - heldDefender.x()) > 0.01
                    || Math.abs(retreat.fy() - heldDefender.y()) > 0.01) {
                throw new IllegalStateException("Retreat does not start where "
                        + "the defender was drawn");
            }
            if (!lunge.stayAtBorder()) {
                throw new IllegalStateException("Lunge must stay at border when advance follows");
            }
            var border = lunge.borderPoint();
            if (Math.abs(advance.fx() - border.x) > 0.01
                    || Math.abs(advance.fy() - border.y) > 0.01) {
                throw new IllegalStateException("Advance does not start at the lunge border");
            }
            System.out.println("Animation continuity (lunge/parallel retreat+advance) check: PASS");

            // Decision split: lunge script ends with the active side's
            // own pending choice, the attacker is carried at the border
            // into the next script -- never gliding back to its hex centre.
            GameState mid = before.copy();
            try {
                var setPending = GameState.class.getDeclaredMethod(
                        "setPending", com.roundshot.core.PendingDecision.class);
                setPending.setAccessible(true);
                setPending.invoke(mid, new com.roundshot.core.PendingDecision.AdvanceChoice(
                        attacker.side(), attacker.id(), bHex));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
            Animation.Script lungeOnly = Animation.build(null, java.util.List.of(
                    new com.roundshot.core.GameEvent.DiceRolled(attacker.id(),
                            com.roundshot.core.CombatKind.CLOSE, bHex,
                            java.util.List.of(6), java.util.List.of(), 4, 1)),
                    before, mid);
            Animation.Placed carried = lungeOnly.endPositions()
                    .get("u" + attacker.id());
            if (carried == null
                    || Math.abs(carried.x() - border.x) > 0.01
                    || Math.abs(carried.y() - border.y) > 0.01) {
                throw new IllegalStateException("Attacker not carried at lunge border: "
                        + carried);
            }
            Animation.Script retreatOnly = Animation.build(null, java.util.List.of(
                    new com.roundshot.core.GameEvent.Retreated(defender.id(), bHex, cHex)),
                    mid, mid, lungeOnly.endPositions());
            Animation.Placed heldCarried = retreatOnly.heldAt(0).stream()
                    .filter(h -> h.piece().unitId() == attacker.id())
                    .findFirst().orElseThrow(() -> new IllegalStateException(
                            "Carried attacker not held during retreat script"));
            if (Math.abs(heldCarried.x() - border.x) > 0.01) {
                throw new IllegalStateException("Carried attacker snapped home during retreat");
            }
            System.out.println("Animation carry-over across decision split check: PASS");

            // Wall-clock playback: one huge dt finishes the whole
            // script (dropped frames skip, never stretch).
            Animation.Player player = new Animation.Player();
            player.start(script, Animation.Speed.NORMAL);
            if (!player.advance(script.totalMillis(Animation.Speed.NORMAL) + 5000)
                    || player.playing()) {
                throw new IllegalStateException("Wall-clock advance did not finish script");
            }
            Animation.Player slow = new Animation.Player();
            slow.start(script, Animation.Speed.NORMAL);
            long elapsed = 0;
            while (slow.playing() && elapsed < 60_000) {
                slow.advance(97); // frames far slower than the 16 ms tick
                elapsed += 97;
            }
            long expectedMillis = script.totalMillis(Animation.Speed.NORMAL);
            if (elapsed < expectedMillis || elapsed > expectedMillis + 97) {
                throw new IllegalStateException("Slow-frame duration " + elapsed
                        + " ms, expected ~" + expectedMillis + " ms wall-clock");
            }
            System.out.println("Animation wall-clock duration check: PASS");
        }

        // Sound mapping + loading: every cue kind resolves to the
        // owner's effect for the acting piece, WAVs in assets/sfx
        // decode, and playback without an audio device is silent,
        // never an exception (headless CI).
        {
            java.util.function.BiFunction<Animation.Cue.Kind,
                    com.roundshot.core.UnitType, SoundPlayer.Sfx> map =
                    (kind, type) -> SoundPlayer.sfxFor(
                            new Animation.Cue(kind, type, false, false));
            Object[][] cases = {
                {Animation.Cue.Kind.MOVE, com.roundshot.core.UnitType.LI, SoundPlayer.Sfx.MARCH},
                {Animation.Cue.Kind.MOVE, com.roundshot.core.UnitType.CV, SoundPlayer.Sfx.GALOPP},
                {Animation.Cue.Kind.MOVE, com.roundshot.core.UnitType.AR, SoundPlayer.Sfx.WAGON},
                {Animation.Cue.Kind.CHARGE, com.roundshot.core.UnitType.CV, SoundPlayer.Sfx.CAVALRY_CHARGE},
                {Animation.Cue.Kind.CHARGE, com.roundshot.core.UnitType.LI, SoundPlayer.Sfx.MARCH},
                {Animation.Cue.Kind.VOLLEY, com.roundshot.core.UnitType.EL, SoundPlayer.Sfx.VOLLEY},
                {Animation.Cue.Kind.VOLLEY, com.roundshot.core.UnitType.CV, SoundPlayer.Sfx.SKIRMISH},
                {Animation.Cue.Kind.SPORADIC_FIRE, com.roundshot.core.UnitType.SK, SoundPlayer.Sfx.SKIRMISH},
                {Animation.Cue.Kind.CANNON, com.roundshot.core.UnitType.AR, SoundPlayer.Sfx.CANNON},
                {Animation.Cue.Kind.CLOSE_COMBAT, com.roundshot.core.UnitType.CV, SoundPlayer.Sfx.CAVALRY_CHARGE},
                {Animation.Cue.Kind.CLOSE_COMBAT, com.roundshot.core.UnitType.LI, SoundPlayer.Sfx.VOLLEY},
                {Animation.Cue.Kind.RALLY, null, SoundPlayer.Sfx.DRUMROLL},
                {Animation.Cue.Kind.IMPACT, com.roundshot.core.UnitType.LI, null},
            };
            for (Object[] c : cases) {
                var got = map.apply((Animation.Cue.Kind) c[0],
                        (com.roundshot.core.UnitType) c[1]);
                if (got != c[2]) {
                    throw new IllegalStateException("Sound mapping " + c[0]
                            + "/" + c[1] + ": got " + got + ", want " + c[2]);
                }
            }
            if (SoundPlayer.sfxFor(new Animation.Cue(
                    Animation.Cue.Kind.MOVE, null, true, false))
                    != SoundPlayer.Sfx.WAGON
                    || SoundPlayer.sfxFor(new Animation.Cue(
                    Animation.Cue.Kind.MOVE, null, false, true))
                    != SoundPlayer.Sfx.GALOPP) {
                throw new IllegalStateException("Sound mapping baggage/leader");
            }
            SoundPlayer sounds = SoundPlayer.load();
            System.out.println("Sound effects loaded: " + sounds.loadedCount()
                    + "/" + SoundPlayer.Sfx.values().length + " from assets/sfx");
            sounds.setVolume(SoundPlayer.Volume.HIGH);
            sounds.newTurn();
            sounds.onCue(new Animation.Cue(Animation.Cue.Kind.CANNON,
                    com.roundshot.core.UnitType.AR, false, false),
                    Animation.Speed.NORMAL);
            byte[] scaled = SoundPlayer.scale(
                    new byte[]{0, 64, 0, 64, 0, 64, 0, 64}, 8, 0.5, 4);
            if (scaled[1] != 32 || scaled[7] >= 32) {
                throw new IllegalStateException("Sound gain/fade scaling");
            }
            System.out.println("Sound mapping/loading check: PASS");
        }

        // Single-option pending decision auto-resolves without a prompt.
        // (Every decision the engine now raises has at least two options;
        // this is the controller's defensive path, exercised synthetically
        // with a one-target re-aim.)
        {
            GameState st = controller.state();
            Unit attacker = st.units().get(0);
            Unit defender = st.units().stream()
                    .filter(u -> !u.side().equals(attacker.side()))
                    .findFirst().orElseThrow();
            Hex target = com.roundshot.core.HexGrid.neighbors(attacker.hex()).get(0);
            Hex defenderHome = defender.hex();
            setHexForTest(defender, target);
            try {
                var setPending = GameState.class.getDeclaredMethod(
                        "setPending", com.roundshot.core.PendingDecision.class);
                setPending.setAccessible(true);
                setPending.invoke(st, new com.roundshot.core.PendingDecision.TargetChoice(
                        attacker.side(), attacker.id(), java.util.List.of(target), false, null));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
            int historyBefore = controller.historySize();
            if (!controller.autoResolveSingleOptionIfNeeded()) {
                throw new IllegalStateException("Single-option decision not auto-resolved");
            }
            if (controller.state().pending() != null
                    && controller.state().pending().options().size() == 1) {
                throw new IllegalStateException("Single-option decision still pending");
            }
            if (controller.historySize() <= historyBefore
                    || controller.logLines().stream()
                            .noneMatch(l -> l.contains("chosen automatically"))) {
                throw new IllegalStateException("Auto-choice not logged/recorded");
            }
            System.out.println("Single-option decision auto-resolve check: PASS");
            // Restore the real game: undo the synthetic resolution and
            // put the defender back (later render steps save/load).
            controller.undo();
            try {
                var setPending = GameState.class.getDeclaredMethod(
                        "setPending", com.roundshot.core.PendingDecision.class);
                setPending.setAccessible(true);
                setPending.invoke(controller.state(), (Object) null);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
            setHexForTest(controller.state().unitById(defender.id()), defenderHome);
        }

        Unit any = state.units().get(0);
        Unit line = byType.getOrDefault(com.roundshot.core.UnitType.LI, any);
        Unit light = byType.getOrDefault(com.roundshot.core.UnitType.SK,
                byType.getOrDefault(com.roundshot.core.UnitType.GR, any));
        Unit cavalry = byType.getOrDefault(com.roundshot.core.UnitType.CV, any);
        Unit dragoon = byType.getOrDefault(com.roundshot.core.UnitType.DR, any);
        Unit cannon = byType.getOrDefault(com.roundshot.core.UnitType.AR, any);
        Hex from = line.hex();
        Hex target = light.hex();
        java.util.List<Hex> neighbours = com.roundshot.core.HexGrid.neighbors(from);
        Hex step1 = neighbours.get(0);
        Hex step2 = com.roundshot.core.HexGrid.neighbors(step1).stream()
                .filter(h -> !h.equals(from)).findFirst().orElse(step1);

        record Frame(String name, Animation.Step step, double progress) {}
        java.util.List<Frame> frames = java.util.List.of(
                new Frame("move", new Animation.Move(Animation.Piece.of(line),
                        java.util.List.of(from, step1, step2), Animation.Tempo.NORMAL), 0.45),
                new Frame("charge", new Animation.Move(Animation.Piece.of(cavalry),
                        java.util.List.of(cavalry.hex(),
                                com.roundshot.core.HexGrid.neighbors(cavalry.hex()).get(0)),
                        Animation.Tempo.CHARGE), 0.6),
                new Frame("volley-hit", new Animation.Fire(Animation.Piece.of(line),
                        from, target, Animation.FireStyle.VOLLEY, 2, java.util.List.of(), 42L), 0.55),
                new Frame("volley-noeffect", new Animation.Fire(Animation.Piece.of(line),
                        from, target, Animation.FireStyle.VOLLEY, 0, java.util.List.of(), 42L), 0.55),
                new Frame("sporadic", new Animation.Fire(Animation.Piece.of(light),
                        target, from, Animation.FireStyle.SPORADIC, 1, java.util.List.of(), 7L), 0.55),
                new Frame("cavalry-ordered", new Animation.Fire(Animation.Piece.of(cavalry),
                        cavalry.hex(), target, Animation.FireStyle.CAVALRY_ORDERED, 1,
                        java.util.List.of(), 9L), 0.4),
                new Frame("cavalry-sporadic", new Animation.Fire(Animation.Piece.of(dragoon),
                        dragoon.hex(), target, Animation.FireStyle.CAVALRY_SPORADIC, 0,
                        java.util.List.of(), 11L), 0.55),
                new Frame("cannon-flight", new Animation.Fire(Animation.Piece.of(cannon),
                        cannon.hex(), target, Animation.FireStyle.CANNON, 1,
                        java.util.List.of(), 13L), 0.38),
                new Frame("cannon-impact", new Animation.Fire(Animation.Piece.of(cannon),
                        cannon.hex(), target, Animation.FireStyle.CANNON, 2,
                        java.util.List.of(), 13L), 0.52),
                new Frame("lunge", new Animation.Lunge(Animation.Piece.of(cavalry),
                        cavalry.hex(),
                        com.roundshot.core.HexGrid.neighbors(cavalry.hex()).get(0),
                        1, java.util.List.of(), 17L), 0.5));
        for (Frame frame : frames) {
            controller.playAnimationForTest(
                    new Animation.Script(java.util.List.of(frame.step())), frame.progress());
            if (!controller.animationPlaying()) {
                throw new IllegalStateException("Animation frame " + frame.name() + " not playing");
            }
            Path path = siblingPng(pngPath, "-anim-" + frame.name());
            writePng(board.renderToImage(), path);
            System.out.println("Rendered animation frame " + frame.name() + ": " + path
                    + " (" + Files.size(path) + " bytes)");
        }
        // Skip finishes the current step; finish-all clears the script.
        controller.skipAnimationStep();
        if (controller.animationPlaying()) {
            throw new IllegalStateException("Skip did not finish the animation step");
        }
        controller.playAnimationForTest(new Animation.Script(java.util.List.of(
                frames.get(0).step(), frames.get(2).step())), 0.2);
        controller.finishAnimation();
        if (controller.animationPlaying()) {
            throw new IllegalStateException("Finish-all did not clear the animation");
        }
        System.out.println("Animation skip/finish check: PASS");
    }

    /** Panel height in a 1280x800 window (full height minus menu/title). */
    private static final int PANEL_HEIGHT_800 = 746;
    /** Panel height in a 1920x1080 window (full height minus menu/title). */
    private static final int PANEL_HEIGHT_1080 = 1026;

    private static BufferedImage renderPanel(ControlPanel control) {
        return renderPanel(control, PANEL_HEIGHT_800);
    }

    private static BufferedImage renderPanel(ControlPanel control, int height) {
        return renderComponent(control, ControlPanel.PANEL_WIDTH, height);
    }

    private static BufferedImage renderComponent(java.awt.Component component,
                                                 int width, int height) {
        component.setSize(width, height);
        // Twice: the first pass may rebuild size-dependent content
        // (HexInfoPanel portrait/wrap), the second lays out the result.
        layoutTree(component);
        layoutTree(component);
        BufferedImage image = new BufferedImage(width, height,
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = image.createGraphics();
        try {
            component.paint(g2);
        } finally {
            g2.dispose();
        }
        return image;
    }

    /** Recursive doLayout so panels paint correctly without a showing Window. */
    private static void layoutTree(java.awt.Component component) {
        if (component instanceof java.awt.Container container) {
            container.doLayout();
            for (java.awt.Component child : container.getComponents()) layoutTree(child);
        }
    }

    private static void printStateSummary(String label, GameController controller) {
        GameState state = controller.state();
        System.out.println(label + ": turn " + state.turn() + "/" + state.scenario().turns()
                + ", phase " + state.phase()
                + ", active " + state.activeSide()
                + ", initiative " + state.initiativeHolder()
                + ", CAP available " + state.capAvailable()
                + ", pending " + (state.pending() == null ? "none"
                        : state.pending().decidingSide() + ": " + state.pending().description())
                + ", legal commands " + controller.legalCommands().size());
        for (com.roundshot.core.Side side : state.scenario().sides()) {
            System.out.println("  " + side + ": base CAP " + state.baseCap(side)
                    + ", stored " + state.capStored(side)
                    + ", VP " + EventText.vp(state.totalVp(side)));
        }
    }

    /**
     * After the first side ends its turn the human second side normally
     * meets the seize criteria: the End Turn button must then carry the
     * exact marking, and the panel is rendered in that state at both
     * window heights (scoreboard initiative star included).
     */
    private static void checkSeizeMarking(GameController controller, ControlPanel control,
                                          Path pngPath) throws Exception {
        control.refresh();
        if (!controller.seizePossibleForHuman()) {
            System.out.println("Seize marking check: no seize available here ("
                    + controller.seizeIneligibilityReason() + "), button is \""
                    + control.endTurnButtonText() + "\"");
            if ("Seize Initiative Possible".equals(control.endTurnButtonText())) {
                throw new IllegalStateException("End Turn marked for a seize that is not legal");
            }
            return;
        }
        if (!"Seize Initiative Possible".equals(control.endTurnButtonText())) {
            throw new IllegalStateException("End Turn button is \""
                    + control.endTurnButtonText() + "\", expected the exact seize marking");
        }
        GameController.SeizeInfo info = controller.seizeInfo();
        System.out.println("Seize marking check: PASS (button \"Seize Initiative Possible\", "
                + info.challenger() + " vs holder " + info.holder() + ", "
                + EventText.percent(info.successProbability()) + " success, "
                + info.attemptsLeft() + " attempt(s) left, " + info.capAvailable() + " CAP)");
        for (int height : new int[]{PANEL_HEIGHT_800, PANEL_HEIGHT_1080}) {
            Path path = siblingPng(pngPath, "-panel-seize-" + height);
            writePng(renderPanel(control, height), path);
            System.out.println("Rendered control panel, seize possible, at height "
                    + height + ": " + path + " (" + Files.size(path) + " bytes)");
        }
    }

    /** Answers the active side's pending decisions (declining AC replacement). */
    private static void settleDecisions(GameController controller) {
        for (int i = 0; i < 20; i++) {
            GameState state = controller.state();
            if (state.phase() == GameState.Phase.GAME_OVER) return;
            PendingDecision pending = state.pending();
            if (pending == null) return;
            if (!pending.decidingSide().equals(state.activeSide())) {
                throw new IllegalStateException("Pending decision for the non-active side: "
                        + pending);
            }
            int option = pending instanceof PendingDecision.AcReplacement
                    ? pending.options().size() - 1 : 0;
            GameController.SubmitResult r = controller.resolveDecision(option);
            System.out.println("Scripted decision (" + pending.decidingSide() + ": "
                    + pending.description() + ") -> " + pending.options().get(option)
                    + ": " + (r.ok() ? "ok" : "rejected: " + r.error()));
            if (!r.ok()) return;
        }
    }

    /**
     * Selects the first active unit with a Move category, chooses the
     * category (as the side-panel button does) and renders the board with
     * the destination hexes highlighted, then backs out.
     */
    private static void renderCategorySelection(GameController controller, BoardPanel board,
                                                Path pngPath) throws Exception {
        GameState state = controller.state();
        for (Unit unit : state.units()) {
            if (!unit.alive() || !unit.side().equals(state.activeSide()) || unit.actedThisTurn()) continue;
            controller.selectUnit(unit.id());
            boolean hasMove = controller.categories().stream()
                    .anyMatch(c -> c.category() == GameController.Category.MOVE);
            if (!hasMove) continue;
            controller.selectCategory(GameController.Category.MOVE);
            System.out.println("Category selection: " + EventText.unitName(state, unit.id())
                    + " categories " + controller.categories().stream()
                            .map(GameController.CategoryInfo::label).toList()
                    + ", highlighted destination hexes " + controller.highlightKinds().keySet());
            Path categoryPath = siblingPng(pngPath, "-category");
            writePng(board.renderToImage(), categoryPath);
            System.out.println("Rendered board with Move category highlighted: " + categoryPath
                    + " (" + Files.size(categoryPath) + " bytes)");
            controller.cancelArmed();
            controller.clearSelection();
            return;
        }
        System.out.println("Category selection render: no active unit with a Move category.");
    }

    /** Selects the first active unit with a legal move and plays it via category + board click. */
    private static void scriptedMove(GameController controller) {
        GameState state = controller.state();
        for (Unit unit : state.units()) {
            if (!unit.alive() || !unit.side().equals(state.activeSide()) || unit.actedThisTurn()) continue;
            controller.selectUnit(unit.id());
            List<GameController.Action> actions = controller.actionsForSelection();
            GameController.Action move = null;
            for (GameController.Action a : actions) {
                if (a.kind() == GameController.ActionKind.MOVE) {
                    move = a;
                    break;
                }
            }
            System.out.println("Selected " + EventText.unitName(state, unit.id())
                    + ": " + actions.size() + " legal action(s) in categories "
                    + controller.categories().stream()
                            .map(GameController.CategoryInfo::label).toList());
            if (move == null) continue;
            controller.selectCategory(GameController.Category.MOVE);
            String clicked = controller.clickHex(move.boardHex());
            System.out.println("Scripted click " + move.boardHex() + ": " + clicked);
            if (controller.armed() != null) {
                System.out.println("Preview: " + controller.armedPreviewText().replace('\n', ' '));
                GameController.SubmitResult r = controller.confirmArmed();
                System.out.println("Scripted confirm move: "
                        + (r.ok() ? "ok, " + r.events().size() + " event(s)" : "rejected: " + r.error()));
                if (r.ok()) {
                    settleDecisions(controller);
                    return;
                }
            }
        }
        for (Leader leader : state.leaders()) {
            if (!leader.alive() || !leader.side().equals(state.activeSide()) || leader.actedThisTurn()) continue;
            controller.selectLeader(leader.id());
            for (GameController.Action a : controller.actionsForSelection()) {
                if (a.kind() == GameController.ActionKind.LEADER_MOVE) {
                    controller.armAction(a);
                    GameController.SubmitResult r = controller.confirmArmed();
                    System.out.println("Scripted leader move " + a.label() + ": "
                            + (r.ok() ? "ok" : "rejected: " + r.error()));
                    if (r.ok()) {
                        settleDecisions(controller);
                        return;
                    }
                    break;
                }
            }
        }
        System.out.println("Scripted move: no legal unit/leader move found (provisional data?)");
    }

    private static String stateSignature(GameState state) {
        StringBuilder sb = new StringBuilder();
        sb.append(state.turn()).append('|').append(state.phase()).append('|')
                .append(state.activeSide()).append('|').append(state.capAvailable());
        for (Unit u : state.units()) {
            sb.append("|U").append(u.id()).append('@').append(u.hex())
                    .append(",mp").append(u.mp()).append(u.escaped() ? ",escaped" : u.alive() ? "" : ",dead");
        }
        for (Leader l : state.leaders()) {
            sb.append("|L").append(l.id()).append('@').append(l.hex())
                    .append(l.alive() ? "" : ",dead");
        }
        for (BaggageTrain b : state.baggage()) {
            sb.append("|B").append(b.id()).append('@').append(b.hex())
                    .append(b.alive() ? "" : ",destroyed");
        }
        return sb.toString();
    }

    private static Path siblingPng(Path path, String suffix) {
        String name = path.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String renamed = dot > 0 ? name.substring(0, dot) + suffix + name.substring(dot)
                : name + suffix + ".png";
        Path parent = path.getParent();
        return parent == null ? Path.of(renamed) : parent.resolve(renamed);
    }

    private static void writePng(BufferedImage image, Path path) throws Exception {
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        if (!ImageIO.write(image, "png", path.toFile())) {
            throw new IllegalStateException("No PNG writer available for " + path);
        }
    }
}
