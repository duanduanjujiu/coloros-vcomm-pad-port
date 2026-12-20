# BT（bt-vnet）回退崩溃：`createTunDev` 缺失与兼容降级

> 适用版本：`com.mcode.onetfeat`（本仓库 `lsposed-module/src/com/mcode/onetfeat/Hook.java`）。
> 测试环境：被改造端 OPPO Find N（PEUM00，ColorOS 14 / Android 14），主机一加 13（PJZ110，ColorOS 17）。
> 修复位置：仅被改造端 LSPosed 模块（`com.oplus.nas` 进程内 hook），不需要修改系统 jar、NAS APK 或主机。

## 1. 问题现象

安装通信共享移植模块后，只要被改造端息屏约 55–60 秒（或进入空闲/省电状态），`com.oplus.nas`
就会崩溃重启，虚拟 SIM、`ovnet1` 虚拟蜂窝网络和通信共享会话一起丢失：

```text
E/AndroidRuntime( 4921): FATAL EXCEPTION: VirtualDataService
E/AndroidRuntime( 4921): Process: com.oplus.nas, PID: 4921
E/AndroidRuntime( 4921): java.lang.NoSuchMethodError: No interface method createTunDev(Ljava/lang/String;Ljava/lang/String;I)Landroid/os/ParcelFileDescriptor; in class Lcom/oplus/network/IOplusNetworkCmdService;
E/AndroidRuntime( 4921):     at o7.a.b(SourceFile:12)
E/AndroidRuntime( 4921):     at o7.a.requireChannel(SourceFile:5)
E/AndroidRuntime( 4921):     at o7.b.h(SourceFile:18)
E/AndroidRuntime( 4921):     at o7.b.g(SourceFile:10)
E/AndroidRuntime( 4921):     at com.oplus.nas.data.virtualdata.slave.channel.b.l(SourceFile:2)
E/AndroidRuntime( 4921):     at com.oplus.nas.data.virtualdata.slave.channel.b.m(SourceFile:2)
E/AndroidRuntime( 4921):     at com.oplus.nas.data.virtualdata.slave.channel.c.f(SourceFile:6)
E/AndroidRuntime( 4921):     at com.oplus.nas.data.virtualdata.slave.channel.c$b.handleMessage(SourceFile:49)
```

崩溃后新起的 `com.oplus.nas` 进程（例如原 pid 4921 → 新 pid 29304）没有 P2P 地址，虚拟网络停在
`CONNECTING`，需要主机侧/系统其他机制重新拉起会话。

### 触发链

1. 息屏后 `DataChannelSwitcher` 启动息屏检查，`c$b.handleMessage` 走到 `EVENT_START_IDENTIFY_APP_STATE`
   或 `c.b(c)` 判定；
2. 认为 Wi-Fi 已连接、可切到蓝牙省电通道：`DataChannelSwitcher: wifi is connected, should be switched to BT channel`
   → `switch to BT channel` → `DataChannelSlave: switchChannel 2` → `requireChannel 2`；
3. `o7.b.g(2)` → `o7.b.h(...)` 释放当前 P2P、选中 `o7.a`（`BtChannelSlave`）的 BT 通道；
4. `o7.a.requireChannel()` 把 `k` 置 true 后调用 `o7.a.b()`（`createBtNetTun`），其中直接
   `invoke-interface {p} Lcom/oplus/network/IOplusNetworkCmdService;->createTunDev(...)`；
5. Find N 的 `IOplusNetworkCmdService` 接口没有该方法，ART 解析调用时抛 `NoSuchMethodError`，
   未被捕获的 `VirtualDataService` 线程终止整个 `com.oplus.nas` 进程。

## 2. 为什么不能直接补齐 `createTunDev`

排查结果（Find N 原机）：

- `/system/framework/oplus-framework.jar`：`com.oplus.network.IOplusNetworkCmdService` 只有
  `addDevMap/removeDevMap`、`interfaceAddAddress`、`oplusNetdCmdParse`、`setVirtualDeviceBindInfo`
  等 26 个旧方法，**没有 `createTunDev`**；
- 实现位于 `/system/framework/oplus-services.jar` 的 `com.android.server.net.OplusNetworkCmdService$1`
  （`IOplusNetworkCmdService$Stub`），也没有任何 TUN 创建逻辑；本地也没有更新的 `oplus-services.jar`
  可借用；
- 平板版 NAS 的 `o7.a.b()` 需要的是一个真实、可读写的 `bt-vnet` TUN `ParcelFileDescriptor`，
  拿到后还会把 fd 交给读线程、查询 `bt-vnet` 地址并建立蓝牙 RFCOMM 数据转发；返回空 fd 或伪造 fd
  不能工作；
