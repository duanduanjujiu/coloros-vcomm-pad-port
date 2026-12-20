# 文件跨设备访问可行性考察

> **2026-12-20 19:50 更新（路线 A 实测结论）**：主机 ADB 已连接并完成了原生 DFS 移植尝试。DFS 17.0.1 能在 Find N 上启动、识别主机并绑定本地服务，但其服务端依赖 ColorOS 17 的 PanteConnect CoreService（`com.heytap.accessory/com.oplus.pantaconnect.service.CoreService` 与 `com.oplus.pantaconnect.support` 元数据）；Find N 的 accessory 14 不具备该栈，强制开启能力后 `bind ptc failed` 并自行退出，主机 DFS 未被拉起。因此路线 A 在当前设备组合上**被 PTC 传输层阻断，不再是小 hook 可解决**；建议转路线 B。完整实验记录与证据见 [dfs-port-attempt.md](dfs-port-attempt.md)。

> 日期：2026-12-20。范围：在现有「Find N（被改造为平板角色，ColorOS 14）↔ 一加 13（主机，ColorOS 17）」通信共享链路之上，实现两台设备之间的文件浏览、读取、写入或传输。本文以静态分析和只读采集为主；探针期间在 Find N 的 `/data/local/tmp` 写入过 accessory APK 的临时副本与截图（并 `chmod 644`），用 root shell 启动过隐藏文件管理页面。**没有修改模块源码、系统分区、已安装应用数据或主机侧设置。**

## 1. 结论摘要

**技术上可行，而且有两条值得走的路，但它们的代价和体验完全不同。**

| 路线 | 体验 | 主机侧要求 | 技术确定性 | 工作量级（粗估） | 建议 |
| --- | --- | --- | --- | --- | --- |
| **A. 原生 DFS 跨设备文件管理** | 最接近 ColorOS 原生：在文件管理里直接浏览另一台设备目录、打开/下载文件 | 不需要 Root/新 App；可能需要主机上允许一次权限或打开开关 | **中**：两端都有真实原生组件，但主机 `com.oplus.dfs` 服务包尚未拿到分析，能否移植到 ColorOS 14 未验证 | 先花半天做 APK 获取与启动验证；若 API 兼容约 2–5 天；若需大量回填可能 1–2 周以上，甚至停在 PoC | **优先做低成本验证门；成功则体验最好** |
| **B. 自研伴侣 App，走现有 P2P IP** | 独立 App 或接入系统文件选择器（Find N 侧 DocumentsProvider），两向浏览/传输 | **需要在一加 13 上安装并授权伴侣 App**（无需 Root） | **中高，尚待网络准入实测**：IP/ICMP 直连已实测；主机对入站 TCP 的接受程度、监听后 Find N 能否连通尚未验证，其余是普通 Android 工程 | PoC 约 0.5–1 天；可用 MVP 约 3–5 天；稳定产品约 1–2 周 | **通过主机 listener 实测后，作为最快的可用功能路线** |
| C. 现成第三方文件服务器临时验证 | 用 FTP/SMB/WebDAV 客户端浏览主机指定目录 | 需在主机装第三方 App 并授权存储、保持前台 | 高 | 1 小时内可验证 | 仅用于快速验证网络与体验，不作为最终集成方案 |
| D. 原生 OAF `system:filetransfer` 单文件发送 | 类似“发送到附近设备”，接收端可能要确认；不是浏览 | 不需要 Root/新 App | 中低：协议/API 已识别，但未做发送实测 | 2–5 天探索 | 只适合作为“分享到主机”的补充能力 |
| E. OPSynergy `app:fileservice`（gRPC） | 面向 PC 的文件传输接口，没有目录浏览 RPC | — | 低：代码明确拒绝手机对端 | 不建议投入 | **不推荐** |

**建议顺序**：如果目标是把「文件跨设备访问」做成这个移植项目的原生能力，先拿到主机 `com.oplus.dfs` 做一次安装/握手验证；同时把路线 B 作为工程上最可控的备选，但其入站 TCP 可达性需先用主机 listener 实测。若目标是尽快让两台设备能互看/互传文件，先验证路线 B 的 TCP 连通性，通过后即可推进。官方「随身工作台」网页方案可作为零开发的临时替代，但它走云端，不属于本地链路能力。

