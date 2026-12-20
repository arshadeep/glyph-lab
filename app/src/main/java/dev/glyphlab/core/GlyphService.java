package dev.glyphlab.core;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import dev.glyphlab.R;
import dev.glyphlab.ui.MainActivity;

/**
 * Runs the enabled features in the background and hands the Glyph lights to one of them
 * at a time: a running preview first, then the highest-priority feature that asked.
 */
public class GlyphService extends Service implements FeatureHost, GlyphController.Listener {

    private static final String TAG = "GlyphLab";
    private static final String CHANNEL_ID = "glyphlab";
    private static final int NOTIF_ID = 1;

    private static final String ACTION_SYNC = "dev.glyphlab.SYNC";
    private static final String ACTION_SETTINGS = "dev.glyphlab.SETTINGS";
    private static final String ACTION_PREVIEW = "dev.glyphlab.PREVIEW";
    private static final String EXTRA_FEATURE = "feature";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, GlyphFeature> running = new LinkedHashMap<>();
    private final Set<GlyphFeature> wanting = new LinkedHashSet<>();
    private final Map<GlyphFeature, String> status = new HashMap<>();

    private GlyphController controller;
    private GlyphDevice device;

    private GlyphFeature owner;          // who has the lights right now
    private Lease lease;                 // the handle the owner draws with
    private GlyphFeature previewing;     // feature whose preview should run / is running
    private boolean ownerIsPreview;
    private boolean destroying;

    // ------------------------------------------------------------ starting the service

    /** Starts the service if any feature is on, and tells it to pick up on/off changes. */
    public static void sync(Context c) {
        if (Prefs.anyEnabled(c)) send(c, ACTION_SYNC, null);
        else c.stopService(new Intent(c, GlyphService.class));
    }

    public static void settingsChanged(Context c, GlyphFeature f) {
        if (Prefs.isEnabled(c, f)) send(c, ACTION_SETTINGS, f.id());
    }

    public static void preview(Context c, GlyphFeature f) {
        send(c, ACTION_PREVIEW, f.id());
    }

    private static void send(Context c, String action, String featureId) {
        Intent i = new Intent(c, GlyphService.class).setAction(action);
        if (featureId != null) i.putExtra(EXTRA_FEATURE, featureId);
        c.startForegroundService(i);
    }

    // ------------------------------------------------------------ lifecycle

