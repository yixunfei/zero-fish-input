# ZeroInput 当前工作树代码审计

审计日期为 2026-11-26。版本为 0.7.8，Git 基线为 `e3d2df95c4e34583e4427ae23d86eca910bbbb74`。审核以工作树为准，纳入基线上的 60 个已修改跟踪文件和 7 个未跟踪文件。行号对应本次读取的源码。

共记录 **18 项发现，其中 9 项缺陷、9 项潜在或已知风险**。按影响分为 8 项 P2、10 项 P3。本轮证据未达到 P0 或 P1。优先关注安全剪贴板清除的跨线程回调、可选资源故障对中文转换的影响、编辑器异常后的回车重放，以及 AI 写入超时后的状态提示。

P2 表示可中断主要功能、造成非预期写入或削弱发布门禁。P3 表示影响局限于边界条件、恢复能力、性能、兼容性或维护成本。缺陷结论来自明确的源码路径或本地验证。需要特定设备、文档提供方或负载才能判定影响的路径列为风险。

## 发现索引

| 编号 | 级别 | 状态 | 发现 |
| --- | --- | --- | --- |
| ZI-2611-01 | P2 | 缺陷 | 清除安全剪贴板在后台调用 IME 视图回调 |
| ZI-2611-02 | P2 | 缺陷 | 损坏的可选语法资源可阻止原生 Rime 初始化 |
| ZI-2611-03 | P2 | 缺陷 | Rime 回退到旧词典后把新配置记为已应用 |
| ZI-2611-04 | P2 | 缺陷 | 编辑器动作结果未知时仍补发回车 |
| ZI-2611-05 | P2 | 缺陷 | AI 工具写入超时后丢失结果不确定提示 |
| ZI-2611-06 | P2 | 缺陷 | 资源发布的强制校验依赖 Python 断言 |
| ZI-2611-07 | P3 | 缺陷 | 延迟显示的剪贴板悬浮提醒重新计时 |
| ZI-2611-08 | P3 | 缺陷 | 截断的区域指示符序列可能使退格多删字符 |
| ZI-2611-09 | P3 | 缺陷 | 隐写密钥文件部分写入后只有通用失败状态 |
| ZI-2611-10 | P2 | 风险 | 普通退格在 IME 主线程同步读取外部编辑器 |
| ZI-2611-11 | P2 | 风险 | AI 另存依赖文档提供方保证目标为新文件 |
| ZI-2611-12 | P3 | 风险 | 宽前缀候选在词库锁内对命中区间全排序 |
| ZI-2611-13 | P3 | 风险 | 加密文件在验证长度前整份读入内存 |
| ZI-2611-14 | P3 | 已知风险 | 读取单条传统剪贴板内容仍需解密整库 |
| ZI-2611-15 | P3 | 已知风险 | 公开词典注册表损坏会阻断同库恢复操作 |
| ZI-2611-16 | P3 | 风险 | 仓库内缺少应用代码的自动 PR 验证 |
| ZI-2611-17 | P3 | 已知风险 | IME 服务和视图集中持有多个生命周期 |
| ZI-2611-18 | P3 | 风险 | Android 构建已触发 Gradle 升级弃用警告 |

## 缺陷详情

### ZI-2611-01 清除安全剪贴板在后台调用 IME 视图回调

