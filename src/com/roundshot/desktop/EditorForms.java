package com.roundshot.desktop;

import com.roundshot.core.Hex;
import com.roundshot.core.Leader;
import com.roundshot.core.ScenarioDef;
import com.roundshot.core.Side;
import com.roundshot.core.TerrainType;
import com.roundshot.core.UnitType;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import java.awt.Component;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Small form pieces shared by the scenario editor's palette (the piece a
 * click will place) and its hex editor (the piece already there), so a
 * unit is described by exactly the same fields in both places. Forms
 * only read and write spec records; the draft and its validation stay
 * with {@link ScenarioEditor}.
 */
final class EditorForms {
    private EditorForms() {}

    /** Unit types in the editor's order: foot, horse, guns. */
    static final List<UnitType> UNIT_ORDER = List.of(UnitType.EL, UnitType.LI,
            UnitType.GR, UnitType.SK, UnitType.CV, UnitType.DR, UnitType.HU, UnitType.AR);

    static String unitTypeLabel(UnitType type) {
        return type.code() + " — " + switch (type) {
            case EL -> "Elite Infantry";
            case LI -> "Line Infantry";
            case GR -> "Green Infantry";
            case SK -> "Skirmisher";
            case CV -> "Cavalry";
            case DR -> "Dragoon";
            case HU -> "Hussar";
            case AR -> "Artillery";
        };
    }

    static String terrainLabel(TerrainType terrain) {
        String lower = terrain.name().toLowerCase();
        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }

    /** Label/field rows without every caller repeating GridBag boilerplate. */
    static final class Form {
        final JPanel panel = new JPanel(new GridBagLayout());
        private int row;

