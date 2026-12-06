package com.myapp.mybtshare;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.view.View;
import android.widget.RemoteViews;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 持有蓝牙引擎、保活、通知栏展示状态与最新一行日志。
 *
 * 「前台服务」开关（Prefs.isForegroundService，默认开启）决定通知策略：
 * - 开启：常驻前台服务 + 常驻通知（ongoing），状态 / 日志 / 传输进度都更新它。
 * - 关闭：空闲时没有任何通知，服务是普通后台服务；
 *   一旦开始发送或接收，就临时把服务提升为前台服务（常驻进度通知），保证后台传输不被系统回收；
 *   传输结束后 stopForeground 降级，把常驻通知换成一条可滑动清除（非 ongoing）的结果通知，
 *   不会自动消失，由用户手动移除。
 */
@SuppressLint("MissingPermission")
public class TransferService extends Service {

    private static final int NOTIF_ID = 1001;
    /** 进度回调最多每 300ms 刷一次通知，避免大文件时通知栏被打爆。 */
    private static final long NOTIFY_MIN_INTERVAL_MS = 300L;

    private volatile String latestLine = "";
    private volatile String latestTransfer = "";
    /** 当前文件进度 0~100；progressShown 为 true 时才在通知里画进度条。 */
    private volatile int latestPercent = 0;
    private volatile boolean progressShown = false;
    private volatile long lastNotifyAt = 0L;
    /** 是否正在传输（发或收）。 */
    private volatile boolean transferActive;
    /** 本轮是否真的传过数据：避免连接/断开时的 progress(0) 也弹结果通知。 */
    private volatile boolean hadTransfer;

    private final Bus.Listener busListener = new Bus.Listener() {
        @Override
        public void onStatus(String s) {
            if (s != null && (s.startsWith("正在发送") || s.startsWith("正在接收"))) {
                transferActive = true;
                hadTransfer = true;
            }
            updateNotification(s, subtitle());
        }

        @Override
        public void onLog(String line) {
            latestLine = line;
            updateNotification(Bus.status(), subtitle());
        }

        @Override
        public void onProgress(int percent, String label) {
            // label = 「发送/接收 文件名 百分比 速度」；空闲时传的是 "就绪"
            // 传输刚开始时百分比可能还是 0（大文件头 100ms 内不到 1%），
            // 所以用 label 前缀判断「仍在传输」，不能只看 percent > 0，
            // 否则进度条会被误判成传输结束而提前撤掉。
            String lab = label == null ? "" : label;
            boolean transferLabel = lab.startsWith("发送 ") || lab.startsWith("接收 ");

            if (percent > 0 || transferLabel) {
                boolean first = !transferActive;   // 本轮第一次进度：一定刷新，确保及时临时启用前台服务
                transferActive = true;
                hadTransfer = true;
                latestTransfer = stripDir(lab);    // 去掉「发送/接收」前缀，标题已经说明方向
                latestPercent = Math.max(0, percent);
                progressShown = percent > 0;       // 0% 时先画转圈，等有百分比再换确定进度
                long now = SystemClock.elapsedRealtime();
                if (first || percent == 100 || now - lastNotifyAt >= NOTIFY_MIN_INTERVAL_MS) {
                    lastNotifyAt = now;
                    updateNotification(Bus.status(), latestTransfer);
                }
            } else {
                latestTransfer = "";
                latestPercent = 0;
                progressShown = false;
                transferActive = false;
                if (Prefs.isForegroundService(TransferService.this)) {
                    updateNotification(Bus.status(), latestLine);
                } else if (hadTransfer) {
                    // 关闭前台服务：降级为普通后台服务，常驻通知变成可移出的结果通知
                    finishTransferNotification();
                }
                hadTransfer = false;
            }
        }
    };

    /** 传输中显示文件名 + 进度 + 速度，空闲时回到「最新一行日志」。 */
    private String subtitle() {
        String t = latestTransfer;
        return t == null || t.isEmpty() ? latestLine : t;
    }

    /** 去掉进度文本开头的「发送 」「接收 」，方向看标题就够了。 */
    private static String stripDir(String lab) {
        if (lab.startsWith("发送 ")) return lab.substring(3);
        if (lab.startsWith("接收 ")) return lab.substring(3);
        return lab;
    }

