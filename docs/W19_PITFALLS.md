# ROD-W19 适配踩坑点与解决方案（honor-pad-9pro-gms）

- 日期：2026-12-16
- 设备：HONOR ROD-W19（MagicOS 8.1.0.230，Android 14 SDK 34，内核 `5.10.66-android12-9-ge639f4185278` 与项目 target 表逐字符匹配）
- 性质：每个坑 = 现象 → 根因（实测证据）→ 解决方案 → 验证。区分「实测」与「推断」。

---

## 坑 1：挂载 Google APK + kill system_server → 崩溃循环（「panic」假象）

**现象**：挂载 gms_sys 后 kill system_server，新 system_server 启动即崩 → zygote 退出 → 设备完全重启（uptime 归零、boot_id 变）——被误读为「内核 panic」。

**根因（实测）**：**非内核 panic，是框架崩溃循环**。logcat 铁证：
```
E/Zygote: System zygote died with fatal exception
java.lang.IllegalStateException: Signature|privileged permissions not in privapp-permissions allowlist:
  {com.google.android.gms (/system/priv-app/PrebuiltGmsCore): android.permission.REQUEST_COMPANION_SELF_MANAGED, ...453 条}
  at PermissionManagerServiceImpl.onSystemReady(PermissionManagerServiceImpl.java:4684)
  at PackageManagerService.systemReady(PackageManagerService.java:4808)
```
dmesg 无 panic/oops。根因链：我生成的 privapp XML **根标签写错**（`<privapp-permissions>` 作根）——AOSP SystemConfig 的 `readPermissionsFromXml` 要求根标签为 `permissions`/`config`（子元素才是 `<privapp-permissions package=...>`）→ `XmlPullParserException` → 文件被跳过 → 白名单为空 → `PermissionManager.onSystemReady` 校验崩溃。

**解决方案**：按 4 个 Google APK manifest 声明重新生成 XML——根标签 `<permissions>` + 453 条子元素（gms 277 / vending 103 / gsf 43 / gsf.login 30）。

**验证**：修复后挂载+kill → system_server 存活、GMS 四包注册、无崩溃（1/1 实测）。受控实验隔离：stock 目录挂载 1/1 软重启（挂载+kill 本身安全）、Google APK 内容 4/5 崩溃（内容相关）、XML 修复后 1/1 存活（根因锁定）。

**真·内核风险另立**（与本坑无关，至今遵守）：绝不 `kill -9 gl_sdy`（CVE-2026-43499 UAF socket 拆解可触发内核 panic）；挂载期间绝不 `setenforce 1`（SELinux 翻转 → system_server/installd/zygote 访问拒绝 → 重启）。

---

## 坑 2：dex 静默失败（仓库 smali 旧版陷阱）

**现象**：`unblock_gms.sh` 调用 network-control.dex 无任何输出、无效果。

**根因（实测）**：仓库 `tools/HonorNetworkControl.smali` 是旧版（main 要求 `args.length==2`、命令格式 `-policy`），与脚本调用（`unblock-policy <uid...>` 多参数）不兼容；而 `tools/build.sh` **优先 smali.jar**——用它构建必然拿到旧 dex。Release 的 dex 早已是新版，仓库源码却没跟上。

**解决方案**：jdk17 javac + d8 从当前 `tools/HonorNetworkControl.java` 重建 dex（7660B，参数格式与脚本匹配）；构建走 Java 优先。**仓库陷阱已修**（commit `0e6cbc4`：build.sh 改为 javac+d8 从 `.java` 编译优先，smali 仅回退）——fork 内已入库，上游回传 PR #5。

**验证**：重建后 unblock 实测成功（policy/packets 双层 after=false、UNCERTIFIED_STATUS=0）。

---

## 坑 3：app_process 行为 = dex 版本 × I18N 环境交互效应

**现象**：app_process 跑 dex 时 Abort / 静默空输出 / 正常，三态不定，早先「禁用 I18N」的结论在新 dex 上失效。

