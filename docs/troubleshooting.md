# 排查实录：共享网络“又坏了”和详情页兼容（2026-12-21）

> 适用对象：Find N（ColorOS 14，Magisk + Zygisk Next + LSPosed）作为通信共享接收端，
> 一加 13（ColorOS 17）作为主机。本文只记录本机实际观察和可复现命令，不包含设备序列号或完整
> 设备标识；主机 DVD 请用你自己的值替换 `HOST_DVD`。这是实验记录，不是官方支持文档。

## 1. 症状和最重要的结论

表现：之前可用的共享网络、虚拟 SIM、Wi‑Fi P2P 都“又失效了”，模块反复重装、回滚旧版 E18、
重启主机和 Find N、清除 KSC 缓存都不能恢复。最后发现：

**Zygisk Next 的 `denylist-policy=whitelist` 使 `com.oplus.subsys` 脱离了 Magisk 挂载命名空间，
它看到的是原厂 `VirtualCommService.apk`，而不是 Magisk 模块绑定的 pad14 移植 APK。**

找不到类的旧模块日志、奇怪的 `SameAccountFlag=false`、原厂 `VirtualCommServiceImpl` 的行为，
以及“刚修好的网络过一夜又失效”，都可以由这一件事解释。修复不是再改一版 hook，而是让运行
`VirtualCommService` 的子进程重新看到移植组件，并让该视图跨开机保留。

> 一句话检查：`/proc/$(pidof com.oplus.subsys)/root/system_ext/priv-app/VirtualCommService/VirtualCommService.apk`
> 的大小是 **718561**（移植版）还是 **549340**（原厂版）？后者就是挂载被隔离了。

## 2. 如何确认子系统看到的是哪个组件

### 2.1 文件大小和挂载

Find N 上 shell 自己（UID 2000）看到的文件不一定是目标进程看到的文件；必须读目标进程的
`/proc/PID/root/` 或直接看日志里的类名。可以通过 `su -c` 执行一个放到
`/data/local/tmp/` 的小脚本：

```sh
P=$(pidof com.oplus.subsys)
echo "pid=$P ns=$(readlink /proc/$P/ns/mnt)"
stat -c '%s %n' /proc/$P/root/system_ext/priv-app/VirtualCommService/VirtualCommService.apk
stat -c '%s %n' /proc/$P/root/system_ext/framework/oplus-subsystem-service.jar
sha256sum /proc/$P/root/system_ext/priv-app/VirtualCommService/VirtualCommService.apk
```

本机正常（能加载移植组件）时应看到：

| 文件 | 正常看到的移植版 | 被隔离时看到的原厂版 |
|---|---:|---:|
| `VirtualCommService.apk` | 718561 B | 549340 B |
| `oplus-subsystem-service.jar` | 4656357 B | 4615038 B |
| `VirtualCommServiceLoader` 中的 `libPath` APK | 718561 B 的 pad 版 | 原厂 APK |

在 Find N 上 `vcomm_port` Magisk 模块把
`/system_ext/priv-app/VirtualCommService/VirtualCommService.apk` 和
`/system_ext/framework/oplus-subsystem-service.jar` 等路径 bind 到模块文件。
同一个文件在不同进程的 `/proc/PID/mountinfo` 中可能是不同 inode。

### 2.2 运行时类名：最容易误判的地方

两个名字很像，但不是同一个实现：

- 移植后的 pad14 APK：`com.oplus.virtualcomm2.VirtualCommService`，logcat tag 为
  `VirtualCommServiceLoader` 的 `cls = class com.oplus.virtualcomm2.VirtualCommService`，
  随后是 `VirtualCommService2: onLoad.`。旧 GitHub 模块里的 `allowConnect` 和 DBR/ONet
  修复都是针对这个实现。
