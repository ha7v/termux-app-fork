**OSC 99：Agent 任务完成提醒**

终端现在接收 OSC 99 标题和正文，并显示 Android 系统通知。切到其他应用、其他会话，或 Activity 已销毁但 Termux Service 仍运行时，也可以收到。点击通知回到发出它的会话。

在 **Settings → Termux → Terminal I/O → Terminal notifications** 中配置：

- **Allow terminal notifications**：默认开启。关闭时撤销现有终端提醒，不影响 Service 常驻通知。
- **Silent terminal notifications**：默认关闭。开启后，新提醒不响铃或震动；单条通知也可由程序指定静音。
- **System notification settings**：进入 Android 通知设置，管理系统授权和普通/静音两个渠道。Android 关闭通知时，这里会显示提示。

Android 13 及以上需要通知授权。当前应用 targetSdk 仍为 28，首次授权提示时机由 Android 的兼容策略控制；如果没有收到提醒，使用上述系统设置入口检查。通知声音、勿扰模式及系统对后台进程的管理仍由 Android 决定。

**最简单的提醒**

在运行 agent 的同一个终端输出：

```sh
printf '\033]99;;Agent 已完成，可以回来查看结果了\033\\'
```

默认点击回到来源会话；未显式提供 id 的每条通知独立显示。只在来源会话不可见时提醒：

```sh
printf '\033]99;o=invisible;Agent 已完成\033\\'
```

`o=unfocused` 在来源会话没有键盘焦点时提醒；`o=always` 是默认值。多会话按来源会话判断，不会因为用户正在看会话 A 而屏蔽不可见的会话 B。

标题和正文可以分两块发送，用相同 id 组装：

```sh
printf '\033]99;i=agent-task:d=0;Agent 已完成\033\\'
printf '\033]99;i=agent-task:p=body;测试已通过，请查看改动。\033\\'
```

第一块 `d=0` 表示尚未完成，第二块省略 `d` 即按 `d=1` 完成并显示。之后再次完成一条相同 id 的通知会更新原卡片，并允许再次提醒，不会因为 id 相同就强制静音；已经关闭的卡片则重新创建。同一个 id 在不同会话间互不干扰。单条静音用 Base64 编码的声音名：

```sh
printf '\033]99;s=c2lsZW50;Agent 已完成（静音）\033\\'
```

**在手机上实测**

安装包含本功能的 APK，在上述设置页开启通知并关闭静音，通过系统设置入口确认 Android 允许通知。先在普通 Termux shell 中测试，让输出直接到达终端。

在会话 A 执行下面的命令，三秒内切到其他应用：

```sh
sleep 3
printf '\033]99;i=manual-test:d=0:o=invisible;后台提醒测试\033\\'
printf '\033]99;i=manual-test:p=body;来自会话 A，点击应回到这里。\033\\'
```

这条命令可以反复执行。建议依次检查：

| 场景 | 应看到的结果 |
| --- | --- |
| 切到其他应用 | 收到标题和正文，点击回到会话 A |
| 三秒内切到 Termux 会话 B | 仍收到 A 的提醒，点击回到 A，不停留在 B |
| 始终停在会话 A | 因为指定了 `o=invisible`，这次不显示新通知 |
| 开启 Silent terminal notifications 后切到其他应用 | 新通知仍显示，且不响铃、不震动 |
| 关闭 Allow terminal notifications | 已有终端提醒撤销，再执行也不显示；重新开启后恢复 |
| 保留第一次通知，回到 A 后再次执行并切走 | 同一张卡片更新，并允许再次提醒；实际声音受 Android 渠道、勿扰模式和提醒频率限制影响 |
| 提醒出现后移除来源会话 A | 对应提醒随会话移除，不影响 B |

测试前台显示规则时，先划掉上一轮的通知，避免把旧卡片当成新提醒。锁屏后也可以重试后台场景；需要在勿扰模式关闭、系统普通通知渠道允许声音/震动的条件下判断静音是否正常。

日常运行构建、测试等一次性命令，可以直接接在命令后面。将 `make` 换成实际任务：

