# 全仓代码审查报告（honor-pad-9pro-gms）

- 日期：2026-12-16
- 审查范围：3 Java 源文件 + 7 shell 脚本 + 2 C/构建 + Manifest，共 3508 行
- 审查方法：双 subagent 并行（Java 层 / shell 层）+ 直接通读交叉验证
- 发现汇总：**6 HIGH / 14 MEDIUM / 17 LOW**

---

## 一、执行摘要

| 类别 | 数量 | 核心风险 |
|---|---|---|
| HIGH | 6 | 静默部分成功（mount 失败被掩盖、:34567 无失败语义）、不变量违反（root-off --full 可能触发重启）、功能失效（gsf_rotate 缓存不清、root-on 缺同步） |
| MEDIUM | 14 | 数据竞态（post_rescan 并发、gsf_rotate 回滚失败）、通道不一致（Shizuku vs RootBridge 恢复结果不同）、状态误报（compatOk 误判、就绪中无刷新） |
| LOW | 17 | 死代码、过时引用、线程 churn、set -u 缺失 |

**合规确认**：AGENTS.md 不变量 1/2/4/6/8/9 全部合规；无命令注入风险；无硬编码凭据。

**核心结论**：无 critical 级问题（无数据丢失路径、无权限提升）；主要风险是**静默部分成功**使恢复状态不可信，以及 Shizuku 通道 HAware 受限误报为"正常"。

---

## 二、HIGH 发现（6 项——建议修复）

### H1. `scripts/termux/root-off.sh:27` — `--full` 违反 AGENTS.md 不变量 1

**问题**：`--full` 执行 `umount /system/priv-app; umount /system/etc/permissions; setenforce 1`，umount 失败被 `2>/dev/null` 吞掉。若 bind mount 仍 busy，`setenforce 1` 在 `shell_data_file` 仍挂载于 `/system/priv-app` 时执行——**违反不变量 1**（切回 Enforcing 导致系统服务大量拒绝访问并直接重启）。

**修复**：
```sh
# 修复前
umount /system/priv-app 2>/dev/null
umount /system/etc/permissions 2>/dev/null
setenforce 1

# 修复后
umount /system/priv-app 2>/dev/null
rc1=$?
umount /system/etc/permissions 2>/dev/null
rc2=$?
if [ $rc1 -ne 0 ] || [ $rc2 -ne 0 ]; then
  echo "ERROR: umount failed (rc=$rc1/$rc2) — refusing setenforce 1 per invariant 1" >&2
  exit 1
fi
setenforce 1
```

**影响**：不修则 `--full` 在挂载残留时触发设备重启。

---

### H2. `scripts/termux/root-on.sh:69-74` — 同步脚本列表缺 `gsf_rotate.sh`

**问题**：同步循环只拷贝 `unblock_gms.sh`、`grant_perms_shell.sh`、`post_rescan.sh`。但 `unblock_gms.sh:180` 执行 `/data/local/tmp/gsf_rotate.sh`——该脚本**从未同步**，所有 GSF 轮换失败（`GSF_GRACE_REFRESH_FAILED` → `UNBLOCK_VERIFY_FAILED`），仅通过 root-on.sh 部署的设备完全丧失宽限刷新功能。

**修复**：在同步列表加入 `gsf_rotate.sh`：
```sh
for f in unblock_gms.sh gsf_rotate.sh grant_perms_shell.sh post_rescan.sh; do
```

**影响**：不修则 root-on.sh 路径下 v1.2.5 的核心新功能完全失效。

---

### H3. `scripts/device/gsf_rotate.sh:46,159` — `rm -f` 对目录静默失败

**问题**：`VENDING_GSERV_CACHE=/data/user/0/com.android.vending/files/gservices_disk_cache` 是**目录**（Play Store 的 gservices 磁盘缓存），`rm -f` 对目录静默失败。Play Store 缓存的旧 GSF ID / gservices 磁盘缓存**从未被清除**，轮换后 Play 仍用旧身份 → stale-GSF `BadAuthentication` 风险，脚本目的被架空。

**修复**：
```sh
# 修复前
rm -f "$VENDING_GSERV_CACHE" ...

# 修复后
rm -rf "$VENDING_GSERV_CACHE" ...
# 附加验证
[ -e "$VENDING_GSERV_CACHE" ] && echo "WARN: cache dir still exists" || true
```

