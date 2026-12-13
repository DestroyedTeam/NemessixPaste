# [0.3.4] - 2026-12-13

## NemessixPaste 0.3.4 更新内容

自 `v0.3.3` 以来合入正式版 `0.3.4` 的变更汇总：

- **问题修复（syncv4）：** reuse originSeq/eventId per pasteDataId on fanout/retry and dedup catch-up (#54)
- **问题修复（windows）：** do not swallow WM_KEYUP in WH_KEYBOARD_LL to prevent stuck VK_SPACE (V034-LIVE-01) (#53)
- **问题修复（windows）：** close v0.3.3 4-endpoint Windows audit findings (P0/P1/P2) (#51)
- **问题修复（mac,ui,i18n）：** fix bubble focus bounce, CLI hot-reload, 10-locale parity, and macOS UX (#48)
- **问题修复（linux）：** bundle ARM64 nemessix-core and harden GNOME Wayland window clamp & shortcuts (#49)
- **问题修复（syncv4）：** v0.3.4 SyncGroup v4 reliability (catch-up, relay, WS pull, revoke/rejoin, rename) (#50)

# [0.3.3] - 2026-12-13

## NemessixPaste 0.3.3 更新内容

自 `v0.3.2` 以来合入正式版 `0.3.3` 的变更汇总：

- **问题修复（macos,bubble）：** fix paste suppression bitmask, stuck modifier defense, and Bubble 0-selection paste (#46)

# [0.3.2] - 2026-12-10

## NemessixPaste 0.3.2 更新内容

自 `v0.3.1` 以来合入正式版 `0.3.2` 的变更汇总：

- **问题修复（mac）：** hide dock icon when main window closes (#43)
- **维护与构建：** retry transient macOS release runner failures (#42)

# [0.3.1] - 2026-12-09

## NemessixPaste 0.3.1 更新内容

自 `v0.3.0` 以来合入正式版 `0.3.1` 的变更汇总：

- **新功能：** Nexus Droid clipboard interop v1 (#40)
- **维护与构建：** remove obsolete Chrome extension (#38)

# [0.3.0] - 2026-12-09

## NemessixPaste 0.3.0 更新内容

自 `v0.2.3` 以来合入正式版 `0.3.0` 的变更汇总：

- **新功能（syncv4）：** M1B SyncGroup v4 encrypted sync, 3-in-1 Sync & Devices UX, and minimal Add Device pairing (#37)
- **新功能（sync-core）：** M1A pure-Rust SyncGroup v4 crypto/DAG/routing core and multi-arch Rust CI packaging (#35)

# [0.2.3] - 2026-12-08

## NemessixPaste 0.2.3 更新内容

自 `v0.2.2` 以来合入正式版 `0.2.3` 的变更汇总：

- **问题修复（ui）：** keep auto-bubble stationary at bottom-center without jitter (#33)

# [0.2.2] - 2026-12-04

## NemessixPaste 0.2.2 更新内容

自 `v0.2.1` 以来合入正式版 `0.2.2` 的变更汇总：

- **优化与重构（core）：** offload streaming RTF/HTML/hash/media preprocessing and fused inspector analysis to nemessix-core (#31)

# [0.2.1] - 2026-12-04

## NemessixPaste 0.2.1 更新内容

自 `v0.2.0` 以来合入正式版 `0.2.1` 的变更汇总：

- **新功能（macos）：** add macOS 27.3+ System & App Protection Override and Input Monitoring guided permission flow (#27)
- **问题修复（sync,inspector）：** eliminate cross-OS clipboard echo loop and move long-text inspector to shared background cache (#30)
- **维护与构建（release）：** add automated rolling Release PR workflow for stable releases (#28)

# [0.2.0] - 2026-12-03

## vNext：共享 Rust 内核、智能拆词、拆解提取与图文混排复合粘贴

NemessixPaste `0.2.0` 引入跨端共享的 Rust 原生内核（`nemessix-core`），全面重构了大爆炸拆词、细粒度子项拆解提取、图文混排复合剪贴板以及底部悬浮气泡交互体验：

- **共享 Rust 内核与全形态智能拆词（Big Bang）。** 基于 C FFI（macOS / Windows / Linux 全平台原生内置）实现中英日韩混合分词、17 类结构化实体自动识别（验证码/OTP、单号、链接、邮箱、金额、IP、路径、代码标识符等）、4 种重拼模式与连续选词体验。
- **细粒度拆解提取与原生 OCR。** 自动解析多文件堆叠、多图堆叠、RTFD / RTF 内嵌图片与 HTML 资源（严格拦截 Windows UNC/SMB 网络路径注入），支持按类别筛选、单项拷贝、批量另存为以及 macOS Apple Vision / Windows WinRT 原生离线 OCR。
- **图文混排复合合并与多端定向投递。** 新增合并模式（Collector Mode）与复合条目（文本+图片+链接+文件）合并粘贴，内置按前台应用路由的 P1–P6 投递策略（含微信/QQ 富文本协议、浏览器/文档多格式及长图合成）。
- **底部悬浮检查器气泡（Anchor Option A）与多屏混 DPI 跟随。** 全新圆润现代浮窗紧贴选中卡片上方并随横向滚动丝滑追踪（含超屏第 7 张卡自动最小位移滚动与多屏不同缩放比精准锚定），10 语种头部零裁切。

# [0.1.0] - 2026-12-03

## 首个公开开源正式版（macOS / Windows / Linux 三端对齐）

NemessixPaste `0.1.0` 是遵循 GNU AGPL-3.0 协议的首个公开开源正式版，完成了全链路协议/存储/构建源彻底独立以及 macOS、Windows 11 与 Linux（Debian/Ubuntu）三端体验全面对齐：

- **全链路彻底独立。** 使用独立的 mDNS 服务发现（`_nemessixpasteService._tcp.local.`）、HTTP 同步请求头（`nemessixpaste-*`）、WebSocket / SPAKE2 v3 / PeerAuth 加密域、独立 Chrome 扩展身份与 IndexedDB 命名空间，以及基于官方源码自托管构建的 OpenSSL `3.6.3`（`DestroyedTeam/openssl-builds`）。
- **本地历史无损迁移。** 桌面端 SQLite 数据库切换至 `nemessixpaste.db`，首次启动自动将原 `0.0.1-preview.*` 的 `crosspaste.db`（含 `-wal` / `-shm`）无损迁移并完整保留历史记录，不干涉同机其他剪贴板软件。
- **三端桌面深度对齐与无损 PNG 往返。** macOS、Windows 11（DWM 原生圆角、200%/250% 高分屏与高对比度、原生 `"PNG"` 读写、独立 `.msi`）与 Debian/Ubuntu Linux（X11 `INCR` 突破 4 MB 全屏截图、GNOME/XDG 动态深浅色、`WM_CLASS`、RFC 3986 多文件/多图回放、FTS5 检索转义、规范 `.deb`）均完成实机验收。
- **升级提示。** 从 `0.0.1-preview.*` 升级后，因协议域已彻底独立，已配对的多台设备需使用 6 位 PIN 重新配对一次。

# [0.0.1] - 2026-09-06

## preview.3 — Windows 与 Linux（Debian）双端验收收口

Windows 端与 Linux（Debian/Ubuntu）端现已全面对齐 macOS 可靠性基线，并在真实桌面环境下完成了三端跨系统（`Linux ↔ macOS`、`Linux ↔ Windows 11`）端到端加密同步全量实测：

- **图片无损往返。** Windows 与 Linux 均直接捕获并回写原始 PNG 字节（Linux 支持突破 OpenJDK 4 MB 限制的 X11 `INCR` 全屏 1080p 超大截图），透明通道与逐字节载荷完整保留；Windows 拖放文件不再多出幽灵 PNG 快照。
- **Linux 桌面与 GNOME 体验对齐。** 修复 `WM_CLASS` 窗口归组、实时 GNOME/XDG Portal 深浅色切换、行内编辑器位置防遮挡、`application/rtf` 双向兼容、文件与多图堆叠的 RFC 3986 `text/uri-list` / `gnome-copied-files` 回放、`umask 0002` 单实例唤起以及 SQLite FTS5 特殊字符检索转义。
- **实时 DPI 与主题正确性。** 200% 与 250% 缩放、浅色/深色、Windows 高对比度下，悬浮面板、卡片与对话框文案均完整显示，没有标签被裁切。
- **原生窗口外框。** 唤起面板、主窗口与编辑器使用 Windows 11 DWM 圆角与不透明主题表面，任何缩放下都不会出现黑角或白角伪影。
- **可靠投递与跨系统 E2EE 同步。** 实机验证 Linux / macOS / Windows 11 间的 SPAKE2 v3 配对与双向 E2EE 同步（纯文本、URL、`CF_HTML`/`text/html`、RTF、约 8 MiB 1080p PNG、堆叠图片/文件、嵌套文件夹及断网重启自动重连），并修复 Windows 路径反斜杠摘要前缀泄露。
- **诚实的打包与校验。** 提供 Windows `.msi`/`.zip`、macOS ARM64 `.tar.gz`、Debian/Ubuntu `.deb`/`.tar.gz` 以及汇总 SHA-256 校验清单，遵循 `doc/en/OpenSourceSigningPolicy.md` 零成本开源校验规范。

## NemessixPaste 首个预览版

NemessixPaste 从 0.0.1 开始独立版本序列。设备和配对页面接入应用语言设置，包括连接状态、配对说明、倒计时和无障碍标签。应用、CLI 和安装包共享同一版本标识。

## 分叉前的上游历史

NemessixPaste 由 DestroyedTeam 独立维护，基于遵循 GNU AGPL-3.0 协议的 CrossPaste（Copyright © 2024 Compile Future）衍生而来。分叉前的上游历史版本记录与完整版权声明见仓库中的 `doc/UPSTREAM_CHANGELOG.md` 与 `UPSTREAM_NOTICES.md`。
