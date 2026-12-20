# ZeroInput 全仓代码审核报告

后续核查、代码修复和验证结果见 [2026-11-24 审核复核](2026-11-24-code-audit-follow-up.md)。本文件保留原审核结论与建议。

| 项目 | 内容 |
| --- | --- |
| 报告日期 | 2026-11-24 |
| 审核对象 | `K:\zeroInput` 工作区当前源码（无 Git 元数据，按文件系统快照审核） |
| 审核范围 | 12 个 Gradle 模块、2444 个 Kotlin 文件、约 25.9 万非空行 |
| 审核方式 | 逐文件静态阅读 + 调用链追踪 + 已有单元测试结果聚合；以 `AGENTS.md`、`docs/architecture.md`、`docs/threat-model.md` 与相关 ADR 为判定基准 |
| 结论 | 未发现可直接导致密钥/正文外泄的漏洞；发现 **P1 缺陷 2 项、P2 缺陷 13 项、P3 缺陷 15 项**，另有 34 条待复核线索 |
| 验证状态 | 单元测试 2377 例 / 0 失败 / 4 跳过（读取既有 `build/test-results` 聚合，本次未重跑）；**未**运行 `lintDebug`、`assembleDebug/Release`、仪器测试、真机与性能采样 |

---

## 1. 审核范围与方法

### 1.1 规模与结构

| 模块 | 角色 | 本次关注点 |
| --- | --- | --- |
| `app` | Android 组件、组合根、生命周期编排 | `ZeroInputService`、AI 工作台与设备代理、隐写工作区、剪贴板守卫 |
| `ime-core` | 会话状态机、命令处理、隐私策略 | `InputSessionController` 提交/冻结/异步代次 |
| `ime-ui` | 键盘、候选、面板 | 测量/布局、弹窗、触控与可访问性 |
| `user-data` | 加密词库、emoji、剪贴板库、AI 上下文库 | 序列化容量、解密粒度、索引维护 |
| `security` | Keystore、认证授权、加密文件、隐写信封 | 文件协议、异常分类、授权绑定 |
| `language-pack` | 语言包解析与安装、公开词典 | 状态文件容错、损坏隔离 |
| `engine-*` / `model-scoring` / `ai-api` | 引擎与模型适配 | 契约边界、降级路径 |

最大源文件（非空行）：`app/src/main/kotlin/dev/zeroinput/ime/ZeroInputService.kt` 2244、`ime-ui/src/main/kotlin/dev/zeroinput/ime/ui/ZeroInputView.kt` 1487、`ime-core/src/main/kotlin/dev/zeroinput/ime/core/InputSessionController.kt` 988、`app/src/main/kotlin/dev/zeroinput/ime/textstego/StegoWorkspace.kt` 925、`ime-ui/src/main/kotlin/dev/zeroinput/ime/ui/AiWorkbenchPanelView.kt` 809。

### 1.2 方法

1. 以「数据能否离开设备」「隐私策略能否被绕过」「用户数据能否被写坏/读不回」为第一优先级通读安全边界与仓库层。
2. 对每个可疑点追到调用方与被调用方，确认是否可达（可达性优先于理论缺陷）。
3. 对子审核给出的候选问题做二次复核，**剔除误报**（见第 7 节），仅保留可引用具体代码行的问题。
4. 未能在静态阅读中确证的线索单列附录 B，不混入缺陷清单。

### 1.3 严重级别

| 级别 | 定义 |
| --- | --- |
| **P1 严重** | 用户数据不可恢复丢失、核心输入功能整体不可用，且无自愈或绕过路径 |
| **P2 高** | 明确的隐私/安全边界偏差、常见操作下的输入丢失或功能静默失效、可被外部输入触发的崩溃 |
| **P3 中/低** | 边界条件缺陷、性能与写放大、错误分类不当、可维护性与规范偏差 |

---

## 2. 结论摘要

| 级别 | 数量 | 主要集中模块 |
| --- | --- | --- |
| P1 | 2 | `user-data`（AI 上下文库）、`ime-core`（提交冻结） |
| P2 | 13 | `app`（服务生命周期、剪贴板守卫、隐写粘贴、设备代理）、`user-data`、`language-pack`、`ime-ui` |
| P3 | 15 | 提交路径一致性、异常分类、性能、文件规模、密钥首次创建竞态、悬浮提醒时序 |

总体判断：

- **隐私与加密实现质量较高**。14 个独立密钥别名、随机 IV、AAD 与文件名绑定、`noBackupFilesDir`、一次性授权 30 秒上限、原子写入协议均实现正确；未发现明文落盘、日志泄漏、系统剪贴板越权读取或 AI 读取个人数据的路径。
- **主要风险在「状态无法自愈」与「写入/读取约束不对称」**：AI 上下文库可写出自己读不回的文件；提交被拒后键盘进入无出口的冻结；词库字节上限与条目上限互相矛盾导致学习静默失效；公开词典任一 blob 缺失即整批不可见。这类问题的共同点是**失败后没有恢复路径**。
- **规范偏差集中在边界一致性**：7 处裸 `commitText` 绕过统一提交端口、隐写系统粘贴接受 `text/html`、设备代理策略层与执行层对可编辑元素的判定不一致。

---

## 3. P1 缺陷

### ZI-001 AI 上下文库/技能库写入无数量上限，超限后整库永久不可读

- **位置**：`user-data/src/main/kotlin/dev/zeroinput/userdata/AiContextLibraryRepository.kt:22-30`、`user-data/src/main/kotlin/dev/zeroinput/userdata/AiContextLibraryFormat.kt:34-35,85`、`user-data/src/main/kotlin/dev/zeroinput/userdata/AiSkillRepository.kt:29,42-47,60`、`user-data/src/main/kotlin/dev/zeroinput/userdata/AiConnectionRepository.kt:29,43-48`、`app/src/main/kotlin/dev/zeroinput/ime/ai/AiContextLibraryDialog.kt:167,177`
- **现象**：写入路径只校验 `revision` 与总字节预算，**不校验条目数量**；读取路径用 `array(reader, 32)` / `array(reader, 128)`，其内部 `require(values.size < limit)`。当角色数达到 33、记忆数达到 129、技能超过 32/16、连接数达到 8 时，写入成功，但下次读取抛 `IllegalStateException("Context library is invalid")`；由于 `write()` 先 `read()`，写入也会失败。UI 唯一的出路是 `clear()`，即**全部角色与记忆丢失**。
- **证据**：`AiContextLibraryFormat.kt:85` `require(values.size < limit)` 位于解码循环入口；`AiContextLibraryRepository.kt:22-30` 的 `write()` 仅 `check(revision == expected)` 后加密落盘，无数量断言；`AiContextLibraryDialog.kt:167,177` 的「添加角色 / 添加记忆」无上限判断。
- **影响**：本地用户数据不可恢复丢失；且触发方式是正常 UI 操作，无任何告警。
- **修复建议**：把上限提为领域层单一常量（`AiContextLimits.MAX_ROLES/MAX_MEMORIES`），`write()` 前用同一常量 fail-closed 拒绝；解码遇超限时截断到上限并累计丢弃计数，而不是整库拒绝；UI 达上限时禁用添加并说明原因。
- **回归测试**：写入 `limit+1` 条被拒且库仍可读；手工构造 `limit+1` 条编码 → 读取截断并保留前 `limit` 条；技能/连接库同样覆盖。