## 2. 已有条件与实测事实

### 2.1 现有链路已实测 IP/ICMP 可达，TCP 入站尚未验证

2026-12-20 18:44 在不修改设备设置的情况下实测（ICMP/TCP 探针均由设备只读网络命令发出）：

- Find N 是 P2P Group Owner：`p2p0 = 192.168.49.1/24`；主机作为 P2P Client 位于 `192.168.49.100`，ARP 表可见，虚拟网络 `ovnet1 = 192.168.250.254/24` 与通信共享会话仍为 `CONNECTED + VALIDATED`。
- 从 Find N `ping -c 2 192.168.49.100`：2 发 2 收，0% 丢包，RTT 约 37.6–53.7 ms。
- **TCP 入站可达性尚未证实。** 从 Find N 用 `toybox nc -w 2 192.168.49.100 65000` 对主机未监听端口做探针时，第一次（stderr 被丢弃）约 57 ms 返回 `rc=1`；18:49 复核同一命令约 2062 ms 超时返回 `rc=1`，没有出现本机回环关闭端口时那种明确的 `Connection refused`（30 ms）。两次结果不一致，且没有抓包或主机侧监听，**不能认定收到主机 RST，也不能推断防火墙放行或监听后必能连接**。
- 该 P2P 链路本来就在承载通信共享的数据通道，息屏后 BT 回退修复会保持 P2P 存活，因此不需要再新建 Wi‑Fi Direct/BLE 连接。主机上的应用需要自己保持前台服务/网络可用，主机深度休眠仍可能中断。

因此，目前能确认的是：现有 P2P 链路上 **IP/ICMP 可达**，并不是“两台手机完全无法通信”。但主机对入站 TCP 的处理、加一个监听端后 Find N 能否连上是路线 B 的第一个 Go/No‑Go 门槛，需要主机临时 TCP listener 实连或抓包确认。

### 2.2 主机 ColorOS 17 实际暴露的相关原生服务

对之前抓到的主机 OAF/PTC 服务描述（`FrameworkServiceDescription`）和运行日志重新盘点，主机同时存在四套与文件有关的能力：

1. **`com.oplus.dfs` 分布式文件系统（最相关）**
   - 主机向 OAF 注册了 `dfs_p2p_job_provider.service1` → `DfsProviderJobService`（role 0）；
     `dfs_p2p_provider.service1` → `DfsProviderService`（role 0）与 `DfsConsumerService`（role 1）。
   - 主机 `com.heytap.mydevices` 查询功能开关 `com.oplus.dfs.fuyao_crossdevice_filemanager` 与
     `com.oplus.dfs.3rd_crossdevice_filemanager`，说明这是 ColorOS 17 的“跨设备文件管理”能力，而不是普通文件传输。
   - 主机 OAF 连接事件到达时，系统确实拉起过 `com.oplus.dfs` 进程；其启动日志包含
     `umountDfsFuse start`、启动 `ForegroundService`、申请 `android:manage_external_storage` 权限记录。
     它由 `com.heytap.accessory.platform.ServiceConnectionIndicationReceiver` 触发，随后在几秒后退出；
     当前没有看到主机与不支持的 C14 对端完成任何 DFS 文件会话。
   - DFS 名字里的 FUSE、provider/consumer、ONet 设备发现，都指向“远端目录像本地文件一样访问”，不仅是把文件复制过去。
2. **OAF `system:filetransfer`（通用 accessory 文件收发）**
   - 主机 `com.heytap.accessory` 17.101.25 注册了 provider/consumer 两个角色：
     `com.oplus.pantaconnect.transport.file.sender.FileProviderImpl` 与
     `receiver.FileConsumerImpl`。
   - 接收实现里能看到 `confirmRequest`、`REFF_PATH/FILE_PATH`、取消请求等逻辑，说明接收端有用户确认/路径选择环节；它面向单文件收发，不是远端文件系统浏览。
