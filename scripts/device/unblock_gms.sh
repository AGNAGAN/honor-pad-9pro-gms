#!/system/bin/sh
# Unblock Honor HAware / pgNetFilter single-UID network restriction for GMS & Play Store,
# verify restriction removal, ensure valid GSF android_id via Checkin/backup, and record state.
# Requires uid=0 root shell; switches SELinux domain to u:r:shell:s0 so servicemanager allows binder lookup.

echo u:r:shell:s0 > /proc/self/attr/current 2>/dev/null || true

export ANDROID_DATA=/data
export ANDROID_ART_ROOT=/apex/com.android.art
export ANDROID_TZDATA_ROOT=/apex/com.android.tzdata
export ANDROID_ASSETS=/system/app
export ANDROID_ROOT=/system
export ANDROID_I18N_ROOT=/apex/com.android.i18n
export ANDROID_STORAGE=/storage
export PATH=/product/bin:/apex/com.android.runtime/bin:/apex/com.android.art/bin:/system_ext/bin:/system/bin:/system/xbin:/odm/bin:/vendor/bin:/vendor/xbin
umask 077

# Caller-handed lock support: when invoked synchronously by a lock holder
# (e.g. root-on.sh --unblock, RootBridge/ShellWorker), keep its lease fresh
# without ever releasing it; the caller owns release.
LOCK_DIR=/data/local/tmp/gms_restore.lock
LOCK_HEARTBEAT_PID=""
start_caller_lock_heartbeat() {
  [ -n "${LOCK_TOKEN:-}" ] || return 0
  [ -d "$LOCK_DIR" ] || return 0
  [ "$(cat "$LOCK_DIR/token" 2>/dev/null)" = "$LOCK_TOKEN" ] || return 0
  (
    while :; do
      sleep 15
      [ -d "$LOCK_DIR" ] || exit 0
      [ "$(cat "$LOCK_DIR/token" 2>/dev/null)" = "$LOCK_TOKEN" ] || exit 0
      _hb_ts=$(date +%s 2>/dev/null || echo 0)
      if printf '%s\n' "$_hb_ts" > "$LOCK_DIR/ts.hb.$$" 2>/dev/null; then
        chmod 644 "$LOCK_DIR/ts.hb.$$" 2>/dev/null || true
        mv -f "$LOCK_DIR/ts.hb.$$" "$LOCK_DIR/ts" 2>/dev/null || rm -f "$LOCK_DIR/ts.hb.$$" 2>/dev/null || true
      fi
    done
  ) >/dev/null 2>&1 &
  LOCK_HEARTBEAT_PID=$!
  trap 'if [ -n "${LOCK_HEARTBEAT_PID:-}" ]; then kill "$LOCK_HEARTBEAT_PID" 2>/dev/null || true; fi' 0
}
start_caller_lock_heartbeat

# /proc/1/environ on MagicOS 8 does not hold BOOTCLASSPATH; read from zygote64/system_server (uid=0) with static fallback.
_bcp=""
_dbcp=""
for _proc in $(pidof zygote64 2>/dev/null) $(pidof system_server 2>/dev/null) 1; do
  [ -r "/proc/$_proc/environ" ] || continue
  [ -z "$_bcp" ] && _bcp=$(tr "\0" "\n" < "/proc/$_proc/environ" 2>/dev/null | grep "^BOOTCLASSPATH=" | cut -d= -f2-)
  [ -z "$_dbcp" ] && _dbcp=$(tr "\0" "\n" < "/proc/$_proc/environ" 2>/dev/null | grep "^DEX2OATBOOTCLASSPATH=" | cut -d= -f2-)
  [ -n "$_bcp" ] && [ -n "$_dbcp" ] && break
done

