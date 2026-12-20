# 架构与踩坑记录

## 1. 整体结构

被改造端（平板角色 / slave）上，本方案把以下系统组件替换或补齐为 ColorOS 14 平板端实现：

| 目标路径（bind mount） | 来源 | 作用 |
|---|---|---|
| `/odm/lib64` | 手机原库 + `assets/odmlib/*.so` 合并 | 提供 `lib-virtual-modem-radio` 等虚拟调制解调器库 |
| `/odm/etc/vintf/network_manifest_dsds.xml`、`network_manifest_ssss.xml` | 加 `vircommslot1/2` fqname | 声明虚拟 IRadio 服务名，让 RIL 能拿到 `vircommslotN` |
| `/odm/etc/vintf/manifest/device_manifest_communication_center_hidl.xml` | 平板端 AIDL manifest | 声明通信中心 AIDL 服务 |
| `/system_ext/framework/oplus-telephony-common.jar` | 打补丁版 | 适配本机型的 telephony 补丁 |
| `/odm/bin/commcenterd` | 平板版 `commcenterd_pad` | AIDL DTMP 服务（虚拟通信通道） |
| `/system_ext/framework/oplus-subsystem-service.jar` | `hybrid_oplus-subsystem-service.jar` | 手机原 jar 为底 + 平板虚拟通信类，保留手机版 telephony/SubsysUtils |
| `/system_ext/priv-app/VirtualCommService/VirtualCommService.apk` | `pad14_VirtualCommService.apk` | 平板端 VirtualCommService 插件；tmpfs 屏蔽 oat 强制用新 dex |
| `/system/framework/subsystem-framework.jar` | `hybrid_subsystem-framework.jar` | 补齐平板端需要的 RadioManager 方法与 `RadioLteCellInfo` |
| `/system/framework/oplus-framework.jar` | `hybrid_oplus-framework.jar` | 补齐两个 `TelephonyCallbackExt` 监听接口 |
| `/system_ext/app/NetworkAssistSys/NetworkAssistSys.apk` | `pad14_NetworkAssistSys.apk` | 平板端 NAS（com.oplus.nas），含完整 VirtualDataSlave 状态机；tmpfs 屏蔽 oat |

`service.sh` 在开机后启动两份 `subsys_daemon_pad`（`-i 0` / `-i 1`，对应两个虚拟 modem 槽位），
随后重启 `com.android.phone` 让其绑定虚拟 RIL。

## 2. LSPosed 模块（com.mcode.onetfeat）

`lsposed-module/src/com/mcode/onetfeat/Hook.java` 按包名分发不同 hook：

- **com.oplus.onet / com.heytap.accessory**
  - `OplusFeatureConfigManager.hasFeature("oplus.hardware.type.tablet") / "oplus.software.padconnect.support"` 强制返回 true；
  - `SenselessConnectionManager.e`：对真实平板 DVD 返回 false，其余放行；
  - `ONetAccountManager.getAccountMatchRelation` 强制返回 2（同账号匹配）；
  - `ONetCoreManager.getLocalDevice` 把 deviceType 改为 10（平板）；
  - `DeviceInfo.setConnectType` 限制在 1..63；
  - `ONetDevice.getDvdStr`：空值时填入主机 DVD；
  - `GenericServiceNative$GenericFwConnection.getLocalDeviceType` / `ba.d.d` 返回 10。
  - `com.oplus.onet.datachannel.oaf.ConsumerDataAgent.onFindPeerAgentsResponse` /
    `ConsumerDataAgent$a.onError`：DBR 的 OAF 数据通道初始化失败时延迟重新
    `requestAgent`，直到本机 Accessory 框架给出对端 agent（免手动连接的关键，见第 5 节）。