### ZI-002 提交被拒后键盘冻结：按键被吞且无任何恢复入口

- **位置**：`ime-core/src/main/kotlin/dev/zeroinput/ime/core/InputSessionController.kt:143,998-1014,1016-1022`、`ime-ui/src/main/kotlin/dev/zeroinput/ime/ui/CommitFailureNotice.kt`（全文 27 行）
- **现象**：`commitText` 返回 `REJECTED`/`UNKNOWN` 时保留 `pendingCommit`。此后 `handle()` 只在三种情况下前进——Backspace 走 `reset()`；Space/Enter/SelectCandidate(0) 且结果恰为 `REJECTED` 时重试；其余命令走 `else -> publishPendingCommit()` 并 `return true`。结果是**所有按键被消费但没有任何可见效果**。`UNKNOWN` 更糟：连空格/回车都不重试。UI 侧只有 Toast（`commit_rejected`/`commit_uncertain`），没有「重试 / 放弃」按钮。
- **证据**：`InputSessionController.kt:143` `if (handlePendingCommit(command)) return`；`999-1013` 的 `when` 分支；`1016-1022` 仅重发状态快照。
- **影响**：编辑器一旦拒绝提交（只读区域、输入法被禁用、`commitText` 返回 false 的 WebView/输入框），键盘进入「看似死机」状态，用户只能退格或切换输入法；期间所有输入丢失。
- **修复建议**：为冻结态发布可交互状态（候选条显示「无法提交，重试 / 放弃」），暴露 `cancelPendingCommit()`；`UNKNOWN` 允许显式重试；连续 N 次失败或超过 5 秒自动 `reset()` 并提示；`publishPendingCommit()` 不应返回 `true` 吞掉非编辑类按键。
- **回归测试**：注入 `REJECTED` → Backspace 恢复；注入 `UNKNOWN` → 断言空格触发重试而非吞键；连续失败触发自动复位。

---

## 4. P2 缺陷

### ZI-003 `onStartInput` 无条件结束会话，`restarting` 时丢失未提交组合

- **位置**：`app/src/main/kotlin/dev/zeroinput/ime/ZeroInputService.kt:466-499,2095-2128`、`ime-core/src/main/kotlin/dev/zeroinput/ime/core/InputSessionController.kt:370-378`
- **现象**：先算出 `preserveKeyboardPage = restarting && activeSession != null && activeSession?.packageName == attribute.packageName`，随后仍**无条件** `endInputSession(reset = false)` → `controller.close()` → `connection.clearComposingText()`，引擎被关闭。`preserveKeyboardPage` 只保留 UI 页码。
- **影响**：同编辑器 `restartInput`（应用内焦点切换、配置变化、部分应用在文本变化后主动重启输入）时，正在输入的拼音被清空，用户看到已键入内容消失；引擎重建带来首键延迟。
- **修复建议**：`restarting` 且包名与连接均未变时保留会话，只刷新 `EditorInfo` 与隐私策略并重新求值；仅在包名/编辑器变化或连接失效时结束会话。
- **回归测试**：`restarting=true` + 同编辑器 + 有组合 → 断言组合仍在、候选可用、引擎未被 close。

### ZI-004 隐写系统粘贴接受 `text/html`，超出批准边界

- **位置**：`app/src/main/kotlin/dev/zeroinput/ime/textstego/StegoSystemPaste.kt:18`
- **现象**：`if (!clip.description.hasMimeType("text/plain") && !clip.description.hasMimeType("text/html")) return null`，随后取 `item.text`。其他导入入口（`ClipboardImportText`）只接受纯文本。
- **影响**：`AGENTS.md` §3.2 与已批准范围为「有界纯文本」；`item.text` 对仅含 HTML 的条目返回标记源码，粘贴到「待解密文本」字段会得到含标签的垃圾串，掩盖真实载荷；同时给未审阅的富文本路径开了口子。
- **修复建议**：仅接受 `text/plain`；若要兼容 html-only 分享，先做显式 HTML→纯文本转换并在 UI 标注，否则拒绝。
- **回归测试**：仅 `text/html` 的 `ClipData` → 返回 `null`。

### ZI-005 剪贴板守卫注册失败时吞掉 `FAILED` 状态，UI 显示「监听中」但实际未生效

- **位置**：`app/src/main/kotlin/dev/zeroinput/ime/clipboardguard/ClipboardGuardRuntime.kt:263-272,278-287`
- **现象**：`enqueue` 的 `catch (failure: Throwable)` 内调用 `detachPlatform()`，其实现为 `recoverable { unregisterDefaultImeObserver(...) }.getOrThrow()`。该调用抛出时，`publish(FAILED)` 被跳过，而此前 `lease` 已 `revision.incrementAndGet()`，状态机停在旧态。
- **影响**：误复制防护（隐私缓解功能）静默失效而界面仍显示开启，用户据此作出错误的安全判断。
- **修复建议**：`detachPlatform()` 内部收敛异常、不抛出；`catch` 中**先** `publish(FAILED, 原因)` 再清理；把「UI 状态 == 实际注册状态」作为不变量并用测试守护。
- **回归测试**：注入 `unregister` 抛异常 → 断言状态为 `FAILED` 且 UI 收到通知。

### ZI-006 剪贴板守卫在队列满时于主线程直接变更状态机

- **位置**：`app/src/main/kotlin/dev/zeroinput/ime/clipboardguard/ClipboardGuardRuntime.kt:220-232`
- **现象**：队列满的兜底路径在调用线程（通常是主线程）直接 `session?.changed()` / `publish(...)`，与 `session` 只由单线程执行器持有的假设冲突。
- **影响**：状态撕裂、重复发布、`revision` 乱序；在低内存或高频复制场景下行为不确定。
- **修复建议**：所有状态变更只经执行器；队列满时丢弃事件并记录计数（可观测），或 `execute` 一个最小任务而非直接调用。
- **回归测试**：并发灌满队列 → 断言状态单调、无并发进入 `session`。

