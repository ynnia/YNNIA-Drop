package com.ynnia.drop;

import android.content.Intent;

public class MainActivity extends Screen {
    boolean sheet() {
        return false;
    }

    String shared() {
        return "";
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        if (i.getStringExtra("tab") != null) js("window.N&&N.tab('jobs')");
    }
}
