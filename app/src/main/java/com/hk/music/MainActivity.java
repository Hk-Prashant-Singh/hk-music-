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
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.webkit.*;
import android.widget.Button;
import android.widget.FrameLayout;
import java.io.File;
import java.net.*;
import java.util.*;
import org.json.*;

public class MainActivity extends Activity {
    private WebView webView;
    private WebView ytWebView;
    private FrameLayout ytContainer;
    private PartyServer partyServer;
    private static final int PERM_REQ_CODE = 2001;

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
        return s == null ? "" : s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ");
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        partyServer = new PartyServer();
        partyServer.start(8080);

        FrameLayout root = new FrameLayout(this);

        // Main HK Music WebView
        webView = new WebView(this);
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

        // Normal Browser-Type YouTube Container (No Error 153)
        ytContainer = new FrameLayout(this);
        ytContainer.setVisibility(View.GONE);
        ytContainer.setBackgroundColor(Color.BLACK);

        ytWebView = new WebView(this);
        WebSettings yws = ytWebView.getSettings();
        yws.setJavaScriptEnabled(true);
        yws.setDomStorageEnabled(true);
        yws.setMediaPlaybackRequiresUserGesture(false);
        ytWebView.setWebChromeClient(new WebChromeClient());
        ytWebView.setWebViewClient(new WebViewClient() {
            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                super.doUpdateVisitedHistory(view, url, isReload);
                if (url != null && (url.contains("watch?v=") || url.contains("shorts/"))) {
                    String js = "if(window.onYtBrowserUrl){window.onYtBrowserUrl('" + esc(url) + "');}";
                    runOnUiThread(() -> webView.evaluateJavascript(js, null));
                }
            }
        });
        ytContainer.addView(ytWebView, new FrameLayout.LayoutParams(-1, -1));

        Button closeYtBtn = new Button(this);
        closeYtBtn.setText("✕ Back to HK Music");
        closeYtBtn.setTextColor(Color.WHITE);
        closeYtBtn.setBackgroundColor(Color.parseColor("#CCFF2A5F"));
        FrameLayout.LayoutParams btnLp = new FrameLayout.LayoutParams(-2, -2);
        btnLp.gravity = Gravity.BOTTOM | Gravity.END;
        btnLp.setMargins(0, 0, 32, 48);
        closeYtBtn.setOnClickListener(v -> ytContainer.setVisibility(View.GONE));
        ytContainer.addView(closeYtBtn, btnLp);

        root.addView(ytContainer, new FrameLayout.LayoutParams(-1, -1));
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

    public class AndroidBridge {
        @JavascriptInterface
        public void openYouTubeBrowser(String url) {
            runOnUiThread(() -> {
                String target = (url != null && !url.isEmpty()) ? url : "https://m.youtube.com";
                ytContainer.setVisibility(View.VISIBLE);
                if (!target.equals(ytWebView.getUrl())) {
                    ytWebView.loadUrl(target);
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
        public void syncHostState(String filePath, String stateJson) {
            if (partyServer != null) partyServer.updateState(filePath, stateJson);
        }

        @JavascriptInterface
        public String getHostIp() {
            try {
                Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
                while (en.hasMoreElements()) {
                    NetworkInterface intf = en.nextElement();
                    if (!intf.isUp() || intf.isLoopback()) continue;
                    Enumeration<InetAddress> addrs = intf.getInetAddresses();
                    while (addrs.hasMoreElements()) {
                        InetAddress addr = addrs.nextElement();
                        if (addr instanceof Inet4Address) {
                            String ip = addr.getHostAddress();
                            if (ip != null && (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172."))) return ip;
                        }
                    }
                }
            } catch (Exception ignored) {}
            return "192.168.43.1";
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
    }

    private void scanAllAudio() {
        JSONArray arr = new JSONArray();
        Uri uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        String[] proj = { MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.DATA };
        Cursor cursor = getContentResolver().query(uri, proj, MediaStore.Audio.Media.IS_MUSIC + "!= 0", null, MediaStore.Audio.Media.TITLE + " ASC");
        if (cursor != null) {
            while (cursor.moveToNext()) {
                try {
                    String title = cursor.getString(0);
                    String artist = cursor.getString(1);
                    String path = cursor.getString(2);
                    if (path != null) {
                        File f = new File(path);
                        String folder = (f.getParentFile() != null) ? f.getParentFile().getName() : "Internal Storage";
                        JSONObject obj = new JSONObject();
                        obj.put("title", title != null ? title : f.getName());
                        obj.put("artist", (artist != null && !artist.equals("<unknown>")) ? artist : "Local Audio");
                        obj.put("folder", folder);
                        obj.put("path", path);
                        arr.put(obj);
                    }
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
        try { unregisterReceiver(ytReceiver); } catch (Exception ignored) {}
        try { unregisterReceiver(mediaCmdReceiver); } catch (Exception ignored) {}
    }

    @Override
    public void onBackPressed() {
        if (ytContainer.getVisibility() == View.VISIBLE) {
            if (ytWebView.canGoBack()) ytWebView.goBack();
            else ytContainer.setVisibility(View.GONE);
        } else if (webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }
}