### ZI-007 AI 请求历史未归一化，Anthropic 适配器可发出非法序列

- **位置**：`app/src/main/kotlin/dev/zeroinput/ime/ai/AiRequestEncoder.kt:11-24`、`app/src/main/kotlin/dev/zeroinput/ime/ai/AiContextSelection.kt:15`
- **现象**：历史按 `message(it.role.name.lowercase(), it.content)` 原样输出，不保证首条为 `user`、不合并连续同角色。`history()` 为 `state.messages.filterIndexed { index, _ -> index in state.selectedHistory }`，用户可勾选任意子集，从而产生 `[assistant, user, user]` 或首条 `assistant`。
- **影响**：Anthropic Messages 要求首条为 `user` 且角色交替，违规直接 400；用户只看到「请求失败」，无从修复。
- **修复建议**：编码前归一化——丢弃前导 `assistant`、合并相邻同角色（`\n\n` 连接）、必要时插入占位 `user`；对 OpenAI 兼容路径保持原样但同样做裁剪。
- **回归测试**：参数化覆盖 6 种历史形态（首条 assistant、连续同角色、空历史、仅 assistant 等）。

### ZI-008 设备代理参数解析无深度限制，可被 `StackOverflowError` 打崩进程

- **位置**：`app/src/main/kotlin/dev/zeroinput/ime/ai/device/DeviceAgentProtocolCodec.kt:360`（`val value = JSONObject(arguments)`）、`:54`（长度按字符）
- **现象**：模型返回的 `arguments` 字符串被 `org.json` 直接递归解析，解析前没有嵌套深度或字节长度限制；超深嵌套会抛 `StackOverflowError`，它是 `Error`，不会被 `catch (Exception)` 捕获。
- **影响**：恶意或被诱导的模型输出可在设备代理任务中使 IME 进程崩溃；用户侧表现为输入法突然消失。
- **修复建议**：解析前做有界预检（字节长度 + `{`/`[` 计数 + 最大深度扫描），或改用有界解析器；在最外层边界捕获 `Throwable` 并转换为 `JsonError`。
- **回归测试**：10k 层嵌套参数 → 返回解析错误而不是崩溃。

### ZI-009 设备代理「可输入元素」判定在策略层与执行层不一致

- **位置**：`app/src/main/kotlin/dev/zeroinput/ime/ai/device/DeviceAgentPolicyEvaluator.kt:109-118`、`app/src/main/kotlin/dev/zeroinput/ime/ai/device/DeviceAgentAccessibilityService.kt:738-753`
- **现象**：策略层 `"input_text" -> element.editable`；执行层 `if (node.inputType == 0) return node.isEditable`，`inputType` 非 0 时只对 `TEXT` 类排除邮箱/URI/密码变体，其余类型（`PHONE`/`DATETIME`/`NUMBER`）返回 `isEditable = true`。
- **影响**：审批文案与实际动作语义不一致；某些元素策略允许但执行永远失败（或被反复重试），任务表现为「元素不可用」。
- **修复建议**：抽出单一 `isTextInputTarget(node)`，两层共用；显式白名单 `InputType.TYPE_CLASS_TEXT` 且排除敏感变体，其他一律 false。
- **回归测试**：表格驱动 phone/datetime/number/password/email → 两层判定一致。

### ZI-010 用户词库字节上限与条目上限互相矛盾，满载后学习静默失效并持续全量序列化

- **位置**：`user-data/src/main/kotlin/dev/zeroinput/userdata/UserLexiconRepository.kt:348-367,176-201`、`user-data/src/main/kotlin/dev/zeroinput/userdata/UserLexiconFormat.kt:15-19`、`ime-core/src/main/kotlin/dev/zeroinput/ime/core/InputSessionController.kt:651-661`
- **现象**：`persist()` 先完整序列化，再判断 `bytes.size > MAX_IMPORT_BYTES`（5 MiB）。容量上限则是 20 000 条 × 128 字符：JSON 每条固定开销约 110 字节（36 字符 UUID + 6 个字段名 + 数字），剩余预算按平均词条长度摊分只有约 262 字节。常见的 2–8 字中文词（约 130 字节/条）不会触顶，但**长词组、整句学习或中英混排**可轻易超过该平均值——例如 128 个 CJK 字符的 value 加长 shortcut 时单条约 700 字节，约 7.5k 条即写满 5 MiB。此后每次 `learn()` 都先全量序列化、再抛 `CAPACITY_EXCEEDED`，被上游 `recoverable { }.onFailure { learningFailureCount++ }` 吞掉。
- **影响**：长词组的重度用户会在条目数远未达 20 000 时突然「学了不生效」，且无任何提示；此后每次按键触发一次整库序列化再失败，与 `AGENTS.md` §6 热路径要求冲突。
- **修复建议**：用同一常量表达两条上限并在写入前预测；超限时按 LRU 淘汰最旧条目而不是整次失败；把「容量已满」暴露为设置页可观察状态并提供清理入口；不要在热路径静默失败。
- **回归测试**：20 000 条短词写入仍成功；构造平均 300 字节以上的词条触顶时断言淘汰最旧并成功；断言「容量已满」在 UI 可见。

### ZI-011 安全剪贴板 `read(id)` 每次解密整库并返回不可擦除 `String`

- **位置**：`user-data/src/main/kotlin/dev/zeroinput/userdata/SecureClipboardVault.kt:49-61,58,63-79`
- **现象**：`read()` 先 `require(grant.consume())`，随后 `load().firstOrNull { ... }?.value`——把最多 100 条 × 8192 字符的整库解密成 `String` 再取一条；`metadata()` 在锁内对每条草稿调用 `draftLength`（每条一次 Keystore 解密）。
- **影响**：与 `docs/adr/0002-private-clipboard.md` 的「按需解密、缩短明文生命周期」不符：每次粘贴都把整库明文搬进堆且无法清零；管理页刷新触发上百次 Keystore 操作，后台耗时明显。
- **修复建议**：用独立索引文件记录 `(id, 长度, 时间, 标签摘要)`，正文按条目单独加密；`read(id)` 只解密目标条目的 `ByteArray` 并用后清零；`metadata()` 读索引而非解密。
- **回归测试**：100 条库 `read(1)` → 断言仅解密 1 次（注入计数器）；断言返回缓冲已填充 0。

### ZI-012 公开词典状态文件解析无容错，单条损坏导致整批词典不可用且无法在 UI 删除

