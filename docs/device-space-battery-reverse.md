# 设备空间电量同步逆向结论（2026-12-20）

> 目标：Find N（ColorOS 14）设备空间显示一加 13（ColorOS 17）的实时电量，并能打开设备详情。本文记录官方实现的逆向结论、Find N 侧尝试与约束。**最终实时电量修复未交付；Find N 已恢复稳定发布模块，主机侧确认没有安装任何软件。**
>
> **2026-12-21 更新：详情页已通过本地 overlay 交付，见第 10 节。** 第 9 节“强制改为 PHONE”的
> 中间方案已撤销（Find N 无 PadConnect）；当前 README 和仓库代码以第 10 节为准。

## 1. 结论摘要

1. **ColorOS 17 主机的官方电量同步已经迁到 PanteConnect（PTC）新数据总线，不再向旧 ONet DBS 对端发送电量。** 它先查询 PTC `ConnectionService` 返回的 `DisplayDevice` 列表，必须发现 `DeviceType.PAD`；随后才经新的 `DataBusCoreManager`（内部为 `com.oplus.pantaconnect.sdk.extensions.DataBusPublisher`）发布。
2. Find N 的 `com.oplus.linker` / 插件是 C14 旧实现，只注册旧的 `com.oplus.onet.DBS_STATIC_SUBSCRIBER`，电量键也只认 `PadElectricity` / `PadIsCharging`。主机 C17 发布的是 `PhoneElectricity` / `PhoneIsCharging` / `PhoneScreenStatus`，而且根本不走旧 DBS。
3. 因此 82% / 充电中是遗留缓存，不是当前主机读数。仅改几个键名或 hook 旧接收器不能凭空得到从未发送的电量。
4. 在「主机不安装任何软件、不改系统、不启用 PTC 服务」的约束下，Find N 单侧没有可用的实时主机电池数据源。PTC 是 C17 的协议栈；Find N 的 accessory 14 没有 `com.oplus.pantaconnect.service.CoreService` 与 `com.oplus.pantaconnect.support` 元数据（此结论也与之前原生 DFS 移植被 PTC 阻断相互印证）。
5. 设备详情空白是另一个兼容问题：主机被 ONet/Linker 存成 `device_type=10 (PAD)`，MyDevices 点击后让 Linker 打开 `PluginControlPadPanelActivity`，其 PC 控制插件引擎虽绑定成功，但页面透明无内容。中间曾尝试把类型纠正为 8，但该路径在 Find N 上依赖不存在的 PadConnect；最终撤销类型改写，改用第 10 节的本地详情页。

## 2. 逆向前提：从双端实际文件对照

- Find N（C14）：`com.oplus.linker` 14.x，`com.heytap.mydevices` 14.9.2，`com.oplus.onet` 14.14.60，`com.heytap.accessory` 14.3.57。
- 一加 13（C17）：`OPSynergy` 17.25.6，`MyDevices` 17.25.30，`com.heytap.accessory` 17.101.25。

只读拉取主机三个 APK 后本地反编译，没有在主机安装或写入应用。

## 3. C17 官方电量发送链

类：`com.oplus.linker.synergy.common.utils.PadPanelDataBusHelper`（主机 OPSynergy classes2.dex）。

### 3.1 电量事件入口

`sendPhoneBatteryOrPowerStatus(Intent)` → 协程 `PadPanelDataBusHelper$sendPhoneBatteryOrPowerStatus$1.invokeSuspend`：

- 从 `SynergyRepositoryDelegate.getSynergyDeviceInfoWithProperty()` 枚举在线设备，找可用的对端设备；读取对端属性 `isScreenOn`。
- 本机屏幕状态由 `Util.judgeScreenOn(context)` 获取；本机与对端屏幕都灭时记录 `Pad and device screen off, No need to send` 并返回。
- 收到 `android.intent.action.BATTERY_CHANGED` 时取 `level`，调用 `publishDataBusMessage("batteryLevel_1280_1", String.valueOf(level))`。
- 收到 `ACTION_POWER_CONNECTED` / `ACTION_POWER_DISCONNECTED` 时发布 `batteryCharging_1280_2` 的 `"1"` / `"0"`。

### 3.2 关键门：只在 PTC DisplayDevice 列表里有 PAD 才发送

`publishDataBusMessage$lambda$14$lambda$13(String property, String value, List devices)`：

