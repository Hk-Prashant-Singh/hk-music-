package com.hk.music;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import org.json.JSONObject;

public class PartyServer {
    private final Context context;
    private ServerSocket serverSocket;
    private volatile boolean running = false;
    private volatile boolean hostActive = false;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final ConcurrentHashMap<String, Long> activeClients = new ConcurrentHashMap<>();

    private volatile String currentContentUri = "";
    private volatile String currentMime = "audio/mpeg";
    private volatile String stateJson = "{\"mode\":\"local\",\"playing\":false,\"pos\":0,\"trackId\":0,\"title\":\"HK Music\",\"artist\":\"Ready\",\"ytUrl\":\"\"}";

    public PartyServer(Context context) {
        this.context = context.getApplicationContext();
    }

    public void setHostActive(boolean active) {
        this.hostActive = active;
        if (!active) activeClients.clear();
    }

    public void start(int port) {
        if (running) return;
        running = true;
        new Thread(() -> {
            try {
                serverSocket = new ServerSocket(port, 50);
                while (running) {
                    Socket client = serverSocket.accept();
                    pool.execute(() -> handleClient(client));
                }
            } catch (Exception ignored) {}
        }).start();
    }

    public void stop() {
        running = false;
        hostActive = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
    }

    public void updateState(String contentUri, String mime, String json) {
        if (contentUri != null && !contentUri.isEmpty()) this.currentContentUri = contentUri;
        if (mime != null && !mime.isEmpty()) this.currentMime = mime;
        if (json != null) this.stateJson = json;
    }

    public int getActiveClientCount() {
        long now = System.currentTimeMillis();
        activeClients.entrySet().removeIf(e -> (now - e.getValue()) > 10000);
        return activeClients.size();
    }

    private void handleClient(Socket socket) {
        try {
            socket.setSoTimeout(8000);
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            OutputStream out = socket.getOutputStream();

            String requestLine = in.readLine();
            if (requestLine == null) { socket.close(); return; }

            String rangeHeader = null;
            String line;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                if (line.toLowerCase().startsWith("range:")) rangeHeader = line.substring(6).trim();
            }

            String[] parts = requestLine.split(" ");
            String path = parts.length > 1 ? parts[1] : "/";
            String clientIp = socket.getInetAddress().getHostAddress();
            if (hostActive && clientIp != null && !clientIp.equals("127.0.0.1")) {
                activeClients.put(clientIp, System.currentTimeMillis());
            }

            if (path.startsWith("/state")) {
                JSONObject obj = new JSONObject(stateJson);
                obj.put("app", "HK_MUSIC_HOST");
                obj.put("hostActive", hostActive);
                obj.put("serverTime", System.currentTimeMillis());
                obj.put("clients", getActiveClientCount());
                sendJson(out, obj.toString());
            } else if (path.startsWith("/audio")) {
                streamAudio(out, rangeHeader);
            } else {
                sendJson(out, "{\"app\":\"HK_MUSIC_HOST\",\"hostActive\":" + hostActive + "}");
            }
            socket.close();
        } catch (Exception ignored) {
            try { socket.close(); } catch (Exception e) {}
        }
    }

    private void sendJson(OutputStream out, String body) throws IOException {
        byte[] bytes = body.getBytes("UTF-8");
        String headers = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/json\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "Cache-Control: no-cache\r\n" +
                "Content-Length: " + bytes.length + "\r\n\r\n";
        out.write(headers.getBytes("UTF-8"));
        out.write(bytes);
        out.flush();
    }

    private void streamAudio(OutputStream out, String rangeHeader) throws IOException {
        if (currentContentUri == null || currentContentUri.isEmpty()) {
            out.write("HTTP/1.1 404 Not Found\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: 0\r\n\r\n".getBytes("UTF-8"));
            out.flush();
            return;
        }
        AssetFileDescriptor afd = null;
        FileInputStream fis = null;
        try {
            afd = context.getContentResolver().openAssetFileDescriptor(Uri.parse(currentContentUri), "r");
            if (afd == null) throw new FileNotFoundException();
            long fileLen = afd.getLength();
            fis = afd.createInputStream();

            if (fileLen <= 0) {
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: " + currentMime + "\r\nAccess-Control-Allow-Origin: *\r\n\r\n").getBytes("UTF-8"));
                byte[] buf = new byte[16384];
                int r;
                while ((r = fis.read(buf)) != -1) out.write(buf, 0, r);
                out.flush();
                return;
            }

            long start = 0, end = fileLen - 1;
            boolean isPartial = false;
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                isPartial = true;
                String[] ranges = rangeHeader.substring(6).split("-");
                try {
                    if (ranges.length > 0 && !ranges[0].isEmpty()) start = Long.parseLong(ranges[0]);
                    if (ranges.length > 1 && !ranges[1].isEmpty()) end = Long.parseLong(ranges[1]);
                } catch (Exception ignored) {}
            }
            if (end >= fileLen) end = fileLen - 1;
            long contentLen = end - start + 1;

            StringBuilder h = new StringBuilder();
            h.append(isPartial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
            h.append("Content-Type: ").append(currentMime).append("\r\n");
            h.append("Accept-Ranges: bytes\r\n");
            h.append("Access-Control-Allow-Origin: *\r\n");
            if (isPartial) h.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(fileLen).append("\r\n");
            h.append("Content-Length: ").append(contentLen).append("\r\n\r\n");
            out.write(h.toString().getBytes("UTF-8"));

            if (start > 0) fis.skip(start);
            byte[] buf = new byte[16384];
            long remaining = contentLen;
            while (remaining > 0) {
                int read = fis.read(buf, 0, (int) Math.min(buf.length, remaining));
                if (read == -1) break;
                out.write(buf, 0, read);
                remaining -= read;
            }
            out.flush();
        } catch (Exception e) {
            try { out.write("HTTP/1.1 404 Not Found\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: 0\r\n\r\n".getBytes("UTF-8")); out.flush(); } catch (Exception ignored) {}
        } finally {
            try { if (fis != null) fis.close(); } catch (Exception ignored) {}
            try { if (afd != null) afd.close(); } catch (Exception ignored) {}
        }
    }
}
