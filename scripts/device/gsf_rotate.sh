#!/system/bin/sh
# Rotate the device's GSF/checkin identity to renew the temporary ~25h
# uncertified-device grace window. Does NOT clear app data, Google accounts,
# or the mounted system GMS image.
#
# Called from unblock_gms.sh as root (shell SELinux domain + BOOTCLASSPATH env).
# Optional env: GSF_OLD_ID=<current android_id>
# Output: GSF_ROTATE_OK old=<id> new=<id>   (exit 0)
#         GSF_ROTATE_FAILED ...             (exit 1, previous identity restored)

echo u:r:shell:s0 > /proc/self/attr/current 2>/dev/null || true
export PATH=/product/bin:/apex/com.android.runtime/bin:/apex/com.android.art/bin:/system_ext/bin:/system/bin:/system/xbin:/odm/bin:/vendor/bin:/vendor/xbin

# M13: Self-contained BCP/CLASSPATH derivation (for standalone invocation).
# When called from unblock_gms.sh, these are already exported; this is a no-op then.
export CLASSPATH=/data/local/tmp/network-control.dex
_bcp=''; _dbcp=''
for _p in $(pidof zygote64 2>/dev/null) $(pidof system_server 2>/dev/null) 1; do
  [ -r "/proc/$_p/environ" ] || continue
  [ -z "$_bcp" ] && _bcp=$(tr '\0' '\n' < "/proc/$_p/environ" 2>/dev/null | grep '^BOOTCLASSPATH=' | cut -d= -f2-)
  [ -z "$_dbcp" ] && _dbcp=$(tr '\0' '\n' < "/proc/$_p/environ" 2>/dev/null | grep '^DEX2OATBOOTCLASSPATH=' | cut -d= -f2-)
  [ -n "$_bcp" ] && [ -n "$_dbcp" ] && break
done
export BOOTCLASSPATH="${_bcp:-/apex/com.android.art/javalib/core-oj.jar:/system/framework/framework.jar}"
export DEX2OATBOOTCLASSPATH="${_dbcp:-/apex/com.android.art/javalib/core-oj.jar}"

GMS_UID=$(awk '/^com\.google\.android\.gms / {print $2; exit}' /data/system/packages.list 2>/dev/null)
GSF_UID=$(awk '/^com\.google\.android\.gsf / {print $2; exit}' /data/system/packages.list 2>/dev/null)
PLAY_UID=$(awk '/^com\.android\.vending / {print $2; exit}' /data/system/packages.list 2>/dev/null)
GMS_UID=${GMS_UID:-10223}
GSF_UID=${GSF_UID:-$GMS_UID}
PLAY_UID=${PLAY_UID:-10299}

GSERV_DB=/data/user/0/com.google.android.gsf/databases/gservices.db
CHECKIN_XML=/data/user/0/com.google.android.gms/shared_prefs/Checkin.xml
TOKEN_FILE=/data/user/0/com.google.android.gms/files/checkin_id_token
PSTATE_FILE=/data/user/0/com.google.android.gms/files/checkin/shared/persistent_state_data_store.pb
GSF_LEGACY_XML=/data/user/0/com.google.android.gsf/shared_prefs/CheckinService.xml
GSF_LEGACY_TOKEN=/data/user/0/com.google.android.gsf/files/security_token
GMS_COMPLIANCE_CACHE=/data/user/0/com.google.android.gms/files/gmscompliance/shared/cache.pb
VENDING_COMPLIANCE_CACHE=/data/user/0/com.android.vending/cache/gmscompliance.pb
VENDING_GSERV_CACHE=/data/user/0/com.android.vending/files/gservices_disk_cache
PLATFORM_TOKEN=/data/misc_ce/0/checkin/checkin_id_token
BACKUP_DIR=/data/local/tmp/gms_sys/checkin_backup
PREV_DIR=/data/local/tmp/gms_sys/rotation_prev
HIST=/data/local/tmp/rodgms_history.log

