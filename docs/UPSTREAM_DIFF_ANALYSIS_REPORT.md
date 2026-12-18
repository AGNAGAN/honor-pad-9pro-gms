# 当前仓库与上游差异分析报告

- 日期：2026-12-18
- 当前仓库：`AGNAGAN/honor-pad-9pro-gms`，`HEAD = 06259c7`（`main`；2026-12-18 已合并 v1.2.7、修复 N1/N5/N6 与应用数据还原时机，真机 PASS）
- 上游仓库：`Dytchem/honor-pad-v8pro-gms`
  - `upstream/main = c7a19ec`（v1.2.6）
  - 最新 tag：`v1.2.7 = 4001e12`（位于 `upstream/fix/auto-rotate-stability`）
- 基线说明：本报告以最新上游 **v1.2.7** 为对比基线。v1.2.7 已于 2026-12-18 吸收本 fork 代码审查中的部分通用修复（H3/H4 子集/M1/M2/H6），因此这些不再属于“尚待回传”的差异。

---

## 一、总体结论

- 相对 v1.2.7：代码文件 10 个、文档/资源文件 12 个存在差异，共 `+1971 / -287` 行。
- 差异分为三类：

| 类别 | 性质 | 处理建议 |
|---|---|---|
| A. 通用 bug 修复 / 可靠性增强 | 与机型无强绑定，修复上游同样存在的缺陷 | 剥离 W19 改动后提交上游 |
| B. ROD-W19 独有机型适配 | 针对 W19 实测问题或 W19 需求新增 | 不直接提交上游，或待 W09 验证后再评估 |
| C. 上游 v1.2.7 已吸收 / fork 落后项 | 上游已合入或已有更新实现 | 先合并/对齐 v1.2.7，不是新回传内容 |

---

## 二、A 类：可提交上游的通用 bug 修复

### A1. 统一恢复锁协议（最高优先级）

**涉及文件**

- `scripts/device/post_rescan.sh:40-261`
- `app/src/com/dytchem/rodgms/RootBridge.java:34-38, 363-546`
- `app/src/com/dytchem/rodgms/ShellWorker.java:54-75, 280-400`
- `scripts/termux/root-on.sh:30-180`
- `scripts/device/unblock_gms.sh:18-42`

**相对上游新增**

- `.guard` 短互斥目录，串行化锁检查与 stale 抢占，避免并发 `rm -rf + mkdir` 竞态。
- token 所有权：只有持有匹配 token 的调用方才能释放锁，避免误删他人锁。
- 180s 租约 + 15s 心跳，避免 `post_rescan` 长流程超过租约被抢占。
- stale guard 回收支持 token/ts 为空或损坏时按目录 mtime 回退，30s 可回收。
- `unblock_gms.sh` 作为被调用方时只刷新租约、不释放调用方锁。
- 修复成功路径 `rmdir` 无法删除非空 guard 导致的约 30s 锁残留问题。

**上游现状**：v1.2.7 仍是简单 `mkdir + ts` 锁，存在 stale 抢占竞态、跨通道误删、长流程租约过期问题。

**提交前障碍**

- `scripts/termux/root-on.sh:136` 仍使用 `rmdir "$GUARD"`，同协议其他实现已改为 `rm -rf`，需先修复（N1）。
- `RootBridge.touchLockDirect()` 已定义但未使用，直连 root 通道 unblock 流程缺少持续心跳（N6）。

---

### A2. 挂载判定改用 `/proc/self/mountinfo`，并检查 mount 返回码

**涉及文件**

- `app/src/com/dytchem/rodgms/RootBridge.java:647, 825, 837-844`
- `app/src/com/dytchem/rodgms/ShellWorker.java:83-88, 143, 340-347`
- `scripts/termux/root-on.sh:334`

**修复内容**

- 将 `pm list packages -s | grep gms` 判定替换为：
  `文件存在 && grep -q 'gms_sys' /proc/self/mountinfo`
