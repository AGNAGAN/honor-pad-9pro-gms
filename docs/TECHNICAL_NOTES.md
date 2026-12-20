# Technical Notes (`ROD-W19` / MagicOS 8 / Android 14)

This document summarizes the verified kernel, framework, and vendor-policy behaviors observed on **HONOR Pad 9 Pro（柔光版） (`ROD-W19`)** running MagicOS `8.1.0.230` (Android 14 SDK 34).

Latest measured dependency baseline on 2026-12-16: GMS `26.48.63` (`264863029`) and Google Play `54.8.12-34` (`85481240`). Earlier sections that describe `26.44.32` / `54.7.11-34` document the initial deployment baseline or an earlier verification point.

---

## 1. Bootloader Lock & Systemless Bind-Mount Constraints

- `ROD-W19` has a locked bootloader, meaning `/system` and `/vendor` cannot be flashed permanently.
- Using [`zoufish/GhostLock-ROD-W09`](https://github.com/zoufish/GhostLock-ROD-W09) (`CVE-2026-43499`, `SLIDE_MCAST_SHIFT=15`, `SLIDE_MCAST_OPT=44`), `gl_sdy` achieves `uid=0(root)` in `u:r:kernel:s0` and exposes a TCP shell on port `34567`.
- Copying `/system/priv-app` and `/system/etc/permissions` into `/data/local/tmp/gms_sys/`, adding Google APKs + `privapp-permissions-google.xml`, and bind-mounting over `/system/priv-app` and `/system/etc/permissions` lets `PackageManagerService` register GMS/Play/GSF as genuine privileged system apps upon `pkill -9 system_server`.
- The tested base `PrebuiltGmsCore` `26.44.32` does not require `EXTRACT_NATIVE_LIBS` (`arm64-v8a` `.so` libraries are stored uncompressed inside the APK). Placing an official `PrebuiltGmsCore` directly at `/data/local/tmp/gms_sys/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk` ensures GMS boots at that base version after rescan without relying on `/data/app` updates that could be pruned at early boot; the 2026-12-16 tested installed version was `26.48.63`.

---

## 2. MagicOS 8 HAware Single-UID Network Restriction

Disassembly of `services-magic.jar` (`HwNetworkPolicyManagerService` & `HwNetworkManagementService`) confirmed that MagicOS 8 on `ROD-W19` uses the exact HAware Binder mechanism documented in [`smr518/honor-v8-gms`](https://github.com/smr518/honor-v8-gms):

- **Symptom**: `ConnectivityService: HAware Block uid: <gms_uid>` in `logcat`, causing GMS Checkin and Auth to silently fail while Play Store shows `ErrorActivity` ("You're offline"). `persist.sys.iaware_google_conn` (`AwareIntelligentRecg.mGoogleConnStat`) is merely telemetry and does **not** control the block.
- **Read state (`netpolicy` code `1003` / `0x3eb`)**: `isRestrictedByHaware(int uid, int type)` returns `boolean`.
- **Policy layer (`netpolicy` code `1002` / `0x3ea`)**: `setHawareRule(int cmd, int[] uids, int[] values)` requires `callerUid == 1000` (`system`). Pass `cmd = 1` (`SET_UID_BLACKLIST_RULE`), `values = {1}` (allow).
- **Packet layer (`network_management` code `1111` / `0x457`)**: `pgNetFilterSetRule` with interface token `"android.os.INetworkManagementService"` requires `callerUid == 0` (`root`). Pass `cmd = 1`, `values = {1}` (allow).

### Why `u:r:shell:s0` Is Required for `servicemanager`

On `ROD-W19`, `servicemanager` rejects binder queries from `u:r:kernel:s0` (the context inherited from GhostLock) and `u:r:su:s0`. Switching the current thread's SELinux context:

```sh
echo u:r:shell:s0 > /proc/self/attr/current
```

allows `app_process` + `network-control.dex` to resolve `netpolicy` and `network_management`, and pairing it with the static `suid 1000 1000` wrapper satisfies `HwNetworkPolicyManagerService`'s `Binder.getCallingUid() == 1000` check.

---

## 3. Signature Integrity & OAuth Failure (`UnregisteredOnApiConsole`)

- Community patched Play Store builds signed with a debug certificate (`520f898a`) fail when GMS requests Play OAuth tokens (`UnregisteredOnApiConsole` -> repeated `v3/signin/confirmidentifier` loops).
- Replacing `Phonesky.apk` with an unmodified Google-signed build (`e3ca78d8`) eliminates `UnregisteredOnApiConsole` completely. Play Store subsequently self-updates cleanly over Google networks; the tested update was `54.7.11` signed with Google's rotated key `98deb0ca`, and on 2026-12-16 the installed version was `54.8.12-34`.
- If an account was created during a broken-signature attempt, `accounts_ce.db` ends up without a valid long-lived credential (`Long live credential not available` / `BadAuthentication`). Remove the account from Android Settings, run `pm clear` on `com.android.vending`, `com.google.android.gsf`, and `com.google.android.gms`, verify `gservices.db` obtains a fresh `android_id`, and sign in cleanly once.

---

## 4. Android 14 Foreground Service Exemption (`deviceidle`)

Official `com.android.vending` (`targetSdk >= 34`) invokes `ForegroundCoordinatorService` with `foregroundServiceType="systemExempted"`. On Android 14, this throws a `SecurityException` unless the app holds `SCHEDULE_EXACT_ALARM` or is on the system power-saving allowlist:

```sh
dumpsys deviceidle whitelist +com.android.vending
dumpsys deviceidle whitelist +com.google.android.gms
```

This allowlist persists across reboots in `/data/system/deviceidle.xml`.

---

## 5. Single-Run Recovery Reliability & Panic Avoidance

- **Surviving `pkill -9 system_server`**: Processes spawned under GhostLock/Shizuku inherit `uid_0/pid_*` cgroups, which can be terminated when `system_server` is killed and restarted. Writing `$$` to `/sys/fs/cgroup/cgroup.procs` and available `/dev/*/cgroup.procs` controllers under `setsid` moves `post_rescan.sh` into PID 1's root cgroup (`0::/`), allowing framework restart, `unblock_gms.sh`, permission grants, and hardening to finish in **one** GhostLock invocation.
- **Do not `kill -9 gl_sdy` and do not `setenforce 1` while mounted**:
  - `gl_sdy` exploits a kernel `rtmutex` UAF (`CVE-2026-43499`) and keeps process resources open after hijacking credentials; force-killing `gl_sdy` tears down those file descriptors and can trigger `CONFIG_PANIC_ON_OOPS=y` kernel panic reboots.
  - Because `/data/local/tmp/gms_sys` carries `u:object_r:shell_data_file:s0`, calling `setenforce 1` while it is bind-mounted over `/system/priv-app` and `/system/etc/permissions` triggers SELinux denials across `system_server`/`installd`/`zygote` and reboots the device. Harden instead by blocking non-loopback ingress on TCP `:34567` with `iptables`/`ip6tables`.
- **Logging property**: MagicOS ships with `persist.log.tag=S`, muting most `logcat` tags. If temporarily set to `D` for diagnostics, restore `setprop persist.log.tag S` afterward.

---

## 6. Shizuku `rish` Shell Behavior

Two non-obvious `rish` (`ShizukuShellLoader`) behaviors directly affect automation scripts:

1. **Swallowed Exit Codes**: `rish -c "<cmd>"` exits with status `0` even when `<cmd>` returns non-zero. All health/file/package checks in [`root-on.sh`](../scripts/termux/root-on.sh) emit explicit stdout sentinels (`__RTEST_OK__` / `__RTEST_FAIL__`) via `rtest`.
2. **Rapid Sequential Binder Calls**: Invoking `rish` multiple times back-to-back without delay can intermittently return empty stdout. `rtest` distinguishes genuine `__RTEST_FAIL__` from empty stdout and retries up to 4 times with a short backoff.

---

## 7. `BOOTCLASSPATH` Discovery on MagicOS 8

Unlike older Android setups, PID 1 `/proc/1/environ` and `/init.environ.rc` on `ROD-W19` do **not** define `BOOTCLASSPATH` or `DEX2OATBOOTCLASSPATH` (those are populated for ART/Zygote via APEX runtime initialization). Running `app_process` from a `uid=0` shell without them fails silently. [`unblock_gms.sh`](../scripts/device/unblock_gms.sh) reads both variables from `/proc/$(pidof zygote64)/environ` or `/proc/$(pidof system_server)/environ` as `uid=0`, backed by a verified static fallback.

---

## 8. Post-Reboot Play Store Self-Update Persistence (`vending_update` & `RecoveryModeActivity`)

When an official base `Phonesky.apk` (`37.6.24`) is active, Play Store self-updates over Google networks into split APKs under `/data/app/...` (e.g., `54.8.12-34`, `versionCode=85481240`, measured 2026-12-16). On a subsequent reboot—before the bind-mount is restored—`PackageManagerService` prunes the orphaned `/data/app` update while keeping `/data/data/com.android.vending`. Upon re-mounting `37.6.24`, Play Store sees a version downgrade mismatch and shows `RecoveryModeActivity` (*"Google Play 商店正在更新，请稍候…"*), forcing a slow re-download every reboot (and risking a crash before permissions re-apply).

- **Offline Split & Checkin Backup Restore**: `RODGmsHelper` snapshots updated Play Store splits into `/data/local/tmp/gms_sys/vending_update/` and [`unblock_gms.sh`](../scripts/device/unblock_gms.sh) backs up `gservices.db` + `checkin_id_token` + `persistent_state_data_store.pb` into `/data/local/tmp/gms_sys/checkin_backup/` with `0600` files and a traversable-only `0711` directory. Because `GoogleServicesFramework` has no `/data/app` update, Android prunes `/data/user/0/com.google.android.gsf` on reboot before bind-mount; `unblock_gms.sh` restores the backup (or clears Checkin backoff and fires `SECRET_CODE 2432546` + `am force-stop com.android.vending`) so Play Store never gets stuck on `Unexpected android-id = 0` (`DF-DFERH-01`).
- **Dual-Channel Self-Sufficiency**: After GhostLock opens `127.0.0.1:34567`, `RODGmsHelper` (`RootBridge`) communicates directly with the loopback root listener (protected by `INPUT ! -i lo DROP`) without depending on Shizuku staying alive.
- **Manual Fallback**: If `RecoveryModeActivity` is ever stuck without cached splits, run `pm clear com.android.vending` and re-run `grant_perms_shell.sh` (preserves the Google account in `accounts_ce.db`).

---

## Temporary Uncertified-Device Grace Rotation (`gsf_rotate.sh`)

- `gservices.db` in the GSF provider (`/data/user/0/com.google.android.gsf/databases/gservices.db`) stores `android_id`, `uncertified_status` and `uncertified_status_expiration_time_ms`. A fresh unregistered check-in identity gets `uncertified_status=1` with roughly 25 hours of grace; Google's registered-device exemption is not being granted reliably for this account/device profile, and this is **not** Play Protect certification and does not change Play Integrity.
- `unblock_gms.sh` reads the state through `HonorNetworkControl check-gsf-state`, retrying up to three times so a transient failure does not overwrite the last valid state. If `uncertified_status != 1`, expiry is missing/non-numeric, remaining time is under 6 hours, or `FORCE_ROTATE=1` is passed (`rotate_grace` action from the app), it invokes `gsf_rotate.sh`. Success of the overall unblock now requires `uncertified_status=1` with at least 6 hours remaining and a successful transactional checkin-backup update (`backup_failed=0`).
- `gsf_rotate.sh` snapshots and rotates only the GMS/GSF check-in identity files (GSF `gservices.db`, GMS `Checkin.xml`/`checkin_id_token`/persistent state/backoff prefs, legacy GSF `CheckinService.xml`/`security_token`, platform checkin token, both `gmscompliance` caches and Play Store's `files/gservices_disk_cache`). It never clears Google account databases or the `/data/data/com.android.vending` app/account data; the only Play files it deletes are the two stale cache files `files/gservices_disk_cache` and `cache/gmscompliance.pb`. The `/data/local/tmp/gms_sys` mount is untouched.
- It stops GMS/GSF/Play before snapshotting so the identity backup is consistent, starts GMS via the Play Store launcher activity, re-applies the HAware allow rules, sends `CHECKIN_NOW` + `SECRET_CODE` broadcasts, waits for a new `android_id` in `Checkin.xml`, waits for `gservices.db` and `checkin_id_token` to be committed, stops Play Store twice while clearing the two stale caches, persists the new backup files with `0600` permissions, then returns `GSF_ROTATE_OK`. On check-in timeout or missing identity files it restores the six backed-up GMS/GSF identity files and returns `GSF_ROTATE_FAILED`; derived caches, backoff prefs and the platform token are not rolled back.
- `unblock_gms.sh` refreshes the `checkin_backup` directory transactionally: it stages `gservices.db`, `checkin_id_token` and `persistent_state_data_store.pb` as temp files (`chmod 600` + `cmp -s`), keeps the previous files until all active sources stage cleanly, and restores them on any publish failure.
- `gsf_rotate.sh` persists the rotated identity backup transactionally too: every active source is staged as a temp file (`chmod 600` + `cmp -s`), existing backups are moved aside, staged files are published, and any failure removes partial publishes, restores all old backups and rolls back the identity rotation.
- The unified restore lock `/data/local/tmp/gms_restore.lock` uses a `.guard` directory to serialize acquire/check/stale takeover, stores a token + timestamp (180s lease, 15s heartbeat; timestamp refreshes use temp file + `mv`), and only the current token holder releases it. Lock/guard directories created by root are `chown 2000:2000` + `chmod 700`, with `token`/`ts` mode `644` so both uid=2000 Shizuku and root channels can inspect them; stale guard reclaim (30s) also handles missing/empty token or ts using directory mtime. `RootBridge`, `ShellWorker`, `post_rescan.sh` and Termux `root-on.sh` share this protocol; the async caller hands `LOCK_HELD=1` + `LOCK_TOKEN` to `post_rescan.sh`, `unblock_gms.sh` keeps a caller-owned lease alive without releasing it, and `restore_full` returns the exact `RESCAN_STARTED` marker.
- Observed 2026-12-16 on GMS `26.48.63` / Play Store `54.8.12-34`: clearing both Play caches (`files/gservices_disk_cache` + `cache/gmscompliance.pb`) **after** the new check-in is required for Play Search to stop using the previous GSF ID; otherwise the full-screen block disappears but Search still returns the uncertified error.

---

## Unified Restore Lock, Transactional Backups and Mount Verification (v1.2.8)

- **Token-owned restore lock**: all four channels (`RootBridge`, `ShellWorker`, `post_rescan.sh`, Termux `root-on.sh`) share one protocol on `/data/local/tmp/gms_restore.lock` (plus a `gms_restore.lock.guard` mkdir that serializes acquire/check/stale-takeover). The lock dir carries a random `token` and a `ts` lease (180s stale); the holder heartbeats `ts` every 15s; release only removes the lock when the token still matches. A handed-off lease (`restore_full` -> `post_rescan`, `root-on.sh` -> `post_rescan.sh none`) passes `LOCK_HELD=1` + `LOCK_TOKEN`; `post_rescan.sh` verifies the matching token before touching `system_server`, heartbeats its own lease while running, and releases via an `EXIT` trap. A token-less lock dir (pre-v1.2.8 style) is treated as inactive by status probes and as stale/reclaimable by acquirers.
- **Transactional checkin backups**: `unblock_gms.sh` and `gsf_rotate.sh` stage every backup file (temp -> `chmod 600` -> `cmp`), set the old backups aside, and publish only when all staged files are ready; any failure restores all previous backups, fails the unblock verdict (`backup_failed=1`) or rolls the rotation back. The rotation snapshot `rotation_prev` is staged with a manifest and published atomically; rollback restores only manifest-listed files.
- **Mount verification**: mounted state and bind-mount results are verified against `/proc/self/mountinfo` (`gms_sys` entries) plus explicit `mount --bind` return codes, not `pm list packages -s` (false negatives during the cold-boot PMS lazy scan) and not `mount | grep` (toybox `mount` omits bind source paths on this device). `root-off.sh --full` falls back to lazy unmount (`umount -l`, EBUSY while GMS holds the apk) before restoring SELinux Enforcing.
- **SELinux pre-exploit gate** (Termux `root-on.sh`): `getenforce` is retried 3 times; Permissive-without-port still refuses re-exploitation, and an unknown/empty state is now rejected instead of being assumed Enforcing.
- **Epoch-ms overflow**: the device `/system/bin/sh` arithmetic wraps at 32 bits, so `$(date +%s)*1000` overflowed negative and silently disabled the expiring-soon grace decision. `unblock_gms.sh` now builds epoch_ms by string concatenation and compares with `awk`.

Contributed via upstream PRs #1-#5 (AGNAGAN); integrated and device-tested on ROD-W09 (2026-12-18) on the `fix/auto-rotate-stability` test branch before merging to `main`.
