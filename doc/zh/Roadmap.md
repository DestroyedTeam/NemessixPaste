# 项目路线图

以下是 **NemessixPaste** 当前的项目路线图，按"已发布支持"与"后续规划"组织：

```mermaid
graph LR
    B["当前已支持<br/>0.0.1 预览系列"] --> U["后续规划"]

    B -.- B1["三端桌面体验对齐<br/>macOS · Windows · Linux"]
    B -.- B2["原生命令行工具与<br/>Headless 守护进程"]
    B -.- B3["独立 Chrome 扩展"]
    B -.- B4["离线 OCR、MCP 服务与<br/>SPAKE2 v3 端到端加密"]

    U -.- U1["插件系统"]
    U -.- U2["更多 Linux 打包与<br/>Wayland 适配"]
    U -.- U3["可选自托管中继与<br/>移动端客户端"]

    classDef current fill:#f9d5e5,stroke:#333,stroke-width:2px
    classDef upcoming fill:#eeac99,stroke:#333,stroke-width:2px
    class B current
    class U upcoming
```

## 当前已支持

- **三端桌面体验对齐**：macOS（`.tar.gz`）、Windows 11（`.msi` / `.zip`、DWM 圆角、高对比度与 200%/250% 缩放）以及 Linux Debian/Ubuntu（`.deb` / `.tar.gz`、GNOME/XDG Portal 深浅色实时同步、X11 `INCR` 超过 4 MiB 无损 PNG），全程逐字节保真。
- **原生命令行工具与 Headless 守护进程**：在终端与脚本中通过 `nemessixpaste` / `nemessixpaste-cli` 完成复制、粘贴、搜索、交互式选取、`$EDITOR` 编辑、`watch` 实时监听、配对及 Linux 服务器常驻运行。详见[命令行指南](CLI.md)。
- **独立 Chrome 扩展**：浏览器与已配对的 NemessixPaste 设备间同步剪贴板内容，并在同机桌面端运行时自动让位。
- **本地离线 OCR**：全程离线从图片中提取文字，不产生任何网络请求。
- **MCP 服务**：通过 Model Context Protocol 将粘贴板历史安全暴露给 AI 助手使用。
- **无服务器 SPAKE2 v3 局域网端到端加密同步**：独立 mDNS 服务发现（`_nemessixpasteService._tcp.local.`）、基于固定版本恒定时间 OpenSSL 的 6 位动态配对码验证以及认证加密 WebSocket 同步。

## 后续规划

- **插件系统**：让社区可以为 NemessixPaste 扩展自定义粘贴类型与第三方集成能力。
- **更多 Linux 打包与 Wayland 适配**：在 Debian/Ubuntu `.deb` 之外扩展 RPM / Flatpak 等发行版格式，并持续打磨更多 Wayland 合成器支持。
- **可选自托管中继与移动端客户端**：在不依赖中心化云服务的前提下提供可选的跨网同步与移动端体验。

**注意**：本路线图代表当前开发计划，可能会随社区反馈与优先级调整。欢迎查看[贡献指南](Contributing.md)参与共建。
