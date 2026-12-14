# 已确认的 lint 问题修复

以 `dev@7ada77de` 为起点，修复范围为语言环境导致的解析错误、通知 PendingIntent 可变性和对话框对 Material 私有颜色资源的引用。

## 行为与修复

- 打开/分享文件、文件分享 ContentProvider 和文档提供器识别扩展名时使用 `Locale.ROOT`。土耳其语环境中的大写 `.GIF`、`.TIFF` 不再转成包含 `ı` 的扩展名；显式指定的 MIME 和未知类型回退保持原行为。
- 配置值和会话快捷键解析使用 `Locale.ROOT`。`UNDERLINE`、`SHOW/HIDE`、`Ctrl+I` 不再随系统语言改变含义；保留无效值与 null 的原有处理。
- 三个通知 PendingIntent 在 API 23 及以上使用 `FLAG_IMMUTABLE`，不接收执行方补入的 action 或 extras。打开终端、退出服务和唤醒锁切换的组件、动作及复用规则保持不变；API 21/22 使用原有的 flags 0，target SDK 仍为 28。
- 对话框表面和前景色改用本项目定义的资源。按当前 Material 1.12.0 的实际值保留浅色 `#FFFFFF` / `#000000`、深色 `#121212` / `#FFFFFF`，不再引用该库的默认颜色资源。

## 验证

新增回归位于 app 模块：`MimeTypeLocaleTest`、`PropertyLocaleTest`、`TermuxServiceNotificationTest`。在未修改的生产代码上运行，7 次执行均复现预期错误；修复后全部通过。通知行为在 Robolectric API 28 和 33 上验证，包括拒绝补入内容、组件与 action、唤醒锁状态切换和重复构建时的 PendingIntent 复用。

在最终源码上强制重跑：

```sh
./gradlew --offline test lintDebug --rerun-tasks --console=plain
```

| 模块 | Debug 单测 | Release 单测 | lint 修复前 → 后 |
|---|---:|---:|---:|
| app | 67 | 67 | 18 → 12 |
| terminal-emulator | 279 | 279 | 3 → 3 |
| terminal-view | 61 | 61 | 3 → 3 |
| termux-shared | 20 | 20 | 31 → 26 |

合计 **854 次单测，0 失败、0 错误、0 跳过**。lint **0 错误，55 → 44 条警告**。按规则、消息和文件路径逐条对照：消除 5 条 `DefaultLocale`、3 条 `UnspecifiedImmutableFlag`、3 条 `PrivateResource`，新增 0 条。未屏蔽诊断或更新依赖。`git diff --check` 通过。

原始失败用例 XML、修复前后 lint XML、全量日志及机器可读汇总已集中归档到 `/home/lyra/src/_archive/terminal/2026-12-12-termux-audits/evidence/warning-fixes-7ada77de/`。本轮未安装工具或 APK；Android 5 的运行验证、真机通知交互及日夜模式视觉检查尚未执行。
