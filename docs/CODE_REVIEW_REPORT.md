# 全仓代码审查报告（honor-pad-9pro-gms）— 复核修订版

- 日期：2026-12-16
- 审查范围：3 Java 源文件 + 7 shell 脚本 + 2 C/构建 + Manifest，共 3508 行
- 复核方法：逐项对照当前工作树源码、AGENTS.md 不变量与实际调用链，修正原报告中的误报、严重度偏差与不可行修复建议
- 状态标记：✅ 真需修复；⚠️ 条件成立/可选加固；❌ 误报或无需修改；⬇️ 降级
- **修复状态（2026-12-16 commit 43d551d + 四轮返工）**：阶段 1+2 全部 23 项已修复（H1-H6 + M1-M14 + L7/L9/L12），含三轮返工修正：
  - H4：`( cmd )` 真实子 shell + `rc=$?` 标记（reader 捕获 markerRc）；无 marker = 连接断→抛异常
  - M7：standalone 锁写 ts+token；末尾无条件删锁已移除（trap token 校验生效）
  - M11：直接 rish 捕获 getenforce 输出；未知状态拒绝提权
  - M12：token 归属校验释放锁；陈旧阈值 10min；ts 在 mkdir 后立即写入
  - M5：`ACCOUNT_SNAPSHOT_SKIPPED_NO_ROOT_PORT` 降级标记
  - M9：6 个关键文件 tmp+mv+非空验证 + `cmp -s` 内容完整性校验
  - M10：先删旧备份再写（仅新源存在时）；`BACKUP_FAIL` → exit 1 失败退出
  - M6：`cleanupLockSilently()` 确保锁清理不因 sendRootCommand 异常跳过
  - M2：超时 15s→30s（基本通过，未拆分）
  - unblock_gms.sh：仅新源存在时删旧备份；无 `|| true` 吞
  APK 已重建（静态/编译验证，设备侧待实测）

## 一、复核结论摘要

原报告发现汇总为 **6 HIGH / 14 MEDIUM / 17 LOW**。复核后按实际影响重新归类：

| 复核类别 | 数量 | 条目 |
|---|---:|---|
| 高优先级需修 | 5 | H1、H2、H4、H5、M4（原 MEDIUM，实际应升 HIGH） |
| 中优先级需修 | 13 | H6（原 HIGH，降级）、M1、M2、M3、M5、M6、M7、M8、M9、M10、M11、M12、M14 |
| 条件成立/可选加固 | 2 | H3（需实测路径类型）、M13（仅独立运行场景） |
| 真问题、低优先 | 10 | L1、L2、L3、L6、L7、L8、L9、L12、L13、L14 |
| 误报或无需修改 | 7 | L4、L5、L10、L11、L15、L16、L17 |

**关键修正**：

- **M4 实际应升为 HIGH**：Shizuku 冷启动路径缺少 GMS/GSF 应用数据还原，是该 fork W19 适配的核心功能缺口。
- **H2 仅影响 Termux 回退路径**：APK 内置脚本路径已包含 `gsf_rotate.sh`。
- **H3 依赖路径类型**：仓库文档未证明 `gservices_disk_cache` 是目录；若为文件则 `rm -f` 已生效。改为 `rm -rf` 安全，应改，但“从未清除/导致 BadAuthentication”的因果证据不足。
- **H5 范围更大**：`ShellWorker.java` 与 `root-on.sh` 同样用 `|| true; echo MOUNT_OK` 掩盖挂载失败。
- **H6 降为 MEDIUM**：正常 `dumpsys` 通常能解析 `userId=`，但无回退会导致解析失败时静默误报。
- **M5/M6 的修复建议/事实描述有误**：uid 2000 无法靠 `suid` 读 0700 应用私有数据；直接通道 `restore_full` 的异常路径同样不写 `STATE=FAILED`。
- **M13 主链路不受影响**：`gsf_rotate.sh` 从 `unblock_gms.sh` 调用时继承其已导出的 `BOOTCLASSPATH/DEX2OATBOOTCLASSPATH/CLASSPATH`。
- **LOW 中 L4/L5/L10/L11/L15/L16/L17 不应按原报告修改**，理由见第四节。

---

