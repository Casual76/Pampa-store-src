package com.pampa.store.wearprobe;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.TextView;

public final class ProbeActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        // Il conteggio deve sopravvivere agli aggiornamenti: dice che i dati sono rimasti.
        SharedPreferences data = getPreferences(MODE_PRIVATE);
        int openings = data.getInt("openings", 0) + 1;
        data.edit().putInt("openings", openings).apply();
        TextView version = new TextView(this);
        version.setGravity(Gravity.CENTER);
        version.setText(getString(R.string.version, getApplicationInfo().loadLabel(getPackageManager()),
            BuildConfig.VERSION_CODE, openings));
        setContentView(version);
    }
}
