package dev.glyphlab.features.music;

import android.Manifest;
import android.content.pm.PackageManager;
import android.media.audiofx.Visualizer;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.glyphlab.core.GlyphFeature;
import dev.glyphlab.core.GlyphLights;
import dev.glyphlab.core.Setting;

/**
 * While a music app (Spotify, YouTube Music, ...) plays, the lights dance to it.
 * Videos, reels and games don't count: we watch the music apps' players, not the speaker.
 *
 * <p>Uses Android's Visualizer on the phone's mixed audio output (session 0). Android
 * treats that as audio capture, so it needs the microphone permission, but it only reads
 * what the phone plays; it doesn't listen to the room.
 *
 * <p>Audio arrives ~20 times a second; a separate 30 fps loop draws, so lights fall off
 * smoothly between audio frames.
 */
public class MusicVisualizerFeature extends GlyphFeature {

    private static final String TAG = "GlyphLab";
    private static final long STOP_AFTER_MS = 2500;  // keep going through gaps between songs
    private static final long FRAME_MS = 33;         // 30 fps drawing: smooth on LEDs, less CPU

    /** Apps whose playback lights the Glyphs. Anything else (reels, YouTube videos) is ignored. */
    private static final Set<String> MUSIC_APPS = new HashSet<>(Arrays.asList(
            "com.spotify.music",
            "com.google.android.apps.youtube.music",
            "com.apple.android.music",
            "com.amazon.mp3",
            "deezer.android.app",
            "com.aspiro.tidal",
            "com.soundcloud.android",
            "com.pandora.android",
            "com.jio.media.jiobeats",          // JioSaavn
            "com.gaana",
            "com.bsbportal.music",             // Wynk
            "com.maxmpz.audioplayer",          // Poweramp
            "in.krosbits.musicolet",
            "com.nothing.music"));

    private MediaSessionManager sessions;
    private final Map<MediaController, MediaController.Callback> watched = new HashMap<>();
    private boolean watching;
    private Visualizer visualizer;
    private final AudioAnalyzer analyzer = new AudioAnalyzer();
    private final BeatTracker beats = new BeatTracker();
    private GlyphLights lights;
    private boolean failed;

    // What the audio said since the last drawn frame
    private float[] pending = new float[0];
    private float pendingLevel;
    private boolean pendingBeat;
    private float pendingKick;
    private float pendingEnergy;
    private float pendingNow;           // loudest unsmoothed frame since the last draw
    private boolean pendingFresh;       // new audio arrived since the last draw
    private float heldNow;              // last audio level, held between audio frames
    private float fallSpeed;            // bar's current falling speed (gravity)
    private float feel;                 // song loudness, eased
    private final Visualizer.MeasurementPeakRms rms = new Visualizer.MeasurementPeakRms();

    /** Audio results waiting out the light delay (for Bluetooth earbuds). */
    private static final class Snap {
        long at; float[] bands; float level; boolean beat; float kick; float energy; float energyNow;
        float onset; boolean hit; float hitStrength;
    }
    private final ArrayDeque<Snap> queue = new ArrayDeque<>();

    // What's on screen, decaying between audio frames
    private float[] shown = new float[0];
    private float barLevel;
    private float beatPeak;             // bar height the last beat threw it to, fading

    private Runnable previewDone;
    private long previewStart;

    @Override public String id() { return "music"; }

    @Override public String title() { return "Music"; }

