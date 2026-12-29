package com.nudos.app;

import android.app.*;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.*;
import androidx.core.app.NotificationCompat;
import org.json.*;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** The phone owns timers and actions even when Android suspends the WebView. */
public class TvShareService extends Service {
    private static final String CHANNEL = "nudos_tv";
    private static TvShareService instance;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile LanChannel channel;
    private TvDiscovery discovery;
    private volatile boolean stopping;
    private boolean reconnecting;
    private String target;
    private int retrySeconds;
    private final Runnable retry = () -> {
        if (instance == this && !stopping && reconnecting && channel == null) dial(target, true);
    };

    static void cancelReconnect() {
        if (instance != null) {
            instance.stopping = true;
            instance.main.removeCallbacks(instance.retry);
        }
    }
    private final Set<String> completed = new HashSet<>();
    private final Set<String> pendingDone = new HashSet<>();
    private final Runnable remind = () -> {
        if (instance != this || pendingDone.isEmpty()) return;
        LockScreenPlugin plugin = LockScreenPlugin.getInstance();
        if (plugin != null) plugin.notifyPending();
    };

    static void confirmDone(String id, boolean done) {
        TvShareService current = instance;
        if (current == null || !current.pendingDone.remove(id)) return;
        current.publish("", done ? "Guardado en Hechos." : "El nudo cambió en el celular. Revisá su estado.");
    }
    private PowerManager.WakeLock wake;
    private JSONObject board;
    private String revision = "";
    private boolean paired;

    private static String lastError = "";
    private volatile String phase = "service";
    private final Runnable timeout = () -> {
        if (instance == this && !paired) {
            lastError = failure(phase);
            stopSelf();
        }
    };

    static boolean paired() { return instance != null && instance.paired; }
    static String currentPhase() { return instance == null ? "" : instance.phase; }
    static String lastError() { return lastError; }

    private static String failure(String step) {
        switch (step) {
            case "service": return "Android no pudo iniciar el servicio de TV. Reintentá con Nudos abierto.";
            case "network": return "Red: la TV no responde. Usá la misma red local, sin aislamiento de invitados, y generá otro QR.";
            case "tls": return "Conexión segura: no se pudo verificar la TV. Revisá la fecha y hora de ambos equipos y generá otro QR.";
            case "pair": return "La TV no confirmó el código. Volvé a Vincular celular y escaneá el QR nuevo.";
            case "wifi": return "No se encontró WiFi. Conectá el celular a la red de la TV.";
            default: return "No se pudo iniciar el vínculo. Generá otro QR en Nudos TV.";
        }
    }

    private javax.net.SocketFactory localNetwork() throws java.io.IOException {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        for (Network network : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            if (caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) {
                return network.getSocketFactory();
            }
        }
        throw new java.io.IOException("Sin WiFi");
    }

    private void phase(String step) {
        if (reconnecting) return;
        phase = step;
        main.post(() -> {
            if (instance == this && !paired) TvLanPlugin.phoneState("connecting", step);
        });
    }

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
            stopping = true;
            TvPairing.pause(this, true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (instance != null) return START_NOT_STICKY;
        instance = this;
        lastError = "";
        main.postDelayed(timeout, 20000);
        try {
            startForeground(1035, notification());
        } catch (RuntimeException e) {
            lastError = "Android no pudo iniciar el servicio de TV (" + e.getClass().getSimpleName() + ").";
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            board = new JSONObject(intent.getStringExtra("board"));
            PowerManager manager = (PowerManager) getSystemService(POWER_SERVICE);
            wake = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Nudos:TV");
            wake.setReferenceCounted(false);
            if (intent.getBooleanExtra("resume", false)) waitForTv();
            else dial(intent.getStringExtra("qr"), false);
        } catch (Exception e) { lastError = failure("service"); stopSelf(); }
        return START_NOT_STICKY;
    }

