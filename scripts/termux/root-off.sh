#!/data/data/com.termux/files/usr/bin/bash
# Harden temporary root state safely:
# - Restricts TCP port 34567 to loopback only via iptables/ip6tables and verifies the rules.
# - Leaves gl_sdy alive (kill -9 triggers UAF kernel panic) and leaves SELinux Permissive
#   while gms_sys (shell_data_file) is bind-mounted over /system/{priv-app,etc/permissions}.
# - Passing --full unmounts gms_sys first and restores SELinux Enforcing ONLY after both
#   bind mounts are confirmed gone.
set -u
PORT=34567
FULL=0
[ "${1:-}" = "--full" ] && FULL=1

MSG(){ printf "\033[1;32m[*]\033[0m %s\n" "$*"; }
WARN(){ printf "\033[1;33m[!]\033[0m %s\n" "$*"; }
rsend(){ printf "%s\nexit\n" "$1" | nc -w 8 127.0.0.1 $PORT 2>/dev/null; }
rhas(){ nc -z -w 2 127.0.0.1 $PORT 2>/dev/null; }

if ! rhas; then
  WARN "No active GhostLock session on 127.0.0.1:$PORT"
  exit 0
fi

FW_CMD="iptables -C INPUT ! -i lo -p tcp --dport $PORT -j DROP 2>/dev/null || iptables -I INPUT ! -i lo -p tcp --dport $PORT -j DROP 2>/dev/null || true; ip6tables -C INPUT ! -i lo -p tcp --dport $PORT -j DROP 2>/dev/null || ip6tables -I INPUT ! -i lo -p tcp --dport $PORT -j DROP 2>/dev/null || true; if iptables -C INPUT ! -i lo -p tcp --dport $PORT -j DROP 2>/dev/null && ip6tables -C INPUT ! -i lo -p tcp --dport $PORT -j DROP 2>/dev/null; then echo HARDENED_OK; else echo HARDENED_FAIL; fi"
MSG "Verifying TCP $PORT is restricted to loopback (leaving gl_sdy intact to avoid UAF panic)..."
if rsend "$FW_CMD" | grep -q "HARDENED_OK"; then
  MSG "Firewall verified"
else
  WARN "Firewall verification failed; check iptables/ip6tables manually"
fi

if [ $FULL -eq 1 ]; then
  MSG "Unmounting GMS systemless bind mounts; SELinux will be restored only after verification..."
  UNMOUNT_CMD='umount /system/priv-app 2>/dev/null || umount -l /system/priv-app 2>/dev/null || true; umount /system/etc/permissions 2>/dev/null || umount -l /system/etc/permissions 2>/dev/null || true; still=0; grep -q "gms_sys" /proc/self/mountinfo && still=1; if [ "$still" -eq 0 ]; then setenforce 1 2>/dev/null || true; echo "UNMOUNTED_SELINUX=$(getenforce 2>/dev/null)"; else echo "STILL_MOUNTED_SELINUX=$(getenforce 2>/dev/null)"; fi'
  unmount_out=$(rsend "$UNMOUNT_CMD")
  if printf '%s\n' "$unmount_out" | grep -q "UNMOUNTED_SELINUX=Enforcing"; then
    MSG "Unmounted & SELinux: Enforcing"
  elif printf '%s\n' "$unmount_out" | grep -q "UNMOUNTED_SELINUX="; then
    WARN "Unmounted, but SELinux is not Enforcing; check manually"
  else
    WARN "Bind mounts are still active; SELinux was left Permissive for safety"
  fi
fi
