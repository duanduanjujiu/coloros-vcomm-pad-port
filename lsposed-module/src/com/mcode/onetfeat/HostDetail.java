package com.mcode.onetfeat;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.Resources;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Uri;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Local Device Space page for the OnePlus 13.
 *
 * All Linker classes live in the com.oplus.linker main process. This page is drawn there
 * as a focused, full-screen overlay so it can read the real Linker state and use the
 * official auto-connect setting without asking the host to install anything.
 */
final class HostDetail {
    private static final String TAG = "onetfeat-detail";
    private static final Uri APP_SETTINGS = Uri.parse("content://com.oplus.appplatform.settings/secure");
    private static final String AUTO_KEY = "senseless_connection_switch";
    private static final int BG = Color.rgb(12, 12, 14);
    private static final int CARD = Color.rgb(28, 28, 32);
    private static final int CARD_ALT = Color.rgb(38, 38, 43);
    private static final int TEXT = Color.rgb(244, 244, 247);
    private static final int MUTED = Color.rgb(156, 156, 166);
    private static final int DIVIDER = Color.rgb(50, 50, 57);
    private static final int GREEN = Color.rgb(71, 215, 155);
    private static final int AMBER = Color.rgb(245, 190, 75);
    private static final int GREY = Color.rgb(126, 126, 137);
    private static final int RED = Color.rgb(255, 128, 128);
    private static final int RED_STROKE = Color.rgb(103, 55, 61);
    private static final int GREEN_DARK = Color.rgb(8, 43, 31);

    private static Handler main;
    private static WindowManager wm;
    private static Context app;
    private static String deviceId;
    private static DetailRoot root;
    private static TextView statusTitle;
    private static TextView statusHint;
    private static View statusDot;
    private static TextView channelValue;
    private static Switch autoSwitch;
    private static TextView autoHint;
    private static boolean binding;
    private static TextView connectButton;
    private static TextView disconnectButton;
    private static TextView actionMessage;
    private static boolean actionBusy;
    private static int pageGen;
    private static int connectAttempt;
    private static boolean connectPending;
    private static long connectPendingSince;
    private static final String ACTION_HINT = "断开连接会同时关闭自动连接；自动关闭时点“立即连接”会重新开启它";

    private static final Runnable REFRESH = new Runnable() {
        @Override public void run() {
            if (root == null || main == null) return;
            try { refreshNow(); } catch (Throwable t) { Log.w(TAG, "refresh failed", t); }
            main.postDelayed(this, 1500L);
        }
    };

    private HostDetail() {}

    static void show(final Context context, final String id) {
        final Context c = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        main = new Handler(Looper.getMainLooper());
        main.post(new Runnable() {
            @Override public void run() {
                try { showNow(c, id); }
                catch (Throwable t) { Log.e(TAG, "show failed", t); }
            }
        });
    }

    private static void showNow(Context c, String id) {
        dismissInternal();
        pageGen++;
        actionBusy = false;
        app = c;
        deviceId = id;
        wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) throw new IllegalStateException("WindowManager unavailable");

        root = new DetailRoot(c);
        root.setBackgroundColor(BG);
        root.setFocusableInTouchMode(true);
        root.setBackAction(new Runnable() {
            @Override public void run() { dismiss(); }
        });
        int topInset = statusBarHeight(c) + dp(c, 14);
        root.setPadding(0, topInset, 0, dp(c, 18));

