package com.ynnia.drop;

import android.content.Context;
import android.content.Intent;
import android.media.MediaScannerConnection;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** The download queue. Every job is one JSON object; its "state" is queue | run | pause | done | err. */
final class Jobs {
    static final List<JSONObject> ALL = new ArrayList<JSONObject>();   // newest first
    private static final Map<Integer, Process> RUN = new HashMap<Integer, Process>();
    private static final HashSet<Integer> LIVE = new HashSet<Integer>();
    private static int next = 1;

    static File store() {
        return new File(App.me.getFilesDir(), "jobs.json");
    }

    static synchronized void load() {
        try {
            JSONArray a = new JSONArray(read(store()));
            for (int i = 0; i < a.length(); i++) {
                JSONObject j = a.getJSONObject(i);
                if ("run".equals(j.optString("state")) || "queue".equals(j.optString("state"))) j.put("state", "pause");
                next = Math.max(next, j.getInt("id") + 1);
                ALL.add(j);
            }
        } catch (Exception ignored) {
        }
    }

    static synchronized void save() {
        try {
            File t = new File(store().getPath() + ".t");
            FileOutputStream o = new FileOutputStream(t);
            o.write(new JSONArray(ALL).toString().getBytes("UTF-8"));
            o.close();
            t.renameTo(store());
        } catch (Exception e) {
            Engine.log("save: " + e);
        }
    }

    static String read(File f) throws Exception {
        FileInputStream i = new FileInputStream(f);
        byte[] b = new byte[(int) f.length()];
        int n = 0, r;
        while (n < b.length && (r = i.read(b, n, b.length - n)) > 0) n += r;
        i.close();
        return new String(b, 0, n, "UTF-8");
    }

    static synchronized JSONArray list() {
        JSONArray a = new JSONArray();
        for (JSONObject j : ALL) a.put(j);
        return a;
    }

    static synchronized JSONObject find(int id) {
        for (JSONObject j : ALL) if (j.optInt("id") == id) return j;
        return null;
    }

    static synchronized boolean busy() {
        for (JSONObject j : ALL) {
            String s = j.optString("state");
            if ("run".equals(s) || "queue".equals(s)) return true;
        }
        return !LIVE.isEmpty();
    }

    static synchronized JSONObject current() {
        for (int i = ALL.size() - 1; i >= 0; i--) if ("run".equals(ALL.get(i).optString("state"))) return ALL.get(i);
        return null;
    }

    static synchronized int count(String state) {
        int n = 0;
        for (JSONObject j : ALL) if (state.equals(j.optString("state"))) n++;
        return n;
    }

    static void changed(JSONObject j) {
        Hub.emit(Hub.ev("job", "job", j));
        DownloadService.poke();
    }

