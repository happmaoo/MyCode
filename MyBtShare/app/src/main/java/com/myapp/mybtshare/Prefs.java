package com.myapp.mybtshare;

import android.content.Context;
import android.content.SharedPreferences;

/** 设置项持久化。 */
public final class Prefs {

    private static final String FILE = "mybtshare";
    public static final String KEY_PEER_MAC = "peer_mac";
    public static final String KEY_AUTO_START = "auto_start";
    public static final String KEY_AUTO_CONNECT = "auto_connect";
    public static final String KEY_FOREGROUND_SERVICE = "foreground_service";
    public static final String KEY_KEEP_CONNECTED_AFTER_SEND = "keep_connected_after_send";

    private Prefs() {
    }

    public static SharedPreferences get(Context c) {
        return c.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static String getPeerMac(Context c) {
        return get(c).getString(KEY_PEER_MAC, "");
    }

    public static void setPeerMac(Context c, String mac) {
        get(c).edit().putString(KEY_PEER_MAC, mac == null ? "" : mac).apply();
    }

    public static boolean isAutoStart(Context c) {
        return get(c).getBoolean(KEY_AUTO_START, false);
    }

    public static void setAutoStart(Context c, boolean v) {
        get(c).edit().putBoolean(KEY_AUTO_START, v).apply();
    }

    public static boolean isAutoConnect(Context c) {
        return get(c).getBoolean(KEY_AUTO_CONNECT, false);
    }

    public static void setAutoConnect(Context c, boolean v) {
        get(c).edit().putBoolean(KEY_AUTO_CONNECT, v).apply();
    }

    /** 前台服务（常驻通知 + 后台保活），默认开启。 */
    public static boolean isForegroundService(Context c) {
        return get(c).getBoolean(KEY_FOREGROUND_SERVICE, true);
    }

    public static void setForegroundService(Context c, boolean v) {
        get(c).edit().putBoolean(KEY_FOREGROUND_SERVICE, v).apply();
    }

    /** 发送完毕后是否保持蓝牙连接，默认 false（发完就断开）。 */
    public static boolean isKeepConnectedAfterSend(Context c) {
        return get(c).getBoolean(KEY_KEEP_CONNECTED_AFTER_SEND, false);
    }

    public static void setKeepConnectedAfterSend(Context c, boolean v) {
        get(c).edit().putBoolean(KEY_KEEP_CONNECTED_AFTER_SEND, v).apply();
    }
}