**根因（实测三态矩阵）**：旧 dex（smali）+I18N → SIGABRT（RC=134）；新 dex（.java）无 I18N → 静默空输出（RC=0）；**新 dex+I18N → 正常**。单变量二分在旧 dex 上的结论不能外推。**项目原配置（unblock_gms.sh 导出 I18N + 新 dex）本就正确**——是 dex 版本与 env 的交互效应，机制未完全解释，以实测为准。

**解决方案**：恢复正确配置（脚本导出 I18N + 新 dex + RootBridge + APK 重建）。I18N 相关改动**不提交上游**（项目原配置正确）。

**验证**：恢复后 app_process 正常输出（android_id/uncertified 读数正确）。

---

## 坑 4：GSF「未运行」假象

**现象**：grep `com.google.android.gsf` 进程名无结果 → 误判 GSF 未运行。

**根因**：GSF 进程实际名为 **`com.google.process.gservices`**（双用户实例 u0+u128）——grep 模式错误。

**解决方案**：修正 grep 模式。**验证**：GSF 一直在跑（后续 checkin 链路依赖确认）。

---

## 坑 5：DNS「拦截」假象（测试方法假阴性）

**现象**：GMS UID ping Google/baidu 域名全部 `unknown host`，一度判定系统 per-UID DNS 拦截。

**根因**：ping（shell 二进制解析器）对 app UID 的解析路径 ≠ app Java 网络栈（Cronet 经 VPN 正常）；`mscw.wifipro.uid_dns_fail_count` 统计的也是 ping 类失败。用户实测 **VPN 开启时 Play Store 正常联网**——app 通路无拦截。

**解决方案**：弃用 ping 判据，改用 app 实测（Play 联网）+ `gms_net.state` 回读。**验证**：checkin 网络链路闭合（android_id 写入 gservices.db）。

---

## 坑 6：boot 剪枝——重启后应用数据与账号全丢（架构级）

**现象**：每次 reboot 后 GMS/GSF 数据目录**整体消失**（`No such file or directory`，非仅清空）；`dumpsys account` 的 Google 条目归零；android_id 归零。

**根因（实测）**：Google 包只存在于 bind-mount 的 gms_sys，**开机未挂载时 PMS 视其为卸载** → installd 剪掉 `/data/user/0/...` 应用数据 + AMS 丢账号条目。README 声称「重启后已登录账号/已装应用全部保留在 /data」在 W19 上**不成立**（W09 未测，证据只够断言 W19 证伪）。上游补了一半剪枝（/data/app 自更新有 vending_update 快照；应用数据+accounts 无覆盖）。

**解决方案（修复1）**：应用数据还原（挂载后 force-stop GMS/GSF → 门控 → cp -a 56 库+122 prefs → 动态读双 uid → chown → chcon privapp_data_file:c512,c768）+ accounts_ce/de 在**框架 down 窗口**还原（kill 后、pidof system_server 断言死亡后、chown 1000 + system_data_file 标签）+ snapshot_account 自动快照。

**验证**：重启→一键恢复后 `ACCOUNTS_CE/DE_RESTORED` + `Account{type=com.google}` 在场 + Play 自动登录；5 次重启循环复现。

---

## 坑 7：accounts 还原时机陷阱（设计坑）

**现象**：即便想还原账号，在 system_server 运行时覆盖 accounts_ce.db 会被 AMS 内存缓存冲掉（或不一致）。

**根因**：AMS 活进程持有内存副本，下次写盘覆盖还原。必须在新 AMS 读盘前（框架 down 窗口）写入。

**解决方案**：还原放 post_rescan.sh 的 `pkill system_server` 之后 + `pidof system_server` 断言循环（机制保证，非经验）；标签/属主：system 库用 `system:system` + `system_data_file`（**非** privapp 标签）。

**验证**：5 次循环无竞态、无写坏。

---

## 坑 8：状态查询 env 不全 → app_process SIGABRT（橙卡根因）

**现象**：UI 橙卡「缺少 GSF android_id」/ 55% 卡住，但日志里 android_id 明明非零。

