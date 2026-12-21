package dev.glyphlab.ui;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.glyphlab.R;
import dev.glyphlab.core.FeatureRegistry;
import dev.glyphlab.core.FrameBus;
import dev.glyphlab.core.GlyphDevice;
import dev.glyphlab.core.GlyphFeature;
import dev.glyphlab.core.GlyphService;
import dev.glyphlab.core.Prefs;
import dev.glyphlab.core.Setting;
import dev.glyphlab.features.music.MediaListener;

/**
 * Lists every feature from {@link FeatureRegistry} with its switch, settings and preview.
 * Black, white, one red, and dot-matrix type, with a live copy of the Glyph lights on top.
 */
public class MainActivity extends Activity implements FrameBus.Listener {

    static final int BLACK = 0xFF000000, CARD = 0xFF0E0E0E, LINE = 0xFF1F1F1F,
            WHITE = 0xFFFFFFFF, GREY = 0xFF8A8A8A, RED = 0xFFD71921;

    private static final int REQ_FEATURE_PERMS = 10;
    private static final int REQ_NOTIFICATIONS = 11;

    private final Map<String, Switch> featureSwitches = new HashMap<>();
    private final Map<String, View> previewButtons = new HashMap<>();
    private GlyphFeature pendingFeature;     // waiting for a permission answer
    private TextView batteryButton;
    private View musicAccess;
    private TextView glyphOffWarning;
    private GlyphPreviewView preview;
    private TextView statusLine;
    private Typeface dots, dotsBold;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setStatusBarColor(BLACK);
        getWindow().setNavigationBarColor(BLACK);
        dots = dotFont(700);
        dotsBold = dotFont(900);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(28), dp(20), dp(40));
        root.setBackgroundColor(BLACK);

        TextView title = text("GLYPH LAB", 40, WHITE);
        title.setTypeface(dotsBold);
        root.addView(title);

        GlyphDevice device = GlyphDevice.detect();
        TextView deviceLine = text(device.known
                ? getString(R.string.device_ok, device.name, device.channels)
                : getString(R.string.device_unknown), 14, GREY);
        root.addView(deviceLine, margins(0, dp(2), 0, dp(20)));

        // Live mirror of the real lights
        LinearLayout live = card();
        live.setPadding(dp(16), dp(20), dp(16), dp(16));
        preview = new GlyphPreviewView(this);
        live.addView(preview, margins(0, 0, 0, dp(12)));
        statusLine = text("", 18, WHITE);
        statusLine.setTypeface(dots);
        statusLine.setGravity(Gravity.CENTER);
        live.addView(statusLine);
        root.addView(live, margins(0, 0, 0, dp(12)));

        glyphOffWarning = text(getString(R.string.glyph_off), 15, WHITE);
        glyphOffWarning.setBackground(rounded(0xFF2A0A0B, RED, 16));
        glyphOffWarning.setPadding(dp(16), dp(12), dp(16), dp(12));
        root.addView(glyphOffWarning, margins(0, 0, 0, dp(12)));

        batteryButton = pill(getString(R.string.battery), false);
        batteryButton.setOnClickListener(v -> startActivity(new Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + getPackageName()))));
        root.addView(batteryButton, margins(0, 0, 0, dp(12)));

        LinearLayout access = column();
        TextView accessButton = pill(getString(R.string.music_access), true);
        accessButton.setOnClickListener(v -> startActivity(new Intent(
                Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                        MediaListener.component(this).flattenToString())));
        access.addView(accessButton);
        access.addView(text(getString(R.string.music_access_why), 13, GREY), margins(dp(4), dp(6), dp(4), 0));
        musicAccess = access;
        root.addView(access, margins(0, 0, 0, dp(12)));

        for (GlyphFeature f : FeatureRegistry.all()) root.addView(featureCard(f), margins(0, 0, 0, dp(12)));

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BLACK);
        scroll.setFitsSystemWindows(true);
        scroll.addView(root);
        setContentView(scroll);

        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},
                    REQ_NOTIFICATIONS);
        }
        // Drop features whose permission was taken away in system settings.
        for (GlyphFeature f : FeatureRegistry.all()) {
            if (Prefs.isEnabled(this, f) && !hasPermissions(f)) setFeature(f, false);
        }
        GlyphService.sync(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean free = getSystemService(PowerManager.class)
                .isIgnoringBatteryOptimizations(getPackageName());
        batteryButton.setVisibility(free ? View.GONE : View.VISIBLE);
        // "led_effect_enable" is Nothing's main Glyph Interface switch (Settings, or the Glyphs tile).
        boolean glyphOn = Settings.Global.getInt(getContentResolver(), "led_effect_enable", 1) != 0;
        glyphOffWarning.setVisibility(glyphOn ? View.GONE : View.VISIBLE);
        updateMusicAccess();
        // Coming back from the access screen: let the music feature start watching.
        GlyphFeature music = music();
        if (music != null) GlyphService.settingsChanged(this, music);
    }

    private GlyphFeature music() {
        for (GlyphFeature f : FeatureRegistry.all()) if ("music".equals(f.id())) return f;
        return null;
    }

    private void updateMusicAccess() {
        GlyphFeature music = music();
        boolean show = music != null && Prefs.isEnabled(this, music) && !MediaListener.hasAccess(this);
        musicAccess.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    @Override
    protected void onStart() {
        super.onStart();
        FrameBus.add(this);
    }

    @Override
    protected void onStop() {
        FrameBus.remove(this);
        super.onStop();
    }

    @Override
    public void onFrame(int[] brightness) { preview.setFrame(brightness); }

    @Override
    public void onStatus(String status) {
        statusLine.setText((status == null ? getString(R.string.idle) : status).toUpperCase(Locale.ROOT));
    }

    // ------------------------------------------------------------ one card per feature

    private View featureCard(GlyphFeature f) {
        LinearLayout card = card();

        Switch main = styledSwitch(f.title().toUpperCase(Locale.ROOT));
        main.setTypeface(dotsBold);
        main.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        main.setMinHeight(dp(52));
        main.setChecked(Prefs.isEnabled(this, f));
        main.setOnCheckedChangeListener((b, on) -> onFeatureSwitch(f, on));
        featureSwitches.put(f.id(), main);
        card.addView(main);

        card.addView(text(f.description(), 14, GREY), margins(0, 0, 0, dp(10)));

        for (Setting s : f.settings()) card.addView(settingView(f, s));

        if (f.hasPreview()) {
            TextView preview = pill(getString(R.string.preview), true);
            preview.setEnabled(main.isChecked());
            preview.setAlpha(main.isChecked() ? 1f : 0.4f);
            preview.setOnClickListener(v -> GlyphService.preview(this, f));
            previewButtons.put(f.id(), preview);
            card.addView(preview, margins(0, dp(12), 0, 0));
        }
        return card;
    }

    private View settingView(GlyphFeature f, Setting s) {
        if (s instanceof Setting.Toggle) {
            Setting.Toggle t = (Setting.Toggle) s;
            Switch sw = styledSwitch(t.label);
            sw.setChecked(Prefs.getBool(this, f, t));
            sw.setOnCheckedChangeListener((b, on) -> {
                Prefs.putBool(this, f, t, on);
                GlyphService.settingsChanged(this, f);
            });
            return sw;
        }
        if (s instanceof Setting.Choice) {
            Setting.Choice ch = (Setting.Choice) s;
            LinearLayout box = column();
            box.addView(text(ch.label, 14, GREY));
            Spinner spinner = new Spinner(this, Spinner.MODE_DROPDOWN);
            spinner.setBackground(rounded(0xFF161616, LINE, 14));
            spinner.setPopupBackgroundDrawable(rounded(0xFF161616, LINE, 14));
            ArrayAdapter<String> adapter = new ArrayAdapter<String>(this,
                    android.R.layout.simple_spinner_dropdown_item, ch.options) {
                @Override
                public View getView(int pos, View convert, ViewGroup parent) {
                    return style(super.getView(pos, convert, parent));
                }

                @Override
                public View getDropDownView(int pos, View convert, ViewGroup parent) {
                    return style(super.getDropDownView(pos, convert, parent));
                }

                private View style(View v) {
                    TextView t = (TextView) v;
                    t.setTextColor(WHITE);
                    t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                    t.setPadding(dp(14), dp(10), dp(14), dp(10));
                    return t;
                }
            };
            spinner.setAdapter(adapter);
            spinner.setSelection(Prefs.getChoice(this, f, ch), false);
            spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> parent, View v, int pos, long id) {
                    if (pos == Prefs.getChoice(MainActivity.this, f, ch)) return;
                    Prefs.putChoice(MainActivity.this, f, ch, pos);
                    GlyphService.settingsChanged(MainActivity.this, f);
                }

                @Override public void onNothingSelected(AdapterView<?> parent) {}
            });
            box.addView(spinner, margins(0, dp(6), 0, 0));
            return box;
        }
        Setting.Slider sl = (Setting.Slider) s;
        LinearLayout box = column();
        LinearLayout head = new LinearLayout(this);
        TextView label = text(sl.label, 14, GREY);
        TextView number = text("", 16, WHITE);
        number.setTypeface(dots);
        head.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        head.addView(number);
        SeekBar bar = new SeekBar(this);
        bar.setProgressTintList(ColorStateList.valueOf(RED));
        bar.setThumbTintList(ColorStateList.valueOf(WHITE));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF3A3A3A));
        bar.setMax(sl.max - sl.min);
        int value = Prefs.getInt(this, f, sl);
        bar.setProgress(value - sl.min);
        number.setText(value + sl.unit);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar b, int p, boolean fromUser) {
                number.setText((p + sl.min) + sl.unit);
                if (fromUser) Prefs.putInt(MainActivity.this, f, sl, p + sl.min);
            }

            @Override public void onStartTrackingTouch(SeekBar b) {}

            @Override
            public void onStopTrackingTouch(SeekBar b) {
                GlyphService.settingsChanged(MainActivity.this, f);
            }
        });
        box.addView(head);
        box.addView(bar, margins(-dp(12), dp(2), -dp(12), 0));
        return box;
    }

    // ------------------------------------------------------------ turning features on/off

    private void onFeatureSwitch(GlyphFeature f, boolean on) {
        if (on && !hasPermissions(f)) {
            pendingFeature = f;
            requestPermissions(missingPermissions(f), REQ_FEATURE_PERMS);
            return;                         // decided in onRequestPermissionsResult
        }
        setFeature(f, on);
        GlyphService.sync(this);
    }

    private void setFeature(GlyphFeature f, boolean on) {
        Prefs.setEnabled(this, f, on);
        Switch sw = featureSwitches.get(f.id());
        if (sw != null && sw.isChecked() != on) sw.setChecked(on);
        View p = previewButtons.get(f.id());
        if (p != null) {
            p.setEnabled(on);
            p.setAlpha(on ? 1f : 0.4f);
        }
        if (musicAccess != null) updateMusicAccess();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code != REQ_FEATURE_PERMS || pendingFeature == null) return;
        GlyphFeature f = pendingFeature;
        pendingFeature = null;
        setFeature(f, hasPermissions(f));
        GlyphService.sync(this);
    }

    private boolean hasPermissions(GlyphFeature f) {
        return missingPermissions(f).length == 0;
    }

    private String[] missingPermissions(GlyphFeature f) {
        List<String> missing = new ArrayList<>();
        for (String p : f.requiredPermissions()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        }
        return missing.toArray(new String[0]);
    }

    // ------------------------------------------------------------ Nothing-style pieces

    private Typeface dotFont(int weight) {
        try {
            return new Typeface.Builder(getAssets(), "fonts/doto.ttf")
                    .setFontVariationSettings("'wght' " + weight + ", 'ROND' 100")
                    .build();
        } catch (RuntimeException e) {
            return Typeface.MONOSPACE;
        }
    }

    private LinearLayout card() {
        LinearLayout c = column();
        c.setBackground(rounded(CARD, LINE, 24));
        c.setPadding(dp(18), dp(10), dp(18), dp(18));
        return c;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(0, dp(8), 0, dp(4));
        return l;
    }

    private Switch styledSwitch(String label) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextColor(WHITE);
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        sw.setMinHeight(dp(46));
        int[][] states = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(states, new int[]{WHITE, 0xFF9A9A9A}));
        sw.setTrackTintList(new ColorStateList(states, new int[]{RED, 0xFF333333}));
        return sw;
    }

    /** Rounded pill button: filled red, or outlined white. */
    private TextView pill(String label, boolean filled) {
        TextView b = text(label.toUpperCase(Locale.ROOT), 16, WHITE);
        b.setTypeface(dotsBold);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(50));
        b.setClickable(true);
        b.setFocusable(true);
        b.setBackground(filled ? rounded(RED, RED, 99) : rounded(Color.TRANSPARENT, 0xFF5A5A5A, 99));
        return b;
    }

    private GradientDrawable rounded(int fill, int stroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setStroke(dp(1), stroke);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        return t;
    }

    private LinearLayout.LayoutParams margins(int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(l, t, r, b);
        return p;
    }

    int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