```text
if (devices == null) return;
for (DisplayDevice d : devices) {          // com.oplus.pantaconnect.sdk.connectionservice.connection.DisplayDevice
    if (d.getDeviceType() == DeviceType.PAD) {
        // 才构建 DataBusMessage 并发布
    }
}
```

该 `DisplayDevice` 来自 `com.oplus.pantaconnect.sdk.connectionservice.connection.ConnectionService`，是 PTC SDK 对象，不是 ONetDevice。Find N 没有 C17 PTC CoreService，不会出现在这个列表中，所以主机不会创建/发送电量消息。

属性到协议键的映射：

| 官方属性 | 发出的旧式命名键 |
| --- | --- |
| `batteryLevel_1280_1` | `PhoneElectricity` |
| `batteryCharging_1280_2` | `PhoneIsCharging` |
| `isScreenOn` | `PhoneScreenStatus` |

### 3.3 新传输：DataBusPublisher（PTC）

`publishDataBusMessage$lambda$14$lambda$13` 最终调用 `DataBusCoreManager.publish("Oplus_PadConnect", json)`。

`DataBusCoreManager`（同为 OPSynergy classes2.dex）的 `publish(String,String)`：

- 按 topic 把 `DataBusMessageWrapper` 加到 `mPublishPadQueue` / `mPublishPcQueue` / `mPublishPhoneQueue` 等队列；
- `publishers` 为空时 `createPublisher(topic)`；
- `publishMsg(Topic)` 使用 `com.oplus.pantaconnect.sdk.extensions.DataBusPublisher.publishMsg(...)`。

这个类引用的都是 `com.oplus.pantaconnect.sdk.*`，没有旧 `com.oplus.onet.dbs` 的发送路径。C17 的新发送端不进入旧 ONet DBS，Find N 旧接收器自然收不到。

## 4. C14 Find N 接收端为什么停在旧值

### 4.1 Linker/MyDevices 数据库里的旧缓存

`/data/user/0/com.oplus.linker/databases/synergy_db`：

```text
synergy_device:
  <host>   一加 13        modelId=OPPO平板01  device_type=10  deviceState=2
  <tablet> 一加平板 2 Pro  modelId=OPPO平板01  device_type=10  deviceState=0
device_property(host):
  batteryLevel_1280_1    = 82
  batteryCharging_1280_2 = true
```

当时主机 `dumpsys battery` 实际为 94–97% 且充电。实验把主机系统读数临时改为 42%/放电并观察数分钟，Find N 的数据库与卡片均不更新，随后已 `dumpsys battery reset` 恢复真实值。

### 4.2 C14 插件只接受旧键

Find N `plugin_pcconnection` 的 `PadPanelDataBusHelper.handlePadPanelData(String key,String value)` 中：

- 仅 `PadElectricity` → `updateProperty(context, "batteryLevel_1280_1", value)`；
- 仅 `PadIsCharging` → `updateProperty(context, "batteryCharging_1280_2", ...)`；
- `PhoneElectricity` / `PhoneIsCharging` 是它作为旧手机角色**自己向外发布**时映射的键（`publishDataBusMessage$lambda$2`），不是它接收的键。

C14 `DataBusSubscriberBroadcastReceiver`（位于 `:multiscreen`，manifest 注册 action `com.oplus.onet.DBS_STATIC_SUBSCRIBER`）解析旧 DBS 广播，过滤的键也是 `PadElectricity` / `PadIsCharging`。C17 新发送端既不走旧 DBS，键名也变成 `Phone*`，两条都过不了。

### 4.3 为什么不能 Find N 单侧截获

- ONet 旧设备广告的自定义 Bundle：实测 `getCustomizedData()` 里只有 `onet_connect_is_senseless=true` 等旧字段，没有电量。
- ONet C14 的 `PantaDeviceManager` 类虽有 `batteryCapacity` 字段映射，但其 `getDeviceInfo` 只比较本机缓存，不能向远端查询；没有 PTC CoreService 时也没有远端 DisplayDevice 数据。
- 主机 C17 API `Publish` 只向 PTC 订阅者发布；不会因为 Find N 在旧 DBS 上请求而回退发送真实电量。

## 5. 设备详情空白

点击卡片的调用链（logcat）：

