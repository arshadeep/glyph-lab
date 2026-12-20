package dev.glyphlab.features.music;

import android.Manifest;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.media.audiofx.Visualizer;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;

import dev.glyphlab.core.GlyphFeature;
import dev.glyphlab.core.GlyphLights;
import dev.glyphlab.core.Setting;

/**
 * While music plays (any app), the lights dance to it.
 *
 * <p>Uses Android's Visualizer on the phone's mixed audio output (session 0). Android
 * treats that as audio capture, so it needs the microphone permission, but it only reads
 * what the phone plays; it doesn't listen to the room.
 *
 * <p>Audio arrives ~20 times a second; a separate 40 fps loop draws, so lights fall off
 * smoothly between audio frames.
 */
public class MusicVisualizerFeature extends GlyphFeature {

    private static final String TAG = "GlyphLab";
    private static final long POLL_MS = 1000;        // how often we check whether music plays
    private static final long STOP_AFTER_MS = 2500;  // keep going through short gaps
    private static final long FRAME_MS = 25;         // 40 fps drawing

    private static final int STYLE_VIBE = 0;
    private static final int STYLE_SPECTRUM = 1;
    private static final int STYLE_RIPPLE = 2;
    private static final int STYLE_BAR = 3;

    private AudioManager audio;
    private Visualizer visualizer;
    private final AudioAnalyzer analyzer = new AudioAnalyzer();
    private GlyphLights lights;
    private long lastHeardMusic;
    private boolean failed;

    // What the audio said since the last drawn frame
    private float[] pending = new float[0];
    private float pendingLevel;
    private boolean pendingBeat;
    private float pendingKick;
    private float pendingEnergy;
    private float pendingNow;           // loudest unsmoothed frame since the last draw
    private float peak;                 // Bar style: peak dot
    private int peakHold;
    private float feel;                 // song loudness, eased
    private final Visualizer.MeasurementPeakRms rms = new Visualizer.MeasurementPeakRms();

    /** Audio results waiting out the light delay (for Bluetooth earbuds). */
    private static final class Snap {
        long at; float[] bands; float level; boolean beat; float kick; float energy; float energyNow;
    }
    private final ArrayDeque<Snap> queue = new ArrayDeque<>();

    // What's on screen, decaying between audio frames
    private float[] shown = new float[0];
    private float[] wave = new float[0];
    private float barLevel;
    private float kick;

    private Runnable previewDone;
    private long previewStart;

    @Override public String id() { return "music"; }

    @Override public String title() { return "Music"; }

    @Override public String description() {
        return "Moves with whatever's playing. Reads your phone's audio, never the room.";
    }

    @Override public int priority() { return 20; }

    @Override public boolean hasPreview() { return true; }

    @Override public boolean usesMicrophone() { return true; }

    @Override public String[] requiredPermissions() {
        return new String[]{Manifest.permission.RECORD_AUDIO};
    }

    @Override
    public List<Setting> settings() {
        return Arrays.asList(
                Setting.choice("style", "Style", STYLE_VIBE, "Vibe", "Spectrum", "Ripple", "Bar"),
                Setting.toggle("bass_bottom", "Bass at bottom", true),
                Setting.slider("sensitivity", "Energy", 1, 10, 7),
                Setting.slider("brightness", "Brightness", 10, 100, 100, "%"),
                // Bluetooth earbuds play sound late; delaying the lights puts them back in time.
                Setting.slider("delay", "Sync delay", 0, 400, 0, "ms"));
    }

    // ------------------------------------------------------------ is music playing?

    @Override
    protected void onStart() {
        audio = context().getSystemService(AudioManager.class);
        failed = false;
        poll.run();
    }

    @Override
    protected void onStop() {
        handler().removeCallbacks(poll);
        stopVisualizer();
        releaseLights();
        setStatus(null);
    }

