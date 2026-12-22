package com.hk.music;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public class PartyServer {
    private final Context context;
    private ServerSocket serverSocket;
    private DatagramSocket udpSocket;
    private volatile boolean running = false;
    private volatile boolean hostActive = false;
    private volatile String myName = "HK User";
    private volatile String myRole = "idle"; // "host", "join", "idle"

    private final ExecutorService pool = Executors.newCachedThreadPool();

    private static class DeviceInfo {
        String name;
        String ip;
        long lastSeen;
        DeviceInfo(String name, String ip, long lastSeen) {
            this.name = name;
            this.ip = ip;
            this.lastSeen = lastSeen;
        }
    }

    // Connected clients (actively polling /state)
    private final ConcurrentHashMap<String, DeviceInfo> activeClients = new ConcurrentHashMap<>();
    // All devices on same network that have HK Music open (via UDP)
    private final ConcurrentHashMap<String, DeviceInfo> openAppDevices = new ConcurrentHashMap<>();
    // Active Hosts discovered on same network (via UDP)
    private final ConcurrentHashMap<String, DeviceInfo> discoveredHosts = new ConcurrentHashMap<>();

    private volatile String currentContentUri = "";
    private volatile String currentMime = "audio/mpeg";
    private volatile String stateJson = "{\"mode\":\"local\",\"playing\":false,\"pos\":0,\"trackId\":0,\"title\":\"HK Music\",\"artist\":\"Ready\",\"ytUrl\":\"\",\"ytTitle\":\"\"}";

    public PartyServer(Context context) {
        this.context = context.getApplicationContext();
    }

    public void setMyName(String name) {
        if (name != null && !name.trim().isEmpty()) {
            this.myName = name.trim();
        }
    }

    public void setMyRole(String role) {
        if (role != null) this.myRole = role;
    }

    public void setHostActive(boolean active) {
        this.hostActive = active;
        this.myRole = active ? "host" : "idle";
        if (!active) activeClients.clear();
    }

    public void start(int port) {
        if (running) return;
        running = true;

        // 1. HTTP Party Server (Port 8080)
        new Thread(() -> {
            try {
                serverSocket = new ServerSocket(port, 50);
                while (running) {
                    Socket client = serverSocket.accept();
                    pool.execute(() -> handleClient(client));
                }
            } catch (Exception ignored) {}
        }).start();

        // 2. UDP Auto-Discovery Listener & Broadcaster (Port 8081)
        startUdpDiscovery();
    }

    public void stop() {
        running = false;
        hostActive = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
        try { if (udpSocket != null) udpSocket.close(); } catch (Exception ignored) {}
    }

    public void updateState(String contentUri, String mime, String json) {
        if (contentUri != null && !contentUri.isEmpty()) this.currentContentUri = contentUri;
        if (mime != null && !mime.isEmpty()) this.currentMime = mime;
        if (json != null) this.stateJson = json;
    }

    public String getLocalIp() {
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
                        if (ip != null && (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172."))) {
                            return ip;
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return "192.168.43.1";
    }

    private void startUdpDiscovery() {
        // Listener thread
        new Thread(() -> {
            try {
                udpSocket = new DatagramSocket(null);
                udpSocket.setReuseAddress(true);
                udpSocket.setBroadcast(true);
                udpSocket.bind(new InetSocketAddress(8081));
                byte[] buf = new byte[1024];
                while (running) {
                    DatagramPacket packet = new DatagramPacket(buf, buf.length);
                    udpSocket.receive(packet);
                    String msg = new String(packet.getData(), 0, packet.getLength(), "UTF-8");
                    String senderIp = packet.getAddress().getHostAddress();
                    if (senderIp == null || senderIp.equals(getLocalIp()) || senderIp.equals("127.0.0.1")) continue;
                    try {
                        JSONObject obj = new JSONObject(msg);
                        if (!"HK_MUSIC_DISCOVERY".equals(obj.optString("app"))) continue;
                        String role = obj.optString("role", "idle");
                        String name = obj.optString("name", "HK User");
                        long now = System.currentTimeMillis();
                        if ("host".equals(role)) {
                            discoveredHosts.put(senderIp, new DeviceInfo(name, senderIp, now));
                        } else {
                            openAppDevices.put(senderIp, new DeviceInfo(name, senderIp, now));
                        }
                    } catch (Exception ignored) {}
                }
            } catch (Exception ignored) {}
        }).start();

        // Broadcaster thread (every 2 seconds)
        new Thread(() -> {
            while (running) {
                try {
                    if (udpSocket != null && !udpSocket.isClosed()) {
                        JSONObject obj = new JSONObject();
                        obj.put("app", "HK_MUSIC_DISCOVERY");
                        obj.put("role", hostActive ? "host" : myRole);
                        obj.put("name", myName);
                        obj.put("ip", getLocalIp());
                        byte[] data = obj.toString().getBytes("UTF-8");

                        // Send to 255.255.255.255
                        try {
                            udpSocket.send(new DatagramPacket(data, data.length, InetAddress.getByName("255.255.255.255"), 8081));
                        } catch (Exception ignored) {}

                        // Also send to each active interface subnet broadcast (critical for Android Hotspots)
                        Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
                        while (en.hasMoreElements()) {
                            NetworkInterface intf = en.nextElement();
                            if (!intf.isUp() || intf.isLoopback()) continue;
                            for (InterfaceAddress ia : intf.getInterfaceAddresses()) {
                                InetAddress bcast = ia.getBroadcast();
                                if (bcast != null) {
                                    try {
                                        udpSocket.send(new DatagramPacket(data, data.length, bcast, 8081));
                                    } catch (Exception ignored) {}
                                }
                            }
                        }
                    }
                    Thread.sleep(2000);
                } catch (Exception ignored) {}
            }
        }).start();
    }

    public int getActiveClientCount() {
        long now = System.currentTimeMillis();
        activeClients.entrySet().removeIf(e -> (now - e.getValue().lastSeen) > 8000);
        return activeClients.size();
    }

    public String getDiscoveredHostsJson() {
        long now = System.currentTimeMillis();
        discoveredHosts.entrySet().removeIf(e -> (now - e.getValue().lastSeen) > 7000);
        JSONArray arr = new JSONArray();
        for (DeviceInfo d : discoveredHosts.values()) {
            try {
                JSONObject o = new JSONObject();
                o.put("name", d.name);
                o.put("ip", d.ip);
                arr.put(o);
            } catch (Exception ignored) {}
        }
        return arr.toString();
    }

    public String getAdminDeviceListJson() {
        long now = System.currentTimeMillis();
        activeClients.entrySet().removeIf(e -> (now - e.getValue().lastSeen) > 8000);
        openAppDevices.entrySet().removeIf(e -> (now - e.getValue().lastSeen) > 8000);

        JSONArray arr = new JSONArray();
        Set<String> seenIps = new HashSet<>();

        // 1. Connected devices first
        for (DeviceInfo d : activeClients.values()) {
            seenIps.add(d.ip);
            try {
                JSONObject o = new JSONObject();
                o.put("name", d.name);
                o.put("ip", d.ip);
                o.put("connected", true);
                arr.put(o);
            } catch (Exception ignored) {}
        }

        // 2. Open app (not yet connected) devices
        for (DeviceInfo d : openAppDevices.values()) {
            if (seenIps.contains(d.ip)) continue;
            try {
                JSONObject o = new JSONObject();
                o.put("name", d.name);
                o.put("ip", d.ip);
                o.put("connected", false);
                arr.put(o);
            } catch (Exception ignored) {}
        }
        return arr.toString();
    }

    private String extractQueryParam(String path, String key) {
        int q = path.indexOf('?');
        if (q == -1) return null;
        String[] pairs = path.substring(q + 1).split("&");
        for (String p : pairs) {
            int eq = p.indexOf('=');
            if (eq > 0 && p.substring(0, eq).equals(key)) {
                try {
                    return URLDecoder.decode(p.substring(eq + 1), "UTF-8");
                } catch (Exception e) {
                    return p.substring(eq + 1);
                }
            }
        }
        return null;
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

            if (path.startsWith("/state")) {
                String cName = extractQueryParam(path, "name");
                if (hostActive && clientIp != null && !clientIp.equals("127.0.0.1")) {
                    String finalName = (cName != null && !cName.trim().isEmpty()) ? cName.trim() : "Friend (" + clientIp + ")";
                    activeClients.put(clientIp, new DeviceInfo(finalName, clientIp, System.currentTimeMillis()));
                }
                JSONObject obj = new JSONObject(stateJson);
                obj.put("app", "HK_MUSIC_HOST");
                obj.put("hostActive", hostActive);
                obj.put("hostName", myName);
                obj.put("serverTime", System.currentTimeMillis());
                obj.put("clients", getActiveClientCount());
                sendJson(out, obj.toString());
            } else if (path.startsWith("/audio")) {
                streamAudio(out, rangeHeader);
            } else {
                sendJson(out, "{\"app\":\"HK_MUSIC_HOST\",\"hostActive\":" + hostActive + ",\"hostName\":\"" + myName.replace("\"", "") + "\"}");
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