export BOOTCLASSPATH="${_bcp:-/apex/com.android.art/javalib/core-oj.jar:/apex/com.android.art/javalib/core-libart.jar:/apex/com.android.art/javalib/okhttp.jar:/apex/com.android.art/javalib/bouncycastle.jar:/apex/com.android.art/javalib/apache-xml.jar:/system/framework/framework.jar:/system/framework/framework-graphics.jar:/system/framework/ext.jar:/system/framework/telephony-common.jar:/system/framework/voip-common.jar:/system/framework/ims-common.jar:/system/framework/framework-magic.jar:/system/framework/hnTelephony-common.jar:/system/framework/hnIms-common.jar:/system/framework/emui-addon.jar:/system/framework/com.hihonor.nfc.jar:/system/framework/org.ifaa.android.manager.jar:/system/framework/hwperf.jar:/system/framework/hncustmagic.jar:/system/framework/hncustframework.jar:/system/framework/servicehost.jar:/system/framework/hwcustIms-common.jar:/system/framework/hwcustTelephony-common.jar:/system/framework/hwIAwareAL.jar:/apex/com.android.i18n/javalib/core-icu4j.jar:/apex/com.android.adservices/javalib/framework-adservices.jar:/apex/com.android.adservices/javalib/framework-sdksandbox.jar:/apex/com.android.appsearch/javalib/framework-appsearch.jar:/apex/com.android.btservices/javalib/framework-bluetooth.jar:/apex/com.android.configinfrastructure/javalib/framework-configinfrastructure.jar:/apex/com.android.conscrypt/javalib/conscrypt.jar:/apex/com.android.devicelock/javalib/framework-devicelock.jar:/apex/com.android.healthfitness/javalib/framework-healthfitness.jar:/apex/com.android.ipsec/javalib/android.net.ipsec.ike.jar:/apex/com.android.media/javalib/updatable-media.jar:/apex/com.android.mediaprovider/javalib/framework-mediaprovider.jar:/apex/com.android.mediaprovider/javalib/framework-pdf.jar:/apex/com.android.ondevicepersonalization/javalib/framework-ondevicepersonalization.jar:/apex/com.android.os.statsd/javalib/framework-statsd.jar:/apex/com.android.permission/javalib/framework-permission.jar:/apex/com.android.permission/javalib/framework-permission-s.jar:/apex/com.android.scheduling/javalib/framework-scheduling.jar:/apex/com.android.sdkext/javalib/framework-sdkextensions.jar:/apex/com.android.tethering/javalib/framework-connectivity.jar:/apex/com.android.tethering/javalib/framework-connectivity-t.jar:/apex/com.android.tethering/javalib/framework-tethering.jar:/apex/com.android.uwb/javalib/framework-uwb.jar:/apex/com.android.virt/javalib/framework-virtualization.jar:/apex/com.android.wifi/javalib/framework-wifi.jar:/com.hihonor.hnextservices/javalib/framework-hnextservices.jar}"
export DEX2OATBOOTCLASSPATH="${_dbcp:-/apex/com.android.art/javalib/core-oj.jar:/apex/com.android.art/javalib/core-libart.jar:/apex/com.android.art/javalib/okhttp.jar:/apex/com.android.art/javalib/bouncycastle.jar:/apex/com.android.art/javalib/apache-xml.jar:/system/framework/framework.jar:/system/framework/framework-graphics.jar:/system/framework/ext.jar:/system/framework/telephony-common.jar:/system/framework/voip-common.jar:/system/framework/ims-common.jar:/system/framework/framework-magic.jar:/system/framework/hnTelephony-common.jar:/system/framework/hnIms-common.jar:/system/framework/emui-addon.jar:/system/framework/com.hihonor.nfc.jar:/system/framework/org.ifaa.android.manager.jar:/system/framework/hwperf.jar:/system/framework/hncustmagic.jar:/system/framework/hncustframework.jar:/system/framework/servicehost.jar:/system/framework/hwcustIms-common.jar:/system/framework/hwcustTelephony-common.jar:/system/framework/hwIAwareAL.jar:/apex/com.android.i18n/javalib/core-icu4j.jar}"
export CLASSPATH=/data/local/tmp/network-control.dex

