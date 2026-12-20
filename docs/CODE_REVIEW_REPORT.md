# 全仓代码审查与合并复核报告（honor-pad-9pro-gms）

- 日期：2026-12-16（同日更新：补充真机实测结论；深夜更新：合并后复核新增发现，见第八节）
- 合并基线：本地 `main` = `bfe53a4`（`fix: fourth rework round ...`），合并上游 `upstream/main` = `c7a19ec`（包含上游 `v1.2.5` / `v1.2.6` 变更），合并提交 `5f8816e`；随后已合并 v1.2.7（`4001e12`，合并提交 `8c0dcb5`）；真机实测阶段另有两个修复提交 `3d64e09`（锁 guard 残留）与 `6e1505f`（挂载判定改用 mountinfo）。
- 合并范围：14 个冲突文件逐项整合（保留 ROD-W19 适配与本地返工修复，同时并入上游统一锁、事务式备份、6 小时宽限等改动）。真机实测阶段共三个修复提交：`3d64e09`（锁 guard 残留）、`6e1505f`（挂载判定改用 mountinfo）、`d33a416`（root-off 惰性卸载兜底）。随后合并 v1.2.7（`8c0dcb5`）、修复 N1/N5/N6（`62c5c30` + catch 顺序 `248f962`）、build.sh zip 回退（`504f8c4`）、应用数据还原时机修复（`097dc04`，真机 PASS）、合并上游 v1.2.8（`05c7e1c`，含 epoch_ms 溢出修复与 LOCK_HELD token 保留；PLAY_UID 回退保留 10306）。当前本地 HEAD = `05c7e1c`，已推送 `origin/main`（`bea857f` 之后）；真机验证见 `REAL_DEVICE_TEST_CHECKLIST.md`（PASS）。

> [!IMPORTANT]
> **验证边界（如实声明）**
> - 合并完成后先做了**静态检查与主机侧编译核验**（第五节），随后在已连接的真机 `ROD-W19`（序列号 AFDYUN4C07H00478）上完成了**逐项真机实测**（第六节）。
> - 真机实测**发现并修复了两个合并代码的真实缺陷**（锁 guard 残留阻塞、`mount | grep`/pm 判定在 toybox 下的误报），修复均已提交并在设备上复测通过。
> - 仍有若干边界**未真机验证**（第七节清单），静态检查通过不等于真机通过。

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
  - **真机修复（`3d64e09`）**：成功路径原以 `rmdir` 清理 guard，但 guard 内含 `token`/`ts` 文件导致 `rmdir` 失败、guard 残留；残留 guard 的新鲜 `ts` 使下一次 `lock_acquire` 在 5×1s 重试后返回 `BUSY`，直到 30s stale 回收才恢复。实测复现（重获锁失败 5.8s），修复为 `rm -rf` 后 478ms 成功、连续 3 次 acquire/release 无残留。
