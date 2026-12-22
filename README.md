# ColorOS 通信共享平板端移植（coloros-vcomm-pad-port）

把 ColorOS 14 平板端的「通信共享 / 多端通信」（virtual-modem、VirtualCommService、VirtualData、
ONet 平板角色）移植到一台已 Root 的 ColorOS 14 手机上的非官方实验项目，让手机可以作为
**平板端（consumer / slave）** 接收另一台 ColorOS 手机共享的 SIM、通话、短信和移动数据。

> 本仓库**不包含**任何 OPPO / ColorOS 专有 APK、JAR、so 或固件文件，只包含脚本、补丁源码、
> 构建脚本和技术文档；所需的厂商文件请从你自己的设备与系统包中提取（见下文）。
> 仅供个人设备研究、学习使用，请遵守当地法律与软件许可；所有风险自负。

## 测试环境

| 角色 | 设备 | 系统 | 备注 |
|---|---|---|---|
| 被改造端（平板角色 / slave） | OPPO Find N（或其它 ColorOS 14 手机） | ColorOS 14 / Android 14 | Magisk + Zygisk Next + LSPosed 2.2.2，需要 Root |
| 主机（master） | 一加 13（或其它较新 ColorOS 手机） | ColorOS 17 | 无需 Root，保持亮屏、插卡并开启移动数据；用系统「互联 / 通信共享」面板连接被改造端 |

> 不同机型/ROM 版本的系统类名、协议版本可能不同，本项目中的类名与 hook 点基于上述环境整理，
> 换机型需要自行核对。

## 已实现的功能

- 平板角色接入：被改造端以 ONet 平板设备身份（deviceType=10）与主机配对。
- SIM 同步与虚拟 SIM：主机把 SIM 信息同步到被改造端，被改造端加载虚拟 SIM（示例中为副卡槽 slot 1）。
- 通话 / 短信：通过平板端 virtual-modem 栈工作（在测试环境中短信可用，通话相关随基带/IMS 支持情况而定）。
- 移动数据共享：通过 Wi-Fi P2P 数据通道把主机的蜂窝数据共享到被改造端，被改造端出现
  `ovnet1` 虚拟蜂窝网络（`CONNECTED` + Android `VALIDATED`），普通 App 可经主机上网。
- 免手动连接：被改造端重启后，ONet 会自动完成对主机的无感发现、BLE 配对、DMTP 握手、
  P2P 入组和虚拟数据建立，**不再需要先在主机「互联 / 通信共享」面板手动点连接**。
- BT 回退路径兼容：Find N 的系统框架没有 `IOplusNetworkCmdService.createTunDev`，平板版 NAS
  在息屏/省电回退到 `bt-vnet` 通道时会崩溃。LSPosed 模块现在会拦截 BT 通道切换并保持已建立的
  Wi-Fi P2P 通道（含息屏保活），息屏不再导致 `com.oplus.nas` 崩溃或连接丢失。
- 设备空间兼容：清除并拦截主机遗留的 82%/充电中缓存，避免显示错误电量；ColorOS 17 的实时电量
  只通过新 PTC 数据总线发给 PTC 平板，本移植端无法接收，因此直接隐藏电量。不再把主机强制
  改写成手机类型，因为那条详情路由依赖 Find N 上没有的 `com.oplus.padconnect`。点击「一加 13」
  卡片改为打开 **Find N 本地详情页**：按真实共享链路显示状态，提供「立即连接」「断开连接」
  与「自动连接」开关。手动断开同时强制关闭自动连接；模块的 find-peer watchdog 也遵守该开关，
  修复了关闭自动连接后仍被模块轮询拉回的问题。自动关闭时点「立即连接」会重新开启自动连接，
  经官方 ONet 入口并补齐 NAS 冷重连资格门，已实测能创建 Wi‑Fi P2P 组并由主机入组；主机尚未
  下发共享数据网络，所以详情页在 `ovnet` 未 VALIDATED 前显示黄色“连接中”。详见
  [docs/device-space-battery-reverse.md](docs/device-space-battery-reverse.md) 第 11 节。

## 一次性配置

### 1. 准备厂商文件（不随仓库分发）

按 [magisk-module/assets/README.md](magisk-module/assets/README.md) 的说明，从你自己的设备与
ColorOS 14 平板固件中提取文件并放入 `magisk-module/assets/` 及 `magisk-module/padbin`、`padlib`。
其中三个 bootclasspath/service jar 需要按 [docs/hybrid-jars.md](docs/hybrid-jars.md) 做混合构建
（用手机原 jar 为底，补入平板端新增的类和接口）。

### 2. 填好自己的设备标识

