package com.myapp.mybtshare;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 已保存的蓝牙设备：MAC + 别名 + 对端蓝牙名 + 最近连接时间。
 *
 * 用 JSON 数组存在与 Prefs 同一个 SharedPreferences 文件里，不引第三方依赖。
 * 连接成功（含被连接）或手动填写地址保存时写入；别名始终由用户在设置页设置，
 * 更新设备信息时不会覆盖别名。
 */
public final class DeviceStore {

    private static final String KEY = "known_devices";
    private static final String F_MAC = "mac";
    private static final String F_ALIAS = "alias";
    private static final String F_NAME = "name";
    private static final String F_TIME = "t";

    public static final class Item {
        public final String mac;
        public String alias = "";
        public String name = "";
        public long time;

        Item(String mac) {
            this.mac = mac;
        }
    }

    private DeviceStore() {
    }

    private static SharedPreferences sp(Context c) {
        return Prefs.get(c);
    }

    public static String norm(String mac) {
        return mac == null ? "" : mac.trim().toUpperCase(Locale.US);
    }

    private static boolean validMac(String mac) {
        return mac.matches("([0-9A-F]{2}:){5}[0-9A-F]{2}");
    }

    /** 按最近使用时间倒序返回；单条数据损坏时跳过，不影响其它条目。 */
    public static List<Item> list(Context c) {
        List<Item> out = new ArrayList<>();
        String raw = sp(c).getString(KEY, "");
        if (TextUtils.isEmpty(raw)) {
            return out;
        }
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                String mac = norm(o.optString(F_MAC, ""));
                if (!validMac(mac)) {
                    continue;
                }
                Item it = new Item(mac);
                it.alias = o.optString(F_ALIAS, "");
                it.name = o.optString(F_NAME, "");
                it.time = o.optLong(F_TIME, 0L);
                out.add(it);
            }
        } catch (Exception ignored) {
        }
        Collections.sort(out, (a, b) -> Long.compare(b.time, a.time));
        return out;
    }

    private static void write(Context c, List<Item> items) {
        JSONArray arr = new JSONArray();
        for (Item it : items) {
            try {
                JSONObject o = new JSONObject();
                o.put(F_MAC, it.mac);
                o.put(F_ALIAS, it.alias);
                o.put(F_NAME, it.name);
                o.put(F_TIME, it.time);
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        sp(c).edit().putString(KEY, arr.toString()).apply();
    }

    private static Item find(List<Item> items, String mac) {
        for (Item it : items) {
            if (it.mac.equals(mac)) {
                return it;
            }
        }
        return null;
    }

    /** 连接成功 / 手动填写地址时调用：已存在则只更新蓝牙名与时间，别名保持不变。 */
    public static void touch(Context c, String macRaw, String nameRaw) {
        String mac = norm(macRaw);
        if (!validMac(mac)) {
            return;
        }
        List<Item> items = list(c);
        Item target = find(items, mac);
        if (target == null) {
            target = new Item(mac);
            items.add(target);
        }
        String name = nameRaw == null ? "" : nameRaw.trim();
        if (!name.isEmpty() && !"对端设备".equals(name)) {
            target.name = name;
        }
        target.time = System.currentTimeMillis();
        write(c, items);
    }

    public static void setAlias(Context c, String macRaw, String alias) {
        String mac = norm(macRaw);
        List<Item> items = list(c);
        Item target = find(items, mac);
        if (target != null) {
            target.alias = alias == null ? "" : alias.trim();
            write(c, items);
        }
    }

    public static void remove(Context c, String macRaw) {
        String mac = norm(macRaw);
        List<Item> items = list(c);
        for (int i = items.size() - 1; i >= 0; i--) {
            if (items.get(i).mac.equals(mac)) {
                items.remove(i);
            }
        }
        write(c, items);
    }

    public static String alias(Context c, String macRaw) {
        Item it = find(list(c), norm(macRaw));
        return it == null ? "" : it.alias;
    }

    /** 显示名：别名 > 已记录的蓝牙名 > 传入兜底名 > MAC。 */
    public static String label(Context c, String macRaw, String fallback) {
        String mac = norm(macRaw);
        Item it = find(list(c), mac);
        if (it != null) {
            if (!TextUtils.isEmpty(it.alias)) {
                return it.alias;
            }
            if (!TextUtils.isEmpty(it.name)) {
                return it.name;
            }
        }
        if (!TextUtils.isEmpty(fallback) && !"对端设备".equals(fallback)) {
            return fallback;
        }
        return mac;
    }

    /**
     * 后台自动连接 / 系统分享入口用的目标地址：
     * 优先设置页里的默认地址，没填（或已清空）则取最近连接过的一台。
     * 不弹选择框，适合无界面入口。
     */
    public static String autoConnectTarget(Context c) {
        String mac = norm(Prefs.getPeerMac(c));
        if (!validMac(mac)) {
            mac = "";
        }
        if (mac.isEmpty()) {
            List<Item> known = list(c);
            if (!known.isEmpty()) {
                mac = known.get(0).mac;
            }
        }
        return mac;
    }
}
