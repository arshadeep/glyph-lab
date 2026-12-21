package dev.glyphlab.features.music;

/**
 * Turns Android Visualizer FFT frames into "how excited is each band right now", 0..1.
 *
 * <p>The trick for punchy lights: a band doesn't light up for being loud, it lights up for
 * being louder than it was a moment ago. Each band keeps a slow running average (in dB) and
 * reports how far above it the current frame is, scaled by the biggest recent jump.
 * So steady sound goes dark and kicks, snares and new notes flash.
 */
final class AudioAnalyzer {

    private static final float LOW_HZ = 40f;
    private static final float HIGH_HZ = 12000f;
    private static final float BASS_HIGH_HZ = 160f;
    private static final float AVG_RATE = 0.06f;     // running average, ~0.8 s at 20 frames/s
    private static final float JUMP_FALL = 0.985f;   // how fast the "biggest jump" forgets
    private static final float SILENCE_DB = 6f;      // below this a band counts as silent
    private static final long MIN_BEAT_GAP_MS = 180;
    private static final int RHYTHM_BANDS = 16;     // finer split just for finding hits
    private static final long MIN_HIT_GAP_MS = 140; // fastest rhythm we follow (~16ths at 107 bpm)

    private Band[] bands = new Band[0];
    private final Band loudness = new Band();
    private final Band bass = new Band();
    private long lastBeat;
    private Band[] rhythmBands = new Band[0];
    private float onsetAvg;
    private long lastHit;
    private final float[] recentHits = new float[32];  // onset of the last 32 hits (~10 s)
    private int hitCount, hitNext;

    /** Per-band excitement, 0..1. bands[0] is the lowest (bass). */
    float[] out = new float[0];
    /**
     * True if this frame is a rhythmic hit: any instrument (kick, snare, clap, chord, sung
     * syllable) starting, found as a jump in the spectrum well above the song's usual jumpiness.
     */
    boolean hit;
    /** How strong that hit was, 0..1. */
    float hitStrength;
    /** This frame's onset strength (how much the spectrum just jumped), for tempo tracking. */
    float onset;
    /** Overall loudness compared with its recent average, 0..1. */
    float level;
    /** True if this frame started a bass hit. */
    boolean beat;
    /** How hard the bass jumped this frame, 0..1. */
    float bassHit;
    /** How loud the song is now within its own quiet-to-loud range, 0..1 (verse low, drop high). */
    float energy;
    /** Same as energy but this frame only, unsmoothed: for meters that move with every note. */
    float energyNow;

    private final Energy loudness_ = new Energy();

    /**
     * @param fft           Visualizer FFT bytes: [re0, reN/2, re1, im1, re2, im2, ...]
     * @param samplingMilli sampling rate in milliHertz, as Visualizer gives it
     * @param count         number of bands wanted (one per light)
     * @param minJumpDb     smallest jump that can light a band fully; smaller = more sensitive
     */
    /**
     * @param rmsDb true loudness of the frame in dB (Visualizer's RMS measurement). The FFT itself
     *              is auto-levelled per frame, so it can't tell a quiet verse from a loud chorus.
     */
    void analyze(byte[] fft, int samplingMilli, int count, float minJumpDb, float rmsDb, long nowMs) {
        energy = loudness_.update(rmsDb);
        energyNow = loudness_.instant;
        if (bands.length != count) {
            bands = new Band[count];
            for (int i = 0; i < count; i++) bands[i] = new Band();
            out = new float[count];
        }
        int bins = fft.length / 2;
        float binHz = (samplingMilli / 1000f) / fft.length;
        float high = Math.min(HIGH_HZ, samplingMilli / 2000f);

        for (int b = 0; b < count; b++) {
            float f0 = (float) (LOW_HZ * Math.pow(high / LOW_HZ, (double) b / count));
            float f1 = (float) (LOW_HZ * Math.pow(high / LOW_HZ, (double) (b + 1) / count));
            out[b] = bands[b].update(db(fft, binHz, bins, f0, f1), minJumpDb);
        }
        level = loudness.update(db(fft, binHz, bins, LOW_HZ, high), minJumpDb);

        float b = bass.update(db(fft, binHz, bins, LOW_HZ, BASS_HIGH_HZ), minJumpDb);
        bassHit = b;
        beat = b > 0.55f && nowMs - lastBeat > MIN_BEAT_GAP_MS;
        if (beat) lastBeat = nowMs;

        // Spectral flux: how much of the spectrum just got louder. Counts every instrument.
        if (rhythmBands.length != RHYTHM_BANDS) {
            rhythmBands = new Band[RHYTHM_BANDS];
            for (int i = 0; i < RHYTHM_BANDS; i++) rhythmBands[i] = new Band();
        }
        float flux = 0;
        for (int i = 0; i < RHYTHM_BANDS; i++) {
            float f0 = (float) (LOW_HZ * Math.pow(high / LOW_HZ, (double) i / RHYTHM_BANDS));
            float f1 = (float) (LOW_HZ * Math.pow(high / LOW_HZ, (double) (i + 1) / RHYTHM_BANDS));
            flux += rhythmBands[i].update(db(fft, binHz, bins, f0, f1), minJumpDb);
        }
        flux /= RHYTHM_BANDS;
        onset = Math.max(flux, 0.6f * b);                // a lone kick still counts
        // A hit stands out from the song's usual jumpiness (busy songs need a bigger jump).
        float threshold = Math.max(0.12f, 1.5f * onsetAvg);
        hit = onset > threshold && nowMs - lastHit > MIN_HIT_GAP_MS;
        hitStrength = 0f;
        if (hit) {
            lastHit = nowMs;
            // Strength = how this hit ranks among recent ones, so each song's biggest hits
            // (whatever their raw size) are the ones that fill the bar.
            int below = 0;
            for (int i = 0; i < hitCount; i++) if (recentHits[i] < onset) below++;
            hitStrength = hitCount > 0 ? (float) below / hitCount : 0.5f;
            recentHits[hitNext] = onset;
            hitNext = (hitNext + 1) % recentHits.length;
            if (hitCount < recentHits.length) hitCount++;
        }
        onsetAvg += 0.05f * (onset - onsetAvg);          // ~1 s memory at 20 frames/s
    }

