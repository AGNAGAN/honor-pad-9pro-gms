# 上游回传候选报告

> [!NOTE]
> **历史文档（已过时）**：本报告基于分叉点 v1.2.4（`bb7bd9a`）编写，仅作过程记录。
> 上游 v1.2.7（`4001e12`）已吸收本 fork 的部分通用修复（H3/H4 子集/M1/M2/H6），
> 当前回传候选清单以 [`UPSTREAM_DIFF_ANALYSIS_REPORT.md`](UPSTREAM_DIFF_ANALYSIS_REPORT.md)（基于 v1.2.7）为准。
> 回传已于 2026-12-18 执行完毕：PR [#1](https://github.com/Dytchem/honor-pad-v8pro-gms/pull/1)–[#5](https://github.com/Dytchem/honor-pad-v8pro-gms/pull/5)（mountinfo / 事务化备份 / 统一锁协议 / SELinux 重试 / UI 状态区分），W19 专属改动有意保留在 fork。

> 对比 fork `AGNAGAN/honor-pad-9pro-gms` 相对上游 `Dytchem/honor-pad-v8pro-gms`（分叉点 `bb7bd9a` v1.2.4）的全部改动，筛选**对上游有利、可回传**的通用改进。

## 1. 改动总览

| 类别 | 文件数 | 可回传 | 不可回传 |
|---|---|---|---|
| 构建脚本 | 1 | 1 | 0 |
| 设备脚本 | 1 | 1 | 0 |
| Java 源码 | 3 | 2 | 1（仅机型字符串） |
| 文档 | 5 | 0 | 5（机型更名） |
| SVG 资产 | 3 | 0 | 3（机型更名） |
| **合计** | **13** | **4** | **9** |

## 2. 可回传的通用改进

### 2.1 `tools/build.sh` — 构建优先级修正 ★★ 最高优先

**问题**：原脚本优先 `smali.jar` 装配 `HonorNetworkControl.smali`，但仓库内 `.smali` 是**旧版快照**（参数解析/命令格式与 `.java` 不同步），装配出的 dex 与脚本实际调用的接口不一致——构建实测踩中 `smali.jar 中没有主清单属性` 崩溃。

**修复**：改为 `javac + d8` 从 `.java` 编译优先，`.smali` 仅在无 SDK 时回退。

**上游影响**：任何有 JDK + Android SDK 的构建环境都会踩中此陷阱；修复后构建输出与脚本一致。

```diff
- 优先 smali.jar → 优先 javac+d8（.java），smali 回退
```

### 2.2 `scripts/device/post_rescan.sh` — 框架 down 窗口账号还原 ★★

**问题**：`pkill -9 system_server` 后 accounts 数据库被 PMS 剪枝清除，但旧脚本在 `sleep 12` 后才恢复——此时新 AMS 可能已读入空数据库并写回运行时覆盖。

**修复**：
1. `pidof system_server` 断言旧进程已死（最多 20s），确保 AMS 内存缓存已释放
2. 在框架 down 窗口内直接 `cp` 还原 `accounts_ce.db` / `accounts_de.db`，带 `chown 1000:1000` + `chcon system_data_file` 标签
3. CE 门控：CE 存储不可读（未解锁）时跳过并记录 `ACCOUNTS_CE_SKIP`

**上游影响**：W09 同样存在 boot 剪枝问题（README §5 本就设计为每次重启操作）；此修复让账号在重启后自动恢复，无需手动重登。

### 2.3 `RootBridge.java` — 三项通用增强 ★

#### 2.3a `snapshotAccountViaShell()` — 账号快照方法

新增方法，将 GMS/GSF 应用数据（databases + shared_prefs）+ 系统账号 DB 快照到 `account_backup/`：
- 快照前 `am force-stop` GMS/GSF（SQLite 撕裂防护）
- 原子 staging + `mv`（防半写）
- root 直跑（app-private 0700 目录 suid-2000 读不了）
- 文件数门控（`> 3` 才算有效快照，否则 `NO_ACCOUNT_DATA`）

#### 2.3b 双 BCP 环境变量提取 — 构建修复

**问题**：原 `getStatusDirectRoot` 仅从 `zygote64` 提取 `BOOTCLASSPATH`，缺失 `DEX2OATBOOTCLASSPATH` → `app_process` SIGABRT → 橙卡。

**修复**：遍历 `zygote64` → `system_server` → PID 1 提取 `BOOTCLASSPATH` + `DEX2OATBOOTCLASSPATH`，带静态回退。

#### 2.3c 就绪门控字段 — 消除误判窗口

新增 7 个 `__KV__` 字段：`bootReady` / `accountServiceReady` / `gmsAlive` / `accountPresent` / `accountReady` / `unblockVerified` / `accountBackupReady`。四条件门控（boot_completed + account 服务 + GMS pid + dumpsys account）消除「恢复链完成但账号未就绪」的误判窗口。

#### 2.3d 挂载时应用数据还原

`mount` action 新增步骤：挂载后、post_rescan 前，从 `account_backup` 还原 GMS/GSF 的 databases + shared_prefs，动态解析 uid（`APP_DATA_SKIP_NO_UID` 门控）+ `privapp_data_file` 标签。

### 2.4 `MainActivity.java` — 就绪门控 UI

新增 `accountReady` 检查分支：恢复链完成但账号服务未就绪时显示「系统服务就绪中…」状态，禁用主按钮，避免用户在账号未就绪时误操作。

## 3. 不可回传（W19 专属）

| 改动 | 原因 |
|---|---|
| `EXPECTED_MODEL = "ROD-W19"` | 机型门——上游保持 `ROD-W09` |
| MainActivity 副标题文字 | 机型名称 |
| ShellWorker 异常消息 | 机型字符串 |
| HonorNetworkControl 注释 | 机型字符串 |
| README / AGENTS / docs/*.md | 机型更名 + MagicOS 版本注记 |
| assets/*.svg | 机型文本 |
| `docs/W19_*.md` 三份文档 | W19 适配专属 |

## 4. 上游 v1.2.5 冲突分析

上游在分叉后新增 `a8f502b`（v1.2.5: GSF checkin rotation），与 fork 改动**重叠 7 文件**：

| 文件 | 上游 v1.2.5 改动 | fork 改动 | 冲突风险 |
|---|---|---|---|
| `RootBridge.java` | +13 行（checkin rotation 调用） | +103 行（snapshot/readiness/app-data） | **中** — 不同区域，可能自动合并 |
| `MainActivity.java` | +103 行（UI 改动） | +18 行（readiness gate） | **中** — 不同区域 |
| `ShellWorker.java` | +8 行 | +1 行（机型字符串） | **低** |
| `tools/HonorNetworkControl.java` | +3 行 | +1 行（注释） | **低** |
| `docs/TECHNICAL_NOTES.md` | +10 行 | +12 行（机型更名） | **低** — 不同段落 |
| `README.md` / `AGENTS.md` | +4 行 | +37 行（机型更名+README修正） | **低** |

**结论**：无硬冲突（改动区域不重叠），但回传 PR 需基于上游 v1.2.5 最新 main 重新应用，CI 验证构建+签名。

> **更新（2026-12-16）**：v1.2.5 已通过 cherry-pick 合并到 fork（commit `7d5f785`）。3 处冲突已解决：RootBridge 双 BCP 循环取 fork 版（多 pid + 静态回退），MainActivity 保留 fork 的 `accountReady` 门控 + 上游 `!graceValid` 逻辑，README 取上游功能描述 + fork 的 release 链接。合并后 fork 含 v1.2.5 全部新功能（gsf_rotate.sh / rotate_grace / uncertifiedExpiryMs）。

## 5. 回传建议

| 优先级 | 改动 | 建议 PR 标题 |
|---|---|---|
| ★★ | `tools/build.sh` Java 优先 | `fix: prefer javac+d8 over stale smali in build.sh`（✅ 已在 fork 内入库 commit `0e6cbc4`） |
| ★★ | `post_rescan.sh` 账号还原 | `feat: restore accounts in framework-down window after reboot` |
| ★ | `RootBridge` snapshotAccount + 双 BCP + 就绪门控 + app-data 还原 | `feat: account snapshot, dual-BCP env, readiness gate, app-data restore` |
| ★ | `MainActivity` 就绪门控 UI | `feat: readiness gate UI for post-rescan account wait` |

**注意**：回传时需剥离所有 `ROD-W09 → ROD-W19` 字符串替换，仅保留逻辑改动。
