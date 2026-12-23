# 工程

界面行为契约见 [design/interaction-spec.md](design/interaction-spec.md)，范围与验收见 [product.md](product.md)，命令见 [development.md](development.md)。本文件只写实现层的约束与取舍。

## 1. 栈与版本

| 项 | 选择 |
| --- | --- |
| 语言 / UI | Kotlin 2.1.0，Jetpack Compose + 自绘设计系统 `ui/design`（Material 3 只用于表单控件与系统弹层，颜色与字号由应用调色板和 `DsTypography` 派生） |
| 构建 | AGP 8.7.3，Gradle 8.14（wrapper），JDK 17 或 21（字节码目标 17）；`release` 开启 R8 混淆与资源压缩（`app/proguard-rules.pro`） |
| SDK | compileSdk / targetSdk 35，minSdk 26 |
| SSH | JSch 0.2.20，纯 JVM |
| 序列化 | kotlinx.serialization JSON 1.7.3 |
| 存储 | SharedPreferences + Android Keystore AES-GCM |
| 字体 | 随包 Inter（界面）与 JetBrains Mono（终端/代码），SIL OFL，许可证在 `assets/licenses/`；CJK 回退到系统字体 |
| 测试 | JUnit4、coroutines-test；Python unittest / Paramiko |

应用名 Herdly，包名 `dev.herdwatch`。`uxTest` 构建用独立包名 `dev.herdwatch.uxtest`，不覆盖正式应用数据。

## 2. 传输

Herdr bridge 一行一个 JSON 请求，一条 exec 通道处理一次请求，完成后关闭。默认命令经登录 shell 运行，用于恢复非交互 SSH 缺少的 PATH：

```bash
bash -lc 'herdr [--session <name>] remote-api-bridge'
```

自定义命令按配置运行。请求按字符串 `id` 匹配响应，最多跳过 20 行启动输出；RPC 错误转成 `HerdrRpcException`。每个主机一条逻辑客户端，客户端内串行请求。阻塞 SSH 工作放在可取消的执行器任务里：取消断开 session，关闭的客户端不复用。读屏取消只上抛 `CancellationException`，不拆会话。一次请求失败不等于连接坏了：`useHost` 的 `dropDeadSession` 只在 `client.isConnected == false`（socket 真的没了）或主机密钥出错时才关客户端，其余异常原样上抛给调用方。早先任何异常都 `fail()` 掉整个会话，于是"一次读超时"变成"重新握手"，在蜂窝网络下就是用户看到的"连接很不稳定"。主路径不需要主机额外安装 Python、代理或守护进程。

## 3. 数据流与并发

```text
Compose Screen → AppViewModel → HerdRepository
                               ├─ HerdrClient → Herdr bridge
                               ├─ BridgeCodec
                               └─ HostStore → Keystore
AppViewModel → AskParser / ApprovalPolicy / OperationState / AgentCommandCatalog
```

- `gate` 只保护短内存状态转换，不跨网络调用持有；`configGate` 串行化配置持久化事务；每主机独立 Mutex。
- 连接持有客户端身份、配置版本、前后台 generation 的 lease，过期结果不能发布快照、错误或就绪状态。页 generation 与读请求 generation 防止旧异步结果覆盖新页。
- 全量同步用 Semaphore 限 4 个主机任务，单主机 25 秒超时，一台失败不取消其他主机，`refreshing` 在 finally 收尾。
- 写入 RPC 的接受结果与后续刷新分离：刷新失败不把已接受的写入改判为发送失败；所有 mutation 都不自动重试。
- 重连按 `hostId` 去重，一次尝试未结束时的重复点击直接返回。

## 4. 生命周期与同步节奏