- **com.oplus.subsys**
  - `allowConnect` 过滤：`m0` 只放行主机 DVD，`d1` 强制放行主机、拒绝真实平板；
  - `ONetDevice.getDvdStr` 空值兜底；
  - 禁用 VirtualCommChannelProvider 的 provider 回调（避免本机被当成 provider）；
  - 每 4 秒调用 `VirtualCommManager.requestFindPeer()`；
  - `class com.oplus.sdp.*` 相关 DCP msg21 拦截等调试 hook（可按需删减）。
- **com.android.phone**
  - `OplusRilImpl.setVirtualServiceProxy`：从 ServiceManager 取 `vircommslotN`（HIDL radio@1.5）强制设为
    虚拟 radio proxy；取不到时清空 proxy 避免回落到真实基带；
  - `PhoneSwitcher.onEvaluate`：强制 `mIsSubInfoReady=true`；
  - `RIL.getRadioProxy` 后打印虚拟 radio 状态；
  - `OplusVmServiceStateOberser.sendCellInfoList` 节流（2 秒）。
- **com.oplus.nas**
  - `MasterSlaveNetworkInfoUpdate.getSlotId()` 映射：非 1 时返回 1（**解决 slot mismatch 的关键**）；
  - 旧版 `DmtpClientSlave` 的 CtrlChannelEnable(56) 兼容 hook（pad14 NAS 自带完整处理时可不用）。
  - BT 回退兼容（`hookNasBtFallback`）：拦截 `DataChannelSwitcher` 的 BT 切换、把 channel manager 的
    BT(2) 请求改为 P2P(1)、拒绝直接申请 BT `o7.a` 通道，并在息屏时保活仍在使用的 P2P
    （解决 Find N 缺少 `createTunDev` 导致的 NAS 崩溃，见第 6 节）。

## 3. 虚拟数据链路

1. 被改造端电话进程请求 `setupDataCall`（虚拟 SIM 在 slot 1），经 PadRadioService 与
   `com.oplus.nas` 的 `VirtualDataSlave` 进入 `ShareConfirmWaitState` → 经 DTMP 通知主机。
2. 主机 `VirtualDataMaster` 下发 `MasterSlaveNetworkInfoUpdate`（携带主机蜂窝 LinkProperties、
   数据通道地址、slotId 等）。主机当前数据网络的 slot 往往是 0，而被改造端虚拟 SIM 在 slot 1，
   `DataReadyState` 会判定 `networkInfo slot mismatch` 并等待 10 秒后返回失败（cause 4356）。
   hook 把 `getSlotId()` 映射为 1 后，`setCellNetworkInfo` 与 `dataReadyRecvSetupDataCall` 均通过。
3. 随后 `VirtualDataSlave` 用主机给的地址配置 `ovnet1`（`192.168.250.254/24`、网关、DNS 等），
   并向电话进程返回 setupDataCallResponse，Android 注册 CELLULAR 网络。
4. 主机侧 `setTrafficForward` 会执行 `ipfwdAddInterfaceForward p2p0,rmnet_data*` 与
   `enableNat p2p0,rmnet_data*`，使从 P2P 接口进入的流量经主机蜂窝出网。
5. 被改造端手机内核缺少 ovnet 驱动，无法创建真正的 ovnet 虚拟网卡，因此 `ovnet_watch.sh` 做三件事：
   - 用 `dummy` 类型创建同名 `ovnet1` 并 up，使 NAS 的 `setInterfaceConfig` 与 netd 绑定成功；
   - 给 `p2p0` 增加别名地址 `192.168.250.254/32`（让主机能 ARP 回包）；
   - 把 `table ovnet1` 的默认路由替换为 `via 192.168.49.100 dev p2p0 src 192.168.250.254 mtu 1400`。

## 4. 踩坑与工程细节

- **Magisk 的 `service.sh` 运行在 busybox sh 下**：busybox 的 `ip` 不支持 `table ovnet1` 这种表名，
  路由替换会静默失败；守护脚本中必须使用绝对路径 `/system/bin/ip`。这也是 `ovnet_watch.sh` 独立成文件、
  由 `service.sh` 用 `setsid /system/bin/sh ...` 拉起的原因。
