# 全仓代码审查与合并复核报告（honor-pad-9pro-gms）

- 日期：2026-12-16
- 合并基线：本地 `main` = `bfe53a4`（`fix: fourth rework round ...`），合并上游 `upstream/main` = `c7a19ec`（包含上游 `v1.2.5` / `v1.2.6` 变更）
- 合并范围：14 个冲突文件逐项整合（保留 ROD-W19 适配与本地返工修复，同时并入上游统一锁、事务式备份、6 小时宽限等改动）；未推送远端。
- 本文档记录合并后工作树的实际代码状态与验证范围。**原报告中“commit 43d551d + 四轮返工 23 项全部已修复 / 全 ✅ / 设备侧已验证”等表述已撤销**：那些提交是本次合并前的返工记录，不能等同于合并后代码已在真机通过验证。

> [!IMPORTANT]
> **验证边界（如实声明）**
> - 本次只完成了**静态检查与主机侧编译核验**（详见第五节）。
> - **没有做任何设备侧实测**：`adb devices` 为空，未连接平板；未验证真实开机/重启恢复、GhostLock 提权、`mount --bind`、`pkill system_server`、Shizuku 冷启动、HAware 放行、Checkin/GSF 轮换、UI 自动流程、锁并发抢占等运行时行为。
> - 静态检查/编译通过**不等于**真机验证通过；本次也未证明可重复构建（APK 构建会按需下载 Shizuku 依赖，并使用本机 keystore 签名；当前离线主机缺少 `zip` 命令时验证使用了临时兼容包装器）。

---

## 一、合并整合结论

### 1. 冲突文件（14 个）

`AGENTS.md`、`README.md`、`app/AndroidManifest.xml`、`app/src/com/dytchem/rodgms/MainActivity.java`、`app/src/com/dytchem/rodgms/RootBridge.java`、`app/src/com/dytchem/rodgms/ShellWorker.java`、`assets/architecture.svg`、`docs/TECHNICAL_NOTES.md`、`scripts/device/gsf_rotate.sh`、`scripts/device/post_rescan.sh`、`scripts/device/unblock_gms.sh`、`scripts/termux/root-off.sh`、`scripts/termux/root-on.sh`、`tools/build.sh`。

整合原则：
- 保留 ROD-W19 适用性门禁（`ROD-W19` / SDK `34` / 内核 `5.10.66-android12-9-ge639f4185278`）与不变量（`gl_sdy` 不退出、挂载期间不 `setenforce 1`、`u:r:shell:s0`、双 `BOOTCLASSPATH`、白名单、cgroup 脱离等）。
- 采用上游 `v1.2.5`/`v1.2.6` 的统一恢复锁、事务式备份、6 小时宽限阈值、Shizuku/root 双通道改动、文档与版本号 `1.2.6`（`versionCode=13`）。
- 保留本地此前返工修复，并补齐合并中发现的锁权限/租约原子性/空 token guard 回收等问题。

### 2. 主要合并后实现

- **统一恢复锁协议**（`RootBridge.java`、`ShellWorker.java`、`post_rescan.sh`、`root-on.sh`、`unblock_gms.sh`）：
  - 锁目录 `/data/local/tmp/gms_restore.lock`，短互斥 `/data/local/tmp/gms_restore.lock.guard`。
  - 持有者写入唯一 `token` 与 `ts`；租约 `180s`，心跳间隔 `15s`；`ts` 更新使用临时文件 + `mv` 原子替换，并 `chmod 644` 保证另一通道可读。
  - 锁/guard 由 root 创建时执行 `chown 2000:2000`、`chmod 700`，`token`/`ts` 设为 `644`，保证 uid=2000（Shizuku）与 root 两通道都能读取并安全参与 stale 抢占。
  - guard 回收同时校验观测值与移动后的 token/ts/目录 mtime；对于 token 为空、ts 缺失或非数字的陈旧 guard，可用目录 mtime（`stat -c %Y`）作为年龄回退并在 30 秒后回收，避免死锁；同时避免误删刚创建的 guard。
  - 仅在当前 token 匹配时释放锁；`root-on.sh` 的 `restore_full` 与 App 两条通道将 `LOCK_HELD=1 LOCK_TOKEN=<token>` 交接给 `post_rescan.sh`，由 `post_rescan.sh` 校验 token 后接管释放；`unblock_gms.sh` 收到调用方 `LOCK_TOKEN` 时只启动临时心跳、不释放调用方锁。
  - `restore_full` 同步/异步通道均精确返回 `RESCAN_STARTED`，`MainActivity.triggerAction` 使用 `safeRes.equals("RESCAN_STARTED")` 判定成功；失败/超时路径写入 `STATE=FAILED` 并按约定保留锁或释放。
