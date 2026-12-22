package com.hk.music;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.net.Uri;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class PartyServer {
    private static final int DISCOVERY_PORT = 8081;
    private static final int AUDIO_UDP_PORT = 8082;
    private static final int SAMPLE_RATE = 44100;

    private final Context context;
    private ServerSocket serverSocket;
    private DatagramSocket discoverySocket;
    private DatagramSocket audioSendSocket;
    private DatagramSocket audioRecvSocket;
    private AudioTrack audioTrack;

    private volatile boolean running = false;
    private volatile boolean hostActive = false;
    private volatile boolean receivingAudio = false;
    private Thread audioRecvThread;

    private volatile String myName = "HK User";
    private volatile String myRole = "idle";

    private final ExecutorService pool = Executors.newCachedThreadPool();

    private static class DeviceInfo {
        String name, ip;
        long lastSeen;
        DeviceInfo(String name, String ip, long lastSeen) {
            this.name = name;
            this.ip = ip;
            this.lastSeen = lastSeen;
        }
    }

    private final ConcurrentHashMap<String, DeviceInfo> activeClients = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, DeviceInfo> openAppDevices = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, DeviceInfo> discoveredHosts = new ConcurrentHashMap<>();
    private final Set<String> kickedIps = ConcurrentHashMap.newKeySet();

    private volatile String currentContentUri = "";
    private volatile String currentMime = "audio/mpeg";
    private volatile String stateJson = "{\"mode\":\"local\",\"playing\":false,\"pos\":0,\"trackId\":0,\"title\":\"HK Music\",\"artist\":\"Ready\"}";

    public PartyServer(Context context) {
        this.context = context.getApplicationContext();
    }

    public void setMyName(String name) {
        if (name != null && !name.trim().isEmpty()) this.myName = name.trim();
    }

    public void setMyRole(String role) {
        if (role != null) this.myRole = role;
    }

    public void setHostActive(boolean active) {
        this.hostActive = active;
        this.myRole = active ? "host" : "idle";
        if (active) {
            try {
                if (audioSendSocket == null || audioSendSocket.isClosed()) {
                    audioSendSocket = new DatagramSocket();
                    audioSendSocket.setBroadcast(true);
                }
            } catch (Exception ignored) {}
        } else {
            activeClients.clear();
            kickedIps.clear();
            try {
                if (audioSendSocket != null) {
                    audioSendSocket.close();
                    audioSendSocket = null;
                }
            } catch (Exception ignored) {}
        }
    }

    public void kickClient(String ip) {
        if (ip != null && !ip.isEmpty()) {
            kickedIps.add(ip);
            activeClients.remove(ip);
        }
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
        startUdpDiscovery();
    }

    public void stop() {
        running = false;
        hostActive = false;
        stopUdpAudioReceiver();
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
        try { if (discoverySocket != null) discoverySocket.close(); } catch (Exception ignored) {}
        try { if (audioSendSocket != null) audioSendSocket.close(); } catch (Exception ignored) {}
    }

    // Ultra-Low Latency UDP Raw PCM Broadcast (Host -> All Live Connected Clients)
    public void broadcastAudioPacket(byte[] data, int length) {
        if (!hostActive || audioSendSocket == null || audioSendSocket.isClosed() || length <= 0) return;
        long now = System.currentTimeMillis();
        for (DeviceInfo client : activeClients.values()) {
            if ((now - client.lastSeen) > 8000) continue;
            if (kickedIps.contains(client.ip)) continue;
            try {
                InetAddress target = InetAddress.getByName(client.ip);
                DatagramPacket packet = new DatagramPacket(data, length, target, AUDIO_UDP_PORT);
                audioSendSocket.send(packet);
            } catch (Exception ignored) {}
        }
    }

    // Ultra-Low Latency UDP AudioTrack Receiver (Joiner)
    public void startUdpAudioReceiver(String hostIp) {
        stopUdpAudioReceiver();
        receivingAudio = true;
        audioRecvThread = new Thread(() -> {
            try {
                int minBuf = AudioTrack.getMinBufferSize(
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_OUT_STEREO,
                        AudioFormat.ENCODING_PCM_16BIT
                );
                int bufSize = Math.max(minBuf, 2800);

                AudioTrack.Builder builder = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(SAMPLE_RATE)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                                .build())
                        .setBufferSizeInBytes(bufSize)
                        .setTransferMode(AudioTrack.MODE_STREAM);

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
                }

                audioTrack = builder.build();
                audioTrack.play();

                audioRecvSocket = new DatagramSocket(null);
                audioRecvSocket.setReuseAddress(true);
                audioRecvSocket.setReceiveBufferSize(65536);
                audioRecvSocket.bind(new InetSocketAddress(AUDIO_UDP_PORT));

                byte[] buf = new byte[1500];
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                while (receivingAudio && audioRecvSocket != null && !audioRecvSocket.isClosed()) {
                    audioRecvSocket.receive(packet);
                    String sender = packet.getAddress().getHostAddress();
                    if (hostIp != null && !hostIp.isEmpty() && sender != null && !sender.equals(hostIp)) {
                        continue;
                    }
                    if (packet.getLength() > 0 && audioTrack != null) {
                        audioTrack.write(packet.getData(), 0, packet.getLength());
                    }
                }
            } catch (Exception ignored) {}
        });
        audioRecvThread.start();
    }

    public void stopUdpAudioReceiver() {
        receivingAudio = false;
        try { if (audioRecvSocket != null) audioRecvSocket.close(); } catch (Exception ignored) {}
        audioRecvSocket = null;
        try { if (audioRecvThread != null) audioRecvThread.interrupt(); } catch (Exception ignored) {}
        audioRecvThread = null;
        try {
            if (audioTrack != null) {
                audioTrack.stop();
                audioTrack.release();
                audioTrack = null;
            }
        } catch (Exception ignored) {}
    }

    public void updateState(String contentUri, String mime, String json) {
        if (contentUri != null && !contentUri.isEmpty()) this.currentContentUri = contentUri;
        if (mime != null && !mime.isEmpty()) this.currentMime = mime;
        if (json != null) this.stateJson = json;
    }

    private Set<String> getAllMyLocalIps() {
        Set<String> ips = new HashSet<>();
        ips.add("127.0.0.1");
        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en.hasMoreElements()) {
                NetworkInterface intf = en.nextElement();
                Enumeration<InetAddress> addrs = intf.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && addr.getHostAddress() != null) {
                        ips.add(addr.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {}
        return ips;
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
        new Thread(() -> {
            try {
                discoverySocket = new DatagramSocket(null);
                discoverySocket.setReuseAddress(true);
                discoverySocket.setBroadcast(true);
                discoverySocket.bind(new InetSocketAddress(DISCOVERY_PORT));
                byte[] buf = new byte[1024];
                while (running) {
                    DatagramPacket packet = new DatagramPacket(buf, buf.length);
                    discoverySocket.receive(packet);
                    String msg = new String(packet.getData(), 0, packet.getLength(), "UTF-8");
                    String senderIp = packet.getAddress().getHostAddress();
                    if (senderIp == null || getAllMyLocalIps().contains(senderIp)) continue;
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

        new Thread(() -> {
            while (running) {
                try {
                    if (discoverySocket != null && !discoverySocket.isClosed()) {
                        JSONObject obj = new JSONObject();
                        obj.put("app", "HK_MUSIC_DISCOVERY");
                        obj.put("role", hostActive ? "host" : myRole);
                        obj.put("name", myName);
                        obj.put("ip", getLocalIp());
                        byte[] data = obj.toString().getBytes("UTF-8");
                        try {
                            discoverySocket.send(new DatagramPacket(data, data.length, InetAddress.getByName("255.255.255.255"), DISCOVERY_PORT));
                        } catch (Exception ignored) {}
                        Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
                        while (en.hasMoreElements()) {
                            NetworkInterface intf = en.nextElement();
                            if (!intf.isUp() || intf.isLoopback()) continue;
                            for (InterfaceAddress ia : intf.getInterfaceAddresses()) {
                                InetAddress bcast = ia.getBroadcast();
                                if (bcast != null) {
                                    try {
                                        discoverySocket.send(new DatagramPacket(data, data.length, bcast, DISCOVERY_PORT));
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
        for (String p : path.substring(q + 1).split("&")) {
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
            if (requestLine == null) {
                socket.close();
                return;
            }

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

            if (path.startsWith("/state")) {
                if (clientIp != null && kickedIps.contains(clientIp)) {
                    kickedIps.remove(clientIp);
                    sendJson(out, "{\"app\":\"HK_MUSIC_HOST\",\"hostActive\":true,\"kicked\":true}");
                    socket.close();
                    return;
                }
                String cName = extractQueryParam(path, "name");
                if (hostActive && clientIp != null && !getAllMyLocalIps().contains(clientIp)) {
                    String finalName = (cName != null && !cName.trim().isEmpty()) ? cName.trim() : "Friend (" + clientIp + ")";
                    activeClients.put(clientIp, new DeviceInfo(finalName, clientIp, System.currentTimeMillis()));
                }
                JSONObject obj = new JSONObject(stateJson);
                obj.put("app", "HK_MUSIC_HOST");
                obj.put("hostActive", hostActive);
                obj.put("hostName", myName);
                obj.put("kicked", false);
                obj.put("clients", getActiveClientCount());
                sendJson(out, obj.toString());
            } else if (path.startsWith("/audio")) {
                String reqUri = extractQueryParam(path, "uri");
                String reqMime = extractQueryParam(path, "mime");
                streamAudio(out, rangeHeader, reqUri, reqMime);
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
                "Cache-Control: no-store, no-cache\r\n" +
                "Content-Length: " + bytes.length + "\r\n\r\n";
        out.write(headers.getBytes("UTF-8"));
        out.write(bytes);
        out.flush();
    }

    private void streamAudio(OutputStream out, String rangeHeader, String reqUri, String reqMime) throws IOException {
        String targetUri = (reqUri != null && !reqUri.isEmpty()) ? reqUri : currentContentUri;
        String targetMime = (reqMime != null && !reqMime.isEmpty()) ? reqMime : currentMime;

        if (targetUri == null || targetUri.isEmpty()) {
            out.write("HTTP/1.1 404 Not Found\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: 0\r\n\r\n".getBytes("UTF-8"));
            out.flush();
            return;
        }
        AssetFileDescriptor afd = null;
        FileInputStream fis = null;
        try {
            afd = context.getContentResolver().openAssetFileDescriptor(Uri.parse(targetUri), "r");
            if (afd == null) throw new FileNotFoundException();
            long fileLen = afd.getLength();
            fis = afd.createInputStream();

            if (fileLen <= 0) {
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: " + targetMime + "\r\nCache-Control: no-store, no-cache\r\nAccess-Control-Allow-Origin: *\r\n\r\n").getBytes("UTF-8"));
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
            h.append("Content-Type: ").append(targetMime).append("\r\n");
            h.append("Accept-Ranges: bytes\r\n");
            h.append("Cache-Control: no-store, no-cache, must-revalidate\r\n");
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
            try {
                out.write("HTTP/1.1 404 Not Found\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: 0\r\n\r\n".getBytes("UTF-8"));
                out.flush();
            } catch (Exception ignored) {}
        } finally {
            try { if (fis != null) fis.close(); } catch (Exception ignored) {}
            try { if (afd != null) afd.close(); } catch (Exception ignored) {}
        }
    }
}