- **`ovnet1` 路由表名由 netd 动态注册**：刚建链时表尚未出现，`ip route show table ovnet1` 会报
  `table id value is invalid`，待 netd 添加接口后（`/data/misc/net/rt_tables` 中出现 `ovnet1`）才能操作。
- **不能整包替换 `oplus-subsystem-service.jar`**：整包换成平板版会因缺少手机端适配的
  `SubsysUtils.isScreenOn` 等导致崩溃；`oplus-framework.jar`、`subsystem-framework.jar` 同理，
  只能用「手机原 jar + 补入平板端新增类/方法」的混合方式。
- **刷新 LSPosed 配置需要重启**：LSPosed 的守护进程 `lspd` 被脚本 kill 后不会自动复活，替换模块 APK
  或配置后直接重启设备最稳妥。
- **屏幕状态影响 P2P**：`enableWifiP2P` 要求屏幕点亮；亮屏时 `ShareConfirmWaitState` 固定选择通道 1（P2P）。
  验证时保持屏幕常亮，验证后可用 `svc power stayon false` 恢复自动息屏。
- **调试日志属性**：`persist.sys.assert.panic=true` 可以打开 NAS 的 `comm/s` 日志，但也可能触发系统
  「反馈工具箱」（com.oplus.olc）自动抓日志；调试结束请设回 `false`，必要时 `am force-stop com.oplus.olc`。
- ~~手动入组原因~~（已修复）：被改造端 `com.oplus.onet` 向主机发 P2P GO 信息时 `DBR` 报
  `msgOptimizer ... not existed in RouterBase or NeighborBase`（-607），主机收不到自动入组请求。
  根因是 DBR 的 OAF 数据通道在开机首次连接时初始化过早，失败后不重试；现由 LSPosed 模块重试修复，
  详见第 5 节和 [auto-connect.md](auto-connect.md)。

## 5. 免手动连接：ONet DBR 数据通道重试

### 5.1 现象

被改造端重启后，保持亮屏、主机亮屏且开启通信共享，不在主机上做任何点击。被改造端能自动发现主机并
完成 BLE 无感配对、DMTP 握手，也会自己创建 P2P GO（`DIRECT-...-OPPO Find N`），但主机始终不加入
这个 P2P 组；被改造端 NAS 的 `P2pConnecter.getmP2pGoHasClient` 一直为 false，数据通道停在
`ShareConfirmWaitState`，最终超时断开重试。手动在主机点一次连接则可立即入组。

### 5.2 根因链（实测日志）

1. 主机开始无感广播后，`com.oplus.onet` 在 BLE 层配对成功并回调 `onDeviceConnected`。
2. ONet 的 DBR 收到连接事件，立刻调用 `DbrClientManager.initChannel`，请求 OAF
   `com.oplus.onet.datachannel.oaf.ConsumerDataAgent`。
3. 此时 `com.oplus.onet` 进程的 Accessory 框架刚被唤起，本机 OAF 服务记录/Agent 尚未就绪，
   框架返回 `service record not found ... ConsumerDataAgent`；`findPeerAgents` 回调
   `result=10004, peers=0`，DBR 记录 `ConnectionEventListener errorCode=-102 message=peer agent not found`。
4. `ConsumerDataAgent` 失败后只上报错误，不会再次请求；DBR 的 `NeighborBase/TopologyBase`
   一直是空表。于是后续 `ONet.AccessoryManager.getP2PGoMessage` →
   `DataSyncManager.sendMessage(module=11003,type=11003)` → DBR `msgOptimizer` 查不到主机，
   报 `invalid case , onet is not existed in RouterBase or NeighborBase!` / `errorCode=-607`，
   P2P GO 信息根本没有发到主机。主机侧同样没有该邻居，收不到入组请求，自然不会入组。