    @Override
    protected void onSettingsChanged() {
        failed = false;           // let the user retry after fixing a permission
        analyzer.reset();
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            long now = SystemClock.uptimeMillis();
            if (audio.isMusicActive()) lastHeardMusic = now;
            boolean playing = lastHeardMusic != 0 && now - lastHeardMusic < STOP_AFTER_MS;
            if (playing && !failed) requestLights();
            else releaseLights();
            handler().postDelayed(this, POLL_MS);
        }
    };

    // ------------------------------------------------------------ lights

    @Override
    protected void onLightsGranted(GlyphLights l) {
        lights = l;
        resetDrawing(l.count());
        startVisualizer();
        handler().post(frame);
    }

    @Override
    protected void onLightsRevoked() {
        stopVisualizer();
        handler().removeCallbacks(frame);
        previewDone = null;
        lights = null;
    }

    private void resetDrawing(int n) {
        pending = new float[n];
        shown = new float[n];
        wave = new float[n];
        pendingLevel = 0;
        pendingBeat = false;
        pendingKick = 0;
        pendingEnergy = 0;
        pendingNow = 0;
        peak = 0;
        peakHold = 0;
        feel = 0;
        barLevel = 0;
        kick = 0;
        queue.clear();
        analyzer.reset();
    }

    // ------------------------------------------------------------ audio in

    private void startVisualizer() {
        if (context().checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            fail("Allow microphone for music");
            return;
        }
        try {
            visualizer = new Visualizer(0);                 // 0 = everything the phone plays
            visualizer.setEnabled(false);
            int[] range = Visualizer.getCaptureSizeRange();
            visualizer.setCaptureSize(Math.max(range[0], Math.min(range[1], 1024)));
            visualizer.setScalingMode(Visualizer.SCALING_MODE_NORMALIZED);  // spectrum shape, any volume
            visualizer.setMeasurementMode(Visualizer.MEASUREMENT_MODE_PEAK_RMS); // true loudness
            visualizer.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
                @Override
                public void onWaveFormDataCapture(Visualizer v, byte[] wave, int rate) {}

                @Override
                public void onFftDataCapture(Visualizer v, byte[] fft, int rate) {
                    onAudio(fft, rate);
                }
            }, Visualizer.getMaxCaptureRate(), false, true);
            visualizer.setEnabled(true);
            setStatus("Music");
        } catch (RuntimeException e) {
            Log.e(TAG, "Visualizer failed", e);
            stopVisualizer();
            fail("Open Glyph Lab to restart music");
        }
    }

    private void fail(String why) {
        failed = true;
        setStatus(why);
        handler().post(this::releaseLights);
    }

    private void stopVisualizer() {
        if (visualizer == null) return;
        try {
            visualizer.setEnabled(false);
            visualizer.release();
        } catch (RuntimeException ignored) {
        }
        visualizer = null;
        setStatus(null);
    }

    /** Liveliness 1..10 -> smallest dB jump that fully lights a band: 9 dB .. 2.5 dB. */
    private float minJumpDb() {
        return 9f - (integer("sensitivity") - 1) * (6.5f / 9f);
    }

    private void onAudio(byte[] fft, int samplingMilli) {
        if (lights == null || previewDone != null) return;
        long now = SystemClock.uptimeMillis();
        float rmsDb = -96f;
        try {
            if (visualizer != null && visualizer.getMeasurementPeakRms(rms) == Visualizer.SUCCESS) {
                rmsDb = rms.mRms / 100f;                // millibels -> dB
            }
        } catch (RuntimeException ignored) {
        }
        analyzer.analyze(fft, samplingMilli, pending.length, minJumpDb(), rmsDb, now);
        Snap snap = new Snap();
        snap.at = now;
        snap.bands = analyzer.out.clone();
        snap.level = analyzer.level;
        snap.beat = analyzer.beat;
        snap.kick = analyzer.beat ? Math.max(0.7f, analyzer.bassHit) : 0f;
        snap.energy = analyzer.energy;
        snap.energyNow = analyzer.energyNow;
        queue.addLast(snap);
    }

    /** Releases audio results whose light delay has passed into the next frame. */
    private void drainQueue() {
        long due = SystemClock.uptimeMillis() - integer("delay");
        while (!queue.isEmpty() && queue.peekFirst().at <= due) {
            Snap s = queue.pollFirst();
            for (int i = 0; i < pending.length && i < s.bands.length; i++) {
                pending[i] = Math.max(pending[i], s.bands[i]);
            }
            pendingLevel = Math.max(pendingLevel, s.level);
            pendingBeat |= s.beat;
            pendingKick = Math.max(pendingKick, s.kick);
            pendingEnergy = s.energy;
            pendingNow = Math.max(pendingNow, s.energyNow);
        }
    }

    // ------------------------------------------------------------ drawing (40 fps)

    private final Runnable frame = new Runnable() {
        @Override
        public void run() {
            if (lights == null) return;
            if (previewDone != null && !fakeAudio()) return;   // preview finished
            drainQueue();
            draw();
            handler().postDelayed(this, FRAME_MS);
        }
    };

    private void draw() {
        int n = shown.length;
        // Liveliness 1..10 -> how much light stays each frame: 0.92 (slow fade) .. 0.78 (snappy)
        float decay = 0.92f - (integer("sensitivity") - 1) * (0.14f / 9f);

        for (int i = 0; i < n; i++) shown[i] = Math.max(shown[i] * decay, pending[i]);

        // Ripple: everything moves one light outward per frame, a beat starts a new pulse.
        for (int i = n - 1; i > 0; i--) wave[i] = wave[i - 1] * 0.88f;
        wave[0] = pendingBeat ? 1f : wave[0] * 0.45f;

        // Kick envelope: jumps on a bass hit, gone in ~150 ms, so each kick feels like a punch.
        kick = Math.max(kick * 0.78f, pendingKick);
        feel += 0.1f * (pendingEnergy - feel);         // loudness, eased over ~0.25 s

        float[] v = new float[n];
        switch (choice("style")) {
            case STYLE_VIBE: {
                // The song's loudness decides how far up the bar can light and how bright:
                // a quiet verse is a soft glow at the bottom, a drop fills the bar.
                // Inside that, kicks punch, bands shimmer, and loud parts keep a steady glow.
                float reach = 0.2f + 0.8f * feel;
                for (int i = 0; i < n; i++) {
                    float p = i / (float) Math.max(1, n - 1);
                    float gate = Math.max(0f, Math.min(1f, (reach - p) * n + 1f));
                    float punch = kick * (0.45f + 0.55f * feel) * (1f - 0.3f * p);
                    float shimmer = 0.75f * shown[i] * (0.5f + 0.5f * feel);
                    v[i] = gate * Math.max(Math.max(punch, shimmer), 0.3f * feel);
                }
                break;
            }
            case STYLE_SPECTRUM:
                System.arraycopy(shown, 0, v, 0, n);
                break;
            case STYLE_RIPPLE:
                for (int i = 0; i < n; i++) v[i] = Math.max(wave[i], 0.25f * shown[i]);
                break;
            case STYLE_BAR:
                drawBar(v, n);
                break;
            default:
                System.arraycopy(shown, 0, v, 0, n);
        }

        Arrays.fill(pending, 0f);
        pendingNow = 0;
        pendingLevel = 0;
        pendingBeat = false;
        pendingKick = 0;
        lights.setFrame(toFrame(v));
    }

    /**
     * Bar: a VU meter. Follows the song's loudness note by note within its own quiet-to-loud
     * range, jumps up instantly, falls back with gravity, keeps a peak dot above it, and each lit
     * light shimmers a little with its own band. v[0] is the bottom of the bar.
     */
    private void drawBar(float[] v, int n) {
        float target = Math.min(1f, Math.max(0.9f * pendingNow + 0.25f * kick, 0.8f * feel));
        float fall = 0.012f + 0.004f * integer("sensitivity");          // Energy = faster fall
        if (target > barLevel) barLevel += 0.7f * (target - barLevel);
        else barLevel = Math.max(target, barLevel - fall);

        if (barLevel >= peak) {
            peak = barLevel;
            peakHold = 12;                                               // ~0.3 s
        } else if (peakHold > 0) {
            peakHold--;
        } else {
            peak = Math.max(barLevel, peak - 0.012f);
        }

        float filled = barLevel * n;
        for (int i = 0; i < n; i++) {
            float base = Math.max(0f, Math.min(1f, filled - i));
            v[i] = base * (0.82f + 0.18f * shown[i]);                    // texture from its band
        }
        int top = (int) Math.ceil(filled);                               // first light above the bar
        int dot = Math.min(n - 1, (int) (peak * n - 0.001f));
        if (dot >= top && peak > 0.05f) v[dot] = Math.max(v[dot], 0.55f);
    }

    /** values[0] is bass / the start of the bar. Maps to light brightness. */
    private int[] toFrame(float[] values) {
        int max = GlyphLights.MAX * integer("brightness") / 100;
        boolean bottom = bool("bass_bottom");
        int n = values.length;
        int[] frame = new int[n];
        for (int i = 0; i < n; i++) {
            float v = values[i] < 0.03f ? 0f : values[i];
            // LEDs look bright even at low power; this curve makes dim actually look dim.
            float b = (float) Math.pow(v, 1.8);
            // Light index 0 is the top (A1), so "at the bottom" means the last index.
            frame[bottom ? n - 1 - i : i] = Math.round(b * max);
        }
        return frame;
    }

    // ------------------------------------------------------------ preview (no audio needed)

    @Override
    protected void onPreview(GlyphLights l, Runnable done) {
        lights = l;
        resetDrawing(l.count());
        previewDone = done;
        previewStart = SystemClock.uptimeMillis();
        handler().post(frame);
    }

    /** Feeds a made-up 120 bpm song into the drawing code. False when the preview is over. */
    private boolean fakeAudio() {
        long t = SystemClock.uptimeMillis() - previewStart;
        if (t > 5000) {
            Runnable d = previewDone;
            previewDone = null;
            d.run();
            return false;
        }
        int n = pending.length;
        pendingEnergy = Math.min(1f, t / 3500f);          // builds up like a drop
        pendingNow = pendingEnergy * (0.6f + 0.4f * (float) Math.abs(Math.sin(t / 90.0)));
        long beatPhase = t % 500;
        if (beatPhase < FRAME_MS) {                       // kick on every beat
            pendingBeat = true;
            pendingKick = 1f;
            pending[0] = 1f;
            if (n > 1) pending[1] = 0.8f;
            pendingLevel = 1f;
        }
        if ((t + 250) % 500 < FRAME_MS && n > 3) {        // snare / hats in between
            pending[n - 2] = 0.9f;
            pending[n / 2] = 0.6f;
            pendingLevel = Math.max(pendingLevel, 0.6f);
        }
        if (t % 125 < FRAME_MS && n > 2) pending[n - 1] = 0.5f;   // hi-hat 16ths
        return true;
    }
}
