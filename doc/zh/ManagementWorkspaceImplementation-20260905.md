# 统一管理窗口：首个实现批次（2026-09-05）

## 阶段与不可混淆的边界

本批沿用用户批准的 B，不新增方向投票。UI Quality OS 0.7 的正式授权是
**implementation_only**，不是原生保真通过、安装授权或发布通过。

- 活跃设计：`nemessixpaste-management-b-20260905-d4`。
- DirectionLock：`768bb2a22df652c82f0848265088cfee5b8bfef079ac3348a561361baf2ce3dc`。
- 独立设计审查：`fd453d447bfbe5994f64e8f7f49e63efea9ce7908c791cf9d6d0b07f851c0efc`。
- 实现计划：`nemessixpaste-management-impl-20260905-i1`，生成并以正式 `--check` 验证。
- 计划 SHA-256：`799e4e446ed3099f26e91804f6f7a28b15697506f89f1044cc4c5405930deefa`。
- 361 cells、3 个桌面目标、全部验收 lanes 和 11 项原生运行义务不变；未修改冻结参考、容差或审查结果。

## 本批源码变化

1. 管理窗口始终采用一个侧栏和一个 NavHost，移除 Settings/旧主界面二选一分支。
   Devices、Pairing、设置、真实 Extension/Proxy 及其他旧子页共用管理容器。
2. 搜索和窄屏页面选择器不再销毁 NavHost；隐藏内容不参与布局、焦点和辅助技术语义。
   窄屏切换保留内容宿主；输入法组合文本由 `TextFieldValue` 持有，不当作导航快捷键。
3. 定向入口由同一队列先应用路由，再显示窗口。显式导航 epoch 同时清除旧搜索/picker 遮罩，
   包含同路由重入。通用重新打开回到当前目的地的安全顶层，不复活子页确认流程。
4. 窗口初始化时决定尺寸；路由与再次显示不再强制 resize/recenter。三端标题栏控件保留。
   macOS 原生 reopen 事件接入同一入口。
5. 正常冷启动显示管理窗口；沿用并真正解析既有 `--minimize` 登录启动参数。
   Windows Run 注册补上该参数；登录启动的第二实例不唤醒窗口。
6. 普通第二实例仅通过现有受保护 UDS 请求 GUI reopen：核对端点、实例、存活 PID、锁主 PID；
   没有 GUI handler 的 daemon 拒绝请求。202 只表示已入队，不宣称已显示或获焦。
   不创建新的 TCP 服务，不初始化第二套剪贴板服务。
7. 设备列表使用真实设备流和状态，保留本机信息、手动添加、发现、离线展开、详情及刷新。
   独立信任对话框只有一个宿主，保留真实服务行为。
8. 配对接收必须显式开启/重新开启。隐藏、最小化、遮罩或离开页面关闭临时接收，
   不取消其他独立会话；PIN/QR、PAKE/确认/提交、拒绝/重试均连接真实服务。
   远端“显示配对码”不再自动开放或延长接收窗口；保留配置与锁定拒绝策略。
9. 管理区使用冻结图标路径和亮暗色/三端 token；未改变剪贴板 payload、格式或空白处理。

## 实际验证

- `:app:desktopTest :app:ktlintCheck :app:desktopJar` 成功。
- 全量桌面测试：1946 项，0 failures/errors，19 skipped；不是 1946 项全部执行通过。
- 另以 `-PintegrationTests` 真实执行三项配对服务测试，全部通过：关闭接收时远端显示不打开；
  已有本机接收截止时间不被远端显示延长；累计失败锁定不可绕过。
- 新测试覆盖设备状态映射、配对生命周期、导航先于显示、失败导航不显示旧路由、
  真实本机 UDS reopen/拒绝以及原生平台尺寸策略。
- 独立源码复查修正了隐藏搜索可交互、窄屏宿主丢失、目标配色/尺寸、代理入口自循环、
  外部路由遮罩和最小化接收生命周期问题；最后一次复查未发现新增 P0/P1。
- 使用生产 Compose 组件和固定虚构数据生成四张亮暗色设备页诊断图。
  输出保留在本机 `.ui-os/management-extension/runtime-pilot*`；每轮含实际 PNG/source SHA。
  这是 1100×708 客户区离屏渲染，不含原生标题栏，不启动真实用户服务，
  **不是完整 service-bound 页面、原生窗口截图或正式 capture authority**。

原 `DesktopRouteTest` 对“其他根路由保留旧界面”的断言随批准的新导航契约替换，
Windows Run 值断言随既有 `--minimize` 行为补齐；未修改 UIOS 验收基线或测试期望来伪造通过。

## 尚未完成

- 其余页面/对话框、紧凑与 2× 文本状态的逐 cell 布局和真实行为核对；
  “控件保留并可达”不等于全部 136 控件已经完成外观重绘和运行验收。
- 完整 GUI fixture、原生键盘/IME/焦点/多屏、系统启动与二实例端到端验收。
- 原生 macOS/Windows/Linux 字体、辅助技术、渲染性能与长时间闲置性能验证。
  Linux Compose 原生辅助技术支持问题仍开放。
- 原生捕获 broker/完整不可变 implementation candidate 与正式 fidelity 比较链未建立。
  UIOS release-check 仍明确拒绝：历史 release evidence 的项目/版本/dirty 状态不匹配，
  且缺少 release-authoritative capture。未拿旧证据冒充本次实现。
- 公网自托管配对服务器仍是未实现的规划说明，没有连接、部署或暴露端口。

本批没有签名、钥匙串操作、安装应用替换、Bartender 调整或发布版本。

另已向 UI OS 维护任务反馈报告分阶段可观测性问题：本机未部署系统 trust-root 时，
`ui_os.py report` 把设计/实现授权一并显示为 no；这不等于正式 implementation-plan 校验
曾通过运行验收，也不应据此伪造系统信任根。已保留 valid=true 的计划校验原文与运行诊断错误，
并要求维护任务只记录、不在当前绑定运行中重装插件。
