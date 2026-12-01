package com.myapp.btcam;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 合并版的「当前角色」偏好。
 *
 * 一个 APP 两种角色：客户端（观看画面）/ 服务端（摄像头推流）。
 * 单独存一份 SharedPreferences，和两端原有的 btcamc / btcams 设置互不影响：
 * 切回某个角色时，它原来的设置项还都在。
 */
public final class RolePrefs {

    public static final String ROLE_CLIENT = "client";
    public static final String ROLE_SERVER = "server";

    private static final String FILE = "btcam_role";
    private static final String KEY_ROLE = "role";

    private RolePrefs() {
    }

    private static SharedPreferences get(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** 默认客户端（观看端）：装好后不会莫名其妙去占摄像头/起前台服务。 */
    public static String getRole(Context c) {
        String r = get(c).getString(KEY_ROLE, ROLE_CLIENT);
        return ROLE_SERVER.equals(r) ? ROLE_SERVER : ROLE_CLIENT;
    }

    public static void setRole(Context c, String role) {
        get(c).edit().putString(KEY_ROLE,
                ROLE_SERVER.equals(role) ? ROLE_SERVER : ROLE_CLIENT).apply();
    }

    public static boolean isServer(Context c) {
        return ROLE_SERVER.equals(getRole(c));
    }

    public static boolean isClient(Context c) {
        return !isServer(c);
    }
}
