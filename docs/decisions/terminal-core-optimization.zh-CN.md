# 终端核心优化：开发决策与交接

**决策：先固定终端行为，再消除已经证明的重复工作。** B → C → D 已按批实现并通过统一主机验收，A 的契约继续保留。E 是独立的测量课题，不阻塞本轮交付。[本轮提交、测试和前后数据](terminal-core-bcd-validation.zh-CN.md)。用户当前没有体验故障；不按某台手机、某个 SSH 服务或固定数量的后台会话调参。

## 1. 接手时，哪些已经做了？

首次审计的对照版本是 `46f0d3a5`。**本轮开发基线为 `2cfeb2c5`**：它包含 A 的 `c2156c11`（行语义、重排、按需分配和渲染取行）与 `44a0e777`（会话状态及其调用者），两笔都包含回归测试。B、C、D 随后分别落地为 `67bacf0d`、`4be39171`、`16f0698c`；原型数据仍作为历史对照，正式验收数据见上方链接。PTY 输入通知合并、非阻塞写队列和非 ASCII 字形宽度缓存原已存在，不用重做。

| 批次 | 项目 | 交接时的状态 | 下一位执行者的动作 |
|---|---|---|---|
| A | 行尾语义、行回收、重排不丢字、历史行按需分配、渲染取行、会话状态 | 已在 `dev` 提交；对应源码通过全量主机测试，待维护者安装实测 | 核对、保留这组改动及测试，不重复实现 |
| B | 连续双宽字符写入不再反复从行首查列 | 已在 `67bacf0d` 实现只读邻列探测；定位扫描恢复线性 | 保留独立模型回归和计数夹具 |
| C | 普通单宽行内的重叠复制不分配整行快照 | 已在 `4be39171` 接入 A 的行尾语义；有/无链接均 0 B/次 | 保留穷举区间、复杂行和位图回退回归 |
| D | 点击短词只访问这个词涉及的文本 | 已在 `16f0698c` 实现；短词分配和访问不随无关行数增长 | 保留词与 UTF-16 偏移的逐格差分回归 |
| E | 仅光标闪烁时是否需要减少绘制 | 确认会触发遍历，没有设备端成本数据 | 暂缓实现；不能据此承诺帧率或续航收益 |

在正式克隆中运行 `git status --short --branch` 和 `git merge-base --is-ancestor 2cfeb2c5 HEAD`。后者退出码为 0，说明当前历史包含本轮交接基线；不必切回旧提交。若缺少该提交，先与维护者确认。代码、测试、[可重建夹具](../../tools/terminal-core/README.zh-CN.md)和本决策均由 Git 管理，复现步骤见第 6 节，不依赖 `/tmp` 的文件。

## 2. A：后续优化必须守住的行为

下面是 A 的契约和已提交的[模拟器回归用例](../../terminal-emulator/src/test/java/com/termux/terminal)。做 B、C、D 时保留这些可观察行为，不要把旧版缺陷当作需要兼容的行为。

| 谁负责 | 契约 | 已有回归证据 |
|---|---|---|
| [`TerminalRow`](../../terminal-emulator/src/main/java/com/termux/terminal/TerminalRow.java) | 一行区分未软换行、普通软换行、宽字未放下而留下的末格占位。`textEndIndex()` 返回 **UTF-16 排他末端**；绕到下一行时保留实际写入的空格，但占位不属于文本。后来把空格写到占位格，语义也应变成已写入。复用整行重置换行状态，不能把它和局部擦除混为一谈。 | `ScreenBufferTest.testWordAndSelectionDistinguishWrapPaddingFromAWrittenSpace`；`HistoryTest.testRecycledWrappedRowDoesNotJoinUnrelatedLines` |
| [`TerminalBuffer.resize()`](../../terminal-emulator/src/main/java/com/termux/terminal/TerminalBuffer.java) | 光标是随文本重映射的位置，不是文本终点。8 列输出 `abcdef\r` 后拉宽到 9 列仍应有 `abcdef`；5 列下的 `ABCD中` 拉宽不能变成 `ABCD 中`，而真正的 `ABCD 中` 不能丢空格。光标右侧的样式、OSC 8 链接和 OSC 133 标记也不能丢。 | `ResizeTest.testReflowPreservesTextAndStylesToRightOfCursor`、`testReflowDropsOnlyWideWrapPadding`、`testReflowMapsCursorOnPaddingAndInsideWideGlyph`；`SemanticOscTest.testReflowKeepsLinkAndShellMarkersToRightOfCursor` |
| `TerminalBuffer` / [`TerminalRenderer`](../../terminal-view/src/main/java/com/termux/view/TerminalRenderer.java) | 屏幕行和活跃历史行必须存在；尚未用到的历史槽位只占引用。`getRow(externalRow)` 取已有行，不分配、不复制；负号表示历史，`screenRows` 是边界而不是可读行。渲染器不应计算环形下标。仅改高度时保留行；容量变化要用**旧**环的坐标搬引用，不能先改取模基数。 | `ResizeTest.testWidthChangeDoesNotMaterializeUnusedHistory`、`testHeightChangePreservesRowsAcrossWrappedAltRing`；`TerminalTestCase.assertInvariants()` |
| [`TerminalSession`](../../terminal-emulator/src/main/java/com/termux/terminal/TerminalSession.java) 及调用者 | 等待首次布局时既没有子进程，也没有退出。发送输入、粘贴和发信号看 `hasChildProcess()`；移除会话、读取退出状态看 `hasExited()`。旧公开方法 `isRunning()` 仍表示“未退出”，不能直接改成 `pid > 0`。 | `TerminalSessionStateTest.testPendingRunningAndExitedAreDistinct`，以及 app 的会话、工具栏和输入测试 |

