package dev.glyphlab.core;

import android.content.Context;
import android.content.SharedPreferences;

/** Stored choices. Keys are "&lt;featureId&gt;.enabled" and "&lt;featureId&gt;.&lt;settingKey&gt;". */
public final class Prefs {

    private Prefs() {}

    public static SharedPreferences get(Context c) {
        return c.getSharedPreferences("glyphlab", Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context c, GlyphFeature f) {
        return get(c).getBoolean(f.id() + ".enabled", f.enabledByDefault());
    }

    public static void setEnabled(Context c, GlyphFeature f, boolean on) {
        get(c).edit().putBoolean(f.id() + ".enabled", on).apply();
    }

    public static boolean getBool(Context c, GlyphFeature f, Setting.Toggle s) {
        return get(c).getBoolean(f.id() + "." + s.key, s.defaultValue);
    }

    public static int getInt(Context c, GlyphFeature f, Setting.Slider s) {
        return get(c).getInt(f.id() + "." + s.key, s.defaultValue);
    }

    public static int getChoice(Context c, GlyphFeature f, Setting.Choice s) {
        int i = get(c).getInt(f.id() + "." + s.key, s.defaultIndex);
        return i >= 0 && i < s.options.length ? i : s.defaultIndex;
    }

    public static void putChoice(Context c, GlyphFeature f, Setting.Choice s, int index) {
        get(c).edit().putInt(f.id() + "." + s.key, index).apply();
    }

    public static void putBool(Context c, GlyphFeature f, Setting.Toggle s, boolean v) {
        get(c).edit().putBoolean(f.id() + "." + s.key, v).apply();
    }

    public static void putInt(Context c, GlyphFeature f, Setting.Slider s, int v) {
        get(c).edit().putInt(f.id() + "." + s.key, v).apply();
    }

    public static boolean anyEnabled(Context c) {
        for (GlyphFeature f : FeatureRegistry.all()) if (isEnabled(c, f)) return true;
        return false;
    }
}
