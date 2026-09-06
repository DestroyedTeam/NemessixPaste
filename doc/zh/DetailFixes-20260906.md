# 剪贴板细节修复与本机验证（2026-09-06）

范围：沿用已确认的管理工作区及贴边历史设计，修复首次粘贴、OCR 下载/加载、
本机 CLI 打包和关于页图标；没有另起一套 UI，也没有改写剪贴板原始内容或格式。

## 安装与源码身份

- 产品修复提交：`d11b472fbe3177096c2f6f8c0d3aa7c69b4f7a90`。
- 私有仓库：`DestroyedTeam/NemessixPaste`；分支：`codex/ui-bottom-rich-shelf`。
- 实际安装：`/Applications/NemessixPaste.app`，Bundle ID `com.destroyedteam.nemessixpaste`。
- 版本仍为 `2.2.0`，不能仅靠版本号区分本轮构建。
- 安装包 CDHash：`45a1d804e4dd9b7e9742e51728d3dca926e63f92`。
- 安装 bundle SHA-256：`3a1f1f283098ca6e82417f23c8d49f211582b4fff8cbfc14b13899a2cbc40569`。
- app JAR SHA-256：`ca8c89be55332897817d9a88beae22bf0ec6a951d7567d72bcf06f60ba6725d7`；
  与本次打包产物中的对应 JAR 一致。

复用事务式本机安装器及 ad-hoc 签名；没有使用 `test2` 或创建签名钥匙串。
安装后观察到无障碍权限暂为 Missing，用户重新授权后实际状态为
`OS permission: Granted · Shortcut hook: Active`，没有绕过系统授权。

## 1. 非第一项 Link 双击首次粘贴

用户场景为 ChatGPT 输入框、双击历史卡片。旧日志只反映历史项更新，
无法证明内容已投递到目标输入框，不能据此把失败归因于 Link 内容解析。

代码中定位到焦点恢复时序风险：macOS 应用激活/AX 焦点设置是异步的，
立即读回可能在目标应用处理之前就取消粘贴。现将最终判断留给已有的延迟检查，
仍要求目标 PID、原窗口、原输入控件精确匹配，并保留 generation 隔离和单次投递约束。
没有用自动重复 `Cmd+V` 掩盖问题。

新增日志记录请求代次、目标应用、投递状态与耗时，不记录剪贴板正文。
本机 16:03 的四次请求均向 `com.openai.codex` 返回 `events_posted`，耗时
300–351 ms；这仅说明按键已投递，不等于输入框内容验证。

随后针对“ChatGPT 中双击非第一项 Link 是否首次成功”的明确提问，用户确认：
**“已正常，第一次就能粘贴”**。本轮该任务得到用户实测确认；不扩大为所有应用、
所有富文本格式或长期闲置场景的全面验收。

## 2. OCR 下载和加载

修复前本机日志显示请求超时却被归入用户取消，导致进度条消失、没有失败反馈。
本轮修复包括：

- 下载专用超时与明确的失败/重试状态；正常元数据请求仍使用较短超时。
- 使用 Tesseract 官方同一模型文件的直接地址，未替换成另一套精简模型。
- 区分主动取消与内部请求超时，旧下载回调不能覆盖新一轮重试。
- 检查流异常和最终原子移动结果；失败不破坏已存在的模型。
- 模型加载在 IO dispatcher 进行，新 recognizer 初始化成功后才替换现有实例、
  更新持久化语言；初始化失败仍可重试。

安装版实际下载并加载了简体中文、繁体中文和 English。
原生界面三项均在 `Language module loaded` 下，配置读回为 `chi_sim+chi_tra+eng`。
实际文件大小分别为 44,366,093 / 59,025,073 / 23,466,654 bytes。
此次验证覆盖下载和模型加载，不是 OCR 准确率测评。

技术依据：[Ktor timeout 配置](https://ktor.io/docs/client-timeout.html)。

## 3. 命令行工具

问题不是 zsh/bash 不存在，而是本机 Compose 打包流程没有把现有 CLI 产物放入应用。
现在 app 打包依赖对应宿主平台的 CLI 构建并暂存到资源目录；macOS jpackage
会丢失资源可执行位，因此在签名前恢复该二进制的执行权限。
安装器在停止旧应用之前，检查 CLI 可执行并实际运行 `version`。

本机实际验证：

- 内置 `Contents/app/resources/bin/nemessixpaste-cli` 为 arm64、0755，能够运行。
- `/usr/local/bin/nemessixpaste` 指向安装版 CLI。
- zsh 和 bash 登录 shell 均能解析该命令，`nemessixpaste version` 返回 2.2.0。
- `nemessixpaste --json status` 成功连接运行中的应用。
- 原生设置页为 `Command line tool installed`，两种 shell 均为 `Available`。

技术依据：[Compose native distributions](https://kotlinlang.org/docs/multiplatform/compose-native-distribution.html)。

## 4. 关于页图标

按用户“专用 Logo 就用 NemessixPaste 的图标”的要求，关于页复用当前安装应用的图标，
不再使用原先仅改了资源文件名的蓝色剪贴板图形。
macOS 包显式使用同一 ICNS，原生截图确认关于页一致。

当前应用图标本身仍是 Compose/Kotlin 默认彩色 K，并非另行设计的 NemessixPaste 专属图形；
此事实和资源来源已写入 branding README。本轮没有声称完成全平台品牌图形重制。
上游版权、许可证说明保持不变。

## 回归与数据保护

- 桌面测试：1981 tests，0 failures，0 errors，19 skipped。
- CLI 原生测试：217 tests，0 failures，0 errors，0 skipped。
- 新增下载/流完整性/OCR 初始化回归测试 11 项全部通过。
- `ktlintCheck`、`git diff --check` 及安装器隔离验证全部通过。
- 安装前完整应用数据备份并使用 SQLite online backup；原有 137 个历史 ID
  安装后全部保留，缺失 0，数据库 `integrity_check=ok`。
- 旧应用压缩回滚包与数据备份分离保留，没有创建第二个活动的 `.app` 副本。

## 证据与状态边界

本机证据目录为 `.ui-os/management-extension/local-fixes-20260906/`，不提交用户数据或截图。
包含测试/安装日志、构建摘要、数据一致性读回、CLI 实跑结果、OCR 模型摘要、用户原话，
以及绑定实际 PID/窗口/CDHash/bundle SHA 的原生 ScreenCaptureKit PNG 与 AX。

UIOS 新本机安装记录：`4a6249449fdc484ca9f4a8fefdcf4172`，不复用上次构建的安装记录。
源码/测试独立复核与局部原生界面复核均限于本轮范围；用户任务反馈另行记录，
没有把测试、成功页或安装记录当作全局 UI 保真通过。

正式 `release-check` / `report` 保持实现授权为 true、阶段 `implementation_only`。
旧全局 evidence 的项目标识/版本过期、正式原生信任与完整目标矩阵尚未满足，
`release_eligible=false`，没有篡改冻结基线、信任根或旧证据以获取通过。
这是已安装并完成上述本机任务验证的开发版本，不是跨平台正式发布验收。
