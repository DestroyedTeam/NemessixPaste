# 项目路线图

以下是 **NemessixPaste** 当前的项目路线图，按“已发布支持（`v0.1.0`）”、“桌面端近期重点（`v0.2–v0.3`）”与“远期规划（暂未开工）”组织。完整架构设计与跨应用调研见 [vNext 架构与多平台演进规划](../en/ArchitectureVNext.md)。

```mermaid
graph LR
    B["已发布<br/>v0.1.0"] --> N["桌面端近期<br/>v0.2 - v0.3"] --> F["远期规划<br/>v0.4+ / v1.0"]

    B -.- B1["三端桌面体验对齐<br/>macOS · Windows · Linux"]
    B -.- B2["原生命令行工具与<br/>Headless 守护进程"]
    B -.- B3["独立 Chrome 扩展"]
    B -.- B4["离线 OCR、MCP 服务与<br/>SPAKE2 v3 端到端加密"]

    N -.- N1["共享 Rust 核心底座<br/>与桌面端减重"]
    N -.- N2["子元素拆解与另存为<br/>RTFD / RTF / HTML / 堆叠文件"]
    N -.- N3["智能拆词（Big Bang）<br/>实体保护 + 词性分词选块"]
    N -.- N4["图文复合条目、收集篮<br/>与 P1-P6 目标感知智能粘贴"]

    F -.- F1["原生 iOS / Android 移动端<br/>系统级扩展体验（远期暂缓）"]
    F -.- F2["可选自托管中继与<br/>插件系统"]
    F -.- F3["纯 Rust SPAKE2 与<br/>原生桌面 UI 渐进升级"]

    classDef current fill:#f9d5e5,stroke:#333,stroke-width:2px
    classDef next fill:#fde4b8,stroke:#333,stroke-width:2px
    classDef future fill:#d8e8ff,stroke:#333,stroke-width:2px
    class B current
    class N next
    class F future
```

## 当前已支持（`v0.1.0`）

- **三端桌面体验对齐**：macOS（`.tar.gz`）、Windows 11（`.msi` / `.zip`、DWM 圆角、高对比度与 200%/250% 缩放）以及 Linux Debian/Ubuntu（`.deb` / `.tar.gz`、GNOME/XDG Portal 深浅色实时同步、X11 `INCR` 超过 4 MiB 无损 PNG），全程逐字节保真。
- **原生命令行工具与 Headless 守护进程**：在终端与脚本中通过 `nemessixpaste` / `nemessixpaste-cli` 完成复制、粘贴、搜索、交互式选取、`$EDITOR` 编辑、`watch` 实时监听、配对及 Linux 服务器常驻运行。详见[命令行指南](CLI.md)。
- **独立 Chrome 扩展**：浏览器与已配对的 NemessixPaste 设备间同步剪贴板内容，并在同机桌面端运行时自动让位。
- **本地离线 OCR**：全程离线从图片中提取文字，不产生任何网络请求。
- **MCP 服务**：通过 Model Context Protocol 将粘贴板历史安全暴露给 AI 助手使用。
- **无服务器局域网端到端加密同步（SPAKE2 v3）**：独立 mDNS 服务发现（`_nemessixpasteService._tcp.local.`）、基于自建 OpenSSL 3.6.3 的 6 位动态配对码验证以及认证加密 WebSocket 同步。

## 桌面端近期重点（`v0.2` – `v0.3`）

- **共享 Rust 核心（`crates/nemessix-core`）与桌面端瘦身**：引入轻量无 GC 的共享 Rust 核心承载离线分词、富文本/二进制解包与复合剪贴板规划；以原生系统 OCR（macOS Apple Vision / Windows WinRT）与 Rust 分词替代臃肿的跨平台 `tesseract-platform` 与 `icu4j`。
- **精细子元素拆解与「另存为」**：支持展开堆叠文件/图片、macOS `com.apple.flat-rtfd`、标准 RTF `\pict`、HTML（`data:` / `<svg>` / 安全 `file://` / 显式远程下载）以及复合条目内部任意子项，按需单独复制、另存为或批量导出到文件夹。
- **智能拆词（Big Bang）**：离线两阶段管线（URL/路径/验证码/单号/代码标识符确定性保护 + 中英词性分词），支持词性胶囊过滤、横扫滑选、跳选、词/字切换与智能排版重拼，并打通图片 OCR 一键拆词。
- **统一图文复合条目、拼接收集篮与 `P1–P6` 目标感知智能粘贴**：支持源端单次图文混排捕获固化、历史多选合并为单条复合条目、快捷键拼接收集篮，以及 `flat-rtfd ↔ RTF \pict ↔ HTML data:image` 三端无损互转；按前台应用自动路由至 6 套无冲突投放策略，全面覆盖微信、QQ/NTQQ、飞书、企微、钉钉、Discord、Telegram、Slack、主流浏览器与复杂网页编辑器（ProseMirror/Lexical/Slate/Draft.js/Quill/CKEditor/TinyMCE/B站/公众号）及 Word/WPS/Apple Notes/Typora/Obsidian/VS Code。

## 远期规划（暂未开工）

- **无痛系统集成移动端（iOS & Android）**：当前暂不启动移动端开发，作为远期重点保留在共享 Rust Core（UniFFI）架构规划中——彻底告别“必须切去独立 App 才能粘贴”的体验，以原生系统扩展为主入口（iOS `<20 MB` 剪贴板键盘扩展、分享扩展、控制中心小组件与 Action Button 快捷指令；Android 剪贴板切换输入法直插图文、快捷磁贴、选词菜单与可选悬浮边条）。详见 [vNext 架构规划](../en/ArchitectureVNext.md#5-future-roadmap-mobile-clients-deferred--not-active-yet)。
- **更多 Linux 打包与 Wayland 适配**：在 Debian/Ubuntu `.deb` 之外扩展 RPM / Flatpak 等发行版格式，并持续打磨更多 Wayland 合成器支持。
- **插件系统与可选自托管中继**：支持社区扩展自定义粘贴类型，在不依赖中心化云服务的前提下提供可选的跨网同步中继。

**注意**：本路线图代表当前开发计划，可能会随社区反馈与优先级调整。欢迎查看[贡献指南](Contributing.md)参与共建。
