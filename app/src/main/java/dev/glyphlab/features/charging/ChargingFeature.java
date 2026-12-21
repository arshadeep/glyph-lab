package dev.glyphlab.features.charging;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.SystemClock;

import java.util.Arrays;
import java.util.List;

import dev.glyphlab.core.GlyphFeature;
import dev.glyphlab.core.GlyphLights;
import dev.glyphlab.core.Setting;

/** While the phone is plugged in, the lights fill up with the battery level. */
public class ChargingFeature extends GlyphFeature {

    private static final long FRAME_MS = 40;          // ~25 fps for the pulse

    private GlyphLights lights;
    private int level = -1;
    private boolean plugged;
    private boolean full;

    private boolean previewing;
    private long previewStart;
    private Runnable previewDone;

    @Override public String id() { return "charging"; }

    @Override public String title() { return "Charging"; }

    @Override public String description() { return "Fills with your battery while plugged in."; }

    @Override public int priority() { return 10; }

    @Override public boolean enabledByDefault() { return true; }

    @Override public boolean hasPreview() { return true; }

    @Override
    public List<Setting> settings() {
        return Arrays.asList(
                Setting.toggle("from_bottom", "Fill from bottom", true),
                Setting.toggle("pulse", "Pulse", true),
                Setting.toggle("off_when_full", "Off when full", false),
                // Phones set to stop at e.g. 90% should show a full bar at 90%. Android doesn't
                // let apps read that setting, so we also learn it: see learnLimit().
                Setting.slider("limit", "Charge limit", 50, 100, 100, "%"),
                Setting.slider("brightness", "Brightness", 10, 100, 100, "%"));
    }

    // ------------------------------------------------------------ battery

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) { onBattery(i); }
    };

    @Override
    protected void onStart() {
        // Sticky broadcast: returns the current state at once.
        Intent now = context().registerReceiver(receiver,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_NOT_EXPORTED);
        if (now != null) onBattery(now);
    }

    @Override
    protected void onStop() {
        context().unregisterReceiver(receiver);
        handler().removeCallbacks(frame);
        releaseLights();
        setStatus(null);
        level = -1;
    }

    private void onBattery(Intent i) {
        int raw = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int newLevel = raw < 0 ? -1 : Math.round(raw * 100f / scale);
        boolean newPlugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
        boolean newFull = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                == BatteryManager.BATTERY_STATUS_FULL;
        int st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        if (newPlugged && newLevel >= 0 && newLevel < 100 && (st == BatteryManager.BATTERY_STATUS_NOT_CHARGING
                || st == BatteryManager.BATTERY_STATUS_FULL)) {
            learnLimit(newLevel);
            newFull = true;
        }
        if (newLevel == level && newPlugged == plugged && newFull == full) return;
        level = newLevel;
        plugged = newPlugged;
        full = newFull;
        update();
    }

    private int limit() { return integer("limit"); }

    /** Plugged in but no longer charging below 100%: that's the phone's charge limit. */
    private void learnLimit(int at) {
        if (at < 50 || at == limit()) return;
        setInteger("limit", at);
    }

    private boolean isFull() { return full || level >= limit(); }

    /** Battery level on the bar's scale: the charge limit counts as 100%. */
    private int shownPercent() {
        return level < 0 ? level : Math.min(100, Math.round(level * 100f / limit()));
    }

    private void update() {
        setStatus(plugged && level >= 0 ? (isFull() ? "Charged" : "Charging " + level + "%") : null);
        boolean show = plugged && level >= 0 && !(bool("off_when_full") && isFull());
        if (show) requestLights();
        else releaseLights();
        if (lights != null && !previewing) draw();
    }

    @Override
    protected void onSettingsChanged() { update(); }

    // ------------------------------------------------------------ drawing

    @Override
    protected void onLightsGranted(GlyphLights l) {
        lights = l;
        draw();
    }

    @Override
    protected void onLightsRevoked() {
        handler().removeCallbacks(frame);
        lights = null;
        previewing = false;
        previewDone = null;
    }

    private final Runnable frame = this::draw;

    private void draw() {
        handler().removeCallbacks(frame);
        if (lights == null) return;

        int percent = shownPercent();
        boolean animate = bool("pulse") && !isFull();
        if (previewing) {
            long t = SystemClock.uptimeMillis() - previewStart;
            percent = (int) Math.min(100, t * 100 / 2500);
            animate = true;
            if (t > 3300) {
                Runnable done = previewDone;
                previewing = false;
                previewDone = null;
                done.run();
                return;
            }
        }

        lights.setFrame(render(lights.count(), percent, animate && percent < 100));
        if (animate || previewing) handler().postDelayed(frame, FRAME_MS);
    }

    /**
     * Each light stands for an equal slice of the battery. Charged slices are fully lit; the
     * slice being charged is lit by how far along it is, or pulses when {@code pulse} is on.
     */
    private int[] render(int count, int percent, boolean pulse) {
        int max = GlyphLights.MAX * integer("brightness") / 100;
        boolean fromBottom = bool("from_bottom");
        float filled = Math.max(0, percent) / 100f * count;
        int whole = (int) filled;
        float part = filled - whole;

        int[] out = new int[count];
        for (int step = 0; step < count; step++) {
            float value;
            if (step < whole) {
                value = 1f;
            } else if (step == whole) {
                if (pulse) {
                    double phase = SystemClock.uptimeMillis() % 1600 / 1600.0 * 2 * Math.PI;
                    value = (float) (0.08 + 0.92 * (0.5 - 0.5 * Math.cos(phase)));
                } else {
                    value = part;
                }
            } else {
                value = 0f;
            }
            // Index 0 is the top light (A1), so "from the bottom" counts from the last index.
            int index = fromBottom ? count - 1 - step : step;
            out[index] = Math.round(value * max);
        }
        return out;
    }

    // ------------------------------------------------------------ preview

    @Override
    protected void onPreview(GlyphLights l, Runnable done) {
        lights = l;
        previewing = true;
        previewDone = done;
        previewStart = SystemClock.uptimeMillis();
        draw();
    }
}