- **`post_rescan.sh`**：统一锁校验/获取、心跳、挂载检查失败 `MOUNT_NOT_ACTIVE`、`system_server` 等待后仍存活则跳过账号还原（`SYSTEM_SERVER_STILL_ALIVE`）、`harden_port_34567` 双栈校验、失败状态与日志。
- **`root-off.sh`**：采用上游 `--full` 语义：先 `umount`，检查 `/proc/mounts` 中两个挂载点均已消失后才 `setenforce 1`，输出 `UNMOUNTED_SELINUX=` / `STILL_MOUNTED_SELINUX=`；不清除 `gl_sdy`，不执行 `--keep-permissive`。
- **`root-on.sh`**：保留 ROD-W19 门禁与 `getenforce` 捕获重试（未知状态拒绝提权）、同步列表包含 `gsf_rotate.sh`、统一锁串行化挂载/放行/重扫与 token 交接、挂载 `rc1/rc2` + 文件 + `mount | grep gms_sys` 校验。Termux 并发入口在提权通道就绪前的极早期竞态仍以真机并发验证为准。
- **`unblock_gms.sh`**：保留本地 `RETRY_UNBLOCK`/`RETRY_REUNBLOCK`/`GSF_GRACE_REFRESHED`/smartpower 保护，并入上游 3 次状态读取、严格数字 expiry、6 小时宽限、最长 10 秒轮询复查，以及事务式 `checkin_backup` 更新（失败时保留旧备份并将 `BACKUP_UPDATE_FAILED` 纳入最终成功判据、状态/历史日志）。
- **`gsf_rotate.sh`**：自包含 `CLASSPATH`/双 `BOOTCLASSPATH` 推导与静态回退；重复停止应用下清理两个 Play 缓存（`rm -rf`）；等待身份文件后校验 `gservices.db`/`checkin_id_token`；回滚失败显式上报；`rotation_prev` 使用 manifest 记录存在文件并聚合恢复结果；新身份备份更新采用“全量 staging（temp → chmod 600 → `cmp`）→ 旧备份移至 `.old` → 发布 → 失败回滚旧备份/清理新发布”的事务式流程。
- **`AndroidManifest.xml` / App**：版本 `1.2.6`（`versionCode=13`）；`MainActivity` 区分“确认不匹配”与“身份缺失/未知”，`accountReady=false` 时 10 秒轮询，异常分类日志；`ShellWorker` 解析 `dumpsys` 失败时用 `/data/system/packages.list` 回退并默认 GMS/Play UID `10223` / `10306`；Shizuku `restore_full` 在挂载后通过 `:34567` root 通道还原 GMS/GSF 应用数据；`grant_perms`/`unblock_only`/`rotate_grace` 账号快照在根通道不可用时记录降级标记/错误，不伪造成功。
- **网络工具与文档**：保留 `tools/HonorNetworkControl.java`（删除旧 `.smali` 副本），更新 `tools/build.sh`、`app/build.sh`、`README.md`、`AGENTS.md`、`docs/TECHNICAL_NOTES.md` 等冲突内容。
- **Play Store 合规**：仓库和 APK 均不包含 `Phonesky.apk`/GMS 安装包，不生成 debug 重签的 Play Store；文档继续要求使用官方原版 Play Store。`app/build.sh` 生成的 `RODGmsHelper.apk` 是项目自身管理 App，使用本地项目 keystore（CN=`ROD GMS Helper`）签名，与 Play Store 签名无关。

---

## 二、原审查发现逐项当前状态

状态说明：✅ **代码已整合（仅静态/编译核验，待真机验证）**；⚠️ **代码已加固但仍有运行前提/残留风险需真机验证**；❌ **原报告误报或无需修改**。

