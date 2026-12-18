package com.dytchem.rodgms;

import android.content.Context;
import android.os.RemoteException;
import org.json.JSONObject;

import java.io.File;
import java.net.SocketTimeoutException;

/**
 * Shizuku UserService executing inside uid=2000 (shell).
 * Used primarily on cold boot before GhostLock (:34567) is active; delegates shared
 * root/payload helpers to {@link RootBridge}.
 */
public class ShellWorker extends IShellWorker.Stub {
    public ShellWorker() {
    }

    public ShellWorker(Context context) {
    }

    @Override
    public void destroy() throws RemoteException {
        System.exit(0);
    }

    private static void deployAssetsFromApk(String apkPath) throws Exception {
        RootBridge.extractAssetsToDir(apkPath, new File(RootBridge.TMP_DIR));
        ensureGhostLockBinary();
    }

    private static void ensureGhostLockBinary() {
        File gl = new File(RootBridge.GL_BIN);
        if (gl.isFile() && gl.length() > 0 && gl.canExecute()) {
            return;
        }
        String[] candidates = new String[]{
                "/sdcard/Download/gl_sdy",
                "/sdcard/Download/exploit_static",
                RootBridge.TMP_DIR + "/exploit_static"
        };
        for (String src : candidates) {
            File f = new File(src);
            if (f.isFile() && f.length() > 0) {
                RootBridge.execShell("cp -f '" + src + "' '" + RootBridge.GL_BIN + ".tmp' && chmod 755 '"
                        + RootBridge.GL_BIN + ".tmp' && mv -f '" + RootBridge.GL_BIN + ".tmp' '" + RootBridge.GL_BIN + "'");
                if (new File(RootBridge.GL_BIN).canExecute()) {
                    return;
                }
            }
        }
    }