- `ProcessLifecycleOwner` ON_START 恢复连接并回到前台节奏；ON_STOP 不关客户端，只置 `visible=false` 并放慢轮询。
- 前台 5 秒同步，后台 20 秒（`HerdRepository.backgroundPollIntervalMillis`），回前台立即刷新一次，手动刷新始终可立即触发。确认没有 `herdr` 桥接的主机（`FailureKind.BRIDGE`）自动降级为纯 SSH 模式，跳过定时桥接轮询，仅在显式点击重检或编辑主机时重新探测。
- 有主机或活跃终端会话时 `ConnectionService`（`connectedDevice` 前台服务）持有进程，通知文案由纯函数 `connectionSummary(RepoState, liveTerminalHostIds, seenMarks)` 生成，锁屏采用 `VISIBILITY_PRIVATE` + 脱敏公开通知，只在文案变化时重发；主机清空且无终端会话时 `stopSelf()`。
- Android 13+ 拒绝 `POST_NOTIFICATIONS` 时服务照常运行，只是通知不可见。
- 失败、断线、返回前台都保留最后快照并标注状态与成功同步时间；加密缓存只保存最新成功快照里真实存在的 agent。终端回滚历史（`PaneHistoryCache`）同样经 `SecretBox` 加密存在 `cacheDir/pane-history`（单会话上限 2MB），不落明文。
- 详情每 3 秒尝试读屏，已有读取时不取消重发；操作记录与草稿按 agent 保存，切页不解除操作锁。草稿与操作记录按 agent 存在 ViewModel 内，支持切页 / 后台 / 旋转；进程死亡后由 `MainActivity.onSaveInstanceState` 存下页面栈编码（`pageTrail()`）与当前草稿，重建时 `restoreTrail(codes, draft)` 逐页回放。草稿必须写回操作存储（`operations.setDraft`），只塞 DetailState 会被第一次同步覆盖。
- 阅读位置按 pane 记在内存 LRU（上限 80，按访问顺序淘汰）：滚动偏移、是否跟随底部、用户手动暂停。TalkBack 触发的自动暂停与用户暂停分开记录。冻结期间状态序号变化标为待同步，读取期间发生变化的证据保持 stale。
- 没有 WorkManager 或 Alarm；唯一常驻是上面那个由连接数决定生死的前台服务。

整机终端另有自己的重连策略（`ui/TerminalController.kt`）：可重试失败按 1 / 2 / 4 / 8 / 16 / 30 秒退避，六次后停下等人处理；`retryDelayMs(attempt, error)` 是纯函数，自动重连不重置计数（否则永远停在第一档）。认证失败、指纹不符、需要动态口令、主机拒绝开 shell（`ShellRefusedException`：账号只允许执行命令或被强制指定命令）都不重试，错误卡按类别给出唯一下一步（重连 / 编辑连接）。重连分隔线只在上一次会话真的产出过内容后才插入，空缓冲不会堆出一墙分隔线。网络恢复回调立刻重试一次并取消已排队的等待；回调注册在应用 Context 上，`AppViewModel.onCleared()` 必须 `terminal.dispose()` 注销。滚动历史 5000 行（`SCROLLBACK_LINES`）。

尚未量化 4G RTT、耗电与大量 agent 的成本；事件订阅应在测量之后决定。

## 5. 身份与排序

BridgeCodec 映射 `blocked → WAITING`、`unknown → UNKNOWN`、`done → REVIEW`、`working → WORKING`、`idle → IDLE`。每个 pane 一行，稳定 key `hostId:paneId`。等待时长由客户端观察同状态持续时间计算，不是服务端排队时间；REVIEW 只代表 Herdr 的 done，没有本地已读游标。

列表按机器分块（`hostQueueBlocks`），机器顺序为待处理数降序 → agent 数 → 分屏数 → 名称，保证刷新不跳格。agent 顺序由 `ui/InboxQueue.kt` 的 `inboxQueue(agents, filter, query)` 决定：WAITING → UNKNOWN → REVIEW → WORKING → IDLE，WAITING 内按等待开始时间升序，其余按状态变化序号降序，同序按名称。搜索不区分大小写，匹配名称、仓库、主机、类型、pane ID、工作区、标签页、cwd；收起搜索框保留 query 与结果。宽屏两栏各自调用同一个 `hostQueueBlocks(..., emitAgents, emitPanes)`，与竖屏一一对应。

## 6. 读屏、解析与发送

`pane.read` 没有宽度参数，`pane.resize` 改的是分屏布局而不是列数（见 `docs/herdr-api-schema.json`），所以远端 pty 永远按它自己的宽度渲染，手机拿到的行可能比屏幕宽得多。`ui/TerminalDump.kt` 因此分两类画：散文行按视口宽度折行（否则右侧内容直接看不见），含制表符框线（`hasBoxDrawing`）的行保持原宽、单行裁剪并可横向平移（`horizontalScroll` 常开），整行都是框线（`isBoxRule`）时当作一条线画出来。早先统一折行会把一条 `──────` 折成三四行、并给每一行加上幻影 `│`。