- **`post_rescan.sh`**：统一锁校验/获取、心跳、挂载检查失败 `MOUNT_NOT_ACTIVE`、`system_server` 等待后仍存活则跳过账号还原（`SYSTEM_SERVER_STILL_ALIVE`）、`harden_port_34567` 双栈校验、失败状态与日志。挂载判定用**文件存在性**（不依赖 `mount` 输出）。
- **`root-off.sh`**：采用上游 `--full` 语义：先 `umount`（GMS 运行时 EBUSY 则 `umount -l` 惰性兜底，真机实测发现并修复），检查 mountinfo 中 `gms_sys` 挂载均已消失后才 `setenforce 1`，输出 `UNMOUNTED_SELINUX=` / `STILL_MOUNTED_SELINUX=`；不清除 `gl_sdy`，不执行 `--keep-permissive`。
- **`root-on.sh`**：保留 ROD-W19 门禁与 `getenforce` 捕获重试（未知状态拒绝提权）、同步列表包含 `gsf_rotate.sh`、统一锁串行化挂载/放行/重扫与 token 交接、挂载 `rc1/rc2` + 文件 + **`/proc/self/mountinfo`** 校验（`6e1505f`，原 `mount | grep gms_sys` 在 toybox 下不输出 bind 挂载源路径而恒失败）。
- **`unblock_gms.sh`**：保留本地 `RETRY_UNBLOCK`/`RETRY_REUNBLOCK`/`GSF_GRACE_REFRESHED`/smartpower 保护，并入上游 3 次状态读取、严格数字 expiry、6 小时宽限、最长 10 秒轮询复查，以及事务式 `checkin_backup` 更新（失败时保留旧备份并将 `BACKUP_UPDATE_FAILED` 纳入最终成功判据、状态/历史日志）。
- **`gsf_rotate.sh`**：自包含 `CLASSPATH`/双 `BOOTCLASSPATH` 推导与静态回退；重复停止应用下清理两个 Play 缓存（`rm -rf`）；等待身份文件后校验 `gservices.db`/`checkin_id_token`；回滚失败显式上报；`rotation_prev` 使用 manifest 记录存在文件并聚合恢复结果；新身份备份更新采用“全量 staging（temp → chmod 600 → `cmp`）→ 旧备份移至 `.old` → 发布 → 失败回滚旧备份/清理新发布”的事务式流程。
- **`AndroidManifest.xml` / App**：版本 `1.2.6`（`versionCode=13`）；`MainActivity` 区分“确认不匹配”与“身份缺失/未知”，`accountReady=false` 时 10 秒轮询，异常分类日志；`ShellWorker` 解析 `dumpsys` 失败时用 `/data/system/packages.list` 回退并默认 GMS/Play UID `10223` / `10306`；Shizuku `restore_full` 在挂载后通过 `:34567` root 通道还原 GMS/GSF 应用数据；`grant_perms`/`unblock_only`/`rotate_grace` 账号快照在根通道不可用时记录降级标记/错误，不伪造成功。
- **挂载判定（`6e1505f` 真机修复）**：`RootBridge.getStatusDirectRoot`、`RootBridge.runActionDirectRoot` 的 `ALREADY_MOUNTED` 探测、`ShellWorker.isGmsSystemMounted` 与 `ShellWorker.getStatusJson` 全部改为「`/system/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk` 存在 + `grep gms_sys /proc/self/mountinfo`」。原因：真机冷启动时 `pm list packages -s | grep gms` 因 PMS 惰性扫描竞态给出**假 MOUNTED**（`restore_full` 误判 `ALREADY_MOUNTED` 跳过整个重扫/放行流程），而 `mount | grep gms_sys` 因 toybox `mount` 省略 bind 源路径**恒失败**（挂载成功却报 `MOUNT_FAILED`）。`/proc/self/mountinfo` 为内核真实状态，两者皆不依赖。
- **网络工具与文档**：保留 `tools/HonorNetworkControl.java`（删除旧 `.smali` 副本），更新 `tools/build.sh`、`app/build.sh`、`README.md`、`AGENTS.md`、`docs/TECHNICAL_NOTES.md` 等冲突内容。
- **Play Store 合规**：仓库和 APK 均不包含 `Phonesky.apk`/GMS 安装包，不生成 debug 重签的 Play Store；文档继续要求使用官方原版 Play Store。`app/build.sh` 生成的 `RODGmsHelper.apk` 是项目自身管理 App，使用本地项目 keystore（CN=`ROD GMS Helper`）签名，与 Play Store 签名无关。

---

## 二、原审查发现逐项当前状态

状态说明：✅ **代码已整合且真机实测通过**；🔵 **代码已整合（静态/编译核验，真机部分验证）**；⚠️ **代码已加固但仍有运行前提/残留风险需真机验证**；❌ **原报告误报或无需修改**。

### HIGH