- 将 `mount --bind ... || true` 替换为显式 `rc1/rc2` 检查。
- 修复两类假判定：
  - 冷启动 PMS 惰性扫描导致假 `MOUNTED`，`restore_full` 误返回 `ALREADY_MOUNTED` 跳过恢复；
  - toybox `mount | grep gms_sys` 不输出 bind 源路径导致挂载成功却报 `MOUNT_FAILED`。

**评价**：通用性很强，与机型无绑定，建议优先提交上游。

---

### A3. Checkin 备份与 GSF 轮换的事务化

**涉及文件**

- `scripts/device/unblock_gms.sh:264-350, 396-412`
- `scripts/device/gsf_rotate.sh:66-180, 257-312`

**修复内容**

- `unblock_gms.sh`：
  - `checkin_backup` 更新改为 `tmp -> chmod 600 -> cmp -> 旧文件备份 -> 发布 -> 失败全量回滚`。
  - 增加 `CHECKIN_BACKUP_UPDATED` / `CHECKIN_BACKUP_UPDATE_FAILED`。
  - 将备份更新失败纳入 `UNBLOCK_VERIFIED_OK` 成功判据。
- `gsf_rotate.sh`：
  - `rotation_prev` 原子 staging + manifest 记录实际存在的文件。
  - `restore_one` 只恢复 manifest 中记录的文件，temp + cmp + chmod 后 `mv`，缺失备份显式失败。
  - 新身份备份更新失败时回滚所有已发布文件并回滚身份轮换。
- 增加 `UNBLOCK` 历史日志 `backup_failed` 字段与 `grace_valid` 输出。

**评价**：通用可靠性修复，适合上游。

---

### A4. `root-off.sh --full` 惰性卸载兜底与 mountinfo 校验

**涉及文件**

- `scripts/termux/root-off.sh:33`

**修复内容**

- `umount` 失败时回退 `umount -l`，解决 GMS 持有 APK 时普通卸载返回 `EBUSY` 的问题。
- 用 `/proc/self/mountinfo` 中是否仍有 `gms_sys` 判断卸载结果，确认后再 `setenforce 1`。

**评价**：典型通用 bug 修复，建议提交上游。

---

### A5. UI 区分“确认不兼容”与“状态读取不完整”

**涉及文件**

- `app/src/com/dytchem/rodgms/MainActivity.java:1311-1330`

**修复内容**

- `compatOk=false` 时，若 `model/sdk/kernel` 缺失，不再直接判定“设备或内核不兼容”并禁用所有按钮，而是显示“状态读取不完整”并允许用户刷新重试。
- 只有身份字段完整且确认不匹配时才硬拦截。

**评价**：通用 UI/状态机修复，适合上游。

---

### A6. `root-on.sh` SELinux 状态读取重试与未知状态拒绝

**涉及文件**

- `scripts/termux/root-on.sh:260-285`

**修复内容**

- `getenforce` 通过 `rish` 读取时重试 3 次，避免空输出被误判。
- `Permissive` 且 `:34567` 未开放时拒绝重复提权。
- 未知/空状态直接拒绝提权，不再默认当作 `Enforcing`。

**评价**：符合项目安全不变量，通用修复，建议提交上游。

---

### A7. 放行后再次受限重试与日志增强

**涉及文件**

- `scripts/device/unblock_gms.sh:362-378, 396-408`
- `app/src/com/dytchem/rodgms/MainActivity.java:1545-1556`

**修复内容**

- `post-checkin` 重新放行增加最多 3 次重试，避免瞬时失败直接终止恢复。
- `MainActivity` 区分 `DeadObjectException`、`Connection reset`、`SocketTimeout` 等连接重置类异常日志。
- `unblock_gms.sh` 历史日志新增 `backup_failed`、输出新增 `grace_valid`。

**评价**：中小型通用改进，可随 A3 一起提交或单独提交。

---

### A8. 状态探测双 BCP 提取增强（部分已被上游吸收）