    @Override public String description() {
        return "Moves with Spotify, YouTube Music and other music apps. Videos and reels stay dark. Reads your phone's audio, never the room.";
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
                Setting.toggle("bass_bottom", "Fill from bottom", true),
                Setting.slider("sensitivity", "Energy", 1, 10, 7),
                Setting.slider("brightness", "Brightness", 10, 100, 100, "%"),
                // Bluetooth earbuds play sound late; delaying the lights puts them back in time.
                Setting.slider("delay", "Sync delay", 0, 400, 0, "ms"));
    }

    // ------------------------------------------------------------ is music playing?

    @Override
    protected void onStart() {
        sessions = context().getSystemService(MediaSessionManager.class);
        failed = false;
        startWatching();
    }

    @Override
    protected void onStop() {
        stopWatching();
        handler().removeCallbacks(stopLater);
        stopVisualizer();
        releaseLights();
        setStatus(null);
    }

    @Override
    protected void onSettingsChanged() {
        failed = false;           // let the user retry after fixing a permission
        analyzer.reset();
        if (!watching) startWatching();   // maybe notification access was just given
        else update();
    }

    /** Android tells us when players appear, start, pause and go away: no polling. */
    private void startWatching() {
        if (!MediaListener.hasAccess(context())) {
            setStatus("Allow notification access for music");
            return;
        }
        try {
            sessions.addOnActiveSessionsChangedListener(sessionsChanged,
                    MediaListener.component(context()), handler());
            watching = true;
            setStatus(null);
            watch(sessions.getActiveSessions(MediaListener.component(context())));
        } catch (SecurityException e) {
            Log.w(TAG, "no media session access", e);
            setStatus("Allow notification access for music");
        }
    }

    private void stopWatching() {
        if (watching) sessions.removeOnActiveSessionsChangedListener(sessionsChanged);
        watching = false;
        for (Map.Entry<MediaController, MediaController.Callback> e : watched.entrySet()) {
            e.getKey().unregisterCallback(e.getValue());
        }
        watched.clear();
    }

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsChanged =
            list -> watch(list);

    private void watch(List<MediaController> list) {
        for (Map.Entry<MediaController, MediaController.Callback> e : watched.entrySet()) {
            e.getKey().unregisterCallback(e.getValue());
        }
        watched.clear();
        if (list != null) {
            for (MediaController c : list) {
                if (!MUSIC_APPS.contains(c.getPackageName())) continue;
                MediaController.Callback cb = new MediaController.Callback() {
                    @Override public void onPlaybackStateChanged(PlaybackState s) { update(); }

                    @Override public void onSessionDestroyed() { update(); }
                };
                c.registerCallback(cb, handler());
                watched.put(c, cb);
            }
        }
        update();
    }

    private boolean musicPlaying() {
        for (MediaController c : watched.keySet()) {
            PlaybackState s = c.getPlaybackState();
            if (s == null) continue;
            int st = s.getState();
            if (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING) return true;
        }
        return false;
    }

    private void update() {
        if (musicPlaying()) {
            handler().removeCallbacks(stopLater);
            if (!failed) requestLights();
        } else {
            handler().removeCallbacks(stopLater);
            handler().postDelayed(stopLater, STOP_AFTER_MS);
        }
    }

    private final Runnable stopLater = this::releaseLights;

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
        pendingLevel = 0;
        pendingBeat = false;
        pendingKick = 0;
        pendingEnergy = 0;
        pendingNow = 0;
        pendingFresh = false;
        heldNow = 0;
        fallSpeed = 0;
        feel = 0;
        barLevel = 0;
        beatPeak = 0;
        queue.clear();
        analyzer.reset();
        beats.reset();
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
        snap.onset = analyzer.onset;
        snap.hit = analyzer.hit;
        snap.hitStrength = analyzer.hitStrength;
        snap.energy = analyzer.energy;
        snap.energyNow = analyzer.energyNow;
        queue.addLast(snap);
    }

    /**
     * Queues a beat for the next frame. {@code strength} 0..1 is how big the drum hit is among
     * the song's recent ones (negative = nothing to show). Drum hits land at ~4 lights and up;
     * only about the top 10% (the song's biggest moments) fill the bar.
     */
    private void pulse(float strength) {
        if (strength < 0f) return;
        pendingKick = Math.max(pendingKick, 0.6f + 0.4f * (float) Math.pow(strength, 2.5));
    }

    /**
     * A beat the tempo grid expects but the drums didn't play (a vocal-only stretch, a quiet
     * bar): just a small nod, fading away if the drums stay out.
     */
    private void nod(float strength) {
        if (strength < 0f) return;
        float fade = Math.max(0f, 1f - beats.missed / 6f);
        if (fade > 0f) pendingKick = Math.max(pendingKick, 0.22f + 0.18f * fade);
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
            beats.addOnset(s.onset, s.at);
            if (s.hit) pulse(beats.onHit(s.at, s.hitStrength));
            pendingEnergy = s.energy;
            pendingNow = Math.max(pendingNow, s.energyNow);
            pendingFresh = true;
        }
    }

    // ------------------------------------------------------------ drawing (40 fps)

    private final Runnable frame = new Runnable() {
        @Override
        public void run() {
            if (lights == null) return;
            if (previewDone != null && !fakeAudio()) return;   // preview finished
            drainQueue();
            // Beats the song plays quietly still get a pulse, on time, from the tempo grid.
            if (previewDone == null) {
                nod(beats.tick(SystemClock.uptimeMillis() - integer("delay"), 0.4f));
            }
            draw();
            handler().postDelayed(this, FRAME_MS);
        }
    };

    private void draw() {
        int n = shown.length;
        // Liveliness 1..10 -> how much light stays each frame: 0.92 (slow fade) .. 0.78 (snappy)
        float decay = perFrame(0.92f - (integer("sensitivity") - 1) * (0.14f / 9f));

        for (int i = 0; i < n; i++) shown[i] = Math.max(shown[i] * decay, pending[i]);

        feel += (1f - perFrame(0.9f)) * (pendingEnergy - feel);         // loudness, eased over ~0.25 s

        float[] v = new float[n];
        drawBar(v, n);

        Arrays.fill(pending, 0f);
        pendingNow = 0;
        pendingFresh = false;
        pendingLevel = 0;
        pendingBeat = false;
        pendingKick = 0;
        lights.setFrame(toFrame(v));
    }

    /**
     * Bar: rhythm-driven. Each hit (kick, snare, clap, chord, syllable) throws the bar up
     * (higher for harder hits and louder parts of the song: a strong hit in the drop fills it), then it falls back with gravity to a
     * low resting level that follows the song's loudness. So it pulses with the beat. Every
     * lit light is equally bright. v[0] is the bottom of the bar.
     */
    private void drawBar(float[] v, int n) {
        // Audio comes 20 times a second, drawing 30: hold the level between audio frames so the
        // resting level doesn't dip and jump back. Rises fast, settles a bit slower.
        if (pendingFresh) heldNow += (pendingNow > heldNow ? 0.75f : 0.5f) * (pendingNow - heldNow);
        float rest = 0.06f + 0.2f * heldNow;                              // ~0.5..1.5 lights between beats

        boolean hit = pendingKick > 0f;                                   // a pulse this frame
        if (hit) beatPeak = Math.max(beatPeak, pendingKick);
        float target = Math.max(rest, beatPeak);
        beatPeak *= perFrame(0.6f);                                       // only a moment; gravity does the fall

        if (hit && target > barLevel) {
            barLevel = target;                                           // a hit snaps straight up
            fallSpeed = 0;
        } else if (target > barLevel) {
            barLevel += 0.55f * (target - barLevel);
            fallSpeed = 0;
        } else {
            // Winamp-style gravity: starts falling slowly and speeds up. Energy = heavier gravity.
            // Heavy enough that the bar is back down before the next beat (~0.3 s for half the bar
            // at Energy 7), so each beat reads as its own pulse.
            float g = (0.005f + 0.0007f * integer("sensitivity")) * (FRAME_MS / 33f) * (FRAME_MS / 33f);
            fallSpeed = Math.min(0.12f, fallSpeed + g);
            barLevel = Math.max(target, barLevel - fallSpeed);
        }

        // One solid column: every light below the top is fully on, the top one fades in.
        float filled = barLevel * n;
        for (int i = 0; i < n; i++) v[i] = Math.max(0f, Math.min(1f, filled - i));
    }

    /** A per-frame fade tuned at 40 fps, made to fade just as fast per second at FRAME_MS. */
    private static float perFrame(float at40fps) {
        return (float) Math.pow(at40fps, FRAME_MS / 25.0);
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
        pendingFresh = true;
        long beatPhase = t % 500;
        if (beatPhase < FRAME_MS) {                       // kick on every beat
            pendingBeat = true;
            pulse(t % 2000 < FRAME_MS ? 1f : 0.55f);          // a big one every bar of 4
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