GMS_UID=$(awk '/^com\.google\.android\.gms / {print $2; exit}' /data/system/packages.list 2>/dev/null)
GSF_UID=$(awk '/^com\.google\.android\.gsf / {print $2; exit}' /data/system/packages.list 2>/dev/null)
PLAY_UID=$(awk '/^com\.android\.vending / {print $2; exit}' /data/system/packages.list 2>/dev/null)
GMS_UID=${GMS_UID:-10223}
GSF_UID=${GSF_UID:-$GMS_UID}
PLAY_UID=${PLAY_UID:-10309}

UIDS="$GMS_UID $PLAY_UID"
if [ "$GSF_UID" != "$GMS_UID" ] && [ "$GSF_UID" != "$PLAY_UID" ]; then
  UIDS="$UIDS $GSF_UID"
fi

echo "GMS_UID=$GMS_UID GSF_UID=$GSF_UID PLAY_UID=$PLAY_UID"

protect_smartpower() {
  # Prevent Honor PowerGenie / SmartPower from re-blacklisting GMS/Play/Helper before/after unblocking
  /data/local/tmp/suid 1000 1000 /system/bin/content update \
    --uri content://com.hihonor.android.smartpowerprovider/unifiedpowerapps \
    --bind is_protected:i:1 --bind is_changed:i:1 \
    --where "pkg_name IN ('com.google.android.gms','com.google.android.gsf','com.android.vending','com.dytchem.rodgms')" \
    >/dev/null 2>&1 || true
}

run_unblock_pass() {
  protect_smartpower
  echo "=== ALLOW POLICY (UID 1000 -> netpolicy 1002) ==="
  POLICY_OUT=$(/data/local/tmp/suid 1000 1000 /system/bin/app_process /system/bin HonorNetworkControl unblock-policy $UIDS 2>&1)
  POLICY_RC=$?
  echo "$POLICY_OUT"

  echo "=== ALLOW PACKETS (UID 0 -> network_management 1111) ==="
  PACKETS_OUT=$(/system/bin/app_process /system/bin HonorNetworkControl unblock-packets $UIDS 2>&1)
  echo "$PACKETS_OUT"

  GMS_RES=unknown
  PLAY_RES=unknown
  printf "%s\n" "$PACKETS_OUT" | grep -q "uid=$GMS_UID packets .*after=false" && GMS_RES=false
  printf "%s\n" "$PACKETS_OUT" | grep -q "uid=$GMS_UID packets .*after=true" && GMS_RES=true
  printf "%s\n" "$PACKETS_OUT" | grep -q "uid=$PLAY_UID packets .*after=false" && PLAY_RES=false
  printf "%s\n" "$PACKETS_OUT" | grep -q "uid=$PLAY_UID packets .*after=true" && PLAY_RES=true
}

POLICY_RC=1
GMS_RES=unknown
PLAY_RES=unknown
for _try in 1 2 3; do
  run_unblock_pass
  if [ "$POLICY_RC" -eq 0 ] && [ "$GMS_RES" = "false" ] && [ "$PLAY_RES" = "false" ]; then
    break
  fi
  echo "RETRY_UNBLOCK attempt=$_try policy_rc=$POLICY_RC gms_res=$GMS_RES play_res=$PLAY_RES"
  sleep 1
done

read_android_id() {
  /system/bin/app_process /system/bin HonorNetworkControl check-android-id 2>/dev/null | sed -n 's/^android_id=//p' | head -n 1
}

