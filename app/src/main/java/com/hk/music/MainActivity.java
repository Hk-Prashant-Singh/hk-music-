package com.hk.music;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.File;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private WebView webView;
    private static final int PERM_REQ_CODE = 2001;

    private final BroadcastReceiver ytReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String title = intent.getStringExtra("title");
            String artist = intent.getStringExtra("artist");
            if (title == null) return;
            String safeTitle = title.replace("'", "\\'");
            String safeArtist = (artist != null ? artist : "YouTube").replace("'", "\\'");
            String js = "if(window.onExternalTrack){window.onExternalTrack('" + safeTitle + "','" + safeArtist + "');}";
            runOnUiThread(() -> webView.evaluateJavascript(js, null));
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        webView = new WebView(this);
        setContentView(webView);

        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowFileAccessFromFileURLs(true);
        ws.setAllowUniversalAccessFromFileURLs(true);
        ws.setMediaPlaybackRequiresUserGesture(false);

        webView.addJavascriptInterface(new AndroidBridge(), "HKBridge");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                checkPermissionAndScan();
            }
        });

        webView.loadUrl("file:///android_asset/index.html");

        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(ytReceiver, new IntentFilter(YouTubeListenerService.ACTION_YT_UPDATE), Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(ytReceiver, new IntentFilter(YouTubeListenerService.ACTION_YT_UPDATE));
        }
    }

    public class AndroidBridge {
        @JavascriptInterface
        public void openNotificationAccess() {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        }

        @JavascriptInterface
        public void rescanAudio() {
            runOnUiThread(() -> checkPermissionAndScan());
        }
    }

    private void checkPermissionAndScan() {
        String perm = (Build.VERSION.SDK_INT >= 33)
                ? Manifest.permission.READ_MEDIA_AUDIO
                : Manifest.permission.READ_EXTERNAL_STORAGE;

        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{perm}, PERM_REQ_CODE);
        } else {
            scanAllAudio();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERM_REQ_CODE && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            scanAllAudio();
        }
    }

    private void scanAllAudio() {
        JSONArray arr = new JSONArray();
        Uri uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        String[] proj = {
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.DATA
        };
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
                        obj.put("url", "file://" + path);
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
        try { unregisterReceiver(ytReceiver); } catch (Exception ignored) {}
    }

    @Override
    public void onBackPressed() {
        if (webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }
}
