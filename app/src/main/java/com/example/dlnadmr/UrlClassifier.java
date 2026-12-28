package com.example.dlnadmr;

import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;

/** 判断投屏 App 下发的播放地址是公网可播、内网地址，还是域名。 */
public final class UrlClassifier {
    private UrlClassifier() {}

    public enum Type { PUBLIC_IP, PRIVATE_IP, DOMAIN, UNKNOWN }

    public static class Result {
        public final String url;
        public final String scheme;
        public final String host;
        public final int port;
        public final Type type;
        public final boolean privateAddress;
        public final String suggestion;

        Result(String url, String scheme, String host, int port,
               Type type, boolean privateAddress, String suggestion) {
            this.url = url;
            this.scheme = scheme;
            this.host = host;
            this.port = port;
            this.type = type;
            this.privateAddress = privateAddress;
            this.suggestion = suggestion;
        }
    }

    public static Result classify(String url) {
        if (url == null || url.trim().isEmpty()) {
            return new Result(url, null, null, -1, Type.UNKNOWN, false, "空地址");
        }
        String trimmed = url.trim();
        String scheme = null;
        String host = null;
        int port = -1;
        try {
            URI uri = new URI(trimmed);
            scheme = uri.getScheme();
            host = uri.getHost();
            port = uri.getPort();
        } catch (Exception e) {
            return new Result(trimmed, null, null, -1, Type.UNKNOWN, false,
                    "无法解析 URL：" + e.getMessage());
        }
        if (host == null || host.isEmpty()) {
            return new Result(trimmed, scheme, null, port, Type.UNKNOWN, false,
                    "URL 中没有主机名");
        }

        if (isIpLiteral(host)) {
            InetAddress addr = parseIp(host);
            if (addr != null) {
                boolean priv = isPrivate(addr);
                return new Result(trimmed, scheme, host, port,
                        priv ? Type.PRIVATE_IP : Type.PUBLIC_IP, priv,
                        priv
                                ? "内网地址：远端无法直接访问，需 EasyTier/内网穿透，或改用公网可达地址"
                                : "公网地址：远端播放器通常可直接播放");
            }
        }

        return new Result(trimmed, scheme, host, port, Type.DOMAIN, false,
                "域名地址：一般公网可达，远端播放器可直接尝试（注意防盗链/DRM/时效 token）");
    }

    private static boolean isIpLiteral(String host) {
        if (host.indexOf(':') >= 0) return true; // IPv6
        return host.matches("^(\\d{1,3}\\.){3}\\d{1,3}$"); // IPv4
    }

    private static InetAddress parseIp(String host) {
        try {
            return InetAddress.getByName(host); // 字面量 IP 不会触发 DNS
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isPrivate(InetAddress addr) {
        if (addr instanceof java.net.Inet4Address) {
            byte[] b = addr.getAddress();
            int o1 = b[0] & 0xFF;
            int o2 = b[1] & 0xFF;
            if (o1 == 10 || o1 == 127 || o1 == 0) return true;
            if (o1 == 172 && o2 >= 16 && o2 <= 31) return true;
            if (o1 == 192 && o2 == 168) return true;
            if (o1 == 169 && o2 == 254) return true;
            if ((o1 & 0xFC) == 100) return true; // 100.64.0.0/10 CGNAT
            return false;
        }
        String s = addr.getHostAddress().toLowerCase(Locale.US);
        return s.startsWith("::1") || s.startsWith("fc") || s.startsWith("fd")
                || s.startsWith("fe80");
    }
}