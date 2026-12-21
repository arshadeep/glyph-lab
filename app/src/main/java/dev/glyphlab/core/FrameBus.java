package dev.glyphlab.core;

import android.os.Handler;
import android.os.Looper;

import java.util.Arrays;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Lets the app's screen mirror what the real Glyph lights show, and the current status line.
 * Everything is delivered on the main thread.
 */
public final class FrameBus {

    public interface Listener {
        void onFrame(int[] brightness);

        void onStatus(String status);
    }

    private static final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static int[] lastFrame = new int[0];
    private static String lastStatus = null;

    private FrameBus() {}

    public static void add(Listener l) {
        listeners.add(l);
        l.onFrame(lastFrame.clone());
        l.onStatus(lastStatus);
    }

    public static void remove(Listener l) { listeners.remove(l); }

    static void frame(int[] brightness) {
        int[] copy = brightness.clone();
        if (listeners.isEmpty()) {          // app closed: nothing to redraw, just remember it
            lastFrame = copy;
            return;
        }
        main.post(() -> {
            lastFrame = copy;
            for (Listener l : listeners) l.onFrame(copy);
        });
    }

    static void off(int count) {
        int[] zero = new int[count];
        Arrays.fill(zero, 0);
        frame(zero);
    }

    static void status(String s) {
        main.post(() -> {
            lastStatus = s;
            for (Listener l : listeners) l.onStatus(s);
        });
    }
}
