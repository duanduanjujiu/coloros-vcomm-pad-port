# 原生 DFS 跨设备文件访问移植尝试记录（2026-12-20）

> 路线 A 实验报告。结论：**原生 DFS 已被启动到"识别主机设备、绑定本地 DfsService"的阶段，但端到端文件访问被 ColorOS 17 的 PanteConnect（PTC）传输依赖阻断，当前不适用于 Find N / ColorOS 14。** 本文仅记录实验，不是已交付功能；未 push 到 GitHub。

## 1. 结果摘要

- 从一加 13（ColorOS 17）成功提取 `com.oplus.dfs` 17.0.1 原始 APK，并确认其只包含 arm64 native 库。
- 在 Find N 上以**可卸载的普通数据 App**安装后用 LSPosed 做进程内兼容，成功让原生 DFS 进程稳定运行、绑定 `DfsService`、初始化 ThirdPartyInterconnect、发现主机 ONet 设备，并让更新的文件管理打开原生 DFM（跨设备文件管理）界面、初始化其嵌入的 `DfsManager` 客户端。
- DFS 客户端的 OAF/ONet 侧已工作到 `queryAndUpdateConnectedDevic: Find new remote devic`、`[Step3]: DFS service has connected`、`DFMManager: step1 -> onDfmServiceStart`。
- 但本地 `com.oplus.dfs` 服务的 C17 实现只走新的 PTC 传输：它要求 `com.heytap.accessory` 存在 `com.oplus.pantaconnect.service.CoreService` 且元数据 `com.oplus.pantaconnect.support` > 0。Find N 的 accessory 14 两者都没有。
- 不绕过时，DFS 服务直接记录 `PTC not support`，不再发起远端支持协商；强制让 SDK 认为支持 PTC 后，它尝试显式绑定 `com.heytap.accessory/com.oplus.pantaconnect.service.CoreService`，记录 `bind ptc failed.`，随后停止前台服务、解绑 `DfsService` 并自行退出（`EXIT_SELF`）。主机 `com.oplus.dfs` 始终没有被拉起。
- 因此这不是再补一两个权限/设备类型 hook 就能打通的差异，而是 **DFS 服务传输层依赖 C17 accessory 的 PTC CoreService，而 Find N C14 accessory 14 不具备**。没有找到该服务的旧 ONet/OAF 兼容回退路径。

## 2. 已完成的工作

### 2.1 主机 APK 提取与结构

| 项目 | 值 |
| --- | --- |
| 主机包 | `com.oplus.dfs` 17.0.1（versionCode 17000001），`/system_ext/priv-app/DFS/DFS.apk` |
| 大小 / SHA-256 | 25,807,145 bytes / `42e4a321b1256e332d204c7185182ea371af286c1136e18eca0b83f55d07a956` |
| minSdk / targetSdk | 33 / 36（Find N 为 Android 14 / API 34，可解析、可安装） |
| 入口 | `com.oplus.dfm.app.DfmAppApplication`，没有 `sharedUserId` |
| native 库（APK 内 STORED） | `libc++.so`、`libfuse.so`、`libinterconnect.so`、`libinterconnect_ipc_client.so`、`libjni_fuse_dfs.so`、`libjni_fuse_odfs_20260820_os16.so`、`libodfs_client.so` |
| 自带测试入口 | `com.oplus.dfm.app.DfsTestActivity`（标题 "DFS Test"），有 BOOT、绑定/解绑 DfsService、启动 ForegroundService、初始化 Interconnect 等按钮 |

### 2.2 第一次尝试：Magisk 系统化部署（未采用）

- 先以普通数据 App 安装：APK 资源正常加载，但启动约 1 秒后在
  `OplusStorageManager.umountDfsFuse(String)` 的 binder 调用抛
  `SecurityException: No permission to visit TMG`（服务端 `DeviceStorageMonitorServiceExtImpl.tmgPermission`），
  `FuseFS.execUnMount` 所在线程崩溃，进程 PID 10121 退出。
- 随后用 Magisk `dfs_port` 模块把 APK 放到 `/system_ext/priv-app/DFS/DFS.apk`：
  - 系统能安装该包（SYSTEM flags、安装权限 `MANAGE_EXTERNAL_STORAGE` 等已授予），但 zygote 子进程的挂载命名空间看不到这个新挂载的文件，`com.heytap.accessory`/DFS 进程调用 `getResourcesForApplication` 都报 `Unable to open /system_ext/priv-app/DFS/DFS.apk`，Accessory 框架因此循环崩溃。
  - 用 `mount --bind` 绑定整个 APK 目录并在 post-fs-data 阶段异步挂载，`/proc/<app>/root` 仍看不到该挂载；本机 `mnt_ns=1` 的继承模式下，只有 UID 1000/已有 root 策略的进程能看到模块挂载。尝试切换 `mnt_ns=0` 并重启后现象不变（随后已恢复 `mnt_ns=1`）。
  - **该路线已完全回退**：卸载系统实验包、删除 `/data/adb/modules/dfs_port`，Magisk 设置恢复原值。

