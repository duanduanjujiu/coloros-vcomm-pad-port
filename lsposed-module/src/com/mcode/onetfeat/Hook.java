package com.mcode.onetfeat;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

public class Hook implements IXposedHookLoadPackage {
    private static long lastListLog = 0L;

    // ===== ONet DBR channel bootstrap retry (fixes P2P GO info -607 / host never joins) =====
    private static final Object DBR_LOCK = new Object();
    private static long dbrLastSchedule = 0L;
    private static int dbrFailCount = 0;
    private static int dbrRetryEpoch = 0;
    private static int dbrRetryLogs = 0;
    private static java.util.concurrent.ScheduledExecutorService DBR_SES = null;

    private static Object dbrField(Object obj, String name) {
        try {
            java.lang.reflect.Field f = obj.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(obj);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object dbrContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getDeclaredMethod("currentApplication").invoke(null);
            if (app != null) return app;
        } catch (Throwable ignore) {}
        try {
            Class<?> ag = Class.forName("android.app.AppGlobals");
            Object app = ag.getDeclaredMethod("getInitialApplication").invoke(null);
            if (app != null) return app;
        } catch (Throwable ignore) {}
        return null;
    }

    private static int autoConnectSetting() {
        try {
            Object c = dbrContext();
            if (!(c instanceof android.content.Context)) return 1;
            android.content.Context ctx = (android.content.Context) c;
            android.os.Bundle in = new android.os.Bundle();
            android.os.Bundle out = ctx.getContentResolver().call(
                    android.net.Uri.parse("content://com.oplus.appplatform.settings/secure"),
                    "GET_secure", "senseless_connection_switch", in);
            if (out == null) return 1;
            String v = out.getString("value");
            if (v == null || v.length() == 0) return 1;
            return Integer.parseInt(v) == 0 ? 0 : 1;
        } catch (Throwable t) {
            return 1;
        }
    }

