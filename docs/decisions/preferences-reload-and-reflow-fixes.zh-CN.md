# 偏好重载竞态与终端重排边界修复

起点：`dev@fdee18c4`。独立验收记录、探针及验证结果已集中归档到 `/home/lyra/src/_archive/terminal/2026-12-12-termux-audits/evidence/acceptance-fdee18c4/`；原工作目录中的重复源码和构建缓存已清理，源码版本由 Git 保留。本文件记录可随仓库交接的原因、修复边界和回归入口。前两批是 `33a95c3f` 的历史记录，最新契约见文末的审计修正。

## 第一批：等待初始偏好加载，再发起重载

### 根因

设置页生命周期用例偶发将刚写入的日志级别 `3` 读成默认值 `1`。`MODE_PRIVATE` 和 `MODE_MULTI_PROCESS` 在 Android `ContextImpl` 中按包名和文件路径命中同一个 `SharedPreferencesImpl`，并不是两份隔离的内存视图；后者只在重新取得对象时发起磁盘变更检测。各 AppSharedPreferences 构造函数连续以两种模式打开同一文件，初次异步加载未结束便可能启动第二次加载。

Android 9 的 `loadFromDisk()` 只在入口锁内检查 `mLoaded`，随后在锁外读取快照，最后重新持锁发布。两个线程都通过入口后，后发布的旧快照可以覆盖较早发布、且已被 Editor 更新的 `mMap`。`commit()` 等待磁盘写入，不会等待另一个已开始的加载线程。这是现有平台路径的真实竞态，不能仅归为 Robolectric 噪声。

用两道 CountDownLatch 暂停两个冷加载：都观察到文件不存在，让第一个完成、提交 `3` 成功、读取到 `3`，最后放行第二个，读取便回到 `1`。这不依赖固定 sleep，也没有更改返回值或放松产品断言。诊断源与结果在持久验收目录的 `PreferencesRaceProbe.java`、`cold-race.log`。

上游依据：

- [Android 9 ContextImpl 缓存及多进程重载](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-9.0.0_r1/core/java/android/app/ContextImpl.java)
- [Android 9 SharedPreferencesImpl 加载与提交](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-9.0.0_r1/core/java/android/app/SharedPreferencesImpl.java)

### 修复

`SharedPreferenceUtils.getPrivateAndMultiProcessSharedPreferences()` 先通过公开的 `getAll()` 等待当前初始加载/重载完成，再请求 MODE_MULTI_PROCESS。此入口串行执行，避免两个调用者同时越过等待点再重复启动重载。返回后原生 SharedPreferences 读写仍负责等待刚发起的单次加载。没有额外缓存、私有 Android API、预置值、重试或定时等待；文件名、模式、提交策略、跨进程刷新保持既有语义。

测试模拟插件明确使用 target SDK 28，避免缺省的 0 意外启用 pre-Honeycomb 的 MODE_PRIVATE 每次打开也重载的兼容分支。单独修正 target SDK 不足以解决两种模式连续打开的根本问题。

### 验证

- 新的受控用例 `SharedPreferenceLoadingTest.reloadWaitsForInitialLoadBeforeOpeningTheSameFileAgain`：暂停真实框架初始加载，只有公开读/编辑才放行，在重载前检查初始加载已经完成。旧实现稳定失败，修复后通过。仅测试影子使用反射和代理，生产代码只使用公开 API。
- `reopeningStillReloadsExternalChangesIntoTheSharedInstance`：模拟外部进程改写独立的测试文件，重新打开仍刷新同一对象。修复后重复 10 次通过。
- 原 `debugPreferencesKeepWorkingAfterActivityRecreation` 用例未删除任何断言，修复后重复 100 次通过。
- 定向 Gradle app 设置测试在 Debug/Release 均通过。两批合并后的全量结果见下节。

## 第二批：把插入边界、写入范围与行背景纳入重排

### 光标：格位置与格后边界是两个不同的锚点

恰好写满 `abcde` 时，显示光标停在末格，`mAboutToAutoWrap` 表示下一次输入已经位于这个格之后。旧重排只映射格坐标，拉宽后把 `X` 写到了 `e` 上。`TerminalBuffer.resize()` 增加包内重载，接收这个边界状态，映射到原字符（包括双宽字符）之后；映射结果恰好位于新行右边界时保留延迟换行，否则成为普通插入列。原公开入口继续映射普通格坐标，其他调用者无需迁移。只改高度时保留已有状态。

回归覆盖扩宽、缩窄、再次扩宽、恰好落在新右边距、宽字后的组合字符、禁用 autowrap、水平边距，以及高度变化。没有把清空 pending-wrap 当成修复。

### 行：字符值不能证明空格是否被写过

`TerminalRow` 用一个独占列上界记录写入范围，并随写字、复制、擦除、行回收维护。这样即使光标移动取消 pending-wrap，也能知道行尾空格已经写过。擦除尾部释放这一范围，完整清空同时记录行背景；重排的临时光标空白、擦除背景不会被回放过程误标成写入文本。

`textEndIndex()` 继续服务复制和取词；新 `reflowEndIndex()` 独立决定需要保留的屏幕单元格范围，包括写入过的空格、不同于行背景的属性、超链接与图片切片。未使用的整段背景另行保留，不用一串假空格来表示；没有物化未用历史槽位。只改高度时，也不会再把写有带属性空格的页脚当成可丢弃的空行。

