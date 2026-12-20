package dev.glyphlab.core;

import java.util.List;

/** A user-facing option of a feature. The main screen draws these automatically. */
public abstract class Setting {

    public final String key;
    public final String label;

    private Setting(String key, String label) {
        this.key = key;
        this.label = label;
    }

    public static Toggle toggle(String key, String label, boolean defaultValue) {
        return new Toggle(key, label, defaultValue);
    }

    public static Slider slider(String key, String label, int min, int max, int defaultValue) {
        return new Slider(key, label, min, max, defaultValue, "");
    }

    /** Slider whose value is shown with a unit, such as "%" or "ms". */
    public static Slider slider(String key, String label, int min, int max, int defaultValue, String unit) {
        return new Slider(key, label, min, max, defaultValue, unit);
    }

    public static Choice choice(String key, String label, int defaultIndex, String... options) {
        return new Choice(key, label, defaultIndex, options);
    }

    /** Pick one of several options; stored as the option's index. */
    public static final class Choice extends Setting {
        public final String[] options;
        public final int defaultIndex;

        Choice(String key, String label, int defaultIndex, String[] options) {
            super(key, label);
            this.options = options;
            this.defaultIndex = defaultIndex;
        }
    }

    /** On/off switch. */
    public static final class Toggle extends Setting {
        public final boolean defaultValue;

        Toggle(String key, String label, boolean defaultValue) {
            super(key, label);
            this.defaultValue = defaultValue;
        }
    }

    /** Whole-number slider from min to max. */
    public static final class Slider extends Setting {
        public final int min, max, defaultValue;
        public final String unit;

        Slider(String key, String label, int min, int max, int defaultValue, String unit) {
            super(key, label);
            this.min = min;
            this.max = max;
            this.defaultValue = defaultValue;
            this.unit = unit;
        }
    }

    static Setting find(List<Setting> settings, String key) {
        for (Setting s : settings) if (s.key.equals(key)) return s;
        throw new IllegalArgumentException("No setting '" + key + "'");
    }
}
