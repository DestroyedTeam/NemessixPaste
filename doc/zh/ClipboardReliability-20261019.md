# 剪贴板可靠性修复进度（2026-10-19）

## 当前版本与范围

- 当前主目录真实位置：`/Volumes/ChatGPT/NemessixPaste`；本地 main 为 `062872d1`，落后已存在的 origin/main 7 个提交。
- 本次修复以同一仓库较新的 `codex/fix-platform-input`、`ff43fffc` 及其全部既有未提交覆盖为基线，不丢弃之前的 Windows/无障碍/UI 工作。
- 原工作目录的 1654 个基线文件逐个记录了 SHA；修改发生在独立候选副本，不覆盖原文件或本机应用。
- `/Applications/NemessixPaste.app` 仍是已安装的 `0.0.1`、build `2`，未替换该安装。本轮已构建、ad-hoc 验签并运行独立数据目录的候选测试包；未修改系统权限、使用签名证书、发布或推送。候选正常启动时创建了应用自己的 macOS Keychain 测试凭据：账号为独立 home 的 `candidate-home`，不是原安装的 `vincentadamnemessis`。这不是证书签名或解锁/修改钥匙串配置；测试凭据与加密测试数据一同保留，未读取密码值，不能声称完全未使用 Keychain。

## 当前清单的真实进度

范围变更（2026-10-19）：按用户确认，移除数仓网页“强制复制／绕过页面 JS 限制”需求，不作为待实现项或验收阻塞项。普通浏览器网页输入框的粘贴兼容问题仍在本次范围内。

| 项目 | 本批代码变化 | 仍需验证/完成 |
|---|---|---|
| Mac 微信、QQ、网页输入框粘贴失败 | 修复仅 URL/HTML/RTF 时缺少普通文本兼容表示；修复 RTF/URI/Reader 被探测一次后耗尽；保留原始富文本及空白 | 微信/QQ/实际网页中的 Enter、双击、图片及图文混合接收结果尚未验收。不能把 `events_posted` 日志当作输入框已接收。需区分手动 Cmd+V 是否成功，不能笼统归因于无障碍权限 |
| Win/Linux 历史窗口方角 | 外层窗口允许 alpha；整个 shelf 用与现有 Mac 原生材料一致的 22dp 圆角裁切。卡片与其他 Direction B 尺寸不变 | 几何单测通过不等于 Windows、X11、Wayland 实机截图/焦点验收通过；当前未启动 VM |
| 文本/链接/HTML/RTF 准确识别与回放 | URL 原字符串兜底；HTML 原始标记与原有纯文本分别保留；RTF 原始字节（包括 ANSI）保留且每次读取独立；显式文本不被派生内容覆盖 | 桌面 JVM 格式回归通过不等于三端所有目标软件均支持所有格式 |
| 文本/富文本与图片/文件聚合 | 合并 image/file 原生文件列表并去重；生成百分号编码、CRLF 分隔的 URI 列表；保留原有纯文本而非用文件名覆盖；新配置默认保留所有表示 | 本机现有配置 `pastePrimaryTypeOnly=true` 尚未改动。保留显式用户配置，不能只凭更改新配置默认值就称已有安装已修复。目标应用可能只消费一种格式；跨应用图文一起接收仍需验收 |
| 内存与回收 | 所有图像 loader 共用 `min(64MiB, 最大堆/8)` 的缓存预算，不再叠加 85% 比例设置；关闭缓存弱引用；Mac 采集使用单消费者、有界等待队列和退出宽限，替代每次变化无限制 launch | 还未做长时间 RSS/Java heap/native Skia 大图压测，不宣称 OOM 或所有泄漏已解决。Rust 核心重写尚未开展，也不是这批局部修复的完成条件 |

## 验证与回滚

1. 相同九项回归在旧代码中为 8 失败、1 通过；第一批修复后为 9 通过。
2. 独立副本运行 `ROLLBACK.sh` 后，1654 个基线文件 SHA 全部恢复，并再次出现相同 8 项失败。
3. 后续扩展覆盖混合文件、图像缓存预算、圆角、HTML/RTF/URL/图片保真和有界采集队列；以事务目录的 execution JSON、JUnit XML 及原始 stdout/stderr 为准，不用文档中的描述代替最终执行结果。
4. UIOS 的实际 `release-check` 和 `report` 均非零。设计/方向/实施授权存在，但源身份绑定、权威采集、三端运行、性能、无障碍、独立 fidelity 和完整发布验收尚未通过。