read_gsf_state() {
  _prev_status="${UNCERTIFIED_STATUS:-}"
  _prev_expiry="${UNCERTIFIED_EXPIRY_MS:-}"
  _rs_try=0
  while [ "$_rs_try" -lt 3 ]; do
    GSF_STATE_OUT=$(/system/bin/app_process /system/bin HonorNetworkControl check-gsf-state 2>/dev/null || true)
    UNCERTIFIED_STATUS=$(printf "%s\n" "$GSF_STATE_OUT" | sed -n 's/^uncertified_status=//p' | head -n 1)
    UNCERTIFIED_EXPIRY_MS=$(printf "%s\n" "$GSF_STATE_OUT" | sed -n 's/^uncertified_status_expiration_time_ms=//p' | head -n 1)
    if [ -n "$UNCERTIFIED_STATUS" ] && [ -n "$UNCERTIFIED_EXPIRY_MS" ]; then
      return 0
    fi
    _rs_try=$((_rs_try + 1))
    sleep 1
  done
  UNCERTIFIED_STATUS="$_prev_status"
  UNCERTIFIED_EXPIRY_MS="$_prev_expiry"
  return 1
}

# Android /system/bin/sh arithmetic wraps at 32 bits: epoch_ms (~1.8e12)
# overflows to negative values (observed now_ms=-1990999024), which silently
# disabled the expiring-soon decision branch. Build ms values by string
# concatenation and compare with awk (doubles are exact for integers < 2^53).
now_ms_str() { printf '%s000' "$(date +%s 2>/dev/null || echo 0)"; }
ms_ge() { awk -v a="$1" -v b="$2" -v m="$3" 'BEGIN{exit !(a-b>=m)}'; }

grace_valid() {
  [ "$UNCERTIFIED_STATUS" = "1" ] || return 1
  case "$UNCERTIFIED_EXPIRY_MS" in
    ""|*[!0-9]*) return 1 ;;
  esac
  _now_ms=$(now_ms_str)
  ms_ge "$UNCERTIFIED_EXPIRY_MS" "$_now_ms" "$ROTATE_MARGIN_MS"
}

BACKUP_DIR="/data/local/tmp/gms_sys/checkin_backup"
GSERV_DB="/data/user/0/com.google.android.gsf/databases/gservices.db"
TOKEN_FILE="/data/user/0/com.google.android.gms/files/checkin_id_token"
PSTATE_FILE="/data/user/0/com.google.android.gms/files/checkin/shared/persistent_state_data_store.pb"
NET_STATE="/data/local/tmp/gms_net.state"
HIST="/data/local/tmp/rodgms_history.log"
ROTATE_MARGIN_MS=21600000
ROTATE_FAILED=0
BACKUP_UPDATE_FAILED=0

ANDROID_ID=$(printf "%s\n" "$PACKETS_OUT" | sed -n 's/^android_id=//p' | head -n 1)
ANDROID_ID=${ANDROID_ID:-0}
echo "CHECKIN_ANDROID_ID_BEFORE=$ANDROID_ID"

