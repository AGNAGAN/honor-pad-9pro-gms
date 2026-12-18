#!/system/bin/sh
# Rotate the device's GSF/checkin identity to renew the temporary ~25h
# uncertified-device grace window. Does NOT clear app data, Google accounts,
# or the mounted system GMS image.
#
# Called from unblock_gms.sh as root (shell SELinux domain + BOOTCLASSPATH env).
# Optional env: GSF_OLD_ID=<current android_id>
# Output: GSF_ROTATE_OK old=<id> new=<id>   (exit 0)
#         GSF_ROTATE_FAILED ...             (exit 1, previous identity files restored)

echo u:r:shell:s0 > /proc/self/attr/current 2>/dev/null || true
export PATH=/product/bin:/apex/com.android.runtime/bin:/apex/com.android.art/bin:/system_ext/bin:/system/bin:/system/xbin:/odm/bin:/vendor/bin:/vendor/xbin
umask 077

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
PLAY_UID=${PLAY_UID:-10306}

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

# Restore one file only if it existed when the snapshot was taken (recorded in
# the manifest). Legitimately absent files are skipped instead of being reported
# as an incomplete rollback; a present-but-missing backup is still a failure.
restore_one() {
  name="$1"; dst="$2"; uid="$3"; mode="$4"
  if ! grep -qx "$name" "$PREV_DIR/manifest" 2>/dev/null; then
    return 0
  fi
  src="$PREV_DIR/$name"
  if [ ! -f "$src" ]; then
    echo "GSF_ROTATE_RESTORE_FAILED name=$name missing"
    return 1
  fi
  tmp="${dst}.restore.$$"
  rm -f "$tmp" 2>/dev/null || true
  if cp -f "$src" "$tmp" 2>/dev/null \
     && chmod "$mode" "$tmp" 2>/dev/null \
     && cmp -s "$src" "$tmp" 2>/dev/null; then
    chown "$uid:$uid" "$tmp" 2>/dev/null || true
    chcon u:object_r:privapp_data_file:s0:c512,c768 "$tmp" 2>/dev/null || true
    if mv -f "$tmp" "$dst" 2>/dev/null; then
      return 0
    fi
  fi
  rm -f "$tmp" 2>/dev/null || true
  echo "GSF_ROTATE_RESTORE_FAILED name=$name"
  return 1
}

restore_prev() {
  echo "GSF_ROTATE_ROLLBACK reason=$1"
  stop_apps
  mkdir -p /data/user/0/com.google.android.gsf/databases 2>/dev/null || true
  mkdir -p /data/user/0/com.google.android.gms/shared_prefs 2>/dev/null || true
  mkdir -p /data/user/0/com.google.android.gms/files/checkin/shared 2>/dev/null || true
  rc=0
  restore_one gservices.db "$GSERV_DB" "$GSF_UID" 660 || rc=1
  restore_one Checkin.xml "$CHECKIN_XML" "$GMS_UID" 660 || rc=1
  restore_one checkin_id_token "$TOKEN_FILE" "$GMS_UID" 660 || rc=1
  restore_one persistent_state_data_store.pb "$PSTATE_FILE" "$GMS_UID" 600 || rc=1
  restore_one CheckinService.xml "$GSF_LEGACY_XML" "$GSF_UID" 660 || rc=1
  restore_one security_token "$GSF_LEGACY_TOKEN" "$GSF_UID" 660 || rc=1
  stop_apps
  if [ "$rc" -eq 0 ]; then
    rm -rf "$PREV_DIR" 2>/dev/null || true
    echo "GSF_ROTATE_FAILED old=${OLD_ID:-none} reason=$1"
  else
    chmod 700 "$PREV_DIR" 2>/dev/null || true
    echo "GSF_ROTATE_ROLLBACK_INCOMPLETE prev=$PREV_DIR reason=$1"
    echo "GSF_ROTATE_FAILED old=${OLD_ID:-none} reason=$1"
  fi
  exit 1
}

# Stage one persistent backup file with strict temp -> chmod -> cmp -> mv checks.
# The caller commits staged temp files only after every active source succeeded,
# so an error leaves all previous backups untouched.
stage_backup_file() {
  src="$1"; tmp="$2"; mode="$3"
  rm -f "$tmp" 2>/dev/null || true
  if cp -f "$src" "$tmp" 2>/dev/null \
     && chmod "$mode" "$tmp" 2>/dev/null \
     && cmp -s "$src" "$tmp" 2>/dev/null; then
    return 0
  fi
  rm -f "$tmp" 2>/dev/null || true
  return 1
}

OLD_ID="${GSF_OLD_ID:-}"
if [ -z "$OLD_ID" ] || [ "$OLD_ID" = "0" ]; then
  OLD_ID=""
  if [ -f "$CHECKIN_XML" ]; then
    OLD_ID=$(sed -n 's/.*name="android_id">\([0-9][0-9]*\)<.*/\1/p' "$CHECKIN_XML" | head -n 1)
  fi
fi

mkdir -p /data/local/tmp/gms_sys 2>/dev/null || true
PREV_STAGE="${PREV_DIR}.tmp.$$"
rm -rf "$PREV_STAGE" 2>/dev/null || true
if ! mkdir -p "$PREV_STAGE" 2>/dev/null; then
  echo "GSF_ROTATE_FAILED old=${OLD_ID:-none} reason=backup-dir"
  exit 1
fi
chmod 700 "$PREV_STAGE" 2>/dev/null || true

# Stop apps first so the identity snapshot below is consistent.
stop_apps
sleep 1

