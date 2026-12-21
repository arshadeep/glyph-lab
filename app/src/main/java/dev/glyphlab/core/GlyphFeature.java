package dev.glyphlab.core;

import android.content.Context;
import android.os.Handler;

import java.util.Collections;
import java.util.List;

/**
 * One thing the Glyph lights can do: charging meter, music visualiser, ...
 *
 * <p>To add a new one: extend this class and add it to {@link FeatureRegistry}.
 *
 * <p>How it runs, all on the main thread:
 * <ol>
 *   <li>{@link #onStart()} when the user turns it on (and after reboot). Watch for whatever
 *       you react to here: battery, music, notifications...</li>
 *   <li>Call {@link #requestLights()} when you have something to show, and
 *       {@link #releaseLights()} when you don't.</li>
 *   <li>Several features may want the lights at once; the highest {@link #priority()} wins.
 *       You draw only between {@link #onLightsGranted} and {@link #onLightsRevoked}.</li>
 *   <li>{@link #onStop()} when the user turns it off.</li>
 * </ol>
 */
public abstract class GlyphFeature {

    private FeatureHost host;

    // ------------------------------------------------------------ describe yourself

    /** Stable id, used for stored settings. Never change it once shipped. */
    public abstract String id();

    public abstract String title();

    public abstract String description();

    /** Higher wins when two features want the lights at the same time. */
    public int priority() { return 0; }

    public boolean enabledByDefault() { return false; }

    /** Options shown under the feature on the main screen. */
    public List<Setting> settings() { return Collections.emptyList(); }

    /** Runtime permissions asked for when the user turns the feature on. */
    public String[] requiredPermissions() { return new String[0]; }

    /** True if the feature reads audio, so the service can run as a microphone service. */
    public boolean usesMicrophone() { return false; }

    public boolean hasPreview() { return false; }

    // ------------------------------------------------------------ lifecycle

    protected abstract void onStart();

    protected abstract void onStop();

    /** You may draw on {@code lights} until {@link #onLightsRevoked()}. */
    protected abstract void onLightsGranted(GlyphLights lights);

    /** Stop drawing and cancel your timers. Also ends a running preview. */
    protected abstract void onLightsRevoked();

    /** A setting changed on the main screen. */
    protected void onSettingsChanged() {}

    /**
     * Play a short demo on {@code lights}, then call {@code done}. If the preview is cut short,
     * {@link #onLightsRevoked()} is called instead and {@code done} must not be called.
     */
    protected void onPreview(GlyphLights lights, Runnable done) { done.run(); }

    // ------------------------------------------------------------ helpers for subclasses

    protected final Context context() { return host.context(); }

    protected final Handler handler() { return host.handler(); }

    protected final void requestLights() { if (host != null) host.requestLights(this); }

    protected final void releaseLights() { if (host != null) host.releaseLights(this); }

    /** One line for the notification while this feature has the lights. Null to clear. */
    protected final void setStatus(String text) { if (host != null) host.setStatus(this, text); }

    protected final boolean bool(String key) {
        return Prefs.getBool(context(), this, (Setting.Toggle) Setting.find(settings(), key));
    }

    protected final int integer(String key) {
        return Prefs.getInt(context(), this, (Setting.Slider) Setting.find(settings(), key));
    }

    /** Changes a slider's stored value, e.g. a limit the feature learned by itself. */
    protected final void setInteger(String key, int value) {
        Prefs.putInt(context(), this, (Setting.Slider) Setting.find(settings(), key), value);
    }

        /** Index of the chosen option of a {@link Setting.Choice}. */
    protected final int choice(String key) {
        return Prefs.getChoice(context(), this, (Setting.Choice) Setting.find(settings(), key));
    }

    // ------------------------------------------------------------ used by the service

    final void attach(FeatureHost h) {
        host = h;
        onStart();
    }

    final void detach() {
        onStop();
        host = null;
    }
}
