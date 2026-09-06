# macOS 本机开发安装与原生验证（2026-09-05）

本次用户明确要求补齐缺少的验证工具，并实际安装本机应用。
这是可回滚的本机开发安装，不是三端正式发布通过。

## 实际安装

- 安装位置：`/Applications/NemessixPaste.app`。
- Bundle ID：`com.destroyedteam.nemessixpaste`。
- 产品修复提交：`f98fdc7ea4ea191d0e5db2ff81605ff8e2bb289a`。
- 私有仓库：`DestroyedTeam/NemessixPaste`，分支 `codex/ui-bottom-rich-shelf`。
- 安装包：2.2.0；不能仅凭版本号区分本次源码，须检查以下构建摘要。
- 最终安装 CDHash：`bd03652813aee709ab6584f2dd973fb5435a71bd`。
- 最终安装的 app JAR SHA-256：
  `4461a3b015bc8c69a02e53ba8a11b1120a2de6fbb27cb591f7ad252081a44dfc`。
- 安装 JAR 与本次 `createDistributable` 中的对应 JAR 完全一致。

使用现有事务式安装器，先完成 `--verify-only`，再安装；修复后重新构建、安装。
签名使用证书无关的 ad-hoc 模式，保留 hardened runtime/entitlements。
未创建、导入或解锁签名钥匙串，没有使用 `test2`。

安装器已验证签名、LaunchAgent 生命周期、回滚、LaunchServices 注册，并注销构建副本。
旧应用保存在应用目录之外的 `NemessixPaste Installer/Previous/NemessixPaste.rollback.zip`，
不是另一个会被 LaunchServices 识别为已安装的 `.app` 副本。

## 数据保护

应用数据保存在原位置，未清空历史或重建加密身份。
安装前独立备份 Application Support；数据库通过 SQLite online backup 一致性备份，
不是直接复制仍在变化的 WAL 文件。备份目录仅当前用户可读。

第二次安装后核对：132 条原有历史 ID 全部保留，缺失 0；数据库 `quick_check=ok`。
具体备份路径和摘要保存在本机安装记录中，不将剪贴板内容提交到仓库。

## 原生验收发现及修复

真实安装版中发现的两个问题已修复，而不只是依赖离屏组件测试：

1. `Licenses`、`ServerPlan` 漏接 `NavDestination -> route name` 识别，进入许可页会误选
   “设备”侧栏。补齐普通/根路由映射，增加全部 10 个子页的真实 typed NavDestination 测试。
2. 合并 About 和 About/Updates 后，官网、更新日志、反馈、联系入口重复出现。
   保留每项业务动作的单一入口，并让来源映射指向 canonical 控件；教程、许可、源码和调试入口保留。

全量执行 `:app:desktopTest :app:ktlintCheck`：1970 tests，0 failures，0 errors，19 skipped。
此前新增测试的 lint 错误已修正，失败日志保留，最终重新执行完整测试成功。

## 已补齐的原生采集能力

`UI OS` 任务已实际安装独立的 `UIOS Capture.app`，本机实际调用成功：

- ScreenCaptureKit 捕获指定 PID/窗口，不接收应用提供的 PNG 冒充屏幕。
- 输出真实 PNG、AX 控件树、窗口尺寸、进程/执行文件/应用包摘要与签名信息。
- 本机 Screen Recording / Accessibility 检查均为 true。
- 已取得修复前许可页的 2200×1520 原生截图及 AX observed，保留错误侧栏现场。

该截图只证明对应旧构建的实际运行状态，不能充当修复后截图。
采集器是同用户本机诊断设施，没有生成正式发布信任私钥。
UIOS 插件已升级安装到 `0.8.0+codex.20260905143819`；本任务读回确认关键脚本、
原生源码与安装缓存一致，原生 helper 的 SHA-256 为
`d4587c2bf11f1b23dea0913834adfd48d0be2528ece86f3fccfcdfb9f166bef1`。

新的 UIOS `local_trial.py record-installed` 已实际登记最终安装：
`e7721a18daa04197819b3687a35f2338`。
首次登记时明确为 `installed_build_recorded=true`、`native_ui_observed=false`、
`functional_acceptance=not_established_by_installation`，未把旧图装进新记录。
该记录再次执行 `verify`，`local_record_valid=true`；这不是功能验收通过。

