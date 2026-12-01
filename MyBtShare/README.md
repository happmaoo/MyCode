# MyBtShare：经典蓝牙 SPP 文件互传（免配对）

包名 `com.myapp.mybtshare`，**一个 APP 同时可以发送和接收**，两台手机装同一个 APK 即可互传。
沿用 MyBtCam 的亮色 Material 界面风格（浅灰 Toolbar + 蓝色按钮）。

## 一、主要特性

- **免配对**：服务端 `listenUsingInsecureRfcommWithServiceRecord` 监听，客户端
  `createInsecureRfcommSocketToServiceRecord` 连接，两端必须一致；反射 fallback 优先
  `createInsecureRfcommSocket(1)`，老 ROM 再退 `createRfcommSocket(1)`。
- **双角色**：同一进程内常驻监听 + 主动连接，一条 socket 全双工，两端可同时互发。
- **系统分享**：响应 `ACTION_SEND` / `ACTION_SEND_MULTIPLE`（`*/*`），从任意 App 分享文件时
  出现在分享菜单里，已连接则直接发送；**未连接则自动发起连接**（默认地址 / 最近连过的设备），
  文件先排队，连上后自动补发。分享入口无界面，不弹设备选择框。
- **文件夹发送**：主界面「**发送文件夹**」用系统文件夹选择器（SAF `ACTION_OPEN_DOCUMENT_TREE`）
  选整个目录，递归展开所有子目录；系统分享菜单里若文件管理器分享的是文件夹
  （`file://` 目录或 `content://` document/tree URI）也会自动识别并展开。
  **目录结构随文件一起传输**：对端在 `Download/mybtshare` 下按原相对路径自动建子目录（含空目录），
  不会把同一文件夹拆成多个 `xxx (1)`；同名文件仍自动加序号。单批超过 200 项会自动分批连续发送，
  完成提示收成 `发送完毕:照片/ (12 个文件, 共 5.2 MB)`。
- **接收目录**：内置存储 `Download/mybtshare`；同名文件自动加 ` (1)` 序号，不会覆盖。
  若系统存储受限，自动退回 App 私有 `Download/mybtshare`（日志会打印实际路径）。
- **开机自启**：设置页开关，开机后自动拉起前台监听服务（并按需自动连接对端）。
- **前台服务开关（默认开启）+ PARTIAL_WAKE_LOCK**：熄屏后台保持监听与传输，通知栏显示状态和最新一行日志。
  设置页可关掉「前台服务」：**空闲时没有常驻通知**，服务为普通后台服务；但**一旦开始发送或接收，
  会临时把服务提升为前台服务**（`startForeground` 常驻进度通知），保证后台传输不被系统回收；
  **传输完成后立即 `stopForeground` 降级**，把常驻通知换成一条**可滑动清除（非 ongoing）的结果通知**
  （发送为 `发送完毕:xxx.jpg (2.3 MB)`，接收为「已接收 …」），不会自动消失，由用户手动移除。
  这样「关闭开关」仍能保证传输期间的后台稳定性，又不会在空闲时常驻通知。切换后立即生效，无需重启 APP。
- > Android 8.0+ 用 `startForegroundService` 启动的服务必须在 5 秒内调用 `startForeground`，
  > 因此关闭开关降级时采用「先 `startForeground` 再立刻 `stopForeground(true)`」，避免系统抛异常；
  > 传输期间再次 `startForeground` 属于「已在运行的服务内部提升」，不受 Android 12+ 后台启动前台服务的限制。
- **已保存设备 + 别名**：连接成功（含作为服务端被连接）自动把对方 MAC 记入设备列表，
  设置页可改别名、删除、点某台设为默认目标；主界面点「连接」时若列表中有多台设备，
  会先弹出选择框（别名 + MAC）再连接，也可从该框直接「扫描新设备」。
- **速度 + 文件名**：进度条旁显示「发送/接收 文件名 百分比 xxx KB/s」（500ms 滑动窗口的
  瞬时速度）；每个文件开始与接收完成都写日志，通知栏副标题在传输期间同步显示
  「方向 + 文件名 + 百分比 + 速度」，因此日志与通知栏都能看到当前文件名；
  批量结束时的「发送完成 / 收到待发文件 / 已排队」日志也带文件名摘要（最多列 3 个，多了写「等 N 个」）。
- **发送完成 Toast**：一批发完弹出 `发送完毕:xxx.jpg (2.3 MB)`；多文件时为
  `发送完毕:a.jpg、b.jpg 等 3 个 (共 12.3 MB)`。由服务线程切主线程弹，系统分享后 APP 不在前台也能看到。
