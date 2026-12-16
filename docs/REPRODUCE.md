# Step-by-Step Reproduction Guide (`ROD-W19`)

This guide walks through setting up native GMS and Google Play Store from scratch on a **HONOR Pad 9 Pro（柔光版） (`ROD-W19`)** running MagicOS 8 (Android 14 SDK 34) with kernel `5.10.66-android12-9-ge639f4185278`.

2026-12-16 measured installed baseline after self-updates: GMS `26.48.63` (`264863029`) and Google Play `54.8.12-34` (`85481240`). The initial APK versions below (`26.44.32` / `37.6.24`) are the deployment baseline used by the guide.

---

## 0. Prerequisites

### On your Linux / WSL build host
- `aarch64-linux-gnu-gcc` (cross-compiler for static ARM64 binary `suid`)
- Java 17 (`openjdk-17-jdk-headless`) for `javac` + d8 and APK signing
- Android SDK 34 (`platforms;android-34` + `build-tools;34.0.0`) to compile & sign `RODGmsHelper.apk`
- `curl`, `unzip`, `zip` (fetch Shizuku AARs, unpack classes, merge DEX)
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

`app/build.sh` always rebuilds `dist/suid` and `dist/network-control.dex` first. `dist/`, `app/build/` and `app/.deps/` are local build outputs and are not tracked; download the official APK from Releases if you do not build from source.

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

*(Optional Termux CLI fallback: if you prefer shell scripts over the APK, copy `dist/{suid,network-control.dex}`, `gl_sdy`, `scripts/device/*.sh`, and `scripts/termux/{root-on.sh,root-off.sh,auto_restore.sh}` into `~/gms/`, copy `scripts/termux/shortcut-restore-google.sh` to `~/.shortcuts/恢复Google.sh`, and avoid enabling `boot-gms-restore` alongside the APK.)*

---

## 4. First Activation, Google Sign-In & Caching Play Store Updates

1. Open **Shizuku** -> start via Wireless Debugging.
2. Open **ROD GMS 助手** (`com.dytchem.rodgms`) -> grant Shizuku permission (**Always allow**).
3. Wait about 2 seconds for the app to start automatically, or tap **「一键恢复 Google 服务」** immediately, then wait ~45–90 seconds (up to ~2 minutes):
   - GhostLock gains temporary root on `127.0.0.1:34567`.
   - `gms_sys/{priv-app,permissions}` is bind-mounted over `/system/{priv-app,etc/permissions}`.
   - `post_rescan.sh` takes/validates the restore lock, verifies both bind mounts before touching `system_server`, moves to PID 1 cgroups, restarts `system_server` **once**, waits for `com.google.android.gms` in `pm list packages -s`, restores any cached `vending_update/` APKs offline, unblocks HAware (`netpolicy:1002` + `network_management:1111`), grants runtime permissions + `deviceidle` whitelist, verifies the `:34567` firewall, and **automatically relaunches `ROD GMS 助手`** when finished. The helper app is also brought back early to show progress.
4. Open **Google Play Store**, sign into your Google account, and allow Play Store to self-update once (the 2026-12-16 tested update was `54.8.12-34`).
5. Return to **ROD GMS 助手** and tap **「刷新缓存与权限」** once. This snapshots the updated Play Store split APKs into `/data/local/tmp/gms_sys/vending_update/` (total size varies with the Play version) so future reboots restore the cached version offline in a few seconds without re-downloading.

---

## 5. After Any Future Reboot

1. Unlock tablet -> start **Shizuku** (Wireless Debugging).
2. Open **ROD GMS 助手**; after ~2 seconds it starts automatically (or tap **「一键恢复 Google 服务」** immediately).
3. After one brief desktop reload (~45–90s), **ROD GMS 助手** is back in the foreground. When temporary grace is valid, it opens **Google Play Store** automatically after ~2.5 seconds; you can also tap **「打开 Google Play 商店」** yourself.
4. If HAware re-blocks GMS network access later without a reboot, tap **「仅放行网络 · 不重载」** (takes ~30s, zero desktop reload).
5. Temporary uncertified-device grace is refreshed automatically when `uncertified_status != 1`, expiry is missing/expired, or less than 6 hours remain; the **「换新认证宽限」** button forces a refresh immediately.

---

## 6. Troubleshooting

| Symptom | Root Cause | Fix |
| --- | --- | --- |
| Play Store shows `"Google Play 商店正在更新，请稍候…"` (`RecoveryModeActivity`) after a reboot | Play Store had auto-updated in `/data/app` (`54.x`), which was pruned on reboot before `/system/priv-app/Phonesky` (`37.6.24`) was bind-mounted | Run `pm clear com.android.vending` and re-run `grant_perms_shell.sh` (does **not** remove your Google account) |
| Play Store opens `ErrorActivity` / `"You're offline"` | HAware blocked GMS UID after framework boot | Run `unblock_gms.sh` via root shell; success prints `UNBLOCK_VERIFIED_OK`, while failure prints `UNBLOCK_VERIFY_FAILED` with `gms_restricted` / `play_restricted` values |
| Play Store shows the uncertified-device block or the temporary grace expires | Google's temporary uncertified-device grace (about 25 hours) expired or is missing | Open **ROD GMS 助手**; it auto-rotates the GSF check-in identity when grace is invalid or under 6 hours. Tap **「换新认证宽限」** to force it. This is not Play Protect certification and does not fix Play Integrity |
| Endless Google sign-in verification loop (`confirmidentifier`) | Stale half-authenticated account from a mismatched/debug Play Store signature | Settings -> Users & accounts -> Remove Google account; run `pm clear` on `com.android.vending`, `com.google.android.gsf`, `com.google.android.gms`; re-run `grant_perms_shell.sh`; trigger Checkin; sign in cleanly once |
| Play Store force-closes immediately after first sign-in or launch | Android 14 `ForegroundCoordinatorService` requires `deviceidle` exemption for `FOREGROUND_SERVICE_SYSTEM_EXEMPTED` | Run `dumpsys deviceidle whitelist +com.android.vending +com.google.android.gms` |
| Reboot drops GMS back to `23.x` | Modern GMS (`26.44.32`) only lived in `/data/app` while base `PrebuiltGmsCore` wasn't mounted yet at boot | Place `26.44.32` APK directly in `/data/local/tmp/gms_sys/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk` |
| Tablet reboots immediately when running `root-off.sh` or finishing `post_rescan.sh` | Running `kill -9` on `gl_sdy` tears down UAF kernel state, OR running `setenforce 1` while `gms_sys` (`shell_data_file`) is bind-mounted over `/system/priv-app` breaks system services | Use the updated `post_rescan.sh` / `root-off.sh` in this repo (`:34567` loopback filter; `--full` unmounts and verifies before restoring Enforcing; never `kill -9 gl_sdy` and never `setenforce 1` while mounted) |
