# Agent Instructions (`honor-pad-9pro-gms`)

This document specifies exact preconditions, invariants, file contracts, and verification commands for AI coding/device agents reproducing or maintaining native GMS on **HONOR Pad 9 Pro（柔光版） (`ROD-W19`)**.

## 1. Applicability Gate (Check Before Acting)

Verify target device identity before running GhostLock or applying MagicOS HAware transactions:

- Device model: `getprop ro.product.model` == `ROD-W19`
- Android SDK: `getprop ro.build.version.sdk` == `34`
- Kernel string: `uname -r` == `5.10.66-android12-9-ge639f4185278` (exact match required for `GhostLock-ROD-W09` `mtk-SDY-AN00_8.0.0.220` offsets)

Abort if `uname -r` differs; GhostLock uses hardcoded kernel offsets and `CONFIG_PANIC_ON_OOPS=y` will crash mismatches.

## 2. Hard Invariants (Do Not Violate)

1. **NEVER `kill -9` `gl_sdy` or run `setenforce 1` while `gms_sys` is bind-mounted**: Leave the GhostLock exploit process alive and SELinux `Permissive` while `/data/local/tmp/gms_sys` (`shell_data_file`) is mounted over `/system/{priv-app,etc/permissions}`. Killing `gl_sdy` can tear down UAF kernel state, and enabling `Enforcing` over `shell_data_file` `/system/priv-app` breaks system services and triggers a reboot. Harden by filtering non-loopback ingress to TCP `:34567` (`iptables -I INPUT ! -i lo -p tcp --dport 34567 -j DROP`).
2. **NEVER run GhostLock twice in one boot**: Always verify both `/system/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk` and `pm list packages -s` (and `:34567` availability) before spawning `gl_sdy`. `post_rescan.sh` and `RootBridge` detach `gl_sdy` into PID 1 root cgroups so it survives `pkill -9 system_server`; if `SELinux` is already `Permissive` while `:34567` is closed, refuse re-exploitation and reboot first.
3. **NEVER rely on `rish` exit status**: `ShizukuShellLoader` swallows remote shell exit codes and always returns `0`. Always wrap predicates with explicit stdout markers (`&& echo __RTEST_OK__ || echo __RTEST_FAIL__`) and retry on transient empty output from rapid consecutive calls.
4. **ALWAYS extract `BOOTCLASSPATH` / `DEX2OATBOOTCLASSPATH` from `zygote64` or `system_server` (with static fallback)**: On MagicOS 8, `/proc/1/environ` and `/init.environ.rc` lack `BOOTCLASSPATH`; `app_process` silently fails without it.
5. **NEVER use debug-signed or `apktool`-rebuilt `com.android.vending`**: Use only an unmodified Google-signed Play Store APK (e.g., original `e3ca78d8` signature). Modified signatures cause `UnregisteredOnApiConsole` / `BadAuthentication` during OAuth token exchange.
6. **ALWAYS switch SELinux domain to `u:r:shell:s0` before `app_process` Binder calls**: `gl_sdy` executes in `u:r:kernel:s0`, which `servicemanager` denies on MagicOS 8. Write `u:r:shell:s0` to `/proc/self/attr/current`, then run `suid 1000 1000` for `netpolicy:1002` and `uid=0` for `network_management:1111`.
7. **ALWAYS place `PrebuiltGmsCore` `26.44.32+` directly in `gms_sys/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk`**: A `/data/app` update layered over an older `23.x` base is pruned by `PackageManagerService` on reboot before `/system/priv-app` is re-mounted.
8. **ALWAYS keep `com.android.vending`, `com.google.android.gms`, and `com.dytchem.rodgms` in `deviceidle whitelist`**: Prevents Android 14 `ForegroundServiceStartNotAllowedException` / `SecurityException` and background hibernation mid-recovery.
9. **ALWAYS detach both `post_rescan.sh` and `gl_sdy` into PID 1 cgroups before `pkill -9 system_server`**: Write `$$` and `$(pidof gl_sdy)` to `/sys/fs/cgroup/cgroup.procs` and available `/dev/*/cgroup.procs` controllers using `setsid`. Otherwise `pkill -9 system_server` terminates child processes inside Shizuku/app cgroups mid-script.
10. **ALWAYS restore `persist.log.tag` to `S`** after temporary debugging (`setprop persist.log.tag D`).

