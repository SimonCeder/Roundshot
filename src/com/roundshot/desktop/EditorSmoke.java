package com.roundshot.desktop;

import com.roundshot.core.ChartData;
import com.roundshot.core.GameState;
import com.roundshot.core.Hex;
import com.roundshot.core.HexGrid;
import com.roundshot.core.Leader;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.Side;
import com.roundshot.core.TerrainType;
import com.roundshot.core.Unit;
import com.roundshot.core.UnitType;
import com.roundshot.data.DataLoader;
import com.roundshot.data.ScenarioDraft;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Headless scenario-editor smoke test, run by {@link UiFuzz} and on its
 * own for previews: {@code EditorSmoke [dataDir] [previewDir]}.
 *
 * <p>It drives the real {@link EditorPanel} the window shows — tools,
 * palettes, piece editing and moving, hex directives, trait / victory /
 * directive forms, side renaming, live validation, save and reopen,
 * test-play handoff and one quick AI-vs-AI game — on the shipped Kalisz
 * file and on synthetic drafts carrying every directive, and renders
 * the panel to check it is not blank. Nothing shipped is written: saves
 * go to a temporary directory, previews only where asked.
 */
final class EditorSmoke {
    private EditorSmoke() {}

    private static int checks;

    private static void check(boolean condition, String name) {
        checks++;
        if (!condition) throw new IllegalStateException("editor smoke FAILED: " + name);
    }

    private static Hex h(String label) { return HexGrid.parse(label); }

    public static void main(String[] args) throws Exception {
        Path dataDir = args.length > 0 ? Path.of(args[0]) : Path.of("data");
        Path previews = args.length > 1 ? Path.of(args[1]) : null;
        System.out.println(run(DataLoader.loadAll(dataDir), dataDir, previews));
    }

