package com.myapp.mybtshare;

import java.util.UUID;

/** 协议与 Intent 常量。两端（同一 APP）必须一致。 */
public final class BtConst {

    public static final String SERVICE_NAME = "MyBtShare";
    /** 自定义 SPP UUID，与 MyBtCam 等其他 APP 不冲突。 */
    public static final UUID SPP_UUID =
            UUID.fromString("3f8a1c20-7d41-4b9e-9c33-6a2e5d8f1b07");

    /** 旧帧：一批「纯文件名」的文件，magic = "MBTS"。 */
    public static final int FRAME_MAGIC = 0x4D425453;
    /** 新帧：一批「可带相对路径」的文件/目录，magic = "MBTT"，用于文件夹发送。 */
    public static final int FRAME_MAGIC_PATH = 0x4D425454;
    public static final int MAX_FILES_PER_BATCH = 200;
    /** 帧头 flags：本任务是最后一批，接收端据此在收完后复位进度。 */
    public static final int FLAG_LAST_BATCH = 0x01;
    /** 「发送完毕、准备断开」结束标记：一批帧的 count 取这个特殊值（正常 count >= 0）。 */
    public static final int CLOSE_MARKER = -1;
    /** 条目 size 取该值表示「创建空目录」，后面不跟数据。 */
    public static final long DIR_MARKER = -2L;
    /** 写完结束标记后延迟关闭 socket 的时间，让标记先送达对端，避免最后的数据被截断。 */
    public static final long SEND_CLOSE_DELAY_MS = 500L;

    /** 文件夹遍历上限，防止误选根目录导致无限展开。 */
    public static final int MAX_FOLDER_DEPTH = 20;
    public static final int MAX_FOLDER_ENTRIES = 5000;

    /** 可被发现时长（秒）：5 分钟足够对端完成一次扫描拿到 MAC。 */
    public static final int DISCOVERABLE_SECONDS = 300;
    public static final long CONNECT_TIMEOUT_MS = 12000L;

    public static final String ACTION_SYNC = "com.myapp.mybtshare.SYNC";
    public static final String ACTION_CONNECT = "com.myapp.mybtshare.CONNECT";
    public static final String ACTION_DISCONNECT = "com.myapp.mybtshare.DISCONNECT";
    public static final String ACTION_ENQUEUE = "com.myapp.mybtshare.ENQUEUE";
    public static final String ACTION_STOP = "com.myapp.mybtshare.STOP";
    /** 设置页切换「前台服务」开关后，让已运行的服务立即应用新模式。 */
    public static final String ACTION_APPLY_MODE = "com.myapp.mybtshare.APPLY_MODE";

    public static final String EXTRA_MAC = "mac";
    public static final String EXTRA_PATHS = "paths";
    public static final String EXTRA_NAMES = "names";
    /** 分享/选择内容的友好标签，例如「照片（12 个文件）」，用于 Toast 与日志。 */
    public static final String EXTRA_LABEL = "label";
    /** 空目录的相对路径列表（无文件的目录也要在对端创建）。 */
    public static final String EXTRA_DIR_PATHS = "dir_paths";

    private BtConst() {
    }
}