A 的分配收益已用本次提交的源码复核：空历史、24 个可见行、80 → 120 列，容量 2,000 时线程分配从 **2.69 MiB → 41 KiB**，容量 50,000 时从 **67.33 MiB → 约 229 KiB**。两种情况下重排后都是 24 个行对象，环仍有配置的容量。验收看行数和内容，不把特定 JVM 的对象头大小写进测试。

## 3. B：把邻列探测和列游标推进分开

**入口：** `TerminalRow.setChar()` → `wideDisplayCharacterStartingAt(columnToSet + 1)` → `findStartOfColumn(columnToSet)`。

顺序写一个双宽字时，需要先知道它会不会覆盖右邻的宽字。当前探测会更新 `(mCachedColumn, mCachedCharIndex)`。接下来查询当前列，缓存已经在目标右侧，只好从行首扫回来。要修的是探测的副作用，不是加大缓存。

**实施。** 保留已有顺序游标。让右邻探测使用局部位置，或封装为保留原游标的只读查询。两项缓存必须成对，且始终指向一个字符的起始列和 UTF-16 起始下标。若探测发现需要递归 `setChar()` 清除旧宽字，必须在**修改文本前**结束探测；不能在修改之后恢复已经失效的下标。无需为每行增加一张列索引表。

**验收。** 在全空的新行上，每两列写一个 `界`；只计 `findStartOfColumn()` 主循环的迭代。已有数据：

| 行宽 | 写入字数 | 基线扫描步数 | 保留游标原型 |
|---:|---:|---:|---:|
| 80 | 40 | 781 | 79 |
| 160 | 80 | 3,161 | 159 |
| 320 | 160 | 12,721 | 319 |

要求这项**定位开销**随列数线性增长；表中原型值是参照，不是限定实现的魔数。它不证明所有字符搬移也变成线性。用 [`TerminalRowModelFuzzTest`](../../terminal-emulator/src/test/java/com/termux/terminal/TerminalRowModelFuzzTest.java) 的独立单元格模型守住随机倒退查询、代理对、组合字符、覆盖宽字两半和 `clear()` 后的行为。对照普通 ASCII 路径，不为优化双宽字引入逐字符分配。

## 4. C：只给语义等价的同行复制走快路径

**入口：** `TerminalEmulator` 的插入/删除字符（CSI `@` / `P`）→ `TerminalBuffer.blockCopy()` → `TerminalRow.copyInterval()`。源、目标是同一行时，旧实现先克隆整行文本、样式以及可选的链接 ID，然后逐字符写回。

**实施。** 首版只处理同一行，且行上两个保守标志 `mHasNonOneWidthOrSurrogateChars`、`mHasTerminalBitmap` 均为假。此时每个显示列恰好对应一个 UTF-16 单元，可以用支持重叠的 `System.arraycopy` 搬运 `[sourceX1, sourceX2)`。`mText` 和 `mStyle` 一起搬；有 `mHyperlinkIds` 时也一起搬，没有则不分配。复杂行、位图和跨行复制继续走既有实现。不改变行级 OSC 133 标记的含义。

