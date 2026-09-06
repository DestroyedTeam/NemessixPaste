# 统一管理工作区：第二批实现

本批继续用户确认的 B，不等待 UI OS 报告问题的维护修复，也不重新设计方向。
交付仍是 `implementation_only` 源码阶段；不替换本机应用，不签名，不发布安装包。

## 固定设计与变更范围

- D4：`nemessixpaste-management-b-20260905-d4`。
- i1 实现计划 SHA：`799e4e446ed3099f26e91804f6f7a28b15697506f89f1044cc4c5405930deefa`。
- 本批编辑前 `implementation-plan --check` 返回 `valid=true`，保留完整原文
  `.ui-os/management-extension/implementation-plan-i1-check-batch2.log`。
- 不修改冻结的批准、设计、对照图、契约、容差、验证器或 capability obligations。
- 合并旧分类页头与重复的 Extension 入口；通用设置改用批准的两个独立偏好行，
  集成在同一页保留四个工具入口和真实代理配置，不增加第二套导航。
- 保留搜索 registry 的旧 focus ID 和 lazy item 0；新视觉语义 ID 对齐 D4 control ID。
- 首次安装的定向入口补齐为批准原型中的“通用”；普通重新打开、权限恢复和后台登录规则不变。

## 实际实现

1. 设置分类使用同一页头、分组、边距和亮暗色容器；删除无条件“已自动保存”的总提示。
2. 通用语言菜单读取与配置保存移出渲染线程。开机启动依旧写入原配置服务，
   不新增启动观察器；菜单不再因管理内容被隐藏而遗留弹层。
3. 集成页提供 CLI、MCP、OCR、来源应用和代理控件。旧 Extension 深链也进入此页；
   CLI/MCP/OCR/来源应用的实际内容保留，并拥有明确的“返回集成”动作。
   返回依赖命名父路由，而不是假设外部入口一定有旧 back stack。
4. 修复原代理面板“不使用代理”会同时隐藏保存按钮、因而不能持久关闭代理的问题。
   HTTP/SOCKS、服务器地址、端口、显式保存仍在；保存后核对配置服务的实际回滚感知状态。
5. 键盘焦点在导航、搜索、偏好行和按钮上可见；修正 2× 字号下搜索框/侧栏继承过大行高，
   导致布局超出批准尺寸的问题。未通过固定高度裁掉文本来压缩布局。

## 验证边界与证据

最终执行 `:app:desktopTest :app:ktlintCheck :app:desktopJar` 成功：
1957 项测试，0 failures/errors，19 skipped，214 个测试类。
JAR SHA-256：`39bc999d14a6c0a42497a70ac116ee67f2fa78cea7e567ad847e568b7a732086`。
最终日志：`.ui-os/management-extension/management-batch2-full-regression-r2.log`；
机器汇总：`.ui-os/management-extension/management-batch2-final-results.json`。

本批最后一轮 14 张实际生产组件诊断图：

- `runtime-settings-batch2-1788604908893`：通用设置 12 张，亮/暗、普通/2×、窄内容区、三端样式。
- `runtime-integrations-batch2-1788604908766`：真实集成/代理页面亮暗色 2 张。

源码侧保留既有一次性代理保存；失败回滚测试和真实临时配置文件的重新加载均通过。
没有把旧配对集成测试的通过算作本批新执行的网络联调。

本机验证日志与诊断图位于 `.ui-os/management-extension/management-batch2-*` 和
`runtime-settings-batch2-*` / `runtime-integrations-batch2-*`。

- 使用实际生产 `SettingsCategoryDetail`、`ManagementGeneralPane`、集成/代理组件、真实翻译资源、
  `DesktopConfigManager` 和 `OneFilePersist`，但配置文件只写一次性临时目录。
- Koin 完全隔离；不初始化剪贴板、快捷键钩子、配对、开机启动观察器、网络或真实用户配置。
- 测试通过 Compose 离屏语义与键盘事件验证搜索结果焦点转移、空格切换、语言选择、
  配置落盘、代理关闭与失败回滚，以及无旧 back stack 的命名父路由返回。
- 亮暗色、紧凑/2× 文本及三个桌面外观 profile 生成真实 PNG 和源文件哈希。
  所有渲染实际发生在本机 macOS；Windows/Linux profile 不冒充对应操作系统运行证据。
- 文本检测使用实际行边界、ellipsis、最大行数和高度。Compose 1.12 的段落预留宽度
  可大于实际绘制文本宽度；初次 `hasVisualOverflow` 误报保留在原日志中，
  没有改动 UIOS 的任何验收断言。空文本无字形，另以实际输入文字覆盖搜索输入框。

上述只是生产组件/服务边界的诊断与回归，不是完整原生窗口、IME、AT 或正式 UIOS 捕获。
诊断每轮另建目录，不把前一轮截图替换成新的通过图。

## 仍待完成

- 设备详情、导入导出、关于/许可及其他子页/弹层的完整重绘和逐 cell 比对；
  本批对子页的统一页头不等于所有内部控件已经完成重绘。
- 所有 361 个 cell / 136 个控件族的完整实际行为与十条 fidelity lane 验收。
- 原生三端字体、辅助技术、IME、首次安装/登录/二实例端到端和长期闲置性能。
- 系统级 UIOS trust-root/capture broker 仍未配置；正式 machine parity、独立原生验证和 release
  仍阻断。维护任务只记录了报告显示问题，不视为这些能力已经修复。
- 公网自托管配对服务依旧未实现，未部署或打开任何端口。