- **位置**：`language-pack/src/main/kotlin/dev/zeroinput/languagepack/PublicDictionaryStore.kt:28,30-36,41-74,94,33,147-174`
- **现象**：`readState()` 直接 `JSONArray(String(bytes))` 并多处 `require`，无 `try/catch`；`list()`/`enabledFiles()`/`install()` 全部经过它；`single { it.id == id }` 在条目缺失时抛 `NoSuchElementException`；`enabledFiles()` 对每条 `require(file.isFile && length && sha256)`。
- **影响**：用户清理一次缓存、下载中断或外部工具删掉一个 blob，整批已安装词典即不可用，且因列表本身读取失败而无法在设置页删除；异常直接冒到设置界面。
- **修复建议**：`readState` 失败时返回空状态并把损坏文件重命名隔离（`.corrupt`），允许逐条删除；`single` 改 `firstOrNull`；校验失败跳过该条并累计告警。
- **回归测试**：删除一个 blob 后 `list()` 仍返回其余条目；损坏 `state.json` 后可重新安装。

### ZI-013 长按备选弹窗夺焦、硬编码白底、纵向偏移可能越界

- **位置**：`ime-ui/src/main/kotlin/dev/zeroinput/ime/ui/KeyboardPanel.kt:452-460`
- **现象**：`PopupWindow(row, WRAP_CONTENT, dp(56), true)`（`focusable = true`）、`setBackgroundDrawable(Color.WHITE.toDrawable())`、`showAsDropDown(anchor, 0, -anchor.height - dp(64))`。
- **影响**：`focusable=true` 会夺取输入视图焦点，可能触发焦点丢失/`onFinishInputView` 路径；深色主题下出现纯白弹窗；顶行按键的负向偏移可能把弹窗推到屏幕外被裁切。
- **修复建议**：`focusable=false` + `isOutsideTouchable=true`；用主题 surface 色；按可用空间上下翻转或 `showAtLocation`。
- **回归测试**：手动矩阵——深色主题、横屏、首行按键、小屏。

### ZI-014 用户词库每次持久化全量重建前缀索引

- **位置**：`user-data/src/main/kotlin/dev/zeroinput/userdata/UserLexiconRepository.kt:382-399`
- **现象**：`publishTerms` 对每个词条的 `1..length` 全部前缀 `getOrPut`，20 000 条 × 64 字符 → 约 128 万个 map 条目，且每个桶重新排序。
- **影响**：每次学习（按键触发）都做 O(N·L) 重建，内存与 GC 压力大，与输入热路径叠加时可能卡顿。
- **修复建议**：增量维护——新增/删除词条时只增删该词条前缀；或改前缀树/排序数组 + 二分。
- **回归测试**：10k 条基准下对比 `persist` 的耗时与分配。

### ZI-015 `ZeroInputView.onMeasure` 内变更视图树与子 View 布局参数

- **位置**：`ime-ui/src/main/kotlin/dev/zeroinput/ime/ui/ZeroInputView.kt:530,1370-1425,1429-1435,1457-1470,1487-1496`
- **现象**：`onMeasure` 中调用 `applyViewportPlan` → `KeyboardPanel.setViewportLayout` → `rebuild()` 内 `removeAllViews()/addView()`；`updatePanelLayout()` 直接改子 View 的 `LayoutParams`；条件 `if (bodyLimit != lastViewport || isTextStegoOpen)` 使隐写面板打开时**每次测量**都全量重建。另有两处 `(candidateStrip.parent as FrameLayout)` 非空强转。
- **影响**：测量阶段修改视图树违反 View 契约，`addView` 会再次 `requestLayout`，可能形成多趟测量/闪烁；隐写打开时每次重测量都重建头部，掉帧风险高。
- **修复建议**：把 viewport 计划记录为待应用状态，在 `onLayout` 之后或下一帧应用；`rebuild()` 仅在页签/配置变化时调用；去掉非空强转，改用 `parent?.removeView`。
- **回归测试**：连续输入 100 键并采样掉帧；隐写面板开关各 20 次观察测量次数（可用自定义 `View` 计数）。

---

## 5. P3 缺陷

### ZI-016 七处裸 `commitText` 绕过统一提交端口，选择状态不更新

- **位置**：`app/src/main/kotlin/dev/zeroinput/ime/ZeroInputService.kt:1178,1194,1265,1344,1528,1667,1810`、`app/src/main/kotlin/dev/zeroinput/ime/input/AndroidEditorConnection.kt`（`commitTextResult`）、`ZeroInputService.kt:750-770`
- **现象**：手写、形码、保险库、AI 结果插入等路径直接 `connection.commitText(value, 1)`，多数包了 `runCatching`；未经过会更新 `EditorSelectionState.onCommitted` 的统一入口。
- **影响**：随后的 `onUpdateSelection` 把自身提交误判为外部光标移动，触发 `finishCompositionForCursorMove`/`invalidateReconversion`/模型重排，可能提前结束组合。
- **建议**：所有提交统一经 `AndroidEditorConnection` 并更新选择状态；`runCatching` 改为显式失败处理。

### ZI-017 `onKeyDown` 未校验连接有效性即吞键，`toChars` 未校验码点

- **位置**：`ZeroInputService.kt:693-729,705,710-713,719`
- **现象**：`activeSession != null` 即 `return true`，未先 `connectionBinding.resolve(currentInputConnection)`；`String(Character.toChars(event.unicodeChar))` 未校验 `Character.isValidCodePoint` 与代理区。
- **影响**：连接失效时硬件键被静默吞掉；异常 `unicodeChar` 抛 `IllegalArgumentException`。
- **建议**：先 resolve，失败则不消费并交还系统；用 `isValidCodePoint` 且排除 `0xD800..0xDFFF`。

### ZI-018 `PanelSizePolicy` 存在潜在空区间

- **位置**：`ime-ui/src/main/kotlin/dev/zeroinput/ime/ui/PanelSizePolicy.kt:34-35`
- **现象**：`(typing - keyboard).coerceIn(inputFloor, input)`，Kotlin 在 `min > max` 时抛 `IllegalArgumentException: Cannot coerce value to an empty range`。当前唯一调用点 `ZeroInputView.kt:1454` 的参数（row=48/72 ≤ draft=48/72，`inputFloor = minOf(row*2, typing/2)`）使该情况不可达。
- **影响**：暂不可达，但属未声明不变量，后续调整密度/高度常量即可能触发崩溃。
- **建议**：改用 `coerceAtMost(input).coerceAtLeast(minOf(inputFloor, input))` 或 `require` + 兜底，并注释不变量。

### ZI-019 手写画布多指抬起丢笔画，回调后清空点集