- 原厂 Find N APK：`com.oplus.virtualcomm.VirtualCommService`（日志 tag `VirtualCommServiceImpl`）。
  它有 `mChannelController: com.oplus.virtualcomm.channel.VirtualCommChannelController`、
  `mEnableWifiP2P`、`mSimReady[]` 等字段，和移植版字段完全不同。

只读确认命令：

```sh
logcat -d -v time -s VirtualCommServiceLoader VirtualCommService2 VirtualCommServiceImpl | tail -40
su -c 'F=$(ls -t /data/adb/lspd/log/modules_*.log | head -1); grep -aE "allowConnect filter installed|allowConnect manager class found|runtime vcs methods" "$F" | tail -10'
```

- 正常旧版模块日志有 `allowConnect filter installed on class com.oplus.virtualcomm2.distributedcomm.p`
  和 `loadClass watcher installed ...`，并出现 `VirtualCommService2: onLoad.`。
- 被隔离时日志出现 `allowConnect manager class found=false svc=com.oplus.virtualcomm.VirtualCommService fields=mChannelController:...`，
  以及 `runtime vcs methods ... updateONetConnectState ... enableWifiP2PInner`；
  此时模块对 `virtualcomm2` 的 `loadClass` 监听和 allowConnect 过滤器根本没有命中。

**教训**：不要仅凭“类加载了/字段在”就认为环境已还原；要看实际 APK 来源和依赖的基类。
本次一度错误地继续针对原厂 `VirtualCommServiceImpl` 写实验钩子（强制
`enableWifiP2PInner(true)`、改 `mSameAccountFlag/mIsVerify/mSimReady`），虽然能手动拉起 P2P，
但这是基于错误运行时的补丁，不应发布。删掉隔离后旧 E18 自然恢复，说明老版网络逻辑并无回归。

### 2.3 老 GitHub 版本对照

本地发布克隆的 `origin/main` 为 `9b1a0c1`（“Fix Device Space host type and hide stale battery”），
另一个本地克隆 `origin/main` 为 `e3e6d90`（“Fix automatic host join and NAS BT fallback crash”，
浅克隆）。对比两版 `lsposed-module/src/com/mcode/onetfeat/Hook.java`：

- 从 `e3e6d90` 到 `9b1a0c1` **唯一改动是 98 行 Device Space 修复**（主机类型/隐藏电池），
  DBR retry、allowConnect、slot、BT fallback、virtual-modem hook 一字未改。
- 两版的联调代码都以 `com.oplus.virtualcomm2.VirtualCommService` 为目标；
  该代码在隔离时没有执行，旧版二进制的网络回归假设不成立。
- 远程 GitHub 当时不直接可达，本地 git 对象足以完成对比；不要为了“对照老版本”先重装旧版，
  先确认运行的环境是否对。

## 3. 谁把白名单策略改回去了

第一次执行 `/data/adb/modules/zygisksu/bin/zygiskd denylist-policy default` 后，重启后确实短暂恢复：
Find N 的 `com.oplus.subsys` 再次看到 pad14 的 APK，日志出现 `VirtualCommService2`，
旧 E18 的 `allowConnect filter` 也装上了。但下一次重启 Find N 后，
`/data/adb/modules/zygisksu/bin/zygiskd status` 又显示：

```text
denylist_policy:1
enforce_denylist:2
memory_type:1
linker:1
```

继续查 `/data/adb/YH/YH_YC/log/path_monitor.log`（“月虹一键隐藏”模块），每次都有关键行：

```text
[12:44:14] 检查 Zygisk Next Controller 状态
[12:44:14] 下发 Zygisk Next 设置: /data/adb/modules/zygisksu/bin/zygiskd
[12:44:15] Zygisk Next 设置命令已执行：denylist-policy=whitelist, enforce-denylist=just_umount, memory-type=anonymous, linker=builtin
```

因此：

1. `zygiskd denylist-policy default` 只是临时的，**任何重启后都可能被 YH_YC 的
   开机一次性任务重新设回 whitelist**；这不是 Zygisk Next 自己变的，也不是模块改动丢失。
