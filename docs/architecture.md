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
- **手动入组原因**：被改造端 `com.oplus.onet` 向主机发 P2P GO 信息时 `DBR` 报
  `msgOptimizer ... not existed in RouterBase or NeighborBase`（-607），主机收不到自动入组请求，
  所以每次被改造端重启后需要在主机面板手动点一次连接。
