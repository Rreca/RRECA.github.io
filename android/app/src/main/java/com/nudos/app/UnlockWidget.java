package com.nudos.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Build;
import android.view.View;
import android.widget.RemoteViews;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Random;

public class UnlockWidget extends AppWidgetProvider {
    private static final String ACTION = "com.nudos.app.UNLOCK.";
    private static final int[] ROWS = {R.id.unlock_0, R.id.unlock_1, R.id.unlock_2, R.id.unlock_3};
    private static final String[] MODES = {"start", "energy", "fear", "overload"};
    private static final String[] LABELS = {"No sé cómo empezar", "No tengo ganas", "Tengo miedo", "Estoy abrumado"};
    private static final String[] HEADINGS = {"Dividí el nudo", "Solo dos minutos", "Bajá la exigencia", "Una cosa a la vez"};
    private static final String[][] IDEAS = {
        {"Abrí el archivo o prepará lo que necesitás. Eso ya cuenta.",
         "Escribí una sola acción que puedas hacer ahora.",
         "¿Qué harías primero si tuvieras solo dos minutos?"},
        {"Probá dos minutos. Después podés dejarlo sin culpa.",
         "Empezá por la parte que te cueste menos.",
         "Prepará tu espacio. Si querés parar ahí, está bien."},
        {"Hacé un primer borrador. No tenés que mostrarlo.",
         "Probá en privado, sin corregir nada todavía.",
         "Anotá una pregunta que te ayudaría a avanzar."},
        {"Elegí un solo paso. El resto puede esperar.",
         "Dejá a la vista solo lo que necesitás ahora.",
         "Dedicá dos minutos a una sola cosa."}
    };

    private static SharedPreferences state(Context c, int id) {
        return c.getSharedPreferences("unlock_" + id, Context.MODE_PRIVATE);
    }

    static void refresh(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        for (int id : m.getAppWidgetIds(new ComponentName(c, UnlockWidget.class))) render(c, id);
    }

    static void finished(Context c, int id) {
        state(c, id).edit().putString("page", "check").apply();
    }

    @Override public void onUpdate(Context c, AppWidgetManager manager, int[] ids) {
        for (int id : ids) render(c, id);
    }

    @Override public void onDeleted(Context c, int[] ids) {
        for (int id : ids) state(c, id).edit().clear().apply();
    }

    @Override public void onReceive(Context c, Intent intent) {
        String action = intent.getAction();
        if (action == null || !action.startsWith(ACTION)) {
            super.onReceive(c, intent);
            return;
        }
        int id = intent.getIntExtra("unlock_widget", 0);
        String page = action.substring(ACTION.length());
        SharedPreferences p = state(c, id);
        SharedPreferences.Editor edit = p.edit();
        if ("cancel".equals(page)) {
            TimerForegroundService timer = TimerForegroundService.active();
            if (timer != null) {
                c.sendBroadcast(new Intent(c, TimerCancelReceiver.class)
                        .putExtra("remainingSeconds", timer.getRemainingSeconds()));
            }
            return;
        }
        if ("next".equals(page)) {
            edit.putInt("choice", p.getInt("choice", 0) + 1);
            page = "overload";
        } else if ("idea".equals(page)) {
            page = p.getString("mode", "start");
            edit.putInt("idea", UnlockOptions.nextIdea(p.getInt("idea", 0), new Random(), IDEAS[0].length));
        } else if ("home".equals(page)) {
            edit.clear();
        } else if (!"rest".equals(page)) {
            edit.putString("mode", page).putInt("idea", new Random().nextInt(IDEAS[0].length));
        }
        edit.putString("page", page).apply();
        render(c, id);
    }

