package com.nudos.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Recibe los botones de la notificación de pantalla de bloqueo (sin abrir la app)
 * y el arranque del sistema (para republicar la notificación).
 */
public class LockScreenActionReceiver extends BroadcastReceiver {

    private static final String TAG = "LockScreenReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (action == null) return;

        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            LockScreenNotifier.refresh(context);
            return;
        }

        String knotId = intent.getStringExtra("knot_id");
        if (knotId == null || knotId.isEmpty()) return;

        if (LockScreenNotifier.ACTION_DONE.equals(action)) {
            // Detener el timer si estaba corriendo
            context.stopService(new Intent(context, TimerForegroundService.class));
            LockScreenNotifier.enqueue(context, "DONE", knotId);
            LockScreenNotifier.applyDoneLocally(context);
            NudosWidget.refresh(context);
            TvShareService.completedLocally(knotId);
            UnlockWidget.refresh(context);
        } else if (LockScreenNotifier.ACTION_START.equals(action)) {
            String title = intent.getStringExtra("title");
            Intent svc = new Intent(context, TimerForegroundService.class);
            int seconds = intent.getIntExtra("seconds", LockScreenNotifier.TIMER_SECONDS);
            svc.putExtra("seconds", seconds > 0 ? seconds : LockScreenNotifier.TIMER_SECONDS);
            svc.putExtra("title", title == null || title.isEmpty() ? "Timer de enfoque" : title);
            svc.putExtra("knot_id", knotId);
            try {
                svc.putExtra("external_start", true);
                androidx.core.content.ContextCompat.startForegroundService(context, svc);
            } catch (Exception e) {
                // Android puede bloquear el inicio desde segundo plano: abrir la app como alternativa
                Log.w(TAG, "No se pudo iniciar el timer desde la notificación", e);
                Intent app = new Intent(context, MainActivity.class);
                app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                context.startActivity(app);
            }
        }

        LockScreenNotifier.refresh(context);

        // Si la web está viva en segundo plano, avisarle
        LockScreenPlugin plugin = LockScreenPlugin.getInstance();
        if (plugin != null) plugin.notifyPending();
    }
}
