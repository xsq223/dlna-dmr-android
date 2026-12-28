package com.example.dlnadmr;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;

/** 从 assets 读取设备描述与 SCPD 模板，运行时填充 UDN/IP/端口等占位符。 */
public class DeviceDescription {

    private final String udn;
    private final String friendlyName;
    private final String descriptionTemplate;
    private final String avtransportTemplate;
    private final String renderingTemplate;
    private final String connectionTemplate;

    private volatile String ip = "127.0.0.1";
    private volatile int port = -1;

    public DeviceDescription(Context ctx, String friendlyName) {
        this.udn = "uuid:" + UUID.randomUUID().toString().toUpperCase(Locale.US);
        this.friendlyName = friendlyName;
        this.descriptionTemplate = readAsset(ctx, "description.xml");
        this.avtransportTemplate = readAsset(ctx, "avtransport.xml");
        this.renderingTemplate = readAsset(ctx, "renderingcontrol.xml");
        this.connectionTemplate = readAsset(ctx, "connectionmanager.xml");
    }

    public void setAddress(String ip, int port) {
        this.ip = ip;
        this.port = port;
    }

    public String getUdn() { return udn; }
    public String getIp() { return ip; }
    public int getPort() { return port; }
    public String getLocation() { return "http://" + ip + ":" + port + "/description.xml"; }

    public String description() { return fill(descriptionTemplate); }
    public String avtransportScpd() { return fill(avtransportTemplate); }
    public String renderingScpd() { return fill(renderingTemplate); }
    public String connectionScpd() { return fill(connectionTemplate); }

    private String fill(String tpl) {
        return tpl.replace("{{UDN}}", udn)
                .replace("{{IP}}", ip)
                .replace("{{PORT}}", String.valueOf(port))
                .replace("{{LOCATION}}", getLocation())
                .replace("{{FRIENDLY_NAME}}", friendlyName);
    }

    private static String readAsset(Context ctx, String name) {
        try (InputStream is = ctx.getAssets().open(name);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new RuntimeException("读取资源文件失败: " + name, e);
        }
    }
}