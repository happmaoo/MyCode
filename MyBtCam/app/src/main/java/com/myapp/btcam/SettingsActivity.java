package com.myapp.btcam;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.android.material.switchmaterial.SwitchMaterial;
import com.myapp.btcams.SppService;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 合并版统一设置页。
 *
 * 顶部「当前角色」切换客户端 / 服务端；下面两个容器按角色二选一显示：
 *   - 客户端设置 = 原 com.myapp.btcamc.SettingsActivity（扫描免配对设备、连接参数…）
 *   - 服务端设置 = 原 com.myapp.btcams.SettingsActivity（可被发现、摄像头、方向…）
 * 两端设置各存各的 SharedPreferences，切回某角色时原设置仍在。
 */
@SuppressLint("MissingPermission") // 蓝牙/定位权限在运行时申请后使用
public class SettingsActivity extends AppCompatActivity {

    /** 码率档位，顺序与 R.array.bitrate_entries 一致。 */
    private static final int[] BITRATES = {1000000, 500000, 300000, 200000, 100000};

    private static final Pattern MAC_PATTERN =
            Pattern.compile("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$");

    private static final int REQ_BT_PERM = 1001;
    private static final int REQ_DISCOVERABLE = 2001;
    /** 可被发现时长（秒）：5 分钟足够客户端完成一次扫描拿到 MAC。 */
    private static final int DISCOVERABLE_SECONDS = 300;

    /* 角色 */
    private View sectionClient;
    private View sectionServer;
    private TextView roleDesc;

    /* 客户端设置 */
    private EditText macInput;
    private SwitchMaterial autoConnect;

    /* 设备扫描相关（客户端设置用） */
    private BluetoothAdapter btAdapter;
    private final List<BluetoothDevice> foundDevices = new ArrayList<>();
    private final List<String> deviceLabels = new ArrayList<>();
    private final Set<String> seenMacs = new HashSet<>();
    private ArrayAdapter<String> deviceAdapter;
    private BroadcastReceiver discoveryReceiver;
    private boolean receiverRegistered;
    private AlertDialog deviceDialog;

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

        sectionClient = findViewById(R.id.section_client);
        sectionServer = findViewById(R.id.section_server);
        roleDesc = findViewById(R.id.tv_role_desc);