5. 约 50 秒后本机 Accessory 框架及 ONet 的 AF SDK 服务记录才完全就绪；此时同样的
   `requestAgent` 可以成功。修复前没有任何代码会在这个时间点重试。

**为什么手动点击主机有效**：主机面板点击走主机主动发起的 P2P 连接流程，不依赖被改造端这条
DBR `msgOptimizer` 消息，所以能绕开失败点；这不是被改造端配置缺失，也不需要改主机。

### 5.3 修复实现（仅被改造端 LSPosed 模块）

`Hook.java` 的 `hookOnetDbr()` 在 `com.oplus.onet` 进程内 hook：

- `ConsumerDataAgent.onFindPeerAgentsResponse([LPeerAgent;I)`：当返回值非 0 或 `peers` 为空时，
  取出实例里的 `mDataChannelInfo` / `mDataAgentListener`，用单线程
  `ScheduledExecutorService` 延迟再次调用静态 `ConsumerDataAgent.requestAgent(Context, c, d)`；
- `ConsumerDataAgent$a.onError(int,String)`：覆盖 Agent 创建阶段直接失败的路径，同样安排重试；
- 重试间隔从约 1.0 s 起递增并封顶 4 s；同一时间只保留一个待执行重试（600 ms 去重），成功后停止；
  日志只打印前若干次，避免长期刷日志；
- 只使用 Java 反射/Xposed API，不引入 `android.*` 编译依赖，`lsposed-module/build.ps1` 无需改动。

重试成功时日志为 `onetfeat: DBR onFindPeerAgentsResponse result=0 peers=1`（失败期间为
`onetfeat: DBR agent retry #N in ...ms` 与 `onetfeat: DBR onFindPeerAgentsResponse result=10004 peers=0`）。
此后 DBR 走正常流程：`onServiceConnectionResponse` → `ConnectionEventListener onConnected` →
`mergeNeighborTable ... directly add neighborProperty` → 与主机互发 hello → `optimizedMsgCounter ... is found in NeighborBase`，
P2P GO 信息正常送达主机。

### 5.4 验证记录（2026-12-20，Find N 重启后全程未触碰主机）

| 时间 | 事件 |
|---|---|
| 18:06:19 | Find N 重启，安装的模块为含 DBR 重试的 `onetfeat.apk` |
| 18:08:03 | 主机一加 13 的无感广播出现，ONet 自动配对 (`onPairSuccess`) |
| 18:08:08–18:08:55 | DBR 请求 `ConsumerDataAgent` 连续失败 `result=10004/10002/1`，hook 自动重试 #1..#16 |
| 18:08:59.354 | 重试成功：`result=0 peers=1`，约 30 ms 后 `DC_OafDataChannel.onConnectionEstablished` |
| 18:08:59.413 | `DBR_LinkChannelManager onConnected`、`storeConnectionResult isConnect=true` |
| 18:08:59.421 | `NeighborBase.mergeNeighborTable ... directly add neighborProperty`，`NeighborTable={ onetId=*(6)FFBDE4, linkType=32, protocolType=1 }` |
| 18:08:59.430 | `handleConnectEvent, try dispatch hello msg to *(6)FFBDE4`；随后收到主机 hello 并 `isMerged=true` |
| 18:09:25.663 | `getP2PGoMessage, ksc: ...` → `DataSyncManager sendMessage to ...FFBDE4 module:11003` → DBR `optimizedMsgCounter ... is found in NeighborBase`，**不再出现 -607** |
| 18:09:26.523 | `P2pConnecter.getmP2pGoHasClient return true`（主机已作为客户端入组，对端 P2P MAC `<HOST_P2P_MAC>`） |
| 18:09:27.433 | VCS `VirtualCommServiceState{mState=0, mConnectType=34, ...}`（BLE+P2P） |
| 18:09:27.456 | NAS `P2pChannelSlave: p2p device connected changed! false->true`、`P2pMacAddressCheck result:true` |
| 18:09:27.464 | `VirtualDataSlave: transitionTo: destState=DataReadyState` |
| 18:09:27.653 | `DmtpClientSlave: recvMasterNetworkInfoUpdate`，`DataReadyRecvMasterNetworkInfo slot:1`，绑定 `ovnet1` / `192.168.250.254`，随后建立蜂窝网络 |
| 18:13:24 | 主机休眠/停止共享后 `DistributedCommDev: invalidPeerCapability` → `onChannelDisConnected`，链路自然结束 |
| 18:15:20–18:15:28 | 主机恢复广播后 DBR 再次 `result=0 peers=1/2`，无需重试即重建通道 |
| 18:15:39 | **第二次自动重连**成功：`dumpsys connectivity` 显示 `MOBILE[NR] CONNECTED extra: ovnet`，策略 `VALIDATED`、`NOT_SUSPENDED`，`InterfaceName: ovnet1`、地址 `192.168.250.254/32`、DNS 与默认路由均已下发 |

