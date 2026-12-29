package com.nudos.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.RemoteViews;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class NudosWidget extends AppWidgetProvider {
    private static final int[] ROWS = { R.id.task_1, R.id.task_2, R.id.task_3 };
    private static final String PREFS = "com.nudos.app.widget_data";
    private static final String SELECTED = "selected_task";

    static void remember(Context context, String id) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(SELECTED, id).apply();
    }

    private static WidgetDataModel.CurrentKnot selected(Context context, WidgetDataModel data) {
        String saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(SELECTED, null);
        return data.selected(saved);
    }

    static boolean isSelected(Context context, String id) {
        WidgetDataModel.CurrentKnot task = selected(context, WidgetDataParser.parse(context));
        return task != null && task.id.equals(id);
    }

    static void select(Context context, String id) {
        WidgetDataModel data = WidgetDataParser.parse(context);
        if (data.find(id) == null) {
            refresh(context);
            return;
        }
        remember(context, id);
        TimerForegroundService timer = TimerForegroundService.active();
        if (timer != null && !id.equals(timer.getKnotId())) timer.cancelForSelection();
        refresh(context);
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        for (int appWidgetId : appWidgetIds) {
            RemoteViews views = buildRemoteViews(context);
            appWidgetManager.updateAppWidget(appWidgetId, views);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            AppWidgetManager mgr = AppWidgetManager.getInstance(context);
            ComponentName cn = new ComponentName(context, NudosWidget.class);
            int[] ids = mgr.getAppWidgetIds(cn);
            onUpdate(context, mgr, ids);
        }
    }

    static void refresh(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, NudosWidget.class));
        new NudosWidget().onUpdate(context, manager, ids);
    }

    private RemoteViews buildRemoteViews(Context context) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_nudos);
        WidgetDataModel data = WidgetDataParser.parse(context);

        PendingIntent openApp = PendingIntent.getActivity(context, 50,
                new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.widget_header, openApp);
        views.setOnClickPendingIntent(R.id.txt_mantra, openApp);
        views.setOnClickPendingIntent(R.id.txt_empty_state, openApp);
        views.setOnClickPendingIntent(R.id.txt_next_step, openApp);
        String date = new SimpleDateFormat("EEE d MMM", new Locale("es", "AR")).format(new Date());
        views.setTextViewText(R.id.txt_date, "NUDOS  ·  " + date);
        renderProgressSection(views, data);

        TimerForegroundService timer = TimerForegroundService.active();
        WidgetDataModel.CurrentKnot task = timer == null ? selected(context, data) : data.find(timer.getKnotId());
        views.setViewVisibility(R.id.txt_empty_state, data.tasks.isEmpty() ? View.VISIBLE : View.GONE);
        views.setTextViewText(R.id.txt_empty_state, data.isValid ? "Sin tareas disponibles · Abrir Nudos" : "Abrí Nudos para empezar");
        for (int i = 0; i < ROWS.length; i++) {
            int row = ROWS[i];
            views.setViewVisibility(row, i < data.tasks.size() ? View.VISIBLE : View.GONE);
            if (i >= data.tasks.size()) continue;
            WidgetDataModel.CurrentKnot item = data.tasks.get(i);
            boolean checked = item == task;
            views.setTextViewText(row, (checked ? "●  " : "○  ") + item.title);
            views.setTextColor(row, checked ? 0xFFFFFFFF : 0xFFE2E8F0);
            views.setInt(row, "setBackgroundResource", checked ? R.drawable.widget_selected : 0);
            views.setContentDescription(row, (checked ? "Seleccionada: " : "Elegir: ") + item.title);
            Intent pick = new Intent(context, WidgetTimerReceiver.class).setAction(WidgetTimerReceiver.SELECT)
                    .setData(android.net.Uri.fromParts("nudos-task", item.id, null))
                    .putExtra("knot_id", item.id);
            views.setOnClickPendingIntent(row, PendingIntent.getBroadcast(context, 310 + i, pick,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        }

        String step = task != null ? task.nextStep : timer != null ? timer.getTitle() : null;
        views.setViewVisibility(R.id.txt_next_step, step == null || step.isEmpty() ? View.GONE : View.VISIBLE);
        views.setTextViewText(R.id.txt_next_step, step);
        views.setViewVisibility(R.id.timer_active, timer == null ? View.GONE : View.VISIBLE);
        views.setViewVisibility(R.id.btn_start_timer, timer == null && task != null ? View.VISIBLE : View.GONE);
        if (timer == null) {
            views.setChronometer(R.id.timer_countdown, 0, null, false);
            if (task != null) {
                views.setContentDescription(R.id.btn_start_timer, "Iniciar temporizador para " + task.title);
                Intent play = new Intent(context, TimerTrampolineActivity.class)
                        .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_HISTORY)
                        .putExtra("widget_picker", true)
                        .putExtra("seconds", WidgetDataModel.computeTimerSeconds(task.estMinutes))
                        .putExtra("title", task.title).putExtra("knot_id", task.id);
                views.setOnClickPendingIntent(R.id.btn_start_timer, PendingIntent.getActivity(context, 301, play,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            }
        } else {
            TimerPalette colors = TimerPalette.forTime(timer.getRemainingSeconds(), timer.getTotalSeconds());
            views.setInt(R.id.timer_active, "setBackgroundColor", colors.background);
            views.setTextColor(R.id.timer_countdown, colors.text);
            views.setTextColor(R.id.timer_focus_label, colors.text);
            if (android.os.Build.VERSION.SDK_INT >= 24) {
                views.setChronometerCountDown(R.id.timer_countdown, true);
                views.setChronometer(R.id.timer_countdown, timer.getDeadline(), null, true);
            } else {
                views.setTextViewText(R.id.timer_countdown, String.format(Locale.ROOT, "%02d:%02d", timer.getRemainingSeconds() / 60, timer.getRemainingSeconds() % 60));
            }
            Intent focus = new Intent(context, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra("open_focus", true).putExtra("knot_id", timer.getKnotId());
            PendingIntent open = PendingIntent.getActivity(context, 302, focus,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            views.setOnClickPendingIntent(R.id.timer_active, open);
            views.setOnClickPendingIntent(R.id.timer_countdown, open);
        }
        return views;
    }

    private void renderProgressSection(RemoteViews views, WidgetDataModel data) {
        String progressText = WidgetDataModel.formatProgressText(data.doneTodayCount, data.dailyGoal);
        views.setTextViewText(R.id.txt_progress, progressText);

        int progressPercent = WidgetDataModel.computeProgressPercent(data.doneTodayCount, data.dailyGoal);
        views.setProgressBar(R.id.progress_bar, 100, progressPercent, false);

        views.setTextColor(R.id.txt_progress, WidgetDataModel.isGoalMet(data.doneTodayCount, data.dailyGoal)
                ? 0xFF86EFAC : 0xFFFFFFFF);
    }

}
