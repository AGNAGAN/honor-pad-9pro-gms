#!/data/data/com.termux/files/usr/bin/bash
# One-tap native GMS restore + HAware unblock for HONOR Pad 9 Pro（柔光版） (ROD-W19).
# Usage: bash ~/gms/root-on.sh [--unblock] [--boot]
# NOTE:
#   1) Shizuku `rish` swallows remote exit codes (always returns 0), so predicates check stdout markers.
#   2) Rapid consecutive `rish` invocations can occasionally return empty output; `rtest` distinguishes
#      genuine `__RTEST_FAIL__` from transient empty output and retries cleanly.
set -u
RISH="$HOME/rish"
GMSDIR="$HOME/gms"
EXP=/data/local/tmp/gl_sdy
PORT=34567
UNBLOCK_ONLY=0
BOOT_MODE=0
for arg in "$@"; do
  case "$arg" in
    --unblock) UNBLOCK_ONLY=1 ;;
    --boot) BOOT_MODE=1 ;;
  esac
done

MSG(){ printf "\033[1;32m[*]\033[0m %s\n" "$*"; }
WARN(){ printf "\033[1;33m[!]\033[0m %s\n" "$*"; }
ERR(){ printf "\033[1;31m[!]\033[0m %s\n" "$*"; }
rsend(){ printf "%s\nexit\n" "$1" | nc -w 8 127.0.0.1 $PORT 2>/dev/null; }
rsend_long(){ printf "%s\nexit\n" "$1" | nc -w 180 127.0.0.1 $PORT 2>/dev/null; }
rhas(){ nc -z -w 2 127.0.0.1 $PORT 2>/dev/null; }
rsh(){ "$RISH" </dev/null -c "$1" 2>/dev/null | tr -d '\r'; }
FW_CMD="iptables -C INPUT ! -i lo -p tcp --dport $PORT -j DROP 2>/dev/null || iptables -I INPUT ! -i lo -p tcp --dport $PORT -j DROP 2>/dev/null || true; ip6tables -C INPUT ! -i lo -p tcp --dport $PORT -j DROP 2>/dev/null || ip6tables -I INPUT ! -i lo -p tcp --dport $PORT -j DROP 2>/dev/null || true; if iptables -C INPUT ! -i lo -p tcp --dport $PORT -j DROP 2>/dev/null && ip6tables -C INPUT ! -i lo -p tcp --dport $PORT -j DROP 2>/dev/null; then echo HARDENED_OK; else echo HARDENED_FAIL; fi"

# Unified device-side restore lock (same protocol as post_rescan / RootBridge / ShellWorker):
# /data/local/tmp/gms_restore.lock.guard serializes acquire/check/stale takeover, lock dir
# carries token+ts, stale (>180s or missing/non-numeric ts) is reclaimable, and release
# only removes the lock when the token still matches.
LOCK=/data/local/tmp/gms_restore.lock
LOCK_GUARD="${LOCK}.guard"
LOCK_TOKEN="root_on_$$_$(date +%s)_${RANDOM:-0}"
LOCK_OWNED=0
LOCK_HANDOFF=0
LOCK_KEEP=0

release_lock_device() {
  rsend "if [ -d '$LOCK' ] && [ \"\$(cat '$LOCK/token' 2>/dev/null)\" = '$LOCK_TOKEN' ]; then rm -rf '$LOCK' 2>/dev/null || true; echo LOCK_RELEASED; else echo LOCK_NOT_OWNED; fi" 2>/dev/null || true
}

cleanup_lock() {
  if [ "${LOCK_OWNED:-0}" -eq 1 ] && [ "${LOCK_HANDOFF:-0}" -eq 0 ] && [ "${LOCK_KEEP:-0}" -eq 0 ]; then
    release_lock_device >/dev/null 2>&1 || true
  fi
}
trap cleanup_lock EXIT