**根因（实测）**：`getStatusDirectRoot`（RootBridge.java）内联命令只导出 `BOOTCLASSPATH`，缺 `DEX2OATBOOTCLASSPATH` → app_process `art::GetDefaultBootImageLocation` CHECK 失败 SIGABRT（tombstone_07）→ 空输出 → aid 空。讽刺：同项目 `unblock_gms.sh` 导的就是完整双 BCP——项目内部两处 env 不一致（shell 对、Java 内联错）。

**解决方案**：getStatusDirectRoot env 段照 unblock_gms.sh 重写为双 BCP 循环（zygote64→system_server→PID1）；双保险回读（gms_net.state ANDROID_ID + UNBLOCK_VERIFIED_OK 兜底）。

**验证**：app 状态日志 `aid=3602…0342 uncert=1`（修复前 aid=0 uncert=unknown），橙卡消除。

---

## 坑 9：快照模式移植陷阱（suid-2000 静默失败）

**现象**：snapshot_account 首次触发返回 `NO_ACCOUNT_DATA`，备份不更新。

**根因**：照抄 `snapshotVendingViaShell` 的 suid-2000 包装——vending APK 在 `/data/app`（可读），而 GMS 数据目录 0700 属主私有，shell 读不了 → staging 空 → 安全门拒绝覆盖。「仿照现有快照实现」的直觉本身是错的。

**解决方案**：root 通道（:34567 本就以 uid 0 执行）直跑，去 suid 包装。

**验证**：两次快照均成功（登出态 183 文件 → 登录态 192，accounts_ce md5 更替，cryptauthkeys 备份==live）。

---

## 坑 10：快照撕裂（活动 SQLite）

**现象**：GMS 全程在写（cryptauthkeys 被重写），未 force-stop 就 cp -a → 主库与 -wal 可能来自不同时刻 → 不一致快照。

**根因**：活动 SQLite 的 WAL 模式撕裂风险。此前能恢复成功有运气成分（关键库恰好静默）。

**解决方案**：快照命令前置 `am force-stop GMS/GSF + sleep 2`（受控单次，≠ 会话态污染模式）。

**验证**：纳入 18:08 APK 重建（审查修正项）。

---

## 坑 11：uid 硬编码跨重启脆弱性

**现象**：还原代码硬编码 `chown 10168`——剪枝→重注册路径下 PMS 可能重新分配 uid，一旦变化，还原文件属主错 → GMS 读不了自己的库 → 静默回到登出态，症状被误判为剪枝复发。

**根因**：五次循环 uid 没变不构成保证。

**解决方案**：还原前动态读双 uid（GMS+GSF 分别从 packages.list），取不到 → `APP_DATA_SKIP_NO_UID` 跳过报错（不静默默认）。

**验证**：纳入 18:08 APK 重建（审查修正项）。

---

## 坑 12：STATE=DONE 早于账号服务就绪（残留竞态）

**现象**：恢复链报 DONE/VERIFIED_OK 后 1-6 分钟内打开 Play 看到「未登录」，dumpsys account 为空——被误判为问题2 复发。

**根因**：post_rescan kill 后的新 system_server 因重 GMS 注册负载慢启动，账号服务晚几分钟注册；恢复链在 unblock 完成即报 DONE。

**解决方案**：就绪门控四条件轮询（boot_completed + `service check account` found + GMS pid 非空 + dumpsys account 含 com.google）→ 未就绪显示「系统服务就绪中…」+ 主按钮禁用，就绪后才绿/弹 Play。「恢复链完成」与「账号可用」拆成两状态。

**验证**：门控版 APK 18:08 安装；5 次循环 Δ=1-6min（首验 6min → 后续 1-2min，负载方差）。

---

## 排除项（不是项目问题，如实区分）

| 项 | 定性 |
|---|---|
| DNS per-UID 拦截 | ping 二进制解析器假阴性（坑 5） |
| GSF 未运行 | grep 进程名错误（坑 4） |
| I18N 环境 | dex 版本×环境交互效应，原配置正确（坑 3） |
| HAAware 放行 | 按设计工作，完全适配 |
| 内核 panic | 挂载+kill 系列崩溃是框架层（坑 1），真内核风险另立两条 safety rule |