3. **OPSynergy `app:fileservice`（`com.oplus.linker`）**
   - 主机注册 `FileServiceProvider`（role 0）和 `FileServiceConsumer`（role 1）。
   - 这是 ColorOS 手机连接 PC 时的文件服务，详见 2.4，不适合作为手机对手机的首选。
4. **`system:streamtransfer`、`app:clipboardfileservice`、`app:oshare.*` 等**
   - 分别是投屏流、剪贴板文件/跨端剪贴板、O+ 互传/PC 代理等；没有看到可直接充当通用文件目录服务的接口。

### 2.3 Find N 上也已有比预期更多的原生基础

**A. 文件管理已内置 DFS 客户端与远程文件 UI，但缺 `com.oplus.dfs` 服务包。**

- Find N 的 `com.coloros.filemanager` 版本 16.12.2（比系统原装更新）的 DEX 内包含：
  - `com.oplus.dfs.IDfsService`、`IDfsService$Stub`、`IDfmServiceRemoteCallback`；
  - `com.oplus.dfs.service.DfsManager`，日志 tag 为 `DfsManager Client`，会绑定 action
    `com.oplus.dfs.AIDL_SERVICE`、包名 `com.oplus.dfs`，并读取 DFS 返回的 `FILE_INFO`、`REMOTE_DEVICE_ID`、存储大小/可用空间、远端设备名称等；
  - `getRemoteFileListInfo`、`listFileNames`、`openRemoteFile`、`downloadRemoteFile`、远程设备列表/远程搜索、下载服务、远端缩略图 Provider 等大量 UI/业务类。
- `DfsManager` 的关键字符串显示其行为：`Ready Start bind dfs service`、`init: dfs not installed, return.`、
  `dfs is running, no need bind again`、`remoteDfsP2PConnect`、`DFS service run with P2P`、
  `notify remote support` / `notify permission granted!` / `notify remote denied!`、
  `remoteDeviceType is same with local, return.`；并且通过 `oplus.hardware.type.tablet` 判断本机是 pad 还是 phone。
- 但 Find N 当前 **没有安装 `com.oplus.dfs`**：`pm path com.oplus.dfs` 报找不到，`pm list packages -u` 和
  `/system`、`/system_ext`、`/product`、`/my_product` 等常见 priv-app/app 目录均无 DFS APK。
- 作为非持久探针，18:46:45 用 root shell 直接启动了 Find N 文件管理的隐藏页面，并用 `screencap` 把截图写到 `/data/local/tmp/filefeas_remote.png` 后拉取核对：
  `com.oplus.filemanager.category.remotedevice.CategoryRemoteFileActivity`，页面可以打开；显示
  “设备已离线 / 请确保电脑上已运行 O+ 互联，授予相关权限，开启允许远程控制”，同时日志出现
  `FileManager::CategoryRemoteFileViewModel: getInitPathForRemote path from sdk is null`、
  `RemoteDeviceManager: RootPathResult(errorCode=5, rootPath=null, rootPathAlias=null)`。
  这证明客户端 UI 和远端路径入口确实存在，但当前后端初始化为空，页面无法拿到设备/根路径。
  探针后已返回桌面，没有改动文件管理数据。

> 注意：这个远程页面当前的离线文案指向 PC/O+ 互联，可能同时服务“手机访问 PC 文件”。但 DfsManager 中明确存在
> phone/tablet 类型判断、ONet 设备发现和 P2P DFS 逻辑，说明同一套 DFS 客户端也有设备对设备（pad↔phone）路径。
> 主机侧 `com.oplus.dfs` 是否接受“C14 伪装成平板”的 Find N，仍需拿到主机 APK 后实测，不能仅凭静态类名保证。

**B. OAF `system:filetransfer` 在 Find N 同样齐全。**