新回归集中在 `ReflowBoundaryTest`，16 项全部通过；原有同行复制矩阵保留快慢路径对照，真正留下未写入末格以覆盖 WIDE_PADDING，并额外比较写入范围。

两项旧断言随语义修正更新，并补强原因：

- `testResizeWithLineWrappingContinuing` 先前依赖错误的末字格坐标：现在光标映射到 E 之后，再次变成五列时这个光标空格需要一行，滚动掉开头的空行；新断言检查光标及继续输入 F 后仍得到 `AB DEF`。
- `testResizeWithCombiningCharInLastColumn` 不再要求原行未用尾格染成 resize 时当前的 SGR 前景色；已有行保留原背景/前景，新暴露的行仍使用当前 SGR。

### 主机基准

所有 JSONL `printf` 显式使用 `Locale.ROOT`，德语环境的小数点不再变成逗号，阿拉伯语环境也不会把数字本地化。没有更改测量门槛或 Android 产品路径。

## 最终验证

两批最终生产源码与隔离构建目录中的 244 份 Java 文件逐一比对一致。在 Linux/aarch64、已有 JDK 17/Android SDK/Gradle 离线缓存运行：

```sh
./gradlew --offline --console=plain --no-daemon --max-workers=4 \
  -Pandroid.aapt2FromMavenOverride=/home/lyra/Android/Sdk/build-tools/35.0.0/aapt2 \
  --rerun-tasks --continue test lintDebug
```

主机适配仅在外部 init script 对 app host tests 设置 `robolectric.conscryptMode=OFF`，避开该主机缺失的 Conscrypt JNI；无测试筛选、无 lint 屏蔽。未安装工具或 APK。

| 模块 | Debug | Release |
|---|---:|---:|
| app | 60 | 60 |
| terminal-emulator | 268 | 268 |
| terminal-view | 61 | 61 |
| termux-shared | 20 | 20 |

共 **818 次执行，0 失败、0 错误、0 跳过**。lint **0 错误、51 警告**，与修复前 `fdee18c4` 使用同一元数据缓存逐条比较，新增 0、消失 0。`git diff --check` 通过。

其他证据：

- 第一轮独立负对照回放的 15 项新终端用例中，修复前有 9 项明确失败；最终 16 项新回归与全量测试一起通过。
- 独立串流夹具：24 个固定随机种子，每组 300 个 ASCII、空格、双宽字符、代理对和组合字符 token，交错多次改变行列数，每步检查完整逻辑文本，全部保留。
- 原三个验收反例现在分别得到 `abcdeX`、保留背景色 `1` 与 OSC 8 URI、`ABCD 中`。
- 德语 `de_DE`、阿拉伯语 `ar_EG` 各输出 14 条合法 JSON 测量记录，并通过夹具验证。
- B/C/D 门槛不变：80/160/320 列双宽定位扫描 **79/159/319**；有/无链接同行复制 **0 B/次**；1/100/2,000 行短词均 **48 B**、映射次数 **1/3/3**；2,000 行 URL 完整保留 **160,000 UTF-16 单元**与偏移 **158,081**。
- 行新增状态有明确内存代价：本机空屏 24 行重排的线程分配从 41,968/233,968 B 变为 **42,160/234,160 B**（容量 2,000/50,000），各增加 192 B，仍只生成 24 个可见行对象。该 JVM 数字不等于 Android 对象布局，也不用于声称设备帧率、网络延迟或功耗变化。

完整执行日志为外部持久验收目录的 `fixed-full-ci.log`、`fixed-ci-summary.json`；性能为 `bench-fixed/`；根因受控回放为 `cold-race.log`，重复与负对照为 `settings-repeat-summary.log`，随机串流为 `stream-reflow-probe.log`。真机安装及交互验证由维护者进行。

## `33a95c3f` 独立审计后的修正

审计用五个负对照发现：整行复制把物理空格误记成写入文本，导致备用屏插行再缩高时丢内容；从普通插入列回到右边界时，虚构的光标空格卷到下一行，组合重音无法再附到前一个字形；选择性/矩形擦除和未触及物理行尾的 ECH 会把已经擦掉的空格重新纳入文本。

- 行只记录一个逻辑写入前缀和一个空白背景，不记录逐格写入历史。复制、擦除按实际替换的范围更新前缀，未写空白不转成正文；替换半个宽字形时，前缀判断计入整个受影响的字形。整行复制同时传递空白背景，不改变既有换行和语义标记处理。选择性擦除保留受保护单元格，但保护不会让前缀之外的空白变成正文；DECSERA 保留未受保护单元格的视觉属性。普通擦除触及物理行尾时仍清除换行标记。
- 启用 autowrap 时，未续行的写入前缀末尾是一个插入边界；它与显式定位在已写格上不同。重排后若恰在末格之后，恢复延迟换行，不为光标回放一个额外的空格或提前滚屏。测试同时验证随后的普通字符和组合字符。
- 等待偏好加载用 `contains("")` 代替 `getAll()`，避免复制映射；保留串行锁和原生多进程刷新。一个公开调用边界的受控用例分别检出删掉等待和删掉锁；外部文件刷新仍用真实框架。原私有字段反射和加载 shadow 不再用于长期回归，平台根因仍可从 `PreferencesRaceProbe` 复现。

范围未扩大到旧基线已存在的两个问题：宽度改变时末尾被丢弃的空行不保留背景；主屏在非活动期间改尺寸，恢复已保存光标时不保留其 pending-wrap 状态。