`SettingsDeletionCoordinator` 在自己的工作线程调用清除分支。`AppGraph` 先调用 `securePaste.cancel()`，再调用 `purge()`。协调器在调用线程修改普通可变状态，并在有待确认请求时同步通知监听器。IME 注册的监听器会读取当前编辑器并渲染粘贴确认控件。清除与认证或会话变化重叠时，这条路径会跨线程访问会话和视图。若回调抛出异常，清除操作会报告失败，`purge()` 尚未执行。将待确认状态和视图通知交给主线程所有者，并让清除代次的撤销与持久化删除独立于视图回调。验收应覆盖待认证、待确认和监听器异常。 [SettingsDeletionCoordinator.kt](../../app/src/main/kotlin/dev/zeroinput/ime/settings/SettingsDeletionCoordinator.kt#L24-L35) · [AppGraph.kt](../../app/src/main/kotlin/dev/zeroinput/ime/AppGraph.kt#L229-L241) · [SecurePasteCoordinator.kt](../../app/src/main/kotlin/dev/zeroinput/ime/clipboard/SecurePasteCoordinator.kt#L95-L107) · [ZeroInputService.kt 的订阅](../../app/src/main/kotlin/dev/zeroinput/ime/ZeroInputService.kt#L295) · [粘贴确认渲染](../../app/src/main/kotlin/dev/zeroinput/ime/ZeroInputService.kt#L1762-L1771)

### ZI-2611-02 损坏的可选语法资源可阻止原生 Rime 初始化

`PublicResourceStore.acquire()` 在启用的已下载语法资源缺失或校验失败时抛出异常。Rime 在建立 `RimeAssetInstaller` 和进入上一代恢复分支之前调用它。异常直接进入初始化失败处理。即使内置核心词表健康，用户也可能只能使用降级引擎，直到禁用或重新安装可选语法资源。按语法资源不可用处理这类校验失败，保留对损坏文件的拒绝，使用已验证的内置语法或无语法的内置核心词表。验收应覆盖已下载语法文件缺失和损坏后的冷启动。 [PublicResourceStore.kt](../../language-pack/src/main/kotlin/dev/zeroinput/languagepack/PublicResourceStore.kt#L44-L60) · [RimeRuntime.kt](../../engine-rime/src/main/kotlin/dev/zeroinput/engine/rime/RimeRuntime.kt#L136-L160) · [RimeAssetInstaller.kt](../../engine-rime/src/main/kotlin/dev/zeroinput/engine/rime/RimeAssetInstaller.kt#L88-L97)

### ZI-2611-03 Rime 回退到旧词典后把新配置记为已应用

词典修改后，如果部署或验证新一代失败，运行时可加载上一代目录并继续输入。随后仍把这次请求的 revision 写入 `preparedDictionaryRevision`。空闲准备逻辑看到 revision 相等便跳过重试。旧一代可能继续提供已禁用或删除的公开词典候选，设置已经保存的新选择要等另一次词典变更或进程重建才有机会应用。保留回退能力，并只在实际激活目标资源后推进已应用 revision。为回退状态提供有界重试或明确反馈。 [RimeRuntime.kt 的工作判断](../../engine-rime/src/main/kotlin/dev/zeroinput/engine/rime/RimeRuntime.kt#L27-L56) · [回退与 revision 发布](../../engine-rime/src/main/kotlin/dev/zeroinput/engine/rime/RimeRuntime.kt#L143-L183) · [配置参与生成目录身份](../../engine-rime/src/main/kotlin/dev/zeroinput/engine/rime/RimeAssetInstaller.kt#L66-L80)

### ZI-2611-04 编辑器动作结果未知时仍补发回车

`AndroidEditorConnection.platformCall` 用 `null` 表示抛错或连接不可用。`performEditorAction` 将其与明确拒绝一起压成 `false`，控制器随后发送 Enter 键。如果宿主已经执行发送、搜索或提交动作才抛错，第二次 Enter 可能再次触发操作或向变化后的编辑器插入换行。给编辑器动作保留已接受、明确拒绝、结果未知三种结果，且仅在同一连接明确拒绝时补发。可用测试编辑器记录一次动作后抛错，断言无补发。 [AndroidEditorConnection.kt](../../app/src/main/kotlin/dev/zeroinput/ime/input/AndroidEditorConnection.kt#L200-L233) · [InputSessionController.kt](../../ime-core/src/main/kotlin/dev/zeroinput/ime/core/InputSessionController.kt#L736-L741)

### ZI-2611-05 AI 工具写入超时后丢失结果不确定提示

运行时到期直接撤销租约。停止逻辑可以生成代表写入不确定的终止事件，但异步事件送达时已无法通过 `changed()` 的租约校验。撤销同时清除历史，前台页面的 `cleared(wasRunning)` 只清理界面。打开写入目标后若遇到慢文档提供方并超过任务期限，文件可能已变化，界面却无法告知用户是否需要检查目标后再操作。保留无正文的终止状态，在清除任务、审批和 URI 后继续交付该状态。验收应覆盖到期前尚未打开文件与到期时写入已发出两种情况。 [AiTaskRuntime.kt 的期限](../../app/src/main/kotlin/dev/zeroinput/ime/ai/AiTaskRuntime.kt#L40-L57) · [租约撤销与事件处理](../../app/src/main/kotlin/dev/zeroinput/ime/ai/AiTaskRuntime.kt#L138-L165) · [AiToolRun.kt 的不确定状态](../../app/src/main/kotlin/dev/zeroinput/ime/ai/AiToolRun.kt#L81-L83) · [AiToolTaskActivity.kt](../../app/src/main/kotlin/dev/zeroinput/ime/ai/AiToolTaskActivity.kt#L59-L72)

### ZI-2611-06 资源发布的强制校验依赖 Python 断言

`tools/resources/publish.py` 使用 `assert` 校验上传主机、发布前归档体积与哈希、手写来源归档哈希，以及 GitHub 已有和新上传资产的校验值。工作流也用 `assert` 对比生成清单与已审核清单。Python 优化模式删除这些检查。本机仅编译并反汇编当前脚本，确认正常模式的七处断言在优化模式全部消失。发布与联网均无需参与验证。把门禁改成显式条件与失败退出，并沿用 APK 验证器的优化模式回归测试。 [publish.py 的主机校验](../../tools/resources/publish.py#L24-L40) · [来源归档](../../tools/resources/publish.py#L48-L63) · [发布资产](../../tools/resources/publish.py#L100-L131) · [发布工作流](../../.github/workflows/publish-resources.yml#L39-L48) · [Python assert 语义](https://docs.python.org/3/reference/simple_stmts.html#the-assert-statement)

### ZI-2611-07 延迟显示的剪贴板悬浮提醒重新计时

应用在前台时，悬浮提醒记录待显示事件。离开应用时只判断事件是否仍在允许时间内，实际显示又重新计满一个 `overlaySeconds`。同一事件的状态变化也可覆盖待显示时间。用户配置为 4 秒时，若事件在前台等待约 3 秒后才显示，仍可能再停留 4 秒。给事件保留一个单调时钟的截止时间，显示只用剩余时长，并覆盖同一事件状态变化的场景。 [ClipboardGuardOverlay.kt 的延迟事件](../../app/src/main/kotlin/dev/zeroinput/ime/clipboardguard/ClipboardGuardOverlay.kt#L53-L73) · [显示定时](../../app/src/main/kotlin/dev/zeroinput/ime/clipboardguard/ClipboardGuardOverlay.kt#L96-L105) · [Activity 停止处理](../../app/src/main/kotlin/dev/zeroinput/ime/clipboardguard/ClipboardGuardOverlay.kt#L154-L165)

### ZI-2611-08 截断的区域指示符序列可能使退格多删字符

应用最多读取光标前 64 个 UTF-16 单元。区域指示符按连续序列的起点配对。若完整序列有 33 个指示符而窗口只留下最后 32 个，完整文本的最后一个应独立删除，截短后 ICU 会把窗口末尾两个当成一组。一次退格可能额外删掉前一面旗帜的一半。遇到左边界仍为区域指示符且无法证明序列起点时，应交给宿主处理或采用不会跨越不确定边界的策略。 [AndroidEditorConnection.kt](../../app/src/main/kotlin/dev/zeroinput/ime/input/AndroidEditorConnection.kt#L174-L196) · [UnicodeDeletionBoundary.kt](../../app/src/main/kotlin/dev/zeroinput/ime/input/UnicodeDeletionBoundary.kt#L7-L15) · [ICU 结果处理](../../app/src/main/kotlin/dev/zeroinput/ime/input/UnicodeDeletionBoundary.kt#L31-L43) · [Unicode UAX #29 分段规则](https://www.unicode.org/reports/tr29/#Grapheme_Cluster_Boundaries)

### ZI-2611-09 隐写密钥文件部分写入后只有通用失败状态

`StegoKeyFileWrite` 将写入、关闭输出流和写后授权检查的所有失败归并为 `false`。内容提供方可能已保留部分或全部字节，此时定时器或页面只显示导出失败。用户无法区分目标仍为空、文件不完整或写入实际完成，可能把未验证的密钥文件当作备份。区分写入前拒绝与发送写入后的不确定结果，并给后者提供检查目标的提示。 [StegoKeyFileWrite.kt](../../app/src/main/kotlin/dev/zeroinput/ime/textstego/StegoKeyFileWrite.kt#L17-L36) · [StegoSourceActivity.kt](../../app/src/main/kotlin/dev/zeroinput/ime/textstego/StegoSourceActivity.kt#L411-L440)

## 潜在和已知风险

### ZI-2611-10 普通退格在 IME 主线程同步读取外部编辑器

软键盘和硬件退格进入同一控制器，无组合态时通常通过 `getTextBeforeCursor(..., GET_TEXT_WITH_STYLES)` 同步获取外部应用文本。请求长度有界，IPC 等待仍由宿主响应时间决定。Android 文档明确提示该调用可能等待数秒。慢编辑器或连续退格可能拖住键盘渲染与后续按键。本轮未测量延迟或 ANR 率。先用慢响应测试编辑器量化主线程耗时，再评估可证明的本地删除边界、宿主 Delete 或可撤销的异步读取。 [ZeroInputService.kt](../../app/src/main/kotlin/dev/zeroinput/ime/ZeroInputService.kt#L1539-L1565) · [AndroidEditorConnection.kt](../../app/src/main/kotlin/dev/zeroinput/ime/input/AndroidEditorConnection.kt#L160-L197) · [Android InputConnection](https://developer.android.com/reference/android/view/inputmethod/InputConnection#getTextBeforeCursor(int,int))

### ZI-2611-11 AI 另存依赖文档提供方保证目标为新文件

标准系统选择器保证 `ACTION_CREATE_DOCUMENT` 创建新文件。当前回执校验只要求 `content:`，执行器以 URI 字符串排除已用目标，然后按 `w` 打开。应用没有独立确认返回的是文档、目标为空，或不同 URI 是否指向同一文件。在文档提供方回执异常或设备实现偏离标准时，现有检查不足以证明写入只会落在新文件。本轮测试未观察到覆盖。应按 Android 文档身份和可确认的空文件状态进行再校验，无法确认时停止写入。 [AiTaskDocumentPicker.kt](../../app/src/main/kotlin/dev/zeroinput/ime/ai/AiTaskDocumentPicker.kt#L57-L80) · [AiSaveAsToolExecutor.kt](../../app/src/main/kotlin/dev/zeroinput/ime/ai/AiSaveAsToolExecutor.kt#L38-L64) · [Android SAF 创建文档](https://developer.android.com/training/data-storage/shared/documents-files#create-file)

### ZI-2611-12 宽前缀候选在词库锁内对命中区间全排序

新索引通过二分定位前缀并降低写入时的索引展开量。读取时 `sortedWith` 位于分页截断之前，短而常见的前缀在接近 20,000 条的词库上仍可排序大量记录，且每次分页重新做排序。查询走后台工作线程，持有同一词库锁期间会和学习写入、管理或清除竞争。当前没有满载时的候选尾延迟数据。建议以满载合成词库测量第一页、后续页与并发写入，再评估有限选取或版本化分页缓存。 [UserLexiconRepository.kt](../../user-data/src/main/kotlin/dev/zeroinput/userdata/UserLexiconRepository.kt#L60-L79) · [排序索引](../../user-data/src/main/kotlin/dev/zeroinput/userdata/UserLexiconRepository.kt#L410-L420) · [后台调度](../../app/src/main/kotlin/dev/zeroinput/ime/personalization/QueuedPersonalizationStore.kt#L425-L446)

### ZI-2611-13 加密文件在验证长度前整份读入内存

`EncryptedFileStore.read()` 先调用 `AtomicFile.readFully()`，随后才解密和进入各库的解析限制。正常数据受各业务库写入预算约束。若应用私有目录已有异常大文件，文件分配可能先耗尽堆内存。这需要既有异常文件，本轮无外部导入可直接写入该路径的证据。建议在读入时按存储类型限制密文长度并报告可判断的 I/O 错误，保留已提交文件的恢复路径。 [EncryptedFileStore.kt](../../security/src/main/kotlin/dev/zeroinput/security/EncryptedFileStore.kt#L22-L41) · [AesGcmEnvelope.kt](../../security/src/main/kotlin/dev/zeroinput/security/AesGcmEnvelope.kt#L23-L39)

### ZI-2611-14 读取单条传统剪贴板内容仍需解密整库

11 月 24 日复核后，单条读取只把目标条目加入返回列表。传统正文仍是一个 AES-GCM 信封，解密缓冲包含整库，解析时也会读出其他条目的 JVM 字符串。大库的临时内存及其他条目的明文驻留时间仍受共同信封影响。独立私密草稿已按条加密。改变传统库需要确定旧数据的迁移、写入中断恢复和清除策略。 [SecureClipboardVault.kt 的读取入口](../../user-data/src/main/kotlin/dev/zeroinput/userdata/SecureClipboardVault.kt#L48-L61) · [整库加载](../../user-data/src/main/kotlin/dev/zeroinput/userdata/SecureClipboardVault.kt#L294-L320) · [条目解析](../../user-data/src/main/kotlin/dev/zeroinput/userdata/SecureClipboardVault.kt#L337-L365) · [11 月 24 日复核](2026-11-24-code-audit-follow-up.md)

### ZI-2611-15 公开词典注册表损坏会阻断同库恢复操作

单个词典文件无效时，健康词典仍能发布给引擎。若 `installed.json` 整体无法解析，列表、启停、删除和重新安装均从同一份注册表开始并失败。保留词典文件可避免误删，用户仍缺少重新接管它们的恢复入口。恢复设计可以隔离坏注册表并预览可校验的数据，在用户确认后重建登记。应保持对失效数据的拒绝，避免擅自恢复启用状态。 [PublicDictionaryStore.kt 的消费入口](../../language-pack/src/main/kotlin/dev/zeroinput/languagepack/PublicDictionaryStore.kt#L26-L47) · [管理入口](../../language-pack/src/main/kotlin/dev/zeroinput/languagepack/PublicDictionaryStore.kt#L73-L93) · [注册表解析](../../language-pack/src/main/kotlin/dev/zeroinput/languagepack/PublicDictionaryStore.kt#L152-L175) · [11 月 24 日复核](2026-11-24-code-audit-follow-up.md)

### ZI-2611-16 仓库内缺少应用代码的自动 PR 验证

仓库内两个 GitHub Actions 工作流负责词典更新和公开资源发布。Android 构建、`privacyCheck`、Lint 和测试存在本地入口，仓库内没有在应用 PR 上触发并汇总这些结果的工作流。今后依赖人工跑门禁时，隐私或会话回归更容易漏测。外部 CI、分支保护和实际合并授权未纳入本轮检查。 [词典更新工作流](../../.github/workflows/public-dictionaries.yml) · [资源发布工作流](../../.github/workflows/publish-resources.yml) · [本地验证约定](../../CONTRIBUTING.md#L22-L51)

### ZI-2611-17 IME 服务和视图集中持有多个生命周期

`ZeroInputService.kt` 当前 2,363 行，`ZeroInputView.kt` 1,585 行，均超过 1,500 行的通常上限。会话、设置、工作面板和一次性请求的撤销分布在多个入口。11 月 24 日复核已整理 AI 回调释放，本轮发现的清除回调问题也涉及这些边界。后续触及相关流程时，可先按状态所有权收拢销毁和撤销逻辑，并保留面板切换和旧会话回归用例。 [ZeroInputService.kt 的输入视图退出](../../app/src/main/kotlin/dev/zeroinput/ime/ZeroInputService.kt#L585-L620) · [ZeroInputView.kt 的释放流程](../../ime-ui/src/main/kotlin/dev/zeroinput/ime/ui/ZeroInputView.kt#L608-L685) · [工程规范](../../AGENTS.md#102-文件与函数规模)

### ZI-2611-18 Android 构建已触发 Gradle 升级弃用警告

本机 Gradle 8.14 构建成功。问题报告记录 Android application 插件关于 Groovy Boolean `is-` 属性的弃用，Gradle 9.0 起将忽略这类属性。Lint 模型任务还有空键属性查询的弃用，报告提示 Gradle 10.0 将报错。升级 Wrapper 或 AGP 时应联合验证构建、变体任务和隐私门禁，当前组合继续可用。 [Wrapper 版本](../../gradle/wrapper/gradle-wrapper.properties#L3) · [本机构建证据](../../.tmp-evidence/audit-2026-11-26-gradle.log) · [Gradle 问题报告](../../build/reports/problems/problems-report.html)

## 审核覆盖

| 范围 | 已检查的路径 |
| --- | --- |
| 核心输入与界面 | 编辑器连接、会话和候选提交、隐私切换、硬件按键、工作面板、手写和悬浮提醒 |
| 本地数据与隐写 | Keystore 并发首建、加密文件、剪贴板认证与清除、个人词库、隐写来源与密钥文件生命周期 |
| AI 与系统能力 | 配置清除与代次、模型发现、请求取消、MCP 传输、公网校验、工具审批与 SAF、设备操作授权和结果撤销 |
| 词典、语言包与引擎 | 导入限制、已安装状态、可选资源校验、Rime 资产准备、回退与 JNI 边界 |
| 构建和发布 | Gradle 模块边界、隐私门禁、主清单、APK 资源校验、公开资源和词典工作流 |

重点是应用自有代码、当前变更和高风险调用链。未逐行审核固定版本的第三方源码、全部实验性语料生成脚本和模型权重。复核了前一轮报告的已知问题与当前源码，已修复项不重复计数。 [架构](../architecture.md) · [威胁模型](../threat-model.md) · [项目进度](../project-progress.md) · [11 月 24 日复核](2026-11-24-code-audit-follow-up.md)

## 本轮验证

| 验证 | 结果 |
| --- | --- |
| x86_64 Debug APK 与仪器测试 APK | `-PrequireRime=true` 构建通过，完整 Debug APK 的资源与原生库集合校验通过，APK 为 100,132,522 字节 |
| Debug 和 JVM 单元测试 | 强制重跑 12 个模块的测试任务，共 1,253 项，1,251 项通过，2 项因缺少显式临时凭据跳过，0 项失败 |
| 隔离的 API 37 x86_64 模拟器 | 18 个仪器测试类，共 115 项，112 项通过，3 项真实认证用例按条件跳过，0 项失败 |
| 隐私门禁、Lint 与清单 | `privacyCheck` 和 Debug Lint 通过，Lint 报告无问题。Debug 和 Release 合并主清单保持禁用备份，Release 未声明可调试 |
| 发布与资源工具 | 词典、资源、Rime 预构建的 Python 测试共 36 项通过。另用本机字节码检查确认发布断言在优化模式消失 |

完整 x86_64 Debug APK 高于项目的 80 MB 体积目标。本轮核验的是 APK 内容与原生库集合。 [体积目标和测量记录](../apk-size-optimization.md)

模拟器测试覆盖编辑器提交与失败、Rime 就绪与降级、语言包、公开词典、Keystore、剪贴板、手写、工作面板、AI 协议与文件工具、隐写。多数新增缺陷的触发条件由源码确认，尚无专门的回归用例。 [构建日志](../../.tmp-evidence/audit-2026-11-26-gradle.log) · [重跑日志](../../.tmp-evidence/audit-2026-11-26-unit-rerun.log) · [仪器测试日志](../../.tmp-evidence/audit-2026-11-26-instrumentation.log)

可从仓库根目录重跑构建和检查。日常命令会复用有效的 Gradle 任务结果，本轮另外强制重跑了测试任务。

```powershell
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest testDebugUnitTest `
  :ai-api:test :engine-api:test :engine-english:test :engine-dictionary:test `
  privacyCheck :app:lintDebug :app:processReleaseMainManifest `
  -PrequireRime=true "-Pandroid.injected.build.abi=x86_64"
python tools/resources/verify-apk.py full app/build/intermediates/apk/debug/app-x86_64-debug.apk --abis x86_64
python -m unittest discover -s tools/dictionaries -p 'test_*.py' -v
python -m unittest discover -s tools/resources -p 'test_*.py' -v
python -m unittest discover -s tools/rime-prebuilt -p 'test_*.py' -v
```

剩余验证包括 ARM64 和 ARMv7、正式 Release APK 构建、物理设备与 OEM 编辑器、真实认证和模型服务、GitHub 实际发布、慢编辑器与满词库性能采样。本轮没有使用用户数据、认证凭据或生产 AI 连接。旧 APK 与旧日志只供对照。