```sh
make
task_status=$?
printf '\033]99;i=daily-task:d=0:o=invisible;任务结束\033\\'
printf '\033]99;i=daily-task:p=body;退出码：%s（0 表示成功）\033\\' "$task_status"
```

这样完成时只在来源会话不可见时提醒，点击回到运行任务的会话。首次测试建议先使用上面的三秒示例，确认通知正常后，再接实际 agent 的完成事件。

没有通知时，依次检查应用开关、Android 的应用通知授权和渠道设置，再确认完成输出确实到达该会话。能显示但不响铃时，检查应用静音开关、系统普通渠道声音和勿扰模式；点击进错会话则记录来源/当前会话、是否刚旋屏及复现步骤，这属于路由异常。

**接到 agent 的完成事件**

交互式 agent 一轮任务结束后，进程通常继续运行。将上述 `printf` 放进 agent 的任务完成 hook，或者启用其内置的 OSC 99 通知。单纯等整个 agent 进程退出，无法提醒中间每一轮任务完成。

对于一次性命令，可以在外层脚本中使用：

```sh
agent_command
agent_status=$?
if [ "$agent_status" -eq 0 ]; then
    printf '\033]99;;Agent 已完成\033\\'
else
    printf '\033]99;;Agent 执行失败，请查看终端\033\\'
fi
exit "$agent_status"
```

这里的 `exit` 适用于包装脚本。若手动在现有交互 shell 里试用，只执行 `printf` 即可。输出需要到达 Termux 的终端；被重定向到文件就不会触发。经过 tmux 等复用器时，还需复用器转发 OSC 99。

纯文本 payload 应避免控制字符。包含换行或任意用户文本时，使用 `e=1` Base64 payload；解析器支持在编码前分块，也支持编码流跨块，UTF-8 字符可以跨块。`s` 元数据始终是 Base64，不由 `e` 控制。

**实现与验证**

- 模拟器层独立解析，缺省载荷为标题，只有正文时提升为标题。元数据跨块保留，支持 `p=?` 能力查询和 `p=close` 撤销；只声明已实现的能力。
- `TerminalOutput` / `TerminalSessionClient` 新回调有默认空实现，兼容现有宿主；Activity、Service client 都将通知转发到 Service 持有的控制器。
- 需要聚焦的点击直接使用 Activity PendingIntent，覆盖已有 Activity 的 `onNewIntent()` 和等待 Service 绑定的路径。每次更新替换点击身份，旧点击不会作用于新卡片，激活回报最多一次。
- `a=-focus,report` 使用显式非导出 Receiver，只向来源会话回报；划掉通知不会触发激活回报。回报经现有非阻塞 PTY 队列发送。
- 来源会话已经移除时不新建 shell、不向其他会话回报。会话移除、Service 退出、用户关闭通知开关时清理通知。
- 每会话最多 8 张卡片、总计最多 32 张；模拟器最多保留 32 条未完成消息，每条解码后最多 16 KiB，总有效载荷最多 64 KiB。超限消息在保留的丢弃记录中持续忽略至完成，终端 reset 清空组装状态。id 只允许协议字符集且最多 128 字符。
- 普通渠道可响铃/震动，静音渠道默认关闭声音和震动，另使用兼容层的单条静音标志。保持现有 targetSdk 和配置存储，不引入 enhanced 的输入面板、宏或界面改动。

协议测试通过真实 emulator 输入验证官方例子、分块/元数据、Base64 每个切分点、非法 id、大小预算和 reset。Robolectric 覆盖 API 23/28/33 通知卡片、点击、划掉、静音、开关及会话路由；额外覆盖 Activity 冷热启动、客户端切换和实际设置项持久化。

本轮 `test lintDebug assembleDebug` 通过。Debug 和 Release 各运行 app 113 项、terminal-emulator 295 项、terminal-view 61 项、termux-shared 20 项，共 978 项测试执行，失败、错误和跳过均为 0；各模块 `lintDebug` 无错误，仍有 42 条警告。已生成四种 ABI 及 universal Debug APK。

主机验证不等于真机验收。本轮 ADB 因 fdsan 错误无法启动，尚未实测系统弹出提醒、实际声音/震动和 OEM 后台策略。没有安装或替换设备上的应用。
