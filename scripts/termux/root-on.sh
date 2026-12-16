#!/data/data/com.termux/files/usr/bin/bash
# One-tap native GMS restore + HAware unblock for HONOR Pad 9 Pro（柔光版） (ROD-W19).
# Usage: bash ~/gms/root-on.sh [--unblock] [--keep-permissive] [--boot]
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
KEEP_PERMISSIVE=0
BOOT_MODE=0
for arg in "$@"; do
  case "$arg" in
    --unblock) UNBLOCK_ONLY=1 ;;
    --keep-permissive) KEEP_PERMISSIVE=1 ;;
    --boot) BOOT_MODE=1 ;;
  esac
done

MSG(){ printf "\033[1;32m[*]\033[0m %s\n" "$*"; }
WARN(){ printf "\033[1;33m[!]\033[0m %s\n" "$*"; }
ERR(){ printf "\033[1;31m[!]\033[0m %s\n" "$*"; }
rsend(){ printf "%s\nexit\n" "$1" | nc -w 5 127.0.0.1 $PORT 2>/dev/null; }
rhas(){ nc -z -w 2 127.0.0.1 $PORT 2>/dev/null; }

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

# M12 v3: Shared lock with token ownership; stale >10min stolen; trap verifies ownership.
LOCKDIR="$HOME/gms/.root-on.lock"
LOCK_TOKEN="root_on_$$_$(date +%s)"
if [ -d "$LOCKDIR" ] && [ -f "$LOCKDIR/ts" ]; then
  lock_ts=$(cat "$LOCKDIR/ts" 2>/dev/null || echo 0)
  now=$(date +%s 2>/dev/null || echo 0)
  if [ $((now - lock_ts)) -gt 600 ]; then
    WARN "Stale lock detected (>10min), stealing..."
    rm -rf "$LOCKDIR"
  fi
fi
if ! mkdir "$LOCKDIR" 2>/dev/null; then
  ERR "另一个 root-on.sh 实例正在运行，请等待完成后再试"
  exit 5
fi
# Write ts + token immediately after mkdir (before any work) to close crash window.
date +%s > "$LOCKDIR/ts" 2>/dev/null || true
echo "$LOCK_TOKEN" > "$LOCKDIR/token" 2>/dev/null || true
# M12 v3: Only release if we still own the lock (token matches).
trap '[ -f "$LOCKDIR/token" ] && [ "$(cat "$LOCKDIR/token" 2>/dev/null)" = "$LOCK_TOKEN" ] && rm -rf "$LOCKDIR"' EXIT


shizuku_ok(){ "$RISH" </dev/null -c "id" 2>/dev/null | grep -F "uid=2000" >/dev/null; }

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

# 同步设备端脚本，并在缺少二进制时补传
for f in unblock_gms.sh gsf_rotate.sh grant_perms_shell.sh post_rescan.sh; do
  if [ -f "$GMSDIR/$f" ]; then
    "$RISH" -c "cat > /data/local/tmp/$f && chmod 755 /data/local/tmp/$f" < "$GMSDIR/$f"
    sleep 0.2
  fi
done
for b in gl_sdy suid network-control.dex; do
  if [ -f "$GMSDIR/$b" ] && ! rtest "test -s /data/local/tmp/$b"; then
    "$RISH" -c "cat > /data/local/tmp/$b && chmod 755 /data/local/tmp/$b" < "$GMSDIR/$b"
    sleep 0.2
  fi
done
if ! rtest "test -x $EXP && test -f /data/local/tmp/gms_sys/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk"; then
  ERR "缺少必要文件（gl_sdy 或 /data/local/tmp/gms_sys），请参考 docs/REPRODUCE.md 完成初次部署"
  exit 1
fi

