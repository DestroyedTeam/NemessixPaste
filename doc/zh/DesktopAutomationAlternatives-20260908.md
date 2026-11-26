# PD 桌面自动化替代方案调研

日期：2026-09-08。范围：当前 Mac 宿主机、PD 27、Windows 11 与 Debian 13
测试虚拟机。本文是本地自动化诊断与候选选型，不是产品发布验收通过凭证。
初轮只进行了原生 UI 对照操作和公开源码阅读。随后根据用户的「Mac 统一
控制多端」要求，补做了 CrossMacro 的临时跨端 MCP 试验，详见第 4 节。
**Windows 基础操作有运行证据，Debian 输入尚未通过，未接入正式验收工具链。**

## 1. 原生 Computer Use 对照结果

本轮使用 Codex 已有的原生 Computer Use，不是旧的第三方 cua-driver。
此前的本地签名、配置和进程审计见发布验收工作日志；没有证据表明旧驱动
缓存导致了本次故障。

| 对照对象 | 操作 | 当前可观察结果 |
| --- | --- | --- |
| macOS Calculator | 坐标点击模式按钮，再按 Escape | 菜单正常打开、关闭；原有计算内容未改变 |
| 用户指定的 Debian helper | 选择应用 | `timeoutReached` |
| PD 主应用中的 Debian 13 | 刷新截图后，两次点击 Activities | 指针位置变化，但概览未打开；第二次在窗口已激活后仍相同 |
| 用户指定的 Windows helper | 选择应用 | `noWindowsAvailable` |
| PD 主应用中的 Windows 11 | 经宿主菜单切换，刷新截图后点击 Start | `windowNotFoundAtPosition((616.0, 1998.0))`；Start 未打开 |

Debian 与 Windows 截图显示的本轮时间分别约为 15:04、15:06。没有移动虚拟机
至外接显示器。此前 PD 27 的只读来宾鼠标事件计数为零，而
`prlctl send-key-event` 的键盘正向对照有效；后者是 PD 虚拟键盘路径，不能
标记为 Computer Use 点击通过。

结论仅限于：**当前环境中的原生 Mac→PD 来宾输入路径无法可靠承担点击
验收**。普通 Mac 应用正向对照排除了“所有原生输入均失效”的说法；具体
内部根因仍未定位，也不能推导为所有 PD 环境都不支持自动化。

## 2. 初轮按系统筛选的候选与取舍

本节为初轮的分系统备选，不再作为首选统一方案；Mac 控制端统一接口的
候选与验证状态以第 4 节为准。

### Windows：优先试验 CursorTouch/Windows-MCP

