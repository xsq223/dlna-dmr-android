package com.example.dlnadmr;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** 处理 AVTransport / RenderingControl / ConnectionManager 的 SOAP 控制请求。 */
public class SoapHandler {

    public static final String NS_AV = "urn:schemas-upnp-org:service:AVTransport:1";
    public static final String NS_RC = "urn:schemas-upnp-org:service:RenderingControl:1";
    public static final String NS_CM = "urn:schemas-upnp-org:service:ConnectionManager:1";

    /** 捕获到新播放地址时回调。 */
    public interface UriListener { void onUri(String uri, String metaData); }

    private final AvTransportState avState = new AvTransportState();
    private volatile int masterVolume = 100;
    private volatile boolean muted = false;
    private volatile UriListener uriListener;

    public void setUriListener(UriListener l) { this.uriListener = l; }

    public static class SoapResult {
        public final int status;
        public final String body;
        public SoapResult(int status, String body) { this.status = status; this.body = body; }
    }

    public SoapResult handle(String serviceNs, String soapAction, String bodyXml) {
        String action;
        Map<String, String> args;
        try {
            Parsed p = parse(bodyXml);
            action = p.action;
            args = p.args;
        } catch (Exception e) {
            AppLog.e("SOAP 解析失败", e);
            return new SoapResult(500, fault("Invalid Action", 401,
                    "无法解析请求: " + e.getMessage()));
        }
        if (action == null || action.isEmpty()) {
            return new SoapResult(500, fault("Invalid Action", 401, "缺少动作名"));
        }
        AppLog.i("SOAP action=" + action + " args=" + args.keySet());
        try {
            switch (serviceNs) {
                case NS_AV: return handleAv(action, args);
                case NS_RC: return handleRc(action, args);
                case NS_CM: return handleCm(action, args);
                default: return new SoapResult(500, fault("Invalid Service", 401,
                        "未知服务: " + serviceNs));
            }
        } catch (Exception e) {
            AppLog.e("SOAP 处理异常 " + action, e);
            return new SoapResult(500, fault("UPnPError", 501, e.getMessage()));
        }
    }

    // ---------------- AVTransport ----------------

    private SoapResult handleAv(String action, Map<String, String> args) {
        Map<String, String> out = new LinkedHashMap<>();
        switch (action) {
            case "SetAVTransportURI": {
                String uri = arg(args, "CurrentURI");
                String meta = arg(args, "CurrentURIMetaData");
                avState.setUri(uri, meta);
                AppLog.i("SetAVTransportURI ← " + uri);
                UriListener l = uriListener;
                if (l != null) {
                    try { l.onUri(uri, meta); } catch (Throwable t) { AppLog.e("uriListener", t); }
                }
                return ok("SetAVTransportURI", NS_AV, out);
            }
            case "Play":
                avState.play();
                return ok("Play", NS_AV, out);
            case "Pause":
                avState.pause();
                return ok("Pause", NS_AV, out);
            case "Stop":
                avState.stop();
                return ok("Stop", NS_AV, out);
            case "Next":
            case "Previous":
                return ok(action, NS_AV, out);
            case "Seek": {
                if ("REL_TIME".equals(arg(args, "Unit"))) {
                    avState.seek(parseTime(arg(args, "Target")));
                }
                return ok("Seek", NS_AV, out);
            }
            case "GetTransportInfo":
                out.put("TransportState", avState.getStateName());
                out.put("TransportStatus", "OK");
                out.put("CurrentPlaySpeed", "1");
                return ok("GetTransportInfo", NS_AV, out);
            case "GetPositionInfo": {
                long pos = avState.getPositionSeconds();
                out.put("Track", "0");
                out.put("TrackDuration", "00:00:00");
                out.put("TrackMetaData", "");
                out.put("TrackURI", avState.getUri());
                out.put("RelTime", formatTime(pos));
                out.put("AbsTime", formatTime(pos));
                out.put("RelCount", "-1");
                out.put("AbsCount", "-1");
                return ok("GetPositionInfo", NS_AV, out);
            }
            case "GetMediaInfo":
                out.put("NrTracks", "0");
                out.put("MediaDuration", "00:00:00");
                out.put("CurrentURI", avState.getUri());
                out.put("CurrentURIMetaData", avState.getUriMetaData());
                out.put("NextURI", "");
                out.put("NextURIMetaData", "");
                out.put("PlayMedium", "NETWORK");
                out.put("RecordMedium", "NOT_IMPLEMENTED");
                out.put("WriteStatus", "NOT_IMPLEMENTED");
                return ok("GetMediaInfo", NS_AV, out);
            case "GetTransportSettings":
                out.put("PlaySpeed", "1");
                out.put("RecQualityMode", "0");
                return ok("GetTransportSettings", NS_AV, out);
            case "GetCurrentTransportActions":
                out.put("Actions", "Stop,Play,Pause,SetAVTransportURI,Seek");
                return ok("GetCurrentTransportActions", NS_AV, out);
            case "SetConnectionInfo":
                return ok("SetConnectionInfo", NS_AV, out);
            default:
                return new SoapResult(500, fault("Invalid Action", 401,
                        "未知动作: " + action));
        }
    }

