# ROD-W19 适配代码变更记录（honor-pad-9pro-gms）

- 日期：2026-12-16
- 范围：仓库工作树相对上游 v1.2.4（分叉点 `bb7bd9a`）的 W19 适配源码改动 + v1.2.5 cherry-pick 合并
- W19 适配源码改动：**3 个文件，+130/-9 行**（RootBridge.java +98/-9、MainActivity.java +14/-2、post_rescan.sh +27/-0）
- v1.2.5 cherry-pick：上游 `a8f502b` 已合并（见 §八）
- 对应踩坑：见 `W19_PITFALLS.md`（每处变更的坑号已标注）

---

## 一、RootBridge.java（+98/-9）

### 1. 常量（+1）
```java
static final String ACCOUNT_BACKUP = GMS_SYS + "/account_backup";
```

### 2. 机型门（严格匹配 ROD-W19）
```java
static final String EXPECTED_MODEL = "ROD-W19";
static final String EXPECTED_SDK = "34";
static final String EXPECTED_KERNEL = "5.10.66-android12-9-ge639f4185278";

static boolean isCompatDevice(String model, String sdk, String kernel) {
    return EXPECTED_MODEL.equals(model)
            && EXPECTED_SDK.equals(sdk)
            && EXPECTED_KERNEL.equals(kernel);
}
```
机型门为严格 `EXPECTED_MODEL = "ROD-W19"`（`equals` 精确匹配）；SDK 门 `34`、内核门 `5.10.66-android12-9-ge639f4185278` 逐字符匹配不变。ROD-W09 不在支持范围。

### 3. snapshotAccountViaShell（坑 9+10，新增 +38）
- 仿 snapshotVendingViaShell：原子 staging（`account_backup.tmp` → mv）
- 备份集：GMS `databases/` + `shared_prefs/` + GSF `databases/` + `accounts_ce/de.db`
- **root 直跑**（去 suid 2000 包装——坑 9：应用私有目录 0700，shell 读不了）
- **快照前 force-stop GMS/GSF + sleep 2**（坑 10：SQLite 撕裂防护；受控单次 ≠ 会话态污染）
- `NO_ACCOUNT_DATA` 安全门（staging ≤3 文件拒绝覆盖，防空快照毁备份）

### 4. getStatusDirectRoot env 段重写（坑 8，修复2，-4/+10）
```diff
- zpid=$(pidof zygote64 ...); _bcp=$(...BOOTCLASSPATH...); export BOOTCLASSPATH="$_bcp"
+ for _p in $(pidof zygote64) $(pidof system_server) 1; do
+   _bcp=$(...BOOTCLASSPATH...); _dbcp=$(...DEX2OATBOOTCLASSPATH...); done
+ export BOOTCLASSPATH="${_bcp:-…}"; export DEX2OATBOOTCLASSPATH="${_dbcp:-…}"
```
根因：原实现只导 BOOTCLASSPATH → app_process SIGABRT（tombstone_07）→ 空输出 → UI 橙卡。项目内部两处 env 不一致（unblock_gms.sh 对、Java 内联错）。

### 5. 双保险回读（坑 8，+4）
```sh
state_aid=$(grep '^ANDROID_ID=' gms_net.state)
verified=$(grep UNBLOCK_VERIFIED_OK rodgms_history.log)
[ -n "$aid" ] || aid="$state_aid"
```

### 6. 就绪门控探测（坑 12，+8）
```sh
boot_ready=$(getprop sys.boot_completed)
acct_svc=$(service check account | grep -c found)
gms_pid=$(pidof com.google.android.gms)
acnt_lines=$(dumpsys account | grep -c 'type=com.google')
account_ready=0; 四条件全满足 → 1
```

### 7. KV 输出 + switch 消费（+13）
`accountBackupReady` / `unblockVerified` / `bootReady` / `accountServiceReady` / `gmsAlive` / `accountPresent` / `accountReady`。

### 8. 动作接线（+10）
- `snapshot_account` 动作分支
- `grant_perms`：vending 快照后追加 `snapshotAccountViaShell`
- `unblock_only`：UNBLOCK_VERIFIED_OK 后追加快照
- `restore_full`：挂载成功后、应用数据还原（force-stop GMS/GSF → 门控 → cp -a → **动态读双 uid**（坑 11：GMS+GSF 分别从 packages.list，取不到 → `APP_DATA_SKIP_NO_UID` 跳过报错）→ chown → chcon privapp_data_file:c512,c768）→ 才启动 post_rescan

---

## 二、MainActivity.java（+14/-2）

