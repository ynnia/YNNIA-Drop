package com.ynnia.drop;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.MediaController;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import org.json.JSONObject;

/** Full-screen player: double-tap the sides to jump 10 seconds, remembers where you stopped. */
public class PlayerActivity extends Activity {
    private static final float[] SPEEDS = {1f, 1.25f, 1.5f, 2f, 0.5f};
    private VideoView v;
    private MediaController mc;
    private MediaPlayer mp;
    private TextView speed;
    private JSONObject job;
    private int sp, pos;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        job = Jobs.find(getIntent().getIntExtra("id", 0));
        if (job == null) {
            finish();
            return;
        }
        MusicService.cmd("pause", 0);
        if (job.optBoolean("priv")) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(Color.BLACK);
        v = new VideoView(this);
        f.addView(v, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        speed = new TextView(this);
        speed.setText("1x");
        speed.setTextColor(Color.WHITE);
        speed.setTextSize(16);
        int d = (int) (getResources().getDisplayMetrics().density * 14);
        speed.setPadding(d, d, d, d);
        speed.setShadowLayer(6, 0, 0, Color.BLACK);
        mc = new MediaController(this) {
            @Override
            public void show(int t) {
                super.show(t);
                speed.setVisibility(View.VISIBLE);
            }

            @Override
            public void hide() {
                super.hide();
                speed.setVisibility(View.GONE);
            }
        };
        v.setMediaController(mc);
        pos = App.prefs().getInt("pos" + job.optInt("id"), 0);
        v.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            public void onPrepared(MediaPlayer m) {
                mp = m;
                setRequestedOrientation(m.getVideoWidth() > m.getVideoHeight() ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
                if (pos > 3000 && pos < m.getDuration() - 5000) v.seekTo(pos);
                v.start();
                if (sp > 0) rate();
            }
        });
        v.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            public void onCompletion(MediaPlayer m) {
                App.prefs().edit().remove("pos" + job.optInt("id")).apply();
                pos = 0;
                mc.show(0);
            }
        });
        v.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            public boolean onError(MediaPlayer m, int a, int c) {
                Intent i = Jobs.open(job, false);
                Toast.makeText(PlayerActivity.this, "هالصيغة ما بيدعمها الموبايل هون" + (i == null ? "" : "، عم نفتحها ببرنامج تاني"), Toast.LENGTH_LONG).show();
                try {
                    if (i != null) startActivity(i);
                } catch (Exception ignored) {
                }
                finish();
                return true;
            }
        });
        speed.setOnClickListener(new View.OnClickListener() {
            public void onClick(View x) {
                sp = (sp + 1) % SPEEDS.length;
                rate();
            }
        });
        final GestureDetector g = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (mc.isShowing()) mc.hide();
                else mc.show();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                boolean fwd = e.getX() > v.getWidth() / 2f;
                v.seekTo(Math.max(0, v.getCurrentPosition() + (fwd ? 10000 : -10000)));
                return true;
            }
        });
        View touch = new View(this);
        touch.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View x, MotionEvent e) {
                return g.onTouchEvent(e);
            }
        });
        f.addView(touch, new FrameLayout.LayoutParams(-1, -1));
        f.addView(speed, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT));
        speed.setVisibility(View.GONE);
        setContentView(f);
        v.setVideoPath(job.optString("path"));
    }

    private void rate() {
        try {
            mp.setPlaybackParams(mp.getPlaybackParams().setSpeed(SPEEDS[sp]));
            speed.setText((SPEEDS[sp] + "x").replace(".0x", "x"));
        } catch (Exception e) {
            Engine.log("speed: " + e);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean has) {
        if (has) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (v == null) return;
        pos = v.getCurrentPosition();
        if (pos > 3000) App.prefs().edit().putInt("pos" + job.optInt("id"), pos).apply();
        v.pause();
    }
}
