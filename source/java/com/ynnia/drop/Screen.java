package com.ynnia.drop;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Hosts the local interface. Only bundled pages ever load here, so the bridge is never exposed to a website. */
abstract class Screen extends Activity implements Hub.Sink {
    static final String THUMB = "https://thumb.ynnia/?u=";
    WebView web;
    boolean silent;
    private boolean loaded;
    private JSONArray pending;
    private final java.util.ArrayList<String> early = new java.util.ArrayList<String>();   // events that beat the page

    abstract boolean sheet();

    abstract String shared();

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (silent) return;
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setTextZoom(100);
        s.setGeolocationEnabled(false);
        web.setBackgroundColor(sheet() ? Color.TRANSPARENT : 0xFF16191A);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setVerticalScrollBarEnabled(false);
        web.addJavascriptInterface(new Bridge(), "Native");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return true;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                return r.getUrl().toString().startsWith(THUMB) ? thumb(r.getUrl().getQueryParameter("u")) : null;
            }
        });
        setContentView(web);
        Hub.SINKS.add(this);
        web.loadUrl("file:///android_asset/ui/index.html" + (sheet() ? "#sheet" : ""));
    }

    /** Loads previews natively (some sites refuse cross-origin images) and keeps them for offline use. */
    static WebResourceResponse thumb(String u) {
        File f = new File(App.me.getCacheDir(), "th" + Integer.toHexString(String.valueOf(u).hashCode()));
        try {
            if (!f.exists()) {
                if (u == null || !u.startsWith("http")) throw new Exception("url");
                HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
                c.setConnectTimeout(9000);
                c.setReadTimeout(12000);
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/130 Mobile Safari/537.36");
                InputStream i = c.getInputStream();
                File t = File.createTempFile("th", "t", App.me.getCacheDir());
                FileOutputStream o = new FileOutputStream(t);
                byte[] b = new byte[16384];
                int n, all = 0;
                while ((n = i.read(b)) > 0 && (all += n) < 6 << 20) o.write(b, 0, n);
                o.close();
                i.close();
                t.renameTo(f);
            }
            FileInputStream p = new FileInputStream(f);
            int a = p.read();
            p.close();
            String m = a == 0x89 ? "image/png" : a == 'R' ? "image/webp" : a == 'G' ? "image/gif" : "image/jpeg";
            return new WebResourceResponse(m, null, new FileInputStream(f));
        } catch (Exception e) {
            return new WebResourceResponse("image/png", null, new ByteArrayInputStream(new byte[0]));
        }
    }

    @Override
    public void event(String json) {
        if (loaded) js("N.on(" + json.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029") + ")");
        else early.add(json);
    }

    void js(String s) {
        if (web != null) web.evaluateJavascript(s, null);
    }

    @Override
    protected void onDestroy() {
        Hub.SINKS.remove(this);
        if (web != null) {
            web.removeJavascriptInterface("Native");
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (web == null) {
            finish();
            return;
        }
        web.evaluateJavascript("window.N?N.back():false", new ValueCallback<String>() {
            public void onReceiveValue(String v) {
                if (!"true".equals(v)) finish();
            }
        });
    }

    static boolean canStore() {
        return App.me.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    void enqueue(JSONArray a) throws Exception {
        if (canStore()) {
            Jobs.add(a);
            js("N.queued(" + a.length() + ")");
        } else {
            pending = a;
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE}, 7);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] g) {
        if (code != 7 || pending == null || p.length == 0) return;
        JSONArray a = pending;
        pending = null;
        try {
            if (!canStore()) toast("بدون إذن التخزين رح تنحفظ الملفات جوّا مجلد التطبيق");
            Jobs.add(a);
            js("N.queued(" + a.length() + ")");
        } catch (Exception e) {
            Engine.log("enqueue: " + e);
        }
    }

    void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    static JSONArray sites() {
        return new JSONArray(App.prefs().getStringSet("sites", new HashSet<String>()));
    }

    private final class Bridge {
        @JavascriptInterface
        public String boot() {
            JSONObject o = Hub.ev("boot", "sheet", sheet(), "shared", shared(), "settings", App.settings(), "jobs", Jobs.list(),
                    "state", Engine.state, "ver", Engine.ver, "pct", Engine.pct, "tab", String.valueOf(getIntent().getStringExtra("tab")),
                    "sites", sites(), "lic", License.info(), "app", Updater.info(),
                    "watch", Watch.list(), "music", MusicService.info());
            synchronized (Jobs.class) {
                return o.toString();
            }
        }

        @JavascriptInterface
        public String clip() {
            final String[] r = {""};
            final CountDownLatch l = new CountDownLatch(1);
            Hub.UI.post(new Runnable() {
                public void run() {
                    try {
                        ClipData c = ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).getPrimaryClip();
                        if (c != null && c.getItemCount() > 0) r[0] = String.valueOf(c.getItemAt(0).coerceToText(Screen.this));
                    } catch (Exception ignored) {
                    }
                    l.countDown();
                }
            });
            try {
                l.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
            return r[0];
        }

        @JavascriptInterface
        public String logs() {
            return Engine.logs();
        }

        @JavascriptInterface
        public void call(final String m, final String arg) {
            Hub.UI.post(new Runnable() {
                public void run() {
                    try {
                        handle(m, new JSONObject(arg));
                    } catch (Exception e) {
                        Engine.log("call " + m + ": " + e);
                    }
                }
            });
        }
    }

    private void handle(String m, JSONObject a) throws Exception {
        if ("up".equals(m)) {
            loaded = true;
            for (String e : early) event(e);
            early.clear();
        } else if ("analyze".equals(m)) Engine.analyze(a);
        else if ("enqueue".equals(m)) enqueue(a.getJSONArray("jobs"));
        else if ("act".equals(m)) {
            String k = a.getString("a");
            int id = a.getInt("id");
            if ("hide".equals(k) || "unhide".equals(k)) Jobs.vault(id, "hide".equals(k));
            else if ("mp3".equals(k)) Jobs.toMp3(id);
            else if ("play".equals(k)) {
                JSONObject j = Jobs.find(id);
                String m2 = j == null ? "" : Jobs.mime(j.optString("ext"));
                if (j == null || !new File(j.optString("path")).exists()) toast("الملف مو موجود، يمكن انحذف أو انتقل");
                else if (m2.startsWith("audio/")) MusicService.play(id);
                else if (m2.startsWith("video/")) startActivity(new Intent(this, PlayerActivity.class).putExtra("id", id));
                else handle("act", new JSONObject().put("id", id).put("a", "open"));
            } else if ("open".equals(k) || "share".equals(k)) {
                JSONObject j = Jobs.find(a.getInt("id"));
                Intent i = j == null ? null : Jobs.open(j, "share".equals(k));
                if (i == null) toast("الملف مو موجود، يمكن انحذف أو انتقل");
                else try {
                    startActivity(i);
                } catch (android.content.ActivityNotFoundException e) {
                    toast("ما في تطبيق يفتح هالنوع، جرّب VLC");
                }
            } else Jobs.act(a.getInt("id"), k);
        } else if ("settings".equals(m)) {
            final boolean px = !App.settings().optString("proxy").equals(a.optString("proxy"));
            App.prefs().edit().putString("s", a.toString()).commit();
            Later.arm();
            Jobs.pump();
            if (px) new Thread() {
                public void run() {
                    Engine.restart();
                }
            }.start();
        } else if ("update".equals(m)) Engine.update(false);
        else if ("boot".equals(m)) Engine.boot();
        else if ("license".equals(m)) License.check(a.has("code") ? a.getString("code") : null);
        else if ("appcheck".equals(m)) Updater.run(true, false);
        else if ("appget".equals(m)) Updater.run(true, true);
        else if ("appinstall".equals(m)) Updater.install();
        else if ("browse".equals(m)) startActivity(new Intent(this, BrowserActivity.class).putExtra("url", a.optString("url")));
        else if ("music".equals(m)) MusicService.cmd(a.getString("a"), a.optInt("to"));
        else if ("watch".equals(m)) Watch.add(a);
        else if ("unwatch".equals(m)) Watch.remove(a.getString("url"));
        else if ("watchnow".equals(m)) Watch.now();
        else if ("vault".equals(m)) {
            Intent k = ((android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE)).createConfirmDeviceCredentialIntent("الخزنة", "أكّد هويتك لتفتحها");
            if (k == null) toast("فعّل قفل الشاشة بالموبايل أول، لأن الخزنة بتنفتح فيه");
            else startActivityForResult(k, 9);
        }
        else if ("sendtext".equals(m)) startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, a.getString("text")), null));
        else if ("copy".equals(m)) {
            ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("", a.getString("text")));
        } else if ("login".equals(m)) startActivity(new Intent(this, LoginActivity.class).putExtra("url", a.getString("url")));
        else if ("logout".equals(m)) {
            LoginActivity.forget();
            js("N.resume([])");
        } else if ("close".equals(m)) {
            finish();
            overridePendingTransition(0, 0);
        } else if ("home".equals(m)) {
            startActivity(new Intent(this, MainActivity.class).putExtra("tab", "jobs").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            finish();
        } else if ("bar".equals(m) && !sheet()) {
            int c = Color.parseColor(a.getString("color"));
            boolean light = a.optBoolean("light");
            getWindow().setStatusBarColor(c);
            getWindow().setNavigationBarColor(light && android.os.Build.VERSION.SDK_INT < 26 ? Color.BLACK : c);
            getWindow().getDecorView().setSystemUiVisibility(light ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | 0x10 : 0);
            web.setBackgroundColor(c);
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent d) {
        if (code == 9 && result == RESULT_OK) js("N.vault(true)");
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (loaded) js("N.vault(false)");
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!silent && !License.ok()) License.check(null);
        if (loaded) js("N.resume(" + sites() + ")");
    }
}
