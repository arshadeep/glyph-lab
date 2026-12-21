package dev.glyphlab.features.music;

/**
 * Finds the song's beat (its tempo and where each beat falls) so the bar can pulse in time,
 * like someone nodding along, instead of twitching at every sound.
 *
 * <p>Tempo: every second, the last ~6 s of onset strength (how much the spectrum just jumped) is
 * compared with itself shifted by every beat length from 70 to 180 bpm; the shift where hits
 * line up best is the beat. Phase: each real hit near a predicted beat pulls the grid onto it,
 * and beats the song doesn't play loudly are filled in from the grid, so the pulse stays steady.
 */
final class BeatTracker {

    private static final int N = 128;                 // ~6.4 s of audio frames at 20 per second
    private static final float MIN_BPM = 70f, MAX_BPM = 180f;
    private static final float WINDOW = 0.25f;        // a hit within ±25% of a beat counts as on it
    private static final int LOST_AFTER = 8;          // beats with no real hit before we give up

    private final float[] onsets = new float[N];
    private final long[] times = new long[N];
    private int count, next, sinceTempo;

    /** True if the last {@link #onHit} was between beats. */
    boolean offBeat;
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
     * {@code strength} for a hit on the beat, a small bump for one between beats, or -1 if the
     * beat it landed on was already shown at least this strongly.
     */
    float onHit(long t, float strength) {
        offBeat = false;
        if (periodMs <= 0) return strength;                 // no tempo yet: every hit pulses
        float win = WINDOW * periodMs;
        if (nextBeat == 0 || nextBeat - t <= win) {          // on the coming beat (or first one)
            return show(t, strength);
        }
        if (Math.abs(t - lastShown) <= win) {                // the beat just filled in from the grid
            nextBeat = t + (long) periodMs;                  // pull the grid onto the real hit
            missed = 0;
            if (strength <= lastStrength) return -1f;
            lastStrength = strength;
            return strength;
        }
        offBeat = true;                                      // between beats: a small bump
        return strength;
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

    private float show(long t, float strength) {
        lastShown = t;
        lastStrength = strength;
        nextBeat = t + (long) periodMs;
        missed = 0;
        return strength;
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
