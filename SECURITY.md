# Security policy

If a clipboard import or dictionary import is interrupted, check the saved
entries before trying again. A keyboard selection can be reviewed for two
minutes. Once you start authentication, you have 30 seconds to complete it.
Return to the original editor and confirm the save before the grant expires
or 30 seconds elapse, whichever comes first.

For GitHub dictionaries, checking the installed revision contacts GitHub
after approval. A relay is available only when the downloaded archive can
be verified. If a tool task reaches its final round, check the operations
already completed before starting another task.

The keyboard distinguishes a refused edit from a missing acknowledgement.
After an uncertain private draft or dictation commit, check the destination
before typing again. A successful vault save says nothing about whether the
editor accepted that text. Closing a keyboard copy prompt cannot roll back
a completed vault write. Changing settings revokes the old request's ability
to enable the vault.

Dictionary restore checks for intervening edits to the same dictionary
before replacing a bundled table and again before removing local edits.
If the table was already replaced when a conflict was detected, the app
reports that outcome separately and keeps the new edits.

Candidate learning requires a matching editor selection transition. When a
cursor update omits the previous position, the IME can use the new position for
later edits. It skips learning from the incomplete transition and does not
inspect surrounding text to fill the gap.
If the editor restarts input during an edit, the keyboard drops the old
learning request and stops any remaining steps of that key press.
If clearing a previous composition starts a new session, the old cleanup
leaves the new input and candidates intact.
Shape lookup checks the selected result and editor binding before writing
and before closing the panel. A callback during the write cannot submit a
second result or dismiss a newly opened query.
During an explicit retry, callbacks cannot submit the edit again. Recovery
text alone never authorizes the keyboard to clear or finish a composing span.

The APK contains CPU recognizers. Optional speech weights come from
pinned GitHub files after explicit confirmation. The two tinyasr files
use direct access only, with no redirects. Both SenseVoice choices share
one installation. The local VoxNexus test profile has no download entry.
See [ADR 0052](docs/adr/0052-offline-speech-readers.md). Audio
and transcripts stay on the device. A model change cancels the current
hold. Missing or damaged files require user action.

Eligible public GitHub file transfers offer gh-proxy.com as an optional
HTTPS relay. It can see the IP address and public file path. Each download
or resume confirmation defaults to direct access. Catalogs, signed
redirects, account data and non-GitHub traffic never use these routes.
Relay redirects are rejected. Integrity checks are independent of the
relay. See [ADR 0051](docs/adr/0051-offline-dictation-downloads.md).

Local dictation requires a continuous single-finger hold on Space. Sliding
off the key or touching the keyboard with another finger cancels the hold.
If the keyboard loses window focus or Android cancels the touch, the
keyboard discards the recording.
The keyboard checks the current editor, screen lock and microphone permission
before opening the microphone, again when it starts and on each recording
timer update. If the hold ends or preparation times out during startup, the
keyboard closes the microphone without reading samples or loading the model.
A failed check discards the recording even if the finger stays on Space.
The keyboard appends the transcript to unfinished typing in the active
input session. The recognizer receives no typed text. The keyboard delivers
the combined edit once, without learning it or replaying an uncertain write.
Starting this edit cancels pending learning from an earlier selection,
even when the editor rejects the combined text.
Resolve any pending editor commit before starting another recording.

The toolbar layout can change where actions appear. Editor privacy rules
still determine which actions are available. A setup prompt for disabled AI,
handwriting resources or lightweight dictation only navigates to the
designated settings page after confirmation. Opening settings does not
enable a feature, download a model, request microphone access or record audio.

Private dictionary learning rechecks the session before encrypted publication. Session revocation drops the full private indexes. Deletion expires earlier management saves and both import and export approvals. A failed deletion blocks learning until a successful retry. Closing the worker cancels an unstarted deletion and releases its waiter. Sensitive-editor backspace uses a host key event. General AI configuration reads expose credential presence only.

Steganography and direct encryption share two independent paste settings.
System paste is enabled by default. Each explicit foreground paste permits
one bounded plain-text item only for public cover, secret text or encoded
message fields. Credentials cannot be pasted. Private-vault paste
keeps fresh system authentication, foreground confirmation and an expiring one-use
return to the matching isolated workspace. Neither source automatically collects,
saves, sends or inserts plaintext into an external editor. Defaults store only
public cipher/length choices and source switches, never message text or keys.

APK delivery also verifies reviewed full/lite resources, prebuilt startup data
and native runtime hashes, and rejects retained native debug sections or excessive
incremental ZIP space. Checks cannot be disabled with Python optimization.
The default physical-file budget is 80,000,000 bytes; an explicit delivery-limit
override does not change the separately reported project target. Packaging reset
is confined to generated Debug ZIP directories, rejects links and preserves native
caches, historical deliveries and application data. See
[APK size optimization](docs/apk-size-optimization.md).