    private Notification notification() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Vínculo con TV", NotificationManager.IMPORTANCE_LOW));
        }
        PendingIntent stop = PendingIntent.getService(this, 10,
                new Intent(this, TvShareService.class).setAction("stop"), PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_share).setOngoing(true)
                .setContentTitle("Nudos · Vínculo con TV")
                .setContentText(reconnecting ? "Esperando que abras Nudos TV" : "Conexión por red local")
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Pausar", stop).build();
    }

    private void updateNotification() {
        // The service is already in the foreground. A status change must not restart it.
        try {
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            manager.notify(1035, notification());
        } catch (RuntimeException e) {
            android.util.Log.w("NudosTV", "Notification update: " + e.getClass().getSimpleName());
        }
    }

    private void waitForTv() {
        paired = false;
        main.removeCallbacks(timeout);
        main.removeCallbacks(retry);
        if (stopping || instance != this) return;
        target = TvPairing.read(this);
        if (target == null || TvPairing.paused(this)) { stopSelf(); return; }
        reconnecting = true;
        phase = "waiting";
        lastError = "";
        if (wake.isHeld()) wake.release();
        updateNotification();
        TvLanPlugin.phoneState("waiting", "");
        String[] fields = target.split("\\|");
        discovery = new TvDiscovery(this);
        discovery.find(fields[3], (host, port) -> {
            if (!reconnecting || stopping) return;
            target = "NUDOS2|" + host + "|" + port + "|" + fields[3] + "|" + fields[4];
            if (channel == null) {
                main.removeCallbacks(retry);
                retry.run();
            }
        });
        retrySeconds = 2;
        main.postDelayed(retry, 500);
    }

    private void dial(String endpoint, boolean resume) {
        class Attempt implements LanChannel.Events {
            final LanChannel link = new LanChannel(this);
            private boolean current() { return channel == link && !stopping; }
            public void ready(String qr) {}
            public void phase(String step) { if (current()) TvShareService.this.phase(step); }
            public void remember(String value) throws java.io.IOException {
                synchronized (TvPairing.class) {
                    if (!current()) throw new java.io.IOException("Session closed");
                    if (!value.equals(TvPairing.read(TvShareService.this))) TvPairing.save(TvShareService.this, value);
                }
            }
            public void connected() {
                main.post(() -> {
                    if (!current()) return;
                    if (discovery != null) discovery.stop();
                    discovery = null;
                    main.removeCallbacks(timeout);
                    if (!wake.isHeld()) wake.acquire();
                    paired = true;
                    reconnecting = false;
                    phase = "sharing";
                    updateNotification();
                    TvLanPlugin.phoneState("sharing", "");
                    publish("", "");
                });
            }
            public void received(String value) {
                main.post(() -> {
                    if (!current() || !paired) return;
                    try { command(new JSONObject(value)); }
                    catch (Exception e) { stopSelf(); }
                });
            }
            public void closed() {
                main.post(() -> {
                    if (!current()) return;
                    channel = null;
                    if (paired) {
                        paired = false;
                        getSharedPreferences("tv_preferences", 0).edit()
                                .putLong("lastLinkLoss", System.currentTimeMillis()).apply();
                        waitForTv();
                    }
                    else if (reconnecting) {
                        main.postDelayed(retry, target.equals(endpoint) ? retrySeconds * 1000L : 0);
                        retrySeconds = Math.min(30, retrySeconds * 2);
                    } else stopSelf();
                });
            }
        }
        LanChannel attempt = new Attempt().link;
        channel = attempt;
        new Thread(() -> {
            try {
                if (!resume) phase("wifi");
                javax.net.SocketFactory network = localNetwork();
                if (!resume) phase("qr");
                attempt.connect(endpoint, network, resume);
            } catch (Exception e) {
                if (!resume) {
                    String error = failure(phase) + " (" + e.getClass().getSimpleName() + ")";
                    main.post(() -> {
                        if (channel == attempt && !paired) lastError = error;
                    });
                }
            } finally { attempt.close(); }
        }, "NudosTV-share").start();
    }

    private void publish(String ack, String message) {
        if (!paired || stopping || channel == null) return;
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
            state.put("canSetDuration", true);
            state.put("running", timer == null || timer.getKnotId() == null ? "" : timer.getKnotId());
            state.put("remaining", timer == null ? 0 : timer.getRemainingMillis());
            state.put("total", timer == null ? 0 : timer.getTotalSeconds());
            state.put("clock", timer == null ? 0 : timer.getDeadline());
            revision = UUID.randomUUID().toString();
            if (!pendingDone.isEmpty() && message.isEmpty()) message = "Pendiente de guardar. Abrí Nudos en el celular.";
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
        if (pendingDone.contains(id)) {
            remind.run();
            publish(ack, "");
            return;
        }
        if (item == null || completed.contains(id) || !revision.equals(cmd.optString("revision"))) {
            publish(ack, "El nudo cambió. Intentá otra vez.");
            return;
        }
        TimerForegroundService timer = TimerForegroundService.active();
        if ("start".equals(action) || "short".equals(action)) {
            if (timer != null) { publish(ack, "Ya hay un reloj activo."); return; }
            int minutes = "short".equals(action) ? 2 : 5;
            startService(new Intent(this, TimerForegroundService.class)
                    .putExtra("seconds", minutes * 60).putExtra("knot_id", id)
                    .putExtra("title", item.getString("title")));
        } else if ("duration".equals(action)) {
            int minutes = cmd.optInt("minutes", 0);
            switch (minutes) {
                case 1: case 2: case 3: case 5: case 10: case 15: case 20: case 25: case 30:
                    break;
                default: publish(ack, "Duración inválida."); return;
            }
            if (timer == null || !timer.changeDuration(id, minutes)) {
                publish(ack, "El reloj ya no está activo.");
                return;
            }
        } else if ("done".equals(action) || "stop".equals(action)) {
            if ("done".equals(action) && !LockScreenNotifier.enqueue(this, "TV_DONE", id)) {
                publish(ack, "No se pudo guardar la acción. Intentá otra vez.");
                return;
            }
            if (timer != null && id.equals(timer.getKnotId())) {
                new TimerCancelReceiver().onReceive(this, new Intent()
                        .putExtra("remainingSeconds", timer.getRemainingSeconds()));
            }
            if ("done".equals(action)) {
                pendingDone.add(id);
                remind.run();
                main.postDelayed(remind, 1500);
                main.postDelayed(remind, 5000);
            }
        } else { publish(ack, "Acción desconocida."); return; }
        publish(ack, "");
    }

    @Override public void onDestroy() {
        stopping = true;
        main.removeCallbacks(retry);
        if (discovery != null) discovery.stop();
        main.removeCallbacks(timeout);
        instance = null;
        main.removeCallbacks(remind);
        paired = false;
        if (wake != null && wake.isHeld()) wake.release();
        LanChannel old = channel;
        if (old != null) new Thread(old::close).start();
        TvLanPlugin.phoneState("closed", lastError);
        super.onDestroy();
    }
}
