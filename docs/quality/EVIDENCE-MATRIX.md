# 证据矩阵（Evidence Matrix）

> 适用范围：v1.1.x 维护线。原则：**「能构建」不等于「能在电视上工作」**；每条能力结论必须绑定证据等级、commit、设备与观察结果。
> 本文件由 `scripts/check-release-consistency.sh` 校验：引用的 commit 必须存在于本仓库。

## 证据等级

| 等级 | 标签 | 含义 | 可作为发布依据？ |
|---|---|---|---|
| L0 | `automated_fixture` | JVM 单测 / Robolectric / 编译与 lint 门禁；不依赖网络与设备 | 仅证明代码逻辑与构建健康 |
| L1 | `protocol_fixture` | 本机或局域网协议夹具（模拟发送端、真实 socket 握手、真实 HTTP/RTSP 请求） | 可证明协议边界与竞态，不证明真机兼容 |
| L2 | `physical_trial` | 真实电视盒子 + 真实发送端或真实部署观测，带设备型号、固件、commit、观察结果 | 是「支持某设备/场景」的唯一依据 |
| — | `NOT RUN` | 尚未验证 | **不得**写成「已支持」「已验证」 |

## 登记规矩

1. 每次实机或协议压测后，在本表追加一行（或更新对应行），**必须写 commit 短 hash**、日期、设备/固件、命令或脚本路径、原始观察结果。
2. 失败记录同样保留，不得删除；修复后新增一行并引用修复 commit。
3. L2 记录必须附 `tools/collect-device-logs.sh` 的输出目录或等价日志摘要（不含密钥）。
4. 一次性临时脚本产生的证据必须标注「夹具未入库」，并登记到 [OPEN-POINTS.md](OPEN-POINTS.md) 待补，避免证据不可复现。
5. 发布前由 `scripts/check-release-consistency.sh` 校验本表 commit 引用有效；发布说明引用本表 ID。

---

## v1.1.7 已登记证据

