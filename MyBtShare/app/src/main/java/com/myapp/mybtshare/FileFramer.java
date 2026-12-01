package com.myapp.mybtshare;

import android.content.Context;
import android.os.Environment;
import android.os.SystemClock;
import android.text.TextUtils;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 文件帧协议。一条 socket 上可以连续收发多批（文件夹超过 MAX_FILES_PER_BATCH 时自动分批）：
 *
 * <pre>
 * 旧帧（纯文件，向后兼容旧版本）magic = "MBTS"：
 *   int  count                  本批文件数；或 CLOSE_MARKER = -1（发完、准备断开）
 *   每个文件： UTF name / long size / byte[size] data
 *
 * 新帧（文件夹，name 可带相对路径）magic = "MBTT"：
 *   int  count                  本批条目数
 *   int  totalAll               本任务文件总数（日志里显示 [i/totalAll]）
 *   int  indexOffset            本批之前已发送的文件数，保证跨批序号连续
 *   byte flags                  FLAG_LAST_BATCH 表示本任务最后一批
 *   每个条目： UTF relPath / long size / byte[size] data
 *             size = DIR_MARKER 时表示「创建空目录」，后面不跟数据
 * </pre>
 *
 * 接收端同时识别两种 magic：旧帧按纯文件名落到接收根目录，新帧按相对路径自动建子目录。
 * 路径统一经 safeRelativeName() 过滤（拒绝 ".."、绝对路径、盘符），并做 canonical 校验，
 * 保证绝不会写到 Download/mybtshare 之外。
 *
 * 全双工：每个方向各由一个线程写，用 BtEngine 的 sendLock 串行化，
 * 接收端单线程循环 readBatch()，因此两端可以同时互发。
 */
public final class FileFramer {

    public static final String RECEIVE_DIR_NAME = "mybtshare";

    /** readBatch 返回码：还有后续批次 / 本任务已收完 / 对端主动结束。 */
    public static final int READ_MORE = 1;
    public static final int READ_DONE = 2;
    public static final int READ_CLOSE = 3;

    public static final class SharedFile {
        /** null 表示「目录条目」（只在对端创建空目录，不传数据）。 */
        public final File file;
        /** 显示名或相对路径，如「照片/2024/a.jpg」。 */
        public final String name;
        /** 文件字节数；目录条目为 BtConst.DIR_MARKER。 */
        public final long size;

        public SharedFile(File f, String n) {
            file = f;
            name = n;
            size = f == null ? BtConst.DIR_MARKER : f.length();
        }

        public boolean isDirectory() {
            return file == null;
        }
    }

    public interface Callback {
        /** 每个文件开始传输时回调一次（发/收各一次），用来把文件名写进日志与通知栏。 */
        void onFileStart(String name, long size, int index, int total, boolean sending);

        /** percent 0~100，transferred 为已传字节，speedBps 为瞬时速度（字节/秒）。 */
        void onProgress(int percent, String name, long transferred, long speedBps);

        /** 接收端每成功落盘一个文件时回调。 */
        void onReceived(File file);

        /** 接收端为文件夹创建了（空）目录时回调。 */
        void onDirectory(String relPath);
    }

    private FileFramer() {
    }