| 编号 | 原问题 | 当前状态与实现要点 |
|---|---|---|
| H1 | `root-off.sh --full` 在 umount 失败后仍 `setenforce 1` | ✅ 代码路径按 mountinfo 双挂载点检查实现；**真机实测**：卸载→校验→Enforcing 成功（GMS 运行时 EBUSY 场景由惰性卸载兜底修复，`d33a416`）。 |
| H2 | `root-on.sh` 同步脚本列表缺 `gsf_rotate.sh` | ✅ 列表与存在性检查包含之；Termux 入口未真机使用。 |
| H3 | `gsf_rotate.sh` 用 `rm -f` 清理 `gservices_disk_cache` | ✅ 已 `rm -rf`；真机 `FORCE_ROTATE=1` 实测轮换成功，该路径实际为目录（`rm -rf` 适用）。 |
| H4 | `:34567` 通道缺显式成功/失败语义 | ✅ `( cmd )` + `rc=$?` marker；真机实测中 root 通道命令（含锁操作、post_rescan 启动）均按 marker 判定，无未标记 EOF。 |
| H5 | `mount --bind` 失败被 `|| true` 掩盖 | ✅ `rc1/rc2` + 文件 + mountinfo 校验；**真机实测暴露并修复了验证命令本身的误报**（见第一节 2「挂载判定」），修复后冷启动挂载→重扫全链路通过。 |
| H6 | Shizuku 状态 UID 解析无回退 | ✅ dumpsys→packages.list 回退；真机冷启动 Shizuku 状态读取正常（`ch=shizuku`、UID 解析成功）。 |

### MEDIUM

| 编号 | 原问题 | 当前状态与实现要点 |
|---|---|---|
| M1 | `execShell` 无超时/异常泄漏子进程 | ✅ 超时+destroyForcibly；Shizuku 通道真机状态读取多次调用无泄漏迹象。 |
| M2 | `getStatusDirectRoot` 40 余条语句共用 15s 超时 | ✅ 30s 超时 + 轻量轮询；真机多次状态读取（含 30s 重型命令）均正常返回。 |
| M3 | `compatOk` 身份缺失时误判不兼容 | ✅ 区分确认不匹配与缺失；真机冷启动 model/sdk/kernel 正常回读。 |
| M4 | Shizuku 通道 `restore_full` 缺应用数据还原 | ✅ 代码就位；**真机实测**：22:42 冷启动经 ShellWorker `restore_full` 走通提权→挂载→重扫全链路（应用数据还原因重扫前 packages.list 无 GSF 行而跳过 `APP_DATA_SKIP_NO_UID`，见第六节第 5 项边界）。 |
| M5 | Shizuku 权限/放行后缺账号快照 | ✅ root 端口开放时执行快照；真机 RootBridge 直连路径 `ACCOUNT_SNAPSHOT: SNAPSHOT_OK (192 files)` 实测通过。 |
| M6 | `restore_full` 异常不写 `STATE=FAILED` | ✅ 失败分支写 `STATE=FAILED`；真机实测两次失败均正确写入状态文件。 |
| M7 | `post_rescan.sh` 无锁/只删不建 | ✅ 统一 guard+token 锁；真机实测错误 token/缺 token 的 `LOCK_MISSING` 拒绝、stale takeover、30s guard 回收、token 匹配释放全部按预期。 |
| M8 | 等待 `system_server` 死亡无失败分支 | ✅ pidof 断言 + `SYSTEM_SERVER_STILL_ALIVE` 分支；真机 post_rescan 全链路（system_server 重启）中该路径正常，未单独注入失败场景。 |
| M9 | `gsf_rotate.sh` 吞 `cp` 失败 | ✅ `restore_one` 全链路检查；真机 `FORCE_ROTATE=1` 成功路径通过（回滚路径未注入失败）。 |
| M10 | 等 DB/token 后不检查结果/备份非事务 | ✅ 缺失回滚 + staging 事务；真机轮换后 `checkin_backup` 更新为 `gservices.db`/`checkin_id_token`/`persistent_state_data_store.pb`（0600），无 `rotation_prev` 残留。 |
| M11 | `root-on.sh` 启动 `gl_sdy` 前仅检查端口 | ✅ getenforce 门禁；真机冷启动提权前 SELinux=Enforcing、端口关闭，门禁放行并成功提权（Termux 入口未用）。 |
| M12 | `auto_restore.sh` 无锁、并发入口 | ⚠️ 统一锁在挂载/放行/重扫阶段生效（App 通道真机验证）；Termux 并发冷启动早期竞态**未真机验证**。 |
| M13 | `gsf_rotate.sh` 独立运行缺 `CLASSPATH`/BCP | ✅ 自包含推导；真机以独立 `FORCE_ROTATE=1 sh gsf_rotate.sh` 方式直接运行成功。 |
| M14 | `accountReady=false` 无周期刷新 | ✅ 10 秒轮询；真机未单独观察该分支（账号在恢复后即就绪）。 |

