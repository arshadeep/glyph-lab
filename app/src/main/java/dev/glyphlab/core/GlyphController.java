package dev.glyphlab.core;

import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.util.Log;

import com.nothing.ketchum.GlyphException;
import com.nothing.ketchum.GlyphFrame;
import com.nothing.ketchum.GlyphManager;

/**
 * The only class that talks to Nothing's GlyphManager. GlyphManager is a process-wide
 * singleton, so everything goes through here.
 */
final class GlyphController implements GlyphLights {

    interface Listener {
        void onGlyphReady();
        void onGlyphLost();
    }

    private static final String TAG = "GlyphLab";

    private final Context app;
    private final GlyphDevice device;
    private final Handler main;
    private final Listener listener;

    private GlyphManager manager;
    private boolean connecting;
    private boolean ready;
    private int[] lastSent;          // skip resending a frame the lights already show

    GlyphController(Context context, GlyphDevice device, Handler main, Listener listener) {
        this.app = context.getApplicationContext();
        this.device = device;
        this.main = main;
        this.listener = listener;
    }

    boolean isReady() { return ready; }

    /** Connects to the Glyph service; {@link Listener#onGlyphReady()} follows on success. */
    void connect() {
        if (ready || connecting) return;
        connecting = true;
        manager = GlyphManager.getInstance(app);
        manager.init(new GlyphManager.Callback() {
            @Override
            public void onServiceConnected(ComponentName name) {
                main.post(GlyphController.this::onConnected);
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                main.post(() -> {
                    Log.w(TAG, "Glyph service disconnected");
                    boolean wasReady = ready;
                    ready = false;
                    connecting = false;
                    manager = null;
                    if (wasReady) listener.onGlyphLost();
                });
            }
        });
    }

    private void onConnected() {
        connecting = false;
        if (manager == null) return;
        boolean ok = manager.register(device.sdkId);
        Log.d(TAG, "register(" + device.sdkId + ") = " + ok);
        try {
            manager.openSession();
        } catch (GlyphException e) {
            Log.e(TAG, "openSession failed. Is Glyph debug mode on, or an API key set?", e);
            release();
            return;
        }
        ready = true;
        listener.onGlyphReady();
    }

    /** Lights off and disconnect. Safe to call any time. */
    void release() {
        if (manager == null) return;
        try {
            if (ready) {
                manager.turnOff();
                manager.closeSession();
            }
        } catch (GlyphException e) {
            Log.w(TAG, "closeSession failed", e);
        }
        try {
            manager.unInit();
        } catch (RuntimeException e) {
            Log.w(TAG, "unInit failed", e);
        }
        manager = null;
        ready = false;
        connecting = false;
        lastSent = null;
        FrameBus.off(device.channels);
    }

    // ------------------------------------------------------------ GlyphLights

    @Override
    public int count() { return device.channels; }

    @Override
    public void setFrame(int[] brightness) {
        if (!ready) return;
        int[] frame = new int[device.channels];
        int n = Math.min(frame.length, brightness.length);
        for (int i = 0; i < n; i++) frame[i] = Math.max(0, Math.min(MAX, brightness[i]));
        // Every send wakes Nothing's Glyph service; quiet parts and silence repeat the same frame.
        if (java.util.Arrays.equals(frame, lastSent)) return;
        lastSent = frame;
        try {
            // Same call the SDK's toggle() makes internally, without building a GlyphFrame.
            manager.setFrameColors(frame);
        } catch (GlyphException e) {
            Log.w(TAG, "setFrameColors failed", e);
        }
        FrameBus.frame(frame);
    }

    @Override
    public void showProgress(int percent, boolean reverse) {
        if (!ready) return;
        try {
            GlyphFrame.Builder b = manager.getGlyphFrameBuilder();
            for (int i = 0; i < device.channels; i++) b.buildChannel(i);
            manager.displayProgress(b.build(), Math.max(0, Math.min(100, percent)), reverse);
        } catch (GlyphException e) {
            Log.w(TAG, "displayProgress failed", e);
        }
        lastSent = null;
        // Mirror for the app screen: lights that the bar covers.
        int[] mirror = new int[device.channels];
        int lit = Math.round(Math.max(0, Math.min(100, percent)) / 100f * device.channels);
        for (int i = 0; i < lit; i++) mirror[reverse ? device.channels - 1 - i : i] = MAX;
        FrameBus.frame(mirror);
    }

    @Override
    public void off() {
        if (ready) manager.turnOff();
        lastSent = null;
        FrameBus.off(device.channels);
    }
}
