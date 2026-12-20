#!/system/bin/sh
MOD=/data/adb/modules/vcomm_port
STAGE=/data/local/tmp/vcomm_stage
rm -rf $MOD
mkdir -p $MOD/assets
cp -r $STAGE/assets/. $MOD/assets/
cp $STAGE/module.prop $STAGE/post-fs-data.sh $STAGE/service.sh $STAGE/ovnet_watch.sh $MOD/
chmod 755 $MOD/post-fs-data.sh $MOD/service.sh $MOD/ovnet_watch.sh
chmod 644 $MOD/module.prop
chcon u:object_r:vendor_configs_file:s0 $MOD/assets/vintf/*.xml
chcon u:object_r:system_file:s0 $MOD/assets/feature/*.xml
echo '--- build merged odm lib64 ---'
mkdir -p $MOD/odmlib_merged
cp -a /odm/lib64/. $MOD/odmlib_merged/
cp $MOD/assets/odmlib/* $MOD/odmlib_merged/
chmod 644 $MOD/odmlib_merged/*.so
chcon u:object_r:vendor_file:s0 $MOD/odmlib_merged
ls -Z /odm/lib64 2>/dev/null | awk 'NR>1{print $5, $NF}' > /data/local/tmp/odmlib_ctx.txt
while read ctx name; do
  [ -e "$MOD/odmlib_merged/$name" ] && chcon "$ctx" "$MOD/odmlib_merged/$name" 2>/dev/null
done < /data/local/tmp/odmlib_ctx.txt
chcon u:object_r:vendor_file:s0 $MOD/odmlib_merged/lib-virtual-modem-*.so $MOD/odmlib_merged/libprotobuf-cpp-lite-21.7.so $MOD/odmlib_merged/android.hardware.radio@1.*.so $MOD/odmlib_merged/vendor.oplus.hardware.communicationcenter-V*-ndk.so
rm -f /data/local/tmp/odmlib_ctx.txt
echo '--- verify ---'
ls -lZ $MOD/odmlib_merged/lib-virtual-modem-radio.so $MOD/odmlib_merged/android.hardware.radio@1.5.so $MOD/odmlib_merged/libprotobuf-cpp-lite-21.7.so
ls -lZ $MOD/assets/vintf/network_manifest_dsds.xml $MOD/assets/feature/oplus.feature.android.xml
du -sh $MOD/odmlib_merged
ls $MOD
rm -rf /data/local/tmp/vcomm_stage
