package com.dytchem.rodgms;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Shared local execution, payload deployment, and direct-root (:34567) bridge
 * used by both {@link ShellWorker} (uid=2000) and {@link MainActivity} (direct loopback root fallback).
 */
final class RootBridge {
    static final String TMP_DIR = "/data/local/tmp";
    static final String GMS_SYS = TMP_DIR + "/gms_sys";
    static final String VENDING_CACHE = GMS_SYS + "/vending_update";
    static final String CHECKIN_BACKUP = GMS_SYS + "/checkin_backup";
    static final String ACCOUNT_BACKUP = GMS_SYS + "/account_backup";
    static final String LOCK_DIR = TMP_DIR + "/gms_restore.lock";
    static final String LOCK_GUARD = LOCK_DIR + ".guard";
    static final int LOCK_STALE_SECONDS = 180;
    static final int LOCK_GUARD_STALE_SECONDS = 30;
    static final String STATE_FILE = TMP_DIR + "/gms_restore.state";
    static final String NET_STATE_FILE = TMP_DIR + "/gms_net.state";
    static final String HISTORY_LOG = TMP_DIR + "/rodgms_history.log";
    static final String POST_LOG = TMP_DIR + "/post_rescan.log";
    static final String GL_BIN = TMP_DIR + "/gl_sdy";
    static final int GL_PORT = 34567;

    static final String EXPECTED_MODEL = "ROD-W19";
    static final String EXPECTED_SDK = "34";
    static final String EXPECTED_KERNEL = "5.10.66-android12-9-ge639f4185278";

    static final String[] BUNDLED_ASSETS = new String[]{
            "suid",
            "network-control.dex",
            "unblock_gms.sh",
            "gsf_rotate.sh",
            "grant_perms_shell.sh",
            "post_rescan.sh",
            "gl_sdy"
    };
    private static final String[] REQUIRED_ASSETS = new String[]{
            "suid",
            "network-control.dex",
            "unblock_gms.sh",
            "gsf_rotate.sh",
            "grant_perms_shell.sh",
            "post_rescan.sh"
    };

    private static final Object SNAPSHOT_LOCK = new Object();
    private static final Object LOG_LOCK = new Object();

    private RootBridge() {
    }