- **位置**：`ime-ui/src/main/kotlin/dev/zeroinput/ime/ui/HandwritingCanvasView.kt:79-118,84,164-167`
- **现象**：`ACTION_UP` 时若 `event.getPointerId(0) != activePointer || currentSize == 0` 直接 `return true`；`ACTION_POINTER_UP` 同样 `return true`，不提交也不清除；`:84` `ACTION_DOWN` 才 `clearCurrent()`。
- **影响**：双指落笔时主指抬起，该笔画未提交、候选不更新，墨迹残留到下一次按下。
- **建议**：按 pointerId 归一化处理，或在 `ACTION_POINTER_UP` 也提交；`notifyStrokes` 前复制不可变点集。

### ZI-020 剪贴板选择读取在 worker 线程调用 `InputConnection`

- **位置**：`app/src/main/kotlin/dev/zeroinput/ime/clipboard/ClipboardSelectionReader.kt:28-34,40`、`ZeroInputService.kt:1823-1846`
- **现象**：`worker.submit { selectedText() }`，回调里执行 `connection.getSelectedText(0)`；`isCurrent()` 在读取**之后**才校验。
- **影响**：跨进程调用通常由框架转发到目标应用主线程，风险有限，但同进程/自定义 `InputConnection` 实现下不保证线程安全；过期任务仍会执行一次读取。
- **建议**：先 `isCurrent()` 再读，读后复核；文档标注该调用依赖框架代理语义；必要时改主线程 post + 超时。

### ZI-021 隐写提交与系统粘贴的两条非原子路径

- **位置**：`app/src/main/kotlin/dev/zeroinput/ime/textstego/StegoWorkspace.kt:836-847,289-300`
- **现象**：`submit()` 先 `gate.consume(...)` 再 `target(text)`，无 `try/finally`，`commitText` 抛异常时 `close()` 不执行（明文驻留、一次性门限已消费）；`acceptSystemPaste()` 在门限失效早退时不复位 `pending`。
- **影响**：异常后工作区不关闭；面板停在 WORKING 直到 120 秒超时。
- **建议**：`try/finally` 保证 `close()`；早退路径复位状态并发布 `EXPIRED`。

### ZI-022 `EncryptedFileStore` 只捕获 `FileNotFoundException`，GCM 失败原样逃逸

- **位置**：`security/src/main/kotlin/dev/zeroinput/security/EncryptedFileStore.kt:25-39`
- **现象**：`AEADBadTagException`（`GeneralSecurityException`）未被映射，调用方按 `IOException`/`IllegalStateException` 分类处理时会漏接。
- **影响**：密文篡改或密钥失效表现为未分类的密码学异常，可能冒到主线程；错误文案与恢复路径不匹配。
- **建议**：捕获 `GeneralSecurityException` 并映射为「损坏/密钥失效」，供上层走「不可读但可删除」。

### ZI-023 认证授权未绑定用途，且失败也消耗授权

- **位置**：`security/src/main/kotlin/dev/zeroinput/security/AuthenticationGrant.kt:12-13,30-35`
- **现象**：`consume()` 只校验 30 秒时效与 `nonce != 0`，不绑定 `operation`/`vaultId`；`AuthenticationLifetime.consume` 先置 `consumed = true` 再判断其余条件。
- **影响**：同一授权可被任意读取路径消费，审计上无法证明用途；校验失败也会烧掉授权，用户被迫重新认证。
- **建议**：授权携带 purpose 并在 `consume(purpose)` 校验；先校验后置位，或在文档中明确「失败即作废」。

### ZI-024 多层包裹信封的元数据上界少算一层，6 层 4096-bit 合法信封被自身拒绝

- **位置**：`security/src/main/kotlin/dev/zeroinput/security/message/MessageEnvelope.kt:199-210,227`
- **现象**：wrapped 分支 `length !in 54..296`，而 `MAX_WRAPPED_ENVELOPE_BYTES = ENVELOPE_BYTES + 5 * 32 + 16` 按 5 层计算；6 层每层 32 字节密钥时，元数据 296 + 6×48 = 584 超出可用空间，合法信封被 `bootstrap()` 拒绝。
- **影响**：仅 debug 的 `WrappedWordingEnvelope` 可达，生产路径不可达；但边界常量与 `wrappedSize()` 是两套算法，易再次漂移。
- **建议**：统一用 `wrappedSize()` 推导上界，删除手写常量；补 6 层边界测试。

### ZI-025 剪贴板标签静默截断、私密草稿遇孤立代理字符保存失败

- **位置**：`user-data/src/main/kotlin/dev/zeroinput/userdata/SecureClipboardVault.kt:508`、`user-data/src/main/kotlin/dev/zeroinput/userdata/PrivateDraftEntries.kt:29`
- **现象**：标签超 64 字符被静默截断（不同条目可能截成同名）；未配对 surrogate 在 UTF-8 编码时抛 `CharacterCodingException`。
- **影响**：用户输入被静默改写；含孤立代理字符的文本保存失败且错误不明。
- **建议**：截断时提示或直接拒绝并说明上限；保存前替换 `U+FFFD` 或拒绝并给出可读提示。

### ZI-026 设备代理请求上限按字符而非字节计

- **位置**：`app/src/main/kotlin/dev/zeroinput/ime/ai/device/DeviceAgentProtocolCodec.kt:54`、`ai-api/src/main/kotlin/dev/zeroinput/ai/api/AiModels.kt`（`MAX_STREAM_CHARS`/相关上限）
- **现象**：`require(it.length <= MAX_REQUEST_BYTES)` 用 `String.length` 与字节上限比较；CJK 每字符 3 字节，实际载荷可达上限 3 倍。
- **影响**：内存与带宽保护弱化，且命名误导（`BYTES` 实为 chars）。
- **建议**：改用 UTF-8 字节长度（或改名并统一口径），流式上限同步。

### ZI-027 AI 会话历史静默裁剪，注释与实现矛盾

- **位置**：`app/src/main/kotlin/dev/zeroinput/ime/ai/AiWorkbenchController.kt:366-386,370-371`、`ai-api/src/main/kotlin/dev/zeroinput/ai/api/AiModels.kt:161`
- **现象**：`takeLast(MAX_HISTORY_MESSAGES = 20)` 后 `previous.copy(messages = history)` 覆盖持久化；同文件 370-371 注释称「存储的历史预算更大」，但 `AiConversation` 与仓库同样限 20。
- **影响**：长会话第 21 条起静默丢失，用户与文档都以为仍在保存。
- **建议**：统一预算常量；裁剪时在 UI 标记「早期消息已省略」；修正注释。

### ZI-028 超大文件与超长函数

