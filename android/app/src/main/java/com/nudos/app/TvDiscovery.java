package com.nudos.app;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import java.net.Inet4Address;

/** DNS-SD is a location hint only. TLS still verifies the full pinned certificate. */
final class TvDiscovery {
    interface Found { void endpoint(String host, int port); }
    private static final String TYPE = "_nudostv._tcp.";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final NsdManager nsd;
    private NsdManager.RegistrationListener registration;
    private NsdManager.DiscoveryListener discovery;
    private boolean stopped;

    TvDiscovery(Context context) {
        nsd = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
    }

    private static String name(String pin) { return "Nudos-" + pin.substring(0, 20); }

    void announce(String pin, int port) {
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceType(TYPE);
        info.setServiceName(name(pin));
        info.setPort(port);
        registration = new NsdManager.RegistrationListener() {
            public void onRegistrationFailed(NsdServiceInfo s, int code) {}
            public void onUnregistrationFailed(NsdServiceInfo s, int code) {}
            public void onServiceRegistered(NsdServiceInfo s) {}
            public void onServiceUnregistered(NsdServiceInfo s) {}
        };
        try { if (nsd != null) nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration); }
        catch (RuntimeException ignored) { registration = null; }
    }

    void find(String pin, Found found) {
        discovery = new NsdManager.DiscoveryListener() {
            public void onDiscoveryStarted(String type) {}
            public void onDiscoveryStopped(String type) {}
            public void onStartDiscoveryFailed(String type, int code) {}
            public void onStopDiscoveryFailed(String type, int code) {}
            public void onServiceLost(NsdServiceInfo s) {}
            public void onServiceFound(NsdServiceInfo info) {
                if (!name(pin).equals(info.getServiceName())) return;
                main.post(() -> {
                    if (stopped) return;
                    try {
                        nsd.resolveService(info, new NsdManager.ResolveListener() {
                            public void onResolveFailed(NsdServiceInfo s, int code) {}
                            public void onServiceResolved(NsdServiceInfo s) {
                                main.post(() -> {
                                    if (!stopped && s.getHost() instanceof Inet4Address && s.getHost().isSiteLocalAddress()
                                            && s.getPort() > 0 && s.getPort() <= 65535) {
                                        found.endpoint(s.getHost().getHostAddress(), s.getPort());
                                    }
                                });
                            }
                        });
                    } catch (RuntimeException ignored) { /* Cached endpoint remains available. */ }
                });
            }
        };
        try { if (nsd != null) nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, discovery); }
        catch (RuntimeException ignored) { discovery = null; }
    }

    void stop() {
        stopped = true;
        if (nsd == null) return;
        try { if (registration != null) nsd.unregisterService(registration); }
        catch (RuntimeException ignored) {}
        try { if (discovery != null) nsd.stopServiceDiscovery(discovery); }
        catch (RuntimeException ignored) {}
        registration = null;
        discovery = null;
    }
}