本次不是正式发布或完整验收。未访问 Windows/Linux 桌面，未向用户聊天窗口输入或发送测试消息。Mac 实机使用专用接收窗口与测试剪贴板数据；原剪贴板已备份，并在测试结束后通过独立原生 hash oracle 核对恢复，未覆盖现有聊天草稿。

## Mac 单端验收补充

- 按用户最新范围，Win/Linux Artbar 开发尚未完成，其验收暂缓，不记为已通过。本轮仅 Mac。
- 完整桌面 JVM 回归：2220 项，2197 通过、23 跳过、0 失败/错误。首次运行暴露旧测试仍断言 `pastePrimaryTypeOnly=true`；已同步新配置默认值为 false 的预期，并新增显式 true 配置解码后保持不变的用例。此前九项 BASELINE/MODIFIED/ROLLBACK 原始执行结果不覆盖、不改写。
- Mac 候选包构建和 ad-hoc 验签成功；CLI 版本和独立实例 status 命令成功。构建的 Homebrew JDK 厂商门禁拒绝与 OpenSSL 下载超时均保留；后续改用项目既有 JBR、逐字节 SHA 匹配的固定 OpenSSL 缓存完成，未关闭门禁或跳过 checksum。
- RWI 实机：旧版普通文本经 Enter 后空白/换行/Emoji 原样收到；旧版仅 URL 的 Link 在原生 paste 已触发后仍为空。候选版同一 URL 已逐字收到；HTML 已在富文本框接收预期文字、缩进与链接。其余目标软件与格式仍未完整验收。
- 用户要求的独立 RWI 会话已核查；前台缺失不是后台能力缺失。后台 AXPress 已实际到达 QA 控件，前后台身份前后保持不变。某次窗口切换期间立即回读前台为 null，后续新鲜观察正常；旧故障根因不作无证据归因。
- 60 秒 RSS 仅空闲观察，未强制 GC，不作为内存泄漏/OOM 或大图压力验收通过。

## Mac 社交软件与聚合内容实测补充

本轮**未改产品代码**，复用同一独立候选包/QA home。普通 RTF 在标准原生接收器的直接 Cmd+V 与历史回放均收到预期内容；但实测确认两项失败，不能宣称 Mac 全部正常：

1. PNG 原图 128×128、4397 字节，直接粘贴保留；历史回放变为 64×64、988 字节。图片虽然能粘出，像素保真不通过。
2. RTFD 图文直接粘贴有文字和 1 个嵌入图片；历史回放只剩文字、0 个附件。聚合表示丢失，不通过。

分离文本/图片两个 item 的普通文本表示 SHA 保留，但原生接收器直接粘贴也只选择图片，因此不把“没同时渲染两者”误判为候选独有问题；图片降分辨率仍然失败。单文件历史回放未得到可靠输入/接收效果，未验证；一轮文本+文件对照未成功清空接收器，已作废，不能把残留造成的两个附件计为产品 bug。多文件与其他组合仍待验收。

真实软件：QQ 已完成搜索栏输入，但未可靠打开安全自用会话，未完成粘贴；飞书搜索浮层已正确绑定，但 RWI 的 focus/type 在发出前以 visibility_unknown 拒绝，未粘贴；企业微信停在扫码登录，未尝试授权。微信打开文件传输助手且为空，候选曾记录 cancelled_before_delivery；缺少可靠焦点及直接粘贴对照，不能直接归因于权限或给出完整产品根因。

用户指出可按截图坐标点击后，已实际重拍并对空白输入区发起一次 computer.click（视图坐标 850,1200）。RWI 真实返回 stale_reference / luma_span_below_minimum / full_frame_equality content_changed，native_input_dispatched=false。这说明坐标方式支持但本次被像素校验挡住，**没有点击到微信**，不是“无 AX 就根本不能坐标点”。未重放或绕过拒绝。

V3 原剪贴板在恢复核对时经独立原生 hash oracle 完全匹配，备份删除；此后来源未知的新 clipboard change 不再覆盖。短 V2 测试只有 restore_success，没有前置独立 hash，不补造验证。候选和 QA 接收器已精确停止、窗口绑定释放、原安装保留；QQ 本轮搜索词和飞书搜索浮层保留，未发送消息/修改旧聊天草稿。QA Keychain 凭据及加密测试数据保留。