2. 策略值保存在 `/data/adb/zygisksu/denylist_policy`（`1`=whitelist，`0`=default），
   权限/隐藏策略文件由 `zygiskd` 管理；有时 `su -c cat ...` 返回 Permission denied，
   用 `zygiskd status | grep denylist_policy` 更可靠。
3. 本机 `YH_YC` 没有在 UI/CLI 暴露 Zygisk 策略开关（CLI 只有 `--auto-status` 等自动任务），
   所以最稳妥的做法是让目标 UID 在白名单里，而不是和它在每次开机时抢写策略。

## 4. 最终修复：给系统 UID 1000 加入 Zygisk Next 白名单

先确认白名单实际使用的是哪张表：Magisk `mnt_ns=1` 时，Zygisk Next 的白名单使用
Magisk 数据库 `policies`（不是 `denylist` 表）：

```sh
magisk --sqlite "select uid,policy,until,logging,notification from policies where uid in (1000,1001,10107)"
```

本机此前 `uid=1001`（phone）和 `uid=10107`（onet）已有 `policy=2`，但 **1000 没有记录**。
`com.oplus.subsys`（以及查到的 `com.oplus.nas`、部分 settings 进程）就是 UID 1000。
执行的写入（原表为空，使用 `INSERT OR REPLACE` 不会破坏已有条目）：

```sh
magisk --sqlite "INSERT OR REPLACE INTO policies (uid,policy,until,logging,notification) VALUES (1000,2,0,1,0)"
```

写入后立刻重启 `com.oplus.subsys`（或下一次开机）即可生效：

```sh
kill -9 $(pidof com.oplus.subsys)
sleep 9
sh /data/local/tmp/inspect_ns.sh   # stat /proc/PID/root/... 应显示 718561
```

实测结果：

- 重启 Find N 后 `zygiskd status` 仍是 `denylist_policy:1`、`enforce_denylist:2`，
  但 `uid=1000|policy=2|until=0` 仍在 policies 表中，说明策略重置无法覆盖该白名单记录；
  `com.oplus.subsys` 的 namespace `mnt:[4026535013]` 看到的就是 718561/4656357 的移植组件。
- 旧 E18 日志恢复 `VirtualCommServiceLoader: cls = class com.oplus.virtualcomm2.VirtualCommService`、
  `VirtualCommService2: onLoad.`、`allowConnect filter installed`。
- 因此 **“刚找到的根因又出现了” 的直接原因是白名单策略又被 YH_YC 在开机时设回，
  而 UID 1000 不在白名单**。此后不再依赖临时改 default，而是把需要的 UID 持久加入白名单。

### 4.1 安全代价和回退

给 UID 1000 加白名单会放宽 root/模块隐藏范围：同 UID 的系统服务进程都会看到 Magisk 挂载。
仅在你的设备、你知道其代价时使用。可接受其他方案（关闭/移除 YH_YC 的开机 Zygisk 配置任务，
或换用不重置策略的隐藏方案）时，优先选择影响更小的那个。

回退命令（仅当该 UID 原本不在白名单时）：

```sh
magisk --sqlite "DELETE FROM policies WHERE uid=1000"
```

删除后白名单会再次隔离 subsystem，需要再添加或改策略；这不是一键修复。

> 不要把这一步写成“给 `com.oplus.subsys` 单独加白名单”：Zygisk Next 这里按 UID 判断，
> 1000 是所有共享该 UID 的进程一起生效。`com.android.phone`/`com.oplus.onet` 的 UID 本来就已存在。

## 5. 网络恢复过程与不要误判的观察

### 5.1 恢复成功的顺序

13 日间最终修复后的日志/状态（典型一次）：