```text
mydevices[ui].CardEventDispatcher: dispatchOpJump: <host> go to op detail
mydevices[core].CoreOpDeviceAction: jumpToDetailPanel, deviceId: <host>, deviceType: PAD
OplusLog_DeviceKit: [SynergyDeviceManager] jumpToDetailPanel: <host>, 10
com.oplus.linker/.host.container.activity.PluginControlPadPanelActivity
OplusLog_app_shadow: loadPlugin: plugin-pcconnection
SynergyCoreManager: startEngine ... com.oplus.linker.synergy.castengine.engine.pc.PcCastEngineService
OplusLog_app_pc: [ControlPadPanel_Activity] onEngineBindSuccess...
CastClientManager: registerDelegate / open bind
```

随后 `PluginControlPadPanelActivity` 的窗口获得焦点，但截图仍是下层 MyDevices 页面，说明窗口透明/无可见内容。原因是 host 在数据库里的类型为 PAD，走了 Pad 控制面板（PC 投屏/控制）路径，而不是手机设备详情。

启动时 Linker `DeviceManagerService$binder$1.updateDevice` 又从 ONet/插件收到的 `SynergyDeviceInfoInternal(...deviceType=10, modelId=OPPO平板01...)` 把主机类型写回 PAD。手动改数据库无效：停掉 Linker 后把 host `device_type` 从 10 改 8，再启动 MyDevices，Linker 立刻 overwrite 回 10。所以必须做进程内 hook，或让上游 ONet 把 host 报为 phone。

## 6. Find N 侧候选（未交付、未推送）

保存在 `.snap/ac/devspace/Hook.java.host-type-candidate`（实验模块，不在发布 APK/GitHub）：

1. 在 `com.oplus.linker` 主进程 hook `DeviceManagerService$binder$1.updateDevice` / `addDevice`：对 `deviceId == HOST_DVD` 的 `SynergyDeviceInfoInternal` 调用 `setDeviceType(8)`，日志 `corrected host device type 10 -> 8`。目标是让 MyDevices 将主机识别为手机并走真正的手机详情路径。
2. 在 multiscreen 插件 helper hook 中把新键 `PhoneElectricity` → `PadElectricity`、`PhoneIsCharging` → `PadIsCharging`。这只有在主机实际经旧 DBS 把新键发到 Find N 时才有效；静态逆向看 C17 新发送端只走 PTC，因此预计单独不能修电量。

候选未完成最终验证：最后一轮 Find N 单独重启后主机未被操作，主机屏幕关闭，ONet DBR `result=10004 peers=0`，没有重新建立可用于观察的链路。遵循「主机侧不要动」，没有再次唤醒/切换主机或安装组件。

## 7. 主机侧范围与清理

- 曾构建过一个仅上报电池的普通无 root APK（本地 `.snap/ac/batt_bridge`），但主机 `adb install` 返回 `Failure [-99]`，`pm list packages` 确认未安装。
- 遵循用户「主机侧不要动」后，已删除该本地 APK 源码目录；删除主机上诊断截图 `host_*.png`；恢复主机 `stay_on_while_plugged_in=0`；`dumpsys battery reset` 后真实读数已恢复（最后读取 91%，充电）。
- 主机仍为原厂系统应用，没有安装电池桥或任何新软件。
- 诊断期间主机曾重启一次用于清除卡住的发现状态；这不是持久改动，但属于本次操作，如实记录。

## 8. Find N 最终状态与下一步选项

- 已恢复稳定发布模块 APK：SHA-256 `E18AA88C933B62430BE8BB0929DEE7B507FD95C0E8E71E211EB32D56596D4A7B`。
- LSPosed scope 恢复原始五项：`com.android.phone`、`com.heytap.accessory`、`com.oplus.nas`、`com.oplus.onet`、`com.oplus.subsys`；实验 Linker/Panta/插件诊断不在设备上。
- 临时数据库已清；挂起日志抓取已停；`persist.sys.assert.panic=false`、`stay_on_while_plugged_in=0`。Find N 重启后没有操作主机，因此 DBR 尚在等待主机广播；SIM 已最终 `LOADED`。

在主机零改动前提下，实际可选：