acquire_lock_device() {
  local cmd out
  cmd=$(cat <<'EOS'
TOKEN="__TOKEN__"
LOCK=/data/local/tmp/gms_restore.lock
GUARD="$LOCK.guard"
RESULT=BUSY
i=0
while [ "$i" -lt 5 ]; do
  i=$((i + 1))
  if mkdir "$GUARD" 2>/dev/null; then
    chown 2000:2000 "$GUARD" 2>/dev/null || true
    chmod 700 "$GUARD" 2>/dev/null || true
    guard_ok=0
    if printf '%s\n' "$TOKEN" > "$GUARD/token" 2>/dev/null; then
      gnow_w=$(date +%s 2>/dev/null || echo 0)
      if printf '%s\n' "$gnow_w" > "$GUARD/ts.tmp.$$" 2>/dev/null \
         && mv -f "$GUARD/ts.tmp.$$" "$GUARD/ts" 2>/dev/null; then
        chmod 644 "$GUARD/token" "$GUARD/ts" 2>/dev/null || true
        [ "$(cat "$GUARD/token" 2>/dev/null || echo '')" = "$TOKEN" ] && guard_ok=1
      else
        rm -f "$GUARD/ts.tmp.$$" 2>/dev/null || true
      fi
    fi
    if [ "$guard_ok" -ne 1 ]; then
      rmdir "$GUARD" 2>/dev/null || rm -rf "$GUARD" 2>/dev/null || true
      sleep 1
      continue
    fi
    if [ -d "$LOCK" ]; then
      cur=$(cat "$LOCK/token" 2>/dev/null || echo "")
      ts=$(cat "$LOCK/ts" 2>/dev/null || echo 0)
      case "$ts" in ""|*[!0-9]*) ts=0 ;; esac
      now=$(date +%s 2>/dev/null || echo 0)
      if [ "$cur" = "$TOKEN" ]; then
        now=$(date +%s 2>/dev/null || echo 0)
        if printf '%s\n' "$now" > "$LOCK/ts.tmp.$$" 2>/dev/null; then
          chmod 644 "$LOCK/ts.tmp.$$" 2>/dev/null || true
          mv -f "$LOCK/ts.tmp.$$" "$LOCK/ts" 2>/dev/null \
            || rm -f "$LOCK/ts.tmp.$$" 2>/dev/null || true
        fi
        RESULT=LOCKED_SAME
      elif [ $((now - ts)) -lt 180 ]; then
        RESULT=BUSY
      else
        rm -rf "$LOCK" 2>/dev/null || true
        if mkdir "$LOCK" 2>/dev/null; then
          chown 2000:2000 "$LOCK" 2>/dev/null || true
          chmod 700 "$LOCK" 2>/dev/null || true
          now=$(date +%s 2>/dev/null || echo 0)
          if printf '%s\n' "$TOKEN" > "$LOCK/token" 2>/dev/null \
             && printf '%s\n' "$now" > "$LOCK/ts.tmp.$$" 2>/dev/null \
             && mv -f "$LOCK/ts.tmp.$$" "$LOCK/ts" 2>/dev/null; then
            chmod 644 "$LOCK/token" "$LOCK/ts" 2>/dev/null || true
            RESULT=LOCKED_STALE
          else
            rm -f "$LOCK/ts.tmp.$$" 2>/dev/null || true
            rm -rf "$LOCK" 2>/dev/null || true
            RESULT=BUSY
          fi
        else
          RESULT=BUSY
        fi
      fi
    else
      if mkdir "$LOCK" 2>/dev/null; then
        chown 2000:2000 "$LOCK" 2>/dev/null || true
        chmod 700 "$LOCK" 2>/dev/null || true
        now=$(date +%s 2>/dev/null || echo 0)
        if printf '%s\n' "$TOKEN" > "$LOCK/token" 2>/dev/null \
           && printf '%s\n' "$now" > "$LOCK/ts.tmp.$$" 2>/dev/null \
           && mv -f "$LOCK/ts.tmp.$$" "$LOCK/ts" 2>/dev/null; then
          chmod 644 "$LOCK/token" "$LOCK/ts" 2>/dev/null || true
          RESULT=LOCKED
        else
          rm -f "$LOCK/ts.tmp.$$" 2>/dev/null || true
          rm -rf "$LOCK" 2>/dev/null || true
          RESULT=BUSY
        fi
      else
        RESULT=BUSY
      fi
    fi
    rm -rf "$GUARD" 2>/dev/null || true
    break
  else
    gts_raw=$(cat "$GUARD/ts" 2>/dev/null || true)
    case "$gts_raw" in ""|*[!0-9]*) gts=0 ;; *) gts=$gts_raw ;; esac
    gmtime=$(stat -c %Y "$GUARD" 2>/dev/null || echo 0)
    case "$gmtime" in ""|*[!0-9]*) gmtime=0 ;; esac
    [ "$gts" -gt 0 ] || gts=$gmtime
    gtok=$(cat "$GUARD/token" 2>/dev/null || true)
    gnow=$(date +%s 2>/dev/null || echo 0)
    if [ "$gts" -gt 0 ] && [ $((gnow - gts)) -ge 30 ]; then
      tomb="$GUARD.reap.$$"
      if mv "$GUARD" "$tomb" 2>/dev/null; then
        moved_tok=$(cat "$tomb/token" 2>/dev/null || true)
        moved_ts_raw=$(cat "$tomb/ts" 2>/dev/null || true)
        moved_mtime=$(stat -c %Y "$tomb" 2>/dev/null || echo 0)
        case "$moved_mtime" in ""|*[!0-9]*) moved_mtime=0 ;; esac
        if [ "$moved_tok" = "$gtok" ] && [ "$moved_ts_raw" = "$gts_raw" ] \
           && [ "$moved_mtime" = "$gmtime" ]; then
          rm -rf "$tomb" 2>/dev/null || true
        else
          if [ ! -e "$GUARD" ]; then
            mv "$tomb" "$GUARD" 2>/dev/null || rm -rf "$tomb" 2>/dev/null || true
          else
            rm -rf "$tomb" 2>/dev/null || true
          fi
        fi
      fi
    fi
    sleep 1
  fi