Find N `com.heytap.accessory` 14.3.57 注册了 `system:filetransfer` 的 role 0/1：
`com.heytap.accessory.file.sender.FileProviderImpl`（FTProviderService）与
`receiver.FileConsumerImpl`（FTConsumerService），并带有公开 API 类
`com.heytap.accessory.file.FileTransferManager`、`FileTransfer`（`send(PeerAgent, Uri/String)`、
`receive(...)`、`reject(...)`、`cancel(...)`、事件回调等）。主机 ColorOS 17 保留了同包的
`com.heytap.accessory.file.FileTransfer*` 客户端类，底层实现换成了 `com.oplus.pantaconnect.transport.file.*`。
这条路线不需要在 Find N 新造传输协议，但需要从 `com.heytap.accessory` 进程或通过辅助 App 取得 `PeerAgent`
并驱动 `FileTransfer`；接收端主机有确认逻辑，且只能传文件/目录打包，不是浏览。

**C. OPSynergy `app:fileservice` 两端也都有，但面向 PC。**

- Find N `com.oplus.linker` 14.10.90（OPSynergy.apk）内嵌 pcconnection 插件，注册
  `app:fileservice` role 0 `FileServiceProvider` 与 role 1 consumer；主机 ColorOS 17 同样注册这两个角色。
- 解包 Find N 插件可见 gRPC 服务 `FileService`，方法只有
  `createFile` / `deleteFile` / `openFile` / `readFile` / `writeFile`，消息为 `FileInfo`、`FileResult`、`FileData`、`FileStatus`。
  它能按给定路径打开、分块读写、创建/删除，但**没有列目录/搜索 RPC**；目录和文件列表是 PC 客户端自己的能力。
- `FileServiceConsumerImpl·onFindPeerAgentsResponse` 明确要求对端 `transportType == 1`，并拒绝
  `appName == "com.oplus.linker"` 或 `"com.oplus.synergy"` 的 peer；主机恰是 `com.oplus.linker`。
- `FileServiceConsumerImpl` 的发送路径在 OPSynergy 的 `SendFileActivity` 中用于手机向 PC 发送文件，
  `FileServiceImpl` 用于 PC 向手机写入；它是 PC 互联的专用通道，而不是手机↔手机通用文件系统。

### 2.4 为什么原生链路现在没有自动工作

- **主机**：本地服务表有 DFS，但对当前 Find N 动态公布的 `availableServices` 只有 46 个 profile，里面没有
  `dfs_*`；有 `app:fileservice`、`system:filetransfer` 等。DFS 在主机被连接事件唤醒后几秒退出，没有建立会话。
- **Find N**：没有 `com.oplus.dfs` 包可绑定；即使有，`DfsManager` 读到的硬件类型是 phone，而 DfsManager 的
  phone/tablet 分流只把 pad 当作跨设备文件管理的本端角色，当前并未进入可用状态。
- 也就是说，**缺的不是网络也不是账号连接，而是两端的原生角色协商和 Find N 侧的 DFS 服务实现**。

## 3. 各路线展开

### 路线 A：移植/补齐原生 DFS（最贴近“文件跨设备访问”）

**核心思路**：从一加 13 的 ColorOS 17 提取 `com.oplus.dfs`（APK、可能的 split、native lib、overlay/feature 配置），在 Find N 上以 Magisk 系统应用方式提供；必要时在 Find N 的 `com.coloros.filemanager` 或 `com.oplus.dfs` 进程中加 LSPosed 兼容 hook（强制 `oplus.hardware.type.tablet` 为 true、启用 `com.oplus.dfs.fuyao_crossdevice_filemanager` 等特性、回填缺失的 ONet/框架 API），再让文件管理进入远程设备页。主机侧只需保持现在的通信共享连接，不装 App、不 Root。

**有利证据**：

- 主机已有完整的 `com.oplus.dfs` 进程和 OAF DFS provider/consumer 注册；主机系统把文件权限交给了它（`manage_external_storage`）。
- Find N 文件管理已经带 DFS client 库与远程设备业务/下载/缩略图 UI；这不是要我们从零写协议。
- Find N 已是 Root + LSPosed，现有模块已经能改 `oplus.hardware.type.tablet` 类功能开关并让主机把它当 pad。
- DFS 明确存在 phone↔tablet 分流，两者设备类型不同；主机是 phone，Find N 伪装 tablet 符合它拒绝同类型对端的条件。

