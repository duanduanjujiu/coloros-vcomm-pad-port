#!/system/bin/sh
IP=/system/bin/ip
while true; do
  if ! $IP link show ovnet1 >/dev/null 2>&1; then
    $IP link add ovnet1 type dummy 2>/dev/null
  fi
  $IP link set ovnet1 up 2>/dev/null
  if $IP -o -4 addr show dev ovnet1 2>/dev/null | grep -q '192\.168\.250\.254' \
     && $IP -o -4 addr show dev p2p0 2>/dev/null | grep -q '192\.168\.49\.1/24'; then
    $IP -o -4 addr show dev p2p0 | grep -q '192\.168\.250\.254/' || $IP addr add 192.168.250.254/32 dev p2p0 2>/dev/null
    $IP route show table ovnet1 2>/dev/null | grep -q 'default via 192\.168\.49\.100 dev p2p0' || $IP route replace default via 192.168.49.100 dev p2p0 src 192.168.250.254 mtu 1400 table ovnet1 2>/dev/null
  fi
  sleep 2
done
