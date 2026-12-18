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
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PowerManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebResourceRequest;
import android.webkit.WebViewClient;
import android.widget.EditText;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    static final String DEFAULT_SERVER = "https://proxvoice.maythawin-sae.workers.dev";
    // The Worlex shop: log in there to make and manage your own rooms. It stays inside the app.
    static final String STORE = "https://worlex-group.maythawin-sae.workers.dev";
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
        web.addJavascriptInterface(new Bridge(), "PVAndroid");
        web.setWebViewClient(new WebViewClient() {
            // ProxVoice and the shop open in the app; any other link opens in the phone's browser.
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (!req.isForMainFrame() || inApp(u)) return false;
                openOutside(u);
                return true;
            }

            // The room list switches rooms without loading a new page, so watch the address instead.
            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
                Uri u = Uri.parse(url);
                if (!sameHost(u, server())) return;
                String path = u.getPath() == null ? "/" : u.getPath();
                if (path.startsWith("/r/")) prefs.edit().putString("lastUrl", url).apply();
                else if (path.equals("/") || path.isEmpty()) prefs.edit().remove("lastUrl").apply();
            }

            // The page's share button uses the phone's share sheet (send the room link and password to friends).
            @Override
            public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript("if(window.PVAndroid&&!navigator.share){navigator.share=function(d){d=d||{};"
                    + "PVAndroid.share(String(d.title||''),String(d.text||''),String(d.url||''));return Promise.resolve();};}", null);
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
        String link = linkFrom(getIntent());
        if (link != null) web.loadUrl(link);
        else if (saved != null) web.restoreState(saved);
        else web.loadUrl(prefs.getString("lastUrl", server()));
    }

    // A room link (https://proxvoice.../r/<room>) tapped in LINE, Discord etc. opens that room here.
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String link = linkFrom(intent);
        if (link != null) web.loadUrl(link);
    }

    private String linkFrom(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction()) || intent.getData() == null) return null;
        Uri u = intent.getData();
        return "https".equals(u.getScheme()) && sameHost(u, server()) ? u.toString() : null;
    }

    private static boolean sameHost(Uri u, String base) {
        String h = Uri.parse(base).getHost();
        return u != null && u.getHost() != null && u.getHost().equalsIgnoreCase(h);
    }

    private boolean inApp(Uri u) {
        String scheme = u.getScheme();
        if (!"https".equals(scheme) && !"http".equals(scheme)) return false;
        return sameHost(u, server()) || sameHost(u, STORE);
    }

    private void openOutside(Uri u) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, u).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (Exception ignored) {
            // no app on the phone can open this link
        }
    }

    // Exposed to the page as window.PVAndroid. Only opens the share sheet; reads nothing from the phone.
    class Bridge {
        @JavascriptInterface
        public void share(String title, String text, String url) {
            String body = text == null || text.isEmpty() ? url : (url == null || url.isEmpty() || text.contains(url) ? text : text + "\n" + url);
            Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, body);
            if (title != null && !title.isEmpty()) send.putExtra(Intent.EXTRA_SUBJECT, title);
            runOnUiThread(() -> startActivity(Intent.createChooser(send, "ส่งห้องให้เพื่อน")));
        }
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
        String here = web.getUrl();
        boolean inShop = here != null && sameHost(Uri.parse(here), STORE);
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        if (inShop && web.canGoBack()) { items.add("ย้อนกลับ"); acts.add(web::goBack); }
        items.add("กลับไปเล่นเกม (เสียงยังทำงาน)"); acts.add(() -> moveTaskToBack(true));
        items.add("รายชื่อห้องทั้งหมด"); acts.add(() -> {
            prefs.edit().remove("lastUrl").apply();
            web.loadUrl(server());
        });
        items.add("ห้องของฉัน (สร้าง / ตั้งรหัสห้อง)"); acts.add(() -> web.loadUrl(server() + "?app=1#owner"));
        items.add("โหลดหน้าใหม่"); acts.add(web::reload);
        items.add("ตั้งค่าเซิร์ฟเวอร์"); acts.add(this::changeServer);
        items.add("ปิดแอป (หยุดเสียง)"); acts.add(this::quit);
        new AlertDialog.Builder(this)
            .setTitle("ProxVoice")
            .setItems(items.toArray(new String[0]), (d, which) -> acts.get(which).run())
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
