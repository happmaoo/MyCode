package com.myapp.mybtshare;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.widget.ArrayAdapter;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 扫描附近蓝牙设备（只显示未配对的扫描结果），选中的 MAC 交给回调。 */
@SuppressLint("MissingPermission")
public final class DevicePicker {

    public interface Callback {
        void onPicked(String mac);
    }

    private static final int REQ_PERM = 4001;

    private final Activity activity;
    private final Callback callback;
    private BluetoothAdapter adapter;
    private final List<BluetoothDevice> found = new ArrayList<>();
    private final List<String> labels = new ArrayList<>();
    private final Set<String> seen = new HashSet<>();
    private ArrayAdapter<String> listAdapter;
    private BroadcastReceiver receiver;
    private boolean registered;
    private AlertDialog dialog;

    public DevicePicker(Activity a, Callback cb) {
        activity = a;
        callback = cb;
    }

    public void show() {
        adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            toast("本机不支持蓝牙");
            return;
        }
        if (!adapter.isEnabled()) {
            toast("请先打开蓝牙");
            return;
        }
        if (!hasPermissions()) {
            ActivityCompat.requestPermissions(activity, BtUtil.btPermissions(), REQ_PERM);
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && !BtUtil.isLocationOn(activity)) {
            new AlertDialog.Builder(activity)
                    .setTitle("需要打开定位服务")
                    .setMessage("Android 6~11 的经典蓝牙扫描依赖系统定位开关。"
                            + "也可以直接手填对端蓝牙地址，免配对直连不依赖扫描。")
                    .setPositiveButton("去开启", (d, w) ->
                            activity.startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)))
                    .setNegativeButton("仍然扫描", (d, w) -> start())
                    .show();
            return;
        }
        start();
    }

    private boolean hasPermissions() {
        for (String p : BtUtil.btPermissions()) {
            if (ContextCompat.checkSelfPermission(activity, p)
                    != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return true;
    }

    /** 由 Activity.onRequestPermissionsResult 转发，返回 true 表示已消费。 */
    public boolean onRequestPermissionsResult(int requestCode, String[] permissions,
                                              int[] grantResults) {
        if (requestCode != REQ_PERM) {
            return false;
        }
        boolean ok = grantResults.length > 0;
        for (int r : grantResults) {
            if (r != PackageManager.PERMISSION_GRANTED) {
                ok = false;
                break;
            }
        }
        if (ok) {
            show();
        } else {
            toast("未授予扫描权限，可改为手填对端蓝牙地址");
        }
        return true;
    }

    private void start() {
        stop(); // 清理上一轮广播与对话框
        found.clear();
        labels.clear();
        seen.clear();
        listAdapter = new ArrayAdapter<>(activity,
                android.R.layout.simple_list_item_1, labels);

        // 广播必须先于 startDiscovery() 注册，否则会漏掉最先发现的设备
        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent.getAction();
                if (BluetoothDevice.ACTION_FOUND.equals(action)) {
                    BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    if (d != null) {
                        addDevice(d);
                    }
                } else if (BluetoothAdapter.ACTION_DISCOVERY_STARTED.equals(action)) {
                    title("正在扫描附近设备…");
                } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(action)) {
                    if (found.isEmpty()) {
                        title("未发现设备");
                        toast("没扫到设备：请先在对端 APP 点「可被发现」，再点「重新扫描」");
                    } else {
                        title("选择对端设备（找到 " + found.size() + " 台）");
                    }
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(BluetoothDevice.ACTION_FOUND);
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED);
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        activity.registerReceiver(receiver, filter);
        registered = true;

        dialog = new AlertDialog.Builder(activity)
                .setTitle("正在扫描附近设备…")
                .setAdapter(listAdapter, (d, which) -> {
                    if (which >= 0 && which < found.size()) {
                        String mac = found.get(which).getAddress();
                        if (mac != null) {
                            String upper = mac.toUpperCase(Locale.US);
                            if (callback != null) {
                                callback.onPicked(upper);
                            }
                        }
                    }
                    stop();
                })
                .setNeutralButton("重新扫描", (d, w) -> start())
                .setNegativeButton("取消", (d, w) -> stop())
                .setOnCancelListener(d -> stop())
                .show();

        // cancelDiscovery() 是异步的，紧接着 startDiscovery() 在部分 ROM 上会返回 false
        try {
            if (adapter.isDiscovering()) {
                adapter.cancelDiscovery();
                new Handler(Looper.getMainLooper()).postDelayed(this::doStart, 400);
            } else {
                doStart();
            }
        } catch (SecurityException e) {
            fail("权限被拒绝：" + e.getMessage());
        }
    }

    private void doStart() {
        if (!registered || adapter == null) {
            return; // 用户已取消或退出页面
        }
        try {
            if (!adapter.startDiscovery()) {
                fail("startDiscovery() 返回 false（系统拒绝启动扫描）");
            }
        } catch (SecurityException e) {
            fail("权限被拒绝：" + e.getMessage());
        }
    }

    private void fail(String reason) {
        AlertDialog old = dialog;
        stop();
        if (old != null && old.isShowing()) {
            old.dismiss();
        }
        new AlertDialog.Builder(activity)
                .setTitle("扫描启动失败")
                .setMessage(reason + "\n\n请确认：\n"
                        + "· Android 12+ 需授予「附近的设备」权限；\n"
                        + "· Android 6~11 需定位权限且打开定位开关；\n"
                        + "· 对端 APP 已点「可被发现」。\n\n"
                        + "也可直接手填对端蓝牙地址，免配对直连不依赖扫描。")
                .setPositiveButton("重试扫描", (d, w) -> start())
                .setNeutralButton("去权限设置", (d, w) -> activity.startActivity(
                        new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + activity.getPackageName()))))
                .setNegativeButton("关闭", null)
                .show();
    }

    private void addDevice(BluetoothDevice d) {
        // 免配对：列表不显示已配对设备（部分 ROM 会把配对设备也从 ACTION_FOUND 报出来）
        if (d.getBondState() == BluetoothDevice.BOND_BONDED) {
            return;
        }
        String mac = d.getAddress();
        if (mac == null || !seen.add(mac)) {
            return;
        }
        found.add(d);
        String name = d.getName();
        labels.add((TextUtils.isEmpty(name) ? "未知设备" : name) + "\n" + mac);
        if (listAdapter != null) {
            listAdapter.notifyDataSetChanged();
        }
    }

    private void title(String s) {
        if (dialog != null && dialog.isShowing()) {
            dialog.setTitle(s);
        }
    }

    /** 注销广播、取消扫描、清引用，Activity 退出时务必调用。 */
    public void stop() {
        if (adapter != null) {
            try {
                if (adapter.isDiscovering()) {
                    adapter.cancelDiscovery();
                }
            } catch (SecurityException ignored) {
            }
        }
        if (registered && receiver != null) {
            try {
                activity.unregisterReceiver(receiver);
            } catch (IllegalArgumentException ignored) {
            }
            registered = false;
        }
        receiver = null;
        dialog = null;
    }

    private void toast(String s) {
        Toast.makeText(activity, s, Toast.LENGTH_SHORT).show();
    }
}
