# 混合 JAR 的构建方法

ColorOS 14 平板端组件运行在手机上时，会调用一些手机系统 jar 里不存在的方法/接口/类，而整包替换
系统 jar 又会破坏手机端已有逻辑。因此采用：

> **以手机原 jar 为底，用 baksmali/smali 只补入平板端新增的类、接口或方法，再把重新生成的
> classes.dex 塞回原 jar（使用原 jar 作为 zip 模板，ZIP_STORED）。**

以下 jar 均为**你自有设备/固件中的厂商文件**，本仓库不包含它们，也不包含生成结果。

## 1. hybrid_oplus-framework.jar → /system/framework/oplus-framework.jar

- 基底：手机原 `oplus-framework.jar`。
- 补入（来自 ColorOS 17 平板端的 `oplus-framework.jar`）：
  - `com/oplus/telephony/TelephonyCallbackExt$NetworkRejectCauseListener`
  - `com/oplus/telephony/TelephonyCallbackExt$PollCsPsRegStateChgListener`
- 这两个接口是平板版 `com.oplus.nas` 注册监听时必需的。

## 2. hybrid_subsystem-framework.jar → /system/framework/subsystem-framework.jar

- 基底：手机原 `subsystem-framework.jar`。
- 补入（来自平板端 `subsystem-framework.jar`）：
  - `RadioManager` 缺失方法：`getLteCellInfo`、`registerForHstModeChanged`、
    `registerForServingCellInfoChanged`、`registerLteCellInfoChanged`、`registerMccChanged`、
    `sendDeviceStateExt`、`setArrearageCfg`、`setBackgroundSearch`、`setMicroMotionState`、
    `setOosCfg`、`setQrxlvminCfg`、`unregisterForServingCellInfoChanged`；
  - 类 `RadioLteCellInfo` 及其内部类 `RadioLteCellInfo$1`。

## 3. hybrid_oplus-subsystem-service.jar → /system_ext/framework/oplus-subsystem-service.jar

- 基底：手机原 `oplus-subsystem-service.jar`（保留手机版 telephony 与 `SubsysUtils` 等）。
- 合入平板端 `VirtualCommService` 相关类（VirtualCommChannelConsumer / Provider 等）；
  具体需要的类可按启动日志缺失项逐步补充。
- 注意：**不要整包替换**；整包替换手机端服务 jar 会导致 `SubsysUtils.isScreenOn` 等崩溃。

## 4. 通用操作步骤

1. 反编译：
   `java -jar baksmali.jar d -a 34 <base.jar> -o work/`（Android 14 用 API 34；其他版本对应调整）。
2. 从平板端同名 jar 中复制缺失的 smali 文件到 `work/`，或手工在目标类中补写方法（带原始签名）。
3. 重编译：`java -jar smali.jar a -a 34 work/ -o classes.dex`。
4. 以原 jar 为模板替换 `classes.dex`（Python `zipfile`：复制所有 entry，写入新的 `classes.dex`
   且保持 `ZIP_STORED` 或重新压缩均可；保持文件条目顺序与对齐可减少兼容问题）。
5. 通过 Magisk `post-fs-data.sh` bind mount 覆盖目标系统路径，无需重新签名（系统 jar 加载不校验签名）。

## 5. 其它厂商资源

- `pad14_NetworkAssistSys.apk` 或其它 APK 建议用 apktool/baksmali 只读分析；
  本项目通过 bind mount 原样挂载 APK，并用 tmpfs 屏蔽 `oat/` 以强制 ART 解释执行新 dex。
- `commcenterd_pad`、`subsys_daemon_pad` 为平板端原生二进制，直接 bind mount / 复制运行。
- `oplus-telephony-common.jar` 的补丁因机型而异，请保留你自有机型的原始备份。