        Form() { panel.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2)); }

        Form add(String label, JComponent field) {
            GridBagConstraints l = new GridBagConstraints();
            l.gridx = 0;
            l.gridy = row;
            l.anchor = GridBagConstraints.NORTHWEST;
            l.insets = new Insets(3, 2, 3, 8);
            panel.add(new JLabel(label), l);
            GridBagConstraints f = new GridBagConstraints();
            f.gridx = 1;
            f.gridy = row++;
            f.weightx = 1;
            f.fill = GridBagConstraints.HORIZONTAL;
            f.insets = new Insets(2, 0, 2, 2);
            panel.add(field, f);
            return this;
        }

        Form addWide(JComponent field) {
            GridBagConstraints f = new GridBagConstraints();
            f.gridx = 0;
            f.gridy = row++;
            f.gridwidth = 2;
            f.weightx = 1;
            f.fill = GridBagConstraints.HORIZONTAL;
            f.insets = new Insets(2, 2, 2, 2);
            panel.add(field, f);
            return this;
        }
    }

    static JPanel section(String title, JComponent content) {
        JPanel panel = new JPanel(new java.awt.BorderLayout());
        panel.setBorder(BorderFactory.createTitledBorder(title));
        panel.add(content, java.awt.BorderLayout.CENTER);
        return panel;
    }

    static JSpinner intSpinner(int value, int min, int max) {
        return new JSpinner(new SpinnerNumberModel(value, min, max, 1));
    }

    static JSpinner vpSpinner(double value) {
        JSpinner spinner = new JSpinner(new SpinnerNumberModel(value, -99.0, 999.0, 0.5));
        spinner.setEditor(new JSpinner.NumberEditor(spinner, "0.0#"));
        return spinner;
    }

    static int intValue(JSpinner spinner) { return ((Number) spinner.getValue()).intValue(); }
    static double doubleValue(JSpinner spinner) {
        return ((Number) spinner.getValue()).doubleValue();
    }

    static <T> JComboBox<T> combo(Collection<T> items, Function<T, String> label) {
        JComboBox<T> combo = new JComboBox<>();
        items.forEach(combo::addItem);
        combo.setRenderer(new DefaultListCellRenderer() {
            @Override @SuppressWarnings("unchecked")
            public Component getListCellRendererComponent(javax.swing.JList<?> list,
                    Object value, int index, boolean selected, boolean focus) {
                return super.getListCellRendererComponent(list,
                        value == null ? "" : label.apply((T) value), index, selected, focus);
            }
        });
        return combo;
    }

    /** Editable nationality token: known flags plus whatever the draft uses. */
    static JComboBox<String> nationalityCombo() {
        JComboBox<String> combo = new JComboBox<>();
        combo.setEditable(true);
        return combo;
    }

    static String comboText(JComboBox<String> combo) {
        Object value = combo.getEditor().getItem();
        if (value == null) value = combo.getSelectedItem();
        return value == null ? "" : value.toString().strip();
    }

    static void setNationalities(JComboBox<String> combo, Collection<String> names,
                                 boolean blankFirst) {
        String current = comboText(combo);
        combo.removeAllItems();
        if (blankFirst) combo.addItem("");
        names.forEach(combo::addItem);
        combo.setSelectedItem(current);
        combo.getEditor().setItem(current);
    }

    static void setSides(JComboBox<Side> combo, List<Side> sides) {
        int index = Math.max(0, combo.getSelectedIndex());
        combo.removeAllItems();
        sides.forEach(combo::addItem);
        if (!sides.isEmpty()) combo.setSelectedIndex(Math.min(index, sides.size() - 1));
    }

    /** A set of checkboxes for a types= / terrains= scope. */
    static final class CheckSet<T extends Enum<T>> {
        final JPanel panel;
        private final Map<T, JCheckBox> boxes;

        CheckSet(List<T> values, Function<T, String> label, int columns) {
            boxes = new EnumMap<>(values.get(0).getDeclaringClass());
            panel = new JPanel(new GridLayout(0, columns, 2, 0));
            for (T value : values) {
                JCheckBox box = new JCheckBox(label.apply(value));
                box.setToolTipText(value.name());
                boxes.put(value, box);
                panel.add(box);
            }
        }

        Set<T> selected() {
            Set<T> out = new LinkedHashSet<>();
            boxes.forEach((value, box) -> { if (box.isSelected()) out.add(value); });
            return out;
        }

        void set(Collection<T> values) {
            boxes.forEach((value, box) -> box.setSelected(values.contains(value)));
        }

        void setEnabled(boolean enabled) {
            boxes.values().forEach(box -> box.setEnabled(enabled));
        }

        void onChange(Runnable action) {
            boxes.values().forEach(box -> box.addActionListener(e -> action.run()));
        }
    }

    static CheckSet<UnitType> typeChecks() {
        return new CheckSet<>(UNIT_ORDER, UnitType::code, 4);
    }

    static CheckSet<TerrainType> terrainChecks() {
        return new CheckSet<>(List.of(TerrainType.values()),
                EditorForms::terrainLabel, 3);
    }

    // ------------------------------------------------------------- piece forms

    static final class UnitForm {
        final JPanel panel;
        final JComboBox<Side> side = new JComboBox<>();
        final JComboBox<UnitType> type = combo(UNIT_ORDER, EditorForms::unitTypeLabel);
        final JSpinner mp = intSpinner(4, 0, 99);
        final JSpinner vp = vpSpinner(1.0);
        final JComboBox<String> nationality = nationalityCombo();
        final JTextField name = new JTextField();
        final JCheckBox specific = new JCheckBox("Specific counter");

        /** @param palette true to offer that type's usual MP/VP on a type change */
        UnitForm(boolean palette) {
            name.setToolTipText("Optional regiment/formation name; free text, "
                    + "spaces and Unicode included");
            type.setSelectedItem(UnitType.LI);
            if (palette) {
                type.addActionListener(e -> {
                    UnitType t = (UnitType) type.getSelectedItem();
                    if (t == null) return;
                    // Starting points only, in the range the shipped
                    // scenario uses; every value stays editable.
                    mp.setValue(switch (t) {
                        case EL, LI -> 4;
                        case GR, SK, CV -> 3;
                        case DR, HU, AR -> 2;
                    });
                    vp.setValue(switch (t) {
                        case EL -> 2.0;
                        case SK, HU -> 0.5;
                        default -> 1.0;
                    });
                });
            }
            panel = new Form()
                    .add("Side", side)
                    .add("Type", type)
                    .add("MP", mp)
                    .add("VP", vp)
                    .add("Nationality", nationality)
                    .add("Name", name)
                    .add("", specific).panel;
        }

        void load(ScenarioDef.UnitSpec u) {
            side.setSelectedItem(u.side());
            type.setSelectedItem(u.type());
            mp.setValue(u.mp());
            vp.setValue(u.vp());
            nationality.setSelectedItem(u.nationality());
            nationality.getEditor().setItem(u.nationality());
            name.setText(u.name() == null ? "" : u.name());
            specific.setSelected(u.specific());
        }

        ScenarioDef.UnitSpec read(Hex hex) {
            String display = name.getText().strip();
            return new ScenarioDef.UnitSpec((Side) side.getSelectedItem(),
                    (UnitType) type.getSelectedItem(), intValue(mp), doubleValue(vp),
                    comboText(nationality), hex, specific.isSelected(),
                    display.isEmpty() ? null : display);
        }
    }

    static final class LeaderForm {
        final JPanel panel;
        final JComboBox<Side> side = new JComboBox<>();
        final JTextField name = new JTextField("New_Leader");
        final JSpinner rating = intSpinner(1, -9, 99);
        final JSpinner subordinate = intSpinner(1, -9, 99);
        final JComboBox<Leader.Role> role = combo(List.of(Leader.Role.ARMY_COMMANDER,
                Leader.Role.SUBORDINATE),
                r -> r == Leader.Role.ARMY_COMMANDER ? "Army Commander" : "Subordinate");
        final JComboBox<String> nationality = nationalityCombo();
        final JCheckBox charismatic = new JCheckBox("Charismatic (rallies for 0 CAP)");
        final JCheckBox foreignExempt =
                new JCheckBox("Ignores the foreign-leaders rule");

        LeaderForm() {
            name.setToolTipText("One token: underscores, no spaces "
                    + "(victory conditions refer to leaders by this name)");
            subordinate.setToolTipText("The file's subordinateRating: the other side "
                    + "of the counter, used if the role changes");
            role.setSelectedItem(Leader.Role.SUBORDINATE);
            panel = new Form()
                    .add("Side", side)
                    .add("Name", name)
                    .add("Rating", rating)
                    .add("Subordinate rating", subordinate)
                    .add("Role", role)
                    .add("Nationality", nationality)
                    .add("", charismatic)
                    .add("", foreignExempt).panel;
        }

        void load(ScenarioDef.LeaderSpec l) {
            side.setSelectedItem(l.side());
            name.setText(l.name());
            rating.setValue(l.rating());
            subordinate.setValue(l.subordinateRating());
            role.setSelectedItem(l.role());
            nationality.setSelectedItem(l.nationality());
            nationality.getEditor().setItem(l.nationality());
            charismatic.setSelected(l.charismatic());
            foreignExempt.setSelected(l.foreignLeaderExempt());
        }

        ScenarioDef.LeaderSpec read(Hex hex) {
            return new ScenarioDef.LeaderSpec((Side) side.getSelectedItem(),
                    name.getText().strip(), intValue(rating), intValue(subordinate),
                    (Leader.Role) role.getSelectedItem(), comboText(nationality),
                    charismatic.isSelected(), hex, foreignExempt.isSelected());
        }
    }

    static final class BaggageForm {
        final JPanel panel;
        final JComboBox<Side> side = new JComboBox<>();
        final JSpinner vp = vpSpinner(1.0);
        final JComboBox<String> nationality = nationalityCombo();

        BaggageForm() {
            panel = new Form()
                    .add("Side", side)
                    .add("VP", vp)
                    .add("Nationality", nationality).panel;
        }

        void load(ScenarioDef.BaggageSpec b) {
            side.setSelectedItem(b.side());
            vp.setValue(b.vp());
            nationality.setSelectedItem(b.nationality());
            nationality.getEditor().setItem(b.nationality());
        }

        ScenarioDef.BaggageSpec read(Hex hex) {
            return new ScenarioDef.BaggageSpec((Side) side.getSelectedItem(),
                    comboText(nationality), doubleValue(vp), hex);
        }
    }
}
