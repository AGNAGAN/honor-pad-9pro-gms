#!/system/bin/sh
# Single-run framework rescan + offline Play Store restore + HAware unblock + permission grant + hardening.
# Executed as uid=0; moves itself and gl_sdy into PID 1 root cgroups to survive `pkill -9 system_server`.
# Optional arg $1: callback Activity component to auto-relaunch during/after rescan (e.g. com.dytchem.rodgms/.MainActivity).
#
# CRITICAL SAFETY RULES:
# 1) Do NOT `kill -9 gl_sdy` (tearing down CVE-2026-43499 UAF sockets/fds can trigger kernel panic).
# 2) Do NOT run `setenforce 1` while `/data/local/tmp/gms_sys` (`shell_data_file`) is bind-mounted
#    over `/system/priv-app` and `/system/etc/permissions`; flipping SELinux to Enforcing causes
#    immediate access denials in system_server/installd/zygote and triggers a device reboot.

export PATH=/system/bin:/system/xbin:/product/bin:/vendor/bin

move_to_root_cgroup() {
  local pid="$1"
  [ -n "$pid" ] || return 0
  echo "$pid" > /sys/fs/cgroup/cgroup.procs 2>/dev/null || true
  for d in /dev/blkio /dev/cpuctl /dev/cpuset /dev/memcg /dev/freezer /dev/iolimit /dev/workingset; do
    [ -w "$d/cgroup.procs" ] && echo "$pid" > "$d/cgroup.procs" 2>/dev/null || true
  done
}

harden_port_34567() {
  iptables -C INPUT ! -i lo -p tcp --dport 34567 -j DROP 2>/dev/null \
    || iptables -I INPUT ! -i lo -p tcp --dport 34567 -j DROP 2>/dev/null || true
  ip6tables -C INPUT ! -i lo -p tcp --dport 34567 -j DROP 2>/dev/null \
    || ip6tables -I INPUT ! -i lo -p tcp --dport 34567 -j DROP 2>/dev/null || true
  iptables -C INPUT ! -i lo -p tcp --dport 34567 -j DROP 2>/dev/null \
    && ip6tables -C INPUT ! -i lo -p tcp --dport 34567 -j DROP 2>/dev/null
}

move_to_root_cgroup "$$"
for glp in $(pidof gl_sdy 2>/dev/null); do
  move_to_root_cgroup "$glp"
done
harden_port_34567 >/dev/null 2>&1 || true

CALLBACK_ACT="${1:-com.dytchem.rodgms/.MainActivity}"
LOG=/data/local/tmp/post_rescan.log
HIST=/data/local/tmp/rodgms_history.log
STATE=/data/local/tmp/gms_restore.state
LOCK=/data/local/tmp/gms_restore.lock

release_lock() {
  rmdir "$LOCK" 2>/dev/null || rm -rf "$LOCK" 2>/dev/null || true
}

if [ -f "$LOG" ]; then
  cp -f "$LOG" "$LOG.prev" 2>/dev/null || true
fi

set_state() {
  printf "STATE=%s\nUPDATED=%s\n" "$1" "$(date +%s 2>/dev/null || echo 0)" > "$STATE" 2>/dev/null || true
  chmod 644 "$STATE" 2>/dev/null || true
}

as_shell() {
  (echo u:r:shell:s0 > /proc/self/attr/current 2>/dev/null; exec /data/local/tmp/suid 2000 2000 "$@")
}

echo "=== POST_RESCAN START $(date) (pid=$$) ===" > "$LOG"
chmod 644 "$LOG" 2>/dev/null || true

if [ "${LOCK_HELD:-0}" = "1" ]; then
  if [ ! -d "$LOCK" ]; then
    echo "LOCK_MISSING (caller did not hold lease)" >> "$LOG"
    exit 1
  fi
  echo "LOCK_REUSED_BY_CALLER" >> "$LOG"
else
  if mkdir "$LOCK" 2>/dev/null; then
    date +%s > "$LOCK/ts" 2>/dev/null || true
    echo "LOCK_ACQUIRED" >> "$LOG"
  else
    ts=$(cat "$LOCK/ts" 2>/dev/null || echo 0)
    now=$(date +%s 2>/dev/null || echo 0)
    if [ $((now - ts)) -gt 180 ]; then
      rm -rf "$LOCK" 2>/dev/null || true
      if mkdir "$LOCK" 2>/dev/null; then
        date +%s > "$LOCK/ts" 2>/dev/null || true
        echo "LOCK_ACQUIRED_STALE" >> "$LOG"
      else
        echo "LOCK_BUSY" >> "$LOG"
        exit 1
      fi
    else
      echo "LOCK_BUSY" >> "$LOG"
      exit 1
    fi
  fi
fi

rm -f /data/local/tmp/gms_net.state 2>/dev/null || true
set_state "RESCANNING"
if [ ! -f /system/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk ] \
   || [ ! -f /system/etc/permissions/privapp-permissions-google.xml ]; then
  echo "MOUNT_NOT_ACTIVE aborting before system_server restart" >> "$LOG"
  set_state "FAILED"
  echo "=== POST_RESCAN_FAILED $(date) (mount missing) ===" >> "$LOG"
  release_lock
  exit 1
fi

pkill -9 system_server
sleep 12

for i in $(seq 1 60); do
  if as_shell /system/bin/pm list packages -s 2>/dev/null | grep -q '^package:com\.google\.android\.gms$'; then
    echo "GMS_SYS_READY at $i" >> "$LOG"
    break
  fi
  sleep 1