编辑 [lsposed-module/src/com/mcode/onetfeat/Hook.java](lsposed-module/src/com/mcode/onetfeat/Hook.java)
开头的 4 个常量：

```java
private static final String HOST_DVD = "REPLACE_WITH_HOST_DVD";        // 主机的 ONet DVD（12 位十六进制）
private static final String HOST_DVD_SUFFIX = "HOST";                  // HOST_DVD 后 4 位
private static final String TABLET_DVD_SUFFIX = "TABL";                // 要拒绝的真实平板 DVD 后 4 位
private static final String TABLET_DVD_MARKER = "REPLACE_WITH_TABLET_MARKER"; // 真实平板 DVD 特征子串（可选）
```

这些值（ONet DVD，例如 LSPosed 日志里 `connectedList=... mDvd=...` 或 `ONetDevice.getDvdStr()` 的返回值）
来自你自己的两台设备，用于：

- 让被改造端只接受主机的连接（`allowConnect` / `d1` 白名单）；
- 拒绝真实平板（例如你家里已有的平板）的 ONet 连接，避免被改造端连错设备。

另在 `lsposed-module/src/com/mcode/onetfeat/LinkerOnetControl.java` 填入同一主机标识：

```java
private static final String HOST_DVD_SUFFIX = "REPLACE_WITH_HOST_DVD_SUFFIX"; // 与 Hook.java 的后 4 位一致
private static final String HOST_MODEL_ID = "REPLACE_WITH_HOST_MODEL_ID";   // 主机 ONetDevice.getModelId()
```

手动连接按型号查询 ONet 缓存中的主机，再用 DVD 后缀确认目标；手动断开写回的是详情页当前设备 ID。

### 3. 构建并安装 LSPosed 模块

依赖：JDK 11+、Android build-tools、android.jar（API 34+）、XposedBridgeApi jar。

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk'
$env:BUILD_TOOLS = 'C:\path\to\android-sdk\build-tools\35.0.0'
$env:ANDROID_JAR = 'C:\path\to\android-sdk\platforms\android-34\android.jar'
$env:XPOSED_API = 'C:\path\to\XposedBridgeApi-82.jar'
pwsh -File lsposed-module\build.ps1
# 生成 lsposed-module\onetfeat.apk
```

安装并在 LSPosed 管理器里启用，作用域勾选：
`com.oplus.linker`、`com.oplus.nas`、`com.oplus.subsys`、`com.heytap.accessory`、
`com.android.phone`、`com.oplus.onet`。
其中 `com.oplus.linker` 用于设备空间电量清理和「一加 13」本地详情页，不需要给 MyDevices 加作用域。

### 4. 安装 Magisk 模块

把 `magisk-module/` 的内容（连同你准备好的 `assets/`、`padbin/`、`padlib/`）打包为
`vcomm_port.zip`（`module.prop`、`post-fs-data.sh`、`service.sh`、`ovnet_watch.sh`、
`install.sh` 在 zip 根目录），在 Magisk 中刷入后重启。

### 5. 连接与验收

1. 重启后保持被改造端亮屏（`enableWifiP2P` 需要屏幕点亮），并确认主机亮屏、已插卡、开启移动数据和通信共享。
2. **不需要在主机上点击连接。** 被改造端的 ONet 会无感发现主机并配对，LSPosed 模块会自动补齐
   ONet DBR 的 OAF 数据通道；随后被改造端拉起 P2P GO，把 GO 信息经 DBR 发给主机，主机自动入组。
   首次开机可能等待数十秒（等主机开始无感广播、本机 Accessory 框架就绪），可在 LSPosed 日志中
   观察 `onetfeat: DBR agent retry #...` 与 `onetfeat: DBR onFindPeerAgentsResponse result=0 peers=1`。
3. 主机加入 P2P 组后，被改造端会自动建立 `ovnet1` 和虚拟蜂窝网络；可这样验收：

```sh
# 在已 Root 的被改造端上：
ip -o -4 addr show dev p2p0     # 应看到 192.168.49.1/24 和 192.168.250.254/32
ip -o -4 addr show dev ovnet1   # 应看到 192.168.250.254/24
ip route show table ovnet1      # 应看到 default via 192.168.49.100 dev p2p0 src 192.168.250.254
dumpsys connectivity | grep 'MOBILE\[NR\]'   # 应包含 CONNECTED 与 VALIDATED
```

### 6. 常见故障：子系统看不到移植组件（Zygisk Next 白名单）