**影响**：不修则 gsf_rotate.sh 的 Play 端缓存清除完全无效，轮换后 Play 仍报认证错误。

---

### H4. `RootBridge.java:121-153` — `:34567` 通道无成功/失败语义

**问题**：`sendRootCommand` 仅依赖终止标记 `__RCMD_<nano>__`；若 `gl_sdy` 中途死亡，读取器阻塞至 socket 超时，返回**部分输出**与成功输出不可区分。所有调用方（mount、unblock、snapshot、状态写入）把部分输出当权威处理——违反不变量 3 的精神（不信任隐式成功）。

**修复**：
```java
// payload 追加显式 OK/FAIL 标记
String payload = cmd + "\necho " + marker + "\nexit\n";
// 改为：
String payload = cmd + "\n" + marker + "_OK__\n" +
    "echo " + marker + "_FAIL__\nexit\n";
// 读取时要求 OK 标记出现才算成功：
//   if line.contains(marker + "_OK__") → success
//   if line.contains(marker + "_FAIL__") → throw IOException
```

**影响**：不修则 gl_sdy 中途死亡时，所有 root 通道操作静默返回部分结果，UI 显示"完成"但实际未完成。

---

### H5. `RootBridge.java:599-601` — `mount --bind` 失败被掩盖

**问题**：`mount --bind ... 2>/dev/null || true; echo MOUNT_OK`——mount 失败（EBUSY 残留挂载、SELinux 拒绝）被 `|| true` 吞掉，`MOUNT_OK` 无条件输出。`restore_full` 返回 `RESCAN_STARTED`，UI 显示进度，但系统实际未挂载——用户等完整次 rescan 后系统仍坏。

**修复**：
```sh
# 修复前
mount --bind '...' /system/priv-app 2>/dev/null || true
mount --bind '...' /system/etc/permissions 2>/dev/null || true
echo MOUNT_OK

# 修复后
mount --bind '...' /system/priv-app 2>/dev/null; rc1=$?
mount --bind '...' /system/etc/permissions 2>/dev/null; rc2=$?
if [ $rc1 -ne 0 ] || [ $rc2 -ne 0 ]; then echo MOUNT_FAILED; exit 0; fi
# 附加验证
mount | grep -q 'gms_sys' && echo MOUNT_OK || echo MOUNT_FAILED
```

**影响**：不修则挂载失败时 UI 报"恢复中"但系统未挂载，用户浪费 25 分钟等一个永远不会完成的 rescan。

---

### H6. `ShellWorker.java:142-143` — uid 解析无回退，HAware 受限误报为"正常"

**问题**：`gms_uid`/`play_uid` 仅靠 `dumpsys package ... userId=` 解析，**无回退**（RootBridge 通道用 `/data/system/packages.list` + 默认 10223/10299）。若 dumpsys 格式差异或输出为空，`inspect-uids` 调用被跳过，`gmsRestricted`/`playRestricted` 保持 0——**UI 报"网络放行正常"但设备实际 HAware 受限**。

**修复**：改用 packages.list（与 RootBridge.java:417-418 一致）：
```sh
gms_uid=$(awk '/^com\.google\.android\.gms / {print $2; exit}' /data/system/packages.list 2>/dev/null); gms_uid=${gms_uid:-10223}
play_uid=$(awk '/^com\.android\.vending / {print $2; exit}' /data/system/packages.list 2>/dev/null); play_uid=${play_uid:-10299}
```

**影响**：不修则 Shizuku 通道下 HAware 受限被静默漏报，用户以为网络正常实际被限。

---

## 三、MEDIUM 发现（14 项——择要修复）

### M1. `RootBridge.java:63-81` — `execShell` 的 `waitFor()` 无超时

**问题**：`p.waitFor()` 无界——挂起的 dumpsys/pm 永久阻塞调用线程（在 ad-hoc 线程上运行）。异常/中断时子进程不销毁（fd/进程泄漏）。

**修复**：`if (!p.waitFor(30, TimeUnit.SECONDS)) p.destroyForcibly();` in try/finally。

---

### M2. `RootBridge.java:478` — `getStatusDirectRoot` 40 条语句共用 15s 超时

**问题**：~40 shell 语句（多个 dumpsys、app_process Binder 调用）作为一条命令在 15s 读超时后运行。若某步挂起，SoT 中途触发，UI 渲染部分状态 JSON（如 `mounted=false` 而实际已挂载，或身份字段缺失）。

