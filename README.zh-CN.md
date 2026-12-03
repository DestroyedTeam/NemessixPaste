<div align="center">
   <h1>NemessixPaste：跨设备的通用粘贴板</h1>
   <p>
      <b>以逐字节无损保真在 macOS、Windows 与 Linux 之间自由复制粘贴</b>
      <br />
      <br />
      <a href="https://github.com/DestroyedTeam/NemessixPaste/blob/main/README.md">English</a>
       ·
      <a href="https://github.com/DestroyedTeam/NemessixPaste/releases">下载发布版</a>
       ·
      <a href="CHANGELOG.md">更新日志</a>
       ·
      <a href="UPSTREAM_NOTICES.md">协议与来源声明</a>
      <br />
   </p>

   [![Main CI](https://github.com/DestroyedTeam/NemessixPaste/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/DestroyedTeam/NemessixPaste/actions/workflows/ci.yml)
   [![Native Previews](https://github.com/DestroyedTeam/NemessixPaste/actions/workflows/build-preview.yml/badge.svg?branch=main)](https://github.com/DestroyedTeam/NemessixPaste/actions/workflows/build-preview.yml)
   [![GitHub Release](https://img.shields.io/github/v/release/DestroyedTeam/NemessixPaste?include_prereleases&label=Release&color=2cbe4e)](https://github.com/DestroyedTeam/NemessixPaste/releases)
   [![Compose Multiplatform](https://img.shields.io/badge/UI-Compose%20Multiplatform-3a7af2?logo=jetpackcompose&logoColor=white)](https://github.com/JetBrains/compose-multiplatform)
   [![SQLite](https://img.shields.io/badge/Database-SQLite-39477F?logo=sqlite&logoColor=white)](https://www.sqlite.org/)
   ![Kotlin](https://img.shields.io/badge/Lang-Kotlin-0095D5.svg?logo=kotlin&logoColor=white)
   ![OS](https://img.shields.io/badge/OS-macOS%20%7C%20Windows%20%7C%20Linux-2cbe4e)
   [![AGPL-3.0](https://img.shields.io/badge/License-AGPL%20v3-2cbe4e.svg)](https://github.com/DestroyedTeam/NemessixPaste/blob/main/LICENSE)

</div>

**NemessixPaste** 是由 **DestroyedTeam** 独立维护、基于 **GNU AGPL-3.0** 协议公开发布的开源局域网通用剪贴板管理器与同步工具。它面向 macOS、Windows 与 Linux 提供一致的桌面体验，拥有完全独立的发现协议、端到端加密同步、本地存储、原生命令行工具与 Chrome 扩展。

## ✨ 核心特性

- **🎯 逐字节剪贴板保真**：严格保留原始内容字节，不裁剪首尾空白或换行；完整支持纯文本、链接、颜色、HTML、RTF、图片、文件及嵌套文件夹，并提供全载荷去重与一键粘贴为纯文本。
- **🖼️ 三端无损 PNG 往返**：macOS、Windows 与 Linux 均直接捕获并回写原始 PNG 字节与 Alpha 透明通道；Linux 端支持有界 ICCCM X11 `INCR` 传输，无损处理超过 `4 MiB` 的全屏 1080p/4K 截图。
- **🖥️ macOS / Windows / Linux 桌面体验对齐**：
  - **macOS**：原生菜单栏托盘、键盘优先底部唤起面板、稳定焦点归还、可靠双击与多选粘贴。
  - **Windows**：Windows 11 DWM 原生圆角窗口、实时 200%/250% 高分屏缩放与 Windows 高对比度主题、原生无损 `"PNG"` 剪贴板读写与独立 `.msi` 安装程序。
  - **Linux**：符合规范的 Debian/Ubuntu `.deb` 安装包、GNOME/XDG Portal 深浅色实时跟随、`WM_CLASS` 窗口归组、Wayland GlobalShortcuts / 键盘 Portal 与可选 GNOME Companion、RFC 3986 多文件/多图 URI 回放。
- **🔒 无服务器局域网端到端加密同步（SPAKE2 v3）**：纯本地、无云端架构；通过 mDNS（`_nemessixpasteService._tcp.local.`）发现设备，基于固定版本恒定时间 OpenSSL 的 SPAKE2（RFC 9382）6 位动态配对码验证身份，并通过认证加密 WebSocket 实时同步。
- **🧠 有界内存与智能清理**：内置 G1GC 内存上限控制（`-Xmx512m`）、可配置非文件条目与文件备份体积上限及自动历史清理。
- **🔍 本地离线 OCR**：全程离线从图片中提取文字，截图不会离开你的设备。
- **🤖 内置 MCP 服务**：通过 Model Context Protocol 将剪贴板历史安全暴露给 AI 助手使用。
- **🌍 独立 Chrome 扩展**：位于 `web/` 的独立浏览器扩展，使用独立存储并在同机桌面端运行时自动让位。
- **⌨️ 原生命令行工具与 Headless 守护进程**：支持管道复制、粘贴、搜索、全屏模糊挑选、`$EDITOR` 原地编辑、`watch` 实时流式监听、终端配对及 Linux 服务器无界面常驻。详见[命令行指南](doc/zh/CLI.md)。

## 📦 下载与安装

多平台预构建发布包均发布于 [**GitHub Releases**](https://github.com/DestroyedTeam/NemessixPaste/releases)：

| 平台 | 安装包 | 安装与首次运行说明 |
| :--- | :--- | :--- |
| **macOS**（Apple Silicon `arm64`） | `NemessixPaste-*-macos-arm64.tar.gz` | 解压并将 `NemessixPaste.app` 拖入 `/Applications`。构建采用免费 ad-hoc 签名（未做 Apple 付费公证）；校验 SHA-256 后，可执行 `xattr -cr /Applications/NemessixPaste.app` 解除隔离标记。 |
| **Windows**（`x64`） | `NemessixPaste-*-windows-x64.msi` / `.zip` | 运行独立 `.msi` 安装包（按当前用户安装，自动创建开始菜单与桌面快捷方式），或解压便携 `.zip` 至可写目录并运行 `NemessixPaste.exe`。未签名安装包首次运行可能触发 SmartScreen，核对 SHA-256 后点击 **更多信息 → 仍要运行**。 |
| **Linux**（Debian / Ubuntu `x64`） | `NemessixPaste-*-linux-x64.deb` / `.tar.gz` | 使用 `sudo apt install ./NemessixPaste-*-linux-x64.deb` 安装（自动配置 `/usr/bin/nemessixpaste` 命令与桌面入口），或解压便携 `.tar.gz` 运行。 |

### 校验下载包（SHA-256 与构建溯源）

每次发布都会附带单文件 `.sha256`、汇总 `SHA256SUMS-<tag>.txt`、构建清单及零密钥 GitHub Artifact 构建溯源证明（SLSA）。完整规范见[开源签名与供应链校验政策](doc/en/OpenSourceSigningPolicy.md)：

```bash
# macOS / Linux
shasum -a 256 -c SHA256SUMS-<tag>.txt

# Windows (PowerShell)
Get-FileHash .\NemessixPaste-<tag>-windows-x64.msi -Algorithm SHA256

# GitHub SLSA 构建溯源校验（可选，需要 GitHub CLI）
gh attestation verify NemessixPaste-<tag>-<target>.<ext> --repo DestroyedTeam/NemessixPaste
```

## 🏗 开发起步

1. 克隆仓库：

   ```bash
   git clone https://github.com/DestroyedTeam/NemessixPaste.git
   ```

2. 编译并启动应用：

   ```bash
   cd NemessixPaste
   ./gradlew app:run
   ```

首次启动会自动下载 [JetBrains Runtime (JBR)](https://github.com/JetBrains/JetBrainsRuntime) 与 Gradle 依赖。

如果遇到网络连接重置（`java.net.SocketException: Connection reset`），可以在 [`gradle.properties`](./gradle.properties) 中配置代理：

```properties
systemProp.https.proxyHost=localhost
systemProp.https.proxyPort=8080
systemProp.https.proxyUser=userid
systemProp.https.proxyPassword=password
systemProp.http.nonProxyHosts=*.nonproxyrepos.com|localhost
```

### 🌍 本地构建 Chrome 扩展

Chrome 扩展位于 [`web/`](./web) 目录，通过 Gradle 构建（需要 Node.js >= 18）：

1. 构建未打包扩展：

   ```bash
   ./gradlew :web:build
   ```

   构建产物输出到 `web/dist/`。

2. 加载到 Chrome：

   - 打开 `chrome://extensions/`
   - 开启右上角 **开发者模式**
   - 点击 **加载已解压的扩展程序**，选择 `web/dist/`

日常调试可在 `web/` 目录下执行 `npm run dev` 进行快速迭代；修改 `core/` 共享 Kotlin/JS 源码后，需重新运行 `./gradlew :core:jsBrowserProductionLibraryDistribution`。

## 🗺️ 路线图

**已发布支持（`v0.1.0`）：**
- [x] **三端桌面体验对齐** — macOS、Windows 11（`.msi`/`.zip`）与 Linux Debian/Ubuntu（`.deb`/`.tar.gz`）的逐字节保真与无损 PNG 往返
- [x] **原生命令行工具与 Headless 守护进程** — `nemessixpaste` / `nemessixpaste-cli` 终端工作流与 Linux 服务器常驻模式
- [x] **独立 Chrome 扩展** — 浏览器剪贴板同步与同机桌面端自动协同
- [x] **本地离线 OCR、MCP 服务与 SPAKE2 v3 局域网端到端加密同步**

**桌面端近期重点（`v0.2` – `v0.3`）：**
- [ ] **共享 Rust 核心（`crates/nemessix-core`）与桌面端瘦身** — 承载离线分词、富文本解包与复合剪贴板规划，并以系统原生 OCR（Apple Vision / WinRT）替代冗余打包
- [ ] **精细子元素拆解与「另存为」** — 支持从堆叠文件/图片、macOS `flat-rtfd`、RTF `\pict`、HTML 与复合条目中单独查看、复制和另存为任意子项
- [ ] **智能拆词（Big Bang）** — 离线实体保护 + 中英词性分词选块与智能排版重拼
- [ ] **图文复合条目、拼接收集篮与 `P1–P6` 目标感知智能粘贴** — 跨聊天软件、复杂网页编辑器与桌面文档的无损混排与三端同步

**远期规划（暂未开工）：**
- [ ] **原生系统扩展形态移动端（iOS & Android）** — 基于共享 Rust Core（UniFFI）打造零切屏体验（iOS 键盘/分享/控制中心扩展；Android 剪贴板切换输入法/快捷磁贴/悬浮边条）
- [ ] **插件系统、更多 Linux 打包（RPM/Flatpak）与可选自托管中继**

更多详情请查看[完整路线图](doc/zh/Roadmap.md)与 [vNext 架构演进规划](doc/en/ArchitectureVNext.md)。

## 🙋 常见问题

请先阅读[常见问题](doc/zh/FQA.md)与 [Linux 桌面集成说明](doc/en/LinuxDesktopIntegration.md)。如遇其他问题，欢迎提交 [GitHub Issue](https://github.com/DestroyedTeam/NemessixPaste/issues/new/choose)。

## 🤝 支持与参与贡献

- **🌟 Star 本仓库**：帮助更多人发现 NemessixPaste。
- **🪲 报告问题**：在[问题追踪器](https://github.com/DestroyedTeam/NemessixPaste/issues/new/choose)反馈缺陷或建议。
- **📖 协助翻译**：完善 [`app/src/desktopMain/resources/i18n`](https://github.com/DestroyedTeam/NemessixPaste/tree/main/app/src/desktopMain/resources/i18n) 中的多语言词条。
- **📝 贡献代码与文档**：阅读[贡献指南](doc/zh/Contributing.md)了解提交流程。

## ⚖️ 开源协议与致谢

NemessixPaste 是基于 **GNU Affero General Public License v3.0（AGPL-3.0）** 发布的自由开源软件，完整协议正文见 [`LICENSE`](LICENSE)。

NemessixPaste 衍生自 [**CrossPaste**](https://github.com/CrossPaste/crosspaste-desktop)（**Copyright © 2024 Compile Future** 及上游各位贡献者）。我们衷心感谢上游项目的奠基性工作，并在 [`UPSTREAM_NOTICES.md`](UPSTREAM_NOTICES.md) 与 [`doc/UPSTREAM_CHANGELOG.md`](doc/UPSTREAM_CHANGELOG.md) 中完整保留了上游版权声明与历史记录。NemessixPaste 由 DestroyedTeam 独立开发与维护，与上游 CrossPaste 项目无隶属或背书关系。