**关键未知（决定是否值得投入）**：

1. 当前主机没有 ADB 连接，无法拉取 `com.oplus.dfs` APK，因此不知道它的 minSdk/targetSdk、是否含 native FUSE daemon、是否依赖 ColorOS 17 才有的框架类/ONet API、是否有平台签名/白名单校验。
2. 主机完成 DFS 握手是否要求额外开关（如「跨设备文件管理」/同一 HeyTap 账号/主机确认弹窗）。DfsManager 字符串里有 `notify permission granted/remote denied`，很可能会在主机侧出现一次授权，未必完全无感。
3. Find N 的 `com.oplus.onet` 是 C14 版本，而 FileManager 16 / DFS C17 可能调用新 API；需要像移植 NAS 一样逐个 hook 兼容，工作量和稳定性未知。
4. DFS 的 FUSE/挂载/共享内存依赖 SELinux 域、系统权限、原生库 ABI；如果它要求在 C14 内核没有的驱动或新 HIDL/AIDL 服务，可能只能做到列表不能读写，甚至无法启动。
5. 即使 C17 APK 可安装，ColorOS 的签名/特权白名单可能拒绝；Magisk 可绕过文件系统位置，但不一定能绕过运行时签名/feature 校验。

**建议的 Go/No‑Go 验证门（按顺序）**：

1. 让一加 13 重新接 ADB（USB 调试授权或可行的无线调试），执行只读信息采集：`pm path com.oplus.dfs`、`dumpsys package com.oplus.dfs`、`ls -l /data/app/.../lib/arm64`、必要时拉 APK 和 split；同时查主机 feature 开关值。
2. 解包看 Manifest/provider、native lib、`oplus.hardware.type.tablet`/feature 依赖、minSdk 与目标 API。
3. 在 Find N 上以**可回退的 Magisk 模块**临时提供该包，先不改 system 分区；启动后只观察 `pidof com.oplus.dfs` 和 LSPosed/崩溃日志。
4. 若能起进程，给 `com.coloros.filemanager`（及 DFS 进程）做 Tablet/feature hook，打开隐藏远程页，看是否出现主机设备并出现主机授权提示。
5. 走通列表 → 读取/下载 → 写入/删除 → 重连/息屏保持。任何一步失败都能通过禁用模块恢复，不影响现有通信共享。

**工作量判断**：如果第 3 步进程能正常起且只是 feature/API 小差异，2–5 天级别可做出 PoC；如果 APK 大量依赖 C17 新框架/native 服务，可能需要 1–2 周以上且成功率下降。此时应果断转路线 B，不要陷入无限移植。

### 路线 B：现有 P2P 链路上的自研伴侣 App（工程上最可控，先验证 TCP 入站）

**核心思路**：不需要 ColorOS 私有协议。Find N 已经是 `p2p0` GO，主机有固定可见的 P2P IP（当前 `192.168.49.100`，实现时应动态发现/校验），直接在现有 P2P 上跑一个普通的安全文件服务。

一种具体架构：

```text
Find N（已有 Root/模块可不需要）                          一加 13（无需 Root）
┌──────────────────────────────┐                       ┌──────────────────────────┐
│ 文件管理/任意 App             │                       │ 伴侣 App（前台服务）       │
│  └─ DocumentsProvider（SAF）  │  HTTPS over p2p0      │  └─ HTTP/WebDAV/自研 RPC  │
│      └─ 客户端：列目录/流式读  │ ◄──────────────────► │      └─ 用户授权的目录     │
│         /上传/删除            │   192.168.49.0/24     │         （MediaStore/SAF） │
└──────────────────────────────┘                       └──────────────────────────┘
```

