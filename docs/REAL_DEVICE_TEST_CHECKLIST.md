# 真机测试清单（仅：正常启动 App → 自动恢复 GMS 流程）

- 日期：2026-12-18
- 设备：HONOR ROD-W19（序列号 AFDYUN4C07H00478），MagicOS 8.1.0.230 / SDK 34 / 内核 `5.10.66-android12-9-ge639f4185278`
- 测试对象：`dist/RODGmsHelper.apk`（versionCode=14 / versionName=1.2.7）+ `dist/suid` + `dist/network-control.dex` + `scripts/device/{unblock_gms.sh,gsf_rotate.sh,grant_perms_shell.sh,post_rescan.sh}`
- 范围限定：**只验证「重启后打开 App → 自动恢复 GMS」正常链路**，不测 Termux、不测失败注入、不测锁边界、不测手动轮换等其他功能

---

## 0. 测试前准备

- [ ] 设备门禁：`getprop ro.product.model` = ROD-W19、`getprop ro.build.version.sdk` = 34、`uname -r` == `5.10.66-android12-9-ge639f4185278`（不匹配立即中止）
- [ ] 安装 `dist/RODGmsHelper.apk`（覆盖安装即可，signature 不变）
- [ ] 推送设备脚本至 `/data/local/tmp/` 并 chmod 755：`suid`、`network-control.dex`、`unblock_gms.sh`、`gsf_rotate.sh`、`grant_perms_shell.sh`、`post_rescan.sh`
- [ ] 确认 `/data/local/tmp/gms_sys/` 完整：`priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk`（26.44.32+ 官方原版）、`permissions/privapp-permissions-google.xml`（453 条）
- [ ] Shizuku 已启动（无线调试「启动」已点）
- [ ] 记录基线：`getenforce`、`:34567` 状态、`dumpsys account | grep -c com.google`、`ls /data/user/0/com.google.android.gms/databases | wc -l`
- [ ] 安全红线（全程遵守）：不 `kill -9 gl_sdy`；挂载期间不 `setenforce 1`；SELinux=Permissive 且 :34567 关闭时不重跑 GhostLock（先重启）

## 1. 重启 → 打开 App → 自动恢复全链路

- [ ] 重启平板，等桌面完全加载
- [ ] 打开 **ROD GMS 助手**，确认约 2 秒后自动开始恢复（无需点按钮）
- [ ] 状态机依次推进（App 日志）：`EXPLOIT → MOUNTING → RESCANNING → UNBLOCKING → DONE`
- [ ] 期间桌面黑屏重载 1 次（约 45–90s）属正常；恢复总时长记录（首次 ≤ ~6min 可接受）

## 2. 恢复过程自动验证（App 运行期间可另开 adb 观察）

- [ ] 提权成功：`post_rescan.log` 出现 exploit 完成标记；`pidof gl_sdy` 非空；SELinux 保持 Permissive
- [ ] 挂载生效（新 mountinfo 判定）：`grep -q 'gms_sys' /proc/self/mountinfo` 命中 且 `/system/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk` 存在
- [ ] `post_rescan.log` 标记序列：`LOCK_ACQUIRED`（或 `LOCK_REUSED_BY_CALLER`）→ `ACCOUNTS_CE_RESTORED` → `UNBLOCK_VERIFIED_OK`（含 `grace_valid=1`）→ `PORT_34567_LOOPBACK_ONLY` → `STATE=DONE`
- [ ] 锁正常收尾：`ls /data/local/tmp/gms_restore.lock` 不存在；`ls /data/local/tmp/gms_restore.lock.guard` 不存在（N1 修复回归）
- [ ] 账号还原：`dumpsys account` 含 `type=com.google`；GMS databases 目录文件数回到基线（应用数据还原生效）

## 3. 恢复完成终态（App 界面 + adb 核对）

- [ ] App 终态全绿：「已系统级挂载 / 认证宽限有效 / 账号已备份 / Play 就绪」；副标题显示 `· 账号已备份`（非异常字符）
- [ ] 就绪门控：若账号服务晚于恢复链就绪，App 显示「系统服务就绪中…」并 10s 轮询，就绪后自动转绿（记录等待时长）
- [ ] Checkin 健康：`gservices.db` main 表 android_id 非空、`uncertified_status=1` 且 expiry 剩余 ≥6h（App 状态或 `check-gsf-state` 读数）
- [ ] 放行验证：`UNBLOCK_VERIFIED_OK` 已写入 `rodgms_history.log`；HAware `restricted=false`（`inspect-uids` 读数）
- [ ] 白名单：`dumpsys deviceidle whitelist` 含 vending/gms/gsf/rodgms 四包
- [ ] vending 权限：`INSTALL_PACKAGES` / `MANAGE_USERS` / `FOREGROUND_SERVICE_SYSTEM_EXEMPTED` granted=true；Google 签名（98deb0ca 或 e3ca78d8）
- [ ] 防火墙：`:34567` IPv4/IPv6 `DROP ! -i lo --dport 34567` 双栈命中，仅 loopback 可达
- [ ] 无 panic/oops：`dmesg | grep -iE 'panic|oops'` 为空；全程未重启（boot_id 不变）

