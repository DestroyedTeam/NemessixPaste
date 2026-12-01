# CrossMacro MCP — 本机三端安装记录

安装日期：2026-09-08。用途：从 Mac 上的 Codex 验收 macOS、PD Windows 11 和 Debian 13 的普通交互桌面。

## 已注册的入口

全局配置：`/Users/vincentadamnemessis/.codex/config.toml`。

| MCP 名称 | 执行链路 |
|---|---|
| `crossmacro_mac` | 本机 `/Applications/CrossMacro.app/Contents/MacOS/CrossMacro.UI mcp` |
| `crossmacro_windows` | `prlctl exec` → 原生 `CrossMacroMCPBridge.exe` → 当前已登录用户的隐藏桌面 worker → CrossMacro |
| `crossmacro_debian` | 已有的 SSH 密钥连接 `npqa@10.211.55.4` → `systemd-run --user` → `sg crossmacro` → CrossMacro |

永久启动器位于 `/Users/vincentadamnemessis/.local/share/crossmacro-mcp`，不依赖测试 worktree 是否保留。每个入口只向 Codex 暴露 9 个桌面操作/读取工具。
用户重启 Codex 后，本会话已实际发现并调用三端入口，共 27 个工具；不再停留于安装或待重启状态。

## 实测范围

- Mac：真实 MCP 截图；点击计算器模式按钮打开菜单；Esc 关闭；没有改动计算结果。
- Windows：真实 MCP 区域截图；点击开始按钮；Esc 关闭；4 次连续独立连接的 initialize、61 项工具发现和状态查询成功。
- Debian GNOME/Wayland：真实 MCP 截图；点击 Activities 打开概览；Esc 关闭；重连后再次通过，不依赖 Remote Desktop 授权。
- Windows 启动重试包装器：4 个独立单元测试通过，包括“中断后不重放点击”和“未知错误不重试”。

这些是自动化工具的连通性与基础操作验收，不等于 NemessixPaste 的完整发布验收。

## 使用约束

1. 先截图/查询当前窗口，再确定坐标；坐标不能沿用上一次显示器布局。Mac 操作时不要与人的鼠标操作并行。不同 MCP 会话对同一桌面的输入必须串行。
2. 不自动启动、解锁或登录虚拟机。Windows 桌面 worker 使用 Limited 用户令牌，不操作 UAC 安全桌面或登录屏。
3. Windows worker 保留 `HIGHDPIAWARE`，当前坐标是 1792×2186 的物理像素。截图原点、窗口坐标和点击坐标必须一致，不能使用 PD 外壳窗口坐标。
4. CrossMacro 1.4.0 内联 PNG 上限是 8 MiB。本机 Windows 高 DPI 加高细节壁纸的全屏截图曾返回泛化的 `Screenshot PNG encoding failed`；原始错误未展开内部细节，大小上限是结合源码与分区成功结果作出的判断。600×500、1792×150、1200×1490 区域截图已实测成功。大画面按窗口/区域分块读取；完整发布取证须记录各块原点并覆盖所需区域，不能把局部图当全屏证据。没有更改用户壁纸、分辨率或截图数据来伪造通过。
5. MCP 直接剪贴板读写、宏文件读写、录制、任意 Shell、设置修改、Profile/Task/TextExpansion 修改均已关闭。验收剪贴板时须通过产品和真实目标输入框，不能调用其他通道代替产品写入剪贴板。
6. 默认使用 `command.execute` 的 `move`、`click`、`tap` 等基础命令；`run`/文件型宏需要额外能力，当前故意未开放。

## Windows 安装与恢复

- 应用：`C:\Program Files\CrossMacro\1.4.0\CrossMacro.exe`。
- 桥接：`C:\Program Files\CrossMacro MCP\CrossMacroMCPBridge.exe`；源文件 `WindowsBridge.cs`、`ClientMain.cs` 同目录可查。
- 任务：`CrossMacro Codex MCP`，无触发器、按需运行、Interactive、RunLevel Limited。任务通过隐藏 VBS/PowerShell 启动桌面 worker；MCP 数据不经过 PowerShell 的控制台输入处理。
- 本地命名管道拒绝远程 SMB 客户端，ACL 仅允许该用户和 SYSTEM。Windows 没有为该工具留下网络监听端口。
- PD 偶发 `PrlJob_*: Invalid argument`：启动器最多重试 3 次，**只重试首次 initialize，握手后不重连、不重放任何操作**。启动之外的错误直接返回。
- 实验性 Windows SSH Server 已卸载，其防火墙规则、临时公钥和主机侧专用私钥已移除；不是正式执行链路。

## Debian 的本地兼容补丁

