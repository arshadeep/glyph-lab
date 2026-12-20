package dev.glyphlab.core;

import com.nothing.ketchum.Common;
import com.nothing.ketchum.Glyph;

/** Which Nothing phone we're on, and how many Glyph lights the SDK gives us. */
public final class GlyphDevice {

    /** SDK device id passed to GlyphManager.register(). */
    public final String sdkId;
    public final String name;
    /** Number of individually controllable lights (channels). */
    public final int channels;
    public final boolean known;

    private GlyphDevice(String sdkId, String name, int channels, boolean known) {
        this.sdkId = sdkId;
        this.name = name;
        this.channels = channels;
        this.known = known;
    }

    public static GlyphDevice detect() {
        // Channel counts read from the SDK (glyph-matrix-sdk-2.0.aar, Glyph.DEVICE_*_SIZE).
        if (Common.is25111()) return new GlyphDevice(Glyph.DEVICE_25111, "Phone (4a)", 6, true);
        if (Common.is25131()) return new GlyphDevice(Glyph.DEVICE_25131, "Phone (4b)", 4, true);
        if (Common.is24111()) return new GlyphDevice(Glyph.DEVICE_24111, "Phone (3a)", 36, true);
        if (Common.is23113()) return new GlyphDevice(Glyph.DEVICE_23113, "Phone (2a) Plus", 26, true);
        if (Common.is23111()) return new GlyphDevice(Glyph.DEVICE_23111, "Phone (2a)", 26, true);
        if (Common.is22111()) return new GlyphDevice(Glyph.DEVICE_22111, "Phone (2)", 33, true);
        if (Common.is20111()) return new GlyphDevice(Glyph.DEVICE_20111, "Phone (1)", 15, true);
        return new GlyphDevice(Glyph.DEVICE_25111, "Unknown device", 6, false);
    }
}