重启后同一会话持续到 18:13:24 主机侧休眠/挂起共享后才断开（属主机省电/通信共享自身行为）；主机恢复后
第二次连接同样自动完成并达到 `CONNECTED + VALIDATED`。全程没有在主机上手动点击连接，也没有主机侧改动。
重现步骤与更多原始日志摘录见 [auto-connect.md](auto-connect.md)。

## 6. BT（bt-vnet）回退兼容：避免 `createTunDev` 缺失导致 NAS 崩溃

### 6.1 问题

平板版 NAS 在息屏/空闲时由 `DataChannelSwitcher` 尝试从 P2P 切换到蓝牙 `bt-vnet` 数据通道以省电。
该通道在 `o7.a.b()` 中调用 ColorOS 新框架接口
`IOplusNetworkCmdService.createTunDev(String name, String remote, int mtu)` 创建设备 `bt-vnet` 的
TUN fd。Find N（ColorOS 14）的 `oplus-framework.jar` / `oplus-services.jar` 中根本没有这个方法
（只有 addDevMap/interfaceAddAddress 等旧接口），于是 `com.oplus.nas` 的 `VirtualDataService` 线程抛：

```text
java.lang.NoSuchMethodError: No interface method createTunDev(Ljava/lang/String;Ljava/lang/String;I)Landroid/os/ParcelFileDescriptor; in class Lcom/oplus/network/IOplusNetworkCmdService;
    at o7.a.b(SourceFile:12)            # createBtNetTun
    at o7.a.requireChannel(SourceFile:5)
    at o7.b.h(SourceFile:18)
    at o7.b.g(SourceFile:10)
    at com.oplus.nas.data.virtualdata.slave.channel.b.m(SourceFile:2)   # DataChannelSwitcher.f -> switchChannel(BT)
```

NAS 进程崩溃重启后虚拟 SIM/会话一起丢失，息屏就会断网；主机恢复后也需要重新走完整连接。该问题与
DBR -607 相互独立，但在修复 -607 后只要息屏约 55–60 秒就能稳定复现。

### 6.2 修复策略：旧框架上不进入 BT 路径，保留 Wi-Fi P2P

实测 Find N 的 NAS 运行在 `system_app` 域、uid 1000 但 `CapEff=0`，系统既没有 `createTunDev`
也没有可复用的 Java TUN 创建接口；强行补一个无功能的 TUN 只会让通道永久不可用。因此在
`Hook.java` 的 `hookNasBtFallback()` 里做兼容降级（只在 `com.oplus.nas` 进程安装）：

