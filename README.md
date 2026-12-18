<p align="center">
  <img src="assets/banner.svg" alt="HONOR Pad 9 Pro (ROD-W19) Native GMS Banner" width="100%"/>
</p>

<p align="center">
  <img src="assets/logo.svg" alt="ROD-W19 GMS Logo" width="84" align="middle"/>
  &nbsp;&nbsp;
  <img src="https://img.shields.io/badge/Device-HONOR%20Pad%209%20Pro%20(ROD--W19)-0F172A?style=for-the-badge&logo=android&logoColor=34D399" alt="Device ROD-W19"/>
  <img src="https://img.shields.io/badge/OS-MagicOS%208%20%2F%20Android%2014-1E293B?style=for-the-badge&logo=googleplay&logoColor=60A5FA" alt="MagicOS 8 Android 14"/>
  <img src="https://img.shields.io/badge/Kernel-5.10.66--android12--9--ge639f4185278-111827?style=for-the-badge&logo=linux&logoColor=FBBF24" alt="Kernel 5.10.66-android12-9-ge639f4185278"/>
  <img src="https://img.shields.io/badge/License-Apache--2.0-065F46?style=for-the-badge" alt="Apache-2.0 License"/>
</p>

# 荣耀平板 9 Pro（柔光版，ROD-W19）原生 GMS 与 Google Play 安装恢复指南

一套面向 **荣耀平板 9 Pro（柔光版，型号 `ROD-W19`，国行 MagicOS 8 / Android 14，未解锁 Bootloader）** 的 **原生 Google 移动服务（GMS）与 Google Play 商店** 完整复现方案与独立管理 App —— **直接在系统内原生运行**，无需 GBox / GSpace 等任何虚拟机或容器套壳。

> [!NOTE]
> **范围限定**：本仓库只管理原生 GMS 与**官方 Google Play 商店**，不包含、不支持 Aurora Store、F-Droid 或其他第三方应用市场，也不修改 Play Integrity / 设备认证状态。App 内的临时宽限来自 Google 服务端对未认证设备的未认证设备宽限（约 25 小时），不是 Play Protect 认证。

