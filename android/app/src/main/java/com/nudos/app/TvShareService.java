package com.nudos.app;

import android.app.*;
import android.content.Intent;
import android.os.*;
import androidx.core.app.NotificationCompat;
import org.json.*;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** The phone owns timers and actions even when Android suspends the WebView. */
public class TvShareService extends Service implements LanChannel.Events {
    private static final String CHANNEL = "nudos_tv";
    private static TvShareService instance;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LanChannel channel = new LanChannel(this);
    private final Set<String> completed = new HashSet<>();
    private PowerManager.WakeLock wake;
    private JSONObject board;
    private String revision = "";
    private boolean paired;

    static boolean active() { return instance != null; }

    static void update(JSONObject latest) {
        if (instance == null) return;
        JSONArray items = latest.optJSONArray("items");
        if (items == null) return;
        Set<String> visible = new HashSet<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item != null) visible.add(item.optString("id"));
        }
        instance.completed.retainAll(visible);
        instance.board = latest;
        instance.publish("", "");
    }

    static void timerChanged() {
        if (instance != null) instance.publish("", "");
    }

    static void completedLocally(String id) {
        if (instance != null && instance.completed.add(id)) instance.publish("", "");
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || "stop".equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (instance != null) return START_NOT_STICKY;
        instance = this;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Vínculo con TV", NotificationManager.IMPORTANCE_LOW));
        }
        PendingIntent stop = PendingIntent.getService(this, 10,
                new Intent(this, TvShareService.class).setAction("stop"), PendingIntent.FLAG_IMMUTABLE);
        startForeground(1035, new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_share).setOngoing(true)
                .setContentTitle("Nudos · Compartiendo con TV")
                .setContentText("Conexión por red local")
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Desconectar", stop).build());
        try {
            board = new JSONObject(intent.getStringExtra("board"));
            PowerManager manager = (PowerManager) getSystemService(POWER_SERVICE);
            wake = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Nudos:TV");
            wake.acquire();
            String qr = intent.getStringExtra("qr");
            new Thread(() -> {
                try { channel.connect(qr); }
                catch (Exception ignored) { /* onDestroy reports disconnect to the UI */ }
                finally { channel.close(); }
            }, "NudosTV-share").start();
        } catch (Exception e) { stopSelf(); }
        return START_NOT_STICKY;
    }

    public void ready(String qr) {}
    public void connected() {
        main.post(() -> {
            if (instance != this) return;
            paired = true;
            TvLanPlugin.phoneState("sharing");
            publish("", "");
        });
    }
    public void received(String value) {
        main.post(() -> {
            if (instance != this || !paired) return;
            try { command(new JSONObject(value)); }
            catch (Exception e) { stopSelf(); }
        });
    }
    public void closed() { main.post(this::stopSelf); }

    private void publish(String ack, String message) {
        if (!paired) return;
        try {
            JSONObject state = new JSONObject(board.toString());
            JSONArray items = state.getJSONArray("items");
            int hidden = 0;
            for (int i = items.length() - 1; i >= 0; i--) {
                if (completed.contains(items.getJSONObject(i).getString("id"))) {
                    items.remove(i);
                    hidden++;
                }
            }
            state.put("done", state.getInt("done") + hidden);
            TimerForegroundService timer = TimerForegroundService.active();
            state.put("running", timer == null || timer.getKnotId() == null ? "" : timer.getKnotId());
            state.put("remaining", timer == null ? 0 : timer.getRemainingMillis());
            state.put("total", timer == null ? 0 : timer.getTotalSeconds());
            state.put("clock", timer == null ? 0 : timer.getDeadline());
            revision = UUID.randomUUID().toString();
            state.put("revision", revision).put("ack", ack).put("message", message);
            channel.send(state.toString());
        } catch (JSONException e) { stopSelf(); }
    }

    private void command(JSONObject cmd) throws JSONException {
        String ack = cmd.getString("id");
        String action = cmd.getString("action");
        String id = cmd.getString("knot");
        JSONObject item = null;
        JSONArray items = board.getJSONArray("items");
        for (int i = 0; i < items.length(); i++) {
            JSONObject candidate = items.getJSONObject(i);
            if (id.equals(candidate.getString("id"))) item = candidate;
        }
        if (item == null || completed.contains(id) || !revision.equals(cmd.optString("revision"))) {
            publish(ack, "El nudo cambió. Intentá otra vez.");
            return;
        }
        TimerForegroundService timer = TimerForegroundService.active();
        if ("start".equals(action) || "short".equals(action)) {
            if (timer != null) { publish(ack, "Ya hay un reloj activo."); return; }
            int minutes = "short".equals(action) ? 2 : item.optInt("minutes", 25);
            if (minutes < 1 || minutes > 1440) { publish(ack, "Duración inválida."); return; }
            startService(new Intent(this, TimerForegroundService.class)
                    .putExtra("seconds", minutes * 60).putExtra("knot_id", id)
                    .putExtra("title", item.getString("title")));
        } else if ("done".equals(action) || "stop".equals(action)) {
            if (timer != null && id.equals(timer.getKnotId())) {
                new TimerCancelReceiver().onReceive(this, new Intent()
                        .putExtra("remainingSeconds", timer.getRemainingSeconds()));
            }
            if ("done".equals(action)) {
                completed.add(id);
                LockScreenNotifier.enqueue(this, "TV_DONE", id);
                LockScreenPlugin plugin = LockScreenPlugin.getInstance();
                if (plugin != null) plugin.notifyPending();
            }
        } else { publish(ack, "Acción desconocida."); return; }
        publish(ack, "");
    }

    @Override public void onDestroy() {
        instance = null;
        paired = false;
        if (wake != null && wake.isHeld()) wake.release();
        new Thread(channel::close).start();
        TvLanPlugin.phoneState("closed");
        super.onDestroy();
    }
}
