package com.ynnia.drop;

import android.os.Build;
import android.system.Os;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Owns the bundled Python runtime: unpacking, the warm analysis process, and engine updates. */
final class Engine {
    static volatile String state = "boot";   // boot | unpack | start | ready | dead
    static volatile String ver = "";
    static volatile int pct = 0;
    private static final LinkedList<String> LOG = new LinkedList<String>();
    private static final LinkedHashMap<Integer, JSONObject> waiting = new LinkedHashMap<Integer, JSONObject>();
    private static Process serve;
    private static boolean updating, booting;

    static File root() {
        return new File(App.me.getNoBackupFilesDir(), "rt");
    }

    static File cookies() {
        return new File(App.me.getNoBackupFilesDir(), "cookies.txt");
    }

    static void log(String s) {
        synchronized (LOG) {
            LOG.add(s);
            while (LOG.size() > 120) LOG.removeFirst();
        }
    }

    static String logs() {
        StringBuilder b = new StringBuilder("Android " + Build.VERSION.RELEASE + " / " + Build.MODEL + " / "
                + Arrays.toString(Build.SUPPORTED_ABIS) + "\ncore " + ver + " / " + state + "\n");
        synchronized (LOG) {
            for (String s : LOG) b.append(s).append('\n');
        }
        return b.toString();
    }

    static void status(String s) {
        state = s;
        Hub.emit(Hub.ev("engine", "state", s, "ver", ver, "pct", pct));
    }

    static void boot() {
        synchronized (Engine.class) {
            if (booting) return;
            booting = true;
        }
        new Thread("engine") {
            public void run() {
                try {
                    unpack();
                    startServe();
                    autoUpdate();
                } catch (Throwable e) {
                    log("boot: " + android.util.Log.getStackTraceString(e));
                    status("dead");
                    failWaiting();
                } finally {
                    booting = false;
                }
            }
        }.start();
    }

    private static void unpack() throws Exception {
        File r = root(), ok = new File(r, "ok");
        String b = String.valueOf(App.me.getPackageManager().getPackageInfo(App.me.getPackageName(), 0).lastUpdateTime);
        if (ok.exists() && b.equals(App.prefs().getString("rt", ""))) return;
        pct = 0;
        status("unpack");
        wipe(r);
        r.mkdirs();
        long total = Math.max(1, App.me.getAssets().openFd("rt.zip").getLength()), seen = 0;
        ZipInputStream z = new ZipInputStream(new java.io.BufferedInputStream(App.me.getAssets().open("rt.zip"), 1 << 16));
        byte[] buf = new byte[1 << 16];
        String base = r.getCanonicalPath() + File.separator;
        ZipEntry e;
        while ((e = z.getNextEntry()) != null) {
            File f = new File(r, e.getName());
            if (!f.getCanonicalPath().startsWith(base)) throw new IOException("bad entry " + e.getName());
            if (e.isDirectory()) {
                f.mkdirs();
                continue;
            }
            f.getParentFile().mkdirs();
            long packed = e.getCompressedSize();
            OutputStream o = new FileOutputStream(f);
            int n;
            while ((n = z.read(buf)) > 0) o.write(buf, 0, n);
            o.close();
            seen += Math.max(0, packed);
            int p = (int) Math.min(99, seen * 100 / total);
            if (p != pct) {
                pct = p;
                status("unpack");
            }
        }
        z.close();
        BufferedReader l = new BufferedReader(new InputStreamReader(new FileInputStream(new File(r, "links.txt")), "UTF-8"));
        String s;
        while ((s = l.readLine()) != null) {
            String[] a = s.split("\t");
            if (a.length != 2) continue;
            File f = new File(r, a[0]);
            f.getParentFile().mkdirs();
            Os.symlink(a[1], f.getAbsolutePath());
        }
        l.close();
        App.prefs().edit().putString("rt", b).remove("pk").commit();
        new FileOutputStream(ok).close();
    }

    /** Deletes a folder inside this app's own storage without ever following links. */
    static void wipe(File f) {
        try {
            if (!android.system.OsConstants.S_ISLNK(Os.lstat(f.getPath()).st_mode)) {
                File[] c = f.listFiles();
                if (c != null) for (File x : c) wipe(x);
            }
        } catch (Exception ignored) {
        }
        f.delete();
    }

    static File pkgs() {
        String p = App.prefs().getString("pk", "");
        File f = new File(root(), p);
        return p.length() > 0 && new File(f, "yt_dlp").isDirectory() ? f : new File(root(), "pk");
    }