done
echo "LOCK_RESULT=$RESULT"
EOS
)
  cmd=${cmd//__TOKEN__/$LOCK_TOKEN}
  out=$(rsend "$cmd")
  printf "%s\n" "$out" | grep -q "LOCK_RESULT=LOCKED"
}

rtest(){
  local out try
  for try in 1 2 3 4; do
    out=$("$RISH" </dev/null -c "($1) >/dev/null 2>&1 && echo __RTEST_OK__ || echo __RTEST_FAIL__" 2>/dev/null)
    if printf "%s\n" "$out" | grep -F "__RTEST_OK__" >/dev/null; then
      return 0
    fi
    if printf "%s\n" "$out" | grep -F "__RTEST_FAIL__" >/dev/null; then
      return 1
    fi
    sleep 0.5
  done
  return 1
}

shizuku_ok(){ "$RISH" </dev/null -c "id" 2>/dev/null | grep -F "uid=2000" >/dev/null; }

harden_port(){
  rsend "$FW_CMD" 2>/dev/null | grep -q "HARDENED_OK"
}

MSG "检查 Shizuku 状态..."
SHIZUKU_READY=0
if shizuku_ok; then
  SHIZUKU_READY=1
else
  if [ $BOOT_MODE -eq 0 ]; then
    WARN "Shizuku 尚未启动，正在打开 Shizuku（请点击【启动】/无线调试，脚本会自动继续）..."
    /system/bin/am start -n moe.shizuku.privileged.api/moe.shizuku.manager.MainActivity </dev/null >/dev/null 2>&1 || true
  fi
  for i in $(seq 1 60); do
    if shizuku_ok; then SHIZUKU_READY=1; break; fi
    sleep 2
  done
fi

if [ $SHIZUKU_READY -ne 1 ]; then
  ERR "Shizuku 未就绪，请先在 Shizuku 中点击【启动】后重试。"
  exit 1
fi
MSG "Shizuku 已就绪"

# 同步设备端脚本，并在二进制缺失或版本长度变化时补传
for f in unblock_gms.sh gsf_rotate.sh grant_perms_shell.sh post_rescan.sh; do
  if [ -f "$GMSDIR/$f" ]; then
    "$RISH" </dev/null -c "cat > /data/local/tmp/$f.tmp && chmod 755 /data/local/tmp/$f.tmp && mv -f /data/local/tmp/$f.tmp /data/local/tmp/$f" < "$GMSDIR/$f"
    sleep 0.2
  fi
done
for b in gl_sdy suid network-control.dex; do
  [ -f "$GMSDIR/$b" ] || continue
  if [ "$b" = "gl_sdy" ] && rhas; then
    continue
  fi
  local_size=$(wc -c < "$GMSDIR/$b" | tr -d ' \r\n')
  remote_size=$(rsh "wc -c < /data/local/tmp/$b 2>/dev/null" | tr -d ' \r\n')
  if [ "$local_size" != "$remote_size" ]; then
    "$RISH" </dev/null -c "cat > /data/local/tmp/$b.tmp && chmod 755 /data/local/tmp/$b.tmp && mv -f /data/local/tmp/$b.tmp /data/local/tmp/$b" < "$GMSDIR/$b"
    sleep 0.2
  fi
