package com.ynnia.drop;

import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Receives a shared link: either the quality sheet, or the one-tap "now" alias. */
public class ShareActivity extends Screen {
    boolean sheet() {
        return true;
    }

    String shared() {
        CharSequence t = getIntent().getCharSequenceExtra(Intent.EXTRA_TEXT);
        return t == null ? "" : t.toString();
    }

    static void open(android.content.Context c, String url) {
        c.startActivity(new Intent(c, ShareActivity.class).putExtra(Intent.EXTRA_TEXT, url));
    }

    @Override
    protected void onCreate(Bundle b) {
        boolean quick = getIntent().getComponent() != null && getIntent().getComponent().getClassName().endsWith("Quick");
        Matcher m = Pattern.compile("https?://\\S+").matcher(shared());
        if (quick && License.ok() && canStore() && m.find()) {
            silent = true;
            super.onCreate(b);
            try {
                String p = App.settings().optString("quick", "v1080");
                JSONObject j = new JSONObject().put("url", m.group()).put("title", "").put("kind", p.startsWith("mp3") ? "audio" : "video").put("preset", p);
                if (p.startsWith("mp3")) j.put("fmt", new JSONObject().put("conv", "mp3").put("abr", 192));
                Jobs.add(new JSONArray().put(j));
                Toast.makeText(this, "بلّش التنزيل", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Engine.log("quick: " + e);
            }
            finish();
            return;
        }
        super.onCreate(b);
    }
}
