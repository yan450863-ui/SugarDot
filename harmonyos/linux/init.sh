#!/bin/busybox sh
export PATH=/bin:/usr/bin:/usr/sbin:/sbin HOME=/root LANG=C LC_ALL=C PYTHONUTF8=1 PYTHONDONTWRITEBYTECODE=1
/bin/busybox --install -s /bin
mount -t proc proc /proc
mount -t sysfs sysfs /sys
mount -t devtmpfs devtmpfs /dev
exec </dev/ttyS0 >/dev/ttyS0 2>&1
stty -echo -onlcr
hostname sugardot
cd /work
: > input.txt
printf '\nSD:READY\n'
while IFS= read -r block; do
  case "$block" in
    +*) printf '%s' "${block#+}" >> /run/in; echo SD:ACK ;;
    input) base64 -d /run/in >input.txt; rm -f /run/in; echo SD:ACK ;;
    sh|python3|bash)
      base64 -d /run/in >/run/code; rm -f /run/in
      (ulimit -f 8192; timeout 40 "$block" /run/code) </dev/null >/run/out 2>&1
      rc=$?
      printf '\nSD:OUT:%d:' "$rc"
      head -c 24001 /run/out | base64 | tr -d '\n'
      printf '\nSD:END\n'
      rm -f /run/code /run/out ;;
  esac
done
