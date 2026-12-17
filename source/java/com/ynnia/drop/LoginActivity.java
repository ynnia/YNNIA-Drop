package com.ynnia.drop;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.webkit.CookieManager;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.FileOutputStream;
import java.util.HashSet;
import java.util.Set;

/** The site's own sign-in page. Cookies stay in this app's private storage and go only to the engine. */
public class LoginActivity extends Activity {
    private WebView web;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        final String url = getIntent().getStringExtra("url");
        setTitle(Uri.parse(url).getHost());
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String u) {
                return !u.startsWith("http");
            }

            @Override
            public void onPageStarted(WebView v, String u, android.graphics.Bitmap i) {
                setTitle(Uri.parse(u).getHost());
            }
        });
        setContentView(web);
        web.loadUrl(url);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu m) {
        m.add("تم، احفظ").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem i) {
        Set<String> s = new HashSet<String>(App.prefs().getStringSet("sites", new HashSet<String>()));
        s.add(getIntent().getStringExtra("url"));
        App.prefs().edit().putStringSet("sites", s).commit();
        export(s);
        finish();
        return true;
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        web.destroy();
        super.onDestroy();
    }

    static void export(Set<String> sites) {
        StringBuilder b = new StringBuilder("# Netscape HTTP Cookie File\n");
        long exp = System.currentTimeMillis() / 1000 + 180L * 86400;
        for (String u : sites) {
            String c = CookieManager.getInstance().getCookie(u);
            if (c == null) continue;
            String h = Uri.parse(u).getHost().replaceFirst("^(www|m|mobile)\\.", "");
            for (String p : c.split(";\\s*")) {
                int e = p.indexOf('=');
                if (e > 0) b.append('.').append(h).append("\tTRUE\t/\tTRUE\t").append(exp).append('\t')
                        .append(p.substring(0, e).trim()).append('\t').append(p.substring(e + 1)).append('\n');
            }
        }
        try {
            FileOutputStream o = new FileOutputStream(Engine.cookies());
            o.write(b.toString().getBytes("UTF-8"));
            o.close();
        } catch (Exception e) {
            Engine.log("cookies: " + e);
        }
    }

    static void forget() {
        CookieManager.getInstance().removeAllCookies(null);
        CookieManager.getInstance().flush();
        App.prefs().edit().remove("sites").commit();
        Engine.cookies().delete();
    }
}
