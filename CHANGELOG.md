# Changelog

All notable changes to PhairPlay will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

---

## [Unreleased]

## [1.1.10] - 2027-01-01

### Fixed
- 多接口 mDNS 补充应答（T-14）：有线与 Wi-Fi 同时在线时，系统 NsdManager（mdnsd）只在主接口
  应答，另一接口上的发送端发现不了设备。新增按接口的补充应答器 `AirPlayMdnsResponder`：在
  未被 mdnsd 覆盖的 LAN 接口（如 wlan0）上应答 `_airplay._tcp` / `_raop._tcp` 的
  PTR/SRV/TXT/A 查询（A 记录用该接口地址且不带 cache-flush），实例名跟随 NsdManager 实际
  注册名；TXT 记录与命名规则抽到 `AirPlayMdnsSpec` 供两处共用。只应答查询（回复发送者本人，
  单播），不主动组播宣告，避免与 mdnsd 同名冲突被自动改名；接口每 10 秒重扫，接口后加入也能
  覆盖。
- 音频焦点仲裁（T-12）：AirPlay / DLNA / Cast 共享音频输出，后到的投屏会话获取焦点并停止
  先到者（AirPlay 结束 URL 视频并关闭控制连接释放槽位、DLNA 停止播放、Cast 停止播放），
  会话结束或服务停止时释放系统音频焦点；同一会话重复的 `CONNECTED` 不会重复请求焦点，
  被抢占方的收尾状态也不会误释放新持有者的焦点。
- mDNS 服务名防冲突（上游 `8b64346` / #23）：`_airplay._tcp` 改为以 `<设备名> (AirPlay)` 注册，
  不再使用裸设备名（Android 14 系统会用设备名注册 `_androidtvremote2._tcp`，同名会让 AirPlay
  服务被 mDNS 守护进程拒绝，设备在所有 AirPlay 列表里隐身）；注册失败按编号换名重试
  （`(AirPlay 2)`、`(AirPlay 3)`，最多 3 次）；`_raop._tcp` 沿用同一设备名并按 UTF-8 字节
  截断到 63 字节以内（规则集中在 `MdnsServiceName`）。
- `deviceid` 不再广播硬件 MAC 或全设备相同的占位地址 `aa:bb:cc:dd:ee:ff`（上游 `8b64346` /
  SEC-12）：安装后首次启动生成一个随机本地管理 MAC 并持久化（`phairplay_device_mac`），
  mDNS TXT `deviceid`、`/info` 的 `deviceID`/`macAddress` 与 `/server-info` 的 `deviceid`
  统一使用该值。
- 屏幕常亮/防屏保补全（T-13）：新增 `ScreenAwakeController` 统一管理 `FLAG_KEEP_SCREEN_ON`
  与 MediaSession，覆盖 DLNA/Cast 播放器、AirPlay 镜像、照片、AirPlay 音频卡片与 PIN 界面；
  返回首页或退到后台时释放，不再只有 DLNA 播放器常亮。
- DLNA 先启动描述服务再广播 SSDP（上游 `6c35b6f` / `1384548`）：新增 `DlnaAdvertiser` 统一管理
  描述服务与 SSDP，启动顺序改为 HTTP 就绪后再宣告，控制点不会再拿到尚未服务的 `LOCATION`；
  网络丢失时停止 SSDP，恢复后（同 IP 或新 IP）自动重新宣告，描述服务不可用时先重建；决策逻辑
  集中在纯函数 `DlnaReadvertisePlan`。

### Changed
- 升级后首次启动会生成新的 `deviceid`，发送端需重新选择一次该设备（旧配对缓存随之失效）。
- Android 14 命名冲突修复以单测/静态验证为主（本机仅 p230 Android 7.1.2），需 Android 14
  设备复验；p230 验证见 `docs/quality/EVIDENCE-MATRIX.md` EV-016。

### Security
- 诊断端口（8099）改为可选设置项，**默认关闭**（OP-01）：关闭时不监听端口；开启时由
  `DiagnosticsGate` 生成并持久化 128 位随机令牌，`DiagnosticsServer` 仅放行回环地址
  （`adb forward`）或携带令牌的请求（`?token=`、`X-Diag-Token`、`Authorization: Bearer`），
  其余返回 `401`。设置页「开发者」新增「诊断端口」开关，调试信息弹窗显示带令牌的地址；
  README 端口表、`tools/collect-device-logs.sh`（经 adb forward 走回环抓取）与
  `probe/*.py`（可用 `PHAIRPLAY_DIAG_TOKEN`）同步更新。

## [1.1.9] - 2026-12-31

### Fixed
- AirPlay 镜像 FU-A 重组增加 8 MB 上限（上游 `7b5122a` / SEC-03）：单个 RTP 帧此前已有 2 MB
  上限，但重组缓冲无上限，异常发送端可使进程 OOM；超限时丢弃当前分片与未完成单元并只记录
  大小，下一个起始分片重新开始。
- 位图解码统一走 `SafeBitmapDecoder`（上游 `ff993e2` / SEC-02）：AirPlay `/photo`、Now Playing
  封面与音乐封面解码前先读头部校验（长边 ≤ 4096、像素 ≤ 4096²），再按 `inSampleSize` +
  RGB_565 解码；12000×12000 的 JPEG 头炸弹被拒绝且不 OOM。
- 镜像音频双栈绑定（上游 `ec0b20c` / #25）：音频 UDP 端口在 IPv6 与 IPv4 通配地址监听同一端口，
  iPhone（IPv4）与 Mac（IPv6）均可送达；SETUP 中单条流启动失败不再返回 400 拖垮镜像画面，
  仅当请求的流全部失败才拒绝。