```text
VirtualCommServiceLoader: cls = class com.oplus.virtualcomm2.VirtualCommService
VirtualCommService2: onLoad.
onetfeat: allowConnect filter installed on class com.oplus.virtualcomm2.distributedcomm.p
onetfeat: DBR onFindPeerAgentsResponse result=0 peers=1     # 由 E18 的 retry 机制补连
VirtualDataSlave: onOneSimLoadedChange true
VirtualDataSlave: transitionTo: destState=ShareConfirmState
DistributedCommDev: enableWifiP2P:true;isAllow:true
DistributedCommDev: start P2P.
ONet.AccessoryManager: getP2PGoMessage, ksc: ...
P2pChannelSlave: p2p device connected changed! false->true
VirtualDataSlave: transitionTo: destState=DataReadyState
DmtpClientSlave: recvMasterNetworkInfoUpdate
VirtualDataSlave: DataReadyRecvMasterNetworkInfo slot:1 value:detail
```

对应网络：

```text
gsm.sim.state = LOADED
p2p0   UP  192.168.49.1/24  192.168.250.254/32
ovnet1    192.168.250.254/24
ip route show table ovnet1:
  default via 192.168.49.100 dev p2p0 src 192.168.250.254 mtu 1400
 192.168.250.254 dev ovnet1 proto static scope link
dumpsys connectivity:
  NetworkAgentInfo ... ni{MOBILE[NR] CONNECTED extra: ovnet}
  Capabilities: ... &INTERNET&NOT_RESTRICTED&TRUSTED&NOT_VPN&VALIDATED...
  firstValidated / lastValidated 有值
```

查看命令：

```sh
su -c 'echo sim=$(getprop gsm.sim.state); ip -br addr | grep -aE "p2p0|ovnet"; dumpsys connectivity | grep -aE "NetworkAgentInfo.*extra: ovnet" | head -1; dumpsys wifip2p | grep -aE "curState=|mGroup " | head -3'
```

### 5.2 为什么“定时重试不行”和“又卡住”

- E18 模块的 DBR retry 是在 ONet 进程里延迟重新 `requestAgent`。开机初期 Accessory 插件
  `com.heytap.accessory.Plugin` 还没注册时，`onFindPeerAgentsResponse` 返回 `result=10004 peers=0`；
  等插件起来后再试，日志才出现 `result=0 peers=1`、`isMerged=true`、`is found in NeighborBase`。
  期间不要因为 UI 上暂时“未连接”就立刻杀掉或重启服务；**重启 `com.oplus.subsys` 会拆掉已建立
  的 P2P 组**，需要重新走全流程。
- 多次快速做 Find N 蓝牙关→开，会在 `VirtualDataSlave` 停在 `ShareConfirmWaitState`、本机虚拟 SIM
  还没加载（`onOneSimLoadedChange false`、`VirtualDataSlave: sim is not loaded!`）时打断时序；
  后来虚拟 SIM 才 `LOADED`，主机没有重发 P2P 请求，便一直等。观察到的成功案例是：挂载隔离修好、
  Find N 重启后先确认子系统已加载移植组件和 SIM `LOADED`，仅做一次正常重连（蓝牙关→开），
  随后 `getP2PGoMessage`、`DataReadyState`、`MOBILE[NR] VALIDATED` 依次出现。
- 当时每次 `VirtualCommServiceImpl` 日志里的 `SameAccountFlag: + false` 不代表字段是 false：
  实测字段 `mIsSameAccount=true mIsUser0=true mIsVerify=true`、`mForbidFlag` 从 4 变 0 后仍打印该行，
  它是变化量/比较日志，不是最终资格。不要被“+”或“false”误导改错方向。
- OAF 通道 `peer ksc invalid / -1102` 出现过多次，但主 DBR 在之后依然收发（`msgType=82` 等）。
  删除 Find N 的旧主机 KSC 记录后仍会重新生成且警告持续；它不是本次最终阻塞。日志中的
  `DataSyncManager no callback` 同理不能单独推出主通道失效。
