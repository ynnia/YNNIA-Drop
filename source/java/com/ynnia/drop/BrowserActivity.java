package com.ynnia.drop;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

/** Browse any site and hand the page, or a media link it loaded, to the quality sheet. */
public class BrowserActivity extends Activity {
    private static final Pattern MEDIA = Pattern.compile("\\.(m3u8|mpd|mp4|webm|m4a|mp3)$", Pattern.CASE_INSENSITIVE);
    private final LinkedHashSet<String> found = new LinkedHashSet<String>();
    private WebView web;
    private EditText bar;
    private TextView get;

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable round(int color, int r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(r));
        return g;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        bar = new EditText(this);
        bar.setSingleLine(true);
        bar.setTextSize(14);
        bar.setTextColor(0xFFE6EBE9);
        bar.setHintTextColor(0xFF9BA6A3);
        bar.setHint("عنوان الموقع أو كلمة بحث");
        bar.setBackground(round(0xFF2A3031, 12));
        bar.setPadding(dp(14), dp(9), dp(14), dp(9));
        bar.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        bar.setImeOptions(EditorInfo.IME_ACTION_GO);
        bar.setTextDirection(View.TEXT_DIRECTION_LTR);
        bar.setSelectAllOnFocus(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(dp(10), dp(8), dp(10), dp(8));
        root.addView(bar, lp);
        final ProgressBar pr = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        root.addView(pr, new LinearLayout.LayoutParams(-1, dp(3)));
        FrameLayout f = new FrameLayout(this);
        web = new WebView(this);
        f.addView(web, new FrameLayout.LayoutParams(-1, -1));
        get = new TextView(this);
        get.setText("نزّل");
        get.setTextColor(0xFFFFFFFF);
        get.setTextSize(16);
        get.setGravity(Gravity.CENTER);
        get.setPadding(dp(26), dp(13), dp(26), dp(13));
        get.setBackground(round(0xFF1F7D50, 26));
        get.setElevation(dp(6));
        FrameLayout.LayoutParams gp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        gp.bottomMargin = dp(22);
        f.addView(get, gp);
        root.addView(f, new LinearLayout.LayoutParams(-1, 0, 1));
        root.setFitsSystemWindows(true);
        setContentView(root);

        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setUseWideViewPort(true);
        web.getSettings().setLoadWithOverviewMode(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView v, int p) {
                pr.setProgress(p);
                pr.setVisibility(p < 100 ? View.VISIBLE : View.INVISIBLE);
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String u) {
                return !u.startsWith("http");
            }

            @Override
            public void onPageStarted(WebView v, String u, Bitmap i) {
                found.clear();
                label();
            }

            @Override
            public void doUpdateVisitedHistory(WebView v, String u, boolean r) {
                if (!bar.hasFocus()) bar.setText(u);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                final String u = r.getUrl().toString(), p = r.getUrl().getPath();
                if (p != null && u.startsWith("http") && MEDIA.matcher(p).find()) Hub.UI.post(new Runnable() {
                    public void run() {
                        if (found.size() < 25 && found.add(u)) label();
                    }
                });
                return null;
            }
        });
        bar.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView t, int a, KeyEvent e) {
                go(bar.getText().toString().trim());
                return true;
            }
        });
        get.setOnClickListener(new View.OnClickListener() {
            public void onClick(View x) {
                choose();
            }
        });
        String u = getIntent().getStringExtra("url");
        go(u == null || u.length() == 0 ? "https://www.google.com/" : u);
    }

    private void label() {
        get.setText(found.isEmpty() ? "نزّل" : "نزّل (" + found.size() + ")");
    }

    private void go(String t) {
        if (t.length() == 0) return;
        if (!t.matches("(?i)https?://.*")) t = t.matches("\\S+\\.\\S{2,}") ? "https://" + t : "https://www.google.com/search?q=" + Uri.encode(t);
        bar.clearFocus();
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(bar.getWindowToken(), 0);
        web.loadUrl(t);
    }

    private void choose() {
        final String page = web.getUrl();
        if (page == null) return;
        if (found.isEmpty()) {
            ShareActivity.open(this, page);
            return;
        }
        final List<String> l = new ArrayList<String>(), n = new ArrayList<String>();
        l.add(page);
        n.add("فيديو هالصفحة (الأفضل)");
        for (String u : found) {
            l.add(u);
            String s = Uri.parse(u).getLastPathSegment();
            n.add((u.toLowerCase().contains(".m3u8") || u.toLowerCase().contains(".mpd") ? "بث: " : "ملف: ") + (s != null && s.length() > 34 ? s.substring(s.length() - 34) : s));
        }
        new AlertDialog.Builder(this).setTitle("شو بدك تنزّل؟").setItems(n.toArray(new String[0]), new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int i) {
                ShareActivity.open(BrowserActivity.this, l.get(i));
            }
        }).show();
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
        web.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
    }

    @Override
    protected void onDestroy() {
        web.destroy();
        super.onDestroy();
    }
}