### 2.3 采用的实验方式：数据 App + LSPosed 进程内兼容

APK 来自主机原包，拷贝到 `.snap/ac/dfs/DFS-host.apk`；实验模块源码快照 `.snap/ac/dfs/Hook.java.dfs-experiment`，实验 APK `.snap/ac/dfs/onetfeat-dfs-experiment.apk`，SHA-256 `472656E4F2212F7351107850A43615C80D0EAAA1399B7957C457B4A628C3DE94`。

在 Find N 上新增（仅实验版，不在发布 APK）：

1. **`com.oplus.dfs` 进程：跳过 TMG 清理权限异常**
   - hook `android.os.storage.OplusStorageManager.umountDfsFuse(String):int`，原调用者需要返回值，因此返回 `Integer.valueOf(0)`（不能返回 null，否则调用方拆箱 NPE）。
   - 日志确认方法签名为 `public int android.os.storage.OplusStorageManager.umountDfsFuse(java.lang.String)`；此后 `DfsTestActivity` 能完成 COLD 启动，`DfsService connected bound=true`，进程稳定存活。
2. **DfsService EnhancementService 开关/开机注册门**
   - `DfsService.onCreate()` 会检查 `a.a.k(ctx)`（读 `dfs_strengthen_service_toggle`）和 `a.a.m(ctx)`（device_provisioned、user_setup_complete、boot 注册状态），不通过会记录 `EnhancementService switch off, exit!` 并提前返回。
   - 实验在 DFS 进程内将 `a.a.k()` 强制为 1、`a.a.m()` 为 true。实测原始值：`k=-1`（Find N 上没有该 AppSettings 记录，本就会按通过处理）、`m=true`，所以这个门不是最终阻断点。
3. **FileManager 的 DFM 初始化**
   - 在 `com.coloros.filemanager` 进程 hook `CategoryDfmActivity.l2()`（`onCreate` 继承自 `BaseVMActivity`，其子类本身未声明，最初 hook `onCreate` 未命中）；`l2()` 是实际声明的 `startObserver` 入口。
   - 调用 APK 自带的 `com.oplus.filemanager.dfm.a.K(Context,true)` 初始化嵌入的 `DfsManager` 客户端（该版本文件管理已有 DFM/DFS 客户端代码，但外层 `CategoryDFMApi` 的入口在此机型未自动执行）。
   - 额外启动守护线程轮询 `DfsManager.T()`，必要时驱动 `h0()` 绑定；但实际在 host 已连接时重新启动 FileManager，原生流程自己完成了 ONet 查询和绑定，日志清晰。
4. **PTC 能力实验**
   - 在 `com.oplus.dfs` 进程 hook `com.oplus.pantaconnect.sdk.PlatformInitialization.isSupportPTC()` 强制返回 true，用于判断阻断点是否只在 capability 门；结果见下。

## 3. 关键实验证据

### 3.1 能打通的部分

以当前模块日志（LSPosed verbose）和 Find N logcat 为准：

```text
19:38:08  onetfeat: DFS compat loading pkg=com.oplus.dfs proc=com.oplus.dfs
19:38:08  onetfeat: DFS umountDfsFuse compat installed
19:38:08  onetfeat: DFS DfsService gate: dfs_strengthen_service_toggle original=-1 -> 1
19:38:08  onetfeat: DFS DfsService gate: provisioning/boot-registration original=true -> true
...
DfsManager Client: init: context recved=com.oplus.filemanager.categorydfm.ui.CategoryDfmActivity..., needInit=true
DfsManager Client: support onet
DfsManager Client: handleAsyncONETConnect: finish bind onetSdk
DfsManager Client: [Step1]: ONet Service connect success
DfsManager Client: Connect Device: Local device type: 8 remote device type: 10
DfsManager Client: queryAndUpdateConnectedDevic: Find new remote devic
DfsManager Client: [Step3]: Bind DFS Service.
DfsManager Client: [Step3]: DFS service has connected
DfsManager Client: onServiceConnected: connect times=1
DFMManager: step1 -> onDfmServiceStart
DfsManager Client: [Step]: DFM service start run
```