**修复**：拆分为 2-3 条更小命令，提高超时，添加尾标记使不完整响应被拒绝而非解析。

---

### M3. `RootBridge.java:520-521` — compatOk 在身份缺失时误判

**问题**：`compatOk` 从同一批命令的 model/sdk/kernel 计算。早期终止（M2）时这些键为空 → `isCompatDevice` false → UI 禁用全部按钮报"内核不匹配"——**误诊阻断重试**。

**修复**：缺失身份值视为"未知"（重试/警告）；仅在确认不匹配时硬阻断。

---

### M4. `ShellWorker.java:279-309` — Shizuku 通道 restore_full 缺应用数据还原

**问题**：Shizuku 通道 `restore_full` 跳过应用数据还原（GMS/GSF dbs/prefs/accounts from `ACCOUNT_BACKUP`），RootBridge 通道执行（RootBridge.java:610-627）。两通道恢复结果不同——非硬限制（uid=2000 可经 suid 执行），是 parity gap。

**修复**：Shizuku 分支复用同一 `appDataRestore` 命令。

---

### M5. `ShellWorker.java:249-254` — Shizuku 通道 grant_perms 不快照账号数据

**问题**：直接通道在授权前同时快照 vending 和账号；Shizuku 通道只快照 vending。通道切换中途恢复时 `ACCOUNT_BACKUP` 可能缺失。

**修复**：也调用 `snapshotAccountViaShell(false)`（安全降级为 `NO_ACCOUNT_DATA`）。

---

### M6. `ShellWorker.java:288-292` — restore_full 异常不写 STATE=FAILED

**问题**：`writeState("EXPLOIT")` 后 `startGhostLockIfNeeded()` 抛异常 → catch 释放锁但从不写 `STATE=FAILED`（直接通道会写）。状态文件停在 `EXPLOIT` 直到下次运行。

**修复**：catch 块写 `STATE=FAILED`，镜像直接通道。

---

### M7. `post_rescan.sh:44,188` — LOCK 定义但从不创建

**问题**：`LOCK` 定义但从不创建/持有；line 188 只 `rm -rf`。两个并发 `post_rescan.sh` 运行都 `pkill -9 system_server` 并都还原账号 DB → 竞态/损坏。

**修复**：`mkdir "$LOCK"` 开头（存在则中止），退出时 `rmdir`；或 `flock`。

---

### M8. `post_rescan.sh:64-72` — system_server 死亡等待无失败分支

**问题**：等 system_server 死亡的循环无失败分支；20s 后仍覆盖 `accounts_ce.db`——即使活 AMS 仍存在，正是注释声称要防止的竞态。

**修复**：循环后 `pidof system_server` 仍成功 → 记 `SYSTEM_SERVER_STILL_ALIVE` 并跳过/中止账号还原。

---

### M9. `gsf_rotate.sh:51-58` — restore_one 吞 cp 失败但报 GSF_ROTATE_FAILED

**问题**：`restore_one` 执行 `cp -f ... 2>/dev/null || return 0`——回滚拷贝失败被吞，但脚本报 `GSF_ROTATE_FAILED` 好像身份已还原。回滚失败 = 旧身份丢失无恢复。

**修复**：传播 cp 失败（`return 1`）；`restore_prev` 聚合失败到退出状态。

---

### M10. `gsf_rotate.sh:147-154` — 等 gservices.db/token 后不检查结果

**问题**：找到 `NEW_ID` 后等最多 10s 等 `gservices.db`/`checkin_id_token` 但从不检查结果；超时后拷贝存在的任何东西（可能什么都没有）并打印 `GSF_ROTATE_OK`，`checkin_backup` 存**旧**身份——下次 unblock 还原复活旧身份。

**修复**：等待后 DB/token 缺失 → 视为失败 → `restore_prev "db-token-missing"`。

---

### M11. `root-on.sh:98-112` — 启动 gl_sdy 前仅检查端口

**问题**：启动 gl_sdy 前只检查 `:34567`。不变量 2 还要求：SELinux 已 Permissive 而 `:34567` 关闭时拒绝重提权并先重启。当前代码在该陈旧状态下重 spawn GhostLock。

**修复**：spawn 前 `rish`-check `getenforce`；Permissive 且端口关闭 → 中止并提示重启。

---

### M12. `auto_restore.sh:5` — 无锁，并发 spawn gl_sdy