**原型不能照抄的地方：** 它早于 A 的行尾改动。逐格 `setChar()` 会把被写入的 `WIDE_PADDING` 变成普通软换行，直接数组复制不会。首版可把**非空目标区间覆盖该占位格**的情形留给旧路径，或复用行内的“这段已被写入”逻辑；不要让 buffer 或 renderer 去维护它。零长度区间不能改变行尾状态。

**验收。** 覆盖左移/右移重叠、单格和空区间、有/无 OSC 8、末格占位被写成空格，以及复杂行和位图回退。用隔离的源行快照作测试参照，同时断言文本、每列样式、链接 ID 和复制出的逻辑文本；不能只比屏幕字符。120 列普通 ASCII 行的同行搬移，基线 **1,352 B/次**，原型 **0 B/次**，A 的交接基线仍是 **1,352 B/次**。目标是常规路径稳态无分配，不要求复杂路径也为零。

## 5. D：按词边界访问，而不是先拼出逻辑行

**入口：** [`TermuxTerminalViewClient.extractUrlAt()`](../../app/src/main/java/com/termux/app/terminal/TermuxTerminalViewClient.java) 先查 OSC 8，未命中才调用 `TerminalBuffer.getWordAtLocation(x, y, outOffsetInWord)`。保持这个优先级。这次优化的是文本访问，不是换一个 URL 解析器。

**实施。** 从点击的逻辑行开始，用 `findStartOfColumn(x)` 把格映到 UTF-16 下标，用 `textEndIndex()` 排除行尾占位。从命中点分别向左、右寻找现有的分隔符 **ASCII 空格 `' '`**。只有走到行界而词还没结束，才按 `isRowJoinedWithNext()` 的既有规则访问邻行：既包括软换行，也包括未软换行但行内最后一个已用 UTF-16 单元非空格的情况。允许向上越过第 0 行进入活跃历史，但不越过历史头。

词在一行内时直接截取命中区间；跨行时记住起止行和下标，按正序拼接必要片段一次，避免反复头插。不要设置任意词长上限。越界、点在空格、点在被省略的占位上均返回 `""`。仅当输出数组非空且至少有一个元素时写入偏移；未命中写 `-1`。有效偏移是**词内 UTF-16 下标**，不是显示列或码点序号；点在双宽字右半格和左半格应指向同一字符。

**验收。** 扩展 `ScreenBufferTest`、`SemanticOscTest`：同一短词两侧有大量无关文本、真正跨多行的长 URL、历史/屏幕边界、硬换行与满行、连续空格、宽字占位、代理对和组合字符。测试端可以保留旧“拼整行再取词”算法作差分参照，同一画面逐格比对**词和偏移**。80 列里点中 `tag` 的第 2 个字符，逻辑行占 1 / 100 / 2,000 个物理行时，历史测量的基线分别分配 **320 / 29,184 / 496,128 B**；本轮最终对照为 **320 / 29,160 / 496,104 → 48 / 48 / 48 B**（JIT 临时对象消除会带来小幅字节差异）。固定短词的行映射降至 1 / 3 / 3 次；词本身跨 2,000 行时仍完整返回。

## 6. 可重建的基准夹具

使用 JDK 17、项目已有的 Android 单测 stub 与 JUnit；用 `TerminalTestCase.MockTerminalOutput` 创建模拟器即可，不需要 PTY、网络或真实 SSH 会话。把可复用的夹具或等价的复现步骤随对应批次交付；需要安装新工具时先征得维护者同意。

| 测什么 | 固定输入和计量方法 |
|---|---|
| 重排分配 | 新建 80×24 空会话，容量分别设为 2,000 / 50,000；仅对一次 `resize(120, 24, …)` 前后取当前线程已分配字节差，再数非空行对象。不要把构造会话算进去。 |
| 双宽写入 | 计数夹具对 80 / 160 / 320 列分别执行 `for (c = 0; c < width; c += 2) row.setChar(c, '界', style)`。吞吐另用**无插桩**构建：一批 400 行，每行 `width/2` 个 `界` 加 `\r\n`，编码好再调用 `append()`；预热 5 批，测 7 批取中位数。160 列时基线为 28.5–33.7 ms/批，原型为 5.4–5.6 ms/批（两次独立 JVM 的中位数范围）。 |
| 同行复制 | 120 列单宽行，重复 `row.copyInterval(row, 0, 119, 1)`；预热 3,000 次，测 10,000 次的线程分配差，除以操作数。链接、样式和左右重叠的正确性另测。 |
| 局部取词 | 80×24、容量 2,000。连续输出 `"tag "`，每 20 次恰好一行，**不插换行**；分别填满 1 / 100 / 2,000 行。预热后点 `(1, 0)`，断言返回 `tag`、偏移 `1`，只测单次取词的分配。 |