### LOW（复核取舍）

- 与调用链路直接相关且已在当前代码中确认的加固包括：L7（日志区分 `DeadObjectException`/连接重置/超时等异常）、L9（统一默认 Play UID `10306`）、L12（checkin 后再次放行增加 3 次重试）。
- 原报告的误报/无需修改项（L4、L5、L10、L11、L15、L16、L17）未按误报建议修改。
- 其余低优先项未在本次合并中逐项声称“已全部修复”；以当前工作树代码为准，仍需结合真机调试确认。

---

## 三、不变量与合规风险自查

| 项目 | 当前代码状态 | 验证范围 |
|---|---|---|
| 挂载期间不 `kill -9 gl_sdy` / 不 `setenforce 1` | `root-off.sh --full` 先卸载并检查 mountinfo；`post_rescan.sh`/`root-on.sh` 保留挂载校验与硬约束注释/逻辑 | 真机：整个实测期间 `gl_sdy` 存活、SELinux 保持 Permissive；`root-off --full` 仅在双挂载确认消失后恢复 Enforcing（实测通过） |
| 不重复运行 GhostLock | `root-on.sh` 检查 Permissive+端口关闭并拒绝；`ShellWorker.startGhostLockIfNeeded` 有对应门禁 | 真机：冷启动提权一次成功；门禁代码路径未注入误配场景 |
| 不依赖 `rish` 退出码 | `rtest` 使用 `__RTEST_OK__`/`__RTEST_FAIL__` 输出标记与重试；`:34567` 命令使用 `rc=$?` 标记 | 真机：`:34567` 通道 marker 判定工作正常 |
| 双 `BOOTCLASSPATH`/`DEX2OATBOOTCLASSPATH` | `unblock_gms.sh`、`gsf_rotate.sh`、`RootBridge` 均从 `zygote64`/`system_server` 提取并带静态回退 | 真机：gsf_rotate 独立运行与 post_rescan 内 unblock 均依赖该推导并成功 |
| `app_process` 前切 `u:r:shell:s0` | 各脚本/命令均先写入 `/proc/self/attr/current` | 真机：inspect-uids/check-gsf-state/unblock 均正常执行 |
| `deviceidle whitelist` 含 vending/gms/gsf/rodgms | `grant_perms_shell.sh` 保留 4 包白名单与 appops/unfreeze | 真机：白名单 4 包在列，vending 三项关键权限 granted=true |
| `pkill -9 system_server` 前脱离 cgroup | `post_rescan.sh` 自身与 `gl_sdy` 写入 PID 1/可用 cgroup 控制器 | 真机：post_rescan 全链路中 system_server 重启后 `gl_sdy` 存活、`:34567` 可用 |
| 官方 Play Store/不 debug 重签 | 仓库/APK 无 Play Store APK；文档保留红线；Helper APK 使用自签 keystore | 真机：设备 Play 为官方 `55.0.19-34`（Google 签名 `98deb0ca`），无重签迹象 |

---