**涉及文件**

- `app/src/com/dytchem/rodgms/RootBridge.java:657-670`

**当前差异**

- 上游 v1.2.7 已有从 `zygote64/system_server` 读取 `BOOTCLASSPATH` + `DEX2OATBOOTCLASSPATH` 的循环。
- 本 fork 额外增加：
  - PID 1 兜底；
  - 两个变量独立收集，避免互相覆盖；
  - 静态回退值。

**评价**：属于通用健壮性增强，但上游已有相近实现，优先级中低。

---

### A9. 其他低优先级通用改动

- `scripts/device/post_rescan.sh:13` 增加 `umask 022`（低优先级，主要影响新创建文件默认权限）。
- **不建议直接提交**：`RootBridge.sendRootCommand()` 对 `rc!=0` 直接抛异常（`RootBridge.java:197-199`）。上游 v1.2.7 仅对“无 marker EOF”抛异常。该改动会导致 `unblock_gms.sh` 以非 0 退出时详细 `UNBLOCK_VERIFY_FAILED` 输出被异常吞掉，并可能使 `ShellWorker` 的 `STATE=FAILED` 分支不可达（N5），需先修复调用方捕获逻辑或对齐上游行为。

---

## 三、B 类：ROD-W19 独有机型适配（不应直接提交上游）

### B1. 机型门禁、文案与资源标识

**涉及文件**

- `app/src/com/dytchem/rodgms/RootBridge.java:46, 548-551` — `EXPECTED_MODEL = "ROD-W19"`
- `app/src/com/dytchem/rodgms/ShellWorker.java:113` — 不兼容提示改为 ROD-W19
- `scripts/termux/root-on.sh:2, 243-245` — 注释与机型门禁改为 ROD-W19
- `app/src/com/dytchem/rodgms/MainActivity.java:472` — 页面副标题改为“HONOR Pad 9 Pro（柔光版）”
- `tools/HonorNetworkControl.java:11` — 注释改为 ROD-W19
- `README.md`、`AGENTS.md`、`docs/REPRODUCE.md`、`docs/TECHNICAL_NOTES.md`、`assets/*.svg` — 机型名称、MagicOS 版本、设备实测数据、release 链接等。

**注意**

- 现有 `docs/W19_CODE_CHANGES.md` 写的是“允许 `ROD-W09 || ROD-W19`”，但实际代码是严格只允许 `ROD-W19`。文档与实现不一致，需修正文档或调整门禁。

---

### B2. 开机剪枝下的账号/应用数据持久化（W19 核心适配）

**涉及文件**

- `app/src/com/dytchem/rodgms/RootBridge.java:34, 606-635, 775-814, 853-870`
- `app/src/com/dytchem/rodgms/ShellWorker.java:265-312, 352-370`
- `scripts/device/post_rescan.sh:270-315`

**内容**

1. `snapshotAccountViaShell()`：
   - 快照前 `am force-stop` GMS/GSF + `sleep 2` 防 SQLite 撕裂；
   - 原子 staging + `mv`；
   - 备份 GMS/GSF `databases/shared_prefs` 与 `accounts_ce/de.db`；
   - 文件数 `> 3` 安全门，失败返回 `NO_ACCOUNT_DATA`；
   - 直接以 root 通道读取 0700 应用私有目录。
2. 挂载后、重扫前还原 GMS/GSF 应用数据：
   - `RootBridge.restore_full` 与 `ShellWorker.restore_full` 双通道实现；
   - 动态从 `packages.list` 解析 GMS/GSF uid，失败输出 `APP_DATA_SKIP_NO_UID`；
   - `chown` + `chcon privapp_data_file:s0:c512,c768`。
3. `post_rescan.sh` 框架 down 窗口还原账号数据库：
   - `pkill -9 system_server` 后等待最多 20s 确认旧进程死亡；
   - 仍存活则 `SYSTEM_SERVER_STILL_ALIVE` 跳过还原；
   - CE 可读且备份存在才还原 `accounts_ce.db`/`accounts_de.db`，设置 `system:system` + `system_data_file`。

