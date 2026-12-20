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
umask 022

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

# M7 v3: Distinguish standalone (no args OR arg=none) from App/root-on caller handoff (arg=activity).
# $# = 0 means bare call (standalone); $1 = "none" means root-on.sh standalone.
# App/root-on callers that already hold the lease must pass LOCK_HELD=1 + LOCK_TOKEN=<token>.
if [ $# -eq 0 ] || [ "${1:-}" = "none" ]; then
  STANDALONE=1
else
  STANDALONE=0
fi
CALLBACK_ACT="${1:-com.dytchem.rodgms/.MainActivity}"
LOG=/data/local/tmp/post_rescan.log
HIST=/data/local/tmp/rodgms_history.log
STATE=/data/local/tmp/gms_restore.state
LOCK=/data/local/tmp/gms_restore.lock
LOCK_GUARD="$LOCK.guard"
LOCK_STALE_SECONDS=180
LOCK_RESULT=""
LOCK_HEARTBEAT_PID=""
# Caller handoff (LOCK_HELD=1) must preserve the token even when the
# callback arg is "none" (root-on.sh passes `post_rescan.sh none` with
# LOCK_HELD=1 + LOCK_TOKEN): STANDALONE only describes the callback,
# it must not wipe a handed-off lease token.
if [ "$STANDALONE" -eq 1 ] && [ "${LOCK_HELD:-0}" != "1" ]; then
  LOCK_TOKEN=""
else
  LOCK_TOKEN="${LOCK_TOKEN:-}"
fi

set_state() {
  printf "STATE=%s\nUPDATED=%s\n" "$1" "$(date +%s 2>/dev/null || echo 0)" > "$STATE" 2>/dev/null || true
  chmod 644 "$STATE" 2>/dev/null || true
}

# Unified lock protocol: atomic guard-serialized mkdir, token ownership, 180s lease,
# heartbeat refresh (15s), token-checked release. Never remove a lock owned by
# another token; stale leases are only replaced while holding the short guard.
lock_acquire() {
  _token="$1"
  LOCK_RESULT="BUSY"
  _i=0
  while [ "$_i" -lt 5 ]; do
    _i=$((_i + 1))
    if mkdir "$LOCK_GUARD" 2>/dev/null; then
      chown 2000:2000 "$LOCK_GUARD" 2>/dev/null || true
      chmod 700 "$LOCK_GUARD" 2>/dev/null || true
      _guard_ok=0
      if printf '%s\n' "$_token" > "$LOCK_GUARD/token" 2>/dev/null; then
        _gnow_w=$(date +%s 2>/dev/null || echo 0)
        if printf '%s\n' "$_gnow_w" > "$LOCK_GUARD/ts.tmp.$$" 2>/dev/null \
           && mv -f "$LOCK_GUARD/ts.tmp.$$" "$LOCK_GUARD/ts" 2>/dev/null; then
          chmod 644 "$LOCK_GUARD/token" "$LOCK_GUARD/ts" 2>/dev/null || true
          [ "$(cat "$LOCK_GUARD/token" 2>/dev/null || echo '')" = "$_token" ] && _guard_ok=1
        else
          rm -f "$LOCK_GUARD/ts.tmp.$$" 2>/dev/null || true
        fi
      fi
      if [ "$_guard_ok" -ne 1 ]; then
        rmdir "$LOCK_GUARD" 2>/dev/null || rm -rf "$LOCK_GUARD" 2>/dev/null || true
        sleep 1
        continue
      fi
      if [ -d "$LOCK" ]; then
        _cur=$(cat "$LOCK/token" 2>/dev/null || echo "")
        _ts=$(cat "$LOCK/ts" 2>/dev/null || echo 0)
        case "$_ts" in ''|*[!0-9]*) _ts=0 ;; esac
        _now=$(date +%s 2>/dev/null || echo 0)
        if [ "$_cur" = "$_token" ]; then
          _now=$(date +%s 2>/dev/null || echo 0)
          if printf '%s\n' "$_now" > "$LOCK/ts.tmp.$$" 2>/dev/null; then
            chmod 644 "$LOCK/ts.tmp.$$" 2>/dev/null || true
            mv -f "$LOCK/ts.tmp.$$" "$LOCK/ts" 2>/dev/null \
              || rm -f "$LOCK/ts.tmp.$$" 2>/dev/null || true
          fi
          LOCK_RESULT="LOCKED_SAME"
        elif [ $((_now - _ts)) -lt "$LOCK_STALE_SECONDS" ]; then
          LOCK_RESULT="BUSY"
        else
          rm -rf "$LOCK" 2>/dev/null || true
          if mkdir "$LOCK" 2>/dev/null; then
            chown 2000:2000 "$LOCK" 2>/dev/null || true
            chmod 700 "$LOCK" 2>/dev/null || true
            _now=$(date +%s 2>/dev/null || echo 0)
            if printf '%s\n' "$_token" > "$LOCK/token" 2>/dev/null \
               && printf '%s\n' "$_now" > "$LOCK/ts.tmp.$$" 2>/dev/null \
               && mv -f "$LOCK/ts.tmp.$$" "$LOCK/ts" 2>/dev/null; then
              chmod 644 "$LOCK/token" "$LOCK/ts" 2>/dev/null || true
              LOCK_RESULT="LOCKED_STALE"
            else
              rm -f "$LOCK/ts.tmp.$$" 2>/dev/null || true
              rm -rf "$LOCK" 2>/dev/null || true
              LOCK_RESULT="BUSY"
            fi
          else
            LOCK_RESULT="BUSY"
          fi
        fi
      else
        if mkdir "$LOCK" 2>/dev/null; then
          chown 2000:2000 "$LOCK" 2>/dev/null || true
          chmod 700 "$LOCK" 2>/dev/null || true
          _now=$(date +%s 2>/dev/null || echo 0)
          if printf '%s\n' "$_token" > "$LOCK/token" 2>/dev/null \
             && printf '%s\n' "$_now" > "$LOCK/ts.tmp.$$" 2>/dev/null \
             && mv -f "$LOCK/ts.tmp.$$" "$LOCK/ts" 2>/dev/null; then
            chmod 644 "$LOCK/token" "$LOCK/ts" 2>/dev/null || true
            LOCK_RESULT="LOCKED"
          else
            rm -f "$LOCK/ts.tmp.$$" 2>/dev/null || true
            rm -rf "$LOCK" 2>/dev/null || true
            LOCK_RESULT="BUSY"
          fi
        else
          LOCK_RESULT="BUSY"
        fi
      fi
      rm -rf "$LOCK_GUARD" 2>/dev/null || true
      break
    else
      _gts_raw=$(cat "$LOCK_GUARD/ts" 2>/dev/null || true)
      case "$_gts_raw" in ''|*[!0-9]*) _gts=0 ;; *) _gts=$_gts_raw ;; esac
      _gmtime=$(stat -c %Y "$LOCK_GUARD" 2>/dev/null || echo 0)
      case "$_gmtime" in ''|*[!0-9]*) _gmtime=0 ;; esac
      [ "$_gts" -gt 0 ] || _gts=$_gmtime
      _gtok=$(cat "$LOCK_GUARD/token" 2>/dev/null || true)
      _gnow=$(date +%s 2>/dev/null || echo 0)
      if [ "$_gts" -gt 0 ] && [ $((_gnow - _gts)) -ge 30 ]; then
        _tomb="$LOCK_GUARD.reap.$$"
        if mv "$LOCK_GUARD" "$_tomb" 2>/dev/null; then
          _moved_tok=$(cat "$_tomb/token" 2>/dev/null || true)
          _moved_ts_raw=$(cat "$_tomb/ts" 2>/dev/null || true)
          _moved_mtime=$(stat -c %Y "$_tomb" 2>/dev/null || echo 0)
          case "$_moved_mtime" in ''|*[!0-9]*) _moved_mtime=0 ;; esac
          if [ "$_moved_tok" = "$_gtok" ] && [ "$_moved_ts_raw" = "$_gts_raw" ] \
             && [ "$_moved_mtime" = "$_gmtime" ]; then
            rm -rf "$_tomb" 2>/dev/null || true
          else
            if [ ! -e "$LOCK_GUARD" ]; then
              mv "$_tomb" "$LOCK_GUARD" 2>/dev/null || rm -rf "$_tomb" 2>/dev/null || true
            else
              rm -rf "$_tomb" 2>/dev/null || true
            fi
          fi
        fi
      fi
      sleep 1
    fi
  done
  [ "$LOCK_RESULT" != "BUSY" ]
}