> [!WARNING]
> **使用前必读**：
> - 本方案依赖临时内核提权（[`zoufish/GhostLock-ROD-W09`](https://github.com/zoufish/GhostLock-ROD-W09)，`CVE-2026-43499`）。由于设备 Bootloader 未解锁，**所有系统挂载与提权状态在重启后会失效**；且内核开启了 `CONFIG_PANIC_ON_OOPS=y`，极小概率提权失败会触发直接重启。
> - **仅限在内核版本逐字一致（`5.10.66-android12-9-ge639f4185278`）的设备上运行**，不同内核版本切勿盲目套用偏移。
> - 本仓库遵循 Apache-2.0 协议，**不分发 Google 专有 APK 与第三方提权二进制**；所需依赖与准备方式见下方说明及 [完整复现指南](docs/REPRODUCE.md)。

---

## 快速导航

| 你想做什么 | 推荐入口 |
| --- | --- |
| 直接下载现成 APK 与辅助工具 | [GitHub Releases (`RODGmsHelper.apk`)](https://github.com/AGNAGAN/honor-pad-9pro-gms/releases/tag/v1.2.7) |
| 从零在同型号平板上复现部署 | [详细复现步骤 (`docs/REPRODUCE.md`)](docs/REPRODUCE.md) |
| 了解 MagicOS 8 阻断与绕过原理 | [技术深度解析 (`docs/TECHNICAL_NOTES.md`)](docs/TECHNICAL_NOTES.md) |
| 让 AI Agent 自动协助复现/排错 | [Agent 规范与验收清单 (`AGENTS.md`)](AGENTS.md) |

---

## 所需依赖与组件清单

### 1. 平板端必需软件与工具

| 组件 | 作用 | 获取 / 引用 | 必需程度 |
| --- | --- | --- | --- |
| **Shizuku** | 通过系统「无线调试」提供持久的 `uid=2000 (shell)` 执行通道 | [`RikkaApps/Shizuku`](https://github.com/RikkaApps/Shizuku) | **必需** |
| **GhostLock (`gl_sdy`)** | 利用 `CVE-2026-43499` 获取临时 `uid=0 (root)`（监听 `127.0.0.1:34567`） | [`zoufish/GhostLock-ROD-W09`](https://github.com/zoufish/GhostLock-ROD-W09) | **必需** |
| **ROD GMS 助手 (`RODGmsHelper.apk`)** | 本仓库提供的独立管理 App（内置 `suid`、`network-control.dex` 与全部恢复脚本）：冷启动经 Shizuku 原生 Binder 通信，提权 `:34567` 就绪后可**直接走本地 Root 通道，不再依赖 Shizuku 或 Termux**；统一 token 所有权 + 心跳租约恢复锁、一键提权挂载、Play 分包与 GSF ID 离线备份恢复、HAware 放行与 Checkin 自检，并在 `uncertified_status != 1`、expiry 缺失或剩余不足 6 小时时**自动换新 GSF ID 刷新约 25 小时临时未认证设备宽限**，也可手动点「换新认证宽限」强制刷新（仅管理官方 Google Play，不含第三方应用市场，不删除 App/账号数据，不修复 Play Integrity） | 本仓库 [`app/`](app/) 或 [Releases](https://github.com/AGNAGAN/honor-pad-9pro-gms/releases/tag/v1.2.7) | **推荐** |
| **Termux** + **Termux:Widget** | 可选命令行/桌面小组件替代方案（配合 Shizuku 导出的 `rish`） | [`termux/termux-app`](https://github.com/termux/termux-app) / [`termux/termux-widget`](https://github.com/termux/termux-widget) | 可选（与 App 二选一，勿同时开自启抢跑） |

### 2. Google 原生组件（需自行准备官方原版）

| 组件 | 实测基线版本 | 关键要求与避坑 |
| --- | --- | --- |
| **Google Play 商店 (`Phonesky.apk`)** | 底座 `37.6.24-21`（签名 `e3ca78d8`）→ 当前自动升级实测 `54.8.12-34`（`85481240`，2026-12-16） | **必须使用官方 Google 原版签名**！任何改包重签（debug 签名）或 `apktool` 重建都会触发 `UnregisteredOnApiConsole` 登录死循环 |
| **GMS 核心 (`PrebuiltGmsCore.apk`)** | 首次部署 `26.44.32 (190400-1015688330)` (`264432029`) → 当前更新实测 `26.48.63 (190400-1038457825)` (`264863029`，2026-12-16) | 建议使用 `nodpi` 通用 `arm64-v8a` 单包直接放进挂载目录（`extractNativeLibs=false`，无需单独拆 `lib/`，重启不会掉回旧版） |
| **GSF & 账号登录服务** | `GoogleServicesFramework` (`12-7567768`)、`GoogleLoginService` (`7.1.2`) | 随套配套使用 |
| **系统特权声明** | `privapp-permissions-google.xml` | 放进 `gms_sys/permissions/`，随 `/system/etc/permissions` 一并挂载 |
| **可用网络环境** | — | 设备需具备正常访问 Google 服务器（Checkin / Play / Auth）的网络通道 |

### 3. 自行从源码编译所需环境（Linux / WSL 主机）

> 如果直接下载 [Releases](https://github.com/AGNAGAN/honor-pad-9pro-gms/releases/tag/v1.2.7) 里的预编译产物，可跳过此项。

- **交叉编译器**：`aarch64-linux-gnu-gcc`（静态编译 `tools/suid.c`）
- **Java & Dex 工具**：OpenJDK 17+；`tools/build.sh` 使用 `javac` + Android SDK `d8` 编译 `HonorNetworkControl.java`（不再使用容易与 Java 源码失步的 `.smali` 副本）
- **打包辅助工具**：`curl`（下载 Shizuku AAR）、`unzip` / `zip`（解包依赖并合并 DEX）
- **Android SDK 34**：`platforms;android-34`、`build-tools;34.0.0`（`aapt2` / `aidl` / `d8` / `zipalign` / `apksigner`）、`adb`
- **无 Gradle 构建**：`app/build.sh` 会先重新生成 `dist/suid`、`dist/network-control.dex`，自动从 Maven Central 拉取 `dev.rikka.shizuku:{aidl,shared,api,provider}:13.1.5` 并编译签名 `RODGmsHelper.apk`

> `dist/`、`app/build/`、`app/.deps/` 均不随仓库提交；请以源码重新构建或使用 [Releases](https://github.com/Dytchem/honor-pad-v8pro-gms/releases) 资产，不要复用工作区里的旧构建产物。

---

## 已验证基准环境与实机截图

| 项目 | 实测信息 |
| --- | --- |
| 设备型号 | HONOR Pad 9 Pro（柔光版） / 荣耀平板 9 Pro（柔光版，`ROD-W19`） |
| 处理器 | 联发科天玑 8100（`MT6895`） |
| 系统版本 | MagicOS `8.1.0.230`（Android 14 / SDK 34） |
| 内核版本 | `5.10.66-android12-9-ge639f4185278`（`#1 SMP PREEMPT Wed Oct 29 10:08:49 UTC 2025`） |
| 2026-12-16 依赖实测 | GMS `26.48.63`（`264863029`）/ Google Play `54.8.12-34`（`85481240`） |

<table>
  <tr>
    <td align="center" width="50%">
      <img src="assets/screenshots/play-store-home.png" alt="Native Google Play Store Home on ROD-W19" width="380"/><br/>
      <sub><b>Google Play 商店首页</b> — 原生账号登录成功，首页加载流畅（头像已打码；截图为早期 <code>54.7.11-34</code> 基线，2026-12-16 实测已升级至 <code>54.8.12-34</code>）</sub>
    </td>
    <td align="center" width="50%">
      <img src="assets/screenshots/play-store-install.png" alt="Google Play App Listing on ROD-W19" width="380"/><br/>
      <sub><b>应用详情与直接安装</b> — 原生商店直接安装应用，无任何虚拟机/容器套壳</sub>
    </td>
  </tr>
</table>

---

## 核心难点与本方案是如何逐个解决的

1. **为什么普通直接安装 APK 会闪退 / 无法登录？**
   Google Play 商店需要 `INSTALL_PACKAGES`、`MANAGE_USERS`、`OBSERVE_GRANT_REVOKE_PERMISSIONS` 等系统特权。本方案将系统 `/system/priv-app` 与 `/system/etc/permissions` 复制镜像到 `/data/local/tmp/gms_sys/`，加入 Google 组件后通过 `mount --bind` 覆盖并单次重启 `system_server` 完成系统级注册。
2. **为什么连着外网，Play 商店却报「离线 / ErrorActivity」？**
   反编译 MagicOS 8 的 `services-magic.jar` 可知（参考 [`smr518/honor-v8-gms`](https://github.com/smr518/honor-v8-gms)），荣耀 **HAware** 会精准对 `com.google.android.gms` 施加单 UID 断网封锁（`ConnectivityService: HAware Block uid`），而 Play 商店本身未被封锁。本方案通过切换到 `u:r:shell:s0` 上下文并调用 `netpolicy`（事务 `1002`，需 `uid=1000`）与 `network_management`（事务 `1111`，需 `uid=0`）双层放行。
3. **为什么以前登录总卡在「验证身份」无限循环？**
   社区修改/debug 签名的 Play 商店会导致 GMS 请求令牌时触发 `UnregisteredOnApiConsole` / `BadAuthentication`。换回**官方原版未修改签名的 Play 商店**（并清理旧残缺账号与三件套缓存后重登）即可一次成功。
4. **为什么原版 Play 商店在 Android 14 上启动即崩溃？**
   原版 `targetSdk >= 34` 的 `ForegroundCoordinatorService` 会以 `systemExempted` 类型启动前台服务。执行 `dumpsys deviceidle whitelist +com.android.vending +com.google.android.gms` 将两者加入省电白名单即可消除崩溃，且该名单会持久保存在 `/data/system/deviceidle.xml` 中。
5. **为什么重启后 Play 商店总是从 `37.6` 重下更新半天、且之前会重载两次？**
   - `/data/app` 中的自更新包（例如 2026-12-16 实测的 `54.8.12-34`）在重启初期系统还未挂载 `/system/priv-app/Phonesky` 时会被 `PackageManagerService` 清理。`ROD GMS 助手` 会自动将已更新的分包快照到 `/data/local/tmp/gms_sys/vending_update/`，每次重扫后数秒内离线恢复缓存版本并补全权限与白名单。
   - 使用独立 App + 互斥锁 `/data/local/tmp/gms_restore.lock` + `post_rescan.sh` 逃离至 `PID 1` 根 cgroup，保证每次开机**严格只重载 1 次**，且全部配置结束后**自动重新把 App 弹回前台**。

---

## 整体恢复架构图

<p align="center">
  <img src="assets/architecture.svg" alt="ROD-W19 Native GMS Recovery Architecture" width="100%"/>
</p>

---

## 仓库目录说明

```text
.
├── AGENTS.md                        # 面向 AI Agent 的适用门槛、硬约束与验收命令
├── README.md
├── LICENSE                          # Apache-2.0
├── app/                             # 独立管理端 Android App（ROD GMS 助手，基于 Shizuku UserService）
│   ├── AndroidManifest.xml
│   ├── aidl/com/dytchem/rodgms/
│   ├── res/
│   ├── src/com/dytchem/rodgms/
│   └── build.sh                     # 使用 aapt2 + javac + d8 + apksigner 编译签名 APK
├── assets/
│   ├── banner.svg                   # 仓库横幅
│   ├── logo.svg                     # 项目徽标
│   ├── architecture.svg             # 架构流程图
│   └── screenshots/                 # 真机验证截图（已脱敏）
├── docs/
│   ├── REPRODUCE.md                 # 从零搭建到日常重启使用的完整实操步骤
│   └── TECHNICAL_NOTES.md           # MagicOS 8 内核、Binder 接口、SELinux 与 Android 14 细节
├── tools/
│   ├── suid.c                       # 静态 ARM64 uid/gid 降权包装器（供 uid 1000 / 2000 调用）
│   ├── HonorNetworkControl.java     # HAware Binder 控制逻辑可读 Java 参考源码
│   └── build.sh                     # 用 gcc + javac + d8 编译 dist/suid 与 dist/network-control.dex
└── scripts/
    ├── device/                      # 同步至设备 /data/local/tmp/ 执行的核心脚本
    │   ├── unblock_gms.sh
    │   ├── gsf_rotate.sh
    │   ├── grant_perms_shell.sh
    │   └── post_rescan.sh
    └── termux/                      # 可选 Termux CLI 备选脚本（若不使用独立 APK）
```

---

## 快速开始与日常使用

### 首次编译与部署
1. 在 Linux / WSL 上编译辅助工具与管理 App（或直接前往 [Releases](https://github.com/AGNAGAN/honor-pad-9pro-gms/releases/tag/v1.2.7) 下载 `RODGmsHelper.apk`）：
   ```bash
   ./tools/build.sh
   ./app/build.sh
   # 生成产物：dist/suid、dist/network-control.dex、dist/RODGmsHelper.apk
   # app/build.sh 会先重新生成两个设备工具，避免把旧二进制打进 APK
   ```
2. 从 [`zoufish/GhostLock-ROD-W09`](https://github.com/zoufish/GhostLock-ROD-W09) 获取或编译 `exploit_static`（`PROJECT=mtk-SDY-AN00_8.0.0.220`），推送至平板 `/data/local/tmp/gl_sdy`（或放到 `/sdcard/Download/gl_sdy`，App 会自动识别并部署）并 `chmod 755`。
3. 按照 [完整复现指南 (`docs/REPRODUCE.md`)](docs/REPRODUCE.md) 准备好 `/data/local/tmp/gms_sys/`，安装 `RODGmsHelper.apk` 并完成首次账号登录。

### 以后每次重启平板后的操作（1 分钟搞定）
重启后系统会剪枝清除 Google 组件的应用数据与账号条目（挂载未恢复时 PMS 视其为已卸载，`/data/user/0/...` 与 accounts 数据库被清）；`ROD GMS 助手` 会从离线快照（`account_backup` / `checkin_backup` / `vending_update`）自动还原登录态、GSF ID 与 Play 分包，省电白名单持久保留在 `/data` 中：
1. 打开 **Shizuku**，通过无线调试点一下 **「启动」**。
2. 打开桌面的 **ROD GMS 助手**，约 2 秒后会自动开始恢复；也可立即点击 **「一键恢复 Google 服务」**：
   - 期间屏幕会短暂黑屏重载桌面 **1 次**（约 45–90 秒，最长约 2 分钟，取决于框架就绪速度）；
   - 重扫初期和完成后都会把助手带回前台；完成后会发送系统通知，宽限有效时约 2.5 秒后**自动打开 Google Play 商店**，也可点 **「打开 Google Play 商店」** 立即打开。
3. 若正常使用途中偶发 Play 商店提示离线（HAware 再次限网），打开 **ROD GMS 助手** 点 **「仅放行网络 · 不重载」**，约 30 秒恢复且不重载桌面。
4. **临时未认证设备宽限自动刷新**：Google 对未认证设备登记给出约 25 小时的临时放行；助手在打开、恢复或仅放行网络时，如果发现 `uncertified_status != 1`、expiry 缺失/已过期或剩余不足 6 小时，会自动换新 GSF ID、触发 Checkin，并清掉 Play 商店缓存的旧 GSF ID/合规结果，重新获得约 25 小时宽限（不清应用数据、不清 Google 账号）。也可随时点 **「换新认证宽限」** 手动强制刷新。恢复或宽限刷新完成后会按上述流程自动打开 Play 商店。

---

## 安全红线与注意事项

- **严禁 `kill -9` 强杀正在运行的 `gl_sdy` 进程**：`gl_sdy` 持有 `CVE-2026-43499` 利用后的内核 `rtmutex` UAF 资源，强杀会撕裂状态触发内核 panic 重启。
- **挂载期间严禁执行 `setenforce 1`**：`/data/local/tmp/gms_sys` 携带 `u:object_r:shell_data_file:s0` 标签，挂载覆盖 `/system/*` 期间切回 Enforcing 会导致系统服务大量拒绝访问并直接重启。正确加固方式是在 `iptables` / `ip6tables` 上拦截非本机（`! -i lo`）对 `:34567` 端口的入站连接（脚本已内置）。
- **勿在已挂载状态下重复跑完整提权与 `pkill -9 system_server`**：`ROD GMS 助手`（与 `root-on.sh`）均会先检查系统挂载态，已挂载时默认跳过提权以免无谓风险。
- **临时宽限不是永久认证**：换新 GSF ID 只刷新 Google 服务端给出的临时未认证设备宽限（约 25 小时），不会把设备变成 Play 保护机制认证设备，也不修 Play Integrity；Google 服务端策略可能随时收紧或调整，刷新后设备 GSF ID 会更换（应用数据与登录账号不受影响）。

---

## 致谢与上游项目引用

- **本方案基础（原项目）**：[`Dytchem/honor-pad-v8pro-gms`](https://github.com/Dytchem/honor-pad-v8pro-gms) —— 原生 GMS 挂载与 HAware 放行的完整方案、ROD GMS 助手 App 与全部恢复脚本均源自该项目；本仓库在其基础上适配 **ROD-W19（荣耀平板 9 Pro 柔光版）**，并补全 boot 剪枝下的账号/数据持久化（应用数据还原、accounts 框架 down 窗口还原、`snapshot_account` 离线快照）与就绪门控等适配（见 [`docs/W19_ADAPTATION_REPORT.md`](docs/W19_ADAPTATION_REPORT.md)）。
- **临时内核提权 (`CVE-2026-43499`)**：[`zoufish/GhostLock-ROD-W09`](https://github.com/zoufish/GhostLock-ROD-W09) —— 提供面向 `ROD-W19` 同构内核的 `mtk-SDY-AN00_8.0.0.220` 偏移表与 `SLIDE_MCAST_SHIFT=15 / SLIDE_MCAST_OPT=44` 参数。
- **MagicOS HAware 断网解除方法**：[`smr518/honor-v8-gms`](https://github.com/smr518/honor-v8-gms) —— 首发逆向出 MagicOS `netpolicy` (`1002`/`1003`/`1004`) 与 `network_management` (`1111`) 单 UID 放行接口。
- **无 Root 系统命令通道**：[`RikkaApps/Shizuku`](https://github.com/RikkaApps/Shizuku) —— 提供稳定的 Android `uid=2000` Binder API 与 `UserService` 机制。
- **Termux 终端生态**：[`termux/termux-app`](https://github.com/termux/termux-app) / [`termux/termux-widget`](https://github.com/termux/termux-widget) —— 作为可选 CLI/小组件备用方案的底层支撑。
