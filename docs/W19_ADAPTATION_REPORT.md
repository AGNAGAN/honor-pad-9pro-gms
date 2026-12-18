# ROD-W19 适配报告（honor-pad-9pro-gms）

- 日期：2026-12-16（适配完成，终验核销）
- 设备：HONOR ROD-W19（MagicOS 8.1.0.230，Android 14 SDK 34，内核 `5.10.66-android12-9-ge639f4185278` 与项目 target 表逐字符匹配，BL locked green）
- 性质：如实报告——区分「实测」与「未验证」

---

## 一、总体结论

**honor-pad-9pro-gms 在 ROD-W19 上完成适配，全链路闭合。** GhostLock 提权链在内核层完全适配（逐字符命中）；不适配点全部在上层（应用配置、部署产物、恢复流程、UI 层），共 12 个坑（详见 `W19_PITFALLS.md`），全部实测闭合。

部署链核心（提权 → 挂载 → 注册 → 放行 → 白名单 → checkin → 账号持久化）全部实测通过；APK 四次重建（16:51 修复1+2 → 17:0x 快照 root 直跑 → 17:37 就绪门控 → 18:08 审查修正），签名验证通过。

## 二、适配范围

| 层 | 适配内容 | 实测 |
|---|---|---|
| 内核/EXP | 内核串逐字符匹配，GhostLock 利用链 15-90s 稳定提权 | ✅ |
| 机型门 | RootBridge.isCompatDevice 增容 ROD-W19（内核/SDK 门不动） | ✅ |
| 部署产物 | privapp XML 根标签修复（`<permissions>` + 453 条）；dex 从 .java 重建 | ✅ |
| 恢复流程 | 修复1（boot 剪枝的账号/数据持久化）+ 就绪门控 + snapshot_account | ✅ |
| 状态回读 | 修复2（双 BCP env + 双保险） | ✅ |

## 三、终验矩阵（全部实测核销）

| 项 | 结果 |
|---|---|
| dumpsys account 有 com.google 且 Play 自动登录（不弹登录） | ✅ 问题2 闭合 |
| 橙卡消除 + UNBLOCK_VERIFIED_OK（aid=3602… 进 app 状态日志） | ✅ 问题1+回读闭合 |
| checkinBackupReady=1 + accountBackupReady=1 | ✅ 双备份就绪 |
| 快照自动化端到端（登出态→登录态两次快照，重启后恢复新快照非黄金副本） | ✅ |
| 5.5 差异核对 | ✅ 真缺失仅 cast/backupencryption/cpg_ex（GMS 自清理，快照==live），无关键库缺失 |
| 5 次重启→恢复循环 | ✅ 账号/aid/unblock 三绿每次复现，无 panic/oops、无 bootloop、down 窗口还原无竞态 |

## 四、耐久性（重启→恢复循环实测）

| 循环 | DONE | 账号就绪 | Δ |
|---|---|---|---|
| 15:08（首验） | — | ~15:14 | ~6min（最坏观测） |
| 16:3x | 16:38 | 16:39+ | <2min |
| 17:16 | 17:17 | 17:22 | ~5min（竞态实证） |
| A（17:39） | 17:40:33 | ~17:42 | ~2min |
| B（17:44） | 17:50:28 | ~17:51 | ~1min |

读数异常说明：循环 B 期间 boot_id 连变 + adb 掉线——判别为 EXP 每次重跑的 boot_id 劫持刷新（GhostLock 已知行为）+ system_server kill 窗口的 adb 抖动（uptime 单调+boot_id 稳定复核通过），非设备重启、非崩溃；app 自动恢复链在抖动后自愈。

## 五、上游贡献清单（最终版）

