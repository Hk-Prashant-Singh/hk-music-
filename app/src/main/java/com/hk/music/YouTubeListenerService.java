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
        Notification notif = sbn.getNotification();
        if (notif == null || notif.extras == null) return;

        Bundle extras = notif.extras;
        String pkg = sbn.getPackageName() != null ? sbn.getPackageName().toLowerCase() : "";
        boolean isMedia = extras.containsKey(Notification.EXTRA_MEDIA_SESSION)
                || pkg.contains("youtube") || pkg.contains("vanced") || pkg.contains("spotify") || pkg.contains("music");

        if (isMedia && !pkg.equals("com.hk.music")) {
            CharSequence title = extras.getCharSequence(Notification.EXTRA_TITLE);
            CharSequence text = extras.getCharSequence(Notification.EXTRA_TEXT);
            if (title != null) {
                Intent i = new Intent(ACTION_YT_UPDATE);
                i.putExtra("title", title.toString());
                i.putExtra("artist", text != null ? text.toString() : "External Player");
                sendBroadcast(i);
            }
        }
    }
}