    /** 默认接收目录：内置存储/Download/mybtshare；不可写时退回 App 私有目录。 */
    public static File receiveDir(Context c) {
        File dir = new File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                RECEIVE_DIR_NAME);
        try {
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IOException("mkdirs failed");
            }
            if (dir.isDirectory() && dir.canWrite()) {
                return dir;
            }
        } catch (Exception ignored) {
        }
        File fallback = new File(
                c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), RECEIVE_DIR_NAME);
        if (!fallback.exists()) {
            fallback.mkdirs();
        }
        return fallback;
    }

    /** 只保留文件名，防止对端传来的路径穿越。 */
    public static String safeName(String raw) {
        String n = new File(raw == null ? "" : raw).getName();
        n = n.replace('/', '_').replace('\\', '_').replace('\0', '_');
        if (TextUtils.isEmpty(n) || ".".equals(n) || "..".equals(n)) {
            n = "file.bin";
        }
        if (n.length() > 180) {
            n = n.substring(n.length() - 180);
        }
        return n;
    }

    /**
     * 相对路径安全化：把 "\\" 归一为 "/"，逐段过滤掉空段 / "." / ".." / 绝对路径前缀，
     * 每段再走 safeName()。结果必定是位于接收根目录下的安全相对路径。
     */
    public static String safeRelativeName(String raw) {
        if (raw == null) {
            return safeName(null);
        }
        String s = raw.replace('\\', '/').replace('\0', '_');
        List<String> parts = new ArrayList<>();
        for (String seg : s.split("/")) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) {
                continue;
            }
            // Windows 盘符 / 绝对路径残留
            if (seg.length() == 2 && seg.charAt(1) == ':') {
                continue;
            }
            parts.add(safeName(seg));
            if (parts.size() >= 12) {
                break;
            }
        }
        if (parts.isEmpty()) {
            return safeName(s);
        }
        String joined = TextUtils.join("/", parts);
        if (joined.length() > 240) {
            // 过长就退化为只保留最后一段，避免 writeUTF 超限与通知栏溢出
            return safeName(parts.get(parts.size() - 1));
        }
        return joined;
    }

    /** 取相对路径的最后一段，用于进度文本（太长的路径塞进通知栏会被截断）。 */
    public static String leaf(String name) {
        if (name == null) {
            return "";
        }
        int i = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        return i >= 0 ? name.substring(i + 1) : name;
    }

    /** 同名不覆盖，自动加 " (1)"、"(2)"… 只给文件加序号，目录名固定，避免文件夹被拆成多个。 */
    public static File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) {
            return f;
        }
        String base = name;
        String ext = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            base = name.substring(0, dot);
            ext = name.substring(dot);
        }
        for (int i = 1; ; i++) {
            File c = new File(dir, base + " (" + i + ")" + ext);
            if (!c.exists()) {
                return c;
            }
        }
    }

    /**
     * 写一批。withPath=true 用新帧（可带相对路径 / 目录条目，跨批时带 totalAll 与 lastBatch），
     * 否则用旧帧，保证纯文件发送与旧版本完全互通。
     */
    public static void writeBatch(DataOutputStream out, List<SharedFile> files, Callback cb,
                                  boolean withPath, int indexOffset, int totalAll,
                                  boolean lastBatch) throws IOException {
        out.writeInt(withPath ? BtConst.FRAME_MAGIC_PATH : BtConst.FRAME_MAGIC);
        out.writeInt(files.size());
        if (withPath) {
            out.writeInt(totalAll);
            out.writeInt(indexOffset);
            out.writeByte(lastBatch ? BtConst.FLAG_LAST_BATCH : 0);
        }
        int index = indexOffset;
        for (SharedFile sf : files) {
            if (sf.isDirectory()) {
                if (!withPath) {
                    throw new IOException("目录条目必须使用新帧");
                }
                out.writeUTF(sf.name);
                out.writeLong(BtConst.DIR_MARKER);
                continue;
            }
            index++;
            long size = sf.size;
            cb.onFileStart(sf.name, size, index, totalAll, true);
            out.writeUTF(sf.name);
            out.writeLong(size);
            Tracker tr = new Tracker(cb, sf.name, size);
            long sent = 0;
            try (FileInputStream in = new FileInputStream(sf.file)) {
                byte[] buf = new byte[16 * 1024];
                int n;
                while (sent < size
                        && (n = in.read(buf, 0, (int) Math.min(buf.length, size - sent))) > 0) {
                    out.write(buf, 0, n);
                    sent += n;
                    tr.onBytes(sent, n);
                }
            }
            if (sent != size) {
                throw new IOException("文件读取不完整: " + sf.name);
            }
            cb.onProgress(100, sf.name, sent, tr.speed);
        }
        out.flush();
    }

    /**
     * 文件全部发完、准备断开前写入结束标记，告诉对端「这是主动结束，不是意外断线」。
     * 必须在 sendLock 内调用，避免与其它批次交错。
     */
    public static void writeClose(DataOutputStream out) throws IOException {
        out.writeInt(BtConst.FRAME_MAGIC);
        out.writeInt(BtConst.CLOSE_MARKER);
        out.flush();
    }

    /**
     * 阻塞读一批。返回 READ_MORE / READ_DONE / READ_CLOSE（见常量说明）。
     * 新帧按相对路径自动 mkdirs 子目录；旧帧按纯文件名平铺，完全兼容旧版本发送端。
     */
    public static int readBatch(DataInputStream in, File dir, Callback cb) throws IOException {
        int magic = in.readInt();
        boolean withPath;
        if (magic == BtConst.FRAME_MAGIC) {
            withPath = false;
        } else if (magic == BtConst.FRAME_MAGIC_PATH) {
            withPath = true;
        } else {
            throw new IOException("协议不匹配 (magic=" + Integer.toHexString(magic) + ")");
        }
        int count = in.readInt();
        if (count == BtConst.CLOSE_MARKER && !withPath) {
            return READ_CLOSE;
        }
        if (count < 0 || count > BtConst.MAX_FILES_PER_BATCH) {
            throw new IOException("非法条目数: " + count);
        }
        int totalAll = count;
        int indexOffset = 0;
        boolean lastBatch = true;
        if (withPath) {
            totalAll = in.readInt();
            indexOffset = in.readInt();
            lastBatch = (in.readByte() & BtConst.FLAG_LAST_BATCH) != 0;
            if (totalAll < 0 || indexOffset < 0) {
                throw new IOException("非法批次头");
            }
        }
        int fileIndex = indexOffset;
        for (int i = 0; i < count; i++) {
            String raw = in.readUTF();
            String name = withPath ? safeRelativeName(raw) : safeName(raw);
            long size = in.readLong();
            if (size == BtConst.DIR_MARKER && withPath) {
                File sub = safeResolve(dir, name);
                if (!sub.isDirectory() && !sub.mkdirs() && !sub.isDirectory()) {
                    throw new IOException("无法创建目录: " + name);
                }
                cb.onDirectory(name);
                continue;
            }
            if (size < 0) {
                throw new IOException("非法文件长度: " + name);
            }
            fileIndex++;
            cb.onFileStart(name, size, fileIndex, totalAll, false);
            File dst = uniqueFile(safeParent(dir, name), new File(name).getName());
            long got = 0;
            Tracker tr = new Tracker(cb, name, size);
            try (FileOutputStream os = new FileOutputStream(dst)) {
                byte[] buf = new byte[16 * 1024];
                int n;
                while (got < size
                        && (n = in.read(buf, 0, (int) Math.min(buf.length, size - got))) > 0) {
                    os.write(buf, 0, n);
                    got += n;
                    tr.onBytes(got, n);
                }
            }
            if (got != size) {
                // 传输中断，删掉不完整的残件
                dst.delete();
                throw new IOException("接收不完整: " + name);
            }
            cb.onProgress(100, name, got, tr.speed);
            cb.onReceived(dst);
        }
        return lastBatch ? READ_DONE : READ_MORE;
    }

    /** 解析接收根目录下的目标路径，并做 canonical 校验，杜绝目录穿越。 */
    private static File safeResolve(File dir, String rel) throws IOException {
        String root = dir.getCanonicalPath();
        File target = new File(dir, rel);
        String can = target.getCanonicalPath();
        if (!can.equals(root) && !can.startsWith(root + File.separator)) {
            throw new IOException("非法路径（越出接收目录）: " + rel);
        }
        return target;
    }

    /** 为相对路径创建父目录并返回它；纯文件名返回接收根目录。 */
    private static File safeParent(File dir, String rel) throws IOException {
        File target = safeResolve(dir, rel);
        File parent = target.getParentFile();
        if (parent == null) {
            return dir;
        }
        if (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("无法创建子目录: " + rel);
        }
        return parent;
    }

    /** 单个文件的速度统计：500ms 窗口算瞬时速度，100ms 节流回调。 */
    private static final class Tracker {
        final Callback cb;
        final String name;
        final long size;
        final long started;
        long windowStart;
        long windowBytes;
        long speed;
        long lastCb;

        Tracker(Callback cb, String name, long size) {
            this.cb = cb;
            this.name = name;
            this.size = size;
            started = SystemClock.elapsedRealtime();
            windowStart = started;
        }

        void onBytes(long transferred, int n) {
            long now = SystemClock.elapsedRealtime();
            windowBytes += n;
            long dt = now - windowStart;
            if (dt >= 500) {
                speed = windowBytes * 1000L / dt;
                windowStart = now;
                windowBytes = 0;
            }
            if (speed <= 0 && transferred > 0) {
                // 窗口还没满（小文件），先用整体平均速度顶上
                speed = transferred * 1000L / Math.max(1L, now - started);
            }
            int percent = size == 0 ? 100 : (int) (transferred * 100 / size);
            if (now - lastCb >= 100 || transferred >= size) {
                lastCb = now;
                cb.onProgress(percent, name, transferred, speed);
            }
        }
    }
}