**可提交**：
1. 修复1：boot 剪枝的账号/数据持久化（应用数据还原 + accounts_ce/de 框架 down 窗口还原 + pidof 断言门控 + 动态 uid）
2. 修复2：getStatusDirectRoot 双 BCP env + 双保险回读
3. snapshot_account：root 直跑 + 快照前 force-stop（撕裂防护）+ 原子 staging + NO_ACCOUNT_DATA 安全门 + 放行后自动触发
4. 就绪门控：boot_completed + account 服务 + GMS pid + dumpsys account 四条件
5. build.sh Java 优先 + smali 与 .java 同步（仓库陷阱修复）——**已在 fork 内入库**（commit `0e6cbc4`）
6. 453 条 `<permissions>` XML 模板（或生成脚本）——唯一导致 system_server 崩溃的失败模式，上游不提供；manifest 派生的权限清单非 Google 专有 APK，不违反分发政策
7. W19 机型门

**不提交**：
- I18N 相关改动（dex 版本×环境交互效应，项目原配置正确）
- `uncertified_status=1`（侧载+锁 BL 无 CTS，预期，仅影响 Play 认证标识）

## 五-bis、上游 v1.2.5 合并

上游在分叉后新增 `a8f502b`（v1.2.5: GSF checkin rotation），已通过 cherry-pick 合并到 fork。合并引入的新功能：

- **`gsf_rotate.sh`**（176 行）：换新 GSF ID 刷新 ~25h 临时宽限；仅清 checkin 身份文件，不清应用数据/账号
- **`rotate_grace` action**：App 新增「换新认证宽限」按钮 + 宽限失效自动触发
- **`uncertifiedExpiryMs`**：全链路状态传递（RootBridge → ShellWorker → MainActivity）
- **`unblock_gms.sh` 轮换触发**：检测 `uncertified_status != 1` / 过期 / 剩余 < 6h / `FORCE_ROTATE=1`

冲突解决：fork 的健壮实现优先（多 pid BCP 循环、accountReady 门控），上游新功能完整接受。详见 `docs/W19_CODE_CHANGES.md` §八。

## 六、定性边界（如实标注）

- **上游循环设计成立**：README 明写「重启后挂载/提权失效」，§5 即「每次重启后操作」，v1.2.1 已有 post_rescan 每次开机离线恢复 vending 分包——每次开机的循环本来就是上游一等公民
- **被证伪的是**：README「重启后已登录账号/已装应用全部保留在 /data」——W19 上不成立（应用数据+accounts 条目被剪枝）
- **框架**：作者补了一半剪枝（/data/app 有 vending_update；/data/user/0+accounts 无覆盖）——本适配是补全快照模式，非范式转换
- **边界**：剪枝仅在 W19 实测，W09 未测；上游持久化声明对 W09 可能成立（机型/MagicOS 差异），当前证据只够断言「该假设在 W19 被证伪」，不足以断言上游设计错误

## 八、后续更新（2026-12-18）

- 上游 v1.2.7 已合并（`8c0dcb5`）；N1/N5/N6 等遗留修复完成（`62c5c30`/`248f962`/`504f8c4`）
- 应用数据还原时机缺陷（重扫前 `APP_DATA_SKIP_NO_UID`）已修复（`097dc04`：还原移至 `post_rescan.sh` 重扫后），真机验证登录态自动恢复 PASS（备份 205 文件、`APP_DATA_RESTORED`、账号/数据三绿，详见 `REAL_DEVICE_TEST_CHECKLIST.md`）
- 通用修复已回传上游 PR #1–#5（mountinfo/事务化备份/统一锁协议/SELinux 重试/UI 状态区分）；W19 专属内容保留 fork
- 本报告与 `W19_PITFALLS.md` 为 12-16 过程记录；代码现状以仓库 HEAD 为准（`W19_CODE_CHANGES.md` §九 变更记录链）

## 七、遗留与回滚

- 收尾项：点「缓存新版 Play + 授权」填 0 分包缓存（vending_update，止住每次重下 55.x）
- 回滚：宿主机黄金副本 `/tmp/opencode/gms/backup_20261216_1620/`；设备侧 `account_backup/` 删除+重启即回剪枝干净态
- 关键取证：`/tmp/opencode/gms/pulled/`（logcat_live2、dmesg_live2——XML 崩溃栈与 dmesg 无 panic 的实证）
- WebView 线报告：`/home/agn/clone/adb/root/ghostlock/WebView切换终局报告.md`（另一条线，系统级切换路线已关闭）
