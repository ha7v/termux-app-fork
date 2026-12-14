# 终端核心主机对照夹具

对应[开发决策第 6 节](../../docs/decisions/terminal-core-optimization.zh-CN.md)。只使用已有 JDK 17、Python 3 标准库、Android 单测 stub 和 JUnit，不需要 PTY 或网络。B/C/D 的[最终验收记录](../../docs/decisions/terminal-core-bcd-validation.zh-CN.md)及[原始测量汇总](results/2cfeb2c5-vs-16f0698c.json)已随仓库保存。

从仓库根目录执行，输出目录应位于持久存储：

```sh
mkdir -p /home/lyra/tmp/terminal
git worktree add --detach /home/lyra/tmp/terminal/termux-core-baseline-2cfeb2c5 2cfeb2c5
python3 tools/terminal-core/benchmark.py --source /home/lyra/tmp/terminal/termux-core-baseline-2cfeb2c5 --output /home/lyra/tmp/terminal/core-validation/baseline
python3 tools/terminal-core/benchmark.py --verify --output /home/lyra/tmp/terminal/core-validation/candidate
```

`/home/lyra/tmp/terminal/` 位于持久存储，用于工作树和生成产物。验收完成后用 `git worktree remove` 移除基线工作树，将仍需保留的报告、JSON 测量及独立探针集中归档到 `/home/lyra/src/_archive/terminal/`；源码和可复用夹具由 Git 保存。

Gradle 仅导出 `terminal-emulator` 的单测运行时类路径。驱动单独编译指定 checkout 的全部 emulator 生产源码、该版本的 `TerminalTestCase` 和本目录的 Java 夹具。指定源码和工作树不被修改；生成源码、class、Gradle 日志、JVM/提交元数据以及 `results.jsonl` 全部保留在输出目录。

两次独立 JVM 固定使用 `-Xms256m -Xmx256m -XX:+UseSerialGC`。计数 JVM 在复制出的 `TerminalRow.findStartOfColumn()` 主循环注入计数，并在 `TerminalBuffer.externalToInternalRow()` 入口统计行访问；生产代码不包含计数器。吞吐和分配 JVM 使用完全无插桩的 class。`--verify` 检查扫描量不超过行宽的两倍，不对主机耗时设门槛。

- 重排：80×24 空会话，容量 2,000 / 50,000，构造不计入一次 120×24 重排的线程分配；同时断言仍只有 24 个物化行且文本为空。
- 双宽/ASCII：每批 400 行，编码后调用 `append()`；预热 5 批、测 7 批取中位数。双宽计数另在全空行每两列写一个 `界`。
- 同行复制：120 列单宽行，重复 `copyInterval(row, 0, 119, 1)`，预热 3,000 次，测 10,000 次线程分配差。分别测没有链接数组和已有链接数组；`--verify` 要求两者稳态 0 B。
- 局部取词：80×24、容量 2,000，连续写 `tag ` 填满 1 / 100 / 2,000 行，不插入换行。预热 3,000 次后只测一次 `(1, 0)` 的分配，断言词为 `tag`、偏移为 1。`--verify` 要求三种长度分配相同且不超过 128 B，每次至多 4 次行映射。另验证跨 2,000 行的 160,000 UTF-16 单元 URL 完整返回，偏移为 158,081。

线程分配使用 HotSpot `ThreadMXBean`，不是 Android 堆峰值或 RSS。吞吐对照应在相同主机、JVM 设置、低负载下运行，不用于推断设备帧率或功耗。

D 落地时验证：1 / 100 / 2,000 行短词分配由 320 / 29,184 / 496,104 B 降至恒定 48 B；行映射从 2 / 199 / 3,999 次降至 1 / 3 / 3 次。`ScreenBufferTest` 使用旧拼接算法逐格差分，覆盖固定画面与 20 个随机种子；长词、历史边界、代理对、组合字符和 OSC 8 偏移另有显式断言。

B 落地时验证：`TerminalRowTest` 与 `TerminalRowModelFuzzTest` 共 24 项通过；80 / 160 / 320 列定位扫描由 781 / 3,161 / 12,721 降至 79 / 159 / 319。160 列无插桩吞吐为 30.15 → 4.53 ms/批，ASCII 与双宽输入的稳态分配均为 0 B/批。C 落地时验证：同行复制无链接 1,352 → 0 B/次，有链接 1,848 → 0 B/次；穷举全部合法源/目标区间并与隔离源行逐字符写回对比，覆盖三种换行状态、复杂字符、位图、样式、链接和 OSC 133 标记。完整交付数据以后续统一验收记录为准。
