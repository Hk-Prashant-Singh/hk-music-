package com.hk.music;

import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.audiofx.BassBoost;
import android.media.audiofx.Equalizer;
import android.media.audiofx.LoudnessEnhancer;
import android.media.audiofx.Virtualizer;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.*;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Base64;
import android.util.TypedValue;
import android.view.View;
import android.webkit.*;
import android.widget.FrameLayout;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.integration.android.IntentIntegrator;
import com.google.zxing.integration.android.IntentResult;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Method;
import java.net.NetworkInterface;
import java.util.*;

public class MainActivity extends Activity {
    private WebView webView;
    private WebView ytWebView;
    private boolean ytLoaded = false;
    private PartyServer partyServer;
    private PowerManager.WakeLock wakeLock;

    // Native Android System EQ + Bass + Loudness + 3D Virtualizer
    private Equalizer nativeEq;
    private BassBoost nativeBass;
    private LoudnessEnhancer nativeLoudness;
    private Virtualizer nativeVirtualizer;
    private boolean eqEnabled = true;

    // Live Speaker Audio Capture (MediaProjection)
    private MediaProjectionManager projectionManager;
    private MediaProjection mediaProjection;
    private AudioRecord audioRecord;
    private volatile boolean isCapturingAudio = false;
    private Thread captureThread;

    private static final int PERM_REQ_CODE = 2001;
    private static final int CAMERA_PERM_CODE = 2002;
    private static final int AUDIO_CAPTURE_PERM_CODE = 2003;
    private static final int MEDIA_PROJECTION_CODE = 2004;