    static String run(DataLoader.LoadedData data, Path dataDir, Path previewDir)
            throws IOException {
        checks = 0;
        Path kalisz;
        try (var files = Files.list(dataDir.resolve("scenarios"))) {
            kalisz = files.filter(p -> p.getFileName().toString().endsWith(".scenario"))
                    .sorted().findFirst()
                    .orElseThrow(() -> new IllegalStateException("no shipped scenario"));
        }
        List<Object[]> testGames = new ArrayList<>();
        ScenarioEditor.Host host = (scenario, controls) ->
                testGames.add(new Object[]{scenario, controls});

        EditorPanel panel = new EditorPanel(data, dataDir, ScenarioDraft.blank(), null, host);
        check(!panel.validation().errors().isEmpty(),
                "a blank battle reports what it still needs");
        panel.loadFile(kalisz);
        check(panel.validation().errors().isEmpty(),
                "Kalisz opens clean: " + panel.validation().errors());
        check(!panel.isDirty(), "a freshly opened file is not dirty");
        panel.selectHex(h("E5"));
        check(panel.pieceList().getModel().getSize() == 3,
                "E5 lists its unit, artillery and Mardefelt");
        panel.setSize(1600, 1000);
        layout(panel);
        check(panel.boardPanel().hexAt(panel.boardPanel().getWidth() / 2,
                panel.boardPanel().getHeight() / 2) != null,
                "the middle of the board is a hex, board "
                        + panel.boardPanel().getWidth() + "x" + panel.boardPanel().getHeight());
        if (previewDir != null) {
            Files.createDirectories(previewDir);
            render(panel, previewDir.resolve("01-kalisz-editor.png"));
            panel.selectTab(1);
            render(panel, previewDir.resolve("02-scenario-fields.png"));
            panel.selectTab(2);
            render(panel, previewDir.resolve("03-traits.png"));
            panel.selectTab(3);
            render(panel, previewDir.resolve("05-victory.png"));
            panel.selectTab(4);
            render(panel, previewDir.resolve("06-special-rules.png"));
            panel.selectTab(0);
        }
        check(nonBlank(render(panel, null)), "the editor renders a real board");

        // Terrain painting, drag, right-click clear, VP hexes.
        panel.setTool(EditorPanel.Tool.TERRAIN);
        panel.terrainChoice().setSelectedItem(TerrainType.ENTRENCHMENT);
        panel.facingChoice().setSelectedItem(1);
        panel.hexTouched(h("A1"), false, false);
        panel.hexTouched(h("B1"), false, true);
        check(panel.draft().terrain().get(h("A1")).facing() == 1,
                "entrenchment keeps its facing");
        check(panel.draft().terrainAt(h("B1")) == TerrainType.ENTRENCHMENT,
                "drag paints");
        panel.hexTouched(h("B1"), true, false);
        check(panel.draft().terrainAt(h("B1")) == TerrainType.CLEAR, "right-click clears");
        panel.setTool(EditorPanel.Tool.VP);
        panel.vpChoice().setValue(1.5);
        panel.hexTouched(h("C1"), false, false);
        check(panel.draft().vpHexes().get(h("C1")) == 1.5, "VP hex set");

        // A named unit from the palette, edited in place, then moved.
        panel.setTool(EditorPanel.Tool.UNIT);
        panel.unitPaletteForm().side.setSelectedIndex(0);
        panel.unitPaletteForm().type.setSelectedItem(UnitType.LI);
        panel.unitPaletteForm().name.setText("Ångermanlands regemente");
        int units = panel.draft().units().size();
        panel.hexTouched(h("C2"), false, false);
        check(panel.draft().units().size() == units + 1, "unit placed");
        check("Ångermanlands regemente".equals(
                panel.draft().unitsAt(h("C2")).get(0).name()), "Unicode unit name kept");
        panel.unitEditForm().mp.setValue(3);
        panel.applyPiece();
        check(panel.draft().unitsAt(h("C2")).get(0).mp() == 3, "piece edit applied");
        panel.beginMovePiece();
        panel.hexTouched(h("C3"), false, false);
        check(panel.draft().unitsAt(h("C2")).isEmpty()
                && panel.draft().unitsAt(h("C3")).size() == 1, "piece moved");

        // Leaders stay uniquely named; baggage places; erase knows its target.
        panel.setTool(EditorPanel.Tool.LEADER);
        panel.leaderPaletteForm().name.setText("Mardefelt");
        panel.hexTouched(h("C3"), false, false);
        check(panel.draft().leadersAt(h("C3")).get(0).name().equals("Mardefelt_2"),
                "a duplicate leader name gets a number");
        panel.setTool(EditorPanel.Tool.BAGGAGE);
        panel.hexTouched(h("A9"), false, false);
        check(panel.draft().baggageAt(h("A9")).size() == 1, "baggage placed");
        panel.setTool(EditorPanel.Tool.ERASE);
        panel.eraseChoice().setSelectedItem("VP hex");
        panel.hexTouched(h("C1"), false, false);
        check(!panel.draft().vpHexes().containsKey(h("C1")), "erase VP only");

        // Hex directives on the selected hex.
        panel.setTool(EditorPanel.Tool.SELECT);
        panel.selectHex(h("E5"));
        panel.overstackBox().doClick();
        panel.exitBoxes()[0].doClick();
        check(panel.draft().overstackHexes().contains(h("E5"))
                && panel.draft().exitHexes().size() == 1, "overstack and exit ticked");

        // Trait, victory and directive forms.
        panel.traitSideCombo().setSelectedIndex(0);
        panel.traitCombo().setSelectedItem("VOLLEY_FIRE");
        panel.traitTypes().set(Set.of(UnitType.LI));
        panel.traitTerrains().set(Set.of());
        panel.traitNationality().setSelectedItem("SWEDEN");
        panel.traitNationality().getEditor().setItem("SWEDEN");
        panel.addTraitFromForm();
        ScenarioDef.SsrAssignment trait = panel.draft().ssrAssignments()
                .get(panel.draft().ssrAssignments().size() - 1);
        check(trait.name().equals("VOLLEY_FIRE") && trait.scopeTypes().equals(Set.of(UnitType.LI))
                && "SWEDEN".equals(trait.nationality()), "scoped trait assignment");
        panel.victorySideCombo().setSelectedIndex(0);
        panel.victoryGroupCombo().setSelectedIndex(0);
        panel.conditionCombo().setSelectedIndex(4);
        panel.conditionHex().setText("B5");
        panel.addVictoryFromForm();
        check(panel.draft().victoryGroups().stream().anyMatch(g -> g.conditions().stream()
                .anyMatch(c -> c instanceof ScenarioDef.VictoryCondition.HoldHex)),
                "hold-hex victory added");
        panel.directiveCombo().setSelectedIndex(0);
        panel.directiveSideCombo().setSelectedIndex(0);
        panel.directiveTypeCombo().setSelectedItem(UnitType.AR);
        panel.directiveNumber().setValue(2);
        panel.addDirectiveFromForm();
        check(panel.draft().immobile().size() == 1, "immobile directive added");

        // Field text that does not parse is an error, not a silent guess.
        panel.dateField().setText("29 October 1706");
        check(panel.validation().errors().stream().anyMatch(e -> e.contains("yyyy-MM-dd")),
                "a half-typed date is named in validation");
        check(panel.isDirty(), "edits are dirty");
        panel.dateField().setText("1706-10-29");

        // Save and reopen: the edited draft, exactly.
        Path temp = Files.createTempDirectory("roundshot-editor-smoke");
        Path saved = temp.resolve("edited.scenario");
        ScenarioDef before = panel.draft().toScenarioDef();
        panel.saveTo(saved);
        check(!panel.isDirty(), "saving clears the dirty mark");
        check(ScenarioDraft.load(saved).toScenarioDef().equals(before),
                "edited scenario round-trips through the file");

        everyDirectiveSurvives(data, dataDir, kalisz, host, temp);
        renamingCarriesReferences(data, dataDir, kalisz, host);
        capCostAtMostText(dataDir, kalisz);

        // Test play and the quick AI batch, from a clean draft.
        EditorPanel clean = new EditorPanel(data, dataDir, ScenarioDraft.blank(), null, host);
        clean.loadFile(kalisz);
        clean.testPlay(EditorPanel.TestMode.FIRST_SIDE);
        check(testGames.size() == 1, "test play hands the draft to the host");
        GameController.SideControl[] controls =
                (GameController.SideControl[]) testGames.get(0)[1];
        check(controls[0] == GameController.SideControl.HUMAN
                && controls[1] == GameController.SideControl.AI_NORMAL,
                "first-listed side human, the other AI");
        String report = clean.quickAiRun(clean.draft().toScenarioDef(), 1, 7000L);
        check(report.contains("1 AI-vs-AI games") && report.contains("not a balance"),
                "quick AI run reports honestly: " + report);

        if (previewDir != null) {
            EditorPanel blank = new EditorPanel(data, dataDir, ScenarioDraft.blank(),
                    null, host);
            render(blank, previewDir.resolve("04-new-battle-validation.png"));
        }
        return "EditorSmoke: " + checks + " checks, ok"
                + (previewDir == null ? "" : ", previews in " + previewDir);
    }