- **发送完毕后自动断开（默认）**：设置页「发送完毕后保持连接」**默认不勾选**。一批文件全部发完
  且没有排队文件后，先写一个 `CLOSE_MARKER` 结束帧让对端正常结束接收，再关闭 socket。
  断开过程**完全静默、不写日志**，因此通知栏的结果通知仍是 `发送完毕:xxx.jpg (2.3 MB)`，
  不会被内部断开提示覆盖。下次从系统分享文件时未连接会自动重新连接并补发。
  勾选「保持连接」后发完不断开，可继续互发，需手动点「断开」。
  **没有自动重连功能**：链路断开后不会自动重连，需要重新连接时点「连接」或从分享菜单触发。
- 日志固定区域可滚动、可复制、自动滚到底；传输进度条完成后复位。

## 二、使用步骤

1. 两台手机都装本 APK，打开蓝牙，**不用配对**。
2. 需要被扫描的一方：主界面或设置页点「**可被发现**」（约 5 分钟有效，
   `DISCOVERABLE_SECONDS=300`）。
3. 另一方：主界面点「扫描设备」→ 选对端（列表只显示未配对设备），或到设置页手填对端蓝牙地址。
   选中后会自动发起连接；也可在主界面点「连接」。
4. 连上后：
   - 在任意 App（相册、文件管理器等）里分享文件 → 分享菜单选 **MyBtShare** → 自动发送；
     若当时没连接，会先自动连默认/最近设备，连上后自动发送（分享入口不弹选择框）；
   - 或在本 APP 主界面点「选择文件发送」，可多选；
   - 或点「**发送文件夹**」选一个目录，整棵目录树（含子文件夹、空文件夹）一起发送；
     主界面选文件/文件夹时若未连接，也会自动连默认/最近设备后补发；
   - 收到的文件落在 `Download/mybtshare`，文件夹按原目录结构落盘，日志里会打印路径。
5. 设置页可开「开机自动启动」「打开 APP 自动连接」「发送完毕后保持连接」
   （默认关，即发完就断开）；「前台服务（常驻通知）」默认开启。关掉后空闲无常驻通知，
   但传输期间仍会临时启用前台服务，完成后降级为一条可手动移除的结果通知（内容含文件名与大小）。

**设备列表怎么用**：只要连成功过一次，对方地址就会出现在设置页「已保存设备」（同地址不重复）。
点「改名」设置别名，之后主界面状态栏、通知栏与「对端」一行都会显示别名；点某台设备把它设为
默认连接目标（自动连接跟随它）。列表里有 **2 台及以上**时，主界面点「连接」会弹出
选择框，选哪台就连哪台，选中的同时更新默认目标；只有 1 台则直接连它，0 台按原来手填/扫描流程。
后台的开机自启不会弹框，仍按默认目标（未填则取最近连接过的一台）直连。

> 扫描只是为了方便拿 MAC。知道地址后 insecure 直连**不需要**对端处于可被发现状态。
> 设置页手填地址点「保存」也会把它加入设备列表，方便下次在选择框里挑。

## 三、传输协议

一条 socket 上可连续收发多批（文件夹超过 200 项会自动分批）。两种帧头，接收端都识别：

```
旧帧（纯文件，兼容旧版本）magic = 0x4D425453 ("MBTS")
  int  count                    本批文件数；或 CLOSE_MARKER = -1（发完、准备断开）
  每个文件： UTF name（纯文件名） / long size / byte[size]

新帧（文件夹，name 为相对路径）magic = 0x4D425454 ("MBTT")
  int  count                    本批条目数
  int  totalAll                 本任务文件总数（日志显示 [i/totalAll]）
  int  indexOffset              本批之前已发文件数（保证跨批序号连续）
  byte flags                    FLAG_LAST_BATCH = 1 表示本任务最后一批
  每个条目： UTF relPath / long size / byte[size]
            size = DIR_MARKER(-2) 时表示「创建空目录」，后面不跟数据
```

- **纯文件发送仍用旧帧，与旧版本 APP 完全互通**；只要涉及相对路径或目录条目，整个任务都改用新帧。
  旧版对端不识别新帧 magic，会报「协议不匹配」——所以**发文件夹时两端请装同一版本**。
- 接收端 `safeRelativeName()` 逐段拒绝 `..` / 空段 / 盘符，再做 canonical 校验，
  保证写入路径一定位于 `Download/mybtshare` 之内；**目录名固定不加序号**，只有同名文件才加 ` (1)`，
  因此同一个文件夹不会被拆成 `照片 (1)`、`照片 (2)` 多个目录。
- 空目录、无权限读取的目录以 `DIR_MARKER` 条目发送，对端只创建目录。
- `MAX_FILES_PER_BATCH` 分批时，帧头 `indexOffset` / `totalAll` / `FLAG_LAST_BATCH` 让接收端
  日志序号连续，并且只在最后一批收完后才复位进度，避免通知栏提前切成结果通知。