分配数据来自主机 HotSpot `ThreadMXBean` 的线程累计分配差，**不是 RSS 或 Android 堆峰值**。扫描计数只放测试夹具，不给生产热路径常驻计数器。时间只作对照，不把某台机器的毫秒数写成 CI 硬门槛。这些实验均不能推导 SSH 端到端延迟、真机帧率或整机功耗。

## 7. 分批、统一验收与交付

1. **以已提交的 A 为起点，分别交付 B、C、D。** 每批包含对应测试，保持可独立审查、可回退；C、D 依赖 A 的行尾规则。不要把 PTY 线程、输入协议、手势或渲染重写搭载到这些提交里。
2. **改完统一跑全量。** 与[仓库 CI](../../.github/workflows/run_tests.yml)相同，从根目录执行 `./gradlew test lintDebug`；缓存齐全可加 `--offline`，最终确认可用 `--rerun-tasks`。检查四个模块的 Debug、Release 单测，无新增失败、错误或跳过；检查 lint 无错误、无本改动引入的警告，最后跑 `git diff --check`。再以相同输入和 JVM 设置对比第 6 节夹具。
3. **失败先定位，再回退复测。** 留下用例名、变体、第一处异常、失败输入或随机种子。在独立基线副本跑同一用例：基线也失败，先诊断夹具；仅新代码失败，隔离到对应批次，修正或只回退该批，定向复测后再跑全量。不得靠跳过用例、放宽语义断言或重置整个工作树换绿。
4. **交付门槛。** A 的语义无退化；B 的列定位恢复线性；C 的普通同行复制稳态无分配；D 的短词分配与无关历史长度脱钩，词和偏移保持一致。记录测试总数、lint 结果、前后指标及未测项。这是后续优化的完成门槛，推送 A 作为开发基线不代表 B、C、D 已经完成。按维护者授权推送，不强推。维护者自行用 `./gradlew :app:assembleDebug` 重新打包并安装，不用旧 APK 代替验收。

**本轮 B/C/D 已统一通过：** 每个构建变体 `app` 56、`terminal-emulator` 252、`terminal-view` 61、`termux-shared` 20，共 389 项；Debug + Release 为 **778 次，0 失败、0 错误、0 跳过**。`lintDebug` 为 0 错误、65 个既有警告，独立 `2cfeb2c5` 基线使用相同 Maven 版本元数据后逐条一致。夹具全部达到 B/C/D 门槛，详见[正式验收记录](terminal-core-bcd-validation.zh-CN.md)。

**历史 A 绿色结果：** 每个构建变体 `app` 56、`terminal-emulator` 241、`terminal-view` 61、`termux-shared` 20，共 378 项；Debug + Release 为 **756 次，0 失败、0 错误、0 跳过**。`lintDebug` 为 0 错误、61 个警告。Linux ARM64 上曾有 44 项 app 测试报 `ShadowActivityThread.reset: ActivityThread not set`；旧基线复现后定位到主机缺少可选的 Conscrypt JNI。仅在临时 app 测试 runner 设置 `robolectric.conscryptMode=OFF` 后重新跑全量通过，不要把该主机设置写入产品配置，也不要把旧报告当作新版本测试结果。

**维护者上机重点：** 光标移到有文字的行中间再旋屏，检查右侧中文、链接和复制文本；在 tmux/编辑器里滚动后收放键盘，检查底行与光标；试一次行内插删和跨屏点击长链接。它们是功能验收，不是要求针对某一种设备调参。

## 8. E 的启动条件：先测绘制，再决定是否做缓存

[`TerminalView.TerminalCursorBlinkerRunnable`](../../terminal-view/src/main/java/com/termux/view/TerminalView.java) 会请求重绘，`TerminalRenderer.render()` 会遍历可见行列。已知的是调用路径，不是它占了多少帧预算。若要另开此项，在同一台设备上固定字体、窗口、亮度和刷新率，对照静止页面光标开/关，记录主线程绘制时间、重绘次数和慢帧；没有能耗测量就不报省电百分比。

只有设备数据表明这项成本值得，才讨论按行复用绘制结果，并列出旧/新光标行、选择区、滚动和行复用、字体/尺寸、配色、位图变化的失效规则。若画面没有可测问题，或无法可靠保证这些规则，**保留现有实现就是正确结论**。
