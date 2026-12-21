# 免手动连接：ONet DBR OAF 数据通道重试

> 适用版本：`com.mcode.onetfeat`（本仓库 `lsposed-module/src/com/mcode/onetfeat/Hook.java`）。
> 测试环境：被改造端 OPPO Find N（PEUM00，ColorOS 14 / Android 14），主机一加 13（PJZ110，ColorOS 17）。
> 修复只在被改造端的 LSPosed 模块内，主机不需要 Root、不需要安装模块、不需要任何配置改动。

## 1. 问题现象与复现

修复前：

1. 被改造端重启，保持亮屏（`enableWifiP2P` 要求亮屏）；主机亮屏、已插卡、移动数据与通信共享开启。
2. **不在主机上点击任何连接按钮。**
3. 被改造端能自动发现主机并完成 ONet 无感配对（BLE），`com.oplus.subsys` 的 DMTP 握手甚至能
   到达 `notifyVirtualCommEnabledChanged,call:true;data:true;sms:true`，也会自己创建 P2P GO
   （`DIRECT-...-OPPO Find N`）。
4. 但主机不会加入这个 P2P 组：被改造端 `P2pConnecter.getmP2pGoHasClient` 一直是 `false`，
   `VirtualDataSlave` 停在 `ShareConfirmWaitState` 直到超时断开，随后重试 `enableP2p`。
5. 此时去主机「互联 / 通信共享」面板手动点一次连接就能正常入组，所以表象看起来是
   「每次连接都必须在主机手动点一下」。

## 2. 根因：DBR 的 OAF 数据通道第一次初始化过早，失败后不重试

关键日志全部来自被改造端 `com.oplus.onet` 进程（`ONet.DBR_*` / `DC_*`）及 LSPosed 日志：

```text
# BLE 无感配对成功，ONet.LinkManager 触发 DBR 初始化
17:58:30.974 ONet.LinkManager : DBR_notifyDeviceConnected, and initChannel!
17:58:30.975 ONet.DC_DataChannelManager : initConsumerDataChannel
17:58:30.991 AF.SDK.BaseJobAgent  : Agent ID retrieved successfully for com.oplus.onet.datachannel.oaf.ConsumerDataAgent Agent ID:null
17:58:30.991 AF.SDK.BaseJobAgent  : ACCEPT_STATE_ERROR: 20001: Oplus Accessory Framework has died!! PeerAgent: null
17:58:30.992 ONet.DC_ConsumerDataAgent : onFindPeerAgentsResponse, no peer agent found, result=10004
17:58:30.992 ONet.DBR_LinkChannelManager : ConnectionEventListener errorCode=-102  message=peer agent not found
17:58:30.992 ONet.DBR_LinkChannelManager : endWithError, msg=*(10) not found, errorCode=-102
```

同一时间被改造端 Accessory 框架进程（`com.heytap.accessory`）记录：

```text
17:58:30.988 yAF.TPLog.FrameworkConnection: service record not found, agentImplClass = com.oplus.onet.datachannel.oaf.ConsumerDataAgent
```

此时 `com.oplus.onet` 的 AF SDK 尚未完成本地 Accessory 服务登记（其 `AccessoryManager sdk version`
初始化在数秒之后才出现），所以 `requestAgent` 拿不到本地 Agent，`findPeerAgents` 返回 10004。
`ConsumerDataAgent` 失败后只回调错误，DBR 也没有任何重试逻辑，`NeighborBase/TopologyBase`
一直为空。

之后 P2P GO 创建成功，ONet 要把 GO 信息发给主机时：

```text
17:58:37.581 ONet.AccessoryManager : getP2PGoMessage, ksc: ...
17:58:37.586 ONet.DataSyncManager   : sendMessage, to: *(6)FFBDE4, module:11003, type:11003
17:58:37.591 ONet.DBR_DbrClientManager : sendMsg with onetId, target dvdIds=List:[*(6)FFBDE4,], priority=96, msgType=81, linkType=-1
17:58:37.591 ONet.DBR_DbrProtocolManager : msgOptimizer, invalid case , onet is not existed in RouterBase or NeighborBase!
17:58:37.591 ONet.DBR_DbrProtocolManager : [DBR_TRACK] endWithError, msg= <HOST_DVD> errorCode= -607
```

即：`ONetAccessoryManager.getP2PGoMessage`（由 Accessory 框架返回 `wifip2p_info` 的 QR 报文）通过
`DataSyncManager.sendMessage(module=11003,type=11003)` → DBR `msgOptimizer` 发送；但目标主机
`<HOST_DVD>` 不在本机 DBR 的 `RouterBase/NeighborBase`，DBR 直接以 `-607` 拒绝，主机的 PTC/ONet
根本没有收到 P2P GO 信息，因此不会自动入组。