### HIGH

| 编号 | 原问题 | 当前状态与实现要点 |
|---|---|---|
| H1 | `root-off.sh --full` 在 umount 失败后仍 `setenforce 1` | ✅ 现行脚本在 `umount` 后检查 `/proc/mounts` 两个挂载点均消失才执行 `setenforce 1`，否则保持现状并输出 `STILL_MOUNTED_SELINUX=`。 |
| H2 | `root-on.sh` 同步脚本列表缺 `gsf_rotate.sh` | ✅ 同步列表为 `unblock_gms.sh gsf_rotate.sh grant_perms_shell.sh post_rescan.sh`；存在性检查包含 `gsf_rotate.sh`。 |
| H3 | `gsf_rotate.sh` 用 `rm -f` 清理 `gservices_disk_cache` | ✅ 已统一为 `rm -rf`（对文件和目录都适用）。该路径在设备上的实际文件/目录类型仍建议真机确认并记录。 |
| H4 | `:34567` 通道缺显式成功/失败语义 | ✅ `sendRootCommand` 将命令包裹在真实子 shell `( cmd )` 中并输出 `marker rc=$?`；未收到 marker 视为连接中断抛异常，`rc!=0` 也抛异常。调用方仍检查各自输出 marker，失败路径写 `STATE=FAILED`。 |
| H5 | `mount --bind` 失败被 `|| true` 掩盖 | ✅ `RootBridge`、`ShellWorker`、`root-on.sh` 均检查 `rc1/rc2`、目标文件存在及 `mount | grep gms_sys`，失败输出 `MOUNT_FAILED` 并中止/置失败状态。 |
| H6 | Shizuku 状态 UID 解析无回退 | ✅ `ShellWorker.getStatusJson` 先从 `dumpsys` 解析，失败回退 `packages.list`，默认 GMS `10223`、Play `10306`；已清除旧默认 `10299`。 |

### MEDIUM

| 编号 | 原问题 | 当前状态与实现要点 |
|---|---|---|
| M1 | `execShell` 无超时/异常泄漏子进程 | ✅ 改为独立读取线程 + `waitFor(30s)`；超时 `destroyForcibly()` 并返回 `shell timeout` 错误，finally 清理进程与读取线程。 |
| M2 | `getStatusDirectRoot` 40 余条语句共用 15s 超时 | ✅ 超时提升为 30s，并有独立轻量轮询 `pollProgressDirectRoot`（900ms/1.5s 调用）避免频繁重型 `dumpsys`。 |
| M3 | `compatOk` 身份缺失时误判不兼容 | ✅ `MainActivity` 区分“确认不匹配（拦截）”与“model/sdk/kernel 缺失（提示状态读取不完整并允许重试）”；`RootBridge` 仍输出兼容布尔值。 |
| M4 | Shizuku 通道 `restore_full` 缺应用数据还原 | ✅ `ShellWorker.restore_full` 挂载成功后经 `:34567` root 通道还原 GMS/GSF `databases`/`shared_prefs` 并记录 `[RESTORE_FULL] appDataRestore=...`。 |
| M5 | Shizuku 权限/放行后缺账号快照 | ✅ `grant_perms` 在 root 端口开放时执行根通道账号快照，否则标记 `ACCOUNT_SNAPSHOT_SKIPPED_NO_ROOT_PORT`；`unblock_only`/`rotate_grace` 完成后也会尝试账号快照并记录错误/降级，不把失败伪装为成功。 |
| M6 | `restore_full` 异常不写 `STATE=FAILED` | ✅ `ShellWorker` 与 `RootBridge` 的异常/失败分支统一写 `STATE=FAILED`（写失败不掩盖原始错误），成功路径按状态机推进。 |
| M7 | `post_rescan.sh` 无锁/只删不建 | ✅ 采用统一 guard+token 锁；调用方已持锁时要求 `LOCK_HELD=1` 且 token 匹配，否则 `LOCK_MISSING` + `STATE=FAILED` 退出；独立运行自行获取/心跳/释放。 |
| M8 | 等待 `system_server` 死亡无失败分支 | ✅ 等待循环后再次检查 `pidof system_server`，仍存活则记录 `SYSTEM_SERVER_STILL_ALIVE` 并跳过账号还原（不静默继续写库）。 |
| M9 | `gsf_rotate.sh` 吞 `cp` 失败 | ✅ `restore_one` 检查 `cp`/`chmod`/`cmp`/`mv` 并返回失败；`restore_prev` 聚合失败返回码并输出 `GSF_ROTATE_ROLLBACK_INCOMPLETE`（不完整回滚）与 `GSF_ROTATE_FAILED`。 |
| M10 | 等 DB/token 后不检查结果/备份非事务 | ✅ 等待后检查 `-s "$GSERV_DB"` 与 `-s "$TOKEN_FILE"`，缺失则回滚失败；`gsf_rotate.sh` 与 `unblock_gms.sh` 的 `checkin_backup` 更新均先 staging（temp → chmod → `cmp`），失败保留/恢复所有旧备份并计入最终失败判据与历史日志。 |
| M11 | `root-on.sh` 启动 `gl_sdy` 前仅检查端口 | ✅ 通过 `rish` 捕获 `getenforce`（多次重试），`Permissive` 且端口关闭时拒绝再次提权并提示重启；未知/空状态同样拒绝。 |
| M12 | `auto_restore.sh` 无锁、并发入口 | ⚠️ 统一锁在 `root-on.sh` 的挂载/放行/重扫阶段生效（覆盖 Boot 与手动入口的主要危险段）；Termux 并发冷启动在提权端口尚未打开前的极早期竞态未在本环境实测，需真机/脚本并发验证。 |
| M13 | `gsf_rotate.sh` 独立运行缺 `CLASSPATH`/BCP | ✅ 脚本自行导出 `CLASSPATH` 并多 PID 推导双 BCP（带静态回退），不依赖调用者环境。 |
| M14 | `accountReady=false` 无周期刷新 | ✅ `MainActivity` 在该分支调度 `accountReadyPollRunnable`（约 10 秒）重试 `probeChannelAndRefresh()`，正常状态移除回调。 |