        ScrollView scroll = new ScrollView(c);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.addView(buildContent(c), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.OPAQUE);
        lp.gravity = Gravity.TOP | Gravity.START;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        wm.addView(root, lp);
        root.requestFocus();
        Log.i(TAG, "overlay shown for " + id);
        refreshNow();
        main.removeCallbacks(REFRESH);
        main.postDelayed(REFRESH, 1500L);
    }

    private static void dismiss() {
        if (main != null) main.removeCallbacks(REFRESH);
        dismissInternal();
    }

    private static void dismissInternal() {
        if (root != null && wm != null) {
            try { wm.removeViewImmediate(root); } catch (Throwable ignore) {}
        }
        root = null;
        statusTitle = null;
        statusHint = null;
        statusDot = null;
        channelValue = null;
        autoSwitch = null;
        autoHint = null;
        connectButton = null;
        disconnectButton = null;
        actionMessage = null;
        actionBusy = false;
        connectPending = false;
        connectAttempt++;
        pageGen++;
    }

    private static View buildContent(Context c) {
        LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        int side = dp(c, 38);
        body.setPadding(side, dp(c, 4), side, dp(c, 26));

        // Header / back
        LinearLayout top = new LinearLayout(c);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = text(c, "←", 26, TEXT, false);
        back.setGravity(Gravity.CENTER);
        back.setContentDescription("返回设备空间");
        back.setBackground(round(CARD_ALT, dp(c, 22)));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dismiss(); }
        });
        top.addView(back, lp(dp(c, 46), dp(c, 46)));
        TextView page = text(c, "设备空间", 17, MUTED, true);
        LinearLayout.LayoutParams pageLp = lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        pageLp.weight = 1f;
        pageLp.setMargins(dp(c, 16), 0, 0, 0);
        top.addView(page, pageLp);
        body.addView(top, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Device identity
        LinearLayout hero = new LinearLayout(c);
        hero.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams heroLp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        heroLp.setMargins(0, dp(c, 30), 0, 0);
        TextView title = text(c, "一加 13", 36, TEXT, true);
        hero.addView(title, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView subtitle = text(c, "OnePlus 13  ·  手机", 16, MUTED, false);
        LinearLayout.LayoutParams subLp = lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.setMargins(0, dp(c, 5), 0, 0);
        hero.addView(subtitle, subLp);
        body.addView(hero, heroLp);

        // Connection status card
        LinearLayout statusCard = card(c);
        LinearLayout.LayoutParams cardLp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(0, dp(c, 26), 0, 0);
        LinearLayout statusRow = new LinearLayout(c);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new View(c);
        statusDot.setBackground(oval(GREY, dp(c, 7)));
        statusRow.addView(statusDot, lp(dp(c, 14), dp(c, 14)));
        statusTitle = text(c, "读取中…", 25, TEXT, true);
        LinearLayout.LayoutParams stLp = lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.setMargins(dp(c, 14), 0, 0, 0);
        statusRow.addView(statusTitle, stLp);
        statusCard.addView(statusRow, lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        statusHint = text(c, "正在读取设备状态", 15, MUTED, false);
        LinearLayout.LayoutParams hintLp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        hintLp.setMargins(0, dp(c, 10), 0, 0);
        statusCard.addView(statusHint, hintLp);
        View divider = new View(c);
        divider.setBackgroundColor(DIVIDER);
        LinearLayout.LayoutParams divLp = lp(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 1)));
        divLp.setMargins(0, dp(c, 20), 0, dp(c, 16));
        statusCard.addView(divider, divLp);
        LinearLayout channelRow = new LinearLayout(c);
        channelRow.setOrientation(LinearLayout.HORIZONTAL);
        channelRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView channelLabel = text(c, "连接通道", 15, MUTED, false);
        LinearLayout.LayoutParams chLp = lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        chLp.weight = 1f;
        channelRow.addView(channelLabel, chLp);
        channelValue = text(c, "—", 15, TEXT, false);
        channelRow.addView(channelValue, lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        statusCard.addView(channelRow, lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(statusCard, cardLp);

        // Manual actions card
        LinearLayout actionCard = card(c);
        LinearLayout.LayoutParams actionLp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        actionLp.setMargins(0, dp(c, 16), 0, 0);
        actionCard.addView(text(c, "连接操作", 20, TEXT, true),
                lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout buttonRow = new LinearLayout(c);
        buttonRow.setOrientation(LinearLayout.HORIZONTAL);
        buttonRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams brLp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.setMargins(0, dp(c, 16), 0, 0);
        connectButton = actionButton(c, "立即连接", true);
        connectButton.setContentDescription("手动连接一加 13");
        connectButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { requestManualConnect(); }
        });
        LinearLayout.LayoutParams cbLp = lp(0, dp(c, 50));
        cbLp.weight = 1f;
        cbLp.setMargins(0, 0, dp(c, 9), 0);
        buttonRow.addView(connectButton, cbLp);
        disconnectButton = actionButton(c, "断开连接", false);
        disconnectButton.setContentDescription("手动断开一加 13 并关闭自动连接");
        disconnectButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { requestManualDisconnect(); }
        });
        LinearLayout.LayoutParams dbLp = lp(0, dp(c, 50));
        dbLp.weight = 1f;
        dbLp.setMargins(dp(c, 9), 0, 0, 0);
        buttonRow.addView(disconnectButton, dbLp);
        actionCard.addView(buttonRow, brLp);
        actionMessage = text(c, ACTION_HINT, 13, MUTED, false);
        actionMessage.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams amLp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        amLp.setMargins(0, dp(c, 14), 0, 0);
        actionCard.addView(actionMessage, amLp);
        body.addView(actionCard, actionLp);

        // Auto connect card
        LinearLayout autoCard = card(c);
        LinearLayout.LayoutParams autoLp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        autoLp.setMargins(0, dp(c, 16), 0, 0);
        LinearLayout autoRow = new LinearLayout(c);
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        autoRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout autoText = new LinearLayout(c);
        autoText.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams atLp = lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        atLp.weight = 1f;
        autoText.addView(text(c, "自动连接", 20, TEXT, true),
                lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView autoSub = text(c, "发现一加 13 时自动建立连接", 14, MUTED, false);
        LinearLayout.LayoutParams asLp = lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        asLp.setMargins(0, dp(c, 6), 0, 0);
        autoText.addView(autoSub, asLp);
        autoRow.addView(autoText, atLp);
        autoSwitch = new Switch(c);
        autoSwitch.setText("");
        autoSwitch.setShowText(false);
        autoSwitch.setContentDescription("自动连接");
        autoSwitch.setThumbTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));
        autoSwitch.setTrackTintList(new android.content.res.ColorStateList(
                new int[][]{ { android.R.attr.state_checked }, {} },
                new int[]{ GREEN, Color.rgb(88, 88, 98) }));
        autoSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (binding) return;
                setAutoConnect(isChecked);
                refreshNow();
            }
        });
        autoRow.addView(autoSwitch, lp(dp(c, 58), dp(c, 40)));
        autoCard.addView(autoRow, lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        autoHint = text(c, "", 13, MUTED, false);
        LinearLayout.LayoutParams ahLp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ahLp.setMargins(0, dp(c, 14), 0, 0);
        autoCard.addView(autoHint, ahLp);
        body.addView(autoCard, autoLp);

        TextView footer = text(c, "状态由本机设备空间提供", 12, MUTED, false);
        footer.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams footLp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        footLp.setMargins(0, dp(c, 22), 0, 0);
        body.addView(footer, footLp);
        return body;
    }

    private static void refreshNow() {
        if (root == null || app == null) return;
        int state = readDeviceState(app, deviceId);
        boolean connected = isSharingNetworkUp(app);
        boolean carrierUp = !connected && isP2pCarrierUp();
        boolean connecting = !connected && (carrierUp || state == 1);
        if (statusTitle != null) {
            if (connected) {
                statusTitle.setText("已连接");
                statusHint.setText("设备当前在线，通信共享已连接");
                channelValue.setText("蓝牙 + Wi‑Fi 直连");
                setDot(GREEN, app);
            } else if (carrierUp) {
                // Host Device Space turns green as soon as the OAF/DBR control session
                // exists (and may join our P2P group), but the virtual cellular data
                // call is not usable until ovnet has a validated IP. Show this clearly
                // rather than claiming either fully connected or fully disconnected.
                statusTitle.setText("连接中");
                statusHint.setText("已建立 Wi‑Fi 直连，正在等待通信共享网络就绪…");
                channelValue.setText("蓝牙 + Wi‑Fi 直连（协商中）");
                setDot(AMBER, app);
            } else if (connecting) {
                statusTitle.setText("连接中");
                statusHint.setText("正在与一加 13 建立连接");
                channelValue.setText("正在协商通道");
                setDot(AMBER, app);
            } else {
                statusTitle.setText("未连接");
                // The signal indicator can remain visible while only the virtual SIM is
                // registered and the sharing data path is gone. Do not let that indicator
                // imply a working communication-sharing link.
                statusHint.setText("通信共享未连接；状态栏信号来自驻留的虚拟 SIM，可点“立即连接”重试");
                channelValue.setText("—");
                setDot(GREY, app);
            }
        }
        boolean auto = readAutoConnect(app);
        if (autoSwitch != null && autoSwitch.isChecked() != auto) {
            binding = true;
            autoSwitch.setChecked(auto);
            binding = false;
        }
        if (autoHint != null) {
            autoHint.setText(auto ? "已开启，连接可用时会自动连接" : "已关闭，不会自动连接此设备");
        }
        if (connectPending && !actionBusy && actionMessage != null) {
            long elapsed = System.currentTimeMillis() - connectPendingSince;
            if (connected) {
                connectPending = false;
                actionMessage.setText("已连接一加 13，通信共享可用");
            } else if (carrierUp) {
                actionMessage.setText("已建立 Wi‑Fi 直连，正在等待通信共享网络…");
                if (elapsed > 90000L) {
                    connectPending = false;
                    actionMessage.setText("直连已建立，但通信共享网络尚未就绪；可点“断开连接”后重试");
                }
            } else if (elapsed > 45000L) {
                connectPending = false;
                actionMessage.setText("暂未建立连接。请确认一加 13 已解锁亮屏、蓝牙和通信共享已开启后重试");
            }
        }
        updateActionButtons(state, connected, carrierUp);
    }

    private static TextView actionButton(Context c, String label, boolean primary) {
        TextView b = text(c, label, 16, primary ? GREEN_DARK : RED, true);
        b.setGravity(Gravity.CENTER);
        b.setClickable(true);
        b.setFocusable(true);
        b.setContentDescription(label);
        GradientDrawable bg = round(primary ? GREEN : CARD_ALT, dp(c, 18));
        if (!primary) bg.setStroke(Math.max(1, dp(c, 1)), RED_STROKE);
        b.setBackground(bg);
        return b;
    }

    private static void updateActionButtons(int state, boolean actuallyConnected, boolean carrierUp) {
        if (connectButton != null) {
            // Linker's cached deviceState can remain 2 after the P2P/ovnet link is gone.
            // Base the action on the live network so the user can retry from "not found".
            boolean canConnect = !actionBusy && !actuallyConnected && !carrierUp;
            connectButton.setEnabled(canConnect);
            connectButton.setAlpha(canConnect ? 1f : 0.38f);
        }
        if (disconnectButton != null) {
            // state==2 can linger after the P2P link dropped; keep Disconnect available
            // so the user can clear that stale logical connection before reconnecting.
            boolean canDisconnect = !actionBusy && (actuallyConnected || carrierUp || state == 1 || state == 2);
            disconnectButton.setEnabled(canDisconnect);
            disconnectButton.setAlpha(canDisconnect ? 1f : 0.38f);
        }
    }

    private static void requestManualConnect() {
        if (root == null || app == null || actionBusy) return;
        final int gen = pageGen;
        final int attempt = ++connectAttempt;
        actionBusy = true;
        connectPending = false;
        if (actionMessage != null) actionMessage.setText("正在查找一加 13 并请求连接…");
        updateActionButtons(readDeviceState(app, deviceId), isSharingNetworkUp(app), isP2pCarrierUp());
        final Context ctx = app;
        Log.i(TAG, "UI manual connect requested");
        boolean wasAuto = readAutoConnect(app);
        if (!wasAuto) {
            // The NAS cold-reconnect gate and the find-peer watchdog both follow the
            // official auto-connect setting. A manual connect therefore explicitly
            // resumes it while requesting the connection; it remains on afterwards
            // until the user turns it off or presses the manual-disconnect button.
            setAutoConnect(true);
            binding = true;
            if (autoSwitch != null) autoSwitch.setChecked(true);
            binding = false;
            if (autoHint != null) autoHint.setText("已开启，连接可用时会自动连接");
            Log.i(TAG, "manual connect resumed auto-connect");
        }
        boolean resetStale = !isSharingNetworkUp(app) && !isP2pCarrierUp();
        LinkerOnetControl.connect(ctx, resetStale, new LinkerOnetControl.Callback() {
            @Override public void done(final boolean success, final String message) {
                if (main != null) main.post(new Runnable() {
                    @Override public void run() {
                        if (main == null || gen != pageGen) return;
                        actionBusy = false;
                        if (attempt != connectAttempt) return;
                        if (success) {
                            // The SDK call returning only means that ONet accepted the request.
                            // The status card keeps reading the real link and this message is
                            // resolved by refreshNow() on success or after the timeout.
                            connectPending = true;
                            connectPendingSince = System.currentTimeMillis();
                            if (actionMessage != null) {
                                actionMessage.setText(wasAuto
                                        ? "已向一加 13 发起连接，正在等待建立通信共享…"
                                        : "已重新开启自动连接并发起连接，正在等待建立通信共享…");
                            }
                        } else if (actionMessage != null) {
                            actionMessage.setText(message);
                        }
                        if (root != null && app != null) refreshNow();
                    }
                });
            }
        });
    }

    private static void requestManualDisconnect() {
        if (root == null || app == null || actionBusy) return;
        final int gen = pageGen;
        actionBusy = true;
        connectPending = false;
        connectAttempt++;
        // User explicitly asked: manual disconnect always turns auto-connect off.
        setAutoConnect(false);
        if (actionSwitchIfNeeded()) refreshNow();
        if (actionMessage != null) actionMessage.setText("正在断开通信共享并关闭自动连接…");
        updateActionButtons(readDeviceState(app, deviceId), isSharingNetworkUp(app), isP2pCarrierUp());
        final Context ctx = app;
        Log.i(TAG, "UI manual disconnect requested; auto-connect forced off");
        LinkerOnetControl.disconnect(ctx, new LinkerOnetControl.Callback() {
            @Override public void done(final boolean success, final String message) {
                if (main != null) main.post(new Runnable() {
                    @Override public void run() {
                        if (main == null || gen != pageGen) return;
                        actionBusy = false;
                        if (actionMessage != null) actionMessage.setText(message);
                        if (root != null && app != null) refreshNow();
                    }
                });
            }
        });
    }

    private static boolean actionSwitchIfNeeded() {
        if (autoSwitch == null) return false;
        if (!autoSwitch.isChecked()) return false;
        binding = true;
        autoSwitch.setChecked(false);
        binding = false;
        return true;
    }

    private static void setDot(int color, Context c) {
        if (statusDot == null) return;
        int size = dp(c, 7);
        statusDot.setBackground(oval(color, size));
    }

    private static int readDeviceState(Context c, String id) {
        SQLiteDatabase db = null;
        Cursor cur = null;
        try {
            String path = c.getDatabasePath("synergy_db").getPath();
            db = SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY);
            cur = db.rawQuery("SELECT deviceState FROM synergy_device WHERE device_id=?", new String[]{id});
            if (cur.moveToFirst()) return cur.getInt(0);
            return -1;
        } catch (Throwable t) {
            Log.w(TAG, "readDeviceState failed", t);
            return -1;
        } finally {
            if (cur != null) try { cur.close(); } catch (Throwable ignore) {}
            if (db != null) try { db.close(); } catch (Throwable ignore) {}
        }
    }

    private static boolean readAutoConnect(Context c) {
        try {
            ContentResolver cr = c.getContentResolver();
            Bundle result = cr.call(APP_SETTINGS, "GET_secure", AUTO_KEY, new Bundle());
            String value = result == null ? null : result.getString("value");
            Log.d(TAG, "auto-connect raw=" + value);
            if (value == null || value.length() == 0) return true; // OEM default is enabled
            try { return Integer.parseInt(value) != 0; } catch (NumberFormatException ignore) { return true; }
        } catch (Throwable t) {
            Log.w(TAG, "readAutoConnect failed", t);
            return true;
        }
    }

    /**
     * The communication-sharing data path is the validated virtual-cellular network over
     * ovnet plus its p2p0 carrier. Do not trust a stale Linker deviceState=2 on its own.
     */
    private static boolean isSharingNetworkUp(Context c) {
        boolean inspected = false;
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                inspected = true;
                for (Network n : cm.getAllNetworks()) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                    LinkProperties lp = cm.getLinkProperties(n);
                    if (caps == null || lp == null) continue;
                    String iface = lp.getInterfaceName();
                    if (iface != null && iface.startsWith("ovnet")
                            && caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                            && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        return true;
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "ConnectivityManager query failed " + t);
        }
        // Only when ConnectivityManager itself is unavailable may we approximate from
        // the P2P carrier. An up p2p0 alone is NOT a working shared data connection:
        // during DataReadyWait it has an IPv4 address while ovnet1 is still unconfigured.
        if (!inspected) return isP2pCarrierUp();
        return false;
    }

    private static boolean isP2pCarrierUp() {
        try {
            java.net.NetworkInterface p2p = java.net.NetworkInterface.getByName("p2p0");
            if (p2p != null) {
                for (java.util.Enumeration<java.net.InetAddress> e = p2p.getInetAddresses(); e.hasMoreElements(); ) {
                    java.net.InetAddress a = e.nextElement();
                    if (a instanceof java.net.Inet4Address && !a.isLoopbackAddress()) return true;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "p2p0 query failed " + t);
        }
        return false;
    }

    private static void setAutoConnect(boolean enabled) {
        if (app == null) return;
        try {
            Bundle in = new Bundle();
            in.putString("value", enabled ? "1" : "0");
            Bundle out = app.getContentResolver().call(APP_SETTINGS, "PUT_secure", AUTO_KEY, in);
            Log.i(TAG, "setAutoConnect " + enabled + " result=" + out);
        } catch (Throwable t) {
            Log.e(TAG, "setAutoConnect provider failed", t);
        }
        // Mirror the host-side property so the Device Space card and both sides agree.
        SQLiteDatabase db = null;
        try {
            String path = app.getDatabasePath("synergy_db").getPath();
            db = SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READWRITE);
            db.execSQL("UPDATE device_property SET property_value=? WHERE device_id=? AND property_id='isAutoConnect'",
                    new Object[]{enabled ? "1" : "0", deviceId});
            Log.i(TAG, "auto-connect property updated for " + deviceId);
        } catch (Throwable t) {
            Log.w(TAG, "update db property failed", t);
        } finally {
            if (db != null) try { db.close(); } catch (Throwable ignore) {}
        }
    }

    private static LinearLayout card(Context c) {
        LinearLayout v = new LinearLayout(c);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(c, 26), dp(c, 24), dp(c, 26), dp(c, 24));
        v.setBackground(round(CARD, dp(c, 26)));
        v.setElevation(dp(c, 1));
        return v;
    }

    private static TextView text(Context c, String value, float sizeSp, int color, boolean medium) {
        TextView v = new TextView(c);
        v.setText(value);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        v.setTextColor(color);
        v.setIncludeFontPadding(false);
        if (medium) v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        v.setLineSpacing(dp(c, 2), 1.1f);
        return v;
    }

    private static GradientDrawable round(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private static GradientDrawable oval(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        d.setSize(radius * 2, radius * 2);
        return d;
    }

    private static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    private static int dp(Context c, float value) {
        Resources r = c.getResources();
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                r.getDisplayMetrics()));
    }

    private static int statusBarHeight(Context c) {
        try {
            int id = c.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) return c.getResources().getDimensionPixelSize(id);
        } catch (Throwable ignore) {}
        return dp(c, 24);
    }

    private static final class DetailRoot extends FrameLayout {
        private Runnable backAction;
        DetailRoot(Context c) { super(c); }
        void setBackAction(Runnable r) { backAction = r; }
        @Override public boolean dispatchKeyEvent(KeyEvent event) {
            if (event != null && event.getKeyCode() == KeyEvent.KEYCODE_BACK
                    && event.getAction() == KeyEvent.ACTION_UP) {
                if (backAction != null) backAction.run();
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
    }
}