```diff
+ boolean accountBackupFlag = j.optBoolean("accountBackupReady", false);
...
- boolean missingId = androidId.isEmpty() || "0".equals(androidId);
+ boolean verified = j.optBoolean("unblockVerified", false);
+ boolean accountReady = j.optBoolean("accountReady", false);
+ boolean missingId = (androidId.isEmpty() || "0".equals(androidId)) && !verified;
...
+ (accountBackupFlag ? " · 账号已备份" : "")
...
+ } else if (!accountReady) {
+     setBadge("系统服务就绪中…", …); btnPrimary.setEnabled(false);
+     txtHint.setText("恢复链已完成，账号服务仍在启动…");
```
- missingId 双条件（坑 8）：live aid 空**且**无 VERIFIED_OK 才算「待 Checkin」——abort 空输出不再误报
- 门控分支（坑 12）：恢复链完成但账号服务未就绪 → 「系统服务就绪中…」+ 按钮禁用，就绪后才绿/弹 Play

---

## 三、post_rescan.sh（+33）

`pkill -9 system_server` **之后**：
1. **机制断言**（坑 7）：`for i in $(seq 1 20); do pidof system_server || break; sleep 1; done`——等旧 system_server 真正死亡才写 accounts（活 AMS 下次写盘会冲掉还原）。CE 可读 ≠ AMS 已死。
2. **框架 down 窗口还原 accounts_ce/de**（新 AMS 未读盘前，坑 6+7）：
```sh
if [ -r /data/system_ce/0/accounts_ce.db ] && [ -s account_backup/accounts_ce.db ]; then
  cp -f … && chown 1000:1000 && chcon u:object_r:system_data_file:s0   # system 标签，非 privapp
  echo ACCOUNTS_CE_RESTORED
else echo ACCOUNTS_CE_SKIP (locked or no backup); fi
```
- 门控：CE 可读（用户已解锁）+ 备份存在，否则跳过并报错（不写坏）
- 顺序修正（评审指出）：不能在 system_server 运行时覆盖 accounts_ce（AMS 内存缓存会冲掉还原）

---

## 四、设备侧产物（不入库）

| 产物 | 说明 |
|---|---|
| `dist/network-control.dex` | 从 `tools/HonorNetworkControl.java` 重建（jdk17，7660B）；与 .java 对齐（坑 2：smali 旧版陷阱，build 走 Java 优先） |
| `dist/RODGmsHelper.apk` | 四次重建（16:51 修复1+2 → 17:0x 快照 root 直跑 → 17:37 就绪门控 → 18:08 审查修正：动态 uid+快照 force-stop+down 窗口断言），签名验证通过 |
| `/data/local/tmp/gms_sys/account_backup/` | 运行时快照目录（183→192 文件） |
| `/tmp/opencode/webview/privapp-permissions-google.xml` | 453 条模板（根标签 `<permissions>`，坑 1），staging 用 |
| `/tmp/opencode/gms/backup_20261216_1620/` | 宿主机黄金副本（回滚用） |

## 五、v1.2.5 cherry-pick 后已变更的文件

cherry-pick 上游 `a8f502b`（v1.2.5: GSF checkin rotation）后，以下文件在 W19 适配基础上叠加了上游改动：

| 文件 | 上游 v1.2.5 改动 | fork 保留 |
|---|---|---|
| `scripts/device/unblock_gms.sh` | +63 行（gsf_rotate 触发逻辑 + UNCERTIFIED_EXPIRY_MS） | 原有 W19 适配不变 |
| `scripts/device/gsf_rotate.sh` | **新文件** 176 行（GSF 宽限轮换） | — |
| `tools/HonorNetworkControl.java` | +3 行（`uncertified_status_expiration_time_ms` 输出） | 机型注释保留 |
| `app/src/com/dytchem/rodgms/RootBridge.java` | +13 行（rotate_grace action + uncertExpiryMs KV） | 双 BCP 循环 + 就绪门控 + snapshot_account |
| `app/src/com/dytchem/rodgms/ShellWorker.java` | +8 行（rotate_grace 分发） | 机型字符串 |
| `app/src/com/dytchem/rodgms/MainActivity.java` | +103 行（btnRotate + graceValid UI） | accountReady 门控 + ROD-W19 |
| `app/AndroidManifest.xml` | versionCode 11→12, 1.2.4→1.2.5 | — |
| `app/build.sh` | +1 行（gsf_rotate.sh asset 拷贝） | — |

冲突解决：RootBridge 双 BCP 循环取 fork 版（多 pid + 静态回退，比上游单 zygote 提取更健壮）；MainActivity 保留 fork 的 `accountReady` 门控 + 上游 `!graceValid` 逻辑。

## 六、已修复（fork 内入库）

- ~~`tools/build.sh` 优先 smali.jar~~ → **已修**（commit `0e6cbc4`）：改为 javac+d8 从 `.java` 编译优先，smali 仅回退
- 453 条 `<permissions>` XML 模板仍未入库（上游 PR #6 待提交）

## 七、APK 版本时间线

| 版本时刻 | 内容 |
|---|---|
| 11:52 | v1.2.4：W19 门 + 正确 I18N 配置 + 新 dex + 修复版脚本 assets |
| 16:51 | 修复1+2 首版（应用数据还原 + 双 BCP env） |
| 17:0x | snapshot root 直跑修复（suid 包装移除） |
| 17:37 | 就绪门控（accountReady 四条件） |
| 18:08 | 审查修正：动态双 uid（坑 11）+ 快照 force-stop（坑 10）+ down 窗口 pidof 断言（坑 7） |
| 18:41 | 机型更名 + build.sh Java 优先 + APK 重建（574K，dex 含 ROD-W19） |
| 19:39 | v1.2.5 cherry-pick 合并 + APK 重建（582K，dex 含 ROD-W19 + rotate_grace） |

