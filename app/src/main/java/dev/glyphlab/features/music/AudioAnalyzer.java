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

    private Band[] bands = new Band[0];
    private final Band loudness = new Band();
    private final Band bass = new Band();
    private long lastBeat;

    /** Per-band excitement, 0..1. bands[0] is the lowest (bass). */
    float[] out = new float[0];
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

        float hit = bass.update(db(fft, binHz, bins, LOW_HZ, BASS_HIGH_HZ), minJumpDb);
        bassHit = hit;
        beat = hit > 0.55f && nowMs - lastBeat > MIN_BEAT_GAP_MS;
        if (beat) lastBeat = nowMs;
    }

    void reset() {
        bands = new Band[0];
        out = new float[0];
        loudness.reset();
        bass.reset();
        level = 0;
        beat = false;
        energy = 0;
        energyNow = 0;
        loudness_.reset();
    }

    /** Loudness against the song's own recent range: ~15 s memory for its loudest and quietest. */
    private static final class Energy {
        boolean started;
        float smooth, hi, lo, instant;

        float update(float db) {
            if (db < -70f) {                           // silence
                instant = 0f;
                return 0f;
            }
            if (!started) {
                started = true;
                smooth = lo = db;
                hi = db + 10f;                         // assume louder parts are coming
            }
            smooth += 0.15f * (db - smooth);
            hi = Math.max(smooth, hi - 0.03f);         // forgets ~0.6 dB a second
            lo = Math.min(smooth, lo + 0.03f);
            float range = Math.max(8f, hi - lo);
            instant = Math.max(0f, Math.min(1f, (db - (hi - range)) / range));
            return Math.max(0f, Math.min(1f, (smooth - (hi - range)) / range));
        }

        void reset() { started = false; }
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
