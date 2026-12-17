#!/system/bin/sh
i=0
while [ "$(getprop sys.boot_completed)" != "1" ]; do
  i=$((i+1))
  [ $i -gt 120 ] && exit 0
  sleep 1
done
sleep 2
cmd overlay enable --user 0 com.sakur.fct.capsule
