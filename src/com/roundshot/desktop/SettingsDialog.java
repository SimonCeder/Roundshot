package com.roundshot.desktop;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Window;

/**
 * Settings dialog (View -&gt; Settings...): board style (counters or
 * miniatures), sound on/off, and map overlays (hex grid, hex numbers,
 * terrain labels). Every control applies immediately — the dialog is
 * modeless so the board behind it updates live — and Main persists
 * each change in the same preferences node as the animation speed and
 * sound volume. Sound is a plain on/off here; the View -&gt; Sound
 * menu keeps the Off/Low/Medium/High volume, and turning sound back
 * on restores the last non-off volume.
 */
final class SettingsDialog {
    private SettingsDialog() {}

    /** Applied immediately on every control change; Main persists. */
    interface Listener {
        void boardStyle(boolean miniatures);
        void sound(boolean on);
        void grid(boolean on);
        void hexNumbers(boolean on);
        void terrainLabels(boolean on);
    }

    private static JDialog dialog;
    private static JPanel holder;

    static void show(Window owner, BoardPanel board, boolean soundOn,
                     Listener listener) {
        if (dialog == null) {
            dialog = new JDialog(owner, "Settings",
                    JDialog.ModalityType.MODELESS);
            holder = new JPanel(new BorderLayout());
            dialog.setContentPane(holder);
            dialog.setResizable(false);
        }
        // Rebuild on every show so the controls always reflect the
        // current state (e.g. volume changed via the Sound menu, or
        // -Droundshot.miniatures overriding the remembered board style).
        holder.removeAll();
        holder.add(contentPanel(board, soundOn, listener,
                () -> dialog.setVisible(false)), BorderLayout.CENTER);
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
        dialog.toFront();
    }

    /** Dialog content as a plain panel (also rendered headlessly). */
    static JPanel contentPanel(BoardPanel board, boolean soundOn,
                               Listener listener, Runnable close) {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBorder(BorderFactory.createEmptyBorder(10, 14, 10, 14));
        panel.setPreferredSize(new Dimension(400, 410));

        panel.add(heading("Board style"));
        JRadioButton counters = new JRadioButton(
                "Counters (symbolic icons)", !board.miniatures());
        JRadioButton miniatures = new JRadioButton(
                "Miniatures (uniform figures in groups)", board.miniatures());
        ButtonGroup styleGroup = new ButtonGroup();
        styleGroup.add(counters);
        styleGroup.add(miniatures);
        counters.addActionListener(e -> {
            board.setMiniatures(false);
            listener.boardStyle(false);
        });
        miniatures.addActionListener(e -> {
            board.setMiniatures(true);
            listener.boardStyle(true);
        });
        panel.add(left(counters));
        panel.add(left(miniatures));
        panel.add(note("Nations without uniform figures yet keep their "
                + "counters, with a small national flag on a pole."));
        panel.add(Box.createVerticalStrut(10));

        panel.add(heading("Sound"));
        JCheckBox sound = new JCheckBox("Sound effects", soundOn);
        sound.addActionListener(e -> listener.sound(sound.isSelected()));
        panel.add(left(sound));
        panel.add(note("Volume (Low/Medium/High) is under View -> Sound; "
                + "turning sound back on restores it."));
        panel.add(Box.createVerticalStrut(10));

        panel.add(heading("Map"));
        JCheckBox grid = new JCheckBox("Hex grid", board.showGrid());
        grid.addActionListener(e -> {
            board.setShowGrid(grid.isSelected());
            listener.grid(grid.isSelected());
        });
        JCheckBox hexNumbers = new JCheckBox("Hex numbers",
                board.showHexNumbers());
        hexNumbers.addActionListener(e -> {
            board.setShowHexNumbers(hexNumbers.isSelected());
            listener.hexNumbers(hexNumbers.isSelected());
        });
        JCheckBox terrainLabels = new JCheckBox("Terrain labels",
                board.showTerrainLabels());
        terrainLabels.addActionListener(e -> {
            board.setShowTerrainLabels(terrainLabels.isSelected());
            listener.terrainLabels(terrainLabels.isSelected());
        });
        panel.add(left(grid));
        panel.add(left(hexNumbers));
        panel.add(left(terrainLabels));
        panel.add(note("Selection, legal-hex highlights and VP markers "
                + "stay visible either way."));
        panel.add(Box.createVerticalStrut(14));

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        JButton closeButton = new JButton("Close");
        closeButton.addActionListener(e -> close.run());
        buttons.add(closeButton);
        buttons.setAlignmentX(Component.LEFT_ALIGNMENT);
        buttons.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        panel.add(buttons);
        return panel;
    }

    private static JLabel heading(String text) {
        JLabel label = new JLabel(text);
        label.setFont(new Font("SansSerif", Font.BOLD, 13));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        label.setBorder(BorderFactory.createEmptyBorder(0, 0, 4, 0));
        return label;
    }

    private static JCheckBox left(JCheckBox box) {
        box.setAlignmentX(Component.LEFT_ALIGNMENT);
        return box;
    }

    private static JRadioButton left(JRadioButton button) {
        button.setAlignmentX(Component.LEFT_ALIGNMENT);
        return button;
    }

    private static JLabel note(String text) {
        JLabel label = new JLabel("<html><body style='width:255px'>"
                + text + "</body></html>");
        label.setFont(new Font("SansSerif", Font.PLAIN, 11));
        label.setForeground(new java.awt.Color(0x555555));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        label.setBorder(BorderFactory.createEmptyBorder(2, 22, 0, 0));
        label.setMaximumSize(new Dimension(372, 60));
        return label;
    }
}
