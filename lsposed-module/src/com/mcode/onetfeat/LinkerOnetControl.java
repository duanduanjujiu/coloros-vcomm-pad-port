package com.mcode.onetfeat;

import android.content.Context;
import android.os.Bundle;
import android.util.Log;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Manual connect/disconnect for the OnePlus 13, using the same Linker/ONet
 * primitives as the OEM Device Space UI. Linker loads its pcconnection plugin
 * with Shadow, so the plugin classes are reached through the plugin classloader.
 * All SDK calls block for up to a few seconds and are therefore run off the UI thread.
 */
final class LinkerOnetControl {
    private static final String TAG = "onetfeat-detail";
    // Must match HOST_DVD / HOST_MODEL_ID in Hook.java for your own devices.
    private static final String HOST_DVD_SUFFIX = "REPLACE_WITH_HOST_DVD_SUFFIX";
    private static final String HOST_MODEL_ID = "REPLACE_WITH_HOST_MODEL_ID";

    private static final String CLS_UTIL =
            "com.oplus.linker.synergy.wiseconnect.senseless.SenselessConnectionUtil";
    private static final String CLS_SDK =
            "com.oplus.linker.synergy.thirdapi.onet.OnetSdkWrapper";
    private static final String CLS_MGR =
            "com.oplus.linker.synergy.wiseconnect.senseless.SenselessConnectManager";
    private static final String CLS_DEVICE = "com.oplus.onet.device.ONetDevice";
    private static final String CLS_OPTION = "com.oplus.onet.link.ONetConnectOption";

    private static ClassLoader pluginLoader;
    private static String pluginKey;
    private static Class<?> utilClass;
    private static Class<?> sdkClass;
    private static Class<?> deviceClass;
    private static Class<?> optionClass;
    private static Class<?> managerClass;

    interface Callback {
        /** Called on a worker thread. success=false means the request could not be issued. */
        void done(boolean success, String message);
    }

    private static final class Target {
        final Object device;
        final String from;
        Target(Object device, String from) { this.device = device; this.from = from; }
    }

    private LinkerOnetControl() {}