1. `com.oplus.nas.data.virtualdata.slave.channel.c.b(c)`：`DataChannelSwitcher` 的 BT 切换判定直接返回 false；
2. `o7.b.g(I)` / `o7.b.h(I)`：任何请求 BT(2) 的通道申请/切换都改为 P2P(1)；
3. `o7.a.requireChannel()`：最后一道保护，BT 子类直接拒绝，绝不执行 `o7.a.b()` 的 `createTunDev` 调用；
4. `P2pChannelSlave.disableP2p()`：当息屏定时器触发且通道仍在使用（`mEnableAction=true`）时跳过
   关闭 P2P，返回成功；正常释放通道（`mEnableAction=false`）仍执行原逻辑。

效果：NAS 的 `DataChannelSwitcher` 虽仍会因息屏发起 `switchChannel 2`，但被 hook 改写成
`requireChannel 1`，发现 P2P 已经 required 后直接返回成功，既有 P2P 链路、`ovnet1` 和虚拟蜂窝
网络保持不变，不会触碰缺失的接口。代价是旧框架上**不提供真正的蓝牙数据回退**（文档“已知限制”已说明）。

### 6.3 验证记录（2026-12-20，含修复前后对比）

- **修复前复现**：18:16:58 恢复自动息屏；18:17:53（约 55 秒后）`com.oplus.nas` pid 4921 在
  `o7.a.b → createTunDev` 抛 `NoSuchMethodError` 崩溃；新 pid 29304 启动后没有 P2P 地址、虚拟网络停在
  `CONNECTING`，连接丢失。
- **修复后冷启动**：18:24 安装新 `onetfeat.apk`（含 `hookNasBtFallback`）并重启；18:25:40 NAS 进程
  pid 4907 安装四个 hook（BT switch guard / BT→P2P coercion / BT refusal guard / P2P screen-off keepalive）；
  自动连接仍然成功（`p2p0 192.168.49.1/24`、`p2p0 192.168.250.254/32`、`ovnet1 192.168.250.254/24`，
  `MOBILE[UNKNOWN] CONNECTED extra: ovnet` + `IS_VALIDATED` + `NOT_SUSPENDED`）。
- **息屏复现测试**：18:28:21 强制 `KEYCODE_SLEEP`，保持息屏超过 90 秒（越过原 55 秒崩溃窗口）；
  18:29:18.695 DataChannelSwitcher 发起 `EVENT_START_IDENTIFY_APP_STATE → should be switched to BT channel →
  switch to BT channel`，`DataChannelSlave: switchChannel 2 / requireChannel 2` 后，LSPosed 日志记录：
  `onetfeat: NAS BT channel request coerced to P2P`，紧接着原生日志变为
  `requireChannelInner 1 → isRemoteSupportChlType 1,25 → data channel is already required! 1 →
  required channel return true → switchChannel over true`。之后 `VirtualDataSlave` 仍在
  `DataReadyState/DataShareState` 循环，`DmtpClientSlave: updateDataUsageToMaster rsp return 0` 持续成功。
- 整个息屏期间 **NAS pid 始终为 4907，无崩溃、无 `NoSuchMethodError`**，`p2p0`/`ovnet1` 地址保持。
- 18:29:53 唤醒亮屏后，状态为 `MOBILE[UNKNOWN] CONNECTED extra: ovnet`、`IS_VALIDATED`、
  `NOT_SUSPENDED`，虚拟 SIM 仍为 `LOADED`，会话未丢失。
- 18:30:17 再次强制息屏做长时间测试；18:31:14.142 `DataChannelSwitcher` 第二次发起 BT 切换，
  再次被改写为 P2P（`NAS BT channel request coerced to P2P → requireChannelInner 1 → data channel is already required! 1`）。
  截至 18:32:14（连续息屏约 2 分钟）NAS 仍为 pid 4907、无崩溃，且状态仍是
  `MOBILE[UNKNOWN] CONNECTED extra: ovnet` + `IS_VALIDATED` + `NOT_SUSPENDED`，地址与虚拟 SIM 保持。

更多日志与说明见 [bt-fallback.md](bt-fallback.md)。
