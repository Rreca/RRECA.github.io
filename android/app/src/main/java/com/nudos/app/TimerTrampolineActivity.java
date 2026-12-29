package com.nudos.app;

import android.app.Activity;
import android.content.Intent;
import androidx.core.content.ContextCompat;
import android.util.Log;

/**
 * Invisible trampoline Activity that starts the TimerForegroundService.
 * Widgets on Android 12+ cannot reliably start foreground services directly.
 * An Activity started from a PendingIntent has full foreground privileges,
 * so it can safely call startForegroundService().
 */
public class TimerTrampolineActivity extends Activity {

    private static final String TAG = "TimerTrampoline";

    @Override
    protected void onResume() {
        super.onResume();
        if (TimerForegroundService.active() != null) {
            NudosWidget.refresh(this);
            finish();
            return;
        }
        String knotId = getIntent().getStringExtra("knot_id");

        boolean fromPicker = getIntent().getBooleanExtra("widget_picker", false);
        if (fromPicker && !NudosWidget.isSelected(this, knotId)) {
            NudosWidget.refresh(this);
            finish();
            return;
        }
        int seconds = getIntent().getIntExtra("seconds", 300);
        String title = getIntent().getStringExtra("title");
        if (title == null || title.isEmpty()) {
            title = "Timer de enfoque";
        }

        Log.d(TAG, "Starting timer: " + seconds + "s, title=" + title);

        Intent serviceIntent = new Intent(this, TimerForegroundService.class);
        serviceIntent.putExtra("unlock_widget", getIntent().getIntExtra("unlock_widget", 0));
        serviceIntent.putExtra("external_start", true);
        serviceIntent.putExtra("widget_picker", fromPicker);
        serviceIntent.putExtra("seconds", seconds);
        serviceIntent.putExtra("title", title);
        serviceIntent.putExtra("knot_id", knotId);

        try {
            ContextCompat.startForegroundService(this, serviceIntent);
        } catch (Exception e) {
            Log.e(TAG, "Failed to start foreground service", e);
            // Fallback: open the main app
            Intent appIntent = new Intent(this, MainActivity.class);
            appIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appIntent.putExtra("open_focus", true);
            appIntent.putExtra("knot_id", knotId);
            startActivity(appIntent);
            finish();
            return;
        }

        finish();
    }
}
