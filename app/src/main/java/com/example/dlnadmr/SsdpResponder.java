package com.example.dlnadmr;

import android.content.Context;
import android.net.wifi.WifiManager;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** SSDP 响应器：加入组播组，响应 M-SEARCH，并周期发送 ssdp:alive 通告。 */
public class SsdpResponder {

    private static final String MCAST_ADDR = "239.255.255.250";
    private static final int MCAST_PORT = 1900;
    private static final String[] ALL_ST = {
            "upnp:rootdevice",
            "urn:schemas-upnp-org:device:MediaRenderer:1",
            "urn:schemas-upnp-org:service:AVTransport:1",
            "urn:schemas-upnp-org:service:RenderingControl:1",
            "urn:schemas-upnp-org:service:ConnectionManager:1"
    };

    private static final SimpleDateFormat HTTP_DATE =
            new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
    static { HTTP_DATE.setTimeZone(TimeZone.getTimeZone("GMT")); }

    private final DeviceDescription device;
    private final NetworkInterface nif;
    private final Context context;

    private MulticastSocket socket;
    private Thread listenThread;
    private Thread advertiseThread;
    private WifiManager.MulticastLock multicastLock;
    private volatile boolean running;

    public SsdpResponder(DeviceDescription device, NetworkInterface nif, Context context) {
        this.device = device;
        this.nif = nif;
        this.context = context;
    }

    public void start() throws Exception {
        acquireMulticastLock();
        socket = new MulticastSocket(null);
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress(MCAST_PORT));
        InetAddress group = InetAddress.getByName(MCAST_ADDR);
        if (nif != null) {
            socket.joinGroup(new InetSocketAddress(group, MCAST_PORT), nif);
        } else {
            socket.joinGroup(group);
        }
        running = true;

        listenThread = new Thread(this::listenLoop, "ssdp-listen");
        listenThread.setDaemon(true);
        listenThread.start();

        sendAlive();
        advertiseThread = new Thread(this::advertiseLoop, "ssdp-advertise");
        advertiseThread.setDaemon(true);
        advertiseThread.start();

