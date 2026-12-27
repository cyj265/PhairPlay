# v1.1.x 维护流程（Maintenance SOP）

> 本流程借鉴 `mazer666/PhairDLNA` 的工程治理方法，但按本 fork 的真实条件收敛：
> **一个可复现的门禁 + 一张诚实的证据表 + 一份按损害排序的清单**，不引入重型文档体系。

## 三条原则

1. **单一事实来源**：版本号只在 `app/build.gradle.kts` 定义；SDK/NDK/CMake 版本由构建配置推导并校验工作流一致；
   变更记录只在 `CHANGELOG.md`；状态只在 [OPEN-POINTS.md](OPEN-POINTS.md)。不允许在另一处悄悄改版本。
2. **证据分级**：[EVIDENCE-MATRIX.md](EVIDENCE-MATRIX.md) 区分 `automated_fixture`（L0）、`protocol_fixture`（L1）、
   `physical_trial`（L2）与 `NOT RUN`。**「能构建」不等于「能在电视上工作」**；没有 L2 证据不得宣称「已支持某设备」。
3. **按损害排序**：未闭环问题按对用户的实际损害排队，而不是按提交时间；每个问题必须有损害、证据、关闭条件与状态。
   发布阻断项单独列出，为空才允许打 tag。

---

## 一、日常改动

```bash
# 1. 快速类型检查与单测（双 flavor）
./gradlew :app:compileFiretvDebugKotlin :app:testFiretvDebugUnitTest :app:testGoogletvDebugUnitTest

# 2. 本地门禁（与 CI quality-gate 完全一致）
bash scripts/check-structure.sh
bash scripts/check-release-consistency.sh

# 3. lint（发布前必跑）
./gradlew :app:lintFiretvDebug :app:lintGoogletvDebug
```

提交信息沿用 Conventional Commits（`feat` / `fix` / `docs` / `test` / `refactor` / `perf` / `chore`）。
改动涉及协议、解码、重连或 UI 导航时，PR 描述必须写明证据等级与回归方式；不得只写「测试通过」。

### 结构基线规则

`docs/CONTRIBUTING.md` RULE 1 规定 Kotlin 单文件 ≤400 行。存量 13 个超长文件冻结在
[STRUCTURE_BASELINE.txt](STRUCTURE_BASELINE.txt)：**新文件不得超 400 行，存量文件行数只减不增**。
拆分文件后如果基线值下降，顺手更新该基线文件，让门禁继续收紧。

---

## 二、证据登记

每次真机、协议压测或发布安装验证后，在 [EVIDENCE-MATRIX.md](EVIDENCE-MATRIX.md) 追加/更新一行：

- 必填：ID、能力/场景、等级、commit 短 hash、设备/固件、方法与原始观察结果、日期。
- 失败记录保留，修复后另起一行并引用修复 commit。
- 一次性临时脚本必须标注「夹具未入库」，并登记到 [OPEN-POINTS.md](OPEN-POINTS.md) 避免证据不可复现。
- L2 记录附 `tools/collect-device-logs.sh` 的输出目录或等价日志摘要（不含密钥）。

门禁会校验证据表中所有反引号包裹的 7/40 位 commit 引用真实存在于 git 历史；CI 使用 `fetch-depth: 0`。

---

## 三、发布流程（唯一链路：tag → CI）

已废弃旧的本地 `scripts/release.sh`：**不再本地打 tag 后手工 `gh release create`**，避免双轨发布与资产命名分叉。

1. 确定版本号：`v1.1.Z` 递增 `versionCode`（每次发布 +1），`versionName` 使用 semver；
   两者只在 `app/build.gradle.kts` 修改。
2. 在 `CHANGELOG.md` 的 `[Unreleased]` 下整理变更，再新增 `## [X.Y.Z] - YYYY-MM-DD` 节，
   引用本次相关证据矩阵 ID（如 `EV-009`）。
3. 检查 [OPEN-POINTS.md](OPEN-POINTS.md)：「发布阻断项」必须为空；仍为 `open` 的 P1/P2 项如实写进 Release Notes
   的已知限制，不隐瞒。
4. 本地跑完整门禁与双 flavor 单测/lint（见第一节）。
5. 提交并推送到 `main`，确认云端 CI 三个 job（`quality-gate`、`jvm-tests`、`android-lint`）全绿。
6. 打 tag 并推送：`git tag -a v1.1.Z -m "Release v1.1.Z" && git push origin v1.1.Z`。
7. Release 工作流的 `verify` job 会再次校验 tag ↔ `versionName` ↔ `CHANGELOG` ↔ SDK 包 ↔ 证据引用，
   通过后构建两个签名 APK 并以 CHANGELOG 对应节 + 证据/限制摘要生成 Release Notes，幂等上传资产：
   - `PhairPlay-vX.Y.Z-androidtv.apk`（通用电视版，minSdk 25）
   - `PhairPlay-vX.Y.Z-googletv.apk`（Google TV，minSdk 29）

---

## 四、发布后核对

- [ ] GitHub Release 同时存在 `androidtv` 与 `googletv` 两个 APK，说明含证据矩阵与未闭环清单链接
- [ ] Release 工作流 `verify` 与 `release` 均成功，签名证书 SHA-256 与此前版本一致（可覆盖安装）
- [ ] 在真机安装公开 APK，记录 pid、监听端口、`/info` 与 DLNA descriptor 状态码、`logcat` 无 FATAL
- [ ] 将实机观测作为新的 L2 记录写入 [EVIDENCE-MATRIX.md](EVIDENCE-MATRIX.md)（绑定发布 commit）

---

## 五、回滚与紧急修复

- **不删除已发布 tag、不改写已发布 Release 资产**：历史证据与用户已安装版本需要可追溯。
- 发现回归时，按「新版本修复」处理：`versionCode` 继续递增，新增 `CHANGELOG` 节，先在 [OPEN-POINTS.md](OPEN-POINTS.md)
  的「发布阻断项」登记并写明关闭条件，修复并补 L0/L2 证据后关闭阻断项再发布。
- 只有签名证书失窃或严重安全事件才需要启用新的签名密钥；这会破坏覆盖安装，必须提前公告并走数据迁移评估。

---

## 六、与上游及更名的边界

- 本项目以 **GPL-3.0** 发布，保留上游 `mazer666/PhairPlay` 与 RPiPlay / shairplay / MiracastReceiver 的来源声明；
  借鉴其他项目的治理方法时**只借鉴做法，不跨许可复制源码**。
- 未定名之前不得修改 `applicationId`、DataStore 键（`phairplay_settings` / `phairplay_prefs` / `phairplay_pairings`）、
  JNI `Java_com_phairplay_*` 与协议标识；更名按 [OPEN-POINTS.md](OPEN-POINTS.md) OP-09 的两阶段执行。