| ID | 能力 / 场景 | 等级 | Commit | 设备 / 环境 | 方法与观察结果 | 日期 |
|---|---|---|---|---|---|---|
| EV-001 | 双 flavor JVM 单测与 lint | `automated_fixture` | `e3d309a` | GitHub Actions `ubuntu-latest` / JDK 17 / compileSdk 37 | 云端 CI run `51559684810` 成功：`:app:testFiretvDebugUnitTest`、`:app:testGoogletvDebugUnitTest`、双 flavor lint、双 flavor androidTest 编译全绿 | 2026-12-24 |
| EV-002 | 仪器测试（镜像解码 + UI） | `physical_trial` | `96099bc` | p230（Phicomm N1，Android 7.1.2 / API 25） | 全量仪器测试 4/4 通过：`MirrorStreamServerDeviceTest`（EGL pbuffer + `SurfaceTexture`，`assets/land.h264` / `port.h264`）与重写后的 `MainActivityTest` | 2026-12-19 |
| EV-003 | AirPlay 镜像旋转跟随与数据连接重开存活（P0） | `physical_trial` | `ad72a34` | p230（Phicomm N1，Android 7.1.2 / API 25） | Annex-B NAL 扫描 + 帧内 SPS 变化判定；数据连接重开不重置 AES-CTR；实机验证旋转与重连后画面恢复 | 2026-12-19 |
| EV-004 | P0 策略与重连单元测试 | `automated_fixture` | `ad72a34` | JVM / Robolectric | `MirrorStreamPolicyTest`、`MirrorStreamServerReconnectTest` 通过；3s 超时释放端口，`videoReconnects` / `videoSpsChanges` 统计 | 2026-12-19 |
| EV-005 | DLNA 连切 / 竞态 / 风暴压测 | `protocol_fixture` | `2e4653b` | 局域网 PC `192.168.10.13` ↔ p230 `192.168.10.2`，DLNA `8899` | 28/28 通过（P1 原始脚本）；已由 `tools/dlna_probe.py`（入库版 27 项）替代，见 EV-011 / EV-012 | 2026-12-19 |
| EV-006 | AirPlay 握手边界探测 | `protocol_fixture` | `2e4653b` | 局域网 PC ↔ p230，AirPlay `7000` | 30/30 通过（含 503 后 RST、半截请求、请求间空闲）；原一次性脚本 `p1_airplay_probe_v2.py` 已由 `tools/airplay_probe.py`（31 项）替代并入库，见 EV-011 | 2026-12-19 |
| EV-007 | RTSP 单槽位与读超时加固 | `automated_fixture` | `2e4653b` | JVM + 局域网夹具 | `activeClient` 单槽位；`REQUEST_READ_TIMEOUT_MS = 15_000L`；`CountingInputStream` 区分首个请求/半截停顿与请求间空闲；切 interleaved RTP 前清除 `soTimeout` | 2026-12-19 |
| EV-008 | 工具链升级（Stage 0→3） | `automated_fixture` | `5a62650` | JDK 17 / Gradle 9.6.0 / AGP 9.5.3 / Kotlin 2.5.0 / compileSdk 37 | 双 flavor 单测与 lint 通过；移除 `org.jetbrains.kotlin.android`，`kotlinOptions{}` 迁移为 `kotlin.compilerOptions{}`；提交链 `cb0123a` → `974c653` → `ed87c9b` → `fd81c16` → `4791669` → `5a62650` | 2026-12-20 |
| EV-009 | v1.1.7 公开 APK 实机安装与运行 | `physical_trial` | `4cc0485` | p230（Phicomm N1，Android 7.1.2 / API 25，IP `192.168.10.2`），公开 APK `PhairPlay-v1.1.7-androidtv.apk` | 安装后 pid `32613`；`7000` / `8099` / `8899` 监听；`GET /info` 与 DLNA descriptor 均 `200`；`logcat` 无 FATAL | 2026-12-24 |
| EV-010 | 恢复默认设置二次确认与发布链路修复 | `automated_fixture` | `8f1f7f0` | JVM / `ubuntu-latest` | `SettingsFragment` 二次确认，中/英/德/法文案补齐；Release 工作流双 flavor 构建与上传（`c9b4302`）；CI 增加双 flavor androidTest 编译（`a300fc2`） | 2026-12-24 |
| EV-011 | 协议夹具入库与本地自检 | `automated_fixture` | `9600b32` | 本机 Python 3 标准库 mock（**非真机**） | `tools/dlna_probe.py`（入库版 27 项）与 `tools/airplay_probe.py`（31 项）全通过；覆盖描述符/SCPD/DIAL/SOAP/GENA/并发风暴与 OPTIONS/info/畸形请求/单槽位 503/半截请求恢复/连切。真机复跑见 EV-012 | 2026-12-30 |
| EV-012 | Rust PlayFair JNI 边界迁移 + C 侧 UB 修复 + 全面测试问题修复 + 真机回归 | `physical_trial` | `4fcaa7d` | p230（Phicomm N1，Android 7.1.2 / API 25，IP `192.168.10.11`），`rust/playfair-jni`（`no_std` 零外部 crate），4 ABI debug APK | `NativeBridgeDeviceTest` 4/4（含 `playfairRejectsInvalidModeByte`，4 组合法 mode 0–3 的 PlayFair golden 向量三次复采一致）；`sap_hash.c` 的 `buffer3[132]` 未初始化读取已显式零初始化；`nm -D` 确认 4 ABI 导出原 JNI 符号，`libplayfair.so` arm64 174 KB；双 flavor 单测 369×2、门禁 10/10 + 25/25 全通过；真机：仪器测试 8/8、`airplay_probe.py` 31/31（连跑 5 次）、`dlna_probe.py` 27/27、DLNA 播放场景 39/39、Cast 16/16、开关联动 10/10、mDNS 三类服务；11 项修复真机复验：改名即时生效（首页 mDNS `/info`）、暂停 60 s 续播 12s→16s、死端口约 10.6 s 内 STOPPED/ERROR_OCCURRED、服务停止卡片文案、暂停按钮文案、冷启动窗口焦点、单槽位重连 5×31/31 | 2026-12-31 |
| EV-013 | v1.1.9 P0 安全与兼容修复（FU-A 上限 / 位图炸弹 / 音频双栈与 SETUP 隔离 / bplist00 自研解码）+ 上游署名 | `physical_trial` | `3679169` | p230（Phicomm N1，Android 7.1.2 / API 25，IP `192.168.10.11`），firetv debug APK | 双 flavor 单测 410×2 全通过；仪器测试 9/9（含新增 `Bplist00DeviceTest`）；`tools/airplay_probe.py` 31/31、`tools/dlna_probe.py` 28/28（跟随 SSDP LOCATION 端口）、DLNA 播放场景 39/39、Cast 16/16；真机 `/photo`：有效 PNG 正常显示（截图确认），12000×12000 JPEG 头炸弹返回 200 后被 `PhotoScreen` 拒绝、pid 不变且无 FATAL；开关联动经界面与端口复核（AirPlay 7000 / DLNA 8899 / Cast 8009，测试后已恢复默认）；镜像音频真实发送端回归未运行（见 NV-001），双栈与 SETUP 隔离由 `AudioUdpSocketTest`、`MirrorSetupStreamsTest` 覆盖 | 2026-12-31 |
| EV-014 | v1.1.9 公开发布 APK 实机安装与冒烟 | `physical_trial` | `6ff43f4` | p230（Phicomm N1，Android 7.1.2 / API 25，IP `192.168.10.11`），本地 release 构建 `app-firetv-release.apk`（12.9 MB，versionCode 93 / `1.1.9-firetv`，aapt2 36.0.0）与 GitHub Release 资产 `PhairPlay-v1.1.9-androidtv.apk`（12.9 MB）、`PhairPlay-v1.1.9-googletv.apk`（20.4 MB） | 覆盖安装成功，启动后 pid 1684；`7000`/`8899`/`8099` 监听、`8009` 关闭（Cast 默认关）；`tools/airplay_probe.py` 31/31、`tools/dlna_probe.py` 28/28；APK 内 `assets/THIRD_PARTY_NOTICES.md` 含 mazer666/PhairPlay 来源与 Apache-2.0 全文；`logcat` 无 FATAL | 2026-12-31 |
| EV-015 | 诊断端口默认关闭与令牌鉴权（OP-01 / T-10） | `physical_trial` | `3c14053` | p230（Phicomm N1，Android 7.1.2 / API 25，IP `192.168.10.11`），本地 release 构建 `app-firetv-release.apk`（12.9 MB，versionCode 93，aapt2 36.0.0） | 默认设置下 `8099` 不监听（`7000`/`8899` 正常）；设置页开启「诊断端口」并重启后 `8099` 监听：未带令牌 `GET /log` → `401`，错令牌 `401`，`?token=`、`X-Diag-Token`、`Authorization: Bearer` 均 `200`，未知路径无令牌 `401`／带令牌 `404`；`adb forward tcp:18099 tcp:8099` 回环取 `/log` → `200`，`tools/collect-device-logs.sh` 产出 414 KB `diagnostics-log.txt`；调试信息弹窗显示 `http://192.168.10.11:8099/?token=…`；强停重启后令牌不变（`?token=` `200`、无令牌 `401`）；界面关闭开关后 `8099` 立即关闭、旧令牌不可用；`tools/airplay_probe.py` 31/31、`tools/dlna_probe.py` 28/28；双 flavor 单测 425×2（新增 `DiagnosticsAuthTest` 14 项 + 默认关闭断言）；`logcat` 无 FATAL | 2026-12-31 |
| EV-016 | mDNS 服务名防冲突与随机 deviceid（#23 / T-11） | `physical_trial` | `29accfd` | p230（Phicomm N1，Android 7.1.2 / API 25，IP `192.168.10.11`），firetv debug APK | 双 flavor 单测 443×2（新增 `MdnsServiceNameTest` 11 项、`NetworkDeviceIdTest` 6 项、`MdnsServiceTest` 重试用例 2 项）；p230 `logcat`：`_airplay._tcp` 注册为 `客厅电视盒子 (AirPlay)`、`_raop._tcp` 注册为 `4A3A04A7FB80@客厅电视盒子 (AirPlay)`；`GET /info` 的 `deviceID`/`macAddress` 与 `/server-info` 的 `deviceid` 均为 `4a:3a:04:a7:fb:80`（首字节 `0x4a`：本地管理位=1、多播位=0），与 mDNS 一致；`phairplay_device_mac` 已持久化，强停重启后名称与 deviceid 不变；`tools/airplay_probe.py` 31/31、`tools/dlna_probe.py` 28/28；`logcat` 无 FATAL。Android 14 命名冲突本身仅单测/静态验证（无 Android 14 设备） | 2026-12-31 |
| EV-017 | DLNA 先服务后广播与丢网重播（T-15） | `physical_trial` | `e2c405f` | p230（Phicomm N1，Android 7.1.2 / API 25，IP `192.168.10.11`），firetv debug APK（T-15+T-13 合并） | 双 flavor 单测 460×2（含 `DlnaReadvertisePlanTest` 6 项、`DlnaAdvertiserTest` 7 项）；启动日志 `Manual SSDP started on 192.168.10.11:1900（启动）` 在描述服务绑定之后；`8899` 被 `com.shafa.marke` 占用时控制服务回退 `8900`，SSDP LOCATION 指向 `8900`，GET 设备描述 200（85~134 ms）；断网恢复：`ip link set eth0 down` 10 s（23:07:26 down / 23:07:36 up），应用调试日志 `[23:07:26] SSDP: 网络断开：停止 SSDP，等待恢复后重新宣告` → `[23:07:42] SSDP: SSDP 宣告（地址更新） on 192.168.10.11:1900 port=8900`，恢复后 M-SEARCH 响应 LOCATION 可 GET 200；`dlna_probe` 27/27、`airplay_probe` 31/31；`logcat` 无 FATAL | 换 IP 恢复（非断开）仅单测覆盖 | 2026-12-31 |
| EV-018 | 屏幕常亮/防屏保补全（T-13） | `physical_trial` | `1e0fc48` | p230（Phicomm N1，Android 7.1.2 / API 25，IP `192.168.10.11`），firetv debug APK（T-15+T-13 合并） | 双 flavor 单测 460×2（含 `ScreenAwakeControllerTest` 4 项）；首页：窗口 `fl=#83810500` 无 `FLAG_KEEP_SCREEN_ON`、无 MediaSession、`dumpsys power` Wake Locks size=0；照片（`PUT /photo`）：`fl=#83810580`（0x80 置位）、MediaSession `PhairPlay` `state=3`（PLAYING）、`SCREEN_BRIGHT_WAKE_LOCK 'WindowManager' ws=WorkSource{10052}`，`DELETE /photo` 后标志清除、会话消失、Wake Locks 0；DLNA 视频（`long.mp4`，经 `8900` 控制服务）：播放中同样三要素（`state=3`、`SCREEN_BRIGHT_WAKE_LOCK` + ExoPlayer wakelock），`screen_off_timeout=10 s` 下连续播放 35 s 后 `Display Power: state=ON`；Pause 后 `state=2`（PAUSED）且仍持常亮标志；Stop 后标志/会话/唤醒锁全部释放，`screen_off_timeout` 恢复 300000；`airplay_probe` 31/31、`dlna_probe` 27/27；`logcat` 无 FATAL | 该盒子首页在 10 s/30 s 超时下也不自动息屏（厂商行为），无法用「返回首页后自动熄屏」做对照；AirPlay 镜像/PIN 界面仅单测覆盖 | 2026-12-31 |
| EV-019 | 音频焦点仲裁与跨协议抢占（T-12） | `physical_trial` | `ab1eab1` | p230（Phicomm N1，Android 7.1.2 / API 25，IP `192.168.10.11`），firetv debug APK（Cast 临时开启验证后恢复关闭） | 双 flavor 单测 483×2（新增 `AudioFocusArbiterTest` 11 项、`AudioFocusCoordinatorTest` 12 项）；真机三类抢占全通过：① AirPlay URL 视频播放中发起 DLNA 播放 → `AudioFocus: DLNA 会话 DLNA-2 获焦，要求先到的 AIRPLAY 会话 AIRPLAY-1 停止` → `AirPlay session ended by receiver: audio focus preempted` → `AirPlay URL video stopped` → 控制连接被关闭（`Client disconnected`，单槽位释放）→ DLNA 起播，同会话重复 CONNECTED 被忽略；② DLNA 播放中发起 AirPlay `/play` → `AIRPLAY 会话 AIRPLAY-3 获焦，要求先到的 DLNA 会话 DLNA-2 停止`，DLNA `player state: IDLE`、`GetTransportInfo` = `STOPPED`；③ Cast 播放中发起 DLNA → `DLNA 会话 DLNA-5 获焦，要求先到的 CAST 会话 CAST-4 停止`、`Cast session ended by receiver: audio focus preempted`，Cast 发送端 `GET_STATUS` 转 `IDLE`；DLNA 播放中发起 Cast → `CAST 会话 CAST-6 获焦，要求先到的 DLNA 会话 DLNA-5 停止`，DLNA `STOPPED`；AirPlay / Cast 会话结束后 `abandonAudioFocus()` 均触发；`tools/dlna_probe.py` 28/28（经修好的 SSDP 发现自动取 8900）、`tools/airplay_probe.py` 31/31；`logcat` 无 FATAL | 系统音频焦点被其他应用抢占（`AUDIOFOCUS_LOSS`）路径仅单测覆盖，未在盒子上装第三方播放器实机触发；Miracast 不在 T-12 仲裁范围 | 2027-01-01 |
| EV-020 | 多接口 mDNS 补充应答（T-14） | `physical_trial` | `15d65bd` | p230（Phicomm N1，Android 7.1.2 / API 25）：eth0 `192.168.10.11` + 临时手动配置的 wlan0 `192.168.10.12`（关联 `K2P_F33D_5G`），firetv debug APK | 双 flavor 单测 491×2（新增 `AirPlayMdnsPacketTest` 8 项：9 条记录 / A 记录无 cache-flush / ttl=0 / 组播与 legacy unicast 查询匹配 / 忽略无关包 / 接口规划）；真机：`T-14 mDNS 接口选择: primary=192.168.10.11 candidates=[(wlan0, 192.168.10.12), (eth0, 192.168.10.11)] selected=[(wlan0, 192.168.10.12)]`、`T-14 mDNS 补充应答 on 192.168.10.12 (wlan0)`；NsdManager 仍注册为 `客厅电视盒子 (AirPlay)` / `4A3A04A7FB80@客厅电视盒子 (AirPlay)` 且 PC 侧浏览无 `(2)` 改名（此前主动宣告版本会让 mdnsd 自动改名为 `(2)`）；PC 向 `192.168.10.12:5353` 单播 legacy 查询 33.7 ms 内收到 9 条应答（id 回显 `0x4244`、qd=1，两服务 PTR/SRV/TXT、`_services._dns-sd._udp` PTR×2、`Android.local A 192.168.10.12`、TTL 120）；PC 组播查询仍由 eth0/mdnsd 应答（`192.168.10.11:5353`）；回归 `airplay_probe` 31/31、`dlna_probe` 27/27，`logcat` 无 FATAL | PC 发往 `224.0.0.251` 的组播查询在该测试网络（K2P 5G，PC 与盒子 wlan0 同一 Wi-Fi）未送达 wlan0（设备端原始组播监听在 wlan0 上只看到其他来源，未见 `192.168.10.10`），因此「无线发送端经组播在第二接口发现设备」未取得端到端实机证据，仅验证到 wlan0 单播查询→应答路径；真实 iOS/macOS 发送端与 Android 8+ 未验证；wlan0 为手动临时配置，验证后已恢复 `wpa_supplicant.conf` 并重启清理 | 2027-01-01 |

