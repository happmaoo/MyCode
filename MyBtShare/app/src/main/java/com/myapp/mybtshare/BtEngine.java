package com.myapp.mybtshare;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.text.TextUtils;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 进程单例：同一个 APP 既是服务端也是客户端。
 *
 * - 常驻监听 listenUsingInsecureRfcommWithServiceRecord（免配对）
 * - 主动连接 createInsecureRfcommSocketToServiceRecord（免配对）
 * - 一条活跃 socket 全双工：单线程接收循环 + 串行化的发送线程，两端可同时互发
 * - 未连接时分享的文件进 pending 队列，连上后自动补发
 */
@SuppressLint("MissingPermission")
public final class BtEngine {

    private static final BtEngine INSTANCE = new BtEngine();

    public static BtEngine get() {
        return INSTANCE;
    }

    private Context app;
    private BluetoothAdapter adapter;
    private volatile boolean running;
    private volatile Session current;
    private volatile BluetoothServerSocket serverSocket;
    private volatile String lastMac = "";
    private volatile Thread connectThread;
    private PowerManager.WakeLock wakeLock;

    /** 同一方向的写必须串行，否则多批文件的字节会交错。 */
    private final Object sendLock = new Object();
    private final List<FileFramer.SharedFile> pending = new ArrayList<>();
    /** 已取走、正在发送或排队等 sendLock 的批次数；用于判断「所有文件都发完了」才断开。 */
    private final AtomicInteger sendTasks = new AtomicInteger(0);

    private final FileFramer.Callback sendCb = new FileFramer.Callback() {
        @Override
        public void onFileStart(String name, long size, int index, int total, boolean sending) {
            Bus.log("开始发送 [" + index + "/" + total + "] " + name
                    + "（" + BtUtil.size(size) + "）");
        }

        @Override
        public void onProgress(int p, String name, long transferred, long speedBps) {
            // 文件夹内文件带相对路径，进度文本只取文件名，避免通知栏被长路径挤满
            Bus.progress(p, "发送 " + FileFramer.leaf(name) + "  " + p + "%  "
                    + BtUtil.speed(speedBps));
        }

        @Override
        public void onReceived(File f) {
        }

        @Override
        public void onDirectory(String relPath) {
        }
    };

    private final FileFramer.Callback recvCb = new FileFramer.Callback() {
        @Override
        public void onFileStart(String name, long size, int index, int total, boolean sending) {
            Bus.log("开始接收 [" + index + "/" + total + "] " + name
                    + "（" + BtUtil.size(size) + "）");
        }

        @Override
        public void onProgress(int p, String name, long transferred, long speedBps) {
            Bus.progress(p, "接收 " + FileFramer.leaf(name) + "  " + p + "%  "
                    + BtUtil.speed(speedBps));
        }

        @Override
        public void onReceived(File f) {
            Bus.log("已接收 " + f.getName() + "（" + BtUtil.size(f.length())
                    + "）→ " + f.getParent());
        }

        @Override
        public void onDirectory(String relPath) {
            Bus.log("已创建目录 " + relPath);
        }
    };

    private BtEngine() {
    }