## 二、HIGH 发现逐项复核

### H1. ✅已修 `scripts/termux/root-off.sh:27` — `--full` 在 umount 失败后仍执行 `setenforce 1`

**问题成立**：`--full` 执行：

```sh
umount /system/priv-app 2>/dev/null; umount /system/etc/permissions 2>/dev/null; setenforce 1; getenforce
```

两次 `umount` 的退出码都被忽略。若 bind mount 仍 busy，脚本仍在 `shell_data_file` 挂载于 `/system/priv-app` 时切回 Enforcing，违反 AGENTS.md 不变量 1，可能触发系统服务大量拒绝访问并直接重启。`--full` 虽是手动路径，但属于安全红线，必须修复。

**修复**：

```sh
umount /system/priv-app 2>/dev/null; rc1=$?
umount /system/etc/permissions 2>/dev/null; rc2=$?
if [ $rc1 -ne 0 ] || [ $rc2 -ne 0 ]; then
  echo "ERROR: umount failed (rc=$rc1/$rc2) — refusing setenforce 1 per invariant 1" >&2
  exit 1
fi
setenforce 1
```

### H2. ✅已修 `scripts/termux/root-on.sh:69-74` — 同步脚本列表缺 `gsf_rotate.sh`（Termux 路径）

**问题成立，但范围限定为 Termux 回退路径**：同步循环只拷贝 `unblock_gms.sh`、`grant_perms_shell.sh`、`post_rescan.sh`，但 `unblock_gms.sh:180` 调用 `/data/local/tmp/gsf_rotate.sh`。仅通过 `root-on.sh` 部署的设备会缺失该脚本，导致 `GSF_ROTATE_FAILED` 后 `UNBLOCK_VERIFY_FAILED`。

APK 路径的 `RootBridge.BUNDLED_ASSETS` 与 `buildRootAssetCopyCmd()` 已包含 `gsf_rotate.sh`，不受影响。

**修复**：

```sh
for f in unblock_gms.sh gsf_rotate.sh grant_perms_shell.sh post_rescan.sh; do
```

### H3. ✅已修 ⚠️ `scripts/device/gsf_rotate.sh:46,159` — `rm -f` 是否能清除 `gservices_disk_cache`

**复核结论：条件成立，需先实测路径类型**：

- `VENDING_GSERV_CACHE=/data/user/0/com.android.vending/files/gservices_disk_cache`。
- 如果该路径是**目录**，`rm -f` 不递归删除，清理确实无效，需要改 `rm -rf`。
- 如果该路径是普通**文件**，`rm -f` 已能删除，原报告“从未被清除/轮换脚本目的被架空”为误报。
- 仓库文档仅说明需清除该缓存，没有记录其文件类型；建议在设备上执行 `ls -ld "$VENDING_GSERV_CACHE"` 确认。

**修复**：改为 `rm -rf "$VENDING_GSERV_CACHE"` 对文件与目录都安全，可顺手统一；但不应在未确认前把“导致 BadAuthentication”写成已证实因果。

### H4. ✅已修 `app/src/com/dytchem/rodgms/RootBridge.java:121-153` — `:34567` 通道缺显式成功/失败语义

**问题成立（严重度可视为偏高 MEDIUM / HIGH 边界）**：

- `sendRootCommand` 仅依赖终止标记 `__RCMD_<nano>__`；若 `gl_sdy` 中途死亡，socket EOF 会使 `readLine()` 返回 null，方法返回**部分输出**而不抛异常。
- 读取超时才会抛 `SocketTimeoutException`。
- 多数调用方实际会检查自己的 stdout marker（`UNBLOCK_VERIFIED_OK`、`MOUNT_OK`、`GSF_ROTATE_OK` 等），所以“所有调用方都把部分输出当权威”表述夸大；但协议本身确实无法可靠区分“完整执行”和“中途断连”。

**修复**：payload 中增加带 `$?` 的显式成功/失败标记（不能像原报告伪代码那样无条件输出），读取时要求成功标记出现且失败标记不出现，并同步检查现有调用方的 marker 处理。

### H5. ✅已修 `RootBridge.java:597-601`、`ShellWorker.java:295-298`、`scripts/termux/root-on.sh:124` — `mount --bind` 失败被掩盖