**定性**

- 该问题在 ROD-W19 实测为“重启后 Google 包未挂载 → PMS 剪枝应用数据与账号”，W09 未验证；
- 上游 v1.2.7 提交说明明确写明 “account snapshot/readiness feature intentionally not included”；
- 应作为 W19 专属适配保留，不建议直接提交上游（如要提交，应作为“可选机型兼容功能”，且先补齐 W09 证据）。

---

### B3. 状态回读与橙卡修复（W19 适配报告中的“修复 2”）

**涉及文件**

- `app/src/com/dytchem/rodgms/RootBridge.java:672-674, 695, 741`
- `app/src/com/dytchem/rodgms/MainActivity.java:1272-1278`

**内容**

- 状态探测缺 `DEX2OATBOOTCLASSPATH` 导致 `app_process` SIGABRT、android_id 为空的问题（本 fork 增加 PID1 兜底 + 静态回退，见 A8）。
- `state_aid` 从 `gms_net.state` 兜底。
- `unblockVerified` 从历史日志中的 `UNBLOCK_VERIFIED_OK` 回读。
- UI 的 `missingId` 条件改为“android_id 为空且未验证过”，避免状态回读失败时误报“缺少 GSF android_id”。

**定性**

- 根因与 MagicOS 8 / Android 14 的 ART 环境相关，部分具有通用性，但 `unblockVerified`/`state_aid` 兜底与 W19 橙卡修复强绑定；建议随 W19 适配保留，若上游认可可单独评估。

---

### B4. 账号服务就绪门控与 UI 适配

**涉及文件**

- `app/src/com/dytchem/rodgms/RootBridge.java:675-682, 744-746`
- `app/src/com/dytchem/rodgms/ShellWorker.java:138-155` 等状态字段传递
- `app/src/com/dytchem/rodgms/MainActivity.java:113, 1237, 1273, 1383-1392`

**内容**

- 新增 KV 字段：`bootReady`、`accountServiceReady`、`gmsAlive`、`accountPresent`、`accountReady`、`accountBackupReady`、`unblockVerified`。
- 四条件判定 `accountReady`：
  - `sys.boot_completed == 1`
  - `service check account` 存在
  - GMS 进程存在
  - `dumpsys account` 含 `type=com.google`
- UI 在 `accountReady=false` 时显示“系统服务就绪中…”，禁用主按钮，并每 10s 轮询刷新。
- `accountBackupReady` 在 GMS 状态副标题显示“账号已备份”。

**定性**

- 属于 W19 独有“恢复链完成但 system_server/账号服务尚未就绪”的体验与状态机适配，上游明确未接收，不应提交上游。

---

### B5. W19 专属文档与审计报告

**新增/修改**

- `docs/W19_ADAPTATION_REPORT.md`
- `docs/W19_CODE_CHANGES.md`
- `docs/W19_PITFALLS.md`
- `docs/CODE_REVIEW_REPORT.md`
- `docs/UPSTREAM_BACKPORT_REPORT.md`
- README/AGENTS/TECHNICAL_NOTES/REPRODUCE 中关于 W19 剪枝、账号快照恢复、W19 机型限制与 release 链接的描述。

**定性**：均为 fork 专属文档，不应提交上游。其中 `UPSTREAM_BACKPORT_REPORT.md` 仍以 v1.2.4 为分叉点，内容已过时，需要按 v1.2.7 重新生成。

---

## 四、C 类：上游 v1.2.7 已吸收 / fork 落后于上游的部分

这些不属于“新提交上游”的内容，但当前 fork 尚未合并 v1.2.7，存在重复或冲突，建议先 merge/rebase。