    /**
     * 启动服务。
     *
     * 关键：只有「前台服务」开关开启时才用 startForegroundService()。
     * 开关关闭时必须用普通的 startService()——否则 Android 12+ 会认为调用方
     * 承诺了前台服务，但 onCreate 里 dropToBackground() 又立刻 stopForeground，
     * 系统判定「startForegroundService 后未在 5 秒内 startForeground」，
     * 抛 ForegroundServiceDidNotStartInTimeException 直接杀进程。
     * 这正是「关掉前台服务后，连接/断开几次 APP 退出」的根因。
     *
     * 传输期间临时提升为前台服务不受影响：那时服务已在运行，
     * 直接调用 startForeground() 是合法的，无需 startForegroundService()。
     */
    public static void start(Context c, Intent i) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    && Prefs.isForegroundService(c)) {
                c.startForegroundService(i);
            } else {
                c.startService(i);
            }
        } catch (Exception e) {
            Bus.log("启动服务失败：" + e.getMessage());
        }
    }

    /**
     * 应用「前台服务」开关（设置页切换或 onCreate 时调用）：
     * - 开关开启，或开关关闭但正在传输：保持前台服务（常驻通知）。
     * - 开关关闭且空闲：降级为普通后台服务，撤掉通知。
     * Android 8.0+ 用 startForegroundService 启动的服务必须在 5 秒内 startForeground，
     * 所以降级时先起再立刻 stopForeground(true)，避免系统抛「未按时启动前台服务」异常。
     */
    private void applyForegroundMode() {
        if (Prefs.isForegroundService(this) || transferActive) {
            startForegroundSafe(buildNotification(Bus.status(), subtitle(), true));
            return;
        }
        dropToBackground();
    }

    /** 降级：退出前台状态并撤掉常驻通知（空闲、开关关闭时）。 */
    private void dropToBackground() {
        // 开关关闭时服务是用 startService() 启动的，不承诺前台服务，
        // 因此无需（也不能）为了凑 5 秒规则去 startForeground。
        // 直接退出前台状态即可；对本来就不是前台的服务，这是安全的 no-op。
        // 从「开」切到「关」的场景：服务当前在前台，这里正好完成降级。
        try {
            stopForeground(true);
        } catch (Exception ignored) {
        }
        try {
            NotificationManagerCompat.from(this).cancel(NOTIF_ID);
        } catch (Exception ignored) {
        }
    }

    /**
     * 传输结束（仅「前台服务」关闭时）：关闭前台服务，
     * 把常驻进度通知换成一条可滑动清除的结果通知，且不自动消失。
     */
    private void finishTransferNotification() {
        // stopForeground(true) 移除前台通知并退出前台状态；对非前台服务是安全的 no-op
        try {
            stopForeground(true);
        } catch (Exception ignored) {
        }
        String text = latestLine == null ? "" : latestLine;
        int i = text.indexOf("发送完成：");
        if (i >= 0) {
            text = "发送完毕:" + text.substring(i + "发送完成：".length());
        }
        postNotification(false, getString(R.string.app_name), text);
    }

    /** 前台态更新通知；若 startForeground 意外失败，退化为普通 notify，至少让用户能看到。 */
    private void startForegroundSafe(Notification n) {
        try {
            startForeground(NOTIF_ID, n);
        } catch (Exception e) {
            try {
                NotificationManagerCompat.from(this).notify(NOTIF_ID, n);
            } catch (SecurityException ignored) {
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Bus.register(busListener);
        applyForegroundMode();
        BtEngine.get().init(this);
        BtEngine.get().start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String action = intent.getAction();
            if (BtConst.ACTION_ENQUEUE.equals(action)) {
                handleEnqueue(intent);
            } else if (BtConst.ACTION_CONNECT.equals(action)) {
                String mac = intent.getStringExtra(BtConst.EXTRA_MAC);
                BtEngine.get().connect(mac == null ? Prefs.getPeerMac(this) : mac);
            } else if (BtConst.ACTION_DISCONNECT.equals(action)) {
                BtEngine.get().disconnect();
            } else if (BtConst.ACTION_APPLY_MODE.equals(action)) {
                // 设置页切换「前台服务」开关：不重启服务，立即生效
                applyForegroundMode();
                Bus.log(Prefs.isForegroundService(this)
                        ? "前台服务已开启：常驻通知 + 后台保活"
                        : "前台服务已关闭：收发时临时启用前台服务，完成后降级为可移出通知");
            } else if (BtConst.ACTION_STOP.equals(action)) {
                Bus.log("退出：停止服务");
                stopSelf();
            }
        }
        return START_STICKY;
    }

    private void handleEnqueue(Intent intent) {
        ArrayList<String> paths = intent.getStringArrayListExtra(BtConst.EXTRA_PATHS);
        ArrayList<String> names = intent.getStringArrayListExtra(BtConst.EXTRA_NAMES);
        ArrayList<String> dirs = intent.getStringArrayListExtra(BtConst.EXTRA_DIR_PATHS);
        String label = intent.getStringExtra(BtConst.EXTRA_LABEL);
        List<FileFramer.SharedFile> files = new ArrayList<>();
        // 空目录条目排在最前，保证对端先建目录
        if (dirs != null) {
            for (String d : dirs) {
                files.add(new FileFramer.SharedFile(null, FileFramer.safeRelativeName(d)));
            }
        }
        if (paths != null) {
            for (int i = 0; i < paths.size(); i++) {
                File f = new File(paths.get(i));
                if (!f.isFile()) {
                    Bus.log("待发文件不存在或不是文件，跳过：" + f.getName());
                    continue;
                }
                String raw = names != null && i < names.size() ? names.get(i) : f.getName();
                // 含 "/" 的是文件夹内文件的相对路径，不能再用 safeName 把路径抹掉
                String n = raw != null && raw.contains("/")
                        ? FileFramer.safeRelativeName(raw) : FileFramer.safeName(raw);
                files.add(new FileFramer.SharedFile(f, n));
            }
        }
        BtEngine.get().enqueue(files, label);
    }

    private Notification buildNotification(String title, String text, boolean ongoing) {
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, flags);
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, App.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title == null ? getString(R.string.app_name) : title)
                .setContentText(text == null ? "" : text)
                .setContentIntent(pi)
                .setOngoing(ongoing)
                .setOnlyAlertOnce(true)
                // PRIORITY_LOW 会让系统把通知文字淡化成灰色，改成 DEFAULT 才是正常黑字
                .setPriority(NotificationCompat.PRIORITY_DEFAULT);

        // 传输中的进度条：已知百分比就画确定进度，刚开始还没算出百分比就画转圈
        if (progressShown) {
            b.setProgress(100, latestPercent, false);
        } else if (transferActive) {
            b.setProgress(0, 0, true);
        } else {
            b.setProgress(0, 0, false);
        }

        // 系统模板的副文本固定是 13sp 次要色，改不了字号和颜色；
        // 这里用自定义布局：副文本单独一行、17sp、黑色。
        b.setCustomContentView(buildCustomViews(title, text));
        b.setCustomBigContentView(buildCustomViews(title, text));
        return b.build();
    }

    /** 自绘通知内容：标题 15sp 粗体、副文本 17sp 独占一行，进度条按传输状态显示。 */
    private RemoteViews buildCustomViews(String title, String text) {
        RemoteViews rv = new RemoteViews(getPackageName(), R.layout.notif_custom);
        rv.setTextViewText(R.id.notif_title,
                title == null ? getString(R.string.app_name) : title);
        rv.setTextViewText(R.id.notif_text, text == null ? "" : text);

        if (progressShown) {
            rv.setViewVisibility(R.id.notif_progress, View.VISIBLE);
            rv.setProgressBar(R.id.notif_progress, 100, latestPercent, false);
        } else if (transferActive) {
            rv.setViewVisibility(R.id.notif_progress, View.VISIBLE);
            rv.setProgressBar(R.id.notif_progress, 100, 0, false);
        } else {
            rv.setViewVisibility(R.id.notif_progress, View.GONE);
        }
        return rv;
    }

    /**
     * 状态 / 日志 / 进度回调统一走这里：
     * - 常驻模式，或开关关闭但正在传输：用 startForeground 更新常驻（ongoing）通知；
     *   startForeground 同时完成「临时把服务提升为前台」和「刷新通知」。
     * - 开关关闭且空闲：直接返回，不显示、也不重建任何通知。
     * 传输结束后由 finishTransferNotification() 降级为可移出的结果通知。
     */
    private void updateNotification(String title, String text) {
        if (!Prefs.isForegroundService(this) && !transferActive) {
            return;
        }
        startForegroundSafe(buildNotification(title, text, true));
    }

    private void postNotification(boolean ongoing, String title, String text) {
        try {
            NotificationManagerCompat.from(this).notify(NOTIF_ID,
                    buildNotification(title, text, ongoing));
        } catch (SecurityException ignored) {
            // 通知权限未授予时不影响传输
        }
    }

    @Override
    public void onDestroy() {
        Bus.unregister(busListener);
        BtEngine.get().stop();
        try {
            NotificationManagerCompat.from(this).cancel(NOTIF_ID);
        } catch (Exception ignored) {
        }
        stopForeground(true);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
