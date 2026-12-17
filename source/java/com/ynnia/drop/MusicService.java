package com.ynnia.drop;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;

/** Background audio player over the finished audio downloads. */
public class MusicService extends Service implements MediaPlayer.OnCompletionListener, AudioManager.OnAudioFocusChangeListener {
    private static MusicService me;
    private static int cur;
    private MediaPlayer mp;
    private MediaSession ms;

    static void play(int id) {
        cur = id;
        Intent i = new Intent(App.me, MusicService.class).setAction("play");
        try {
            if (Build.VERSION.SDK_INT >= 26) Context.class.getMethod("startForegroundService", Intent.class).invoke(App.me, i);
            else App.me.startService(i);
        } catch (Exception e) {
            Engine.log("music: " + e);
        }
    }

    static void cmd(String a, int to) {
        if (me != null) me.act(a, to);
    }

    static JSONObject info() {
        JSONObject j = me == null ? null : Jobs.find(cur);
        if (j == null || me.mp == null) return Hub.ev("music", "on", false);
        return Hub.ev("music", "on", true, "id", cur, "title", j.optString("title"), "play", me.mp.isPlaying(), "pos", me.mp.getCurrentPosition() / 1000, "dur", me.mp.getDuration() / 1000);
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        me = this;
        DownloadService.channel(this, "music", "تشغيل الصوت", 2);
        ms = new MediaSession(this, "ynniadrop");
        ms.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        ms.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                act("toggle", 0);
            }

            @Override
            public void onPause() {
                act("pause", 0);
            }

            @Override
            public void onSkipToNext() {
                act("next", 0);
            }

            @Override
            public void onSkipToPrevious() {
                act("prev", 0);
            }
        });
        ms.setActive(true);
        startForeground(2, note());
    }

    @Override
    public int onStartCommand(Intent i, int f, int id) {
        startForeground(2, note());
        String a = i == null ? null : i.getAction();
        if ("play".equals(a)) load();
        else if (a != null) act(a, 0);
        return START_NOT_STICKY;
    }

    private void load() {
        JSONObject j = Jobs.find(cur);
        if (mp != null) mp.release();
        mp = null;
        if (j == null) {
            stopSelf();
            return;
        }
        try {
            ((AudioManager) getSystemService(AUDIO_SERVICE)).requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
            MediaPlayer m = new MediaPlayer();
            m.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            m.setDataSource(j.optString("path"));
            m.prepare();
            m.setOnCompletionListener(this);
            m.start();
            mp = m;
            changed();
        } catch (Exception e) {
            Engine.log("music: " + e);
            stopSelf();
        }
    }

    private void act(String a, int to) {
        if ("stop".equals(a)) {
            stopSelf();
            return;
        }
        if ("next".equals(a) || "prev".equals(a)) {
            int n = near("next".equals(a) ? 1 : -1);
            if (n == 0) return;
            cur = n;
            load();
            return;
        }
        if (mp == null) return;
        if ("seek".equals(a)) mp.seekTo(to * 1000);
        else if (mp.isPlaying()) mp.pause();
        else if ("toggle".equals(a)) mp.start();
        changed();
    }

    private static int near(int step) {
        ArrayList<Integer> l = new ArrayList<Integer>();
        boolean hidden = false;
        synchronized (Jobs.class) {
            for (JSONObject j : Jobs.ALL) if (j.optInt("id") == cur) hidden = j.optBoolean("priv");
            for (JSONObject j : Jobs.ALL)
                if ("done".equals(j.optString("state")) && Jobs.mime(j.optString("ext")).startsWith("audio/") && j.optBoolean("priv") == hidden && new File(j.optString("path")).exists())
                    l.add(j.optInt("id"));
        }
        int k = l.indexOf(cur) + step;
        return k >= 0 && k < l.size() ? l.get(k) : 0;
    }

    private void changed() {
        boolean p = mp != null && mp.isPlaying();
        ms.setPlaybackState(new PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                .setState(p ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, mp == null ? 0 : mp.getCurrentPosition(), 1f).build());
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(2, note());
        Hub.emit(info());
    }

    private Notification.Action button(String a, int icon, String t, int n) {
        return new Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, icon), t, PendingIntent.getService(this, 20 + n,
                new Intent(this, MusicService.class).setAction(a), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)).build();
    }

    private Notification note() {
        JSONObject j = Jobs.find(cur);
        boolean p = mp != null && mp.isPlaying();
        Notification.MediaStyle s = new Notification.MediaStyle().setMediaSession(ms.getSessionToken()).setShowActionsInCompactView(0, 1, 2);
        return DownloadService.builder(this, "music").setSmallIcon(R.drawable.ic_n).setColor(0xFF2FA36B).setOngoing(p).setOnlyAlertOnce(true).setShowWhen(false)
                .setContentTitle(j == null || j.optBoolean("priv") ? "YNNIA Drop" : j.optString("title")).setContentIntent(DownloadService.home())
                .addAction(button("prev", android.R.drawable.ic_media_previous, "السابق", 1))
                .addAction(button("toggle", p ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play, p ? "إيقاف" : "تشغيل", 2))
                .addAction(button("next", android.R.drawable.ic_media_next, "التالي", 3))
                .addAction(button("stop", android.R.drawable.ic_menu_close_clear_cancel, "إغلاق", 4)).setStyle(s).build();
    }

    @Override
    public void onCompletion(MediaPlayer m) {
        if (near(1) == 0) stopSelf();
        else act("next", 0);
    }

    @Override
    public void onAudioFocusChange(int f) {
        if (f < 0 && f != AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) act("pause", 0);
    }

    @Override
    public void onDestroy() {
        ((AudioManager) getSystemService(AUDIO_SERVICE)).abandonAudioFocus(this);
        if (mp != null) mp.release();
        mp = null;
        me = null;
        ms.release();
        stopForeground(true);
        Hub.emit(info());
        super.onDestroy();
    }
}