## 3. Component Mapping

| Artifact | Deployed Path on Tablet | Role |
| --- | --- | --- |
| `GhostLock` (`zoufish/GhostLock-ROD-W09`) | `/data/local/tmp/gl_sdy` & `~/gms/gl_sdy` | Temporary `uid=0` TCP shell on `:34567` |
| `tools/suid.c` -> `suid` | `/data/local/tmp/suid` & `~/gms/suid` | Drops `uid=0` to `1000` (`system`) or `2000` (`shell`) |
| `tools/HonorNetworkControl.java` -> `network-control.dex` | `/data/local/tmp/network-control.dex` & `~/gms/network-control.dex` | Batched Binder CLI (`unblock-policy`, `unblock-packets`, `check-android-id`, `inspect`, `probe`) |
| `app/` -> `dist/RODGmsHelper.apk` | Installed (`com.dytchem.rodgms`) | Standalone dual-channel Android manager (`:34567` direct root + Shizuku cold-boot fallback), bundles `suid`/`dex`/scripts |
| `scripts/device/unblock_gms.sh` | `/data/local/tmp/unblock_gms.sh` | Dynamically resolves GMS/Play UIDs from `/data/system/packages.list` and unblocks HAware |
| `scripts/device/grant_perms_shell.sh` | `/data/local/tmp/grant_perms_shell.sh` | Grants missing runtime permissions + adds both packages to `deviceidle whitelist` |
| `scripts/device/post_rescan.sh` | `/data/local/tmp/post_rescan.sh` | Cgroup-escaped rescan, offline `vending_update` split restore, unblock, perms, `:34567` firewall, auto-relaunch APK |
| `scripts/device/gsf_rotate.sh` | `/data/local/tmp/gsf_rotate.sh` | Called by `unblock_gms.sh` when `uncertified_status`/expiry needs renewal: rotates only GMS/GSF checkin identity, clears Play's cached GSF ID + compliance caches, triggers `CHECKIN_NOW`, refreshes `/data/local/tmp/gms_sys/checkin_backup`; never clears app/account data |
| `scripts/termux/*` | `~/gms/` (optional fallback) | Termux CLI fallback if standalone APK is not used (avoid running `Termux:Boot` concurrently with APK) |

## 4. Verification Matrix

Run all checks after recovery:

1. **System mount & package versions**:
   - `pm list packages -s | grep -E 'com\.google\.android\.(gms|gsf)|com\.android\.vending'` returns all packages.
   - `dumpsys package com.android.vending` shows `INSTALL_PACKAGES: granted=true`, `MANAGE_USERS: granted=true`, `FOREGROUND_SERVICE_SYSTEM_EXEMPTED: granted=true`, and a Google signature (`e3ca78d8` or `98deb0ca`, not debug).
2. **Power whitelist**:
   - `dumpsys deviceidle whitelist | grep -E 'vending|gms'` lists both packages (`user,com.android.vending,...` and `user,com.google.android.gms,...`).
3. **HAware unblock**:
   - As `u:r:shell:s0` + `suid 1000 1000`, `HonorNetworkControl inspect <gms_uid>` prints `restricted=false` and `probe <gms_uid>` prints non-zero `ActiveNetworkForUid`.
4. **Hardening state**:
   - External access to `:34567` blocked (`iptables -S INPUT | grep 34567`), while `gl_sdy` stays alive and `SELinux` remains `Permissive`.
5. **Auth & Checkin health**:
   - Without PII exposure: `gservices.db` `main` table contains a non-empty `android_id`, `uncertified_status` and `uncertified_status_expiration_time_ms` row; `uncertified_status=1` with expiry in the future is the temporary grace window.
   - `gsf_rotate.sh` (auto when status != 1 or remaining < 6h, or via `FORCE_ROTATE=1`) produces a new GSF ID and `GSF_ROTATE_OK` while leaving accounts/app data intact.
   - Launching Play Store reaches `AssetBrowserActivity` and installs an app cleanly without `UnregisteredOnApiConsole`, `BadAuthentication`, or `HAware Block`.
