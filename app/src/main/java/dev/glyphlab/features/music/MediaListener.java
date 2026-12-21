package dev.glyphlab.features.music;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.service.notification.NotificationListenerService;

/**
 * Does nothing itself. Android only lets an app see which app is playing what (media sessions)
 * if the user gives it notification access, and that access is granted to a service like this.
 * It never reads notifications.
 */
public class MediaListener extends NotificationListenerService {

    public static ComponentName component(Context c) {
        return new ComponentName(c, MediaListener.class);
    }

    public static boolean hasAccess(Context c) {
        return c.getSystemService(NotificationManager.class)
                .isNotificationListenerAccessGranted(component(c));
    }
}