- `curl --interface ovnet1` 或 `ping -I ovnet1` 超时/不通 **不能直接证明共享网络失败**：
  dummy `ovnet1` 的默认路由实际出口是 `p2p0`，源地址绑定在 `ovnet1` 的请求不一定走
  expected route。实测 `ip route show table ovnet1` 的默认网关 `192.168.49.100 dev p2p0`，
  `ping -I p2p0 -c 2 192.168.49.100` 可达。最终以 `dumpsys connectivity` 的
  `NetworkAgentInfo` 的 `MOBILE[NR] ... ovnet ... VALIDATED` 和路由为验收依据。
- 一加 13 必须亮屏、解锁并保持通信共享；主机休眠/断连会停止广播或挂起共享，
  `sim` 回到 `ABSENT`、P2P 消失是预期环境行为，不是 Find N 补丁丢失。
- 删日志守护/重装 OLC、清 KSC 数据库、彻底重启 Find N/一加 13 都不是根因修复；
  日志守护完整回滚后问题依旧，日志常开等环境因素不要当根因。此次恢复后没有重新安装日志守护，
  `stop_oplus_logging` 保持撤销。

### 5.3 建议的排障顺序

1. 读主机/Find N 是否亮屏、一加 13 是否连接共享；不要先动配对/密钥。
2. `zygiskd status` + `/proc/PID/root/...` 文件大小 + `VirtualCommServiceLoader` logcat 确认
   Find N 子系统用的是移植 `VirtualCommService2` 还是原厂 `VirtualCommServiceImpl`。
   若是原厂，查 `policies` UID 1000 是否在白名单；是则不要继续调 hook。
3. 确认模块日志是否 `allowConnect filter installed`、`DBR result=0 peers=1`。
4. 确认 `gsm.sim.state=LOADED`、`VirtualDataSlave` 状态和 P2P `GroupCreatedState`。
5. 最后才看 `ovnet` 的 `VALIDATED`、路由和实际网络；用 `dumpsys` 而不是只看 `ip addr` 的
   `UNKNOWN`/dummy 外观。

## 6. 设备空间详情页的排查与验证

### 6.1 为什么以前点击是空白

本机实测（13:09）：点击设备空间的一加 13 卡片，`dumpsys activity` 的
`topResumedActivity` 从 `com.heytap.mydevices/...DeviceCardHomeActivity` 变成
`com.oplus.linker/.host.container.activity.PluginControlPadPanelActivity`，截图仍只看到下层，
是旧的透明 Pad 面板。MyDevices `OPSynergyScannerImpl.c(deviceId)` 根据设备类型跳转：

- `DeviceType.PHONE(8)` → `PadDeviceServiceClient` → 绑定
  `com.oplus.padconnect/.devicecenter.SynergyDeviceService`；Find N 没有 `com.oplus.padconnect`。
- `PAD(10)` → `OpDeviceServiceClient` → Linker `DeviceManagerService.jumpToPanel` →
  `startPadPanel(deviceId)` → 插件 `ControlPadPanelActivity`（本机空白）。

因此 9 日版本“强制改 device_type=8”会使点击路由到不存在的 PadConnect，反而无法显示详情。
最终方案是不改主机类型、不依赖 PadConnect，在 Linker 自己的 `DeviceManagerService.startPadPanel`
入口拦截；`Hook.java` 仅当 `deviceId == HOST_DVD` 时 `param.setResult(null)`，让 Linker 主进程
调用 `HostDetail.show(context, HOST_DVD)`。Linker 有 `SYSTEM_ALERT_WINDOW=allow`，使用
`TYPE_APPLICATION_OVERLAY` 全屏层，不需要额外安装 APK/给 MyDevices scope。

### 6.2 状态和自动连接开关的实际来源

