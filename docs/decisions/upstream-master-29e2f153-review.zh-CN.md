# 上游 master 到 29e2f153 的合并评估与交接

评估起点：fork `dev@b3f47688`。从官方 `https://github.com/termux/termux-app.git` 获取 `master` 后，最新提交为 `29e2f153`，共同祖先为 `8629e632`。fork 独有 55 笔提交，上游新增 6 笔。全部更新已通过 `1e9893a8` 合入 `dev` 并推送，保留两边的祖先历史；验证完成后的审查工作树和临时分支已清理。

## 更新与重叠

| 上游提交 | 内容 | fork 状态及接法 |
|---|---|---|
| [5b507a89](https://github.com/termux/termux-app/commit/5b507a89cf4b9270912e951cc4014f4856378c09) | 用 AtomicBoolean 合并 PTY 输入通知，避免主线程消息积压 | `43dd9bad` 已实现相同行为。保留现有队列、会话状态及唤醒逻辑。 |
| [72b82e6b](https://github.com/termux/termux-app/commit/72b82e6b890b6d10144d2e13d4c33558af68db94) | 回收行清空时清除换行标记，修复复制文本多空格 | A 中已由 `clearLineWrap()` 实现，并扩展了宽字占位、写入范围、链接和语义标记。保留 fork 的完整清理。 |
| [73ad7805](https://github.com/termux/termux-app/commit/73ad7805cf7ddc60e91479902d98e087456a8af1) | Print Screen 不再被编码成终端转义序列 | 是本轮新行为，接入原补丁及上游按键断言。 |
| [5dbc6ec2](https://github.com/termux/termux-app/commit/5dbc6ec29fd927ebdf82f54e1d75b05682703369) | 等待 OSC 类型后的分号，再设置 OSC 52 长数据上限 | `633d5fa0` 已实现，现有回归还检查剪贴板完整内容。保留原测试，并追加上游 35,000 字节的输入规模；保留上游公开常量及注释修正。 |
| [432440c0](https://github.com/termux/termux-app/commit/432440c071ed076502722ac9c308e58ede79c15e) | 新增日志级别查询接口，高日志级别可输出异常堆栈 | 是本轮新接口，接入基础客户端和 Logger，并适配到 fork 当前图片构建/裁剪的 6 个异常出口。 |
| [29e2f153](https://github.com/termux/termux-app/commit/29e2f153cbc2434c7a448b16125cd800889ccf15) | TIFF 解码，支持未压缩、PackBits、JPEG 条带；服务 `chafa -f iterm2` 等输出 | 已直接接入上游解码器，并在 `TerminalBitmap` 加入 TIFF/平台解码分流。内存审查发现的临时分配风险完整保留，未在本次合并中修复；见下方限制与后续交接。 |

`TerminalSessionClient` 新增的两个查询方法与上游一致，都是必须实现的接口方法；仓库内实现已适配并通过编译，独立使用 emulator 的外部客户端需要补齐它们。

## 合并方式

验收时在独立 worktree 中实际尝试完整合并，确认 5 个冲突文件：`TerminalBitmap`、`TerminalEmulator`、`TerminalRow`、`TerminalSession` 和 `OperatingSystemControlTest`。另发现自动合并会留下同名的 OSC 52 测试方法，需要显式去重。该 worktree 已在合并完成后移除。

完整合并后的冲突处理保留 fork 的终端行、会话和 OSC 52 实现；去重重复的 OSC 52 用例，将上游 35,000 字节回归作为独立用例。图片路径保留 bounds 预检、采样、裁剪、位图回收、单图/会话像素预算与日志级别功能，只在解码入口按 TIFF 文件头选择 `TiffImage`，其它格式仍走 `BitmapFactory`。上游新增的 TIFF 解码文件直接并入，没有重写算法或悄悄增加临时内存限制。新增 TIFF 回归覆盖两种字节序、切片范围、未压缩 RGB、PackBits 多条带/采样、JPEG 条带、PNG 平台回退、畸形输入和终端像素预算。

合并方式是保留祖先历史的普通 merge；没有 rebase/squash 已发布的 55 笔 fork 提交，也没有强推。完成候选验证后，`dev` 已快进到 `1e9893a8`，包含截至 `29e2f153` 的全部上游 `master` 历史。

## TIFF 当前状态与内存风险

上游 `TiffImage` 已按维护者决定原样接入；此次目标是完整合并，不延后功能。**图片最终像素受单图预算保护，不代表 TIFF 解码临时内存也受保护。** 对实际生成终端位图的路径，外层 bounds 预检和采样仍在，但 TIFF 解码器内部会在输出前额外分配：PackBits 分配一整条解压条带，未压缩 LSB 路径可能复制整条带，JPEG 为每条带创建原尺寸 Bitmap，同时持有最终采样像素数组。IFD 的条目/数组以及 JPEG 表也需纳入后续峰值预算分析。

隔离夹具使用未修改的上游 `TiffImage` 和已有 Android 单测 stub，在 `-Xms16m -Xmx64m` 的独立 JVM 中生成有效的单条带灰度 TIFF：

- 原图 `16384 × 16384`，PackBits 压缩数据 `4,194,304 B`。
- 请求采样因子 128，目标 `128 × 128`，输出像素仅 `65,536 B`。
- bounds 预检正常返回；实际解码仍先申请 `268,435,456 B` 的完整条带缓冲，在 `decompressPackBits()` 触发受控的 `OutOfMemoryError`。

这证明上层输出预算不限制解码器临时分配；设备可用堆大于 probe 也不意味着峰值安全。夹具未将危险图片送进产品路径，失败被限制在 64 MiB 子 JVM 中。

**预算修复明显大于一个局部常量或几行防护。** 要让约束真正覆盖峰值，需要理清并控制 IFD 字段数组、解压条带及其复制、最终像素缓冲、JPEG 原尺寸条带位图与转换期间重叠的生命周期；同时在尺寸乘法前设上限，逐条带检查峰值，再确认行为和 TIFF 兼容性。更稳妥的方向是限制条带高度/总解压量、按行处理 PackBits，并为 JPEG 选可采样的解码策略或给其原尺寸中间位图设独立上限。简单拒绝“超过 32 MiB 的源图”会误拒绝本可安全采样的小输出图；只给 `byte[]` 追加预算也挡不住 JPEG 分配。后续应把完整 live-set 约束及 OOM 安全作为单独改造和审查目标，不要把这一轮的 TIFF 支持误称为已具备内存上限。

继续修复前建议覆盖未压缩、PackBits、JPEG、大小端、每行/每条带边界、截断/畸形数据、超大尺寸和普通 PNG/JPEG 回退；复跑预算 probe，并通过 `chafa -f iterm2` 与真机图片交互验证。

## 完整合并验证

在候选源码强制执行：

```sh
./gradlew --offline test lintDebug --rerun-tasks --console=plain
```

| 模块 | Debug | Release |
|---|---:|---:|
| app | 74 | 74 |
| terminal-emulator | 280 | 280 |
| terminal-view | 61 | 61 |
| termux-shared | 20 | 20 |

合计 **870 次，0 失败、0 错误、0 跳过**。新增日志回归覆盖 OFF/NORMAL/DEBUG/VERBOSE 级别、原因堆栈和 null；保留 Print Screen 与 OSC 52 上游回归，并新增 6 项 TIFF 解码/回退/预算测试。

全量任务 **282 项执行，BUILD SUCCESSFUL**。lint 总计 **44 条 Warning、0 错误**；以相同 Maven 版本元数据逐条比较当前 fork 基线，4 个模块均无新增或消失诊断。没有升级依赖或屏蔽 lint。

按现有 `tools/terminal-core/benchmark.py --source <候选目录> --verify` 验证：

- 双宽定位扫描：80/160/320 列仍为 **79/159/319**。
- 同行复制，有/无链接：**0 B/次**。
- 短词取词，1/100/2,000 行：**48 B**，行映射 **1/3/3**。
- 2,000 行 URL：**160,000 UTF-16 单元**，偏移 **158,081**。
- 容量 2,000/50,000 的空屏重排仍只物化 **24 行**；本机分配 **42,160/234,160 B**。

`git diff --check` 通过。自动化验证不替代外接键盘的系统截图行为及设备 TIFF 图片交互验收。本轮未安装工具或 APK。

全量 Gradle 日志、lint 报告、对照元数据、TIFF OOM probe 和性能结果已集中归档到 `/home/lyra/src/_archive/terminal/2026-12-12-termux-audits/evidence/upstream-29e2f153/`；候选 worktree 的测试 XML 见同一归档的 `evidence/snapshot-results/termux-upstream-review-29e2f153/`。未提交的历史候选草稿保存在 `drafts/upstream-review-29e2f153/`，已合入的源码由 Git 保存；重复源码、class 和构建缓存已清理。