### LOW（复核取舍）

- 与调用链路直接相关且已在当前代码中确认的加固包括：L7（日志区分 `DeadObjectException`/连接重置/超时等异常）、L9（统一默认 Play UID `10306`）、L12（checkin 后再次放行增加 3 次重试）。
- 原报告的误报/无需修改项（L4、L5、L10、L11、L15、L16、L17）未按误报建议修改。
- 其余低优先项未在本次合并中逐项声称“已全部修复”；以当前工作树代码为准，仍需结合真机调试确认。

---

## 三、不变量与合规风险自查

| 项目 | 当前代码状态 | 验证范围 |
|---|---|---|
| 挂载期间不 `kill -9 gl_sdy` / 不 `setenforce 1` | `root-off.sh --full` 先卸载并检查 `/proc/mounts`；`post_rescan.sh`/`root-on.sh` 保留挂载校验与硬约束注释/逻辑 | 静态审查；未真机验证 |
| 不重复运行 GhostLock | `root-on.sh` 检查 Permissive+端口关闭并拒绝；`ShellWorker.startGhostLockIfNeeded` 有对应门禁 | 静态审查；并发早期竞态见 M12 |
| 不依赖 `rish` 退出码 | `rtest` 使用 `__RTEST_OK__`/`__RTEST_FAIL__` 输出标记与重试；`:34567` 命令使用 `rc=$?` 标记 | 静态审查；未真机验证 |
| 双 `BOOTCLASSPATH`/`DEX2OATBOOTCLASSPATH` | `unblock_gms.sh`、`gsf_rotate.sh`、`RootBridge` 均从 `zygote64`/`system_server` 提取并带静态回退 | 静态审查；未真机验证 |
| `app_process` 前切 `u:r:shell:s0` | `unblock_gms.sh`、`gsf_rotate.sh`、`RootBridge` 相关命令均先写入 `/proc/self/attr/current` | 静态审查；未真机验证 |
| `deviceidle whitelist` 含 vending/gms/rodgms（及 gsf） | `grant_perms_shell.sh` 保留 4 包白名单与 appops/unfreeze | 静态审查；未真机验证 |
| `pkill -9 system_server` 前脱离 cgroup | `post_rescan.sh` 自身与 `gl_sdy` 写入 PID 1/可用 cgroup 控制器 | 静态审查；未真机验证 |
| 官方 Play Store/不 debug 重签 | 仓库/APK 无 Play Store APK；文档保留红线；Helper APK 使用自签 keystore，仅用于 Helper 自身 | 静态检查；未安装到真机验证 |