- **位置**：`ZeroInputService.kt` 2363 行（非空 2244）、`ZeroInputView.kt` 1580 行（非空 1487，其中 `release()` 111 行，608-717）、`InputSessionController.kt` 988 行
- **影响**：超出 `AGENTS.md` §10.2「1500 行软线 / 单函数 100 行」。`ZeroInputService` 同时承担生命周期、按键分发、提交、剪贴板、隐写、AI 桥接，测试与审查成本高。
- **建议**：按职责拆出会话协调器、命令分发器、平台适配器；`release()` 拆为释放面板/释放引擎/释放回调三段。

### ZI-029 密钥别名首次创建为 check-then-act，并发时后者覆盖前者

- **位置**：`security/src/main/kotlin/dev/zeroinput/security/AesGcmKeyStore.kt:30-46` `getOrCreateKey()`
- **现象**：`(keyStore.getKey(alias, null) as? SecretKey)?.let { return it }` 之后直接 `generator.init(specification)` + `generateKey()`。`KeyGenerator.generateKey()` 对已存在的别名是**覆盖**而非失败：两次并发首次调用都会看到别名缺失，后完成者替换先完成者的密钥，先写入的密文随即不可解（`AEADBadTagException` / `UnrecoverableKeyException`）。
- **证据**：代码中无 `synchronized`、无双重检查、无 `containsAlias` 复查；`KeyStore` 本身不提供原子 get-or-create。
- **可达性**：当前每个别名由单一仓库在自有锁内串行使用（如 `EncryptedFileStore`、`SecureClipboardVault` 的 `synchronized(lock)`），且首次创建通常发生在单线程初始化阶段，因此**实际触发概率低**；但一旦同别名被两个后台线程首次写入（新增仓库、并行初始化、测试并行），后果是既有密文永久失效，属静默数据丢失。
- **建议**：`getOrCreateKey()` 整体加类级锁或对 `alias.intern()` 加锁；或先 `containsAlias` 再创建并对 `generateKey` 结果做 `getKey` 回读比对；新增并发首次创建的回归测试。
- **回归测试**：N 个线程并发首次加密同一别名的不同文件，断言全部可解。

### ZI-030 悬浮提醒先记账后判断前台，同一事件不再重弹

- **位置**：`app/src/main/kotlin/dev/zeroinput/ime/clipboardguard/ClipboardGuardOverlay.kt:51-67`
- **现象**：`render(state, announce)` 在 `:63` 先写 `lastEvent = event`、`:64` 写 `lastStatus = state.status`，随后 `:65` 才判断 `startedActivities.any { !it.isFinishing && !it.isDestroyed }` 并 `hide(); return`。用户停留在 ZeroInput 设置页时发生的变化因此被「记账」，离开本应用后同一事件不会再弹提醒（去重条件命中），而该事件恰恰是用户最可能错过提醒的场景。
- **证据**：赋值顺序与早退顺序如上；去重条件为 `lastEvent == event`。
- **影响**：提醒静默缺失；系统剪贴板中的敏感内容在用户回到桌面/其他应用后不再有可见提示。
- **建议**：把 `lastEvent`/`lastStatus` 的赋值移到前台早退之后；或在前台早退前只记录时间戳而不参与去重。
- **回归测试**：伪造事件在前台时到达 → 断言不弹且回到后台后同一事件仍弹一次。

---

## 6. 与工程规范的偏差汇总

| 规范条目 | 现状 | 关联编号 |
| --- | --- | --- |
| §3.2 系统剪贴板仅限有界纯文本 | 隐写系统粘贴接受 `text/html` | ZI-004 |
| §5.3 提交统一由 `ime-core` 协调 | 7 处裸 `commitText` 绕过端口 | ZI-016 |
| §6 热路径禁止全量序列化 | 词库每次学习全量序列化 + 索引重建 | ZI-010、ZI-014 |
| §10.2 文件/函数规模 | 2 个文件超 1500 行、1 个函数 111 行 | ZI-028 |
| §4 明文生命周期最短 | 剪贴板读单条解密整库并返回 `String` | ZI-011 |
| §7 界面不暴露实现细节 | 弹窗硬编码白色背景、夺焦 | ZI-013 |

---

## 7. 已复核并剔除的误报

| 候选问题 | 复核结论 |
| --- | --- |
| `appearance_opacity_hint` 含裸 `%` 触发格式校验 | **误报**。`ime-ui/src/main/res/values{,-en}/appearance_strings.xml:38` 已标 `formatted="false"`；全仓资源中 `0%`/`100%` 全部带该属性。 |
| `MainActivity` 在 UI 线程调用 `listInstalled()` 做全量哈希 | **不成立**。调用位于 `operations.execute({ ... })`（`SettingsTaskRunner`）内，非 UI 线程；仅保留性能提示。 |
| `PanelSizePolicy` 空区间必崩 | **当前不可达**，降为 P3 不变量（ZI-018）。 |
| `ExpandedCandidatesView` `spanCount` 用像素 | 设计如此（`CandidateRowPacking` 以像素为 span 单位），非缺陷，仅可维护性。 |
| `HandwritingCanvasView` 会永久脏状态 | 不成立。`ACTION_DOWN` 会 `clearCurrent()`，实际后果是丢一笔（ZI-019）。 |
| `StegoWorkspace.insertOnReady` 拒绝路径不复位 | **不可达**。`enqueue` 每次重设该标志，且 `publish` 只在其后发生。 |
| 隐写口令 43..683 字符范围与密钥位数不符 | **误报**。Base64URL 无填充：256 bit = 43 字符、4096 bit = 683 字符，与 `MessageRandomKey.validBits(256..4096)` 精确吻合。 |
| `handleSettingsChange` 在非主线程操作 UI | **不成立**。同步段只做原子失效，所有 UI 操作在 `mainHandler.post {}` 内。 |
| `SecurePasteCoordinator` 中 `AuthenticationBroker.requestCancellable` 未包 try/catch 会遗留 pending | **不成立**。`AuthenticationBroker.kt:28-45` 已把 `startActivity` 包在 `runCatching{}.onFailure{ complete(requestId, null) }` 内，回调必达且 `pending` 由 `cancel()` 统一清理。 |
| `onFinishInputView` 不结束会话属缺陷 | **不成立**。该方法语义为「视图隐藏、会话仍活跃」（硬件键盘或返回键收起），会话终结由 `onFinishInput` 与 `onUnbindInput`（`:616-622`）负责；且该方法已关闭隐写、草稿、AI 请求、剪贴板授权与 handoff。 |
| `StegoCarrier.hasMarker` 只认完整标记，可绕过 AI 导入检查 | **不成立**。U+2063 一旦被剥离，`DENSE_FRAME` 同时消失，`decode` 也必然失败，不存在「检测不到却仍能解码」的载体。 |
| 词库检索未做 Unicode NFC 归一 | **不作为缺陷**。已确认无 `Normalizer` 调用，但 Android 软键盘输入几乎不产生 NFD 形态；保留为可维护性建议。 |

