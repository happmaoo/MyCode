package com.myapp.mytaskman;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;

import com.topjohnwu.superuser.Shell;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 通过 libsu 的全局共享 root shell 读取进程、杀进程。
 * libsu 复用同一个 shell 会话，避免每条命令都 fork 一个 su 进程，
 * 并统一处理超时、I/O 与并发问题。
 */
public final class RootShell {

    private RootShell() {}

    /** 检测是否能拿到 root */
    public static boolean isRoot() {
        String out = run("id");
        return out != null && out.contains("uid=0");
    }

    /** 通过 libsu 的共享 root shell 执行命令，返回 stdout（每行以 \n 结尾） */
    public static String run(String command) {
        try {
            Shell.Result result = Shell.cmd(command).exec();
            List<String> out = result.getOut();
            if (out == null) return "";
            StringBuilder sb = new StringBuilder();
            for (String line : out) sb.append(line).append('\n');
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 枚举进程。
     * 用一条 ps 命令拿到 PID/user/RSS/comm（毫秒级），
     * 再只对 App 进程（包名样式）用 cat /proc/<pid>/cmdline 补充完整名字。
     */
    public static List<ProcessInfo> listProcesses() {
        List<ProcessInfo> result = new ArrayList<>();
        // ps -A 输出: USER  PID  PPID  ...  RSS  ...  comm
        // 用 -o 指定列: USER PID PPID RSS COMM (不同 toybox/ps 支持 -o)
        String out = run("ps -A -o USER,PID,PPID,RSS,COMM 2>/dev/null || ps -A 2>/dev/null");
        if (out == null) return result;
        String[] lines = out.split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (i == 0 && (line.contains("USER") && line.contains("PID"))) continue; // 表头
            String[] f = line.trim().split("\\s+");
            if (f.length < 4) continue;
            // 兼容两种格式：带表头的 USER PID PPID RSS COMM，或默认 ps 列
            String user;
            int pid, ppid = 0;
            long rss = 0;
            String name;
            try {
                if (f.length >= 5 && isNumber(f[1]) && isNumber(f[2]) && isNumber(f[3])) {
                    user = f[0];
                    pid = Integer.parseInt(f[1]);
                    ppid = Integer.parseInt(f[2]);
                    rss = Long.parseLong(f[3]);
                    name = f[4];
                } else if (f.length >= 4 && isNumber(f[0]) && isNumber(f[1])) {
                    // 默认 ps: USER PID PPID ...(无表头时首列可能是PID)
                    pid = Integer.parseInt(f[0]);
                    ppid = Integer.parseInt(f[1]);
                    name = f[f.length - 1];
                    user = "";
                } else {
                    continue;
                }
            } catch (Exception e) { continue; }

            if (name.length() == 0) continue;
            ProcessInfo pi = new ProcessInfo(pid, ppid, name);
            pi.memoryKb = rss;
            pi.system = isSystemUser(user, pid);
            result.add(pi);
        }
        return result;
    }

    /** 取字符串第一个以 NUL 或空格结尾的 token（避免正则里写 \u0000 的编译问题） */
    private static String firstToken(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == 0 || c == ' ' || c == '\t' || c == '\r') break;
            sb.append(c);
        }
        return sb.toString();
    }

    private static boolean isNumber(String s) {
        if (s == null || s.length() == 0) return false;
        for (int i = 0; i < s.length(); i++) if (!Character.isDigit(s.charAt(i))) return false;
        return true;
    }

    /** 判断系统进程：user 是 root/system/... 或 uid 是数字且很小 */
    private static boolean isSystemUser(String user, int pid) {
        if (user == null) return true;
        String u = user.toLowerCase();
        if (u.equals("root") || u.equals("system") || u.equals("radio")
                || u.equals("shell") || u.equals("media") || u.equals("wifi")
                || u.equals("bluetooth") || u.equals("graphics") || u.equals("netd")) {
            return true;
        }
        // u0_aXXX 这类是普通 App；纯数字 uid < 10000 是系统
        try {
            int uid = Integer.parseInt(user);
            return uid < 10000;
        } catch (Exception e) {
            return false; // u0_aXXX 等非数字用户名视为 App
        }
    }

    /** 补充 App 进程的完整 cmdline（包名），批量 cat，Java 端按 NUL 分割 */
    public static void fillCmdlines(List<ProcessInfo> processes) {
        // app_process64 这些进程的 cmdline 里才是真正的包名
        StringBuilder script = new StringBuilder();
        int count = 0;
        for (ProcessInfo pi : processes) {
            String n = pi.processName;
            if (n != null && n.startsWith("app_process") && count < 500) {
                // @pid 作标记；cat 输出原始 cmdline（含 NUL），echo 补换行
                script.append("echo @").append(pi.pid)
                        .append("; cat /proc/").append(pi.pid)
                        .append("/cmdline 2>/dev/null; echo; ");
                count++;
            }
        }
        if (count == 0) return;
        String out = run(script.toString());
        if (out == null) return;
        Map<Integer, ProcessInfo> byPid = new HashMap<>();
        for (ProcessInfo pi : processes) byPid.put(pi.pid, pi);
        String curPid = null;
        for (String line : out.split("\n")) {
            if (line.startsWith("@")) {
                try { curPid = line.substring(1).trim(); } catch (Exception e) { curPid = null; }
            } else if (curPid != null) {
                // cmdline 以 NUL(0x00) 分隔参数。保存完整命令行（NUL→空格）供搜索/详情使用，
                // 例如 "app_process /system/bin BLEGattd --name Cannon" 搜索 blegatt 要能命中。
                String full = line.replace((char) 0, ' ').replaceAll("\\s+", " ").trim();
                String first = firstToken(line);
                if (first.length() > 0 || full.length() > 0) {
                    try {
                        ProcessInfo pi = byPid.get(Integer.parseInt(curPid));
                        if (pi != null) {
                            pi.fullCmdline = full;
                            // 仅当第一段看起来是包名（含点）或第二段不是 /system/bin 时才覆盖 processName，
                            // 保留 app_process 这类名字，避免把 native 进程名改成参数。
                            if (first.length() > 0 && first.indexOf('.') > 0) {
                                pi.processName = first;
                            }
                        }
                    } catch (Exception ignore) {}
                }
                curPid = null;
            }
        }
    }

    /**
     * 按应用包名聚合：同一 APP 的主进程和 :xxx 子进程合并为一行。
     * 保留主进程（processName == packageName）作为显示代表，
     * 累加内存/CPU、合并命令行、收集所有 PID 供一并结束。
     */
    public static List<ProcessInfo> groupByPackage(List<ProcessInfo> processes) {
        Map<String, ProcessInfo> primary = new HashMap<>();   // 包名 -> 主进程行
        Map<String, List<ProcessInfo>> children = new HashMap<>(); // 包名 -> 其余进程
        List<ProcessInfo> result = new ArrayList<>();

        for (ProcessInfo pi : processes) {
            String pkg = pi.packageName;
            if (pkg == null || pkg.length() == 0 || pi.processName == null) {
                // 没有包名的（native/系统进程）保持独立行
                result.add(pi);
                continue;
            }
            // 主进程：进程名恰好等于包名；否则取第一个遇到的
            boolean isPrimary = pkg.equals(pi.processName);
            ProcessInfo cur = primary.get(pkg);
            if (cur == null) {
                primary.put(pkg, pi);
                result.add(pi);
            } else if (isPrimary && !pkg.equals(cur.processName)) {
                // 后来遇到了真正的主进程，替换显示代表
                int idx = result.indexOf(cur);
                if (idx >= 0) result.set(idx, pi);
                // 原来的代表降级为子进程
                children.computeIfAbsent(pkg, k -> new ArrayList<>()).add(cur);
                primary.put(pkg, pi);
            } else {
                children.computeIfAbsent(pkg, k -> new ArrayList<>()).add(pi);
            }
        }

        // 把每个包名的子进程合并进主进程行
        for (Map.Entry<String, List<ProcessInfo>> e : children.entrySet()) {
            ProcessInfo main = primary.get(e.getKey());
            if (main == null) continue;
            for (ProcessInfo c : e.getValue()) {
                main.memoryKb += c.memoryKb;
                main.cpuPercent += c.cpuPercent;
                main.processCount += c.processCount;
                for (int pid : c.allPids()) if (!main.groupPids.contains(pid)) main.groupPids.add(pid);
                // 收集子进程名+PID，供详情对话框显示全部子进程
                String desc = ProcessInfo.describe(c.processName, c.pid);
                if (!main.groupMembers.contains(desc)) main.groupMembers.add(desc);
                // 合并命令行，便于搜索子进程的 cmdline
                if (c.fullCmdline != null && c.fullCmdline.length() > 0) {
                    main.fullCmdline = (main.fullCmdline == null ? "" : main.fullCmdline + " ")
                            + c.fullCmdline;
                }
            }
        }
        return result;
    }

    /** 建立 包名 -> (应用名, 图标) 的映射。只要进程名像包名就尝试匹配，不限 system 标记 */
    public static void fillAppInfo(Context ctx, List<ProcessInfo> processes) {
        PackageManager pm = ctx.getPackageManager();
        List<PackageInfo> installed = pm.getInstalledPackages(0);
        for (ProcessInfo pi : processes) {
            String n = pi.processName;
            if (n == null || n.startsWith("/") || n.startsWith("[") || n.indexOf('.') < 0) continue;
            // 去掉 :xxx 后缀得到主包名
            String base = n.contains(":") ? n.substring(0, n.indexOf(':')) : n;
            for (PackageInfo pkg : installed) {
                if (!base.equals(pkg.packageName)) continue;
                try {
                    ApplicationInfo ai = pkg.applicationInfo;
                    pi.packageName = pkg.packageName;
                    pi.appLabel = ai != null ? pm.getApplicationLabel(ai).toString() : pkg.packageName;
                    pi.icon = ai != null ? pm.getApplicationIcon(ai) : null;
                    break;
                } catch (Throwable ignore) {}
            }
        }
    }

    /**
     * 计算每个进程的 CPU 占用百分比：两次读取 /proc/<pid>/stat 的 utime+stime，
     * 间隔约 0.6s，差值 / 总时长 / CPU 核数 = 百分比。
     * 用一次 su 调用完成两次采样，输出到 Map<pid, 百分比>。
     */
    public static void fillCpuUsage(List<ProcessInfo> processes) {
        final long INTERVAL_MS = 600;
        // 采样脚本：输出 pid:tick 两轮，中间 sleep。tick = utime+stime（单位 jiffy）
        String sample =
                "for d in /proc/[0-9]*; do p=${d##*/}; read -r s < $d/stat 2>/dev/null || continue; "
                + "s=${s##*) }; set -- $s; echo \"$p $(( ${12} + ${13} ))\"; done";
        String script = "echo ===A===; " + sample + "; sleep 0.6; echo ===B===; " + sample;
        String out = run(script);
        if (out == null) return;

        Map<Integer, Long> first = new HashMap<>();
        Map<Integer, Long> second = new HashMap<>();
        boolean phaseB = false;
        for (String line : out.split("\n")) {
            line = line.trim();
            if (line.equals("===A===")) { phaseB = false; continue; }
            if (line.equals("===B===")) { phaseB = true; continue; }
            String[] f = line.split("\\s+");
            if (f.length != 2 || !isNumber(f[0]) || !isNumber(f[1])) continue;
            try {
                int pid = Integer.parseInt(f[0]);
                long tick = Long.parseLong(f[1]);
                if (phaseB) second.put(pid, tick); else first.put(pid, tick);
            } catch (Exception ignore) {}
        }

        // 系统 HZ（jiffy/秒），Android 通常是 100
        long hz = 100;
        int cpus = Runtime.getRuntime().availableProcessors();
        if (cpus < 1) cpus = 1;
        double seconds = INTERVAL_MS / 1000.0;
        for (ProcessInfo pi : processes) {
            Long a = first.get(pi.pid);
            Long b = second.get(pi.pid);
            if (a == null || b == null) { pi.cpuPercent = 0; continue; }
            long delta = b - a;
            if (delta < 0) delta = 0;
            // delta tick / (hz * seconds) = 单核占比；除以核数得到总占用百分比
            double pct = (delta / (hz * seconds) / cpus) * 100.0;
            if (pct > 100) pct = 100;
            pi.cpuPercent = pct;
        }
    }

    /**
     * 读取某个进程 /proc/<pid>/status 的原始文本（含 Name/State/Uid/Threads/VmRSS 等）。
     * 整份读取，交给 Java 端筛选需要的字段，避免依赖 grep -E 等 shell 差异。
     */
    public static String getProcStatus(int pid) {
        return run("cat /proc/" + pid + "/status 2>/dev/null");
    }

    /** 读取某个进程完整 cmdline（NUL 分隔，Java 端自行替换） */
    public static String getProcCmdline(int pid) {
        return run("cat /proc/" + pid + "/cmdline 2>/dev/null");
    }

    /** 杀进程 */
    public static boolean kill(int pid) {
        String out = run("kill -9 " + pid + " 2>&1; echo RC=$?");
        return out != null && out.contains("RC=0");
    }

    /** 批量杀进程 */
    public static int killAll(List<Integer> pids) {
        if (pids == null || pids.isEmpty()) return 0;
        StringBuilder sb = new StringBuilder();
        for (int pid : pids) sb.append("kill -9 ").append(pid).append(" 2>/dev/null; ");
        sb.append("echo DONE");
        String out = run(sb.toString());
        return out != null && out.contains("DONE") ? pids.size() : 0;
    }
}
