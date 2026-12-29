package com.nudos.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Notificación persistente y silenciosa visible en la pantalla de bloqueo.
 * Se construye a partir del JSON que la web ya guarda para el widget
 * (SharedPreferences "com.nudos.app.widget_data"), así que funciona sin red
 * y con la app cerrada. Las acciones se encolan en SharedPreferences y la web
 * las aplica con su lógica existente al abrirse.
 */
public final class LockScreenNotifier {

    static final String PREFS = "com.nudos.app.lockscreen";
    static final String KEY_ENABLED = "enabled";
    static final String KEY_PENDING = "pending_actions";

    static final String ACTION_DONE = "com.nudos.app.LOCKSCREEN_DONE";
    static final String ACTION_START = "com.nudos.app.LOCKSCREEN_START";

    private static final String CHANNEL_ID = "nudos_lockscreen";
    private static final int NOTIFICATION_ID = 2001;
    private static final String WIDGET_PREFS = "com.nudos.app.widget_data";
    private static final String WIDGET_KEY = "widget_json";
    static final int TIMER_SECONDS = 300;

    private LockScreenNotifier() {}

    static boolean isEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false);
    }

    static void setEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, enabled).apply();
        refresh(ctx);
    }

    /** Publica, actualiza o cancela la notificación según el estado actual. */
    static void refresh(Context ctx) {
        NotificationManagerCompat nm = NotificationManagerCompat.from(ctx);
        if (!isEnabled(ctx)) {
            nm.cancel(NOTIFICATION_ID);
            return;
        }
        if (!nm.areNotificationsEnabled()) return;
        // Mientras corre el timer, su propia notificación (con «Hecho» y «Cancelar») toma el lugar
        TimerForegroundService timer = TimerForegroundService.getInstance();
        if (timer != null && timer.isRunning()) {
            nm.cancel(NOTIFICATION_ID);
            return;
        }
        try {
            ensureChannel(ctx);
            nm.notify(NOTIFICATION_ID, build(ctx));
        } catch (SecurityException ignored) {
            // Permiso POST_NOTIFICATIONS denegado
        }
    }

    private static void ensureChannel(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "Acceso rápido (pantalla de bloqueo)", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Notificación silenciosa con el nudo actual y acciones rápidas");
        channel.setSound(null, null);
        channel.enableVibration(false);
        channel.setShowBadge(false);
        channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.createNotificationChannel(channel);
    }

    private static Notification build(Context ctx) {
        JSONObject root = readWidgetJson(ctx);
        JSONObject current = root.optJSONObject("currentKnot");
        JSONObject next = root.optJSONObject("nextUnlockable");
        int done = root.optInt("doneTodayCount", 0);
        int goal = root.optInt("dailyGoal", 1);

        TimerForegroundService timer = TimerForegroundService.getInstance();
        boolean timerRunning = timer != null && timer.isRunning();

        String title;
        if (current != null) {
            title = "En progreso: " + current.optString("title", "");
        } else if (next != null) {
            title = "Siguiente: " + next.optString("title", "");
        } else {
            title = "Nudos";
        }
        String text = "Hoy: " + done + "/" + goal + " hechos" + (done >= goal ? " ✅" : "");

        Intent open = new Intent(ctx, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(ctx, 200, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder b = new NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_agenda)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(openPi)
                .setOngoing(true)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC);

        if (current != null) {
            String id = current.optString("id", "");
            b.addAction(0, "✔ Hecho", actionPi(ctx, 201, ACTION_DONE, id, ""));
            if (!timerRunning) {
                b.addAction(0, "⏱ 5 min", actionPi(ctx, 202, ACTION_START, id, current.optString("title", "")));
            }
        } else if (next != null) {
            String id = next.optString("id", "");
            b.addAction(0, "⏱ Empezar 5 min", actionPi(ctx, 203, ACTION_START, id, next.optString("title", "")));
        }
        return b.build();
    }

    static PendingIntent actionPi(Context ctx, int requestCode, String action, String knotId, String title) {
        Intent i = new Intent(ctx, LockScreenActionReceiver.class);
        i.setAction(action);
        i.putExtra("knot_id", knotId);
        i.putExtra("title", title);
        return PendingIntent.getBroadcast(ctx, requestCode, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    // ─── Cola de acciones pendientes (la web las aplica al abrirse) ───────────

    static synchronized boolean enqueue(Context ctx, String type, String knotId) {
        return enqueue(ctx, type, knotId, null);
    }

    static synchronized boolean enqueue(Context ctx, String type, String knotId, String title) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try {
            JSONArray arr = new JSONArray(p.getString(KEY_PENDING, "[]"));
            JSONObject o = new JSONObject();
            o.put("type", type);
            if ("TV_DONE".equals(type)) o.put("receipt", java.util.UUID.randomUUID().toString());
            o.put("title", title);
            o.put("knotId", knotId);
            o.put("at", System.currentTimeMillis());
            arr.put(o);
            p.edit().putString(KEY_PENDING, arr.toString()).apply();
            return true;
        } catch (Exception ignored) { return false; }
    }

    static synchronized String consumePending(Context ctx) throws org.json.JSONException {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        JSONArray actions = new JSONArray(p.getString(KEY_PENDING, "[]"));
        JSONArray waiting = new JSONArray();
        for (int i = 0; i < actions.length(); i++) {
            JSONObject action = actions.getJSONObject(i);
            if (!"TV_DONE".equals(action.optString("type"))) continue;
            if (!action.has("receipt")) action.put("receipt", java.util.UUID.randomUUID().toString());
            waiting.put(action);
        }
        if (actions.length() > 0) p.edit().putString(KEY_PENDING, waiting.toString()).apply();
        return actions.toString();
    }

    static synchronized String acknowledgeTv(Context ctx, String receipt) throws org.json.JSONException {
        if (receipt == null || receipt.isEmpty()) return null;
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        JSONArray actions = new JSONArray(p.getString(KEY_PENDING, "[]"));
        for (int i = 0; i < actions.length(); i++) {
            JSONObject action = actions.getJSONObject(i);
            if ("TV_DONE".equals(action.optString("type")) && receipt.equals(action.optString("receipt"))) {
                actions.remove(i);
                p.edit().putString(KEY_PENDING, actions.toString()).apply();
                return action.getString("knotId");
            }
        }
        return null;
    }

    // ─── Estado optimista del JSON del widget (hasta que la web lo refresque) ──

    static JSONObject readWidgetJson(Context ctx) {
        String raw = ctx.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE).getString(WIDGET_KEY, null);
        try {
            return raw != null ? new JSONObject(raw) : new JSONObject();
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static void writeWidgetJson(Context ctx, JSONObject o) {
        ctx.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE).edit().putString(WIDGET_KEY, o.toString()).apply();
    }

    static void applyDoneLocally(Context ctx) {
        try {
            JSONObject o = readWidgetJson(ctx);
            o.put("currentKnot", JSONObject.NULL);
            o.put("doneTodayCount", o.optInt("doneTodayCount", 0) + 1);
            writeWidgetJson(ctx, o);
        } catch (Exception ignored) {}
    }

    static void applyStartLocally(Context ctx, String knotId, String title, boolean fromPicker) {
        try {
            JSONObject o = readWidgetJson(ctx);
            JSONObject previous = o.optJSONObject("currentKnot");
            if (previous != null && !fromPicker) return;
            JSONArray choices = o.optJSONArray("choices");
            if (choices == null) choices = new JSONArray();
            JSONObject selected = previous != null && knotId.equals(previous.optString("id")) ? previous : null;
            for (int i = 0; i < choices.length(); i++) {
                JSONObject item = choices.optJSONObject(i);
                if (item != null && knotId.equals(item.optString("id"))) {
                    selected = item;
                    choices.remove(i);
                    break;
                }
            }
            if (selected == null) selected = new JSONObject().put("id", knotId).put("title", title);
            if (previous != null && !knotId.equals(previous.optString("id"))) choices.put(previous);
            o.put("currentKnot", selected);
            o.put("doingId", knotId);
            o.put("choices", choices);
            o.put("nextUnlockable", choices.optJSONObject(0));
            writeWidgetJson(ctx, o);
        } catch (Exception ignored) {}
    }
}