---

## 8. 已核查且未发现问题的区域

- **主线程卫生**：`main` 源集无 `runBlocking`、`GlobalScope`、`Thread.sleep`（唯一 `Thread.sleep` 在 `DeviceAgentAccessibilityService.kt:285` 的专用单线程池内）、无 `SimpleDateFormat`、无 `Log.*`/`println`；空 `catch` 仅 2 处且均在测试。
- **加密原语**：AES-256-GCM、随机 IV、AAD 绑定文件名、`noBackupFilesDir`、14 个独立密钥别名、`AtomicFile` 写入协议、长度前缀防 OOM、错误文本不含正文。
- **认证**：一次性授权、30 秒上限、`SystemClock.elapsedRealtime` 单调时钟、认证回调不写正文、两阶段粘贴的会话重绑定与代次校验。
- **网络**：`OpenAiCompatibleProvider` 强制 HTTPS、禁用重定向/代理/自动重试、四类超时、无 Cookie；`AiRemoteHttpsTransport` 实际连接 DNS 校验与 262 144 字节上限；SSE 状态机与 MCP JSON-RPC 解析有界。
- **语言包**：zip slip/绝对路径/符号链接/重复名/条目数/解压总量/校验和全部覆盖，先验证后原子激活。
- **AI 数据边界**：未发现 AI 读取个人词库、emoji 历史、系统或安全剪贴板正文的路径；通知不含正文；前台服务非粘性、120 秒上限。
- **可访问性字符串**：`ime-ui` 中英文资源与复数无缺失（0 处不匹配）；`main` 源集无 `!!`。

---

## 9. 未覆盖范围与剩余风险

| 未执行项 | 原因 | 剩余风险 |
| --- | --- | --- |
| `:app:lintDebug` | 本次为静态审核，未触发 Gradle Lint | 可能遗漏资源/API 级别/翻译类问题 |
| `assembleDebug` / `assembleRelease -PrequireRime=true` | 未重新构建 | 无法确认改动后仍可打包（当前工作区未改动源码） |
| 仪器测试与真机 | 无设备 | ZI-013、ZI-015、ZI-019 的实际观感与掉帧未经实测 |
| 性能采样 | 未接入 profiler | ZI-010、ZI-014 的实际卡顿幅度未量化 |
| 逐条 ADR 对照（0015/0019/0024–0026/0030/0032–0034） | 范围与时间限制 | AI 能力边界可能存在文档与实现的细微偏差 |
| 模糊测试/解析器对抗 | 未开展 | JSON/ZIP/隐写信封的边界仍有未知 |

此外，当前工作区无 Git 元数据，无法区分「已提交基线」与「本地未提交改动」；本报告按文件系统现状评估，`ZeroInputView` 的大范围布局改动若尚在开发中，ZI-015 的结论可能随重构失效。

---

## 10. 修复路线建议

**第一批（数据安全与功能可用性，建议立即）**

1. ZI-001 上下文库数量上限（写前校验 + 读取容错）——存在不可恢复的数据丢失。
2. ZI-002 提交冻结的 UI 出口与超时自愈——完整的输入中断。
3. ZI-004 隐写粘贴拒绝 `text/html`——边界偏差，改动小。
4. ZI-005 守卫失败状态必须可见——静默失效的隐私功能。

**第二批（正确性与一致性）**

ZI-003、ZI-007、ZI-008、ZI-009、ZI-010、ZI-012、ZI-011。

**第三批（质量治理）**

其余 P3；其中 ZI-029（密钥首次创建竞态）与 ZI-030（提醒时序）改动都很小，可随本批一起修。同时为每个 P1/P2 增加回归测试，并在 CI 中恢复 `privacyCheck` + `lintDebug` + 全量单测。

**结构性建议**

- 引入「写入即校验」的统一仓储模板：所有 `Format` 的上限常量由领域层单一来源导出，`write()` 与 `decode()` 共用。
- 把「失败态必须可观察」作为状态机设计约束：任何进入 `FAILED`/冻结的分支都必须发布带恢复动作的 UI 状态。
- 对 `ZeroInputService` 做一次职责拆分，先抽出按键分发与提交协调两块，降低后续修复的回归面。

---

## 附录 A 缺陷索引

| 编号 | 级别 | 标题 | 主要位置 |
| --- | --- | --- | --- |
| ZI-001 | P1 | AI 上下文库写入无上限导致整库不可读 | `AiContextLibraryRepository.kt:22-30`、`AiContextLibraryFormat.kt:85` |
| ZI-002 | P1 | 提交被拒后按键被吞且无恢复入口 | `InputSessionController.kt:998-1014` |
| ZI-003 | P2 | `restarting` 时无条件结束会话丢失组合 | `ZeroInputService.kt:466-499` |
| ZI-004 | P2 | 隐写系统粘贴接受 `text/html` | `StegoSystemPaste.kt:18` |
| ZI-005 | P2 | 守卫注册失败吞掉 `FAILED` | `ClipboardGuardRuntime.kt:263-287` |
| ZI-006 | P2 | 守卫队列满时主线程改状态 | `ClipboardGuardRuntime.kt:220-232` |
| ZI-007 | P2 | AI 历史未归一化致 400 | `AiRequestEncoder.kt:11-24` |
| ZI-008 | P2 | 设备代理 JSON 无深度限制 | `DeviceAgentProtocolCodec.kt:360` |
| ZI-009 | P2 | 可输入元素判定两层不一致 | `DeviceAgentPolicyEvaluator.kt:109-118` |
| ZI-010 | P2 | 词库字节/条目上限矛盾，学习静默失败 | `UserLexiconRepository.kt:348-367` |
| ZI-011 | P2 | 剪贴板读单条解密整库 | `SecureClipboardVault.kt:49-61` |
| ZI-012 | P2 | 公开词典状态解析无容错 | `PublicDictionaryStore.kt:147-174` |
| ZI-013 | P2 | 备选弹窗夺焦/白底/越界 | `KeyboardPanel.kt:452-460` |
| ZI-014 | P2 | 前缀索引每次全量重建 | `UserLexiconRepository.kt:382-399` |
| ZI-015 | P2 | `onMeasure` 内变更视图树 | `ZeroInputView.kt:530` |
| ZI-016 | P3 | 七处裸 `commitText` 绕过统一端口 | `ZeroInputService.kt:1178` 等 |
| ZI-017 | P3 | `onKeyDown` 吞键与码点未校验 | `ZeroInputService.kt:693-729` |
| ZI-018 | P3 | `coerceIn` 潜在空区间 | `PanelSizePolicy.kt:34-35` |
| ZI-019 | P3 | 手写多指抬指丢笔画 | `HandwritingCanvasView.kt:79-118` |
| ZI-020 | P3 | worker 线程调用 `InputConnection` | `ClipboardSelectionReader.kt:28-34` |
| ZI-021 | P3 | 隐写提交非原子/pending 不复位 | `StegoWorkspace.kt:836-847,289-300` |
| ZI-022 | P3 | GCM 异常未映射 | `EncryptedFileStore.kt:25-39` |
| ZI-023 | P3 | 授权未绑定用途、先消费 | `AuthenticationGrant.kt:12-35` |
| ZI-024 | P3 | 6 层包裹信封上界少算 | `MessageEnvelope.kt:206,227` |
| ZI-025 | P3 | 标签静默截断、孤立代理字符 | `SecureClipboardVault.kt:508`、`PrivateDraftEntries.kt:29` |
| ZI-026 | P3 | 请求上限按字符计 | `DeviceAgentProtocolCodec.kt:54` |
| ZI-027 | P3 | 会话历史静默裁剪 | `AiWorkbenchController.kt:366-386` |
| ZI-028 | P3 | 文件/函数规模超标 | `ZeroInputService.kt`、`ZeroInputView.kt` |
| ZI-029 | P3 | 密钥别名首次创建竞态 | `AesGcmKeyStore.kt:30-46` |
| ZI-030 | P3 | 悬浮提醒先记账后判前台 | `ClipboardGuardOverlay.kt:51-67` |