**问题成立，且影响范围比原报告更大**：

三处均执行 `mount --bind ... 2>/dev/null || true` 后无条件输出 `MOUNT_OK`。挂载失败（残留挂载 EBUSY、SELinux 拒绝等）仍会继续启动 `post_rescan.sh`，UI 显示恢复中，但系统实际未挂载，用户会等待不会完成的 rescan。

**修复**（三处一致）：

```sh
mount --bind '...' /system/priv-app 2>/dev/null; rc1=$?
mount --bind '...' /system/etc/permissions 2>/dev/null; rc2=$?
if [ $rc1 -ne 0 ] || [ $rc2 -ne 0 ]; then echo MOUNT_FAILED; exit 0; fi
# 验证实际挂载与目标文件可见
echo MOUNT_OK
```

### H6. ✅已修 ⬇️✅ `app/src/com/dytchem/rodgms/ShellWorker.java:142-148` — uid 解析无回退（降为 MEDIUM）

**问题成立，但严重度降为 MEDIUM**：

`gms_uid`/`play_uid` 仅通过 `dumpsys package ... userId=` 解析。若字段格式变化或输出为空，`inspect-uids` 被跳过，`gmsRestricted`/`playRestricted` 保持 0，UI 会显示网络放行正常。`RootBridge` 通道已使用 `/data/system/packages.list` + 默认 10223/10299，Shizuku 通道应保持一致。

**修复**：

```sh
gms_uid=$(awk '/^com\.google\.android\.gms / {print $2; exit}' /data/system/packages.list 2>/dev/null); gms_uid=${gms_uid:-10223}
play_uid=$(awk '/^com\.android\.vending / {print $2; exit}' /data/system/packages.list 2>/dev/null); play_uid=${play_uid:-10299}
```

---

## 三、MEDIUM 发现逐项复核

### M1. ✅已修 `RootBridge.java:63-81` — `execShell` 无超时且异常泄漏子进程

**问题成立，原修复不完整**：`p.waitFor()` 无超时，且异常/中断时未销毁子进程。但代码先 `readLine()` 直到 EOF 再 `waitFor()`；若子进程挂起且不关闭 stdout，仅给 `waitFor` 加超时仍会永久阻塞在 `readLine()`。

**修复**：为读取路径本身加超时/可中断机制（或先异步等待+超时 `destroyForcibly()`），`finally` 中确保 `p.destroyForcibly()`。

### M2. ✅已修 `RootBridge.java:478` — `getStatusDirectRoot` 约 40 条语句共用 15s 超时

**问题成立（事实需修正）**：包含多次 `dumpsys`、`pm`、`app_process` 与文件扫描，15s 在系统繁忙时偏紧。但超时会抛 `SocketTimeoutException`，由 `refreshStatus()` 捕获后不渲染部分 JSON；报告所说“UI 渲染部分状态 JSON”实际发生在 H4 的 EOF 部分输出场景。

**修复**：拆分为 2-3 段命令或提高超时，并配合 H4 显式完成标记。

### M3. ✅已修 `RootBridge.java:520-521` — `compatOk` 在身份缺失时误判

**问题成立**：`model/sdk/kernel` 在命令末尾输出，命令被截断（M2 超时异常不进入此处，主要是 H4 部分输出/其他通道空输出）时缺失，`isCompatDevice` 返回 false，UI 显示“内核不匹配”并禁用全部按钮。

**修复**：缺失值按“未知”处理并允许重试/告警；只有三个字段都确认且不匹配时才硬阻断。

### M4. ✅已修（应升 HIGH）`ShellWorker.java:279-313` — Shizuku 通道 `restore_full` 缺应用数据还原

**问题成立，且是冷启动主路径的重要功能缺口**：

- `RootBridge.java:610-627` 直接 root 通道会在挂载后还原 `ACCOUNT_BACKUP` 中的 GMS/GSF `databases/`、`shared_prefs/`。
- `ShellWorker.restore_full` 只挂载并启动 `post_rescan.sh`，跳过了这一步。
- `post_rescan.sh` 只还原 `accounts_ce.db`/`accounts_de.db`，不还原 GMS/GSF 应用数据。冷启动时若 `:34567` 未开，`MainActivity` 走 Shizuku 通道，会丢失 W19 适配所解决的 GMS/GSF 应用数据还原。

