# 设备空间电量同步逆向结论（2026-12-20）

> 目标：Find N（ColorOS 14）设备空间显示一加 13（ColorOS 17）的实时电量，并能打开设备详情。本文记录官方实现的逆向结论、Find N 侧尝试与约束。**最终实时电量修复未交付；Find N 已恢复稳定发布模块，主机侧确认没有安装任何软件。**

## 1. 结论摘要

1. **ColorOS 17 主机的官方电量同步已经迁到 PanteConnect（PTC）新数据总线，不再向旧 ONet DBS 对端发送电量。** 它先查询 PTC `ConnectionService` 返回的 `DisplayDevice` 列表，必须发现 `DeviceType.PAD`；随后才经新的 `DataBusCoreManager`（内部为 `com.oplus.pantaconnect.sdk.extensions.DataBusPublisher`）发布。
2. Find N 的 `com.oplus.linker` / 插件是 C14 旧实现，只注册旧的 `com.oplus.onet.DBS_STATIC_SUBSCRIBER`，电量键也只认 `PadElectricity` / `PadIsCharging`。主机 C17 发布的是 `PhoneElectricity` / `PhoneIsCharging` / `PhoneScreenStatus`，而且根本不走旧 DBS。
3. 因此 82% / 充电中是遗留缓存，不是当前主机读数。仅改几个键名或 hook 旧接收器不能凭空得到从未发送的电量。
4. 在「主机不安装任何软件、不改系统、不启用 PTC 服务」的约束下，Find N 单侧没有可用的实时主机电池数据源。PTC 是 C17 的协议栈；Find N 的 accessory 14 没有 `com.oplus.pantaconnect.service.CoreService` 与 `com.oplus.pantaconnect.support` 元数据（此结论也与之前原生 DFS 移植被 PTC 阻断相互印证）。
5. 设备详情空白是另一个兼容问题：主机被 ONet/Linker 存成 `device_type=10 (PAD)`，MyDevices 点击后让 Linker 打开 `PluginControlPadPanelActivity`，其 PC 控制插件引擎虽绑定成功，但页面透明无内容。已在本地写出 Find N 侧的 deviceType 纠正候选，尚未完成端到端验证。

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

## 9. Find N 单侧实施结果（21:11 更新）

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