    private final BroadcastReceiver ytReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String title = intent.getStringExtra("title");
            String artist = intent.getStringExtra("artist");
            if (title == null) return;
            String js = "if(window.onExternalTrack){window.onExternalTrack('" + esc(title) + "','" + esc(artist) + "');}";
            runOnUiThread(() -> webView.evaluateJavascript(js, null));
        }
    };

    private final BroadcastReceiver mediaCmdReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String cmd = intent.getStringExtra("cmd");
            if (cmd == null) return;
            String js = "";
            if (MediaPlaybackService.ACTION_PREV.equals(cmd)) js = "if(window.hkPrev)window.hkPrev();";
            else if (MediaPlaybackService.ACTION_TOGGLE.equals(cmd)) js = "if(window.hkToggle)window.hkToggle();";
            else if (MediaPlaybackService.ACTION_NEXT.equals(cmd)) js = "if(window.hkNext)window.hkNext();";
            final String finalJs = js;
            runOnUiThread(() -> webView.evaluateJavascript(finalJs, null));
        }
    };

    private String esc(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ").replace("\r", "");
    }

    private int dp(int val) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, val, getResources().getDisplayMetrics());
    }

    private void initNativeAudioEffects() {
        try {
            nativeEq = new Equalizer(0, 0);
            nativeEq.setEnabled(eqEnabled);
        } catch (Exception ignored) {}
        try {
            nativeBass = new BassBoost(0, 0);
            nativeBass.setEnabled(eqEnabled);
        } catch (Exception ignored) {}
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                nativeLoudness = new LoudnessEnhancer(0);
                nativeLoudness.setEnabled(eqEnabled);
            }
        } catch (Exception ignored) {}
        try {
            nativeVirtualizer = new Virtualizer(0, 0);
            nativeVirtualizer.setEnabled(eqEnabled);
        } catch (Exception ignored) {}
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HKMusic::AudioWakeLock");
                wakeLock.acquire();
            }
        } catch (Exception ignored) {}

        projectionManager = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        initNativeAudioEffects();
        partyServer = new PartyServer(this);
        partyServer.start(8080);

        FrameLayout root = new FrameLayout(this);

        // Main App WebView
        webView = new WebView(this) {
            @Override
            protected void onWindowVisibilityChanged(int visibility) {
                super.onWindowVisibilityChanged(View.VISIBLE);
            }
        };
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowFileAccessFromFileURLs(true);
        ws.setAllowUniversalAccessFromFileURLs(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        webView.setWebChromeClient(new WebChromeClient());
        webView.addJavascriptInterface(new AndroidBridge(), "HKBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                checkPermissionsAndScan();
            }
        });
        root.addView(webView, new FrameLayout.LayoutParams(-1, -1));

        // Direct YouTube WebView (Host Only)
        ytWebView = new WebView(this) {
            @Override
            protected void onWindowVisibilityChanged(int visibility) {
                super.onWindowVisibilityChanged(View.VISIBLE);
            }
        };
        ytWebView.setVisibility(View.GONE);
        ytWebView.setBackgroundColor(Color.BLACK);
        WebSettings yws = ytWebView.getSettings();
        yws.setJavaScriptEnabled(true);
        yws.setDomStorageEnabled(true);
        yws.setMediaPlaybackRequiresUserGesture(false);

        ytWebView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onReceivedTitle(WebView view, String title) {
                super.onReceivedTitle(view, title);
                dispatchYtInfo(view.getUrl(), title);
            }
        });

        ytWebView.setWebViewClient(new WebViewClient() {
            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                super.doUpdateVisitedHistory(view, url, isReload);
                if (url != null && (url.contains("watch?v=") || url.contains("shorts/"))) {
                    dispatchYtInfo(url, view.getTitle());
                }
            }
        });

        FrameLayout.LayoutParams ytLp = new FrameLayout.LayoutParams(-1, -1);
        ytLp.topMargin = dp(64);
        root.addView(ytWebView, ytLp);

        setContentView(root);
        webView.loadUrl("file:///android_asset/index.html");

        IntentFilter ytFilter = new IntentFilter(YouTubeListenerService.ACTION_YT_UPDATE);
        IntentFilter cmdFilter = new IntentFilter(MediaPlaybackService.ACTION_BROADCAST_CMD);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(ytReceiver, ytFilter, Context.RECEIVER_NOT_EXPORTED);
            registerReceiver(mediaCmdReceiver, cmdFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(ytReceiver, ytFilter);
            registerReceiver(mediaCmdReceiver, cmdFilter);
        }
    }

    private void dispatchYtInfo(String url, String rawTitle) {
        if (url == null || (!url.contains("watch?v=") && !url.contains("shorts/"))) return;
        String cleanTitle = (rawTitle != null) ? rawTitle.replace(" - YouTube", "").trim() : "YouTube Online";
        if (cleanTitle.isEmpty() || cleanTitle.equalsIgnoreCase("YouTube")) cleanTitle = "YouTube Online";
        String js = "if(window.onYtTrackInfo){window.onYtTrackInfo('" + esc(cleanTitle) + "','" + esc(url) + "');}";
        runOnUiThread(() -> webView.evaluateJavascript(js, null));
    }

    private void launchQrScanner() {
        try {
            IntentIntegrator integrator = new IntentIntegrator(MainActivity.this);
            integrator.setDesiredBarcodeFormats(IntentIntegrator.QR_CODE);
            integrator.setPrompt("Scan HK Music Host QR");
            integrator.setCameraId(0);
            integrator.setBeepEnabled(true);
            integrator.setBarcodeImageEnabled(false);
            integrator.setOrientationLocked(true);
            integrator.initiateScan();
        } catch (Exception e) {
            Toast.makeText(MainActivity.this, "Scanner error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private boolean checkHotspotEnabled() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                Method method = wm.getClass().getDeclaredMethod("isWifiApEnabled");
                method.setAccessible(true);
                Object res = method.invoke(wm);
                if (res instanceof Boolean && (Boolean) res) return true;
            }
        } catch (Exception ignored) {}

        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en.hasMoreElements()) {
                NetworkInterface intf = en.nextElement();
                String name = intf.getName().toLowerCase();
                if (intf.isUp() && (name.contains("ap0") || name.contains("swlan") || name.contains("rndis") || name.contains("wlan1"))) {
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    private String createOfflineQrBase64(String text) {
        try {
            QRCodeWriter writer = new QRCodeWriter();
            Map<EncodeHintType, Object> hints = new HashMap<>();
            hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.L);
            hints.put(EncodeHintType.MARGIN, 1);
            BitMatrix bitMatrix = writer.encode(text, BarcodeFormat.QR_CODE, 420, 420, hints);
            int w = bitMatrix.getWidth();
            int h = bitMatrix.getHeight();
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
            for (int x = 0; x < w; x++) {
                for (int y = 0; y < h; y++) {
                    bmp.setPixel(x, y, bitMatrix.get(x, y) ? Color.BLACK : Color.WHITE);
                }
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.PNG, 100, baos);
            return "data:image/png;base64," + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
        } catch (Exception e) {
            return "";
        }
    }

    private void startLiveAudioCapture(MediaProjection projection) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return;
        }
        stopLiveAudioCapture();
        this.mediaProjection = projection;
        try {
            // Required on Android 14/15/16 before starting capture
            projection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    stopLiveAudioCapture();
                }
            }, new Handler(Looper.getMainLooper()));

            AudioPlaybackCaptureConfiguration config = new AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build();

            int sampleRate = 44100;
            int minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            int bufSize = Math.max(minBuf, 4096);

            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build();

            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return;

            audioRecord = new AudioRecord.Builder()
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufSize)
                    .setAudioPlaybackCaptureConfig(config)
                    .build();

            audioRecord.startRecording();
            isCapturingAudio = true;

            captureThread = new Thread(() -> {
                byte[] buffer = new byte[1400];
                while (isCapturingAudio && audioRecord != null) {
                    int read = audioRecord.read(buffer, 0, buffer.length);
                    if (read > 0 && partyServer != null) {
                        partyServer.broadcastAudioPacket(buffer, read);
                    }
                }
            });
            captureThread.start();
        } catch (Exception e) {
            runOnUiThread(() -> Toast.makeText(this, "Audio capture error: " + e.getMessage(), Toast.LENGTH_SHORT).show());
        }
    }

    private void stopLiveAudioCapture() {
        isCapturingAudio = false;
        try { if (captureThread != null) captureThread.interrupt(); } catch (Exception ignored) {}
        try {
            if (audioRecord != null) {
                audioRecord.stop();
                audioRecord.release();
                audioRecord = null;
            }
        } catch (Exception ignored) {}
        try {
            if (mediaProjection != null) {
                mediaProjection.stop();
                mediaProjection = null;
            }
        } catch (Exception ignored) {}
    }

    public class AndroidBridge {
        @JavascriptInterface
        public void exitApp() {
            runOnUiThread(() -> finish());
        }

        @JavascriptInterface
        public void showToast(String msg) {
            runOnUiThread(() -> Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show());
        }

        @JavascriptInterface
        public boolean isUdpLiveSupported() {
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;
        }

        @JavascriptInterface
        public boolean isHotspotOn() {
            return checkHotspotEnabled();
        }

        @JavascriptInterface
        public void openHotspotSettings() {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent();
                    i.setClassName("com.android.settings", "com.android.settings.TetherSettings");
                    startActivity(i);
                } catch (Exception e) {
                    startActivity(new Intent(Settings.ACTION_WIRELESS_SETTINGS));
                }
            });
        }

        @JavascriptInterface
        public String generateOfflineQr(String text) {
            return createOfflineQrBase64(text);
        }

        @JavascriptInterface
        public void startLiveAudioShare() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    Toast.makeText(MainActivity.this, "Hybrid MP3 Sync Mode Active (Android 7/8/9)", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, AUDIO_CAPTURE_PERM_CODE);
                } else if (projectionManager != null) {
                    startActivityForResult(projectionManager.createScreenCaptureIntent(), MEDIA_PROJECTION_CODE);
                }
            });
        }

        @JavascriptInterface
        public void stopLiveAudioShare() {
            stopLiveAudioCapture();
        }

        @JavascriptInterface
        public void startUdpAudioReceiver(String hostIp) {
            if (partyServer != null) partyServer.startUdpAudioReceiver(hostIp);
        }

        @JavascriptInterface
        public void stopUdpAudioReceiver() {
            if (partyServer != null) partyServer.stopUdpAudioReceiver();
        }

        @JavascriptInterface
        public void setEqEnabled(boolean enabled) {
            eqEnabled = enabled;
            try { if (nativeEq != null) nativeEq.setEnabled(enabled); } catch (Exception ignored) {}
            try { if (nativeBass != null) nativeBass.setEnabled(enabled); } catch (Exception ignored) {}
            try { if (nativeLoudness != null) nativeLoudness.setEnabled(enabled); } catch (Exception ignored) {}
            try { if (nativeVirtualizer != null) nativeVirtualizer.setEnabled(enabled); } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void applyNativeEq(int bassDb, int midDb, int trebleDb, int boostPct) {
            if (!eqEnabled) return;
            try {
                if (nativeEq != null) {
                    short bands = nativeEq.getNumberOfBands();
                    short[] range = nativeEq.getBandLevelRange();
                    short minL = range[0], maxL = range[1];
                    for (short i = 0; i < bands; i++) {
                        int targetDb = (i == 0) ? bassDb : (i == bands - 1 ? trebleDb : midDb);
                        short level = (short) Math.max(minL, Math.min(maxL, targetDb * 100));
                        nativeEq.setBandLevel(i, level);
                    }
                }
                if (nativeBass != null) {
                    short strength = (short) Math.max(0, Math.min(1000, (bassDb + 12) * 42));
                    nativeBass.setStrength(strength);
                }
                if (nativeLoudness != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                    int gainMb = Math.max(0, Math.min(1500, (boostPct - 100) * 15));
                    nativeLoudness.setTargetGain(gainMb);
                }
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void applyVirtualizer(int pct) {
            if (!eqEnabled) return;
            try {
                if (nativeVirtualizer != null) {
                    short strength = (short) Math.max(0, Math.min(1000, pct * 10));
                    nativeVirtualizer.setStrength(strength);
                }
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void setYouTubeVisible(boolean visible, String url) {
            runOnUiThread(() -> {
                if (visible) {
                    ytWebView.setVisibility(View.VISIBLE);
                    if (url != null && !url.isEmpty()) {
                        if (!url.equals(ytWebView.getUrl())) ytWebView.loadUrl(url);
                        ytLoaded = true;
                    } else if (!ytLoaded) {
                        ytWebView.loadUrl("https://m.youtube.com");
                        ytLoaded = true;
                    }
                } else {
                    ytWebView.setVisibility(View.GONE);
                }
            });
        }

        @JavascriptInterface
        public void controlYouTube(String cmd) {
            runOnUiThread(() -> {
                if ("toggle".equals(cmd)) {
                    ytWebView.evaluateJavascript("(function(){var v=document.querySelector('video');if(v){if(v.paused)v.play();else v.pause();}})();", null);
                } else if ("pause".equals(cmd)) {
                    ytWebView.evaluateJavascript("(function(){var v=document.querySelector('video');if(v&&!v.paused)v.pause();})();", null);
                } else if ("play".equals(cmd)) {
                    ytWebView.evaluateJavascript("(function(){var v=document.querySelector('video');if(v&&v.paused)v.play();})();", null);
                }
            });
        }

        @JavascriptInterface
        public void setMyName(String name) { if (partyServer != null) partyServer.setMyName(name); }

        @JavascriptInterface
        public void setPartyRole(String role) { if (partyServer != null) partyServer.setMyRole(role); }

        @JavascriptInterface
        public void setHostActive(boolean active) { if (partyServer != null) partyServer.setHostActive(active); }

        @JavascriptInterface
        public void kickClient(String ip) { if (partyServer != null) partyServer.kickClient(ip); }

        @JavascriptInterface
        public String getDiscoveredHosts() { return partyServer != null ? partyServer.getDiscoveredHostsJson() : "[]"; }

        @JavascriptInterface
        public String getAdminDeviceList() { return partyServer != null ? partyServer.getAdminDeviceListJson() : "[]"; }

        @JavascriptInterface
        public void scanHostQr() {
            runOnUiThread(() -> {
                if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_PERM_CODE);
                } else {
                    launchQrScanner();
                }
            });
        }

        @JavascriptInterface
        public void updateNotification(String title, String artist, boolean playing) {
            Intent i = new Intent(MainActivity.this, MediaPlaybackService.class);
            i.setAction(MediaPlaybackService.ACTION_UPDATE);
            i.putExtra("title", title);
            i.putExtra("artist", artist);
            i.putExtra("playing", playing);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i);
            else startService(i);
        }

        @JavascriptInterface
        public void syncHostState(String contentUri, String mime, String stateJson) {
            if (partyServer != null) partyServer.updateState(contentUri, mime, stateJson);
        }

        @JavascriptInterface
        public String getHostIp() { return partyServer != null ? partyServer.getLocalIp() : "192.168.43.1"; }

        @JavascriptInterface
        public int getConnectedCount() { return partyServer != null ? partyServer.getActiveClientCount() : 0; }

        @JavascriptInterface
        public void openNotificationAccess() { startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); }

        @JavascriptInterface
        public void rescanAudio() { runOnUiThread(() -> checkPermissionsAndScan()); }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == MEDIA_PROJECTION_CODE) {
            if (resultCode == RESULT_OK && data != null && projectionManager != null) {
                Intent svc = new Intent(this, MediaPlaybackService.class);
                svc.setAction(MediaPlaybackService.ACTION_UPDATE);
                svc.putExtra("title", "HK Music Live Host");
                svc.putExtra("artist", "Broadcasting Live Speaker Audio...");
                svc.putExtra("playing", true);
                svc.putExtra("projection", true);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc);
                else startService(svc);

                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    try {
                        MediaProjection proj = projectionManager.getMediaProjection(resultCode, data);
                        if (proj != null) {
                            startLiveAudioCapture(proj);
                            Toast.makeText(this, "✅ Live Speaker Audio ON!", Toast.LENGTH_SHORT).show();
                        }
                    } catch (Exception e) {
                        Toast.makeText(this, "❌ Audio Capture Failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                    }
                }, 300);
            } else {
                Toast.makeText(this, "Live Audio Share permission denied", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        IntentResult result = IntentIntegrator.parseActivityResult(requestCode, resultCode, data);
        if (result != null && result.getContents() != null) {
            String qr = esc(result.getContents());
            runOnUiThread(() -> webView.evaluateJavascript("if(window.onQrScanned){window.onQrScanned('" + qr + "');}", null));
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private void checkPermissionsAndScan() {
        ArrayList<String> needed = new ArrayList<>();
        String audioPerm = (Build.VERSION.SDK_INT >= 33) ? Manifest.permission.READ_MEDIA_AUDIO : Manifest.permission.READ_EXTERNAL_STORAGE;
        if (checkSelfPermission(audioPerm) != PackageManager.PERMISSION_GRANTED) needed.add(audioPerm);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!needed.isEmpty()) requestPermissions(needed.toArray(new String[0]), PERM_REQ_CODE);
        else scanAllAudio();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERM_REQ_CODE) scanAllAudio();
        else if (requestCode == CAMERA_PERM_CODE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) launchQrScanner();
            else Toast.makeText(this, "QR Scan ke liye Camera permission zaroori hai", Toast.LENGTH_SHORT).show();
        } else if (requestCode == AUDIO_CAPTURE_PERM_CODE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED && projectionManager != null) {
                startActivityForResult(projectionManager.createScreenCaptureIntent(), MEDIA_PROJECTION_CODE);
            }
        }
    }

    private void scanAllAudio() {
        JSONArray arr = new JSONArray();
        Uri uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        String[] proj = {
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.MIME_TYPE,
                MediaStore.Audio.Media.ALBUM_ID
        };
        Cursor cursor = getContentResolver().query(uri, proj, MediaStore.Audio.Media.IS_MUSIC + "!= 0", null, MediaStore.Audio.Media.TITLE + " ASC");
        if (cursor != null) {
            while (cursor.moveToNext()) {
                try {
                    long id = cursor.getLong(0);
                    String title = cursor.getString(1);
                    String artist = cursor.getString(2);
                    String path = cursor.getString(3);
                    String mime = cursor.getString(4);
                    long albumId = cursor.getLong(5);

                    Uri contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);
                    Uri artUri = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), albumId);

                    String folder = "Internal Storage";
                    if (path != null) {
                        File f = new File(path);
                        if (f.getParentFile() != null) folder = f.getParentFile().getName();
                    }
                    JSONObject obj = new JSONObject();
                    obj.put("title", title != null ? title : "Audio " + id);
                    obj.put("artist", (artist != null && !artist.equals("<unknown>")) ? artist : "Local Audio");
                    obj.put("folder", folder);
                    obj.put("uri", contentUri.toString());
                    obj.put("mime", mime != null ? mime : "audio/mpeg");
                    obj.put("art", artUri.toString());
                    arr.put(obj);
                } catch (Exception ignored) {}
            }
            cursor.close();
        }
        final String js = "if(window.loadDeviceTracks){window.loadDeviceTracks(" + arr.toString() + ");}";
        runOnUiThread(() -> webView.evaluateJavascript(js, null));
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopLiveAudioCapture();
        if (partyServer != null) partyServer.stop();
        try { if (nativeEq != null) nativeEq.release(); } catch (Exception ignored) {}
        try { if (nativeBass != null) nativeBass.release(); } catch (Exception ignored) {}
        try { if (nativeLoudness != null) nativeLoudness.release(); } catch (Exception ignored) {}
        try { if (nativeVirtualizer != null) nativeVirtualizer.release(); } catch (Exception ignored) {}
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) {}
        try { unregisterReceiver(ytReceiver); } catch (Exception ignored) {}
        try { unregisterReceiver(mediaCmdReceiver); } catch (Exception ignored) {}
    }

    @Override
    public void onBackPressed() {
        if (ytWebView.getVisibility() == View.VISIBLE && ytWebView.canGoBack()) {
            ytWebView.goBack();
        } else {
            webView.evaluateJavascript("if(window.handleBackPress){window.handleBackPress();}", null);
        }
    }
}