    static File outDir() {
        String n = App.settings().optString("dir", "YNNIA Drop").replaceAll("[\\\\:*?\"<>|\\p{Cntrl}]", "").replace("..", "").trim();
        File pub = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), n);
        if ((pub.isDirectory() || pub.mkdirs()) && pub.canWrite()) return pub;
        return App.me.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
    }

    static void add(JSONArray a) throws Exception {
        if (!License.ok()) return;
        synchronized (Jobs.class) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject j = a.getJSONObject(i);
                j.put("id", next++).put("state", "queue").put("time", System.currentTimeMillis());
                ALL.add(0, j);
            }
            save();
        }
        Hub.emit(Hub.ev("jobs", "jobs", list()));
        wake();
    }

    static void wake() {
        Intent i = new Intent(App.me, DownloadService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26)
                Context.class.getMethod("startForegroundService", Intent.class).invoke(App.me, i);
            else App.me.startService(i);
        } catch (Exception e) {
            Engine.log("service: " + e);
        }
        pump();
    }

    static boolean netOk() {
        if (!App.settings().optBoolean("wifi")) return true;
        ConnectivityManager c = (ConnectivityManager) App.me.getSystemService(Context.CONNECTIVITY_SERVICE);
        return c.getActiveNetworkInfo() != null && !c.isActiveNetworkMetered();
    }

    /** Starts as many queued jobs as the settings allow. */
    static void pump() {
        if (!License.ok()) return;
        if ("boot".equals(Engine.state) || "unpack".equals(Engine.state)) return;   // the service ticks and retries
        if (!netOk()) return;
        int par = Math.max(1, App.settings().optInt("par", 2));
        List<JSONObject> go = new ArrayList<JSONObject>();
        synchronized (Jobs.class) {
            for (int i = ALL.size() - 1; i >= 0 && LIVE.size() < par; i--) {
                JSONObject j = ALL.get(i);
                if (!"queue".equals(j.optString("state")) || LIVE.contains(j.optInt("id"))) continue;
                LIVE.add(j.optInt("id"));
                put(j, "state", "run", "stage", "");
                go.add(j);
            }
        }
        for (final JSONObject j : go) {
            changed(j);
            new Thread("job-" + j.optInt("id")) {
                public void run() {
                    work(j);
                }
            }.start();
        }
    }

    static void put(JSONObject j, Object... kv) {
        synchronized (Jobs.class) {
            try {
                for (int i = 0; i < kv.length; i += 2) j.put((String) kv[i], kv[i + 1]);
            } catch (Exception ignored) {
            }
        }
    }

    private static void wipeTmp(JSONObject j) {
        String t = j.optString("tmp");
        if (t.contains("/.tmp/")) Engine.wipe(new File(t));
    }

    private static void work(JSONObject j) {
        int id = j.optInt("id");
        boolean ended = false;
        try {
            if (j.optString("tmp").length() == 0) {
                File o = outDir();
                put(j, "out", o.getPath(), "tmp", new File(o, ".tmp/" + id + "-" + j.optLong("time")).getPath());
                new File(o, ".tmp").mkdirs();
                new File(o, ".tmp/.nomedia").createNewFile();
            }
            put(j, "opts", App.settings());
            File f = new File(App.me.getCacheDir(), "job" + id + ".json");
            FileOutputStream o = new FileOutputStream(f);
            String body;
            synchronized (Jobs.class) {
                body = j.toString();
            }
            o.write(body.getBytes("UTF-8"));
            o.close();
            Process p = Engine.python("download", f.getPath());
            synchronized (Jobs.class) {
                RUN.put(id, p);
            }
            if (!"run".equals(j.optString("state"))) Engine.kill(p);      // paused while starting
            BufferedReader q = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String s;
            while ((s = q.readLine()) != null) {
                JSONObject e = new JSONObject(s);
                String t = e.optString("t");
                boolean done = "done".equals(t);
                if (!done && !"run".equals(j.optString("state"))) continue;
                if (done && "gone".equals(j.optString("state"))) {
                    new File(e.optString("path")).delete();
                    continue;
                }
                if ("prog".equals(t)) {
                    put(j, "got", e.optLong("got"), "total", e.optLong("total"), "speed", e.optLong("speed"), "eta", e.optLong("eta"), "stage", "");
                } else if ("stage".equals(t)) {
                    put(j, "stage", e.optString("s"), "speed", 0, "eta", 0);
                } else if ("meta".equals(t)) {
                    if (j.optString("title").length() == 0) put(j, "title", e.optString("title"));
                    if (j.optString("thumb").length() == 0 && !e.isNull("thumb")) put(j, "thumb", e.optString("thumb"));
                    if (e.optInt("res") > 0) put(j, "res", e.optInt("res"));
                    put(j, "dur", e.optDouble("dur", 0));
                } else if (done) {
                    ended = true;
                    put(j, "state", "done", "path", e.optString("path"), "size", e.optLong("size"), "ext", e.optString("ext"),
                            "stage", "", "speed", 0, "end", System.currentTimeMillis());
                    scan(j);
                } else if ("err".equals(t)) {
                    ended = true;
                    put(j, "state", "err", "code", e.optString("code"), "msg", e.optString("msg"), "speed", 0, "stage", "");
                }
                changed(j);
            }
            p.waitFor();
            f.delete();
            if (!ended && "run".equals(j.optString("state")))
                put(j, "state", "err", "code", "engine", "msg", "engine stopped (" + p.exitValue() + ")", "speed", 0);
        } catch (Exception e) {
            Engine.log("job: " + android.util.Log.getStackTraceString(e));
            if ("run".equals(j.optString("state"))) put(j, "state", "err", "code", "engine", "msg", String.valueOf(e), "speed", 0);
        } finally {
            boolean gone;
            synchronized (Jobs.class) {
                RUN.remove(id);
                LIVE.remove(id);
                gone = !ALL.contains(j);
            }
            if (gone) wipeTmp(j);
            save();
            if (!gone) {
                changed(j);
                if (ended || "err".equals(j.optString("state"))) DownloadService.finished(j);
            }
            pump();
        }
    }

    static String mime(String ext) {
        if ("mp4".equals(ext)) return "video/mp4";
        if ("mkv".equals(ext)) return "video/x-matroska";
        if ("webm".equals(ext)) return "video/webm";
        if ("m4a".equals(ext)) return "audio/mp4";
        if ("mp3".equals(ext)) return "audio/mpeg";
        if ("opus".equals(ext) || "ogg".equals(ext)) return "audio/ogg";
        return "*/*";
    }

    static void scan(final JSONObject j) {
        MediaScannerConnection.scanFile(App.me, new String[]{j.optString("path")}, new String[]{mime(j.optString("ext"))},
                new MediaScannerConnection.OnScanCompletedListener() {
                    public void onScanCompleted(String path, Uri uri) {
                        if (uri != null) {
                            put(j, "uri", uri.toString());
                            save();
                        }
                    }
                });
    }

    static Intent open(JSONObject j, boolean share) {
        String u = j.optString("uri");
        if (u.length() == 0 || !new File(j.optString("path")).exists()) return null;
        Uri uri = Uri.parse(u);
        Intent i;
        if (share) {
            i = new Intent(Intent.ACTION_SEND).setType(mime(j.optString("ext"))).putExtra(Intent.EXTRA_STREAM, uri);
            i.setClipData(android.content.ClipData.newRawUri("", uri));
        } else i = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime(j.optString("ext")));
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (share) i = Intent.createChooser(i, null);
        return i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    private static void stop(int id) {
        final Process p;
        synchronized (Jobs.class) {
            p = RUN.get(id);
        }
        if (p != null) new Thread() {
            public void run() {
                Engine.kill(p);
            }
        }.start();
    }

    static void act(int id, String a) {
        JSONObject j = find(id);
        if (j == null) return;
        String s = j.optString("state");
        if ("pause".equals(a) && ("run".equals(s) || "queue".equals(s))) {
            put(j, "state", "pause", "speed", 0);
            stop(id);
        } else if ("resume".equals(a) && ("pause".equals(s) || "err".equals(s))) {
            if (!License.ok()) return;
            if ("err".equals(s)) put(j, "retry", true);       // re-read the page: old media links may have expired
            put(j, "state", "queue", "msg", "", "stage", "");
            save();
            changed(j);
            wake();
            return;
        } else if ("remove".equals(a) || "delete".equals(a)) {
            boolean live;
            synchronized (Jobs.class) {
                ALL.remove(j);
                live = LIVE.contains(id);
            }
            put(j, "state", "gone");
            if (live) stop(id);
            else if (!"done".equals(s)) wipeTmp(j);
            if ("delete".equals(a) && "done".equals(s)) {
                new File(j.optString("path")).delete();
                MediaScannerConnection.scanFile(App.me, new String[]{j.optString("path")}, null, null);
            }
            save();
            Hub.emit(Hub.ev("jobs", "jobs", list()));
            DownloadService.poke();
            return;
        }
        save();
        changed(j);
    }

    static void pauseAll() {
        List<JSONObject> c;
        synchronized (Jobs.class) {
            c = new ArrayList<JSONObject>(ALL);
        }
        for (JSONObject j : c) act(j.optInt("id"), "pause");
    }
}
