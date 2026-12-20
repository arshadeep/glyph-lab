package dev.glyphlab.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import dev.glyphlab.features.charging.ChargingFeature;
import dev.glyphlab.features.music.MusicVisualizerFeature;

/** Every feature in the app. Add new ones here; the main screen lists them in this order. */
public final class FeatureRegistry {

    private static List<GlyphFeature> features;

    private FeatureRegistry() {}

    public static synchronized List<GlyphFeature> all() {
        if (features == null) {
            features = Collections.unmodifiableList(Arrays.asList(
                    new ChargingFeature(),
                    new MusicVisualizerFeature()
                    // new YourNextFeature(),
            ));
        }
        return features;
    }

    public static GlyphFeature byId(String id) {
        for (GlyphFeature f : all()) if (f.id().equals(id)) return f;
        return null;
    }
}
