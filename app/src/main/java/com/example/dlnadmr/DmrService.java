package com.example.dlnadmr;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.net.NetworkInterface;

/** 前台服务：承载 SSDP 响应器与 HTTP/SOAP 服务器，保活后台运行。 */
public class DmrService extends Service {

    public static final String ACTION_START = "com.example.dlnadmr.START";
    public static final String ACTION_STOP = "com.example.dlnadmr.STOP";
    public static final String ACTION_QUERY = "com.example.dlnadmr.QUERY";
    public static final String EXTRA_FRIENDLY_NAME = "friendlyName";

    public static final String BROADCAST_STATUS = "com.example.dlnadmr.STATUS";
    public static final String EXTRA_URI = "uri";
    public static final String EXTRA_STATE = "state";
    public static final String EXTRA_LOCATION = "location";

    private static final String CHANNEL_ID = "dmr_channel";
    private static final int NOTIF_ID = 1;

    private UpnpHttpServer httpServer;
    private SsdpResponder ssdp;
    private SoapHandler soap;
    private DeviceDescription device;
    private volatile boolean running;
    private PowerManager.WakeLock wakeLock;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private final Runnable networkRefreshRunnable = this::onNetworkChanged;

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;

        if (ACTION_STOP.equals(action)) {
            stopDmr();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_QUERY.equals(action)) {
            broadcastState(running, device != null ? device.getLocation() : null);
            return START_NOT_STICKY;
        }

        if (!running) {
            String friendly = intent != null ? intent.getStringExtra(EXTRA_FRIENDLY_NAME) : null;
            if (friendly == null || friendly.trim().isEmpty()) {
                friendly = getString(R.string.app_name);
            }
            startForegroundNotification();
            startDmr(friendly);
        }
        return START_STICKY;
    }

    private void startDmr(String friendlyName) {
        try {
            device = new DeviceDescription(this, friendlyName);
            soap = new SoapHandler();
            soap.setUriListener((uri, meta) -> {
                AppLog.i("捕获播放地址: " + uri);
                Intent b = new Intent(BROADCAST_STATUS);
                b.setPackage(getPackageName());
                b.putExtra(EXTRA_URI, uri);
                sendBroadcast(b);
            });

            httpServer = new UpnpHttpServer(device, soap);
            httpServer.start();

            String ip = NetworkUtils.getLocalIpv4();
            device.setAddress(ip, httpServer.getPort());
            NetworkInterface nif = NetworkUtils.getInterfaceFor(ip);

            ssdp = new SsdpResponder(device, nif, this);
            ssdp.start();

            running = true;
            acquireWakeLock();
            AppLog.i("虚拟接收端已启动: " + device.getLocation());
            broadcastState(true, device.getLocation());
            registerNetworkListener();
        } catch (Exception e) {
            AppLog.e("启动失败", e);
            running = false;
            cleanup();
            stopSelf();
        }
    }

    private void stopDmr() {
        cleanup();
        AppLog.i("虚拟接收端已停止");
        broadcastState(false, null);
    }

    private void cleanup() {
        running = false;
        releaseWakeLock();
        unregisterNetworkListener();
        if (ssdp != null) { try { ssdp.stop(); } catch (Exception ignored) {} ssdp = null; }
        if (httpServer != null) { httpServer.stop(); httpServer = null; }
    }

    /** 持有部分唤醒锁，防止熄屏/退后台后 CPU 休眠导致套接字与 SSDP 监听停摆。 */
    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DlnaDmr:keepalive");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire();
                AppLog.i("已获取 WakeLock（保持 CPU 唤醒）");
            }
        } catch (Exception e) {
            AppLog.e("获取 WakeLock 失败", e);
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) {}
        wakeLock = null;
    }

    /** 注册网络变化监听：移动数据/Wi-Fi/热点切换时自动重新广播设备。 */
    private void registerNetworkListener() {
        try {
            connectivityManager = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (connectivityManager == null) return;
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) { scheduleNetworkRefresh(); }
                @Override public void onLost(Network network) { scheduleNetworkRefresh(); }
                @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) { scheduleNetworkRefresh(); }
            };
            connectivityManager.registerNetworkCallback(
                    new NetworkRequest.Builder()
                            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            .build(),
                    networkCallback);
            AppLog.i("已注册网络变化监听");
        } catch (Exception e) {
            AppLog.e("注册网络监听失败", e);
        }
    }

    private void unregisterNetworkListener() {
        try {
            if (connectivityManager != null && networkCallback != null) {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            }
        } catch (Exception ignored) {}
        networkCallback = null;
    }

    private void scheduleNetworkRefresh() {
        mainHandler.removeCallbacks(networkRefreshRunnable);
        mainHandler.postDelayed(networkRefreshRunnable, 1500); // 去抖动
    }

    /** 网络变化后重新探测本机 IP；若已改变则重启 SSDP 并用新地址重新广播。 */
    private synchronized void onNetworkChanged() {
        if (!running || device == null || httpServer == null) return;
        String newIp = NetworkUtils.getLocalIpv4();
        if (newIp.equals(device.getIp())) return; // IP 未变，无需重新广播
        AppLog.i("网络变化（" + device.getIp() + " → " + newIp + "），重新广播设备");
        try {
            if (ssdp != null) { try { ssdp.stop(); } catch (Exception ignored) {} ssdp = null; }
            device.setAddress(newIp, httpServer.getPort());
            NetworkInterface nif = NetworkUtils.getInterfaceFor(newIp);
            ssdp = new SsdpResponder(device, nif, this);
            ssdp.start();
            broadcastState(true, device.getLocation());
        } catch (Exception e) {
            AppLog.e("网络变化后重新广播失败", e);
        }
    }

    private void broadcastState(boolean isRunning, String location) {
        Intent b = new Intent(BROADCAST_STATUS);
        b.setPackage(getPackageName());
        b.putExtra(EXTRA_STATE, isRunning ? "running" : "stopped");
        if (location != null) b.putExtra(EXTRA_LOCATION, location);
        sendBroadcast(b);
    }

    private void startForegroundNotification() {
        Intent notifIntent = new Intent(this, MainActivity.class);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0, notifIntent, flags);

        Notification.Builder builder = new Notification.Builder(this, CHANNEL_ID);
        Notification notif = builder
                .setContentTitle(getString(R.string.app_name))
                .setContentText("虚拟接收端运行中，等待投屏…")
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();

        startForeground(NOTIF_ID, notif);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "虚拟接收端", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    @Override
    public void onDestroy() {
        stopDmr();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