## 授权后的本机回归

第二次安装曾停在 `SecItemCopyMatching` / `SecKeychainItemCopyContent`，
需要用户在 macOS 中授权新构建读取原有凭据。用户授权后，2026-09-05 23:13:39
日志确认 `Unlocked the NemessixPaste secure identity`，随后同步服务及 GUI 正常启动。
本轮操作对象始终是已安装最终构建 PID 93575，而不是构建目录副本。
未代替用户填写密码或批准系统安全弹窗；未删除加密身份来绕过授权。
只读确认当前用户默认钥匙串及搜索列表均为 `login.keychain-db`，没有 `test2`。

实际通过正常 UI 操作并观察：

- 启动管理页显示统一的新设备工作区，配对页也使用同一管理框架。
- 关于页四项共享链接各保留一行；滚动到底部可见 NemessixPaste 的品牌及上游署名。
- 许可子页视觉选中 About；点击 Back 回到关于页。
- 自托管规划子页视觉选中 Pairing；点击 Back 回到配对页，未开启配对接受窗口。
- 由 System 切换 Dark，检查暗色外观及许可页，再恢复原来的 System 设置。

最终构建已采集关于页、亮/暗色许可页、服务器规划页、暗色外观页的真实 SCK PNG 和 AX。
采集记录的 bundle SHA-256 均为
`0d9759ead964759fd1603dd48b012150c1e7e3903efd1a1f0bfef381e7b4d056`。
关于页通过 UIOS `local_trial.py capture` 追加到原安装记录；随后实际 `verify` 返回
`local_record_valid=true`、`native_ui_observed=true`，未改写原安装记录或复用修复前截图。
其他定点采集由同一原生采集器直接取得，保存在本机安装记录目录。

独立只读代理复核了亮色三页与暗色外观页的 PNG、AX 和文件摘要，确认上述视觉导航归属，
没有在该截图范围内发现 P0/P1；这不是完整的辅助技术、用户任务或跨平台验收。

## 明确保留的待验项与可见问题

- 暗色外观页 Window Height 的 `324` 右缘有裁切，AX 文本宽度仅 20 pt；
  值本身仍为 324，是已确认的 P2 展示问题，不能据此认定滑块存储值错误。
  独立观察已登记为本机 UIOS 事件 `uxe_d436bc3affc92d6f0c63`，保持 open，未推广为全局规则。
- 许可及服务器规划子页仍使用泛化的 `Existing settings...` / `Preferences` 文案；
  新配对页与英文侧栏存在中英文混排。这些不是旧版页面回退，但文案仍需统一。
- 侧栏视觉选中正确，但采集到的 AXRadioButton 均为 `value=0`，原生选中语义尚未验收。
- 自动化 `Shift+Cmd+V` 未产生全局 `OpenSearch` 日志或历史窗口；测试文档内容未变。
  因未实际唤起，不能以此宣称快捷键吞键、方向键选择、隐藏/粘贴后焦点恢复通过。
  已请用户在 TextEdit 测试文档中按真实快捷键，以便继续现场验证。
- 长时间闲置后的性能、复杂富文本往返仍需专项运行验证。

本机记录目录：`.ui-os/management-extension/local-install-20260905/`。
包含原始安装日志、两次构建读回、数据备份索引、全量测试、原生捕获、启动采样及正式门禁结果。

冻结 D4 本身也重复列出了上述 About 控件/Tab 顺序。本次去重没有回写冻结设计、旧 evidence
或验证器，也未用虚假的重复控件补齐控制族。正式设计基线的去重修订单独保留为待办。
`release_authoritative`、正式 `machine_parity_passed`、三端发布资格均不因此变为 true。
授权后使用已安装 UIOS 0.8 再执行正式 `release-check` / `report`：设计及实现授权保持 true，
阶段仍为 `implementation_only`。旧全局 evidence 的项目标识/源码版本过期、原生及正式签发
义务未完成，发布资格仍为 false；本轮本机采集没有被拼接进旧 manifest 冒充正式证据。
Windows/Linux 原生验收及公网自托管配对服务器不在本次已完成范围。
