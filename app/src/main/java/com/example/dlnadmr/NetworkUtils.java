package com.example.dlnadmr;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Locale;

/** 本机网络工具：找到用于组播/对外的局域网 IPv4 及对应网卡。 */
public final class NetworkUtils {
    private NetworkUtils() {}

    /** 返回首选的站点本地 IPv4（优先无线网卡）。找不到返回 127.0.0.1。 */
    public static String getLocalIpv4() {
        String bestIp = null;
        int bestScore = Integer.MIN_VALUE;
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                int score = scoreIface(nif.getName());
                if (score < 0) continue; // 跳过 tun/ptp 等
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address && addr.isSiteLocalAddress()) {
                        if (score > bestScore) {
                            bestScore = score;
                            bestIp = addr.getHostAddress();
                        }
                    }
                }
            }
        } catch (Exception e) {
            AppLog.e("getLocalIpv4", e);
        }
        return bestIp != null ? bestIp : "127.0.0.1";
    }

    /** 找到持有指定 IP 的网卡，用于 joinGroup。 */
    public static NetworkInterface getInterfaceFor(String ip) {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr.getHostAddress().equals(ip)) return nif;
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static int scoreIface(String name) {
        String n = name.toLowerCase(Locale.US);
        if (n.startsWith("tun") || n.startsWith("ptp") || n.startsWith("dummy")
                || n.startsWith("lo") || n.startsWith("veth")) {
            return -1;
        }
        if (n.startsWith("wlan") || n.startsWith("swlan") || n.contains("wifi")) return 3;
        if (n.startsWith("ap") || n.startsWith("br")) return 2;
        if (n.startsWith("eth") || n.startsWith("en")) return 1;
        return 0;
    }
}