    private static void render(Context c, int id) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_unlock);
        // Launchers can reapply actions to the previous layout.
        v.setTextViewText(R.id.unlock_header, "NUDOS  ·  DESBLOQUEO MENTAL");
        v.setOnClickPendingIntent(R.id.unlock_header, null);
        v.setTextViewText(R.id.unlock_title, "¿Qué te está frenando?");
        v.setViewVisibility(R.id.unlock_hint, View.GONE);
        v.setViewVisibility(R.id.unlock_clock, View.GONE);
        v.setChronometer(R.id.unlock_clock, 0, null, false);
        v.setInt(ROWS[0], "setBackgroundResource", R.drawable.unlock_row);
        v.setTextColor(ROWS[0], Color.parseColor("#FAF8FF"));
        SharedPreferences p = state(c, id);
        String page = p.getString("page", "home");
        TimerForegroundService timer = TimerForegroundService.active();
        if (timer != null) {
            title(v, timer.getTitle(), "Un paso a la vez.");
            v.setViewVisibility(R.id.unlock_clock, View.VISIBLE);
            if (Build.VERSION.SDK_INT >= 24) {
                v.setChronometerCountDown(R.id.unlock_clock, true);
                v.setChronometer(R.id.unlock_clock, timer.getDeadline(), null, true);
            } else {
                int s = timer.getRemainingSeconds();
                v.setTextViewText(R.id.unlock_clock, String.format("%02d:%02d", s / 60, s % 60));
            }
            button(c, id, v, 0, "Cancelar temporizador", "cancel");
        } else if ("home".equals(page)) {
            for (int i = 0; i < MODES.length; i++) button(c, id, v, i, LABELS[i], MODES[i]);
        } else if ("check".equals(page)) {
            title(v, "¿Cómo te sentís ahora?", "");
            button(c, id, v, 0, "Ya arranqué, sigo", "home");
            button(c, id, v, 1, "Necesito otro empujón", "idea");
            button(c, id, v, 2, "Por hoy es suficiente", "rest");
        } else if ("rest".equals(page)) {
            title(v, "Tomate una pausa", "Podés volver cuando quieras.");
            button(c, id, v, 0, "Volver al inicio", "home");
        } else {
            showIdea(c, id, v, p, page);
        }
        AppWidgetManager.getInstance(c).updateAppWidget(id, v);
    }

    private static void showIdea(Context c, int id, RemoteViews v, SharedPreferences p, String page) {
        int mode = java.util.Arrays.asList(MODES).indexOf(page);
        if (mode < 0) return;
        JSONObject data = LockScreenNotifier.readWidgetJson(c);
        JSONArray choices = data.optJSONArray("choices");
        JSONObject knot = data.optJSONObject("currentKnot");
        int count = choices == null ? 0 : choices.length();
        int total = count + (knot == null ? 0 : 1);
        if (mode == 3 && total > 0) {
            int index = UnlockOptions.choiceIndex(p.getInt("choice", 0), count, knot != null);
            if (index >= 0) knot = choices.optJSONObject(index);
        }
        String name = knot == null ? HEADINGS[mode] : knot.optString("title");
        String hint = IDEAS[mode][p.getInt("idea", 0)];
        if (knot != null && !knot.isNull("nextStep") && p.getInt("idea", 0) == 0) {
            String step = knot.optString("nextStep").trim();
            if (!step.isEmpty()) hint = "Primer paso: " + step;
        }
        v.setTextViewText(R.id.unlock_header, "NUDOS  ·  " + HEADINGS[mode].toUpperCase(java.util.Locale.ROOT));
        title(v, name, hint);
        Intent start = new Intent(c, TimerTrampolineActivity.class).putExtra("seconds", 120)
                .putExtra("title", name).putExtra("knot_id", knot == null ? null : knot.optString("id"));
        activity(c, id, v, 0, mode == 2 ? "▶  Hacer un borrador · 2 min" : "▶  Empezar · 2 min", start);
        if (mode == 0) {
            activity(c, id, v, 1, "Crear un micronudo", new Intent(c, MicroKnotActivity.class));
        } else if (mode == 1) {
            button(c, id, v, 1, "Necesito descansar", "rest");
        } else if (mode == 3 && total > 1) {
            button(c, id, v, 1, "Elegir otro nudo", "next");
        } else {
            button(c, id, v, 1, "Otra perspectiva", "idea");
        }
        button(c, id, v, 2, "←  Volver", "home");
        if (mode <= 1) {
            v.setTextViewText(R.id.unlock_header, "←  VOLVER   ·   " + HEADINGS[mode].toUpperCase(java.util.Locale.ROOT));
            v.setOnClickPendingIntent(R.id.unlock_header, broadcast(c, id, "home"));
            button(c, id, v, 2, "Otra idea", "idea");
        }
    }

    private static void title(RemoteViews v, String title, String hint) {
        v.setTextViewText(R.id.unlock_title, title);
        if (!hint.isEmpty()) {
            v.setViewVisibility(R.id.unlock_hint, View.VISIBLE);
            v.setTextViewText(R.id.unlock_hint, hint);
        }
        for (int row : ROWS) v.setViewVisibility(row, View.GONE);
    }

    private static PendingIntent broadcast(Context c, int id, String action) {
        Intent i = new Intent(c, UnlockWidget.class).setAction(ACTION + action).putExtra("unlock_widget", id);
        return PendingIntent.getBroadcast(c, id, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static void button(Context c, int id, RemoteViews v, int row, String label, String action) {
        v.setViewVisibility(ROWS[row], View.VISIBLE);
        v.setTextViewText(ROWS[row], label);
        v.setOnClickPendingIntent(ROWS[row], broadcast(c, id, action));
    }

    private static void activity(Context c, int id, RemoteViews v, int row, String label, Intent i) {
        i.putExtra("unlock_widget", id);
        int view = ROWS[row];
        v.setViewVisibility(view, View.VISIBLE);
        v.setTextViewText(view, label);
        v.setOnClickPendingIntent(view, PendingIntent.getActivity(c, id, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        if (row == 0) {
            v.setInt(view, "setBackgroundResource", R.drawable.unlock_primary);
            v.setTextColor(view, Color.parseColor("#152B24"));
        }
    }
}