The [full/lite Debug comparison](tools/resources/README.md#compare-the-two-debug-apks)
uses the current Gradle listing and checks the exact requested ABI inside
each APK. Both staged files must pass verification before delivery. This
local comparison does not sign or publish a production release.

E6 (ADR 0035) limits virtual displays to an explicit private own-content public
fixture. No screen mirroring, user content, remote transmission, foreign app
launch or input injection is exposed. Stop/display loss/timeout release the
display; exit/lock also release the preview surface. Only the fixed public frame
may remain visible in an open stopped preview. Device foreground checks stay mandatory.

E5 (ADR 0034) permits default-off generic task notifications, nonce-bound actions
and a private non-sticky 120-second short foreground service. It cannot approve
operations or detach GUI device actions. Native assistant services are system-
bound, ignore unsolicited content and disable contextual/screenshot collection.

Explicit remote tools follow ADR 0033: public HTTPS MCP and fixed Brave search
only, independent encrypted tokens, actual socket DNS checks and reviewed calls.
No redirects, proxies, automatic retries, server commands, stdio or OAuth fallback.
Results are untrusted context. New remote capability does not expose IME data.

Foreground file/tool tasks follow ADR 0032. Their independent draft and reviewed
catalog use the existing HTTPS provider. Every call is approved, schema-checked,
bounded and generation-fenced. File IDs resolve only to task-selected temporary
SAF URIs. Save As accepts a fresh system creation result with a second destination
review and verifies that the document is empty on a non-truncating descriptor.
It rejects known/reused targets and never retries uncertain writes. A bounded
picker handoff suspends dispatch. Lock, settings and data revocation cancel it.
Task expiry and Activity reconstruction can show a generic interruption status. Task
contents, approvals and picker grants are revoked with the previous owner.
Device tasks keep their separate foreground/Stage 6 gate. No permission or
additional network destination is introduced by E3.

Local programs run fixed pure expressions with explicit parameters in the private
standalone workbench. Byte, syntax, collection, arithmetic, step, allocation and
time limits apply before output can reach the current owner. Source and previews
are transient. Edits, leaving the page, lock, settings changes and AI data
deletion revoke execution and publication. [ADR 0043](docs/adr/0043-bounded-local-programs.md)

Local workflows use one approved, task-selected CSV and an optional second
approval for a newly created JSON document. The user reviews the exact preview
and destination before a write. The provider must still report a JSON document at write time. Uri grants remain temporary, input and output
remain task-owned, and the model transport receives zero workflow data. A write
whose completion is unknown ends the task with a generic status. Document
providers may sync their own files. [ADR 0044](docs/adr/0044-explicit-local-workflow-approvals.md)

The local device list task requires explicit approval to open the selected
application and again for one downward scroll. The existing window lease and
snapshot approval bind the scroll. The next snapshot checks an explicit marker
in the same window. Markers and results stay on device. The route uses no
screenshots, model calls or Stage 6 operations. [ADR 0045](docs/adr/0045-approved-target-app-workflow.md)

Declarative Skills and compaction follow ADR 0031. Skill import is one explicitly
picked, bounded UTF-8 document with review before save; no script, archive or
dependency execution. Tool requirements cannot grant authority. The independent
encrypted Skill library participates in AI-data deletion. Summary generation and
application require separate explicit actions; revision/generation checks reject
stale proposals and originals remain intact. No new network path is added.

Standalone roles and memory (ADR 0030) are explicitly authored/saved, encrypted
under a separate context-library key, and selected per chat. Role scope is checked
before inclusion. AI-data deletion covers this library and revokes queued edits.
Role instructions are preferences, not permissions or protocol system messages.

The owner-approved standalone AI entry (ADR 0029) adds only a content-free
MAIN/LAUNCHER gateway in the existing APK. It opens a private, secure chat screen
without forwarding incoming content, grants or commands and without starting a
request. The chat has no editor/clipboard read or insertion capability; existing
network, privacy and optional encrypted-history gates apply. Device tasks retain
their existing approval and foreground boundaries. Local app selection exposes
only eligible launchable targets; its list is not uploaded. Pending starts are
single-use and expire after ten seconds of elapsed realtime, including sleep;
configuration, policy and data changes revoke them before dispatch.

Composing-candidate personalization uses only bounded exact-word lookups of
already-produced native candidates in the prepared frequency mirror. It reuses
existing encrypted usage across input codes without enumerating private words,
changing the stored format or adding input-thread I/O. The existing editor
privacy gate applies before both prefix suggestions and frequency reads.
Committed phrase management changes invalidate prepared candidates, frequencies
and pending learning even if the settings page has already closed. The keyboard
also discards results from a revoked lookup still in progress. Requesting
deletion withdraws the old dictionary filters even if the worker cannot
accept the request. A failed deletion still requires an explicit retry. The change
notification carries no phrase data. Delayed candidate refreshes and dictionary
resets check the original session token even when Android reuses the editor connection.
The phrase and expression lists cancel pending taps before reusing a row.
An edit or delete gesture cannot transfer to the new entry.
Clearing personal data also clears the search and unsaved edits in an open
phrase manager. An old search cannot restore the cleared rows, and an old
confirmation cannot start an import or export for the new dictionary.
Before committing a personal candidate, the keyboard checks that its page
is still valid. If an edit or clear has revoked it, the keyboard keeps the
typed spelling and refreshes the choices without recording a use.
Space and candidate taps both recheck a highlighted kaomoji against the
expressions currently allowed in the session. If it has changed or disappeared,
the reading stays editable until the user makes another choice.
Model scoring cannot override a personal priority after native-route
deduplication. Overlay ranking remains worker-bound and preserves query limits,
disabled-dictionary filtering and deletion markers before pagination.

Pinyin cursor and range editing use only the current engine's bounded raw input.
The focus-free composition view does not expose clipboard/text menus, save view
text, or enable autofill/content capture. Stale input and invalid offsets are
rejected; Backspace at offset zero cannot delete external editor text. Sensitive
sessions expose no composition editing; AI/search drafts remain independent.
If the contents of an isolated draft change during submission, the keyboard
stops that submission. Hiding a private draft also cancels any tap that is
still waiting for conversion to finish. If a draft is closed or replaced while
the keyboard clears the previous session, the earlier operation cannot reopen
it or discard the new draft.
Hardware key repeat stops when a draft closes, the editor restarts, the
keyboard loses window focus, Android cancels pending input or the keyboard
view detaches. Holding Backspace in search cannot continue deleting in the
host editor after exit.
Switching between a conversation title and the question cancels held keys
and pending touches, as does starting a new conversation.
During draft editing, both Enter keys target the draft. The IME consumes
dedicated Cut, Copy and Paste keys without accessing the clipboard.
It ignores legacy batches of text or editing keys in isolated drafts.
A delayed batch matching a cancelled key cannot restart that key in
the original editor.
Switching fields in the steganography panel also cancels held keys and pending
keyboard touches so they cannot type into the public text field.
When Android cancels a finger lift, the affected panel button ignores it.
This includes private draft preview and submission, paste confirmation,
and the choice to retry or discard a rejected edit.
If the editor restarts while the keyboard is opening a panel, the old
request cannot hide the new keyboard or open AI in the new session.

Offline input additions retain the same boundary: glide uses only bounded current
touches and public word lists, handwriting uses verified public stroke/OCR models,
and complete Emoji data/artwork is bundled. No input trace or handwriting is
stored, learned or transmitted. Worker results and code replay are revoked on
session, interaction, privacy and data-clear transitions. Losing keyboard focus,
system cancellation and view detachment also stop pending glide input, including
letters queued after a choice. Handwriting drops unfinished strokes and queued
presses on focus loss. Interrupted selections cannot send a trailing Space or
Enter or replay a character whose delivery is uncertain. Background revocation
does not manipulate UI.
Floating/one-hand keyboard uses only the IME window,
with touches limited to its visible surface, and adds no overlay permission.
Cancelled placement gestures discard their previews. A late release cannot
save a previous layout over the current one.
Public emoji variants do not grant access to personal favorites/history.
The app disables the automatic EmojiCompat font request at startup. Text
uses system fonts and the keyboard includes its own emoji artwork.
The build checks AndroidX Startup entries in both Debug and Release.
Reusing an expression cell cancels its pending actions and closes its menus,
even when the same expression returns at the same position.
Clearing history invalidates both pending reads and cached recent expressions.
Saving, deleting or importing custom expressions notifies the keyboard even
if the manager closes immediately after the write. The notification carries
no expression text. Clearing the library invalidates pending export approval.
Each tap can submit an expression only once, even if the editor calls back
during the write. Only accepted selections in the current panel and session
can update history.
Explicit Backspace reads at most 64 cursor-local UTF-16 units to delete complete sequences,
without retaining context. See ADR 0016/0017 and docs/threat-model.md.

请勿在公开 Issue 中提交可能泄露用户输入、密钥或本地文件的安全报告。本仓库已启用
[GitHub 私密漏洞报告](https://github.com/yixunfei/zero-fish-input/security/advisories/new)。
请提供使用构造数据的复现步骤、影响版本和预期边界，勿附带真实输入、词库、片段或密钥。

ZeroInput 在桌面显示为 zero fish input。当前 [v0.8.2](docs/releases/v0.8.2.md) 为 Debug 签名测试预发布，优先修复主分支与最新预发布中的安全问题，尚无长期支持版本。
下载 APK 为 Debug 签名且可调试，仅适合测试。维护者正式签名与真机认证验收尚未完成。
测试版和正式版的应用身份及本机密钥独立。请保留原安装，加密导出文件不能跨安装恢复。
普通输入无需麦克风等权限。听写需要用户下载模型和授权麦克风，仅在本机转写。联网助手和设备代理默认关闭，代理按操作请求权限。

## 支持边界

- 管理页读取失败与空列表分别反馈。失败提示使用通用状态，重新加载只读取列表。
  键盘安全剪贴板列表失败时隐藏旧条目，重新加载仅访问无标签索引。管理页读取和修复仍需系统认证。
  离页撤销旧回调并清除个人词组的可见内容及未保存草稿。过期点击不能操作替代条目。
  保存或删除个人词组时，仓库在写锁内核对用户查看的整条记录，包括词频和最近使用时间。
  记录已更新或移除时，旧操作不会写入。重新加载只读取当前列表。

- 词库修改尚未核验或候选全部被过滤时，空格和标点不会选中隐藏的候选，也不会把已选的字和剩余拼音一起记入词库。编辑器拒绝写入时，输入内容仍可编辑。结果不确定时不会自动重试。
- 中文候选查询失败、过滤规则无法核验，或排序期间词库版本失效时，键盘会隐藏这页候选并丢弃旧的个人候选缓存。重新核验后才会恢复显示。

- 个人联想默认仅从已被编辑器接受的候选点击学习。可选“从提交结果学习”默认关闭，开启后仍受全部隐私策略及写入代次限制，不读取编辑器已有正文。管理页使用安全窗口、禁用字段状态保存、自动填充和内容捕获；查询在后台执行且每页最多 50 项，拼音匹配只使用本地公开字音表，不建立额外明文词库。权重编辑和删除撤销旧排队学习；过期会话的异步刷新不能重显旧候选。

- 词联想默认开启，仅使用本次普通文本会话中本输入法成功上屏的最多 32 个 UTF-16 字符，
  查询内置公开词对，最多显示 8 项；不读取输入框已有正文、剪贴板或个人历史，不保存上下文。
  密码、未知类型、数字、邮箱、网址、禁止个性化、隐身和关闭学习时禁用。移动光标、切换会话、
  面板、设置或引擎、删除和直接插入文字会清空上下文；旧候选不能提交，空格和回车不会接受联想。
  被编辑器接受的显式联想点选通过现有加密词库学习词频，仍受会话与学习开关约束；同词的多个
  输入码合计频次采用饱和计数，避免溢出影响排序。可变缓冲区清零，JVM 查询临时字符串由垃圾
  回收处理，不承诺完整内存擦除。

- 上屏后的“重选上一词”仅保留当前会话最近一词，最多 128 个 UTF-16 单元；继续编辑、移动光标、
  切换会话或设置、销毁及 30 秒超时都会使其失效。重选前会核对原输入连接、已确认的光标范围和
  前文。核对期间若光标移开，即使随后回到原位，也会停止本次重选。应用返回的前文过长、无法
  读取或与原词不符时，输入法不会删除文字。不支持重新打开组合区间的应用可能无法使用此操作。
- 候选扩展和实验纠错完全离线，不记录触点轨迹；纠错默认关闭。新词学习仍使用加密词库及原有
  隐私和代次校验。独立的短词智能排序实验使用随包模型，没有新增应用网络权限或运行时下载。
- 离线手写只处理当前面板的有界笔迹和公开模型，不读取编辑器正文、剪贴板或个人记录，也不学习；
  敏感输入框使用相同公开识别路径。切换面板、会话或设置会使旧结果失效。点选候选或按空格、回车
  选择首字时，上屏前后都会核对原面板、候选和输入连接。结果不确定时停止后续按键，防止重复写入。
  笔迹不落盘，应用缓冲区及时清零。native 内部副本无法保证逐字节清除。

- zero fish input 的设计目标是防止普通应用通过系统剪贴板或导出的 Android 组件读取私有内容。
- 本地数据使用 Android Keystore 管理的 AES-GCM 密钥加密。
- 应用进程内串行处理 Keystore 别名首建及删除。密钥不可用或密文认证失败时，存储层报告不含内容的读取错误。
- 密文读取遇到密钥丢失时直接失败，不自动生成替代密钥。密文篡改、截断、格式错误及文件
  提交/删除失败不能被报告为成功；保险库解析错误不附带正文或底层解析异常。
  一次性授权的有效期最多 30 秒，调用方不能延长，并发消费只能成功一次。
- 安全剪贴板清除会先使旧操作失效，并尝试删除正文、索引及各自密钥；失败后当前实例阻止
  继续读写，直到重新清除成功。索引更新失败时隐藏旧摘要，认证后再修复。
  正文与索引仍为两个独立原子文件，失败状态仅保存在进程内；进程重启后可能需要认证修复
  无正文索引或重新清除，不保证断电事务性。认证仍由现有应用层流程控制，本轮没有更改
  Keystore 的认证绑定策略或持久化格式。相关测试与剩余限制见[威胁模型](docs/threat-model.md#encrypted-storage-failure-boundaries)。
- 表情收藏与自定义颜文字使用独立加密文件及密钥，不参与词组导出。输入法在敏感编辑器、
  隐身或关闭学习时隐藏个人表情且不记录使用；自定义管理页禁止截屏与最近任务预览，离开时
  清空显示和草稿。清除个人数据会同时删除收藏、自定义内容、最近记录及各自密钥。
  编辑或删除自定义颜文字时会核对原条目的全部字段。条目已变更或移除时，旧操作不会覆盖新内容或移除收藏。
  失效会话、过期条目、未知数据版本及写入/删除失败均不能绕过校验或恢复已删除的数据。
- 前台导入须单独启用并逐次点读。认证预览后仅显式保存，组合清理可能误清最后核对后写入的新项。多段逐条认证读取，另存单独认证。见 [ADR 0046](docs/adr/0046-foreground-vault-import.md)。
- 自动剪贴板采集与占位写入已依据 [ADR 0047](docs/adr/0047-opt-in-clipboard-capture.md) 撤销。误复制防护可按设置观察当前项的变化元信息，生产代码不会监听复制正文并自动入库。显式前台导入每次只读取当前的一份有界纯文本，并要求认证、预览和单独确认保存；它无法删除手机厂商、键盘或云同步服务保存的历史副本。[ADR 0046](docs/adr/0046-foreground-vault-import.md)
- 安全剪贴板访问需要系统生物识别或设备凭据认证。Android 8 至 10 上已设置锁屏凭据、没有可用强生物识别时，验证页等待系统凭据界面返回。认证请求仍受原有时限约束，取消或重建验证页会撤销请求。
- 私密临时输入默认关闭，开关需身份认证。普通文本框仅关闭预测建议时仍可使用隔离草稿。启用后，仅明确完成的独立草稿可追加为独立加密条目。追加不解密已有正文，读取与私密粘贴仍需各自认证。草稿在退出、锁屏和会话变化时清除。详见 [ADR 0036](docs/adr/0036-private-temporary-input.md)。
- 提交私密草稿时，编辑器回调不能重复提交或关闭新打开的草稿。若输入框拒绝接收文字，
  直接提交的草稿仍可编辑。已经保存成功的加密副本继续保留，读取时仍需认证。
- 认证成功已排队但尚未交付时，取消和超时仍使其失效，重复或迟到回调不能恢复授权。
  交付时按包含设备休眠的单调时钟复核原请求的 30 秒期限，不依赖定时回调及时执行。
  安全剪贴板管理弹窗单独设置截屏保护，禁用状态保存、自动填充和内容捕获；
  关闭弹窗时清空输入草稿，离开页面时关闭私密弹窗。
- 管理页更换安全剪贴板列表时立即清空旧行，复用删除按钮前取消按下状态和排队的点击。
  键盘面板退出或切换确认步骤时撤销旧按钮的回调，避免同一次点击用于下一次确认。
- 粘贴必须在系统认证后返回输入框，再点击“确认粘贴”。认证导航期间应用仅短时保留未消费
  授权和条目标识；确认时才绑定当前输入连接并读取正文。授权 30 秒过期，不跨进程恢复；
  返回绑定后的编辑、会话切换、取消、设置变化及数据删除都会使操作失效。清理拼音后，
  键盘会再次核对原输入框、粘贴面板、默认输入法、解锁状态和条目有效性。若在写入期间
  切换输入框，键盘不会重试或关闭新面板。已经交给原应用的文字无法撤回。
- 键盘复制仅在用户点击后读取当前非敏感输入框选区，长度上限 8192 个 UTF-16 代码单元；
  读取在有界后台线程进行，会话、选区或设置变化使结果失效。IME 持有一次性内存草稿，
  键盘只显示选区长度和操作状态。系统认证期间暂时保留快照，返回匹配编辑器后重新绑定会话并确认保存。
  原删除代次约束后台写入；超时、取消、锁屏、编辑器变化和服务销毁清除临时缓冲区。
- “复制到 ZeroInput”与文本分享仅提供待确认内容的接收入口。外部调用不代表用户授权，
  必须在 ZeroInput 内认证后主动确认保存；入口不能查询、返回或导出已有条目、标签与正文。
  超限、附件和无效请求拒绝处理，草稿不写入页面恢复状态，旧认证和已清除代次不能触发新写入。
- 该方案保护私有加密内容库，不接管系统复制或系统剪贴板权限；源应用已知的文字与用户主动
  插入目标应用后的文字不受私有库隔离保护。选择菜单支持情况取决于源应用。
- “系统剪贴板防护”是独立且默认关闭的误复制缓解功能。监听、键盘提醒、系统通知、清理方式
  和身份认证分别设置；不读取正文，不收录到私有库。通知权限只用于用户主动开启的通用提醒。
  认证清理需先完成系统身份认证，再在前台确认；旧请求在设置变化、服务退出和默认输入法变化后失效。
- 该功能只是尽量缩短误复制内容在系统剪贴板中的停留时间，并帮助用户清理；无法阻止写入瞬间的
  访问，默认不开启。无法阻止或识别第三方已经发生的读取，也无法清除其他应用的副本或历史。
  平台回调可能缺失，时间戳不保证唯一，检查与清空之间仍可能出现新内容并被误清空。
  这些限制在设置页和清理确认中说明，不能将本功能视为系统剪贴板访问控制。
- 独立悬浮提醒默认关闭，申请 `SYSTEM_ALERT_WINDOW` 前先解释原因和限制，用户确认后才打开
  系统授权页。悬浮窗仅显示通用状态，不读取页面、不显示正文、不直接清理；锁屏、撤权或进入
  本应用页面后移除。该权限不保证后台监听可用，也不提供读取任意选中文字或删除其他应用历史的能力。
- 主动检查当前项无需等待复制回调，检查后仍进入确认页并遵守独立的身份认证设置。未收到可访问
  元信息时不声称剪贴板一定为空；系统明确拒绝访问与操作失败分别反馈。
- 前台检查和清理使用可撤销的窗口焦点授权，不要求 ZeroInput 为当前输入法；该授权不提供后台
  监听能力。自动模式经用户明确开启后涵盖已有当前项，恢复防护或返回设置页时也尝试处理；
  监听和提醒本身不授权删除。后台清理仍校验存活服务与当前输入法身份。
- 已 root、系统镜像或无障碍服务被恶意控制的设备不在可防御边界内。
- 输入内容不会写入日志；问题报告不得自动附带输入内容。
- Debug 测试包的输入诊断栏仅显示当前编辑器包名、公开 `EditorInfo` 类型/选项、subtype、
  隐私策略、语言和引擎状态，用于排查第三方输入框兼容性；不显示输入文本、拼音、候选词、
  周边文本或异常堆栈，不写入日志或文件，会话结束即清除，Release 包不渲染该诊断。
- 默认关闭的短词智能排序仅使用当前输入会话中本输入法成功上屏的最多 16 个中文字符，
  不为模型读取编辑器正文、剪贴板或个人历史。密码、未知类型、邮箱、URI、隐身和禁用学习
  等输入不提供模型上下文。切换会话、结束视图、设置变化、移动光标或重选时清空并使旧结果失效。
  上下文及 token 不落盘、不记录、不联网；只缓存校验过的公开模型文件。应用缓冲区及时清零，
  native 内部临时副本的逐字节清除不能由应用保证；张量和会话在生命周期边界释放。
- AI 工作台默认关闭。在线对话需要同时开启 AI 总开关与联网开关。使用已安装的本地模型时，
  只需开启 AI 总开关和本地对话开关。键盘 AI 面板只处理用户主动
  提交的文本和用户明确选择的会话历史，不读取编辑器周边内容、选区、系统剪贴板、安全剪贴板、
  个人词库、emoji 历史或其他输入历史。密码、PIN、邮箱、网址、隐身、未知和隐私收紧的输入
  fail-closed。受限场景中的 AI 图标仅显示固定的不可用说明，不打开工作台、不加载会话、不发送请求；
  点击后重新校验隐私策略，已显示的旧图标不能绕过限制。AI 网络仅由 OpenAI-compatible provider 发起，强制 HTTPS、无重定向、无查询
  参数或片段，并限制请求、超时、SSE 单行和整体响应大小。流式输出留在面板，只有用户点击
  “插入结果”才提交到当前编辑器。切换会话或编辑器、修改设置、销毁服务或清除 AI 数据都会使旧
  请求失效。开始移除本地模型后，该模型的旧预览也不能再插入。
  编辑器返回后，键盘会再次核对输入框和本轮回答。若期间重新打开工作台，旧操作不会关闭新草稿，
  也不会在新对话中提示重试。键盘不会自动重复写入。
  AI 配置（含 API key）与可选会话历史使用相互独立的 AES-GCM/Keystore 存储，会话保存默认关闭，
  API key 不进入日志、Intent、异常或诊断。
  仅禁用预测建议的普通文本框可使用独立 AI 草稿，AI 仍不能访问个人数据；组合的敏感、标识符、无个性化及用户隐私限制仍拒绝 AI。ADR 0038 的中文候选词频权限不扩展 AI 权限。
  设置中的主动模型检测复用唯一传输，仅发送固定短测试文本，不包含草稿、会话或附件，也不保存或插入结果。
  检测限制输出与超时，关闭弹窗、进入后台、修改配置及清除数据会取消；错误仅显示固定分类，不读取服务端错误正文。
  配置弹窗在临时切换应用时保留当前页面内的有界草稿，仅点击保存后才更新加密配置；
  取消、退出页面或页面销毁时清空输入框，不写入页面恢复状态，继续禁用截屏、自动填充和内容捕获。
- 未知编辑器类型与变体按敏感输入处理，不创建候选引擎、不读取或学习个人数据。
- 普通输入框的 `NO_SUGGESTIONS` 标志保留中文转换。用户于 2026-11-13 按 ADR 0038 批准
  `NO_SUGGESTIONS`、`AUTO_COMPLETE`、`FILTER` 下独立的中文组合候选词频权限：允许有界个人候选读取，
  仅在显式选择且编辑器接受提交后学习。隐式提交、英文个人补全、其他历史、模型上下文和词联想不获新权限。
  密码／PIN、未知、邮箱／URI、明确禁止个性化、隐身及关闭学习优先拒绝，包括组合标志；不使用应用白名单。
  跨进程提交成功分派后，单次学习须在两秒内收到当前编辑会话匹配的选区及组合范围回执。无法确认时仅跳过词频调整。
  回执只使用 Android 已有的选区元信息，待写入操作绑定提交前的删除代次。AI 和隔离草稿不获权限。
  如果提交途中收到系统语言切换通知，输入法会取消待确认的学习，不会因为这次通知再次提交原有输入。
  如果开启隐身或清除词库使写入在最终检查时失效，输入法会放弃这次学习或使用次数更新，不会重试，也不会用它刷新词频。
  表情最近使用、收藏和自定义颜文字也会在加密文件提交前复核操作资格。已经失效的操作不会覆盖原有记录。
  密码与未知输入类型仍优先禁止引擎。准备进度与首次输入提醒只显示固定文案，不缓存或重放按键。Rime 就绪检测仅在
  后台使用固定公开测试文字，不连接编辑器、不学习、不记录正文，检测后清空组合状态。
- 用户词组导入使用固定结构的流式解析，限制为 5 MiB、20,000 条；非法字段、嵌套、重复项和
  超限合并整次拒绝，错误不包含文件内容。加密写入成功后才更新内存，清除操作使旧更新失效。
  自动学习也拒绝不完整的 Unicode 代理字符，避免保存时替换字符造成数据变化。
- 通过文件选择器导入语言包时，先完整读取并关闭来源，再校验和安装。读取没有进展、关闭失败或激活前检测到中断时，保留已安装的词典。
- 语言包目录暂时无法列出或扫描被取消时，保留上次验证过的内存词典和用户选择。刷新成功后，已移除或校验失败的语言包不再可用。
- 同一版本的语言包被替换后，旧列表中的操作不会选中或移除新词典。移除前请在当前确认框中核对包名和版本，已关闭的确认框不会再生效。
- 语言包 manifest 与 JSON 词典在递归解析前限制为 16 层容器，拒绝非标准裸键、单引号、
  注释、NUL 与尾随文档，使用有界严格 UTF-8 解码。无效 JSON 不会回退为行词典或部分激活。
- AI 流中的非字符串正文以及明确的截断、过滤和工具调用终止不能成为可插入或可保存的完整结果。
- 替换语言包时，暂存旧目录失败会保留原目录。新包激活失败时会恢复已暂存的旧包。
  如果旧备份暂时无法清理，已激活的新包仍可使用。安装器会等备份清理成功后再允许替换或移除这个版本，避免旧词典在卸载后重新出现。
- 用户词组和个人颜文字导出前明确提示设备绑定范围，并仅向经验证的空文件派发一次写入；导出文件使用各自独立的
  Android Keystore 别名加密。清除应用数据或删除对应密钥后，既有导出文件无法恢复；用户
  选择的文件位置及其外部同步行为由文件提供方控制，不属于应用内存储的保护范围。
  导出结果不确定时，当前页面自动刷新列表会保留提示。手动重新加载列表不会再次打开导出文件。
  个人词库和颜文字导入均绑定发起选择时的清除代次。打开文件、分段读取、关闭来源后、解密前后和提交前都会检查操作是否仍有效。
  清除未完成时拒绝导入。解析结束后立即清零解密得到的字节数组。导出若在加密期间失效，返回前会清零本次生成的密文。
- 中文配置变化会使旧引擎预热结果及待处理认证操作失效；隐私收紧仍立即取消组合与个性化读取。
  刚开启隐身模式或关闭学习时，系统切换语言也会先应用新的隐私设置，避免提交之前未确认的文字。
  若清除这些文字时输入框重启，旧操作不会切换新会话的语言或清除新输入。
- 简繁转换完全离线，词典固定版本并在构建时校验。生成的拼音索引不含用户数据，不启用 Rime 用户词典。
- 长按删除与候选点击均受会话和手势生命周期约束，失效操作不会延迟作用于新的输入框。
  取消手势时还会撤销候选栏和展开列表中排队的翻页请求。AI 草稿候选栏单独取消，重新翻页只更新当前草稿。
- 成对符号上屏后，仅在原输入连接和已跟踪的提交区间仍有效时将光标放到符号中间。
- 返回或横滑切换表情分类时取消条目点击。表情格子被复用后，之前的按压随即失效。切走面板会取消待处理的点击并关闭表情菜单，即使马上返回也不会补选。
- 如果检查隐私设置时输入会话已重置，之前的表情选择、搜索和管理操作会取消。表情上屏前会再次确认当前面板、输入框和所选条目仍然有效。
- 外部光标移动只结束已有组合并清除旧候选，不读取周边正文，不学习该次组合，也不重写新选区。
  即使输入框最初没有提供光标位置，移动后也会撤销旧的光标预测。与当前输入位置不符的旧选区通知不会改变英文句首大写提示。
- 自选键盘背景只接收用户通过系统选择器授权的图片，限制实际字节、源像素与解码尺寸；后台重编码去除
  元数据，以独立 AES-GCM/Keystore 密钥加密保存在 noBackupFilesDir。读取长度与声明不符或图片结构
  不完整时，保留原背景。删除或恢复默认时，旧导入及预览请求失效。即使有文件无法删除，也会尝试
  清理其余副本和专用密钥。若清理未完成，可在外观页重试。无新权限、联网、URI 长期授权或全局明文图片缓存。
  背景不透明度只混合键盘本身的背景，不使文字或窗口变透明；磨砂样式不截图、不读取其他应用。
- 键盘外观预览不连接输入框或个人数据，设置窗口禁止系统截图和预览；更换主题会清空旧视图绑定并取消旧交互。数字布局仅使用
  输入框公开类型信息，不改变 PIN、密码和未知编辑器的隐私策略。
- 内置中文引擎统一使用 Rime，移除测试词典引擎；九键布局切换仍校验
  预热请求身份；九键读音替换限制字符和长度，选择历史仅存在当前会话中，清空或关闭时释放。
  切换输入框或在对话和任务草稿间切换时，键盘会清空上一段输入的候选和读音。
  离开草稿后，读音栏只显示当前输入框的选项。


AI 工作台的联网例外及剩余风险见 [ADR 0015](docs/adr/0015-ai-workbench-boundary.md)。
AI 内容确认页当前为非导出内部入口；文件、图片、音频仅由系统选择器主动挑选。
确认页不联网、不返回文本；内容两分钟内经普通输入框 AI 面板再次领取后，才可显式提交。
最多两个附件、总计 1 MB，文本限严格 UTF-8 和 16,384 字符；只支持 TXT、JPEG/PNG/WebP、WAV/MP3。
无持久 URI 授权、附件落盘、自动页面读取、相册扫描或录音。会话、设置变化及超时撤销临时内容。
Provider 可配置多组，图片与音频能力按模型声明；敏感编辑器仍拒绝 AI，附件不写入会话历史。
只有工作台主动提交的文字、所选上下文、附件与会话会送至配置的服务商；服务商的数据保存政策不受本项目控制。
关闭联网不影响离线输入与安全剪贴板。AI 草稿采用独立转换会话，不读取或学习个人数据；取消、
截断和过期结果不可插入。API key 弹窗始终使用屏幕保护；键盘及 AI 面板仅在隐私模式开启时阻止截图和录屏，所有会话正文只作纯文本处理。

页面上下文的截图入口必须由用户逐次触发，并受 AI、联网、会话和隐私策略共同约束。
截图只在内存中交给本地 OCR，完成或取消后立即释放 Bitmap；不写文件、不上传、不后台重试。
当前包没有可审核的整页 OCR 模型，因此截图 OCR 适配器保持不可用；单字手写模型不承担整页识别。

Expression-search input is a bounded, memory-only local conversion draft with no
personalization, learning, external-editor read or network port. Search/session
invalidation closes the draft and rejects delayed preparation results. Expanded
panels remain inside the existing IME window and its visible touch region; no
application-overlay permission is used for handwriting or panel expansion.

Repeated internal selection imports revoke the old draft and authentication before
starting a fresh review. Management additions keep mutable text only through
authentication and the bounded background write, clearing it on cancellation,
rejection or completion. AI storage rejects duplicate fields and missing required
current-format fields without replacing the encrypted data. These controls do not
change stored formats or grant access to other applications' clipboard contents.


AI 模型列表仅在设置页点击“获取可用模型”后请求，必须已开启 AI 与联网开关。
请求只携带当前填写的 API key，不发送输入、草稿、历史或附件；仍由唯一 HTTPS Provider 执行，禁止重定向。
远端列表有大小与数量限制，只使用模型 ID，不据此开启图片或音频权限；勾选并保存后才更新加密配置。
模型检测必须收到真实完整回答才显示可用；HTTP 200、HTML 页面或模型列表成功不代表生成可用。
修改配置、退出页面、退到后台和清除数据使旧检测或列表结果失效。排队请求绑定原配置，不能使用后来切换的密钥。

AI 面板快捷切换仅能选择当前 Provider 已保存的模型，并清空草稿、附件和旧会话上下文。
图片与音频能力以实际请求的模型校验；新会话与切换模型均撤销旧请求及延迟结果，不自动发送。
流式成功必须同时收到正常文本结束与 DONE；工具调用、结束后续写、多候选和缺少结束标记均拒绝。


页面文字引用是用户于 2026-10-07 批准的独立默认关闭能力，见
[ADR 0019](docs/adr/0019-explicit-page-references.md)。仅在合格输入会话点击“引用页面”后读取
源应用当前可见的非编辑无障碍文字，默认不勾选，用户选择并点击发送后才进入唯一 AI Provider。
受系统绑定权限保护的服务只监听窗口元信息以撤销旧内容，不后台读取正文、不截屏、不执行手势，
不读取系统/安全剪贴板。密码、编辑节点、不可见、被遮挡及平台标记敏感的内容排除；普通文字仍
可能含敏感信息，页面是否完整公开及敏感标记是否正确取决于源应用。
未选快照 30 秒到期，复选框只显示有界预览；切换来源、输入会话/面板/会话/模型、锁屏、撤权、设置或清除数据使旧请求失效。
窗口状态或窗口集合变化都会撤销旧引用，即使来源标识被复用；事件回调不枚举窗口或读取节点。
显式取消生成也清除所选历史与引用，普通草稿编辑仅停止输出。发送及插入前再次检查代次。
来源标识不离开设备，引用不能成为系统角色或触发工具。
原始引用不落盘，但用户开启会话保存后，保存的提问与回答可能包含引用信息。
会话重命名沿用加密格式；上下文逐条选择独立于历史存储，超限不静默截断，过期操作不能恢复已删除数据。


## 2026-12-31 audit follow-up

重复的系统语言通知只在原输入框、前台资格和配置均未变化时保留私密草稿，旧操作仍会撤销。输入框未确认写入时，请先核对内容。键盘不会自动重试，也不会把结果不明的表情记入历史。安全剪贴板确认期限从身份认证成功时起算。

设备任务只对本次选择且经逐次批准的单个文档请求删除。系统提供方必须支持删除，临时写入权限仍须有效。结果不明时不重试。附件检查可取消，迟到的结果会被丢弃。截图遮挡失败时不返回图像。末轮仅接收任务总结。详见[威胁模型](docs/threat-model.md#code-review-follow-up-2026-12-31)。

## 2026-12-29 audit follow-up

The keyboard shows the attachments selected for the next AI request and
lets the user remove them before sending. A history preview grants no right
to insert text. Leaving settings dismisses any pending AI deletion prompt.
Device tasks require explicit observation consent. Hidden controls cannot
change the allowed apps, and an executor rejection cannot make a consumed
approval reusable.

Disabling or removing a language pack drops its active registration even
if the next scan fails. Cancelling a document operation prevents a late
result from affecting a new request. If a write has already started, check
the destination before trying again. The app never retries it automatically.
A successful foreground clipboard check confirms only that check. Background
monitoring reports its registration separately.

## 2026-12-26 audit follow-up

A pending chat save delays user navigation only. Locking the screen, revoking
access or clearing data still cancels delivery. Device tasks check model media
support before capture, bind the selected file type and retain per-operation
approval. Optional Responses fields still undergo local validation. Physical
scroll directions require an exact platform action. Existing-record writes
need the permissions for both lookup and mutation. Camera cleanup covers
setup failures and late handles. None of these changes adds a permission,
network destination or persistent field.

Clipboard overlay approval is tied to one foreground dialog and preference
revision. It cannot reinstate an earlier cleanup policy. Vault confirmation
uses list metadata only and retains the existing authentication requirements.
Saved chat updates compare the original snapshot, and deleting one chat
revokes that selection across the keyboard and assistant. The import inbox
schedules cleanup and checks its deadline again at claim time.
History rename and deletion also check a per-record revision under lock.
The revision contains no message text and is never persisted.
Deleting another chat preserves the active reply and pending prompts.
Workspace reset, lock and data clearing revoke pending history edits.
Pending chat switches and unresolved history selections block submission.
An unsuccessful load keeps the draft pending until the user selects a
destination. Reading an approved SMS uses only the latest inbox message
from the specified address.

The vault, expression library and personal dictionary block access as soon
as clearing starts. A second generation change retires operations started
during deletion. The foreground clipboard import prompt expires on pause
or a change to the reviewed guard preferences.

Device approval displays the bounded values used for calendar writes.
Invalid response types and unavailable approval descriptions fail closed.
Selecting a replacement retires the previous attachment. An interrupted check
or an invalid target requires another choice or an explicit skip. Stopping
a read revokes delivery immediately. Provider cancellation runs in the background.
Document tools reject unsupported names and malformed text before approval.
Only verified search result URL fields can produce source buttons. Remote
catalog review and tool dispatch have separate outcomes. If a dispatched
operation is interrupted, check the target before considering another attempt.
The [threat model](docs/threat-model.md#review-follow-up-2026-12-26) describes
the remaining timing and provider limitations.

## 2026-12-20 audit follow-up

Deleting an entry or clearing the secure clipboard locks the old management
list. Viewing the remaining labels requires fresh authentication. Disabling
the vault hides the labels and keeps the encrypted data. It also invalidates
an outstanding first authentication, including a success queued for delivery.
Reenabling the vault requires a fresh request. AI conversation,
context, connection and Skill writes recheck their caller's authorization
immediately before publishing the staged file. A cancellation after that check
can still leave a completed write. There is no automatic retry.
See the [v0.8.1 regression checks](docs/releases/v0.8.1-validation.md).

## 2026-10-08 review hardening

The independent **Clear secure clipboard** command permanently deletes all private
vault entries and their body/index keys after explicit confirmation. It works while
the feature is disabled and never reads content or grants read access. Turning the
feature off retains entries; clearing personalization keeps its stated scope.
Deletion invalidates old work before waiting for storage and reports incomplete
cleanup; retry is required after failure. Management authentication drafts expire
after 30 seconds, with worker-side deadline checks as well as timer cleanup.

Language packs reject special ZIP entry types, including symlinks, and reject a
whole dictionary when any declared payload fails bounded UTF-8/hash validation.
A usable code starts with an ASCII letter after normalization and permits
only ASCII digits in subsequent positions. The reader determines column
order before validation. A failed check discards the row without reversing
the fields. JSON codes and candidates must be strings. Tab-delimited rows
must have two nonempty leading fields. The 50,000-entry limit counts distinct
code and candidate pairs across all files. Validation continues beyond that
limit. Installation and re-enabling require at least one usable entry.
The installer checks cancellation during extraction, hashing and dictionary
reads and again before publication. Failed imports leave the previous pack in place.
ZIP64 and multi-disk archives are unsupported. AI context reference rows use short
previews unless the user explicitly opens full preview; leaving the pane or resetting
the panel removes that full display. Focus checks release their temporary root node.
Immutable JVM strings and platform copies cannot be securely
wiped. No new network path, permission, component or storage format is introduced.

AI conversation-storage failures preserve a completed answer only within its existing
valid session. Editor, context, settings and data revocation still reject insertion
and stale storage feedback. Page-reference settings guidance shares the broker's
enablement policy and never bypasses the editor privacy check.
## AI device agent

The AI device agent is an opt-in side-load/private-distribution feature. It is
disabled by default and requires an in-app disclosure, an exact target package,
an approval policy and Android accessibility authorization. The service is
protected by `BIND_ACCESSIBILITY_SERVICE`; authorization alone does not start a
task. The feature is separate from the read-only page-reference service.
Action categories default to none until explicitly selected, including screen
observation. Opening settings or enabling the agent does not grant categories;
existing explicit selections are preserved.

The accessibility action catalog remains fixed to `wait`, `back`, `home`,
`scroll`, `click`, `long_click`, `swipe`, `input_text`, `ime_action` and
`open_app`; `open_app` is restricted to the selected target package. Stage 6 is
a separate set of independently disabled, high-risk tools. When a user enables
one category and grants its Android permission, the model may read or operate
only the explicit target for the current task: up to five active notifications
for one package; one selected file/media URI; four non-security system settings;
one camera frame or one-second microphone sample; one SMS/call record or one
send/dial operation; and one contact or calendar record/create/update/delete
operation. Clipboard contents, payments, installation, permission grants,
shell, root, ADB, Shizuku, bulk scans, background rules and screen recording
remain unavailable. Full support means the complete fixed catalog and cannot
bypass system security.

The model receives an independent task draft, a bounded current-window
accessibility snapshot and redacted action results. It never receives host editor
text, selections, system/private clipboard data, personal dictionaries or emoji
history. Package/window/snapshot/session-generation checks run before every
action. Password, PIN, email, URI, payment, OTP, verification-code and
platform-sensitive fields are rejected for observation and text input, even when
the node otherwise looks editable. Android text input variations for email and
URI are treated as sensitive when the source application does not provide a useful
label.
Unknown tools and arguments, duplicate call IDs, stale snapshots, lock screen,
service loss, app switching, cancellation and timeout fail closed.

The screenshot setting is separately stored and defaults off. The standalone
device-task page requires a fresh per-task confirmation; on API 30 and above a
single bounded JPEG may be captured while the target window and task token are
valid, encoded as a native image part for the configured provider, and cleared
when the snapshot or task ends. Unsupported, oversized or expired captures are
discarded. Device-agent history is memory-only by default; task text, node text,
action arguments and tool results are not logged. The AI panel and standalone
Activity use independent task drafts, and Activity recreation reattaches to the
in-memory coordinator timeline without starting a second task. A late observer
gets a generic completion status even when delivery of the original answer
is still queued. The task may
continue while that Activity is behind the selected target app; changing away
from the target app revokes it. Android 16 emulator coverage exercises public
fixture capture/redaction, JPEG limits, one-use approval/click, foreground change,
screen-off and service revocation. Physical-device and live-provider acceptance
remain separate. Activity instance recreation and a fake provider exchange are
also covered; process-death, physical-device and live-provider acceptance
remain separate.

Stage 6 is implemented under per-capability gates and remains disabled by
default. Each operation requires the task disclosure, capability switch,
foreground target, unlocked device, relevant Android permission and a fresh
one-use approval. Selected URIs and sensor results stay in memory, are bounded
by the remaining provider attachment budget, and are cleared on cancellation,
revocation, task end or delivery failure. Read or captured content may be sent
to the configured provider only after the operation is approved; provider
retention is outside ZeroInput's control. Notification-related follow-up
actions still require a fresh approval in the current task; background rules,
screen recording, bulk scans and general file management are still excluded. See
[ADR 0026](docs/adr/0026-ai-device-agent-stage6-minimal-capabilities.md).
Telephone actions accept only conventional numbers containing 3–15 digits and
an optional leading `+`; USSD/service-code characters and invalid plus placement
are rejected. Stage 6
approval is tied to the current snapshot, and its overlay uses `FLAG_SECURE` to
protect displayed targets and message bodies from ordinary screen capture.
See [ADR 0025](docs/adr/0025-ai-device-agent-boundary.md).

# Public dictionaries

Foreground dictionary settings have a separately approved HTTPS download boundary
(docs/adr/0020-public-dictionaries.md). File downloads use HTTPS throughout,
including QQ packages advertised with a legacy HTTP address on its official CDN.
Only public catalogs and files are requested. Input, learning and clipboard data
remain offline. Downloaded data is bounded and
parsed before atomic publication. QQ/Sogou user uploads are never bundled.
Only reviewed, pinned Wanxiang data/model assets enter the APK. Weekly updates
require a reviewed PR and never merge automatically.

Catalog name conflicts include oversized entries. Installation rejects a
dictionary if an entry would be read back as a comment. A broken resource
download requires explicit repair or removal. Language pack tags must parse
strictly and map to an implemented language. Language pack and personal
backup imports use cancellable picker reads with a 120-second deadline.
File providers can delay descriptor release, but late copies cannot publish.


## Optional public model data

Full and lightweight distributions share the same privacy policy. Optional LTS
and handwriting downloads require explicit settings actions and contain no input
or personal data. Only supported resources from this project's reviewed catalog
and immutable Releases are allowed. Files are bounded and hash-verified before
atomic installation. Executable downloads remain prohibited. See
[ADR 0021](docs/adr/0021-optional-public-resources.md).

An interrupted registry commit retains its previously published state.
A malformed resource registry disables all packs pending explicit recovery.
Recovery keeps existing resource files until a later update can verify which
files are unused. An earlier update cannot clean up files after a newer one
has published its own list.
Unreadable registry paths also disable optional resources and block updates
until storage is available again. Public dictionary cleanup requires a complete,
validated installation list. If offline restoration cannot read or save the
table selection, downloaded replacements and extra dictionary settings stay
in place. A bulk restore updates the download list once.
Language-pack startup recovery checks the restored package before exposure
and removes interrupted staging data.

The keyboard revokes in-flight secure paste on screen-off and discards any
late plaintext result.

Package compression keeps all core dictionaries offline. XZ decoding is bounded
and hash-verified before atomic activation on a worker. Optional Mini downloads
contain only the reviewed model and vocabulary. Graph updates require a compatible
app build; no remote native libraries or scripts are accepted. See ADR 0022.

Runtime artifact validation uses the source-controlled ONNX AAR/per-ABI lock;
generated build stamps cannot redefine trusted hashes. GitHub dictionary catalog
addresses receive the same validation as download destinations. Private clipboard
index failures show a generic error without reading body text; repairs require
authenticated management and retain deletion-generation checks. No stored format,
permission or authentication boundary changes in these review fixes.

Dictionary management keeps local names and entry edits in a dedicated encrypted
store, never in public/native dictionary files. Private input bypasses the overlay.
Learning from a selected replacement requires an active edit with matching
displayed text and reading when the worker resolves the selection.
Restore-original and global personal-data deletion revoke old saves; global deletion
also removes the dedicated key. Redownload keeps edits and uses only the approved
public transport. Editor forms retain their original deletion generation, so a
delayed UI revocation cannot let an old Save recreate reset changes. Local edits
recheck cancellation after encryption, before replacing the saved file. Pending
resets and clears prevent readers from returning the previous rows. Entry
edits and renames also check the displayed local value under the write lock
so an older form cannot overwrite a more recent change. Bundled
replacements require the reviewed archive hash. Logical built-in deletion retains
APK originals and mandatory basic characters. See
[ADR 0023](docs/adr/0023-dictionary-management.md).

AI protocol selection is explicit (Chat Completions, Responses or Anthropic
Messages) under the existing sole HTTPS transport. There is no automatic route
retry, redirect or content-based protocol detection. Responses uses `store: false`;
only selected local context is sent. Audio remains Chat-only. Partial/tool output
cannot complete, and HTTP errors expose fixed categories/status without reading
server bodies. The user-approved format-5 reset deletes old Provider credentials
and their isolated key; saved conversations are unaffected. See
[ADR 0024](docs/adr/0024-ai-provider-protocols.md).

Provider addresses reject invisible Unicode format characters before network I/O;
they cannot disguise an additional route suffix or bidirectional path. New providers
have no prefilled destination. These checks preserve configuration format 5 and do
not clear saved credentials, retry routes or relax HTTPS and redirect restrictions.

Review hardening (2026-10-18) adds precommit rollback for clipboard mutations,
explicit capacity failures, bounded AI JSON nesting and actual editor-policy
checks. Clipboard metadata is cleared when management authentication is cancelled.
The body remains authoritative: process termination between index and body writes
can require authenticated index reconciliation; this is not a crash-atomic two-file
transaction. JVM model strings cannot be reliably wiped, although whole-file
plaintext String decoding was removed. Settings deletion completion survives page
recreation within a process, not process death.

Public blob hashes may be reused only within the process after complete verification
and unchanged dev/ino/size/mtime/ctime identity. Unsupported filesystems retain full
hash checks; no persistent metadata-only trust is introduced. Privacy gates cover
merged manifests, qualified resource overrides and accessibility key filtering.
Resource publication uses hash-pinned wheels, reviewed main ancestry, and separate
read-only build/write publication jobs. See the [threat model](docs/threat-model.md)
for verification limits.

## Optional on-device inference

Public model downloads are confined to the pinned revisions and HTTPS routes
in ADR 0048 and ADR 0051. A download carries only the public file request. Staged sizes,
hashes and GGUF metadata determine activation. Model selection, encrypted local
history, editor-bound previews and recording authorization stay at the app
boundary. The keyboard stops on cancellation and clears its audio buffers.
After the space key is released, losing focus or replacing the keyboard
still cancels pending dictation, even if the same editor remains open.
The recognizer wipes its dedicated output buffer after each decode attempt.
The assistant and keyboard each remember a local catalog ID across restarts.
These preferences contain no text or credentials. AI data clearing removes both
choices. Removing weights clears the matching choice and keeps the local route.
Public weights are removed separately from AI drafts, history and credentials.
The model-conditioned carrier protocol remains host research. [ADR 0048](docs/adr/0048-optional-local-models.md)

## Reviewed Rime cache verification (2026-10-26)

Reviewed Rime artifact build checks use explicit failures, including under Python
optimization. Missing default shared build directories are recovered from checked
APK assets before native verification; a surviving installation marker alone does
not validate the cache. These changes add no download or personal-data access.

Ordinary typing requires none of the ten device-agent runtime permissions. The
agent settings expose a permission request only for the selected capability
while AI and the disclosed agent scope are enabled. The user selects a single
operation and confirms the Android prompt. The settings recheck eligibility at
confirmation. An Android grant does not approve any subsequent task action.

## Stage 6 cancellation clarification (2026-10-24)

Record reads propagate Android cancellation signals. Cancellation prevents
later accesses and stale result delivery, but cannot roll back an already
dispatched provider write, SMS or call, or forcibly interrupt a provider that
ignores cancellation. Such operations are never automatically retried. Contact
rename/delete refuses aggregates with multiple raw contacts rather than
selecting an account implicitly. See `docs/adr/0026-ai-device-agent-stage6-minimal-capabilities.md`.

### Cursor-local deletion and private-copy access

Incognito enablement requires confirmation of system Copy/Cut limitations.
It does not block other apps from using the system clipboard or add collection.
Private editor-selection drafts cannot be forwarded to the AI inbox; their
in-memory request rejects extraction even if a stale UI callback is invoked.

The keyboard's private-copy shortcut uses the same explicit, bounded selection
import and authentication flow as the clipboard panel. It does not read the
system clipboard. Backspace may inspect up to 64 UTF-16 units and their supplied
style metadata to preserve emoji boundaries. A custom label alone cannot
authorize deletion of multiple characters. The keyboard delegates one Delete
gesture to the editor if it receives no text, an oversized reply, or a character
it detects was cut at the deletion boundary. It skips the contents of oversized
replies. A short response alone cannot establish where a replacement span begins.
If a span splits a detected character, a deletion would cut through an
earlier icon, or the visible text cannot establish flag pairing at the start
of a span, the keyboard leaves deletion to the editor.
It does not retry a rejected gesture with a guessed character count.
Editors that omit boundaries or ignore Delete may still require another press.
Cursor text is never retained or used for learning.

An editor can apply a composing region before reporting it. If cleanup fails
before that report, Backspace sends one Delete gesture without reading
surrounding text. This avoids deleting text before a region that may still
be present. A late cursor report from a preceding commit can look like a
successful cleanup. While that ambiguity remains, the editor continues to
handle Backspace. The guard alone never authorizes access to a selection.

A reported cursor move or a new edit cancels pending deletion and prevents
fallback Delete or Enter even within the same text field. If the editor
reports a new selection or starts a new edit during key down, a failure
on key up cannot discard that selection or the new edit's pending receipt.
An idle session can revoke pending learning without replacing text in the editor.
After a refused language switch, a delayed acknowledgement of the original
spelling keeps it editable. If the editor already reported its replacement,
the keyboard cannot use the old composing span to clear text.

## Isolated clipboard acquisition research

The 2026-10-31 clipboard development plan's P1 prototype exists only in the
androidTest APK. Its exact source exception permits fixed public samples on an
explicitly selected disposable emulator; existing clipboard metadata causes the
platform test to skip without reading, exporting or replacing the existing text.
Production vault reads follow [ADR 0046](docs/adr/0046-foreground-vault-import.md). No vault format, permission,
AI access or unattended collection is enabled by this prototype.

The audit hardens fixture cleanup against missing ownership/observed replacement
and removes payload-bearing comparison diagnostics. Direct private-selection
handoffs check their five-second monotonic deadline when consumed as well as
scheduling cleanup; delayed main-thread callbacks cannot authorize stale tokens.

## Dictionary source updates

The approved 2026-11-01 source split preserves sixteen dictionary categories:
fourteen data-only upstream tables and two explicitly retained reviewed tables.
Proposals pin source revisions, archives, normalized outputs and fixed model asset
IDs. License/scope changes, missing/duplicate tables and hash/size mismatches fail
closed. Staged preparation and rollback protect existing reviewed inputs from
handled failures. The bot rebuilds matching default Rime artifacts, verifies
branch ownership and uses an exact lease; merge and publication remain explicit.
See docs/adr/0028-dictionary-source-split.md.
## AI interaction follow-up (2026-11-01)

Standalone chat supports a bounded, memory-only pending-message queue. Leaving
the chat, stopping, changing context/model/settings, locking or clearing AI data
discards pending messages. Device operations remain single-task and never replay
after cancellation. Tool availability is an informational view of existing gates;
it grants no permission. Task examples fill drafts only, and screenshots require
fresh consent for every task. A dispatched platform write may already have taken
effect when stopped; check its result before starting another task.

## Isolated draft editing (2026-11-12)

Caret placement and middle editing affect only the active private, keyboard AI
or expression-search buffer. They do not read or move an external editor cursor.
Masked private prefixes require the existing explicit reveal before positioning;
busy views and obsolete gestures cannot move the caret. The draft rejects
obsolete taps before editing. Such taps cannot renew the steganography
workspace timeout or finish input in a hidden secret field.
The draft checks character boundaries directly in its mutable buffer.
This avoids copying the draft into a string for caret placement or deletion.
Text displayed or explicitly submitted can still exist in immutable strings.
See [ADR 0037](docs/adr/0037-isolated-draft-caret.md).

## Direct text encryption

The keyboard can encrypt a local draft and insert the ciphertext once.
The ordinary private draft submit commands still disclose plaintext to the
destination app. The encryption command bypasses private draft saving, even
when saving on submit is enabled. Decryption requires a separate action.
The keyboard masks the result and never inserts the plaintext into the
editor. It retains no password, random key or file factor for recovery.

Paste replaces only the plaintext or ciphertext field. The system source
can change before the read and may remain in clipboard history. A vault
read clears the old draft, requires authentication and foreground confirmation,
and returns once to the matching editor's new encryption panel within
30 seconds. A paired key file and vault entry must both succeed.

Saving a decrypted result to the private vault requires a separate tap,
fresh authentication and confirmation before the original 30-second result
deadline. Confirmation also enables the vault if it was off. A saved entry
remains encrypted until deleted. No command writes a decrypted result to
the system clipboard. See [ADR 0050](docs/adr/0050-cipher-clipboard.md).

The destination can keep, modify, truncate or replay ciphertext. Observers
can recognize the format and estimate message size. Authenticated decryption
cannot establish who sent a message or whether it is new. A weak passphrase
or predictable key file enables offline guessing. Keep shared secrets separate
from messages. Master key lengths and layer counts do not measure security
strength. See [ADR 0049](docs/adr/0049-direct-text-encryption.md) for supported
profiles, file handling and [the threat model](docs/threat-model.md) for
remaining exposure.

## Text steganography, 2026-11-18

Hidden messages use offline authenticated encryption, isolated drafts and
transient credentials. Every selected layer and the exact cover must authenticate
before any secret is displayed. The default result is local and masked; editor
insertion and authenticated vault saving are separate explicit actions. Credentials
are never saved; losing a required factor makes recovery impossible.

The distributed layout depends on public cover bytes. A format-aware observer can
recover the encrypted envelope. Shared text with even a surviving end marker or
visible version prefix is restricted to local carrier handling.

Unicode hidden characters and visible Base64url are detectable and can be altered
or removed by destination apps. There is no undetectability or delivery guarantee.
Release activation of natural wording requires the design's capacity, reading
and detector gates. Generic GCM/cascades do not add key-bit
strengths or imply certification. Managed crypto/engine/View copies cannot promise
complete erasure, constant-time behavior or protection against a compromised OS.

The [P1 themed-verse tools](docs/themed-verse/p1.md) are an offline host
experiment for public fixtures. The public profile digest and canonical
surface are checked on receipt. The visible length can expose a compression
bucket. Treat the published keys and outputs as public test data.
The [P2 public regression experiments](docs/themed-verse/p2-results.md) also
use isolated emulator deployments for bounded key replay after authentication.

The [Android Debug verse workbench](docs/themed-verse/android-test-build.md)
runs the frozen scenery profile with a packaged public test key and public
fixtures. A private, non-exported page shows the canonical complete carrier
and authenticated result in memory. Treat these inputs and outputs as public.
The Debug keyboard workspace also offers the explicit five-character verse
trial for private drafts. It uses a user-supplied or newly generated 256-bit
random shared key, a profile-specific authenticated binding and canonical
whole-carrier validation before decryption. The public fixtures have their own
binding. The trial uses the existing foreground lifetime and private source
controls. Its public text can expose the message's length bucket.
[Proposed trial protocol and release gates](docs/adr/0041-natural-wording-trial.md)

The host-only compact seven-character trial uses public fixtures. Its capacity
fallback binds the frozen character mapping and dictionary and verifies the
complete authentication tag before bounded decompression.
[Host trial scope and checks](docs/natural-wording-steganography.md#compact-seven-capacity-repair)

Carrier sources include bounded editor selection, plain-text share/PROCESS_TEXT
and newly authenticated private-vault reads. In the steganography workspace,
the COVER/SECRET/CARRIER long-press menus also offer one-shot system paste
when enabled. The adapter rejects non-text, multiple, invalid and oversized
items. It never observes,
coerces URIs, writes back, collects automatically or shares with AI. Vault source
reads retain fresh authentication and foreground confirmation, clear old drafts,
and return only to a new isolated workspace for the original eligible editor.
No new permission, exported component, network or AI access is introduced.
File grants are temporary and never persisted. Lock/settings/session/source changes
revoke operations, pending results and file factors. See
[ADR 0039](docs/adr/0039-text-steganography.md) and the
[validation record](docs/text-steganography-validation.md).

Review follow-up separates the save draft's 120-second pre-authentication budget
from the at-most-30-second confirmation/grant window. The write buffer is created
only after the foreground confirmation click; authentication callbacks never write.
Cancelled authentication can be retried before draft expiry. File reads have a
120-second limit with cancellation and a distinct timeout notice. Failed internal
launches wipe their handoffs immediately. Carrier-derived decryption parameters
cannot be changed, pending composition is included in validation, and allocation
failure releases partial results and reports failure without weakening the KDF.
Replayed or missing handoff tokens cannot consume or discard a newer valid draft;
matching-token expiry and deletion-generation checks still wipe revoked content.

The approved direct private-save commands cover secret plaintext, exact public
cover, detached ciphertext and the complete carrier. Saving consumes the workspace
and still requires fresh system authentication plus foreground confirmation. Draft
save never accepts the credential field. Encryption keeps its bounded plaintext
output only within the existing 30-second preview window; revocation clears the
owned result bundle. Detached ciphertext reuses the visible v1 block and requires
the exact original cover for authentication. It grants no AI or system-clipboard copy path
and changes no encrypted envelope or private-vault storage format.

### Audit hardening, 2026-11-18

AI application snapshots retain no provider keys and the encrypted configuration
repository has no plaintext cache. Explicit requests load selected credentials
on the worker with snapshot revocation checks. Protected settings drop loaded
credentials and drafts on stop. Immutable JVM strings cannot be reliably erased.
After a failed save, settings must reload durable providers before another edit;
both activation switches remain off and transport stays revoked until a successful
explicit save. Equal metadata reloads preserve queued-request snapshot identity,
while explicit saves, changed settings and revocation invalidate old requests.
Language-pack text parsing bounds raw lines and fields before splitting. JNI
exports preserve pending Java exceptions and contain native exceptions with
content-free errors and resource leases. Distribution checks require all native
libraries in every requested ABI. Android 8 empty-item suppression is limited to
the clear interval and at most one second; same-interval replacements and the
platform's non-atomic compare-and-clear remain limitations without payload reads.

The follow-up review keeps cancellation and fatal failures out of normal input
fallback values and reports rejected asynchronous deletion. Existing clipboard
read grants remain consumed before decryption; failed deletion needs fresh
authentication. Model transport now applies write and whole-call deadlines using
the existing OkHttp dependency, with no proxy, cookies, cache, redirects or
retries and no new endpoint authorization. Privacy checks include native sources,
data assets and Gradle logic, plus constraints inside approved adapters. Static
matching remains a defense in depth and cannot prove the absence of obfuscation.
See [follow-up verification](docs/audit-archive/2026-11-18-followup-verification.md).

The second review reproduced full-tree JSON dictionary memory exhaustion under
a 128 MiB JVM heap. Dictionary parsing now folds strict streaming events into
bounded rows and retains syntax/hash validation after the row budget. Explicit
token/object-key limits bound parsing state. Owned CMake, host scripts and
version catalogs also enter the privacy gate; existing host build/release
fetches retain separate exact entry points. These checks do not treat unused
vendored network code as an enabled Android transport or prove all runtime
behavior. Current status is in the [updated audit](docs/audits/2026-11-17-code-audit.md).

The 2026-11-19 Encrypt and insert action explicitly authorizes automatic encoded
insertion after self-check into the original bound editor. Generate only still
requires a later insertion click. No Send or automatic plaintext insertion occurs.
Private temporary input now masks all committed characters by default, including
short drafts; explicit reveal and lifecycle clearing retain their existing scope.


Stego random master material accepts canonical 32..512-byte Base64url credentials
and generation at 256..4096 bits in byte increments. Existing 32-byte credentials
and the envelope/vault formats are unchanged. HKDF and each cipher keep their
existing widths; longer material is not a claim of 512/1024/4096-bit cipher strength.

## Local biometric message credentials

The personal notes credential requires both the exact passphrase and a fresh
biometric-authorized Keystore MAC for each message operation. The original
device key cannot be recovered from a copied envelope. See
[ADR 0040](docs/adr/0040-local-biometric-message.md) for enrollment and key loss.


Language mapping applies to an already encrypted message. Custom dictionaries are public local settings. Preserve the complete carrier and the ordered dictionary when exchanging messages.

### Optional AI enablement

The standalone AI launcher is disabled on installation and follows the AI master switch. Ordinary AI chat does not require device-agent accessibility access. Enabling or re-enabling the device agent requires fresh risk acknowledgement. Its disclosure explains approved interface observation and actions, possible mistakes and external-provider data handling. Local input remains offline. Explicit AI requests send selected content to the configured provider, whose privacy and security practices the user must assess. Additional data categories retain their independent consent gates.