1. **Find N 单侧部分修复**：部署 host `deviceType=8` 候选，验证手机详情页是否可打开；电量因数据源缺失，建议隐藏 82% 旧值而不是显示错误值（需再改 MyDevices 卡片渲染或清空旧 property 并阻止回填）。
2. **允许最小主机侧电量上报**（用户已拒绝，仅记录选项）：普通可卸载 APK，前台服务读取本机电池，通过现有 P2P 发给 Find N，Find N 注入原 Device Space 数据流。无需 root，但会在主机留下应用与通知。
3. 等官方在 Find N 上升级带 PTC CoreService 的 accessory/OPSynergy，或把此前 DFS 的整套 PTC 栈移植到 C14；成本与风险很高。

## 9. 中间结果：Find N 侧强制 PHONE 的尝试（已撤销，勿照做）

按用户要求“在 Find N 这边把详情修复，并隐藏电量显示”，仅部署 Find N：

- 最终兼容模块 APK SHA-256：`cbd4cc5cc57479309783c78e5b6c194b273352b758791ccd737be77c850e08a0`（本地 `.snap/lspmod/onetfeat.apk`，设备端哈希一致）。LSPosed scope 在稳定五项基础上只增加 `com.oplus.linker`；未加入 MyDevices，且没有任何主机端组件。
- 新代码只使用真实本地构建标识（发布仓库源码仍是脱敏占位模板，不能直接用于最终构建）。
- `hookDeviceSpaceFix`：在 Linker 主进程 hook `DeviceManagerService$binder$1.updateDevice/addDevice`，把主机设备对象的 `deviceType` 从 10 改为 8；启动时把已有 Room 记录 `device_type` 迁移为 8。21:03 实测日志：`DeviceManagerService compatibility hooks installed`、`normalized persisted host type to 8`。读取设备数据库确认主机记录已是 `device_type=8`、`deviceState=2`。
- 隐藏电量：同一启动迁移删除主机两条旧属性 `batteryLevel_1280_1`（82）与 `batteryCharging_1280_2`（true）；`insertSynergyProperties` hook 会拦截这两个字段回填。真实平板记录 `<真实平板标识>` 的字段不受影响。读取最终数据库确认主机只剩 `isAutoConnect/onet_modelId/padNoticeStatus/recent_bt_connect_device_id/same_account/share_network/share_network_enable`，两条电池属性均不存在。重启 MyDevices 后截图确认一加 13 卡片显示“已连接”，不再显示百分比或充电图标。

### 详情仍缺最后一个系统组件

类型改为 PHONE 后继续反编译 MyDevices 的详情路径：

```text
OPSynergyScannerImpl.c(deviceId)
  -> CoreOpDeviceAction.j(deviceId, DeviceType.PHONE)       // 记录 jumpToDetailPanel, deviceType: PHONE
  -> CoreOpDeviceAction.q(PHONE) = 8
  -> com.oplus.synergy.devicekit.b.i(deviceId, 8)
  -> PadDeviceServiceClient.r(deviceId, 8)
  -> bindService: com.oplus.padconnect / com.oplus.padconnect.devicecenter.SynergyDeviceService
  -> PadDeviceServiceClient$jumpToDetailPanel$1 -> aa.q11.e(deviceId, 8)
```

旧类型 10 走 `OpDeviceServiceClient` → Linker Pad 控制面板（透明）；正确的手机类型 8 则完全依赖 **PadConnect** 的 `SynergyDeviceService` 来展示手机设备详情。Find N 作为手机硬件移植机没有安装 `com.oplus.padconnect`（`pm path` 无结果，系统分区也无该 APK）。

尝试把工作区已有的 C17 `PadConnect.apk`（17.4.15）作为普通数据应用安装到 Find N，安装被系统拒绝：`INSTALL_FAILED_SESSION_INVALID: Packages declaring osdk version do not match`；`--force-sdk` 同样失败，包未安装。没有从不可信第三方站点下载来源不明的旧版 APK。

因此当前交付为：**电量已隐藏（已验证）；主机类型已纠正为 PHONE（数据库已验证）并已消除 Pad 透明面板路由，但点击打开完整手机详情仍缺适用于 Find N C14 的 `com.oplus.padconnect` 组件。** 需提供可安装的 C14 PadConnect APK，或接受自建一个仅显示已知设备信息的 Find N 侧详情页作为替代。没有把“详情已打开”写成已验证结论。

## 10. 后续交付：撤销类型改写，使用 Find N 本地详情页（2026-12-21）

