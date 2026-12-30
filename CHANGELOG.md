# Changelog

All notable changes to PhairPlay will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

---

## [Unreleased]

### Maintenance
- 引入 v1.1.x 维护门禁与证据体系：`scripts/check-release-consistency.sh`、`scripts/check-structure.sh`、
  `docs/quality/EVIDENCE-MATRIX.md`、`docs/quality/OPEN-POINTS.md`、`docs/quality/MAINTENANCE.md`；
  移除与 CI 冲突的 `scripts/release.sh`，统一以 tag 触发 GitHub Release 为唯一发布链路。
- 新增可复现协议夹具 `tools/dlna_probe.py`（28 项）与 `tools/airplay_probe.py`（31 项），
  替代 P1 阶段的一次性临时脚本，使 EV-005 / EV-006 的 L1 证据可回归复跑（OP-02 关闭）。

---

## [1.1.7] - 2026-12-19

### Added
- AirPlay 镜像旋转跟随与数据连接重开存活（P0）：Annex-B NAL 扫描、帧内 SPS 变化判定、数据连接重开不重置 AES-CTR、
  `videoReconnects` / `videoSpsChanges` 统计、3s 超时释放端口；配套策略与重连单测、仪器测试夹具（P0 实机验证通过）。
- 恢复默认设置二次确认对话框，补齐中/英/德/法文案。

### Changed
- RTSP 单槽位加固：`activeClient` 单槽位、`REQUEST_READ_TIMEOUT_MS = 15_000L`，区分首个请求/半截停顿与请求间空闲；
  切 interleaved RTP 前清除 `soTimeout`（P1 边界 30/30 通过）。
- 工具链分阶段升级（Stage 0→3）：Gradle 9.6.0、AGP 9.5.3、Kotlin 2.5.0、compileSdk 37、targetSdk 35，
  AndroidX / 协程 / DataStore / OkHttp 5.5.1 / Media3 1.11.1 等依赖更新；移除 `org.jetbrains.kotlin.android`，
  迁移 `kotlin.compilerOptions{}`；CI SDK 包同步为 `android-37.0` / `build-tools 36.0.0`。
- Release 工作流同时构建并发布 FireTV（androidtv）与 GoogleTV 两个 APK，并保持幂等；CI 增加双 flavor androidTest 编译检查。

### Fixed
- 重写过期的 `MainActivityTest`，适配导航面板 + Fragment 架构；双 flavor 单测与 lint 全绿。
- README Kotlin 徽章更新为 2.5。

**证据**：`docs/quality/EVIDENCE-MATRIX.md` EV-001 ~ EV-010（p230 / Android 7.1.2 实机验证）。

## [1.1.6] - 2026-11-26

### Fixed
- AirPlay 出画、RTSP 并发、Miracast 开关与 DLNA 兼容性修复。

## [1.1.5] - 2026-11-26

### Changed
- 项目 relicensing 为 GPL-3.0，移除 CDDL 许可的 jUPnP 栈，并在 APK 内附带 GPL 与第三方许可声明。

### Fixed
- `ContextCompat.getColor` 替换 API 23 方法，避免新版 lint 告警。

## [1.1.4] - 2026-11-20

### Fixed
- DLNA 元数据 XML 数字字符引用解码；回环 HLS 分片 URL 重定向到源站主机。

## [1.1.3] - 2026-11-19

### Fixed
- 移植上游 AirPlay / Miracast 两项兼容性修复；补充纯音频会话控制连接 EOF 保护单测。

## [1.1.2] - 2026-11-11

### Fixed
- AirPlay 纯音频会话在控制 socket EOF 后保持存活；清理失效的 Cast V2 参考链接；CI lint 与产物收敛。

## [1.1.1] - 2026-11-09

### Added
- Miracast 卡顿恢复、IDR 请求与播放诊断；真机截图与 14 秒遥控导航演示；v* tag 自动构建并发布签名 APK。

## [1.1.0] - 2026-11-08

### Added
- 四协议接收端形态（AirPlay 2、DLNA、Cast V2、Miracast WFD）与通用 universal APK；Miracast 音频队列修剪单测。

### Fixed
- Miracast 音频延迟修剪、CEA 时序映射与解码器销毁竞态；README 改为面向 Android TV / Google TV 与各类盒子。

---

## [1.0.0-beta.1] - 2026-06-14

### Added