    void reset() {
        bands = new Band[0];
        out = new float[0];
        loudness.reset();
        bass.reset();
        level = 0;
        beat = false;
        hit = false;
        hitStrength = 0;
        rhythmBands = new Band[0];
        onsetAvg = 0;
        hitCount = 0;
        hitNext = 0;
        energy = 0;
        energyNow = 0;
        loudness_.reset();
    }

    /**
     * Loudness against the song's own recent range. Modern music is heavily compressed: a whole
     * song often moves only ~5 dB and spends most of its time near the loud end, so a straight
     * dB scale pins the bar at the top. Instead the bar shows where this frame ranks among the
     * last ~10 s: every height gets used, and the full bar is kept for the loudest few percent
     * (peaks, drops). It never drops below about one light while music plays (a dark bar
     * mid-song looks broken).
     */
    private static final class Energy {
        private static final int WINDOW = 200;      // ~10 s of frames at 20 per second
        private static final float FLOOR = 0.18f;    // quietest part of a song: about one light
        private static final float MIN_RANGE_DB = 4f; // steady sound mustn't get stretched
        private static final double TOP_CURVE = 1.6;  // >1 makes the top rarer: full bar ~5% of the time
        private final float[] ring = new float[WINDOW];
        private final float[] sorted = new float[WINDOW];
        private int count, next;
        float smooth, instant;

        float update(float db) {
            if (db < -70f) {                           // silence
                instant = 0f;
                smooth *= 0.85f;
                return smooth;
            }
            ring[next] = db;
            next = (next + 1) % WINDOW;
            if (count < WINDOW) count++;
            System.arraycopy(ring, 0, sorted, 0, count);
            java.util.Arrays.sort(sorted, 0, count);
            float lo = sorted[(int) (0.10f * (count - 1))];
            float hi = sorted[(int) (0.90f * (count - 1))];

            // Rank of this frame among recent ones, 0..1.
            int below = 0, same = 0;
            for (int i = 0; i < count; i++) {
                if (sorted[i] < db) below++;
                else if (sorted[i] == db) same++;
                else break;
            }
            float rank = count > 1 ? (below + 0.5f * same - 0.5f) / (count - 1) : 0.5f;
            rank = Math.max(0f, Math.min(1f, rank));

            // Nearly steady sound (a drone, a test tone): ranking would blow tiny wobbles up into
            // big jumps, so lean on a plain dB scale there instead.
            float range = Math.max(MIN_RANGE_DB, hi - lo);
            float mid = (hi + lo) / 2f;
            float linear = Math.max(0f, Math.min(1f, (db - (mid - range / 2f)) / range));
            float trust = Math.min(1f, (hi - lo) / MIN_RANGE_DB);
            float x = trust * rank + (1f - trust) * linear;

            instant = FLOOR + (1f - FLOOR) * (float) Math.pow(x, TOP_CURVE);
            smooth += 0.15f * (instant - smooth);
            return smooth;
        }

        void reset() {
            count = 0;
            next = 0;
            smooth = 0;
            instant = 0;
        }
    }

    /** Average power between two frequencies, in dB (0 = silence, ~45 = full scale). */
    private static float db(byte[] fft, float binHz, int bins, float f0, float f1) {
        int k0 = Math.max(1, (int) (f0 / binHz));
        int k1 = Math.min(bins, Math.max(k0 + 1, (int) Math.ceil(f1 / binHz)));
        double power = 0;
        for (int k = k0; k < k1; k++) {
            float re = fft[2 * k];
            float im = fft[2 * k + 1];
            power += re * re + im * im;
        }
        return (float) (10 * Math.log10(1 + power / (k1 - k0)));
    }

    private static final class Band {
        boolean started;
        float avg;
        float jump;

        float update(float db, float minJumpDb) {
            if (!started) {
                started = true;
                avg = db;
                jump = minJumpDb;
            }
            float rise = db - avg;
            avg += AVG_RATE * (db - avg);
            jump = Math.max(minJumpDb, Math.max(rise, jump * JUMP_FALL));
            if (db < SILENCE_DB || rise <= 0) return 0f;
            return Math.min(1f, rise / jump);
        }

        void reset() {
            started = false;
            avg = 0;
            jump = 0;
        }
    }
}