- `com.oplus.nas` 是 uid 1000 的 `system_app`，`CapEff=0`，而 Android 公开 `android.system.Os`
  只暴露 `ioctlInt(fd, cmd)`/`uname` 类受限 ioctl，没有创建 TUN 所需的 `TUNSETIFF(ifreq)` 通用
  ioctl；应用进程也没有可直接复用的 TUN 创建 API。

因此在这个 ColorOS 14 旧框架上，BT 数据回退无法靠简单补一个 Java 方法真正实现。可行的修复是：
**让 NAS 不进入需要该缺失接口的 BT 路径，继续使用已经建立的 Wi-Fi P2P 通道**（P2P 在息屏时本来
就可用，只是 NAS 主动为省电尝试切换 BT）。

## 3. 修复实现：`hookNasBtFallback`

`Hook.java` 中新增 `hookNasBtFallback(final LoadPackageParam lpparam)`，在
`handleLoadPackage` 的 `com.oplus.nas` 分支中与原有 `hookNasCtrlChannel` 一同安装。
只使用 Xposed/Java 反射，无新增编译依赖：

1. **阻止 BT 切换判定**
   - Hook `com.oplus.nas.data.virtualdata.slave.channel.c.b(c)`（`DataChannelSwitcher` 的静态判定）：
     before hook 直接 `param.setResult(Boolean.FALSE)`，不进入“切到 BT”的内部逻辑。
2. **BT(2) 通道请求统一改写为 P2P(1)**
   - Hook `o7.b.g(I)` 与 `o7.b.h(I)`：若参数为 `2`，把 `param.args[0]` 改为 `1`。
   - 这两种方法是 `DataChannelSlave` 申请/切换通道的唯一底层入口；原始日志中 `switchChannel 2 →
     requireChannel 2` 会被改写成 `requireChannelInner 1`，发现 P2P 已经在 required 状态便直接
     返回 true，不释放 P2P、不初始化 `o7.a`（BT）对象。
   - 日志（前 8 次）：`onetfeat: NAS BT channel request coerced to P2P`。
3. **最后一道保护：拒绝直接申请 BT 通道**
   - Hook `o7.a.requireChannel()`：如果实际对象是 `...slave.channel.a`（`BtChannelSlave`），
     before hook 设返回 false 并记录 `onetfeat: NAS refused BT vnet channel (createTunDev unsupported)`，
     保证任何遗漏路径都不会执行 `o7.a.b()` 中缺失的 `createTunDev` 调用。
4. **息屏保活 P2P（防御性）**
   - Hook `P2pChannelSlave.disableP2p()`：若通道仍在使用（`mEnableAction=true`）且 NAS 记录屏幕为
     熄灭状态（`com.oplus.nas.data.virtualdata.comm.m.d == false`），则直接返回 true 跳过关闭；
   - 正常释放通道（`mEnableAction=false`）仍执行原逻辑，不影响断开/重连清理；
   - 日志：`onetfeat: NAS kept P2P active while screen off`。

效果：息屏时 `DataChannelSwitcher` 仍会发起 BT 切换，但底层实际保持在 P2P；不会进入 `o7.a.b`、
不会崩溃、不会释放正在承载数据共享的 P2P 通道。**代价**：旧框架上不再提供真正的蓝牙数据通道；
若 Wi-Fi P2P 不可用（例如 Wi-Fi 被关闭），无法靠 BT 继续数据共享，需要恢复 Wi-Fi/亮屏重连。这已在
README「已知限制」中说明。

## 4. 实测验证（2026-12-20）

### 4.1 修复前：稳定复现

| 时间 | 事件 |
|---|---|
| 18:16:58 | 恢复自动息屏，Find N 屏幕熄灭 |
| 18:17:53.238 | 约 55 秒后 `FATAL EXCEPTION: VirtualDataService`：`NoSuchMethodError ... createTunDev`，pid 4921 崩溃 |
| 18:18:29 | 新 `com.oplus.nas` pid 29304 运行，但 `p2p0` 无地址、`curState=InactiveState`、虚拟网络 `CONNECTING`，会话已丢失 |

### 4.2 修复后：冷启动 + 自动连接 + 息屏测试

安装新构建的 `onetfeat.apk`（含 `hookNasBtFallback`），LSPosed 模块路径同步到新 `base.apk` 后重启。

