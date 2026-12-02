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