done
if ! rtest "test -x $EXP && test -f /data/local/tmp/gms_sys/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk && test -s /data/local/tmp/gsf_rotate.sh"; then
  ERR "缺少必要文件（gl_sdy、gms_sys 或 gsf_rotate.sh），请参考 docs/REPRODUCE.md 完成初次部署"
  exit 1
fi

# 硬性适用性门禁：型号 / SDK / 内核必须完全匹配
if ! rtest "[ \"\$(getprop ro.product.model)\" = 'ROD-W19' ] && [ \"\$(getprop ro.build.version.sdk)\" = '34' ] && [ \"\$(uname -r)\" = '5.10.66-android12-9-ge639f4185278' ]"; then
  ERR "设备型号/SDK/内核不匹配，拒绝套用 ROD-W19 适配（需 ROD-W19 / SDK 34 / 5.10.66-android12-9-ge639f4185278）"
  exit 1
fi

# 若 GMS 已挂载在系统分区且处于 system app 状态，默认跳过提权；传入 --unblock 时仅放行 HAware（不重扫框架）
if rtest "test -f /system/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk && pm list packages -s | grep -q '^package:com\\.google\\.android\\.gms\$'"; then
  if [ $UNBLOCK_ONLY -eq 0 ]; then
    MSG "GMS 已挂载在系统中，跳过提权，补全权限与省电白名单（如需强制放行网络可加 --unblock）..."
    "$RISH" </dev/null -c "sh /data/local/tmp/grant_perms_shell.sh"
    bash "$GMSDIR/root-off.sh"
    MSG "✅ Google Play 服务已就绪！"
    exit 0
  fi
  MSG "GMS 已挂载在系统中，准备按 --unblock 放行 HAware 网络（不重启框架）..."
fi

if rhas; then
  MSG "临时 root 会话已在运行，跳过提权"
else
  # Invariant 2: if SELinux is already Permissive but :34567 is closed,
  # refuse re-exploitation (would trigger kernel panic on second GhostLock run).
  # M11: Capture getenforce output via rish with retries (exit code alone is unreliable);
  # reject unknown states instead of assuming Enforcing.
  selinux_state="unknown"
  for _try in 1 2 3; do
    _raw=$(rsh "getenforce")
    _raw=$(printf "%s" "$_raw" | tr -d ' \r\n')
    if [ -n "$_raw" ]; then
      selinux_state="$_raw"
      break
    fi
    sleep 0.5
  done
  if [ "$selinux_state" = "Permissive" ]; then
    ERR "SELinux 已是 Permissive 但 :34567 未开——疑似上次提权残留，为防重复提权触发内核重启，请重启平板后再运行"
    exit 3
  fi
  if [ "$selinux_state" != "Enforcing" ]; then
    ERR "无法确定 SELinux 状态（got: '$selinux_state'）——拒绝提权以防不变量 2 违反，请重启后再试"
    exit 3
  fi
  MSG "启动 GhostLock 临时 root (约 20~60 秒)..."
  nohup "$RISH" </dev/null -c "cd /data/local/tmp; export KSU_RUNDIR=/data/local/tmp/glrun_sdy; export SLIDE_MCAST_SHIFT=15; export SLIDE_MCAST_OPT=44; exec $EXP </dev/null >/data/local/tmp/gl.log 2>&1" </dev/null >/dev/null 2>&1 &
  ok=0
  for i in $(seq 1 60); do
    if rhas; then ok=1; break; fi
    sleep 2
  done
  if [ $ok -eq 0 ]; then
    ERR "提权超时，请检查 /data/local/tmp/gl.log"
    exit 2
  fi
  MSG "临时 root 已就绪"
fi
harden_port || WARN "端口 34567 防火墙校验失败（post_rescan 会再次尝试）"