        AppLog.i("SSDP 已启动，组播 " + MCAST_ADDR + ":" + MCAST_PORT
                + (nif != null ? "（网卡 " + nif.getName() + "）" : ""));
    }

    public void stop() {
        running = false;
        try {
            if (socket != null && !socket.isClosed()) {
                sendByeBye();
                socket.close();
            }
        } catch (Exception ignored) {}
        releaseMulticastLock();
    }

    /** Android 上接收组播前必须持有 MulticastLock，否则 WiFi 驱动会丢弃组播包。 */
    private void acquireMulticastLock() {
        try {
            WifiManager wm = (WifiManager) context.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                multicastLock = wm.createMulticastLock("dlnadmr-ssdp");
                multicastLock.setReferenceCounted(true);
                multicastLock.acquire();
                AppLog.i("已获取 MulticastLock（可接收组播）");
            }
        } catch (Exception e) {
            AppLog.e("获取 MulticastLock 失败", e);
        }
    }

    private void releaseMulticastLock() {
        try {
            if (multicastLock != null && multicastLock.isHeld()) {
                multicastLock.release();
            }
        } catch (Exception ignored) {}
    }

    private void listenLoop() {
        byte[] buf = new byte[4096];
        while (running) {
            try {
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                socket.receive(packet);
                String msg = new String(packet.getData(), 0, packet.getLength(),
                        StandardCharsets.UTF_8);
                handleSearch(msg, packet.getAddress(), packet.getPort());
            } catch (IOException e) {
                if (running) AppLog.e("SSDP 接收异常", e);
                break;
            }
        }
    }

    private void handleSearch(String msg, InetAddress addr, int port) {
        if (!msg.toUpperCase(Locale.US).startsWith("M-SEARCH")) return;
        String st = getHeader(msg, "ST");
        if (st == null) return;
        st = st.trim();
        AppLog.i("SSDP M-SEARCH ← " + addr.getHostAddress() + "  ST=" + st);

        String udn = device.getUdn();
        List<String> responses = new ArrayList<>();
        if ("ssdp:all".equals(st)) {
            for (String s : ALL_ST) responses.add(s);
        } else if ("upnp:rootdevice".equals(st)) {
            responses.add("upnp:rootdevice");
        } else if (st.equals(udn) || st.equals(udn + "::upnp:rootdevice")) {
            responses.add("upnp:rootdevice");
        } else if (st.startsWith("urn:schemas-upnp-org:")) {
            responses.add(st);
        } else {
            return; // 不是找我们的
        }

        for (String r : responses) {
            sendSearchResponse(addr, port, r, udn + "::" + r);
        }
    }

    private void sendSearchResponse(InetAddress addr, int port, String st, String usn) {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 200 OK\r\n");
        sb.append("CACHE-CONTROL: max-age=1800\r\n");
        sb.append("DATE: ").append(HTTP_DATE.format(new Date())).append("\r\n");
        sb.append("EXT:\r\n");
        sb.append("LOCATION: ").append(device.getLocation()).append("\r\n");
        sb.append("SERVER: Android/14 UPnP/1.0 DlnaDmr/1.0\r\n");
        sb.append("ST: ").append(st).append("\r\n");
        sb.append("USN: ").append(usn).append("\r\n");
        sb.append("BOOTID.UPNP.ORG: 1\r\n");
        sb.append("CONFIGID.UPNP.ORG: 1\r\n");
        sb.append("\r\n");
        send(sb.toString(), addr, port);
    }

    private void sendAlive() {
        String udn = device.getUdn();
        for (String st : ALL_ST) {
            StringBuilder sb = new StringBuilder();
            sb.append("NOTIFY * HTTP/1.1\r\n");
            sb.append("HOST: ").append(MCAST_ADDR).append(":").append(MCAST_PORT).append("\r\n");
            sb.append("CACHE-CONTROL: max-age=1800\r\n");
            sb.append("LOCATION: ").append(device.getLocation()).append("\r\n");
            sb.append("NT: ").append(st).append("\r\n");
            sb.append("NTS: ssdp:alive\r\n");
            sb.append("SERVER: Android/14 UPnP/1.0 DlnaDmr/1.0\r\n");
            sb.append("USN: ").append(udn).append("::").append(st).append("\r\n");
            sb.append("BOOTID.UPNP.ORG: 1\r\n");
            sb.append("CONFIGID.UPNP.ORG: 1\r\n");
            sb.append("\r\n");
            sendMulticast(sb.toString());
        }
    }

    private void sendByeBye() {
        String udn = device.getUdn();
        for (String st : ALL_ST) {
            StringBuilder sb = new StringBuilder();
            sb.append("NOTIFY * HTTP/1.1\r\n");
            sb.append("HOST: ").append(MCAST_ADDR).append(":").append(MCAST_PORT).append("\r\n");
            sb.append("NT: ").append(st).append("\r\n");
            sb.append("NTS: ssdp:byebye\r\n");
            sb.append("USN: ").append(udn).append("::").append(st).append("\r\n");
            sb.append("\r\n");
            sendMulticast(sb.toString());
        }
    }

    private void advertiseLoop() {
        while (running) {
            try { Thread.sleep(300_000); } catch (InterruptedException e) { break; }
            if (running) sendAlive();
        }
    }

    private void sendMulticast(String msg) {
        try {
            byte[] data = msg.getBytes(StandardCharsets.UTF_8);
            socket.send(new DatagramPacket(data, data.length,
                    InetAddress.getByName(MCAST_ADDR), MCAST_PORT));
        } catch (Exception e) {
            AppLog.e("SSDP 组播发送失败", e);
        }
    }

    private void send(String msg, InetAddress addr, int port) {
        try {
            byte[] data = msg.getBytes(StandardCharsets.UTF_8);
            socket.send(new DatagramPacket(data, data.length, addr, port));
        } catch (IOException e) {
            AppLog.e("SSDP 单播发送失败", e);
        }
    }

    private static String getHeader(String msg, String name) {
        for (String line : msg.split("\r\n")) {
            int idx = line.indexOf(':');
            if (idx > 0 && line.substring(0, idx).trim().equalsIgnoreCase(name)) {
                return line.substring(idx + 1).trim();
            }
        }
        return null;
    }
}
