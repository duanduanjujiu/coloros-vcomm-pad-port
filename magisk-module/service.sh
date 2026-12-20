#!/system/bin/sh
MOD=/data/adb/modules/vcomm_port
LOG=/data/local/tmp/vcomm_port.log
{
  echo "===== service.sh $(date) ====="
  sleep 8
  TP=/data/local/tmp/vcomm_pad
  mkdir -p $TP
  cp $MOD/padbin/subsys_daemon_pad $TP/subsys_daemon_pad
  cp $MOD/padlib/libmindroid-app.so $MOD/padlib/libmindroid-framework.so $TP/
  chmod 755 $TP/subsys_daemon_pad
  chmod 644 $TP/libmindroid-app.so $TP/libmindroid-framework.so
  for p in $(ps -A | grep subsys_daemon_pad | grep -v grep | awk '{print $1}'); do kill -9 $p 2>/dev/null; done
  sleep 1
  LD_LIBRARY_PATH=$TP $TP/subsys_daemon_pad -l /odm/lib64/lib-virtual-modem-radio.so -i 0 >>"$LOG" 2>&1 &
  echo "vril-0 pid $!"
  LD_LIBRARY_PATH=$TP $TP/subsys_daemon_pad -l /odm/lib64/lib-virtual-modem-radio.so -i 1 >>"$LOG" 2>&1 &
  echo "vril-1 pid $!"
  sleep 6
  echo "daemons: $(ps -A | grep subsys_daemon_pad | grep -v grep | tr '\n' ' ')"
  p=$(pidof com.android.phone)
  if [ -n "$p" ]; then echo "restarting phone $p"; kill -9 $p; fi
} >> "$LOG" 2>&1

# --- emulate ColorOS ovnet netdev on kernels without ovnet driver (phone) ---
setsid /system/bin/sh /data/adb/modules/vcomm_port/ovnet_watch.sh >/dev/null 2>&1 < /dev/null &