    // ---------------- RenderingControl ----------------

    private SoapResult handleRc(String action, Map<String, String> args) {
        Map<String, String> out = new LinkedHashMap<>();
        switch (action) {
            case "GetMute":
                out.put("CurrentMute", muted ? "1" : "0");
                return ok("GetMute", NS_RC, out);
            case "SetMute":
                muted = "1".equals(arg(args, "DesiredMute"));
                return ok("SetMute", NS_RC, out);
            case "GetVolume":
                out.put("CurrentVolume", String.valueOf(masterVolume));
                return ok("GetVolume", NS_RC, out);
            case "SetVolume":
                try { masterVolume = Integer.parseInt(arg(args, "DesiredVolume")); }
                catch (Exception ignored) {}
                return ok("SetVolume", NS_RC, out);
            default:
                return new SoapResult(500, fault("Invalid Action", 401,
                        "未知动作: " + action));
        }
    }

    // ---------------- ConnectionManager ----------------

    private SoapResult handleCm(String action, Map<String, String> args) {
        Map<String, String> out = new LinkedHashMap<>();
        switch (action) {
            case "GetProtocolInfo":
                out.put("Source", "");
                out.put("Sink", "http-get:*:video/mp4:*,http-get:*:video:x-matroska:*,"
                        + "http-get:*:video/x-msvideo:*,http-get:*:audio/mpeg:*,"
                        + "http-get:*:audio/mp4:*,http-get:*:*:*");
                return ok("GetProtocolInfo", NS_CM, out);
            case "GetCurrentConnectionIDs":
                out.put("ConnectionIDs", "0");
                return ok("GetCurrentConnectionIDs", NS_CM, out);
            case "PrepareForConnection":
                out.put("ConnectionID", "0");
                return ok("PrepareForConnection", NS_CM, out);
            case "ConnectionComplete":
                return ok("ConnectionComplete", NS_CM, out);
            default:
                return new SoapResult(500, fault("Invalid Action", 401,
                        "未知动作: " + action));
        }
    }

    // ---------------- XML 解析 / 生成 ----------------

    private static class Parsed {
        String action;
        Map<String, String> args = new LinkedHashMap<>();
    }

    private static Parsed parse(String xml) throws Exception {
        if (xml == null || xml.trim().isEmpty()) throw new IllegalArgumentException("空请求体");
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        try {
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        } catch (Exception ignored) {}
        DocumentBuilder db = dbf.newDocumentBuilder();
        Document doc = db.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        Element root = doc.getDocumentElement();
        Element body = childByName(root, "Body");
        if (body == null) throw new IllegalArgumentException("缺少 SOAP Body");
        Element actionEl = firstElementChild(body);
        if (actionEl == null) throw new IllegalArgumentException("缺少动作元素");
        Parsed p = new Parsed();
        p.action = actionEl.getLocalName();
        NodeList children = actionEl.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE) {
                String text = n.getTextContent();
                p.args.put(n.getLocalName(), text == null ? "" : text.trim());
            }
        }
        return p;
    }

    private static Element childByName(Element parent, String localName) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE && localName.equals(n.getLocalName())) {
                return (Element) n;
            }
        }
        return null;
    }

    private static Element firstElementChild(Element parent) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE) return (Element) n;
        }
        return null;
    }

    private static SoapResult ok(String action, String ns, Map<String, String> outArgs) {
        return new SoapResult(200, response(action, ns, outArgs));
    }

    private static String response(String action, String ns, Map<String, String> outArgs) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>");
        sb.append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" ")
                .append("s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">");
        sb.append("<s:Body>");
        sb.append("<u:").append(action).append("Response xmlns:u=\"").append(ns).append("\">");
        for (Map.Entry<String, String> e : outArgs.entrySet()) {
            sb.append("<").append(e.getKey()).append(">")
                    .append(escape(e.getValue()))
                    .append("</").append(e.getKey()).append(">");
        }
        sb.append("</u:").append(action).append("Response>");
        sb.append("</s:Body></s:Envelope>");
        return sb.toString();
    }

    private static String fault(String faultString, int code, String detail) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>");
        sb.append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\">");
        sb.append("<s:Body><s:Fault>");
        sb.append("<faultcode>s:Client</faultcode>");
        sb.append("<faultstring>").append(escape(faultString)).append("</faultstring>");
        sb.append("<detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\">");
        sb.append("<errorCode>").append(code).append("</errorCode>");
        sb.append("<errorDescription>").append(escape(detail == null ? "" : detail))
                .append("</errorDescription>");
        sb.append("</UPnPError></detail>");
        sb.append("</s:Fault></s:Body></s:Envelope>");
        return sb.toString();
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String arg(Map<String, String> args, String name) {
        String v = args.get(name);
        return v == null ? "" : v;
    }

    private static long parseTime(String t) {
        try {
            String[] parts = t.split(":");
            if (parts.length == 3) {
                return Long.parseLong(parts[0]) * 3600
                        + Long.parseLong(parts[1]) * 60
                        + (long) Double.parseDouble(parts[2]);
            }
        } catch (Exception ignored) {}
        return 0;
    }

    private static String formatTime(long sec) {
        return String.format(Locale.US, "%02d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60);
    }
}