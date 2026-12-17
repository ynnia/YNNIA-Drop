package com.ynnia.drop;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import org.json.JSONObject;

/** Wakes the app for scheduled downloads and channel checks. */
public class Later extends BroadcastReceiver {
    static void arm() {
        long now = System.currentTimeMillis(), next = Long.MAX_VALUE;
        synchronized (Jobs.class) {
            for (JSONObject j : Jobs.ALL)
                if ("queue".equals(j.optString("state")) && j.optLong("at") > 0) next = Math.min(next, Math.max(now + 3000, j.optLong("at")));
        }
        next = Math.min(next, Math.max(now + 60000, Watch.due()));
        AlarmManager m = (AlarmManager) App.me.getSystemService(Context.ALARM_SERVICE);
        PendingIntent p = PendingIntent.getBroadcast(App.me, 5, new Intent(App.me, Later.class), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        m.cancel(p);
        if (next < Long.MAX_VALUE / 2) m.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, p);
    }

    @Override
    public void onReceive(Context c, Intent i) {
        if (License.ok()) {
            if (Watch.due() <= System.currentTimeMillis()) Watch.now();
            if (Jobs.busy()) Jobs.wake();
        }
        Hub.UI.postDelayed(new Runnable() {
            public void run() {
                arm();
            }
        }, 4000);
    }
}
