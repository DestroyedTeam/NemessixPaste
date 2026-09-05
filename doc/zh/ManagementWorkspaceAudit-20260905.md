# NemessixPaste 管理工作区：入口分裂复盘与完整修复范围

状态：已复现、已完成源码入口盘点；生产界面修复尚未实施。不得作为完成或发布证明。
基线：df97ef01f43d9537f36a9030cb54a82a1faa8af0。

## 用户问题与已证实根因

用户从剪贴板齿轮进入新版设置，但无法从新版设置进入设备与配对；
安装后首次启动却出现旧版 Devices 主界面。不是仅缺几页样式，而是
**入口路由、窗口外壳、页内导航、设计覆盖、验收路径同时分裂**。

2026-09-05 通过 CUA 实际观察：Devices 旧窗口为 600×700；点击 Settings 后
变为 1100×760 新工作区；旧的 Devices/Pairing Code 侧栏被替换为设置分类。
这不是 macOS 无障碍权限造成的界面切换。无障碍权限是另一个独立问题。

源码证据：
- `DesktopScreenProvider.screen`: `startDestination = DevicesGraph`。
- `NemessixPasteWindows.handleFirstLaunch`: 只 showMainWindow，没有指向新版工作区。
- 同文件权限恢复路径：也只 showMainWindow，没有选中权限恢复分类。
- `DesktopShortKeysAction.showMainWindow`: 只显示当前主窗口，不解析默认目的地。
- `SideSearchInputView`: 齿轮明确 navigateAndClearStack(Settings)。
- `DesktopRoute.isSettingsWorkspaceRoute`: 仅 Settings 根路由启用新版。
- `NemessixPasteMainWindowContent`: 用 if/else 实例化两套完全不同的外壳。
- `MainWindow`: 按上述 Boolean 切换尺寸、resizable、titlebar、窗口居中。
- `SettingsContentView`: 维护内部 selectedCategoryId；没有 Devices/Pairing 分类。
- `SettingsWorkspacePanes`: Integrations 的子入口仍导航到旧根路由，可能再次退回旧外壳。
- `NemessixPasteWindowsTest`: 首次启动只验证 show → complete，没有断言目的地或外壳。
- `NemessixPaste.kt` 单实例分支：GUI 无法获得锁时直接 exit(0)；`MacAppWindowManager.startWindowService` 为空。重复打开时的原生恢复处理需专项验证，不能假定已经覆盖。

## 必须合并 / 删除的结构（不是删除功能）

1. 合并旧 MainMenu 与新版 SettingsSidebar：主窗口只拥有一个导航系统。
2. 合并 Settings 内部 category 与根路由的页面身份；禁止两份当前页面真相。
3. 删除基于 Settings 与否切换窗口大小、重新居中和可调整大小的分支。
4. 合并 About/Update 与旧 About/ChangeLog 的重复入口，保留合法版权与更新说明。
5. 合并 Extension 与新版 Integrations 的重复首页，保留 CLI/MCP/OCR/源控制子页面。
6. Import/Export 留在数据管理上下文；不能为了看起来统一而删掉备份能力。
7. 设备空状态不再用产品下载营销卡代替配对/手动添加的工作入口。

## 入口合同

所有入口进入同一 NemessixPaste 管理工作区；统一的是外壳与可达性，
并非强行让所有入口都落到同一个设置分类。

| 入口 | 预期目的地 / 行为 |
|---|---|
| 新安装首次启动 | 新版工作区的通用/剪贴板初始化；权限恢复在相关分类明确呈现 |
| 正常启动 / 已运行时再次打开 | 恢复最近有效管理页；不能回到旧外壳；不得意外开启配对 |
| 登录自动启动 --minimize | 保持后台；有必要恢复条件时进入新版对应恢复页 |
| 主窗口快捷键 | 显示同一工作区，保留有效页面状态 |
| 剪贴板设置齿轮 | 进入设置分类；同一侧栏能够到达设备和配对 |
| 托盘与原生菜单 Devices | 同一工作区的设备页 |
| 原生菜单 Pairing Code | 同一工作区配对页，保持明确的接受窗口生命周期 |
| 托盘/原生菜单 Settings、快捷键、About | 指向新版相应分类，而不是建立另一套路由 |
| 扩展/导入导出/更新/权限等程序内跳转 | 进入同一外壳内的对应子页或局部恢复状态 |
| 无效设备详情、断开连接后返回 | 回设备列表；侧栏选中和尺寸不跳变 |