    @Override
    public void onCreate() {
        super.onCreate();
        device = GlyphDevice.detect();
        controller = new GlyphController(this, device, main, this);
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL_ID, getString(R.string.channel_name),
                        NotificationManager.IMPORTANCE_MIN));
        goForeground();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        syncFeatures();
        String action = intent != null ? intent.getAction() : null;
        String id = intent != null ? intent.getStringExtra(EXTRA_FEATURE) : null;
        GlyphFeature f = id != null ? running.get(id) : null;

        if (ACTION_SETTINGS.equals(action) && f != null) {
            f.onSettingsChanged();
        } else if (ACTION_PREVIEW.equals(action) && f != null && f.hasPreview()) {
            previewing = f;
            arbitrate();
        }

        if (running.isEmpty()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        destroying = true;
        main.removeCallbacksAndMessages(null);
        for (GlyphFeature f : running.values().toArray(new GlyphFeature[0])) stopFeature(f);
        controller.release();
        FrameBus.status(null);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    /** Starts features the user turned on and stops the ones turned off. */
    private void syncFeatures() {
        for (GlyphFeature f : FeatureRegistry.all()) {
            boolean on = Prefs.isEnabled(this, f);
            if (on && !running.containsKey(f.id())) {
                Log.d(TAG, "start " + f.id());
                running.put(f.id(), f);
                f.attach(this);
            } else if (!on && running.containsKey(f.id())) {
                Log.d(TAG, "stop " + f.id());
                stopFeature(f);
            }
        }
        goForeground();   // service type may change (microphone)
    }

    private void stopFeature(GlyphFeature f) {
        if (previewing == f) previewing = null;
        wanting.remove(f);
        if (owner == f) revoke();
        f.detach();
        running.remove(f.id());
        status.remove(f);
        arbitrate();
    }

    // ------------------------------------------------------------ FeatureHost

    @Override public Context context() { return this; }

    @Override public Handler handler() { return main; }

    @Override
    public void requestLights(GlyphFeature f) {
        if (wanting.add(f)) arbitrate();
    }

    @Override
    public void releaseLights(GlyphFeature f) {
        if (wanting.remove(f)) arbitrate();
    }

    @Override
    public void setStatus(GlyphFeature f, String text) {
        if (text == null) status.remove(f);
        else status.put(f, text);
        updateNotification();
    }

    // ------------------------------------------------------------ who gets the lights

    private void arbitrate() {
        if (destroying) return;
        GlyphFeature desired = previewing;
        if (desired == null) {
            for (GlyphFeature f : wanting) {
                if (desired == null || f.priority() > desired.priority()) desired = f;
            }
        }
        boolean asPreview = desired != null && desired == previewing;

        if (desired == null) {
            if (owner != null) revoke();
            controller.release();
            updateNotification();
            return;
        }
        if (!controller.isReady()) {
            controller.connect();          // onGlyphReady() calls arbitrate() again
            return;
        }
        if (owner == desired && ownerIsPreview == asPreview) return;

        if (owner != null) revoke();
        owner = desired;
        ownerIsPreview = asPreview;
        lease = new Lease(controller);
        Log.d(TAG, "lights -> " + owner.id() + (asPreview ? " (preview)" : ""));
        if (asPreview) {
            final Lease myLease = lease;
            owner.onPreview(lease, () -> main.post(() -> {
                if (lease != myLease) return;        // already cut short
                previewing = null;
                revoke();
                arbitrate();
            }));
        } else {
            owner.onLightsGranted(lease);
        }
        updateNotification();
    }

    private void revoke() {
        if (owner == null) return;
        lease.valid = false;
        GlyphFeature old = owner;
        owner = null;
        lease = null;
        old.onLightsRevoked();
        controller.off();
    }

    @Override
    public void onGlyphReady() {
        arbitrate();
    }

    @Override
    public void onGlyphLost() {
        if (owner != null) revoke();
        // Try again shortly if someone still wants the lights.
        main.postDelayed(this::arbitrate, 2000);
    }

    // ------------------------------------------------------------ notification

    private void goForeground() {
        int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
        boolean wantsMic = false;
        for (GlyphFeature f : running.values()) wantsMic |= f.usesMicrophone();
        if (wantsMic && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) {
            type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        }
        try {
            startForeground(NOTIF_ID, buildNotification(), type);
        } catch (RuntimeException e) {
            // Android won't start a microphone service from the background (e.g. after boot).
            // Run without it; the user opening the app once upgrades it.
            Log.w(TAG, "foreground with type " + type + " refused, retrying without microphone", e);
            startForeground(NOTIF_ID, buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        }
    }

    private Notification buildNotification() {
        String text = owner != null ? status.get(owner) : null;
        if (text == null && !status.isEmpty()) text = status.values().iterator().next();
        if (text == null) text = getString(R.string.notif_ready);

        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_glyph)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }

    private void updateNotification() {
        getSystemService(NotificationManager.class).notify(NOTIF_ID, buildNotification());
        FrameBus.status(owner != null ? status.get(owner) : null);
    }

    // ------------------------------------------------------------ guarded lights

    /** Stops a feature from drawing once its turn is over. */
    private static final class Lease implements GlyphLights {
        private final GlyphLights target;
        boolean valid = true;

        Lease(GlyphLights target) { this.target = target; }

        @Override public int count() { return target.count(); }

        @Override public void setFrame(int[] b) { if (valid) target.setFrame(b); }

        @Override public void showProgress(int p, boolean r) { if (valid) target.showProgress(p, r); }

        @Override public void off() { if (valid) target.off(); }
    }
}
