package com.myapp.mybtshare;

import android.Manifest;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** 主界面：状态、日志、连接/断开、扫描、可被发现、选择文件发送。 */
public class MainActivity extends AppCompatActivity implements Bus.Listener {

    private static final int REQ_PERM = 1001;
    private static final int REQ_PICK = 1002;
    private static final int REQ_PICK_TREE = 1003;
    private static final int REQ_DISCOVERABLE = 2001;
    private static final Pattern MAC_PATTERN =
            Pattern.compile("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$");

    private TextView statusView;
    private TextView localView;
    private TextView peerView;
    private TextView logView;
    private TextView progressLabel;
    private ScrollView logScroll;
    private ProgressBar progress;
    private View btnConnect;
    private View btnDisconnect;
    private DevicePicker picker;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        Toolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setTitle(R.string.app_name);
        setSupportActionBar(toolbar);

        statusView = findViewById(R.id.text_status);
        localView = findViewById(R.id.text_local);
        peerView = findViewById(R.id.text_peer);
        logView = findViewById(R.id.tv_log);
        progressLabel = findViewById(R.id.text_progress);
        logScroll = findViewById(R.id.log_scroll);
        progress = findViewById(R.id.progress);
        btnConnect = findViewById(R.id.btn_connect);
        btnDisconnect = findViewById(R.id.btn_disconnect);

        localView.setText("本机：" + BtUtil.localName());

        picker = new DevicePicker(this, mac -> {
            // 扫描选中的设备：直接连它，不再弹多设备选择框；连上后由引擎写入设备列表
            Toast.makeText(this, "已选择 " + mac + "，正在连接", Toast.LENGTH_SHORT).show();
            connectTo(mac);
        });

        btnConnect.setOnClickListener(v -> connect());
        btnDisconnect.setOnClickListener(v -> TransferService.start(this,
                new Intent(this, TransferService.class).setAction(BtConst.ACTION_DISCONNECT)));
        findViewById(R.id.btn_scan).setOnClickListener(v -> picker.show());
        findViewById(R.id.btn_discoverable).setOnClickListener(v -> BtUtil.requestDiscoverable(this));
        findViewById(R.id.btn_pick_file).setOnClickListener(v -> pickFiles());
        findViewById(R.id.btn_pick_folder).setOnClickListener(v -> pickFolder());