如果日志里只有原厂 `VirtualCommServiceImpl`、没有 `VirtualCommService2`，且模块日志缺少
`allowConnect filter installed`，先检查 Zygisk Next 的屏蔽策略和 `com.oplus.subsys` 的挂载视图。
某些隐藏 root 的模块会在每次开机把 Zygisk Next 改为 `denylist-policy=whitelist`，此时不在
白名单里的系统 UID 看不到 Magisk 模块的 APK/jar 替换，之前调好的网络共享会像“回归”一样失效。

```sh
# Find N，root：
/data/adb/modules/zygisksu/bin/zygiskd status | grep -E 'denylist_policy|enforce_denylist'
magisk --sqlite "select uid,policy from policies where uid in (1000,1001,10107)"
P=$(pidof com.oplus.subsys)
stat -c '%s %n' /proc/$P/root/system_ext/priv-app/VirtualCommService/VirtualCommService.apk
logcat -d -v time -s VirtualCommServiceLoader VirtualCommService2 | tail -15
```

本机实测中 `com.oplus.subsys` / `com.oplus.nas` 共用 UID 1000，给白名单补上 UID 1000 后即可在
`whitelist` 策略下跨重启看到移植组件；`com.android.phone` / `com.oplus.onet` 的 UID（本机为
1001 / 10107）此前已存在。详细证据、命令、回滚和时序经验见
[docs/troubleshooting.md](docs/troubleshooting.md)。注意给系统 UID 加白名单会放宽 root 隐藏范围，
只在接受此代价时使用。

## 工作原理摘要

- **互联栈替换**：把被改造端的 `oplus-subsystem-service.jar`、`VirtualCommService.apk`、
  `NetworkAssistSys.apk`（com.oplus.nas）等换成 ColorOS 14 平板端实现，并用混合 jar 补齐
  平板端依赖但手机端缺失的 bootclasspath 接口/方法；通过 tmpfs 屏蔽原 oat 强制 ART 使用新 dex。
- **协议握手**：主机下发 CtrlChannelEnable / VerCode / NetworkShareConfig 等消息，平板端 NAS
  进入 ShareConfirm → DataReady 状态机，建立 DTMP 数据通道与虚拟数据呼叫。
- **关键问题 1：slot 不一致**：主机的 `MasterSlaveNetworkInfoUpdate.slotId` 来自主机当前数据
  网络的 SIM 槽位（示例为 0），而被改造端只有 slot 1 的虚拟 SIM，导致
  `dataReadyRecvSetupDataCall networkInfo slot mismatch` 并 10 秒超时（cause 4356）。
  LSPosed 模块 hook `MasterSlaveNetworkInfoUpdate.getSlotId()` 将其映射为 1 后解决。
- **关键问题 2：内核缺少 ovnet 网卡**：ColorOS 平板内核带有 `ovnet` 虚拟网卡驱动；手机内核
  执行 `ip link add ... type ovnet` 返回 `Operation not supported`，导致 netd 报
  `cannot find interface ovnet1: No such device`。解决办法是在 `ovnet_watch.sh` 守护循环里用
  内核已支持的 `dummy` 类型创建同名 `ovnet1`，给 `p2p0` 加别名 IP `192.168.250.254/32`，
  并把 `table ovnet1` 的默认路由改到主机 P2P 地址 `192.168.49.100`（主机会在
  `p2p0 ↔ rmnet_data*` 上做转发和 NAT）。
- **ONet 设备身份**：LSPosed 模块在 `com.oplus.onet` / `com.heytap.accessory` / `com.oplus.subsys`
  中把设备伪装为平板（deviceType=10）、修正账号匹配、限制只连主机不连真实平板等。
- **免手动连接（DBR 通道重试）**：开机第一次无感连接时，`com.oplus.onet` 的 DBR 会在本机
  Accessory 框架就绪之前请求 OAF `ConsumerDataAgent`，失败后 DBR 不自行重试，导致后面
  P2P GO 信息走 DBR `msgOptimizer` 时因主机不在 `RouterBase/NeighborBase` 报 `-607`，
  主机收不到 GO 信息而不会自动入组。LSPosed 模块现在会在该请求失败时延迟重新
  `requestAgent`，成功建立 DBR 邻居后 GO 信息即可正常送达主机。详见
  [docs/auto-connect.md](docs/auto-connect.md)。

更详细的状态机、hook 列表与踩坑记录见 [docs/architecture.md](docs/architecture.md) 和
[docs/hybrid-jars.md](docs/hybrid-jars.md)。

## 已知限制

- 免手动连接依赖主机处于**亮屏/可无感广播且开启通信共享**的状态；如果主机休眠或关闭了通信共享，
  主机可能停止广播或主动挂起/断开数据共享，此时唤醒主机即可，无需在主机上重新配置被改造端。