NEED_VENDING_RESTART=0
if [ "$ANDROID_ID" = "0" ] || [ -z "$ANDROID_ID" ]; then
  NEED_VENDING_RESTART=1
  if [ -s "$BACKUP_DIR/gservices.db" ] && [ -s "$BACKUP_DIR/checkin_id_token" ]; then
    echo "=== RESTORE CHECKIN BACKUP ==="
    /system/bin/am force-stop com.google.android.gms >/dev/null 2>&1 || true
    /system/bin/am force-stop com.google.android.gsf >/dev/null 2>&1 || true
    sleep 1
    mkdir -p /data/user/0/com.google.android.gsf/databases /data/user/0/com.google.android.gms/files
    rm -f "$GSERV_DB-journal" "$GSERV_DB-wal" "$GSERV_DB-shm"
    cp -f "$BACKUP_DIR/gservices.db" "$GSERV_DB"
    chown "$GSF_UID:$GSF_UID" "$GSERV_DB" 2>/dev/null || true
    chmod 660 "$GSERV_DB" 2>/dev/null || true
    chcon u:object_r:privapp_data_file:s0:c512,c768 "$GSERV_DB" 2>/dev/null || true
    cp -f "$BACKUP_DIR/checkin_id_token" "$TOKEN_FILE"
    chown "$GMS_UID:$GMS_UID" "$TOKEN_FILE" 2>/dev/null || true
    chmod 660 "$TOKEN_FILE" 2>/dev/null || true
    chcon u:object_r:privapp_data_file:s0:c512,c768 "$TOKEN_FILE" 2>/dev/null || true
    if [ -s "$BACKUP_DIR/persistent_state_data_store.pb" ]; then
      mkdir -p /data/user/0/com.google.android.gms/files/checkin/shared
      cp -f "$BACKUP_DIR/persistent_state_data_store.pb" "$PSTATE_FILE"
      chown "$GMS_UID:$GMS_UID" "$PSTATE_FILE" 2>/dev/null || true
      chmod 600 "$PSTATE_FILE" 2>/dev/null || true
      chcon u:object_r:privapp_data_file:s0:c512,c768 "$PSTATE_FILE" 2>/dev/null || true
    fi
  fi

  echo "=== TRIGGER CHECKIN (clear backoff + SECRET_CODE 2432546) ==="
  rm -f /data/user/0/com.google.android.gms/shared_prefs/com.google.android.gms.checkin.internal.*backoff*.xml
  /system/bin/am broadcast -a android.provider.Telephony.SECRET_CODE -d android_secret_code://2432546 -n com.google.android.gms/.checkin.CheckinServiceSecretCodeReceiver >/dev/null 2>&1 || true

  for _i in $(seq 1 15); do
    ANDROID_ID=$(read_android_id)
    if [ -n "$ANDROID_ID" ] && [ "$ANDROID_ID" != "0" ]; then
      break
    fi
    sleep 1
  done
  ANDROID_ID=${ANDROID_ID:-0}
  echo "CHECKIN_ANDROID_ID_AFTER=$ANDROID_ID"
fi

# The uncertified-device registration grace is a Google-issued ~25h window.
# When it is expired/denied/near expiry, rotate the local check-in identity
# (only GMS checkin files + Play Store ID cache; no app data or account data)
# so the next check-in receives a fresh ~25h window. FORCE_ROTATE=1 forces it.
UNCERTIFIED_STATUS=""
UNCERTIFIED_EXPIRY_MS=""
read_gsf_state
UNCERTIFIED_STATUS=${UNCERTIFIED_STATUS:-unknown}
NOW_MS=$(now_ms_str)
ROTATE_NEEDED=0
ROTATE_REASON=""
if [ -z "$ANDROID_ID" ] || [ "$ANDROID_ID" = "0" ]; then
  ROTATE_NEEDED=1
  ROTATE_REASON="missing-id"
fi
if [ "$UNCERTIFIED_STATUS" != "1" ]; then
  ROTATE_NEEDED=1
  ROTATE_REASON="${ROTATE_REASON:+$ROTATE_REASON,}status=${UNCERTIFIED_STATUS}"
fi
case "$UNCERTIFIED_EXPIRY_MS" in
  ""|*[!0-9]*)
    ROTATE_NEEDED=1
    ROTATE_REASON="${ROTATE_REASON:+$ROTATE_REASON,}no-expiry"
    ;;
  *)
    if [ "$NOW_MS" != "0000" ] && ! ms_ge "$UNCERTIFIED_EXPIRY_MS" "$NOW_MS" "$ROTATE_MARGIN_MS"; then
      ROTATE_NEEDED=1
      ROTATE_REASON="${ROTATE_REASON:+$ROTATE_REASON,}expiring-soon"
    fi
    ;;
esac
if [ "${FORCE_ROTATE:-0}" = "1" ]; then
  ROTATE_NEEDED=1
  ROTATE_REASON="forced"