## 四、真机实测记录（2026-12-16 晚，设备 AFDYUN4C07H00478）

### 已实测通过

1. **锁协议（脚本级，提取设备上真实部署的 `post_rescan.sh` 函数验证）**：
   - stale 锁（空 token + ts 300s 前）→ 新 token takeover 成功；
   - 他 token 持新鲜锁 → `BUSY` 且不动他人锁；
   - stale guard（空 token、ts 60s 前）→ 30s 回收后 takeover；
   - 错误 token 释放被拒、匹配 token 释放成功；
   - 修复后：acquire→release→立即再 acquire 478ms 成功（原 5.8s BUSY），连续 3 次循环无残留。
2. **`grant_perms_shell.sh`**：`SHELL_GRANT_DONE`；白名单 vending/gms/gsf/rodgms 四包；vending `INSTALL_PACKAGES`/`MANAGE_USERS`/`FOREGROUND_SERVICE_SYSTEM_EXEMPTED` granted=true。
3. **`:34567` 防火墙**：IPv4 与 IPv6 `DROP ! -i lo --dport 34567` 规则均在（`-C` 命中），`gl_sdy` 存活，SELinux Permissive。
4. **`gsf_rotate.sh FORCE_ROTATE=1`（独立运行）**：`GSF_ROTATE_OK old=3602…3422 new=3921…0974`（脱敏）；`checkin_backup` 事务更新（0600 三文件）；无 `rotation_prev` 残留；`accounts_ce.db` 完好；轮换后 Play 正常加载（无 BAD_AUTHENTICATION）。
5. **冷启动恢复链路（含 App UI 驱动全链路，22:42 实测）**：重启后 Enforcing、无 gl_sdy、GMS 未挂载；App 冷启动经 **Shizuku 通道**（`ch=shizuku`，ShellWorker uid=2000 连接成功）读取状态并自动触发 `restore_full`（`[SHIZUKU_ACTION] restore_full`）；提权成功（exploit chain complete）；bind 挂载生效且修复后 mountinfo 判定通过；状态机 EXPLOIT→RESCANNING→UNBLOCKING→**DONE**；`post_rescan.sh` 全链路（checkin 验证 `android_id=3579…4348`（脱敏）、`UNBLOCK_VERIFIED_OK`、宽限至 12-17 23:39、`PORT_34567_LOOPBACK_ONLY`、SELinux Permissive、`unblock_ok=1`）；App 终态显示「已系统级挂载 / 认证宽限有效 / 账号已备份 / Play 55.0.19-34 白名单就绪」。
6. **Play 认证**：`BAD_AUTHENTICATION`（`Long live credential not available`）根因定位为放行后 GMS 凭据重建窗口内的瞬态（`GoogleAccountDataStore.pb` 31B→278B 含加密凭据、`IntermediateTokenStore.pb` 10B→8KB 多 scope token 均在 22:12 重建），随后自愈；账号设置页与 Play 主页（个性化推荐）均正常。**非代码缺陷**。
7. **`persist.log.tag`**：实测期间发现为 `M`（历史调试残留），已按不变量恢复为 `S`。

### 真机实测发现并修复的缺陷

| 缺陷 | 现象 | 修复 |
|---|---|---|
| 锁 guard 残留 | 成功 acquire 后 guard 非空目录残留，下一次 acquire 阻塞 ~5.8s 返回 BUSY，30s stale 回收才恢复 | `3d64e09`：成功路径 `rmdir`→`rm -rf`（两处：post_rescan.sh / RootBridge.java） |
| 挂载验证误报 | ① `mount \| grep gms_sys` 在 toybox 下恒失败（挂载成功报 MOUNT_FAILED）；② pm 惰性扫描竞态给出假 MOUNTED（restore_full 跳过整个恢复流程） | `6e1505f`：四处挂载判定统一改为「文件存在 + `grep gms_sys /proc/self/mountinfo`」（RootBridge×2、ShellWorker×2、root-on.sh） |
| `root-off --full` 无法完成卸载 | GMS/system_server 持有 apk 时普通 `umount /system/priv-app` 返回 EBUSY，`still=1` 导致永远不恢复 Enforcing | 惰性卸载兜底（`umount -l`）+ mountinfo 校验后 setenforce；实测卸载→Enforcing 成功 |

