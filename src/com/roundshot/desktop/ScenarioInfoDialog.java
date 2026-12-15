package com.roundshot.desktop;

import com.roundshot.core.ChartData;
import com.roundshot.core.GameState;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.Side;

import javax.swing.BorderFactory;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;

/**
 * Non-modal scenario information dialog: victory conditions, SSRs with
 * their effects, other scenario directives and the starting setup, all
 * generated from the loaded scenario/chart data. Reachable from the
 * Reference menu and the side-panel Scenario button; the game stays
 * visible and playable while it is open, and the content refreshes when
 * the game state changes (current turn/VP line).
 */
final class ScenarioInfoDialog {
    private ScenarioInfoDialog() {}

    private static JDialog dialog;
    private static JPanel holder;

    static void show(Window owner, GameController controller) {
        if (dialog == null) {
            dialog = new JDialog(owner, "Scenario info", JDialog.ModalityType.MODELESS);
            holder = new JPanel(new BorderLayout());
            dialog.setContentPane(holder);
            dialog.setSize(640, 620);
            dialog.setLocationRelativeTo(owner);
        }
        refresh(controller);
        dialog.setVisible(true);
        dialog.toFront();
    }

    /** Rebuilds the content if the dialog is open (called on game changes). */
    static void refreshIfShowing(GameController controller) {
        if (dialog != null && dialog.isShowing()) refresh(controller);
    }

    private static void refresh(GameController controller) {
        holder.removeAll();
        holder.add(contentPanel(controller), BorderLayout.CENTER);
        dialog.setTitle("Scenario info — "
                + ScenarioCatalog.displayName(controller.scenario()));
        holder.revalidate();
        holder.repaint();
    }

    /** Dialog content as a plain panel (also rendered headlessly in tests). */
    static JPanel contentPanel(GameController controller) {
        JTextArea area = new JTextArea(scenarioInfoText(controller));
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setFont(new Font("SansSerif", Font.PLAIN, 13));
        area.setCaretPosition(0);
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        JScrollPane scroll = new JScrollPane(area);
        scroll.setPreferredSize(new Dimension(610, 580));
        panel.add(scroll, BorderLayout.CENTER);
        return panel;
    }

    static String scenarioInfoText(GameController controller) {
        GameState state = controller.state();
        ScenarioDef scenario = state.scenario();
        StringBuilder sb = new StringBuilder();
        sb.append(ScenarioCatalog.displayName(scenario))
                .append(" — ").append(ScenarioCatalog.dateText(scenario));
        String tier = ScenarioCatalog.tierText(scenario);
        if (!tier.isEmpty()) sb.append(" · ").append(tier);
        sb.append(" · ").append(InfoText.chartName(scenario.chart())).append(" chart")
                .append(" · ").append(scenario.turns()).append(" game turns")
                .append(" · ").append(InfoText.sideName(scenario.firstSide())).append(" first\n");
        sb.append("Now: turn ").append(state.turn()).append('/').append(scenario.turns())
                .append(", ").append(InfoText.sideName(state.activeSide())).append(" to act, ")
                .append(state.capAvailable()).append(" CAP");
        for (Side side : scenario.sides()) {
            sb.append(" · ").append(InfoText.sideName(side)).append(' ')
                    .append(EventText.vp(state.totalVp(side))).append(" VP");
        }
        int[] handicaps = controller.capHandicaps();
        if (handicaps[0] != 0 || handicaps[1] != 0) {
            sb.append("\nCAP handicap in effect (base CAP adjustment): ");
            for (int i = 0; i < scenario.sides().size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(InfoText.sideName(scenario.sides().get(i))).append(' ')
                        .append(InfoText.signed(handicaps[i]));
            }
        }

        sb.append("\nOPTIONAL RULES: ")
                .append(state.optionalRules().any()
                        ? state.optionalRules().describe()
                        : "none (core rules only)");
        if (state.optionalRules().nationalityRules()) {
            sb.append(" (Formation/Facing rules are not implemented; "
                    + "Spanish Limited Formation is inert, French Limited "
                    + "Formation only reduces charging Horsemen by 1 die.)");
        }
        if (scenario.subtitle() != null) {
            sb.append("\n\n").append(scenario.subtitle());
        }
        if (scenario.background() != null) {
            sb.append("\n\nBACKGROUND\n").append(scenario.background());
        }
        sb.append("\n\nVICTORY CONDITIONS\n").append(EventText.victoryText(state));

        sb.append("\n\nSPECIAL SCENARIO RULES\n");
        boolean anySsr = false;
        for (Side side : scenario.sides()) {
            List<String> lines = new ArrayList<>();
            for (ScenarioDef.SsrAssignment a : scenario.ssrAssignments()) {
                if (!a.side().equals(side)) continue;
                List<String> effects = new ArrayList<>();
                for (ChartData.SsrDef def : state.charts().ssrEffects(a.name())) {
                    effects.add(InfoText.ssrEffectSummary(def));
                }
                lines.add("  " + InfoText.prettySsrName(a.name())
                        + InfoText.assignmentScopeText(a)
                        + (effects.isEmpty() ? " (no effect lines loaded)"
                                : ": " + String.join("; ", effects) + "."));
            }
            sb.append(InfoText.sideName(side)).append(":\n");
            if (lines.isEmpty()) {
                sb.append("  none\n");
            } else {
                anySsr = true;
                for (String line : lines) sb.append(line).append('\n');
            }
        }
        if (!anySsr) sb.append("(No SSRs in this scenario.)\n");

        // Other encoded directives (terrain overrides, CAP schedule, exit
        // hexes, ...). EventText.ssrText leads with one "SIDE SSR: ..."
        // line per side, which the section above already covers in full.
        List<String> directives = new ArrayList<>();
        for (String line : EventText.ssrText(state).split("\n")) {
            boolean ssrLine = false;
            for (Side side : scenario.sides()) {
                if (line.startsWith(side + " SSR:")) ssrLine = true;
            }
            if (!ssrLine && !line.isBlank()) directives.add(line);
        }
        if (!directives.isEmpty()) {
            sb.append("\nOTHER SCENARIO RULES\n");
            for (String line : directives) sb.append(line).append('\n');
        }

        sb.append("\nSTARTING SETUP\n").append(InfoText.setupSummary(scenario));
        return sb.toString();
    }
}
