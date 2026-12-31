# 未闭环清单（Open Points）

> 按**对用户的实际损害**排序，而不是按技术难度或提交时间排序。每项必须有：损害、证据、关闭条件、状态。
> `状态` 仅允许 `open` / `mitigated` / `closed`；本文件由 `scripts/check-release-consistency.sh` 校验。

## 发布阻断项（Release Blockers）

> 本节为空表示当前允许打 tag 发布。任何新增阻断项必须写清关闭条件。
> 发布前门禁会检查本节是否含 `open` 项。

（无）

---

## 按损害排序的清单

### OP-01 · `8099` 诊断端口无鉴权 · P1 · `closed`

- **损害**：同一局域网内任意客户端可读取实时运行日志，可能包含设备名、局域网 IP、配对与连接细节；攻击者无需认证即可观测投屏活动。
- **证据**：`README.md` 端口表（8099/tcp 只读日志）；`docs/quality/EVIDENCE-MATRIX.md` EV-009（p230 实机监听）。
- **取舍**：目前它是排障的主要手段（见 `tools/collect-device-logs.sh`），且应用定位为「不联网、无账号」的家庭局域网接收端；加鉴权会提高用户排障门槛。
- **关闭条件**：提供可关闭的「诊断端口」设置项 + 随机 token 或仅本机/白名单访问，并同步更新 README 与诊断脚本；完成回归后改 `closed`。
- **状态**：已提供设置项「诊断端口」（默认关），开启时 `DiagnosticsGate` 生成并持久化 128 位随机令牌；`DiagnosticsServer` 仅放行回环（`adb forward`）或携带令牌（`?token=` / `X-Diag-Token` / `Authorization: Bearer`）的请求，其余 `401`。README 端口表、`tools/collect-device-logs.sh`、`probe/*.py` 已同步；p230 真机回归见 EVIDENCE-MATRIX EV-015。

### OP-02 · P1 协议压测夹具未入库 · P1 · `closed`

- **损害**：DLNA 28/28（EV-005）与 AirPlay 边界 30/30（EV-006）原用一次性临时脚本，已清理，导致证据**不可复现**、后续改动无法做协议回归。
- **关闭条件**：将两份夹具整理进 `tools/`（纯 Python 标准库、可指向任意 IP），在 TESTING.md 写明运行方式，并本地自检通过。
- **状态**：`tools/dlna_probe.py`（入库版 27 项）与 `tools/airplay_probe.py`（31 项）已入库；本地 mock 自检 27/27 与 31/31 全通过（EV-011）；2026-12-31 在 p230 真机复跑 27/27 与 31/31 全通过（EV-012，NV-006 已关闭）。

### OP-03 · 13 个 Kotlin 文件超过 400 行上限 · P1 · `mitigated`

- **损害**：`docs/CONTRIBUTING.md` RULE 1 规定单文件 ≤400 行，但存量最大文件 `DlnaReceiver.kt` 达 3837 行；规则与实际不符会稀释代码审查标准。
- **证据**：`docs/quality/STRUCTURE_BASELINE.txt`（基线冻结清单，由 `scripts/check-structure.sh` 校验）。
- **缓解**：门禁已改为「新文件 ≤400 行；存量文件行数只减不增」，避免一次性大重构阻塞 v1.1.x 维护。
- **关闭条件**：按模块逐步拆分存量超长文件，直至基线清单清空。

### OP-04 · CHANGELOG 未覆盖 v1.1.0–v1.1.7 · P2 · `closed`

- **损害**：`CHANGELOG.md` 停在 1.0.0-beta.1，公开版本无变更记录，Release Notes 只能靠 `--generate-notes` 罗列 commit。
- **关闭条件**：补齐 `[1.1.7]` 及此前 v1.1.x 的概要节，并由 `scripts/check-release-consistency.sh` 强制「每个 `versionName` 必须有对应 CHANGELOG 节」。
- **状态**：已补齐 v1.1.x 概要节，并纳入版本一致性门禁。

### OP-05 · 本地发布脚本与 CI 双轨冲突 · P2 · `closed`

- **损害**：`scripts/release.sh` 在本地打 tag 会触发 GitHub Release 工作流重复发布，且其 APK 命名（`PhairPlay-vX.Y.Z-firetv.apk`）与 CI（`PhairPlay-vX.Y.Z-androidtv.apk`）不一致，历史 v1.1.7 曾因此补发 GoogleTV 资产。
- **关闭条件**：移除废弃脚本，统一以「改版本 → 写 CHANGELOG → 过门禁 → 打 tag → CI 发布」为唯一发布链路；在 `docs/quality/MAINTENANCE.md` 写明。
- **状态**：已删除 `scripts/release.sh`，发布链路收敛到 `.github/workflows/release.yml`。

### OP-06 · `docs/TESTING.md` 与真实现状脱节 · P2 · `closed`

- **损害**：仍列 5 个早期测试类、未提仪器测试与双 flavor CI 任务，容易误导贡献者以为测试覆盖面很小。
- **关闭条件**：同步双 flavor 单测、仪器测试、证据分级与 v1.1.x 门禁命令。
- **状态**：已更新。

### OP-07 · Gradle 9.9.4 / targetSdk 36 未评估 · P2 · `open`

- **损害**：工具链与 targetSdk 落后于最新平台要求，长期会影响上架或新 API 适配；但当前 Gradle 9.6.0 / AGP 9.5.3 / targetSdk 35 已实机与 CI 双验证，贸然升级收益低、风险高。
- **证据**：`gradle/wrapper/gradle-wrapper.properties`、`app/build.gradle.kts`、`docs/quality/EVIDENCE-MATRIX.md` EV-008 / EV-009。
- **关闭条件**：作为独立升级阶段（沿用 Stage 0→3 的分步做法），在双 flavor 单测、lint 与 p230 实机回归全绿后再合入。

### OP-08 · Google TV flavor 与真实发送端缺 L2 证据 · P2 · `open`

- **损害**：当前 L2 证据几乎全部来自 p230（`firetv` flavor，API 25）；`googletv` flavor、macOS/iOS AirPlay、官方 Cast Connect、Miracast 长稳均未实机验证，存在「CI 全绿但电视上不可用」的风险。
- **证据**：`docs/quality/EVIDENCE-MATRIX.md` NV-001 ~ NV-005。
- **关闭条件**：按 NV-001…NV-005 逐项补 L2 记录；每项必须绑定 commit、设备、固件、日志。

### OP-09 · 项目更名（阶段 A / 阶段 B）待定名 · P3 · `open`

- **损害**：沿用上游 `PhairPlay` 品牌易与上游混淆，但更名涉及 `applicationId`、DataStore 键、JNI 符号与升级覆盖安装，误操作会破坏现有用户数据。
- **关闭条件**：用户确认新名称后，先执行阶段 A（展示品牌、文档、发布链路、仓库名，保留 `applicationId` 与持久化键），再评估阶段 B（包名/JNI/数据迁移）。
- **约束**：禁止无脑全局替换；保留 GPL-3.0 与上游 `mazer666/PhairPlay` 来源声明。

### OP-10 · Release Notes 结构化程度低 · P3 · `closed`

- **损害**：`release.yml` 使用 `--generate-notes`，只按 commit 列表生成，缺少证据矩阵引用与已知限制摘要。
- **关闭条件**：改为从 `CHANGELOG.md` 对应版本节 + 证据/未闭环清单链接生成模板化 Release Notes，并在发布前经一致性门禁校验。
- **状态**：已改为 `--notes-file release-notes.md`，并由 `verify` job 校验 CHANGELOG 节与证据引用；下一个 tag 发布时生效。
