package com.hk.music;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;

public class MediaPlaybackService extends Service {
    public static final String CHANNEL_ID = "hk_music_pro_media_channel";
    public static final int NOTIF_ID = 1001;

    public static final String ACTION_UPDATE = "com.hk.music.ACTION_UPDATE";
    public static final String ACTION_PREV = "com.hk.music.ACTION_PREV";
    public static final String ACTION_TOGGLE = "com.hk.music.ACTION_TOGGLE";
    public static final String ACTION_NEXT = "com.hk.music.ACTION_NEXT";
    public static final String ACTION_STOP = "com.hk.music.ACTION_STOP";
    public static final String ACTION_BROADCAST_CMD = "com.hk.music.ACTION_BROADCAST_CMD";

    private MediaSession mediaSession;
    private Bitmap normalArtwork;
    private Bitmap hostArtwork;

    private String currentTitle = "HK Music Pro";
    private String currentArtist = "Ready to Play";
    private boolean isPlaying = false;
    private boolean isProjectionActive = false;

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        normalArtwork = createStylishArtwork(false);
        hostArtwork = createStylishArtwork(true);
        initMediaSession();
    }

    private void initMediaSession() {
        try {
            mediaSession = new MediaSession(this, "HKMusicProSession");
            mediaSession.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
            mediaSession.setCallback(new MediaSession.Callback() {
                @Override
                public void onPlay() {
                    sendCmd(ACTION_TOGGLE);
                }

                @Override
                public void onPause() {
                    sendCmd(ACTION_TOGGLE);
                }

                @Override
                public void onSkipToNext() {
                    sendCmd(ACTION_NEXT);
                }

                @Override
                public void onSkipToPrevious() {
                    sendCmd(ACTION_PREV);
                }

                @Override
                public void onStop() {
                    stopServiceCleanly();
                }
            });
            mediaSession.setActive(true);
        } catch (Exception ignored) {}
    }

    private void sendCmd(String action) {
        Intent cmdIntent = new Intent(ACTION_BROADCAST_CMD);
        cmdIntent.setPackage(getPackageName());
        cmdIntent.putExtra("cmd", action);
        sendBroadcast(cmdIntent);
    }

    private void stopServiceCleanly() {
        isPlaying = false;
        isProjectionActive = false;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Exception ignored) {}
        stopSelf();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null) {
            String action = intent.getAction();
            if (ACTION_STOP.equals(action)) {
                if (isPlaying) {
                    sendCmd(ACTION_TOGGLE);
                }
                stopServiceCleanly();
                return START_NOT_STICKY;
            } else if (ACTION_UPDATE.equals(action)) {
                String t = intent.getStringExtra("title");
                String a = intent.getStringExtra("artist");
                if (t != null && !t.trim().isEmpty()) currentTitle = t.trim();
                if (a != null && !a.trim().isEmpty()) currentArtist = a.trim();
                isPlaying = intent.getBooleanExtra("playing", false);
                if (intent.hasExtra("projection")) {
                    isProjectionActive = intent.getBooleanExtra("projection", false);
                }
            } else if (ACTION_PREV.equals(action) || ACTION_TOGGLE.equals(action) || ACTION_NEXT.equals(action)) {
                sendCmd(action);
            }
        }

        updateMediaSessionState();
        Notification notification = buildNotification();
        startForegroundWithType(notification);
        return START_STICKY;
    }

    private void updateMediaSessionState() {
        if (mediaSession == null) return;
        try {
            Bitmap activeArt = isProjectionActive ? hostArtwork : normalArtwork;
            MediaMetadata.Builder meta = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, currentTitle)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, currentArtist)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, isProjectionActive ? "HK Live Party Host" : "HK Music Pro")
                    .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, activeArt);
            mediaSession.setMetadata(meta.build());

            long actions = PlaybackState.ACTION_PLAY
                    | PlaybackState.ACTION_PAUSE
                    | PlaybackState.ACTION_PLAY_PAUSE
                    | PlaybackState.ACTION_SKIP_TO_NEXT
                    | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                    | PlaybackState.ACTION_STOP;

            int state = isPlaying ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
            PlaybackState playbackState = new PlaybackState.Builder()
                    .setActions(actions)
                    .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, isPlaying ? 1.0f : 0.0f)
                    .build();
            mediaSession.setPlaybackState(playbackState);
        } catch (Exception ignored) {}
    }

    // Dynamic Cyberpunk Vinyl + Neon Equalizer Artwork
    private Bitmap createStylishArtwork(boolean hostMode) {
        int size = 512;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);

        int primaryColor = hostMode ? Color.parseColor("#B388FF") : Color.parseColor("#FF3B5C");
        int secondaryColor = hostMode ? Color.parseColor("#00E676") : Color.parseColor("#00E5FF");
        int glowColor = hostMode ? Color.parseColor("#5500E676") : Color.parseColor("#55FF3B5C");

        // 1. Deep Dark Gradient Background
        Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgPaint.setShader(new LinearGradient(0, 0, size, size,
                Color.parseColor("#0B0E16"), Color.parseColor("#1A1326"), Shader.TileMode.CLAMP));
        c.drawRect(0, 0, size, size, bgPaint);

        // 2. Soft Neon Radial Glow
        Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        glowPaint.setShader(new RadialGradient(size / 2f, size / 2f, size * 0.46f,
                glowColor, Color.TRANSPARENT, Shader.TileMode.CLAMP));
        c.drawCircle(size / 2f, size / 2f, size * 0.46f, glowPaint);

        // 3. Outer Neon Ring
        Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(14f);
        ringPaint.setShader(new LinearGradient(60, 60, size - 60, size - 60,
                secondaryColor, primaryColor, Shader.TileMode.CLAMP));
        c.drawCircle(size / 2f, size / 2f, 188f, ringPaint);

        // 4. Inner Vinyl Disc + Subtle Groove Ring
        Paint discPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        discPaint.setColor(Color.parseColor("#121621"));
        c.drawCircle(size / 2f, size / 2f, 170f, discPaint);

        Paint groovePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        groovePaint.setStyle(Paint.Style.STROKE);
        groovePaint.setStrokeWidth(3f);
        groovePaint.setColor(Color.parseColor("#2A3245"));
        c.drawCircle(size / 2f, size / 2f, 148f, groovePaint);

        // 5. Stylish Neon Equalizer Bars
        Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        barPaint.setShader(new LinearGradient(0, 155, 0, 305,
                secondaryColor, primaryColor, Shader.TileMode.CLAMP));
        float[] heights = hostMode
                ? new float[]{75f, 130f, 165f, 115f, 150f, 85f}
                : new float[]{55f, 110f, 155f, 95f, 135f, 65f};
        float barW = 22f;
        float gap = 16f;
        float startX = (size - (heights.length * barW + (heights.length - 1) * gap)) / 2f;
        float baseY = 300f;
        for (int i = 0; i < heights.length; i++) {
            float left = startX + i * (barW + gap);
            RectF rect = new RectF(left, baseY - heights[i], left + barW, baseY);
            c.drawRoundRect(rect, 11f, 11f, barPaint);
        }

        // 6. Badge Text ("HK PRO" or "HK HOST")
        Paint txtPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        txtPaint.setColor(Color.WHITE);
        txtPaint.setTextSize(34f);
        txtPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        txtPaint.setTextAlign(Paint.Align.CENTER);
        txtPaint.setLetterSpacing(0.18f);
        c.drawText(hostMode ? "HK HOST" : "HK PRO", size / 2f, 360f, txtPaint);

        return bmp;
    }

    private void startForegroundWithType(Notification notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
            if (isProjectionActive) {
                type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
            }
            try {
                startForeground(NOTIF_ID, notification, type);
            } catch (Exception e) {
                try {
                    startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                } catch (Exception ignored) {
                    startForeground(NOTIF_ID, notification);
                }
            }
        } else {
            startForeground(NOTIF_ID, notification);
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "HK Music Pro Player",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("Pro media playback and live speaker share controls");
            channel.setShowBadge(false);
            channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    private PendingIntent makeActionPendingIntent(String action, int reqCode) {
        Intent i = new Intent(this, MediaPlaybackService.class);
        i.setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getService(this, reqCode, i, flags);
    }

    private Notification buildNotification() {
        Intent openApp = new Intent(this, MainActivity.class);
        openApp.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0, openApp, piFlags);

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, CHANNEL_ID);
            builder.setColorized(true);
        } else {
            builder = new Notification.Builder(this);
        }

        Notification.MediaStyle mediaStyle = new Notification.MediaStyle()
                .setShowActionsInCompactView(0, 1, 2);
        if (mediaSession != null) {
            mediaStyle.setMediaSession(mediaSession.getSessionToken());
        }

        Bitmap activeArt = isProjectionActive ? hostArtwork : normalArtwork;

        builder.setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
                .setLargeIcon(activeArt)
                .setContentTitle(currentTitle)
                .setContentText(currentArtist)
                .setSubText(isProjectionActive ? "Live Party Host" : "HK Music Pro")
                .setContentIntent(contentIntent)
                .setOngoing(isPlaying || isProjectionActive)
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setColor(Color.parseColor("#161922"))
                .setStyle(mediaStyle)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_media_previous, "Previous",
                        makeActionPendingIntent(ACTION_PREV, 1)).build())
                .addAction(new Notification.Action.Builder(
                        isPlaying ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        isPlaying ? "Pause" : "Play",
                        makeActionPendingIntent(ACTION_TOGGLE, 2)).build())
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_media_next, "Next",
                        makeActionPendingIntent(ACTION_NEXT, 3)).build())
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_close_clear_cancel, "Close",
                        makeActionPendingIntent(ACTION_STOP, 4)).build());

        return builder.build();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (!isPlaying && !isProjectionActive) {
            stopServiceCleanly();
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        try {
            if (mediaSession != null) {
                mediaSession.setActive(false);
                mediaSession.release();
            }
        } catch (Exception ignored) {}
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
