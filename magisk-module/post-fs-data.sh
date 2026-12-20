#!/system/bin/sh
# vcomm_port - tablet-side virtual modem trial module (post-fs-data stage)
MOD=/data/adb/modules/vcomm_port
LOG=/data/local/tmp/vcomm_port.log
say() { echo "$(date '+%m-%d %H:%M:%S') $*" >> "$LOG"; }
say "===== post-fs-data start ====="

if [ -d "$MOD/odmlib_merged" ]; then
  mount --bind "$MOD/odmlib_merged" /odm/lib64 && say "bind /odm/lib64 ok" || say "bind /odm/lib64 FAILED"
else
  say "odmlib_merged missing"
fi

for f in network_manifest_dsds.xml network_manifest_ssss.xml; do
  mount --bind "$MOD/assets/vintf/$f" "/odm/etc/vintf/$f" && say "bind $f ok" || say "bind $f FAILED"
done
mount --bind "$MOD/assets/vintf/device_manifest_communication_center_aidl.xml" /odm/etc/vintf/manifest/device_manifest_communication_center_hidl.xml && say "bind aidl cc manifest ok" || say "bind aidl cc manifest FAILED"

# NOTE: feature xml bind removed (pad file adds oplus.hardware.type.tablet -> launcher tablet layout / icon layout broken)

mount --bind "$MOD/assets/patched/oplus-telephony-common.jar" /system_ext/framework/oplus-telephony-common.jar && say "bind patched telephony jar ok" || say "bind patched telephony jar FAILED"

# replace phone commcenterd (HIDL compat) with pad commcenterd (AIDL DMTP service)
mount --bind "$MOD/assets/bin/commcenterd_pad" /odm/bin/commcenterd && say "bind pad commcenterd ok" || say "bind pad commcenterd FAILED"
setprop ctl.stop commcenterd
say "stop commcenterd (phone) done"
/odm/bin/commcenterd >>"$LOG" 2>&1 &
say "pad commcenterd pid $!"

# full pad14 interconnect: subsystem service jar (loader + VirtualCommChannelConsumer/Provider) + stock pad VirtualCommService plugin apk
mount --bind "$MOD/assets/jar/hybrid_oplus-subsystem-service.jar" /system_ext/framework/oplus-subsystem-service.jar && say "bind hybrid pad-subsys jar ok" || say "bind hybrid pad-subsys jar FAILED"
mount --bind "$MOD/assets/apk/pad14_VirtualCommService.apk" /system_ext/priv-app/VirtualCommService/VirtualCommService.apk && say "bind pad14 fixed VirtualCommService apk ok" || say "bind pad14 fixed VirtualCommService apk FAILED"
# mask prebuilt oat/vdex of the original phone apk so ART uses the pad dex
mount -t tmpfs tmpfs /system_ext/priv-app/VirtualCommService/oat && say "mask pad VirtualCommService oat tmpfs ok" || say "mask pad VirtualCommService oat tmpfs FAILED"

# add pad14 RadioManager HST/serving-cell stubs + RadioLteCellInfo to phone subsystem-framework.jar (boot classpath)
mount --bind "$MOD/assets/jar/hybrid_subsystem-framework.jar" /system/framework/subsystem-framework.jar && say "bind hybrid subsystem-framework jar ok" || say "bind hybrid subsystem-framework jar FAILED"

# add missing pad14 TelephonyCallbackExt listener interfaces to phone oplus-framework.jar (boot classpath)
mount --bind "$MOD/assets/jar/hybrid_oplus-framework.jar" /system/framework/oplus-framework.jar && say "bind hybrid oplus-framework jar ok" || say "bind hybrid oplus-framework jar FAILED"

# full pad14 NAS (com.oplus.nas): tablet-side VirtualData/Dmtp with CtrlChannelEnable + VerCode protocol
mount --bind "$MOD/assets/apk/pad14_NetworkAssistSys.apk" /system_ext/app/NetworkAssistSys/NetworkAssistSys.apk && say "bind pad14 NetworkAssistSys apk ok" || say "bind pad14 NetworkAssistSys apk FAILED"
mount -t tmpfs tmpfs /system_ext/app/NetworkAssistSys/oat && say "mask NetworkAssistSys oat tmpfs ok" || say "mask NetworkAssistSys oat tmpfs FAILED"

say "virtual-ril-daemons are started in service.sh (binder services must be ready)"
say "===== post-fs-data end ====="
