package com.proxvoice.app;

// ProxVoice for Android: the ProxVoice web page inside an app,
// plus a foreground service so the mic and sound keep working while you play Minecraft.

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PowerManager;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    static final String DEFAULT_SERVER = "https://proxvoice.maythawin-sae.workers.dev";
    private static final int ASK_PERMS = 1;

    private WebView web;
    private SharedPreferences prefs;
    private PermissionRequest pendingWebAsk;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("proxvoice", MODE_PRIVATE);
        getWindow().setStatusBarColor(Color.rgb(15, 12, 26));

        web = new WebView(this);
        web.setBackgroundColor(Color.rgb(15, 12, 26));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.setWebViewClient(new WebViewClient() {
            // remember the room page so the app opens straight into it next time
            @Override
            public void onPageFinished(WebView view, String url) {
                if (url != null && url.contains("/r/")) prefs.edit().putString("lastUrl", url).apply();
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(PermissionRequest request) {
                runOnUiThread(() -> {
                    if (hasMic()) grantAudio(request);
                    else {
                        pendingWebAsk = request;
                        askPermissions();
                    }
                });
            }
        });
        setContentView(web);

        askPermissions();
        if (saved != null) web.restoreState(saved);
        else web.loadUrl(prefs.getString("lastUrl", server()));
    }

    private String server() {
        String u = prefs.getString("server", DEFAULT_SERVER).trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (!u.startsWith("http")) u = "https://" + u;
        return u + "/";
    }

    private boolean hasMic() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void grantAudio(PermissionRequest r) {
        for (String res : r.getResources()) {
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res)) {
                r.grant(new String[] {PermissionRequest.RESOURCE_AUDIO_CAPTURE});
                return;
            }
        }
        r.deny();
    }

    private void askPermissions() {
        List<String> need = new ArrayList<>();
        if (!hasMic()) need.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (need.isEmpty()) startVoiceService();
        else requestPermissions(need.toArray(new String[0]), ASK_PERMS);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (hasMic()) startVoiceService();
        if (pendingWebAsk != null) {
            if (hasMic()) grantAudio(pendingWebAsk);
            else pendingWebAsk.deny();
            pendingWebAsk = null;
        }
    }

    private void startVoiceService() {
        Intent i = new Intent(this, VoiceService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }

    // The web page must keep running in the background, so we never pause the WebView.
    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    public void onBackPressed() {
        new AlertDialog.Builder(this)
            .setTitle("ProxVoice")
            .setItems(new String[] {"กลับไปเล่นเกม (เสียงยังทำงาน)", "เปลี่ยนห้อง (หน้าแรก)", "โหลดหน้าใหม่", "ตั้งค่าเซิร์ฟเวอร์", "ปิดแอป (หยุดเสียง)"}, (d, which) -> {
                if (which == 0) moveTaskToBack(true);
                else if (which == 1) {
                    prefs.edit().remove("lastUrl").apply();
                    web.loadUrl(server());
                } else if (which == 2) web.reload();
                else if (which == 3) changeServer();
                else quit();
            })
            .show();
    }

    private void changeServer() {
        EditText input = new EditText(this);
        input.setText(prefs.getString("server", DEFAULT_SERVER));
        input.setSingleLine(true);
        new AlertDialog.Builder(this)
            .setTitle("ที่อยู่เซิร์ฟเวอร์")
            .setView(input)
            .setPositiveButton("บันทึก", (d, w) -> {
                prefs.edit().putString("server", input.getText().toString()).remove("lastUrl").apply();
                web.loadUrl(server());
            })
            .setNeutralButton("ค่าเริ่มต้น", (d, w) -> {
                prefs.edit().remove("server").remove("lastUrl").apply();
                web.loadUrl(server());
            })
            .setNegativeButton("ยกเลิก", null)
            .show();
    }

    private void quit() {
        stopService(new Intent(this, VoiceService.class));
        web.loadUrl("about:blank");
        web.destroy();
        finishAndRemoveTask();
    }

    @Override
    protected void onDestroy() {
        if (isFinishing()) stopService(new Intent(this, VoiceService.class));
        super.onDestroy();
    }

    // ───────── keeps the app (and its mic) alive while Minecraft is in front ─────────
    public static class VoiceService extends Service {
        private PowerManager.WakeLock cpu;
        private WifiManager.WifiLock wifi;

        @Override
        public int onStartCommand(Intent intent, int flags, int startId) {
            String ch = "voice";
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel c = new NotificationChannel(ch, "ProxVoice", NotificationManager.IMPORTANCE_LOW);
                c.setShowBadge(false);
                nm.createNotificationChannel(c);
            }
            Intent open = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, ch) : new Notification.Builder(this);
            Notification n = b.setContentTitle("ProxVoice กำลังทำงาน")
                .setContentText("เสียงยังทำงานขณะเล่น Minecraft • แตะเพื่อเปิด")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            else startForeground(1, n);

            if (cpu == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                cpu = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "proxvoice:voice");
                cpu.acquire();
            }
            if (wifi == null) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "proxvoice:wifi");
                    wifi.acquire();
                }
            }
            return START_STICKY;
        }

        @Override
        public void onDestroy() {
            if (cpu != null && cpu.isHeld()) cpu.release();
            if (wifi != null && wifi.isHeld()) wifi.release();
            super.onDestroy();
        }

        @Override
        public IBinder onBind(Intent intent) {
            return null;
        }
    }
}