stop_apps() {
  /system/bin/am force-stop com.android.vending >/dev/null 2>&1 || true
  /system/bin/am force-stop com.google.android.gms >/dev/null 2>&1 || true
  /system/bin/am force-stop com.google.android.gsf >/dev/null 2>&1 || true
}

remove_identity() {
  rm -f "$GSERV_DB" "$GSERV_DB-journal" "$GSERV_DB-wal" "$GSERV_DB-shm"
  rm -f "$CHECKIN_XML" "$TOKEN_FILE" "$PSTATE_FILE"
  rm -f /data/user/0/com.google.android.gms/shared_prefs/com.google.android.gms.checkin.internal.*backoff*.xml
  rm -f /data/user/0/com.google.android.gms/shared_prefs/com.google.android.gms.checkin.internal.checkin_scheduled_checkin_storage.xml
  rm -rf "$GMS_COMPLIANCE_CACHE" "$VENDING_COMPLIANCE_CACHE" "$VENDING_GSERV_CACHE"
  rm -f "$GSF_LEGACY_XML" "$GSF_LEGACY_TOKEN"
  rm -f "$PLATFORM_TOKEN"
}

restore_one() {
  src="$1"; dst="$2"; uid="$3"; mode="$4"
  [ -f "$src" ] || return 1
  cp -f "$src" "$dst" 2>/dev/null || return 1
  chown "$uid:$uid" "$dst" 2>/dev/null || true
  chmod "$mode" "$dst" 2>/dev/null || true
  chcon u:object_r:privapp_data_file:s0:c512,c768 "$dst" 2>/dev/null || true
  return 0
}

restore_prev() {
  echo "GSF_ROTATE_ROLLBACK reason=$1"
  stop_apps
  mkdir -p /data/user/0/com.google.android.gsf/databases 2>/dev/null || true
  mkdir -p /data/user/0/com.google.android.gms/shared_prefs 2>/dev/null || true
  mkdir -p /data/user/0/com.google.android.gms/files/checkin/shared 2>/dev/null || true
  rb_fail=0
  restore_one "$PREV_DIR/gservices.db" "$GSERV_DB" "$GSF_UID" 660 || rb_fail=1
  restore_one "$PREV_DIR/Checkin.xml" "$CHECKIN_XML" "$GMS_UID" 660 || rb_fail=1
  restore_one "$PREV_DIR/checkin_id_token" "$TOKEN_FILE" "$GMS_UID" 660 || rb_fail=1
  restore_one "$PREV_DIR/persistent_state_data_store.pb" "$PSTATE_FILE" "$GMS_UID" 600 || rb_fail=1
  restore_one "$PREV_DIR/CheckinService.xml" "$GSF_LEGACY_XML" "$GSF_UID" 660 || rb_fail=1
  restore_one "$PREV_DIR/security_token" "$GSF_LEGACY_TOKEN" "$GSF_UID" 660 || rb_fail=1
  stop_apps
  rm -rf "$PREV_DIR" 2>/dev/null || true
  if [ "$rb_fail" -eq 1 ]; then
    echo "GSF_ROTATE_FAILED old=${OLD_ID:-none} ROLLBACK_INCOMPLETE"
  else
    echo "GSF_ROTATE_FAILED old=${OLD_ID:-none}"
  fi
  return 1
}

mkdir -p /data/local/tmp/gms_sys 2>/dev/null || true
rm -rf "$PREV_DIR" 2>/dev/null || true
mkdir -p "$PREV_DIR" 2>/dev/null || true
# M9 v3: Copy each file to temp then atomic mv; verify non-empty result.
# Any critical file that exists but fails to copy non-empty → abort before remove_identity.
for f in "$GSERV_DB" "$CHECKIN_XML" "$TOKEN_FILE" "$PSTATE_FILE" "$GSF_LEGACY_XML" "$GSF_LEGACY_TOKEN"; do
  [ -f "$f" ] || continue
  _tmp="$PREV_DIR/$(basename "$f").tmp"
  _dst="$PREV_DIR/$(basename "$f")"
  cp -f "$f" "$_tmp" 2>/dev/null || true
  if [ -s "$_tmp" ]; then
    mv -f "$_tmp" "$_dst" 2>/dev/null || true
  fi
