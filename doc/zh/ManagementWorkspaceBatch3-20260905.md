# 统一管理工作区：剩余内页与真实功能接入

本批沿用已确认的 B，继续 `implementation_only` 源码交付。
没有替换本机应用、签名、读写钥匙串或部署公网服务；不把组件测试当作原生发布验收。

## 固定输入

- 设计：`nemessixpaste-management-b-20260905-d4`。
- 实现计划：`nemessixpaste-management-impl-20260905-i1`。
- 计划 SHA：`799e4e446ed3099f26e91804f6f7a28b15697506f89f1044cc4c5405930deefa`。
- 本批编辑前 `implementation-plan --check` 为 `valid=true`，日志保留在
  `.ui-os/management-extension/implementation-plan-i1-check-batch3.log`。
- 已查看批准设备/关于/导出参考图及实际交互原型，没有重选方向或修改冻结参考、策略、验证器。

## 本批补齐

### 路由与布局

1. 原独立 About 入口与设置中的“关于”汇合到同一个实际页面，不再进入旧独立布局。
2. CLI、MCP、OCR、来源应用、导入、导出、更新日志、许可、分享、服务器计划共 10 个子路由，
   统一页头与明确的命名父路由。即使外部直接打开，也可返回所属侧栏页面，不依赖旧返回栈。
3. 设备详情/附近设备详情采用工作区布局，保留真实连接状态、验证、刷新、备注编辑、
   独立发送/接收开关、兼容性提示和完整设备元数据。
4. 设备连接后由主路由统一决定进入已配对详情，避免“附近设备消失”与子页跳转互相抢路由。
   详情观察实时设备集合，设备实际移除后才返回列表，不把异步请求派发当成成功。
5. 设置偏好行、复选框、分隔、分组、子页动作采用工作区主题；原业务服务/参数不换成演示动作。
   保留原设置搜索焦点 ID，同时接入可映射的 D4 控件 ID。映射表不是全部 136 控件族已验收的证明。

### 功能与状态

- 删除设备有具名确认和默认取消焦点；取消不删除。30 秒未观察到结果时明确“未确认”，不自动重复提交。
  暂停/恢复同步在当前详情会话保留原发送/接收方向；原独立开关仍可使用。
- 附近设备连接等待有本地超时恢复，黑名单写入放在 IO 调度器，失败不会假报成功。
- 导入未选择文件时不可提交；文件选择取消不启动导入；选择器异常、进行中、结束/失败均有状态。
- 导出保留七种类型、仅标签、最大文件大小及真实目录选择；全部类型取消时不可提交，
  文件选择取消不导出。复选框由整行承载一个键盘/语义焦点，不再重复。
- 导入进度预留最后 1%，完成通知和收尾前不提前释放按钮。
  导入/导出结束可能是部分完成，UI 不使用“成功”覆盖真实服务通知。
- 来源应用加载失败可本地重试，已有排除配置不改变；列表继续使用真实排除服务。
- MCP 开关/端口继续调用原服务；命令可完整选择与复制。没有在验收中启动真实 MCP 服务。
- 更新日志资源读取和已读标记写入移出渲染线程，增加加载/重新加载状态。
- 关于页保留更新、教程、网站、反馈、邮件、原五次点击调试入口、私有源码和完整开源许可。
  `UPSTREAM_NOTICES.md` 与 `LICENSE.txt` 全量异步加载，保留 CrossPaste/AGPL 归属。
- 本次没有改写剪贴板原始 payload、HTML/RTF、空白字符或归档格式。

### 亮暗色复核发现并修正的问题

实际生产组件截图暴露：移除旧 Material ListItem 外壳后，部分文本槽在暗色下继承了黑色。
已在工作区提供正确 `LocalContentColor`，统一 primary/secondary 容器颜色，
不再残留默认紫色按钮。分组标题使用工作区次级文字样式。
测试新增暗色实际文本布局颜色断言；先前诊断图保留，没有覆盖成通过图。

## 最终验证

执行 `:app:desktopTest :app:ktlintCheck :app:desktopJar`，成功。

- 1968 项测试：0 failures / 0 errors / 19 skipped；215 个测试类。
- 新增 11 项测试覆盖命名父路由、更新/教程/许可/调试入口、完整法律资源、删除确认、
  设备状态与动作、真实导入/导出参数及取消、MCP 配置/服务边界、来源失败重试/真实排除持久化、
  更新日志异步加载，以及实际生产组件诊断。
- 最终日志：`.ui-os/management-extension/management-batch3-full-regression-r2.log`。
- 机器汇总与本批源码 SHA：`.ui-os/management-extension/management-batch3-final-results.json`。
- JAR：`app/build/libs/app-desktop-2.2.0.jar`。
- JAR SHA-256：`d1e5c08b191f516224b5900221884cd5a094266fe67111f3459f77a09c9a4270`。

36 张本批最终生产组件 PNG：
`.ui-os/management-extension/runtime-remaining-batch3-1788608501017/`。
包含关于、设备内容、导入、导出、更新日志、CLI、MCP、OCR、来源应用；亮/暗色 × 普通/2× 文本。
逐轮截图分目录，`manifest.txt` 保留各图 SHA。

这些是 macOS 上的 Compose 离屏渲染，不是整套原生窗口捕获：
使用真实生产组件、翻译、一次性配置文件、真实配置/排除服务；外部设备、文件选择器、数据库读取、
更新/下载/MCP 服务采用隔离替身。设备内容测试覆盖展示与回调，不等于两台设备实际移除/同步。
没有改变真实用户配置、剪贴板、快捷键钩子、配对状态或 PATH。

## 尚未完成的正式验收

本批已执行原版 UIOS `fidelity-check` 和 `release-check`，均明确不通过：

1. 系统 trust-root/capture broker 未配置：`/Library/Application Support/UI Quality OS`。
2. 旧 release evidence 仍绑定 `crosspaste-desktop` 与旧 revision/dirty state，不能用于本次源码。
3. 361 个计划 cell 没有已验证原生捕获；HTML 中仅有参考，observed/difference 为空。
   本地组件 PNG 不写入正式捕获记录，不通过改旧 evidence 的项目名/revision 来制造通过。

原始结果：`management-batch3-fidelity-check.json`、`management-batch3-release-check.json`，
位于 `.ui-os/management-extension/`。
HTML 比较报告已检查结构/错误；没有将其声称为完成了原生差异视觉验收。

因此仍待具备真实环境后完成：三端原生字体/几何、IME、辅助技术、完整 136 控件族与十条 fidelity lane、
首次启动/登录/二实例端到端、长时间闲置及焦点/快捷键回归、受批准的安装与发布。
本轮没有 Windows/Linux 原生构建或运行证据。公网自托管配对服务依旧只是计划，不是已实现功能。