补充报告及原始证据：事务目录 `MAC_ACCEPTANCE/SOCIAL_20261019/SOCIAL_ACCEPTANCE_REPORT.md`、`SOCIAL_ACCEPTANCE_MATRIX.json`、`V3_*_RECEIVER.json` 与 `RWI/`。既有九项 BASELINE 8 失败 / MODIFIED 9 通过 / ROLLBACK 同 8 失败不改写；它们不能覆盖或否认本轮新发现的原生失败。

## 下一步

先修复原生 PNG/TIFF 像素保真与 RTFD 嵌入内容保留，再重新补齐实际 Mac 软件的 Enter/双击、文件/组合内容、网页输入、设置/主题、焦点及内存稳定性。Mac 全项没有通过前不宣称完成；Win/Linux 等对应 Artbar 开发就绪后再逐端验收。独立区分现装基线、候选真实接收、JVM 回归与自动化工具阻塞，不把投递回执当作粘贴成功，不发送聊天消息。

## 原生内容修复补充（同一事务，2026-10-19）

上节“下一步”的两项内容丢失已在候选副本落实修复，但旧失败原始证据不改写。仍未替换本机安装、推送或发布。

- `MacosNativeTransferable.capture`：读取同一 changeCount 下原生 PNG/TIFF/flat RTFD；拒绝变化、歧义或超过 64MiB 的单表示快照，不在异步队列里重新借用后来剪贴板的数据。PNG/TIFF 存在时屏蔽 AWT 的低分辨率图像替代表示；文件图标不覆盖文件。
- `DesktopImageTypePlugin`：普通 MultiResolutionImage 使用可用最高像素表示；PNG 原始字节直接存储并显式输出 PNG 流，而不是只输出 AWT Image。macOS 进程内映射让 RTFD 使用真正的 `com.apple.flat-rtfd`，PNG 使用原生 PNG，AWT Image 不再把 TIFF 字节冒充 PNG/JPEG。
- `DesktopRtfTypePlugin`：识别原生 RTFD，原始 blob、hash/size 与预览身份绑定，保留精确普通文本；存储 JSON 和历史回放保留嵌入图片。内容编辑/错误元数据不能复活旧附件；普通 RTF 路径不替换为 RTFD。RTFD 只有本机原生兼容验证，不宣称 Windows/Linux 原生支持。
- 新增两项回归先实际失败，再在候选通过；额外覆盖可重复读取、原生格式映射、预览与原始身份绑定。完整旧九项 BASELINE/MODIFIED/ROLLBACK 结果继续保留。
- 私有 named pasteboard 的 Swift 合约 11 项通过。进一步使用固定 JBR 跑真实系统剪贴板采集→collector→stored JSON→producer→AWT→独立 AppKit oracle：PNG 仍是 128×128、4397 字节，PNG 签名和原始 SHA 完全一致；RTFD 5077 字节保持原字节、1 个嵌入图片、图片和普通文本字节完全一致。此处没有通过键鼠往微信/QQ 输入，不等于真实社交软件验收通过。
- 完整回归尚未全绿：2228 项中的三项 `MacosWindowFocusApiTest` 在捕获目标时得到 null；焦点逻辑本批未改。后续只读观察到前台是无 bundleIdentifier 的 Wine，与原生捕获所需的普通应用身份前置条件不符，但这不是对全部历史失败的确定根因。保留失败，不删断言或宣布正式发布通过。
- 测试安全更正：旧的 `MacosNativePasteboardTest`/非 headless 原生用例会直接写入并清空系统剪贴板，本轮完整测试执行到了旧清理逻辑。独立格式探针确实在 generation115 核对恢复了探针开始前的内容并删备份，但**不等于整个本轮开始前剪贴板已恢复**；旧全套测试之前未独立备份，不能补造恢复。后续普通回归使用外部 headless init，实际跳过直接写剪贴板的旧测试；原生格式测试仍单独备份/归属校验/恢复。没有发送消息或更改用户聊天草稿。
- 用户要求的 RWI 问题已连同原始坐标拒绝回执和飞书诊断发给「Real World Interaction：Mac端」会话；对方已接收并开始分别处理像素锚点与原生命中证明。尚无该工具修复后的本机验收结论，不冒充已安装/已解决。

