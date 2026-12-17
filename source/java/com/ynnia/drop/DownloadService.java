package com.ynnia.drop;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import org.json.JSONObject;

/** Keeps the process alive while the queue has work and mirrors progress in a notification. */
public class DownloadService extends Service {
    private static DownloadService me;
    private static boolean queued;
    private PowerManager.WakeLock cpu;
    private WifiManager.WifiLock wifi;
    private final Runnable tick = new Runnable() {
        public void run() {
            Jobs.pump();
            refresh();
            if (me != null) Hub.UI.postDelayed(this, 3000);
        }
    };

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        me = this;
        channel(this, "run", "التنزيلات الجارية", 2);
        channel(this, "end", "انتهاء التنزيل", 3);
        startForeground(1, build());
        cpu = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ynniadrop:dl");
        cpu.acquire();
        wifi = ((WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE)).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ynniadrop");
        wifi.acquire();
        Hub.UI.postDelayed(tick, 1000);
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        startForeground(1, build());
        if (i != null && "pause".equals(i.getAction())) Jobs.pauseAll();
        poke();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        me = null;
        Hub.UI.removeCallbacks(tick);
        if (cpu.isHeld()) cpu.release();
        if (wifi.isHeld()) wifi.release();
        super.onDestroy();
    }

    // Channels arrived in Android 8; this project compiles against the Android 6 platform, hence reflection.
    static void channel(Service sv, String id, String name, int importance) {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            Class<?> c = Class.forName("android.app.NotificationChannel");
            Object ch = c.getConstructor(String.class, CharSequence.class, int.class).newInstance(id, name, importance);
            c.getMethod("setShowBadge", boolean.class).invoke(ch, false);
            NotificationManager.class.getMethod("createNotificationChannel", c).invoke(sv.getSystemService(NOTIFICATION_SERVICE), ch);
        } catch (Exception e) {
            Engine.log("channel: " + e);
        }
    }

    static Notification.Builder builder(Context c, String ch) {
        if (Build.VERSION.SDK_INT >= 26) try {
            return Notification.Builder.class.getConstructor(Context.class, String.class).newInstance(c, ch);
        } catch (Exception ignored) {
        }
        return new Notification.Builder(c);
    }

    static PendingIntent home() {
        return PendingIntent.getActivity(App.me, 0, new Intent(App.me, MainActivity.class).putExtra("tab", "jobs")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static String size(long b) {
        if (b <= 0) return "";
        if (b >= 1L << 30) return String.format(java.util.Locale.US, "%.2f GB", b / 1073741824.0);
        return String.format(java.util.Locale.US, b >= 10L << 20 ? "%.0f MB" : "%.1f MB", b / 1048576.0);
    }

    private Notification build() {
        JSONObject j = Jobs.current();
        Notification.Builder b = builder(this, "run").setSmallIcon(R.drawable.ic_n).setOngoing(true).setOnlyAlertOnce(true)
                .setColor(0xFF2FA36B).setShowWhen(false).setContentIntent(home());
        if (j == null) {
            b.setContentTitle(Watch.active ? "عم نشوف جديد القنوات" : Jobs.netOk() ? "عم نجهّز التنزيل…" : "بانتظار Wi-Fi").setProgress(0, 0, Jobs.netOk());
        } else {
            long got = j.optLong("got"), tot = j.optLong("total");
            int more = Jobs.count("run") + Jobs.count("queue") - 1;
            b.setContentTitle(j.optString("title", "تنزيل"));
            b.setContentText((tot > 0 ? Math.min(100, got * 100 / tot) + "% · " + size(got) + " / " + size(tot) : size(got))
                    + (j.optLong("speed") > 0 ? " · " + size(j.optLong("speed")) + "/s" : ""));
            if (more > 0) b.setSubText("+" + more);
            b.setProgress(1000, tot > 0 ? (int) Math.min(1000, got * 1000 / tot) : 0, tot <= 0 || j.optString("stage").length() > 0);
        }
        PendingIntent p = PendingIntent.getService(this, 1, new Intent(this, DownloadService.class).setAction("pause"),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return b.addAction(new Notification.Action.Builder(null, "إيقاف مؤقت", p).build()).build();
    }

    private void refresh() {
        if (!Jobs.busy()) {
            stopForeground(true);
            stopSelf();
            return;
        }
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(1, build());
    }

    static void poke() {
        synchronized (DownloadService.class) {
            if (queued) return;
            queued = true;
        }
        Hub.UI.postDelayed(new Runnable() {
            public void run() {
                synchronized (DownloadService.class) {
                    queued = false;
                }
                if (me != null) me.refresh();
            }
        }, 900);
    }

    static void finished(JSONObject j) {
        try {
            boolean ok = "done".equals(j.optString("state"));
            Context c = App.me;
            Notification.Builder b = builder(c, "end").setSmallIcon(R.drawable.ic_n).setColor(0xFF2FA36B).setAutoCancel(true)
                    .setContentTitle(ok ? "اكتمل التنزيل" : "ما اكتمل التنزيل")
                    .setContentText((j.optString("title").length() > 0 ? j.optString("title") : j.optString("url")) + (ok ? " · " + size(j.optLong("size")) : "")).setContentIntent(home());
            ((NotificationManager) c.getSystemService(NOTIFICATION_SERVICE)).notify(1000 + j.optInt("id"), b.build());
        } catch (Exception e) {
            Engine.log("notify: " + e);
        }
    }
}