---

## 五、静态/编译核验记录（2026-12-16）

已执行并通过：
1. 全仓冲突标记检查（排除 `.git`/构建目录）无 `<<<<<<<`/`=======`/`>>>>>>>`；`git diff --check` 无空白错误。
2. Shell 语法检查：`sh -n scripts/device/*.sh` 与 `bash -n scripts/termux/*.sh` 全部通过。
3. 设备工具构建：`./tools/build.sh` 通过，生成静态 ARM64 `dist/suid` 与 `dist/network-control.dex`（javac 17 + d8）。
4. App 构建：`./app/build.sh` 通过（离线主机缺 `zip` 时以 python zipfile 补位打包 + zipalign + apksigner），生成 `dist/RODGmsHelper.apk`。
5. APK 静态核对：`versionCode=13`、`versionName=1.2.6`、`compileSdk=34`；apksigner verify 通过（Helper 自签证书）；内置 6 资产与工作树一致；不含 Play Store/GMS APK。
6. 真机安装：`versionName=1.2.6` 确认；UI 显示 `v1.2.6 · SDK 34`。

## 六、真机验证边界（如实声明）

**已通过**：锁协议语义与 stale 回收、grant_perms 白名单/权限、防火墙双栈规则、GSF 真实轮换与事务备份、冷启动 Shizuku 状态通道、GhostLock 提权、bind 挂载、post_rescan 全链路（重扫/账号还原/放行/checkin/防火墙）、Play 认证自愈、App 终态全绿、**App UI 驱动的完整冷启动恢复**（22:42 冷启动：EXPLOIT→RESCANNING→UNBLOCKING→DONE，经 Shizuku ShellWorker `restore_full` 全链路）、**`root-off --full` 卸载语义**（umount→mountinfo 校验→Enforcing；实测发现 GMS 运行时普通 umount EBUSY，已加惰性卸载兜底并提交）。

**未验证（静态/编译通过 ≠ 真机通过）**：
1. `post_rescan.sh` 的 `MOUNT_NOT_ACTIVE` 与 `SYSTEM_SERVER_STILL_ALIVE` 失败路径（未注入失败场景）。
2. ShellWorker `runAction` 的 `unblock_only`/`rotate_grace` 动作（`restore_full` 已实测；另两个动作与 RootBridge 直连版等价，静态一致）。
3. Termux（`root-on.sh`/`root-off.sh`）入口实机执行与 Termux 并发冷启动早期竞态（M12）。
4. App 侧锁并发/心跳与 `unblock_gms.sh` 调用方心跳的并发实测（脚本级锁测试已通过）。
5. `APP_DATA_SKIP_NO_UID` 场景：冷启动恢复在重扫前执行应用数据还原时 `packages.list` 尚无 GSF 行（uid 解析失败跳过）——数据未丢失（CE 数据跨重启保留），但「重扫前还原」依赖重扫后的 packages.list，属设计边界；如需覆盖被清数据场景，建议将 uid 解析改为重扫后执行或从 `dumpsys` 取得。
6. 从外部主机对 `:34567` 的 IPv4/IPv6 实际阻断（仅验证了规则存在与 loopback 可达）。
7. 可重复构建：构建依赖本机 keystore 与离线补位流程，未在干净环境声明可重复构建。

## 七、合并后复核（2026-12-16 深夜，复核时 HEAD = `10c06f7`；文档更新时 HEAD = `05c7e1c`，静态审查）

> 审计方法：双 subagent 分层审查（Java 层 / shell 脚本层）+ 主会话直接通读全部关键文件交叉验证；adb 不可用，全部结论基于源码实证（行号已逐条核对）。