    private static Thread startLockHeartbeat(final String token) {
        Thread t = new Thread(() -> {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    Thread.sleep(15000);
                    RootBridge.touchLockShell(token);
                }
            } catch (InterruptedException ignored) {
            }
        }, "rodgms-lock-heartbeat");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static void stopLockHeartbeat(Thread t) {
        if (t == null) return;
        t.interrupt();
        try {
            t.join(1000);
        } catch (InterruptedException ignored) {
        }
    }

    private static void writeState(String state) {
        RootBridge.execShell("printf 'STATE=%s\\nUPDATED=%s\\n' '" + state + "' \"$(date +%s)\" > '"
                + RootBridge.STATE_FILE + "' && chmod 644 '" + RootBridge.STATE_FILE + "'");
    }

    private static boolean isGmsSystemMounted() {
        if (!new File("/system/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk").isFile()) {
            return false;
        }
        String r = RootBridge.execShell("grep -q 'gms_sys' /proc/self/mountinfo && echo MOUNTED").trim();
        return r.contains("MOUNTED");
    }

    private static void startGhostLockIfNeeded() throws Exception {
        if (RootBridge.isPortOpen(RootBridge.GL_PORT)) {
            RootBridge.sendRootCommand(RootBridge.hardenAndEscapeRootCmd(), 10000);
            return;
        }
        String info = RootBridge.execShell(
                "echo \"model=$(getprop ro.product.model)\"\n"
                        + "echo \"sdk=$(getprop ro.build.version.sdk)\"\n"
                        + "echo \"kernel=$(uname -r)\"\n"
                        + "echo \"selinux=$(getenforce 2>/dev/null)\"");
        String model = "", sdk = "", kernel = "", selinux = "";
        for (String line : info.split("\n")) {
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String k = line.substring(0, eq).trim();
            String v = line.substring(eq + 1).trim();
            if ("model".equals(k)) model = v;
            else if ("sdk".equals(k)) sdk = v;
            else if ("kernel".equals(k)) kernel = v;
            else if ("selinux".equals(k)) selinux = v;
        }
        if (!RootBridge.isCompatDevice(model, sdk, kernel)) {
            throw new IllegalStateException("设备或内核不匹配（需 ROD-W19 / SDK 34 / "
                    + RootBridge.EXPECTED_KERNEL + "，当前: " + model + " / SDK " + sdk + " / " + kernel + "）");
        }
        if ("Permissive".equalsIgnoreCase(selinux)) {
            throw new IllegalStateException("临时 root 通道 (:34567) 已断开且 SELinux 已是 Permissive；为防重复提权触发内核重启，请重启平板后再点恢复");
        }
        ensureGhostLockBinary();
        File gl = new File(RootBridge.GL_BIN);
        if (!gl.exists() || gl.length() == 0) {
            throw new IllegalStateException("缺少 " + RootBridge.GL_BIN + "（可将其放入 /data/local/tmp/gl_sdy 或 /sdcard/Download/gl_sdy）");
        }
        RootBridge.execShell("cd '" + RootBridge.TMP_DIR + "' && export KSU_RUNDIR=/data/local/tmp/glrun_sdy && "
                + "export SLIDE_MCAST_SHIFT=15 && export SLIDE_MCAST_OPT=44 && "
                + "setsid '" + RootBridge.GL_BIN + "' </dev/null >'" + RootBridge.TMP_DIR + "/gl.log' 2>&1 &");
        for (int i = 0; i < 50; i++) {
            if (RootBridge.isPortOpen(RootBridge.GL_PORT)) {
                RootBridge.sendRootCommand(RootBridge.hardenAndEscapeRootCmd(), 10000);
                return;
            }
            Thread.sleep(2000);
        }
        throw new IllegalStateException("GhostLock 提权超时，请检查 /data/local/tmp/gl.log");
    }

    @Override
    public String getStatusJson(String apkPath) throws RemoteException {
        JSONObject j = new JSONObject();
        try {
            deployAssetsFromApk(apkPath);
            String batchCmd =
                    "mounted=0; [ -f /system/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk ] && grep -q 'gms_sys' /proc/self/mountinfo && mounted=1\n"
                            + "gms_ver=$(dumpsys package com.google.android.gms 2>/dev/null | awk -F= '/^[ ]*versionName=/{print $2; exit}')\n"
                            + "vend_ver=$(dumpsys package com.android.vending 2>/dev/null | awk -F= '/^[ ]*versionName=/{print $2; exit}')\n"
                            + "vend_vc=$(dumpsys package com.android.vending 2>/dev/null | awk -F= '/^[ ]*versionCode=/{print $2; exit}' | awk '{print $1}' | tr -cd '0-9')\n"
                            + "gms_uid=$(awk '/^com\\.google\\.android\\.gms / {print $2; exit}' /data/system/packages.list 2>/dev/null)\n"
                            + "play_uid=$(awk '/^com\\.android\\.vending / {print $2; exit}' /data/system/packages.list 2>/dev/null)\n"
                            + "[ -z \"$gms_uid\" ] && gms_uid=$(dumpsys package com.google.android.gms 2>/dev/null | awk -F= '/userId=/{print $2; exit}' | awk '{print $1}')\n"
                            + "[ -z \"$play_uid\" ] && play_uid=$(dumpsys package com.android.vending 2>/dev/null | awk -F= '/userId=/{print $2; exit}' | awk '{print $1}')\n"
                            + "gms_uid=${gms_uid:-10223}; play_uid=${play_uid:-10306}\n"
                            + "gms_res=1; play_res=1\n"
                            + "if [ -n \"$gms_uid\" ] && [ -n \"$play_uid\" ] && [ -s /data/local/tmp/network-control.dex ]; then "
                            + "insp=$(CLASSPATH=/data/local/tmp/network-control.dex /system/bin/app_process /system/bin HonorNetworkControl inspect-uids \"$gms_uid\" \"$play_uid\" 2>/dev/null); "
                            + "printf '%s\\n' \"$insp\" | grep -q \"uid=$gms_uid restricted=false\" && gms_res=0; "
                            + "printf '%s\\n' \"$insp\" | grep -q \"uid=$play_uid restricted=false\" && play_res=0; "
                            + "fi\n"
                            + "wl=$(dumpsys deviceidle whitelist 2>/dev/null | grep -E 'com\\.android\\.vending|com\\.google\\.android\\.gms')\n"
                            + "wl_ok=0; echo \"$wl\" | grep -q 'com\\.android\\.vending' && echo \"$wl\" | grep -q 'com\\.google\\.android\\.gms' && wl_ok=1\n"
                            + "echo \"mounted=$mounted\"\n"
                            + "echo \"gmsVersion=$gms_ver\"\n"
                            + "echo \"vendingVersion=$vend_ver\"\n"
                            + "echo \"vendingVersionCode=$vend_vc\"\n"
                            + "echo \"whitelisted=$wl_ok\"\n"
                            + "echo \"gmsRestricted=$gms_res\"\n"
                            + "echo \"playRestricted=$play_res\"\n"
                            + "echo \"selinux=$(getenforce 2>/dev/null)\"\n"
                            + "echo \"kernel=$(uname -r)\"\n"
                            + "echo \"model=$(getprop ro.product.model)\"\n"
                            + "echo \"sdk=$(getprop ro.build.version.sdk)\"";

            String raw = RootBridge.execShell(batchCmd);
            boolean mounted = false;
            String vendVer = "";
            String vendVersionCode = "";
            String model = "", sdk = "", kernel = "";
            for (String line : raw.split("\n")) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                switch (k) {
                    case "mounted":
                        mounted = "1".equals(v);
                        j.put("gmsMounted", mounted);
                        break;
                    case "vendingVersion":
                        vendVer = v;
                        j.put("vendingVersion", v);
                        break;
                    case "vendingVersionCode":
                        vendVersionCode = v;
                        j.put("vendingVersionCode", v);
                        break;
                    case "whitelisted": j.put("whitelisted", "1".equals(v)); break;
                    case "gmsRestricted": j.put("gmsRestricted", "1".equals(v)); break;
                    case "playRestricted": j.put("playRestricted", "1".equals(v)); break;
                    case "model": model = v; j.put("model", v); break;
                    case "sdk": sdk = v; j.put("sdk", v); break;
                    case "kernel": kernel = v; j.put("kernel", v); break;
                    default: j.put(k, v); break;
                }
            }

            String cachedVersionCode = RootBridge.readFileTrim(RootBridge.VENDING_CACHE + "/.version")
                    .replaceAll("[^0-9]", "");
            if (mounted && !vendVersionCode.isEmpty() && !vendVersionCode.equals(cachedVersionCode)) {
                RootBridge.snapshotVendingViaShell(false);
            }

            j.put("channel", "shizuku");
            j.put("vendingCachedVersion", RootBridge.readFileTrim(RootBridge.VENDING_CACHE + "/.version").replaceAll("[^0-9]", ""));
            j.put("vendingCacheCount", String.valueOf(RootBridge.countCacheApks()));
            j.put("glReady", new File(RootBridge.GL_BIN).canExecute());
            j.put("gmsSysReady", new File(RootBridge.GMS_SYS + "/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk").isFile());
            j.put("checkinBackupReady", new File(RootBridge.CHECKIN_BACKUP + "/gservices.db").length() > 0);
            j.put("rootPortOpen", RootBridge.isPortOpen(RootBridge.GL_PORT));
            j.put("restoreState", RootBridge.readKeyVal(RootBridge.STATE_FILE, "STATE"));
            String netUpdated = RootBridge.readKeyVal(RootBridge.NET_STATE_FILE, "UPDATED");
            String netAid = RootBridge.readKeyVal(RootBridge.NET_STATE_FILE, "ANDROID_ID");
            String netUncert = RootBridge.readKeyVal(RootBridge.NET_STATE_FILE, "UNCERTIFIED_STATUS");
            String netExpiry = RootBridge.readKeyVal(RootBridge.NET_STATE_FILE, "UNCERTIFIED_EXPIRY_MS");
            if (!isStateFreshThisBoot(netUpdated)) {
                netAid = "";
                netUncert = "unknown";
                netExpiry = "0";
            }
            j.put("androidId", netAid);
            j.put("uncertifiedStatus", netUncert.isEmpty() ? "unknown" : netUncert);
            j.put("uncertifiedExpiryMs", netExpiry.isEmpty() ? "0" : netExpiry);
            j.put("lockActive", RootBridge.isLockActiveJava());
            j.put("postLogTail", RootBridge.readTail(RootBridge.POST_LOG, 20));
            j.put("compatOk", RootBridge.isCompatDevice(model, sdk, kernel));
        } catch (Exception e) {
            try {
                j.put("channel", "shizuku");
                j.put("error", e.getMessage());
            } catch (Exception ignored) {
            }
        }
        return j.toString();
    }

    private static boolean isStateFreshThisBoot(String updatedEpochStr) {
        if (updatedEpochStr == null || updatedEpochStr.isEmpty()) return false;
        try {
            long updated = Long.parseLong(updatedEpochStr);
            String up = RootBridge.readFileTrim("/proc/uptime");
            if (up.isEmpty()) return false;
            double upSec = Double.parseDouble(up.split("\\s+")[0]);
            long bootEpoch = (System.currentTimeMillis() / 1000L) - (long) upSec;
            return updated >= (bootEpoch - 5L);
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public String runAction(String action, String apkPath) throws RemoteException {
        RootBridge.appendHistoryDirect("[SHIZUKU_ACTION]", action);
        try {
            if ("snapshot_vending".equals(action)) {
                deployAssetsFromApk(apkPath);
                return RootBridge.snapshotVendingViaShell(false);
            }
            if ("grant_perms".equals(action)) {
                deployAssetsFromApk(apkPath);
                String snap = RootBridge.snapshotVendingViaShell(false);
                // M5: Account snapshot via root channel if available (uid 2000 can't read 0700 dirs).
                String acctSnap = "";
                if (RootBridge.isPortOpen(RootBridge.GL_PORT)) {
                    acctSnap = RootBridge.snapshotAccountViaShell(true);
                } else {
                    acctSnap = "ACCOUNT_SNAPSHOT_SKIPPED_NO_ROOT_PORT";
                }
                String g = RootBridge.execShell("sh '" + RootBridge.TMP_DIR + "/grant_perms_shell.sh'");
                return "SNAPSHOT: " + snap + "\nACCOUNT_SNAPSHOT: " + acctSnap + "\n" + g;
            }
            if ("unblock_only".equals(action) || "rotate_grace".equals(action)) {
                String token = RootBridge.newLockToken();
                if (!RootBridge.acquireLockShell(token)) {
                    return "BUSY: 已有恢复任务正在运行，请稍候";
                }
                boolean keepLock = false;
                Thread hb = null;
                try {
                    hb = startLockHeartbeat(token);
                    deployAssetsFromApk(apkPath);
                    writeState("UNBLOCKING");
                    startGhostLockIfNeeded();
                    StringBuilder log = new StringBuilder();
                    String force = "rotate_grace".equals(action) ? "FORCE_ROTATE=1 " : "";
                    String unblockOut;
                    try {
                        unblockOut = RootBridge.sendRootCommand(
                                "LOCK_TOKEN='" + token + "' " + force
                                        + "sh '" + RootBridge.TMP_DIR + "/unblock_gms.sh'",
                                120000);
                    } catch (java.io.IOException ioe) {
                        log.append("ERR: root command failed: ").append(ioe.getMessage());
                        unblockOut = log.toString();
                    } catch (SocketTimeoutException timeout) {
                        // Let the lock lease expire naturally instead of allowing a
                        // concurrent second rotation while the remote script may still run.
                        keepLock = true;
                        throw timeout;
                    }
                    log.append(unblockOut);
                    log.append(RootBridge.execShell("sh '" + RootBridge.TMP_DIR + "/grant_perms_shell.sh'"));
                    log.append(RootBridge.sendRootCommand(RootBridge.hardenAndEscapeRootCmd(), 10000));
                    if (!unblockOut.contains("UNBLOCK_VERIFIED_OK")) {
                        writeState("FAILED");
                        return "ERR: 放行或 Checkin 未通过，请检查日志\n" + log;
                    }
                    writeState("DONE");
                    String acctSnap = RootBridge.snapshotAccountViaShell(true);
                    return "UNBLOCK_OK\n" + log + "\nACCOUNT_SNAPSHOT: " + acctSnap;
                } finally {
                    stopLockHeartbeat(hb);
                    if (!keepLock) {
                        RootBridge.cleanupLockSilently(false, token);
                    }
                }
            }
            if ("restore_full".equals(action)) {
                if (isGmsSystemMounted()) {
                    return "ALREADY_MOUNTED";
                }
                String token = RootBridge.newLockToken();
                if (!RootBridge.acquireLockShell(token)) {
                    return "BUSY: 已有恢复任务正在运行，请稍候";
                }
                boolean leaveLock = false;
                Thread hb = null;
                try {
                    hb = startLockHeartbeat(token);
                    deployAssetsFromApk(apkPath);
                    writeState("EXPLOIT");
                    if (!new File(RootBridge.GMS_SYS + "/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk").isFile()) {
                        writeState("FAILED");
                        return "ERR: 缺少 /data/local/tmp/gms_sys，请先按仓库说明完成初次部署";
                    }
                    startGhostLockIfNeeded();
                    writeState("MOUNTING");
                    String m = RootBridge.sendRootCommand(
                            "mount --bind '" + RootBridge.GMS_SYS + "/priv-app' /system/priv-app 2>/dev/null; rc1=$?; "
                                    + "mount --bind '" + RootBridge.GMS_SYS + "/permissions' /system/etc/permissions 2>/dev/null; rc2=$?; "
                                    + "if [ $rc1 -ne 0 ] || [ $rc2 -ne 0 ]; then echo MOUNT_FAILED rc1=$rc1 rc2=$rc2; exit 0; fi; "
                                    + "[ -f /system/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk ] "
                                    + "&& [ -f /system/etc/permissions/privapp-permissions-google.xml ] "
                                    + "&& grep -q 'gms_sys' /proc/self/mountinfo && echo MOUNT_OK || echo MOUNT_FAILED", 15000);
                    if (!m.contains("MOUNT_OK")) {
                        writeState("FAILED");
                        return "ERR: 挂载失败: " + m;
                    }
                    // Restore GMS/GSF app data from ACCOUNT_BACKUP (same as RootBridge direct path).
                    // :34567 is now open via startGhostLockIfNeeded(); execute as root.
                    String appDataRestore = "echo u:r:shell:s0 > /proc/self/attr/current 2>/dev/null || true; "
                            + "/system/bin/am force-stop com.google.android.gms >/dev/null 2>&1; "
                            + "/system/bin/am force-stop com.google.android.gsf >/dev/null 2>&1; "
                            + "if [ -d /data/user/0 ] && [ -r /data/system_ce/0/accounts_ce.db ] && [ -d '" + RootBridge.ACCOUNT_BACKUP + "/gms_databases' ]; then "
                            + "mkdir -p /data/user/0/com.google.android.gms/databases /data/user/0/com.google.android.gms/shared_prefs /data/user/0/com.google.android.gsf/databases; "
                            + "cp -a '" + RootBridge.ACCOUNT_BACKUP + "/gms_databases/.' /data/user/0/com.google.android.gms/databases/ 2>/dev/null; "
                            + "cp -a '" + RootBridge.ACCOUNT_BACKUP + "/gms_shared_prefs/.' /data/user/0/com.google.android.gms/shared_prefs/ 2>/dev/null; "
                            + "cp -a '" + RootBridge.ACCOUNT_BACKUP + "/gsf_databases/.' /data/user/0/com.google.android.gsf/databases/ 2>/dev/null; "
                            + "gu=$(awk '/^com\\.google\\.android\\.gms / {print $2; exit}' /data/system/packages.list 2>/dev/null); "
                            + "gs=$(awk '/^com\\.google\\.android\\.gsf / {print $2; exit}' /data/system/packages.list 2>/dev/null); "
                            + "if [ -z \"$gu\" ] || [ -z \"$gs\" ]; then echo APP_DATA_SKIP_NO_UID; exit 0; fi; "
                            + "chown -R \"$gu:$gu\" /data/user/0/com.google.android.gms/databases /data/user/0/com.google.android.gms/shared_prefs 2>/dev/null; "
                            + "chown -R \"$gs:$gs\" /data/user/0/com.google.android.gsf/databases 2>/dev/null; "
                            + "chcon -R u:object_r:privapp_data_file:s0:c512,c768 /data/user/0/com.google.android.gms/databases /data/user/0/com.google.android.gms/shared_prefs /data/user/0/com.google.android.gsf/databases 2>/dev/null; "
                            + "echo APP_DATA_RESTORED; else echo APP_DATA_SKIP_LOCKED_OR_NO_BACKUP; fi";
                    String appRestoreOut = RootBridge.sendRootCommand(appDataRestore, 30000);
                    RootBridge.appendHistoryDirect("[RESTORE_FULL]", "appDataRestore=" + (appRestoreOut.trim().isEmpty() ? "(empty)" : appRestoreOut.trim()));
                    writeState("RESCANNING");
                    String launchOut = RootBridge.sendRootCommand(
                            "rm -f '" + RootBridge.POST_LOG + "'; "
                                    + "LOCK_HELD=1 LOCK_TOKEN='" + token + "' setsid /system/bin/sh '" + RootBridge.TMP_DIR + "/post_rescan.sh' 'com.dytchem.rodgms/.MainActivity' </dev/null >/dev/null 2>&1 & "
                                    + "echo POST_RESCAN_LAUNCHED",
                            10000);
                    if (!launchOut.contains("POST_RESCAN_LAUNCHED")) {
                        writeState("FAILED");
                        return "ERR: 重扫脚本启动未确认";
                    }
                    // post_rescan.sh now owns the token-matched lease and releases it on exit/failure.
                    leaveLock = true;
                    return "RESCAN_STARTED";
                } catch (SocketTimeoutException timeout) {
                    leaveLock = true;
                    return "ERR: 挂载或重扫启动超时；锁保留到租约过期或远端任务自行清理: " + timeout.getMessage();
                } catch (Exception e) {
                    writeState("FAILED");
                    return "ERR: " + e.getMessage();
                } finally {
                    stopLockHeartbeat(hb);
                    if (!leaveLock) {
                        RootBridge.cleanupLockSilently(false, token);
                    }
                }
            }
            return "ERR: Unknown action " + action;
        } catch (Exception e) {
            return "ERR: " + e.getMessage();
        }
    }
}
