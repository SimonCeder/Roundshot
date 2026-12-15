package com.roundshot.desktop;

import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Font;
import java.util.List;

/** Scrolling event log: every GameEvent, rendered by EventText, auto-scrolled. */
final class LogPanel extends JPanel {
    private final GameController controller;
    private final JTextArea area = new JTextArea();
    private List<String> rendered = List.of();

    LogPanel(GameController controller) {
        this.controller = controller;
        setLayout(new BorderLayout());
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setFont(new Font("Monospaced", Font.PLAIN, 12));
        JScrollPane scroll = new JScrollPane(area);
        scroll.setPreferredSize(new Dimension(900, 170));
        add(scroll, BorderLayout.CENTER);
        refresh();
    }

    void refresh() {
        List<String> lines = controller.logLines();
        if (lines.equals(rendered)) return;
        rendered = lines;
        area.setText(String.join("\n", lines));
        area.setCaretPosition(area.getDocument().getLength());
    }
}