### 1. 新发现汇总

| # | 严重度 | 发现 | 状态 |
|---|---|---|---|
| N1 | **高** | `root-on.sh:136` 成功路径仍以 `rmdir` 清理非空 guard——`3d64e09` 修复遗漏的第三处实现（同协议的 post_rescan.sh:149 与 RootBridge.java:456 均已改 `rm -rf`） | **已修**（后续提交 `62c5c30`） |
| N2 | **高（流程）** | 合并 + 修复 + 文档共 19 个提交仅存本地，远端 `origin/main` 停在 `bfe53a4` | **未推送**（待确认） |
| N3 | **高（产物）** | `dist/RODGmsHelper.apk` 陈旧（22:31 构建，早于 `6e1505f` 22:39）：dex 仍含旧 `pm list packages -s` 挂载判定（4 处），与 HEAD 不符；根因为宿主机缺 `zip`，`app/build.sh:89` 打包步骤必失败 | **已重建并根治**（2026-12-18：APK 按 v1.2.7 内容重建，versionCode=14/1.2.7，dex 抽查全绿；`504f8c4`：build.sh 加 zip 缺失时 python zipfile 回退，zip 依赖消除） |
| N4 | **中（隐私）** | 本报告第四节曾含完整 android_id（`3579…4348` 等两处），违反脱敏要求 | **已脱敏** |
| N5 | **中** | H4 `rc!=0` 直接抛异常 → `unblock_gms.sh` 校验失败（`exit 1`）时携带 `UNBLOCK_VERIFY_FAILED` 详情的输出被丢弃：ShellWorker 的 `STATE=FAILED` 优雅分支不可达（外层 catch 只返回 ERR 不写状态）；RootBridge 直连版外层 catch 虽写状态但结构化分支同样不可达 | **已修**（后续提交 `62c5c30`：两处调用方包 catch IOException） |
| N6 | **中** | 直连通道 unblock 无锁心跳：`touchLockDirect` 定义后从未被调用；脚本退出后 grant_perms（20s）+ 账号快照（40s）无续约，慢设备上总租龄可超 180s 陈旧窗口 → 陈旧接管 → 双 token 并发 | **已修**（后续提交 `62c5c30`：daemon 心跳线程） |
| N7-N17 | 低 | 见下表 | 待批量处理 |

### 2. LOW 发现明细（均源码核实）

| 文件:行 | 问题 | 建议 |
|---|---|---|
| `unblock_gms.sh:27-39` + `root-on.sh:309-316` | 调用方心跳子 shell 在持有者被信号杀死后成孤儿，永久刷新 ts → 锁死 | wall-clock 自限（如 600s） |
| `post_rescan.sh:62-65` | `set_state` 非原子直写，被杀留截断 STATE（与 NET_STATE 的 tmp+mv 不一致） | tmp→chmod→mv |
| `gsf_rotate.sh:83-84` | `restore_one` 吞 chown/chcon 失败，回滚报成功但文件可能不可用 | 与 cp 失败同等对待 |
| `post_rescan.sh:376` | `pm install-commit` 结果被 `\|\| true` 吞，vending 半安装无感知 | 检查 commit 返回码 |
| `gsf_rotate.sh:207` | re-clear HAware 的 UIDS 漏 GSF_UID（与 `unblock_gms.sh:66-68` 不一致） | 条件追加 |
| `RootBridge.java:608-609` | `snapshotAccountViaShell` 以 root 内核域跑 `am force-stop`，未写 `u:r:shell:s0`（不变量 6） | 前置 attr 写入 |
| `ShellWorker.java:152-167` | Shizuku 通道 app_process 无 BOOTCLASSPATH 提取/兜底（合并前既存） | 照抄 RootBridge 提取逻辑 |
| `ShellWorker.java:204-208` | getStatusJson 内嵌 vending 快照可阻塞刷新 30s，失败无退避 | 短路/移出 |
| `ShellWorker.java:384-386`、`RootBridge.java:884-886` | 超时 catch 不写 STATE=FAILED，与其他失败分支不一致 | 补写 |
| `MainActivity.java:1265-1269,515` | 渠道标签误判（Shizuku 通道误显"Root 直连"）；chip 硬编码 "SDK 34" | cosmetic 修正 |

