# docs/ 文档索引

> 最后整理：2026-12-30（历史已重写：全部 AGNAGAN 提交邮箱统一为 `123486067+AGNAGAN@users.noreply.github.com`，GitHub 正确显示署名；重写前历史见远端分支 `backup/pre-auth-rewrite`。文档/变更记录中的旧提交哈希对应重写前版本）

## 当前有效文档

| 文档 | 内容 | 状态 |
|---|---|---|
| [REPRODUCE.md](REPRODUCE.md) | 从零复现部署指南（依赖、步骤、验收） | 有效 |
| [TECHNICAL_NOTES.md](TECHNICAL_NOTES.md) | MagicOS 8 阻断机制与绕过原理（HAware、SELinux 域、BCP、锁协议、事务化备份） | 有效 |
| [UPSTREAM_DIFF_ANALYSIS_REPORT.md](UPSTREAM_DIFF_ANALYSIS_REPORT.md) | fork 与上游 v1.2.7 差异分析（A 通用修复 / B W19 专属 / C 上游已吸收）+ 回传执行记录（PR #1–#5） | 有效（fork/上游关系主报告） |
| [REAL_DEVICE_TEST_CHECKLIST.md](REAL_DEVICE_TEST_CHECKLIST.md) | 真机测试清单 + 2026-12-18 测试结果矩阵（冷启动自动恢复 PASS） | 有效 |
| [W19_CODE_CHANGES.md](W19_CODE_CHANGES.md) | W19 适配代码变更记录（RootBridge/MainActivity/post_rescan + v1.2.5/v1.2.7 合并与后续修复链） | 有效 |

## 历史文档（过程记录，结论以当前代码为准）

| 文档 | 内容 | 备注 |
|---|---|---|
| [W19_ADAPTATION_REPORT.md](W19_ADAPTATION_REPORT.md) | W19 适配总体报告（12-16 终验核销） | 末尾「八、后续更新」补充 12-18 进展 |
| [W19_PITFALLS.md](W19_PITFALLS.md) | 12 个适配坑的实测记录（现象→根因→方案→验证） | 根因分析仍有效 |
| [CODE_REVIEW_REPORT.md](CODE_REVIEW_REPORT.md) | 全仓代码审查与合并复核（6 HIGH / 14 MEDIUM / 17 LOW + 合并后 N1–N17） | 遗留项已修（见 §七），头部含最新 HEAD |
| [UPSTREAM_BACKPORT_REPORT.md](UPSTREAM_BACKPORT_REPORT.md) | v1.2.4 分叉点的回传候选报告 | 已过时（顶部有历史标注），以 UPSTREAM_DIFF_ANALYSIS_REPORT.md 为准 |

## 阅读顺序建议

1. **部署/复现** → REPRODUCE.md
2. **原理** → TECHNICAL_NOTES.md
3. **fork 与上游关系 / 回传** → UPSTREAM_DIFF_ANALYSIS_REPORT.md
4. **真机验证** → REAL_DEVICE_TEST_CHECKLIST.md
5. **W19 适配细节** → W19_CODE_CHANGES.md（变更链）+ W19_PITFALLS.md（坑）+ W19_ADAPTATION_REPORT.md（总体结论）