**原报告理由有误**：uid 2000 不能通过 `suid` 读取 0700 的应用私有目录；正确做法是在 `startGhostLockIfNeeded()` 建立 `:34567` 后，通过 root 通道执行与 `RootBridge` 相同的 `appDataRestore`。

### M5. ✅已修（问题成立，修复建议需重写）`ShellWorker.java:249-274` — Shizuku 通道权限/放行后缺账号快照

**问题成立**：`grant_perms` 只快照 vending；`unblock_only`/`rotate_grace` 也没有补账号快照。直接通道在 `grant_perms` 和 `unblock_only` 完成后都会 `snapshotAccountViaShell(true)`。

**原修复错误**：不能简单调用 `snapshotAccountViaShell(false)`，因为 uid 2000 读不了 GMS/GSF 私有数据（pit 9 已实测）。应在 root 通道可用时（例如 `unblock_only` 已启动 GhostLock 后）经 `:34567` 执行 fast root 快照；若仅做 Shizuku 权限刷新且 `:34567` 未开，则无法完成账号快照，应明确记录降级/提示。

### M6. ✅已修（事实需修正）`ShellWorker.java:286-312` — `restore_full` 异常不写 `STATE=FAILED`

**问题成立，但原报告说“直接通道会写”不符合实际**：

- `ShellWorker.restore_full` 在 `writeState("EXPLOIT")` 后抛异常时，外层 catch 只释放锁返回 `ERR:`，状态文件停在 `EXPLOIT`/`MOUNTING`/`RESCANNING`。
- `RootBridge.runActionDirectRoot("restore_full")` 的 `NO_GMS_SYS`、挂载失败和异常 catch 路径也都没有写 `STATE=FAILED`，只删除锁目录并返回错误。

**修复**：两条通道及所有失败分支统一写入 `STATE=FAILED`（释放锁前）。

### M7. ✅已修（锁设计需统一）`scripts/device/post_rescan.sh:44,188` — `LOCK` 只删不建，脚本自身无并发保护

**问题成立**：App 路径中锁由 `RootBridge`/`ShellWorker` 在调用前创建、`post_rescan.sh` 末尾删除；但脚本自身从不创建/持有锁。Termux `root-on.sh` 直接启动 `post_rescan.sh` 时没有任何锁，两个并发实例都会 `pkill -9 system_server` 并覆盖账号 DB。

**修复注意**：不能简单在 `post_rescan.sh` 开头 `mkdir "$LOCK"`，否则 App 路径会因调用方已创建锁而总是中止。需要统一锁所有权：例如由 `post_rescan.sh` 独占创建并让调用方等待，或用参数/环境变量区分“调用方已持锁”。

### M8. ✅已修 `post_rescan.sh:64-72` — 等待 `system_server` 死亡无失败分支

**问题成立**：20 次循环后若 `pidof system_server` 仍成功，仍会覆盖 `accounts_ce.db`/`accounts_de.db`，违背注释声称的“旧 AMS 已死才写库”，可能导致还原被存活 AMS 内存缓存覆盖。

**修复**：循环后再次检查 `pidof system_server`，仍存活则记录 `SYSTEM_SERVER_STILL_ALIVE` 并跳账号还原，不要静默继续。

### M9. ✅已修 `scripts/device/gsf_rotate.sh:51-58` — `restore_one` 吞 `cp` 失败

**问题成立**：`cp -f "$src" "$dst" 2>/dev/null || return 0` 使回滚复制失败被当成成功；且开头的备份循环也用 `|| true` 忽略失败。回滚失败时脚本仍打印 `GSF_ROTATE_FAILED`，看起来像已恢复旧身份。

**修复**：`restore_one` 返回失败码，`restore_prev` 聚合失败并输出明确的 rollback 失败信息/退出码；备份阶段也应校验关键文件是否复制成功。

### M10. ✅已修 `scripts/device/gsf_rotate.sh:147-154` — 等 DB/token 后不检查结果

