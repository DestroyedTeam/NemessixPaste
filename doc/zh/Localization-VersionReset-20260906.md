# 管理页国际化与独立版本序列

## 修复范围
- 设备页、配对页及设备详情的连接状态改用 `GlobalCopywriter`，不再内嵌中文。
- 新增 49 组中英文文案，覆盖空状态、刷新失败、离线数量、配对锁定、PIN/令牌倒计时、二维码无障碍说明和操作按钮。
- 保持现有语言策略：本次管理页补齐英文/简体中文，其他未翻译条目仍由全局文案服务回退英文；不宣称新增了完整的其他语言翻译。
- 本机名称查询失败时保留空的原始状态，按当前语言渲染回退标签；不缓存翻译后的字符串。
- 不改变设备身份、名称空白、信任状态、配对接受生命周期或现有布局。

## 版本规则
- `nemessixpaste-version.properties` 为版本源：`version=0.0.1`、`prerelease=preview.1`。
- 应用与 CLI 展示 `0.0.1-preview.1`；原生包的数字版本为 `0.0.1`，发布标签及文件名为 `v0.0.1-preview.1`。
- JDK 21 的 macOS 打包器拒绝零开头的输入版本；仅打包中间过程使用 `1.0.0`，成品的 `CFBundleShortVersionString` 和 `.jpackage.xml` 恢复为 `0.0.1` 后再 ad-hoc 签名。独立的 `CFBundleVersion` 构建计数为 `1`，不作为产品发行版本。
- Git 源码 revision 是独立的构建身份，不拼入浏览器扩展的数字版本。
- 旧 `v2.2.0-preview.1` Release 已撤回为草稿，保留旧标签及历史。继承项目的历史更新日志不重写成新产品的发布历史。
- 增加 macOS arm64 原生预览包，继续使用证书免费的 ad-hoc 签名，不引入 Developer ID 或付费签名流程。
- macOS CI 明确选择镜像内的 Xcode 26.3，避免默认 Xcode 16.4 的旧 SDK 无法编译 `NSGlassEffectView`；保留旧系统的 `NSVisualEffectView` 运行时回退，不改界面效果。
- macOS 的构建清单放在签名 `.app` 外，避免破坏资源封印；打包后还原 SHA-256 已验证、已有 linker ad-hoc 签名的 OpenSSL，仅签署最外层包并递归验证。安装器也保留内嵌组件字节，不做依赖 OS 版本的去签名归一化；三端均要求库与固定输入的 SHA-256 完全一致。
- macOS 冒烟仅允许一次性的 GitHub-hosted runner；Java 与 CLI 仍使用隔离数据根，但保留 runner 的 OS `HOME`，避免 Security.framework 因虚假 HOME 找不到默认钥匙串而等待不可见的系统对话框。只读检查默认钥匙串，不创建、解锁、修改钥匙串或其授权；本机不运行这套会产生测试凭据的冒烟程序。

## 验证边界
- 定向桌面测试 59 项通过，打包契约测试 11 项、macOS 版本/签名契约测试 5 项通过；完整原生流水线结果以对应提交的 GitHub Actions 为准。
- 真实生产组件通过同场景 en → zh → en 切换和配对锁定保持测试；场景图在 `app/build/reports/management-scenes/connections-*.png`，这些是隔离组件诊断，不是原生 OS 全平台交互验收。
- Windows ARM64 Parallels 的待验收问题仍由 issue #6 跟踪；Linux Wayland/其他发行版以及公网配对/中继不属于本次已验证范围。