fi
do_rotate() {
  echo "=== GSF GRACE REFRESH (reason=$ROTATE_REASON) ==="
  ROTATE_OK=0
  if GSF_OLD_ID="$ANDROID_ID" /system/bin/sh /data/local/tmp/gsf_rotate.sh; then
    ROTATE_OK=1
    echo "GSF_GRACE_REFRESHED"
  else
    ROTATE_FAILED=1
    echo "GSF_GRACE_REFRESH_FAILED"
  fi
  ANDROID_ID=$(read_android_id)
  ANDROID_ID=${ANDROID_ID:-0}
  UNCERTIFIED_STATUS=""
  UNCERTIFIED_EXPIRY_MS=""
  read_gsf_state
  UNCERTIFIED_STATUS=${UNCERTIFIED_STATUS:-unknown}
  if [ "$ROTATE_OK" -eq 1 ] && ! grace_valid; then
    _gtry=0
    while [ "$_gtry" -lt 10 ] && ! grace_valid; do
      sleep 1
      read_gsf_state
      UNCERTIFIED_STATUS=${UNCERTIFIED_STATUS:-unknown}
      _gtry=$((_gtry + 1))
    done
  fi
  if [ "$ROTATE_OK" -eq 1 ] && ! grace_valid; then
    echo "GSF_GRACE_VERIFY_FAILED status=$UNCERTIFIED_STATUS expiry_ms=${UNCERTIFIED_EXPIRY_MS:-0}"
    ROTATE_FAILED=1
  fi
}

echo "GRACE_DECISION status=$UNCERTIFIED_STATUS expiry_ms=${UNCERTIFIED_EXPIRY_MS:-0} now_ms=$NOW_MS rotate_needed=$ROTATE_NEEDED reason=${ROTATE_REASON:-none}"
if [ "$ROTATE_NEEDED" -eq 1 ]; then
  do_rotate
fi

# Stage one backup file with strict temp -> chmod 600 -> cmp verification.
# The old backup at $_dst is untouched until every active source staged cleanly.
backup_stage_file() {
  _src="$1"; _dst="$2"; _tmp="${_dst}.tmp.$$"
  rm -f "$_tmp" 2>/dev/null || true
  if cp -f "$_src" "$_tmp" 2>/dev/null \
     && chmod 600 "$_tmp" 2>/dev/null \
     && cmp -s "$_src" "$_tmp" 2>/dev/null; then
    return 0
  fi
  rm -f "$_tmp" 2>/dev/null || true
  return 1
}

# M10: Transactional checkin backup update. Only non-empty sources are staged,
# every copy/chmod/cmp/mv return code is checked, and any failure restores all
# previous backups (old files preserved, no partial publish).
backup_update() {
  _stage_fail=0
  mkdir -p "$BACKUP_DIR" 2>/dev/null || return 1
  chmod 711 "$BACKUP_DIR" 2>/dev/null || return 1
  backup_stage_file "$GSERV_DB" "$BACKUP_DIR/gservices.db" || _stage_fail=1
  if [ -s "$TOKEN_FILE" ]; then
    backup_stage_file "$TOKEN_FILE" "$BACKUP_DIR/checkin_id_token" || _stage_fail=1
  fi
  if [ -s "$PSTATE_FILE" ]; then
    backup_stage_file "$PSTATE_FILE" "$BACKUP_DIR/persistent_state_data_store.pb" || _stage_fail=1
  fi
  _staged=""
  for _n in gservices.db checkin_id_token persistent_state_data_store.pb; do
    [ -f "$BACKUP_DIR/$_n.tmp.$$" ] && _staged="$_staged $_n"
  done
  if [ "$_stage_fail" -ne 0 ] || [ -z "$_staged" ]; then
    for _n in gservices.db checkin_id_token persistent_state_data_store.pb; do
      rm -f "$BACKUP_DIR/$_n.tmp.$$" 2>/dev/null || true
    done
    return 1
  fi
  for _n in $_staged; do
    if [ -f "$BACKUP_DIR/$_n" ]; then
      if ! mv -f "$BACKUP_DIR/$_n" "$BACKUP_DIR/$_n.old.$$" 2>/dev/null; then
        for _r in $_staged; do
          if [ -f "$BACKUP_DIR/$_r.old.$$" ]; then
            mv -f "$BACKUP_DIR/$_r.old.$$" "$BACKUP_DIR/$_r" 2>/dev/null || true
          fi
          rm -f "$BACKUP_DIR/$_r.tmp.$$" 2>/dev/null || true
        done
        return 1
      fi
    fi
  done
  _committed=""
  for _n in $_staged; do
    if mv -f "$BACKUP_DIR/$_n.tmp.$$" "$BACKUP_DIR/$_n" 2>/dev/null; then
      _committed="$_committed $_n"
    else
      for _r in $_staged; do
        case " $_committed " in
          *" $_r "*) rm -f "$BACKUP_DIR/$_r" 2>/dev/null || true ;;
        esac
        if [ -f "$BACKUP_DIR/$_r.old.$$" ]; then
          mv -f "$BACKUP_DIR/$_r.old.$$" "$BACKUP_DIR/$_r" 2>/dev/null || true
        fi
        rm -f "$BACKUP_DIR/$_r.tmp.$$" 2>/dev/null || true
      done
      return 1
    fi
  done
  for _n in $_staged; do
    rm -f "$BACKUP_DIR/$_n.old.$$" 2>/dev/null || true
  done
  return 0
}