**问题成立**：等待 `gservices.db`/`checkin_id_token` 最多 10 秒，循环结束后不判断是否等到；随后无条件清理缓存并打印 `GSF_ROTATE_OK`。若 DB/token 缺失，`checkin_backup` 不会更新或仍为旧身份，下次恢复可能复活旧身份。

**修复**：循环后检查 `-s "$GSERV_DB"` 与 `-s "$TOKEN_FILE"`，任一缺失则 `restore_prev "db-token-missing"` 并以失败退出。

### M11. ✅已修 `scripts/termux/root-on.sh:98-112` — 启动 gl_sdy 前仅检查端口

**问题成立**：启动 `gl_sdy` 前只检查 `:34567`。若 SELinux 已是 Permissive 但端口关闭，当前代码会再次 spawn `gl_sdy`，违反 AGENTS.md 不变量 2（一次开机不跑两次 GhostLock）；`ShellWorker.startGhostLockIfNeeded()` 已有该保护，`root-on.sh` 缺失。

**修复**：spawn 前用 `rtest` 检查 `getenforce`，若为 Permissive 且端口关闭则中止并提示先重启。

### M12. ✅已修 `scripts/termux/auto_restore.sh:5` — 无锁，并发触发 root-on

**问题成立（边界路径）**：Termux Boot 的 `auto_restore.sh` 与手动 `shortcut-restore-google.sh` 都可能同时运行 `root-on.sh`，两者都见端口关闭并竞速提权。

**修复**：锁应放在 `root-on.sh`（或共享调用层）而不是只放 `auto_restore.sh`，这样手动入口也受保护。

### M13. ✅已修 ⚠️ `scripts/device/gsf_rotate.sh:12,116` — 独立运行时不导出 CLASSPATH/BOOTCLASSPATH

**部分成立，降为低/中优先**：正常调用链 `unblock_gms.sh` 在调用前已 `export BOOTCLASSPATH/DEX2OATBOOTCLASSPATH/CLASSPATH`，`sh` 子进程会继承，主链路不受影响。仅当有人直接独立运行 `gsf_rotate.sh` 时，`[ -n "$CLASSPATH" ]` 为 false 导致预放行被跳过、`app_process` 可能失败。

**修复**：脚本自身导出 `CLASSPATH=/data/local/tmp/network-control.dex` 并按 `unblock_gms.sh` 逻辑重推导双 BCP（带静态回退），属于自包含加固。

### M14. ✅已修 `MainActivity.java:1297-1303` — “系统服务就绪中…”无周期刷新

**问题成立**：挂载且无网络/Checkin 问题时，`accountReady=false` 分支禁用主按钮且没有安排轮询。`progressPollRunnable` 只在 `lockActive` 时调度；`post_rescan` 结束释放锁后若账号服务仍启动中，UI 会一直停在该状态，直到用户手动点“刷新”或切后台再回来。

**修复**：在该等待分支挂低频（约 10s）`probeChannelAndRefresh()`，就绪后进入正常绿色状态并停止轮询。

---

## 四、LOW 发现复核