- 官方 `.deb` 安装 `crossmacro.service`、uinput 规则和 `crossmacro` 组。`npqa` 只新增到 `crossmacro` 组，没有加入原始 `input`/`uinput` 组。
- 桌面启动器：`/home/npqa/.local/share/crossmacro-mcp/launch.py`。通过用户服务管理器继承实际桌面环境；`sg crossmacro` 避免旧登录会话组列表未刷新。
- GNOME 48.7 的上游 `CaptureArea` Promise 返回方式导致 D-Bus 类型错误。本地改为 `CaptureAreaAsync(params, invocation)` 并显式返回 `(sib)`。
- 修改仅涉及测试工具扩展 `crossmacro@zynix.net`，没有改动 NemessixPaste 扩展。
- 备份：`/var/lib/crossmacro-mcp/extension.js.upstream-1.4.0`；补丁清单：`/var/lib/crossmacro-mcp/gnome-compatibility.json`。
- `extension.js` 被设置为 root:root、0644，防止 CrossMacro 每次初始化时覆盖回有问题的内置脚本。升级 CrossMacro 时必须重新评估/更新此补丁，不能只覆盖软件包。
- 原始 SHA256：`eccb2405cecc64cb5169b9a6ff27d1e13eae8d0d2479f84177a91bfa9720549b`。
- 修补 SHA256：`a44be48e3902cebef9fab2994a5e3aa0e071053c0a64e44130ceb36bf8429aff`。
- `doctor` 仍有 ARM64 Unix socket 类型检查误报：Python 的 socket 类型检测、真实 daemon 握手和输入均通过。没有篡改诊断输出；后续故障仍需结合实际服务状态判断，不能一概忽略。

## 版本与证据

上游：[CrossMacro v1.4.0](https://github.com/alper-han/CrossMacro/releases/tag/v1.4.0)，固定提交 `c13c93163478848655d86695385400876c9a5200`。

| 文件 | SHA256 |
|---|---|
| Mac ARM64 DMG | `655fab55dc5454c513f8f2352965d26195af64696cbc5b7ed928158cb88f7100` |
| Windows ARM64 EXE | `07f6b049657911a88aed81f60a008e55d68ac47b0375a78bf3f6e5119d0f4697` |
| Debian ARM64 DEB | `83674930ce3148222bad10dfa70e30919d8bfd3551bae8538c11453841e6884f` |
| Windows 本地桥接 EXE | `056216a4dafbcf492ad13a27ca5a6d4031b0f029066f485174fb59e3a828fa5c` |
| WindowsBridge.cs | `27475897edbd9b4e48068ceebb205f2dbf4f5c78cd7d65bb1b208ee9733bd7d5` |

Mac 官方包未公证，包级 `codesign --verify` 存在资源签名问题；本次实际 CLI/MCP 可执行且权限检查通过。未更改代码签名、TCC 数据库、钥匙串，也未重装旧 cua-driver。

本地证据根目录：`/Users/vincentadamnemessis/PycharmProjects/NemessixPaste-platform-input/build/verification/crossmacro-install-20260908`。
包含实际 MCP JSON、原始 PNG 和版本/source 记录，未上传 GitHub。

重要收据：
- Mac：`evidence/mac-1788860706569433000.json`。
- Debian：`evidence/debian-1788860843534916000.json`。
- Windows 点击/Esc：`evidence/windows-1788862421984193000.json`；最终连续两次独立会话：`windows-1788862867854806000.json`、`windows-1788862877911041000.json`（两次菜单打开图与关闭图分别一致）。
- Windows 4 次重连：`evidence/windows-1788862605221487000.json`、`windows-1788862607772821000.json`、`windows-1788862610640231000.json`、`windows-1788862612412065000.json`。

## 回退

1. 从 Codex 删除 `crossmacro_mac`、`crossmacro_windows`、`crossmacro_debian` 三个 MCP 项，再退出相关 MCP 连接。不要用整份旧配置覆盖其他任务后来修改的设置。
2. Mac 删除本次安装的 CrossMacro.app 与本目录；按需保留日志/配置。完整旧 Codex 配置备份在本目录 `backup-20260908`，仅本机私有。
3. Windows 停止/删除 `CrossMacro Codex MCP` 任务；仅终止命令行明确指向本桥接的 worker，再删除本次安装的 CrossMacro 和 CrossMacro MCP 文件夹。
4. Debian 禁用 `crossmacro@zynix.net`、卸载 `crossmacro` 包；移除 npqa 新增的 crossmacro 组成员关系与本次本地启动器/扩展补丁。不要移除 NemessixPaste 的 GNOME 扩展或其他既有组。
5. 安装前 VM 快照：Windows `dae2eac0-e12e-41a3-bd14-3021d721c782`；Debian `af8da6ab-93a0-4492-9771-d9e80d117d26`。整机快照回退会覆盖后续 VM 变更，应另行确认。

## 重启后产品验收进展

2026-09-08 晚间：已使用本会话实际 MCP 工具完成 Debian 的方向键、Enter、双击非首项 Link、右键仅文本粘贴、Esc 后继续在原输入框打字、托盘菜单和文件粘贴检查。Windows 已实际双击桌面 Edge 图标启动浏览器，并用鼠标关闭浏览器推荐设置提示，没有接受默认浏览器/搜索引擎变更。

功能结果及未通过项单独记录在 [发布验收工作日志](../en/ReleaseAcceptance-20260908.md)。新证据在 `build/verification/mcp-acceptance-20260908/`，截图保持原始字节并仅本机保存。工具可用不代表 UIOS 正式发布门禁已通过。
补充：图片验收实际发现并修复了“多种图片格式共用文件，去重时误删”的产品问题；Debian 更新本地修复后，Enter／双击均得到完整图片且像素哈希一致。Windows 候选的完整测试为 2345 项、0 失败、43 跳过，但其用户会话尚未切到该候选；不把构建通过当作三端发布验收完成。