    private static synchronized void init(Context context) throws Exception {
        if (utilClass != null && sdkClass != null && deviceClass != null
                && optionClass != null && managerClass != null) return;
        // Module classes live in LSPosed's in-memory loader; the Linker classes must be
        // resolved through the host application's own loader instead.
        final ClassLoader host = context.getClassLoader();
        final Class<?> lib = Class.forName("com.oplus.linker.host.PluginLibManager", true, host);
        final Object manager = lib.getMethod("getPluginManager").invoke(null);
        if (manager == null) throw new IllegalStateException("Linker plugin manager not ready");
        final Method getLoader = manager.getClass().getMethod("getPluginClassLoader", List.class);

        final List<String> keys = new ArrayList<>();
        try {
            final Class<?> cfg = Class.forName(
                    "com.oplus.linker.host.config.PluginConfigManager", true, host);
            final Object configs = cfg.getMethod("getPluginConfigs").invoke(null);
            if (configs instanceof Map) {
                for (Object k : ((Map<?, ?>) configs).keySet()) {
                    String s = String.valueOf(k);
                    if (s.toLowerCase(java.util.Locale.ROOT).contains("pcconnection")) keys.add(s);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "read plugin config keys failed: " + describe(t));
        }
        for (String fallback : new String[]{"plugin-pcconnection", "pcconnection", "plugin_pcconnection"}) {
            if (!keys.contains(fallback)) keys.add(fallback);
        }

        Throwable last = null;
        for (String key : keys) {
            try {
                Object loader = getLoader.invoke(manager, Collections.singletonList(key));
                if (!(loader instanceof ClassLoader)) {
                    Log.w(TAG, "plugin loader null for key=" + key);
                    continue;
                }
                ClassLoader cl = (ClassLoader) loader;
                Class<?> util = Class.forName(CLS_UTIL, true, cl);
                Class<?> sdk = Class.forName(CLS_SDK, true, cl);
                Class<?> device = Class.forName(CLS_DEVICE, true, cl);
                Class<?> option = Class.forName(CLS_OPTION, true, cl);
                Class<?> mgrClass = Class.forName(CLS_MGR, true, cl);
                utilClass = util;
                sdkClass = sdk;
                deviceClass = device;
                optionClass = option;
                managerClass = mgrClass;
                pluginLoader = cl;
                pluginKey = key;
                Log.i(TAG, "plugin bridge ready key=" + key + " loader=" + cl);
                return;
            } catch (Throwable t) {
                last = t;
                Log.w(TAG, "plugin key " + key + " not usable: " + describe(t));
            }
        }
        throw new IllegalStateException("Linker pcconnection plugin classes unavailable"
                + (last == null ? "" : ": " + describe(last)), last);
    }

    private static Object sdkInstance(Context context) throws Exception {
        init(context);
        Method m = sdkClass.getMethod("getMInstance");
        Object wrapper = m.invoke(null);
        if (wrapper == null) throw new IllegalStateException("ONet SDK wrapper unavailable");
        return wrapper;
    }

    private static Object cachedDevices(Object wrapper, Bundle query) throws Exception {
        Method m = sdkClass.getMethod("getCachedDevicesWithBundle", Bundle.class);
        try {
            return m.invoke(wrapper, query);
        } catch (InvocationTargetException e) {
            throw asException(e.getCause());
        }
    }

    private static Target findHost(Context context, boolean preferConnected) throws Exception {
        Object wrapper = sdkInstance(context);
        Log.i(TAG, "ONet SDK init=" + safeCall(wrapper, "isOnetInit", new Class<?>[0]));

        final Map<String, Bundle> queries = new LinkedHashMap<>();
        Bundle connected = new Bundle();
        connected.putInt("cached_dev_bundle_key_connection_type", 2);
        Bundle byModel = new Bundle();
        byModel.putString("cached_dev_bundle_key_model_id", HOST_MODEL_ID);
        Bundle nearby = new Bundle();
        nearby.putInt("cached_dev_bundle_key_online_state", 0);
        Bundle sameAccountOnline = new Bundle();
        sameAccountOnline.putInt("cached_dev_bundle_key_online_state", 1);
        sameAccountOnline.putInt("cached_dev_bundle_key_account_level", 1);
        Bundle onlineAll = new Bundle();
        onlineAll.putInt("cached_dev_bundle_key_online_state", 1);
        Bundle state2 = new Bundle();
        state2.putInt("cached_dev_bundle_key_online_state", 2);
        queries.put("connection_type=2", connected);
        queries.put("model_id=" + HOST_MODEL_ID, byModel);
        queries.put("nearby=0", nearby);
        queries.put("online=1,account=1", sameAccountOnline);
        queries.put("online=1", onlineAll);
        queries.put("online=2", state2);

        Target found = null;
        for (Map.Entry<String, Bundle> q : queries.entrySet()) {
            try {
                Object raw = cachedDevices(wrapper, q.getValue());
                if (!(raw instanceof List)) {
                    Log.i(TAG, "cached[" + q.getKey() + "] -> " + raw);
                    continue;
                }
                int n = ((List<?>) raw).size();
                Log.i(TAG, "cached[" + q.getKey() + "] -> " + n + " device(s)");
                for (Object dev : (List<?>) raw) {
                    String desc = String.valueOf(dev);
                    Log.i(TAG, "  device " + oneLine(desc));
                    if (found == null && isHost(dev)) found = new Target(dev, q.getKey());
                }
            } catch (Throwable t) {
                Log.w(TAG, "cached[" + q.getKey() + "] failed: " + describe(t));
            }
        }
        if (found == null && preferConnected) {
            // No better source: try the OEM connection-list accessor by local type string.
            try {
                Object raw = safeCall(wrapper, "getConnectionList", new Class<?>[]{String.class}, "");
                if (raw instanceof List) {
                    Log.i(TAG, "getConnectionList -> " + ((List<?>) raw).size() + " device(s)");
                    for (Object dev : (List<?>) raw) {
                        if (isHost(dev)) { found = new Target(dev, "connectionList"); break; }
                    }
                }
            } catch (Throwable t) { Log.w(TAG, "getConnectionList failed: " + describe(t)); }
        }
        return found;
    }

    private static boolean isHost(Object dev) {
        if (dev == null) return false;
        try {
            Object dvdObj = safeCall(dev, "getDvd", new Class<?>[0]);
            if (dvdObj instanceof byte[]) {
                byte[] b = (byte[]) dvdObj;
                StringBuilder hex = new StringBuilder();
                for (byte x : b) hex.append(String.format(java.util.Locale.ROOT, "%02X", x & 0xff));
                if (hex.toString().toUpperCase(java.util.Locale.ROOT).endsWith(HOST_DVD_SUFFIX)) return true;
            }
            String desc = String.valueOf(dev);
            if (desc.contains(HOST_DVD_SUFFIX) || desc.contains("一加 13") || desc.contains("一加13")) return true;
            Object dvdStr = safeCall(dev, "getDvdStr", new Class<?>[0]);
            return dvdStr instanceof String && ((String) dvdStr).toUpperCase(java.util.Locale.ROOT).endsWith(HOST_DVD_SUFFIX);
        } catch (Throwable t) {
            Log.w(TAG, "isHost failed: " + describe(t));
            return false;
        }
    }

    static void connect(Context context, boolean resetStaleLink, Callback callback) {
        final Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    init(app);
                    Target t = findHost(app, false);
                    if (t == null) {
                        callback.done(false, "未发现一加 13。请确认主机已解锁亮屏、蓝牙和通信共享已开启，稍后重试");
                        return;
                    }
                    if (resetStaleLink) {
                        Object stateObj = safeCall(t.device, "getCurrentState", new Class<?>[0]);
                        Log.i(TAG, "manual connect: live link is down, ONet reports state=" + stateObj);
                        // ONet's LinkManager treats a cached logical "connected" device as
                        // already connected and ignores connect(). After a long suspend the
                        // P2P/ovnet carrier can be gone while that cache stays at 2. Clear
                        // that stale logical link first, exactly as the OEM Disconnect does.
                        if (stateObj instanceof Integer && ((Integer) stateObj).intValue() == 2) {
                            Method disconnect = utilClass.getMethod(
                                    "disConnectDevice", Context.class, deviceClass, boolean.class);
                            Log.i(TAG, "manual connect: clearing stale logical link before reconnect");
                            disconnect.invoke(null, app, t.device, false);
                            Thread.sleep(1800L);
                            Target refreshed = findHost(app, false);
                            if (refreshed != null) t = refreshed;
                        }
                    }
                    // Use the OEM nearby-connect helper once the stale logical link is
                    // cleared. It marks the cached ONetDevice as connecting, sends the
                    // official onet.connect broadcast and updates nearby-connect state.
                    // Calling it while a stale "online" entry exists is not enough: in
                    // that case the OEM helper only sends onet.disconnect.
                    Method nearbyConnect = utilClass.getMethod("nearbyConnect", deviceClass);
                    Log.i(TAG, "manual connect -> SenselessConnectionUtil.nearbyConnect from "
                            + t.from + " (after stale-link reset if needed)");
                    nearbyConnect.invoke(null, t.device);
                    callback.done(true, "已发起连接请求");
                } catch (Throwable e) {
                    Log.e(TAG, "manual connect failed", unwrap(e));
                    callback.done(false, "连接失败：" + concise(e));
                }
            }
        }, "onetfeat-connect").start();
    }

    static void disconnect(Context context, Callback callback) {
        final Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    init(app);
                    Target t = findHost(app, true);
                    if (t == null) {
                        callback.done(false, "未找到正在连接的一加 13；自动连接已关闭");
                        return;
                    }
                    Method m = utilClass.getMethod("disConnectDevice", Context.class, deviceClass, boolean.class);
                    Log.i(TAG, "manual disconnect -> disConnectDevice from " + t.from);
                    // true makes the OEM helper always send notify_main_disconnect_peer
                    // (CastEngine sends "synergy_disconnect" to the host). With false it is
                    // only sent if the target is still in the cached connected list, so the
                    // P2P link could be gone while the host Device Space stayed green.
                    m.invoke(null, app, t.device, true);
                    // disConnectDevice only tears down ONet/VirtualComm. A cool-down OAF/BT
                    // control session can remain attached (or an in-flight request can
                    // re-attach it seconds later), which keeps the host Device Space green
                    // as if still connected even though p2p0 is already down. Complete the
                    // teardown through the same plugin entry points the OEM UI uses.
                    Object option = optionClass.getDeclaredConstructor().newInstance();
                    optionClass.getMethod("setConnectionType", int.class).invoke(option, 32);
                    optionClass.getMethod("setChannelType", int.class).invoke(option, 0);
                    optionClass.getMethod("setP2pGoPriority", byte.class).invoke(option, (byte) 1);
                    Bundle extra = new Bundle();
                    extra.putBoolean("onet_disconnect_is_active", true);
                    extra.putBoolean("onet_disconnect_is_blacklist", true);
                    optionClass.getMethod("setExtraData", Bundle.class).invoke(option, extra);
                    // ONet main process owns the in-flight LinkRequest queue; cancel it first
                    // so a pairing/OAF step already in progress cannot race this teardown.
                    try {
                        Method cancel = sdkClass.getMethod("cancelConnect", deviceClass, optionClass);
                        cancel.invoke(sdkInstance(app), t.device, option);
                        Log.i(TAG, "manual disconnect -> OnetSdkWrapper.cancelConnect");
                    } catch (Throwable ct) {
                        Log.w(TAG, "cancelConnect failed: " + describe(ct));
                    }
                    try {
                        Method sdkDisconnect = sdkClass.getMethod("disconnect", deviceClass, optionClass);
                        sdkDisconnect.invoke(sdkInstance(app), t.device, option);
                        Log.i(TAG, "manual disconnect -> OnetSdkWrapper.disconnect blacklist=true");
                    } catch (Throwable dt) {
                        Log.w(TAG, "direct ONet disconnect failed: " + describe(dt));
                    }
                    try {
                        // Goes through the plugin's public broadcast API so its
                        // ConnectionManager records nearby-disconnect and calls
                        // setNearbyDisConnect(true), which the direct wrapper call skips.
                        Object mgr = managerClass.getMethod("getInstance").invoke(null);
                        managerClass.getMethod("disconnect", deviceClass, optionClass, boolean.class)
                                .invoke(mgr, t.device, option, true);
                        utilClass.getMethod("setNearbyDisConnect", boolean.class).invoke(null, true);
                        Log.i(TAG, "manual disconnect -> nearby disconnect + blacklist requested");
                    } catch (Throwable nt) {
                        Log.w(TAG, "nearby disconnect request failed: " + describe(nt));
                    }
                    callback.done(true, "已请求断开连接，自动连接已关闭");
                } catch (Throwable e) {
                    Log.e(TAG, "manual disconnect failed", unwrap(e));
                    callback.done(false, "断开失败：" + concise(e) + "；自动连接已关闭");
                }
            }
        }, "onetfeat-disconnect").start();
    }

    private static Object safeCall(Object target, String name, Class<?>[] sig, Object... args) {
        try {
            Method m = target.getClass().getMethod(name, sig);
            return m.invoke(target, args);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Throwable unwrap(Throwable t) {
        while (t instanceof InvocationTargetException && t.getCause() != null) t = t.getCause();
        return t;
    }

    private static Exception asException(Throwable t) {
        Throwable u = unwrap(t);
        return u instanceof Exception ? (Exception) u : new Exception(String.valueOf(u), u);
    }

    private static String describe(Throwable t) {
        Throwable u = unwrap(t);
        return u.getClass().getSimpleName() + ": " + u.getMessage();
    }

    private static String concise(Throwable t) {
        Throwable u = unwrap(t);
        String msg = u.getMessage();
        if (msg == null || msg.length() == 0) msg = u.getClass().getSimpleName();
        return msg.length() > 110 ? msg.substring(0, 110) : msg;
    }

    private static String oneLine(String s) {
        if (s == null) return "null";
        s = s.replace('\n', ' ').replace('\r', ' ');
        return s.length() > 520 ? s.substring(0, 520) + "…" : s;
    }
}
