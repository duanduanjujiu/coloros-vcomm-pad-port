# 模块资源清单（不随仓库分发）

本目录中的厂商文件受版权保护，**未包含在本仓库中**。请从你自有的设备与 ColorOS 14 平板固件中
提取并放到对应位置（目录结构如下）：

```
magisk-module/
├─ assets/
│  ├─ apk/
│  │  ├─ pad14_NetworkAssistSys.apk          # ColorOS 14 平板版 com.oplus.nas（含 VirtualDataSlave）
│  │  └─ pad14_VirtualCommService.apk        # ColorOS 14 平板版 VirtualCommService 插件
│  ├─ jar/
│  │  ├─ hybrid_oplus-subsystem-service.jar  # 手机原 jar + 平板端 VirtualComm* 类
│  │  ├─ hybrid_subsystem-framework.jar      # 手机原 jar + RadioManager/RadioLteCellInfo 补齐
│  │  └─ hybrid_oplus-framework.jar          # 手机原 jar + 两个 TelephonyCallbackExt 接口
│  ├─ patched/
│  │  └─ oplus-telephony-common.jar          # 按你的机型打过补丁的 telephony-common
│  ├─ bin/
│  │  └─ commcenterd_pad                     # ColorOS 14 平板版 commcenterd（AIDL DTMP 服务）
│  ├─ odmlib/
│  │  ├─ lib-virtual-modem-api.so
│  │  ├─ lib-virtual-modem-protos.so
│  │  ├─ lib-virtual-modem-qti-ims.so
│  │  ├─ lib-virtual-modem-radio.so
│  │  ├─ libprotobuf-cpp-lite-21.7.so
│  │  ├─ android.hardware.radio@1.0.so … @1.5.so
│  │  ├─ vendor.oplus.hardware.communicationcenter-V1-ndk.so
│  │  └─ vendor.oplus.hardware.communicationcenter-V2-ndk.so
│  ├─ vintf/
│  │  ├─ network_manifest_dsds.xml           # 手机原文件 + vircommslot1/2 fqname（可用 make_assets.py 生成）
│  │  ├─ network_manifest_ssss.xml
│  │  └─ device_manifest_communication_center_aidl.xml
│  └─ feature/
│     └─ oplus.feature.android.xml           # 仅 make_assets.py 输出；post-fs-data 不挂载它
├─ padbin/
│  └─ subsys_daemon_pad                      # ColorOS 14 平板端 virtual-modem 守护进程
└─ padlib/
   ├─ libmindroid-app.so
   └─ libmindroid-framework.so
```

说明：

- `install.sh` 会在安装时把 `/odm/lib64` 与 `assets/odmlib` 合并成 `odmlib_merged/` 并通过 bind mount
  覆盖 `/odm/lib64`。
- `oplus-telephony-common.jar` 为适配机型所需补丁（例如默认数据卡/短信相关）；不同机型补丁可能不同。
- `make_assets.py` 负责根据 `orig/` 与 `pad14/` 两个本地目录生成 `assets/vintf`、`assets/feature`、
  `assets/odmlib`。
- 三个 `hybrid_*.jar` 的构建方法见仓库根目录下的 `docs/hybrid-jars.md`。
