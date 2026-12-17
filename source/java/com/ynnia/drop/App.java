package com.ynnia.drop;

import android.app.Application;
import android.content.SharedPreferences;

import org.json.JSONObject;

public class App extends Application {
    static App me;

    @Override
    public void onCreate() {
        super.onCreate();
        me = this;
        License.load();
        Jobs.load();
        Engine.boot();
        License.refresh();
        Updater.onStart();
        Later.arm();
    }

    static SharedPreferences prefs() {
        return me.getSharedPreferences("n", 0);
    }

    static JSONObject settings() {
        JSONObject d = new JSONObject();
        try {
            d.put("dir", "YNNIA Drop").put("par", 2).put("frag", 4).put("wifi", false).put("quick", "v1080").put("cover", true)
                    .put("meta", true).put("sponsor", false).put("srt", false).put("rate", 0).put("theme", "dark").put("appupd", true)
                    .put("proxy", "").put("tpl", "t").put("bysite", false).put("watchh", 12);
            JSONObject s = new JSONObject(prefs().getString("s", "{}"));
            java.util.Iterator<String> k = s.keys();
            while (k.hasNext()) {
                String n = k.next();
                d.put(n, s.get(n));
            }
        } catch (Exception ignored) {
        }
        return d;
    }
}