## 完整页面覆盖表

- 设备：列表、无设备、附近发现、手动添加、当前设备、设备详情、离线、连接失败、移除。
- 配对：未开始、生成中、二维码/配对码、等待确认、过期、拒绝/失败、锁定、成功、离开取消。
- 设置：通用、外观、剪贴板、键盘/无障碍、同步与网络、隐私与存储。
- 集成：CLI、MCP、OCR、源控制；子页返回有明确父级。
- 数据管理：导入、导出、选择文件取消、进度、成功与失败；无静默覆盖。
- 关于：NemessixPaste 信息、必要的上游/依赖许可、变更说明、更新状态、分享项目入口。

沿用已经选定的 B：固定侧栏、分组内容、系统字体、亮暗主题；不再探索无关风格。
先补上述完整流的设计扩展与对应审核，不把某一页孤立的截图当成全流程覆盖。

## 根路由到统一父级的迁移清单

当前桌面 NavHost 注册的 20 个目的地全部必须覆盖，不允许仅扩大 Boolean 白名单。

| 当前路由 | 统一父级 / 页面 |
|---|---|
| Devices / DeviceDetail / NearbyDeviceDetail | 设备 / 设备详情 / 附近设备详情 |
| PairingCode | 配对 |
| Settings / PasteboardSettings | 剪贴板设置 |
| AppearanceSettings | 外观 |
| NetworkSettings | 同步与网络 |
| StorageSettings / Import / Export | 隐私与存储 / 导入 / 导出 |
| ShortcutKeys | 键盘与无障碍 |
| Extension / CliTool / MCP / OCR / SourceControl | 集成及相应子页 |
| About / ChangeLog / Share | 关于及相应子页 |

## 自托管公网同步（后续范围，不伪装成已实现）

用户计划在自己的服务器部署配对/同步服务，供个人多设备跨网络使用。
本轮保留 Devices、Pairing 和 Sync/Network 的独立任务入口与扩展点。
现有 `enableClipboardRelay` 是向其他已连接 peer 提交 relay-sync 任务，
不能把这个已有开关等同于用户需要的自托管公网服务。
后续分别设计：设备身份/授权、配对信令、可达性与中继、端到端内容加密、
服务器地址与认证、连接诊断、离线队列、重试去重、附件限制与保留策略。
配对成功与内容链路可用必须是两个真实状态，不能用一个绿色“已连接”混淆。
没有实现之前，不展示可点击却无效的“公网已启用”开关，不承诺任意网络均可连接。
这次不部署服务器、不打开公网监听、不上传剪贴板内容、不生成真实共享配对码。

## 必须补的验收

- 自动化：入口 → 目的地 → 外壳的一致性，不再只测窗口 show/hide 回调。
- 自动化：所有注册路由有新版父级，设备/配对从设置可达，详情能正确返回。
- 自动化：首次启动、权限缺失、重复打开、最小化启动、无效路由和恢复逻辑。
- 运行态：逐一走首次启动、齿轮、托盘、菜单、主窗口快捷键；检查不会切外壳/跳尺寸。
- 运行态：设备与配对使用独立测试配置/模拟数据，不删除用户历史或开启真实配对验收。
- 视觉：亮/暗、缩小窗口、长中文标题、键盘导航、焦点返回、减少动态效果。
- 公网验收另立任务：两端不同网络、断线重连、中继故障、密文存储和字节级格式保真。

## 复盘

上次把设置分类的重构范围当成整个管理界面，又用局部测试代替完整启动/导航验收。
改进不只是“下次注意”：提交必须附入口矩阵和页面可达性检查，所有管理路由只有一个
外壳拥有者。未覆盖的页面和未验证的平台/状态必须明确列出，不能默认已完成。