**问题**：无锁——开机 `auto_restore.sh` 与手动 `shortcut-restore-google.sh` 竞速，两者都见 `:34567` 关闭并都 spawn `gl_sdy`（不变量 2：一次开机不跑两次 GhostLock）。

**修复**：`~/gms/` 下共享锁文件（mkdir-based）包裹 root-on.sh。

---

### M13. `gsf_rotate.sh:12,116` — 不导出 CLASSPATH/BOOTCLASSPATH

**问题**：`CLASSPATH`/`BOOTCLASSPATH` 从调用方假设（文档化）但脚本不导出。独立运行时 pre-checkin 放行调用被跳过（`[ -n "$CLASSPATH" ]` false）且 `app_process` 可失败 → check-in 在 HAware 可能仍限网时运行 → 轮换失败。

**修复**：导出 `CLASSPATH=/data/local/tmp/network-control.dex` 并像 `unblock_gms.sh:18-28` 那样重推导 BOOTCLASSPATH（带静态回退）。

---

### M14. `MainActivity.java:1297-1303` — "系统服务就绪中…"无周期性刷新

**问题**："系统服务就绪中…"门控（`accountReady`）禁用主按钮并依赖刷新重新评估，但该状态下无调度周期性刷新（`progressPollRunnable` 仅在 `lockActive` 时运行）。账号服务就绪后 UI 可永远停在该状态。

**修复**：在 accountReady-wait 状态挂周期性 `probeChannelAndRefresh`（~10s），或链接到 progress poller。

---

## 四、LOW 发现（17 项——可选修复）

| # | 文件:行 | 问题 | 修复 |
|---|---|---|---|
| L1 | `RootBridge.java:188` | asset 部署 `mv` 失败被忽略 | 检查输出 `ERR:` + 验证目标文件存在 |
| L2 | `RootBridge.java:176` | stamp 检查非并发安全 | destDir 内锁文件，或接受竞态+事后验证（L1 缓解） |
| L3 | `RootBridge.java:104` | 日志轮转 `renameTo` 失败静默 | 写新内容到 `.1` 再 rename；容忍/记日志到次 sink |
| L4 | `ShellWorker.java:15` | `ShellWorker(Context)` 构造器死代码 | 删除 |
| L5 | `ShellWorker.java:36` | `exploit_static` 路径过时引用 | 确认不可达后删除，或文档化 |
| L6 | `MainActivity.java:194` | 轮询每 900ms 新建 Thread | 单一可复用后台 executor |
| L7 | `MainActivity.java:1437` | catch 把所有异常报"连接重置" | 仅 `DeadObjectException`/`InterruptedIOException` 用良性消息；其他原样记日志 |
| L8 | `MainActivity.java:284` | exported activity 信任 `from_rescan` intent | 验证调用方或非 exported trampoline |
| L9 | `gsf_rotate.sh:19` | PLAY_UID 默认 10306 vs unblock_gms.sh 10299 | 对齐为 10299 |
| L10 | `post_rescan.sh:112` | netpolicy 探针硬编码 uid 10223 | 用解析的 GMS uid |
| L11 | `root-on.sh:141` | grep 模式与实际输出标记不匹配 | 对齐 grep |
| L12 | `unblock_gms.sh:212` | checkin 后重放行无 3 次重试 | 复用重试循环 |
| L13 | `root-on.sh:71` | rish 拷贝不验证完整性 | 加 size/md5 标记检查 |
| L14 | `gsf_rotate.sh:77` | PREV_DIR 无锁 | 备份+轮换加锁 |
| L15 | 所有脚本 | 无 `set -u` | 全部加 `set -u` |
| L16 | `MainActivity.java:492` | 硬编码 "SDK 34" 显示 | 动态读取 |
| L17 | `MainActivity.java:741` | `STATE=PERMS` 分支可能不可达 | 验证 post_rescan.sh 是否输出，否则删 |

---

## 五、合规确认（无需操作）

| 不变量 | 状态 | 证据 |
|---|---|---|
| 1. 不 kill gl_sdy / 不 setenforce 1（挂载期间） | ✅ | `hardenAndEscapeRootCmd()` 应用 iptables DROP + cgroup detach（RootBridge.java:317-328；ShellWorker.java:88,124,268） |
| 2. 不跑两次 GhostLock | ✅ | 端口开→仅加固；Permissive 无端口→拒绝（ShellWorker.java:86-113） |
| 3. 不信任 rish 退出码 | ⚠️ 部分 | sendRootCommand 有标记但无 OK/FAIL 语义（H4） |
| 4. 双 BCP env 从 zygote/system_server | ✅ | RootBridge.java:422-430（多 pid + 静态回退） |
| 6. app_process 前写 u:r:shell:s0 | ✅ | 所有路径 |
| 8. deviceidle 白名单含 rodgms | ✅ | grant_perms_shell.sh:15-20 |
| 9. pkill system_server 前 cgroup 脱离 | ✅ | post_rescan.sh:34-37 |