    private static void dbrScheduleRetry(final ClassLoader cl, final Object info, final Object listener, final String why) {
        if (info == null || listener == null) return;
        // The DBR/OAF data channel is also a control path the host treats as "connected".
        // Its retry must obey the same switch as the watchdog; otherwise closing the data
        // channel on manual disconnect triggers this retry and re-attaches OAF.
        if (autoConnectSetting() == 0) {
            if (dbrRetryLogs++ < 60) XposedBridge.log("onetfeat: DBR retry paused (auto off)");
            return;
        }
        final int waitMs;
        final int epoch;
        synchronized (DBR_LOCK) {
            long now = System.nanoTime() / 1000000L;
            if (now - dbrLastSchedule < 600L) return;
            dbrLastSchedule = now;
            dbrFailCount++;
            epoch = ++dbrRetryEpoch;
            waitMs = Math.min(1000 + 300 * dbrFailCount, 4000);
        }
        if (dbrRetryLogs++ < 60) {
            XposedBridge.log("onetfeat: DBR agent retry #" + dbrFailCount + " in " + waitMs + "ms (" + why + ")");
        }
        try {
            java.util.concurrent.ScheduledExecutorService ses;
            synchronized (DBR_LOCK) {
                if (DBR_SES == null) DBR_SES = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
                ses = DBR_SES;
            }
            ses.schedule(new Runnable() {
                @Override public void run() {
                    synchronized (DBR_LOCK) {
                        if (epoch != dbrRetryEpoch) return;
                    }
                    try {
                        Object ctx = dbrContext();
                                if (ctx == null) {
                                    XposedBridge.log("onetfeat: DBR retry context null");
                                    return;
                                }
                                if (autoConnectSetting() == 0) return;
                                Class<?> cda = XposedHelpers.findClass("com.oplus.onet.datachannel.oaf.ConsumerDataAgent", cl);
                        Class<?> infoCls = Class.forName("com.oplus.sdp.r8.c", false, cl);
                        Class<?> listenerCls = Class.forName("com.oplus.sdp.s8.d", false, cl);
                        java.lang.reflect.Method m = null;
                        for (java.lang.reflect.Method cand : cda.getDeclaredMethods()) {
                            if (!cand.getName().equals("requestAgent") || cand.getParameterTypes().length != 3) continue;
                            Class<?>[] pt = cand.getParameterTypes();
                            if (pt[1].isAssignableFrom(infoCls) && pt[2].isAssignableFrom(listenerCls)) { m = cand; break; }
                        }
                        if (m == null) {
                            XposedBridge.log("onetfeat: DBR requestAgent method not found");
                            return;
                        }
                        m.invoke(null, ctx, info, listener);
                        if (dbrRetryLogs++ < 60) XposedBridge.log("onetfeat: DBR requestAgent retry issued");
                    } catch (Throwable t) {
                        XposedBridge.log("onetfeat: DBR retry failed " + t);
                    }
                }
            }, waitMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            XposedBridge.log("onetfeat: DBR schedule failed " + t);
        }
    }

    private void hookOnetDbr(final LoadPackageParam lpparam) {
        try {
            final Class<?> cda = XposedHelpers.findClass("com.oplus.onet.datachannel.oaf.ConsumerDataAgent", lpparam.classLoader);
            XposedBridge.hookAllMethods(cda, "onFindPeerAgentsResponse", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        Object[] peers = (param.args != null && param.args.length > 0) ? (Object[]) param.args[0] : null;
                        int result = (param.args != null && param.args.length > 1 && param.args[1] instanceof Integer) ? (Integer) param.args[1] : -1;
                        int n = peers == null ? 0 : peers.length;
                        if (dbrRetryLogs++ < 60) XposedBridge.log("onetfeat: DBR onFindPeerAgentsResponse result=" + result + " peers=" + n);
                        if (result != 0 || n == 0) {
                            Object info = dbrField(param.thisObject, "mDataChannelInfo");
                            Object listener = dbrField(param.thisObject, "mDataAgentListener");
                            dbrScheduleRetry(lpparam.classLoader, info, listener, "result=" + result + " peers=" + n);
                        } else {
                            synchronized (DBR_LOCK) { dbrFailCount = 0; }
                        }
                    } catch (Throwable t) {
                        XposedBridge.log("onetfeat: DBR response hook err " + t);
                    }
                }
            });
            XposedBridge.log("onetfeat: onet DBR ConsumerDataAgent retry hook installed");
        } catch (Throwable t) {
            XposedBridge.log("onetfeat: onet DBR retry hook failed: " + t);
        }
        try {
            final Class<?> agentCb = XposedHelpers.findClass("com.oplus.onet.datachannel.oaf.ConsumerDataAgent$a", lpparam.classLoader);
            XposedBridge.hookAllMethods(agentCb, "onError", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        if (dbrRetryLogs++ < 60) XposedBridge.log("onetfeat: DBR requestAgent onError " + java.util.Arrays.toString(param.args));
                        Object info = dbrField(param.thisObject, "a");
                        Object listener = dbrField(param.thisObject, "b");
                        dbrScheduleRetry(lpparam.classLoader, info, listener, "agentOnError");
                    } catch (Throwable t) {}
                }
            });
            XposedBridge.log("onetfeat: onet DBR agent error retry hook installed");
        } catch (Throwable t) {
            XposedBridge.log("onetfeat: onet DBR agent error hook failed: " + t);
        }
    }

    // ===== Device IDs: fill in with your own devices' ONet DVDs before building =====
    // Master phone (inserts SIM, provides communication sharing) ONet DVD (12 hex chars).
    private static final String HOST_DVD = "REPLACE_WITH_HOST_DVD";
    // Last 4 chars of HOST_DVD (used for endsWith checks).
    private static final String HOST_DVD_SUFFIX = "HOST";
    // Real tablet ONet DVD (or marker substring) to deny so this phone never connects to it.
    private static final String TABLET_DVD_SUFFIX = "TABL";
    private static final String TABLET_DVD_MARKER = "REPLACE_WITH_TABLET_MARKER";

    private void hookAccessory(LoadPackageParam lpparam) {
        XposedBridge.log("onetfeat: loaded in " + lpparam.packageName + " proc=" + lpparam.processName);
        try {
            Class<?> gfc = XposedHelpers.findClass("com.heytap.accessory.platform.GenericServiceNative$GenericFwConnection", lpparam.classLoader);
            XposedBridge.hookAllMethods(gfc, "getLocalDeviceType", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    Object b = param.getResult();
                    if (b != null) {
                        try {
                            int cur = XposedHelpers.callMethod(b, "getInt", "extra_local_device_type") instanceof Integer ? (Integer) XposedHelpers.callMethod(b, "getInt", "extra_local_device_type") : -1;
                            XposedBridge.log("onetfeat: acc getLocalDeviceType was " + cur + " -> 10");
                            XposedHelpers.callMethod(b, "putInt", "extra_local_device_type", 10);
                        } catch (Throwable e) {
                            XposedBridge.log("onetfeat: acc bundle patch fail " + e);
                        }
                    }
                }
            });
            XposedBridge.log("onetfeat: acc GenericFwConnection hook installed");
        } catch (Throwable t) {
            XposedBridge.log("onetfeat: acc GenericFwConnection hook failed: " + t);
        }
        try {
            Class<?> bd = XposedHelpers.findClass("ba.d", lpparam.classLoader);
            XposedBridge.hookAllMethods(bd, "d", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    Object r = param.getResult();
                    if (r instanceof Byte && ((Byte) r) != 10) {
                        XposedBridge.log("onetfeat: ba.d.d was " + r + " -> 10");
                        param.setResult((byte) 10);
                    }
                }
            });
            XposedBridge.log("onetfeat: acc ba.d.d hook installed");
        } catch (Throwable t) {
            XposedBridge.log("onetfeat: acc ba.d.d hook failed: " + t);
        }
    }

    private static java.util.Set<Class<?>> phoneImplHooked = new java.util.HashSet<Class<?>>();
    private static volatile boolean cellThrottleHooked = false;
    private static volatile boolean cellWatchInstalled = false;
    private static final long[] cellLastSend = new long[8];

    private interface ClassHook { void onClass(Class<?> c); }

    private static void watchLoadClass(final String targetName, final ClassHook cb) {
        try {
            Class<?> clc = XposedHelpers.findClass("java.lang.ClassLoader", null);
            XposedBridge.hookAllMethods(clc, "loadClass", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        if (param.args.length < 1) return;
                        if (!targetName.equals(param.args[0])) return;
                        Object r = param.getResult();
                        if (r instanceof Class) {
                            XposedBridge.log("onetfeat: loadClass observed " + targetName + " cl=" + ((Class<?>) r).getClassLoader());
                            cb.onClass((Class<?>) r);
                        }
                    } catch (Throwable t) { }
                }
            });
            XposedBridge.log("onetfeat: loadClass watcher installed for " + targetName);
        } catch (Throwable t) {
            XposedBridge.log("onetfeat: loadClass watcher fail " + targetName + " " + t);
        }
    }

    private static void hookCellThrottleClass(Class<?> vs) {
        if (cellThrottleHooked || vs == null) return;
        cellThrottleHooked = true;
        try {
            XposedBridge.hookAllMethods(vs, "sendCellInfoList", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        int phoneId = (Integer) param.args[0];
                        int idx = (phoneId >= 0 && phoneId < cellLastSend.length) ? phoneId : 0;
                        long now = System.currentTimeMillis();
                        if (now - cellLastSend[idx] < 2000L) {
                            param.setResult(null);
                        } else {
                            cellLastSend[idx] = now;
                        }
                    } catch (Throwable t) { }
                }
            });
            XposedBridge.log("onetfeat: cellinfo throttle hook installed cl=" + vs.getClassLoader());
        } catch (Throwable t) {
            cellThrottleHooked = false;
            XposedBridge.log("onetfeat: cellinfo throttle hook err " + t);
        }
    }

    private void hookPhoneRilImpl(final Class<?> ic) {
        synchronized (phoneImplHooked) {
            if (phoneImplHooked.contains(ic)) return;
            phoneImplHooked.add(ic);
        }
        XposedBridge.log("onetfeat: hooking OplusRilImpl class " + ic.getName() + " cl=" + ic.getClassLoader());
        try {
            XposedBridge.hookAllMethods(ic, "setVirtualRadio", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    XposedBridge.log("onetfeat: setVirtualRadio in radio=" + param.args[0]);
                }
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    Object out = param.getResult();
                    XposedBridge.log("onetfeat: setVirtualRadio out=" + out + " same=" + (out == param.args[0]));
                }
            });
            XposedBridge.hookAllMethods(ic, "setVirtualServiceProxy", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    Object proxy = param.args[0];
                    String emp = "?";
                    try { emp = String.valueOf(XposedHelpers.callMethod(proxy, "isEmpty")); } catch (Throwable t) {}
                    XposedBridge.log("onetfeat: setVirtualServiceProxy type=" + param.args[1] + " proxy=" + proxy + " isEmpty=" + emp);
                }
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    Object proxy = param.args[0];
                    String emp = "?";
                    try { emp = String.valueOf(XposedHelpers.callMethod(proxy, "isEmpty")); } catch (Throwable t) {}
                    XposedBridge.log("onetfeat: setVirtualServiceProxy after type=" + param.args[1] + " isEmpty=" + emp);
                    try {
                        Object impl = param.thisObject;
                        java.lang.reflect.Field fp = impl.getClass().getDeclaredField("mPhoneId");
                        fp.setAccessible(true);
                        int phoneId = fp.getInt(impl);
                        String name = "vircommslot" + (phoneId + 1);
                        Class<?> ir = XposedHelpers.findClass("android.hardware.radio.V1_5.IRadio", impl.getClass().getClassLoader());
                        Object vir = ir.getMethod("getService", String.class, boolean.class).invoke(null, name, false);
                        if (vir != null && proxy != null) {
                            Class<?> rilCls = XposedHelpers.findClass("com.android.internal.telephony.RIL", impl.getClass().getClassLoader());
                            Object v15 = XposedHelpers.getStaticObjectField(rilCls, "RADIO_HAL_VERSION_1_5");
                            XposedHelpers.callMethod(proxy, "setHidl", v15, vir);
                            XposedBridge.log("onetfeat: forced virtual proxy type=" + param.args[1] + " phoneId=" + phoneId + " svc=" + name + " isEmpty=" + XposedHelpers.callMethod(proxy, "isEmpty") + " vir=" + vir);
                        } else if (proxy != null) {
                            XposedHelpers.callMethod(proxy, "clear");
                            XposedBridge.log("onetfeat: no virtual svc " + name + " type=" + param.args[1] + " -> cleared real proxy isEmpty=" + XposedHelpers.callMethod(proxy, "isEmpty"));
                        } else {
                            XposedBridge.log("onetfeat: force virtual proxy null proxy type=" + param.args[1] + " vir=" + vir);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log("onetfeat: force virtual proxy err " + t);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log("onetfeat: hook OplusRilImpl dynamic fail " + t);
        }
    }

    private void hookPhone(LoadPackageParam lpparam) {
        XposedBridge.log("onetfeat: loaded in " + lpparam.packageName + " proc=" + lpparam.processName);
        try {
            Class<?> implCls = XposedHelpers.findClass("com.oplus.internal.telephony.OplusRilImpl", lpparam.classLoader);
            hookPhoneRilImpl(implCls);
            XposedBridge.log("onetfeat: early OplusRilImpl hook ok");
        } catch (Throwable t) { XposedBridge.log("onetfeat: early OplusRilImpl hook fail " + t); }
        try {
            Class<?> otf = XposedHelpers.findClass("com.android.internal.telephony.OplusTelephonyFactory", lpparam.classLoader);
            XC_MethodHook facHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    Object res = param.getResult();
                    if (res != null && "com.oplus.internal.telephony.OplusRilImpl".equals(res.getClass().getName())) {
                        hookPhoneRilImpl(res.getClass());
                    }
                }
            };
            XposedBridge.hookAllMethods(otf, "getFeature", facHook);
            XposedBridge.hookAllMethods(otf, "getFeatureFromCache", facHook);
            XposedBridge.log("onetfeat: OplusTelephonyFactory hook installed");
        } catch (Throwable t) { XposedBridge.log("onetfeat: OplusTelephonyFactory hook fail " + t); }
        try {
            Class<?> ps = XposedHelpers.findClass("com.android.internal.telephony.data.PhoneSwitcher", lpparam.classLoader);
            XposedBridge.hookAllMethods(ps, "onEvaluate", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        Object self = param.thisObject;
                        java.lang.reflect.Field f = self.getClass().getDeclaredField("mIsSubInfoReady");
                        f.setAccessible(true);
                        if (!f.getBoolean(self)) {
                            f.setBoolean(self, true);
                            XposedBridge.log("onetfeat: forced PhoneSwitcher.mIsSubInfoReady=true");
                        }
                    } catch (Throwable t) {
                        XposedBridge.log("onetfeat: force subinfo fail " + t);
                    }
                }
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    XposedBridge.log("onetfeat: PhoneSwitcher.onEvaluate res=" + param.getResult() + " args=" + java.util.Arrays.toString(param.args));
                }
            });
            XposedBridge.log("onetfeat: PhoneSwitcher hook installed");
        } catch (Throwable t) { XposedBridge.log("onetfeat: PhoneSwitcher hook fail " + t); }
        if (!cellWatchInstalled) {
            cellWatchInstalled = true;
            watchLoadClass("com.oplus.virtualcomm.OplusVmServiceStateOberser", new ClassHook() {
                public void onClass(Class<?> c) { hookCellThrottleClass(c); }
            });
        }
        try {
            Class<?> r = XposedHelpers.findClass("com.android.internal.telephony.RIL", lpparam.classLoader);
            XposedBridge.hookAllMethods(r, "getRadioProxy", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        Object rilObj = param.thisObject;
                        java.lang.reflect.Field f = rilObj.getClass().getDeclaredField("mOplusRILImpl");
                        f.setAccessible(true);
                        Object impl = f.get(rilObj);
                        if (impl != null) {
                            hookPhoneRilImpl(impl.getClass());
                            try {
                                java.lang.reflect.Field fv = impl.getClass().getDeclaredField("mIsVirtualcommDevice");
                                fv.setAccessible(true);
                                java.lang.reflect.Field fr = impl.getClass().getDeclaredField("mVirRadio");
                                fr.setAccessible(true);
                                java.lang.reflect.Field fo = impl.getClass().getDeclaredField("mRadioVersion");
                                fo.setAccessible(true);
                                java.lang.reflect.Field frs = impl.getClass().getDeclaredField("mRadioResponse");
                                frs.setAccessible(true);
                                java.lang.reflect.Field fis = impl.getClass().getDeclaredField("mRadioIndication");
                                fis.setAccessible(true);
                                XposedBridge.log("onetfeat: RIL proxy=" + param.getResult() + " virtDev=" + fv.get(impl) + " mVirRadio=" + fr.get(impl) + " mRadioVersion=" + fo.get(impl) + " respSet=" + (frs.get(impl) != null) + " indSet=" + (fis.get(impl) != null));
                            } catch (Throwable t) {
                                XposedBridge.log("onetfeat: read impl fields fail " + t);
                            }
                        }
                    } catch (Throwable t) {
                        XposedBridge.log("onetfeat: getRadioProxy inspect fail " + t);
                    }
                }
            });
            XposedBridge.log("onetfeat: RIL hooks installed");
        } catch (Throwable t) { XposedBridge.log("onetfeat: RIL hook fail " + t); }
    }

    private void hookNas(LoadPackageParam lpparam) {
        XposedBridge.log("onetfeat: loaded in " + lpparam.packageName + " proc=" + lpparam.processName);
        try {
            Class<?> pc = XposedHelpers.findClass("com.oplus.dmtp.client.DmtpProviderClient", lpparam.classLoader);
            XposedBridge.hookAllMethods(pc, "setProviderUrl", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    XposedBridge.log("onetfeat: nas blocked " + param.method);
                    param.setResult(null);
                }
            });
            XposedBridge.log("onetfeat: nas DmtpProviderClient.setProviderUrl hooks installed");
        } catch (Throwable t) { XposedBridge.log("onetfeat: nas provider hook fail " + t); }
        try {
            Class<?> dc = XposedHelpers.findClass("com.oplus.dmtp.client.DmtpClient", lpparam.classLoader);
            XposedBridge.hookAllMethods(dc, "openSession", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.args.length >= 4 && param.args[0] instanceof Integer && ((Integer) param.args[0]).intValue() == 2) {
                        XposedBridge.log("onetfeat: nas blocked openSession strategy=2 topic=" + param.args[1] + " business=" + param.args[2]);
                        param.setResult(-1);
                    }
                }
            });
            XposedBridge.log("onetfeat: nas DmtpClient.openSession guard installed");
        } catch (Throwable t) { XposedBridge.log("onetfeat: nas openSession hook fail " + t); }
    }

    private static int dcpDropLog = 0;
    private static volatile boolean dcpDropHooked = false;

    private static void hookDcpDropClass(final Class<?> sc) {
        if (dcpDropHooked || sc == null) return;
        dcpDropHooked = true;
        try {
            XposedBridge.hookAllMethods(sc, "v", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        Object pkg = param.args[0];
                        if (pkg == null) return;
                        Object mid = XposedHelpers.callMethod(pkg, "getMsgId");
                        int msgId = mid instanceof Short ? ((Short) mid).intValue() : (mid instanceof Integer ? ((Integer) mid).intValue() : -1);
                        if (msgId == 21) {
                            param.setResult(null);
                            if (dcpDropLog < 3) {
                                dcpDropLog++;
                                XposedBridge.log("onetfeat: subsys dropped DCP msg21 #" + dcpDropLog);
                            }
                        }
                    } catch (Throwable t) { }
                }
            });
            XposedBridge.log("onetfeat: subsys DCP msg21 drop hook installed cl=" + sc.getClassLoader());
        } catch (Throwable t) {
            dcpDropHooked = false;
            XposedBridge.log("onetfeat: subsys dcp drop hook fail " + t);
        }
    }

    private static int diagCnt = 0;
    private void hookSubsysSend(final LoadPackageParam lpparam) {
        try {
            final Class<?> cc = XposedHelpers.findClass("com.oplus.virtualcomm.VirtualCommChannelConsumer", lpparam.classLoader);
            XposedBridge.hookAllMethods(cc, "sendData", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    XposedBridge.log("onetfeat: cc.sendData enter len=" + (param.args[0] == null ? -1 : ((byte[]) param.args[0]).length) + " z=" + param.args[1]);
                }
                @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    XposedBridge.log("onetfeat: cc.sendData exit throw=" + param.getThrowable());
                }
            });
            XposedBridge.log("onetfeat: diag cc hook installed");
        } catch (Throwable t) { XposedBridge.log("onetfeat: diag cc hook fail " + t); }
        try {
            final Class<?> bs = XposedHelpers.findClass("com.heytap.accessory.BaseSocket", lpparam.classLoader);
            XposedBridge.hookAllMethods(bs, "sendData", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (diagCnt++ > 400) return;
                    StringBuilder sb = new StringBuilder("onetfeat: bs.sendData enter");
                    for (int i = 0; i < param.args.length; i++) {
                        Object a = param.args[i];
                        if (a instanceof byte[]) sb.append(" a").append(i).append("=byte[").append(((byte[]) a).length).append("]");
                        else sb.append(" a").append(i).append("=").append(a);
                    }
                    XposedBridge.log(sb.toString());
                }
                @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.getThrowable() != null) XposedBridge.log("onetfeat: bs.sendData throw=" + param.getThrowable());
                }
            });
            XposedBridge.hookAllMethods(bs, "send", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (diagCnt++ > 400) return;
                    XposedBridge.log("onetfeat: bs.send enter ch=" + param.args[0] + " len=" + (param.args[1] instanceof byte[] ? ((byte[]) param.args[1]).length : -2));
                }
            });
            XposedBridge.log("onetfeat: diag bs hook installed");
        } catch (Throwable t) { XposedBridge.log("onetfeat: diag bs hook fail " + t); }
        try {
            final Class<?> ba = XposedHelpers.findClass("com.heytap.accessory.BaseAdapter", lpparam.classLoader);
            XposedBridge.hookAllMethods(ba, "send", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (diagCnt++ > 400) return;
                    XposedBridge.log("onetfeat: ba.send ret=" + param.getResult() + " throw=" + param.getThrowable());
                }
            });
            XposedBridge.log("onetfeat: diag ba hook installed");
        } catch (Throwable t) { XposedBridge.log("onetfeat: diag ba hook fail " + t); }
    }

    private static int dvLog = 0;
    private static int scmDenyLog = 0;
    private void hookSubsysOnetDev(final LoadPackageParam lpparam) {
        try {
            final Class<?> od = XposedHelpers.findClass("com.oplus.onet.device.ONetDevice", lpparam.classLoader);
            XposedBridge.hookAllMethods(od, "getDvdStr", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    Object r = param.getResult();
                    if (r == null || ((String) r).length() == 0) {
                        param.setResult(HOST_DVD);
                        if (dvLog++ < 20) XposedBridge.log("onetfeat: ONetDevice.getDvdStr patched -> " + HOST_DVD);
                    }
                }
            });
            XposedBridge.log("onetfeat: subsys ONetDevice.getDvdStr hook installed");
        } catch (Throwable t) { XposedBridge.log("onetfeat: subsys ONetDevice hook fail " + t); }
    }

    private static int provBlockLog = 0;
    private static void hookOne(final Class<?> cls, String name, final XC_MethodHook hook) {
        try { XposedBridge.hookAllMethods(cls, name, hook); } catch (Throwable ignore) {}
    }
    private void hookSubsysDisableProvider(final LoadPackageParam lpparam) {
        try {
            final Class<?> pc = XposedHelpers.findClass("com.oplus.virtualcomm.VirtualCommChannelProvider", lpparam.classLoader);
            hookOne(pc, "onServiceConnectionRequested", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    param.setResult(null);
                    if (provBlockLog++ < 16) XposedBridge.log("onetfeat: provider onServiceConnectionRequested blocked");
                }
            });
            hookOne(pc, "getCallBack", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    param.setResult(null);
                }
            });
            hookOne(pc, "notifyChannelConnect", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    param.setResult(null);
                }
            });
            XposedBridge.log("onetfeat: subsys provider disabled hooks installed");
        } catch (Throwable t) { XposedBridge.log("onetfeat: provider disable hook fail " + t); }
    }

    private void hookSubsysFindPeerLoop(final LoadPackageParam lpparam) {
        try {
            Thread t = new Thread(new Runnable() {
                public void run() {
                    int ok = 0;
                    for (;;) {
                        try { Thread.sleep(4000L); } catch (Throwable ignore) {}
                        try {
                            Class<?> vcm = lpparam.classLoader.loadClass("com.oplus.virtualcomm.common.VirtualCommManager");
                            Object inst = vcm.getMethod("getInstance").invoke(null);
                            if (inst == null) continue;
                            // This watchdog previously bypassed ONet's auto-connect switch and
                            // rebuilt the OAF/VirtualComm transport seconds after a manual
                            // disconnect. Honor the switch; manual connect uses the ONet SDK
                            // path and does not depend on this polling loop.
                            if (autoConnectSetting() == 0) {
                                if (autoConnectLogs++ < 40) {
                                    XposedBridge.log("onetfeat-autoconnect: findPeer watchdog paused (auto off)");
                                }
                                continue;
                            }
                            inst.getClass().getMethod("requestFindPeer").invoke(inst);
                            if (ok++ < 3) XposedBridge.log("onetfeat: findPeer triggered #" + ok);
                        } catch (Throwable ignore) {}
                    }
                }
            }, "onetfeat-findpeer");
            t.setDaemon(true);
            t.start();
            XposedBridge.log("onetfeat: subsys findPeer loop started");
        } catch (Throwable t) { XposedBridge.log("onetfeat: findPeer loop fail " + t); }
    }

    private static volatile boolean allowFilterHooked = false;
    private static int allowLogCnt = 0;
    private static int y0Log = 0;
    private static int d1Log = 0;
    private void hookAllowFilterOn(final Class<?> p) {
        if (p == null || allowFilterHooked) return;
        allowFilterHooked = true;
        try {
            XposedBridge.hookAllMethods(p, "m0", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof String)) return;
                        String dev = (String) param.args[0];
                        boolean allow = dev != null && (dev.endsWith(HOST_DVD_SUFFIX) || dev.equals(HOST_DVD));
                        if (!allow) {
                            if (allowLogCnt++ < 12) XposedBridge.log("onetfeat: allowConnect filter deny dev=" + dev);
                            param.setResult(Boolean.FALSE);
                        } else if (allowLogCnt++ < 4) {
                            XposedBridge.log("onetfeat: allowConnect filter allow dev=" + dev);
                        }
                    } catch (Throwable ignore) {}
                }
            });
            XposedBridge.hookAllMethods(p, "d1", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        Object dev = (param.args != null && param.args.length > 0) ? param.args[0] : null;
                        if (dev == null) return;
                        Object dvd = XposedHelpers.callMethod(dev, "getDvdStr");
                        String s = (dvd instanceof String) ? (String) dvd : "";
                        if (s.endsWith(HOST_DVD_SUFFIX) || s.equals(HOST_DVD)) {
                            param.setResult(Boolean.TRUE);
                            if (d1Log++ < 8) XposedBridge.log("onetfeat: d1 force allow host dvd=" + s);
                        } else if (s.endsWith(TABLET_DVD_SUFFIX) || s.contains(TABLET_DVD_MARKER)) {
                            param.setResult(Boolean.FALSE);
                            if (d1Log++ < 8) XposedBridge.log("onetfeat: d1 force deny tablet dvd=" + s);
                        }
                    } catch (Throwable ignore) {}
                }
            });
            XposedBridge.hookAllMethods(p, "Y0", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        Object lst = (param.args != null && param.args.length > 0) ? param.args[0] : null;
                        StringBuilder sb = new StringBuilder("onetfeat: Y0 list=");
                        if (lst instanceof java.util.List) {
                            java.util.List l = (java.util.List) lst;
                            sb.append(l.size()).append(" [");
                            for (int i = 0; i < l.size() && i < 6; i++) {
                                Object t = l.get(i);
                                Object dev = null;
                                try { dev = XposedHelpers.callMethod(t, "a"); } catch (Throwable ignore) {}
                                sb.append(dev).append("; ");
                            }
                            sb.append("]");
                        } else sb.append(String.valueOf(lst));
                        if (y0Log++ < 10) XposedBridge.log(sb.toString());
                    } catch (Throwable t) { XposedBridge.log("onetfeat: Y0 diag fail " + t); }
                }
            });
            XposedBridge.hookAllMethods(p, "G0", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        Object tr = param.args[0];
                        if (tr == null) return;
                        Object pid = XposedHelpers.callMethod(tr, "getPeerDeviceId");
                        java.lang.reflect.Field of = p.getDeclaredField("o");
                        of.setAccessible(true);
                        Object mapObj = of.get(param.thisObject);
                        StringBuilder sb = new StringBuilder("onetfeat: G0 peerId=" + pid + " map=");
                        if (mapObj instanceof java.util.Map) {
                            java.util.Map m = (java.util.Map) mapObj;
                            sb.append(m.size()).append(" [");
                            for (Object k : m.keySet()) {
                                Object e = m.get(k);
                                Object u = null;
                                try { u = XposedHelpers.callMethod(e, "U"); } catch (Throwable ignore) {}
                                sb.append("key=").append(k).append("|E.U=").append(u).append("|E=").append(e).append("; ");
                            }
                            sb.append("]");
                        }
                        XposedBridge.log(sb.toString());
                    } catch (Throwable t) { XposedBridge.log("onetfeat: G0 diag fail " + t); }
                }
            });
            XposedBridge.log("onetfeat: allowConnect filter installed on " + p + " cl=" + p.getClassLoader());
        } catch (Throwable t) { XposedBridge.log("onetfeat: allowConnect hook fail " + t); }
    }
    private void hookSubsysAllowConnect(final LoadPackageParam lpparam) {
        try {
            final Class<?> loader = XposedHelpers.findClass("com.oplus.virtualcomm.VirtualCommServiceLoader", lpparam.classLoader);
            XposedBridge.hookAllMethods(loader, "onLoad", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        Object svc = loader.getMethod("getService").invoke(null);
                        if (svc != null) {
                            ClassLoader pcl = svc.getClass().getClassLoader();
                            hookAllowFilterOn(pcl.loadClass("com.oplus.virtualcomm2.distributedcomm.p"));
                        }
                    } catch (Throwable t) { XposedBridge.log("onetfeat: allowConnect post-onLoad fail " + t); }
                }
            });
            XposedBridge.log("onetfeat: loader onLoad hook installed for allowConnect");
        } catch (Throwable t) { XposedBridge.log("onetfeat: loader hook fail " + t); }
        watchLoadClass("com.oplus.virtualcomm2.distributedcomm.p", new ClassHook() {
            public void onClass(Class<?> c) { hookAllowFilterOn(c); }
        });
    }

    private void hookSubsys(LoadPackageParam lpparam) {
        XposedBridge.log("onetfeat: loaded in " + lpparam.packageName + " proc=" + lpparam.processName);
        hookSubsysDisableProvider(lpparam);
        hookSubsysAllowConnect(lpparam);
        hookSubsysFindPeerLoop(lpparam);
        hookSubsysSend(lpparam);
        hookSubsysOnetDev(lpparam);
        try {
            Class<?> sc = XposedHelpers.findClass("com.oplus.virtualcomm2.distributedcomm.s", lpparam.classLoader);
            hookDcpDropClass(sc);
        } catch (Throwable notyet) { }
        watchLoadClass("com.oplus.virtualcomm2.distributedcomm.s", new ClassHook() {
            public void onClass(Class<?> c) { hookDcpDropClass(c); }
        });
    }

    private static volatile boolean nas56Hooked = false;
    private static int nasSlotLog = 0;
    private void hookNasCtrlChannel(final LoadPackageParam lpparam) {
        XposedBridge.log("onetfeat: loaded in " + lpparam.packageName + " proc=" + lpparam.processName);
        try {
            final Class<?> sl = XposedHelpers.findClass("com.oplus.nas.data.virtualdata.slave.DmtpClientSlave", lpparam.classLoader);
            XposedBridge.hookAllMethods(sl, "b", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        if (param.args == null || param.args.length < 1 || param.args[0] == null) return;
                        Object wrap = param.args[0];
                        int id = -1;
                        try {
                            java.lang.reflect.Field mf = wrap.getClass().getDeclaredField("msgId");
                            mf.setAccessible(true);
                            id = mf.getInt(wrap);
                        } catch (Throwable ignore) {}
                        if (id == 56) {
                            Object ret = XposedHelpers.callMethod(param.thisObject, "g", wrap, new byte[0]);
                            if (!nas56Hooked) {
                                nas56Hooked = true;
                                XposedBridge.log("onetfeat: NAS replied CtrlChannelEnable(56) ret=" + ret);
                            }
                        } else if (id == 57) {
                            if (!nas56Hooked) {
                                nas56Hooked = true;
                                XposedBridge.log("onetfeat: NAS saw VerCode(57)");
                            }
                        }
                    } catch (Throwable t) { XposedBridge.log("onetfeat: NAS msg56 hook err " + t); }
                }
            });
            XposedBridge.log("onetfeat: hookNasCtrlChannel installed cl=" + sl.getClassLoader());
        } catch (Throwable t) { XposedBridge.log("onetfeat: hookNasCtrlChannel fail " + t); }
        try {
            final Class<?> niu = XposedHelpers.findClass("com.oplus.nas.data.virtualdata.proto.OplusDataShareMsg$MasterSlaveNetworkInfoUpdate", lpparam.classLoader);
            XposedBridge.hookAllMethods(niu, "getSlotId", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    Object r = param.getResult();
                    if (r instanceof Integer && ((Integer) r) != 1) {
                        if (nasSlotLog++ < 30) XposedBridge.log("onetfeat: NetworkInfoUpdate.slotId " + r + " -> 1");
                        param.setResult(1);
                    }
                }
            });
            XposedBridge.log("onetfeat: nas NetworkInfoUpdate slot hook installed");
        } catch (Throwable t) { XposedBridge.log("onetfeat: nas slot hook fail " + t); }
        // The host's default data SIM is on its slot 0, but this ported virtual SIM
        // lives on Find N slot 1 (subId 1). DmtpClientSlave uses the incoming slotId to
        // call SubscriptionManager.getSubId(slotId); without remapping, the host's
        // DefaultDataSubIdUpdate(slot=0, subId=1) yields getSubId(0)=[-1], so the
        // virtual phone never adopts its default data subscription and later cannot
        // provision the shared data call. PrimarySlotUpdate likewise wrote host slot 0
        // to Find N's primary-slot setting. Remap both to the local virtual slot.
        for (final String cn : new String[]{
                "com.oplus.nas.data.virtualdata.proto.OplusDataShareMsg$MasterSlaveDefaultDataSubIdUpdate",
                "com.oplus.nas.data.virtualdata.proto.OplusDataShareMsg$MasterSlavePrimarySlotUpdate"}) {
            try {
                final Class<?> msg = XposedHelpers.findClass(cn, lpparam.classLoader);
                XposedBridge.hookAllMethods(msg, "getSlotId", new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        Object r = param.getResult();
                        if (r instanceof Integer && ((Integer) r) != 1) {
                            if (nasSlotLog++ < 30) {
                                XposedBridge.log("onetfeat: " + msg.getSimpleName() + ".slotId " + r + " -> 1");
                            }
                            param.setResult(1);
                        }
                    }
                });
                XposedBridge.log("onetfeat: " + msg.getSimpleName() + " slot hook installed");
            } catch (Throwable t) { XposedBridge.log("onetfeat: slot hook fail " + cn + " " + t); }
        }
    }

    // ===== NAS BT(vnet) fallback compatibility for ROMs without IOplusNetworkCmdService.createTunDev =====
    // This ROM has no createTunDev(String,String,int). Pad NAS falls back to the BT (bt-vnet)
    // channel when the screen is off / idle and then throws NoSuchMethodError in o7.a.b().
    // Keep the already established Wi-Fi P2P channel instead: block the BT switch, coerce BT
    // channel requests to P2P, refuse a direct BT require, and keep P2P alive for the screen-off timer.
    private static int nasBtLog = 0;

    private static boolean nasFieldBool(Object obj, String name) {
        try {
            Class<?> c = obj.getClass();
            while (c != null) {
                try {
                    java.lang.reflect.Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    return f.getBoolean(obj);
                } catch (NoSuchFieldException e) {
                    c = c.getSuperclass();
                }
            }
        } catch (Throwable ignore) {}
        return false;
    }

    private static boolean nasScreenOn(ClassLoader cl) {
        try {
            Class<?> mc = XposedHelpers.findClass("com.oplus.nas.data.virtualdata.comm.m", cl);
            Object inst = XposedHelpers.getStaticObjectField(mc, "f");
            if (inst == null) {
                java.lang.reflect.Method a = mc.getDeclaredMethod("a");
                a.setAccessible(true);
                inst = a.invoke(null);
            }
            if (inst == null) return true;
            java.lang.reflect.Field d = mc.getDeclaredField("d");
            d.setAccessible(true);
            return d.getBoolean(inst);
        } catch (Throwable t) {
            return true;
        }
    }

    private void hookNasBtFallback(final LoadPackageParam lpparam) {
        final ClassLoader cl = lpparam.classLoader;
        // 1) DataChannelSwitcher.b(c): do not switch to BT on screen-off / idle.
        try {
            final Class<?> dc = XposedHelpers.findClass("com.oplus.nas.data.virtualdata.slave.channel.c", cl);
            XposedBridge.hookAllMethods(dc, "b", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.args == null || param.args.length != 1) return;
                    param.setResult(Boolean.FALSE);
                    if (nasBtLog++ < 8) XposedBridge.log("onetfeat: NAS blocked BT fallback switch, keep P2P");
                }
            });
            XposedBridge.log("onetfeat: nas BT switch guard installed");
        } catch (Throwable t) { XposedBridge.log("onetfeat: nas BT switch guard fail " + t); }
        // 2) o7.b.g(I)/h(I): any BT (2) channel request is treated as P2P (1).
        try {
            final Class<?> ch = XposedHelpers.findClass("o7.b", cl);
            XC_MethodHook coerce = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        if (param.args != null && param.args.length >= 1 && param.args[0] instanceof Integer && ((Integer) param.args[0]) == 2) {
                            param.args[0] = Integer.valueOf(1);
                            if (nasBtLog++ < 8) XposedBridge.log("onetfeat: NAS BT channel request coerced to P2P");
                        }
                    } catch (Throwable ignore) {}
                }
            };
            XposedBridge.hookAllMethods(ch, "g", coerce);
            XposedBridge.hookAllMethods(ch, "h", coerce);
            XposedBridge.log("onetfeat: nas BT->P2P channel coercion installed");
        } catch (Throwable t) { XposedBridge.log("onetfeat: nas BT channel coercion fail " + t); }
        // 3) Last resort: refuse a direct BT channel request instead of calling missing createTunDev.
        try {
            final Class<?> btBase = XposedHelpers.findClass("o7.a", cl);
            XposedBridge.hookAllMethods(btBase, "requireChannel", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (!param.thisObject.getClass().getName().endsWith(".channel.a")) return;
                    param.setResult(Boolean.FALSE);
                    if (nasBtLog++ < 8) XposedBridge.log("onetfeat: NAS refused BT vnet channel (createTunDev unsupported)");
                }
            });
            XposedBridge.log("onetfeat: nas BT channel refusal guard installed");
        } catch (Throwable t) { XposedBridge.log("onetfeat: nas BT channel refusal fail " + t); }
        // 4) Screen-off timer: keep P2P while the channel is in use (mEnableAction=true);
        //    normal channel release (mEnableAction=false) still runs the original disableP2p.
        try {
            final Class<?> p2p = XposedHelpers.findClass("com.oplus.nas.data.virtualdata.slave.channel.P2pChannelSlave", cl);
            XposedBridge.hookAllMethods(p2p, "disableP2p", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        Object self = param.thisObject;
                        boolean enableAction = nasFieldBool(self, "mEnableAction");
                        if (enableAction && !nasScreenOn(cl)) {
                            param.setResult(Boolean.TRUE);
                            if (nasBtLog++ < 8) XposedBridge.log("onetfeat: NAS kept P2P active while screen off");
                        }
                    } catch (Throwable ignore) {}
                }
            });
            XposedBridge.log("onetfeat: nas P2P screen-off keepalive installed");
        } catch (Throwable t) { XposedBridge.log("onetfeat: nas P2P screen-off keepalive fail " + t); }
        // Cold reconnect after the virtual data session was idle: Find N reaches
        // ShareConfirmWaitState and both share configs are enabled, but the per-slot
        // pending-data-call array W[] is still false. reconnectCheck() then takes its
        // give-up branch (releaseChannel) and never calls P2pChannelSlave.requireChannel(),
        // so enableWifiP2PByVirtualcomm(true) is never issued and no P2P GO is created.
        // Only while auto-connect is enabled, let the state take its normal reconnect
        // branch. The OEM code still checks local+remote config and screen state, and
        // creates the actual group through TelephonyImpl. With auto-connect off the
        // watchdog is paused and this gate is inactive, so manual disconnect stays off.
        try {
            final Class<?> scw = XposedHelpers.findClass(
                    "com.oplus.nas.data.virtualdata.slave.VirtualDataSlave$ShareConfirmWaitState", cl);
            XposedBridge.hookAllMethods(scw, "getReConnectEnable", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (autoConnectSetting() != 0) {
                        param.setResult(Boolean.TRUE);
                        if (p2pReconnectGateLogs++ < 12) {
                            XposedBridge.log("onetfeat: cold reconnect allowed into P2P setup (auto on)");
                        }
                    }
                }
            });
            XposedBridge.log("onetfeat: NAS cold-reconnect P2P gate installed");
        } catch (Throwable t) { XposedBridge.log("onetfeat: cold-reconnect P2P gate fail " + t); }
    }

    private static int p2pReconnectGateLogs = 0;

    // ===== ColorOS 14 Device Space compatibility for a ColorOS 17 phone host =====
    // Real-time host battery is PTC-only on the ColorOS 17 host. Hide the stale legacy
    // 82%/charging cache instead of showing a false reading. The host is intentionally
    // NOT rewritten to device_type=8 here: that phone route needs PadConnect, which is
    // absent on Find N. Keeping the legacy type lets our local detail page intercept it.
    private static final Object DS_LOCK = new Object();
    private static int dsLogs = 0;
    private static void dsLog(String s) {
        if (dsLogs++ < 40) XposedBridge.log("onetfeat-devspace: " + s);
    }

    // Drop only the two stale battery properties of the host. Other properties
    // (share_network, isAutoConnect, etc.) and the real tablet record are untouched.
    private static final String BATTERY_WHERE =
            "device_id='" + HOST_DVD + "' AND property_id IN ('batteryLevel_1280_1','batteryCharging_1280_2')";
    private void purgeHostBatteryCache() {
        synchronized (DS_LOCK) {
            try {
                android.database.sqlite.SQLiteDatabase db = android.database.sqlite.SQLiteDatabase.openDatabase(
                        "/data/user/0/com.oplus.linker/databases/synergy_db", null,
                        android.database.sqlite.SQLiteDatabase.OPEN_READWRITE);
                try {
                    int n = db.delete("device_property", BATTERY_WHERE, null);
                    dsLog("purged stale host battery properties rows=" + n);
                } finally { db.close(); }
            } catch (Throwable t) { dsLog("purge battery cache fail " + t); }
        }
    }

    private void hookDeviceSpaceFix(final LoadPackageParam lpparam) {
        // Only the main Linker process owns DeviceManagerService and its Room database.
        if (!"com.oplus.linker".equals(lpparam.processName)) return;
        try {
            final Class<?> binder = XposedHelpers.findClass(
                    "com.oplus.linker.devicemanager.DeviceManagerService$binder$1", lpparam.classLoader);
            // If any producer still sends the legacy battery properties for the host,
            // strip them before DeviceManagerService inserts them into Room.
            try {
                XposedBridge.hookAllMethods(binder, "insertSynergyProperties", new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        try {
                            if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof java.util.List)) return;
                            java.util.Iterator<?> it = ((java.util.List<?>) param.args[0]).iterator();
                            while (it.hasNext()) {
                                Object p = it.next();
                                if (p == null) continue;
                                Object id = XposedHelpers.callMethod(p, "getPropertyId");
                                Object dev = XposedHelpers.callMethod(p, "getDeviceId");
                                if (HOST_DVD.equals(dev) && ("batteryLevel_1280_1".equals(id) || "batteryCharging_1280_2".equals(id))) {
                                    it.remove();
                                    dsLog("blocked stale battery property " + id);
                                }
                            }
                        } catch (Throwable t) { dsLog("property filter fail " + t); }
                    }
                });
            } catch (Throwable t) { dsLog("hook insertSynergyProperties fail " + t); }
            dsLog("Device Space battery compatibility hooks installed");
            purgeHostBatteryCache();
        } catch (Throwable t) { dsLog("hook setup fail " + t); }
    }

    // ===== Device Space: local OnePlus 13 detail page (Find N only) =====
    // Find N has no compatible com.oplus.padconnect package for the OEM phone-detail
    // route. Intercept only the host's legacy Pad panel launch and show our local page.
    // See HostDetail.java for the overlay, live connection status and auto-connect switch.
    private void hookLinkerHostDetail(final LoadPackageParam lpparam) {
        if (!"com.oplus.linker".equals(lpparam.processName)) return;
        try {
            final Class<?> svc = XposedHelpers.findClass(
                    "com.oplus.linker.devicemanager.DeviceManagerService", lpparam.classLoader);
            XposedBridge.hookAllMethods(svc, "startPadPanel", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        if (param.args == null || param.args.length != 1 || !(param.args[0] instanceof String)) return;
                        if (!HOST_DVD.equals(param.args[0])) return;
                        param.setResult(null);
                        XposedBridge.log("onetfeat-detail: opening host detail for " + param.args[0]);
                        HostDetail.show((android.content.Context) param.thisObject, HOST_DVD);
                    } catch (Throwable t) {
                        XposedBridge.log("onetfeat-detail: open host detail fail " + t);
                    }
                }
            });
            XposedBridge.log("onetfeat-detail: Linker host detail hook installed");
        } catch (Throwable t) {
            XposedBridge.log("onetfeat-detail: hook Linker host detail fail " + t);
        }
    }

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        if ("com.oplus.linker".equals(lpparam.packageName)) {
            hookLinkerHostDetail(lpparam);
            hookDeviceSpaceFix(lpparam);
            return;
        }
        if ("com.oplus.subsys".equals(lpparam.packageName)) {
            hookSubsys(lpparam);
            return;
        }
        if ("com.heytap.accessory".equals(lpparam.packageName)) {
            hookAccessory(lpparam);
            return;
        }
        if ("com.android.phone".equals(lpparam.packageName)) {
            hookPhone(lpparam);
            return;
        }
        if ("com.oplus.nas".equals(lpparam.packageName)) {
            hookNasCtrlChannel(lpparam);
            hookNasBtFallback(lpparam);
            return;
        }
        if (!"com.oplus.onet".equals(lpparam.packageName)) {
            return;
        }
        XposedBridge.log("onetfeat: loaded in " + lpparam.packageName + " proc=" + lpparam.processName);
        try {
            Class<?> c = XposedHelpers.findClass("com.oplus.content.OplusFeatureConfigManager", lpparam.classLoader);
            XposedBridge.hookAllMethods(c, "hasFeature", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.args != null && param.args.length >= 1 && param.args[0] instanceof String) {
                        String f = (String) param.args[0];
                        if ("oplus.hardware.type.tablet".equals(f) || "oplus.software.padconnect.support".equals(f)) {
                            param.setResult(Boolean.TRUE);
                        }
                    }
                }
            });
            XposedBridge.log("onetfeat: feature hook installed");
        } catch (Throwable t) {
            XposedBridge.log("onetfeat: feature hook failed: " + t);
        }
        try {
            Class<?> scm = XposedHelpers.findClass("com.oplus.onet.senseless.SenselessConnectionManager", lpparam.classLoader);
            XposedBridge.hookAllMethods(scm, "e", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        Object dev = (param.args != null && param.args.length > 0) ? param.args[0] : null;
                        if (dev != null) {
                            Object dvd = XposedHelpers.callMethod(dev, "getDvdStr");
                            if (dvd instanceof String) {
                                String s = (String) dvd;
                                if (s.endsWith(TABLET_DVD_SUFFIX) || s.contains(TABLET_DVD_MARKER)) {
                                    param.setResult(Boolean.FALSE);
                                    if (scmDenyLog++ < 12) XposedBridge.log("onetfeat: SCM.e deny tablet dvd=" + s);
                                    return;
                                }
                            }
                        }
                    } catch (Throwable ignore) {}
                    boolean dump = false;
                    synchronized (Hook.class) {
                        long now = System.currentTimeMillis();
                        if (now - lastListLog > 15000L) {
                            lastListLog = now;
                            dump = true;
                        }
                    }
                    if (dump) {
                        try {
                            Class<?> fb = XposedHelpers.findClass("com.oplus.sdp.i9.f$b", lpparam.classLoader);
                            Object inst = XposedHelpers.getStaticObjectField(fb, "a");
                            Object lst = XposedHelpers.callMethod(inst, "y");
                            XposedBridge.log("onetfeat: connectedList=" + lst);
                        } catch (Throwable t) {
                            XposedBridge.log("onetfeat: connectedList dump fail " + t);
                        }
                    }
                }
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        Object dev = (param.args != null && param.args.length > 0) ? param.args[0] : null;
                        if (dev != null) {
                            Object dvd = XposedHelpers.callMethod(dev, "getDvdStr");
                            if (dvd instanceof String) {
                                String s = (String) dvd;
                                if (s.endsWith(TABLET_DVD_SUFFIX) || s.contains(TABLET_DVD_MARKER)) {
                                    param.setResult(Boolean.FALSE);
                                    return;
                                }
                            }
                        }
                    } catch (Throwable ignore) {}
                    if (Boolean.FALSE.equals(param.getResult())) {
                        param.setResult(Boolean.TRUE);
                        XposedBridge.log("onetfeat: SCM.e forced true");
                    }
                    XposedBridge.log("onetfeat: SCM.e RET=" + param.getResult());
                }
            });
            XposedBridge.log("onetfeat: scm hook installed");
        } catch (Throwable t) {
            XposedBridge.log("onetfeat: scm hook failed: " + t);
        }
        try {
            Class<?> acct = XposedHelpers.findClass("com.oplus.onet.account.ONetAccountManager", lpparam.classLoader);
            XposedBridge.hookAllMethods(acct, "getAccountMatchRelation", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.getResult() instanceof Integer && ((Integer) param.getResult()) != 2) {
                        XposedBridge.log("onetfeat: accountMatchRelation " + param.getResult() + " -> 2");
                        param.setResult(2);
                    }
                }
            });
            XposedBridge.log("onetfeat: account hook installed");
        } catch (Throwable t) {
            XposedBridge.log("onetfeat: account hook failed: " + t);
        }
        try {
            Class<?> di = XposedHelpers.findClass("com.heytap.accessory.bean.DeviceInfo", lpparam.classLoader);
            XposedBridge.hookAllMethods(di, "setConnectType", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.args.length >= 1 && param.args[0] instanceof Integer) {
                        int v = (Integer) param.args[0];
                        if (v < 1 || v > 63) {
                            XposedBridge.log("onetfeat: setConnectType clamp " + v);
                            param.args[0] = 1;
                        }
                    }
                }
            });
            XposedBridge.log("onetfeat: DeviceInfo hook installed");
        } catch (Throwable t) {
            XposedBridge.log("onetfeat: DeviceInfo hook failed: " + t);
        }
        try {
            Class<?> core = XposedHelpers.findClass("com.oplus.onet.manager.ONetCoreManager", lpparam.classLoader);
            XposedBridge.hookAllMethods(core, "getLocalDevice", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    Object dev = param.getResult();
                    if (dev == null) return;
                    try {
                        int t = (Integer) XposedHelpers.callMethod(dev, "getDeviceType");
                        if (t != 10) {
                            XposedHelpers.callMethod(dev, "setDeviceType", 10);
                            XposedBridge.log("onetfeat: localDevice type " + t + " -> 10");
                        }
                    } catch (Throwable e) {
                        XposedBridge.log("onetfeat: localDevice patch fail " + e);
                    }
                }
            });
            XposedBridge.log("onetfeat: localDevice hook installed");
        } catch (Throwable t) {
            XposedBridge.log("onetfeat: localDevice hook failed: " + t);
        }
        try {
            Class<?> od = XposedHelpers.findClass("com.oplus.onet.device.ONetDevice", lpparam.classLoader);
            XposedBridge.hookAllMethods(od, "getDvdStr", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    Object r = param.getResult();
                    if (r == null || ((String) r).length() == 0) {
                        param.setResult(HOST_DVD);
                        if (dvLog++ < 20) XposedBridge.log("onetfeat: onet ONetDevice.getDvdStr patched");
                    }
                }
            });
            XposedBridge.log("onetfeat: onet ONetDevice.getDvdStr hook installed");
        } catch (Throwable t) {
            XposedBridge.log("onetfeat: onet ONetDevice hook failed: " + t);
        }
        hookOnetAutoConnect(lpparam);
        hookOnetDbr(lpparam);
    }

    // Keep the transient auto-connect setting observable while diagnosing/validating the
    // detail-page switch. ONet caches senseless_connection_switch in SenselessConnectionManager.l.
    private static int autoConnectLogs = 0;
    private void hookOnetAutoConnect(final LoadPackageParam lpparam) {
        try {
            final Class<?> scm = XposedHelpers.findClass(
                    "com.oplus.onet.senseless.SenselessConnectionManager", lpparam.classLoader);
            XposedBridge.hookAllMethods(scm, "A", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        if (autoConnectLogs++ > 40) return;
                        java.lang.reflect.Field f = param.thisObject.getClass().getDeclaredField("l");
                        f.setAccessible(true);
                        boolean field = f.getBoolean(param.thisObject);
                        XposedBridge.log("onetfeat-autoconnect: A args="
                                + java.util.Arrays.toString(param.args) + " cached=" + field);
                    } catch (Throwable t) {
                        if (autoConnectLogs++ < 5) XposedBridge.log("onetfeat-autoconnect: read state fail " + t);
                    }
                }
            });
            XposedBridge.log("onetfeat-autoconnect: ONet switch diagnostics hooked");
            // ONet has a second advertisement path (identify-key / nearby insecure) which
            // still submits LinkRequest{mRequestType=0} when SenselessConnectionManager
            // reports "switch state off". That re-opened OAF over Bluetooth after manual
            // disconnect and kept the host card green. Block new automatic connect requests
            // in ONetLinkManager while the official switch is off. Requests with
            // mRequestType=1 (disconnect) and all requests while the switch is on are left
            // untouched, so explicit connect and manual teardown still work.
            final Class<?> lm = XposedHelpers.findClass("com.oplus.onet.link.ONetLinkManager", lpparam.classLoader);
            XposedBridge.hookAllMethods(lm, "y0", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        if (param.args == null || param.args.length != 1 || param.args[0] == null) return;
                        java.lang.reflect.Field bf = param.args[0].getClass().getDeclaredField("b");
                        bf.setAccessible(true);
                        byte type = bf.getByte(param.args[0]);
                        if (type == 0 && autoConnectSetting() == 0) {
                            param.setResult(null);
                            if (p2pReconnectGateLogs++ < 24) {
                                XposedBridge.log("onetfeat-autoconnect: blocked automatic ONet connect (auto off)");
                            }
                        }
                    } catch (Throwable ignore) {}
                }
            });
            XposedBridge.log("onetfeat-autoconnect: automatic ONet request gate installed");
        } catch (Throwable t) {
            XposedBridge.log("onetfeat-autoconnect: hook fail " + t);
        }
    }
}