- 状态查询：`synergy_db`（SQLite）的 `synergy_device.deviceState`，本机 `2=在线`，`1=连接中`，
  `0/-1=离线`；HostDetail 每 1.5 秒只读查询一次，`device_id=HOST_DVD` 的行。
- 自动连接：Linker 主进程本来管理 `senseless_connection_switch`（`PcConnectSettingsUtils` /
  `DependSettingValueProxy`），底层由 `com.oplus.appplatform` 的 `AppSettingsProvider` 保存。
  官方 PC 设置开关会调用 `SenselessConnectionUtil.setAutoConnectState`，并发布
  `PadPanelDataBusHelper.publishDataBusMessage("isAutoConnect", "1"/"0")`。旧版 `ONet.apk` 含有
  `senseless_connection_switch` 字符串，说明该键也参与连接决策。
- HostDetail 通过 `ContentResolver.call(content://com.oplus.appplatform.settings/secure,
  "GET_secure"/"PUT_secure", "senseless_connection_switch", Bundle("value"="1"/"0"))` 读写；
  同时把 `synergy_db.device_property.isAutoConnect` 写为 1/0。默认值缺失时按官方 true。
  它**没有**另行调用主机的私有协议通知；没有验证主机端 UI 图标同步。

调试命令：

```sh
# 打开后检查页面是不是本地详情层（不是 MyDevices 原 Activity）
dumpsys window | grep -E 'mCurrentFocus' | head -2
# 官方设置值（应在点开关后变化）
content call --uri content://com.oplus.appplatform.settings/secure --method GET_secure --arg senseless_connection_switch
# Linker 数据库属性（root；只读快照要同时包含 -wal/-shm）
sqlite3 /path/synergy_db "select property_value from device_property where device_id='HOST_DVD' and property_id='isAutoConnect'"
```

在本机验证时，关闭开关后系统设置读回 `value=0`、数据库 `isAutoConnect=0`，页面显示“已关闭”；
再开启后 `value=1`、`isAutoConnect=1`、页面显示“已开启”。返回按钮与系统 Back 均聚焦回
`DeviceCardHomeActivity`；`kill -9 $(pidof com.oplus.linker)` 后重新点卡片仍正常显示，说明 hook
由新主进程重新安装，页面不依赖已死的旧 Activity。

### 6.3 合并电量隐藏后的回归

最终模块还保留旧能力：在 Linker 主进程启动时从 `synergy_db.device_property` 删除 HOST 的两条
遗留电池属性 `batteryLevel_1280_1`、`batteryCharging_1280_2`，并 hook
`DeviceManagerService$binder$1.insertSynergyProperties` 阻止回填。它与详情页共存；已验证最终合并版：
`onetfeat-detail: opening host detail` 日志出现、focus 为 `com.oplus.linker`，详情截图正常；
操作前后 `gsm.sim.state=LOADED`、`ovnet1` 的 `MOBILE[NR] CONNECTED VALIDATED` 未丢失。

> 注意：测试时设备空间屏幕可能因横竖屏/字体/最近任务切换而重排；本次曾按旧坐标误点到“小米智能家居”
> 小组件。操作前先 `screencap` 看当前布局；最终截图是重排后点“一加 13”卡片所得，不是用固定坐标
> 假定布局永远相同。

## 7. 本地复现命令速查

