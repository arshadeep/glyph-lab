package dev.glyphlab.core;

import android.content.Context;
import android.os.Handler;

/** What the service offers a running feature. */
interface FeatureHost {
    Context context();

    /** Main-thread handler, for timers and animation loops. */
    Handler handler();

    void requestLights(GlyphFeature f);

    void releaseLights(GlyphFeature f);

    void setStatus(GlyphFeature f, String text);
}