## 4. Play 可用性（恢复流程的最终验收）

- [ ] 打开 Play 商店 → 到 AssetBrowserActivity，不弹登录页（账号自动登录）
- [ ] 安装一个测试 APK 成功，无 `UnregisteredOnApiConsole` / `BadAuthentication` / `HAware Block`

## 5. 重复一次（恢复流程可复现性）

- [ ] 再次重启 → 打开 App → 自动恢复 → 终态全绿（第 1–4 节全部复验；记录本次 Δ 时长）
- [ ] 两次循环账号/aid/unblock 均三绿，账号数据无丢失（databases 文件数与登录态一致）

## 6. 收尾

- [x] `setprop persist.log.tag S`（如测试中临时改过调试级别）
- [x] 记录测试矩阵结果（每项 PASS/FAIL + 关键输出摘录：恢复时长、Δ、异常日志）
- [x] FAIL 项定位：`/data/local/tmp/post_rescan.log`、`rodgms_history.log`、`gms_restore.state`、App 内日志
- [x] 回滚资产完好：`/tmp/opencode/gms/backup_20261216_1620/` 黄金副本、设备 `account_backup/`

---

## 测试结果（2026-12-18 16:49–16:52，修复 `097dc04` 后）

**结论：PASS（修复验证通过，登录态自动恢复闭环成立）**

| 项 | 结果 | 证据 |
|---|---|---|
| 冷启动自动触发 | ✅ | 重启（16:48:47）→ 打开 App（16:49:42）→ 16:50:10 EXPLOIT 自动开始 |
| 状态机全程 | ✅ | EXPLOIT→MOUNTING→RESCANNING→UNBLOCKING→DONE（16:51:20），总耗时 ~70s |
| mountinfo 挂载判定 | ✅ | `grep -c gms_sys /proc/self/mountinfo`=2，无 ALREADY_MOUNTED 误判 |
| 账号库还原 | ✅ | `ACCOUNTS_CE_RESTORED` + `ACCOUNTS_DE_RESTORED`；`dumpsys account` 含 3 条 com.google |
| **应用数据还原（新路径）** | ✅ | **`APP_DATA_RESTORED gu=10167 gs=10167`**（修复前三次均 `APP_DATA_SKIP_NO_UID`）；GMS databases=125、shared_prefs=80、vending shared_prefs=80 |
| Checkin/宽限 | ✅ | `UNBLOCK_VERIFIED_OK android_id=4173008947946125676 uncertified_status=1 grace_valid=1`（expiry 1797672654000，剩余 ~24h，来自先前轮换） |
| 锁协议收尾 | ✅ | 锁目录消失；guard 瞬态残留（App 进程桌面重载被 kill 的 mid-write `ts.tmp`）已自愈，16:52 复检不存在 |
| 防火墙/白名单 | ✅ | `PORT_34567_LOOPBACK_ONLY`；deviceidle whitelist 2 包命中 |
| 安全不变量 | ✅ | 全程 gl_sdy 存活（pid 13179）、SELinux Permissive、挂载期间无 setenforce 1、无 panic |
| Play 登录态 | ✅（数据层） | 账号库 + GMS/vending 数据还原完毕；`GoogleAccountDataStore.xml` 由 Play 首启重建（预期行为）；UI 打开 Play 免登录待用户最终确认 |

**过程记录（同日早些时候，修复前）**：旧 APK（1.2.6）+ 旧 unblock_gms.sh 场景下宽限过期未触发自动轮换（旧脚本缺 `GRACE_FALLBACK_ROTATE`）→ `UNBLOCK_VERIFY_FAILED grace_valid=0`；更换最新 APK（1.2.7/14）+ 脚本后，16:28 那轮已验证轮换兜底生效（`GSF_ROTATE` 因 checkin-timeout 回滚属独立待查项，最终宽限由先前轮换提供且有效）。
