# ZeroInput 项目代码问题审核报告

**审核日期：** 2026-12-02　**代码基线：** `ab72396`（审核时本地 `main` 领先 `origin/main` 两个提交）。

本次审核记录 **12 项缺陷、1 项已知架构限制**。建议发布前优先处理前四项：不确定提交导致重复上屏、引擎降级导致组合丢失、合法词库备份无法恢复，以及取消导出可能截断旧备份。

**证据如何解读：** 下列问题均给出基线源码位置。涉及 Android 编辑器、文件提供方和页面生命周期的条目，描述的是代码允许发生的时序，不代表已在真机复现。「回归验收」是建议新增的测试，不是已经通过的用例。本文不记录任何修复已完成。

## 一、建议发布前优先修复

### 01　编辑器提交结果不确定时，回车和部分候选仍可重复上屏

- **触发与影响：** 组合中按回车、选择个人词组或颜文字时，若编辑器已经应用文本但调用随后抛错，界面会保留可再次提交的组合或候选。用户再按一次，可能插入两份相同文字。
- **代码证据：** [Android 编辑器适配层](../../app/src/main/kotlin/dev/zeroinput/ime/input/AndroidEditorConnection.kt#L93)区分 `REJECTED` 和 `UNKNOWN`，但[提交辅助函数](../../ime-core/src/main/kotlin/dev/zeroinput/ime/core/InputSessionController.kt#L690)将两者折叠成 `false`。[组合回车](../../ime-core/src/main/kotlin/dev/zeroinput/ime/core/InputSessionController.kt#L718)和[本地候选提交](../../ime-core/src/main/kotlin/dev/zeroinput/ime/core/InputSessionController.kt#L814)失败即返回，未进入[普通引擎候选已有的待处理状态](../../ime-core/src/main/kotlin/dev/zeroinput/ime/core/InputSessionController.kt#L658)。
- **修复与回归验收：** 端到端保留三态，仅允许明确拒绝的提交重试。用编辑器替身模拟“文字已写入，随后返回不确定”；再次回车或选词时，编辑器只收到一次写入。另测明确拒绝时仍能显式重试。

### 02　引擎异常降级后，触发异常的按键可能覆盖原组合

- **触发与影响：** 引擎在处理新字符时异常，编辑器先拒绝保存旧组合、随后接受新字符。此时旧组合仍可能占据编辑器的组合区，新字符会替换它，用户已输入的内容丢失。
- **代码证据：** [恢复函数](../../ime-core/src/main/kotlin/dev/zeroinput/ime/core/InputSessionController.kt#L1038)关闭引擎，调用 `commitRawComposition` 后不检查结果就发布空状态；[异常处理方](../../ime-core/src/main/kotlin/dev/zeroinput/ime/core/InputSessionController.kt#L221)随后无条件派发原按键。[现有降级测试](../../ime-core/src/test/kotlin/dev/zeroinput/ime/core/PartialCompositionFallbackTest.kt#L48)覆盖了旧组合成功写入的情况。
- **修复与回归验收：** 恢复函数返回明确的处理结果，只有旧组合安全落定后才继续派发。覆盖旧组合被接受、被拒绝和结果不确定三种情况，分别断言最终文本及新键派发次数。

### 03　接近 5 MiB 的合法词库能导出，却不能在原设备导入

- **触发与影响：** 词库明文接近容量上限时，导出正常完成，但用户恢复时收到文件过大的错误。无需换机、丢失密钥或损坏文件即可触发。
- **代码证据：** [持久化](../../user-data/src/main/kotlin/dev/zeroinput/userdata/UserLexiconRepository.kt#L360)按序列化明文字节数限制容量；[加密导出与导入](../../user-data/src/main/kotlin/dev/zeroinput/userdata/UserLexiconRepository.kt#L278)却用相同上限检查密文。[页面读取](../../app/src/main/kotlin/dev/zeroinput/ime/settings/UserDictionaryActivity.kt#L65)也有[独立的 5 MiB 限制](../../app/src/main/kotlin/dev/zeroinput/ime/settings/UserDictionaryActivity.kt#L355)。[信封格式](../../security/src/main/kotlin/dev/zeroinput/security/AesGcmEnvelope.kt#L12)额外需要 8 字节头、12 至 32 字节 IV 和 16 字节认证标签。
- **修复与回归验收：** 区分明文预算和密文预算，让页面与仓库共用同一规则；解密后仍检查明文上限。验证刚好达到明文上限的词库能在同设备往返，且真正超限的密文和明文仍被拒绝。

### 04　表情导出在打开文件时被取消，可能清空旧备份

- **触发与影响：** 若文档提供方返回可覆盖的已有目标，页面恰在打开目标期间退出，导出任务可能在没有写入任何新数据的情况下，把旧文件截断为空。只返回全新文件的提供方不会造成旧备份丢失。
- **代码证据：** [导出代码](../../app/src/main/kotlin/dev/zeroinput/ime/expressions/ExpressionManagerActivity.kt#L201)先检查授权，再以 `wt` 打开目标，打开后才复查；[页面暂停](../../app/src/main/kotlin/dev/zeroinput/ime/expressions/ExpressionManagerActivity.kt#L100)可以在两次检查之间撤销任务。后一次检查阻止的是写入，不能撤销打开时的截断。
- **修复与回归验收：** 不对已有备份使用不可回滚的截断写入；无法原子替换时，只接受经验证的空目标。用本地文档提供方替身暂停在打开阶段，取消后比对目标原始字节，确认未变。

## 二、隐私与数据一致性

### 05　词库管理页退出后，已开始的导入或导出仍可能生效

- **触发与影响：** 文件读写已经开始时离开页面。若底层 I/O 不响应线程中断，界面虽不再显示完成回调，外部文件或本地词库仍可能被改动。
- **代码证据：** [管理任务执行器](../../app/src/main/kotlin/dev/zeroinput/ime/management/ManagementTaskRunner.kt#L21)向工作函数传入有效性检查；[词库页封装](../../app/src/main/kotlin/dev/zeroinput/ime/settings/UserDictionaryActivity.kt#L317)丢弃该参数。[退出页面](../../app/src/main/kotlin/dev/zeroinput/ime/settings/UserDictionaryActivity.kt#L91)取消任务，但[导入](../../app/src/main/kotlin/dev/zeroinput/ime/settings/UserDictionaryActivity.kt#L60)和[导出写入](../../app/src/main/kotlin/dev/zeroinput/ime/settings/UserDictionaryActivity.kt#L230)不再检查页面任务是否有效。
- **修复与回归验收：** 将有效性检查传至实际提交点；区分尚未派发和已经派发、结果不明的写入。模拟读取不响应中断，退出页面后恢复工作线程，验证未派发的写入不会生效。

### 06　清除表情数据后，旧导出任务仍可重新创建导出密钥

- **触发与影响：** 导出任务已取得明文快照，尚未加密时执行清除。清除完成后，旧任务继续加密，可能在 Keystore 中创建同名的新密钥。这里不是旧密钥或表情条目复活，但清除后的密钥状态仍被旧任务改变。
- **代码证据：** [表情导出](../../user-data/src/main/kotlin/dev/zeroinput/userdata/PersonalExpressionRepository.kt#L32)在仓库锁内取快照、锁外加密；[清除](../../user-data/src/main/kotlin/dev/zeroinput/userdata/PersonalExpressionRepository.kt#L110)在同一仓库锁内删除密钥。[加密原语](../../security/src/main/kotlin/dev/zeroinput/security/AesGcmKeyStore.kt#L13)默认允许新建密钥。页面事后检查代次不能撤销密钥创建。
- **修复与回归验收：** 将导出密钥的取得或创建纳入与清除一致的同步和代次约束。测试中在取快照后暂停导出，执行清除再放行；断言旧导出不发布，已删除的别名不被重建。

### 07　隐写页揭示秘密正文时，也会揭示口令

- **触发与影响：** 在需要凭据的发送模式下，正文行和凭据行同时可见。用户只想核对其中一项，点击“显示全文”却会让两项一起明文显示。风险是旁观者可见，不是未点击时自动显示，也不是网络外发。
- **代码证据：** [字段显示模型](../../app/src/main/kotlin/dev/zeroinput/ime/textstego/StegoWorkspace.kt#L960)对秘密正文和凭据使用同一个 `reveal` 开关；[面板渲染](../../ime-ui/src/main/kotlin/dev/zeroinput/ime/ui/StegoPanelView.kt#L179)把这个状态同时应用到两行。
- **修复与回归验收：** 揭示状态绑定到用户选定的字段。分别测试查看正文和查看口令，断言另一字段的显示模型及可见文本仍为遮罩。

### 08　语言包卸载报告失败，但包文件可能已删除

- **触发与影响：** 目录已成功删除，随后启用状态读取或写入失败。界面报告操作失败，但语言包实际已经消失；若递归删除本身中途失败，也可能留下残包。
- **代码证据：** [卸载实现](../../language-pack/src/main/kotlin/dev/zeroinput/languagepack/LanguagePackInstaller.kt#L128)先删除目录，再更新状态和缓存，异常统一返回 `false`；[设置页](../../app/src/main/kotlin/dev/zeroinput/ime/settings/MainActivity.kt#L275)刷新后仍以该布尔值判断成功。
- **修复与回归验收：** 先将目录移动到可回滚的位置，再提交启用状态，最后清理。注入状态读写失败和重启，验证目录、注册状态、用户提示三者一致。

## 三、输入、检索与工作流

### 09　包含空格或撇号的英文词组，按原文反而搜不到

- **触发与影响：** 对快捷码为 `greet`、正文为 `Hello world` 的英文条目，搜 `hello` 能命中；输入完整的 `hello world` 时，查询变成 `helloworld`，与原文不匹配。
- **代码证据：** [管理页搜索](../../user-data/src/main/kotlin/dev/zeroinput/userdata/UserLexiconRepository.kt#L137)把去除空格、撇号后的查询同时用于快捷码、正文和中文读音。[现有英文测试](../../user-data/src/test/kotlin/dev/zeroinput/userdata/UserLexiconRepositoryTest.kt#L91)使用了同样的正文，但只查询首词。
- **修复与回归验收：** 正文匹配保留用户输入的分隔符，只在拼音读音匹配中去分隔符。覆盖 `hello world`、带撇号英文词及带空格拼音查询。

### 10　词库导出成功后，列表可能停在空白的“加载中”

- **触发与影响：** 从系统选择器返回，列表刷新尚未结束时导出回调开始工作。导出可以成功，但先前清空的列表不会自动恢复，用户可能误以为词库为空。
- **代码证据：** [页面启动](../../app/src/main/kotlin/dev/zeroinput/ime/settings/UserDictionaryActivity.kt#L85)触发[清空列表并加载](../../app/src/main/kotlin/dev/zeroinput/ime/settings/UserDictionaryActivity.kt#L285)；新任务会[取消前一任务](../../app/src/main/kotlin/dev/zeroinput/ime/management/ManagementTaskRunner.kt#L21)。[导出成功回调](../../app/src/main/kotlin/dev/zeroinput/ime/settings/UserDictionaryActivity.kt#L56)只显示提示，未补发被取消的刷新。
- **修复与回归验收：** 明确排序选择器回调和列表读取，或在导出结束后恢复刷新。测试中阻塞首次列表读取并触发导出，断言最终恢复列表或明确空态，不停留在加载中。

### 11　本地 CSV 工作流审阅 32 个输出目标后，不能再选择新目标

- **触发与影响：** 同一页面累计审阅 32 个不同的输出目标，即使未批准所有写入，之后全新的空目标也会被拒绝。重新开始任务无效，需退出并重新进入页面。
- **代码证据：** [目标审阅](../../app/src/main/kotlin/dev/zeroinput/ime/ai/workflow/AiLocalWorkflowActivity.kt#L326)在写入批准前就把目标放入 `usedDestinations`，达到 32 即拒绝；[任务重置](../../app/src/main/kotlin/dev/zeroinput/ime/ai/workflow/AiLocalWorkflowActivity.kt#L343)清理预览与授权，却不清理该集合。
- **修复与回归验收：** 区分“仅审阅”与“已派发且不得重试”，按任务管理状态。反复审阅、取消后，验证第 33 个全新目标仍能获批，同时确保结果不确定的旧写入不会自动重放。

### 12　编辑器明确拒绝词联想候选时，候选静默消失

- **触发与影响：** 点击联想候选后，编辑器明确返回拒绝。文字没有上屏，但候选消失，用户看不到失败原因。与问题 01 不同，这里没有不确定提交重放，而是明确失败被忽略。
- **代码证据：** [联想候选分支](../../ime-core/src/main/kotlin/dev/zeroinput/ime/core/InputSessionController.kt#L784)忽略提交函数的返回值，随后发布空快照；[提交辅助函数](../../ime-core/src/main/kotlin/dev/zeroinput/ime/core/InputSessionController.kt#L321)在提交失败时清空联想。
- **修复与回归验收：** 对明确拒绝给出可感知的反馈，并保留可处理状态；对不确定结果不要自动重试。验证明确拒绝时文字未写入、不发生学习、界面不表现为成功。

## 四、已知架构限制（不计入 12 项缺陷）

**安全剪贴板：传统条目存储为一个加密信封。** 一次认证后读取单条时，[读取入口](../../user-data/src/main/kotlin/dev/zeroinput/userdata/SecureClipboardVault.kt#L49)最终只返回目标条目，但[解析器](../../user-data/src/main/kotlin/dev/zeroinput/userdata/SecureClipboardVault.kt#L337)仍为未选中条目构造临时标签和正文字符串。这扩大了单次读取的明文内存范围，也增加了读取成本。它不构成认证绕过，且不适用于已按条加密的独立私密草稿。[威胁模型](../threat-model.md#L290)及[上次审核复核](2026-11-24-code-audit-follow-up.md#L16)已记录此限制；逐条加密须先确定持久化格式和迁移策略。

## 五、验证记录与边界

| 审核基线上的验证 | 结果 |
| --- | --- |
| 8 个 Android 模块的 Debug 单测、5 个纯 JVM 模块的单测 | 已强制重跑；共 1,289 项，1,287 项通过、2 项跳过、0 失败、0 错误 |
| `privacyCheck`、`:app:lintDebug` | 通过；Debug Lint 报告为 `No issues found.` |
| `:app:assembleRelease -PrequireRime=true --no-parallel` | 构建通过；未签正式发布密钥，不等同于发布验收 |
| 真机及模拟器仪器测试、编辑器 IPC 与文档提供方故障注入、性能采样 | 本轮未运行，不能据此声称平台竞态已经复现，或给出发生频率与耗时 |

建议先为问题 01、02 增加可控制返回结果的编辑器测试，再为问题 03、04 建立备份往返和取消写入测试。上述验收应在修复前能稳定失败，修复后通过；现有测试全部通过不能替代这些针对性验证。