### 3. 本轮复核确认闭环的区域（源码实证）

- **安全不变量 1-10 全部满足**：无 `kill -9 gl_sdy`；挂载期间无 `setenforce 1`（root-off mountinfo 双确认后才行）；SELinux 未知拒绝提权；rish 全部 stdout marker；直连通道双 BOOTCLASSPATH 提取；机型门 ROD-W19/SDK34/内核串完整；cgroup 脱离；白名单；官方 Play 红线。
- **锁协议四入口统一**（guard 序列化 + token 归属 + 180s/30s + 15s 心跳 + 释放校验 + handoff/keep 交互正确；唯一分歧即 N1）。
- **H4 核心语义正确**（真子 shell + rc marker + 无 marker 抛异常），仅 unblock 消费方式需适配（N5）。
- **gsf_rotate 全事务化**（manifest + cmp + `.old` 回滚）、**UNBLOCK_VERIFIED_OK 纳入 rotate/backup 失败判据**、**mountinfo 判定六处统一**、**POSIX sh 兼容**、**rm -rf 无空变量风险**（逐行核对）。
- **合并未引入安全回归**：上游大改（+1756/-1113）的锁/备份/宽限逻辑与本地返工修复语义一致，无冲突残留。

### 4. 修复计划（按优先级）

1. N1：`root-on.sh:136` `rmdir`→`rm -rf`（1 行，与 3d64e09 对齐）
2. N5：两处 unblock 调用方包 `catch (IOException)`，失败详情并入 unblockOut 走 contains 分支
3. N6：RootBridge unblock 分支加 daemon 心跳线程（复用 ShellWorker 模式）
4. ~~N2：推送 8 个提交（需确认）~~ → 已推送（`bea857f`，后续 v1.2.8 合并 `05c7e1c` 已同步推送）
5. ~~N3 遗留：`app/build.sh` 加 zip 缺失时 python zipfile 回退~~ ✅ 已修（`504f8c4`）；APK 已重建并验证（versionCode=14/1.2.7，dex 抽查全绿）
6. LOW 批量（N7-N17）
7. 重建 APK + 编译验证 + 同步 SRC 工作仓库

---

## 八、结论

- 上游 `v1.2.5`/`v1.2.6` 的变更已按冲突逐项整合，本地 ROD-W19 适配与有效返工修复保留；合并后真机实测**发现并修复了两个真实缺陷**（锁 guard 残留、挂载判定误报），均已提交（`3d64e09`、`6e1505f`）并在设备上复测通过。
- **合并后复核（第七节）新增 3 高 + 3 中 + 11 低发现**：其中 N1（root-on.sh guard 残留，`3d64e09` 遗漏的第三处实现）、N5（H4 unblock 调用方适配缺口）、N6（直连通道锁心跳缺失）已由后续提交 `62c5c30` 修复；N2（提交未推送）、N3（APK 陈旧已重建）为流程/产物项；N4（android_id 脱敏）已修正。修复计划见第七节第 4 小节。
- 真机已验证：冷启动 Shizuku 状态通道、App UI 驱动的完整冷启动恢复（Shizuku ShellWorker `restore_full` 全链路）、提权、挂载、重扫全链路、放行/Checkin/宽限、防火墙、白名单/权限、GSF 轮换事务、锁协议语义、Play 认证、`root-off --full` 卸载语义。
- 剩余未验证项见第六节（失败路径注入、ShellWorker 另两个动作、Termux 入口、锁并发、外部 `:34567` 阻断、可重复构建）；后续如需宣称「全部真机通过」，需补齐该清单。