    public void init(Context c) {
        app = c.getApplicationContext();
        try {
            adapter = BluetoothAdapter.getDefaultAdapter();
        } catch (Exception e) {
            adapter = null;
        }
    }

    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        Bus.status("正在监听，等待连接");
        Bus.log("服务已启动，蓝牙=" + (adapter != null && adapter.isEnabled() ? "开" : "关/不可用"));
        Thread t = new Thread(this::acceptLoop, "bt-accept");
        t.setDaemon(true);
        t.start();
        if (Prefs.isAutoConnect(app)) {
            String mac = DeviceStore.autoConnectTarget(app);
            if (!mac.isEmpty()) {
                connect(mac);
            }
        }
    }

    public void stop() {
        running = false;
        closeQuietly(serverSocket);
        serverSocket = null;
        Session s = current;
        if (s != null) {
            s.close();
        }
        releaseWakeLock();
        Bus.status("服务已停止");
        Bus.log("服务已停止");
    }

    public boolean isConnected() {
        return current != null;
    }

    public String peerMac() {
        return lastMac;
    }

    /* ------------------------------------------------------------------ */
    /* 监听（服务端角色）                                                   */
    /* ------------------------------------------------------------------ */

    private void acceptLoop() {
        while (running) {
            BluetoothServerSocket ss = null;
            try {
                if (adapter == null || !adapter.isEnabled()) {
                    Bus.status("蓝牙未开启，等待中");
                    sleep(3000);
                    continue;
                }
                ss = adapter.listenUsingInsecureRfcommWithServiceRecord(
                        BtConst.SERVICE_NAME, BtConst.SPP_UUID);
                serverSocket = ss;
                Bus.status("正在监听，等待连接");
                BluetoothSocket socket = ss.accept();
                closeQuietly(ss);
                ss = null;
                serverSocket = null;
                if (!running) {
                    closeQuietly(socket);
                    break;
                }
                offerSocket(socket);
            } catch (SecurityException e) {
                Bus.log("监听失败（权限）：" + e.getMessage());
                sleep(2000);
            } catch (Exception e) {
                if (running) {
                    Bus.log("监听异常：" + e.getMessage());
                    sleep(800);
                }
            } finally {
                closeQuietly(ss);
                serverSocket = null;
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* 主动连接（客户端角色）                                               */
    /* ------------------------------------------------------------------ */

    public void connect(String mac) {
        if (mac == null || mac.isEmpty()) {
            Bus.log("未填写对端蓝牙地址，请到设置里填写或扫描选择");
            return;
        }
        if (adapter == null || !adapter.isEnabled()) {
            Bus.log("蓝牙未开启，无法连接");
            return;
        }
        synchronized (this) {
            if (current != null) {
                Bus.log("已连接，请先断开再连接");
                return;
            }
            if (connectThread != null && connectThread.isAlive()) {
                return;
            }
        }
        lastMac = mac;
        connectThread = new Thread(() -> doConnect(mac), "bt-connect");
        connectThread.setDaemon(true);
        connectThread.start();
    }

    private void doConnect(String mac) {
        Bus.status("正在连接 " + mac);
        Bus.log("连接 " + mac + "（insecure 免配对）");
        try {
            adapter.cancelDiscovery();
        } catch (Exception ignored) {
        }
        BluetoothSocket socket = null;
        try {
            BluetoothDevice d = adapter.getRemoteDevice(mac);
            socket = createSocket(d);
            connectWithTimeout(socket);
            if (!running) {
                closeQuietly(socket);
                return;
            }
            offerSocket(socket);
            socket = null; // 已交给 Session 管理
        } catch (Exception e) {
            Bus.log("连接失败：" + e.getMessage());
            Bus.status("连接失败");
        } finally {
            if (socket != null) {
                closeQuietly(socket);
            }
        }
    }

    private BluetoothSocket createSocket(BluetoothDevice d) throws Exception {
        try {
            // 主路径：与服务端 listenUsingInsecureRfcomm... 成对，免配对
            return d.createInsecureRfcommSocketToServiceRecord(BtConst.SPP_UUID);
        } catch (Exception e) {
            Bus.log("标准 insecure socket 不可用，尝试反射 fallback");
        }
        try {
            Method m = d.getClass().getMethod("createInsecureRfcommSocket", int.class);
            Object r = m.invoke(d, 1);
            if (r instanceof BluetoothSocket) {
                return (BluetoothSocket) r;
            }
        } catch (Exception ignored) {
        }
        Method m = d.getClass().getMethod("createRfcommSocket", int.class);
        Object r = m.invoke(d, 1);
        if (r instanceof BluetoothSocket) {
            return (BluetoothSocket) r;
        }
        throw new IOException("无法创建 RFCOMM socket");
    }

    private void connectWithTimeout(final BluetoothSocket s) throws IOException {
        final AtomicBoolean done = new AtomicBoolean(false);
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(BtConst.CONNECT_TIMEOUT_MS);
                if (!done.get()) {
                    try {
                        s.close(); // 强制让阻塞的 connect() 抛异常
                    } catch (IOException ignored) {
                    }
                }
            } catch (InterruptedException ignored) {
            }
        }, "bt-connect-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
        try {
            s.connect();
        } finally {
            done.set(true);
        }
    }

    public void disconnect() {
        Session s = current;
        if (s != null) {
            s.close();
            Bus.log("已手动断开");
        } else {
            Bus.log("当前未连接");
        }
        Bus.status("未连接（监听中）");
    }

    /* ------------------------------------------------------------------ */
    /* 会话                                                                */
    /* ------------------------------------------------------------------ */

    private synchronized void offerSocket(BluetoothSocket socket) {
        if (!running || current != null) {
            Bus.log("已有连接，忽略新连接");
            closeQuietly(socket);
            return;
        }
        try {
            Session s = new Session(socket);
            current = s;
            String mac = devMac(socket);
            if (mac != null && !mac.isEmpty()) {
                lastMac = mac;
            }
            Thread t = new Thread(s::receiveLoop, "bt-recv");
            t.setDaemon(true);
            t.start();
            onConnected(s);
        } catch (IOException e) {
            Bus.log("建立会话失败：" + e.getMessage());
            closeQuietly(socket);
        }
    }

    private void onConnected(Session s) {
        String peerName = devName(s.socket);
        // 连接成功（含作为服务端被连接）后自动记录对方地址；已存在则只更新时间/设备名，不动别名
        if (lastMac != null && !lastMac.isEmpty()) {
            DeviceStore.touch(app, lastMac, peerName);
        }
        String label = DeviceStore.label(app, lastMac, peerName);
        acquireWakeLock();
        Bus.status("已连接 " + label);
        Bus.log("已连接 " + label + "（" + lastMac + "），已保存到设备列表");
        Bus.progress(0, "就绪");
        flushPending();
    }

    private void endSession(Session s) {
        synchronized (this) {
            if (current == s) {
                current = null;
            }
        }
        s.close();
        releaseWakeLock();
        Bus.progress(0, "就绪");
        Bus.status("未连接（监听中）");
        Bus.log("连接已断开");
    }

    private final class Session {
        final BluetoothSocket socket;
        final DataInputStream in;
        final DataOutputStream out;

        Session(BluetoothSocket s) throws IOException {
            socket = s;
            in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
        }

        void receiveLoop() {
            try {
                File dir = FileFramer.receiveDir(app);
                Bus.log("接收目录：" + dir.getAbsolutePath());
                while (running && current == this) {
                    int r = FileFramer.readBatch(in, dir, recvCb);
                    if (r == FileFramer.READ_CLOSE) {
                        // 对端发完并主动结束：正常退出循环，不写「连接中断」错误日志
                        break;
                    }
                    if (r == FileFramer.READ_DONE) {
                        // 只在整个任务（可能跨多批）收完后复位进度，
                        // 否则文件夹分批时会把通知栏提前切成结果通知
                        Bus.progress(0, "就绪");
                    }
                }
            } catch (IOException e) {
                if (running) {
                    Bus.log("连接中断：" + e.getMessage());
                }
            } catch (Exception e) {
                if (running) {
                    Bus.log("接收异常：" + e);
                }
            } finally {
                endSession(this);
            }
        }

        void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* 发送：未连接先排队，连上自动补发                                     */
    /* ------------------------------------------------------------------ */

    public void enqueue(List<FileFramer.SharedFile> files, String label) {
        if (files == null || files.isEmpty()) {
            return;
        }
        synchronized (pending) {
            pending.addAll(files);
        }
        String desc = TextUtils.isEmpty(label) ? "" : "（" + label + "）";
        Bus.log("收到待发文件 " + fileCount(files) + " 个" + desc + "：" + fileNames(files));
        flushPending();
    }

    private void flushPending() {
        List<FileFramer.SharedFile> all;
        synchronized (pending) {
            if (pending.isEmpty()) {
                return;
            }
            all = new ArrayList<>(pending);
            pending.clear();
        }
        Session s = current;
        if (s == null) {
            synchronized (pending) {
                pending.addAll(0, all);
            }
            Bus.log("未连接，已排队 " + fileCount(all) + " 个文件，连上后自动发送："
                    + fileNames(all));
            return;
        }
        // 文件夹可能远超单批上限：按 MAX_FILES_PER_BATCH 切分成多批连续帧发送，
        // 空目录条目排在最前（保证对端先建目录），全部批次共用一次完成提示与断开判断。
        List<List<FileFramer.SharedFile>> batches = new ArrayList<>();
        for (int i = 0; i < all.size(); i += BtConst.MAX_FILES_PER_BATCH) {
            batches.add(new ArrayList<>(all.subList(i,
                    Math.min(all.size(), i + BtConst.MAX_FILES_PER_BATCH))));
        }
        sendNow(s, batches, all);
    }

    private void sendNow(final Session s, final List<List<FileFramer.SharedFile>> batches,
                         final List<FileFramer.SharedFile> all) {
        final int totalFiles = fileCount(all);
        final int dirCount = all.size() - totalFiles;
        // 纯文件单批继续用旧帧（与旧版本完全互通）；涉及相对路径/目录，或需要分批时都用新帧，
        // 因为只有新帧头才带 totalAll / indexOffset / lastBatch，接收端才能正确处理多批
        final boolean withPath = hasPath(all) || batches.size() > 1;
        sendTasks.incrementAndGet();
        Thread t = new Thread(() -> {
            synchronized (sendLock) {
                try {
                    Bus.status("正在发送 " + totalFiles + " 个文件"
                            + (dirCount > 0 ? " / " + dirCount + " 个目录" : ""));
                    int offset = 0;
                    for (int bi = 0; bi < batches.size(); bi++) {
                        List<FileFramer.SharedFile> batch = batches.get(bi);
                        FileFramer.writeBatch(s.out, batch, sendCb, withPath,
                                offset, totalFiles, bi == batches.size() - 1);
                        offset += fileCount(batch);
                    }
                    String summary = sentSummary(all);
                    // 日志与通知栏：文件名（或文件夹名）+ 大小
                    Bus.log("发送完成：" + summary);
                    // 弹 Toast：发送完毕:xxxx文件名 (文件大小)
                    toastOnMain("发送完毕:" + summary);
                    cleanupStaged(all);
                    // 默认「发送完毕后保持连接」未勾选：所有批次发完就主动断开
                    maybeDisconnectAfterSend(s);
                } catch (IOException e) {
                    Bus.log("发送失败：" + fileNames(all) + " → " + e.getMessage());
                } finally {
                    Bus.progress(0, "就绪");
                    Bus.status(current != null
                            ? "已连接 " + devName(s.socket) : "未连接（监听中）");
                    sendTasks.decrementAndGet();
                }
            }
        }, "bt-send");
        t.setDaemon(true);
        t.start();
    }

    /** 是否涉及相对路径或目录条目（决定用新帧还是旧帧）。 */
    private static boolean hasPath(List<FileFramer.SharedFile> files) {
        for (FileFramer.SharedFile sf : files) {
            if (sf.isDirectory() || (sf.name != null && sf.name.contains("/"))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 「发送完毕后保持连接」未勾选（默认）时：所有批次发完后主动断开连接。
     *
     * 先在 sendLock 内写一个 CLOSE_MARKER 结束帧，让对端 readBatch() 正常结束接收循环
     * （不会报「连接中断」错误日志），延迟一小会儿让结束帧送达后再关闭 socket。
     * 全程静默、不写日志：通知栏空闲时显示的是最新一行日志，若在这里写断开提示，
     * 会覆盖「发送完成：文件名 (大小)」，导致发送完毕的结果通知显示不出文件名。
     * 调用点在 sendNow() 内，已持有 sendLock，不会与别的批次交错。
     */
    private void maybeDisconnectAfterSend(final Session s) {
        if (Prefs.isKeepConnectedAfterSend(app)) {
            return;   // 用户勾选了保持连接，行为不变
        }
        if (sendTasks.get() != 1) {
            return;   // 还有别的批次在排队发送，等最后一批再断
        }
        synchronized (pending) {
            if (!pending.isEmpty()) {
                return;
            }
        }
        try {
            FileFramer.writeClose(s.out);
        } catch (IOException e) {
            Bus.log("结束标记写入失败：" + e.getMessage());
        }
        Thread t = new Thread(() -> {
            sleep(BtConst.SEND_CLOSE_DELAY_MS);
            if (current != s) {
                return;             // 连接已结束，无需再关
            }
            if (sendTasks.get() != 0) {
                return;             // 期间又有新文件在发，取消断开，交给那一批处理
            }
            synchronized (pending) {
                if (!pending.isEmpty()) {
                    return;
                }
            }
            s.close();              // 触发 endSession，状态转为「未连接（监听中）」
        }, "bt-close-after-send");
        t.setDaemon(true);
        t.start();
    }

    /** 发送成功后清掉分享时的私有缓存副本，不动用户原始文件；顺带清掉镜像空目录。 */
    private void cleanupStaged(List<FileFramer.SharedFile> files) {
        File dir = new File(app.getCacheDir(), "shared");
        String prefix = dir.getAbsolutePath() + File.separator;
        for (FileFramer.SharedFile sf : files) {
            try {
                if (!sf.isDirectory() && sf.file.getAbsolutePath().startsWith(prefix)) {
                    sf.file.delete();
                }
            } catch (Exception ignored) {
            }
        }
        pruneEmptyDirs(dir);
    }

    /** 递归删除缓存镜像目录里遗留的空子目录（保留 shared 根本身）。 */
    private static void pruneEmptyDirs(File dir) {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File f : children) {
            if (!f.isDirectory()) {
                continue;
            }
            pruneEmptyDirs(f);
            String[] left = f.list();
            if (left == null || left.length == 0) {
                f.delete();
            }
        }
    }

    /** 非目录条目数（真正的待发文件数）。 */
    private static int fileCount(List<FileFramer.SharedFile> files) {
        int n = 0;
        if (files != null) {
            for (FileFramer.SharedFile sf : files) {
                if (!sf.isDirectory()) {
                    n++;
                }
            }
        }
        return n;
    }

    /** 日志里的文件名摘要：最多列 3 个，多的用「等 N 个」收尾，避免长日志刷屏。 */
    private static String fileNames(List<FileFramer.SharedFile> files) {
        if (files == null || files.isEmpty()) {
            return "";
        }
        List<String> names = new ArrayList<>();
        for (FileFramer.SharedFile sf : files) {
            if (!sf.isDirectory()) {
                names.add(sf.name);
            }
        }
        if (names.isEmpty()) {
            return "（无文件，仅目录）";
        }
        StringBuilder sb = new StringBuilder();
        int show = Math.min(names.size(), 3);
        for (int i = 0; i < show; i++) {
            if (i > 0) {
                sb.append("、");
            }
            sb.append(names.get(i));
        }
        if (names.size() > show) {
            sb.append(" 等 ").append(names.size()).append(" 个");
        }
        return sb.toString();
    }

    /** 一批文件的总字节数（目录条目不计入）。 */
    private static long totalSize(List<FileFramer.SharedFile> files) {
        long total = 0;
        if (files != null) {
            for (FileFramer.SharedFile sf : files) {
                if (!sf.isDirectory()) {
                    total += sf.size;
                }
            }
        }
        return total;
    }

    /** 全部文件共享同一顶层文件夹时返回它，用于把完成提示收成「照片/ (12 个文件, 共 5.2 MB)」。 */
    private static String commonFolder(List<FileFramer.SharedFile> files) {
        String root = null;
        boolean any = false;
        if (files != null) {
            for (FileFramer.SharedFile sf : files) {
                if (sf.isDirectory() || sf.name == null) {
                    continue;
                }
                int i = sf.name.indexOf('/');
                if (i <= 0) {
                    return null;          // 混了根目录的散文件，按普通摘要显示
                }
                String seg = sf.name.substring(0, i);
                if (root == null) {
                    root = seg;
                } else if (!root.equals(seg)) {
                    return null;          // 多个不同顶层文件夹
                }
                any = true;
            }
        }
        return any ? root : null;
    }

    /** 完成提示文本：文件名（或文件夹）摘要 + 文件大小。 */
    private static String sentSummary(List<FileFramer.SharedFile> files) {
        int n = fileCount(files);
        String size = BtUtil.size(totalSize(files));
        if (n == 0) {
            return "文件夹（无文件）";
        }
        String root = commonFolder(files);
        if (root != null) {
            return root + "/ (" + n + " 个文件, 共 " + size + ")";
        }
        return fileNames(files) + " (" + (n > 1 ? "共 " : "") + size + ")";
    }

    /** 蓝牙线程里安全弹 Toast：切主线程 + Application Context，APP 在后台也可见。 */
    private void toastOnMain(String msg) {
        final Context c = app;
        if (c == null || msg == null) {
            return;
        }
        try {
            new Handler(Looper.getMainLooper()).post(() ->
                    Toast.makeText(c, msg, Toast.LENGTH_LONG).show());
        } catch (Exception ignored) {
        }
    }

    /* ------------------------------------------------------------------ */
    /* 保活 / 工具                                                         */
    /* ------------------------------------------------------------------ */

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
            if (pm == null) {
                return;
            }
            synchronized (this) {
                if (wakeLock == null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                            "MyBtShare:Transfer");
                    wakeLock.setReferenceCounted(false);
                }
                if (!wakeLock.isHeld()) {
                    wakeLock.acquire();
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void releaseWakeLock() {
        synchronized (this) {
            try {
                if (wakeLock != null && wakeLock.isHeld()) {
                    wakeLock.release();
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static String devName(BluetoothSocket s) {
        try {
            String n = s.getRemoteDevice().getName();
            return n == null || n.isEmpty() ? "对端设备" : n;
        } catch (Exception e) {
            return "对端设备";
        }
    }

    private static String devMac(BluetoothSocket s) {
        try {
            return s.getRemoteDevice().getAddress();
        } catch (Exception e) {
            return "";
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private static void closeQuietly(BluetoothSocket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void closeQuietly(BluetoothServerSocket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }
}