读取是静默的：终端页显示用 `pane.read(recent, lines, format=ansi, strip_ansi=false)`，保留主机实际渲染的行结构；审批/菜单解析等证据读取仍用 `recent_unwrapped`。`lines` 从 `PANE_READ_LINES = 3000` 起步，上滑到顶按 `historyLines` 翻倍，直到 `truncated=false` 或触到 `MAX_HISTORY_LINES = 48_000`（与 `TerminalGrid.MAX_ROWS = 48_000` 对齐，避免渲染层截掉已取回的尾部）。`ReadSource` 没有历史游标，"更早"只能请求更长的尾部，每次响应都是上一次的超集；所以唯一的天然终点是主机自己说"没有了"，或产品护栏 48k 行。读取失败保留旧原文并标注错误与过期状态；重试按上次成功宽度重发。

两种读法的历史长度不同：终端视图读主机分屏缓冲区（`pane.read`，受主机缓冲限制，最多 48k 行）；对话视图读磁盘上的会话日志尾部（`transcriptBytes` 从 `MAX_TRANSCRIPT_BYTES = 16 * 1024 * 1024` 中从 256KB 翻倍到 16MB）。因此对话页通常能上滑看到比终端页更早的内容。终端渲染（`ui/TerminalCanvas.kt`）只有跟随底部时才用实时 VT 快照；离开底部阅读时用 `detail.text`（含已取回历史）渲染，否则历史会被 22 行的实时快照盖掉。

### 权限模式胶囊只读屏幕底部

`domain/AgentMode.kt` 的 `detectAgentMode(lines)` 从屏幕**最后 8 个非空行**里找程序自己的状态行：`accept edits on` / `plan mode on` / `bypass permissions on`，并且要求该行同时带模式符（`⏵`/`⏸`/`▶`/`⏯`）或 `(shift+tab` 提示，行宽不超过 80。这两条限制都是为了让"提到模式"不等于"处于模式"：`plan mode on` 会出现在正常正文里，而没有标记的短语一律不算。识别不到就是没有胶囊——普通模式不需要第二个标签，读错一个权限状态比不显示更糟。胶囊只读，不做成按钮：那是事实展示，不是控制，把 ⇧Tab 绑在它上面等于在用户只想看一眼的时候替他按了键。

历史读取有三种结局，界面必须能区分：`truncated=false` 是主机真的没有更早的内容（顶部写「这块分屏只保留最近的屏幕内容，更早的已经滚出缓冲区」——那是分屏缓冲区的边界，不是主机丢数据）；主机返回了 `truncated=true` 就继续翻倍；超时或读失败置 `historyFailed`，顶部出现可点的「读取更早内容 / 读取失败，点一下重试」。`historyFrontier` 记住最后一次**真正拿到**的宽度：失败后重试请求的是这个宽度，而不是更大的宽度——失败后继续加宽，放大的正是刚刚超时的那次请求。`TimeoutCancellationException` 也是 `CancellationException`，`loadPane` 必须先捕获它，否则重试提示永远不会出现。

两条渲染路径：整机终端走 `term/VtScreen.kt`（真 VT 解析：备用屏幕、冒号/分号 SGR、CSI 前缀/中间字节校验、括号粘贴、OSC 标题、BEL、统一 CJK/符号宽度表），分屏走 `ui/TerminalDump.kt`（共享 `VtScreen.charWidth` 与冒号 SGR、按列对齐的等宽网格，支持页内搜索高亮与按散文行折行）。`ui/ContrastColor.kt` 把远端假设为浅底终端的墨色提到深底可读。审批证据、复制与核对始终用原始文本；复制整屏只做去 ANSI，不做压缩；Android 13+ 剪贴板写入默认标记 `EXTRA_IS_SENSITIVE`。

终端输入只有一条链路：`ui/TerminalInputView.kt` 是 `onCheckIsTextEditor()` 为真的自定义 View，`InputConnection` 把 IME 的 commit / deleteSurroundingText（UTF-16 与码点两种）/ 方向键译成 PTY 字节，本地只留一份诊断镜像行；会话切换与重连按 generation 丢弃迟到提交。输入类型是 `TYPE_CLASS_TEXT | MULTI_LINE | NO_SUGGESTIONS | TYPE_TEXT_VARIATION_URI`：URI 变体让 MIUI/EMUI 给出拉丁键盘而不是拼音候选，同时避开 `VISIBLE_PASSWORD` 触发的安全键盘黑屏。`⇧Tab`、`⌫`、`PgUp`、`PgDn` 绕过输入框直接发字节（`ESC[Z` / DEL / `ESC[5~` / `ESC[6~`），桥的按键词表没有这些名字。