    static Process python(String... args) throws Exception {
        File r = root();
        String lib = App.me.getApplicationInfo().nativeLibraryDir;
        List<String> c = new ArrayList<String>();
        c.add(lib + "/libpython.so");
        c.add(r + "/core.py");
        c.addAll(Arrays.asList(args));
        ProcessBuilder b = new ProcessBuilder(c);
        File tmp = App.me.getCacheDir();
        tmp.mkdirs();
        JSONObject cfg = new JSONObject().put("cache", new File(tmp, "yt").getPath()).put("ffmpeg", lib + "/libffmpeg.so")
                .put("qjs", lib + "/libqjs.so").put("python", lib + "/libpython.so").put("cookies", cookies().getPath())
                .put("proxy", App.settings().optString("proxy"));
        Map<String, String> e = b.environment();
        e.put("LD_LIBRARY_PATH", r + "/py/usr/lib:" + r + "/ff/usr/lib");
        e.put("SSL_CERT_FILE", r + "/py/usr/etc/tls/cert.pem");
        e.put("PYTHONHOME", r + "/py/usr");
        e.put("PYTHONPATH", pkgs().getPath());
        e.put("PYTHONUTF8", "1");
        e.put("HOME", App.me.getFilesDir().getPath());
        e.put("TMPDIR", tmp.getPath());
        e.put("PATH", System.getenv("PATH") + ":" + lib);
        e.put("NZ_CFG", cfg.toString());
        b.directory(tmp);
        final Process p = b.start();
        new Thread("py-err") {
            public void run() {
                try {
                    BufferedReader q = new BufferedReader(new InputStreamReader(p.getErrorStream(), "UTF-8"));
                    String s;
                    while ((s = q.readLine()) != null) log(s);
                } catch (IOException ignored) {
                }
            }
        }.start();
        return p;
    }

    static void kill(Process p) {
        if (p == null) return;
        try {
            p.getOutputStream().close();     // core.py takes its whole process group down when stdin closes
        } catch (IOException ignored) {
        }
        try {
            Thread.sleep(200);
        } catch (InterruptedException ignored) {
        }
        p.destroy();
    }

    /** Requests with a negative id belong to the channel watcher, the rest to the screens. */
    private static void deliver(JSONObject o) {
        if (o.optInt("id") < 0) Watch.result(o);
        else Hub.emit(o);
    }

    private static void failWaiting() {
        synchronized (waiting) {
            for (Integer i : waiting.keySet()) deliver(Hub.ev("fail", "id", i, "code", "engine", "msg", "engine stopped"));
            waiting.clear();
        }
    }

    private static void startServe() throws Exception {
        status("start");
        final Process p = python("serve");
        synchronized (waiting) {
            serve = p;
        }
        new Thread("serve") {
            public void run() {
                try {
                    BufferedReader q = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
                    String s;
                    while ((s = q.readLine()) != null) {
                        JSONObject o = new JSONObject(s);
                        if ("ready".equals(o.optString("t"))) {
                            ver = o.optString("ver");
                            synchronized (waiting) {
                                status("ready");
                                for (JSONObject w : waiting.values()) send(w);
                            }
                            continue;
                        }
                        synchronized (waiting) {
                            waiting.remove(o.optInt("id"));
                        }
                        deliver(o);
                    }
                } catch (Exception e) {
                    log("serve: " + e);
                }
                synchronized (waiting) {
                    if (serve != p) return;      // replaced on purpose
                    serve = null;
                }
                status("dead");
                failWaiting();
            }
        }.start();
    }

    private static void send(JSONObject r) {
        try {
            OutputStream o = serve.getOutputStream();
            o.write((r.toString() + "\n").getBytes("UTF-8"));
            o.flush();
        } catch (Exception e) {
            log("send: " + e);
        }
    }

    static void analyze(JSONObject r) {
        if (!License.ok()) {
            Hub.emit(License.info());
            return;
        }
        synchronized (waiting) {
            waiting.put(r.optInt("id"), r);
            if ("ready".equals(state) && serve != null) {
                send(r);
                return;
            }
        }
        if ("dead".equals(state)) boot();
    }

    static void restart() {
        Process old;
        synchronized (waiting) {
            old = serve;
            serve = null;
        }
        kill(old);
        try {
            startServe();
        } catch (Exception e) {
            log("restart: " + e);
            status("dead");
        }
    }

    private static void autoUpdate() {
        long last = App.prefs().getLong("upd", 0);
        if (Updater.auto() && System.currentTimeMillis() - last > 36L * 3600 * 1000) update(true);
    }

    static void update(final boolean quiet) {
        synchronized (Engine.class) {
            if (updating) return;
            updating = true;
        }
        new Thread("update") {
            public void run() {
                try {
                    for (int i = 0; i < 100 && ver.length() == 0; i++) Thread.sleep(200);
                    Process p = python("update", root().getPath(), ver);
                    BufferedReader q = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
                    String s;
                    while ((s = q.readLine()) != null) {
                        JSONObject o = new JSONObject(s);
                        String st = o.optString("state");
                        if ("ok".equals(st)) {
                            File old = pkgs();
                            App.prefs().edit().putString("pk", new File(o.getString("dir")).getName()).commit();
                            restart();
                            if (!old.equals(pkgs()) && old.getName().startsWith("y-") && !Jobs.busy()) wipe(old);
                        }
                        if (!"fail".equals(st) && !"get".equals(st))
                            App.prefs().edit().putLong("upd", System.currentTimeMillis()).apply();
                        o.put("quiet", quiet);
                        Hub.emit(o);
                    }
                    p.waitFor();      // also keeps the process object, and so its stdin, alive until here
                } catch (Exception e) {
                    log("update: " + e);
                    Hub.emit(Hub.ev("upd", "state", "fail", "quiet", quiet, "msg", String.valueOf(e)));
                } finally {
                    updating = false;
                }
            }
        }.start();
    }
}
