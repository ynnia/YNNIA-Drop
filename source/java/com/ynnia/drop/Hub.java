package com.ynnia.drop;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.util.concurrent.CopyOnWriteArrayList;

/** Fans engine and queue events out to every open screen. */
final class Hub {
    interface Sink {
        void event(String json);
    }

    static final Handler UI = new Handler(Looper.getMainLooper());
    static final CopyOnWriteArrayList<Sink> SINKS = new CopyOnWriteArrayList<Sink>();

    static void emit(JSONObject o) {
        final String s;
        synchronized (Jobs.class) {      // job objects are mutated under this lock
            s = o.toString();
        }
        UI.post(new Runnable() {
            public void run() {
                for (Sink k : SINKS) k.event(s);
            }
        });
    }

    static JSONObject ev(String t, Object... kv) {
        JSONObject o = new JSONObject();
        try {
            o.put("t", t);
            for (int i = 0; i + 1 < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]);
        } catch (Exception ignored) {
        }
        return o;
    }
}
