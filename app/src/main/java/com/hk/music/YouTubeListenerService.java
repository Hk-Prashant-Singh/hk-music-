package com.hk.music;

import android.app.Notification;
import android.content.Intent;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

public class YouTubeListenerService extends NotificationListenerService {
    public static final String ACTION_YT_UPDATE = "com.hk.music.YT_UPDATE";

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        String pkg = sbn.getPackageName();
        if (pkg == null) return;

        if (pkg.contains("youtube") || pkg.contains("spotify") || pkg.contains("music")) {
            Notification notif = sbn.getNotification();
            if (notif == null || notif.extras == null) return;

            Bundle extras = notif.extras;
            CharSequence title = extras.getCharSequence(Notification.EXTRA_TITLE);
            CharSequence text = extras.getCharSequence(Notification.EXTRA_TEXT);

            if (title != null) {
                Intent i = new Intent(ACTION_YT_UPDATE);
                i.putExtra("title", title.toString());
                i.putExtra("artist", text != null ? text.toString() : "YouTube Live");
                sendBroadcast(i);
            }
        }
    }
}