- Windows 进程内通过 UI Automation 与本机鼠标/键盘接口执行操作，而非再
  点击 Mac 上的 PD 画面。支持 MCP、截图、坐标点击和键盘操作。
  [项目与配置说明](https://github.com/CursorTouch/Windows-MCP)
- 本轮固定源码 `08ddee78c26182b103d62c1c84c1fbec82a280b2`。
  源码包版本为 0.8.5，`pyproject.toml` 要求 Python >= 3.14，与 README 的
  3.13+ 不一致。不能据 README 直接选择 Python 版本，也尚未证明依赖在本机
  Windows ARM64 可安装。
  [实际依赖声明](https://github.com/CursorTouch/Windows-MCP/blob/08ddee78c26182b103d62c1c84c1fbec82a280b2/pyproject.toml)
- 默认开启遥测；试验配置必须设 `ANONYMIZED_TELEMETRY=false`。只开放所需
  截图、点击与按键工具，不开放 PowerShell、Registry 等无关功能。
  [遥测初始化](https://github.com/CursorTouch/Windows-MCP/blob/08ddee78c26182b103d62c1c84c1fbec82a280b2/src/windows_mcp/__main__.py#L260-L261)
- `type()` 对部分长文本使用剪贴板写入再 Ctrl+V。验收 NemessixPaste 时不能
  用它的 Type/Clipboard 功能代替产品粘贴，只用真实点击/按键触发产品，再
  检查目标应用结果。
  [输入实现](https://github.com/CursorTouch/Windows-MCP/blob/08ddee78c26182b103d62c1c84c1fbec82a280b2/src/windows_mcp/desktop/service.py#L683-L760)

### Debian：优先评估 agent-sh/computer-use-linux

- MCP/CLI 提供 AT-SPI、窗口管理、截图与输入，已有 v0.5.0 的 x86_64/aarch64
  Linux 预编译产物。架构产物存在不等于 Debian 13 / GNOME 48.7 实机通过。
  [项目](https://github.com/agent-sh/computer-use-linux) ·
  [版本产物](https://github.com/agent-sh/computer-use-linux/releases/tag/v0.5.0)
- 本轮固定源码 `c9ab855e5d35420faafadc41a7ab0474b26358a2`。
  **GNOME 扩展主要负责窗口定位/激活，不是完整键鼠注入后端**。
  Wayland 的输入需要 RemoteDesktop Portal 或兼容的 `ydotool/ydotoold`；
  直接 uinput 后端只提供绝对指针，键盘需另外满足条件。
  [后端与 readiness 说明](https://github.com/agent-sh/computer-use-linux/blob/c9ab855e5d35420faafadc41a7ab0474b26358a2/README.md)
- 若试验非 RemoteDesktop 输入，应在 QA 用户中评估受限的 `ydotoold/uinput`
  路径，不能声称无须额外配置。截图也可能单独要求 Portal 授权，输入不走
  RemoteDesktop 并不等于截图绝无授权或指示器。
- 先运行只读 readiness 检查，再决定具体安装项。不要直接运行会修改系统
  包、服务和桌面设置的一键安装脚本。保留 shell 工具关闭状态。

### Mac：Peekaboo 仅作备用

Peekaboo 提供 macOS 原生截图、UI 操作及可选 MCP，要求 macOS 15+。
本轮阅读 v4.3.2 源码/文档。Mac 本身已有可用的原生正向对照，因此暂不增加
一套宿主自动化。Peekaboo 同样从宿主控制 PD 窗口时，尚无证据能解决本次
来宾输入问题；后台事件已投递也不等于应用收到。
[项目](https://github.com/openclaw/Peekaboo) ·
[MCP 文档](https://github.com/openclaw/Peekaboo/blob/v4.3.2/docs/MCP.md)

### GNOME 专用项目：暂不直接采用

`sbuysse/gnome-desktop-mcp` 通过 GNOME Shell 的 Clutter 虚拟输入设备提供
键鼠控制，路线有参考价值，但目前标记为 Alpha。固定源码
`dd18c43415b3fe6c55a1ddb0558910f7a72bf0b1` 中，服务初始为 disabled，但 D-Bus
已经导出；`SetEnabledAsync` 可更改该状态，未在此入口校验调用方或首次
consent 状态。consent 对话框的 Cancel 也没有撤销该导出。
这属于只读源码发现，未进行运行态攻击验证；在授权边界完善之前，不直接
部署到日常桌面，也不把它并入 NemessixPaste 产品扩展。
[项目](https://github.com/sbuysse/gnome-desktop-mcp) ·
[D-Bus 状态控制](https://github.com/sbuysse/gnome-desktop-mcp/blob/dd18c43415b3fe6c55a1ddb0558910f7a72bf0b1/extension/desktop-automation%40gnomemcp.github.io/dbus.js#L169-L219) ·
[扩展初始化](https://github.com/sbuysse/gnome-desktop-mcp/blob/dd18c43415b3fe6c55a1ddb0558910f7a72bf0b1/extension/desktop-automation%40gnomemcp.github.io/extension.js#L10-L35)

## 3. 初轮试验建议与通用通过标准

1. 先 Windows-MCP，后 Debian 后端；在对应来宾的交互登录会话运行，而非
   宿主、Windows Session 0 或无图形会话的服务进程。
2. 安装前记录 VM 快照、系统架构、依赖、版本/校验和与恢复步骤。只使用 QA
   身份，首次试验不注册自动启动、不改日常 Mac 权限。
3. Mac 连接来宾 MCP 时使用受限本地连接/认证隧道，不暴露未经认证的公网
   桌面控制端口。工具集合限定为本轮验收所需操作。
4. 先在计算器/空白测试页验证点击、双击、右键、滚动、方向键、Escape 与
   修饰键释放。必须有实际 UI 状态变化，不能仅凭工具返回 success。
5. 再以合成内容测试 NemessixPaste：唤起、非首项选择、Enter 与双击首次
   粘贴、右键仅文本、关闭后焦点恢复。禁止使用 MCP 的直接字段赋值、
   剪贴板写入或产品内部 API 伪造粘贴成功。
6. 检查窗口缩放/DPI、锁屏后解锁、会话重登后的重新连接；不绕过锁屏或
   Windows 安全桌面。记录确切运行包、PID、桌面会话和实际结果。
7. 自动化组件是测试基础设施，不随产品发布。涉及产品权限与独立运行的
   验收，要停止测试助手后复核，防止额外授权掩盖产品缺陷。

截至初轮：上述分系统候选仅完成文档/部分源码筛选，安装、ARM64 依赖和
实际点击未验证。后续 CrossMacro 试验不能替这些项目取得运行验收通过。
原生点击失败不会被候选项目的功能声明抵消；正式发布门禁仍按原有缺口保留。

公开源码与元数据的本地快照位于
`build/verification/desktop-automation-research-20260908/`。运行截图与完整 MCP
记录仅存于忽略目录，不加入源码提交、PR 或 Release；不采集剪贴板载荷与
登录凭据。

## 4. Mac 统一控制 Windows / Linux：CrossMacro 临时试验

### 4.1 统一的是工作流与 MCP，不是省掉来宾端运行组件

候选为 [CrossMacro 1.4.0](https://github.com/alper-han/CrossMacro/releases/tag/v1.4.0)，
固定发布源码 `c13c93163478848655d86695385400876c9a5200`。项目提供 macOS、
Windows、Linux 的 ARM64/x64 产物，但三平台有包不等于三平台均通过验收。

其 [MCP](https://github.com/alper-han/CrossMacro/blob/c13c93163478848655d86695385400876c9a5200/docs/mcp.md)
目前是本机 stdio，并非自带网络桌面控制服务。本次从同一 Mac Python 客户端
以相同 JSON-RPC / MCP 工具接口连接两个来宾：

```text
Mac 测试客户端（同一接口，选择 target）
  ├─ Windows：PD 来宾命令通道 → 交互用户 PowerShell stdio 桥 → CrossMacro
  └─ Debian：现有 SSH 通道 → npqa 的 Wayland 会话环境 → CrossMacro
```

这避免依赖故障的「Mac 鼠标点击 PD 图像」路径，但桥接目前只是临时 PoC，
不是已经安装的 Codex 插件。Mac 本机 CrossMacro 后端没有运行测试；作为
控制端不要求再安装它的 Mac 应用。远程物理 Windows 主机的连接方式也未验证。

### 4.2 真实结果

| 项目 | Windows 11 ARM64 | Debian 13 ARM64 / GNOME 48.7 / Wayland |
| --- | --- | --- |
| 发布二进制与 SHA-256 | 下载并在宿主/来宾校验通过 | 下载并在宿主/来宾校验通过 |
| Mac 发起 MCP initialize / tools/list | 通过，返回同一版本与 61 项工具 schema | 通过，返回同一版本与 61 项工具 schema |
| 工具权限 | 关闭剪贴板读写、录制、文件读写、shell 等无关能力 | 使用 restricted 模式，未开启输入权限 |
| 获取来宾桌面截图 | 通过，GDI BitBlt；未复制到剪贴板 | 未做实际截图验收，doctor 的 Portal 选择不能算通过 |
| 坐标点击 + 键盘 | 同一 MCP 会话点击 Start 打开菜单，再 Escape 关闭，前后截图确认 | 未通过：npqa 无 `/dev/uinput` 写权限，诊断明确无可用输入后端 |
| NemessixPaste 端到端验收 | 未做 | 未做 |
| 锁屏/重登/DPI 多组合 | 未做；仅处理本次 200% 缩放 | 未做 |

Windows 首轮发现截图尺寸/坐标在 200% 缩放时不一致；仅对 CrossMacro 子进程
设置 `__COMPAT_LAYER=HIGHDPIAWARE` 后，截图恢复实际 `1800 × 2186`，指针
位置也与请求坐标一致。这是本机实测的局部兼容处理，不是对所有 DPI 的保证。
最后一次操作在同一 MCP 进程内完成，移动、点击、截图之间留有短暂停顿，
不把返回 `success` 当作 UI 已变化的证据。一次较早的右键试验未见菜单，不
计为通过；另一次将 Escape 误写为 `ESC` 的参数错误亦保留在原始记录中。

最后的 Windows 点击/按键证据为 `unified/windows-1788855258197947000-3-1.png`
（操作前）、`-6-1.png`（Start 打开）、`-8-1.png`（Escape 关闭）。

### 4.3 尚未解决的接入工作

1. Debian 需要明确选择、授权并验证输入后端。AppImage 不会凭空取得 Wayland
   输入权限；当前未更改 uinput ACL、输入设备组、系统服务或 RemoteDesktop
   授权，也未安装 CrossMacro GNOME 扩展。不得把只读诊断通过包装成点击通过。
2. Windows 当前 `prlctl exec --current-user powershell.exe` 桥会出现控制台并改变
   前台焦点。产品粘贴验收前必须改为稳定的会话内连接，不能每一步重新启动
   桥接。还需处理 stderr 排空、断线、超时及释放修饰键，PoC 不直接当生产桥。
3. 完成双击、右键、滚动、方向键、焦点恢复、锁屏/解锁、重登与多 DPI 测试，
   再按第 3 节的合成用例触发产品自身粘贴。禁止让测试助手写剪贴板伪造通过。
4. 之后才考虑封装统一 target 参数及 Codex MCP 配置。本轮未安装永久插件、
   未开放网络监听端口、未注册开机启动、未改日常 Mac 应用和权限。

试验结束已确认两端均无 CrossMacro 进程，并删除两端临时执行目录以及
Windows 本轮新建的 CrossMacro 配置；Debian 的隔离配置一并删除，uinput
仍不可写。发布包、源码快照和诊断证据仅留在 Mac 的本地忽略目录，清理
回执为 `unified/cleanup.json`。未关闭无法明确归属本轮的用户终端窗口。

### 4.4 其他「跨平台」候选为何没有直接替代

- [open-computer-use](https://github.com/opensymph/open-computer-use)：接口跨平台，
  但已读 Linux 桌面输入实现走 X11/xdotool，不匹配当前 GNOME Wayland 主测试目标。
- [Cua](https://github.com/trycua/cua)：提供跨平台路线，但其 Cua Drivers 属于
  用户此前删除的第三方驱动系列，不能与 OpenAI 原生 Computer Use 混为一谈，
  本轮没有重新安装。
- [RustdeskMCP](https://github.com/YaoxinCS/RustdeskMCP)：远程桌面 + MCP 路线
  符合统一控制思路，但已核对的发布产物仅 Windows x64，Mac 控制端与当前
  ARM64 来宾链路未证实，不能宣称开箱即用。

结论：**存在真正统一 API 的候选，而且 Mac→Windows 的基础操作已跑通；
CrossMacro 值得继续小范围验证，但当前还不能称为 Mac/Win/Linux 全部可靠
可用的正式替代工具。** 原先的分系统项目保留为底层能力缺口的备选，而不是
要求用户维护三套日常验收流程。
