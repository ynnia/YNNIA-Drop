package com.ynnia.drop;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.net.ConnectivityManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/**
 * Follows the repository's latest GitHub release.
 * state: idle | check | none | avail | get | ready | fail
 */
final class Updater {
    static volatile String state = "idle", ver = "", notes = "";
    static volatile int pct;
    private static volatile String url = "", digest = "";
    private static volatile long bytes;
    private static File apk;
    private static boolean busy;

    static boolean auto() {
        return App.settings().optBoolean("appupd", true);
    }

    static JSONObject info() {
        return Hub.ev("app", "state", state, "ver", ver, "pct", pct, "size", bytes, "mine", mine(), "notes", notes);
    }

    private static void set(String s) {
        state = s;
        Hub.emit(info());
    }

    static String mine() {
        try {
            return App.me.getPackageManager().getPackageInfo(App.me.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    static boolean newer(String a, String b) {
        String[] x = a.replaceAll("[^0-9.]", "").split("\\."), y = b.replaceAll("[^0-9.]", "").split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length && x[i].length() > 0 ? Integer.parseInt(x[i]) : 0, q = i < y.length && y[i].length() > 0 ? Integer.parseInt(y[i]) : 0;
            if (p != q) return p > q;
        }
        return false;
    }

    static void onStart() {
        if (auto() && System.currentTimeMillis() - App.prefs().getLong("appat", 0) > 6L * 3600 * 1000) run(false, false);
    }

    /** manual: the person pressed a button. fetch: download even on mobile data. */
    static void run(final boolean manual, final boolean fetch) {
        synchronized (Updater.class) {
            if (busy) return;
            busy = true;
        }
        new Thread("app-update") {
            public void run() {
                try {
                    if (!"avail".equals(state) || !fetch) {
                        if (manual) set("check");
                        find();
                        App.prefs().edit().putLong("appat", System.currentTimeMillis()).apply();
                    }
                    if (!newer(ver, mine())) {
                        set("none");
                        return;
                    }
                    ConnectivityManager c = (ConnectivityManager) App.me.getSystemService(Context.CONNECTIVITY_SERVICE);
                    if (!fetch && (!auto() || c.isActiveNetworkMetered())) {
                        set("avail");
                        return;
                    }
                    download();
                    set("ready");
                } catch (java.io.FileNotFoundException e) {
                    set("none");          // nothing published yet
                } catch (Exception e) {
                    Engine.log("app update: " + e);
                    set(manual || fetch ? "fail" : "idle");
                } finally {
                    synchronized (Updater.class) {
                        busy = false;
                    }
                }
            }
        }.start();
    }

    private static void find() throws Exception {
        JSONObject r = new JSONObject(License.get(License.API + License.REPO + "/releases/latest", "application/vnd.github+json"));
        JSONArray a = r.getJSONArray("assets");
        url = "";
        for (int i = 0; i < a.length(); i++) {
            JSONObject x = a.getJSONObject(i);
            if (!x.getString("name").endsWith(".apk")) continue;
            url = x.getString("browser_download_url");
            bytes = x.optLong("size");
            digest = x.optString("digest");
            ver = r.getString("tag_name").replaceAll("[^0-9.]", "");
            notes = r.isNull("body") ? "" : r.optString("body");
            break;
        }
        if (url.length() == 0) throw new java.io.FileNotFoundException("no apk in release");
    }

    private static String hash(File f) throws Exception {
        MessageDigest m = MessageDigest.getInstance("SHA-256");
        InputStream i = new java.io.FileInputStream(f);
        byte[] b = new byte[1 << 16];
        int n;
        while ((n = i.read(b)) > 0) m.update(b, 0, n);
        i.close();
        StringBuilder s = new StringBuilder("sha256:");
        for (byte x : m.digest()) s.append(String.format("%02x", x & 255));
        return s.toString();
    }

    private static void download() throws Exception {
        File dir = new File(App.me.getCacheDir(), "update"), f = new File(dir, "YNNIA-Drop-" + ver + ".apk");
        if (!f.exists() || f.length() != bytes) {
            File[] old = dir.listFiles();
            if (old != null) for (File o : old) o.delete();
            dir.mkdirs();
            pct = 0;
            set("get");
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "YNNIA-Drop");
            InputStream i = c.getInputStream();
            File t = new File(dir, "part");
            FileOutputStream o = new FileOutputStream(t);
            byte[] b = new byte[1 << 16];
            long got = 0;
            int n;
            while ((n = i.read(b)) > 0) {
                o.write(b, 0, n);
                got += n;
                int p = (int) (got * 100 / Math.max(1, bytes));
                if (p != pct) {
                    pct = p;
                    set("get");
                }
            }
            o.close();
            i.close();
            if (got != bytes) throw new Exception("incomplete " + got + "/" + bytes);
            if (!t.renameTo(f)) throw new Exception("rename");
        }
        PackageInfo p = App.me.getPackageManager().getPackageArchiveInfo(f.getPath(), 0);
        boolean good = p != null && App.me.getPackageName().equals(p.packageName)
                && p.versionCode > App.me.getPackageManager().getPackageInfo(App.me.getPackageName(), 0).versionCode
                && (!digest.startsWith("sha256:") || digest.equals(hash(f)));
        if (!good) {
            f.delete();
            throw new Exception("update file rejected");
        }
        apk = f;
    }

    static void install() {
        if (apk != null && apk.exists()) Installer.start(apk);
        else run(true, true);
    }
}