- Find N 侧 OAF 服务发现已把 DFS profile 向主机公开：`availableServices` 中出现
  `dfs_p2p_provider.service1`（role 0/1）与 `dfs_p2p_job_provider.service1`（role 0/1），
  主机侧 `updateRemoteDevices` 记录中也出现对应 DFS provider/consumer 角色。
- 文件管理中真实的 DFM 页面（不是 PC 远程页面）可以打开，显示本地“全部/图片/视频/音频/文档…”和加载状态；`DFMManager init needInit:true`、`changeStatus last 0, current 1`、`openRemoteDfsP2pConnect connectTime 0`。
- 在 host 已连接时重启 FileManager，日志显示 DfsManager 自动找到 host（remoteDeviceType=10）并在 1 次 bind 后进入 `DFM service start run`。说明客户端发现、UI、本地服务绑定均已工作。

### 3.2 阻断点：C17 DFS 服务只支持 PTC

**不修改 PTC 能力时**，原生 `com.oplus.dfs` 自己输出的 `DFM.*`/`PTC.SDK*` 日志如下（PID 19736，Find N）：

```text
DFM.DfsService: DfsService onUnbind by null
DFM.DFS-FILE-MANAGER: [DFSService]: DFS service onCreate
DFM.DFS-FILE-MANAGER: [DFSService]: DFS service first run, register PTC
DFM.IDfsServiceImpl: Remote Device type:10 name:<host>
DFM.DFS-FILE-MANAGER: [DFSService]: DFS Service run by client APP
DFM.StateMachine: handleRemoteSupportNotify mRemoteSupport:0 mCallbackRemoteSupport:false mCallback:...
PTC.SDK.isSupportPTC: isSupportPTC, packageName=com.heytap.accessory, ptcVersion=0
DFM.IDfsServiceImpl: PTC not support
```

之后没有任何远端协商回调（`onDfmRemoteSupport`、`onDfmRemoteMetaData`、`onDfmRemoteFileReady` 均未出现），DFMManager 的 `remoteDevice` 保持 null。

**强制 `isSupportPTC()=true` 后**（PID 19633，新日志）：

```text
PTC.SDK.PlatformInitialization: sdk init
DFM.DfsTestActivity: boot: init ThirdPartyInterconnect
DFM.ThirdPartyInterconnectInit: Interconnect.initialize: ok
DFM.DfsTestActivity: bindDfsService: request sent ok=true action=com.oplus.dfs.AIDL_SERVICE
DFM.ThirdPartyInterconnectInit: onServiceConnected: ConnectionInfo(... deployMode=RemoteIPC ...)
DFM.ForegroundService: onCreate / startForeground finished
DFM.DFS-FILE-MANAGER: [DFSService]: DFS service onCreate
DFM.DFS-FILE-MANAGER: [DFSService]: DFS umount
DFM.FuseFS: execUnMount userId 0
LSPosedFramework: onetfeat: DFS skip OplusStorageManager.umountDfsFuse ...   # 前一个进程启动时
...
19:43:59.812 PTC.SDK.ServiceConnectivityImpl: wait finished, connectState=CONNECTING, retryTimes=1
19:43:59.812 PTC.SDK.ServiceConnectivityImpl: bind service if need
19:43:59.812 PTC.SDK.ServiceConnectivityImpl: bind service in locked
19:43:59.816 PTC.SDK.ServiceConnectivityImpl: bind ptc failed.
19:44:02.339 DFM.ForegroundService: stopMyForeground
19:44:03.329 DFM.DfsService: DfsService onUnbind by null
19:44:03.329 DFM.StateMachine: Send Message to stat machine
19:44:03.331 DFM.Runtime...: VM exiting with result code 0
```

反编译 `com.oplus.pantaconnect.sdk.ipc.ServiceConnectivityImpl.bind()` 确认绑定目标就是：

```text
Intent.setClassName("com.heytap.accessory", "com.oplus.pantaconnect.service.CoreService")
Context.bindService(...)
if (!ok) log "bind ptc failed."
```

在 Find N 上 `com.heytap.accessory` 是 14.3.57（旧 OAF 框架），没有 `com.oplus.pantaconnect.service.CoreService`，其包 meta-data 也没有 `com.oplus.pantaconnect.support`，所以 `ptcVersion=0`。而 C17 DFS 服务没有在这个位置回退到旧 ONet/OAF；它的 `ThirdDeviceConnectManager` 和 `n8.i` 初始化路径都依赖 PTC SDK。曾观察到主机 `com.oplus.dfs` 被 OAF 连接事件启动过（主机上的 PTC 侧），但只要 Find N 无法用 PTC 通道发出请求，主机就不会建立 DFS 会话。

