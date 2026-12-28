package com.example.dlnadmr;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 轻量 HTTP 服务器：提供设备描述、SCPD，并接收 SOAP 控制与事件订阅。
 * 请求体按字节精确读取（兼容含多字节 UTF-8 字符的 SOAP body），带详细日志。
 */
public class UpnpHttpServer {

    private static final int MAX_BODY = 4 * 1024 * 1024;

    private final DeviceDescription device;
    private final SoapHandler soap;

    private ServerSocket serverSocket;
    private Thread acceptThread;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private volatile boolean running;
    private volatile int port = -1;

    public UpnpHttpServer(DeviceDescription device, SoapHandler soap) {
        this.device = device;
        this.soap = soap;
    }

    public int getPort() { return port; }

    public void start() throws IOException {
        serverSocket = new ServerSocket(0);
        port = serverSocket.getLocalPort();
        running = true;
        acceptThread = new Thread(this::acceptLoop, "upnp-http-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        AppLog.i("HTTP 服务已启动，端口 " + port);
    }

    public void stop() {
        running = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
        pool.shutdownNow();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket s = serverSocket.accept();
                pool.submit(() -> handle(s));
            } catch (IOException e) {
                if (running) AppLog.e("accept 失败", e);
                break;
            }
        }
    }

    private void handle(Socket socket) {
        try {
            socket.setSoTimeout(20000);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            // 1) 读取直到头部结束（\r\n\r\n），保留可能随头部一起到达的 body 字节
            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int headerEnd = -1;
            byte[] all;
            while (headerEnd < 0) {
                int n = in.read(buf);
                if (n < 0) break;
                raw.write(buf, 0, n);
                all = raw.toByteArray();
                headerEnd = findHeaderEnd(all);
                if (all.length > 262144) break; // 头部异常大，停止
            }
            all = raw.toByteArray();
            if (headerEnd < 0) return; // 请求不完整

            String headStr = new String(all, 0, headerEnd, StandardCharsets.US_ASCII);
            byte[] earlyBody = new byte[all.length - headerEnd - 4];
            System.arraycopy(all, headerEnd + 4, earlyBody, 0, earlyBody.length);

            // 2) 解析请求行与头部
            String[] lines = headStr.split("\r\n");
            String requestLine = lines[0];
            AppLog.i("HTTP ← " + requestLine);
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0];
            String path = parts[1];

            Map<String, String> headers = new HashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int idx = lines[i].indexOf(':');
                if (idx > 0) {
                    headers.put(lines[i].substring(0, idx).trim().toLowerCase(Locale.US),
                            lines[i].substring(idx + 1).trim());
                }
            }
            AppLog.i("  headers: CL=" + headers.get("content-length")
                    + " TE=" + headers.get("transfer-encoding")
                    + " Expect=" + headers.get("expect")
                    + " SOAPAction=" + headers.get("soapaction")
                    + " UA=" + headers.get("user-agent"));

            // 3) Expect: 100-continue —— 先发继续响应，客户端才会发 body
            String expect = headers.get("expect");
            if (expect != null && expect.toLowerCase(Locale.US).contains("100-continue")) {
                out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
            }

            // 4) 按字节读取 body（关键：不能用字符数，否则含中文的 body 会读不满而超时）
            String body;
            String te = headers.get("transfer-encoding");
            if (te != null && te.toLowerCase(Locale.US).contains("chunked")) {
                body = readChunkedBytes(in, earlyBody);
            } else {
                int len = 0;
                String cl = headers.get("content-length");
                try { if (cl != null) len = Integer.parseInt(cl.trim()); } catch (Exception ignored) {}
                if (len < 0) len = 0;
                if (len > MAX_BODY) len = MAX_BODY;
                body = readExactBytes(in, earlyBody, len);
            }
            if (!body.isEmpty()) {
                String preview = body.length() > 400 ? body.substring(0, 400) + "…" : body;
                AppLog.i("  body(" + body.length() + " chars): "
                        + preview.replace("\r", " ").replace("\n", " "));
            }

            route(method, path, headers, body, out);
        } catch (Exception e) {
            AppLog.e("HTTP 处理异常", e);
        } finally {
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    /** 在字节数组中查找 \r\n\r\n 的位置，找不到返回 -1。 */
    private static int findHeaderEnd(byte[] a) {
        for (int i = 0; i + 3 < a.length; i++) {
            if (a[i] == '\r' && a[i + 1] == '\n' && a[i + 2] == '\r' && a[i + 3] == '\n') {
                return i;
            }
        }
        return -1;
    }

    /** 精确读取 len 个字节（先利用随头部到达的 early 字节），再按 UTF-8 解码。 */
    private static String readExactBytes(InputStream in, byte[] early, int len) throws IOException {
        byte[] body = new byte[len];
        int have = Math.min(early.length, len);
        if (have > 0) System.arraycopy(early, 0, body, 0, have);
        while (have < len) {
            int n = in.read(body, have, len - have);
            if (n < 0) break;
            have += n;
        }
        return new String(body, 0, have, StandardCharsets.UTF_8);
    }

    /** 读取 chunked 分块传输的 body。 */
    private static String readChunkedBytes(InputStream in, byte[] early) throws IOException {
        InputStream din = new SequenceInputStream(new ByteArrayInputStream(early), in);
        StringBuilder sb = new StringBuilder();
        while (true) {
            String sizeLine = readLine(din);
            if (sizeLine == null) break;
            sizeLine = sizeLine.trim();
            if (sizeLine.isEmpty()) continue;
            int chunkSize;
            try {
                chunkSize = Integer.parseInt(sizeLine, 16);
            } catch (NumberFormatException e) {
                break;
            }
            if (chunkSize == 0) break;
            byte[] cdata = new byte[chunkSize];
            int got = 0;
            while (got < chunkSize) {
                int n = din.read(cdata, got, chunkSize - got);
                if (n < 0) break;
                got += n;
            }
            sb.append(new String(cdata, 0, got, StandardCharsets.UTF_8));
            readLine(din); // 块尾 CRLF
        }
        return sb.toString();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
        }
        if (c == -1 && b.size() == 0) return null;
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    private void route(String method, String path, Map<String, String> headers,
                       String body, OutputStream out) throws IOException {
        int q = path.indexOf('?');
        String p = q >= 0 ? path.substring(0, q) : path;

        if ("GET".equals(method)) {
            String contentType;
            String content;
            switch (p) {
                case "/description.xml":
                    contentType = "text/xml; charset=utf-8"; content = device.description(); break;
                case "/avtransport.xml":
                    contentType = "text/xml; charset=utf-8"; content = device.avtransportScpd(); break;
                case "/renderingcontrol.xml":
                    contentType = "text/xml; charset=utf-8"; content = device.renderingScpd(); break;
                case "/connectionmanager.xml":
                    contentType = "text/xml; charset=utf-8"; content = device.connectionScpd(); break;
                case "/":
                    contentType = "text/html; charset=utf-8";
                    content = "<html><body><h3>Virtual DLNA Renderer</h3>"
                            + "<p>description: /description.xml</p></body></html>";
                    break;
                default:
                    AppLog.i("HTTP → 404 GET " + p);
                    sendResponse(out, 404, "text/plain", "Not Found");
                    return;
            }
            AppLog.i("HTTP → 200 GET " + p);
            sendResponse(out, 200, contentType, content);
            return;
        }

        if ("POST".equals(method)) {
            if (p.startsWith("/ctl/")) {
                String svc = p.substring(5);
                String ns;
                if ("AVTransport".equals(svc)) ns = SoapHandler.NS_AV;
                else if ("RenderingControl".equals(svc)) ns = SoapHandler.NS_RC;
                else if ("ConnectionManager".equals(svc)) ns = SoapHandler.NS_CM;
                else {
                    AppLog.i("HTTP → 404 POST " + p);
                    sendResponse(out, 404, "text/plain", "Not Found");
                    return;
                }
                String soapAction = headers.getOrDefault("soapaction", "");
                SoapHandler.SoapResult result = soap.handle(ns, soapAction, body);
                AppLog.i("HTTP → " + result.status + " POST " + p);
                sendResponse(out, result.status, "text/xml; charset=utf-8", result.body);
                return;
            }
            if (p.startsWith("/evt/")) {
                String sid = "uuid:" + UUID.randomUUID();
                AppLog.i("HTTP → 200 SUBSCRIBE " + p + " (SID=" + sid + ")");
                String resp = "HTTP/1.1 200 OK\r\n"
                        + "SID: " + sid + "\r\n"
                        + "TIMEOUT: Second-1800\r\n"
                        + "Content-Length: 0\r\n"
                        + "Connection: close\r\n\r\n";
                out.write(resp.getBytes(StandardCharsets.US_ASCII));
                out.flush();
                return;
            }
            AppLog.i("HTTP → 404 POST " + p);
            sendResponse(out, 404, "text/plain", "Not Found");
            return;
        }

        AppLog.i("HTTP → 405 " + method + " " + p);
        sendResponse(out, 405, "text/plain", "Method Not Allowed");
    }

    private void sendResponse(OutputStream out, int status, String contentType, String body)
            throws IOException {
        byte[] bodyBytes = body.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(status).append(" ").append(reason(status)).append("\r\n");
        sb.append("Content-Type: ").append(contentType).append("\r\n");
        sb.append("Content-Length: ").append(bodyBytes.length).append("\r\n");
        sb.append("Server: DlnaDmr/1.0 UPnP/1.0\r\n");
        sb.append("Connection: close\r\n\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
        out.write(bodyBytes);
        out.flush();
    }

    private String reason(int status) {
        switch (status) {
            case 200: return "OK";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 500: return "Internal Server Error";
            default: return "OK";
        }
    }
}