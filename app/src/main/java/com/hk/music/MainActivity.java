package com.hk.music;

import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.View;
import android.webkit.*;
import android.widget.FrameLayout;
import android.widget.Toast;
import com.google.zxing.integration.android.IntentIntegrator;
import com.google.zxing.integration.android.IntentResult;
import java.io.File;
import java.util.*;
import org.json.*;

public class MainActivity extends Activity {
    private WebView webView;
    private WebView ytWebView;
    private boolean ytLoaded = false;
    private PartyServer partyServer;
    private PowerManager.WakeLock wakeLock;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private static final int PERM_REQ_CODE = 2001;
    private static final int CAMERA_PERM_CODE = 2002;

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

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Keep CPU awake for Lock-Screen YouTube & Local Background Playback
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HKMusic::AudioWakeLock");
                wakeLock.acquire();
            }
        } catch (Exception ignored) {}

        partyServer = new PartyServer(this);
        partyServer.start(8080);

        FrameLayout root = new FrameLayout(this);

        // Main HK Music WebView (Background-safe)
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

        // Direct YouTube WebView (Lock-Screen Background Play Enabled)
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
                    // Re-fetch title after SPA renders video title
                    mainHandler.postDelayed(() -> {
                        ytWebView.evaluateJavascript("document.title", val -> {
                            String clean = val != null ? val.replaceAll("^\"|\"$", "") : "";
                            dispatchYtInfo(url, clean);
                        });
                    }, 1500);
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
            integrator.setPrompt("Scan HK Music Host QR Code");
            integrator.setBeepEnabled(true);
            integrator.setOrientationLocked(false);
            integrator.initiateScan();
        } catch (Exception e) {
            Toast.makeText(MainActivity.this, "Scanner error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    public class AndroidBridge {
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
        public void setMyName(String name) {
            if (partyServer != null) partyServer.setMyName(name);
        }

        @JavascriptInterface
        public void setPartyRole(String role) {
            if (partyServer != null) partyServer.setMyRole(role);
        }

        @JavascriptInterface
        public void setHostActive(boolean active) {
            if (partyServer != null) partyServer.setHostActive(active);
        }

        @JavascriptInterface
        public String getDiscoveredHosts() {
            return partyServer != null ? partyServer.getDiscoveredHostsJson() : "[]";
        }

        @JavascriptInterface
        public String getAdminDeviceList() {
            return partyServer != null ? partyServer.getAdminDeviceListJson() : "[]";
        }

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
        public String getHostIp() {
            return partyServer != null ? partyServer.getLocalIp() : "192.168.43.1";
        }

        @JavascriptInterface
        public int getConnectedCount() {
            return partyServer != null ? partyServer.getActiveClientCount() : 0;
        }

        @JavascriptInterface
        public void openNotificationAccess() {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        }

        @JavascriptInterface
        public void rescanAudio() {
            runOnUiThread(() -> checkPermissionsAndScan());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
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
        if (requestCode == PERM_REQ_CODE) {
            scanAllAudio();
        } else if (requestCode == CAMERA_PERM_CODE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                launchQrScanner();
            } else {
                Toast.makeText(this, "QR Scan ke liye Camera permission zaroori hai", Toast.LENGTH_SHORT).show();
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
                MediaStore.Audio.Media.MIME_TYPE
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
                    Uri contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);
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
        if (partyServer != null) partyServer.stop();
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) {}
        try { unregisterReceiver(ytReceiver); } catch (Exception ignored) {}
        try { unregisterReceiver(mediaCmdReceiver); } catch (Exception ignored) {}
    }

    @Override
    public void onBackPressed() {
        if (ytWebView.getVisibility() == View.VISIBLE && ytWebView.canGoBack()) {
            ytWebView.goBack();
        } else if (ytWebView.getVisibility() == View.VISIBLE) {
            ytWebView.setVisibility(View.GONE);
            webView.evaluateJavascript("if(window.goToPage)window.goToPage(0);", null);
        } else if (webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }
}
