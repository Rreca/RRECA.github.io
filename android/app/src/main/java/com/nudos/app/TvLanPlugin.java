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
    private static final String ALIAS = "nudos-tv-server";
    private static final boolean TV = "tv".equals(BuildConfig.FLAVOR);
    private static TvLanPlugin plugin;
    private final Handler main = new Handler(Looper.getMainLooper());
    private LanChannel server;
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

    private void serve(LanChannel channel) throws Exception {
        InetAddress ip = localAddress();
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(ALIAS)) {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC", "AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .build());
            generator.generateKeyPair();
        }
        X509Certificate certificate = (X509Certificate) store.getCertificate(ALIAS);
        PrivateKey key = (PrivateKey) store.getKey(ALIAS, null);
        // Expose only the identity shown in this QR to the server socket.
        X509KeyManager identity = new X509KeyManager() {
            public String chooseServerAlias(String type, Principal[] issuers, Socket socket) {
                return "EC".equals(type) ? ALIAS : null;
            }
            public String[] getServerAliases(String type, Principal[] issuers) {
                return "EC".equals(type) ? new String[]{ALIAS} : null;
            }
            public String[] getClientAliases(String type, Principal[] issuers) { return null; }
            public String chooseClientAlias(String[] types, Principal[] issuers, Socket socket) { return null; }
            public PrivateKey getPrivateKey(String alias) { return ALIAS.equals(alias) ? key : null; }
            public X509Certificate[] getCertificateChain(String alias) {
                return ALIAS.equals(alias) ? new X509Certificate[]{certificate} : null;
            }
        };
        channel.listen(ip, new KeyManager[]{identity}, certificate);
    }

    @PluginMethod public void listen(PluginCall call) {
        if (!TV) { call.reject("Solo TV"); return; }
        main.post(() -> {
            stopServer();
            class Listener implements LanChannel.Events {
                final LanChannel channel = new LanChannel(this);
                private void emit(String state, String data) {
                    main.post(() -> {
                        if (channel != server) return;
                        if ("paired".equals(state)) paired = true;
                        if ("closed".equals(state)) { server = null; paired = false; }
                        signal(state, data);
                    });
                }
                public void ready(String qr) { emit("qr", qr); }
                public void connected() { emit("paired", ""); }
                public void received(String value) { emit("board", value); }
                public void closed() { emit("closed", ""); }
            }
            LanChannel channel = new Listener().channel;
            server = channel;
            new Thread(() -> {
                try { serve(channel); }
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
            Intent intent = new Intent(getContext(), TvShareService.class)
                    .putExtra("qr", call.getString("qr")).putExtra("board", call.getObject("board").toString());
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
            result.put("sharing", TvShareService.paired());
            result.put("phase", TvShareService.currentPhase());
            result.put("error", TvShareService.lastError());
            call.resolve(result);
        });
    }

    private void stopServer() {
        LanChannel old = server;
        server = null;
        paired = false;
        if (old != null) new Thread(old::close).start();
    }

    @PluginMethod public void stop(PluginCall call) {
        main.post(() -> {
            stopServer();
            if (!TV) getContext().stopService(new Intent(getContext(), TvShareService.class));
            call.resolve();
        });
    }

    @Override protected void handleOnDestroy() {
        stopServer();
        if (plugin == this) plugin = null;
    }
}
