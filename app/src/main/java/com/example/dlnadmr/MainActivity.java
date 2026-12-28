package com.example.dlnadmr;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** 主界面：启动/停止虚拟接收端，显示捕获的播放地址并支持复制/刷新/清空。 */
public class MainActivity extends Activity {

    private TextView statusText, addrText, urlText, classifyText, logText, classifyChip;
    private View statusDot;
    private Button toggleButton, copyButton, refreshButton;
    private ImageButton clearButton;
    private ScrollView logScroll;

    private String lastUri;
    private boolean serviceRunning;
    private final StringBuilder logBuilder = new StringBuilder();

    private static final int DOT_RUNNING = 0xFF22C55E;
    private static final int DOT_STOPPED = 0xFF9CA3AF;
    private static final int CHIP_PUBLIC = 0xFF16A34A;
    private static final int CHIP_PRIVATE = 0xFFDC2626;
    private static final int CHIP_DOMAIN = 0xFF2563EB;
    private static final int CHIP_UNKNOWN = 0xFF6B7280;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String state = intent.getStringExtra(DmrService.EXTRA_STATE);
            String uri = intent.getStringExtra(DmrService.EXTRA_URI);
            String location = intent.getStringExtra(DmrService.EXTRA_LOCATION);
            runOnUiThread(() -> {
                if (state != null) {
                    serviceRunning = "running".equals(state);
                    updateToggle();
                    if (location != null) addrText.setText("设备地址：" + location);
                }
                if (uri != null && !uri.isEmpty()) {
                    lastUri = uri;
                    urlText.setText(uri);
                    clearButton.setVisibility(View.VISIBLE);
                    UrlClassifier.Result r = UrlClassifier.classify(uri);
                    updateChip(r);
                    classifyText.setText(r.suggestion);
                    copyButton.setEnabled(true);
                }
            });
        }
    };

    private final AppLog.Listener logListener = line -> runOnUiThread(() -> {
        logBuilder.append(line).append("\n");
        logText.setText(logBuilder.toString());
        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
    });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        statusText = findViewById(R.id.statusText);
        statusDot = findViewById(R.id.statusDot);
        addrText = findViewById(R.id.addrText);
        urlText = findViewById(R.id.urlText);
        classifyText = findViewById(R.id.classifyText);
        classifyChip = findViewById(R.id.classifyChip);
        logText = findViewById(R.id.logText);
        logScroll = findViewById(R.id.logScroll);
        toggleButton = findViewById(R.id.toggleButton);
        copyButton = findViewById(R.id.copyButton);
        refreshButton = findViewById(R.id.refreshButton);
        clearButton = findViewById(R.id.clearButton);

        toggleButton.setOnClickListener(v -> onToggle());
        refreshButton.setOnClickListener(v -> probeUrl());
        clearButton.setOnClickListener(v -> clearUrl());

        copyButton.setOnClickListener(v -> {
            if (lastUri != null) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("dlna-url", lastUri));
                    Toast.makeText(this, R.string.copied_toast, Toast.LENGTH_SHORT).show();
                }
            }
        });

        updateToggle();
        classifyChip.setBackgroundTintList(ColorStateList.valueOf(CHIP_UNKNOWN));
    }

    private void updateChip(UrlClassifier.Result r) {
        int color;
        int labelRes;
        switch (r.type) {
            case PUBLIC_IP: color = CHIP_PUBLIC; labelRes = R.string.chip_public; break;
            case PRIVATE_IP: color = CHIP_PRIVATE; labelRes = R.string.chip_private; break;
            case DOMAIN: color = CHIP_DOMAIN; labelRes = R.string.chip_domain; break;
            default: color = CHIP_UNKNOWN; labelRes = R.string.chip_unknown; break;
        }
        classifyChip.setText(labelRes);
        classifyChip.setBackgroundTintList(ColorStateList.valueOf(color));
    }

    /** 探测当前播放地址是否仍然有效（轻量 Range 请求，看返回码判断令牌是否过期）。 */
    private void probeUrl() {
        if (lastUri == null || lastUri.isEmpty()) {
            Toast.makeText(this, R.string.no_url_yet, Toast.LENGTH_SHORT).show();
            return;
        }
        refreshButton.setEnabled(false);
        classifyText.setText("正在检测地址有效性…");
        classifyText.setTextColor(getColor(R.color.textSecondary));
        final String url = lastUri;
        new Thread(() -> {
            String result;
            int color;
            try {
                java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                        new java.net.URL(url).openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("Range", "bytes=0-0");
                conn.setRequestProperty("User-Agent", "VLC/3.0.0");
                int code = conn.getResponseCode();
                conn.disconnect();
                if (code == 200 || code == 206 || code == 204) {
                    result = "✓ 地址有效（HTTP " + code + "），仍可播放";
                    color = getColor(R.color.success);
                } else if (code == 401 || code == 403 || code == 404 || code == 410) {
                    result = "✗ 地址已失效（HTTP " + code + "），可能令牌过期";
                    color = getColor(R.color.danger);
                } else {
                    result = "？服务器返回 HTTP " + code;
                    color = getColor(R.color.textSecondary);
                }
            } catch (Exception e) {
                result = "✗ 无法访问：" + (e.getMessage() != null ? e.getMessage()
                        : e.getClass().getSimpleName());
                color = getColor(R.color.danger);
            }
            final String fResult = result;
            final int fColor = color;
            runOnUiThread(() -> {
                classifyText.setText(fResult);
                classifyText.setTextColor(fColor);
                refreshButton.setEnabled(true);
            });
        }).start();
    }

    /** 清空当前捕获的地址，回到「等待投屏」状态。 */
    private void clearUrl() {
        lastUri = null;
        urlText.setText(R.string.url_placeholder);
        classifyChip.setText(R.string.chip_waiting);
        classifyChip.setBackgroundTintList(ColorStateList.valueOf(CHIP_UNKNOWN));
        classifyText.setText("");
        copyButton.setEnabled(false);
        clearButton.setVisibility(View.GONE);
    }

    private void onToggle() {
        Intent svc = new Intent(this, DmrService.class);
        if (serviceRunning) {
            svc.setAction(DmrService.ACTION_STOP);
            startService(svc);
        } else {
            requestNotifPermissionIfNeeded();
            requestBatteryExemption();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svc);
            } else {
                startService(svc);
            }
        }
    }

    private void updateToggle() {
        if (serviceRunning) {
            toggleButton.setText(R.string.stop_action);
            toggleButton.setBackgroundResource(R.drawable.btn_danger);
            statusText.setText(R.string.status_running);
            statusDot.setBackgroundTintList(ColorStateList.valueOf(DOT_RUNNING));
        } else {
            toggleButton.setText(R.string.start_action);
            toggleButton.setBackgroundResource(R.drawable.btn_primary);
            statusText.setText(R.string.status_stopped);
            statusDot.setBackgroundTintList(ColorStateList.valueOf(DOT_STOPPED));
        }
    }

    private void requestNotifPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 100);
        }
    }

    /** 申请加入电池优化白名单，降低后台被系统杀服务的概率。 */
    private void requestBatteryExemption() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                    Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                    i.setData(Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                }
            } catch (Exception ignored) {}
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        AppLog.addListener(logListener);
        IntentFilter filter = new IntentFilter(DmrService.BROADCAST_STATUS);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(receiver, filter);
        }
        // 查询服务当前状态，同步按钮
        Intent query = new Intent(this, DmrService.class);
        query.setAction(DmrService.ACTION_QUERY);
        startService(query);
    }

    @Override
    protected void onPause() {
        super.onPause();
        AppLog.removeListener(logListener);
        try { unregisterReceiver(receiver); } catch (Exception ignored) {}
    }
}