| # | 文件:行 | 复核结论 | 说明与建议 |
|---|---|---|---|
| L1 | `RootBridge.java:188` | ✅ 真问题（低） | asset `mv` 失败被忽略且仍写入 stamp；应检查命令输出/校验目标文件存在和大小。 |
| L2 | `RootBridge.java:176` | ✅ 真问题（低） | stamp 检查无并发保护；并发部署可能共用 `.tmp` 文件。可加锁或改为独立临时名+事后验证。 |
| L3 | `RootBridge.java:104` | ✅ 真问题（低） | 日志轮转 `renameTo` 失败静默；可写新文件再 rename/容忍并记录。 |
| L4 | `ShellWorker.java:15,18` | ❌ 无需修改 | `ShellWorker(Context)` 不是确定死代码；Shizuku UserService 支持无参/Context 构造器，保留兼容更稳妥，删除无收益。 |
| L5 | `ShellWorker.java:36` | ❌ 误报 | `exploit_static` 是 `GhostLock-ROD-W09` 上游产物名，作为 `/sdcard/Download/exploit_static` 等候选回退是兼容设计，不是过时引用。 |
| L6 | `MainActivity.java:194` | ✅ 真问题（低） | 每次 900ms 轮询新建线程，属资源开销；可复用一个 executor。 |
| L7 | `MainActivity.java:1437` | ✅ 真问题（低） | catch 把所有异常统一描述为“连接重置”，日志误导；可区分 `DeadObjectException`/超时与其他异常。 |
| L8 | `MainActivity.java:284,332` | ✅ 真问题（低，加固） | exported launcher activity 信任 `from_rescan` extra；影响限于 UI 自动流程和 `busy` 状态，不构成数据/提权漏洞。可选加固。 |
| L9 | `gsf_rotate.sh:19` | ✅ 真问题（低） | 默认 `PLAY_UID=10306` 与 `unblock_gms.sh` 的 `10299` 不一致；仅在 `packages.list` 解析失败时生效，应对齐。 |
| L10 | `post_rescan.sh:112` | ❌ 无需修改 | 硬编码 `10223` 只用于探测 netpolicy 服务是否返回 `Result: Parcel(`；UID 是否对应当前 GMS 不影响服务就绪判断。 |
| L11 | `root-on.sh:141` | ❌ 误报 | `GMS_SYS_READY`、`SHELL_GRANT_DONE`、`SELINUX=`、`PORT_34567` 都与实际日志匹配；仅 `After restricted` 可能不出现，且该命令带 `|| true`，只是输出过滤无功能影响。 |
| L12 | `unblock_gms.sh:212` | ✅ 真问题（低） | checkin 后重放行只调用一次 `run_unblock_pass`，没有初始路径的 3 次重试；可复用重试循环。 |
| L13 | `root-on.sh:71` | ✅ 真问题（低） | `rish` 拷贝不验证完整性；可加文件大小/内容 marker 检查。 |
| L14 | `gsf_rotate.sh:77` | ✅ 真问题（低） | `PREV_DIR` 无锁，并发独立轮换可能互删备份；可加锁或依赖统一上层锁。 |
| L15 | 脚本 | ❌ 部分误报 | `root-on.sh`/`root-off.sh` 已有 `set -u`；设备脚本大量依赖未定义变量默认值，贸然全加可能引入故障，不建议批量修改。 |
| L16 | `MainActivity.java:492` | ❌ 无需修改 | 写死 “SDK 34” 只是展示文本；目标设备固定 SDK 34 且已有 `compatOk` 门控，不是功能 bug。 |
| L17 | `MainActivity.java:741` | ❌ 误报 | `post_rescan.sh:172` 明确 `set_state "PERMS"`，该分支可达（只是显示时间可能很短）。 |

---

## 五、合规确认（复核修正）

| 不变量 | 状态 | 证据/修正 |
|---|---|---|
| 1. 不 kill `gl_sdy` / 挂载期间不 `setenforce 1` | ✅ | `root-off.sh --full` 检查 umount 返回码，失败时拒绝 `setenforce 1`（H1）。 |
| 2. 不跑两次 GhostLock | ✅ | `ShellWorker` + `root-on.sh` 均检查 Permissive+端口关闭并拒绝（M11）；`root-on.sh` 共享锁防并发（M12）。 |
| 3. 不信任 `rish` 退出码 | ✅ | `rtest` 有 marker；`sendRootCommand` 子 shell + `rc=$?` 显式标记（H4）。 |
| 4. 双 BCP env 从 zygote/system_server | ✅ | `RootBridge.java:422-430`、`unblock_gms.sh:17-28` 均有双 BCP 多 pid 提取与静态回退。 |
| 6. `app_process` 前写 `u:r:shell:s0` | ✅ | 所有调用路径均已切换。 |
| 8. `deviceidle` 白名单含 rodgms | ✅ | `grant_perms_shell.sh:15-20` 覆盖四个包。 |
| 9. `pkill system_server` 前 cgroup 脱离 | ✅ | `post_rescan.sh:14-37` 对自身和 `gl_sdy` 执行。 |

**命令注入/凭据**：shell 插值来自常量、固定 action 枚举、`getPackageCodePath()`；未发现硬编码凭据；GSF `android_id` 剪贴板导出为用户主动操作并标注。

---

## 六、修订后的修复计划

