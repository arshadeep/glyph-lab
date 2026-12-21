package dev.glyphlab.features.music;

/**
 * Finds the song's beat (its tempo and where each beat falls) so the bar can pulse in time,
 * like someone nodding along, instead of twitching at every sound.
 *
 * <p>Tempo: every second, the last ~6 s of onset strength (how much the spectrum just jumped) is
 * compared with itself shifted by every beat length from 70 to 180 bpm; the shift where hits
 * line up best is the beat. Phase: each real hit near a predicted beat nudges the grid toward it,
 * beats the song doesn't play loudly are filled in from the grid, and everything between beats
 * is ignored. In a busy song the bar just keeps the one rhythm.
 */
final class BeatTracker {

    private static final int N = 128;                 // ~6.4 s of audio frames at 20 per second
    private static final float MIN_BPM = 70f, MAX_BPM = 180f;
    private static final float WINDOW = 0.25f;        // a hit within ±25% of a beat counts as on it
    private static final int LOST_AFTER = 8;          // beats with no real hit before we give up
    private static final float PULL = 0.3f;           // how far one hit moves the grid: steady in busy songs

    private final float[] onsets = new float[N];
    private final long[] times = new long[N];
    private int count, next, sinceTempo;

    /** Beat length in ms, 0 while unknown. */
    float periodMs;
    private long nextBeat;            // audio time of the next expected beat, 0 = none yet
    private long lastShown;           // audio time of the last beat shown
    private float lastStrength;       // how strongly it was shown
    private int missed;               // beats in a row filled in with no real hit on them

    /** One audio frame: its onset strength and time. Recomputes the tempo about once a second. */
    void addOnset(float onset, long t) {
        onsets[next] = onset;
        times[next] = t;
        next = (next + 1) % N;
        if (count < N) count++;
        if (++sinceTempo >= 20 && count >= 64) {
            sinceTempo = 0;
            estimateTempo();
        }
    }

    private void estimateTempo() {
        int oldest = (next - count + N) % N;
        float dt = (times[(next - 1 + N) % N] - times[oldest]) / (float) (count - 1);
        if (dt <= 0) return;
        float[] x = new float[count];
        float mean = 0;
        for (int i = 0; i < count; i++) mean += x[i] = onsets[(oldest + i) % N];
        mean /= count;
        for (int i = 0; i < count; i++) x[i] = Math.max(0f, x[i] - mean);

        int minLag = Math.max(2, (int) Math.floor(60000f / MAX_BPM / dt));
        int maxLag = Math.min(count / 2, (int) Math.ceil(60000f / MIN_BPM / dt));
        float[] score = new float[maxLag + 2];
        int best = -1;
        float bestScore = 0, energy = 0;
        for (int i = 0; i < count; i++) energy += x[i] * x[i];
        if (energy <= 1e-6f) return;
        for (int lag = minLag; lag <= maxLag + 1 && lag < count; lag++) {
            float s = 0;
            for (int i = lag; i < count; i++) s += x[i] * x[i - lag];
            s /= (count - lag);
            // Prefer tempos people dance to (~120 bpm) so we don't lock onto half or double time.
            double bpm = 60000.0 / (lag * dt);
            double w = Math.exp(-0.5 * Math.pow(Math.log(bpm / 120.0) / 0.5, 2));
            score[lag] = (float) (s * w);
            if (lag <= maxLag && score[lag] > bestScore) {
                bestScore = score[lag];
                best = lag;
            }
        }
        // Too little repetition: no clear beat (ambient, speech). Let raw hits drive the bar.
        if (best < 0 || bestScore * count < 0.15f * energy) {
            if (periodMs > 0 && missed > LOST_AFTER) periodMs = 0;
            return;
        }
        // Parabolic fit between neighbouring lags: tempo finer than one audio frame.
        float lag = best;
        if (best > minLag) {
            float a = score[best - 1], b = score[best], c = score[best + 1];
            float d = a - 2 * b + c;
            if (d < 0) lag += Math.max(-0.5f, Math.min(0.5f, 0.5f * (a - c) / d));
        }
        float p = lag * dt;
        // Small drifts: ease in, so the pulse doesn't stutter. A new tempo: take it.
        if (periodMs > 0 && Math.abs(p - periodMs) < 0.08f * periodMs) periodMs += 0.3f * (p - periodMs);
        else periodMs = p;
    }

    /**
     * A detected hit at audio time {@code t}. Returns how high it should throw the bar's pulse:
     * {@code strength} for a hit on the beat, or -1 for nothing (between beats, or the beat it
     * landed on was already shown at least this strongly).
     */
    float onHit(long t, float strength) {
        if (periodMs <= 0) return strength;                 // no tempo yet: every hit pulses
        float win = WINDOW * periodMs;
        if (nextBeat == 0) {                                 // first beat: start the grid here
            lastShown = t;
            lastStrength = strength;
            nextBeat = t + (long) periodMs;
            missed = 0;
            return strength;
        }
        if (Math.abs(t - nextBeat) <= win) {                 // a little early for the coming beat
            nextBeat += (long) (periodMs + PULL * (t - nextBeat));
            lastShown = t;
            lastStrength = strength;
            missed = 0;
            return strength;
        }
        if (Math.abs(t - lastShown) <= win) {                // the beat just shown from the grid
            nextBeat += (long) (PULL * (t - lastShown));
            missed = 0;
            if (strength <= lastStrength) return -1f;
            lastStrength = strength;
            return strength;
        }
        return -1f;                                          // between beats: ignored
    }

    /**
     * Called every drawn frame with the current audio time. Returns a pulse strength when a beat
     * is due and no hit has shown it (keeps the pulse going through quiet beats), else -1.
     */
    float tick(long t, float typicalStrength) {
        if (periodMs <= 0 || nextBeat == 0) return -1f;
        if (t > nextBeat + 4 * periodMs) {                   // fell behind (pause, gap): restart
            nextBeat = 0;
            return -1f;
        }
        if (t < nextBeat) return -1f;
        lastShown = nextBeat;
        lastStrength = typicalStrength;
        nextBeat += (long) periodMs;
        if (++missed > 2 * LOST_AFTER) {                     // grid stopped matching the music
            periodMs = 0;
            nextBeat = 0;
            return -1f;
        }
        return typicalStrength;
    }

    void reset() {
        count = 0;
        next = 0;
        sinceTempo = 0;
        periodMs = 0;
        nextBeat = 0;
        lastShown = 0;
        missed = 0;
    }
}
