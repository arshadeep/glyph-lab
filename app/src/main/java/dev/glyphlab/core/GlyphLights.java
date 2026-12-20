package dev.glyphlab.core;

/**
 * What a feature draws with. Glyph LEDs are white only: each light has a brightness,
 * from 0 (off) to {@link #MAX} (full).
 *
 * <p>On a Phone (4a) there are 6 lights. Index 0 is A1 (top), index 5 is A6 (bottom).
 */
public interface GlyphLights {

    int MAX = 4000;

    /** Number of lights on this phone. */
    int count();

    /**
     * Sets every light at once. {@code brightness[i]} is light i, 0..{@link #MAX}.
     * A shorter array leaves the rest off. Cheap enough to call ~30 times a second.
     */
    void setFrame(int[] brightness);

    /** Nothing's own progress bar across all lights. {@code reverse} fills from the other end. */
    void showProgress(int percent, boolean reverse);

    /** All lights off. */
    void off();
}