done

# M9 v5: Verify ALL critical identity files were backed up — non-empty AND content matches.
for _check in "$GSERV_DB:$PREV_DIR/gservices.db" "$CHECKIN_XML:$PREV_DIR/Checkin.xml" "$TOKEN_FILE:$PREV_DIR/checkin_id_token" "$PSTATE_FILE:$PREV_DIR/persistent_state_data_store.pb" "$GSF_LEGACY_XML:$PREV_DIR/CheckinService.xml" "$GSF_LEGACY_TOKEN:$PREV_DIR/security_token"; do
  _src="${_check%%:*}"
  _bak="${_check##*:}"
  if [ -s "$_src" ] && [ ! -s "$_bak" ]; then
    echo "GSF_ROTATE_FAILED backup-error=$(basename "$_src") not copied"
    rm -rf "$PREV_DIR" 2>/dev/null || true
    exit 1
  fi
  if [ -s "$_src" ] && [ -s "$_bak" ] && ! cmp -s "$_src" "$_bak" 2>/dev/null; then
    echo "GSF_ROTATE_FAILED backup-error=$(basename "$_src") content mismatch (truncated copy)"
    rm -rf "$PREV_DIR" 2>/dev/null || true
    exit 1
  fi
done

OLD_ID="${GSF_OLD_ID:-}"
if [ -z "$OLD_ID" ] || [ "$OLD_ID" = "0" ]; then
  OLD_ID=""
  if [ -f "$CHECKIN_XML" ]; then
    OLD_ID=$(sed -n 's/.*name="android_id">\([0-9][0-9]*\)<.*/\1/p' "$CHECKIN_XML" | head -n 1)
  fi
fi
echo "GSF_ROTATE_BEGIN old=${OLD_ID:-none}"

# First stop, then delete. A second pass closes the tiny race where a restarted
# GMS/GSF process rewrites checkin_id_token from stale in-memory state.
stop_apps
remove_identity
stop_apps
remove_identity

# Launch Play Store only to bring GMS up; it is force-stopped again after check-in.
/system/bin/am start --user 0 -n com.android.vending/com.android.vending.AssetBrowserActivity >/dev/null 2>&1 || true
i=0
while [ "$i" -lt 25 ]; do
  if [ -n "$(pidof com.google.android.gms 2>/dev/null)" ]; then
    break
  fi
  sleep 1
  i=$((i + 1))
done
if [ -z "$(pidof com.google.android.gms 2>/dev/null)" ]; then
  restore_prev "gms-not-started"
  exit 1
fi

# HAware can re-apply on a fresh process start; clear it again before check-in.
if [ -x /data/local/tmp/suid ] && [ -s /data/local/tmp/network-control.dex ] && [ -n "$CLASSPATH" ]; then
  UIDS="$GMS_UID $PLAY_UID"
  /data/local/tmp/suid 1000 1000 /system/bin/app_process /system/bin HonorNetworkControl unblock-policy $UIDS >/dev/null 2>&1 || true
  /system/bin/app_process /system/bin HonorNetworkControl unblock-packets $UIDS >/dev/null 2>&1 || true
fi