- **主机侧**：普通 APK，申请用户选定目录的持久 SAF 授权（或经用户明确同意的“所有文件访问”），前台服务绑定到 P2P 接口；只暴露用户选中的一个或多个目录，不暴露整个 `/sdcard`。主机 App 也可自带简单文件浏览 UI，反向访问 Find N 由 Find N 进程提供对等端点即可。
- **Find N 侧**：一个带浏览器 UI 的 App 就是 PoC；若做到“像本地文件一样访问”，注册 `DocumentsProvider` 后，系统文件管理、WPS、相册的打开/保存对话框都可直接浏览主机文件并流式读取/写回。无需替换系统文件管理，也不用改 NAS/ONet 协议。
- **可行性依据与待验证前提**：IP/ICMP 直连和 NAT/GO 地址已实测；但 TCP 入站是否到达主机应用尚未验证（见 2.1）。若主机临时 listener 能被 Find N 成功连接，剩余就是 SDK 级 Android 开发，工程确定性较高。不需要在主机装 Magisk/LSPosed，不影响现有通信共享；复用现有 P2P，息屏保活问题已由前一个修复覆盖（仍建议主机 App 前台服务防止主机侧休眠）。若测试发现 P2P client 的入站 TCP 被系统防火墙拦截且无法由普通 App 解封，则路线 B 需要改为由主机主动连接 Find N，或降级为不可选。
- **风险与设计约束**：
  - 主机必须安装并授权伴侣 App，这是产品取舍，不是技术障碍。ColorOS 17 对后台/FGS 和“所有文件访问”权限可能收紧，必须按分区授权并引导用户。
  - 必须做认证与加密：只在 `p2p0`/私有地址监听、首次配对二维码/PIN、token 绑定、HTTPS 或自研加密协议；不能明文开放 0.0.0.0，也不能任意路径穿越。只读/读写按用户选择目录授权。
  - P2P 地址/网关由 Wi‑Fi P2P 决定，虽然当前稳定为 `.49.1/.49.100`，实现需动态发现（ARP/邻居表、mDNS/UDP 广播或主机显示一次性码），不能硬编码。
  - 主机处于深度休眠/断开通信共享时，P2P 可能断开；需要明确“仅共享连接活跃期间可用”，或考虑主机 FGS 保活。
  - 吞吐未实测。P2P 链路现有通信共享 NAT 也在使用，但本地 App 直传不经过移动网络计费；大文件应流式分块，不读入内存。

**工作量粗估**：PoC（固定 IP + HTTP GET/PUT + token，两台设备可互传）约 0.5–1 天；可用 MVP（目录列举、断点/进度、前台服务、SAF 只读/读写、权限引导）约 3–5 天；处理异常、加密、配对、息屏/重连与文档约 1–2 周。相比路线 A，不依赖任何未拿到的厂商二进制。

### 路线 C：先用现成工具验证（只作为临时/PoC）

在一加 13 安装可信的开源文件服务器（例如局域网 FTP/SMB/WebDAV 服务），限定到 `p2p0` 或指定目录；Find N 用支持该协议的客户端访问 `192.168.49.100:端口`。可快速验证实际吞吐、息屏表现和 UX，再决定是否写自研 App。缺点是主机装第三方常驻服务、权限/安全边界由第三方决定，不适合作为本项目最终交付。

### 路线 D：原生 OAF `system:filetransfer`（适合“发送/接收文件”，不是浏览）

- 可研究在 Find N 的一个小工具里调用 `com.heytap.accessory.file.FileTransferManager` / `FileTransfer`（或通过 LSPosed 在 `com.heytap.accessory` 内暴露受控入口），先通过 `PeerAgent` 找到主机上的 `system:filetransfer` consumer，再 `send(Uri)`。
- 主机 C17 实现里有 `confirmRequest`，预计接收会在主机出现确认/保存位置选择，属于安全设计；不能保证全自动，也不提供目录枚举和随机读，只能整个文件传输。
- 适合做「分享到一加 13」的补充；若产品需求就是“把手机文件发给主机”，值得做一个小 PoC；若需求是“浏览/打开主机文件”，不应替代 A/B。

### 路线 E：OPSynergy `app:fileservice` 不适合

