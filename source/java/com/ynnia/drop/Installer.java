package com.ynnia.drop;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;

/** Hands a downloaded update to Android, which asks the person to confirm and checks the signature itself. */
public class Installer extends BroadcastReceiver {
    static void start(final File f) {
        new Thread("install") {
            public void run() {
                try {
                    PackageInstaller pi = App.me.getPackageManager().getPackageInstaller();
                    for (PackageInstaller.SessionInfo s : pi.getMySessions()) pi.abandonSession(s.getSessionId());
                    PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                    p.setAppPackageName(App.me.getPackageName());
                    int id = pi.createSession(p);
                    PackageInstaller.Session s = pi.openSession(id);
                    OutputStream o = s.openWrite("app", 0, f.length());
                    FileInputStream i = new FileInputStream(f);
                    byte[] b = new byte[1 << 16];
                    int n;
                    while ((n = i.read(b)) > 0) o.write(b, 0, n);
                    s.fsync(o);
                    o.close();
                    i.close();
                    // mutable on purpose: Android adds the confirmation screen to this intent
                    s.commit(PendingIntent.getBroadcast(App.me, id, new Intent(App.me, Installer.class),
                            PendingIntent.FLAG_UPDATE_CURRENT | 0x02000000).getIntentSender());
                    s.close();
                } catch (Exception e) {
                    Engine.log("install: " + e);
                    Updater.state = "fail";
                    Hub.emit(Updater.info());
                }
            }
        }.start();
    }

    @Override
    public void onReceive(Context c, Intent i) {
        int s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -99);
        if (s == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent k = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (k != null) c.startActivity(k.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } else if (s != PackageInstaller.STATUS_SUCCESS) {
            Engine.log("install status " + s + " " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
            Hub.emit(Updater.info());
        }
    }
}
