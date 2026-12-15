package com.pampa.store.wearprobe;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.TextView;

public final class ProbeActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView version = new TextView(this);
        version.setGravity(Gravity.CENTER);
        version.setText(getString(R.string.version, BuildConfig.VERSION_CODE));
        setContentView(version);
    }
}