if [ -n "$ANDROID_ID" ] && [ "$ANDROID_ID" != "0" ]; then
  if [ -s "$GSERV_DB" ]; then
    if backup_update; then
      echo "CHECKIN_BACKUP_UPDATED"
    else
      BACKUP_UPDATE_FAILED=1
      echo "CHECKIN_BACKUP_UPDATE_FAILED"
    fi
  else
    BACKUP_UPDATE_FAILED=1
    echo "CHECKIN_BACKUP_UPDATE_FAILED reason=missing-gservices.db"
  fi
fi

if [ "$NEED_VENDING_RESTART" -eq 1 ] && [ "$ANDROID_ID" != "0" ] && [ -n "$ANDROID_ID" ]; then
  /system/bin/am force-stop com.android.vending >/dev/null 2>&1 || true
fi

# Re-check HAware after Checkin/backup in case waking GMS triggered a background restriction
INSP_AFTER=$(/system/bin/app_process /system/bin HonorNetworkControl inspect-uids $UIDS 2>/dev/null || true)
RECHECK_BAD=0
printf "%s\n" "$INSP_AFTER" | grep -q "uid=$GMS_UID restricted=true" && RECHECK_BAD=1
printf "%s\n" "$INSP_AFTER" | grep -q "uid=$PLAY_UID restricted=true" && RECHECK_BAD=1
if [ "$RECHECK_BAD" -eq 1 ]; then
  echo "=== RE-UNBLOCK AFTER CHECKIN ==="
  for _try in 1 2 3; do
    run_unblock_pass
    INSP_AFTER=$(/system/bin/app_process /system/bin HonorNetworkControl inspect-uids $UIDS 2>/dev/null || true)
    RECHECK_BAD=0
    printf "%s\n" "$INSP_AFTER" | grep -q "uid=$GMS_UID restricted=true" && RECHECK_BAD=1
    printf "%s\n" "$INSP_AFTER" | grep -q "uid=$PLAY_UID restricted=true" && RECHECK_BAD=1
    [ "$RECHECK_BAD" -eq 0 ] && break
    echo "RETRY_REUNBLOCK attempt=$_try"
    sleep 1
  done
fi

read_gsf_state
UNCERTIFIED_STATUS=${UNCERTIFIED_STATUS:-unknown}
UNCERTIFIED_EXPIRY_MS=${UNCERTIFIED_EXPIRY_MS:-0}

