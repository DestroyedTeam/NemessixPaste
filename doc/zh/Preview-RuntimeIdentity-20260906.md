# 预发布版本与持久化运行身份

## 已确认的问题

- 本机原安装的 `NemessixPaste.cfg` 使用 `-DappEnv=PRODUCTION`。
- 首次 CI 预览构建误用了 `-DappEnv=BETA`，但 macOS 数据目录没有随之隔离。
- `MacosSecureStoreFactory` 使用运行环境和应用实例 ID 组成钥匙串服务名。
- 因此新包找不到原身份的钥匙串条目，已有 `secure.data` 无法解锁；并非密钥文件丢失，也不能通过重置密钥掩盖。
- 干净 CI 用户目录能首次创建 BETA 身份，不能证明已有 PRODUCTION 安装可升级。
- 安装器仅观察进程存活时，会将活着的启动失败弹窗误判为启动成功。

## 修复边界

- 私有预览仍保持 `0.0.1-preview.1` 及 GitHub prerelease 标记。
- 所有普通桌面安装包明确使用 `PRODUCTION` 持久化身份；预发布标签不改变数据或钥匙串命名空间。
- 打包和本机安装均拒绝缺失、BETA、DEV 或重复/冲突的 `appEnv` 声明。
- 将 launcher 配置纳入组件哈希，清单和 smoke 报告明确记录 `appEnvironment=PRODUCTION`。
- 安装事务提交前必须验证新 PID 的 CLI control plane 已 ready；旧进程的 endpoint、活着的错误弹窗都不能通过。
- 不修改钥匙串、ACL、TCC，不重置设备身份，不清除剪贴板数据。

本机已在调查时恢复原包并确认 UI 和 CLI 正常。修正后的 CI 包仍须重新进行实际升级验证，不能将本报告当成最终运行验收。