if [ $UNBLOCK_ONLY -eq 1 ] && rtest "test -f /system/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk && pm list packages -s | grep -q '^package:com\\.google\\.android\\.gms\$'"; then
  MSG "执行 HAware 网络放行与权限补全..."
  if ! acquire_lock_device; then
    ERR "已有恢复任务正在运行（/data/local/tmp/gms_restore.lock），请稍候"
    exit 1
  fi
  LOCK_OWNED=1
  unblock_out=$(rsend_long "LOCK_TOKEN='$LOCK_TOKEN' sh /data/local/tmp/unblock_gms.sh; echo UNBLOCK_EXIT=\$?")
  printf "%s\n" "$unblock_out" | grep -E "UNBLOCK_|GSF_|CHECKIN_|HAware|uid=" || true
  if printf "%s\n" "$unblock_out" | grep -q "UNBLOCK_EXIT="; then
    release_lock_device >/dev/null
    LOCK_OWNED=0
  else
    WARN "放行命令未返回结束标记，锁保留到 180 秒租约过期"
    LOCK_KEEP=1
    LOCK_OWNED=0
  fi
  if ! printf "%s\n" "$unblock_out" | grep -q "UNBLOCK_VERIFIED_OK" || ! printf "%s\n" "$unblock_out" | grep -q "UNBLOCK_EXIT=0"; then
    ERR "HAware 放行或 Checkin 未通过，请查看上方输出"
    bash "$GMSDIR/root-off.sh"
    exit 1
  fi
  "$RISH" </dev/null -c "sh /data/local/tmp/grant_perms_shell.sh"
  bash "$GMSDIR/root-off.sh"
  MSG "✅ HAware 放行完成！"
  exit 0
fi

MSG "挂载 GMS systemless 目录..."
if ! acquire_lock_device; then
  ERR "已有恢复任务正在运行（/data/local/tmp/gms_restore.lock），请稍候"
  exit 1
fi
LOCK_OWNED=1
mount_out=$(rsend "mount --bind /data/local/tmp/gms_sys/priv-app /system/priv-app 2>/dev/null; rc1=\$?; mount --bind /data/local/tmp/gms_sys/permissions /system/etc/permissions 2>/dev/null; rc2=\$?; if [ \$rc1 -ne 0 ] || [ \$rc2 -ne 0 ]; then echo MOUNT_FAILED rc1=\$rc1 rc2=\$rc2; exit 0; fi; if [ -f /system/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk ] && [ -f /system/etc/permissions/privapp-permissions-google.xml ] && grep -q 'gms_sys' /proc/self/mountinfo; then echo MOUNT_OK; else echo MOUNT_FAILED; fi")
if printf "%s\n" "$mount_out" | grep -q "MOUNT_OK"; then
  MSG "挂载完成"
else
  WARN "挂载失败 (rc1/rc2 非 0 或挂载未生效) — 中止重扫，请检查残留挂载"
  exit 4
fi

MSG "启动后台单次重扫与 HAware 网络放行（期间桌面会黑屏重启约 1 分钟，属正常现象）..."
rm_out=$(rsend "rm -f /data/local/tmp/post_rescan.log; LOCK_HELD=1 LOCK_TOKEN='$LOCK_TOKEN' setsid /system/bin/sh /data/local/tmp/post_rescan.sh none </dev/null >/dev/null 2>&1 & echo POST_RESCAN_LAUNCHED")
if ! printf "%s\n" "$rm_out" | grep -q "POST_RESCAN_LAUNCHED"; then
  ERR "启动重扫脚本失败，已释放恢复锁"
  exit 1
fi
# Handoff: post_rescan.sh owns the lease now and releases it after completion/failure;
# the local trap must not remove the lock.
LOCK_HANDOFF=1
LOCK_OWNED=0

sleep 45
done_ok=0
for i in $(seq 1 45); do
  if rtest "grep -q '=== POST_RESCAN_DONE' /data/local/tmp/post_rescan.log 2>/dev/null"; then
    done_ok=1
    break
  fi
  if rtest "grep -q '=== POST_RESCAN_FAILED' /data/local/tmp/post_rescan.log 2>/dev/null || grep -q '^LOCK_BUSY' /data/local/tmp/post_rescan.log 2>/dev/null"; then
    break
  fi
  sleep 3
done

if [ $done_ok -eq 1 ]; then
  MSG "✅ 恢复完成：GMS 已挂载、网络已放行、权限与白名单已授予！"
  "$RISH" </dev/null -c "grep -E 'GMS_SYS_READY|UNBLOCK_VERIFIED|SHELL_GRANT_DONE|SELINUX=|PORT_34567' /data/local/tmp/post_rescan.log 2>/dev/null" || true
  exit 0
fi

ERR "恢复未完成，最近日志："
"$RISH" </dev/null -c "tail -n 20 /data/local/tmp/post_rescan.log 2>/dev/null" || true
exit 1