---

## 四、残余风险 / 待真机验证清单

1. **全部运行时行为均未验证**：真实设备上的开机恢复、5 次重启循环、App Shizuku 冷启动路径与 root 直连路径、账号/应用数据/GSF ID 完整性。
2. **锁并发**：`post_rescan.sh` 多实例、`root-on.sh` 与 App 同时触发、App 心跳与 `unblock_gms.sh` 调用方心跳、stale guard（空 token / 缺 ts）回收、`chown 2000:2000` 在设备 SELinux/文件系统上的实际效果，都需要真机并发/异常注入验证。
3. **挂载失败路径**：构造残留挂载/EBUSY 场景，确认 `MOUNT_FAILED`、`STATE=FAILED` 与 `root-off.sh --full` 拒绝 `setenforce 1`。
4. **GSF 轮换与备份事务**：`FORCE_ROTATE=1`、DB/token 缺失回滚、`checkin_backup` 写入失败保留旧备份、6 小时宽限边界（`>= 6h`）与 10 秒复查逻辑。
5. **`gservices_disk_cache` 路径类型**：真机确认并记录 `ls -ld` 结果（虽然代码已改用 `rm -rf`）。
6. **`accountReady=false` 自动刷新**与 UI 状态切换（M14）需真机等待观察。
7. **Termux 并发冷启动早期提权竞态**（M12 中注明的边界）需真机或设备侧模拟验证。
8. **可重复构建**：`app/build.sh` 依赖外部 Maven 下载（缓存缺失时）及本机 debug keystore 签名，本次不声明可重复构建。

---

## 五、本次静态/编译核验记录（2026-12-16）

已执行并通过：
1. 全仓冲突标记检查（排除 `.git`/构建目录）无 `<<<<<<<`/`=======`/`>>>>>>>`；`git diff --check` 与 `git diff --cached --check` 无空白错误。
2. Shell 语法检查：`sh -n scripts/device/*.sh` 与 `bash -n scripts/termux/*.sh scripts/termux/boot-gms-restore` 全部通过。
3. 设备工具构建：`./tools/build.sh` 通过，生成静态 ARM64 `dist/suid`（`file` 显示 statically linked aarch64）与 `dist/network-control.dex`（`javac --release 17` + `d8`）。
4. App 构建：`./app/build.sh` 通过（本机 `javac 17` + Android build-tools 34 + 临时 `zip` 兼容包装器补齐离线主机缺失的 `zip`），生成并签名 `dist/RODGmsHelper.apk`。
5. APK 静态核对：`aapt2 dump badging` 显示 `package com.dytchem.rodgms`、`versionCode=13`、`versionName=1.2.6`、`compileSdk=34`；`apksigner verify` 通过（v3 签名，1 个签名者 CN=`ROD GMS Helper`，为管理 App 自签证书，非 Play Store 证书）；APK 内 6 个内置资产（`suid`、`network-control.dex`、`unblock_gms.sh`、`gsf_rotate.sh`、`grant_perms_shell.sh`、`post_rescan.sh`）与工作树/构建产物 SHA-256 一致；未包含任何 Play Store/GMS APK。
6. `adb devices -l` 输出为空（无连接设备），因此未执行任何设备侧命令或真机测试。

## 六、结论

- 上游 `v1.2.5`/`v1.2.6` 的变更已按冲突逐项整合，本地 ROD-W19 适配与有效返工修复保留，工作树已消除冲突标记并完成阶段性质检。
- 依据当前环境，只能确认**静态检查与本地编译/打包核验通过**，不能确认设备端功能、稳定性或可重复构建。
- 后续需在已连接的真实 `ROD-W19` 设备上按第四节清单完成实测，再更新本报告为实测结论。