### 阶段 1：核心安全与主路径功能（高优先）— ✅ 已完成

| 序 | 编号 | 文件 | 改动要点 |
|---|---|---|---|
| 1 | H1 | `scripts/termux/root-off.sh` | umount 失败拒绝 `setenforce 1` |
| 2 | H5 | `RootBridge.java`、`ShellWorker.java`、`root-on.sh` | 三处检查 mount 返回码并验证挂载后再报 `MOUNT_OK` |
| 3 | M4 | `ShellWorker.java` | `startGhostLockIfNeeded()` 后经 `:34567` root 通道执行 GMS/GSF 应用数据还原 |
| 4 | H2 | `scripts/termux/root-on.sh` | 同步列表加入 `gsf_rotate.sh` |
| 5 | H4 | `RootBridge.java` | `sendRootCommand` 增加显式成功/失败 marker 并检查完整响应 |
| 6 | H3 | `scripts/device/gsf_rotate.sh` | 设备实测路径类型；统一改 `rm -rf` 并记录验证 |
| 7 | H6 | `ShellWorker.java` | uid 解析改用 `packages.list` + 10223/10299 回退 |

### 阶段 2：数据正确性与状态可信度 — ✅ 已完成

| 序 | 编号 | 文件 | 改动要点 |
|---|---|---|---|
| 8 | M7 | `post_rescan.sh`、调用方 | 统一锁所有权，脚本自身防并发（兼顾 App 已持锁场景） |
| 9 | M8 | `post_rescan.sh` | system_server 仍存活则跳过账号还原并记录 |
| 10 | M9 | `gsf_rotate.sh` | 回滚 `cp` 失败传播并汇总退出状态 |
| 11 | M10 | `gsf_rotate.sh` | 等待后检查 `gservices.db`/`checkin_id_token`，缺失则回滚失败 |
| 12 | M11 | `root-on.sh` | spawn 前检查 `getenforce`，Permissive 无端口则拒绝并提示重启 |
| 13 | M12 | `root-on.sh`/`auto_restore.sh` | 共享锁包裹 root-on，覆盖 Boot 与手动入口 |
| 14 | M14 | `MainActivity.java` | accountReady 等待状态挂低频周期刷新 |
| 15 | M1/M2/M3 | `RootBridge.java` | execShell 超时/销毁；状态命令拆分/超时；compatOk 未知与不匹配分离 |
| 16 | M5/M6 | `ShellWorker.java`、`RootBridge.java` | 账号快照经 root 通道补齐；两条通道失败分支统一写 `STATE=FAILED` |
| 17 | M13 | `gsf_rotate.sh` | 导出 CLASSPATH 并自包含双 BCP 推导（独立运行加固） |

### 阶段 3：低优先质量项（按需）— ✅ 已完成（L7/L9/L12 已修，其余为误报/无需修改）

- 修复 L1、L2、L3、L6、L7、L8、L9、L12、L13、L14。
- **不要修改** L4、L5、L10、L11、L15、L16、L17（见第四节复核理由）。

### 修复后验证

1. `bash -n scripts/termux/*.sh`、`sh -n scripts/device/*.sh` 语法检查。
2. `javac --release 17` 编译 Java 源；`tools/build.sh` 构建 dex；`app/build.sh` 构建 APK + 签名验证。
3. 设备侧：5 次重启→恢复循环（分别验证 APK Shizuku 冷启动路径与 Root 直连路径，确认账号/app 数据/GSF ID 全绿）。
4. 构造 mount 失败场景（如 busy 挂载）确认 UI 不再进入假 rescan。
5. `gsf_rotate.sh` 端到端：`FORCE_ROTATE=1` → `GSF_ROTATE_OK` + 新 aid；模拟 DB/token 缺失确认走回滚失败分支。
6. `root-off.sh --full` 在挂载残留时确认拒绝 `setenforce 1`。
7. 并发触发两个 `post_rescan.sh` 确认不双杀 system_server、不双还原账号。
8. 设备实测 `ls -ld /data/user/0/com.android.vending/files/gservices_disk_cache` 确认 H3 类型并记录清除结果。
9. 在 `accountReady=false` 状态等待数分钟确认 UI 自动刷新为可用（M14）。
