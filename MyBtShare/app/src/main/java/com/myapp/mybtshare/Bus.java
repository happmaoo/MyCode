package com.myapp.mybtshare;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/** 进程内事件总线：UI 订阅状态/日志/进度，服务与蓝牙线程发布。 */
public final class Bus {

    public interface Listener {
        void onStatus(String status);

        void onLog(String line);

        void onProgress(int percent, String label);
    }

    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final ArrayList<String> LOGS = new ArrayList<>();
    private static volatile String status = "未连接";
    private static volatile int progress = 0;
    private static volatile String progressLabel = "就绪";

    private Bus() {
    }

    public static void register(Listener l) {
        if (l != null && !LISTENERS.contains(l)) {
            LISTENERS.add(l);
        }
    }

    public static void unregister(Listener l) {
        LISTENERS.remove(l);
    }

    public static void status(String s) {
        status = s;
        for (Listener l : LISTENERS) {
            try {
                l.onStatus(s);
            } catch (Exception ignored) {
            }
        }
    }

    public static void log(String msg) {
        String line = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date())
                + "  " + msg;
        synchronized (LOGS) {
            LOGS.add(line);
            if (LOGS.size() > 400) {
                LOGS.remove(0);
            }
        }
        for (Listener l : LISTENERS) {
            try {
                l.onLog(line);
            } catch (Exception ignored) {
            }
        }
    }

    public static void progress(int p, String label) {
        progress = p;
        progressLabel = label;
        for (Listener l : LISTENERS) {
            try {
                l.onProgress(p, label);
            } catch (Exception ignored) {
            }
        }
    }

    public static String status() {
        return status;
    }

    public static int progress() {
        return progress;
    }

    public static String progressLabel() {
        return progressLabel;
    }

    /** 已积累的日志（供 UI 首次进入时回放）。 */
    public static List<String> logs() {
        synchronized (LOGS) {
            return new ArrayList<>(LOGS);
        }
    }

    public static void clearLogs() {
        synchronized (LOGS) {
            LOGS.clear();
        }
    }
}