Agent 分屏的终端视图复用同一个隐藏 `TerminalInputView`，点按屏幕唤起 IME，字节经 `PaneStream` / `pane.send_input` 直写 PTY，没有可见输入框与草稿；shell 分屏同样只有终端视图。只有对话视图有输入框，提交走 prompt（`sendPrompt`），不占用终端输入链路。旧的只读旁观 / 独占输入状态机已删除，进入终端视图即与分屏流建立控制并持有输入所有权。

AskParser 去 ANSI / 控制字符后只解析末尾的连续编号菜单、y/n、Enter/Esc：编号必须从 1 连续开始，菜单后出现新业务输出时不复用旧选项，英文意图按词匹配（避免把 token 当作 ok）。问题与全部选项完整展示。

辅助审批的条件：

1. agent 仍存在且状态为 WAITING / UNKNOWN，主机在线且应用在前台；
2. 已展示并重新读取的证据均完整、非截断；
3. 问题、全部选项、按键与完整屏幕上下文一致；
4. 可用 revision 没有变化，revision 为 0 时仍必须比较完整证据；
5. 发送所选原始按键，不依据按钮标题重新推导。

发送结果区分 RPC 已接受、屏幕变化、未变化、后续读取失败。屏幕未变化不能证明没送到，变化也不能证明任务成功。同一份审批证据禁止重复辅助提交；结果不确定时阻止继续写入，需要刷新、阅读并显式核对后解除。长期授权二次确认，中断始终确认 Ctrl-C。回复草稿只在 RPC 接受后清除同一版本，失败或用户已编辑新草稿时保留。三个发送入口（prompt / keys / input）都过同一个 `canSend` 闸门。

- 进程真的被杀时，不存在能活下来的 socket：重新进入终端会走一次正常建连，而不是展示一个已经死掉的会话。

### 会话属于进程，最多三个

`TerminalSessions`（`app/src/main/java/dev/herdwatch/ui/TerminalSessions.kt`）按 `hostId` 持有会话，进程级单例挂在 `HerdwatchApp` 上，上限 `MAX_SESSIONS = 3`。每个会话是一个真 socket + 一块 VT 屏幕 + 一条回滚缓冲；超出上限时关闭最久没打开的那个。

- **离开页面 ≠ 关会话**：`navigate`/`push`/`back` 只把 `terminalHostId` 置空，socket 继续跑；机器卡片随之变成「回到终端」，点进去是原会话、原屏幕。
- **结束会话是显式动作**：终端右上角菜单最后一项「结束这个会话」（`closeTerminal` → `sessions.close(hostId)`）。没有这一项时，离开页面的唯一结果就是会话永远活着，只剩杀进程一条路。
- **会话列表属于进程状态，不是页面状态**：`TerminalSessions.held` 与 `liveHostIds` 在同一次 `publishLive()` 里更新，所以"能不能回到终端"和"列表里有没有它"永远一致。已结束的会话仍留在列表里（它的回滚还在），直到用户点结束——这也是唯一能单独结束某个会话的地方。
- **通知里的会话数优先于「所有机器离线」**：Herdr 桥全部断开而两个 shell 连着是常见状态（普通 shell 主机本来就没有桥），此时写「所有机器离线」是假话。
- **会话结束要说清是怎么结束的**：`ShellSession.pump` 在流结束时读 `Channel.exitStatus`，抛出 `ShellExitedException(status)`（服务端没给就是 `-1`），与断网产生的 `ShellConnectException` 分开。前者不自动重连（重连等于重建用户刚 `exit` 掉的进程），页面写「会话已结束，退出码 N」；后者才走退避重连。JSch 有些关闭路径只抛 `IOException`，所以判据是「通道已关 + 传输还活着」也算结束。

- 跟随状态（`ui/TerminalDump.kt`）：`follow` 是一个显式意图，`canScrollForward` 只在"没有我们自己的滚动在进行"时才能把它改成 false；用位置反推意图会让内容高于视口的页面一起手就"停止跟随"，停在最老一行。

## 7. 验证