# 若 GMS 已挂载在系统分区且处于 system app 状态，默认跳过提权；传入 --unblock 时仅放行 HAware（不重扫框架）
if rtest "test -f /system/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk && pm list packages -s | grep -q '^package:com\\.google\\.android\\.gms\$'"; then
  if [ $UNBLOCK_ONLY -eq 0 ]; then
    MSG "GMS 已挂载在系统中，跳过提权，补全权限与省电白名单（如需强制放行网络可加 --unblock）..."
    "$RISH" </dev/null -c "sh /data/local/tmp/grant_perms_shell.sh"
    MSG "✅ Google Play 服务已就绪！"
    exit 0
  fi
  MSG "GMS 已挂载在系统中，准备按 --unblock 放行 HAware 网络（不重启框架）..."
fi

MSG "启动 GhostLock 临时 root (约 20~60 秒)..."
if rhas; then
  MSG "临时 root 会话已在运行，跳过提权"
else
  # Invariant 2: if SELinux is already Permissive but :34567 is closed,
  # refuse re-exploitation (would trigger kernel panic on second GhostLock run).
  # M11: Capture getenforce output via rish with marker (rtest only returns exit code,
  # not the command's stdout — using rtest "getenforce" would always succeed).
  selinux_state="unknown"
  for _try in 1 2 3; do
    _raw=$("$RISH" </dev/null -c 'getenforce 2>/dev/null' 2>/dev/null)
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
  if [ "$selinux_state" != "Enforcing" ] && [ "$selinux_state" != "Permissive" ]; then
    ERR "无法确定 SELinux 状态（got: '$selinux_state'）——拒绝提权以防不变量 2 违反，请重启后再试"
    exit 3
  fi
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

if [ $UNBLOCK_ONLY -eq 1 ] && rtest "test -f /system/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk && pm list packages -s | grep -q '^package:com\\.google\\.android\\.gms\$'"; then
  MSG "执行 HAware 网络放行与权限补全..."
  rsend "sh /data/local/tmp/unblock_gms.sh; echo UNBLOCK_EXIT=\$?"
  "$RISH" </dev/null -c "sh /data/local/tmp/grant_perms_shell.sh"
  bash "$GMSDIR/root-off.sh"
  MSG "✅ HAware 放行完成！"
  exit 0
fi

MSG "挂载 GMS systemless 目录..."
mount_out=$(rsend "mount --bind /data/local/tmp/gms_sys/priv-app /system/priv-app 2>/dev/null; rc1=\$?; mount --bind /data/local/tmp/gms_sys/permissions /system/etc/permissions 2>/dev/null; rc2=\$?; if [ \$rc1 -ne 0 ] || [ \$rc2 -ne 0 ]; then echo MOUNT_FAILED; exit 0; fi; mount | grep -q 'gms_sys' && echo MOUNT_OK || echo MOUNT_FAILED")
if echo "$mount_out" | grep -q "MOUNT_OK"; then
  MSG "挂载完成"
else
  WARN "挂载失败 (rc1/rc2 非 0 或挂载未生效) — 中止重扫，请检查残留挂载"
  exit 4
fi

MSG "启动后台单次重扫与 HAware 网络放行（期间桌面会黑屏重启约 1 分钟，属正常现象）..."
rsend "rm -f /data/local/tmp/post_rescan.log; setsid /system/bin/sh /data/local/tmp/post_rescan.sh none </dev/null >/dev/null 2>&1 &" >/dev/null

sleep 45
done_ok=0
for i in $(seq 1 45); do
  if rtest "grep -q POST_RESCAN_DONE /data/local/tmp/post_rescan.log"; then
    done_ok=1
    break
  fi
  sleep 3
done

if [ $done_ok -eq 1 ]; then
  MSG "✅ 恢复完成：GMS 已挂载、网络已放行、权限与白名单已授予！"
  "$RISH" </dev/null -c "grep -E 'GMS_SYS_READY|After restricted|SHELL_GRANT_DONE|SELINUX=|PORT_34567' /data/local/tmp/post_rescan.log 2>/dev/null" || true
else
  WARN "后台仍在收尾中；如 30 秒后 Play 商店仍离线，请查看 /data/local/tmp/post_rescan.log"
fi