```sh
# Find N，root shell（adb shell su -c 或推到 /data/local/tmp 的 .sh 更稳）
/data/adb/modules/zygisksu/bin/zygiskd status | grep -E 'denylist_policy|enforce_denylist|memory_type|linker'
magisk --sqlite "select uid,policy,until,logging,notification from policies where uid=1000"
P=$(pidof com.oplus.subsys); stat -c '%s %n' /proc/$P/root/system_ext/priv-app/VirtualCommService/VirtualCommService.apk
logcat -d -v time -s VirtualCommServiceLoader VirtualCommService2 VirtualCommServiceImpl | tail -30

# 网络状态与 dumpsys 证据
su -c 'echo sim=$(getprop gsm.sim.state); ip -br addr | grep -aE "p2p0|ovnet"; ip route show table ovnet1; dumpsys connectivity | grep -aE "NetworkAgentInfo.*extra: ovnet" | head -1'

# 模块日志中的关键行（文件名按实际日期时间取最新）
su -c 'F=$(ls -t /data/adb/lspd/log/modules_*.log | head -1); grep -aE "onetfeat-detail|Device Space battery|allowConnect filter|DBR onFindPeerAgentsResponse result=0|DBR agent retry #" "$F" | tail -40'

# 只读看 Linker 状态（避免带 -wal 的旧主库误读）
su -c 'cp /data/user/0/com.oplus.linker/databases/synergy_db* /data/local/tmp/dbq/; chmod -R a+rX /data/local/tmp/dbq'
```

Windows/PowerShell 在 `adb shell "su -c '...'"` 中会吃掉 `$()`、引号和管道；复杂命令请写到本地
`.sh`、`adb push` 到 `/data/local/tmp/`，再 `su -c 'sh /data/local/tmp/xxx.sh'`。
不要用 shell 命令 `cat /system/...` 对照 `/proc/PID/root/...`；两者可能不是同一挂载视图。

## 8. 已排除或不要重复踩的坑（速览）

| 方向 | 观察 | 结论 |
|---|---|---|
| 重新安装/回滚旧 E18 模块 | 多次重装仍失败 | 不是模块版本回归；实际是运行时看到原厂 APK |
| 彻底回滚停止日志模块 `stop_oplus_logging` | 回滚并重启后仍失败 | 日志守护不是原因；诊断后保持卸载/回滚状态 |
| 重开主机、清主机连接缓存/重启 | 短暂改善或无效 | 不解决 subsystem 挂载隔离；主机需亮屏共享才能验收 |
| 清 Find N KSC 旧数据库 | 主机记录清零后重新生成、仍出现 `peer ksc invalid` | DBR 主通道仍能收发，不是最终阻塞；不要把它当唯一根因 |
| 给原厂 `VirtualCommServiceImpl` 加 `enableWifiP2PInner/mIsSameAccount/mIsVerify/mSimReady` 强制 hook | 可让 P2P 短暂建立但不断要求更多状态，且无法还原虚拟 SIM/数据全链路 | 这是对错误实现的实验补丁，已存档、不发布；恢复可见移植组件后旧 E18 足够 |
| 重启 `com.oplus.subsys` 验证 | P2P 组被拆，需完整重连；日志暂时回到 `mPeerDevices.0` | 不要当作检测失败；子进程重启后重新建立 P2P 需要时间 |
| 屏幕/键盘 locked | 主机 Doze/SIM 丢失、Find N 息屏 | 先保证两台解锁亮屏并连共享；不要归因给代码 |
| 直接读 `curl/ping` 到 dummy ovnet | 超时、无应答 | 路由实际经 `p2p0` 网关，以 `dumpsys connectivity` 的 `VALIDATED` 与路由为准 |

## 9. 与发布的关系

本文记录的是本机实测和失败尝试；发布到仓库的代码只保留最终需要的部分：

- 网络修复仍由 E18 风格的旧版逻辑提供（DBR retry + allowConnect + host allowlist + slot/BT 等）；
- 电量兼容只做遗留属性清理，不再把主机强制成 PHONE；详情页是本地 overlay；
- 对原厂 `VirtualCommServiceImpl` 的实验补丁与本机 dump、数据库、日志均不进入仓库；
- 未启用/恢复 `stop_oplus_logging` 模块；需要时按 `publish/find-n-stop-logging` 的说明单独处理；
- 仓库中的 `HOST_DVD`、`HOST_DVD_SUFFIX`、`TABLET_DVD_*` 均为占位值，按自己的设备填写后再构建。
