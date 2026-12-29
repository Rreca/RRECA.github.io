package com.nudos.app;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONArray;

@CapacitorPlugin(name = "LockScreenPlugin")
public class LockScreenPlugin extends Plugin {

    private static LockScreenPlugin instance;

    static LockScreenPlugin getInstance() {
        return instance;
    }

    @Override
    public void load() {
        instance = this;
    }

    @PluginMethod()
    public void setEnabled(PluginCall call) {
        boolean enabled = Boolean.TRUE.equals(call.getBoolean("enabled", false));
        LockScreenNotifier.setEnabled(getContext(), enabled);
        call.resolve();
    }

    @PluginMethod()
    public void isEnabled(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("enabled", LockScreenNotifier.isEnabled(getContext()));
        call.resolve(ret);
    }

    @PluginMethod()
    public void refresh(PluginCall call) {
        LockScreenNotifier.refresh(getContext());
        call.resolve();
    }

    @PluginMethod()
    public void consumePendingActions(PluginCall call) {
        JSObject ret = new JSObject();
        try {
            ret.put("actions", new JSArray(LockScreenNotifier.consumePending(getContext())));
        } catch (Exception e) {
            ret.put("actions", new JSArray());
        }
        call.resolve(ret);
    }

    @PluginMethod
    public void acknowledgeTv(PluginCall call) {
        try {
            String id = LockScreenNotifier.acknowledgeTv(getContext(), call.getString("receipt"));
            if (id != null) {
                boolean done = Boolean.TRUE.equals(call.getBoolean("done", false));
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                        TvShareService.confirmDone(id, done));
            }
            call.resolve();
        } catch (Exception e) { call.reject("No se pudo confirmar la acción de TV"); }
    }

    void notifyPending() {
        notifyListeners("lockScreenAction", new JSObject());
    }
}