> 第 9 节的“强制 host type=8”只是中间试验，**已撤销**。类型 8 需要 PadConnect，Find N 上没有这个包；
> 保留旧类型 10 后，设备空间点击一加 13 卡片会进入本模块的本地详情页。下面记录最终实现与实测。

### 10.1 为什么撤销 device_type=8

`OPSynergyScannerImpl.c(deviceId)` 根据设备类型选择跳转：

- Phone（8）→ `PadDeviceServiceClient` → 绑定 `com.oplus.padconnect/.devicecenter.SynergyDeviceService`；
- 旧类型 Pad（10）→ `OpDeviceServiceClient` → `Linker` 自己的 `DeviceManagerService.jumpToPanel` →
  `startPadPanel(deviceId)`（原实现最终落到透明无内容的 Pad 面板）。

Find N 系统没有 `com.oplus.padconnect`，而工作区里的 C17 PadConnect 会因 osdk 不匹配拒绝安装。
因此强制类型 8 反而让点击没有可路由的目标。最终兼容模块保留 Linker 中的旧类型 10，不再在
`updateDevice/addDevice` 中改写类型，也不再执行 `UPDATE synergy_device SET device_type=8`。
**只保留电量清理**：启动时删除主机两条遗留属性，`insertSynergyProperties` 拦截回填；其他属性不动。

### 10.2 点击路由与本地详情页

实测 13:09 在 Find N 设备空间点击一加 13 卡片，当前页为 `com.heytap.mydevices` 的
`DeviceCardHomeActivity`，调用后 `topResumedActivity` 变成
`com.oplus.linker/.host.container.activity.PluginControlPadPanelActivity`，截图仍透出下层设备空间，
说明原 Pad 面板确实为空。插件进程中的实际 Pad Activity 是
`com.oplus.linker.synergy.ui.padpanel.activity.ControlPadPanelActivity`。

最终模块只在 `com.oplus.linker` 主进程拦截：

```text
DeviceManagerService.startPadPanel(String deviceId)
  -> before hook，仅当 deviceId == HOST_DVD
  -> param.setResult(null)        // 跳过原透明 Pad 面板，不启动 Activity
  -> HostDetail.show(context, HOST_DVD)
```

`HostDetail` 是模块自带的本地详情层，不是系统对话框：

- 以 `WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY` 全屏绘制；Linker 已有
  `SYSTEM_ALERT_WINDOW=allow`，不需要 ROOT 提权或 MyDevices scope。
- 背景与卡片为近黑/深灰，页面包含返回按钮、设备标题、连接状态卡、自动连接卡。
- 返回按钮与系统返回键调用 `removeViewImmediate`，回到下层设备空间；不写设备空间导航栈。
- 全屏层在 `com.oplus.linker` 主进程的 Looper 上每 1.5 秒刷新一次；离开页面移除回调。

### 10.3 连接状态从哪里来

详情页读取 Linker 自己的 Room 库：

```sql
SELECT deviceState FROM synergy_device WHERE device_id=HOST_DVD;
```

本机取到的值：`2` = 在线/已连接，`1` = 连接中，其余（`0`、`-1`、读取失败）= 未连接。
页面状态文字、绿/黄/灰圆点和连接通道由该值决定；已连接时显示“蓝牙 + Wi‑Fi 直连”，
未连接时通道显示“—”。这是设备空间本地状态，不是从主机额外读取的实时吞吐量。
来源类：`com.oplus.linker.devicemanager.DeviceManagerService`（状态写入）与 MyDevices/连接事件流。

### 10.4 自动连接开关已经接到官方设置

模块没有另造一份偏好设置。Linker 主进程已有：

```text
com.oplus.linker.synergy.util.PcConnectSettingsUtils.getAutoConnectState(Context) : int
com.oplus.linker.synergy.util.PcConnectSettingsUtils.setAutoConnectState(Context, int) : void
com.oplus.linker.synergy.wiseconnect.senseless.SenselessConnectionUtil.getAutoConnectState(Context) : boolean
```

底层键为 `senseless_connection_switch`，由 `com.oplus.appplatform.settings` 的
`AppSettingsProvider`（URI `content://com.oplus.appplatform.settings/secure`）保存。
官方 PC 设置页切换时调用 `SenselessConnectionUtil.setAutoConnectState`，并发布
`PadPanelDataBusHelper.publishDataBusMessage("isAutoConnect", "1"/"0")`；旧版 `ONet.apk` 也包含
`senseless_connection_switch`，所以这是实际生效的设置，不是只改 UI。

