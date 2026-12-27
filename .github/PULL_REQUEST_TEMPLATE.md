## 变更摘要

<!-- 改了什么、为什么改、影响哪些协议 / flavor / 持久化数据 -->

## 证据等级

<!-- 勾选本次变更实际取得的证据；未勾选的不得在说明中写成「已验证」 -->

- [ ] L0 `automated_fixture`：双 flavor 单测 / Robolectric / lint
- [ ] L1 `protocol_fixture`：本机或局域网协议夹具（写明脚本路径与结果）
- [ ] L2 `physical_trial`：真实设备实测（写明设备、固件、commit、观察结果）
- [ ] `NOT RUN`：本次无设备/协议证据，仅代码与 L0 检查

<!-- 若取得 L1/L2 证据，请在 docs/quality/EVIDENCE-MATRIX.md 追加或更新对应行 -->

## 门禁与测试

- [ ] `bash scripts/check-structure.sh` 通过
- [ ] `bash scripts/check-release-consistency.sh` 通过
- [ ] `./gradlew :app:testFiretvDebugUnitTest :app:testGoogletvDebugUnitTest` 通过
- [ ] `./gradlew :app:lintFiretvDebug :app:lintGoogletvDebug` 通过（若涉及 UI / 清单 / 资源）
- [ ] 无新增 Kotlin 文件超过 400 行，存量基线文件未增长

## 未闭环项

<!-- 若引入了已知限制或临时绕行，请在 docs/quality/OPEN-POINTS.md 登记，并在此链接条目 ID -->

- [ ] 无新增未闭环项 / 已登记：OP-__

## 发布影响

- [ ] 不涉及版本号；或已同步更新 `app/build.gradle.kts`、`CHANGELOG.md` 并按 `docs/quality/MAINTENANCE.md` 走 tag 发布
