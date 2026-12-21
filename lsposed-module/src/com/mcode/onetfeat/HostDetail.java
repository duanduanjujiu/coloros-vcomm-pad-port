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
import android.net.Uri;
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
        boolean connected = state == 2;
        boolean connecting = state == 1;
        if (statusTitle != null) {
            if (connected) {
                statusTitle.setText("已连接");
                statusHint.setText("设备当前在线，通信共享已连接");
                channelValue.setText("蓝牙 + Wi‑Fi 直连");
                setDot(GREEN, app);
            } else if (connecting) {
                statusTitle.setText("连接中");
                statusHint.setText("正在与一加 13 建立连接");
                channelValue.setText("正在协商通道");
                setDot(AMBER, app);
            } else {
                statusTitle.setText("未连接");
                statusHint.setText("设备当前离线");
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