    static String execShell(String cmd) {
        StringBuilder sb = new StringBuilder();
        Process p = null;
        Thread reader = null;
        final StringBuffer outBuf = new StringBuffer();
        try {
            p = new ProcessBuilder("/system/bin/sh", "-c", cmd)
                    .redirectErrorStream(true)
                    .start();
            final Process proc = p;
            reader = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        outBuf.append(line).append('\n');
                    }
                } catch (Exception ignored) {
                }
            }, "execShell-reader");
            reader.setDaemon(true);
            reader.start();
            if (!p.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly();
                reader.join(1000);
                sb.append(outBuf);
                sb.append("ERR: shell timeout after 60s\n");
            } else {
                reader.join(2000);
                sb.append(outBuf);
            }
        } catch (Exception e) {
            sb.append(outBuf);
            sb.append("ERR: ").append(e.getMessage()).append('\n');
        } finally {
            if (p != null) p.destroyForcibly();
            if (reader != null) reader.interrupt();
        }
        return sb.toString();
    }

    static boolean isPortOpen(int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 800);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static String nowTs() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
    }

    static void appendLocalLog(File logFile, String line) {
        if (logFile == null || line == null) return;
        synchronized (LOG_LOCK) {
            try {
                File parent = logFile.getParentFile();
                if (parent != null && !parent.exists()) {
                    parent.mkdirs();
                }
                if (logFile.exists() && logFile.length() > 262144L) {
                    File prev = new File(logFile.getAbsolutePath() + ".1");
                    if (prev.exists()) prev.delete();
                    logFile.renameTo(prev);
                }
                try (FileWriter fw = new FileWriter(logFile, true)) {
                    fw.write("[" + nowTs() + "] " + line + "\n");
                }
            } catch (Exception ignored) {
            }
        }
    }

    static void appendHistoryDirect(String tag, String msg) {
        appendLocalLog(new File(HISTORY_LOG), tag + " " + msg);
    }

    static String sendRootCommand(String cmd, int timeoutMs) throws Exception {
        StringBuilder out = new StringBuilder();
        String marker = "__RCMD_" + System.nanoTime() + "__";
        boolean markerFound = false;
        String markerRc = "";
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", GL_PORT), 3000);
            s.setSoTimeout(timeoutMs);
            OutputStream os = s.getOutputStream();
            // H4 v5: ( cmd ) is a real subshell — exit 0 inside cmd only exits the subshell.
            // Marker carries rc=$? so reader can distinguish success (rc=0) from failure.
            // If gl_sdy dies mid-command, socket closes before marker → markerFound=false → throw.
            // Callers check their own error markers (NO_GMS_SYS, MOUNT_FAILED, etc.) in output,
            // and can also check markerRc for command-level failure.
            String payload = "( " + cmd + " )\necho " + marker + " rc=$?\nexit\n";
            os.write(payload.getBytes(StandardCharsets.UTF_8));
            os.flush();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.contains(marker + " rc=")) {
                        markerFound = true;
                        markerRc = line.substring(line.lastIndexOf(marker) + marker.length()).trim();
                        break;
                    }
                    if (line.startsWith("sh: can't find tty fd")
                            || line.startsWith("sh: warning: won't have full job control")) {
                        continue;
                    }
                    while (line.matches("^(?:[0-9]+\\|)?:/[^#\\r\\n]*#.*")) {
                        line = line.replaceFirst("^(?:[0-9]+\\|)?:/[^#\\r\\n]*#\\s*", "");
                    }
                    if (line.trim().isEmpty()) {
                        continue;
                    }
                    out.append(line).append('\n');
                }
            }
        }
        if (!markerFound) {
            // No marker = gl_sdy died mid-command or connection lost.
            throw new java.io.IOException("Root channel EOF without marker — gl_sdy may have died (partial output: " + out.length() + " chars)");
        }
        if (!"rc=0".equals(markerRc)) {
            throw new java.io.IOException("Root command failed (" + markerRc + "): " + out.toString().trim());
        }
        return out.toString();
    }

    static void extractAssetsToDir(String apkPath, File destDir) throws Exception {
        if (apkPath == null || apkPath.isEmpty()) return;
        File apk = new File(apkPath);
        if (!apk.exists()) return;
        String stamp = apk.lastModified() + ":" + apk.length();
        File stampFile = new File(destDir, ".apk_stamp");
        if (stamp.equals(readFileTrim(stampFile.getAbsolutePath()))
                && hasRequiredAssets(destDir)) {
            return;
        }
        if (!destDir.exists() && !destDir.mkdirs()) {
            throw new IllegalStateException("Cannot create payload dir: " + destDir);
        }
        boolean isTmpDir = TMP_DIR.equals(destDir.getAbsolutePath());
        try (ZipFile zip = new ZipFile(apk)) {
            for (String name : REQUIRED_ASSETS) {
                if (zip.getEntry("assets/" + name) == null) {
                    throw new IllegalStateException("APK 缺少内置资源: assets/" + name);
                }
            }
            for (String name : BUNDLED_ASSETS) {
                ZipEntry entry = zip.getEntry("assets/" + name);
                if (entry == null) continue;
                File outFile = new File(destDir, name);
                if (isTmpDir && "gl_sdy".equals(name) && isPortOpen(GL_PORT) && outFile.exists()) {
                    continue;
                }
                File tmpFile = new File(destDir, name + ".tmp");
                try (InputStream is = zip.getInputStream(entry);
                     FileOutputStream fos = new FileOutputStream(tmpFile)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = is.read(buf)) > 0) {
                        fos.write(buf, 0, n);
                    }
                }
                execShell("chmod 755 '" + tmpFile.getAbsolutePath() + "' && mv -f '"
                        + tmpFile.getAbsolutePath() + "' '" + outFile.getAbsolutePath() + "'");
            }
        }
        if (!hasRequiredAssets(destDir)) {
            throw new IllegalStateException("内置工具部署不完整: " + destDir);
        }
        try (FileWriter fw = new FileWriter(stampFile, false)) {
            fw.write(stamp + "\n");
        } catch (Exception ignored) {
        }
    }

    private static boolean hasRequiredAssets(File dir) {
        for (String name : REQUIRED_ASSETS) {
            File file = new File(dir, name);
            if (!file.isFile() || file.length() <= 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * Lightweight poll used while background rescan lock is active (avoids heavy dumpsys on every tick).
     */
    static JSONObject pollProgressDirectRoot() throws Exception {
        String raw = sendRootCommand(
                "echo \"__KV__:state=$(awk -F= '/^STATE=/{print $2; exit}' '" + STATE_FILE + "' 2>/dev/null)\"\n"
                        + "lock_act=0; if [ -d '" + LOCK_DIR + "' ]; then ts=$(cat '" + LOCK_DIR + "/ts' 2>/dev/null || echo 0); case \"$ts\" in ''|*[!0-9]*) ts=0 ;; esac; tok=$(cat '" + LOCK_DIR + "/token' 2>/dev/null || echo ''); now=$(date +%s); [ -n \"$tok\" ] && [ $((now - ts)) -lt " + LOCK_STALE_SECONDS + " ] && lock_act=1; fi\n"
                        + "echo \"__KV__:lockActive=$lock_act\"",
                5000);
        JSONObject j = new JSONObject();
        for (String line : raw.split("\n")) {
            int kv = line.indexOf("__KV__:");
            if (kv < 0) continue;
            String body = line.substring(kv + "__KV__:".length());
            int eq = body.indexOf('=');
            if (eq <= 0) continue;
            String k = body.substring(0, eq).trim();
            String v = body.substring(eq + 1).trim();
            if ("state".equals(k)) j.put("restoreState", v);
            else if ("lockActive".equals(k)) j.put("lockActive", "1".equals(v));
        }
        return j;
    }

    static String buildRootAssetCopyCmd(File payloadDir) {
        String p = payloadDir.getAbsolutePath();
        return "for f in suid network-control.dex unblock_gms.sh gsf_rotate.sh grant_perms_shell.sh post_rescan.sh; do "
                + "if [ -s '" + p + "'/\"$f\" ] && ! cmp -s '" + p + "'/\"$f\" '/data/local/tmp/'\"$f\" 2>/dev/null; then "
                + "cp -f '" + p + "'/\"$f\" '/data/local/tmp/'\"$f.tmp\" && "
                + "chmod 755 '/data/local/tmp/'\"$f.tmp\" && "
                + "mv -f '/data/local/tmp/'\"$f.tmp\" '/data/local/tmp/'\"$f\"; "
                + "fi; done; "
                + "if [ ! -x /data/local/tmp/gl_sdy ] && [ -s '" + p + "/gl_sdy' ]; then "
                + "cp -f '" + p + "/gl_sdy' /data/local/tmp/gl_sdy.tmp && "
                + "chmod 755 /data/local/tmp/gl_sdy.tmp && "
                + "mv -f /data/local/tmp/gl_sdy.tmp /data/local/tmp/gl_sdy; fi";
    }

    static String readFileTrim(String path) {
        File f = new File(path);
        if (!f.isFile()) return "";
        try (FileInputStream fis = new FileInputStream(f);
             BufferedReader r = new BufferedReader(new InputStreamReader(fis, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString().trim();
        } catch (Exception e) {
            return "";
        }
    }

    static String readKeyVal(String path, String key) {
        File f = new File(path);
        if (!f.isFile()) return "";
        String prefix = key + "=";
        try (FileInputStream fis = new FileInputStream(f);
             BufferedReader r = new BufferedReader(new InputStreamReader(fis, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith(prefix)) {
                    return line.substring(prefix.length()).trim();
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    static String readTail(String path, int maxLines) {
        File f = new File(path);
        if (!f.isFile()) return "";
        Deque<String> lines = new ArrayDeque<>(maxLines + 1);
        try (FileInputStream fis = new FileInputStream(f);
             BufferedReader r = new BufferedReader(new InputStreamReader(fis, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (lines.size() >= maxLines) {
                    lines.removeFirst();
                }
                lines.addLast(line);
            }
        } catch (Exception e) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String l : lines) {
            sb.append(l).append('\n');
        }
        return sb.toString();
    }

    static int countCacheApks() {
        File dir = new File(VENDING_CACHE);
        if (!dir.isDirectory()) return 0;
        File[] files = dir.listFiles((d, name) -> name.endsWith(".apk"));
        return files == null ? 0 : files.length;
    }

    static boolean isLockActiveJava() {
        if (readFileTrim(LOCK_DIR + "/token").isEmpty()) return false;
        String tsStr = readFileTrim(LOCK_DIR + "/ts");
        if (tsStr.isEmpty()) return false;
        try {
            long ts = Long.parseLong(tsStr);
            long now = System.currentTimeMillis() / 1000L;
            return (now - ts) < LOCK_STALE_SECONDS;
        } catch (Exception e) {
            return false;
        }
    }

    static String newLockToken() {
        return "rod_" + Long.toHexString(System.currentTimeMillis()) + "_"
                + Long.toHexString(System.nanoTime());
    }

    static String lockAcquireCommand(String token) {
        return "TOKEN='" + token + "'\n"
                + "LOCK='" + LOCK_DIR + "'\n"
                + "GUARD='" + LOCK_GUARD + "'\n"
                + "RESULT=BUSY\n"
                + "i=0\n"
                + "while [ \"$i\" -lt 5 ]; do\n"
                + "  i=$((i + 1))\n"
                + "  if mkdir \"$GUARD\" 2>/dev/null; then\n"
                + "    chown 2000:2000 \"$GUARD\" 2>/dev/null || true\n"
                + "    chmod 700 \"$GUARD\" 2>/dev/null || true\n"
                + "    guard_ok=0\n"
                + "    if printf '%s\\n' \"$TOKEN\" > \"$GUARD/token\" 2>/dev/null; then\n"
                + "      gnow_w=$(date +%s 2>/dev/null || echo 0)\n"
                + "      if printf '%s\\n' \"$gnow_w\" > \"$GUARD/ts.tmp.$$\" 2>/dev/null && mv -f \"$GUARD/ts.tmp.$$\" \"$GUARD/ts\" 2>/dev/null; then\n"
                + "        chmod 644 \"$GUARD/token\" \"$GUARD/ts\" 2>/dev/null || true\n"
                + "        [ \"$(cat \"$GUARD/token\" 2>/dev/null || echo '')\" = \"$TOKEN\" ] && guard_ok=1\n"
                + "      else\n"
                + "        rm -f \"$GUARD/ts.tmp.$$\" 2>/dev/null || true\n"
                + "      fi\n"
                + "    fi\n"
                + "    if [ \"$guard_ok\" -ne 1 ]; then\n"
                + "      rmdir \"$GUARD\" 2>/dev/null || rm -rf \"$GUARD\" 2>/dev/null || true\n"
                + "      sleep 1\n"
                + "      continue\n"
                + "    fi\n"
                + "    if [ -d \"$LOCK\" ]; then\n"
                + "      cur=$(cat \"$LOCK/token\" 2>/dev/null || echo '')\n"
                + "      ts=$(cat \"$LOCK/ts\" 2>/dev/null || echo 0)\n"
                + "      case \"$ts\" in ''|*[!0-9]*) ts=0 ;; esac\n"
                + "      now=$(date +%s 2>/dev/null || echo 0)\n"
                + "      if [ \"$cur\" = \"$TOKEN\" ]; then\n"
                + "        now=$(date +%s 2>/dev/null || echo 0)\n"
                + "        if printf '%s\\n' \"$now\" > \"$LOCK/ts.tmp.$$\" 2>/dev/null; then\n"
                + "          chmod 644 \"$LOCK/ts.tmp.$$\" 2>/dev/null || true\n"
                + "          mv -f \"$LOCK/ts.tmp.$$\" \"$LOCK/ts\" 2>/dev/null || rm -f \"$LOCK/ts.tmp.$$\" 2>/dev/null || true\n"
                + "        fi\n"
                + "        RESULT=LOCKED_SAME\n"
                + "      elif [ $((now - ts)) -lt 180 ]; then\n"
                + "        RESULT=BUSY\n"
                + "      else\n"
                + "        rm -rf \"$LOCK\" 2>/dev/null || true\n"
                + "        if mkdir \"$LOCK\" 2>/dev/null; then\n"
                + "          chown 2000:2000 \"$LOCK\" 2>/dev/null || true\n"
                + "          chmod 700 \"$LOCK\" 2>/dev/null || true\n"
                + "          now=$(date +%s 2>/dev/null || echo 0)\n"
                + "          if printf '%s\\n' \"$TOKEN\" > \"$LOCK/token\" 2>/dev/null && printf '%s\\n' \"$now\" > \"$LOCK/ts.tmp.$$\" 2>/dev/null && mv -f \"$LOCK/ts.tmp.$$\" \"$LOCK/ts\" 2>/dev/null; then\n"
                + "            chmod 644 \"$LOCK/token\" \"$LOCK/ts\" 2>/dev/null || true\n"
                + "            RESULT=LOCKED_STALE\n"
                + "          else\n"
                + "            rm -f \"$LOCK/ts.tmp.$$\" 2>/dev/null || true\n"
                + "            rm -rf \"$LOCK\" 2>/dev/null || true\n"
                + "            RESULT=BUSY\n"
                + "          fi\n"
                + "        else\n"
                + "          RESULT=BUSY\n"
                + "        fi\n"
                + "      fi\n"
                + "    else\n"
                + "      if mkdir \"$LOCK\" 2>/dev/null; then\n"
                + "        chown 2000:2000 \"$LOCK\" 2>/dev/null || true\n"
                + "        chmod 700 \"$LOCK\" 2>/dev/null || true\n"
                + "        now=$(date +%s 2>/dev/null || echo 0)\n"
                + "        if printf '%s\\n' \"$TOKEN\" > \"$LOCK/token\" 2>/dev/null && printf '%s\\n' \"$now\" > \"$LOCK/ts.tmp.$$\" 2>/dev/null && mv -f \"$LOCK/ts.tmp.$$\" \"$LOCK/ts\" 2>/dev/null; then\n"
                + "          chmod 644 \"$LOCK/token\" \"$LOCK/ts\" 2>/dev/null || true\n"
                + "          RESULT=LOCKED\n"
                + "        else\n"
                + "          rm -f \"$LOCK/ts.tmp.$$\" 2>/dev/null || true\n"
                + "          rm -rf \"$LOCK\" 2>/dev/null || true\n"
                + "          RESULT=BUSY\n"
                + "        fi\n"
                + "      else\n"
                + "        RESULT=BUSY\n"
                + "      fi\n"
                + "    fi\n"
                + "    rm -rf \"$GUARD\" 2>/dev/null || true\n"
                + "    break\n"
                + "  else\n"
                + "    gts_raw=$(cat \"$GUARD/ts\" 2>/dev/null || true)\n"
                + "    case \"$gts_raw\" in ''|*[!0-9]*) gts=0 ;; *) gts=$gts_raw ;; esac\n"
                + "    gmtime=$(stat -c %Y \"$GUARD\" 2>/dev/null || echo 0)\n"
                + "    case \"$gmtime\" in ''|*[!0-9]*) gmtime=0 ;; esac\n"
                + "    [ \"$gts\" -gt 0 ] || gts=$gmtime\n"
                + "    gtok=$(cat \"$GUARD/token\" 2>/dev/null || true)\n"
                + "    gnow=$(date +%s 2>/dev/null || echo 0)\n"
                + "    if [ \"$gts\" -gt 0 ] && [ $((gnow - gts)) -ge 30 ]; then\n"
                + "      tomb=\"$GUARD.reap.$$\"\n"
                + "      if mv \"$GUARD\" \"$tomb\" 2>/dev/null; then\n"
                + "        moved_tok=$(cat \"$tomb/token\" 2>/dev/null || true)\n"
                + "        moved_ts_raw=$(cat \"$tomb/ts\" 2>/dev/null || true)\n"
                + "        moved_mtime=$(stat -c %Y \"$tomb\" 2>/dev/null || echo 0)\n"
                + "        case \"$moved_mtime\" in ''|*[!0-9]*) moved_mtime=0 ;; esac\n"
                + "        if [ \"$moved_tok\" = \"$gtok\" ] && [ \"$moved_ts_raw\" = \"$gts_raw\" ] && [ \"$moved_mtime\" = \"$gmtime\" ]; then\n"
                + "          rm -rf \"$tomb\" 2>/dev/null || true\n"
                + "        else\n"
                + "          if [ ! -e \"$GUARD\" ]; then\n"
                + "            mv \"$tomb\" \"$GUARD\" 2>/dev/null || rm -rf \"$tomb\" 2>/dev/null || true\n"
                + "          else\n"
                + "            rm -rf \"$tomb\" 2>/dev/null || true\n"
                + "          fi\n"
                + "        fi\n"
                + "      fi\n"
                + "    fi\n"
                + "    sleep 1\n"
                + "  fi\n"
                + "done\n"
                + "echo \"LOCK_RESULT=$RESULT\"";
    }

    static String lockTouchCommand(String token) {
        return "if [ -d '" + LOCK_DIR + "' ] && [ \"$(cat '" + LOCK_DIR + "/token' 2>/dev/null)\" = '" + token + "' ]; then\n"
                + "  ts=$(date +%s 2>/dev/null || echo 0)\n"
                + "  if printf '%s\\n' \"$ts\" > '" + LOCK_DIR + "/ts.tmp.$$' 2>/dev/null; then\n"
                + "    chmod 644 '" + LOCK_DIR + "/ts.tmp.$$' 2>/dev/null || true\n"
                + "    if mv -f '" + LOCK_DIR + "/ts.tmp.$$' '" + LOCK_DIR + "/ts' 2>/dev/null; then\n"
                + "      echo LOCK_TOUCHED\n"
                + "    else\n"
                + "      rm -f '" + LOCK_DIR + "/ts.tmp.$$' 2>/dev/null || true\n"
                + "      echo LOCK_TOUCH_FAILED\n"
                + "    fi\n"
                + "  else\n"
                + "    echo LOCK_TOUCH_FAILED\n"
                + "  fi\n"
                + "else\n"
                + "  echo LOCK_NOT_OWNED\n"
                + "fi";
    }

    static String lockReleaseCommand(String token) {
        return "if [ -d '" + LOCK_DIR + "' ] && [ \"$(cat '" + LOCK_DIR + "/token' 2>/dev/null)\" = '" + token + "' ]; then "
                + "rm -rf '" + LOCK_DIR + "' 2>/dev/null || true; echo LOCK_RELEASED; "
                + "else echo LOCK_NOT_OWNED; fi";
    }

    static boolean acquireLockDirect(String token) throws Exception {
        String out = sendRootCommand(lockAcquireCommand(token), 10000);
        return out.contains("LOCK_RESULT=LOCKED");
    }

    static boolean acquireLockShell(String token) {
        String out = execShell(lockAcquireCommand(token));
        return out.contains("LOCK_RESULT=LOCKED");
    }

    static void touchLockDirect(String token) {
        try {
            sendRootCommand(lockTouchCommand(token), 5000);
        } catch (Exception ignored) {
        }
    }

    static void touchLockShell(String token) {
        execShell(lockTouchCommand(token));
    }

    static void cleanupLockSilently(boolean directRoot, String token) {
        if (token == null || token.isEmpty()) return;
        try {
            if (directRoot) {
                sendRootCommand(lockReleaseCommand(token), 5000);
            } else {
                execShell(lockReleaseCommand(token));
            }
        } catch (Exception ignored) {
        }
    }

    static boolean isCompatDevice(String model, String sdk, String kernel) {
        return EXPECTED_MODEL.equals(model)
                && EXPECTED_SDK.equals(sdk)
                && EXPECTED_KERNEL.equals(kernel);
    }

    static String hardenAndEscapeRootCmd() {
        return "for p in $(pidof gl_sdy 2>/dev/null); do "
                + "echo \"$p\" > /sys/fs/cgroup/cgroup.procs 2>/dev/null || true; "
                + "for d in /dev/blkio /dev/cpuctl /dev/cpuset /dev/memcg /dev/freezer /dev/iolimit /dev/workingset; do "
                + "[ -w \"$d/cgroup.procs\" ] && echo \"$p\" > \"$d/cgroup.procs\" 2>/dev/null || true; "
                + "done; done; "
                + "iptables -C INPUT ! -i lo -p tcp --dport 34567 -j DROP 2>/dev/null || "
                + "iptables -I INPUT ! -i lo -p tcp --dport 34567 -j DROP 2>/dev/null || true; "
                + "ip6tables -C INPUT ! -i lo -p tcp --dport 34567 -j DROP 2>/dev/null || "
                + "ip6tables -I INPUT ! -i lo -p tcp --dport 34567 -j DROP 2>/dev/null || true; "
                + "if iptables -C INPUT ! -i lo -p tcp --dport 34567 -j DROP 2>/dev/null "
                + "&& ip6tables -C INPUT ! -i lo -p tcp --dport 34567 -j DROP 2>/dev/null; "
                + "then echo HARDENED_OK; else echo HARDENED_FAIL; fi";
    }

    static String snapshotVendingViaShell(boolean asRoot) {
        synchronized (SNAPSHOT_LOCK) {
            String cmd = "dump=$(dumpsys package com.android.vending 2>/dev/null); "
                    + "cp=$(printf '%s\\n' \"$dump\" | awk -F= '/^[ ]*codePath=\\/data\\/app\\//{print $2; exit}'); "
                    + "vc=$(printf '%s\\n' \"$dump\" | awk -F= '/^[ ]*codePath=\\/data\\/app\\//{f=1; next} f && /^[ ]*versionCode=/{print $2; exit}' | awk '{print $1}' | tr -cd '0-9'); "
                    + "if [ -z \"$cp\" ] || [ -z \"$vc\" ]; then echo NO_DATA_APP_UPDATE; exit 0; fi; "
                    + "cur=$(cat '" + VENDING_CACHE + "/.version' 2>/dev/null | tr -cd '0-9'); "
                    + "if [ \"$vc\" = \"$cur\" ] && [ -s '" + VENDING_CACHE + "/base.apk' ]; then echo \"CACHE_CURRENT ($vc)\"; exit 0; fi; "
                    + "stg='" + VENDING_CACHE + ".tmp'; "
                    + "rm -rf \"$stg\" && mkdir -p \"$stg\" && "
                    + "cp -f \"$cp\"/*.apk \"$stg/\" && test -s \"$stg/base.apk\" && "
                    + "chmod 644 \"$stg\"/*.apk && printf '%s\\n' \"$vc\" > \"$stg/.version\" && "
                    + "chmod 644 \"$stg/.version\" && rm -rf '" + VENDING_CACHE + "' && "
                    + "mv \"$stg\" '" + VENDING_CACHE + "' && echo \"SNAPSHOT_OK ($vc)\"";
            try {
                String res;
                if (asRoot) {
                    String wrapped = "echo u:r:shell:s0 > /proc/self/attr/current 2>/dev/null || true; "
                            + "/data/local/tmp/suid 2000 2000 /system/bin/sh -c '" + cmd.replace("'", "'\\''") + "'";
                    res = sendRootCommand(wrapped, 25000).trim();
                } else {
                    res = execShell(cmd).trim();
                }
                if (res.isEmpty()) {
                    return "SNAPSHOT_ERR: empty output from vending snapshot";
                }
                return res;
            } catch (Exception e) {
                return "SNAPSHOT_ERR: " + e.getMessage();
            }
        }
    }

    /**
     * Snapshots GMS/GSF app data + system account DBs into ACCOUNT_BACKUP (atomic staging + mv).
     * Modeled on snapshotVendingViaShell; triggered after unblock/login completion.
     */
    static String snapshotAccountViaShell(boolean asRoot) {
        synchronized (SNAPSHOT_LOCK) {
            String cmd = "/system/bin/am force-stop com.google.android.gms >/dev/null 2>&1; "
                    + "/system/bin/am force-stop com.google.android.gsf >/dev/null 2>&1; sleep 2; "
                    + "stg='" + ACCOUNT_BACKUP + ".tmp'; "
                    + "rm -rf \"$stg\" && mkdir -p \"$stg/gms_databases\" \"$stg/gms_shared_prefs\" \"$stg/gsf_databases\" && "
                    + "cp -a /data/user/0/com.google.android.gms/databases/. \"$stg/gms_databases/\" 2>/dev/null; "
                    + "cp -a /data/user/0/com.google.android.gms/shared_prefs/. \"$stg/gms_shared_prefs/\" 2>/dev/null; "
                    + "cp -a /data/user/0/com.google.android.gsf/databases/. \"$stg/gsf_databases/\" 2>/dev/null; "
                    + "cp -f /data/system_ce/0/accounts_ce.db \"$stg/\" 2>/dev/null; "
                    + "cp -f /data/system_de/0/accounts_de.db \"$stg/\" 2>/dev/null; "
                    + "cnt=$(find \"$stg\" -type f 2>/dev/null | wc -l); "
                    + "if [ \"$cnt\" -gt 3 ]; then rm -rf '" + ACCOUNT_BACKUP + "' && mv \"$stg\" '" + ACCOUNT_BACKUP + "' && echo \"SNAPSHOT_OK ($cnt files)\"; "
                    + "else rm -rf \"$stg\" && echo NO_ACCOUNT_DATA; fi";
            try {
                String res;
                if (asRoot) {
                    // Root channel (:34567) already executes as uid 0; app-private data dirs are
                    // 0700-owned by the app uid, so suid-to-shell wrapping (used for vending APK
                    // staging in /data/app) cannot read them. Run directly as root.
                    res = sendRootCommand(cmd, 40000).trim();
                } else {
                    res = execShell(cmd).trim();
                }
                if (res.isEmpty()) {
                    return "SNAPSHOT_ERR: empty output from account snapshot";
                }
                return res;
            } catch (Exception e) {
                return "SNAPSHOT_ERR: " + e.getMessage();
            }
        }
    }

    /**
     * Queries complete device status directly over the :34567 root channel without needing Shizuku.
     */
    static JSONObject getStatusDirectRoot(String apkPath, File payloadDir) throws Exception {
        extractAssetsToDir(apkPath, payloadDir);
        String cmd = "echo u:r:shell:s0 > /proc/self/attr/current 2>/dev/null || true\n"
                + buildRootAssetCopyCmd(payloadDir) + "\n"
                + "mounted=0; [ -f /system/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk ] && grep -q 'gms_sys' /proc/self/mountinfo && mounted=1\n"
                + "gms_ver=$(/data/local/tmp/suid 2000 2000 /system/bin/dumpsys package com.google.android.gms 2>/dev/null | awk -F= '/^[ ]*versionName=/{print $2; exit}')\n"
                + "vend_ver=$(/data/local/tmp/suid 2000 2000 /system/bin/dumpsys package com.android.vending 2>/dev/null | awk -F= '/^[ ]*versionName=/{print $2; exit}')\n"
                + "gms_uid=$(awk '/^com\\.google\\.android\\.gms / {print $2; exit}' /data/system/packages.list 2>/dev/null); gms_uid=${gms_uid:-10223}\n"
                + "play_uid=$(awk '/^com\\.android\\.vending / {print $2; exit}' /data/system/packages.list 2>/dev/null); play_uid=${play_uid:-10306}\n"
                + "wl=$(/data/local/tmp/suid 2000 2000 /system/bin/dumpsys deviceidle whitelist 2>/dev/null | grep -E 'com\\.android\\.vending|com\\.google\\.android\\.gms')\n"
                + "wl_ok=0; echo \"$wl\" | grep -q 'com\\.android\\.vending' && echo \"$wl\" | grep -q 'com\\.google\\.android\\.gms' && wl_ok=1\n"
                + "export ANDROID_DATA=/data ANDROID_ART_ROOT=/apex/com.android.art ANDROID_TZDATA_ROOT=/apex/com.android.tzdata ANDROID_ASSETS=/system/app ANDROID_ROOT=/system ANDROID_I18N_ROOT=/apex/com.android.i18n ANDROID_STORAGE=/storage\n"
                + "_bcp=''; _dbcp=''\n"
                + "for zpid in $(pidof zygote64 2>/dev/null) $(pidof system_server 2>/dev/null) 1; do\n"
                + "  [ -r \"/proc/$zpid/environ\" ] || continue\n"
                + "  [ -z \"$_bcp\" ] && _bcp=$(tr '\\0' '\\n' < \"/proc/$zpid/environ\" 2>/dev/null | grep '^BOOTCLASSPATH=' | cut -d= -f2-)\n"
                + "  [ -z \"$_dbcp\" ] && _dbcp=$(tr '\\0' '\\n' < \"/proc/$zpid/environ\" 2>/dev/null | grep '^DEX2OATBOOTCLASSPATH=' | cut -d= -f2-)\n"
                + "  [ -n \"$_bcp\" ] && [ -n \"$_dbcp\" ] && break\n"
                + "done\n"
                + "export BOOTCLASSPATH=\"${_bcp:-/apex/com.android.art/javalib/core-oj.jar:/system/framework/framework.jar}\"\n"
                + "export DEX2OATBOOTCLASSPATH=\"${_dbcp:-/apex/com.android.art/javalib/core-oj.jar}\"\n"
                + "insp=$(CLASSPATH=/data/local/tmp/network-control.dex /system/bin/app_process /system/bin HonorNetworkControl inspect-uids \"$gms_uid\" \"$play_uid\" 2>/dev/null)\n"
                + "gms_res=1; printf '%s\\n' \"$insp\" | grep -q \"uid=$gms_uid restricted=false\" && gms_res=0\n"
                + "play_res=1; printf '%s\\n' \"$insp\" | grep -q \"uid=$play_uid restricted=false\" && play_res=0\n"
                + "gsf_state=$(CLASSPATH=/data/local/tmp/network-control.dex /system/bin/app_process /system/bin HonorNetworkControl check-gsf-state 2>/dev/null)\n"
                + "aid=$(printf '%s\\n' \"$gsf_state\" | sed -n 's/^android_id=//p' | head -n 1)\n"
                + "uncert=$(printf '%s\\n' \"$gsf_state\" | sed -n 's/^uncertified_status=//p' | head -n 1)\n"
                + "state_aid=$(grep -E '^ANDROID_ID=' '" + NET_STATE_FILE + "' 2>/dev/null | head -n 1 | cut -d= -f2-)\n"
                + "verified=0; grep -q 'UNBLOCK_VERIFIED_OK' '" + HISTORY_LOG + "' 2>/dev/null && verified=1\n"
                + "[ -n \"$aid\" ] || aid=\"$state_aid\"\n"
                + "boot_ready=$(getprop sys.boot_completed 2>/dev/null | tr -d '\\r')\n"
                + "acct_svc=$(service check account 2>/dev/null | grep -c found)\n"
                + "gms_pid=$(pidof com.google.android.gms 2>/dev/null | head -n1)\n"
                + "acnt_lines=$(dumpsys account 2>/dev/null | grep -c 'type=com.google')\n"
                + "account_ready=0; [ \"$boot_ready\" = 1 ] && [ \"$acct_svc\" -ge 1 ] && [ -n \"$gms_pid\" ] && [ \"$acnt_lines\" -ge 1 ] && account_ready=1\n"
                + "echo \"__KV__:bootReady=$boot_ready\"\n"
                + "echo \"__KV__:accountServiceReady=$acct_svc\"\n"
                + "echo \"__KV__:gmsAlive=$([ -n \"$gms_pid\" ] && echo 1 || echo 0)\"\n"
                + "echo \"__KV__:accountPresent=$acnt_lines\"\n"
                + "echo \"__KV__:accountReady=$account_ready\"\n"
                + "uncert_exp=$(printf '%s\\n' \"$gsf_state\" | sed -n 's/^uncertified_status_expiration_time_ms=//p' | head -n 1)\n"
                + "lock_act=0; if [ -d '" + LOCK_DIR + "' ]; then ts=$(cat '" + LOCK_DIR + "/ts' 2>/dev/null || echo 0); case \"$ts\" in ''|*[!0-9]*) ts=0 ;; esac; tok=$(cat '" + LOCK_DIR + "/token' 2>/dev/null || echo ''); now=$(date +%s); [ -n \"$tok\" ] && [ $((now - ts)) -lt " + LOCK_STALE_SECONDS + " ] && lock_act=1; fi\n"
                + "echo \"__KV__:mounted=$mounted\"\n"
                + "echo \"__KV__:gmsVersion=$gms_ver\"\n"
                + "echo \"__KV__:vendingVersion=$vend_ver\"\n"
                + "echo \"__KV__:vendingCachedVersion=$(cat '" + VENDING_CACHE + "/.version' 2>/dev/null | tr -cd '0-9')\"\n"
                + "echo \"__KV__:vendingCacheCount=$(ls -1 '" + VENDING_CACHE + "'/*.apk 2>/dev/null | wc -l)\"\n"
                + "echo \"__KV__:glReady=$([ -x '" + GL_BIN + "' ] && echo 1 || echo 0)\"\n"
                + "echo \"__KV__:gmsSysReady=$([ -f '" + GMS_SYS + "/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk' ] && echo 1 || echo 0)\"\n"
                + "echo \"__KV__:checkinBackupReady=$([ -s '" + CHECKIN_BACKUP + "/gservices.db' ] && echo 1 || echo 0)\"\n"
                + "acnt_cnt=$(find '" + ACCOUNT_BACKUP + "' -type f 2>/dev/null | wc -l); "
                + "echo \"__KV__:accountBackupReady=$([ \"$acnt_cnt\" -gt 3 ] && echo 1 || echo 0)\"\n"
                + "echo \"__KV__:unblockVerified=$verified\"\n"
                + "echo \"__KV__:restoreState=$(awk -F= '/^STATE=/{print $2; exit}' '" + STATE_FILE + "' 2>/dev/null)\"\n"
                + "echo \"__KV__:whitelisted=$wl_ok\"\n"
                + "echo \"__KV__:gmsRestricted=$gms_res\"\n"
                + "echo \"__KV__:playRestricted=$play_res\"\n"
                + "echo \"__KV__:androidId=${aid:-}\"\n"
                + "echo \"__KV__:uncertifiedStatus=${uncert:-unknown}\"\n"
                + "echo \"__KV__:uncertifiedExpiryMs=${uncert_exp:-0}\"\n"
                + "echo \"__KV__:lockActive=$lock_act\"\n"
                + "echo \"__KV__:selinux=$(getenforce 2>/dev/null)\"\n"
                + "echo \"__KV__:kernel=$(uname -r)\"\n"
                + "echo \"__KV__:model=$(getprop ro.product.model)\"\n"
                + "echo \"__KV__:sdk=$(getprop ro.build.version.sdk)\"\n"
                + "echo \"---POST_LOG---\"\n"
                + "tail -n 20 '" + POST_LOG + "' 2>/dev/null || true";

        // M2: 30s timeout — this command includes multiple dumpsys, app_process Binder calls,
        // and file scans; 15s was too tight on a busy system.
        String raw = sendRootCommand(cmd, 30000);
        JSONObject j = new JSONObject();
        j.put("channel", "root_direct");
        j.put("rootPortOpen", true);
        StringBuilder logTail = new StringBuilder();
        boolean inLog = false;
        for (String line : raw.split("\n")) {
            if (line.contains("---POST_LOG---")) {
                inLog = true;
                continue;
            }
            if (inLog) {
                logTail.append(line).append('\n');
                continue;
            }
            int kv = line.indexOf("__KV__:");
            if (kv < 0) continue;
            String body = line.substring(kv + "__KV__:".length());
            int eq = body.indexOf('=');
            if (eq <= 0) continue;
            String k = body.substring(0, eq).trim();
            String v = body.substring(eq + 1).trim();
            switch (k) {
                case "mounted": j.put("gmsMounted", "1".equals(v)); break;
                case "glReady": j.put("glReady", "1".equals(v)); break;
                case "gmsSysReady": j.put("gmsSysReady", "1".equals(v)); break;
                case "checkinBackupReady": j.put("checkinBackupReady", "1".equals(v)); break;
                case "accountBackupReady": j.put("accountBackupReady", "1".equals(v)); break;
                case "unblockVerified": j.put("unblockVerified", "1".equals(v)); break;
                case "bootReady": j.put("bootReady", "1".equals(v)); break;
                case "accountServiceReady": j.put("accountServiceReady", v); break;
                case "gmsAlive": j.put("gmsAlive", "1".equals(v)); break;
                case "accountPresent": j.put("accountPresent", v); break;
                case "accountReady": j.put("accountReady", "1".equals(v)); break;
                case "whitelisted": j.put("whitelisted", "1".equals(v)); break;
                case "gmsRestricted": j.put("gmsRestricted", "1".equals(v)); break;
                case "playRestricted": j.put("playRestricted", "1".equals(v)); break;
                case "lockActive": j.put("lockActive", "1".equals(v)); break;
                default: j.put(k, v); break;
            }
        }
        j.put("postLogTail", logTail.toString());
        j.put("compatOk", isCompatDevice(
                j.optString("model", ""), j.optString("sdk", ""), j.optString("kernel", "")));
        return j;
    }

    /**
     * Executes an action directly over :34567 (without Shizuku).
     */
    static String runActionDirectRoot(String action, String apkPath, File payloadDir) throws Exception {
        extractAssetsToDir(apkPath, payloadDir);
        String sync = buildRootAssetCopyCmd(payloadDir) + "; " + hardenAndEscapeRootCmd();

        if ("snapshot_vending".equals(action)) {
            sendRootCommand(sync, 10000);
            return snapshotVendingViaShell(true);
        }
        if ("snapshot_account".equals(action)) {
            sendRootCommand(sync, 10000);
            return snapshotAccountViaShell(true);
        }
        if ("grant_perms".equals(action)) {
            sendRootCommand(sync, 10000);
            String snap = snapshotVendingViaShell(true);
            String acctSnap = snapshotAccountViaShell(true);
            String g = sendRootCommand(
                    "echo u:r:shell:s0 > /proc/self/attr/current 2>/dev/null || true; "
                            + "/data/local/tmp/suid 2000 2000 /system/bin/sh '" + TMP_DIR + "/grant_perms_shell.sh'",
                    20000);
            return "SNAPSHOT: " + snap + "\nACCOUNT_SNAPSHOT: " + acctSnap + "\n" + g;
        }
        if ("unblock_only".equals(action) || "rotate_grace".equals(action)) {
            String token = newLockToken();
            if (!acquireLockDirect(token)) {
                return "BUSY: 已有恢复任务正在运行，请稍候";
            }
            boolean keepLock = false;
            Thread hb = null;
            try {
                hb = new Thread(() -> {
                    try {
                        while (!Thread.currentThread().isInterrupted()) {
                            Thread.sleep(15000);
                            touchLockDirect(token);
                        }
                    } catch (InterruptedException ignored) {
                    }
                }, "rodgms-lock-heartbeat");
                hb.setDaemon(true);
                hb.start();
                sendRootCommand(sync + "; printf 'STATE=UNBLOCKING\\nUPDATED=%s\\n' \"$(date +%s)\" > '" + STATE_FILE + "' && chmod 644 '" + STATE_FILE + "'", 10000);
                String force = "rotate_grace".equals(action) ? "FORCE_ROTATE=1 " : "";
                String unblockOut;
                try {
                    unblockOut = sendRootCommand(
                            "LOCK_TOKEN='" + token + "' " + force + "sh '" + TMP_DIR + "/unblock_gms.sh'",
                            120000);
                } catch (SocketTimeoutException timeout) {
                    // The remote script may still be running. Keep the lease so another
                    // recovery cannot start until the stale-lock takeover window passes.
                    keepLock = true;
                    throw timeout;
                } catch (java.io.IOException ioe) {
                    // Remote command exited non-zero (sendRootCommand strict rc semantics):
                    // merge the failure into unblockOut so the VERIFIED_OK check below reports it
                    // instead of losing it to the outer catch.
                    unblockOut = "ERR: root command failed: " + ioe.getMessage();
                }
                String permsOut = sendRootCommand(
                        "echo u:r:shell:s0 > /proc/self/attr/current 2>/dev/null || true; "
                                + "/data/local/tmp/suid 2000 2000 /system/bin/sh '" + TMP_DIR + "/grant_perms_shell.sh'",
                        20000);
                if (!unblockOut.contains("UNBLOCK_VERIFIED_OK")) {
                    sendRootCommand("printf 'STATE=FAILED\\nUPDATED=%s\\n' \"$(date +%s)\" > '" + STATE_FILE + "' && chmod 644 '" + STATE_FILE + "'", 5000);
                    return "ERR: 放行或 Checkin 未通过，请检查日志\n" + unblockOut + permsOut;
                }
                sendRootCommand("printf 'STATE=DONE\\nUPDATED=%s\\n' \"$(date +%s)\" > '" + STATE_FILE + "' && chmod 644 '" + STATE_FILE + "'", 5000);
                String acctSnap = snapshotAccountViaShell(true);
                return "UNBLOCK_OK\n" + unblockOut + permsOut + "\nACCOUNT_SNAPSHOT: " + acctSnap;
            } finally {
                if (hb != null) hb.interrupt();
                if (!keepLock) {
                    cleanupLockSilently(true, token);
                }
            }
        }
        if ("restore_full".equals(action)) {
            String chk = sendRootCommand(
                    "echo u:r:shell:s0 > /proc/self/attr/current 2>/dev/null || true; "
                            + "if [ -f /system/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk ] && grep -q 'gms_sys' /proc/self/mountinfo; then echo MOUNTED; else echo UNMOUNTED; fi",
                    10000);
            if (chk.contains("MOUNTED")) {
                return "ALREADY_MOUNTED";
            }
            String token = newLockToken();
            if (!acquireLockDirect(token)) {
                return "BUSY: 已有恢复任务正在运行，请稍候";
            }
            boolean leaveLock = false;
            try {
                sendRootCommand(sync, 10000);
                String m = sendRootCommand(
                        "if [ ! -f '" + GMS_SYS + "/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk' ]; then echo NO_GMS_SYS; exit 0; fi; "
                                + "mount --bind '" + GMS_SYS + "/priv-app' /system/priv-app 2>/dev/null; rc1=$?; "
                                + "mount --bind '" + GMS_SYS + "/permissions' /system/etc/permissions 2>/dev/null; rc2=$?; "
                                + "if [ $rc1 -ne 0 ] || [ $rc2 -ne 0 ]; then echo MOUNT_FAILED rc1=$rc1 rc2=$rc2; exit 0; fi; "
                                + "[ -f /system/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk ] "
                                + "&& [ -f /system/etc/permissions/privapp-permissions-google.xml ] "
                                + "&& grep -q 'gms_sys' /proc/self/mountinfo && echo MOUNT_OK || echo MOUNT_FAILED", 15000);
                if (m.contains("NO_GMS_SYS")) {
                    try { sendRootCommand("printf 'STATE=FAILED\\nUPDATED=%s\\n' \"$(date +%s)\" > '" + STATE_FILE + "' && chmod 644 '" + STATE_FILE + "'", 5000); } catch (Exception ignored) {}
                    return "ERR: 缺少 /data/local/tmp/gms_sys，请先按仓库说明完成初次部署";
                }
                if (!m.contains("MOUNT_OK")) {
                    try { sendRootCommand("printf 'STATE=FAILED\\nUPDATED=%s\\n' \"$(date +%s)\" > '" + STATE_FILE + "' && chmod 644 '" + STATE_FILE + "'", 5000); } catch (Exception ignored) {}
                    return "ERR: 挂载失败: " + m;
                }
                // Restore GMS/GSF app data (dbs + prefs) from ACCOUNT_BACKUP after mount, before rescan.
                // Gate: user must be unlocked; skip (report) otherwise. force-stop releases any live DB handles.
                String appDataRestore = "echo u:r:shell:s0 > /proc/self/attr/current 2>/dev/null || true; "
                        + "/system/bin/am force-stop com.google.android.gms >/dev/null 2>&1; "
                        + "/system/bin/am force-stop com.google.android.gsf >/dev/null 2>&1; "
                        + "if [ -d /data/user/0 ] && [ -r /data/system_ce/0/accounts_ce.db ] && [ -d '" + ACCOUNT_BACKUP + "/gms_databases' ]; then "
                        + "mkdir -p /data/user/0/com.google.android.gms/databases /data/user/0/com.google.android.gms/shared_prefs /data/user/0/com.google.android.gsf/databases; "
                        + "cp -a '" + ACCOUNT_BACKUP + "/gms_databases/.' /data/user/0/com.google.android.gms/databases/ 2>/dev/null; "
                        + "cp -a '" + ACCOUNT_BACKUP + "/gms_shared_prefs/.' /data/user/0/com.google.android.gms/shared_prefs/ 2>/dev/null; "
                        + "cp -a '" + ACCOUNT_BACKUP + "/gsf_databases/.' /data/user/0/com.google.android.gsf/databases/ 2>/dev/null; "
                        + "gu=$(awk '/^com\\.google\\.android\\.gms / {print $2; exit}' /data/system/packages.list 2>/dev/null); "
                        + "gs=$(awk '/^com\\.google\\.android\\.gsf / {print $2; exit}' /data/system/packages.list 2>/dev/null); "
                        + "if [ -z \"$gu\" ] || [ -z \"$gs\" ]; then echo APP_DATA_SKIP_NO_UID; exit 0; fi; "
                        + "chown -R \"$gu:$gu\" /data/user/0/com.google.android.gms/databases /data/user/0/com.google.android.gms/shared_prefs 2>/dev/null; "
                        + "chown -R \"$gs:$gs\" /data/user/0/com.google.android.gsf/databases 2>/dev/null; "
                        + "chcon -R u:object_r:privapp_data_file:s0:c512,c768 /data/user/0/com.google.android.gms/databases /data/user/0/com.google.android.gms/shared_prefs /data/user/0/com.google.android.gsf/databases 2>/dev/null; "
                        + "echo APP_DATA_RESTORED; else echo APP_DATA_SKIP_LOCKED_OR_NO_BACKUP; fi";
                String appRestoreOut = sendRootCommand(appDataRestore, 30000);
                appendHistoryDirect("[RESTORE_FULL]", "appDataRestore=" + (appRestoreOut.trim().isEmpty() ? "(empty)" : appRestoreOut.trim()));
                String launchOut = sendRootCommand(
                        "rm -f '" + POST_LOG + "'; "
                                + "LOCK_HELD=1 LOCK_TOKEN='" + token + "' setsid /system/bin/sh '" + TMP_DIR + "/post_rescan.sh' 'com.dytchem.rodgms/.MainActivity' </dev/null >/dev/null 2>&1 & "
                                + "echo POST_RESCAN_LAUNCHED",
                        10000);
                if (!launchOut.contains("POST_RESCAN_LAUNCHED")) {
                    try { sendRootCommand("printf 'STATE=FAILED\\nUPDATED=%s\\n' \"$(date +%s)\" > '" + STATE_FILE + "' && chmod 644 '" + STATE_FILE + "'", 5000); } catch (Exception ignored) {}
                    return "ERR: 重扫脚本启动未确认";
                }
                // post_rescan.sh now owns the token-matched lease and releases it on exit/failure.
                leaveLock = true;
                return "RESCAN_STARTED";
            } catch (SocketTimeoutException timeout) {
                leaveLock = true;
                return "ERR: 挂载或重扫启动超时；锁保留到租约过期或远端任务自行清理: " + timeout.getMessage();
            } catch (Exception e) {
                try { sendRootCommand("printf 'STATE=FAILED\\nUPDATED=%s\\n' \"$(date +%s)\" > '" + STATE_FILE + "' && chmod 644 '" + STATE_FILE + "'", 5000); } catch (Exception ignored) {}
                return "ERR: " + e.getMessage();
            } finally {
                if (!leaveLock) {
                    cleanupLockSilently(true, token);
                }
            }
        }
        return "ERR: Unknown action " + action;
    }
}