    /** A draft with every directive, opened in the editor and saved again. */
    private static void everyDirectiveSurvives(DataLoader.LoadedData data, Path dataDir,
                                               Path kalisz, ScenarioEditor.Host host,
                                               Path temp) throws IOException {
        ScenarioDraft d = ScenarioDraft.load(kalisz);
        Side a = d.sides().get(0);
        Side b = d.sides().get(1);
        d.setHillEffects(ScenarioDef.HillEffects.ALWAYS);
        d.capSchedule().add(new ScenarioDef.CapSchedule(b, 4, 5));
        d.impassableTerrain().add(TerrainType.RIVER);
        d.terrainEffectOverrides().put(TerrainType.WOODS,
                new ScenarioDef.TerrainEffectOverride(false, null));
        d.fortifiedCityHexes().add(h("B5"));
        d.overstackHexes().add(h("E5"));
        d.immobile().add(new ScenarioDef.Immobility(a, UnitType.AR, 2));
        d.ignoreEntrenchment().add(new ScenarioDef.IgnoreEntrenchment(
                b, "RUSSIA", Set.of(UnitType.DR)));
        d.ambushAchieved().add(new ScenarioDef.AmbushAchieved(a, Set.of(UnitType.SK), 3));
        d.leaderMoveLimits().put("Mardefelt", 2);
        d.vpHexGroups().add(new ScenarioDef.VpHexGroup(a, TerrainType.TOWN, 1, 1.0));
        d.exitHexes().add(new ScenarioDef.ExitHex(a, h("A5")));
        d.ssrAssignments().add(new ScenarioDef.SsrAssignment(
                b, "VOLLEY_FIRE", false, Set.of(UnitType.LI), null, Set.of()));
        d.victoryGroups().add(new ScenarioDef.VictoryGroup(a, true, List.of(
                new ScenarioDef.VictoryCondition.VpAtLeast(3),
                new ScenarioDef.VictoryCondition.LeaderAlive("Mardefelt"))));
        d.setTimeout(new ScenarioDef.TimeoutOutcome.SideWinsIfLeaderAlive(a, "Mardefelt"));
        ScenarioDef.UnitSpec first = d.units().get(0);
        d.units().set(0, new ScenarioDef.UnitSpec(first.side(), first.type(), first.mp(),
                first.vp(), first.nationality(), first.hex(), true, "Livgardet — test"));
        EditorPanel panel = new EditorPanel(data, dataDir, d, null, host);
        panel.refreshAll();
        Path saved = temp.resolve("every-directive.scenario");
        panel.saveTo(saved);
        check(ScenarioDraft.load(saved).toScenarioDef().equals(d.toScenarioDef()),
                "every directive survives the editor and the file");
        for (int kind = 0; kind < 6; kind++) {
            panel.directiveCombo().setSelectedIndex(kind);
            check(panel.directiveList().getModel().getSize() >= 1,
                    "directive tab lists kind " + kind);
        }
    }