本地详情页直接调用官方提供方：

```text
GET_secure  senseless_connection_switch -> Bundle.value（"1"/"0"）
PUT_secure  senseless_connection_switch  Bundle("value" = "1"/"0")
```

同时更新 Linker 数据库中主机行的
`device_property.isAutoConnect`（`1`/`0`），使设备空间自身读取的属性与系统设置一致。
缺失值按官方默认 `true` 处理。注意：没有向主机发布新的 DataBus/连接通知，也没有验证主机端
UI 图标同步；主机端行为以实际是否重连为准，`auto-connect` 的既有逻辑仍可覆盖连接。

### 10.5 实测记录（最终合并版）

最终构建产物 SHA-256：`c18c2de8f5679d9b5bd3b817da86bfd70dca392a37da5c0cefca1f1c57bf96b2`（33221 B）。
构建源 = 旧稳定 E18 网络钩子 + 电量清理 + `HostDetail.java`；没有并入此前针对原厂
`VirtualCommServiceImpl` 的实验性 `enableWifiP2PInner/mIsVerify/mSimReady` 补丁（它们面向错误组件，已存档但不发布）。

| 检查 | 操作 | 结果 |
|---|---|---|
| 打开详情 | 设备空间点一加 13（坐标约 1560,500） | focus 变成 `com.oplus.linker` 的本地详情层，截图见下 |
| 显示内容 | 静态截图 + 1.5 s 刷新 | 标题“一加 13”，状态“已连接”，连接通道“蓝牙 + Wi‑Fi 直连”，开关为绿/开 |
| 关闭自动连接 | 点开关（约 1728,1025） | 页面“已关闭”，`GET_secure=0`，`synergy_db.isAutoConnect="0"` |
| 重新开启 | 再点开关 | 页面“已开启”，`GET_secure=1`，`isAutoConnect="1"` |
| 返回 | 返回按钮与系统 Back | 焦点回到 `com.heytap.mydevices/...DeviceCardHomeActivity` |
| Linker 重启 | `kill -9 $(pidof com.oplus.linker)` 后重开卡片 | `onetfeat-detail: Linker host detail hook installed`，页面仍正常，设置仍为开 |
| 网络回归 | 详情页操作前/后 | `gsm.sim.state=LOADED`，`p2p0 UP`，`ovnet1=192.168.250.254/24`，`MOBILE[NR] CONNECTED extra: ovnet`、`VALIDATED` 保持 |

查看最终 HTTPS 状态截图：`docs/images/device-space-oneplus13-detail.png`（开启）与
`docs/images/device-space-oneplus13-detail-off.png`（关闭）。截图中的绿色圆点来自
`deviceState=2`；实际验证时共享网络是 `p2p0` 上的 `ovnet1`（IP 192.168.250.254，路由默认
经主机 P2P 网关 192.168.49.100）。`ovnet1` 本身显示 UNKNOWN 是 dummy 网卡 + 静态路由方案的
已知表现，验收看 `dumpsys connectivity` 的 `NetworkAgentInfo`。

### 10.6 源码位置和限制

- `lsposed-module/src/com/mcode/onetfeat/Hook.java`：`hookLinkerHostDetail` 拦截主机 ID 的 startPadPanel；
  `hookDeviceSpaceFix` 只做电池清理，保留主机旧类型。
- `lsposed-module/src/com/mcode/onetfeat/HostDetail.java`：详情层、状态轮询、官方设置读写。
- 需要在 LSPosed 中给 `com.oplus.linker` scope；`com.heytap.mydevices` 不需要 scope，也不改它的 APK。
- 只在本机 Find N ColorOS 14.10.90 + 一加13 ColorOS 17 上验证。若 Linker 更新后
  `DeviceManagerService.startPadPanel` 或 `PcConnectSettingsUtils` 改名，需要按日志重定位。
- 详情页是本地覆盖层而非 Fragment，主 Activity 仍是 MyDevices；多窗口/分屏下覆盖层可能不按
  应用窗口裁剪，需继续打磨。没有实现实时主机电量、主机端开关图标同步、或从主机读回开关状态。
- 排查细节（白名单、DB 读取、时序、日志命令）见 [troubleshooting.md](troubleshooting.md)。