**为什么手动点主机有效**：主机面板点击走主机主动发起的 P2P/通信共享连接流程，不依赖被改造端这条
DBR `msgOptimizer` 消息，因而绕过了失败点。这不是主机缺少配置，也不需要在主机侧做任何修改。

**为什么重试能成功**：约 50 秒后被改造端 Accessory 框架与 ONet 的 AF SDK 服务记录已经就绪，
同样的 `requestAgent` 能够找到主机端 `app:unite.oplus.onet` 的 OAF Agent（主机侧
`RemoteDeviceId=<HOST_DVD>`，`mTransportType=2` BT）；随后 DBR 建链、互换 hello、加入
`NeighborBase`，P2P GO 消息即可正常送达。

## 3. 修复实现

在 `lsposed-module/src/com/mcode/onetfeat/Hook.java` 中新增 `hookOnetDbr()`，仅在
`com.oplus.onet` 进程加载时安装，使用标准 Java 反射 + Xposed API（不新增 `android.*` 编译依赖）：

1. Hook `com.oplus.onet.datachannel.oaf.ConsumerDataAgent.onFindPeerAgentsResponse([LPeerAgent;I)`：
   - 当返回值非 0 或 `peers` 为空时，取出当前实例的 `mDataChannelInfo` 和 `mDataAgentListener`；
   - 用单线程 `ScheduledExecutorService` 延迟再次调用静态方法
     `ConsumerDataAgent.requestAgent(Context, com.oplus.sdp.r8.c, com.oplus.sdp.s8.d)`；
   - 重试间隔从约 1.0 s 逐步增加，封顶 4 s；同一时间只保留一个待执行重试（600 ms 去重）；
   - `result=0` 且有 peer 时停止重试并清零失败计数。
2. Hook 内部类 `ConsumerDataAgent$a.onError(int,String)`：覆盖 Agent 创建阶段直接报错的路径，
   从其字段 `a`/`b` 取出 info/listener 后安排同样的重试。
3. 成功后不再做任何干预，之后由 ONet/DBR 自己的协议完成邻居合并、hello 交换、GO 信息发送与
   P2P/虚拟数据建立。
4. 日志有打印上限，避免对端一直不可达时刷日志；重试任务运行在应用进程的调度线程，安静等待。

## 4. 实测验证（Find N 冷启动）

环境：Find N 重启进入系统，保持亮屏；主机一加 13 全程**没有**任何手动点击，也没有重装/改动主机侧。
当时验证时模块安装后的 LSPosed 作用域：`com.oplus.onet`、`com.heytap.accessory`、`com.android.phone`、
`com.oplus.nas`、`com.oplus.subsys`。当前仓库还包含设备空间本地详情页，需要加入
`com.oplus.linker`（仅用于本地 UI 和电量缓存清理，不参与自动连接协议）。

| 时间（2026-12-20） | 被改造端日志 / 状态 | 说明 |
|---|---|---|
| 18:06:19 | 系统启动完成 | 新 `onetfeat.apk`（含 DBR 重试） |
| 18:08:03 | `AF.SDK.CentralManager: startPair ... name=***13` → `onPairSuccess` | 主机无感广播出现，ONet 自动配对 |
| 18:08:08–18:08:55 | `onetfeat: DBR agent retry #1..#16 in ...ms (result=10004/10002/1 ...)`；`DC_ConsumerDataAgent: no peer agent found` | DBR Agent 尚未就绪，hook 自动重试 |
| 18:08:59.354 | `onetfeat: DBR onFindPeerAgentsResponse result=0 peers=1` | Agent 找到对端 |
| 18:08:59.409 | `AF.SDK.BaseJobAgent: onServiceConnectionResponse`；`ONet.DC_OafDataChannel: onConnectionEstablished` | OAF DataSocket 连上主机 PTC DBR Agent |
| 18:08:59.413 | `ONet.DBR_LinkChannelManager: onConnected`；`storeConnectionResult, isConnect=true` | DBR 数据通道建立 |
| 18:08:59.421 | `ONet.DBR_NeighborBase: mergeNeighborTable ... directly add neighborProperty`；`NeighborTable={ onetId=*(6)FFBDE4, linkType=32, protocolType=1 }` | 主机进入 NeighborBase |
| 18:08:59.430 | `handleConnectEvent, try dispatch hello msg to *(6)FFBDE4` → 收到主机 hello、`isMerged=true` | DBR hello 握手完成 |
| 18:09:25.663 | `ONet.AccessoryManager: getP2PGoMessage, ksc: ...` → `DataSyncManager sendMessage ... module:11003` → `DBR_DbrProtocolManager: optimizedMsgCounter, onetId=... is found in NeighborBase` | P2P GO 信息正常走 DBR，**不再出现 -607** |
| 18:09:26.523 | `P2pConnecter: getmP2pGoHasClient return true`；`emptyClient is false` | 主机已作为 P2P 客户端自动入组，对端 P2P MAC `<HOST_P2P_MAC>` |
| 18:09:27.433 | `VirtualCommServiceState{mState=0, mPeerDeviceName='<HOST_DVD>', mConnectType=34, ...}` | 连接类型升级为 BLE+P2P |
| 18:09:27.456–27.464 | `P2pChannelSlave: p2p device connected changed! false->true`；`P2pMacAddressCheck result:true`；`VirtualDataSlave: transitionTo: destState=DataReadyState` | NAS 进入 DataReady |
| 18:09:27.65–27.74 | `DmtpClientSlave: recvMasterNetworkInfoUpdate`；`DataReadyRecvMasterNetworkInfo slot:1`；`setBindInfo ... ovnet1` | 获取主机网络信息并绑定 ovnet1 |
| 18:10:35 | `ip -o -4 addr`：`p2p0 192.168.49.1/24`、`p2p0 192.168.250.254/32`、`ovnet1 192.168.250.254/24`；`ip route show table ovnet1`：`default via 192.168.49.100 dev p2p0 src 192.168.250.254 mtu 1400` | 自动连接后的网络配置完整 |
| 18:13:24 | 主机侧休眠/停止共享后 `DistributedCommDev: invalidPeerCapability` → `onChannelDisConnected` | 主机省电行为，连接自然结束 |
| 18:15:20–18:15:28 | `onetfeat: DBR onFindPeerAgentsResponse result=0 peers=1/2` | 主机恢复后第二次连接自动重建 |
| 18:15:39.755 起 | `dumpsys connectivity`：`NetworkAgentInfo{network{109} ... ni{MOBILE[NR] CONNECTED extra: ovnet} ... firstValidated 583609 lastValidated 583609 ... lp{{InterfaceName: ovnet1 LinkAddresses: [ 192.168.250.254/32 ] DnsAddresses: [123.123.123.123, ...] ...}} ... VALIDATED ... NOT_SUSPENDED` | **第二次自动连接** 数据网络 CONNECTED 且 VALIDATED；ovnet1 已绑定地址、默认路由和 DNS |