    private static void renamingCarriesReferences(DataLoader.LoadedData data, Path dataDir,
                                                  Path kalisz, ScenarioEditor.Host host)
            throws IOException {
        ScenarioDraft d = ScenarioDraft.load(kalisz);
        Side a = d.sides().get(0);
        d.exitHexes().add(new ScenarioDef.ExitHex(a, h("A5")));
        d.vpHexGroups().add(new ScenarioDef.VpHexGroup(a, TerrainType.TOWN, 1, 1.0));
        d.victoryGroups().add(new ScenarioDef.VictoryGroup(a, false, List.of(
                new ScenarioDef.VictoryCondition.EliminateAllUnits(d.sides().get(1)))));
        EditorPanel panel = new EditorPanel(data, dataDir, d, null, host);
        check(panel.renameSides("RED", "BLUE") == null, "rename accepted");
        check(d.sides().equals(List.of(new Side("RED"), new Side("BLUE")))
                && d.units().stream().allMatch(u -> d.sides().contains(u.side()))
                && d.leaders().stream().allMatch(l -> d.sides().contains(l.side()))
                && d.ssrAssignments().stream().allMatch(s -> d.sides().contains(s.side()))
                && d.exitHexes().get(0).side().equals(new Side("RED"))
                && d.timeout() instanceof ScenarioDef.TimeoutOutcome.SideWins w
                        && d.sides().contains(w.side()),
                "every reference followed the rename");
        check(panel.renameSides("BLUE", "RED") == null, "a straight swap works");
        check(d.sides().equals(List.of(new Side("BLUE"), new Side("RED"))),
                "swapped side order kept");
        check(panel.renameSides("Two Words", "RED") != null, "a side name is one token");
    }

    /** The restored CAP_COST_AT_MOST code, as the unit panel would say it. */
    private static void capCostAtMostText(Path dataDir, Path kalisz) throws IOException {
        ChartData charts = DataLoader.loadCharts(dataDir.resolve("charts"));
        DataLoader.parseSsr(charts, "ssr.txt",
                "ssr TEST_CAP_CAP effect CAP_COST_AT_MOST CLOSE 2 INFANTRY\n");
        check(InfoText.ssrEffectSummary(charts.ssrEffects("TEST_CAP_CAP").get(0))
                .contains("Close Combat costs at most 2 CAP"),
                "CAP_COST_AT_MOST described in words");
        ScenarioDraft d = ScenarioDraft.load(kalisz);
        d.ssrAssignments().add(new ScenarioDef.SsrAssignment(d.sides().get(0),
                "TEST_CAP_CAP", true));
        GameState state = new GameState(d.toScenarioDef(), charts);
        Unit infantry = state.units().stream()
                .filter(u -> u.side().equals(d.sides().get(0))
                        && u.type() == UnitType.EL).findFirst().orElseThrow();
        check(InfoText.actionCap(state, "CLOSE", infantry) == 2,
                "the panel's CAP cost honours the cap");
        check(InfoText.unitSpecialRules(state, infantry).stream()
                .anyMatch(r -> r.contains("at most 2 CAP")),
                "the trait is listed for the unit it covers");
        check(state.leaders().stream().anyMatch(
                l -> l.role() == Leader.Role.ARMY_COMMANDER), "sanity: commanders exist");
    }

    private static BufferedImage render(EditorPanel panel, Path path) throws IOException {
        panel.setSize(1600, 1000);
        layout(panel);
        BufferedImage image = new BufferedImage(1600, 1000, BufferedImage.TYPE_INT_RGB);
        Graphics2D g2 = image.createGraphics();
        try {
            panel.paint(g2);
        } finally {
            g2.dispose();
        }
        if (path != null) ImageIO.write(image, "png", path.toFile());
        return image;
    }

    /** Headless panels are never shown, so lay the tree out by hand. */
    private static void layout(java.awt.Container container) {
        container.doLayout();
        for (java.awt.Component child : container.getComponents()) {
            if (child instanceof java.awt.Container c) layout(c);
        }
    }

    private static boolean nonBlank(BufferedImage image) {
        Set<Integer> colours = new java.util.HashSet<>();
        for (int y = 0; y < image.getHeight(); y += 7) {
            for (int x = 0; x < image.getWidth(); x += 7) {
                colours.add(image.getRGB(x, y));
            }
        }
        return colours.size() > 40;
    }
}