# Fallback: decision-time and final GSF state reads can disagree (GSF may
# rewrite gservices.db in between). If the final verdict would fail on grace
# alone and no rotation was attempted yet, rotate once instead of failing.
if [ "$ROTATE_NEEDED" -eq 0 ] && ! grace_valid; then
  echo "GRACE_FALLBACK_ROTATE status=$UNCERTIFIED_STATUS expiry_ms=$UNCERTIFIED_EXPIRY_MS"
  ROTATE_NEEDED=1
  ROTATE_REASON="fallback-final-verify"
  do_rotate
  read_gsf_state
  UNCERTIFIED_STATUS=${UNCERTIFIED_STATUS:-unknown}
  UNCERTIFIED_EXPIRY_MS=${UNCERTIFIED_EXPIRY_MS:-0}
fi

if {
  printf "GMS_RESTRICTED=%s\n" "$GMS_RES"
  printf "PLAY_RESTRICTED=%s\n" "$PLAY_RES"
  printf "ANDROID_ID=%s\n" "$ANDROID_ID"
  printf "UNCERTIFIED_STATUS=%s\n" "$UNCERTIFIED_STATUS"
  printf "UNCERTIFIED_EXPIRY_MS=%s\n" "$UNCERTIFIED_EXPIRY_MS"
  printf "UPDATED=%s\n" "$(date +%s 2>/dev/null || echo 0)"
} > "$NET_STATE.tmp" 2>/dev/null; then
  chmod 644 "$NET_STATE.tmp" 2>/dev/null || true
  mv -f "$NET_STATE.tmp" "$NET_STATE" 2>/dev/null || rm -f "$NET_STATE.tmp" 2>/dev/null || true
else
  rm -f "$NET_STATE.tmp" 2>/dev/null || true
fi

{
  printf "[%s] UNBLOCK policy_rc=%s gms_res=%s play_res=%s android_id=%s uncert=%s expiry_ms=%s rotate_failed=%s backup_failed=%s\n" "$(date '+%Y-%m-%d %H:%M:%S')" "$POLICY_RC" "$GMS_RES" "$PLAY_RES" "$ANDROID_ID" "$UNCERTIFIED_STATUS" "$UNCERTIFIED_EXPIRY_MS" "$ROTATE_FAILED" "$BACKUP_UPDATE_FAILED"
} >> "$HIST" 2>/dev/null || true
if [ -f "$HIST" ] && [ "$(wc -l < "$HIST" 2>/dev/null || echo 0)" -gt 350 ]; then
  tail -n 250 "$HIST" > "$HIST.tmp" 2>/dev/null && mv -f "$HIST.tmp" "$HIST" 2>/dev/null || true
fi
chmod 644 "$HIST" 2>/dev/null || true

if [ "$POLICY_RC" -eq 0 ] && [ "$GMS_RES" = "false" ] && [ "$PLAY_RES" = "false" ] && [ -n "$ANDROID_ID" ] && [ "$ANDROID_ID" != "0" ] && [ "$ROTATE_FAILED" -eq 0 ] && [ "$BACKUP_UPDATE_FAILED" -eq 0 ] && grace_valid; then
  if [ -f /data/local/tmp/rod_needs_review.flag ]; then
    rm -f /data/local/tmp/rod_needs_review.flag
    /data/local/tmp/suid 2000 2000 /system/bin/cmd notification post -S bigtext -t "Google 服务已恢复" "rod_gms_done" "GMS 挂载、Play 商店及网络放行已完成，可直接打开使用。" >/dev/null 2>&1 || true
  fi
  echo "UNBLOCK_VERIFIED_OK android_id=$ANDROID_ID uncertified_status=$UNCERTIFIED_STATUS expiry_ms=$UNCERTIFIED_EXPIRY_MS grace_valid=1"
  exit 0
fi

echo "UNBLOCK_VERIFY_FAILED policy_rc=$POLICY_RC gms_restricted=$GMS_RES play_restricted=$PLAY_RES android_id=$ANDROID_ID uncertified_status=$UNCERTIFIED_STATUS expiry_ms=$UNCERTIFIED_EXPIRY_MS rotate_failed=$ROTATE_FAILED backup_failed=$BACKUP_UPDATE_FAILED grace_valid=0"
exit 1