说明：第一次连接期间 Find N 曾自动息屏，Android 把虚拟蜂窝网络短暂挂起为 `SUSPENDED`；主机恢复后
第二次自动重连（18:15:39）网络即进入 `CONNECTED` + `VALIDATED` + `NOT_SUSPENDED`。整个过程中
没有在主机上手动点击连接，也没有执行任何主机侧改动。验证基于 Find N 侧状态与日志（主机当前没有
adb 调试连接），但主机加入 P2P 组后产生的 MAC、P2P 客户端计数、DBR hello、DMTP 主叫 `setupDataCall`、
主机 LinkProperties 下发等均为双向协议证据。

## 5. 复现/排查命令

```sh
# 被改造端（root）观察 DBR/GO 关键事件
logcat -d -v time | grep -aE "DC_ConsumerDataAgent|DBR_LinkChannelManager|DBR_NeighborBase|msgOptimizer|getP2PGoMessage|sendMessage, to:.*11003|getmP2pGoHasClient return|DataReadyState|recvMasterNetworkInfoUpdate"

# LSPosed 模块日志中观察重试过程
F=$(ls -t /data/adb/lspd/log/modules_*.log | head -1)
grep -a onetfeat "$F" | grep -aE "DBR|retry"

# 自动连接后的验收
ip -o -4 addr show | grep -E 'p2p0|ovnet1'
ip route show table ovnet1
dumpsys connectivity | grep -aE 'ni\{MOBILE'
```

## 6. 边界与未包含的改动

- 修复只依赖被改造端 LSPosed 模块，不需要动主机；被改造端也**不需要**额外的 Magisk 脚本或 NAS/VCS
  重新打包。此前所有 pad14 组件保持原样。
- 代码里的类名 `com.oplus.onet.datachannel.oaf.ConsumerDataAgent` / `com.oplus.sdp.*` 来自当前
  ColorOS 14 Find N ROM；其他 ROM 混淆名可能不同，需要按日志中的 `DC_ConsumerDataAgent` /
  `service record not found` 重新定位。
- 主机必须处于亮屏/可广播且开启通信共享的状态；主机休眠时会停止广播或挂起/断开共享（本次
  18:13:24 的断开即主机侧行为）。唤醒主机后再次连接会自动完成，无需手动点击。
- 原先记录为「独立未修复」的 BT 回退崩溃（`DataChannelSwitcher` 息屏切到 `bt-vnet` 时调用本机
  不存在的 `IOplusNetworkCmdService.createTunDev`，导致 `com.oplus.nas` 抛 `NoSuchMethodError`
  崩溃重启）现已在同一 LSPosed 模块中通过 `hookNasBtFallback` 兼容处理：拦截 BT 切换/请求并
  保留 Wi-Fi P2P（含息屏保活），实测息屏超过 2 分钟不再崩溃且连接保持。详见
  [bt-fallback.md](bt-fallback.md)。旧框架上代价是不再使用真实蓝牙数据通道。