        ensurePermissions();
        // 启动前台服务（已在运行则只走 onStartCommand，不会重复初始化引擎）
        TransferService.start(this,
                new Intent(this, TransferService.class).setAction(BtConst.ACTION_SYNC));
    }

    @Override
    protected void onResume() {
        super.onResume();
        Bus.register(this);
        replay();
    }

    @Override
    protected void onPause() {
        Bus.unregister(this);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        picker.stop();
        super.onDestroy();
    }

    /* ------------------------------------------------------------------ */
    /* 权限                                                                */
    /* ------------------------------------------------------------------ */

    private void ensurePermissions() {
        List<String> need = new ArrayList<>();
        addIfMissing(need, Manifest.permission.WRITE_EXTERNAL_STORAGE);
        addIfMissing(need, Manifest.permission.READ_EXTERNAL_STORAGE);
        for (String p : BtUtil.btPermissions()) {
            addIfMissing(need, p);
        }
        if (Build.VERSION.SDK_INT >= 33) {
            addIfMissing(need, Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!need.isEmpty()) {
            ActivityCompat.requestPermissions(this, need.toArray(new String[0]), REQ_PERM);
        }
    }

    private void addIfMissing(List<String> out, String p) {
        if (ContextCompat.checkSelfPermission(this, p) != PackageManager.PERMISSION_GRANTED) {
            out.add(p);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (!picker.onRequestPermissionsResult(requestCode, permissions, grantResults)
                && requestCode == REQ_PERM) {
            Bus.log("权限申请完成，蓝牙监听会自动重试");
        }
    }

    /* ------------------------------------------------------------------ */
    /* 菜单 / 按钮                                                         */
    /* ------------------------------------------------------------------ */

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_main, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_settings) {
            startActivity(new Intent(this, SettingsActivity.class));
        } else if (id == R.id.action_clear_log) {
            Bus.clearLogs();
            logView.setText("");
        } else if (id == R.id.action_exit) {
            stopService(new Intent(this, TransferService.class));
            finish();
        } else {
            return super.onOptionsItemSelected(item);
        }
        return true;
    }

    /** 点「连接」：已保存多台设备且未连接时弹选择框；0/1 台走原来的直连逻辑。 */
    private void connect() {
        if (BtEngine.get().isConnected()) {
            Toast.makeText(this, "已连接，请先断开再连接", Toast.LENGTH_SHORT).show();
            return;
        }
        List<DeviceStore.Item> devices = DeviceStore.list(this);
        if (devices.size() >= 2) {
            showDeviceChooser(devices);
            return;
        }
        if (devices.size() == 1) {
            connectTo(devices.get(0).mac);
            return;
        }
        String mac = Prefs.getPeerMac(this);
        if (TextUtils.isEmpty(mac) || !MAC_PATTERN.matcher(mac).matches()) {
            Toast.makeText(this, "请先在设置里填写或扫描选择对端蓝牙地址",
                    Toast.LENGTH_LONG).show();
            return;
        }
        connectTo(mac);
    }

    private void showDeviceChooser(final List<DeviceStore.Item> devices) {
        String current = DeviceStore.norm(Prefs.getPeerMac(this));
        CharSequence[] labels = new CharSequence[devices.size()];
        for (int i = 0; i < devices.size(); i++) {
            DeviceStore.Item it = devices.get(i);
            String title = TextUtils.isEmpty(it.alias)
                    ? (TextUtils.isEmpty(it.name) ? "未知设备" : it.name)
                    : it.alias;
            if (it.mac.equals(current)) {
                title = title + "  " + getString(R.string.choose_current);
            }
            labels[i] = title + "\n" + it.mac;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.choose_device)
                .setItems(labels, (d, w) -> {
                    if (w >= 0 && w < devices.size()) {
                        connectTo(devices.get(w).mac);
                    }
                })
                .setNeutralButton(R.string.choose_scan_new, (d, w) -> picker.show())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 选定目标后同步默认地址（自动连接/自动重连也跟随最后选择），再交给前台服务发起连接。 */
    private void connectTo(String mac) {
        Prefs.setPeerMac(this, mac);
        refreshPeer();
        TransferService.start(this, new Intent(this, TransferService.class)
                .setAction(BtConst.ACTION_CONNECT)
                .putExtra(BtConst.EXTRA_MAC, mac));
    }

    private void pickFiles() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_PICK);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    /** 用 SAF 选一个文件夹，整棵目录树（含子目录、空目录）递归发送。 */
    private void pickFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_PICK_TREE);
        } catch (Exception e) {
            Toast.makeText(this, R.string.pick_folder_failed, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_TREE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                Uri tree = data.getData();
                try {
                    getContentResolver().takePersistableUriPermission(tree,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {
                }
                List<Uri> one = new ArrayList<>();
                one.add(tree);
                enqueueUris(one);
            }
            return;
        }
        if (requestCode == REQ_DISCOVERABLE) {
            Toast.makeText(this,
                    resultCode == RESULT_CANCELED
                            ? "已取消：对端将扫不到本机"
                            : "已开启可被发现（约 5 分钟）",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) {
            return;
        }
        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                uris.add(clip.getItemAt(i).getUri());
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        enqueueUris(uris);
    }

    private void enqueueUris(List<Uri> uris) {
        if (uris.isEmpty()) {
            return;
        }
        ShareStager.Result staged = ShareStager.stage(this, uris);
        if (staged.empty()) {
            Toast.makeText(this, "读取所选内容失败，请确认文件夹可读", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean connected = BtEngine.get().isConnected();
        String target = DeviceStore.autoConnectTarget(this);
        // 先入队（未连接会暂存），再按需自动连接默认/最近设备，连上后自动补发
        TransferService.start(this, ShareStager.buildIntent(this, staged));
        if (!connected && !target.isEmpty()) {
            TransferService.start(this, new Intent(this, TransferService.class)
                    .setAction(BtConst.ACTION_CONNECT)
                    .putExtra(BtConst.EXTRA_MAC, target));
        }
        Toast.makeText(this, "已加入发送队列：" + staged.describe(), Toast.LENGTH_SHORT).show();
    }

    /* ------------------------------------------------------------------ */
    /* Bus 回调（可能来自蓝牙/服务线程，统一切回主线程）                    */
    /* ------------------------------------------------------------------ */

    @Override
    public void onStatus(String s) {
        runOnUiThread(() -> {
            statusView.setText(s);
            boolean connected = BtEngine.get().isConnected();
            btnConnect.setEnabled(!connected);
            btnDisconnect.setEnabled(connected);
            refreshPeer();
        });
    }

    @Override
    public void onLog(String line) {
        runOnUiThread(() -> {
            logView.append(line + "\n");
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    @Override
    public void onProgress(int percent, String label) {
        runOnUiThread(() -> {
            progress.setProgress(percent);
            // label 已由引擎拼好「发送/接收 文件名 百分比 速度」，不再重复追加百分比
            progressLabel.setText(percent <= 0
                    ? getString(R.string.progress_idle) : label);
        });
    }

    private void replay() {
        statusView.setText(Bus.status());
        List<String> logs = Bus.logs();
        logView.setText(logs.isEmpty() ? "" : TextUtils.join("\n", logs) + "\n");
        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        progress.setProgress(Bus.progress());
        progressLabel.setText(Bus.progress() <= 0
                ? getString(R.string.progress_idle) : Bus.progressLabel());
        boolean connected = BtEngine.get().isConnected();
        btnConnect.setEnabled(!connected);
        btnDisconnect.setEnabled(connected);
        refreshPeer();
    }

    private void refreshPeer() {
        String mac = BtEngine.get().isConnected()
                ? BtEngine.get().peerMac() : Prefs.getPeerMac(this);
        if (TextUtils.isEmpty(mac)) {
            peerView.setText("对端：未设置");
            return;
        }
        String label = DeviceStore.label(this, mac, "");
        String alias = DeviceStore.alias(this, mac);
        peerView.setText("对端：" + (TextUtils.isEmpty(alias)
                ? mac : label + "（" + mac + "）"));
    }
}