lock_heartbeat_start() {
  [ -n "${LOCK_TOKEN:-}" ] || return 0
  (
    while :; do
      sleep 15
      [ -d "$LOCK" ] || exit 0
      _hb_tok=$(cat "$LOCK/token" 2>/dev/null || echo "")
      [ "$_hb_tok" = "$LOCK_TOKEN" ] || exit 0
      _hb_ts=$(date +%s 2>/dev/null || echo 0)
      if printf '%s\n' "$_hb_ts" > "$LOCK/ts.hb.$$" 2>/dev/null; then
        chmod 644 "$LOCK/ts.hb.$$" 2>/dev/null || true
        mv -f "$LOCK/ts.hb.$$" "$LOCK/ts" 2>/dev/null || rm -f "$LOCK/ts.hb.$$" 2>/dev/null || true
      fi
    done
  ) >/dev/null 2>&1 &
  LOCK_HEARTBEAT_PID=$!
}

lock_touch() {
  [ -n "${LOCK_TOKEN:-}" ] || return 1
  [ -d "$LOCK" ] || return 1
  [ "$(cat "$LOCK/token" 2>/dev/null)" = "$LOCK_TOKEN" ] || return 1
  if printf '%s\n' "$(date +%s 2>/dev/null || echo 0)" > "$LOCK/ts.tmp.$$" 2>/dev/null \
     && chmod 644 "$LOCK/ts.tmp.$$" 2>/dev/null \
     && mv -f "$LOCK/ts.tmp.$$" "$LOCK/ts" 2>/dev/null; then
    :
  else
    rm -f "$LOCK/ts.tmp.$$" 2>/dev/null || true
    return 1
  fi
}