- 每个方向的写由 `sendLock` 串行化，接收端单线程循环 `readBatch()`，因此全双工互发不会串帧。
- 「发完断开」时发送方在 `sendLock` 内额外写一帧 `magic + count = -1` 作为**结束标记**：
  接收端 `readBatch()` 返回 `READ_CLOSE`，正常结束接收循环，不会写「连接中断」错误日志。
  结束帧排在最后一批数据之后，所以接收端读到它时数据必然已全部落盘，不会截断。
- 已移除「断开后自动重连」功能：链路断开后不会自动重连，也不再有 `manualDisconnect` /
  `scheduleReconnect()` 相关逻辑；重新连接由用户点「连接」或系统分享触发。
- `FileFramer.Tracker` 按 500ms 滑动窗口算瞬时速度并做 100ms 节流回调；
  `TransferService` 对通知栏再做 300ms 限频，避免大文件频繁刷新通知。
- `content://` 的文件会**先复制到 App 私有缓存**（按相对路径建镜像目录）再交给服务，
  避免临时 Uri 读权限在后台失效；`file://` 目录则直接引用原文件、不复制、不占双倍空间。
- 发送成功后删除缓存副本与镜像空目录，不改动用户原始文件。

## 四、编译与交付

```bash
./gradlew assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`（**release 包**，`debuggable=false`）。

工程：AGP 8.5.2 / Gradle 8.9 / compileSdk 34 / minSdk 25 / targetSdk 28 / JDK 17。
`targetSdk 28` + `requestLegacyExternalStorage=true` 是为了直接写公共 `Download/mybtshare`，
并沿用安装时授予的普通蓝牙权限。

**签名**：`signingConfigs.release` 指向项目自带的 `signing/release.keystore`
（Android 公开默认 debug 密钥，密码 `android` / alias `androiddebugkey`）。固定签名保证多次
交付的包可以直接覆盖安装。正式上架请换成自己的 keystore（换签名后旧版必须先卸载）。
`minifyEnabled false`，未启用混淆。

**版本号**：根 `build.gradle` 每次构建自动生成，`versionCode` = 构建时刻的 Unix 秒
（单调递增，覆盖安装不会被判为降级），`versionName` = `1.0.<yyyyMMdd-HHmmss>`（北京时间），
所以每次编译出来的版本号都不一样，可在「应用信息」里确认装的是哪一版。
需要固定版本时把根 `build.gradle` 里两行 `ext.appVersion*` 改成常量即可。

## 五、权限说明

| 场景 | 权限 |
|---|---|
| 蓝牙连接/监听 | `BLUETOOTH` / `BLUETOOTH_ADMIN`；Android 12+ 另有 `BLUETOOTH_CONNECT` / `BLUETOOTH_SCAN` |
| 扫描附近设备 | Android 12+ 用 `BLUETOOTH_SCAN`（已声明 `neverForLocation`，**不需要定位**）；6~11 需定位权限 + 定位开关 |
| 写接收目录 | `READ/WRITE_EXTERNAL_STORAGE`（动态申请） |
| 后台保活 | `FOREGROUND_SERVICE`、`WAKE_LOCK`、`POST_NOTIFICATIONS`、`RECEIVE_BOOT_COMPLETED` |

若扫描启动失败，会弹出诊断对话框并可直接跳到应用权限设置；嫌麻烦直接手填 MAC 即可。

## 六、可改的地方

- SPP UUID / 服务名：`BtConst.java`（两台设备必须一致）。
- 可被发现时长：`BtConst.DISCOVERABLE_SECONDS`（当前 300 秒）。
- 接收目录名：`FileFramer.RECEIVE_DIR_NAME`（当前 `mybtshare`）。
- 连接超时：`BtConst.CONNECT_TIMEOUT_MS`。
- 文件夹遍历上限：`BtConst.MAX_FOLDER_DEPTH`（20 层）、`MAX_FOLDER_ENTRIES`（5000 项）；
  单批条目上限 `MAX_FILES_PER_BATCH`（200），超出自动分批。
- 前台服务默认值：`Prefs.isForegroundService()` 里的 `getBoolean(..., true)`；模式切换 action 为
  `BtConst.ACTION_APPLY_MODE`，由 `TransferService.applyForegroundMode()` 处理。
- 发完是否断开：`Prefs.isKeepConnectedAfterSend()`（默认 `false`）；结束帧常量
  `BtConst.CLOSE_MARKER`、关闭前延迟 `BtConst.SEND_CLOSE_DELAY_MS`（当前 500ms），
  逻辑在 `BtEngine.maybeDisconnectAfterSend()`。