| 项目 | 上游 v1.2.7 | 当前 HEAD |
|---|---|---|
| GSF 缓存清理 | `rm -rf` 清理 GMS/Play 缓存（H3） | 已有相同实现 |
| `sendRootCommand` | 子 shell + marker + EOF 无 marker 抛异常（H4 子集） | 额外对 `rc!=0` 抛异常，需注意 N5 |
| `execShell` 超时 | 60s + reader + destroyForcibly（M1） | 30s |
| 状态探测超时 | 15s → 30s（M2） | 30s |
| ShellWorker UID 解析 | `packages.list` 优先，`dumpsys` 回退（H6） | `dumpsys` 优先，`packages.list` 回退，默认 10306 |
| 宽限过期动作 | `rotate_grace`（`FORCE_ROTATE=1`） | 仍调用 `unblock_only` |
| 宽限状态日志 | `GRACE_DECISION` | 无 |
| 最终校验失败兜底轮换 | `GRACE_FALLBACK_ROTATE` | 无 |
| 版本号 | `1.2.7 / versionCode 14` | `1.2.6 / versionCode 13`，`MainActivity` 回退版本仍为 `1.2.6` |

**建议**：先把 `v1.2.7` 合并进 fork，再在此之上剥离 W19 专属改动提交上游 PR，避免覆盖上游刚合入的宽限轮换修复与稳定性回传。

---

## 五、回传上游前需要处理的本地遗留问题

> **修复进度（2026-12-18）**：N1/N5/N6 与 UI 分隔符已修（提交 `62c5c30` + catch 顺序修正 `248f962`）；文档不一致已修（`35bb5f5`）；build.sh zip 回退已修（`504f8c4`）；APK 已按 v1.2.7 内容重建并验证（versionCode=14/1.2.7，dex 抽查全绿）；第 6 条设计边界已由 `097dc04` 解决（应用数据还原移至重扫后，真机 `APP_DATA_RESTORED` PASS）。以下为修复后状态存档。

1. ~~**N1（高）**：`scripts/termux/root-on.sh:136` 成功清理 guard 仍用 `rmdir`，应改为 `rm -rf`，与 `post_rescan.sh`、`RootBridge` 保持一致。~~ ✅ 已修（`62c5c30`：`rm -rf "$GUARD"`）。
2. ~~**N5（中）**：`RootBridge.sendRootCommand()` 对 `rc!=0` 直接抛异常，导致 `unblock_gms.sh` 的 `UNBLOCK_VERIFY_FAILED` 详情丢失，且 `ShellWorker` 外层 `catch` 不写 `STATE=FAILED`。~~ ✅ 已修（`62c5c30`：两处 unblock 调用方补 `catch (IOException)`；`248f962`：修正 catch 顺序——`SocketTimeoutException` 必须先于 `IOException` 捕获，否则 javac 报不可达分支）。
3. ~~**N6（中）**：`RootBridge.touchLockDirect()` 定义后未调用，直连 root 通道 unblock 后 `grant_perms` + 账号快照期间无心跳续约，慢设备可能超过 180s 租约。需要补 daemon 心跳线程。~~ ✅ 已修（`62c5c30`：`rodgms-lock-heartbeat` daemon 线程，finally interrupt）。
4. ~~**文档不一致**：~~ ✅ 已修（`35bb5f5`）：
   - ~~`W19_CODE_CHANGES.md` 声称机型门允许 `ROD-W09 || ROD-W19`，实际代码只允许 `ROD-W19`。~~ 已改为严格 ROD-W19 描述。
   - ~~`CODE_REVIEW_REPORT.md` 仍写 HEAD=`10c06f7`、8 个提交未推送~~ 已更新为合并 v1.2.7 后的实际 HEAD 与 N1/N5/N6 已修状态。
   - ~~`UPSTREAM_BACKPORT_REPORT.md` 基于 v1.2.4，需更新到 v1.2.7。~~ 已标注为历史文档，指向本报告。