最新证据在事务目录 `MAC_ACCEPTANCE/NATIVE_CONTENT_FIX/` 与同级 `NATIVE_CONTENT_*.execution.json`。当前仍须补齐实际微信/QQ/飞书和组合格式、焦点等验收；Win/Linux 继续暂缓。


## 2026-10-20：Mac 原生边界补验（候选副本，未安装）

- RWI 新服务上，受控 AppKit 接收器的文本、URL、RTF、PNG、RTFD 图文、分项文本+图片、分项文本+文件、双文件、同项多格式以及 HTML，共十组直接 Cmd+V / 历史 Enter 对照，接收文本及附件数一致；观察到历史粘贴后回到同一接收窗口。不能扩大为微信、QQ、飞书验收通过。
- PNG 本轮 UI 样本是 128×128、4415 字节；回放与本轮源 SHA 相同。RTFD 本轮 UI 样本 5102 字节，原始 SHA 相同，文本和一个附件都保留。与上一轮 4397/5077 字节样本不同，不能混用哈希。
- 同项多格式样本虽然接收显示一致，但原生字节核对发现 HTML 被 AWT 改了换行并追加 NUL。现在在 MacosNativeTransferable 冻结 public.html，以 application/* 二进制 stream 映射到正常 HTML native type；DesktopHtmlTypePlugin 在 String 备用格式之前输出这个流。有效 UTF-8 不重复存储；非 UTF-8 原始字节带身份校验元数据保存，编辑内容后不会复活旧数据。
- copyNativePasteboardBinary 的文件图标排除从整个 pasteboard 缩小到同一 item：不同 item 的图片与文件可以共存，同一文件 item 的预览图仍不冒充额外图片。多张独立图片的歧义拒绝和 64 MiB 上限保留。原同项“混合”夹具的文件图标规则没有被盲目放开，不能把不同表示形式等同于多份独立内容。
- 新 13 项 Swift 契约使用独立命名 pasteboard，修改前 2 项失败、修改后全部通过。HTML 66 字节原生捕获/实际 collector/存储 JSON/实际 producer/AWT/AppKit oracle 回放已逐字节通过，未新增 NUL，原剪贴板 item/type/bytes 已恢复（generation 175）。
- 本轮先前 UI 验证的剪贴板已按独立 SHA 清单恢复（generation 171），与上一轮旧测试曾清空系统剪贴板的历史限制分开记录，不改写旧事实。默认完整回归使用 headless JVM，避免再次运行旧的破坏性系统剪贴板清理用例。
- 工具/夹具问题单列：微信搜索框的 pixel_edge_clearance 预派发拒绝；QQ 搜索跳到了同名临时联系人但未输入/发送；飞书原生搜索弹层仍被标为不可见；Compose 卡片坐标双击返回但没有业务粘贴事件。均保留原始回执并反馈 RWI，不冒充用户实际粘贴成功，也未用其他点击工具绕过。
- 原始未安装包、用户应用、旧聊天草稿和原源树未替换。Win/Linux 与长时内存 soak 仍不在本次实机验收范围。

### 本轮测试环境补正

第一次 headless 全量 2230 项中，3 项 AppKit 前台捕获用例返回 null；这个失败原件保留。相同未改的 MacosWindowFocusApiTest 在原生 JVM 的定向复验为 7 通过、3 条件跳过。随后仅在外部验收 runner 中把这整个类的 10 个用例移到非 headless 的独立 Test 任务，其余用例仍在 headless 运行以避免旧用例清空用户剪贴板。测试断言没有修改，前台窗口没有为刷绿而强制切换；逐一核对 classname/method 多重集合，与前一全量的 2230 个 app 用例完全相同。safe-mac-acceptance.init.gradle 及 literal stdout/stderr 保存在 RESUME_20261020，不是跳过那 3 个失败。

{
  "suites": {
    "app:desktopTest": {
      "tests": 2220,
      "failures": 0,
      "errors": 0,
      "skipped": 31
    },
    "app:macNativeFocusAcceptance": {
      "tests": 10,
      "failures": 0,
      "errors": 0,
      "skipped": 3
    },
    "core:desktopTest": {
      "tests": 187,
      "failures": 0,
      "errors": 0,
      "skipped": 0
    },
    "shared:desktopTest": {
      "tests": 35,
      "failures": 0,
      "errors": 0,
      "skipped": 0
    }
  },
  "same_app_testcase_multiset_as_R1": true,
  "app_total": 2230
}

### 文件列表与独立图片共存补验

三个独立 pasteboard item（文字、PNG、文件）的实际探针进一步发现：AWT 并不总能暴露后面的文件项，而旧图片插件见到任何文件列表就会跳过图片。候选现在从同一 changeCount 原生冻结文件 URL 列表，验证本机 file URL、解码一次，保留空格、`#`、`+`、emoji 和字面 `%20`；最多 1024 个唯一 URL、8 MiB 内部 JSON 信封。该信封只在本机采集 API 内部使用，不作为对外剪贴板格式。图片插件只对受此原生快照证明的独立图片放行，旧 AWT 文件图标仍排除。

16 项私有命名 pasteboard 合约中，原代码 3 项失败，修改后 16 项通过。真实系统剪贴板探针 R1/R2/R3 的失败原件全部保留：分别出现漏文件、文件存在但图片空、漏文件，不能改写为成功。R4 增加只读运行时/库来源诊断并显式依赖主代码 transform/JAR 后通过；R5 移除额外诊断读取，使用与 R3 完全相同的 Kotlin 探针正文和断言，也通过。R3 没有记录实际载入类/原生库来源，故不把“旧字节码”假设写成确定根因。

两次成功均实际经过 native capture → 生产 consumer/collector → stored JSON → 生产 producer → AWT → 独立 AppKit oracle：41 字节文本完全相同、128×128 PNG 的 4397 字节 SHA 完全相同、两个不同文件 URL 对应 PNG 与文本文件，两个文件的 SHA 正确。特殊字符目录读取也通过。该结果是本机传输层对这一组合的证明，不保证各聊天软件会在其输入框同时渲染全部表示；GUI 必须另验。原剪贴板在各探针 finally 中按全部 item/type/byte 核对恢复，R4 generation186、R5 generation189，备份删除。

本轮三项新增同输入回归（HTML 两项、原生冻结文件列表一项）的 BASELINE、MODIFIED、ROLLBACK 执行记录与哈希均在 `MAC_ACCEPTANCE/RESUME_20261020`，最终以该目录 execution JSON / JUnit XML 与事务验证账本为准。独立源树和原安装保持不替换；微信/QQ/飞书及历史双击尚不能记为通过，RWI 的后续专属缺陷跟进不得用其旧清理任务完成记录替代。


## 2026-10-20 · Receiver compatibility / fresh RWI follow-up

用户原文选择：先提示，由我选择（推荐）。当前目标仍为同一事务副本；仅 Mac 验收，不访问 Win/Linux VM。

- PlainTextPaste.supportsPlainTextPaste / asPlainTextPaste 扩展到有真实已捕获文字替代项的 Image、File、RTF 和 Text 聚合。用户显式选择“仅文本”才生成临时单一 Text 表示；不改原历史，不猜文件名/OCR，不 trim/normalize，不把未带来源顺序的多个文本片段擅自拼接。
- PasteCompatibility / contentSummary 是准备阶段纯模型：文本/链接/HTML/RTF 表示归在文字区域；图片、文件为独立展示区域。顶层路径结构化去重；同 hash 二进制替代项仅标记可能重叠，不虚报独立组件数。接收能力必须绑定明确的 inputSession 和用户/接收器证据，不能凭 App 名或 AX role 推定。未知保留原文；明确不兼容要求显式选择或取消。能力匹配不等于接收方已经插入了全部内容。
- 此次没有接入自动确认弹层，也没有完成组合卡片的生产 UI。UIOS 当前研究及独立研究复核通过；材料交互仍待设计/用户视觉选择/独立设计审查，不能把底层模型或原生接收器通过当作 UI 完成。
- 冻结同输入新增 8 项回归：BASELINE 7 失败；MODIFIED 0 失败。回滚及 patch 重构在事务账本中另记实测，不沿用旧结果。
- 最终安全 JVM 回归：app2224/core187/shared58，零失败；原生焦点10项零失败/3跳过（真实微信前台条件；未改断言，保留此前 Wine 前台条件下3失败证据）。ktlint 和 production candidate 构建通过，ad-hoc严格深度验签通过，未替换日用安装。
- 独立原生 Text-only 接收器：文字+图片+文件历史显式转纯文本后实际接收41B原文，未混入图像/文件/HTML/RTF类型，原历史不变。不是第三方通用接收能力发现或真实确认 UI 验收。
- 新鲜 RWI Agent93133 / MCP47351：微信旧边缘拒绝不再出现；但会话选择点仍被 local_pixel_canvas_unproven 拒绝。飞书 AXPress 可真实开关独立搜索弹层，输入框普通点击仍 visibility_unknown。两项新证据已反馈 F406；无盲重放/实验注入。
- 自有 No Send 接收器本次实际成功：直接 Cmd+V 原文、历史 Text 双击、非第一项 Link 首次双击；有接收器原生 paste 事件和 AX/文件回读，不只看派发回执。URL %20/%2B/#原样保留。它们不是微信/QQ/飞书业务验收。
- Text+Image 的直接系统粘贴在自有 AppKit 富文本接收器只插入图片，未插入文字；历史双击测试没有新 paste，随后剪贴板出现无 QA 标记图片/新 generation，存在外部复制干扰，不能判定其归因或通过。因非 QA 剪贴板，安全恢复拒绝，未覆盖新内容，0600私有恢复文件保留；不声称整个本轮剪贴板已恢复。
- 所有组合内容完整 native item provenance / 任意接收器聚合插入 / 自动兼容提示 UI / 社交应用全面验收 / 长时内存验收仍未完成。Mac 完整验收与 UIOS 正式发布均不标通过；未推送/发布。

本轮证据：MAC_ACCEPTANCE/RECEIVER_COMPAT_20261020。旧失败、原始错误、修复后的新结果分别保留。


## 2026-10-20 完整载荷去重（候选副本，未替换日用安装）

- 原逻辑只对本地非引用图片实行 5 秒 keep-first；其他主类型同 hash 清理仅向前一天，且没有完整比较 collection。只读数据库确有主类型/hash/size 相同的多行，但这些元数据不能证明所有备用表示相同。
- 本地已加载、同 appInstanceId 的候选按 hash/type 索引作单行 keyset 探测，不再按年龄、收藏或标签排除。逐项比较所有捕获表示、原始空白和未知额外元数据；不把“同图片 + 不同文字/HTML/文件 URL”合并。不拼接或归一化内容。
- 完全相同时保留已有 id、收藏、标签、来源与文件所有权，时间只向前移动，currentPaste 指向保留项；晚于 5 秒的重新复制仍向有效目标同步保留项。5 秒现在只抑制瞬时重复同步，不再作为历史去重范围。
- 生成的单张自有图片文件名/存储坐标不代表内容；引用文件路径、真实文件名/目录结构仍有意义。自有二进制逐块核对真实字节，防止元数据 hash 碰撞或旧资源缺失吞掉新捕获。新旧文件路径重合/包含、读取异常、资源变化时保留新项。
- 探测每次最多 128 个单行候选，二进制核对总预算 64 MiB/2048 节点/32 层，缓冲每侧 32 KiB；超过预算宁可保留新记录，不以阻塞/错误删除换去重。不宣称这能合并任意大型文件或完成长期内存泄漏验收。
- 重复新行先保存最终资源路径，再标记删除并排队清理；从不删除保留项。真实临时文件/SQLite 回归覆盖只回收新资源；原日用库只读，不做历史批量去重或迁移。
- 同一冻结 16 项输入：原始基线 14 失败；当前修复 0 失败。其余完整回归、真实回滚和最终包验证以随附证据为准，不把单元测试当作微信/飞书实际输入验收。
- 本地 Git 历史可定位旧去重规则，不能据此断言最新 CrossPaste 上游仍有同样问题。新的跨设备图片路径线索指向豆包输入法 RemoteImages，但没有证明当时写入者/覆盖过程；不是 RWI 或 iPhone 的已证实归因。
- 已证实的 RWI 原生门禁/事件转发/错误描述问题仍保留，由对应任务 F406 修复。本产品去重与 RWI 缺陷分别验收，任何未投递动作都不算应用粘贴成功。