## 八、v1.2.5 cherry-pick 合并记录

- 上游提交：`a8f502b`（v1.2.5: auto-refresh Play temporary grace via GSF checkin rotation）
- 合并方式：cherry-pick，3 处冲突（README / MainActivity ×2 / RootBridge ×2）全部解决
- 冲突解决原则：fork 的健壮实现优先（多 pid BCP 循环、accountReady 门控），上游新功能完整接受（gsf_rotate.sh、rotate_grace action、graceValid UI）
- 合并后验证：gsf_rotate.sh 176 行、rotate_grace 全链路、uncertifiedExpiryMs、accountReady 门控、ROD-W19 机型门、DEX2OATBOOTCLASSPATH 全部就位
- 详见 `docs/UPSTREAM_BACKPORT_REPORT.md` §4 冲突分析（已解决）

## 九、v1.2.7 合并与后续修复记录（2026-12-18）

- 上游提交：`4001e12`（v1.2.7: auto grace rotation fix and stability backports）
- 合并提交：`8c0dcb5`（merge，冲突仅 RootBridge.java 7 处 + ShellWorker.java 1 处）
- 冲突解决原则：fork 的统一锁协议（guard/token/心跳）与严格 `rc!=0` 语义保留；UID 解析取上游顺序（packages.list 优先）+ fork 默认值 10306（上游 10309 为误值）；execShell 超时对齐上游 60s；机型门保持严格 `ROD-W19`
- 上游 v1.2.7 新功能完整接受：`rotate_grace`（FORCE_ROTATE=1）UI、`GRACE_DECISION` 日志、`GRACE_FALLBACK_ROTATE` 兜底轮换、版本号 1.2.7/14
- 后续修复提交：
  - `62c5c30`：N1（root-on.sh guard `rm -rf`）、N5（unblock 调用方 catch IOException）、N6（直连通道锁心跳）、UI 分隔符 `·`
  - `248f962`：修正 `62c5c30` 引入的 catch 顺序编译错误（`SocketTimeoutException` 必须先于 `IOException` 捕获）
  - `504f8c4`：`app/build.sh` 加 zip 缺失时 python zipfile 回退
  - `35bb5f5`：文档三处过时引用修正（本文件机型门描述、CODE_REVIEW_REPORT HEAD、UPSTREAM_BACKPORT_REPORT 标历史）
- APK 重建（2026-12-18 15:48，589K）：versionCode=14/versionName=1.2.7，dex 抽查 mountinfo 判定×13、`rodgms-lock-heartbeat`×1、`ROD-W19`×3、旧 `pm list packages` 判定×0，内置 4 脚本与工作树 cmp 一致
- 上游回传：通用修复已按 5 个 PR 回传（PR #1–#5，详见 `docs/UPSTREAM_DIFF_ANALYSIS_REPORT.md` §七）；W19 专属内容（含本文件 §一/§二/§三 的账号持久化与就绪门控）有意保留在 fork
- 追加修复 `097dc04`：真机测试发现应用数据还原发生在重扫前（packages.list 无 GMS/GSF 行 → 三次 `APP_DATA_SKIP_NO_UID`，登录态不还原）；还原块移至 `post_rescan.sh` 重扫后（`APP_DATA_RESTORED gu=10167 gs=10167` 真机验证通过，备份 205 文件）；RootBridge/ShellWorker 预扫描还原块删除；APK 重建（598904B，dex `appDataRestore`=0）；`066ceca` 入库真机测试清单；同日真机验证结果见 `docs/REAL_DEVICE_TEST_CHECKLIST.md` 末尾测试矩阵（PASS，登录态自动恢复闭环成立）
- 合并上游 **v1.2.8**（`05c7e1c`，父提交 `bea857f` + `382f4f0`）：上游已合并 fork 回传的 PR #1–#5（测试分支验证后入 main）并附两个集成修复——`854d87d` 32 位 epoch_ms 溢出修复（字符串拼接 + awk 比较，根治真机 `now_ms` 负数异常导致「即将过期自动轮换」分支失效）、`afb0b2d` LOCK_HELD=1 交接保留 token + 未知身份 UI 门控；合并解决 7 处冲突（MainActivity 合并 ROD-W19 文本与 lockActive 门控、post_rescan 采纳 token 保留并保留 fork M8 账号还原块、RootBridge/root-on 注释）；PLAY_UID 回退保留 fork 实测值 **10306**（自动合并误带入上游 W09 值 10309，已回改三处）；APK 重建为 **versionCode=15/1.2.8**（598904B，dex `appDataRestore`=0、`ROD-W19`×3、`play_uid:-10306`×2，assets 脚本与工作树一致）