## 附录 B 待复核线索（未确证，不计入缺陷数）

以下条目来自分支审核，具备具体位置但本次未完成调用链确证，建议逐条复核后再决定是否立项。

| 位置 | 疑似问题 |
| --- | --- |
| `security/.../AesGcmKeyStore.kt:32` | `getKey` 失败后 `generateKey`，无锁 check-then-act；并发首启可能生成两把密钥，先写者数据不可解 |
| `security/.../JsonPlaintext.kt:23` | `JsonReader` 内部缓冲留存明文，未显式清理 |
| `user-data/.../EmojiHistoryFormat.kt:33` 等 | `catch (_: Exception)` 吞掉 `CancellationException` |
| `user-data/.../UserLexiconRepository.kt:129` | 搜索路径未做 NFC 归一化，等价字形查不到 |
| `user-data/.../SecureClipboardVault.kt:56` | 授权在参数与解密校验前即 `consume`（与 ZI-023 同族） |
| `app/.../clipboard/ClipboardImportActivity.kt:190-191` | `catch (Exception)` 把 `CancellationException` 报成失败 |
| `app/.../clipboard/ClipboardImportRequest.kt:24-27` | `copyText()` 返回不可擦除 `String` |
| `app/.../clipboardguard/ClipboardGuardOverlay.kt:63-66` | `lastEvent = event` 写在前台 Activity 早退之前，离开本应用后同一事件不再提醒 |
| `app/.../clipboard/SecurePasteCoordinator.kt:47-51` | `requestCancellable` 未包 `try/catch`，异常时遗留 pending、观察者与定时器 |
| `ime-core/.../stego/StegoCarrier.kt:24-25` | `hasMarker` 只识别完整标记，剥离 U+2063 的密集载体不拒绝 AI 导入 |
| `app/.../input/AndroidEditorConnection.kt:167-172` | 无组合态时每次退格同步 `getTextBeforeCursor(64, GET_TEXT_WITH_STYLES)` |
| `app/.../ZeroInputService.kt:585-614,2312-2315` | `onFinishInputView` 只置 `inputViewActive=false`，不结束会话；`isSessionActive` 不含该标志 |
| `app/.../ZeroInputService.kt:1302-1303` | 私密草稿逐次读 SharedPreferences 与 PowerManager/KeyguardManager |
| `app/.../ZeroInputService.kt:1810-1814` | 先消费一次性授权再入队，`RejectedExecutionException` 时静默烧掉认证 |
| `app/.../ZeroInputService.kt:473,482` | IME 线程做 IMM binder IPC 并在语言不一致时写 SharedPreferences（会重入 `handleSettingsChange`） |
| `app/.../ZeroInputService.kt:487-499` | 构造 `AndroidEditorConnection` 未传 `EditorInfo.initialCandidatesStart/End` |
| `ime-ui/.../EmojiPanelView.kt:35-36` | 光标偏移少算 `preeditLength` |
| `ime-ui/.../ExpandedCandidatesView.kt:110,189-193` | 首行高度 0 + weight；`spanCount` 为像素值 |
| `ime-ui/.../CandidateStripView.kt:145-152` | 二次测量导致跳动 |
| `ime-ui/.../KeyboardLayoutHost.kt:190` | 忽略 `AT_MOST` |
| `ime-ui/.../StegoPanelView.kt:255` | 每次 `render` 重置 `draft.text`，覆盖用户输入 |
| `ime-ui/.../EmojiAdapter.kt:80` | 硬编码 `contentDescription`，未走资源 |
| `ime-ui/.../ShapeLookupPanelView.kt:100,109` | View id 内嵌 revision |
| `ime-ui/.../KeyboardPlacementControls.kt:21-32`、`ZeroInputView.kt:267-281,953` | 以字形字符代替图标 |
| `ime-ui/.../KeyboardPanel.kt:113-117,161-174` | 符号页第二指后吞掉全部事件；矮窗口按行数均分得约 35dp 键高 |
| `ime-ui/.../KeyboardLayouts.kt:23` | 320dp 宽仍排 10 键 |
| `app/.../ai/PageReferenceService.kt:113` | `check(all.size <= 16)` 异常路径 |
| `app/.../ai/AiThinkingText.kt:162` | 仅 `think` 内给出答案被判格式错误 |
| `app/.../ai/AiComposeActivity.kt:93` | 旋转丢弃已审核导入 |
| `app/.../ai/AiTaskRuntime.kt:98,141-144` | 5 秒 serviceStarted 超时撤销任务；先裁剪后追加可越界 |
| `app/.../ai/AiImportIntent.kt:12` | `intent.type != "text/plain"` 过严，拒绝 `text/plain;charset=utf-8` |
| `language-pack/.../LanguagePackInstaller.kt:48,64,259,277` | `listInstalled` 每次重算全量 SHA-256 |
| `language-pack/.../LanguagePackEngine.kt:21-23` | `by lazy` 字典被 `isAvailable()` 提前触发 |
| `language-pack/.../PublicDictionaryStore.kt:137` | TSV 字段未转义 |