- 二进制 plist 改由纯 Kotlin `Bplist00Decoder` 解码：覆盖全部标记、扩展长度与边界校验，拒绝
  越界偏移、引用环与过深嵌套；dd-plist 仅保留 XML 解析与编码，规避个别 ROM 上 D8 脱糖类缺失
  导致的 `NoClassDefFoundError`。`SETUP` 仅把输入格式错误映射为 400。

### Changed
- 上游署名补齐：README 与 `THIRD_PARTY_NOTICES.md` 增加 mazer666/PhairPlay（Apache-2.0）来源
  声明与许可全文附录（随 APK 打包）；`docs/guides/` 两处旧上游链接改指 `cyj265/PhairPlay`。

### Maintenance
- 新增 41 个 JVM 单测（`RtpInterleavedTest`、`SafeBitmapDecoderTest`、`AudioUdpSocketTest`、
  `MirrorSetupStreamsTest`、`Bplist00DecoderTest`）与 1 条仪器测试 `Bplist00DeviceTest`；
  双 flavor 单测 410×2。抽出 `AudioUdpSocket`、`MirrorSetupStreams`、`SafeBitmapDecoder`、
  `Bplist00Decoder`；收紧结构基线 `MainActivity` 2516、`RtspHandler` 1204。

## [1.1.8] - 2026-12-31

### Changed
- 原生层 `libplayfair.so` 的 JNI 边界迁移至 Rust（`rust/playfair-jni`，`#![no_std]`、零外部 crate、
  4 ABI 构建），接管 `FairPlay.nativePlayfairDecrypt`；保留 `USE_RUST_JNI=OFF` 回退旧 C 桥的开关，
  构建需 Rust stable 与 4 个 Android target（见 README）。CI 与 Release 工作流同步安装 Rust 工具链。
- 以 `app/src/main/cpp/jni_anchor.c` 显式引用 Rust JNI 符号并配合 `--gc-sections`，避免 `--whole-archive`
  拉入 Rust std / backtrace 导致 `.so` 膨胀（arm64 `libplayfair.so` 约 174 KB）。

### Fixed
- 修复 `app/src/main/cpp/playfair/sap_hash.c` 中 `buffer3[132]` 未初始化读取的 C 侧未定义行为
  （`garble()` 会读取未写入索引）；显式零初始化 `buffer1[210]` 与 `buffer3[132]`，
  使 Rust 桥与旧 C 桥的 4 组 PlayFair golden 向量逐字节一致。
- PlayFair 入口校验 `message3[12]` 合法 mode（0–3），非法值返回失败而不是越界读；
  测试向量改用合法 mode 并重采 4 组 golden，新增 `playfairRejectsInvalidModeByte` 仪器断言。
- AirPlay 单槽位竞态：`ClientSlotGate` 在锁内分配/等待槽位（250 ms 宽限），
  控制连接断开后立刻重连不再被误判为第二个客户端而返回 503。
- DLNA 续播位置：`PendingSeek` 把暂存 Seek 绑定到 URI，暂停超过 60 s 释放解码槽后
  点「继续播放」从原位置续播，不再回到 0 秒。
- DLNA 死端口/超时：`SourceConnectionErrorPolicy` 对连接类失败立即报错（不再按默认策略重试），
  错误分支明确 `STOPPED / ERROR_OCCURRED` 并提示片源不可达，不再长时间停在 PLAYING/OK。
- 设备名称：首页与 AirPlay `/info` 的 `name` 读取设置中的自定义名称；设置页改名/恢复默认后
  立即重启接收器，mDNS（AirPlay/RAOP/Cast）与 `/info` 同步生效，无需手动重启。
- 首页协议卡在服务停止时显示「已停止 / 服务已停止，请点『启动』」，不再误报「已停用 / 请在设置中启用」。
- 播放器隐藏后左侧按钮文案在暂停后立即变为「继续播放（已暂停）」；冷启动时补发
  `setUiWindowFocused`，不再出现「UI 已 resume 但窗口没有焦点」的日志刷屏。
- AirPlay 镜像解码增加软件解码回落（`AvcDecoderFactory`：默认解码器 → 平台软解 →
  `OMX.google.h264.decoder`），硬解被 ROM 杀掉后不再直接失败。
- 协议夹具适配真机行为：`tools/dlna_probe.py` 跟随 SSDP LOCATION 端口（8899 占用时回退 8900）、
  A08 接受带 `UPnPError` 的 HTTP 500/501；`tools/airplay_probe.py` C02 使用最小可用 ALAC SDP、
  B07 轮询等待单槽位释放。

### Maintenance
- 引入 v1.1.x 维护门禁与证据体系：`scripts/check-release-consistency.sh`、`scripts/check-structure.sh`、
  `docs/quality/EVIDENCE-MATRIX.md`、`docs/quality/OPEN-POINTS.md`、`docs/quality/MAINTENANCE.md`；
  移除与 CI 冲突的 `scripts/release.sh`，统一以 tag 触发 GitHub Release 为唯一发布链路。
- 新增可复现协议夹具 `tools/dlna_probe.py`（入库版 27 项）与 `tools/airplay_probe.py`（31 项），
  替代 P1 阶段的一次性临时脚本，使 EV-005 / EV-006 的 L1 证据可回归复跑（OP-02 关闭）。
- 新增 `NativeBridgeDeviceTest` on-device golden 等价性门禁（4 个 JNI 接口）；
  在 p230（Android 7.1.2 / API 25，IP `192.168.10.11`）完成 Rust 桥 4/4 仪器测试、
  DLNA 27/27 与 AirPlay 31/31 真机夹具复跑（EV-012，NV-006 关闭）。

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
