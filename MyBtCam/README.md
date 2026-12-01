# MyBtCam（合并版）：一个 APP 两种角色

把原来的 **MyBtCamS（服务端 / 摄像头推流）** 和 **MyBtCamC（客户端 / 观看画面）**
合并成 **一个 APP**：

| 项目 | 合并版 | 原来两个 APK |
|---|---|---|
| 包名 | `com.myapp.btcam` | `com.myapp.btcams` / `com.myapp.btcamc` |
| APK | `MyBtCamUnified-release.apk`（一个） | `MyBtCamS-release.apk` + `MyBtCamC-release.apk` |
| 角色 | 设置页里切换 | 装哪个 APK 就是哪个角色 |

两台手机都装**同一个** APK，各自在「设置 → 当前角色」里选好角色即可，不用再区分装哪个包。

- **标题栏显示当前角色**：主界面标题为 `MyBtCam · 客户端` / `MyBtCam · 服务端`，副标题是该角色的用途说明。
- **设置页切换角色**：顶部「当前角色」单选，下面**按角色显示不同的设置项**（客户端项 / 服务端项二选一显示）。
- 最低兼容 Android 7.1（minSdk 25），insecure RFCOMM 免配对，**协议与旧版完全一致**（同一个 `SPP_UUID`），
  所以合并版与旧版 MyBtCamS / MyBtCamC 也能互通。

---

## 一、两种角色与界面

| 角色 | 主界面 | 设置项（该角色下才显示） |
|---|---|---|
| **客户端（观看画面）** | 视频 Surface + 分辨率 / 码率 + 连接按钮 + 全屏菜单 | 服务端蓝牙地址（手填或扫描附近免配对设备）、打开 APP 自动连接、断开后自动连接、默认分辨率、默认码率、拥塞自动降码率 |
| **服务端（摄像头推流）** | 服务状态 + 启动/停止监听 + 连接状态 | 开机自动运行、客户端连接时显示本界面、默认摄像头、画面旋转、允许被扫描发现、忽略电池优化、系统蓝牙设置 |

切换角色时立即切换设置项可见性，并**停掉旧角色残留的 SPP 监听服务**；返回主界面时主界面检测到角色变化会
`recreate()` 按新角色重新加载布局与逻辑（旧的客户端连接会话也会在 `onDestroy()` 里 stop 掉）。

两端设置分别存在 `btcamc` / `btcams` 两份 SharedPreferences，角色本身存在 `btcam_role`，
**切回某个角色时它原来的设置都还在**。

---

## 二、目录结构

```
MyBtCamUnified/
├── settings.gradle / build.gradle / gradle.properties / local.properties
├── signing/            release 签名密钥（与原 MyBtCam 同一份）
├── gradle/wrapper/  gradlew
└── app/
    └── src/main/
        ├── AndroidManifest.xml        权限并集；camera feature required=false
        ├── java/com/myapp/
        │   ├── btcam/                 胶水层（合并版新增）
        │   │   ├── MainActivity.java      唯一主界面：按角色加载界面、标题栏显示角色
        │   │   ├── SettingsActivity.java 统一设置页：角色切换 + 分角色设置项
        │   │   ├── RolePrefs.java         当前角色偏好
        │   │   └── common/BtCamProtocol.java  SPP 协议（原 common 模块）
        │   ├── btcamc/                原客户端代码（ClientSession / AspectSurfaceView / Prefs）
        │   └── btcams/                原服务端代码（SppService / BootReceiver / RootShell /
        │                              ProbeActivity / Prefs / stream/*）
        └── res/
            ├── layout/activity_client.xml   原客户端主界面
            ├── layout/activity_server.xml   原服务端主界面
            ├── layout/activity_settings.xml 统一设置页（角色区 + 两个分组容器）
            ├── menu/menu_client.xml / menu_server.xml
            └── values/strings.xml / styles.xml / colors.xml（两端合并）
```

保留两端原有 Java 子包，是为了**不改动蓝牙协议、编解码与 Camera2 推流代码**，只做「外壳合并」。

---

## 三、编译

用 Android Studio 打开 `MyBtCamUnified` 根目录，Sync 后：

```bash
./gradlew assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`（交付时重命名为 `MyBtCamUnified-release.apk`）。

工程使用 AGP 8.5.2 / Gradle 8.9 wrapper（本地用 8.14.2 编译通过）/ compileSdk 34 / JDK 17。

**签名**：release 用项目自带 `signing/release.keystore`（Android 公开默认 debug 密钥，密码 `android` /
alias `androiddebugkey`），与原 MyBtCamS / MyBtCamC **同一份密钥、签名指纹一致**。
但注意合并版是**新包名** `com.myapp.btcam`，属于**新装 APP**，不能覆盖旧的两个包；
每次重新编译本包仍可直接覆盖安装。正式上架请换成自己的 keystore（换签名后旧版需先卸载）。