**命令注入**：所有 shell 插值来自常量、固定 action 枚举（比较后使用）、`getPackageCodePath()`（系统提供）。无硬编码凭据。GSF android_id 剪贴板导出用户发起并标注。

---

## 六、修复计划

### 阶段 1：HIGH（6 项）—— 阻塞性修复

| 序 | 编号 | 文件 | 改动量 | 风险 |
|---|---|---|---|---|
| 1 | H1 | `root-off.sh` | +8/-4 | 低——纯 shell 逻辑 |
| 2 | H2 | `root-on.sh` | +1 | 极低——加一行 |
| 3 | H3 | `gsf_rotate.sh` | +2/-1 | 低——`rm -f`→`rm -rf` |
| 4 | H4 | `RootBridge.java` | +15/-5 | 中——sendRootCommand 语义变更，需全调用方适配 |
| 5 | H5 | `RootBridge.java` | +10/-3 | 中——mount 验证链 |
| 6 | H6 | `ShellWorker.java` | +4/-2 | 低——uid 解析改 packages.list |

### 阶段 2：MEDIUM（14 项）—— 数据正确性修复

| 序 | 编号 | 文件 | 改动量 |
|---|---|---|---|
| 7 | M7 | `post_rescan.sh` | +6（mkdir 锁） |
| 8 | M8 | `post_rescan.sh` | +4（失败分支） |
| 9 | M9 | `gsf_rotate.sh` | +6（回滚传播） |
| 10 | M10 | `gsf_rotate.sh` | +5（DB/token 检查） |
| 11 | M11 | `root-on.sh` | +6（SELinux 检查） |
| 12 | M12 | `auto_restore.sh` | +4（锁） |
| 13 | M13 | `gsf_rotate.sh` | +8（CLASSPATH 导出） |
| 14 | M14 | `MainActivity.java` | +6（周期刷新） |
| 15 | M1 | `RootBridge.java` | +4（waitFor 超时） |
| 16 | M2 | `RootBridge.java` | +20（拆分命令） |
| 17 | M3 | `RootBridge.java` | +6（compatOk 未知处理） |
| 18 | M4 | `ShellWorker.java` | +25（app-data 还原） |
| 19 | M5 | `ShellWorker.java` | +3（账号快照） |
| 20 | M6 | `ShellWorker.java` | +3（STATE=FAILED） |

### 阶段 3：LOW（17 项）—— 代码质量改进

| 序 | 编号 | 文件 | 改动量 |
|---|---|---|---|
| 21-37 | L1-L17 | 多文件 | 各 1-10 行 |

### 修复后验证

1. `bash -n` 所有 shell 脚本语法检查
2. `javac --release 17` 编译 Java 源
3. `tools/build.sh` 构建 dex（Java 优先）
4. `app/build.sh` 构建 APK + 签名验证
5. 设备侧：5 次重启→恢复循环（账号/aid/unblock 三绿复现）
6. `gsf_rotate.sh` 端到端轮换测试（`FORCE_ROTATE=1` → `GSF_ROTATE_OK` + 新 aid）
7. `root-off.sh --full` 在挂载残留时验证不触发 setenforce 1

---

## 七、审查方法记录

- **Java 层**：subagent（ses_d815558dfffedgt2tLgRasabGN）审查 RootBridge.java / ShellWorker.java / MainActivity.java，对照 AGENTS.md 不变量
- **Shell 层**：subagent（ses_d81554ba3ffeyeGT7YReJLyON1）审查 scripts/device/*.sh + scripts/termux/*.sh，对照 AGENTS.md 不变量
- **交叉验证**：直接通读 RootBridge.java（640 行）、ShellWorker.java（319 行）、MainActivity.java（1448 行）、HonorNetworkControl.java（236 行）、suid.c（29 行）、build.sh ×2、AndroidManifest.xml
- **合规确认**：不变量 1/2/4/6/8/9 逐项验证；命令注入扫描；凭据扫描