lock_release() {
  [ -n "${LOCK_TOKEN:-}" ] || return 1
  [ -d "$LOCK" ] || return 0
  [ "$(cat "$LOCK/token" 2>/dev/null)" = "$LOCK_TOKEN" ] || return 1
  rm -rf "$LOCK" 2>/dev/null || return 1
}

lock_cleanup() {
  if [ -n "${LOCK_HEARTBEAT_PID:-}" ]; then
    kill "$LOCK_HEARTBEAT_PID" 2>/dev/null || true
    LOCK_HEARTBEAT_PID=""
  fi
  lock_release || true
}

as_shell() {
  (echo u:r:shell:s0 > /proc/self/attr/current 2>/dev/null; exec /data/local/tmp/suid 2000 2000 "$@")
}

if [ -f "$LOG" ]; then
  cp -f "$LOG" "$LOG.prev" 2>/dev/null || true
fi

echo "=== POST_RESCAN START $(date) (pid=$$) ===" > "$LOG"
chmod 644 "$LOG" 2>/dev/null || true

if [ "${LOCK_HELD:-0}" = "1" ]; then
  if [ -z "${LOCK_TOKEN:-}" ] || [ ! -d "$LOCK" ] \
     || [ ! -f "$LOCK/token" ] \
     || [ "$(cat "$LOCK/token" 2>/dev/null)" != "$LOCK_TOKEN" ]; then
    echo "LOCK_MISSING (caller did not hold matching lease)" >> "$LOG"
    set_state "FAILED"
    echo "=== POST_RESCAN_FAILED $(date) (lease mismatch) ===" >> "$LOG"
    exit 1
  fi
  echo "LOCK_REUSED_BY_CALLER" >> "$LOG"
  LOCK_RESULT="LOCKED_SAME"
else
  LOCK_TOKEN="post_rescan_$$_$(date +%s)_$(cat /proc/sys/kernel/random/uuid 2>/dev/null | tr -cd '0-9a-fA-F')"
  if ! lock_acquire "$LOCK_TOKEN"; then
    echo "LOCK_BUSY" >> "$LOG"
    exit 1
  fi
  if [ "$LOCK_RESULT" = "LOCKED_STALE" ]; then
    echo "LOCK_ACQUIRED_STALE" >> "$LOG"
  else
    echo "LOCK_ACQUIRED" >> "$LOG"
  fi
fi
lock_heartbeat_start
trap 'lock_cleanup' EXIT

rm -f /data/local/tmp/gms_net.state 2>/dev/null || true
set_state "RESCANNING"
if [ ! -f /system/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk ] \
   || [ ! -f /system/etc/permissions/privapp-permissions-google.xml ]; then
  echo "MOUNT_NOT_ACTIVE aborting before system_server restart" >> "$LOG"
  set_state "FAILED"
  echo "=== POST_RESCAN_FAILED $(date) (mount missing) ===" >> "$LOG"
  exit 1
fi

as_shell() {
  (echo u:r:shell:s0 > /proc/self/attr/current 2>/dev/null; exec /data/local/tmp/suid 2000 2000 "$@")
}

pkill -9 system_server

# Mechanism guarantee (not experience): wait until the old system_server is truly dead
# before touching accounts — a live AMS would flush its stale in-memory copy over the
# restore on its next write. pidof-absence is the assertion; CE readability alone is not enough.
for i in $(seq 1 20); do
  pidof system_server >/dev/null 2>&1 || break
  sleep 1
done

# M8: Verify system_server is truly dead before touching accounts.
if pidof system_server >/dev/null 2>&1; then
  echo "SYSTEM_SERVER_STILL_ALIVE after 20s — skipping account restore to prevent race" >> "$LOG"
  ACCOUNT_RESTORE_SKIP=1
else
  ACCOUNT_RESTORE_SKIP=0
fi