**AirPlay 2 receiver — full stack**
- Screen mirroring (H.264) from macOS 12+ and iOS/iPadOS 16+ via RTSP on port 7000
- FairPlay session decryption: fp-setup v2 (RAOP audio) and v3 (mirroring/Safari) via native libplayfair (JNI); legacy rsaaeskey RSA-OAEP recovery for AirPort Express compatibility
- HomeKit-style pairing: Ed25519 identity, X25519 ECDH key agreement, controller key persistence (`PairingStore`), failed-attempt lockout
- Legacy SRP-6a PIN pairing with on-screen PIN entry screen (`LegacyPairSetupPin`, `PinScreen`)
- `MirrorStreamServer` + `MirrorCrypto` — interleaved RTP reassembly, AES-128-CTR stream decryption (keystream always advanced to prevent reuse)
- `AudioStreamServer` — mirror realtime audio (type 96): UDP RTP, AES-128-CBC, AAC-ELD/AAC-LC decode via MediaCodec, RAOP retransmit, AudioTrack with volume
- `AlacDecoder` + native libalac — RAOP/SDP audio path: AES-128-CBC (per-packet IV) + Apple's ALAC decoder; decode-health mute guard (wrong key → silence, not static)
- `BufferedAudioServer` — AirPlay 2 buffered audio (type 103) accepted and instrumented
- `AirPlayVideoPlayer` — AirPlay video URL mode (`/play`) + transport controls (play/pause/scrub/stop)
- `NowPlayingInfo` (DMAP parser) + album artwork → `NowPlayingScreen` overlay
- `DacpClient` — `_dacp._tcp` discovery + reverse transport control from TV remote to sender (play/pause/skip/volume)
- `AirPlayNtpClient` — Apple NTP for A/V synchronisation
- `InfoResponder` — `GET /info` capability advertisement (plist)
- `PlistCodec` — Apple binary plist encode/decode
- `RaopRsa` — legacy rsaaeskey recovery (RSA-OAEP, AirPort Express key)
- `StreamStats` — per-session RTP statistics (packet count, duplicates, queue drops)
- `Base64Util` — pure-JVM Base64 so SDP parsing is testable without Android framework
- `SdpParser` — extended: codec/encryption/channel/rate parsing for all AirPlay audio types
- Aspect-fit (letterbox/pillarbox) video rendering with black background in `StreamingScreen`
- Real PNG bitmap launcher icon and TV banner (replaces placeholder XML)
- Mirror Audio toggle and PIN-auth toggle in Settings
- Receiver survives app restart/relaunch; mirroring and audio stop cleanly on app exit

**Native layer**
- CMake build for all ABIs (armeabi-v7a, arm64-v8a, x86, x86_64)
- `fairplay_jni.c` — JNI bridge for `playfair_decrypt` with full null/length/OOM validation
- Apple ALAC decoder (C++, vendored) + JNI bridge (`alac_jni.cpp`)
- Reverse-engineered FairPlay (C, `playfair/`) compiled for all ABIs
- Strict-aliasing fix in `modified_md5.c` (union type-punning) and `sap_hash.c` (memcpy + union)

**Test suite**
- 247 unit tests, 0 failures: FairPlay, RaopRsa, Base64Util, ALAC cookie, DMAP, legacy PIN SRP, audio stream server, RTSP handler, service controller
- Robolectric added for framework-dependent tests (Android Base64, Intent, etc.)

**Release infrastructure**
- `scripts/release.sh` — local release script: builds signed GoogleTV + FireTV APKs, creates git tag, publishes GitHub Release via `gh` CLI (no CI minutes consumed)
- First signed GitHub Release: [v1.0.0-beta.1](https://github.com/mazer666/PhairPlay/releases/tag/v1.0.0-beta.1)

### Changed
- `VideoDecoder`: SPS/PPS-driven reinit on resolution change, self-heal on decoder error, keyframe resync after drops, decoupled network reader (bounded queue, drop-under-load), re-attach to Surface after backgrounding
- `AudioPlayer`: extended to support ALAC and new audio stream types from `AudioStreamServer`
- `RtspHandler`: extended to 700+ lines — handles all AirPlay 2 verbs (ANNOUNCE, SETUP plist+SDP, RECORD, TEARDOWN stream-scoped, GET/SET_PARAMETER, FLUSH, PAUSE, photo PUT/DELETE, `/play`, `/rate`, `/scrub`, `/stop`, `/feedback`, buffered-audio control)
- `AirPlayReceiver`: event channel socket now closed via `use {}` block (fixes file-descriptor leak)
- `SettingsFragment`: mirror audio and PIN-auth toggles added

### Fixed
- `DatagramPacket` length reset before each `receive()` call in `AudioStreamServer` — prevented packet truncation when a smaller packet arrived first
- JNI bridge (`fairplay_jni.c`) now validates input arrays for null, length, and OOM before native access — prevents out-of-bounds reads and native crashes
- Strict-aliasing UB in `modified_md5.c` and `sap_hash.c` — union + memcpy replaces direct `uint32_t*` cast of `unsigned char*`
- `Cipher.getInstance()` moved out of hot path in `AudioStreamServer` (~92 allocations/s → 1 per session)

---

<!-- Format:
## [X.Y.Z] - YYYY-MM-DD

### Added
### Changed
### Fixed
### Removed
-->
