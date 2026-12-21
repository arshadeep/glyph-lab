package dev.glyphlab.features.music;

import java.util.Arrays;

/**
 * How hard the drums just hit, from one FFT frame: high for kicks, snares, claps and hats,
 * low for singing, held chords and pads.
 *
 * <p>Two published tricks, both cheap enough for ~20 frames a second:
 * <ul>
 *   <li>Harmonic/percussive split by median filtering (Fitzgerald 2010), made causal: a drum
 *       hit is a short burst spread over many frequencies, a voice or chord is a few steady
 *       frequencies held over time. Per bin we compare the median across nearby frequencies
 *       with the median over the last few frames, and keep only the drum-like share.</li>
 *   <li>SuperFlux (Böck &amp; Widmer, DAFx 2013): each bin is compared with the loudest of its
 *       neighbours in the previous frame, so vibrato and sliding notes (singing) don't count as
 *       new hits.</li>
 * </ul>
 * The vocal range (300 Hz - 3 kHz) is also turned down; kick and hats/snare crack are kept.
 */
final class PercussiveOnset {

    private static final float HIGH_HZ = 12000f;
    private static final int TIME_MEDIAN = 7;   // frames (~0.35 s): what "steady" means
    private static final int FREQ_HALF = 8;     // bins each side (~±350 Hz): what "spread" means

    private int bins;                 // bins used, up to HIGH_HZ
    private float[][] history;        // last TIME_MEDIAN frames of magnitudes, per bin
    private int histNext, histCount;
    private float[] mag, perc, prev, weight, scratchT, scratchF;
    private boolean hasPrev;

    /** Drum onset strength of this frame (>= 0; units are arbitrary but stable). */
    float update(byte[] fft, int samplingMilli) {
        int total = fft.length / 2;
        float binHz = (samplingMilli / 1000f) / fft.length;
        int n = Math.max(8, Math.min(total, (int) (HIGH_HZ / binHz)));
        if (n != bins) setup(n, binHz);

        for (int k = 1; k < n; k++) {
            float re = fft[2 * k], im = fft[2 * k + 1];
            mag[k] = (float) Math.sqrt(re * re + im * im);
        }
        mag[0] = 0;
        System.arraycopy(mag, 0, history[histNext], 0, n);
        histNext = (histNext + 1) % TIME_MEDIAN;
        if (histCount < TIME_MEDIAN) histCount++;

        // Percussive share of each bin, as a soft mask: spread-over-frequency vs held-over-time.
        for (int k = 1; k < n; k++) {
            for (int i = 0; i < histCount; i++) scratchT[i] = history[i][k];
            float h = median(scratchT, histCount);
            int a = Math.max(1, k - FREQ_HALF), b = Math.min(n - 1, k + FREQ_HALF);
            int m = 0;
            for (int j = a; j <= b; j++) scratchF[m++] = mag[j];
            float p = median(scratchF, m);
            float p2 = p * p, h2 = h * h;
            float mask = p2 + h2 > 0 ? p2 / (p2 + h2) : 0f;
            perc[k] = (float) Math.log1p(mag[k] * mask);      // log: loud and quiet hits both count
        }

        // SuperFlux: rise above the loudest neighbour of the last frame, weighted by band.
        float flux = 0;
        if (hasPrev) {
            for (int k = 1; k < n; k++) {
                float ref = prev[k];
                if (k > 1) ref = Math.max(ref, prev[k - 1]);
                if (k < n - 1) ref = Math.max(ref, prev[k + 1]);
                float rise = perc[k] - ref;
                if (rise > 0) flux += weight[k] * rise;
            }
        }
        System.arraycopy(perc, 0, prev, 0, n);
        hasPrev = true;
        return flux;
    }

    private void setup(int n, float binHz) {
        bins = n;
        history = new float[TIME_MEDIAN][n];
        histNext = 0;
        histCount = 0;
        mag = new float[n];
        perc = new float[n];
        prev = new float[n];
        weight = new float[n];
        scratchT = new float[TIME_MEDIAN];
        scratchF = new float[2 * FREQ_HALF + 1];
        hasPrev = false;
        float sum = 0;
        for (int k = 1; k < n; k++) {
            float f = k * binHz;
            if (f < 150f) weight[k] = 1.5f;            // kick
            else if (f < 300f) weight[k] = 1.0f;       // snare body, bass
            else if (f < 3000f) weight[k] = 0.35f;     // voice lives here: turned down
            else weight[k] = 1.2f;                     // snare crack, claps, hats
            sum += weight[k];
        }
        for (int k = 1; k < n; k++) weight[k] /= sum;
    }

    private static float median(float[] a, int len) {
        Arrays.sort(a, 0, len);
        return (len & 1) == 1 ? a[len / 2] : 0.5f * (a[len / 2 - 1] + a[len / 2]);
    }

    void reset() {
        bins = 0;
    }
}