NEW_ID=""
try=0
while [ "$try" -lt 3 ] && [ -z "$NEW_ID" ]; do
  try=$((try + 1))
  /system/bin/am broadcast -a android.server.checkin.CHECKIN_NOW -n com.google.android.gms/.checkin.CheckinServiceImposeReceiver >/dev/null 2>&1 || true
  /system/bin/am broadcast -a android.provider.Telephony.SECRET_CODE -d android_secret_code://2432546 -n com.google.android.gms/.checkin.CheckinServiceSecretCodeReceiver >/dev/null 2>&1 || true
  i=0
  while [ "$i" -lt 20 ]; do
    if [ -f "$CHECKIN_XML" ]; then
      cand=$(sed -n 's/.*name="android_id">\([0-9][0-9]*\)<.*/\1/p' "$CHECKIN_XML" | head -n 1)
      if [ -n "$cand" ] && [ "$cand" != "0" ] && { [ -z "$OLD_ID" ] || [ "$cand" != "$OLD_ID" ]; }; then
        NEW_ID="$cand"
        break
      fi
    fi
    sleep 1
    i=$((i + 1))
  done
done

if [ -z "$NEW_ID" ]; then
  restore_prev "checkin-timeout"
  exit 1
fi

i=0
while [ "$i" -lt 10 ]; do
  if [ -s "$GSERV_DB" ] && [ -s "$TOKEN_FILE" ]; then
    break
  fi
  sleep 1
  i=$((i + 1))
done

# M10: Verify DB/token materialized after wait; on failure roll back.
if [ ! -s "$GSERV_DB" ] || [ ! -s "$TOKEN_FILE" ]; then
  restore_prev "db-token-missing"
  exit 1
fi

# Drop Play Store's stale GSF ID cache and compliance cache; leave it stopped
# so the helper app relaunches it with the fresh identity.
stop_apps
rm -rf "$VENDING_GSERV_CACHE" "$VENDING_COMPLIANCE_CACHE" 2>/dev/null || true

mkdir -p "$BACKUP_DIR" 2>/dev/null || true
# M10 v2: Remove old backup files first, so -s check after write is valid
# (if old non-empty file exists, cp/mv failure leaves it → -s true → no warning).
BACKUP_FAIL=0
rm -f "$BACKUP_DIR/gservices.db" "$BACKUP_DIR/checkin_id_token" "$BACKUP_DIR/persistent_state_data_store.pb" 2>/dev/null || true
if [ -s "$GSERV_DB" ]; then
  cp -f "$GSERV_DB" "$BACKUP_DIR/gservices.db.tmp" 2>/dev/null && mv -f "$BACKUP_DIR/gservices.db.tmp" "$BACKUP_DIR/gservices.db" 2>/dev/null
  [ -s "$BACKUP_DIR/gservices.db" ] || BACKUP_FAIL=1
fi
if [ -s "$TOKEN_FILE" ]; then
  cp -f "$TOKEN_FILE" "$BACKUP_DIR/checkin_id_token.tmp" 2>/dev/null && mv -f "$BACKUP_DIR/checkin_id_token.tmp" "$BACKUP_DIR/checkin_id_token" 2>/dev/null
  [ -s "$BACKUP_DIR/checkin_id_token" ] || BACKUP_FAIL=1
fi
if [ -s "$PSTATE_FILE" ]; then
  cp -f "$PSTATE_FILE" "$BACKUP_DIR/persistent_state_data_store.pb.tmp" 2>/dev/null && mv -f "$BACKUP_DIR/persistent_state_data_store.pb.tmp" "$BACKUP_DIR/persistent_state_data_store.pb" 2>/dev/null
  [ -s "$BACKUP_DIR/persistent_state_data_store.pb" ] || BACKUP_FAIL=1
fi
if [ "$BACKUP_FAIL" -eq 1 ]; then
  echo "GSF_ROTATE_FAILED backup-write-incomplete — checkin_backup not updated"
  rm -rf "$PREV_DIR" 2>/dev/null || true
  exit 1
fi

printf '[%s] GSF_ROTATE old=%s new=%s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "${OLD_ID:-none}" "$NEW_ID" >> "$HIST" 2>/dev/null || true
chmod 644 "$HIST" 2>/dev/null || true
rm -rf "$PREV_DIR" 2>/dev/null || true
echo "GSF_ROTATE_OK old=${OLD_ID:-none} new=$NEW_ID"
exit 0