> 说明：`DfsManager Client` 在 FileManager 里有 `support onet` 分支，所以客户端 UI 能发现设备；但真正提供文件/FUSE 服务的 `com.oplus.dfs` APK 没有这条旧传输分支。因此仅客户端 hook 无法补齐服务端传输层。

## 4. 结论与后续选项

### 结论

- **路线 A 在 Find N（ColorOS 14 / accessory 14）上，作为“安装一个 DFS APK + 小兼容 hook”的方案是 No‑Go。**
- 已经确认不是网络、权限或设备类型单点问题：`umountDfsFuse`、设备类型、UI 入口都能补；缺口是 ColorOS 17 的 PTC CoreService 运行时及其协议栈。补这个小范围不是几行 hook 能完成的。
- 替代方案仍是路线 B（P2P 上的自研伴侣 App），它不依赖厂商私有 DFS/PTC 协议。若坚持原生体验，需投入更大的独立项目：移植 PTC CoreService/协议，或向 `com.oplus.dfs` 注入 legacy ONet 传输适配（相当于重写其传输层），预计工作量和固件耦合风险都远高于路线 B，不建议作为下一步。

### 可选的后续研究（如用户明确要求）

1. **PTC CoreService 移植/并存**：分析主机 `com.heytap.accessory` 17 的 `com.oplus.pantaconnect.service.CoreService`、相关 native 库和 IPC 接口，评估能否作为独立系统服务提供给 Find N 的数据 App；注意 Find N 原 accessory 14 是通信共享和旧 ONet 的基础，不能直接整包替换。
2. **实现 PTC SDK 的 shim**：在 DFS 进程内替换 `ServiceConnectivityImpl.bind`，通过现有 ONet/OAF 转发 `IOuterIpcInterface` 调用。需要逆向 PTC RPC 的 AIDL/protobuf 与 host 端 CoreService 协议，属于研究级工作量，当前未验证可行性。
3. **不继续 A**，转向路线 B，用现有 P2P 直连做文件浏览器/SAF。

## 5. 设备恢复与证据归档

实验结束已恢复到最后已知稳定版本：

- 卸载 Find N 数据版 `com.oplus.dfs`（`pm path` 无输出），删除 `/data/adb/modules/dfs_port`。
- 重新安装并校验**发布稳定版** APK：`SHA-256 E18AA88C933B62430BE8BB0929DEE7B507FD95C0E8E71E211EB32D56596D4A7B`（与原 `onetfeat-auto-connect.apk` 相同）。
- LSPosed 数据库恢复稳定模块路径和原 scope（`com.android.phone`、`com.heytap.accessory`、`com.oplus.nas`、`com.oplus.onet`、`com.oplus.subsys`）；移除实验用 DFS/FileManager scope。
- Magisk `mnt_ns` 恢复为 `1`；`stay_on_while_plugged_in=0`；`persist.sys.assert.panic=false`，反馈工具箱抓日志服务和通知已再次停止/清除。
- 最终连通性检查（2026-12-20 19:49:45）：Find N `p2p0=192.168.49.1/24`、`ovnet1=192.168.250.254/24`，`MOBILE[NR] CONNECTED extra: ovnet`、`IS_VALIDATED`、`NOT_SUSPENDED`；主机 `p2p0=192.168.49.100/24`、`GroupCreatedState`；crash buffer 无 `FATAL EXCEPTION`。原通信共享与自动连接功能未被破坏。

证据/产物（本机研究目录 `.snap/ac/dfs/`，未推送）：

- `DFS-host.apk`：主机原包（私有厂商产物，仅本地研究，不入公开仓库）。
- `magisk_module/`：系统化挂载试验脚本与模块；`post-fs-data.sh` 为目录 bind 版。
- `Hook.java.dfs-experiment`、`onetfeat-dfs-experiment.apk`：实验版模块源码/APK。
- `run3.txt`、`evidence_ptc_block.txt`、`evidence_onet_only.txt`：原生 DFS 日志与筛选证据。
- `dfm_ui.png`、`dfm_ui2.png`、`dfs_test_ui.png`：Find N 上 DFM/DFS Test 界面截图。
- 发布代码 `lsposed-module/src/.../Hook.java` 与交付 APK 未包含这些未成功的实验 hook；GitHub 保持上次推送的稳定版本。
