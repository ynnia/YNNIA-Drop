package com.ynnia.drop;

import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/**
 * One code, one phone. licenses.json in the repository holds only hashes: each code, and the phone it was bound to.
 * state: none | check | bad | used | wait (valid, not bound yet) | net | setup (list not published) | ok
 */
final class License {
    static String REPO = "ynnia/YNNIA-Drop";
    static String API = "https://api.github.com/repos/", RAW = "https://raw.githubusercontent.com/";
    private static final String ABC = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    static volatile String state = "none";
    private static volatile boolean ok;
    private static boolean busy;

    static boolean ok() {
        return ok;
    }

    static String sha(String s) {
        try {
            StringBuilder b = new StringBuilder();
            for (byte x : MessageDigest.getInstance("SHA-256").digest(s.getBytes("UTF-8"))) b.append(String.format("%02x", x & 255));
            return b.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** Stable for this app on this phone; a factory reset changes it. */
    static String device() {
        String h = sha("YNNIA-Drop-device|" + Settings.Secure.getString(App.me.getContentResolver(), Settings.Secure.ANDROID_ID));
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 10; i++) {
            if (i == 5) b.append('-');
            b.append(ABC.charAt(Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16) % 32));
        }
        return b.toString();
    }

    static String norm(String c) {
        return c.toUpperCase(java.util.Locale.US).replaceAll("[^A-Z0-9]", "");
    }

    private static String code() {
        return App.prefs().getString("lic", "");
    }

    private static String seal(String c) {
        return sha("ok|" + c + "|" + device());
    }

    static void load() {
        String c = code();
        ok = c.length() == 12 && seal(c).equals(App.prefs().getString("licok", ""));
        state = ok ? "ok" : c.length() == 12 ? "wait" : "none";
    }

    static JSONObject info() {
        String c = code();
        return Hub.ev("lic", "state", state, "ok", ok, "dev", device(), "tail", c.length() == 12 ? c.substring(8) : "");
    }

    private static void set(String s) {
        state = s;
        Hub.emit(info());
    }

    static String get(String url, String accept) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setUseCaches(false);
        c.setRequestProperty("User-Agent", "YNNIA-Drop");
        c.setRequestProperty("Accept", accept);
        int r = c.getResponseCode();
        if (r == 404) throw new java.io.FileNotFoundException(url);
        if (r != 200) throw new IOException("HTTP " + r);
        InputStream i = c.getInputStream();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = i.read(b)) > 0 && o.size() < 2 << 20) o.write(b, 0, n);
        i.close();
        return o.toString("UTF-8");
    }

    static String decide(JSONArray list, String code, String dev) {
        String h = sha("YNNIA-Drop|" + code);
        for (int i = 0; i < list.length(); i++) {
            JSONObject x = list.optJSONObject(i);
            if (x == null || !h.equals(x.optString("code"))) continue;
            String d = x.optString("device");
            return d.length() == 0 ? "wait" : d.equals(sha("YNNIA-Drop|" + dev)) ? "ok" : "used";
        }
        return "bad";
    }

    /** Looks a code up. A network problem never locks a phone that is already activated. */
    static void check(final String typed) {
        final String c = typed == null ? code() : norm(typed);
        if (c.length() != 12) {
            if (typed != null) set("bad");
            return;
        }
        synchronized (License.class) {
            if (busy) return;
            busy = true;
        }
        final String before = state;
        if (typed != null) set("check");
        new Thread("license") {
            public void run() {
                String r;
                try {
                    String j;
                    try {
                        j = get(API + REPO + "/contents/licenses.json", "application/vnd.github.raw+json");
                    } catch (IOException e) {
                        j = get(RAW + REPO + "/HEAD/licenses.json", "*/*");
                    }
                    r = decide(new JSONObject(j).getJSONArray("licenses"), c, device());
                } catch (java.io.FileNotFoundException e) {
                    r = "setup";
                } catch (Exception e) {
                    Engine.log("license: " + e);
                    r = "net";
                }
                synchronized (License.class) {
                    busy = false;
                }
                if ("ok".equals(r)) {
                    ok = true;
                    App.prefs().edit().putString("lic", c).putString("licok", seal(c)).putLong("licat", System.currentTimeMillis()).commit();
                } else if ("net".equals(r) || "setup".equals(r)) {
                    if (typed == null) r = before;       // keep whatever the screen already says
                } else {
                    ok = false;
                    if ("wait".equals(r)) App.prefs().edit().putString("lic", c).remove("licok").commit();
                    else App.prefs().edit().remove("lic").remove("licok").commit();
                    Jobs.pauseAll();
                }
                set(r);
                if (ok) Jobs.pump();
            }
        }.start();
    }

    /** Daily look, so a licence moved to another phone stops working on the old one. */
    static void refresh() {
        if (!ok || System.currentTimeMillis() - App.prefs().getLong("licat", 0) > 24L * 3600 * 1000) check(null);
    }
}