## 明确未验证（NOT RUN）

以下场景**没有** L2 证据，发布说明与 README 不得宣称已在这些场景验证通过：

| ID | 场景 | 状态 | 补证条件 |
|---|---|---|---|
| NV-001 | 真实 macOS / iOS AirPlay 发送端完整镜像、音频同步与 DACP 反向遥控 | `NOT RUN` | 在 p230 上配真实 Apple 发送端，记录帧率/延迟/音画差与日志 |
| NV-002 | Google TV flavor（`com.phairplay.googletv`）实机运行与官方 Cast Connect | `NOT RUN` | 需 Android 10+ 设备与已注册 Cast App ID |
| NV-003 | 30 分钟连续镜像稳定性与内存峰值（见 [TESTING.md](../TESTING.md) Scenario 6） | `NOT RUN` | 连续浸泡并记录 `dumpsys meminfo` 与 reconnect 次数 |
| NV-004 | Windows `Win + K` / Android 无线投屏 Miracast 长稳回归 | `NOT RUN` | 在支持 Wi-Fi Direct 的盒子上补 L2 记录 |
| NV-005 | 休眠唤醒 / IP 变化后的有界恢复（对应上游 XINT-006） | `NOT RUN` | 断网/切网/休眠唤醒回归脚本与观察记录 |
| NV-006 | 入库夹具 `tools/dlna_probe.py` / `tools/airplay_probe.py` 在真机上的复跑 | `closed` | 已于 2026-12-31 在 p230 复跑：27/27 与 31/31 全通过，见 EV-012 |
