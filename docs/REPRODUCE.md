# Step-by-Step Reproduction Guide (`ROD-W19`)

This guide walks through setting up native GMS and Google Play Store from scratch on a **HONOR Pad 9 Pro（柔光版） (`ROD-W19`)** running MagicOS 8 (Android 14 SDK 34) with kernel `5.10.66-android12-9-ge639f4185278`.

---

## 0. Prerequisites

### On your Linux / WSL build host
- `aarch64-linux-gnu-gcc` (cross-compiler for static ARM64 binary `suid`)
- Java 17 (`openjdk-17-jdk-headless`) + `smali.jar` (to assemble `network-control.dex`)
- Android SDK 34 (`platforms;android-34` + `build-tools;34.0.0`) to compile & sign `RODGmsHelper.apk`
- `adb` (for initial setup)
- [`zoufish/GhostLock-ROD-W09`](https://github.com/zoufish/GhostLock-ROD-W09) (`exploit_static` built with `PROJECT=mtk-SDY-AN00_8.0.0.220` or downloaded from upstream Releases)

### On the tablet
- Install **Shizuku** (start via Wireless Debugging)
- Install **`RODGmsHelper.apk`** (`ROD GMS 助手`, built from `app/`)
- *(Optional CLI fallback)* **Termux**, **Termux:Widget**, and **Termux:Boot** (do **not** enable `boot-gms-restore` if using `ROD GMS 助手`)
- Prepare Google APKs (do **not** use re-signed or debug-patched APKs):
  1. **Official Google-signed `Phonesky.apk`** (e.g., `37.6.24-21` signed with `e3ca78d8`, or latest matching official Google signature)
  2. **Official Google-signed `PrebuiltGmsCore.apk`** (`26.44.32 (190400-1015688330)` universal `nodpi` ARM64 APK from APKMirror)
  3. **Matching GSF & Login**: `GoogleServicesFramework` (`com.google.android.gsf` v12) and `GoogleLoginService` (`com.google.android.gsf.login` v7.1.2)
  4. **`privapp-permissions-google.xml`** granting `com.android.vending`, `com.google.android.gms`, and `com.google.android.gsf` privileged permissions

> [!NOTE]
> Verify APK signatures locally (`apksigner verify --print-certs`) before pushing. `PrebuiltGmsCore` `26.44.32` stores uncompressed `.so` files in the APK (`extractNativeLibs="false"`), so dropping it directly as `/data/local/tmp/gms_sys/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk` works without a separate `lib/` folder.

---

## 1. Build Device Helpers & Manager APK

Clone this repository and build `suid`, `network-control.dex`, and `RODGmsHelper.apk`:

```bash
./tools/build.sh
./app/build.sh
# Outputs: dist/suid, dist/network-control.dex, dist/RODGmsHelper.apk
```

---

## 2. Stage `/data/local/tmp` & Systemless Mirror on Tablet

Push built helpers and GhostLock binary to `/data/local/tmp`:

```bash
adb push dist/suid dist/network-control.dex /data/local/tmp/
adb push /path/to/GhostLock-ROD-W09/exploit_static /data/local/tmp/gl_sdy
adb push scripts/device/*.sh /data/local/tmp/
adb shell chmod 755 /data/local/tmp/suid /data/local/tmp/gl_sdy /data/local/tmp/*.sh
```

Create `/data/local/tmp/gms_sys` mirroring `/system/priv-app` and `/system/etc/permissions` so bind-mounting preserves all stock Honor system components alongside Google packages:

```bash
adb shell '
  mkdir -p /data/local/tmp/gms_sys/priv-app /data/local/tmp/gms_sys/permissions
  cp -a /system/priv-app/* /data/local/tmp/gms_sys/priv-app/
  cp -a /system/etc/permissions/* /data/local/tmp/gms_sys/permissions/
  mkdir -p /data/local/tmp/gms_sys/priv-app/Phonesky \
           /data/local/tmp/gms_sys/priv-app/PrebuiltGmsCore \
           /data/local/tmp/gms_sys/priv-app/GoogleServicesFramework \
           /data/local/tmp/gms_sys/priv-app/GoogleLoginService
'
```

Push the 4 Google APKs and `privapp-permissions-google.xml` into their corresponding directories under `/data/local/tmp/gms_sys/`:

```bash
adb push Phonesky.apk /data/local/tmp/gms_sys/priv-app/Phonesky/Phonesky.apk
adb push PrebuiltGmsCore.apk /data/local/tmp/gms_sys/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk
adb push GoogleServicesFramework.apk /data/local/tmp/gms_sys/priv-app/GoogleServicesFramework/GoogleServicesFramework.apk
adb push GoogleLoginService.apk /data/local/tmp/gms_sys/priv-app/GoogleLoginService/GoogleLoginService.apk
adb push privapp-permissions-google.xml /data/local/tmp/gms_sys/permissions/privapp-permissions-google.xml
```

Wait until **after** GhostLock mounts `/data/local/tmp/gms_sys` before running `system_server` rescan; fix ownership/permissions via root if needed (`chmod 644` on APKs/XML, `chmod 755` on directories).

---

## 3. Install `RODGmsHelper.apk` (Recommended)

Install the standalone manager app (`dist/RODGmsHelper.apk`), which bundles `suid`, `network-control.dex`, and `scripts/device/*.sh` inside its assets and talks natively to Shizuku:

```bash
adb install -g -r dist/RODGmsHelper.apk
```

*(Optional Termux CLI fallback: if you prefer shell scripts over the APK, copy `dist/{suid,network-control.dex}`, `gl_sdy`, and `scripts/device/*.sh` into `~/gms/`, copy `scripts/termux/shortcut-restore-google.sh` to `~/.shortcuts/恢复Google.sh`, and avoid enabling `boot-gms-restore` alongside the APK.)*

---

## 4. First Activation, Google Sign-In & Caching Play Store Updates

1. Open **Shizuku** -> start via Wireless Debugging.
2. Open **ROD GMS 助手** (`com.dytchem.rodgms`) -> grant Shizuku permission (**Always allow**).
3. Tap **「一键恢复 Google 服务」** and wait ~60–90 seconds:
   - GhostLock gains temporary root on `127.0.0.1:34567`.
   - `gms_sys/{priv-app,permissions}` is bind-mounted over `/system/{priv-app,etc/permissions}`.
   - `post_rescan.sh` moves to PID 1 cgroups, restarts `system_server` **once**, waits for `com.google.android.gms` in `pm list packages -s`, restores any cached `vending_update/` APKs offline, unblocks HAware (`netpolicy:1002` + `network_management:1111`), grants runtime permissions + `deviceidle` whitelist, firewalls `:34567` to loopback, and **automatically relaunches `ROD GMS 助手`** when finished.
4. Open **Google Play Store**, sign into your Google account, and allow Play Store to self-update once (e.g., to `54.7.11-34`).
5. Return to **ROD GMS 助手** and tap **「缓存新版 Play + 授权」** once. This snapshots the updated Play Store split APKs into `/data/local/tmp/gms_sys/vending_update/` (~73 MB) so future reboots restore the latest Play Store offline in ~2 seconds without re-downloading.

---

## 5. After Any Future Reboot

1. Unlock tablet -> start **Shizuku** (Wireless Debugging).
2. Open **ROD GMS 助手** -> tap **「一键恢复 Google 服务」**.
3. After one brief desktop reload (~45–60s), **ROD GMS 助手** automatically pops back up showing **「打开 Google Play 商店」** — already updated, unblocked, and whitelisted.
4. If HAware re-blocks GMS network access later without a reboot, tap **「仅放行网络（不重载）」** (takes ~30s, zero desktop reload).

---

## 6. Troubleshooting

| Symptom | Root Cause | Fix |
| --- | --- | --- |
| Play Store shows `"Google Play 商店正在更新，请稍候…"` (`RecoveryModeActivity`) after a reboot | Play Store had auto-updated in `/data/app` (`54.x`), which was pruned on reboot before `/system/priv-app/Phonesky` (`37.6.24`) was bind-mounted | Run `pm clear com.android.vending` and re-run `grant_perms_shell.sh` (does **not** remove your Google account) |
| Play Store opens `ErrorActivity` / `"You're offline"` | HAware blocked GMS UID after framework boot | Run `unblock_gms.sh` via root shell and verify `Before restricted=true` -> `After restricted=false` |
| Endless Google sign-in verification loop (`confirmidentifier`) | Stale half-authenticated account from a mismatched/debug Play Store signature | Settings -> Users & accounts -> Remove Google account; run `pm clear` on `com.android.vending`, `com.google.android.gsf`, `com.google.android.gms`; re-run `grant_perms_shell.sh`; trigger Checkin; sign in cleanly once |
| Play Store force-closes immediately after first sign-in or launch | Android 14 `ForegroundCoordinatorService` requires `deviceidle` exemption for `FOREGROUND_SERVICE_SYSTEM_EXEMPTED` | Run `dumpsys deviceidle whitelist +com.android.vending +com.google.android.gms` |
| Reboot drops GMS back to `23.x` | Modern GMS (`26.44.32`) only lived in `/data/app` while base `PrebuiltGmsCore` wasn't mounted yet at boot | Place `26.44.32` APK directly in `/data/local/tmp/gms_sys/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk` |
| Tablet reboots immediately when running `root-off.sh` or finishing `post_rescan.sh` | Running `kill -9` on `gl_sdy` tears down UAF kernel state, OR running `setenforce 1` while `gms_sys` (`shell_data_file`) is bind-mounted over `/system/priv-app` breaks system services | Use the updated `post_rescan.sh` / `root-off.sh` in this repo (only `iptables` `:34567` loopback drop; never `kill -9 gl_sdy` and never `setenforce 1` while mounted) |
