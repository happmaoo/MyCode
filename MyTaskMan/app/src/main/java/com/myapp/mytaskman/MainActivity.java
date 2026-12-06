package com.myapp.mytaskman;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.Drawable;
import android.os.AsyncTask;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import android.text.Editable;
import android.text.TextWatcher;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public class MainActivity extends Activity {

    private ListView listView;
    private ProcessAdapter adapter;
    private TextView countView;
    private View progress;
    private EditText searchBox;
    private View btnRefresh;
    private CheckBox cbShowSystem;
    private TextView btnKillSelected;
    private TextView headName, headCpu, headMem, headPid;
    private boolean isRoot = false;

    private List<ProcessInfo> allProcesses = new ArrayList<>(); // 过滤前的完整列表

    // 排序状态：0=名称 1=CPU 2=内存 3=PID；asc=true 升序
    private int sortKey = 2;
    private boolean sortAsc = false;

    // 双击搜索框清空文本
    private long lastSearchTap = 0;
    private static final long DOUBLE_TAP_MS = 400;

    private static final String PREFS = "settings";
    private static final String KEY_SHOW_SYSTEM = "show_system";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        listView = (ListView) findViewById(R.id.listView);
        countView = (TextView) findViewById(R.id.countView);
        progress = findViewById(R.id.progress);
        searchBox = (EditText) findViewById(R.id.searchBox);
        btnRefresh = findViewById(R.id.btnRefresh);
        btnRefresh.setOnClickListener(v -> loadProcesses());
        cbShowSystem = (CheckBox) findViewById(R.id.cbShowSystem);
        cbShowSystem.setChecked(prefs().getBoolean(KEY_SHOW_SYSTEM, true));
        cbShowSystem.setOnCheckedChangeListener((buttonView, isChecked) -> {
            prefs().edit().putBoolean(KEY_SHOW_SYSTEM, isChecked).apply();
            applyFilter();
        });
        btnKillSelected = (TextView) findViewById(R.id.btnKillSelected);
        btnKillSelected.setOnClickListener(v -> killSelected());
        headName = (TextView) findViewById(R.id.headName);
        headCpu = (TextView) findViewById(R.id.headCpu);
        headMem = (TextView) findViewById(R.id.headMem);
        headPid = (TextView) findViewById(R.id.headPid);

        adapter = new ProcessAdapter(this, new ArrayList<ProcessInfo>());
        listView.setAdapter(adapter);

        // 点击列表项弹出进程详情对话框（复选框区域由 CheckBox 消费，不会触发这里）
        listView.setOnItemClickListener((parent, view, position, id) -> {
            ProcessInfo pi = adapter.getData().get(position);
            showProcessDetail(pi);
        });

        // 列头点击排序
        headName.setOnClickListener(v -> onHeaderClick(0));
        headCpu.setOnClickListener(v -> onHeaderClick(1));
        headMem.setOnClickListener(v -> onHeaderClick(2));
        headPid.setOnClickListener(v -> onHeaderClick(3));

        searchBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { applyFilter(); }
            @Override public void afterTextChanged(Editable s) {}
        });

        // 双击过滤框清空文本（单击仍正常输入/弹键盘）
        searchBox.setOnClickListener(v -> {
            long now = System.currentTimeMillis();
            if (now - lastSearchTap < DOUBLE_TAP_MS) {
                if (searchBox.getText().length() > 0) {
                    searchBox.setText("");
                    Toast.makeText(this, "已清空过滤条件", Toast.LENGTH_SHORT).show();
                }
                lastSearchTap = 0;
            } else {
                lastSearchTap = now;
            }
        });

        // 检测 root
        checkRoot();
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadProcesses();
    }

    private void checkRoot() {
        new AsyncTask<Void, Void, Boolean>() {
            @Override protected Boolean doInBackground(Void... params) {
                return RootShell.isRoot();
            }
            @Override protected void onPostExecute(Boolean r) {
                isRoot = r;
                if (!r) {
                    Toast.makeText(MainActivity.this, "未获取 Root 权限，请先授权 su", Toast.LENGTH_LONG).show();
                }
            }
        }.execute();
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private void loadProcesses() {
        progress.setVisibility(View.VISIBLE);
        new AsyncTask<Void, Void, List<ProcessInfo>>() {
            @Override protected List<ProcessInfo> doInBackground(Void... params) {
                List<ProcessInfo> list = RootShell.listProcesses();
                RootShell.fillCmdlines(list);
                RootShell.fillAppInfo(MainActivity.this, list);
                if (isRoot) RootShell.fillCpuUsage(list);
                // 同一应用的多个进程聚合为一行
                list = RootShell.groupByPackage(list);
                return list;
            }
            @Override protected void onPostExecute(List<ProcessInfo> list) {
                progress.setVisibility(View.GONE);
                if (list == null) {
                    Toast.makeText(MainActivity.this, "读取进程失败：请检查 root 授权", Toast.LENGTH_SHORT).show();
                    return;
                }
                allProcesses = list;
                sortList(allProcesses);
                applyFilter();
                updateHeaderArrows();
            }
        }.execute();
    }

    /** 按"显示系统进程"设置 + 搜索关键词过滤，更新列表 */
    private void applyFilter() {
        boolean showSystem = prefs().getBoolean(KEY_SHOW_SYSTEM, true);
        String kw = searchBox.getText().toString().trim().toLowerCase();
        // 用 "/" 分隔多个关键词，任一命中即可（或关系），如 ssh/frpc
        String[] terms = kw.length() > 0 ? kw.split("/") : new String[0];
        List<ProcessInfo> filtered = new ArrayList<>();
        for (ProcessInfo pi : allProcesses) {
            if (!showSystem && pi.system) continue;
            if (terms.length > 0) {
                String hay = (pi.displayName() + " " + pi.subName() + " " + pi.pid
                        + " " + (pi.processName != null ? pi.processName : "")
                        + " " + (pi.fullCmdline != null ? pi.fullCmdline : ""))
                        .toLowerCase();
                boolean matched = false;
                for (String t : terms) {
                    t = t.trim();
                    if (t.length() > 0 && hay.contains(t)) { matched = true; break; }
                }
                if (!matched) continue;
            }
            filtered.add(pi);
        }
        adapter.setData(filtered);
        countView.setText("显示 " + filtered.size() + " / " + allProcesses.size() + " 个进程"
                + (showSystem ? "" : "（已隐藏系统进程）"));
    }

    /** 按当前列头排序 */
    private void sortList(List<ProcessInfo> list) {
        Comparator<ProcessInfo> c;
        switch (sortKey) {
            case 0: // 名称
                c = (a, b) -> a.displayName().compareTo(b.displayName());
                break;
            case 1: // CPU
                c = (a, b) -> Double.compare(a.cpuPercent, b.cpuPercent);
                break;
            case 2: // 内存
                c = (a, b) -> Long.compare(a.memoryKb, b.memoryKb);
                break;
            case 3: // PID
                c = (a, b) -> Integer.compare(a.pid, b.pid);
                break;
            default:
                c = (a, b) -> Long.compare(b.memoryKb, a.memoryKb);
                break;
        }
        final Comparator<ProcessInfo> base = c;
        // 默认降序（名称/PID 默认升序更自然），sortAsc 决定方向
        Collections.sort(list, (a, b) -> sortAsc ? base.compare(a, b) : base.compare(b, a));
    }

    /** 点击列头：同列切换升降序，不同列切换列并设默认方向 */
    private void onHeaderClick(int key) {
        if (key == sortKey) {
            sortAsc = !sortAsc;
        } else {
            sortKey = key;
            // 名称、PID 默认升序；CPU、内存默认降序
            sortAsc = (key == 0 || key == 3);
        }
        sortList(allProcesses);
        applyFilter();
        updateHeaderArrows();
    }

    /** 更新列头箭头指示当前排序列与方向 */
    private void updateHeaderArrows() {
        TextView[] heads = {headName, headCpu, headMem, headPid};
        String[] labels = {"名称", "CPU", "内存", "PID"};
        for (int i = 0; i < heads.length; i++) {
            String arrow = (i == sortKey) ? (sortAsc ? " ▲" : " ▼") : "";
            heads[i].setText(labels[i] + arrow);
            heads[i].setTextColor(i == sortKey ? 0xFF1A237E : 0xFF3F51B5);
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_main, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_refresh) {
            loadProcesses();
            return true;
        } else if (id == R.id.action_select_all) {
            for (ProcessInfo pi : adapter.getData()) pi.selected = true;
            adapter.notifyDataSetChanged();
            return true;
        } else if (id == R.id.action_deselect_all) {
            for (ProcessInfo pi : adapter.getData()) pi.selected = false;
            adapter.notifyDataSetChanged();
            return true;
        } else if (id == R.id.action_kill) {
            killSelected();
            return true;
        } else if (id == R.id.action_settings) {
            startActivity(new Intent(this, SettingsActivity.class));
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    /** 点击列表项：先弹出带基础信息的对话框，再异步补充 /proc 底层详情 */
    private void showProcessDetail(final ProcessInfo pi) {
        View v = LayoutInflater.from(this).inflate(R.layout.dialog_process_detail, null);
        ImageView iconView = (ImageView) v.findViewById(R.id.d_icon);
        TextView nameView = (TextView) v.findViewById(R.id.d_name);
        TextView typeView = (TextView) v.findViewById(R.id.d_type);
        final TextView infoView = (TextView) v.findViewById(R.id.d_info);

        Drawable icon = pi.icon;
        if (icon != null) {
            iconView.setImageDrawable(icon);
        } else {
            iconView.setImageResource(R.drawable.ic_app_default);
        }
        nameView.setText(pi.displayName());
        typeView.setText((pi.system ? "系统进程" : "应用进程")
                + (pi.packageName != null && pi.packageName.length() > 0 ? "  ·  " + pi.packageName : ""));

        // 先显示基础信息
        infoView.setText(buildBaseInfo(pi));

        AlertDialog dlg = new AlertDialog.Builder(this)
                .setView(v)
                .setPositiveButton("结束进程", (d, w) -> killSingle(pi))
                .setNegativeButton("关闭", null)
                .create();
        dlg.show();

        // 异步补充 /proc 详情（读取需要 root，避免卡 UI）
        new AsyncTask<Integer, Void, String>() {
            @Override protected String doInBackground(Integer... params) {
                if (!isRoot) return null;
                String status = RootShell.getProcStatus(params[0]);
                String cmdline = RootShell.getProcCmdline(params[0]);
                return buildProcInfo(status, cmdline);
            }
            @Override protected void onPostExecute(String extra) {
                if (extra != null && extra.length() > 0) {
                    infoView.setText(buildBaseInfo(pi) + "\n" + extra);
                }
            }
        }.execute(pi.pid);
    }

    /** 基础信息（来自已加载的进程列表） */
    private String buildBaseInfo(ProcessInfo pi) {
        String mem = pi.memoryKb >= 1024
                ? (pi.memoryKb / 1024) + "." + ((pi.memoryKb % 1024) * 10 / 1024) + " MB (" + pi.memoryKb + " KB)"
                : pi.memoryKb + " KB";
        StringBuilder sb = new StringBuilder();
        sb.append("进程 PID：").append(pi.pid).append("\n");
        sb.append("父进程 PPID：").append(pi.ppid).append("\n");
        sb.append("进程名：").append(pi.processName != null ? pi.processName : "-").append("\n");
        if (pi.packageName != null && pi.packageName.length() > 0) {
            sb.append("应用包名：").append(pi.packageName).append("\n");
        }
        if (pi.appLabel != null && pi.appLabel.length() > 0) {
            sb.append("应用名称：").append(pi.appLabel).append("\n");
        }
        sb.append("内存占用：").append(mem).append("\n");
        sb.append("进程类型：").append(pi.system ? "系统进程" : "应用进程");
        // 聚合应用：列出包含的所有进程（主进程 + 各子进程）
        if (pi.groupMembers != null && pi.groupMembers.size() > 1) {
            sb.append("\n──── 包含的进程（").append(pi.groupMembers.size()).append("）────\n");
            for (String m : pi.groupMembers) sb.append("· ").append(m).append("\n");
        }
        return sb.toString();
    }

    /** 从 /proc/<pid>/status 与 cmdline 提取底层信息 */
    private String buildProcInfo(String status, String cmdline) {
        StringBuilder sb = new StringBuilder();
        sb.append("\n──── /proc 底层信息 ────\n");
        if (status == null || status.length() == 0) {
            sb.append("（读取失败：进程可能已退出或无 root 权限）");
            return sb.toString();
        }
        String[] wanted = {"Name", "State", "Pid", "PPid", "Uid", "Gid", "Threads", "VmRSS", "VmSize", "VmData", "VmSwap", "voluntary_ctxt_switches", "nonvoluntary_ctxt_switches"};
        String[] lines = status.split("\n");
        for (String key : wanted) {
            String prefix = key + ":";
            for (String line : lines) {
                if (line.startsWith(prefix)) {
                    String val = line.substring(prefix.length()).trim();
                    sb.append(key).append("：").append(val).append("\n");
                    break;
                }
            }
        }
        if (cmdline != null && cmdline.length() > 0) {
            // cmdline 以 NUL 分隔，替换为空格
            String cmd = cmdline.replace((char) 0, ' ').trim();
            if (cmd.length() > 0) {
                sb.append("Cmdline：").append(cmd).append("\n");
            }
        }
        return sb.toString();
    }

    /** 把 PID 列表拼成 ", 1, 2, 3" 形式，最多显示 8 个 */
    private static String joinPids(java.util.List<Integer> pids) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pids.size() && i < 8; i++) {
            if (i > 0) sb.append(", ");
            sb.append(pids.get(i));
        }
        if (pids.size() > 8) sb.append("…");
        return sb.toString();
    }

    /** 关键进程保护：自己、init、zygote、system_server、systemui 不允许结束 */
    private boolean isProtected(ProcessInfo pi) {
        if (pi.pid == android.os.Process.myPid() || pi.pid == 1) return true;
        if ("zygote".equals(pi.processName) || "system_server".equals(pi.processName)) return true;
        if (pi.processName != null && pi.processName.contains("com.android.systemui")) return true;
        return false;
    }

    /** 从详情对话框单进程结束 */
    private void killSingle(final ProcessInfo pi) {
        if (!isRoot) {
            Toast.makeText(this, "未获取 Root 权限", Toast.LENGTH_SHORT).show();
            return;
        }
        if (isProtected(pi)) {
            Toast.makeText(this, "关键系统进程受保护，无法结束", Toast.LENGTH_SHORT).show();
            return;
        }
        final java.util.List<Integer> pids = pi.allPids();
        String scope = pids.size() > 1
                ? "（共 " + pids.size() + " 个进程：PID " + joinPids(pids) + "）"
                : "（PID " + pi.pid + "）";
        new AlertDialog.Builder(this)
                .setTitle("结束进程")
                .setMessage("确定结束 " + pi.displayName() + scope + "？")
                .setPositiveButton("确定", (d, w) -> {
                    final ProgressDialog pd = ProgressDialog.show(this, "正在结束",
                            "正在结束 " + pi.displayName() + "…", true, false);
                    final java.util.List<Integer> one = new ArrayList<>(pids);
                    new AsyncTask<Void, Void, Integer>() {
                        @Override protected Integer doInBackground(Void... params) {
                            return RootShell.killAll(one);
                        }
                        @Override protected void onPostExecute(Integer n) {
                            pd.dismiss();
                            Toast.makeText(MainActivity.this, "已发送结束信号给 " + pi.displayName()
                                    + "（" + one.size() + " 个进程）", Toast.LENGTH_SHORT).show();
                            loadProcesses();
                        }
                    }.execute();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void killSelected() {
        if (!isRoot) {
            Toast.makeText(this, "未获取 Root 权限", Toast.LENGTH_SHORT).show();
            return;
        }
        final List<Integer> pids = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        for (ProcessInfo pi : adapter.getData()) {
            if (!pi.selected) continue;
            if (isProtected(pi)) continue;
            // 一个应用行代表多个进程，全部结束
            for (int pid : pi.allPids()) if (!pids.contains(pid)) pids.add(pid);
            names.add(pi.displayName() + (pi.processCount > 1 ? "（" + pi.processCount + " 进程）" : ""));
        }
        if (pids.isEmpty()) {
            Toast.makeText(this, "请先勾选要结束的进程", Toast.LENGTH_SHORT).show();
            return;
        }
        String msg = "确定结束以下 " + pids.size() + " 个进程？\n";
        for (int i = 0; i < names.size() && i < 8; i++) msg += "· " + names.get(i) + "\n";
        if (names.size() > 8) msg += "…等";

        new AlertDialog.Builder(this)
                .setTitle("结束进程")
                .setMessage(msg)
                .setPositiveButton("确定", (d, w) -> doKill(pids))
                .setNegativeButton("取消", null)
                .show();
    }

    private void doKill(final List<Integer> pids) {
        final ProgressDialog pd = ProgressDialog.show(this, "正在结束", "正在结束 " + pids.size() + " 个进程…", true, false);
        new AsyncTask<Void, Void, Integer>() {
            @Override protected Integer doInBackground(Void... params) {
                return RootShell.killAll(pids);
            }
            @Override protected void onPostExecute(Integer n) {
                pd.dismiss();
                Toast.makeText(MainActivity.this, "已发送结束信号给 " + pids.size() + " 个进程", Toast.LENGTH_SHORT).show();
                loadProcesses();
            }
        }.execute();
    }
}
