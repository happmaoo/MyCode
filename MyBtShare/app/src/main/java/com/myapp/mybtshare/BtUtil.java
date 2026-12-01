package com.myapp.mybtshare;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;

import androidx.core.content.ContextCompat;

import java.util.Locale;

/** 蓝牙权限、可被发现、本机信息、传输速率等公共工具。 */
@SuppressLint("MissingPermission")
public final class BtUtil {

    private BtUtil() {
    }

    /** 扫描/连接蓝牙所需权限：Android 12+ 用近场权限，6~11 用定位权限。 */
    public static String[] btPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return new String[]{
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT};
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
        }
        return new String[0];
    }

    public static boolean hasBtPermissions(Context c) {
        for (String p : btPermissions()) {
            if (ContextCompat.checkSelfPermission(c, p) != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return true;
    }

    /** 真实定位开关状态（Android 6~11 经典蓝牙扫描依赖它）。 */
    public static boolean isLocationOn(Context c) {
        LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) {
            return true;
        }
        try {
            return lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                    || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        } catch (Exception e) {
            return true;
        }
    }

    /** 让本机进入「可被发现」状态，供对端扫描到 MAC。 */
    public static void requestDiscoverable(Activity a) {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            Toast.makeText(a, "本机不支持蓝牙", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!adapter.isEnabled()) {
            Toast.makeText(a, "请先打开蓝牙", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
        intent.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION,
                BtConst.DISCOVERABLE_SECONDS);
        try {
            a.startActivityForResult(intent, 2001);
        } catch (Exception e) {
            a.startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
        }
    }

    public static String localName() {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter != null && adapter.getName() != null) {
                return adapter.getName();
            }
        } catch (Exception ignored) {
        }
        return Build.MODEL;
    }

    /** 人类可读的文件大小。 */
    public static String size(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(Locale.US, "%.1f KB", kb);
        }
        return String.format(Locale.US, "%.1f MB", kb / 1024);
    }

    /** 传输速度，统一以 KB/s 展示（不足 1 KB/s 时保留 1 位小数）。 */
    public static String speed(long bytesPerSec) {
        if (bytesPerSec <= 0) {
            return "— KB/s";
        }
        double kb = bytesPerSec / 1024.0;
        if (kb < 100) {
            return String.format(Locale.US, "%.1f KB/s", kb);
        }
        return String.format(Locale.US, "%.0f KB/s", kb);
    }
}
