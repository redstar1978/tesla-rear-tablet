package fond.app;

import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/** Entfernt alle Benachrichtigungen auf dem Tablet, sobald sie erscheinen. */
public class NotificationBlocker extends NotificationListenerService {
    @Override public void onListenerConnected() { try { cancelAllNotifications(); } catch (Exception e) { } }
    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        try { if (sbn.isClearable()) cancelNotification(sbn.getKey()); else snoozeNotification(sbn.getKey(), 365L * 24 * 3600 * 1000); }
        catch (Exception e) { }
    }
}