JVM 单元测试 549 个，覆盖 AskParser、BridgeCodec、ApprovalPolicy、ApprovalCopy、OperationState、OperationRpc、HostStore、HostEndpoint、HerdRepository、HerdrClientTransport、ConnectionSummary、KeyboardInteractive、ReadingPause、HistoryLoad、SentMessage、PageStack、PaneStreamPolicy、PaneHistory、PaneHistoryCache、DesignTokens、NeoGlyph、ContrastColor、TextLinks、TerminalDump、TerminalGrid、TerminalInputView、TerminalRetryPolicy、TerminalScreen、DailyWorkflow、AgentCommandCatalog、AgentMode、ModelMenu、MenuAnswer、TerminalProblem、InboxPreview、StructureHelpers、TranscriptParser、VtScreen、UpdateChecker、AttentionAlerts、SeenMarks。

- DailyWorkflow：队列顺序与 pane ID 搜索、收起搜索保留查询、结构返回来源页（含重复打开）、阅读位置离开后重进保留、连接挂起期间重复重连合并。
- Repository：编辑后迟到连接、后台迟到快照、回前台立即刷新、取消清理、慢 / 故障主机隔离、纯 SSH 降级跳过轮询与手动重检、主机锁等待超时、同代刷新合并、离线缓存、已接受写入后的刷新失败、首次 pin 保存失败、密钥变化与逐台信任；用虚拟时间与 `runTest` 的 `backgroundScope`。
- 终端：VT 解析（备用屏幕、256 色 / 真彩 / 冒号 SGR、CSI 私有扩展防污染、2004 括号粘贴、OSC 标题与超链接、宽字符插入/删除、BEL）、重连退避 ladder 与不可重试分类、输入提交的组合串增量与 enter 语义、搜索高亮、链接提取（含成对括号）、分屏输入所有权与历史回溯策略。

Python 模拟桥接测试（43 个）覆盖状态转换、并发 mutation、故障原子性、方法级延迟、聚合状态发布，以及无回复 / 不执行 shell 就关闭传输，含真实 Paramiko socket-pair 传输。JVM 传输测试直接跑 JSch → 回环 Paramiko SSH，验证自身请求超时与外部取消的区别、取消关闭 socket 与新连接恢复、写入已提交但回包丢失且不自动重发、密码单次尝试不误触发多次重试与 pin 不匹配。解释器发现自动探测项目 `.venv/bin/python`（以及 `HERDR_TEST_PYTHON` / `PYTHON` / `python` / `python3`）；本地缺 Paramiko 时显式跳过，CI 通过 `-Dherdly.requireTransportTests=true`（`.github/workflows/ci.yml`）强制失败而非静默跳过。

模拟主机只绑定 loopback，共享状态可重现命令变化、输出不变、接受后读失败、RPC 错误、延迟与多种审批表单；本地 shell 执行必须显式 opt-in，默认 canned 不执行命令。详见 [tools/README.md](../tools/README.md)。

`tools/sandbox.sh` 是验证的唯一入口：`up` 先停正式包、只起测试包（`dev.herdwatch.uxtest`）与回环主机并建 `adb reverse`，`shot` 同时存视图树和截图，`do` 把单个 adb 命令关在同一个守卫里，`down` 只停它自己起的进程与反向端口。理由是两条已经踩过的坑：`am start` 会把之前的前台包（uxtest）拉回前台，让人误以为看到的是正式包；`pkill` 式的清理会误杀不是自己起的 fixture。

状态提醒分三层：`data/SeenMarks.kt` 记录「哪个分屏的第几轮已经看过」（只升不降，进页面时写一次），`data/AttentionAlerts.kt` 决定一次状态变化要不要提醒（被阻塞 / 报错 / 未知一定提醒；只是完成时，只有当前不在看着这一屏才提醒；重连后第一次快照静默种下历史），`data/AppPresence.kt` 是唯一的前台与当前页真相，服务与界面都读它。终端页另解析 OSC 7501（`VtScreen` 的 `VtProgramStatus` / `turn`），有上报才显示状态条，没有就什么都不显示。

尚未覆盖：真实审批端到端、多主机复杂网络竞争、完整 TalkBack、平板 / 横屏、API 26 设备运行、弱网耗电。Lint 检查 minSdk 兼容性，不能替代旧系统运行测试。

### 更新检查的两条路

GitHub 的 REST API 对匿名调用是每小时 60 次/IP。用完之后旧版只会说「GitHub 暂时限流」，用户既装不上也看不出有没有新版。现在先走 API（带 release notes），失败就退到 `github.com/<repo>/releases/latest` 的 302：它没有配额，`Location` 里的 tag 就是版本号，安装包地址按仓库自己的命名拼出来（`Herdly-<version>.apk`），再用 HEAD 确认存在。只有两条都失败才报错。

## 8. 国际化与偏好

