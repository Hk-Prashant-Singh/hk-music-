package com.hk.music;

import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import org.json.JSONObject;

public class PartyServer {
    private ServerSocket serverSocket;
    private volatile boolean running = false;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final ConcurrentHashMap<String, Long> activeClients = new ConcurrentHashMap<>();

    private volatile String currentFilePath = "";
    private volatile String stateJson = "{\"mode\":\"local\",\"playing\":false,\"pos\":0,\"trackId\":0,\"title\":\"HK Music\",\"artist\":\"Ready\",\"ytId\":\"\"}";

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
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
    }

    public void updateState(String filePath, String json) {
        if (filePath != null) this.currentFilePath = filePath;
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
                if (line.toLowerCase().startsWith("range:")) {
                    rangeHeader = line.substring(6).trim();
                }
            }

            String[] parts = requestLine.split(" ");
            String path = parts.length > 1 ? parts[1] : "/";
            String clientIp = socket.getInetAddress().getHostAddress();
            if (clientIp != null && !clientIp.equals("127.0.0.1")) {
                activeClients.put(clientIp, System.currentTimeMillis());
            }

            if (path.startsWith("/state")) {
                JSONObject obj = new JSONObject(stateJson);
                obj.put("serverTime", System.currentTimeMillis());
                obj.put("clients", getActiveClientCount());
                sendJson(out, obj.toString());
            } else if (path.startsWith("/ping")) {
                sendJson(out, "{\"serverTime\":" + System.currentTimeMillis() + "}");
            } else if (path.startsWith("/audio")) {
                streamAudio(out, rangeHeader);
            } else {
                sendJson(out, "{\"status\":\"HK Music Party Server Active\",\"clients\":" + getActiveClientCount() + "}");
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
        File file = new File(currentFilePath);
        if (!file.exists() || !file.isFile()) {
            String err = "HTTP/1.1 404 Not Found\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: 0\r\n\r\n";
            out.write(err.getBytes("UTF-8"));
            out.flush();
            return;
        }

        long fileLen = file.length();
        long start = 0;
        long end = fileLen - 1;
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
        h.append("Content-Type: audio/mpeg\r\n");
        h.append("Accept-Ranges: bytes\r\n");
        h.append("Access-Control-Allow-Origin: *\r\n");
        if (isPartial) {
            h.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(fileLen).append("\r\n");
        }
        h.append("Content-Length: ").append(contentLen).append("\r\n\r\n");
        out.write(h.toString().getBytes("UTF-8"));

        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            raf.seek(start);
            byte[] buf = new byte[16384];
            long remaining = contentLen;
            while (remaining > 0) {
                int read = raf.read(buf, 0, (int) Math.min(buf.length, remaining));
                if (read == -1) break;
                out.write(buf, 0, read);
                remaining -= read;
            }
            out.flush();
        }
    }
}