| 时间 | 事件 / 证据 |
|---|---|
| 18:25:40.220–18:25:40.229 | LSPosed 日志：`com.oplus.nas` pid 4907 依次安装 `nas BT switch guard installed`、`nas BT->P2P channel coercion installed`、`nas BT channel refusal guard installed`、`nas P2P screen-off keepalive installed` |
| 18:26:03 | Find N 启动完成；自动连接流程正常（DBR 重试仍生效） |
| 18:28:14 | 连接已建立：`p2p0 192.168.49.1/24`、`p2p0 192.168.250.254/32`、`ovnet1 192.168.250.254/24`，`MOBILE[UNKNOWN] SUSPENDED/CONNECTED extra: ovnet` 且 `IS_VALIDATED`；NAS pid 4907 正常 |
| 18:28:21 | 强制 `input keyevent KEYCODE_SLEEP`，屏幕熄灭（此后不再唤醒直到 18:29:53 之后） |
| 18:29:18.695 | `DataChannelSwitcher: EVENT_START_IDENTIFY_APP_STATE → start to identify apps state → isWifiConnected: true → wifi is connected, should be switched to BT channel → switch to BT channel` |
| 18:29:18.695–.697 | `DataChannelSlave: switchChannel 2` → `requireChannel 2` → **LSPosed：`onetfeat: NAS BT channel request coerced to P2P`** |
| 18:29:18.698 | 原生日志变为 `DataChannelSlave: requireChannelInner 1 → isRemoteSupportChlType 1,25 → data channel is already required! 1 → required channel return true → switchChannel over true`；**没有进入 `o7.a`/`createTunDev`** |
| 18:29:18–18:29:44 | `VirtualDataSlave` 持续处理 `DataReadyState`/`DataShareState` 心跳；`DmtpClientSlave: updateDataUsageToMaster ...` 每约 5 秒一次且 `rsp return 0`，与主机 DMTP 通信正常 |
| 息屏 > 90 秒全过程 | `pidof com.oplus.nas` 始终为 **4907**（未重启）；`logcat -b crash` 无 `FATAL EXCEPTION`/`NoSuchMethodError`；`p2p0` 与 `ovnet1` 地址始终保留 |
| 18:29:53 | `KEYCODE_WAKEUP` + 解锁；状态 `MOBILE[UNKNOWN] CONNECTED extra: ovnet`、`IS_VALIDATED`、`NOT_SUSPENDED`；`gsm.sim.state=LOADED`、`gsm.operator.alpha=中国联通`，会话在息屏前后保持连续 |
| 18:30:17 | 再次强制息屏做长时测试 |
| 18:31:14.142–.148 | `DataChannelSwitcher` 第二轮 `EVENT_START_IDENTIFY_APP_STATE → should be switched to BT channel → switch to BT channel`；`switchChannel 2 → requireChannel 2` 再次被改写为 `requireChannelInner 1 → data channel is already required! 1 → switchChannel over true`，LSPosed 再次记录 `NAS BT channel request coerced to P2P` |
| 18:32:14 | 连续息屏约 **2 分钟**：NAS 仍为 **pid 4907**，crash buffer 无异常；`MOBILE[UNKNOWN] CONNECTED extra: ovnet`、`IS_VALIDATED`、`NOT_SUSPENDED`，`p2p0`/`ovnet1` 地址与虚拟 SIM 保持 |

说明：本次触发路径是 `c$b.handleMessage → EVENT_START_IDENTIFY_APP_STATE → c.f() → channel.b.m(2)`，
被第 2 项 BT→P2P 改写直接拦截；第 1/3/4 项是覆盖其他入口与息屏定时器的防御性保护。修复前的崩溃
窗口约 55 秒，测试连续息屏超过 2 分钟、覆盖两轮 BT 切换请求并跨过该窗口，NAS 进程号始终未变。

## 5. 边界

- 该修复不会启用真实 `bt-vnet`；只是避免旧框架进入缺失接口的代码路径，并保留 Wi-Fi P2P。要真正
  使用蓝牙数据回退，需要换到带 `createTunDev` 的新框架/内核或为平板 NAS 的 BT 通道提供可用的
  TUN 设备与驱动支持，超出当前 ColorOS 14 手机移植范围。
- hook 类名 `o7.a` / `o7.b.g,h` / `channel.c` / `P2pChannelSlave` 来自当前 Find N 的
  `pad14_NetworkAssistSys.apk`（混淆名），其他固件若不同需要按 `DataChannelSwitcher`、
  `requireChannelInner` 等日志定位对应方法。
- 保持息屏测试时 NAS 处于 `DataReady/DataShare` 心跳状态；主机侧进入深度休眠时主机仍可能暂停/断开
  共享，这是主机省电行为，与本崩溃修复无关。
