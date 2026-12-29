package com.nudos.app;

import android.content.Context;
import android.content.Intent;
import android.net.*;
import android.os.Handler;
import android.os.Looper;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import androidx.core.content.ContextCompat;
import com.getcapacitor.*;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.net.*;
import java.security.*;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import javax.net.ssl.*;

@CapacitorPlugin(name = "TvLan")
public class TvLanPlugin extends Plugin {
    // Keystore authorizations are fixed at generation. Never reuse the v13 key for TLS.
    private static final String ALIAS = "nudos-tv-server-v2";
    private static final boolean TV = "tv".equals(BuildConfig.FLAVOR);
    private static TvLanPlugin plugin;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile LanChannel server;
    private TvDiscovery discovery;
    private boolean paired;

    @Override public void load() { plugin = this; }

    static void phoneState(String state, String message) {
        if (plugin != null) plugin.signal(state, message);
    }

    private void signal(String state, String data) {
        JSObject event = new JSObject();
        event.put("state", state);
        event.put("data", data);
        notifyListeners("link", event);
    }

    private InetAddress localAddress() throws Exception {
        ConnectivityManager cm = (ConnectivityManager) getContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        for (Network network : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            LinkProperties props = cm.getLinkProperties(network);
            if (caps == null || props == null || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
            for (LinkAddress item : props.getLinkAddresses()) {
                InetAddress ip = item.getAddress();
                if (ip instanceof Inet4Address && ip.isSiteLocalAddress()) return ip;
            }
        }
        throw new java.io.IOException("Sin red local");
    }

    private void serve(LanChannel channel, String saved) throws Exception {
        InetAddress ip = localAddress();
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(ALIAS)) {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC", "AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    // Android TLS can pass a precomputed digest to the EC key for signing.
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256,
                            KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .build());
            generator.generateKeyPair();
        }
        X509Certificate certificate = (X509Certificate) store.getCertificate(ALIAS);
        PrivateKey key = (PrivateKey) store.getKey(ALIAS, null);
        channel.listen(ip, key, certificate, saved);
    }

    @PluginMethod public void listen(PluginCall call) {
        if (!TV) { call.reject("Solo TV"); return; }
        main.post(() -> {
            stopServer();
            String saved = TvPairing.read(getContext());
            TvPairing.pause(getContext(), false);
            class Listener implements LanChannel.Events {
                final LanChannel channel = new LanChannel(this);
                private void emit(String state, String data) {
                    main.post(() -> {
                        if (channel != server) return;
                        if ("paired".equals(state) || "closed".equals(state)) stopDiscovery();
                        if ("paired".equals(state)) paired = true;
                        if ("closed".equals(state)) { server = null; paired = false; }
                        signal(state, data);
                    });
                }
                public void ready(String qr) { emit("qr", qr); }
                public void waiting(String pin, int port) {
                    main.post(() -> {
                        if (server != channel || paired) return;
                        discovery = new TvDiscovery(getContext());
                        discovery.announce(pin, port);
                        signal("waiting", "");
                    });
                }
                public void remember(String value) throws java.io.IOException {
                    synchronized (TvPairing.class) {
                        if (server != channel) throw new java.io.IOException("Session closed");
                        TvPairing.save(getContext(), value);
                    }
                }
                public void phase(String step) { emit("handshake", step); }
                public void connected() { emit("paired", ""); }
                public void received(String value) { emit("board", value); }
                public void closed() { emit("closed", ""); }
            }
            LanChannel channel = new Listener().channel;
            server = channel;
            new Thread(() -> {
                try { serve(channel, saved); }
                catch (Exception e) { android.util.Log.w("NudosTV", "No se pudo abrir el enlace", e); }
                finally { channel.close(); }
            }, "NudosTV-listen").start();
            call.resolve();
        });
    }

    @PluginMethod public void send(PluginCall call) {
        main.post(() -> {
            if (!paired || server == null) { call.reject("TV desconectada"); return; }
            server.send(call.getData().toString());
            call.resolve();
        });
    }

    @PluginMethod public void share(PluginCall call) {
        if (TV) { call.reject("Solo celular"); return; }
        try {
            boolean resume = Boolean.TRUE.equals(call.getBoolean("resume", false));
            String saved = TvPairing.read(getContext());
            if (resume != (saved != null)) { call.reject("Revisá el vínculo guardado."); return; }
            TvPairing.pause(getContext(), false);
            Intent intent = new Intent(getContext(), TvShareService.class)
                    .putExtra("resume", resume).putExtra("qr", call.getString("qr"))
                    .putExtra("board", call.getObject("board").toString());
            ContextCompat.startForegroundService(getContext(), intent);
            call.resolve();
        } catch (Exception e) {
            call.reject("Android no inició el servicio de TV (" + e.getClass().getSimpleName() + ").");
        }
    }

    @PluginMethod public void update(PluginCall call) {
        main.post(() -> {
            TvShareService.update(call.getData());
            call.resolve();
        });
    }

    @PluginMethod public void state(PluginCall call) {
        main.post(() -> {
            JSObject result = new JSObject();
            result.put("tv", TV);
            result.put("remembered", TvPairing.read(getContext()) != null);
            result.put("paused", TvPairing.paused(getContext()));
            result.put("sharing", TvShareService.paired());
            result.put("phase", TvShareService.currentPhase());
            result.put("error", TvShareService.lastError());
            call.resolve(result);
        });
    }

    @PluginMethod public void history(PluginCall call) {
        Context ctx = getContext();
        JSObject result = new JSObject();
        result.put("linkLoss", ctx.getSharedPreferences("tv_preferences", 0).getLong("lastLinkLoss", 0));
        result.put("version", BuildConfig.VERSION_NAME);
        result.put("supported", android.os.Build.VERSION.SDK_INT >= 30);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                result.put("exits", ExitHistory.read(ctx));
            } catch (RuntimeException e) {
                result.put("unavailable", true);
            }
        }
        call.resolve(result);
    }

    @androidx.annotation.RequiresApi(30)
    private static class ExitHistory {
        static JSArray read(Context ctx) {
            android.app.ActivityManager manager = ctx.getSystemService(android.app.ActivityManager.class);
            JSArray exits = new JSArray();
            String app = ctx.getPackageName();
            for (android.app.ApplicationExitInfo info : manager.getHistoricalProcessExitReasons(app, 0, 20)) {
                if (!app.equals(info.getProcessName())) continue;
                JSObject row = new JSObject();
                row.put("time", info.getTimestamp());
                row.put("reason", info.getReason());
                exits.put(row);
                if (exits.length() == 5) break;
            }
            return exits;
        }
    }

    private void stopDiscovery() {
        if (discovery != null) discovery.stop();
        discovery = null;
    }

    private void stopServer() {
        stopDiscovery();
        LanChannel old = server;
        server = null;
        paired = false;
        if (old != null) new Thread(old::close).start();
    }

    @PluginMethod public void stop(PluginCall call) {
        main.post(() -> {
            stopServer();
            if (!TV) {
                TvShareService.cancelReconnect();
                getContext().stopService(new Intent(getContext(), TvShareService.class));
            }
            if (Boolean.TRUE.equals(call.getBoolean("forget", false))) TvPairing.forget(getContext());
            else TvPairing.pause(getContext(), true);
            call.resolve();
        });
    }

    @Override protected void handleOnDestroy() {
        stopServer();
        if (plugin == this) plugin = null;
    }
}