**版本号**：根 `build.gradle` 每次构建自动生成，`versionCode` = 构建时刻 Unix 秒（单调递增），
`versionName` = `1.0.<yyyyMMdd-HHmmss>`（北京时间），所以每次编译版本号都不一样，
可在「应用信息」里确认装的是哪一版。

---

## 四、使用步骤（免配对）

> 蓝牙连接为 insecure RFCOMM，两台手机无需在系统设置里配对即可直连。
> 服务端 `listenUsingInsecureRfcommWithServiceRecord` 监听，客户端
> `createInsecureRfcommSocketToServiceRecord` 连接，两端必须一致。

1. 两台手机都装 `MyBtCamUnified-release.apk`，都打开蓝牙。
2. **被拍的那台**：打开 APP → 设置 → 当前角色选「**服务端（摄像头推流）**」→ 返回主界面 →
   授予相机权限 → 点「启动监听」。
   - 若打算用客户端扫描找本机：先在服务端「设置 → 允许被扫描发现」点一下（约 5 分钟有效）。
3. **看画面的那台**：设置 → 当前角色保持默认「**客户端（观看画面）**」→
   填服务端蓝牙地址（或点「扫描附近设备选择」）→ 设好默认分辨率/码率 → 点保存返回主界面 → 点「连接」。
4. 连上后服务端自动开摄像头推流，客户端出画面；客户端可随时切 640x480 / 320x240、码率、
   三点菜单进设置或切全屏。

**权限说明**：扫描附近设备时 Android 12+ 需 `BLUETOOTH_SCAN`/`BLUETOOTH_CONNECT`
（`BLUETOOTH_SCAN` 已声明 `neverForLocation`，不需要定位权限/定位开关）；Android 6~11 需定位权限且
打开定位开关。扫描失败会弹诊断对话框。不想授权就直接手填 MAC，完全不受影响。
客户端角色的设备可能没有摄像头，因此 Manifest 里 `camera.any` 是 `required=false`。

---

## 五、角色感知相关的实现点

- `SppService.onCreate()`：先 `startForeground`（满足 Android 8+ 的 5 秒规则），若当前不是服务端角色则
  `stopSelf()` 收尾，避免后台残留监听 / 占相机权限。
- `BootReceiver`：仅当「服务端角色 + 开机自动运行」都满足时才自启服务，客户端设备开机不会起服务。
- `SppService.launchUi()` / 通知点击：拉起的是**统一主界面** `com.myapp.btcam.MainActivity`，
  并且只有服务端角色才会拉界面。
- `RootShell` 的 root 兜底命令改为 `am start -n com.myapp.btcam/.MainActivity`。
- 通知标题改为 `MyBtCam（服务端）`；`BtCamProtocol.SERVICE_NAME` 仍保留 `MyBtCamS`（SDP 记录名，
  保持不变以兼容旧版，连接匹配靠的是 `SPP_UUID` 而不是这个名字）。

---

## 六、协议 / 编码 / 带宽（沿用原项目，未改动）

```
magic(2)=0xB7C1 | version(1) | type(1) | flags(1) | payloadLength(4)
```

| type | 方向 | 内容 |
|---|---|---|
| 1 HELLO / 8 PARAM | C→S | 宽高 / 码率 / 摄像头 / 方向 |
| 2 ACK / 3 CONFIG / 4 VIDEO / 9 STATUS | S→C | 应答 / SPS+PPS / H.264 帧 / 状态 |
| 5 STOP / 6 PING / 7 PONG / 10 IDR_REQ | 双向 | 停流 / 心跳 / 关键帧请求 |

- 服务端：Camera2 + YUV 直通 → 按传感器方向旋转 → MediaCodec H.264（15fps，I 帧 1 秒），
  `PARTIAL_WAKE_LOCK`，前台服务常驻通知。
- 客户端：MediaCodec 解码到 `AspectSurfaceView`，seq 断裂即等 IDR 重新同步（丢帧不花屏），
  队列 6 帧、流畅度优先。
- 经典蓝牙 SPP 实际吞吐通常 1 Mbps 上下，推荐 500/300/200 Kbps，弱链路用 320x240 + 100 Kbps。

## 七、可改的地方

- 角色偏好默认值：`RolePrefs.getRole()` 的 `ROLE_CLIENT`（默认客户端）。
- SPP UUID：`app/src/main/java/com/myapp/btcam/common/BtCamProtocol.java` 的 `SPP_UUID`。
- 可被发现时长：统一 `SettingsActivity` 的 `DISCOVERABLE_SECONDS`（当前 300 秒）。
- 帧率：`StreamEngine.FRAME_RATE`（默认 15）。

---

## 八、真机联调提示

未实机验证项：双设备蓝牙扫描 / 免配对直连、切换角色后服务与连接的清理时序、
后台拉起界面（部分 ROM 需 root 兜底）、熄屏后台推流。
建议验证顺序：两台都装合并版 → 分别选好角色 → 服务端点可被发现 → 客户端扫描拿到 MAC →
连接出画面 → 在服务端把角色切成客户端 → 确认监听服务停止、通知消失 → 再切回服务端重新点「启动监听」。