- 简体中文（`res/values/`）与英文（`res/values-en/`），`res/xml/locales_config.xml` 声明支持语言。Android 13+ 用 `LocaleManager` 应用级语言，切换靠 `configChanges=locale|layoutDirection` + `key(localeRevision)` 原地重组，不重建 Activity（避免黑屏闪烁）；Android 12 及以下提示跟随系统。
- 非界面层（Repository、SSH、解析器、ViewModel）用 `dev.herdwatch.i18n.Str.get(R.string.x, args)`，provider 在 `HerdwatchApp.onCreate` 安装一次；单元测试用 `TestStrings.install()`。资源与文案规则见 [development.md](development.md)。
- 偏好只有习惯项：语言、主题、终端字号（`data/Preferences.kt`，独立文件 `herdwatch.prefs`，`commit()` 写入，`StateFlow` 暴露，`PreferencesStore.inMemory()` 供测试注入）。动效跟随系统「减少动态效果」，排版节奏由 `DsSpacing` 固定，不做成开关。`HostStore` 只存主机与凭据。

### Host keys, credential store and visibility
- A pin is written only after the user confirms the fingerprint the dialog showed
  (`AppViewModel.trustNewFingerprint`, which also rejects a pending key that changed since it was
  rendered). The connect path never persists a key it merely saw: a host with no pin stays in the
  "needs confirmation" state until someone taps 信任.
- If the Keystore entry is lost, `HostStore` raises `HostStoreUnavailable` instead of deleting the
  stored payload; the repository exposes it as `RepoState.storeError` and the UI tells the reader
  that machine config cannot be read or saved, rather than appearing to work.
- A process recreated without an Activity (service restart) starts hidden, so polling runs at the
  background cadence until ON_START says otherwise. `ConnectionService` runs as a `connectedDevice`
  foreground service (`START_NOT_STICKY`) that stops itself when the last host and terminal session
  disconnect; it is restarted from ON_START and host/terminal changes, not from the background,
  because Android 14 forbids that.

## 9. 对话视图：读会话日志而不是读屏幕

一块分屏有两种读法（见 `docs/product.md` §5），也就是两条互不相干的数据通路：

- 终端视图读 `pane.read` 的渲染结果，渲染进 `TerminalGrid` 的字符网格。
- 对话视图读 agent 自己写在主机上的 JSONL，`HostConnection.execCaptured` 起一条短命的 exec
  通道 `tail -c 256KB` 取尾部，`TranscriptParser` 解析成 `Transcript(turns, source, failure)`。

要点，都是真机踩出来的：

- **按需读，不随页面读。** `loadTranscript()` 只在切到对话视图时触发。每页已有 `pane.read`
  的流，没人看的对话不该再付一次全量读取。
- **`execCaptured(capTail = false)`。** `TranscriptSource` 的命令自己带 `tail -c`；外层再包一次
  `tail` 会把 `find … | tail` 的输出当成文件名。取值路径（`kind = path`）直接读绝对路径；
  Claude Code 只给 id，于是先用 cwd 推出的项目目录快速命中，再用 `find -name <id>.jsonl` 兜底。
- **解析是逐行的、容错的。** 开头的截断行解析失败就丢，不影响后面的整行。不认识的行按类型名单
  跳过（`system`/`attachment`/`queue-operation`/`cost-state`…），只有 `system` 里的斜杠命令例外。
- **谁说的话要分清。** pi 用 `role: toolResult` 写工具结果，Claude Code 用 `tool_result` 块；
  两者都折叠成 `tool = "result"` 的一行，不冒充 agent 的回复。pi 还会为工具结果单独写一条
  `role: user` 的消息——那条如果按用户气泡显示，页面上就会出现用户从没打过的一句
  `Script completed`，所以只含 `tool_result` 的 user 消息按工具输出处理。
- **渲染按手机的宽度来。** `ProseMarkdown` 产出 `ProseBlock`：段落会重新折行（agent 自己的 80 列
  硬换行在手机上会断成碎句），代码块横向滚动不换行，表格整表横向滚动、列宽按内容。
  表格单元格里的 `**粗体**` 标记被剥掉：格子里只有一种字重，留着标记只会让人看见星号。
- **读不到就说读不到。** `Transcript.NO_SESSION` 表示 agent 根本没报告会话文件，另一种失败是
  文件有了但没有能整理成对话的行；`ChatView` 对两者给不同的解释，并且都保留「重新读取」。
  不拿屏幕快照伪造对话。
