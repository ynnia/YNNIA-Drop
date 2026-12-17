package com.ynnia.drop;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Followed channels and playlists: new uploads are queued with the quality chosen for each one. */
final class Watch {
    static volatile boolean active;
    private static JSONObject answer;
    private static CountDownLatch latch;
    private static int seq = -1;

    static synchronized JSONArray all() {
        try {
            return new JSONArray(App.prefs().getString("watch", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private static synchronized void save(JSONArray a) {
        App.prefs().edit().putString("watch", a.toString()).commit();
    }

    /** What the screens need: everything but the long lists of known videos. */
    static JSONArray list() {
        JSONArray a = all(), r = new JSONArray();
        for (int i = 0; i < a.length(); i++) {
            JSONObject x = a.optJSONObject(i);
            x.remove("seen");
            r.put(x);
        }
        return r;
    }

    private static void tell() {
        Hub.emit(Hub.ev("watch", "list", list(), "active", active));
    }

    static synchronized void add(JSONObject w) throws Exception {
        JSONArray a = all(), r = new JSONArray();
        for (int i = 0; i < a.length(); i++) if (!a.getJSONObject(i).getString("url").equals(w.getString("url"))) r.put(a.get(i));
        save(r.put(w.put("last", System.currentTimeMillis())));
        tell();
        Later.arm();
    }

    static synchronized void remove(String url) throws Exception {
        JSONArray a = all(), r = new JSONArray();
        for (int i = 0; i < a.length(); i++) if (!a.getJSONObject(i).getString("url").equals(url)) r.put(a.get(i));
        save(r);
        tell();
        Later.arm();
    }

    static long due() {
        JSONArray a = all();
        long n = Long.MAX_VALUE, h = Math.max(1, App.settings().optInt("watchh", 12)) * 3600000L;
        for (int i = 0; i < a.length(); i++) n = Math.min(n, a.optJSONObject(i).optLong("last") + h);
        return n;
    }

    static void result(JSONObject o) {
        synchronized (Watch.class) {
            if (latch == null || o.optInt("id") != seq) return;
            answer = o;
            latch.countDown();
        }
    }

    static void now() {
        synchronized (Watch.class) {
            if (active || all().length() == 0) return;
            active = true;
        }
        tell();
        Jobs.wake();
        new Thread("watch") {
            public void run() {
                try {
                    JSONArray a = all();
                    for (int i = 0; i < a.length(); i++) one(a.getJSONObject(i));
                } catch (Exception e) {
                    Engine.log("watch: " + e);
                } finally {
                    active = false;
                    tell();
                    Later.arm();
                    DownloadService.poke();
                }
            }
        }.start();
    }

    private static void one(JSONObject w) throws Exception {
        CountDownLatch l = new CountDownLatch(1);
        int id;
        synchronized (Watch.class) {
            latch = l;
            answer = null;
            id = --seq;
        }
        Engine.analyze(new JSONObject().put("id", id).put("url", w.getString("url")).put("playlist", true));
        boolean got = l.await(150, TimeUnit.SECONDS);
        JSONObject info = got && answer != null ? answer.optJSONObject("info") : null;
        JSONArray items = info == null ? null : info.optJSONArray("items"), seen = w.optJSONArray("seen"), jobs = new JSONArray(), keep = new JSONArray();
        HashSet<String> old = new HashSet<String>();
        for (int i = 0; seen != null && i < seen.length(); i++) old.add(seen.getString(i));
        if (items != null) {
            for (int i = 0; i < items.length(); i++) {
                JSONObject x = items.getJSONObject(i);
                String u = x.optString("url");
                keep.put(u);
                if (old.contains(u) || jobs.length() >= 15 || !x.isNull("index")) continue;
                String p = w.optString("pre", "v1080");
                JSONObject j = new JSONObject().put("url", u).put("title", x.optString("title")).put("thumb", x.isNull("thumb") ? "" : x.optString("thumb"))
                        .put("kind", "mp3".equals(p) ? "audio" : "video").put("preset", p).put("from", w.optString("title"));
                if ("mp3".equals(p)) j.put("fmt", new JSONObject().put("conv", "mp3").put("abr", 192));
                jobs.put(j);
            }
            for (String u : old) if (keep.length() < 1500) keep.put(u);
        }
        synchronized (Watch.class) {       // the person may have removed it meanwhile
            JSONArray a = all();
            boolean there = false;
            for (int i = 0; i < a.length(); i++) {
                JSONObject x = a.getJSONObject(i);
                if (!x.getString("url").equals(w.getString("url"))) continue;
                there = true;
                x.put("last", System.currentTimeMillis()).put("bad", items == null);
                if (items != null) x.put("seen", keep).put("fresh", jobs.length());
            }
            if (!there) return;
            save(a);
        }
        if (jobs.length() > 0) Jobs.add(jobs);
    }
}
