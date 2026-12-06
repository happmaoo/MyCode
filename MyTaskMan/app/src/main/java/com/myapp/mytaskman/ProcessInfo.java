package com.myapp.mytaskman;

import android.graphics.drawable.Drawable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 一个进程的信息（同一应用的多个进程可聚合为一行） */
public class ProcessInfo {
    public int pid;
    public int ppid;
    public String processName;      // /proc/<pid>/cmdline 的第一个参数，通常是包名或进程名
    public String packageName;      // 匹配到的应用包名（可能为 null）
    public String appLabel;         // 应用名（可能为 null）
    public Drawable icon;           // 应用图标（可能为 null）
    public long memoryKb;           // 内存占用 KB（聚合后为该应用所有进程之和）
    public boolean system;          // 是否系统进程
    public boolean selected;        // 是否被勾选
    public String fullCmdline;      // 完整命令行（NUL 已替换为空格），用于搜索/详情
    public double cpuPercent;       // CPU 占用百分比（两次采样计算）
    public List<Integer> groupPids;  // 同一应用的所有 PID（含自己），结束时一起结束
    public List<String> groupMembers; // 聚合的所有进程描述："进程名 (PID xxx)"
    public int processCount = 1;     // 聚合的进程数量

    public ProcessInfo(int pid, int ppid, String processName) {
        this.pid = pid;
        this.ppid = ppid;
        this.processName = processName;
        this.groupPids = new ArrayList<>();
        this.groupPids.add(pid);
        this.groupMembers = new ArrayList<>();
        this.groupMembers.add(describe(processName, pid));
    }

    /** 进程描述文本：进程名 (PID xxx) */
    public static String describe(String name, int pid) {
        return (name != null && name.length() > 0 ? name : "pid " + pid) + "  (PID " + pid + ")";
    }

    /** 需要结束的所有 PID（聚合后是一个应用的全部进程） */
    public List<Integer> allPids() {
        return (groupPids != null && !groupPids.isEmpty())
                ? groupPids : Collections.singletonList(pid);
    }

    /** 列表主标题：优先用应用名，否则用进程名 */
    public String displayName() {
        if (appLabel != null && appLabel.length() > 0) return appLabel;
        return processName != null ? processName : ("pid " + pid);
    }

    /** 副标题：包名或进程名 */
    public String subName() {
        if (packageName != null && !packageName.equals(processName)) return packageName;
        return processName != null ? processName : "";
    }
}