# --- Account restore in the framework-down window (AMS dead, new AMS not yet reading) ---
# Gate: CE storage must be readable (user unlocked) and backup must exist; skip+report otherwise.
# Label/owner: system DBs -> system:system system_data_file (NOT privapp label).
if [ "${ACCOUNT_RESTORE_SKIP:-0}" -eq 0 ] && [ -r /data/system_ce/0/accounts_ce.db ] && [ -s /data/local/tmp/gms_sys/account_backup/accounts_ce.db ]; then
  if cp -f /data/local/tmp/gms_sys/account_backup/accounts_ce.db /data/system_ce/0/accounts_ce.db 2>/dev/null \
    && chown 1000:1000 /data/system_ce/0/accounts_ce.db 2>/dev/null \
    && chcon u:object_r:system_data_file:s0 /data/system_ce/0/accounts_ce.db 2>/dev/null; then
    echo "ACCOUNTS_CE_RESTORED" >> "$LOG"
  else
    echo "ACCOUNTS_CE_RESTORE_FAILED" >> "$LOG"
  fi
else
  echo "ACCOUNTS_CE_SKIP (locked or no backup)" >> "$LOG"
fi
if [ "${ACCOUNT_RESTORE_SKIP:-0}" -eq 0 ] && [ -r /data/system_de/0/accounts_de.db ] && [ -s /data/local/tmp/gms_sys/account_backup/accounts_de.db ]; then
  if cp -f /data/local/tmp/gms_sys/account_backup/accounts_de.db /data/system_de/0/accounts_de.db 2>/dev/null \
    && chown 1000:1000 /data/system_de/0/accounts_de.db 2>/dev/null \
    && chcon u:object_r:system_data_file:s0 /data/system_de/0/accounts_de.db 2>/dev/null; then
    echo "ACCOUNTS_DE_RESTORED" >> "$LOG"
  else
    echo "ACCOUNTS_DE_RESTORE_FAILED" >> "$LOG"
  fi
else
  echo "ACCOUNTS_DE_SKIP (locked or no backup)" >> "$LOG"
fi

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

# --- App data restore AFTER rescan (packages.list now has GMS/GSF rows) ---
# Moved here from RootBridge/ShellWorker pre-rescan restore: pre-rescan
# packages.list lacks GMS/GSF rows (APP_DATA_SKIP_NO_UID), so restore must
# run after PMS has registered the systemless packages.
if [ -d /data/user/0 ] && [ -r /data/system_ce/0/accounts_ce.db ] && [ -d /data/local/tmp/gms_sys/account_backup/gms_databases ]; then
  echo u:r:shell:s0 > /proc/self/attr/current 2>/dev/null || true
  /system/bin/am force-stop com.google.android.gms >/dev/null 2>&1
  /system/bin/am force-stop com.google.android.gsf >/dev/null 2>&1
  mkdir -p /data/user/0/com.google.android.gms/databases /data/user/0/com.google.android.gms/shared_prefs /data/user/0/com.google.android.gsf/databases
  cp -a /data/local/tmp/gms_sys/account_backup/gms_databases/. /data/user/0/com.google.android.gms/databases/ 2>/dev/null
  cp -a /data/local/tmp/gms_sys/account_backup/gms_shared_prefs/. /data/user/0/com.google.android.gms/shared_prefs/ 2>/dev/null
  cp -a /data/local/tmp/gms_sys/account_backup/gsf_databases/. /data/user/0/com.google.android.gsf/databases/ 2>/dev/null
  gu=$(awk '/^com\.google\.android\.gms / {print $2; exit}' /data/system/packages.list 2>/dev/null)
  gs=$(awk '/^com\.google\.android\.gsf / {print $2; exit}' /data/system/packages.list 2>/dev/null)
  if [ -z "$gu" ] || [ -z "$gs" ]; then
    echo "APP_DATA_SKIP_NO_UID (post-rescan packages.list still missing GMS/GSF rows)" >> "$LOG"
  else
    chown -R "$gu:$gu" /data/user/0/com.google.android.gms/databases /data/user/0/com.google.android.gms/shared_prefs 2>/dev/null
    chown -R "$gs:$gs" /data/user/0/com.google.android.gsf/databases 2>/dev/null
    chcon -R u:object_r:privapp_data_file:s0:c512,c768 /data/user/0/com.google.android.gms/databases /data/user/0/com.google.android.gms/shared_prefs /data/user/0/com.google.android.gsf/databases 2>/dev/null
    echo "APP_DATA_RESTORED gu=$gu gs=$gs" >> "$LOG"
  fi
else
  echo "APP_DATA_SKIP_LOCKED_OR_NO_BACKUP" >> "$LOG"
fi

set_state "UNBLOCKING"
UNBLOCK_OK=0
if LOCK_TOKEN="$LOCK_TOKEN" /system/bin/sh /data/local/tmp/unblock_gms.sh >> "$LOG" 2>&1; then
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
lock_cleanup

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
