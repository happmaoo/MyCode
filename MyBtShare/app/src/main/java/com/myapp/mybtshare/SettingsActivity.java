package com.myapp.mybtshare;

import android.content.Intent;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.core.content.ContextCompat;

import com.google.android.material.switchmaterial.SwitchMaterial;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** 设置页：对端地址、已保存设备列表（可改别名/删除/设为默认）、开机自启、自动连接/重连、可被发现。 */
public class SettingsActivity extends AppCompatActivity {

    private static final int REQ_DISCOVERABLE = 2001;
    private static final Pattern MAC_PATTERN =
            Pattern.compile("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$");

    private EditText macInput;
    private LinearLayout deviceList;
    private TextView noDevices;
    private DevicePicker picker;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        Toolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setTitle(R.string.title_settings);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        toolbar.setNavigationOnClickListener(v -> finish());

        macInput = findViewById(R.id.et_mac);
        macInput.setText(Prefs.getPeerMac(this));
        deviceList = findViewById(R.id.device_list);
        noDevices = findViewById(R.id.tv_no_devices);

        SwitchMaterial autoStart = findViewById(R.id.sw_auto_start);
        autoStart.setChecked(Prefs.isAutoStart(this));
        autoStart.setOnCheckedChangeListener((v, checked) ->
                Prefs.setAutoStart(this, checked));

        SwitchMaterial autoConnect = findViewById(R.id.sw_auto_connect);
        autoConnect.setChecked(Prefs.isAutoConnect(this));
        autoConnect.setOnCheckedChangeListener((v, checked) ->
                Prefs.setAutoConnect(this, checked));

        SwitchMaterial keepConnected = findViewById(R.id.sw_keep_connected_after_send);
        keepConnected.setChecked(Prefs.isKeepConnectedAfterSend(this));
        keepConnected.setOnCheckedChangeListener((v, checked) ->
                Prefs.setKeepConnectedAfterSend(this, checked));

        SwitchMaterial foreground = findViewById(R.id.sw_foreground_service);
        foreground.setChecked(Prefs.isForegroundService(this));
        foreground.setOnCheckedChangeListener((v, checked) -> {
            Prefs.setForegroundService(this, checked);
            // 让已运行的服务立即应用新模式；服务未运行则顺带拉起
            TransferService.start(this, new Intent(this, TransferService.class)
                    .setAction(BtConst.ACTION_APPLY_MODE));
            Toast.makeText(this,
                    checked ? "前台服务已开启" : "前台服务已关闭（无常驻通知）",
                    Toast.LENGTH_SHORT).show();
        });

        picker = new DevicePicker(this, mac -> {
            macInput.setText(mac);
            Prefs.setPeerMac(this, mac);
            Toast.makeText(this, "已选择 " + mac, Toast.LENGTH_SHORT).show();
        });

        findViewById(R.id.btn_pick_device).setOnClickListener(v -> picker.show());
        findViewById(R.id.btn_discoverable).setOnClickListener(v -> BtUtil.requestDiscoverable(this));
        findViewById(R.id.btn_save).setOnClickListener(v -> save());

        refreshDevices();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从主界面选了别的设备、或后台刚连上新设备时，回到本页能看到最新列表
        refreshDevices();
    }

    /* ------------------------------------------------------------------ */
    /* 已保存设备列表                                                       */
    /* ------------------------------------------------------------------ */

    private void refreshDevices() {
        deviceList.removeAllViews();
        List<DeviceStore.Item> items = DeviceStore.list(this);
        noDevices.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        String current = DeviceStore.norm(Prefs.getPeerMac(this));
        LayoutInflater inflater = LayoutInflater.from(this);
        for (DeviceStore.Item item : items) {
            View row = inflater.inflate(R.layout.item_device, deviceList, false);
            TextView aliasView = row.findViewById(R.id.tv_alias);
            TextView macView = row.findViewById(R.id.tv_mac);

            String title = TextUtils.isEmpty(item.alias)
                    ? (TextUtils.isEmpty(item.name) ? "未知设备" : item.name)
                    : item.alias;
            if (item.mac.equals(current)) {
                title = title + "  " + getString(R.string.device_default_tag);
            }
            aliasView.setText(title);
            macView.setText(item.mac);

            row.setOnClickListener(v -> {
                Prefs.setPeerMac(this, item.mac);
                macInput.setText(item.mac);
                Toast.makeText(this,
                        getString(R.string.set_default_toast)
                                + DeviceStore.label(this, item.mac, ""),
                        Toast.LENGTH_SHORT).show();
                refreshDevices();
                finish();
            });
            row.findViewById(R.id.btn_rename).setOnClickListener(v -> showRenameDialog(item));
            row.findViewById(R.id.btn_delete).setOnClickListener(v -> showDeleteDialog(item));
            deviceList.addView(row);
        }
    }

    private void showRenameDialog(final DeviceStore.Item item) {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setSingleLine(true);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(24)});
        input.setText(item.alias);
        input.setHint(R.string.rename_hint);
        input.setSelection(input.getText().length());
        input.setTextColor(ContextCompat.getColor(this, R.color.text_primary));

        FrameLayout box = new FrameLayout(this);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(input, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(this)
                .setTitle(R.string.rename_title)
                .setMessage("设备：" + item.mac)
                .setView(box)
                .setPositiveButton(R.string.save, (d, w) -> {
                    DeviceStore.setAlias(this, item.mac, input.getText().toString());
                    refreshDevices();
                    Toast.makeText(this, "别名已保存", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void showDeleteDialog(final DeviceStore.Item item) {
        String name = DeviceStore.label(this, item.mac, "");
        new AlertDialog.Builder(this)
                .setTitle(R.string.delete_title)
                .setMessage("确定从设备列表删除 " + name + "（" + item.mac + "）？\n"
                        + "只是移除本 APP 的记录，不会影响系统蓝牙配对。")
                .setPositiveButton(R.string.delete, (d, w) -> {
                    DeviceStore.remove(this, item.mac);
                    if (item.mac.equals(DeviceStore.norm(Prefs.getPeerMac(this)))) {
                        List<DeviceStore.Item> left = DeviceStore.list(this);
                        String next = left.isEmpty() ? "" : left.get(0).mac;
                        Prefs.setPeerMac(this, next);
                        macInput.setText(next);
                    }
                    refreshDevices();
                    Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /* ------------------------------------------------------------------ */
    /* 其它                                                                */
    /* ------------------------------------------------------------------ */

    private void save() {
        String mac = macInput.getText().toString().trim().toUpperCase(Locale.US);
        if (!mac.isEmpty() && !MAC_PATTERN.matcher(mac).matches()) {
            Toast.makeText(this, "地址格式应为 AA:BB:CC:DD:EE:FF", Toast.LENGTH_LONG).show();
            return;
        }
        Prefs.setPeerMac(this, mac);
        if (!mac.isEmpty()) {
            // 手填的地址也进设备列表，这样下次点「连接」能出现在选择框里
            DeviceStore.touch(this, mac, "");
        }
        Toast.makeText(this, mac.isEmpty() ? "已清空对端地址" : "已保存", Toast.LENGTH_SHORT).show();
        finish();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_DISCOVERABLE) {
            Toast.makeText(this,
                    resultCode == RESULT_CANCELED
                            ? "已取消：对端将扫不到本机"
                            : "已开启可被发现（约 5 分钟）",
                    Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        picker.onRequestPermissionsResult(requestCode, permissions, grantResults);
    }

    @Override
    protected void onDestroy() {
        picker.stop();
        super.onDestroy();
    }
}