- 被改造端**首次建立连接时仍建议保持亮屏**（`enableWifiP2P` 需要屏幕点亮）。连接建立后，修复版
  模块会拦截 BT 回退并保活 P2P，实测息屏超过 2 分钟不崩溃、会话与虚拟网络保持，亮屏后仍为
  `CONNECTED + VALIDATED`；但系统深度休眠仍可能影响 Wi-Fi 底层，必要时点亮屏幕即可恢复。
- 手机内核没有 ovnet 驱动，本项目用 dummy 网卡 + 静态路由的近似方案替代，IPv6 转发未验证，
  仅确认 IPv4 流量（包括 Android 网络校验 `VALIDATED`）可用。
- **蓝牙 BT（`bt-vnet`）回退已禁用**：Find N 的框架没有 `createTunDev`，也无法在普通应用进程
  直接创建 TUN；为兼容旧框架，LSPosed 模块会拦截 NAS 的 BT 通道切换/申请并统一改用 Wi-Fi P2P，
  同时阻止息屏定时器关闭仍在使用的 P2P。因此息屏时不会崩溃或掉线，但也**不会真正使用蓝牙数据
  通道**；若 Wi-Fi P2P 本身不可用，需要保持亮屏/重新建立 P2P。详见
  [docs/bt-fallback.md](docs/bt-fallback.md)。
- 仅在两台具体机型和 ROM 版本上实测；ColorOS 升级到新版本后协议/类名变动可能导致失效。
- 不要通过 `svc wifi disable` 关闭被改造端 Wi-Fi（会停掉 P2P/OAF 通道）。
- 调试时若打开 `persist.sys.assert.panic=true` 可能会触发系统「反馈工具箱」自动抓日志，
  调试完请恢复为 `false`。
- **设备空间电量与详情**：C17 主机官方电量同步走 PTC `DataBusPublisher`，C14 的旧 ONet DBS
  收不到，故采用“隐藏电量”而不是伪造读数。「一加 13」详情页由本项目模块在 `com.oplus.linker`
  主进程本地绘制，不依赖 Find N 缺失的 `com.oplus.padconnect`，也不改主机。详情页的「立即连接」
  「断开连接」经插件 ClassLoader 调用官方 ONet/VirtualComm 入口；手动断开写
  `senseless_connection_switch=0` 并同步 `isAutoConnect=0`，watchdog 在开关关闭时暂停。
  已正向验证手动连接能重新组网并由主机入组、手动断开能拆网；最终版还拦截自动关闭时 ONet
  identify-key 路径绕过 Senseless 开关发起的自动连接，并同步清理 OAF/DBR，主机设备空间实测
  从绿点“已连接”变为蓝点“可连接”。还补齐了主机默认数据 SIM 槽位到虚拟 SIM 槽位的映射：
  主机 `slot0/subId1` → Find N 虚拟 SIM `slot1/subId1`，`mActiveDataSubId=1`，`ovnet1` 获得
  `192.168.250.254/24` 并通过 Android CONNECTED/VALIDATED，详情页真实显示绿色“已连接”。
  仓库不包含或分发任何厂商 APK。
- 原生 DFS 文件跨设备访问尝试因 C17 服务端依赖 PTC CoreService 而失败，未把失败实验代码并入
  发布模块；记录见 [docs/dfs-port-attempt.md](docs/dfs-port-attempt.md)。

## 仓库结构

```
coloros-vcomm-pad-port/
├─ README.md
├─ docs/
│  ├─ architecture.md       # 整体架构、状态机、hook 清单与踩坑记录
│  ├─ auto-connect.md       # 免手动连接：DBR -607 根因、重试修复与验证记录
│  ├─ bt-fallback.md        # BT(bt-vnet) 回退崩溃：createTunDev 缺失、兼容降级与验证记录
│  ├─ device-space-battery-reverse.md # 设备空间：C17 电量 PTC-only 逆向、隐藏电量与本地详情页
│  ├─ dfs-port-attempt.md   # 原生 DFS 移植失败记录：PTC CoreService 阻断
│  ├─ file-access-feasibility.md # 文件跨设备访问路线可行性评估
│  ├─ troubleshooting.md    # 排查实录：白名单/挂载隔离、旧版对照、共享恢复与详情页验证
│  └─ hybrid-jars.md        # 混合 bootclasspath / service jar 的构建方法
├─ lsposed-module/          # LSPosed 模块源码与构建脚本
└─ magisk-module/           # Magisk 模块脚本（模块资源需自行准备）
   └─ assets/README.md      # 需要从自有设备/固件提取的文件清单
```