        initRoleSwitch();
        initClientSettings();
        initServerSettings();
        refreshRoleUi();
    }

    /* ------------------------------------------------------------------ */
    /* 角色切换                                                            */
    /* ------------------------------------------------------------------ */

    private void initRoleSwitch() {
        RadioGroup roleGroup = findViewById(R.id.rg_role);
        // 先 check 再注册 listener，避免初始化时误触发「角色变化」
        roleGroup.check(RolePrefs.isServer(this)
                ? R.id.rb_role_server : R.id.rb_role_client);
        roleGroup.setOnCheckedChangeListener((group, checkedId) -> {
            String newRole = checkedId == R.id.rb_role_server
                    ? RolePrefs.ROLE_SERVER : RolePrefs.ROLE_CLIENT;
            if (!newRole.equals(RolePrefs.getRole(this))) {
                onRoleChanged(newRole);
            } else {
                refreshRoleUi();
            }
        });
    }

    private void onRoleChanged(String newRole) {
        RolePrefs.setRole(this, newRole);
        // 角色变了：停掉旧角色可能残留的 SPP 监听服务，避免切到客户端后还在占摄像头/占端口。
        // 客户端连接会话则在主界面 recreate() 的 onDestroy 里 stop()。
        try {
            stopService(new Intent(this, SppService.class));
        } catch (Exception ignored) {
        }
        refreshRoleUi();
        boolean server = RolePrefs.isServer(this);
        Toast.makeText(this, "已切换为「" + getString(server
                        ? R.string.role_server : R.string.role_client)
                        + "」，返回主界面即按新角色加载",
                Toast.LENGTH_LONG).show();
    }

    /** 按当前角色显示/隐藏对应的设置项分组。 */
    private void refreshRoleUi() {
        boolean server = RolePrefs.isServer(this);
        sectionClient.setVisibility(server ? View.GONE : View.VISIBLE);
        sectionServer.setVisibility(server ? View.VISIBLE : View.GONE);
        roleDesc.setText(getString(server
                ? R.string.role_server_hint : R.string.role_client_hint)
                + "；" + getString(R.string.role_desc));
    }

    /* ------------------------------------------------------------------ */
    /* 客户端设置项（原 MyBtCamC 设置页）                                   */
    /* ------------------------------------------------------------------ */

    private void initClientSettings() {
        macInput = findViewById(R.id.et_mac);
        autoConnect = findViewById(R.id.sw_auto_connect);
        RadioGroup resGroup = findViewById(R.id.rg_resolution);
        Spinner bitrateSpinner = findViewById(R.id.sp_bitrate);

        macInput.setText(com.myapp.btcamc.Prefs.getServerMac(this));
        CheckBox autoBitrate = findViewById(R.id.cb_auto_bitrate);
        autoBitrate.setChecked(com.myapp.btcamc.Prefs.isAutoBitrate(this));
        autoBitrate.setOnCheckedChangeListener((buttonView, isChecked) ->
                com.myapp.btcamc.Prefs.setAutoBitrate(this, isChecked));

        CheckBox autoReconnect = findViewById(R.id.cb_auto_reconnect);
        autoReconnect.setChecked(com.myapp.btcamc.Prefs.isAutoReconnect(this));
        autoReconnect.setOnCheckedChangeListener((buttonView, isChecked) ->
                com.myapp.btcamc.Prefs.setAutoReconnect(this, isChecked));

        autoConnect.setChecked(com.myapp.btcamc.Prefs.isAutoConnect(this));
        autoConnect.setOnCheckedChangeListener((buttonView, isChecked) ->
                com.myapp.btcamc.Prefs.setAutoConnect(this, isChecked));

        resGroup.check(com.myapp.btcamc.Prefs.getWidth(this) == 320
                ? R.id.rb_res_320 : R.id.rb_res_640);
        resGroup.setOnCheckedChangeListener((group, checkedId) -> {
            int w = checkedId == R.id.rb_res_320 ? 320 : 640;
            int h = checkedId == R.id.rb_res_320 ? 240 : 480;
            com.myapp.btcamc.Prefs.setResolution(this, w, h);
        });

        ArrayAdapter<CharSequence> bitrateAdapter = ArrayAdapter.createFromResource(
                this, R.array.bitrate_entries, android.R.layout.simple_spinner_item);
        bitrateAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        bitrateSpinner.setAdapter(bitrateAdapter);

        int bitrate = com.myapp.btcamc.Prefs.getBitrate(this);
        int index = 0;
        for (int i = 0; i < BITRATES.length; i++) {
            if (BITRATES[i] == bitrate) {
                index = i;
                break;
            }
        }
        bitrateSpinner.setSelection(index);
        bitrateSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                com.myapp.btcamc.Prefs.setBitrate(SettingsActivity.this, BITRATES[position]);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        // 免配对：扫描附近设备（只显示未配对的扫描结果）
        findViewById(R.id.btn_pick_device).setOnClickListener(v -> showDevices());
        findViewById(R.id.btn_save).setOnClickListener(v -> save());
    }

    /* ------------------------------------------------------------------ */
    /* 服务端设置项（原 MyBtCamS 设置页）                                   */
    /* ------------------------------------------------------------------ */

    private void initServerSettings() {
        SwitchMaterial autoStart = findViewById(R.id.sw_auto_start);
        SwitchMaterial openUi = findViewById(R.id.sw_open_ui);
        RadioGroup cameraGroup = findViewById(R.id.rg_camera);
        RadioGroup rotationGroup = findViewById(R.id.rg_rotation);

        autoStart.setChecked(com.myapp.btcams.Prefs.isAutoStart(this));
        autoStart.setOnCheckedChangeListener((buttonView, isChecked) ->
                com.myapp.btcams.Prefs.get(this).edit()
                        .putBoolean(com.myapp.btcams.Prefs.KEY_AUTO_START, isChecked).apply());

        openUi.setChecked(com.myapp.btcams.Prefs.isOpenUiOnConnect(this));
        openUi.setOnCheckedChangeListener((buttonView, isChecked) ->
                com.myapp.btcams.Prefs.get(this).edit()
                        .putBoolean(com.myapp.btcams.Prefs.KEY_OPEN_UI, isChecked).apply());

        int camera = com.myapp.btcams.Prefs.getDefaultCamera(this);
        if (camera == 1) {
            cameraGroup.check(R.id.rb_camera_back);
        } else if (camera == 2) {
            cameraGroup.check(R.id.rb_camera_front);
        } else {
            cameraGroup.check(R.id.rb_camera_auto);
        }
        cameraGroup.setOnCheckedChangeListener((group, checkedId) -> {
            int value = 0;
            if (checkedId == R.id.rb_camera_back) {
                value = 1;
            } else if (checkedId == R.id.rb_camera_front) {
                value = 2;
            }
            com.myapp.btcams.Prefs.setDefaultCamera(this, value);
        });

        int rotation = com.myapp.btcams.Prefs.getRotation(this);
        int rotationId = R.id.rb_rot_auto;
        if (rotation == 0) {
            rotationId = R.id.rb_rot_0;
        } else if (rotation == 90) {
            rotationId = R.id.rb_rot_90;
        } else if (rotation == 180) {
            rotationId = R.id.rb_rot_180;
        } else if (rotation == 270) {
            rotationId = R.id.rb_rot_270;
        }
        rotationGroup.check(rotationId);
        rotationGroup.setOnCheckedChangeListener((group, checkedId) -> {
            int value = -1;
            if (checkedId == R.id.rb_rot_0) {
                value = 0;
            } else if (checkedId == R.id.rb_rot_90) {
                value = 90;
            } else if (checkedId == R.id.rb_rot_180) {
                value = 180;
            } else if (checkedId == R.id.rb_rot_270) {
                value = 270;
            }
            com.myapp.btcams.Prefs.setRotation(this, value);
        });

        View discoverable = findViewById(R.id.btn_discoverable);
        discoverable.setOnClickListener(v -> requestDiscoverable());

        View battery = findViewById(R.id.btn_battery);
        battery.setOnClickListener(v -> openBatterySettings());

        View bluetooth = findViewById(R.id.btn_bluetooth);
        bluetooth.setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
    }

    private void openBatterySettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            }
        }
    }

    /**
     * 让本机进入「可被发现」状态。经典蓝牙扫描只能发现处于该状态的设备。
     */
    private void requestDiscoverable() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            Toast.makeText(this, "本机不支持蓝牙", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!adapter.isEnabled()) {
            Toast.makeText(this, "请先打开蓝牙", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
        intent.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, DISCOVERABLE_SECONDS);
        try {
            startActivityForResult(intent, REQ_DISCOVERABLE);
        } catch (Exception e) {
            // 个别 ROM 不弹系统对话框，退回系统蓝牙设置让用户手动开
            startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_DISCOVERABLE) {
            Toast.makeText(this,
                    resultCode == RESULT_CANCELED
                            ? "已取消：客户端将扫不到本机，可改为手填蓝牙地址"
                            : "已开启可被发现（约 5 分钟），现在到客户端点「扫描附近设备」",
                    Toast.LENGTH_LONG).show();
        }
    }

    /* ------------------------------------------------------------------ */
    /* 选择服务端：只显示扫描发现的未配对设备（客户端设置用）                   */
    /* ------------------------------------------------------------------ */

    private void showDevices() {
        btAdapter = BluetoothAdapter.getDefaultAdapter();
        if (btAdapter == null) {
            Toast.makeText(this, "本机不支持蓝牙", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!btAdapter.isEnabled()) {
            Toast.makeText(this, "请先打开蓝牙", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!hasScanPermissions()) {
            ActivityCompat.requestPermissions(this, requiredPermissions(), REQ_BT_PERM);
            return;
        }
        // Android 6~11 经典蓝牙扫描依赖定位开关，没开就一个设备都扫不到
        if (!isLocationServiceOn()) {
            new AlertDialog.Builder(this)
                    .setTitle("需要打开定位服务")
                    .setMessage("经典蓝牙扫描依赖系统定位开关。请在系统设置里打开「位置信息」后再扫描；"
                            + "或直接在上方的输入框手填服务端蓝牙地址（免配对直连，不依赖扫描）。")
                    .setPositiveButton("去开启", (d, w) ->
                            startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)))
                    .setNegativeButton("仍然扫描", (d, w) -> startDiscoveryDialog())
                    .show();
            return;
        }
        startDiscoveryDialog();
    }

    /** Android 12+ 用近场蓝牙权限；Android 6~11 扫描需要定位权限。 */
    private String[] requiredPermissions() {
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

    private boolean hasScanPermissions() {
        for (String p : requiredPermissions()) {
            if (ContextCompat.checkSelfPermission(this, p) != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return true;
    }

    /** 6~11 必须开定位开关；12+ 已声明 neverForLocation，不拦截，失败时由诊断信息显示真实状态。 */
    private boolean isLocationServiceOn() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return true;
        }
        return isLocationServiceOnRaw();
    }

    /** 真实定位开关状态，用于诊断输出。 */
    private boolean isLocationServiceOnRaw() {
        LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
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

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_BT_PERM) {
            return;
        }
        boolean granted = grantResults.length > 0;
        if (granted) {
            for (int r : grantResults) {
                if (r != PackageManager.PERMISSION_GRANTED) {
                    granted = false;
                    break;
                }
            }
        }
        if (granted) {
            showDevices();
        } else {
            Toast.makeText(this,
                    "未授予扫描权限，可直接在上方手动填写服务端蓝牙地址（免配对直连）",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void startDiscoveryDialog() {
        stopDiscovery(); // 清理上一轮扫描/广播，避免重复注册
        foundDevices.clear();
        deviceLabels.clear();
        seenMacs.clear();

        deviceAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_list_item_1, deviceLabels);

        // 广播必须在 startDiscovery() 之前注册，否则会漏掉最先发现的设备
        discoveryReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent.getAction();
                if (BluetoothDevice.ACTION_FOUND.equals(action)) {
                    BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    if (d != null) {
                        addDevice(d);
                    }
                } else if (BluetoothAdapter.ACTION_DISCOVERY_STARTED.equals(action)) {
                    setDialogTitle("正在扫描附近设备…");
                } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(action)) {
                    if (foundDevices.isEmpty()) {
                        setDialogTitle("未发现设备");
                        Toast.makeText(SettingsActivity.this,
                                "没扫到设备：请先在服务端 APP「设置 → 允许被扫描发现」点一下，"
                                        + "让服务端进入可被发现状态，再回来点「重新扫描」；"
                                        + "也可直接手填服务端蓝牙地址",
                                Toast.LENGTH_LONG).show();
                    } else {
                        setDialogTitle("选择服务端（找到 " + foundDevices.size() + " 台）");
                    }
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(BluetoothDevice.ACTION_FOUND);
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED);
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        registerReceiver(discoveryReceiver, filter);
        receiverRegistered = true;

        deviceDialog = new AlertDialog.Builder(this)
                .setTitle("正在扫描附近设备…")
                .setAdapter(deviceAdapter, (dialog, which) -> {
                    if (which >= 0 && which < foundDevices.size()) {
                        String mac = foundDevices.get(which).getAddress();
                        if (mac != null) {
                            mac = mac.toUpperCase(Locale.US);
                            macInput.setText(mac);
                            com.myapp.btcamc.Prefs.setServerMac(this, mac);
                            Toast.makeText(this, "已选择 " + mac, Toast.LENGTH_SHORT).show();
                        }
                    }
                    stopDiscovery();
                })
                .setNeutralButton("重新扫描", (dialog, which) -> startDiscoveryDialog())
                .setNegativeButton("取消", (dialog, which) -> stopDiscovery())
                .setOnCancelListener(dialog -> stopDiscovery())
                .show();

        // cancelDiscovery() 是异步的，部分 ROM 上紧接着 startDiscovery() 会直接返回 false，
        // 因此先 cancel、稍等片刻再启动。
        try {
            if (btAdapter.isDiscovering()) {
                btAdapter.cancelDiscovery();
                new Handler(Looper.getMainLooper()).postDelayed(this::doStartDiscovery, 400);
            } else {
                doStartDiscovery();
            }
        } catch (SecurityException e) {
            onScanStartFailed("权限被拒绝：" + e.getMessage());
        }
    }

    private void doStartDiscovery() {
        if (!receiverRegistered || btAdapter == null) {
            return; // 用户已取消或退出页面，不再启动扫描
        }
        try {
            if (!btAdapter.startDiscovery()) {
                onScanStartFailed("startDiscovery() 返回 false（系统拒绝启动扫描）");
            }
        } catch (SecurityException e) {
            onScanStartFailed("权限被拒绝：" + e.getMessage());
        }
    }

    private void setDialogTitle(String title) {
        if (deviceDialog != null && deviceDialog.isShowing()) {
            deviceDialog.setTitle(title);
        }
    }

    /** 扫描没起来：把设备列表对话框换成带诊断信息的对话框，一次看清原因。 */
    private void onScanStartFailed(String reason) {
        setDialogTitle("扫描启动失败");
        String diag = buildDiagnosis(reason);
        AlertDialog list = deviceDialog;
        stopDiscovery(); // 注销广播、清引用，防止延迟任务再次启动
        if (list != null && list.isShowing()) {
            list.dismiss();
        }
        new AlertDialog.Builder(this)
                .setTitle("扫描启动失败")
                .setMessage(diag)
                .setPositiveButton("重试扫描", (d, w) -> startDiscoveryDialog())
                .setNeutralButton("去应用权限设置", (d, w) -> startActivity(
                        new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName()))))
                .setNegativeButton("关闭", null)
                .show();
    }

    /** 收集权限/开关/适配器状态，失败时一次性展示，避免反复猜。 */
    private String buildDiagnosis(String reason) {
        String scanPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                ? permName(Manifest.permission.BLUETOOTH_SCAN) : "旧系统不适用";
        String connPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                ? permName(Manifest.permission.BLUETOOTH_CONNECT) : "旧系统不适用";

        StringBuilder sb = new StringBuilder();
        sb.append(reason).append("\n\n诊断：\n")
                .append("Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        if (btAdapter != null) {
            try {
                sb.append("蓝牙状态=").append(btAdapter.getState()).append("（12=开）")
                        .append("，扫描模式=").append(btAdapter.getScanMode()).append('\n');
            } catch (SecurityException e) {
                sb.append("蓝牙状态=读取失败（无权限）\n");
            }
        }
        sb.append("定位开关=").append(isLocationServiceOnRaw() ? "开" : "关").append('\n')
                .append("权限：SCAN=").append(scanPerm)
                .append(" CONNECT=").append(connPerm)
                .append(" 定位=").append(permName(Manifest.permission.ACCESS_FINE_LOCATION))
                .append("\n\n常见原因：\n")
                .append("· Android 12+ 需「附近的设备」权限；\n")
                .append("· Android 6~11 需定位权限且必须打开定位开关；\n")
                .append("· 部分 ROM 需给 App 关闭省电/后台限制。\n\n")
                .append("也可直接手填服务端蓝牙地址，免配对直连不依赖扫描。");
        return sb.toString();
    }

    private String permName(String p) {
        return ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
                ? "已授予" : "未授予";
    }

    private void addDevice(BluetoothDevice d) {
        // 只收扫描发现的未配对设备：部分 ROM 会把已配对设备也从 ACTION_FOUND 报出来
        if (d.getBondState() == BluetoothDevice.BOND_BONDED) {
            return;
        }
        String mac = d.getAddress();
        if (mac == null || !seenMacs.add(mac)) {
            return;
        }
        foundDevices.add(d);
        String name = d.getName();
        deviceLabels.add((TextUtils.isEmpty(name) ? "未知设备" : name) + "\n" + mac);
        if (deviceAdapter != null) {
            deviceAdapter.notifyDataSetChanged();
        }
    }

    private void stopDiscovery() {
        if (btAdapter != null) {
            try {
                if (btAdapter.isDiscovering()) {
                    btAdapter.cancelDiscovery();
                }
            } catch (SecurityException ignored) {
            }
        }
        if (receiverRegistered && discoveryReceiver != null) {
            try {
                unregisterReceiver(discoveryReceiver);
            } catch (IllegalArgumentException ignored) {
            }
            receiverRegistered = false;
        }
        discoveryReceiver = null;
        deviceDialog = null;
    }

    @Override
    protected void onDestroy() {
        stopDiscovery();
        super.onDestroy();
    }

    /* ------------------------------------------------------------------ */

    private void save() {
        String mac = macInput.getText().toString().trim().toUpperCase(Locale.US);
        if (mac.isEmpty()) {
            com.myapp.btcamc.Prefs.setServerMac(this, "");
            Toast.makeText(this, "已清空服务端地址", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        if (!MAC_PATTERN.matcher(mac).matches()) {
            Toast.makeText(this, "地址格式应为 AA:BB:CC:DD:EE:FF", Toast.LENGTH_LONG).show();
            return;
        }
        com.myapp.btcamc.Prefs.setServerMac(this, mac);
        Toast.makeText(this, "已保存（免配对直连）", Toast.LENGTH_SHORT).show();
        finish();
    }
}