done

# Wait until MagicOS netpolicy & ActivityManager services are actually responsive (instead of blind long sleep)
for i in $(seq 1 20); do
  if as_shell /system/bin/service call netpolicy 1003 i32 10223 i32 0 2>/dev/null | grep -q 'Result: Parcel('; then
    echo "NETPOLICY_READY at $i" >> "$LOG"
    break
  fi
  sleep 1
done
sleep 2

# Bring ROD GMS Helper back immediately so user sees live smooth progress instead of waiting on launcher
if [ -n "$CALLBACK_ACT" ] && [ "$CALLBACK_ACT" != "none" ]; then
  as_shell /system/bin/am start -n "$CALLBACK_ACT" --ez from_rescan true >/dev/null 2>&1 || true
fi

# Offline restore of cached updated Play Store split APKs (avoids slow online self-update after reboot)
VUPD="/data/local/tmp/gms_sys/vending_update"
if [ -f "$VUPD/base.apk" ]; then
  set_state "INSTALLING_PLAY"
  cur_vc=$(as_shell /system/bin/dumpsys package com.android.vending 2>/dev/null | awk -F= '/versionCode=/{print $2; exit}' | awk '{print $1}')
  cached_vc=$(cat "$VUPD/.version" 2>/dev/null || echo 0)
  if [ -n "$cached_vc" ] && [ "${cur_vc:-0}" -lt "$cached_vc" ]; then
    echo "OFFLINE_VENDING_RESTORE $cur_vc -> $cached_vc" >> "$LOG"
    total_sz=0
    for apk in "$VUPD"/*.apk; do
      [ -f "$apk" ] || continue
      sz=$(wc -c < "$apk" | tr -d ' ')
      total_sz=$((total_sz + sz))
    done
    if [ "$total_sz" -gt 0 ]; then
      sess_out=$(as_shell /system/bin/pm install-create -r -g -S "$total_sz" 2>&1)
      echo "$sess_out" >> "$LOG"
      sid=$(printf "%s" "$sess_out" | sed -n 's/.*\[\([0-9]*\)\].*/\1/p')
      if [ -n "$sid" ]; then
        ok_w=1
        for apk in "$VUPD"/*.apk; do
          [ -f "$apk" ] || continue
          sz=$(wc -c < "$apk" | tr -d ' ')
          bname=$(basename "$apk")
          if ! as_shell /system/bin/pm install-write -S "$sz" "$sid" "$bname" "$apk" >> "$LOG" 2>&1; then
            ok_w=0
            break
          fi
        done
        if [ "$ok_w" -eq 1 ]; then
          as_shell /system/bin/pm install-commit "$sid" >> "$LOG" 2>&1 || true
        else
          as_shell /system/bin/pm install-abandon "$sid" >> "$LOG" 2>&1 || true
        fi
      fi
    fi
  else
    echo "VENDING_ALREADY_UP_TO_DATE ($cur_vc >= $cached_vc)" >> "$LOG"
  fi
fi

set_state "UNBLOCKING"
UNBLOCK_OK=0
if /system/bin/sh /data/local/tmp/unblock_gms.sh >> "$LOG" 2>&1; then
  UNBLOCK_OK=1
fi

set_state "PERMS"
as_shell /system/bin/sh /data/local/tmp/grant_perms_shell.sh >> "$LOG" 2>&1 || true

if harden_port_34567; then
  echo "PORT_34567_LOOPBACK_ONLY" >> "$LOG"
else
  echo "PORT_34567_HARDEN_FAILED" >> "$LOG"
fi

echo "SELINUX=$(getenforce 2>/dev/null)" >> "$LOG"
if [ "$UNBLOCK_OK" -eq 1 ]; then
  echo "=== POST_RESCAN_DONE $(date) ===" >> "$LOG"
else
  echo "=== POST_RESCAN_FAILED $(date) ===" >> "$LOG"
fi
{
  printf "[%s] POST_RESCAN unblock_ok=%s selinux=%s\n" "$(date '+%Y-%m-%d %H:%M:%S')" "$UNBLOCK_OK" "$(getenforce 2>/dev/null)"
} >> "$HIST" 2>/dev/null || true
chmod 644 "$HIST" 2>/dev/null || true
if [ "$UNBLOCK_OK" -eq 1 ]; then
  set_state "DONE"
else
  set_state "FAILED"
fi
release_lock

if [ "$UNBLOCK_OK" -eq 1 ]; then
  rm -f /data/local/tmp/rod_needs_review.flag
  as_shell /system/bin/cmd notification post -S bigtext -t "Google 服务已恢复" "rod_gms_done" "GMS 挂载、Play 商店及网络放行已完成，可直接打开使用。" >/dev/null 2>&1 || true
else
  touch /data/local/tmp/rod_needs_review.flag 2>/dev/null || true
  chmod 644 /data/local/tmp/rod_needs_review.flag 2>/dev/null || true
  as_shell /system/bin/cmd notification post -S bigtext -t "Google 恢复需复查" "rod_gms_done" "框架已挂载，但网络放行或 Checkin 未完全通过，请打开 ROD GMS 助手查看日志。" >/dev/null 2>&1 || true
fi
if [ -n "$CALLBACK_ACT" ] && [ "$CALLBACK_ACT" != "none" ]; then
  as_shell /system/bin/am start -n "$CALLBACK_ACT" --ez from_rescan true >/dev/null 2>&1 || true
fi