5. ~~**UI 小问题**：`MainActivity.java:1278` 使用 `" ﾷ 账号已备份"`，分隔符字符异常，建议改为 `" · 账号已备份"`。~~ ✅ 已修（`62c5c30`：改为 `" · 账号已备份"`）。
6. ~~**设计边界**：重扫前应用数据还原依赖 `packages.list` 中的 GSF uid；冷启动重扫前该行可能不存在，会触发 `APP_DATA_SKIP_NO_UID`。~~ ✅ 已修（`097dc04`：还原块移至 `post_rescan.sh` 重扫后，真机 `APP_DATA_RESTORED gu=10167 gs=10167` PASS；备份 205 文件）。

---

## 六、建议的上游提交拆分顺序

1. **合并上游 v1.2.7**，解决 6 个文件的重复/冲突，保留 W19 改动。
2. PR 1：**统一恢复锁协议**（A1，含 N1/N6 修复）。
3. PR 2：**挂载判定改用 mountinfo + 返回码检查 + root-off 惰性卸载**（A2/A4）。
4. PR 3：**checkin_backup / gsf_rotate 事务化与放行重试**（A3/A7）。
5. PR 4：**UI 状态读取不完整区分与异常分类**（A5/A9 中可提交部分）。
6. PR 5：**root-on SELinux 状态重试与未知状态拒绝**（A6）。
7. 所有 PR 必须剥离：
   - `ROD-W19` 机型门与文案；
   - `ACCOUNT_BACKUP` / `snapshotAccountViaShell` / 应用数据还原 / accounts down 窗口还原；
   - `accountReady` / `accountBackupReady` / `unblockVerified` UI 门控；
   - `docs/W19_*`、`CODE_REVIEW_REPORT.md`、`UPSTREAM_BACKPORT_REPORT.md` 及 W19 专属 README/AGENTS/SVG 改动。

---

## 七、回传执行记录（2026-12-18）

按上述顺序已全部执行完毕（5 个 PR 均已推送 `origin/pr-*` 并提交至上游，全部 open、base=main、W19 剥离终审为零泄漏）：

| PR | 分支 @ 提交 | 回传内容 | 规模 |
|---|---|---|---|
| [#1](https://github.com/Dytchem/honor-pad-v8pro-gms/pull/1) | `pr-mountinfo` @ `303607d` | A2/A4：mountinfo 挂载判定 + rc1/rc2 检查 + root-off 惰性卸载 | 4 文件 +22/-21 |
| [#2](https://github.com/Dytchem/honor-pad-v8pro-gms/pull/2) | `pr-backup-transactional` @ `e2f723b` | A3/A7：checkin/gsf 备份事务化 + 放行重试 | 2 文件 +233/-53 |
| [#3](https://github.com/Dytchem/honor-pad-v8pro-gms/pull/3) | `pr-lock-protocol` @ `146f853` | A1：统一恢复锁协议（含 N1/N6 修复、javac stub 编译验证） | 5 文件 +705/-107 |
| [#4](https://github.com/Dytchem/honor-pad-v8pro-gms/pull/4) | `pr-selinux-retry` @ `fd62777` | A6：getenforce 重试 + 未知状态拒绝提权 | 1 文件 +21/-4 |
| [#5](https://github.com/Dytchem/honor-pad-v8pro-gms/pull/5) | `pr-ui-status` @ `e0a57db` | A5/A9 可提交部分：UI 状态读取不完整区分 + 异常分类日志 | 1 文件 +25/-9 |

未回传（有意保留在 fork）：
- A8 双 BCP 增强的上游差异（PID1 兜底/独立收集/静态回退）——上游 v1.2.7 已有相近实现，差异过小不值得单独 PR；
- A9 的 `rc!=0` 严格语义——与上游行为分歧，且已在本 fork 以 N5 修复（`62c5c30` + catch 顺序修正 `248f962`）消化；
- B 类全部 W19 专属内容与 W19 文档。

后续：等待上游作者 review；本地 `main`（`06259c7`）含全部 W19 适配与修复，待推送确认。