如 2.3C 所述，gRPC 协议只有按路径的 create/delete/open/read/write，没有列目录；Consumer 在发现阶段明确过滤 `com.oplus.linker`/`com.oplus.synergy` 对端，主机恰是 `com.oplus.linker`。需同时在 Find N 进程 hook 过滤、需要自己构造 gRPC/ICDF 调用、还要假定主机 provider 接受非 PC 设备，且最终仍无目录浏览。投入高、合法性和稳定性差，**不作推荐**。它属于 PC 互联的专用通道（OPPO 官方 ColorOS 16 宣传也把“从电脑管理手机文件”描述为 O+ Connect 的 PC 能力，见 https://www.oppo.com/en/newsroom/press/coloros-16-upcoming-global-unveil/#1 ）。

### 路线 F：官方「随身工作台」网页（零开发临时方案）

OPPO/一加账号有「随身工作台」（网页端访问本机）：在主机开启相关功能并确认登录后，用 Find N 浏览器登录同账号访问主机文件。它不经过本项目 P2P/ONet 链路，不 Root、不需要自研；但依赖公网与云账号，存在第三方云中转、权限与可用性由官方控制，不适合作为本地移植特性，只适合作为马上要用的临时替代。

## 4. 推荐决策

1. **先做路线 A 的 Go/No‑Go，成本很低**：拿主机 `com.oplus.dfs` APK/库并尝试起进程。这是最接近用户直觉的“文件跨设备访问”，且主机端已经有实际 DFS 实现，Find N 文件管理也已经内置客户端；如果 C17→C14 兼容性不太糟，收益最高。
2. **把路线 B 作为首选工程备选，但先验证入站 TCP**：它不依赖任何未掌握的主机二进制，IP/ICMP 可达已实测；但只有主机 listener 实连成功，才能把它视为可交付方案。验证通过后，即使 A 因签名/native/API 失败，B 也能实现两向浏览与传输。若用户能接受在一加 13 安装一个轻量伴侣 App，建议在主机恢复 ADB 后同时做 A 的 APK 验证与 B 的 listener 实连。
3. **不建议先做 D 或 E**：D 只是单文件发送且有主机确认；E 是 PC 专用、无目录 API 且被客户端显式过滤。
4. **下一步所需**：请把一加 13 用 USB 连接并打开 ADB（和之前抓 host 日志时一样）。这样我既可以只读提取 `com.oplus.dfs`、版本、native 库与 feature 配置，给出“可移植 / 需多少 hook”的实证判断；也可以在一加 13 上临时启动一个受控 TCP listener，从 Find N 实连验证路线 B 的网络准入。当前主机未连接 ADB，既拿不到 DFS APK，也无法做 listener 实测，这是本次结论的两个硬缺口。

## 5. 证据与限制声明

- 已验证：Find N↔主机的当前 P2P IP/ICMP 可达性（TCP 服务可达未验证）；主机 OAF 服务注册含 DFS、`system:filetransfer`、`app:fileservice`；Find N 文件管理含 DFS 客户端并能在 root 下打开远程文件页面；Find N 缺少 `com.oplus.dfs`；OPSynergy Consumer 的 peer 过滤和 RPC 集合；Find N accessory 的 filetransfer 类与公开 API。
- 未验证（因此相关工作量均为粗估，不是承诺）：Find N→主机入站 TCP 是否被允许、主机监听后能否连接；主机 `com.oplus.dfs` APK 在 Find N 上的实际启动与权限表现；主机是否向伪装平板开放 DFS 并要求用户确认；DFS 方案的吞吐、稳定性与息屏行为；自定义伴侣 App 在 ColorOS 17 主机上的后台保活与 SAF 授权体验；原生 filetransfer 实际发送是否成功。
- 本次探针的实际改动：从 Find N 拉取了 APK 到电脑分析；用 `cp`/`chmod` 在 Find N 的 `/data/local/tmp` 写入 `accessory_fn.apk` 临时副本；root 启动隐藏文件管理活动并把截图写入 `/data/local/tmp/filefeas_remote.png`，随后返回桌面。未安装/卸载应用，未修改系统分区、已安装应用数据、模块源码、主机侧设置或 GitHub 仓库内容。
