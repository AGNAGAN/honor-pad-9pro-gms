#!/data/data/com.termux/files/usr/bin/bash
# Harden temporary root state safely:
# - Restricts TCP port 34567 to loopback only via iptables/ip6tables.
# - Leaves gl_sdy alive (kill -9 triggers UAF kernel panic) and leaves SELinux Permissive
#   while gms_sys (shell_data_file) is bind-mounted over /system/{priv-app,etc/permissions}.
# - Passing --full unmounts gms_sys first and then restores SELinux Enforcing.
set -u
PORT=34567
FULL=0
[ "${1:-}" = "--full" ] && FULL=1

MSG(){ printf "\033[1;32m[*]\033[0m %s\n" "$*"; }
WARN(){ printf "\033[1;33m[!]\033[0m %s\n" "$*"; }
rsend(){ printf "%s\nexit\n" "$1" | nc -w 4 127.0.0.1 $PORT 2>/dev/null; }
rhas(){ nc -z -w 2 127.0.0.1 $PORT 2>/dev/null; }

if ! rhas; then
  WARN "No active GhostLock session on 127.0.0.1:$PORT"
  exit 0
fi

MSG "Restricting TCP $PORT to loopback only (leaving gl_sdy intact to avoid UAF panic)..."
rsend "iptables -C INPUT ! -i lo -p tcp --dport $PORT -j DROP 2>/dev/null || iptables -I INPUT ! -i lo -p tcp --dport $PORT -j DROP 2>/dev/null; ip6tables -C INPUT ! -i lo -p tcp --dport $PORT -j DROP 2>/dev/null || ip6tables -I INPUT ! -i lo -p tcp --dport $PORT -j DROP 2>/dev/null; echo FW_OK" | grep -q "FW_OK" && MSG "Firewall applied" || WARN "iptables unavailable"

if [ $FULL -eq 1 ]; then
  MSG "Unmounting GMS systemless bind mounts and restoring SELinux Enforcing..."
  _out=$(mktemp 2>/dev/null || echo /data/local/tmp/_rootoff.out)
  rsend "umount /system/priv-app 2>/dev/null; rc1=\$?
  umount /system/etc/permissions 2>/dev/null; rc2=\$?
  if [ \$rc1 -ne 0 ] || [ \$rc2 -ne 0 ]; then
    echo UMOUNT_FAILED rc1=\$rc1 rc2=\$rc2
    exit 0
  fi
  setenforce 1; getenforce" > "$_out"
  if grep -q UMOUNT_FAILED "$_out"; then
    WARN "umount failed (mount still busy) — refusing setenforce 1 per invariant 1"
    rm -f "$_out"
    exit 1
  fi
  grep -qi enforcing "$_out" && MSG "Unmounted & SELinux: Enforcing" || WARN "Check unmount/SELinux status manually"
  rm -f "$_out"
fi