backup_fail=0
: > "$PREV_STAGE/manifest" 2>/dev/null || backup_fail=1
for f in "$GSERV_DB" "$CHECKIN_XML" "$TOKEN_FILE" "$PSTATE_FILE" "$GSF_LEGACY_XML" "$GSF_LEGACY_TOKEN"; do
  [ -f "$f" ] || continue
  name=$(basename "$f")
  tmp="$PREV_STAGE/.$name.tmp"
  if stage_backup_file "$f" "$tmp" 600 \
     && mv -f "$tmp" "$PREV_STAGE/$name" 2>/dev/null \
     && printf '%s\n' "$name" >> "$PREV_STAGE/manifest" 2>/dev/null; then
    :
  else
    rm -f "$tmp" 2>/dev/null || true
    backup_fail=1
  fi
done
if [ "$backup_fail" -ne 0 ]; then
  rm -rf "$PREV_STAGE" 2>/dev/null || true
  echo "GSF_ROTATE_FAILED old=${OLD_ID:-none} reason=backup-copy"
  exit 1
fi
rm -rf "$PREV_DIR" 2>/dev/null || true
if ! mv "$PREV_STAGE" "$PREV_DIR" 2>/dev/null; then
  rm -rf "$PREV_STAGE" 2>/dev/null || true
  echo "GSF_ROTATE_FAILED old=${OLD_ID:-none} reason=backup-publish"
  exit 1
fi
chmod 700 "$PREV_DIR" 2>/dev/null || true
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
fi

# Wait for the new identity to be committed to GSF/GMS storage.
i=0
while [ "$i" -lt 20 ]; do
  if [ -s "$GSERV_DB" ] && [ -s "$TOKEN_FILE" ]; then
    break
  fi
  sleep 1
  i=$((i + 1))
done

# Drop Play Store's stale GSF ID cache and compliance cache; stop twice to close
# the race where a dying Play process flushes its cache after our first delete.
stop_apps
rm -rf "$VENDING_GSERV_CACHE" "$VENDING_COMPLIANCE_CACHE" 2>/dev/null || true
sleep 1
stop_apps
rm -rf "$VENDING_GSERV_CACHE" "$VENDING_COMPLIANCE_CACHE" 2>/dev/null || true

if [ ! -s "$GSERV_DB" ] || [ ! -s "$TOKEN_FILE" ]; then
  restore_prev "missing-identity-files"
fi

# Persist the new identity for the next boot. Directory is traversable (711) so
# the uid=2000 status probe can stat the files, but not list or modify them.
# M10: stage every active file first (temp -> chmod 600 -> cmp), move old backups
# aside, publish; on any failure remove partial publishes, restore ALL old
# backups and roll back the rotation.
BACKUP_FAIL=0
BACKUP_NAMES="gservices.db checkin_id_token"
if [ -s "$PSTATE_FILE" ]; then
  BACKUP_NAMES="$BACKUP_NAMES persistent_state_data_store.pb"
fi
mkdir -p "$BACKUP_DIR" 2>/dev/null || BACKUP_FAIL=1
chmod 711 "$BACKUP_DIR" 2>/dev/null || BACKUP_FAIL=1
if [ "$BACKUP_FAIL" -eq 0 ]; then
  for _n in $BACKUP_NAMES; do
    case "$_n" in
      gservices.db) _src="$GSERV_DB" ;;
      checkin_id_token) _src="$TOKEN_FILE" ;;
      persistent_state_data_store.pb) _src="$PSTATE_FILE" ;;
    esac
    stage_backup_file "$_src" "$BACKUP_DIR/.$_n.tmp.$$" 600 || { BACKUP_FAIL=1; break; }
  done
fi
if [ "$BACKUP_FAIL" -eq 0 ]; then
  for _n in $BACKUP_NAMES; do
    if [ -f "$BACKUP_DIR/$_n" ]; then
      mv -f "$BACKUP_DIR/$_n" "$BACKUP_DIR/.$_n.old.$$" 2>/dev/null || { BACKUP_FAIL=1; break; }
    fi
  done
fi
BACKUP_PUBLISHED=""
if [ "$BACKUP_FAIL" -eq 0 ]; then
  for _n in $BACKUP_NAMES; do
    if mv -f "$BACKUP_DIR/.$_n.tmp.$$" "$BACKUP_DIR/$_n" 2>/dev/null; then
      BACKUP_PUBLISHED="$BACKUP_PUBLISHED $_n"
    else
      BACKUP_FAIL=1
      break
    fi
  done
fi
if [ "$BACKUP_FAIL" -ne 0 ]; then
  for _n in $BACKUP_PUBLISHED; do
    rm -f "$BACKUP_DIR/$_n" 2>/dev/null || true
  done
  for _n in $BACKUP_NAMES; do
    if [ -f "$BACKUP_DIR/.$_n.old.$$" ]; then
      mv -f "$BACKUP_DIR/.$_n.old.$$" "$BACKUP_DIR/$_n" 2>/dev/null || true
    fi
    rm -f "$BACKUP_DIR/.$_n.tmp.$$" 2>/dev/null || true
  done
  echo "GSF_ROTATE_BACKUP_UPDATED_FAILED"
  restore_prev "backup-update-failed"
fi
for _n in $BACKUP_NAMES; do
  rm -f "$BACKUP_DIR/.$_n.old.$$" 2>/dev/null || true
done

printf '[%s] GSF_ROTATE old=%s new=%s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "${OLD_ID:-none}" "$NEW_ID" >> "$HIST" 2>/dev/null || true
chmod 644 "$HIST" 2>/dev/null || true
rm -rf "$PREV_DIR" 2>/dev/null || true
echo "GSF_ROTATE_OK old=${OLD_ID:-none} new=$NEW_ID"
exit 0
