# Architecture

An eligible input session owns the prepared private lexicon indexes. Revocation detaches their holder without waiting for the storage worker. Standalone management reads use operation-local indexes. The English seed prefix index is immutable and shared across editors and local drafts. A worker prepares it while literal typing is available immediately.
The index stores the first three characters of each prefix path. Longer keys
filter at most sixteen ordered entries. Crowded prefixes retain their full
index. The original typed spelling and its Space behavior are unchanged.

The personalization queue checks the session generation and frequency
revision again after an in-memory lookup. It also rechecks a cached page's
selection eligibility after copying its rows outside the lock. Ordinary
frequency updates preserve selectable rows. Only a pending query in a
still-eligible view may reuse prepared Chinese dictionary filters. A clear
request detaches those filters before the worker accepts the deletion.

Personalization revocation and clipboard guard shutdown take a bounded snapshot
of their respective worker queues. A task can start during inspection, so only
successful removal permits cancellation. Running work keeps its generation
checks. Personalization preserves queued deletion requests during revocation.

Twelve of the sixteen bundled public tables use a character-to-reading map
inside each XZ stream. The packer stores exceptional rows verbatim. For
`zi`, `cuoyin`, `fangyan` and `taifeng`, compressing the original bytes
directly produces smaller archives. The worker scans complete rows in an
8 KiB buffer and carries only a partial row across reads. It restores rows
in order and verifies both compressed and restored hashes. Rime and
dictionary management consume the same verified bytes.

E6 keeps ordinary DisplayManager/Presentation ownership in AiVirtualScreen,
with a lifecycle-owned capability dialog and local TextureView. Its fixed public
fixture has no tool executor, private data input or device action connection.

A detached tool run reserves its slot until its terminal callback runs or is
revoked. An ordinary repeated stop cannot invalidate it. A rejected terminal
post releases external resources without accessing the UI. Forced revocation
still invalidates pending delivery.

E5 moves tool-run ownership into an app-scoped bounded runtime with weak UI
observers. Its optional private foreground service owns liveness, never tool
authority. Native assistant session/platform adapters remain in app and use
the existing model boundary; they expose no IME/editor or device-broker port.

E4 follows ADR 0033: `AiRemoteHttpsTransport` owns all new socket I/O and public
DNS enforcement. MCP/search protocol adapters depend on a bounded transport port;
they cannot access model credentials or device/IME ports. Separate encrypted
connection storage belongs to user-data. Reviewed ephemeral catalogs are consumed
through the existing AiToolExecutor task contract with per-call approval.

The public project and application display name is `zero fish input`.
`dev.zeroinput.ime`, Kotlin namespaces, engine resource identifiers, encrypted file
names and Keystore aliases retain their existing identity. Debug uses the separate
`dev.zeroinput.ime.debug` package. App build assets include offline license texts
and source links copied from the repository; they add no runtime network path.

## Dependency direction

```text
app -> ime-core --------> engine-api
 |                         ^
 +-> ime-ui                |
 +-> engine-english -------+
 +-> engine-rime ----------+
 +-> engine-dictionary ----+
 +-> model-scoring --------+
 +-> user-data ------------+
 +-> ai-api (independent contracts)
 +-> language-pack -----> engine-api

app -> security
ime-ui -> ime-core
user-data -> security
user-data -> ai-api
ime-ui -> ai-api
language-pack -> security
language-pack -> engine-dictionary
```

业务层不引用 librime 类型。升级、替换或移除 librime 时，变化限制在 `engine-rime` 模块和语言数据部署器内。

## Runtime boundaries

### Input, storage and task completion (2027-01-01)

The hardware router remembers whether the initial Enter press was eligible
for repeated line breaks. The on-screen key cancels an active touch when the
meaning of Enter changes, even if the label stays the same. Returning from a
local editor restores the visible composition after keyboard initialization.
The session controller owns recovery for a refused whole-preedit deletion
and for a failed transfer to an isolated AI draft.

The Rime runtime can continue on the core vocabulary when the optional
grammar lease is temporarily unreadable. It retries on an idle preparation
after the cooldown, including at the same revision. A confirmed disabled
resource requires no retry. Dictionary restore invalidates open edit sessions
once it claims the edit generation, including on failure.

Expression history and favorites share a serial worker with space for 32
pending writes and one replaceable refresh. A custom favorite checks the
displayed entry against the current entry. A change to another favorite
leaves that comparison valid. A search that exceeds its limit keeps the
composition and caret visible while filtering is suspended.

The standalone chat queue can pause independently of an in-flight history
save and its pending navigation. A transient focus loss requires an explicit
resume. The keyboard displays a device task's final answer in a separate
scrollable result view. The local workflow removes a cancelled validation
from the waiting slot and checks its generation again at delivery.

### Editor and resource lifetimes (2026-12-31)

The IME distinguishes a repeated Android subtype notification from a language
change. An eligible private draft on the same live editor keeps its text and
preedit. The notification still revokes pending operations. A key press retires
old glide work immediately, but only a recognized stroke discards the typed
association context. The English engine receives the Caps Lock state separately
from the typed character. A single shifted initial uses title case.

The expression cache checks the library revision on access. Both invalidation
and delivery refresh the expression suffix of an eligible Rime composition.
The controller preserves conversion order and publishes a new candidate revision
only when the rows change. Keyboard geometry and toolbar configuration apply
before image decoding. A late background swap leaves held keys intact.

Language pack publication advances an installation generation. A registry
scan acknowledges the generation it verified. A pending scan is retried during
engine preparation, without reopening the source URI. Selecting a pack respects
the current ZeroInput system subtype. Rime fallback reacquires the actual
grammar resource referenced by the old directory or starts the core without it.
Local speech capture observes reader failure while the user is still holding
the key. Model removal reports outstanding readers and failed cleanup separately.

### Drafts, publishing edits and task handoff (2026-12-29)

An isolated draft can finish a composition with its confirmed prefix and
the remaining code. Explicit Enter keeps its raw-code semantics. Dictation
clears the ranking context before writing to the editor. Its transcript
never enters ranking. Private drafts and dictation both propagate the
editor's three outcomes through the app layer.

Dictionary management reads the displayed name, deletion generation and
per-dictionary revision under one repository lock. The revision is an
in-memory token. A save, rename or undo retires it at the publication
boundary. Restore checks it before replacing the bundled table, then
claims the reset generation under the lock only if that token is current.
The encrypted format is unchanged.

The copy prompt and its dispatched save have separate lifetimes. Only a
content-free receipt can report success after dismissal. Clipboard guard
keeps a failed unregistration handle until it can release the old listener.
A foreground check has its own result and cannot reuse an earlier status.

Library editors freeze the submitted values until the worker settles.
An uncertain write gets one read to compare the revision and content.
Opening a context selector pauses the chat queue. Dismissing it without
changing the selection leaves the questions available for manual recovery.
Switching to a device draft waits for an idle save state and retires the
page capture before replacing the draft. Connection observers see the
published service port and refresh only visible screens.

AppCompat stores a manually selected interface language on Android 12L
and earlier. Its disabled, private metadata service opts the settings
activities into locale storage. Android 13 and later use platform locales.

### Input, settings and task state (2026-12-29)

Shift redraws reuse the physical key layout. A held letter keeps the action
captured at press time. A punctuation key whose meaning changes cancels its
press. Starting a glide closes the expanded toolbar. Isolated candidate
strips offer only a next-page action, and only while another page exists.

Native dictionary filtering uses a candidate's syllable boundaries on the
first page and subsequent pages. Learning still uses the compact spelling.
The bounded suggestion cache counts shared immutable filters once and only
announces a page that it retained. A failed conversion in the association
step cannot replay the accepted editor commit.

Language pack disable and removal discard the matching registry entry under
the installer lock. The application owns the mutation worker. A failed
rescan preserves unrelated registrations and leaves discovery retryable.
Chinese settings read the latest options for each edit, including changes
made in the practice keyboard.

The chat queue checks the selected route before interruption. The keyboard
tracks history previews separately from live output and insertion eligibility.
The tool runtime holds the terminal event until delivery and queues only its
generation. Revoking delivery drops the event and can return a generic
interruption to the original task UI. Device timeline rows belong to one
task at a time.

### Input and settings consistency

The hardware router sends handwriting edits through the same panel as touch.
An unfinished stroke owns the key sequence until release. A physical apostrophe
or semicolon may continue a composition only when the active engine accepts it.
Reconversion retains the typed code for personal and engine candidates,
including a native word that also matches a local entry. The selection route
still determines the learning key. Comma and period labels use the active
session option and engine capability, including during warm-up.

Chinese candidate confirmation checks the revision used for dictionary
filtering. Local replacements rank exact readings before frequency and text
deduplication. Exactness follows the active spelling scheme, including nine-key
digits. Suppression checks displayed text and the normalized reading or its
complete code, preserving distinct readings and shorter, ambiguous prefixes.
A completed pack scan checks the selected key against the registered engine's
languages. A different language under the same key clears the pack selection
while preserving the user's language. An interrupted scan keeps the prior registry.

### Editor callbacks

Panel insertions share the bound editor's selection tracking. Private panel
content is excluded from ranking, automatic announcements and reconversion.

An editor can synchronously restart input before a write returns. The controller
tracks edits separately from candidate rendering. While an editor call is in
progress, a callback on that same edit cannot send a key, switch languages or
replace the engine. This includes composing spans, direct text and pairs,
Backspace, editor actions and fallback input. A restart or privacy change
advances the revision immediately so the new session can accept input.
Cleanup checks the revision again after cancelling pending confirmations.
A superseded operation stops before it can publish a snapshot, continue a
compound key or record learning.
After close, only an explicit start can open the controller again. The Android
adapter independently checks its edit revision between composing calls, even
when the editor reuses the same connection.
If a subtype notification arrives during a preedit update, it revokes
pending learning. On the same connection, the adapter still tracks the
accepted span for Backspace or cancellation. A definite refusal retains
only the earlier accepted span. A new edit or cursor move supersedes both.
When the editor refuses a replacement, the adapter removes only its pending
cursor prediction if the previous composing span still belongs to this edit.
This preserves delayed acknowledgements for the original spelling even
when the editor supplied no initial cursor. An acknowledged replacement
cannot be rolled back. Learning needs a fresh observation after refusal.
The IME service captures the session being closed before clearing its preedit.
If that call starts a new session, the interrupted lifecycle callback leaves
the new binding intact. Editor notifications and candidate rendering check
their originating session token, including the empty snapshot sent on close.

Rejected engine commits are owned by one bounded, session-local PendingEngineCommit.
It retains the immutable EngineUpdate and the prior visible composition while the
already-advanced engine is frozen. Candidate/Space/Enter explicitly retry the same
result without re-running selection. Backspace cancels the entire pending composition.
An explicit retry repeats exactly the rejected update. If that update included
a suffix, the retry includes it too. When selection precedes a separate space
or symbol, rejection of the word stops the key. A retry of the word never
synthesizes the unsent suffix. Unknown outcomes remain ineligible for replay.
Every retry retains the original preedit snapshot. The recovery header can show
text for a failed edit even when the editor had no composing span. Dismissal
and cursor movement use the original snapshot to decide whether to touch that
span. The pending edit stays frozen during retry dispatch, so synchronous
callbacks cannot send another key or repeat the recovery action. A restarted
session takes ownership immediately.
Other editing, ranking, paging and warm-up adoption cannot drive that engine until
resolution. The controller publishes the post-commit snapshot after the adapter
reports successful dispatch. With the Android remote adapter, learning waits
for a matching selection transition from the bound editor. The previous
selection or composing span must identify the replacement origin, and the next
selection must match the collapsed cursor at the end of the committed text.
When the editor omits previous offsets, an accepted cursor move or preedit
can establish the origin for a subsequent edit. That notification cannot
confirm the current edit. A late update ignored by cursor tracking can only
advance the separate report chain if both previous offsets match its last
observation. This preserves recovery after a remote editor rejects an edit.
The adapter holds a single two-second confirmation for this edit. Rebinding,
another interaction, screen-off, selection changes and privacy revocation can
retire it. The queued write binds its deletion generation before dispatch.
Missing receipts leave ordinary dispatch active and drop the learning write.
Uncertain dispatches cannot be replayed. LocalDraftInput refuses partial
submission and caret moves while a failed commit is unresolved, and explicit
submission may retry a definite rejection.

ExpressionManagerActivity binds export approval to the open confirmation
dialog and its deletion generation. It keeps the picker destination only in
the requesting instance and checks the generation again on return. The
foreground task queue drains picker results before refreshing the list, or after
an existing list operation. Export bytes and I/O stay on the bounded worker.
Recreation, cancellation and uncertain writes never automatically retry; recreation
retains only a nonsecret failure flag so the user can start a fresh export.
The personal dictionary and expression pages keep export warnings visible alongside
automatic list updates while the page is active. The reload action dismisses the
warning and reads local rows without opening the destination.

Both management pages transfer ownership of the import stream to
`readBoundedBytesAndClose` and wipe the returned bytes after import.
The repositories share checks around the export cipher. Each repository
supplies its own deletion and cancellation checks, format decoder and
failure mapping. A cancelled decryption propagates without classifying
the selected file as corrupt.

StegoFieldUi carries the displayed composition length alongside the committed-text
caret. StegoWorkspace inserts formatted preedit at that caret, and DraftTextView
uses that same length for drawing and touch projection. Hidden secret fields expose
neither a caret nor preedit metadata.

The November 18 review separates personal answer readiness from unproven dictionary
edits. DictionaryPersonalizationStore prepares immutable suppression sets on its
worker; an uncached query can filter native rows without storage or a dictionary
scan on key dispatch. Only absent/invalidated suppression hides the whole candidate
page. When filtering leaves no candidates, Space and punctuation first commit
the raw input or, after a segment selection, the visible preedit with its fixed
characters. This step does not learn a conversion. Only an accepted edit allows
the following space or punctuation through. Enter keeps the full raw reading.
Pending queries retain resolved pages only within the same input and revision
while the filters remain verified. A failed Chinese page lookup, missing
filter metadata or revocation during ranking discards the cached personal
pages. The next lookup starts at the first page even if its revision is unchanged.
Native LinkageError inside
an engine operation enters controlled editor fallback; cancellation, interruption,
other fatal errors and failures outside the engine call retain their propagation.
The engine-specific recovery policy also applies to construction, startup,
composition restoration, reset and prepared-engine disposal. A reset failure
after an accepted editor commit closes the engine without replaying the command;
ordinary cancellation/interruption and other fatal errors still propagate.

Module-local recoverable helpers deliberately avoid new dependencies or a public
general-purpose utility API. Their policy must stay aligned across app, ime-core,
engine-rime and language-pack. Warm-up preparation, owner-thread delivery and
settings change notifications use that policy; finally blocks release native
ownership even when cancellation propagates. Existing runCatching sites outside
these reviewed boundaries have not been certified by this change.

Settings navigation uses stable SettingsCategory identifiers, with Activity-owned
back dispatch and saved category/scroll positions. Category views retain their
controls and callbacks when detached, so navigation does not write preferences or
reset pending AI persistence locks. Appearance sections emit immutable existing
KeyboardAppearance values. Style presets only replace key decoration; background
images, height and candidates retain their independent ownership and settings.
The preview continues to use synthetic public text without an editor or engine.
Appearance Activity state also retains the options scroll offset. Reselecting its
current section does not recreate controls, preserving accessibility focus.

Keyboard page selection belongs to ime-ui. A same-application Android input
restart may retain the numeric/symbol page only while the ordinary keyboard is
open and EditorInputOptions are unchanged. This retains no editor content,
composition, shift state, authorization or connection: ZeroInputService still
retires the old session and creates a new token and connection binding. Engine
letter-layout refreshes leave numeric and symbol keys bound so held keys and
swipes continue. An editor restart always cancels those gestures.

ADR 0032 adds a separate foreground tool-task Activity. ai-api owns immutable
tool definitions, requests/results and provider/executor ports. AiToolRun owns
bounded serial model/approval/execution state; the existing HTTPS provider
serializes native tool calls for the three existing protocols. AiToolJson applies
a strict bounded schema subset. File executors only see the task's selected URI
map; model arguments never address platform paths. The task snapshot also keeps
the selected display labels for local approval, including after a UI rebind.
Read and search previews resolve the file ID against that snapshot and show
the operation scope and destination model. AiTaskDocumentPicker owns a
single-use, two-minute picker handoff and Save As destination confirmation.
All private state is transient; device broker checks remain independent.

ADR 0031 extends standalone context with declarative Skills and reviewed
compaction. ai-api owns immutable recipes/proposals, user-data owns the separate
encrypted Skill store, and app owns bounded SAF reading, review UI and revocable
library sessions. The controller summarizes only selected earlier turns through
the existing provider, then applies an explicitly reviewed projection. It retains
original messages and a transient undo state. Skill prerequisites do not enable
tools in ordinary chat. Existing persistence formats are unchanged.

Public dictionary settings use a dedicated explicit download adapter and native
catalog views. The download action resolves the selected file and imports it
in the app. The source website has a separate browser action.
QQ and Sogou show downloadable rows from the current page first, including
featured home-page dictionaries. Categories, sorting and source pagination
remain available from a separate navigation list. Back reuses a bounded
in-memory history of public catalog pages without another request.
`engine-dictionary/importer` owns format conversion; `language-pack`
owns bounded public storage and atomic registry publication. `engine-api` exposes
immutable public file snapshots with scoped lifetime. `engine-rime` consumes them
only on its worker, shares a pinned Wanxiang base between immutable deployments,
and statically loads the bundled grammar data through Octagram. No personal store
or AI port participates. See [ADR 0020](adr/0020-public-dictionaries.md).

Composition editing and candidate continuation are described in
[ADR 0010](adr/0010-composition-editing-and-candidate-continuation.md).
The optional engine editing port keeps segment selection/undo in engines;
canonical commit readings flow through the existing encrypted learning port.
Each selected segment records the input length at selection. Backspace removes
later typing before undoing that selection, even when typing and selection
alternate. Rime replays earlier selections at their original candidate carets
and resumes editing at the end of the current input.
The core owns a six-page candidate window and one bounded recent-word draft.
It consumes and clears that draft before calling the editor, so a word committed
during the callback remains available for the next request.
Before reopening a word or adopting a prepared engine mid-composition, the core
requires the exact requested input, visible preedit, no committed text or fixed
segments, and an end caret if the engine exposes one. A failed restore leaves
the committed word or the current fallback composition in place.
Only the Android adapter verifies and reopens an editor composing region.
It consumes the verified range once and checks that the same request and
connection are still active across batch callbacks. It always closes an opened
batch on the original connection. A nested edit owns its own confirmation
even if the previous batch fails to close.
`CompositionCursorEngine` exposes an optional selection over bounded raw pinyin.
The candidate header owns focus-free cursor/range gestures, without platform
text menus or clipboard access. A drag uses the release position even if the
last move event is missing. After auto-scroll, releasing at the same horizontal
position keeps the previewed offset. A stationary long press selects one
character until a drag starts. Commands carry the expected raw input; the core
rejects stale input and invalid offsets. Editing selected segments restores the
raw reading before replacement. Cursor movement never sets the external editor
selection. Prepared engines wait while the cursor/range is away from the end.
Shift becomes segment selection during full/double-pinyin composition.
When the caret/range is positioned before the end, this action inserts an ASCII
apostrophe through the engine's existing bounded replacement path instead of
moving Rime's syllable cursor. The header renders the updated raw reading and
caret immediately. At the end, the existing smaller-segment selection remains.
Separate AI/search draft controllers receive the same commands only for their own input.
Rime prepares a secondary shared-dictionary session for related full-keyboard
readings; nine-key retains its original native flow. Personal query pages are
prepared on the existing serial worker and never decrypt on key dispatch.
Microsoft and Ziranma double-pinyin codes are generated from the pinned public
syllable list during worker-side schema deployment. The full-pinyin related-reading
session is not used for double-pinyin codes. The keyboard follows the applied
session scheme while a pending setting waits for the current composition to end.
`ime-core` appends bounded kaomoji candidates from an injected lookup port only
to eligible built-in Rime composition. The app indexes public expression keywords
once and supplies only the currently permitted personal snapshot. Space on a
highlighted expression uses the same identity and availability checks as a tap.
An expired choice refreshes the list without committing a replacement. Enter
still submits the raw reading. A whole-reading expression remains selectable
after segment selection and replaces the full preedit, including fixed segments.
While dictionary suppression is unverified the entire page stays hidden,
including expressions, so Space preserves any fixed segments and the remaining input.

Handwriting is a separate single-character panel. `ime-ui` owns bounded touch
strokes, `app/handwriting` owns debouncing and editor-generation cancellation,
and `model-scoring` owns verified public assets, aspect-preserving stroke features,
Tegaki/Zinnia sparse scoring, rasterization, ONNX inference and Han-only fusion.
The service checks the originating view, candidate revision,
session and input connection before and after dispatch. The panel blocks
reentrant button actions. It tracks the candidate row separately from cancelled
gestures, so an interruption can suppress Space or Enter while still retiring
an accepted or uncertain character. An explicit refusal in the same editor
keeps the strokes for a fresh selection. Replacing the row retires its buttons
even when the same glyph appears again.
The panel cancels pending control presses separately when a stroke starts.
Cancelling the writing pointer or the whole gesture retires the unfinished
stroke and restores only completed strokes. Losing window focus cancels
pending presses and the writing gesture. A late lift cannot finish it.
The canvas takes the writing pointer's batched samples in order on moves
and on a valid lift. At 512 points it removes 128 nonadjacent interior
samples, favoring dense, nearly straight runs. Both endpoints survive.
Handwriting and glide share the distance-to-segment calculation so that
a hook doubling back along a line still counts as a turn.
No Rime session, personal lookup or learning
port participates. Model I/O and inference run on one bounded worker; see
[ADR 0016](adr/0016-offline-chinese-handwriting.md).

Glide recognition uses an Android-free `engine-api/GlideDecoder` contract.
`ime-ui/GlideTouchTracker` captures up to 256 points and the actual key geometry.
It checks batched positions in order and cancels the stroke on a keyboard exit.
Once full, it keeps both endpoints and removes an interior sample close to the
segment between its neighbors, favoring closely spaced samples for removal.
`engine-dictionary/DictionaryGlideDecoder` matches public templates on one
application-owned worker. English/Rime adapters load pinned public word/readings
off the input thread; double-pinyin and nine-key reuse the existing mappings.
`app/glide` owns request generations, explicit choice and short main-thread code
replay slices. Every slice rechecks session, connection, interaction and layout.
Only the currently queued callback can deliver a result, once. Each stroke owns
its cancel button and scroll position from recognition through explicit choice.
Restarting the editor, changing the composition or switching to a different
or unavailable glide layout retires the row and any pending button clicks.
Loss of window focus, Android input cancellation and view detachment also
cancel decoding and queued code replay. The replay can outlive its row after
a tap, so the view signals interruption even when no choices are visible.
Chinese choices keep their reading hints and append only the input code through
normal conversion. For English, the worker applies the stroke's Shift or Caps
Lock state to each suggested word. The candidate label, accessibility description
and replay use that same spelling. Choosing a word finishes it with a space.
Public lookup never queries editor context or personal data. See [ADR 0017](adr/0017-glide-placement-and-rgi-emoji.md).

`ime-ui/KeyboardLayoutHost` owns a single surface containing all panels, placement
controls and bounded normalized geometry. `app/keyboard/KeyboardWindowLayout`
adapts the IME content/visible/touchable insets. Floating mode reserves no full-screen
content inset and only its visible rectangle receives input; docked/one-hand modes
reserve their measured height. No application overlay window or permission is used.
Only public geometry is stored, separately for portrait and landscape.
Both hands share one width. Floating width and height are independent of that
width for touch and accessibility adjustments. A drag previews changes from
the placement at press time. Only a matching release saves the result. If a
panel fills one axis, dragging preserves the saved anchor on that axis.
Keyboard and candidate layout decisions use the measured surface width and current
window bounds, including split-screen or freeform constraints. Attached hosts use
WindowMetrics (configuration height on Android 8/9/10), so a second WRAP_CONTENT
measurement against the collapsed IME cannot toggle responsive layouts. Child
measurement remains bounded by the parent's supplied height. Very short wide
windows reserve editor space and compress rows only when their preferred height
cannot fit. Docked and one-hand surfaces consume the window's supplied bottom
edge directly; only floating and expanded full-window panels reserve system-bar safety
insets. With the default shortcuts, a narrow toolbar prioritizes More, enabled
AI and direct encryption. A custom order takes precedence over that automatic
reordering. The row scrolls horizontally. More exposes hidden actions when
eligible. Closing the keyboard remains a separate fixed action.
Candidate viewports retain browsing width by moving secondary actions
to the left tools entry, with a direct expand/collapse control on the right.
Expanded candidates pack consecutive words by measured text width and share the
remaining row width, while preserving the bounded window and scroll anchor.
`ExpandedCandidateAppearance` in `ime-ui` owns adaptive/list layout, density,
bounded text size and separator choices. `app/AppearancePreferences` stores only
these nonsensitive values as additional appearance keys; missing values use
spacious 18 sp defaults without replacing existing theme choices. The viewport
uses density-specific minimum widths/heights and padding, wraps long candidates,
and preserves the visible anchor when appearance changes. Its opaque themed
surface keeps user background images from reducing candidate contrast. The
appearance Activity previews resource-defined public candidates with no engine,
editor or personalization callbacks.

The complete Emoji 18.0 catalog and suffix trie are built on a bounded worker from
hash-verified bundled data. UI category lookup uses immutable indexes; text searches
and WebP decoding use bounded workers with generation/cell-binding checks. A 4 MiB
public-image cache supplies older Android versions independently of system fonts.
Variant selection emits the exact sequence. Cursor deletion combines bounded system
grapheme segmentation with the bundled RGI suffix trie; it reads at most 64 UTF-16
units only for the user's explicit Backspace action and retains no context history.
The draft caret and Backspace use the same boundary check. Where older ICU
splits a joined emoji, the matcher checks for a sequence crossing that boundary
within the catalog's maximum length. A trailing combining mark stays with its
emoji. Full regional-indicator runs retain the system's pairing from the start
of the run. If an editor clips that start, deletion keeps the first indicator
of a possible pair and removes only the last indicator and its trailing marks.

1. `ZeroInputService` 是唯一输入法服务并持有当前输入会话。每个会话都有单调递增的令牌，
   安全剪贴板在认证后返回编辑器，由用户再次确认时绑定当前令牌、实际 `InputConnection` 和
   交互序号；任一项变化都会取消待提交操作。认证导航期间仅保留短时的未消费授权，见下文。
2. `InputSessionController` 根据编辑器类型应用隐私策略，再将按键交给当前引擎。设置变化会在
   当前会话的下一次交互和输入视图恢复时重新求值；若权限收紧，会取消组合文本并重建引擎状态。
   设置、语言包和 AI 配置通知按收到通知时的会话令牌执行面板清理。输入框重启后，复用的键盘
   仍应用最新按键偏好和屏幕保护设置，旧通知不会关闭新会话的查询或草稿。
   `onStartInput` 先安装纯内存的轻量降级引擎，不在 IME 主线程创建 Rime 会话或扫描语言包。
   会话初始语言优先读取 `InputMethodManager` 提供的当前 ZeroInput 子类型（`zh-CN`/`en-US`），
   再回退到本地设置；这样即使 Android 调整 subtype 回调时序，系统选择也不会被旧设置覆盖。
   键盘上的中英文切换同时更新 Android 当前子类型，避免旋转或切换输入框时恢复旧语言。
   系统子类型回调先同步当前隐私策略，再切换语言。只有原会话仍有效且控制器已切到目标语言时，
   才更新本地语言设置。同步隐私策略时，清除组合文本可能触发编辑器重启。服务会复核会话，
   避免把原来的按键、选词或清除操作交给新会话。
   提交组合、候选或语音输入期间，控制器按编辑代次拦截同步回调中的重复提交、语言切换和引擎交接。
   候选刷新不改变编辑代次，重启输入或收紧隐私后可以立即处理新输入。
   如果提交组合被拒绝或结果不明，保留原语言。若提交期间启动了新会话，由新会话自行确定语言。
   中文软键盘首次绘制、隐藏键盘时真正收到的硬件字母键，以及隔离中文草稿分别触发原生准备。
   首次准备由应用级有界工作队列合并，编辑器切换只撤销对应的引擎会话请求。
   选中的语言包由需要它的会话发现，通用设置仍为自己的语言包列表读取安装快照。
  `EngineWarmupCoordinator` 在共享的有界单线程队列中创建并启动目标引擎，结果携带会话令牌、
  编辑器包名、语言包键、语言包内容代次和完整隐私快照。交接时须重新核对这些信息。无组合文本可
  直接交接；内置轻量拼音降级引擎的纯拼音组合可由准备好的全拼引擎恢复后受限接管，任何恢复失败、
  已选分词、语言包或不受支持的引擎均保留原组合。发起准备前和收到结果时都要检查当前组合能否交接。
  英文单词、待恢复的提交和不能迁移的拼音组合会等到输入结束再准备。恢复失败后也等到空闲再试，
  避免每次按键都创建新引擎。过期或拒绝的结果立即关闭。结果投递到 IME 所在线程前由独立的所有权交接器暂存，服务销毁或
  Handler 拒绝/移除回调时会回收尚未交接的引擎，避免后台 native 句柄成为孤儿。
  检查准备进度时，先确认当前后台任务已结束，再检查对应结果是否仍在排队或交接。只有两处都
  不再持有该任务时，才将未完成的请求视为中断。普通输入保留基础引擎并允许重试，独立草稿沿用
  空闲时限次重试的规则。被拒绝的旧回调不能取走新请求的结果。
  编辑器取消或替换准备请求、独立草稿切回英文时，交接器立即撤下尚在排队的旧回调，
  并在锁外关闭对应引擎。交接器记住已撤销的请求序号，后台任务即使刚通过最后一次检查，
  迟到的结果也不能重新排队。已开始交接的结果由当前回调负责释放。
  全拼引擎的 related-reading secondary 会话也只在首次请求关联读音扩展时由同一有界执行器创建，并由
  会话代次和运行时锁保证过期任务不会留下 native 句柄。
3. 引擎返回不可变 `EngineUpdate`，控制器负责通过 `InputConnection` 提交或组合文本。
   状态发布先写入控制器自身状态，再通知观察者；观察者（界面渲染）异常不进入引擎失败恢复，
   否则一次纯显示故障就会把未完成的组合提交为字面文本，并在本次会话内把后续按键全部按字面提交。
   选区回调区分编辑回执、应忽略的通知和外部移动。外部移动会撤销此前的光标预测，包括编辑器尚未
   提供初始光标时发出的编辑。忽略的通知不会触发或取消英文句首大写提示。
   普通英文输入框的初始句首提示只用于新会话首次显示键盘，要求初始光标位置已知、没有选区，
   且期间没有交互或有效的选区更新。再次显示时通过有界后台线程查询当前提示。
   英文开始组词时立即清除自动大写，包含外接键盘发起的输入。手动 Shift、大小写锁定和已按下的字母不受影响。
   下一次交互、键盘重建或会话结束时，取消旧查询并移除待投递的回调。
   编辑器可能忽略中断，此时旧调用仍需等待宿主返回，但已释放对界面和会话回调的引用。
4. `PersonalizationStore` 是学习数据端口；加密实现位于 `user-data`，`ime-core` 不依赖具体仓库。
   应用层适配器负责在获得允许后按需后台预热和串行学习写入，输入主线程只读取内存缓存。
   联想词频索引随用户词库快照在后台准备，主线程只对公开联想 TopK（最多 8 条）做精确内存查找和稳定排序；
   快照未就绪时保持词表顺序。后台准备、写入和查询完成后发布无内容通知；服务校验当前连接和隐私资格后，
   才刷新仍在组合的候选或仍可见的联想。
   候选刷新和词库变更通知仅携带发出时的会话令牌。词库变更立即撤销旧任务，主线程只重置对应的会话。
   即使系统重用同一个编辑器连接，重启输入后的新组合也不会被前一次通知清空。
   会话或隐私策略变化以及清除个性化数据时都会提升队列代次，使此前排队但尚未执行的学习写入
   失效，并立即隐藏旧候选；用户主动清除还会删除用户词组和 emoji 历史各自的 Keystore 密钥。
5. emoji 最近记录与安全剪贴板无标签索引由后台线程读取并缓存。安全剪贴板正文只在一次性认证
   成功且用户返回确认后于专用后台线程解密，回到主线程前再次校验输入会话与交互序号；设置、语言包、
   子类型或个性化状态变化也会使尚未完成的认证请求失效。emoji 写入带有清除代次，用户清除
   数据后，已经排队但尚未执行的历史写入不会复活。
   引擎预热、个性化写入、索引刷新和认证读取均使用有限容量队列；取消任务后清理已排队的
   Future，清除个性化数据时会先取消旧的可选任务并以控制操作优先；仅设置页的耐久清除路径
   在极端拒绝情况下允许其后台工作线程作最后一次同步尝试，不让 IME 输入线程执行阻塞 I/O。
6. 语言包仅允许包含经过清单验证的数据文件，不允许动态代码或原生库。安装后通过独立注册表
   发现、启用和实例化数据型引擎；完整性扫描及词典加载不会在设置页主线程执行，首次后台
   扫描完成前，设置页只读取内存快照。当前只接受明确映射为 `zh` 或 `en` 的 BCP-47 标签，并在
   激活安装前确认包内至少有一条可用词典数据，避免“导入成功但无法输入”的死包。
   文件选择器提供的输入流在临时副本写完后关闭，直接传入的输入流由调用方关闭。安装器在替换目录前
   关闭 ZIP、验证词典并准备好下一份安装列表。替换成功后直接发布该列表，无需再扫描磁盘。
   每次恢复目录时，安装器在锁内记录仍有旧备份的包标识和版本。当前版本可继续使用，
   但在旧备份清理成功前不能再次替换或移除它，以免重启时恢复错误的词典。
   这份记录只在本次操作中使用。其他版本仍可正常管理，下次操作会重新检查清理结果。
   注册表刷新时，安装器在同一把锁内完成文件校验和词典注册，避免两次读取之间发生替换、停用或删除。
   词典注册成功后才更新安装列表，界面在此期间可直接读取上一份快照。设置页使用注册表成功刷新时
   返回的同一份安装列表。安装目录尚未创建时允许空列表，目录枚举失败
   或扫描被取消时保留上一份已验证的注册表、设置列表和用户选择。成功扫描仍会排除已删除或校验失败的包。
   注册表在后台比较已验证的清单和文件哈希。内容未变时沿用原代次，同版本替换词典或停用后
   重新启用时分配新代次。按键路径只读取内存中的代次。替换时若仍有组合文本，当前词继续使用
   原引擎，组合结束后再请求加载新引擎。清空拼音和移动光标也能结束组合。此时若有待处理的
   引擎或语言包更新，输入法会在当前状态发布完成后复核会话令牌和组合状态。编辑器已切换、
   新词已经开始或按键处理已安排加载时，旧回调不会再发起加载。

## Panel navigation and composition handoff

Private clipboard management hands an owned `PendingClipboardAddition` buffer
from authentication to one background write. Cancellation revokes its operation
without waiting on storage; the owner clears pending or consumed buffers.
Repeated internal selection intents revoke the old request before installing a new review and
never transfer an authentication grant to replacement text.

The view owns one-level Back handling for tools, expanded candidates, expression
search, secondary panels and symbol pages. A lifecycle-bound predictive Back
registration exists only while a secondary UI level is active; legacy Back keys
use the same view operation through the IME service. The keyboard root retains
the platform dismissal behavior. UI-only navigation still invokes the existing
interaction invalidation boundary.

Panel text and icon buttons handle cancelled lifts after Android splits the
touch stream by target. Only a flagged UP becomes a native CANCEL. A MOVE
sent to a sibling with the same flag leaves its press intact. Cancelling
pending input clears the pressed state as well as queued clicks. Accessibility
actions still use the standard button click path.

Horizontal gesture ownership remains with expression surfaces. Expanded candidates
use RecyclerView's native vertical dragging and fling. Two rows before an edge,
one posted page request extends the core window. Bounded list diffs append/remove
rows without full refresh or resetting the viewport; eviction preserves a visible
candidate and its pixel offset. Initial-page IDs stay stable when browsing begins.
Complete overlapping rows retain their packed widths when either edge changes,
so an evicted partial row does not rearrange the visible grid. The viewport keeps
one candidate/pixel anchor across multiple deliveries before the next layout;
an identical snapshot does not cancel a queued edge request.
Both candidate views remember only the last attempted direction for the
current snapshot. Editing the input and returning to the same first page
allows a fresh request. Replacing a composition starts a new fill even when
the previous page and the new first page share no candidates.
Paging preserves the active preedit presentation when raw input is unchanged,
including when the engine defers a page or reports the end of the list. Only
a successful move starts the six-page window. A deferred request keeps the
existing pages selectable and can update the availability of the next page.
Restoring a visible choice can require several page moves. If the engine
pauses on an unchanged cached page, the controller tracks that position
and keeps the visible window. It stops the current selection and any
following punctuation. A fresh action restores the requested page and
checks the candidate identity and reading again. A changed intermediate
page invalidates the window.
Actual input edits and candidate selection still publish their updated composition.
Prefetch follows the current direction after layout in both directions and uses
actual packed rows for its edge distance. Drag/fling continuation survives window
eviction, while idle filling stops at eviction within the same composition.
The horizontal strip yields page loading to the expanded viewport, preventing
competing edge requests. The editor and AI draft strips each use a separate
`CandidateScrollView` to own queued page requests. Cancelling gestures
removes queued requests and stops scrolling in the strips, reading column
and expanded grid. Both candidate viewports treat a system-cancelled lift
as a cancellation before native scrolling can start a fling or queue another
page. Expression cells and category swipes also discard that lift. A pending
category swipe ends on focus loss or cancellation of pending input.
Resetting a viewport must leave the first tap available
for selection. A fresh touch, accessibility scroll or new snapshot can resume paging.
`CandidateItemView` updates the label, accessibility description, tooltip and
highlight independently. Rebinding a different candidate or position cancels
the previous touch even when the displayed text stays the same. The view uses
only its current binding for comparison and clears it on reuse.
Public engine pages and personal pages each retain at most six pages. Personal
pages append after native exhaustion, clear on revision/privacy changes, and keep
existing candidate identity/selection verification. Only visible engine rows
suppress matching personal words. Once the merged first page leaves the window,
the personal rows keep their own selection IDs. Browsing back restores the
engine routes for overlapping words without showing duplicates. Before committing a personal
row, the controller checks its page revision against the queue's in-memory
selection cutoff. Management edits, clearing and prepared-data invalidation
advance the cutoff. Frequency updates can reorder the next page without
revoking a choice the user can still see. A stale choice refreshes the list
and keeps the composition editable without selecting a replacement.
Continuous native scrolling
and accessibility scroll actions replace visible page buttons. The horizontal
strip prefetches at its edge and retains candidate/pixel anchors without a
separate edge-swipe gesture. The stacked header reserves a stable 48 dp pinyin
editing row and 48 dp candidate row; short/wide windows retain a 48 dp header.
While a composition is pending, the same header presents recovery actions.
Each action is bound to the displayed session state and the active editor
connection. Changing the pending state cancels held and queued button clicks,
even if the next attempt has the same outcome. Rendering the same state again
keeps a fresh press valid. Recovery clears glide suggestions and suspends glide
recognition and dictation until the user resolves the edit.
A definite rejection can retry the saved edit. An unknown result
can finish the composing span and resume input without submitting text again.

`ZeroInputView` assigns a revision to each panel selection, including an
editor restart that selects the same keyboard. Toolbar and expansion actions
check that revision when a service callback returns. Opening handwriting
finishes the previous composition after the panel layout is in place so a
synchronous editor restart owns the resulting keyboard.

Secondary panels have a fixed expand/collapse action outside the scrolling toolbar.
Expanded content uses at least 65% of the current available window (or the larger
compact minimum); handwriting fullscreen fills the safe region. Current parent
measure constraints determine the budget, never the previous collapsed root height.
Expanded floating/one-hand panels temporarily use the available width without
changing saved placement. Search/AI editing budgets include both results and keys;
landscape places them side by side. Resizing a handwriting canvas clears its strokes.

The fuzzy master and keyboard shortcut select all pairs when enabled and clear
all pairs when disabled. Individual switches still select subsets and synchronize
the master state. The existing preference fields, deferred configuration and
engine/schema effective-mask contract remain unchanged.

`HardwareKeyRouter` pairs hardware presses with repeats and releases on the IME
thread. A press is registered before dispatch so a synchronous change of input
target can cancel it. `ZeroInputView` signals panel and draft transitions, and
`ZeroInputService` cancels held keys on editor restart or view replacement.
The input view also retires held keys when it loses window focus, receives
Android's pending input cancellation or detaches. These callbacks only end
existing presses. A fresh press does not require a focusable IME window.
`StegoWorkspace` tracks which field can receive keyboard input, using no
target while editing is paused. When this target changes, it cancels held
keys and keyboard touches through the same view. Rendering another update
for the same editable field leaves repeat intact.
Only a fresh press can start editing a new target. Main and numeric keypad
Enter use the same action but retain distinct physical press records.
Isolated drafts consume unsupported editing keys, including Insert, Clear
and dedicated Cut, Copy and Paste keys. The same isolation check applies
to legacy `ACTION_MULTIPLE` events. Character batches and batched editing
keys are consumed before Android can delegate the text or synthesize a
fresh press. A batch matching a retired press stays consumed until release
or replacement, even after exiting the draft. Outside drafts unrelated
batches follow normal Android dispatch. System credential prompts retain
Android's key handling.

Expression search labels are explicit internal edit targets. `app/input/LocalDraftInput`
owns an independent bounded conversion session, shared as an implementation with
AI drafts but instantiated separately. Its only commit target is a memory buffer;
committed-text backspace uses the shared bounded grapheme boundary and clears
removed buffer units before shortening the draft.
Local deletion examines the complete prefix within the existing 65,536-unit
maximum buffer, preserving long graphemes and regional-indicator pair parity.
Caret positioning and deletion use synchronous iterator views of the draft.
Backspace limits that view to the prefix before the caret. After insertion
or deletion, the new caret advances past any grapheme formed across the edit,
including a bundled emoji that spans multiple system boundaries. A direct
tap inside an existing character still snaps to its start.
The external editor's 64-unit lookbehind remains unchanged.
The same controller owns a committed-text caret for private, AI and search
drafts. `DraftTextView` emits revision-bound tap intents without an editor
connection. Composing text is projected at the caret in AI/search; a tap finishes
conversion before positioning. A caret move or submission commits an unfinished
English word exactly as typed. Explicit Space and candidate selection still
include a trailing space in the same bounded write. A rejected spelling stays
editable, and deleting its last character releases the submission block.
Pair insertion and middle deletion retain the suffix. Masked private prefixes
remain unpositionable until explicit reveal.
The draft tracks edits separately from display revisions. Conversion can
refresh the view several times while a tap or submission is in progress.
The draft checks the display revision, visible range and pending commit
before counting a tap as an edit. Rejected taps leave the current display
revision intact. Chat checks after privacy synchronization and before
stopping output. The steganography workspace checks before recording user
activity. The draft repeats the check after host callbacks.
If a callback replaces or edits the buffer, clears it or changes masking,
the interrupted operation stops even when the same controller stays open.
This check also applies between characters when restoring a preedit.
Closing or restarting a draft advances its session generation, detaches its
controller and warm-up resources, and wipes the buffer before releasing the
old resources. Removing a posted result or rendering the empty state can
synchronously start or close another session. The interrupted startup then
stops. Only the current controller may retain a runtime listener or a new
warm-up ticket.
Caret drawing uses content coordinates; Android applies the view scroll offset.
Both caret views check the path of a touch, including up to 32 historical
samples per event. A larger batch or a path outside the touch slop cancels
draft tap positioning and disarms pending long-press selection in the
pinyin header. A second pointer in the same view cancels the gesture.
Both caret views and candidate cells discard a press on window focus loss,
pending input cancellation or a cancelled release. Cancelling a pinyin drag
also brings the original caret back into view without changing the selection.
See [ADR 0037](adr/0037-isolated-draft-caret.md).
It uses full pinyin/English and an empty personalization port. Search is limited
to 64 UTF-16 units. Keys, candidates, paging, language switching and composition
clear all route to that draft while editing. Panel/session/view/settings/subtype
and privacy changes close the search session and invalidate warm-up delivery.
No external editor connection or personal lookup is passed into either draft.
Draft warm-up results use the controller's validated fallback-composition handoff,
including while plain pinyin is still being entered. Partially selected segments
are not migrated; a rejected handoff is retried after that composition ends or is
cleared. Session generations, language and privacy still gate engine adoption,
and closed/replaced drafts cannot receive old prepared results.

Rime's single-syllable candidate navigation uses a temporary internal caret;
ordinary typing/deletion resumes at the composition end. An acknowledged external
editor cursor change finishes the displayed preedit without rewriting or learning
it, clears engine/candidate state, and lets subsequent deletion use the editor's
new selection. This handoff reads no surrounding text and retains no old connection.

## Optional AI workbench

See [ADR 0015](adr/0015-ai-workbench-boundary.md) for the workbench boundary and
[ADR 0033](adr/0033-explicit-remote-tools.md) for the separate remote-tool adapter.

`ai-api` contains the platform-free request, action, policy, stream-event and conversation
contracts. `app` owns the Android composition root, `AiCoordinator` and the
model-provider adapter `OpenAiCompatibleProvider`. `user-data` owns separately encrypted AI configuration
and optional conversation history. The provider accepts only HTTPS endpoints, disables redirects,
uses bounded timeouts and response sizes, and sends data only after the user submits text from
the keyboard AI panel or explicitly tests the selected model or fetches the model catalog in settings. The latter
uses `AiProviderProbe`, a fixed public prompt, no history/attachments, a 512-token
output cap and a 30-second timeout. It never reads editor context, selections, the system clipboard or the
private clipboard vault.

Provider configuration supports up to 16 profiles and 32 explicitly selected or manually named models
per profile, with image/audio support declared per model. `AiComposeActivity` owns
explicit text review and the system document picker; `AiAttachmentReader` bounds
reads on an application-owned document worker. `AiContentInbox` is a single expiring,
memory-only transfer. Both the private composer and explicit import use the
inbox timer. Replacement, successful transfer and clearing retire the timer.
A fresh tap in an eligible IME claims the whole batch if the remaining budget
allows it. Rejected batches keep the original deadline. Imported fragments
preserve whitespace and repeats in order. Only page references deduplicate
against other page references. No editor connection is retained.
`AiWorkbenchController` copies selected attachments into each request. The provider
owns and wipes request copies exactly once, including queued rejection and transport
deadline cancellation; a running request releases them after serialization and
transport cleanup. The service retains only separate draft buffers and wipes those
on session, panel, settings and conversation transitions. Attachments never enter
saved history. Provider connect, write and read phases share one absolute deadline
measured from queue submission.

AI is disabled by default and requires both the user enable switch and the explicit network
switch. Sensitive/password/PIN/unknown, incognito and privacy-tightened sessions fail closed.
`SessionPrivacy.independentAiAllowed` is shared by the UI and request gate. Only
NO_SUGGESTIONS in ordinary text allows an independent AI draft without granting
AI personal-data access; combined identifier, no-learning or user privacy restrictions still block AI.
ADR 0038's separate Chinese conversion permission does not expand AI access.
An enabled AI shortcut uses the configured toolbar position. With AI disabled
the shortcut moves to the end and dims without rewriting the preference.
An eligible tap offers a confirmation to open AI settings. Editor restrictions
take precedence over both the saved layout and this setup route. A shortcut
cannot enable AI or networking, read editor content or submit a request.
Streaming results remain in the panel; only a separate user tap can commit a result to the
current `InputConnection`. AI text is composed in a separate memory-only draft session, so the
question never becomes external editor composition. Request generations, session tokens and an
independent AI data generation invalidate late callbacks and queued conversation writes when the
editor, settings, service or stored AI data changes. Conversation persistence is disabled by
default, exposes summaries before selection, and uses a dedicated Keystore alias under
`noBackupFilesDir`.

The AI candidate row is attached directly below the AI draft and routes candidate selection and
page changes to that draft's controller, never the host editor controller. The draft text offers
one contextual command to replace the AI draft with a range selected inside that draft; the service
revalidates the exact source and range against the current committed draft before replacement. This local
edit sends nothing; the user must still explicitly submit the draft to send a request.
The host editor selection and both system/private clipboard contents have no read path. Completed
answers are split into bounded plain-text sections (paragraphs, headings/list items and fenced
code blocks); users may check several sections, clear/select all, and insert them in original
order. Selecting every section preserves the exact response. Saved conversations load only after
an explicit history-row tap, then select the bounded recent turns as continuation context by
default; the context/history display is collapsed until opened. Deleting the active conversation
clears it only after encrypted deletion succeeds, preserving the current transcript on failure.

Conversation-storage failures use a separate feedback callback or the history-list
error state; they cannot replace a completed answer or cancel an active stream.
The workbench reserves a completed answer before resetting composition and checks
the original turn, editor, references and data again after the editor call.
Only a still-current write can close the panel or offer a manual retry. A new
turn owns its own preview even when its answer matches the previous one.
Repeated draft edits revoke queued work each time but only render cancellation
when output actually needs clearing.

`LocalDraftInput` retains at most one prepared engine until its current composition
ends, resumes delivery after draft commands, and retries preparation on Rime readiness
or after an unavailable preparation (bounded per session, so a runtime that stays
unavailable cannot retry on every key). Submission resolves the highlighted conversion
candidate and remaining segments in the authoritative local buffer. The draft publishes
committed text and the unfinished code separately: the pre-edit is never rendered as
draft text and shows the typed code rather than the engine's per-syllable format, and a
composition handed over from the editor is re-entered as a composition instead of being
committed as its raw reading. Action selection does not submit; fixed primary commands
and a draft-language indicator distinguish editing from result browsing.

Opening the AI or text steganography panel can clear a composing span in the
editor. The service checks the editor session and the destination draft or
workspace again after that call. If the host restarted input, only the new
panel may finish opening and load its content.

`AiConfigurationState` publishes loaded configuration and revokes it under the same
short lock. Its revision is independent of editor/data generations: an editor
privacy change cancels requests without discarding configuration initialization,
and a delayed read or save cannot restore an endpoint after networking is revoked.
Network cancellation disconnects on a bounded worker, avoiding TLS/IO locks on
the IME thread. Streaming deltas share at most one pending UI callback. Selection
callbacks are accepted only while the captured input connection is still the active
session connection and their previous anchor belongs to that session.

The provider settings dialog retains its bounded, view-owned draft while its
Activity is temporarily stopped for an app switch. Saving is explicit; cancellation,
page finish or destruction dismisses the dialog and clears the editable fields.
The draft is not copied into saved instance state or persistent storage and is
not restored after Activity recreation or process death.

Provider fields use persistent Material outline labels and noneditable protocol/model
choices. An empty model list hides its selector and capabilities until models are
explicitly entered or selected. A new provider has no prefilled destination; the
user supplies the HTTPS address before discovery or generation. Address validation
rejects Unicode format characters before transport so an invisible suffix cannot
silently become part of the request route. Stored configuration remains format 5.

librime 自身的用户词典被禁用。中文候选选择的拼音输入码和使用频率由 ZeroInput 的加密仓库
统一保存，从而让全局关闭学习、隐私模式和编辑器的无个性化请求作用于所有引擎。
`TYPE_TEXT_FLAG_NO_SUGGESTIONS` keeps conversion candidates available in known,
non-sensitive text editors. ADR 0038 separates `conversionPersonalizationAllowed`
from general personalization: NO_SUGGESTIONS, AUTO_COMPLETE and FILTER permit
Chinese composing-candidate queries and accepted explicit-choice learning only.
Password/PIN, unknown, email/URI, no-personalized-learning, incognito and disabled
learning override that permission. General history, English personal completions,
model ranking, associations, AI and isolated drafts retain their old gates.
Implicit commits still require general learning permission plus the user's opt-in.
The immutable policy participates in prepared-engine identity and session refresh;
worker queries and writes retain the existing session/deletion generation checks.
Password and unknown-editor checks run first and continue to bypass engines entirely.
`SessionPrivacy.predictionsAllowed` is passed through `EditorContext` for both
immediate and worker-prepared engines. Built-in English and English language packs
preserve typed composition but do not offer completions when it is false. Chinese
conversion remains available. `IME_FLAG_NO_PERSONALIZED_LEARNING` alone still permits
public completions; prediction permission is part of preparation identity.

Rime readiness requires a worker-only public `nihao` conversion and candidate
commit probe, not just a nonzero native session handle. Each prepared primary
session is checked using its configured layout before ownership reaches the IME.
The probe has no editor connection or personalization store and resets its state.
Initialization or probe failure leaves the immediate fallback active and exposes
FAILED; pending initialization keeps PREPARING until a validated engine is adopted.
The keyboard displays a separate, high-contrast indeterminate progress strip
throughout PREPARING, including while tools or candidates are displayed. A first
Chinese key triggers one non-blocking reminder per editor/preparation attempt.
It does not buffer or replay keys. Ready/failed/hidden states cancel the reminder;
editor changes, window hiding and view disposal also cancel its Toast. The existing
failure state retains the retry control. No native progress percentage is invented.
内置全拼使用 `express_editor`：选中覆盖全部输入的候选后直接提交，分段选择继续保留剩余组合；
`Return` 显式绑定 `commit_composition`。随包资源版本变化会重新部署配置，不改变加密用户数据格式。

## Offline next-word suggestions

`NextWordPredictor` is an independent memory-only port in `engine-api`.
`engine-dictionary/WordAssociationIndex` loads bounded, project-authored public
phrase pairs on a separate worker when a visible input view is eligible to
offer associations. A volatile immutable provider is published once. Queries
before readiness return no candidates. The loader receives neither editor
context nor private data.

The public corpus currently has 2,002 pairs and 843 distinct language/prefix
keys. A query still performs at most 32 suffix probes and returns at most eight
words. If the asynchronous public index is not ready at the first successful
commit, that commit produces no association row and is not replayed when loading
finishes; a later successful commit starts a fresh query. Multi-character Chinese
suffixes use longest matching; one-character Chinese keys require a full-context
match to avoid completing an unrelated word ending in that character. English retains word-boundary matching. Public data
and synthetic evaluation fixtures live in separate main/test resources.

`ime-core/WordAssociationSession` owns a 32-unit wipeable buffer of successful
IME commits and at most eight public continuations. Editor acceptance is reported
by `EditorConnection.commitText`; failed writes do not seed associations or
learning. Empty-composition predictions have `NEXT_WORD` routes, independent of
engine paging and personal-candidate overlays. A click must carry the current
candidate ID and index. Space and Enter never accept a prediction. A frequency
refresh preserves an in-progress press only if the ordered labels and exact
commit strings (including English separators) remain identical. A disabled
or empty result removes the row. Each new commit starts a separate round,
even if the same public words appear again. Chinese suggestions use the
active engine's script normalizer.

The default-on setting remains subject to conservative editor and personalization
policies. Lifecycle, cursor, settings, direct insertion and engine boundaries
wipe the buffer and invalidate routes. No new module, network access, persistence
format or private-history query is introduced. See
[ADR 0013](adr/0013-offline-word-associations.md) for limits and alternatives.

## Private text collection

The secure clipboard manager binds the list, edits and assembly selection
to the vault generation used to load the metadata. A content-free deletion
notification schedules a main-thread check. Settings changes and queued
results independently check the binding. Deleting one entry also retires the
list and requires a new authenticated load.

`app/clipboard/ClipboardImportActivity` is an exported, input-only adapter for
Android text processing and text sharing. `ClipboardImportIntent` validates
untrusted payloads and removes formatting; `ClipboardImportRequest` owns one
bounded mutable draft and its review/authentication/confirmation/save lifecycle.
`ClipboardImportView` presents only that draft, never existing vault metadata.
The existing AuthenticationBroker issues a one-use grant; a subsequent foreground
Save action schedules the addition on a bounded worker. No authentication callback
persists data by itself, and callers receive no result data.

AI context eligibility is carried by the in-memory import request and defaults
to denied. Only validated external text imports opt in; internal private editor
selection drafts reject AI extraction at the model boundary and hide that action.
Incognito mode and disabled learning also hide and reject external AI imports.

The keyboard's explicit copy-selection control reads the active editor through
`ClipboardSelectionReader` on a bounded worker. Selection length, session,
connection and interaction/settings generation are rechecked before accepting
the result. `KeyboardClipboardCopy` owns the frozen draft and original vault
deletion generation for the keyboard's review and save controls. The panel shows
only length and state. Authentication may unbind the original connection. On
return the current nonsensitive editor must match public source metadata, and a
fresh Save tap binds the actual live session. The bounded worker checks the
request, monotonic deadline and deletion generation before committing. The
authentication Activity receives only the broker's request ID and prompt title.

`SecurePasteCoordinator` owns a pending item ID, source editor metadata, deletion
generation and an unused one-use grant across system-authentication navigation.
It retains no IME, InputConnection or plaintext. Once the source editor returns,
`SecurePasteConsent` binds that new session for a visible Confirm paste action.
Only that action transfers the grant to a worker read bound to the actual current
connection and interaction sequence. The unused grant expires within 30 seconds;
settings/default-IME changes cancel it. Leaving or editing after return binding
also cancels. Programmatic panel resets and background engine adoption do not
count as new user confirmation, and never cause a paste. See ADR 0012.
`KeyboardSecurePaste` owns the confirmed request through editor reset and
commit. The worker resolves the original connection through its session token.
Cancellation drops the queued text and the one-shot delivery callback, including
its view references. Delivery checks the active panel, interaction, editor,
device lock, selected IME and vault generation before reset, before writing
and before showing feedback or closing the panel. A replaced request cannot
clear its successor.
The keyboard clipboard panel owns its buttons for one visible rendering. Hiding
or rebuilding it cancels pending clicks and removes listeners. The management
view retires the previous metadata rows synchronously before displaying a new
list. Neither view owns an authentication grant.
The toolbar and clipboard panel cancel held and queued copy actions when
the editor reports a selection move, the window loses focus or the controls
close. A repeated report for the same selection preserves a fresh press.

Whole-vault purge advances the deletion generation on the storage worker.
The coordinator cancels the revoked consent on the main thread. A paste UI
observer cannot prevent the worker from purging the vault.

AI history persistence is owned by the serial configuration storage worker. Saving
is explicit; writing a configuration with history disabled clears the encrypted
history store and its key before the disabled state is published. A failed purge
keeps the history repository fail-closed and the next explicit storage operation
retries it, so a stale saved conversation cannot remain silently usable.

The authentication Activity completes the broker handoff after its destruction,
so a successful prompt cannot bind a source editor while authentication navigation
is still exiting. Cancellation and timeouts remain valid during that handoff.
The broker retains the pending request until its owner-thread delivery is consumed.
Cancellation removes that request even when success is already queued; duplicate
completion cannot deliver a second result. Delivery also checks the original
30-second request lifetime against elapsed realtime, including device sleep;
delayed Handler delivery cannot extend authentication eligibility.
On API 26–29 with a configured device credential and no available strong
biometric, the broker's authentication Activity launches the system credential
screen for a result. The vault manager waits for initial window focus before
requesting authentication. A listener for the vault setting retires the pending
request on a change, including before the first metadata read. The manager
consumes its own first-enable callback before switching the setting on.
Recreating the authentication Activity or delivering
a second Intent cancels the pending result.
Private management dialogs separately
protect their windows and discard editable drafts on dismissal.

`user-data/SecureClipboardVault` owns the encrypted format and serializes reads
and writes through the existing `EncryptedStore` port. Additions, metadata loads
and removals carry a deletion generation captured before queuing; management
Save captures it before authentication. Operations recheck under the lock and
after storage work. Clear advances the generation before waiting for the lock,
invalidates cached summaries and attempts both body and index deletion, including
their separate keys. Incomplete deletion blocks access in this vault instance
until an explicit clear retry succeeds. A failed index refresh hides cached rows
until authenticated reconciliation. No IME, engine or system clipboard dependency
is introduced. See [ADR 0006](adr/0006-private-text-import.md).

Automatic clipboard capture and replacement were withdrawn under [ADR 0047](adr/0047-opt-in-clipboard-capture.md). The production app has no clipboard-content observer, bait writer or capture batch. A user who needs text from a copy-only source opens the unlocked foreground import page and taps once to read the bounded current plain-text item under [ADR 0046](adr/0046-foreground-vault-import.md). Multi-part content is assembled from separately saved encrypted entries with per-item authentication. This path can operate on the current item only and cannot erase manufacturer, keyboard or cloud clipboard history.

## Security storage primitives

`DeletionGeneration` publishes the clear request and read barrier together for
the private clipboard, personal expressions and user lexicon. Completion advances
the generation again under the store lock. Reads remain blocked until all clears
finish and the last deletion succeeds. The clipboard loader checks the generation
on both cached and asynchronous display. Vault observers run outside the lock.

`security/AesGcmEnvelope` owns the internal format 1 framing and standard JCE
AES-GCM operations; `AesGcmKeyStore` owns Android key access. Reads require an
existing key and never create a replacement for an unreadable file. Writes retain
the existing key creation policy, aliases, AAD and envelope layout.
`AuthenticationLifetime` is the internal, platform-independent one-use policy;
`AuthenticationGrant` still uses the monotonic Android clock and the existing
authentication broker. A caller may shorten, but cannot extend, its 30-second limit.

`EncryptedFileStore` distinguishes a missing file from an unreadable existing
path, bounds the ciphertext before allocation, checks AtomicFile commit/delete
postconditions and wipes owned temporary buffers. The shared limit accommodates
the 12 MiB keyboard image budget and format 1 envelope overhead. A failed file
deletion still attempts dedicated key deletion. These
checks detect silent rename/delete failures; they do not prove power-loss
durability. Vault body and index remain independently atomic files. Repair and
deletion-pending flags are process-local, not a persisted transaction journal:
after restart a stale body-free index may need authenticated reconciliation, and
a failed clear must be retried. See [storage validation](https://github.com/yixunfei/zero-fish-input/blob/379a463d8e5e2207815cd289c5c532d7211b99c2/docs/security-storage-validation.md).

## Opt-in system clipboard guard

The settings Activity binds each confirmation to a foreground dialog and
the displayed preference revision. Enabling the overlay updates only that
flag under the preference lock. The worker releases its refresh reservation
before checking for a newer revision, so either the caller or the worker
can schedule the next refresh.

P1 acquisition research is isolated in the androidTest-only
`SystemClipboardImportPrototypeTest`. Its fixed public fixtures exercise direct
plain-text parsing without coercion, URI access, vault access or production
wiring. Real clipboard tests require an explicit disposable-device runner flag
and skip mutation when current-item metadata exists. The exact source exception
in `privacyCheck` does not authorize any production payload read. See the
[development plan](clipboard-product-repair-plan.md). Production vault import and foreground fragment assembly follow [ADR 0046](adr/0046-foreground-vault-import.md).

`app/clipboardguard` owns this platform-only feature, independently of the private
vault. `ClipboardGuardOptions` and `ClipboardGuardSession` define a body-free
policy with a minimal `SystemClipboardPort` (timestamp, clear, subscription).
`AndroidSystemClipboard` owns production metadata observation and cleanup.
No guard dependency is added to user-data, security, engine-api or ime-core.

`ClipboardGuardRuntime` owns a bounded serial worker and immutable view state.
ZeroInputService attaches/detaches its lifecycle and observes state for the optional
fixed-height ime-ui reminder. Clipboard work and initial guard preference loading
never run on the input thread; settings are read as one atomic value snapshot.
Preferences, default-IME changes and service detachment invalidate the worker's
lease before queued destructive operations can run. Event and refresh wake-ups
are coalesced; clear submissions are bounded to one. Automatic-mode startup also
processes existing content; other modes only record a baseline. A foreground inspection command can
create a confirmation ticket for an existing item, even if no callback arrived.
That ticket permits explicit cleanup in the otherwise observation-only mode;
inspection itself never triggers automatic clearing. A separate automatic request
from the focused settings page applies the already selected automatic policy to
an existing item. Foreground operations use a revocable focus lease, independent
of default-IME identity; background callbacks still require a selected, attached
IME. Runtime tests inject a synthetic
metadata port and default-IME predicate without accessing the platform clipboard.

The nonexported settings and clear Activities expose separate reminder, cleanup
and authentication choices. Notifications request permission only on user opt-in,
contain generic status, and open a page through an immutable PendingIntent.
Authentication uses the existing one-use grant with a distinct allowlisted title;
successful authentication still requires foreground confirmation. This adds no
encrypted format, persisted ticket, secret cache, polling or background service.
See [ADR 0007](adr/0007-system-clipboard-guard.md) for public-API limitations.

`ClipboardGuardOverlay` owns one application overlay on the main thread, separate
from the metadata worker. It holds generic status and opaque event identity only.
Settings own permission education and opt-in; granting SYSTEM_ALERT_WINDOW does
not enable clipboard access or any background service. Activity lifecycle,
screen-off and permission revocation callbacks remove the window. Overlay taps
open the existing nonexported confirmation flow. Position and bounded duration
are independent preferences. See [ADR 0008](adr/0008-clipboard-overlay.md).

## Expressions

The app removes `EmojiCompatInitializer` from AndroidX Startup so the first
activity can resume without querying a downloadable emoji font provider.
Text uses system fonts. The keyboard renders bundled emoji artwork and
commits the selected Unicode sequence to the editor.

`ime-ui` owns the immutable public emoji/kaomoji catalog, bounded keyword search,
kaomoji subtags and presentation models. It performs no file I/O. The new
`app/expressions` management surface maps user-data models to UI values;
`ZeroInputService` gates personal reads and selections with the current editor,
privacy generation and library revision. UI-only interactions reevaluate privacy.
Retired adapter bindings clear their text. Rebinding an expression or variant
cell cancels its previous press, even at the same list position. Each grid
holder tracks its own binding through the host's privacy refresh. Rebinding
or detaching the menu's anchor closes its actions and variants. Rebinding a
neighbor leaves the active cell alone. Leaving the panel cancels posted clicks
throughout the view hierarchy and dismisses menus.
The panel checks the interaction revision across the host's privacy refresh
for taps, category swipes, search controls, management and menu actions.
Resetting the session retires the action even if the next grid looks identical.
The service rechecks the same panel revision, editor binding and expression
after resetting composition, before writing to the editor and again before
recording an accepted selection. A synchronous editor callback cannot submit
another expression during the same session's write. The guard ends when the
call returns, including rejected writes, so subsequent taps remain independent.
The panel cache tracks the expression library revision and the history clear
revision separately. It checks both on delivery and when reusing cached rows.
An unchanged personal snapshot leaves the active search and pending taps
intact. History updates refresh only the Recent grid. Other categories retain
the new history for the next visit to Recent. Changes to personal access,
custom entries or the ordered favorites still refresh the current grid.
While a search runs, the previous grid keeps its layout with selection and
menus disabled. Clearing history immediately removes any displayed Recent
rows, including those waiting for another category's search results. An
empty history needs no search task. Publishing an identical list updates
its category and restores the existing cells without rebinding them.
Changing categories or leaving search cancels pending
cell gestures and menus even if the same entries remain visible. Expanding
the search candidate list cancels gestures on the expression grid and keyboard.

`PersonalExpressionRepository` serializes favorites/custom edits through the
existing encrypted store port, with a separate Keystore alias and a bounded
versioned binary format. Edits and deletions compare the full displayed entry
with the stored entry under the write lock. Changes to other entries and
favorites remain independent. A successful edit carries the current favorite
state over to the new value. There is no repository plaintext cache. Only the visible
management page or active permitted IME holds personal display snapshots.
Before binding a page, the manager checks both the deletion generation and the
snapshot revision. After a save, removal or import commits, the worker sends
a content-free notification to the IME and other managers outside the storage
lock. The originating page refreshes in its own foreground completion or when
it resumes. Pausing that page cannot suppress other listeners or cause a
second write.
`EmojiHistoryRepository` retains JSON format 1 and its dedicated key, extends
valid text length to 128 UTF-16 units, and checks strict decoding, cancellation
and deletion generation. Failed writes do not publish unsaved history. See
[ADR 0009](adr/0009-personal-expressions.md). User initiated expression exports
use a separate Keystore alias from the repository file and are device-bound;
the management UI never writes plaintext export files.

The IME window uses an explicit transparent, nondimming base theme in all resource
variants. Android fullscreen extraction stays disabled. An immersive editor can
still leave the IME root at display height. When the system input area sits in
a vertical linear layout, the window adapter aligns the stack to the bottom
on attachment. This keeps spare space above the compact panel and preserves
the measured bounds used for editor insets and touch handling. In landscape, the
composition/status area and candidates share a 48dp row, keyboard rows use at least
48dp height and the expression panel uses 224dp. This leaves the host editor
visible without stretching the input view to the application window.

## User lexicon persistence and transfer

Personal suggestions locate the matching range in per-language shortcut order,
then rank that range. A known committed JSON size lets the learning path reject
over-budget deltas before serializing the document. Settings exposes capacity
failures so the user can decide what to remove.

`UserLexiconRepository` depends on the small `security/EncryptedStore` port;
production still uses `EncryptedFileStore`, Android Keystore and the existing
AES-GCM envelope. The repository serializes background reads and writes under
one lock. It builds a separate update, persists it, then publishes its immutable
memory snapshot. Failed writes leave the previous snapshot intact. Clearing
advances an atomic generation before waiting for the lock, rejects older waiting
updates, and removes the ciphertext and dedicated key after any in-flight write.
If deletion fails, the repository remains unavailable until deletion is retried.
The IME continues to access only `QueuedPersonalizationStore` memory snapshots.

The phrase editor and delete dialog pass the immutable row from the displayed
page. Under the same repository lock, a mutation must still match that entire
row, including frequency and recency. Changes to other rows do not invalidate
the operation. A conflict clears outdated rows and offers a read-only reload.

An open phrase manager follows the lexicon's clear generation through the
application's personalization listener. Worker completions also check the
generation before displaying a page, since they can arrive before the listener.
A change cancels pending work, dismisses dialogs, clears the query and rows
and reloads the first page. Ordinary edits leave the generation unchanged.
Import and export confirmations belong to the original dialog and generation.
An interrupted export retains its warning across the reload.

Within each language, `ShortcutIndex` groups the sorted shortcuts into blocks
of 32. Each block refers to its highest-ranked term by frequency, recency and
ID and records the shortest original shortcut length. A prefix lookup starts
at a binary lower bound. Once the worker has enough terms for the requested
page and one lookahead item, it can skip a block if no exact match is possible
and the best term cannot enter that set. Block metadata belongs to the same
snapshot and expires with it. Dictionary overrides keep their own merge order.

`UserLexiconFormat` uses Android's strict streaming `JsonReader` and accepts only
the existing format-1 root object, terms array and flat term objects. It rejects
unknown or duplicate fields, nested values, duplicate identities/IDs, invalid
UTF-8, invalid scalar types, unsupported languages and oversized data before
mutation. Imports merge by language, case-insensitive input code and phrase;
existing local IDs remain stable and new entries receive fresh local IDs.
Addition, editing, learning and import all compare the entire shortcut after
lowercasing with `Locale.ROOT`. This is the same key used by the format-1 reader.
For example, U+0130 lowercases to U+0069 followed by U+0307. A match still
requires identical phrase text and language.
Manual additions and imports fail atomically beyond 20,000 terms or 5 MiB of
compact JSON. Learning retains its existing bounded frequency/recency eviction.
  Exports serialize the same compact JSON representation, then encrypt it with
  a dedicated Android Keystore alias for user initiated transfers. The export
  is device-bound: clearing app data or deleting that export key makes existing
  files unrecoverable. The internal file format and production storage key alias
  remain unchanged; import still applies the existing size and schema limits.

  Transfer confirmations belong to the settings presentation layer. They explain
  merge behavior and the empty-destination requirement and device-bound export scope before opening the
system document picker. Parser exceptions are converted to content-free failure
codes; the UI uses localized messages and never displays raw exceptions. See
[ADR 0005](adr/0005-user-lexicon-boundary.md).

## Chinese input configuration

`ChineseInputOptions` is an immutable engine-api value (script, abbreviations,
thirteen independent fuzzy pairs, punctuation, bounded page size, and keyboard layout). Optional
`ConfigurableChineseEngineFactory` and explicit `EngineCapability` declarations
allow another Chinese engine to implement the same product settings without
exposing Rime options to the controller. `CandidateTextNormalizer` applies the
selected script to personal candidates before deduplication and routing; the
encrypted original and its learning identity are preserved.

The service captures options in every warm-up request and checks them again at
handoff. Pending authenticated actions are cancelled before a prepared engine
replaces the current engine. Ordinary setting changes wait until composition is idle. Before a
different syllable index is deployed, the old native session is retired to the
memory fallback. Deployment refuses to run while a native session remains alive;
release of a superseded session makes preparation retryable. Configuration,
deployment and OpenCC initialization stay on the existing bounded engine worker.
Only the current generated configuration and prism are retained. These files
contain settings and public dictionary indexes, never personal input.

The bundled schema uses JSON syntax, a YAML subset understood by librime, so
Android's structured JSON parser can derive bounded configurations. Rime compiles
fuzzy and abbreviation rules into its own prism. Fuzzy edges carry librime's
spelling penalty. With fuzzy or experimental typo rules enabled, the full-pinyin
translator puts complete exact readings first within a 16-candidate window.
When a short undelimited input yields a synthesized sentence, a partial result
or only a fuzzy match, it tries up to two alternate splits using the same
public prism. One validated whole result can join the candidate stream with
its spans projected onto the original input. A short consonant-only code such
as `ng` can also expose an initial-based result after the literal syllable.
For a two-syllable mixed code starting with `n` or `m`, a short dictionary
lookup restores abbreviated edges pruned by the literal interjection path.
It can offer a final `eng` to `en` recovery after the literal mixed match.
The projected phrase keeps the typed offsets and exposes the dictionary reading.
The Android runtime supplies the
adapter through the existing script-translator slot, so the reviewed base
schema and precompiled prism still serve the default configuration.
OpenCC text dictionaries come from the pinned source archive and are
hash-checked during the build.

The input view shares one header between tools and candidates. A toolbar-only
state uses one 48dp row; portrait composition uses a 96dp header for the 48dp
composition editor and 48dp candidate row, while short/wide windows keep a 48dp
inline header. A fixed 48dp hide control remains at the trailing edge, outside
the horizontally scrolling tools and candidate content. Hiding the IME preserves
the current editor composition; the platform lifecycle still cancels pending
authenticated panel actions.
Compact candidate browsing reuses the keyboard's measured row geometry, including
density rounding; the separate panel expansion action increases the viewport. Candidate views are reused, reject clicks whose binding changed during
the gesture, and clear their text when retired. Held backspace clears a composition
once, or repeats editor deletion until release/cancellation; panel, session and
privacy transitions cancel scheduled gesture callbacks.

Each Rime update is copied through one JNI context read after processing the key,
instead of reading the same native context separately for each field. Candidate
pinyin metadata carries only the matched slice and its original offsets.
The composition editor inserts display spaces and maps touch and accessibility
offsets back to the raw input. Candidate paging preserves the Android composing
span, and commitText replaces it.

## Engine compatibility

`EngineSnapshot.spaceAddsSeparator` tells the controller whether confirming
a reranked Chinese choice with Space also inserts a separator. Candidate
identity remains tied to the original engine snapshot. For a symbol key, the
controller asks the active engine whether the current code can continue.
Only a `SymbolCodeEngine` can override the normal key route. A fallback
engine retains its own apostrophe handling during pack discovery. The pack engine
uses a binary search over the prepared index for a hyphen, underscore, ASCII
digit or apostrophe. Matching is independent of the eight visible candidates.
After selection the same key follows normal symbol handling.

Only the letter keys start a pack composition. All three dictionary readers
share the same entry check. A trimmed, lowercased code must start with `a` to
`z` before it can consume the entry budget or reach the prefix index. The
entry validator and the engine use the same set of continuation symbols.
Only ASCII digits can extend a code. Candidate text retains its original digits.

For two-column rows and JSON string mappings, Han text in the first field
identifies a value-first entry, including mixed words such as `A股`. Otherwise
the first field supplies the code. The reader validates the chosen direction
once. YAML syllable joining uses the same Han check. Tab-delimited rows
retain empty fields when split. The first two fields must each contain text
after trimming. Later fields such as frequency cannot fill an empty column.

JSON records, pairs and candidate lists accept only strings as text. A
non-string in a pair keeps its position and invalidates the row. Nested
records still contribute entries through the streaming reader. A container
never supplies its serialized form as text. Explicit JSON records keep
their declared roles. Both staged installation and re-enabling require a
nonempty index on the worker. Registry refresh also excludes unavailable
engines.

Language packs and the built-in English engine set `EngineUpdate.learningText`
to the word before adding a suffix. A
separator on its own has an empty learning value. Existing editor acceptance,
privacy and learning preferences still apply.

The optional `model-scoring` module depends only on `engine-api` and the pinned
offline ONNX Runtime. `app` composes it through `CandidateScorer`; Rime/JNI never
owns the model. `ime-core/ModelRankingPolicy` and controller revisions preserve
candidate identity and routing. The app coordinator owns successful-commit context
and UI/privacy lifecycle; `AsyncCandidateRanker` owns one lazy worker, one pending
request and a coalesced content-free delivery. If scoring is cancelled or
interrupted, cleanup releases the old scorer on the worker and checks for
newer pending work under the queue lock. Interruption is restored on worker
exit. Disabling or closing still discards queued input.
A personal-data refresh or
a declined first page request with unchanged candidates rechecks the current
model winner by identity and rebuilds native selection routes. Fresh personal
priority, dictionary edits, successful paging, privacy
restrictions, changed input and explicit ranking clear revoke that preservation.
Disabled input creates no model
or worker. See [ADR 0011](adr/0011-experimental-model-ranking.md) and
[model integration](model-integration.md).

Rime is the sole built-in Chinese engine, with its existing controlled fallback.
The test dictionary engine and engine-choice preference have been removed.
`engine-dictionary` retains only public next-word indexes and glide decoding.
Language packs and encrypted personalization remain separate capabilities.

Chinese nine-key input is an optional Rime capability. Rime's algebra compiles
telephone digits into its public spelling index on the preparation worker;
segmentation, ranking, abbreviations and fuzzy matching remain in librime.
`EngineSnapshot.readings` and the optional `ReadingSelectionEngine` port expose
bounded reading choices without leaking native types. The syllable table is
generated from the pinned Luna Pinyin data at build time. Choosing a reading
replaces the matching digits at the start of the first unresolved numeric span
through an allowlisted JNI call. The replacement reuses a separator at the
selected syllable boundary. Only readings that fit the 128-character limit
with their separator are offered. Backspace restores the previous spelling,
including manual separators. Partial candidate selection disables reading
replacement so fixed text cannot be overwritten. Reset and close clear history.
The keyboard binds its shared reading column to the active editor or draft
snapshot when applying the layout. Changed input or readings stop any fling
and return the column to the top. Identical refreshes preserve its position.
Leaving a draft restores the latest editor
choices. An idle nine-key layout keeps the empty column to avoid moving keys.
Text editors in English, sensitive editors and engines without the capability keep the full
keyboard. Number, phone and date/time editors use a literal numeric layout.
Literal digits from the symbols page finish composition before direct
commit, so they cannot accidentally become nine-key spelling codes.
When a symbol follows a highlighted candidate, the controller verifies its
page and identity before calling `InputEngine.selectCandidateBeforeSymbol`.
English keeps the exact spelling highlighted ahead of ranked completions
and personal shortcuts. If paging evicts the original row, the controller
offers the spelling without revisiting the evicted page. Space commits the
typed spelling and a space. Punctuation preserves the spelling without
adding a space. Only an explicit selection expands a completion or shortcut,
including those in English language packs. Selecting a built-in English
word still adds a space. A rejected word stops the following symbol.

Keyboard rows allocate cumulative pixel boundaries across the full available
width. Rectangular keys dispatch on release in the current event, support
independent pointers and cancel when a gesture leaves the target. Keys check
up to 32 historical samples per event and cancel on larger batches. Android
can flag a single pointer's release as cancelled while another key still
receives movement. The panel cancels the entire gesture on window focus
loss or a framework request to cancel pending input. Input remains
synchronous through ime-core. Public-fixture instrumentation measures key
dispatch, editor updates and the next frame separately.

## Keyboard appearance and editor actions

`ime-core/EditorInputOptions` contains only immutable public editor configuration:
layout class, numeric flags and Enter action. It is independent of input text and
privacy decisions. The controller and UI use the same Enter policy, including
`IME_FLAG_NO_ENTER_ACTION`. Existing conservative editor privacy classification
continues to decide whether suggestions and personalization are allowed.
When a Chinese or English composition is active, Enter commits its raw input
without performing the editor action. Only Enter with no active composition
sends a newline or performs the editor action. Chinese Space and explicit
candidate selection retain candidate conversion. The editor adapter registers expected
selection and composing-span updates before platform calls, so synchronous
callbacks and delayed acknowledgements cannot discard a subsequent key.

`ime-ui/KeyboardAppearance` owns independent palette, material, geometry and background
values. Six materials share unchanged rectangular touch geometry. Dedicated key
and background drawables do bounded rendering only; no file reads, bitmap decoding,
EXIF parsing or blur occurs in the UI. Background opacity blends onto the opaque
palette surface, leaving text opacity and the IME touch region unchanged.
`app/settings/AppearancePreferences` persists nonsensitive choices and an image UUID,
preserving existing palette/height keys with defaults for the additional fields.
`ToolbarLayout` stores ordered action names, hidden actions and a spacing
choice. Normalization drops duplicate entries, restores missing actions and
keeps More available. The compact, standard and relaxed options allocate
48, 52 and 56 dp per shortcut. Resetting the toolbar preserves other appearance
values. The theme preview and keyboard use the same layout model.

Setup prompts only navigate after confirmation. The IME routes an unavailable
handwriting resource to its entry in the dictionary manager. In the lightweight
bundle a long press on Space can also open the local model settings prompt
when dictation is off or the model is unavailable. These actions do not
download resources, grant microphone access or begin recording.

`KeyboardBackgroundStore` owns a bounded serial worker, the system-granted image
import, and a dedicated AES-GCM file/key under noBackupFilesDir. It normalizes and
re-encodes bounded PNG/JPEG/WebP rasters, strips metadata and atomically writes an
independent revision before publishing its identifier. No URI permission is retained.
Superseding an image change releases the previous page's busy state once on
the main thread. Closing the owning page or starting another change on the
same page withdraws that callback. A superseded
import cannot publish an image, and queued removal still runs on the serial worker.
Appearance controls submit field edits. On commit the settings repository
applies each edit to the latest saved appearance. This keeps a delayed slider
release from restoring a removed image or displacing a newly published one.
`BackgroundImageCodec` checks the bounded stream against any declared asset length.
`BackgroundImageContainer` checks the framing of the bytes actually read before
decoding, since a platform decoder may return pixels for an incomplete file.
Deletion revokes pending imports, cancels queued image loads to free worker capacity,
and clears the selected identifier. The serial worker attempts to remove each
background file and the isolated key independently. Detached views receive no
completion, but closing the view's request leaves queued deletion in place.
Orphans are cleaned on startup/mutation.
A separate bounded cancellation worker closes stalled provider descriptors; requests
expire after 15 seconds. View-scoped `KeyboardAppearanceBinding` owns display bitmaps,
cancels stale delivery and releases images on view replacement/hide/destruction.
There is no application-wide decoded-image cache. Appearance changes keep the existing
session/authentication invalidation. The nonexported secure appearance Activity previews
the real keyboard without editor, engine or personal-data callbacks. No theme downloads,
new permissions or exported components are introduced.

Keyboard AI and private input place their draft and candidate row with the key area.
Steganography edits each field in place, with a fixed Next action and a candidate row above the keys. In wide windows the controls and editor can sit side by side.
The candidate row uses space already budgeted for the draft, so showing or
clearing candidates preserves the key position. The work panel density preference
changes those budgets. The appearance preview uses a synthetic private draft.

Keyboard rows and keys are reused while their weight geometry is unchanged.
One-shot Shift resets after a letter; a timed hold locks case. Binding revisions,
gesture cancellation and view release prevent old touches from sending a changed
key. Insets affect decoration only, keeping continuous rectangular touch regions.

`InputEngine` 是稳定端口。native 适配器还包含单独的 `NativeRimeBridge` 边界，因此 librime C API
变化不会传播到 Kotlin 业务层。Rime 运行时显式发布未初始化、初始化中、就绪和失败状态；native
库缺失、初始化失败或无法创建探针会话都会进入失败状态并使用降级引擎。发行构建通过
`requireRime` 属性阻止误用降级引擎。

## AI provider routing and discovery (2026-10-07)

`ai-api/AiEndpoint` validates and resolves API bases and full generation addresses
for the explicitly selected `AiProtocol`. `AiModelCatalog` is separate from the generation port. Its sole runtime
implementation is still `app/ai/OpenAiCompatibleProvider`; `AiTransportExchange`
is an injectable I/O contract whose only production implementation lives inside
that provider. `AiResponseReader` bounds catalog and non-streaming JSON responses.
No network dependency or permission is added.

`AiModelDiscovery` owns a cancellable settings operation; `AiModelPicker` owns its
protected, unsaved multi-selection. An explicit fetch uses the current edit's key
and endpoint with the saved network policy. Saving continues to use the same
configuration repository (format 5; prior formats reset by user choice). Manual models and per-model capabilities
are preserved without treating catalog metadata as capability grants.

Request configuration binds at enqueue time; execution rejects a changed snapshot.
The absolute timer includes queue wait. Cancellation purges only cancelled tasks,
not other operations. Workbench configuration reconciliation revokes old context,
results and pending writes even before the settings observer is delivered.

The workbench header exposes the current model and New chat while editing or
viewing results. Quick selection uses only the active provider's saved model IDs;
`AiWorkbenchController` owns this transient choice. `AiRequest.model` binds it to
the request, and the transport validates membership and media capabilities against
that model in the captured configuration. Switching requires an idle save state,
starts empty context and clears draft attachments. A failed save keeps the
answer available for retry or explicit discard. Undoing compression retires
queued items only after the controller accepts the undo. Closing the workbench or
changing configuration restores the saved default. New chat retains the transient
model but discards the draft/context. Neither action sends a request or changes
the stored configuration/conversation formats.

Chat Completions SSE data lines are assembled per event within fixed limits. Completion requires a
single text choice ending with `stop`, followed by `[DONE]`. Missing stops,
post-stop content, tool payloads, multiple choices and trailing JSON are rejected;
usage-only events remain supported.

`AiRequestEncoder`, `AiProtocolResponse`, `AiEventReader` and `AnthropicStreamReader`
isolate wire schemas from the single transport's lifecycle. Responses and Messages
have their own explicit terminal events and bounded text-only completion checks.
The protected provider editor selects protocol/streaming and previews routes.
Responses disables remote response storage. Audio remains Chat-only. HTTP errors
retain operation and status without reading server bodies. See [ADR 0024](adr/0024-ai-provider-protocols.md).


## Explicit AI page references (2026-10-07)

ADR 0019 adds a separate optional platform adapter under `app/ai/page`.
`PageReferenceService` owns Android accessibility nodes; `PageTextCollector`
performs bounded traversal through a testable node port. `PageReferenceBroker`
connects that service to `AiPageReferenceBinding`, whose lifetime belongs to the
IME. The broker retains no text or InputConnection. It uses its own one-thread,
one-queued-task worker, independent of key conversion, transport and storage.
The entry point uses the broker's availability policy, including its connection,
reference opt-in, learning/incognito and AI/network settings; session privacy is
checked separately before offering settings or starting capture.
Event callbacks only invalidate via window metadata; only an explicit capture
request retrieves nodes. Generation checks occur during traversal, UI delivery,
reference acceptance, Send and Insert. See ADR 0019 for limits and OS caveats.
Window-state and window-set events conservatively revoke review without synchronous
window enumeration, including navigation that reuses source identifiers. Android's
package-less bounds-only IME resize event is the sole metadata exception; all other
window-set changes revoke immediately. Unselected
snapshots expire after 30 seconds; checklist views retain only 160-character previews,
and the binding alone owns the complete snapshot until confirmation or expiry.

`ai-api/AiReference` defines platform-free source content and the combined context
budget. `AiContextSelection` owns selected message indices and transient references,
independent of the saved transcript. The provider encodes references as quoted
USER data and never promotes source text to SYSTEM instructions. The context view
can preview exactly selected history and references; unchecked blocks do not enter
requests. New chat/model/editor transitions reset selection and revoke page work.
Explicit Cancel also clears selected history/references and revokes page work;
ordinary draft editing stops output while preserving the user's context choices.

`AiConversationListView`, `AiContextView` and `AiPageSelectionView` split presentation
by responsibility within a bounded keyboard viewport. `AiConversationNameEditor`
uses the isolated draft for a title, then restores the question. Both transitions
cancel held keys and pending touches even when the keyboard stays in editing
mode. Opening a different conversation, starting a new one, resetting the AI
session or applying a different model also retires the old input gestures.
Refreshing the current title leaves key repeat active. Encrypted rename
uses the existing title field and serial storage worker; there is no format change.
Internal imported text becomes removable references. `AiComposeActivity` remains
nonexported: earlier external sharing descriptions are superseded by this entry.

The screenshot amendment adds `PageScreenshotBroker` as a separate in-memory
boundary. A future Android screenshot adapter may provide one explicitly requested
frame to a verified local OCR implementation. The broker does not write pixels to
disk, recycles the bitmap after OCR, bounds work to one queued task and rejects
late delivery after generation, session or policy changes. Until a full-page OCR
model is verified, the adapter remains unavailable; the single-character handwriting
model is not treated as page OCR.


## Review hardening (2026-10-08, round 2)

Settings exposes explicit whole-vault deletion independently of feature enablement
and personalization clearing. `SecureClipboardVault.purge` reads no plaintext;
it shares the authenticated clear path's generation, lock, two-store/key deletion
and fail-closed retry behavior. The UI cancels pending paste consent before
scheduling storage work. See ADR 0002 for the approved deletion semantics.
Management additions have a 30-second monotonic deadline and an owner-thread
expiry callback; late workers recheck the deadline and clear owned buffers.

Language selection writes the built-in language and cleared package in one
preference transaction, then refreshes the IME mirrors before another key.
Viewport policy supplies the wide-window row-height choice separately from the
compact-row constraint. Unused public Rime configuration deletion is best effort;
failures are retried on a later configuration switch and do not disable a valid
selected schema. Persistent filesystem failure may retain unused public files.

Language-pack dictionary loading verifies bounded, strictly decoded UTF-8 and the
manifest hash of every parsed file, including files after the entry budget fills.
Any missing, truncated, modified or unreadable payload rejects the entire load.
ZIP central-directory metadata is checked before extraction: special Unix types,
including symlinks, are rejected. This metadata-only bounded parser supplements
`ZipFile`, canonical paths, staging isolation and manifest/hash validation; it
never extracts files. Multi-disk, ZIP64 and inconsistent central-directory layouts
are rejected. The installer uses the same fail-closed enablement fallback as scans
when saved enablement state is corrupt.

Language pack settings bind each row to the displayed package, including its
file hashes. Selection and removal compare that package with both the settings
snapshot and the installer's latest in-memory list. This covers the interval
between same-version replacement and registry refresh without file access on
the UI thread. Only the currently displayed removal dialog can submit once.
The installer verifies the manifest again under its lock before removal.
Once the enabled-state entry is removed, a leftover uninstall directory
stays outside discovery. A failed cleanup blocks reinstalling that ID and
version until a later scan can finish deleting it. The registry can retire
the removed engine and continue serving other versions in the meantime.

AI storage errors have a distinct user-visible classification; failed mutations
do not claim history loading failed. All stream failures show the result pane.
Page-reference binding accepts the broker and enablement query directly, preserving
its owner-thread lifecycle while allowing isolated delayed-delivery regressions.
Current-but-invalid delivery releases pending review immediately; superseded
callbacks cannot clear a newer request. Confirmed reference rows default to bounded
Unicode-safe previews. Full context remains available by explicit preview, and
leaving that pane resets the full-text display. This reduces View text copies;
the controller's bounded immutable strings still remain until context invalidation.

## Optional public resource delivery

See [ADR 0021](adr/0021-optional-public-resources.md). Full and lightweight APKs
share one runtime and all Wanxiang core dictionaries. `engine-api/PublicResourceSource`
exposes worker-only resource leases; `language-pack/PublicResourceStore` validates,
publishes and shares immutable data, while app dictionary settings own explicit
GitHub requests. `engine-rime` and `model-scoring` receive the source by injection.
Registry publication checks the atomic rename before notifying readers. A listener
can synchronously publish another update. Only the latest revision can collect
unused files, and active leases still protect their files. A damaged registry
disables packs until an explicit enable or verified reinstall. Recovery skips
collection until a later operation reads a valid registry. Interrupted language-pack
replacements recover the previous version under the installer lock.
The resource list validates the files behind each registered download on a
worker. A missing or damaged download takes precedence over a bundled copy
until removal or verified repair. Handwriting checks only its own resource.
Full bundles Mini only; LTS and handwriting are download-only in both APK
bundles. Reviewed Emoji artwork remains bundled in mobile APKs alongside the
catalog and text insertion path. Native libraries stay
bundled. The bounded Chinese glide index is derived from Wanxiang at build time;
legacy Luna/essay files are excluded from APKs.

## Compressed deployment and reduced inference (ADR 0022)

`engine-rime/XzDictionaryReader` bounds and validates XZ streams on the existing
Rime worker before atomic generation activation. `model-scoring` consumes Mini
resource leases; model resource revisions invalidate asynchronous rankings. Lite
omits Mini/LTS/handwriting, while full bundles Mini only. The shared ONNX CPU
runtime is compiled for the reviewed graph/operator set into every APK; downloaded
resources never introduce native code. See ADR 0022 and tools/onnxruntime/README.md.

Review hardening (2026-10-10): `SecureClipboardVault.summaries` reports index
unavailability without decrypting the body. The app carries that failure through
the existing panel/session revision check into a generic UI error. Authenticated
management compares the authoritative body's IDs/timestamps with the independent
index and repairs only mismatches or failures, rechecking the deletion generation
after index I/O. Formats, keys and authentication boundaries remain unchanged.
Dictionary catalog parsing validates GitHub asset addresses before displaying rows,
and resolution and transport each revalidate them. Reduced runtime trust is rooted
in `tools/onnxruntime/runtime.lock.json`; ONNX/XZ checks resolve the matching build
variant. Public-resource publication builds Mini from pinned upstream inputs and
compares against the reviewed catalog without fetching the Release being created.

The exact managed/no-grammar default Rime generation also carries three reviewed
prebuilt public artifacts (table, prism and reverse) under `assets/rime/prebuilt`.
`tools/rime-prebuilt` uses the pinned host deployer and reproduces the installer's
normalized schema and generation-specific dictionary header. `RimeAssetInstaller`
validates the source-bound manifest, bounded XZ streams, both hashes and binary
formats before unpublished shared-build activation. This is a build cache, not a
second dictionary owner: all 16 source tables remain bundled, changed/custom and
grammar-bearing generations retain worker-owned native compilation, and native
conversion still gates `READY`. Default recovery redeploys missing or damaged
artifacts even when the generation marker remains; a missing shared build
directory is not a valid cache hit. Custom recovery does not apply their hashes.
Initialization validates the requested default generation's installed artifacts
before native reuse. A fresh runtime loads and verifies the persisted fallback
only if the requested generation fails. Fallback conversion must also succeed
before readiness, and cleanup still follows native verification.
The build verifier uses explicit failures that remain active under Python
optimization. Generic source deployment skips
`rime/prebuilt`; after conversion verification, cleanup reclaims the exact
app-owned base/shared archive copies made by older builds without entering user
generations. See [ADR 0027](adr/0027-reviewed-default-rime-artifacts.md).

Weekly dictionary proposals follow [ADR 0028](adr/0028-dictionary-source-split.md):
fourteen tables resolve to a pinned rime-wanxiang-data archive, while lianxiang
and renming retain explicitly recorded reviewed sources. Table ownership is
complete and unique. Preparation stages and verifies the entire candidate before
publishing its lock/output; the bot job regenerates matching default artifacts
before opening/updating the review PR. Android runtime/category contracts remain
unchanged, and host verification does not replace device acceptance.

## Optional on-device inference

`LocalTextGenerator` is the app's offline generation port. The desktop and IME
controllers authorize the route and send a bounded draft plus explicitly
selected conversation turns. `LocalModels` owns the verified model store and
the shared text and speech task reservation. It passes leased data files to
the CPU runtime on a worker. The keyboard recorder produces one bounded PCM
buffer for the selected speech recognizer. After a normal release,
the worker shortens runs of digital zeros lasting at least one second at
either end. It moves samples within that buffer in 10 ms filterbank steps
and retains at least 100 ms. Quiet nonzero samples and internal pauses stay
intact. The capture deadline applies before this step. For SenseVoice, a synchronous JNI callback
binds the graph output to a bounded native buffer for one recognition call.
Decoding reads that buffer directly, avoiding a full score copy into the IME
heap. IME rendering and editor binding checks stay on the main thread.

The space key handles interruption during a hold. After release, the status
bar keeps cancellation available through model loading and transcription.
Losing window focus, cancelling pending input or retiring the keyboard revokes
that request. A transition from loading to transcription preserves the same
cancel button gesture. Finishing the request clears held and posted clicks
before the button can serve another request.

After the IME revalidates the released hold, `InputSessionController` joins
the unfinished input and the transcript without adding a separator. It uses
the raw spelling unless the user has already selected a segment, in which case
it keeps the visible composition. `PanelEditorConnection` replaces the composing
span in a single private edit. An explicit rejection leaves the preedit editable.
An accepted or uncertain dispatch retires the old composition without sending
a second edit. The controller checks the edit revision after dispatch.
Refreshing candidates leaves that revision intact. A new edit or session
advances it and keeps the earlier cleanup from resetting the new input.

[ADR 0051](adr/0051-offline-dictation-downloads.md) adds two Zipformer
profiles to the local model catalog. The keyboard binds the selected model
ID to one hold and rechecks it together with the original editor. The same
worker owns the verified lease, warmup and decoder lifetime for both
SenseVoice and sherpa-ncnn. The latter uses an APK-built CPU reader with
a bounded PCM feed and a cancellation check between steps. The settings
home opens a dedicated voice page. AI entries only expose text models.
The storage worker can precheck the selected speech installation. After
a successful check, an unchanged installation may overlap a full digest
recheck with recording. Native loading still waits for that recheck.

[ADR 0052](adr/0052-offline-speech-readers.md) separates the selected
reader from its file lease. Both SenseVoice choices reserve one installation.
The sherpa-onnx reader builds the upstream CPU recognizer against the
existing reduced runtime. The tinyasr reader feeds Mandarin PCM to a
private Rust transcription. VoxNexus MNN uses a streaming decoder in the
local verification build only. All three use the existing hold and worker.

Both public download adapters offer the same route picker for eligible
GitHub downloads and resumes. Direct access is preselected.
The two tinyasr GitHub raw files only support direct access.
Catalog queries stay direct. A relay can receive only a validated public
file URL with an independent integrity check. The two Zipformer models use
the same GitHub release rules as SenseVoice. The AI adapters, language
packs and editing session have no access to this choice.

Dictation ticks use the elapsed clock at microphone startup. The toolbar
announces the final five seconds once and leaves Space in place. The voice
shortcut opens the speech page without starting a download
or requesting a permission.

The shared executor distinguishes chat, dictation and carrier reservations.
Only a new chat request may queue behind a cancelled chat. The standalone
public carrier harness exercises the reservation and operation gate without
adding a format, model prompt or reader to the application. The model
menus remain unavailable for user messages.

The assistant and keyboard each have a local model preference in the display
settings store. Writing a choice leaves the active editor session intact.
On entry, the workbench resolves that choice against the installed catalog and
current permissions. An unavailable local choice leaves local submission
disabled until a verified model is available.

The model settings screen uses an independent network adapter and a serial
storage worker. The weight manifest fixes exact bytes, per-file hashes and the
inference contract. Downloads stage under `noBackupFilesDir`; activation is an
atomic pointer update and leases pin files while native sessions are open.
[ADR 0048](adr/0048-optional-local-models.md)

## Dictionary management

Dictionary overrides carry the query's exact-match flag through candidate
merging. The learning code stays canonical and reconversion keeps the physical
keys. The worker prepares compact and segmented suppression keys. Both the
shortcut index and the overlay compare whole strings lowercased with Locale.ROOT.
The search offset budget includes public rows and retained local edits.

Language pack text files give tab columns priority, then parse assignments
before whitespace pairs. Closing the registry retires publication under a short
lock independent of the scan. A late scan cannot repopulate the registry.
Recursive public catalogs count short names before filtering by size and omit
ambiguous entries. The normalized text-first dictionary format reserves a
leading `#` for comments. An unrepresentable entry rejects the entire update.
The installed registry
is the commit point. A failed source receipt produces a warning and a reload
of the installed list without retrying the download or changing identifiers.

`ImportDocument` owns one temporary picker read for language packs, user
phrases or personal expressions. The page worker waits up to 120 seconds for
opening, copying and closing the source. Cancellation interrupts the wait and
dispatches descriptor cancellation or stream closure to a separate bounded
pool. The reader pool has two threads. A language pack uses a unique temporary
archive and takes the installation lock only after the source is closed.
The installer checks both thread interruption and the original request during
ZIP directory checks, chunked extraction, dictionary reads and any cold scan
of installed payloads. It checks once more before replacing the directory.

Public sources can contain rows outside the private edit format. The entry
browser skips those rows before counting matches. A page offset belongs to
the query and filter that produced its buttons. A different query starts at
the first match. Percentage weights convert in decimal units, truncating
any remainder smaller than one hundredth of a percentage point.

ADR [0023](adr/0023-dictionary-management.md) extends public dictionaries with
per-table selection, fixed-source replacement and encrypted local overrides.
`BuiltInDictionaryStore` supplies a locked public snapshot to `RimeAssetInstaller`;
the mandatory `zi` table survives all selection changes. `DictionaryEditRepository`
owns the separate encrypted names/entries/tombstones. `DictionaryPersonalizationStore`
composes only enabled dictionaries on `QueuedPersonalizationStore` workers, after
privacy gating. `PersonalCandidatePaging` filters native rows without changing their
selection routes. Settings search, original-file reads and archive work stay off
the input thread. Restore-original and global deletion revoke stale edit writes.
Entry search lists retained local changes before unmodified public rows, so an
upstream removal cannot hide an active override from management. Editor forms
capture the displayed data generation when opened; saving cannot adopt a newer
generation after reset. Completion callbacks close only their submitting dialog.
Both dictionary pages pass the management task's cancellation check through
to the encrypted store. Each local change rechecks the task and the repository
generation just before the staged file replaces the committed file. Reads and
ordinary updates wait for the repository lock and reject any generation with
an outstanding reset or clear.

Search results distinguish public rows from saved local changes, even when
their text, reading and weight match. The entry form keeps the displayed
local change for Save, Delete and Undo. Rename keeps the local name and
generation from the installed list. Under the write lock the repository
compares just that change or name, so an unrelated edit can proceed. A new
entry or a moved addition must leave both dictionary keys and replacement
pairs unique within the dictionary.

Installed dictionaries, bundled table selections and optional resources use a
shared bounded UTF-8 registry reader. It checks the base, backup and temporary
file types before Android's atomic recovery and parses the entire JSON document.
Dictionary list errors stop mutations that depend on the list. Offline restore
holds the selection lock and then the download lock. It stages any download
changes, saves the selection and commits the download list before cleanup.
Restoring bundled originals from settings removes replacements and disables
extras in one list update. The extra files and local edits remain available.
Optional resource readers disable packs on I/O errors. Writes require readable
storage so a temporary failure cannot authorize collection of active files.

Management pages share `app/management/ManagementTaskRunner` for bounded worker
delivery and request-generation revocation, plus content-free localized list
feedback. Read failures remain distinct from empty results. Reload actions only
read local lists; they never replay a save, delete, import or network request.
Canceling a dictionary task invalidates its pending results and reloads the
installed list locally. A completed resource check clears the busy indicator
and shows the previous list behind its confirmation dialog.
Private clipboard reload always returns through its existing fresh system
authentication entry. Personal phrase rows and drafts are cleared when the page
stops. The phrase adapter clears its list synchronously and leaves rows blank
while a replacement diff is pending. Both phrase and expression rows cancel
held presses and posted clicks before replacing edit or delete listeners.
Unchanged expression rows receive fresh bindings after scrubbing. Scrollable search/forms and content
height rows support narrow windows and larger fonts without changing stored data.

## Review hardening (2026-10-18)

Secure clipboard mutations stage the body-free index before writing the body.
The atomic body write is the commit point; cancellation is checked before that
point, and a completed save is not subsequently reported as cancelled. Precommit
failures restore the prior state under the vault lock and deletion generation.
A failed body rollback blocks further access. This is not a crash-atomic two-file
transaction: process termination may leave stale index IDs/timestamps, reconciled
against the authoritative body only after authentication. Formats and keys stay
unchanged. Settings deletion is application-owned and bounded, retaining completion
results across Activity recreation within the current process; it is not a durable
receipt across process death.

AI submission receives the current editor privacy policy. The isolated local draft
captures Chinese layout options and shares preedit validation with the editor
session, retaining nine-key digits and double-pinyin codes during engine handoff.
It continues to bypass personalization. Pending dictionary filtering hides unsafe
native candidates while Space preserves any fixed segments and the remaining input.
A missing runtime engine exposes failure and allows explicit preparation retry
within the session.

Language-pack factories share a linear-space prefix index. A lookup takes the
exact shortcut's values in dictionary order, then queries the range of longer
shortcuts for completions. These retain their group order and fill the remaining
slots up to eight distinct dictionary values. English retains the typed spelling
before these suggestions. Lookup uses the existing bounded subtree summaries.

Public resource verification retains at most 64 process-local entries after full hashing. Cache
hits require identical device/inode, size, mtime and ctime and the same pinned
digest; unsupported identity metadata falls back to full hashing. No trusted
metadata ticket is persisted, and cold acquisitions retain full verification on
the worker. UI header/options and unchanged list models skip redundant rendering;
 these changes do not establish measured frame-time or cold-start improvements.

## Standalone AI entry (2026-11-01)

The two chat surfaces share a repository per model route. Creating a chat
requires an absent ID. Continuation compares the full last saved snapshot
under the repository lock. A conflicting write drops the stale selection
and prompts the user to reopen the chat. Single-chat deletion notifies
bound controllers and retires pending replies for that selection.
History rows carry an opaque, in-memory revision issued by their repository.
Updating a record retires its revision even if the timestamp stays the same.
Rename and delete compare the reviewed row under the storage lock. Pending
deletion expires when the list closes or the reviewed row changes. Appends use
the title in the last committed snapshot, including a rename whose UI callback
is still queued. History loading has its own request counter.

While a completed answer is being saved, the first new chat, history selection
or confirmed deletion occupies one pending slot. Both panels disable further
row actions until the save succeeds and close the list only for an accepted
selection. A failed save cancels the pending action, leaves the answer visible
and offers explicit discard. Both hosts block rename during generation and
until the answer is saved. The assistant also blocks it for queued prompts.
Title edits refresh the list and preserve the current answer and insertion state.
Pending renames are tracked per conversation. A second rename of the same
row reports a conflict. A pending transition blocks submission in the
controller and both hosts. Selecting a chat binds its ID before reading.
The draft remains editable during that read. Only successful loading or an
explicit new chat enables sending after a failed selection. Editing the next
turn's context can discard queued prompts without cancelling a finished save.

Only deletion of the selected or loading chat runs the host cleanup callback
and stops that turn. An unrelated deletion checks the reviewed row revision
and has its own generation so the next queued prompt can proceed independently.
Resetting the workspace or revoking access invalidates pending history edits.
The encrypted format is unchanged. The standalone transcript shows completed
turns separately from the question currently being answered. Rejected context
edits restore their checkbox. Local inference has no reasoning selector.

The accepted 2026-11-02 context extension (ADR 0030) adds persona, scoped memory
and reviewed projection models in `ai-api`. The private library review surface
uses serial background I/O. `user-data` owns one atomic role/memory store with a
separate key; conversation formats remain unchanged. Explicit selection enters
structured user content only on submission and shares the history/reference
budget. Lifecycle/data revocation discards selection and pending callbacks.
The keyboard does not read this library or inherit standalone roles.

[ADR 0029](adr/0029-standalone-ai-entry.md) adds a second launcher icon in the
same APK. The exported, content-free `AiAssistantLauncherActivity` opens only
the private `AiAssistantActivity` with a clean explicit Intent. The full-screen
`ime-ui/AiAssistantPanelView` renders user input, streaming answers, model and
reasoning selection, context review and saved-chat controls. The host supplies
an explicit standalone policy to `AiWorkbenchController`; keyboard calls still
derive their policy from the actual editor. The independent coordinator shares
the existing transport and workers, without sharing IME request cancellation.
Neither the new panel nor host has an external editor or clipboard read port.
Configuration/settings revocation and data deletion invalidate pending results
and storage; leaving the private chat cancels and clears transient content.

Device mode opens the existing process-owned task loop. A local bounded launcher
query provides eligible targets, without transmitting the application list.
Pending starts bind configuration, capability policy and data generation to a
single-use elapsed-time deadline; Stop also cancels these starts. A new Activity
instance can stop the active coordinator without recovering an old Activity
handle. Existing foreground binding and in-task approval/stop overlay remain
authoritative; opening the panel is never an automatic task resume.

### Local programs

The standalone workbench opens a private Activity for explicit editing,
validation, execution and preview. Its local program worker admits one request
at a time and terminates its idle thread after use. The ordinary keyboard
does not initialize the worker.

The separate JVM-only module `local-program` owns lexing, validation, evaluation
and output encoding. The JVM module boundary keeps Android, input, AI transport
and data adapters out of the evaluator's dependencies. The app supplies only
bounded text, two run modes, a monotonic admission time and a cancellation check.
The foreground owner and AI data generation gate publication. Draft and preview
text live in the Activity only. [ADR 0043](adr/0043-bounded-local-programs.md)

### Explicit local workflows

The workflow Activity owns the template, document picker, approvals and preview.
The pure module normalizes the selected CSV to a bounded JSON value and passes
each step only its declared inputs. The final JSON preview is the exact save
payload. The host compares template, owner, canonical document and payload
identity before consuming approval. The shared text reader and new-document
writer enforce the descriptor boundaries. Foreground revocation fences writes
and makes their in-flight completion uncertain. The picker handoff pauses
dispatch and carries a single opaque return ticket. [ADR 0044](adr/0044-explicit-local-workflow-approvals.md)

### Local list tasks

The existing device task Activity previews the selected target and a bounded
visible marker. Explicit launch uses its existing guard and foreground handoff.
The coordinator's fixed route reuses the device lease, approval overlay and
action dispatcher. The broker gates one downward scroll on a fresh approval
in the bound window. After the scroll settles, a new protected snapshot
supplies the marker result. The route bypasses model transport and Stage 6
execution and captures no screenshot. [ADR 0045](adr/0045-approved-target-app-workflow.md)

## AI device agent (2026-10-19)

The last of 24 model requests is reserved for a final answer. An action in
that response is refused before approval or dispatch. The activity checks
attachment metadata on a separate bounded worker. Stop and the 15-second
deadline retire the result before requesting cancellation. A provider that
ignores cancellation can occupy that worker until its call returns.

Device tasks intersect the active model and protocol with the selected media
type. Sensor tools also require platform support and permission. The selected
MIME type stays local and must match the provider type before reading bytes.
The coordinator rechecks eligibility before observation, each tool list and
execution. The final provider check remains independent. Responses functions
with optional arguments use non-strict schemas. Local validation still rejects
unknown keys, nulls and wrong types before an approval can be issued.

Physical scrolling requires the corresponding advertised node action. A
generic forward or backward request remains distinct. The overview and Android
adapter share record permissions. A missing contact detail cursor fails the
read. An absent or reversed calendar end is reported as unknown. Expanded
completion text uses the model message limit, while replay retains only the
generic outcome.

The 2026-11-01 interaction follow-up separates the standalone chat composer and
device-task start/stop controls from scrolling content. `AiChatQueue` is an
owner-thread, memory-only ordinary-chat queue with at most four pending messages
and a combined `MAX_INPUT_CHARS` budget. Posted drains carry a revocable generation;
configuration, context/model changes, screen-off, data deletion and leaving the
host discard pending messages. Explicit stop or provider failure pauses delivery.
Only the current bound foreground chat can recover its active prompt and pending
items individually. A completed turn is excluded from recovery on save failure. Queue dispatch also rechecks focus, configuration
and data generation. It has no device-tool port. Successful queued continuation
waits for optional conversation persistence to settle; storage failure stops it.

`DeviceCapabilityOverview` projects the fixed action catalogs, current policy,
platform features and operation-specific permissions. It never grants authority
or reads category data. Configuration remains in the existing settings surface.
Task examples populate a draft only. App search filters the already bounded local
launcher results. `DeviceTaskTimelineView` renders bounded state/action/approval
rows without constructing or executing actions; target-overlay approval remains
authoritative. Each new task consumes fresh screenshot consent.

The device agent is a separate operation-capable path from the ordinary AI
workbench and from the read-only page-reference service. Platform-free request,
snapshot, policy, action, result and provider contracts live in `ai-api`. The
`app/ai/device` package owns Android lifecycle orchestration, policy evaluation,
protocol decoding, redaction, the bounded coordinator and the action dispatcher.
`DeviceAgentAccessibilityService` is the only class that owns accessibility nodes,
gestures, global navigation and the in-task accessibility overlay. It is protected
by `BIND_ACCESSIBILITY_SERVICE`; the broker exposes immutable values and never
retains an `Activity`, `View`, `InputConnection` or node object.

The dependency and data path is:

```text
AI panel device draft
  -> DeviceAgentCoordinator
  -> DeviceAgentProvider (OpenAiCompatibleProvider / sole HTTPS transport)
  -> bounded DeviceScreenSnapshot
  -> static DeviceActionCatalog + DeviceAgentPolicyEvaluator
  -> DeviceAgentAccessibilityBroker
  -> DeviceAgentAccessibilityService
```

Tasks are bound to session generation, target package, window ID and snapshot
ID. The broker invalidates that generation on service interruption, lock-screen
events, accessibility window changes and task cancellation. The coordinator
also enforces bounded model rounds, action count, tool results and five-minute
wall time. Unknown tools, unknown/duplicate arguments, stale snapshots and
sensitive editable nodes fail closed before an Android action is attempted.

The task listener receives its own final outcome even if a second task starts
before main-thread delivery. The IME checks the request handle and draft session
before updating the panel. Timeline observers replay bounded status history
at registration and receive only subsequent events from the current owner.
Completed tasks replay a generic status without the answer.

Idle accessibility events update only the bounded window-to-package metadata
needed for a later task. Event handling queries the focused window when a task
owns a lease. Task start resolves the live window independently and publishes a
lease only if the generation stayed current during that lookup. An observation
may revoke only the lease it started with.
Missing action-category preferences grant no categories, including observation.
Settings only persist the categories the user explicitly selects; opening the
page or enabling the agent never grants a recommended subset. Existing explicit
selections retain their meaning. The final swipe dispatcher also rejects
unparseable coordinates locally after the shared argument-validation gate.
Locally denied calls are returned to the model as bounded rejected turns without
executing an Android action; authority loss, stale snapshots and malformed
responses still terminate the task. Visible leaf text and notification title/text
are screened before entering a snapshot or result, and an incomplete snapshot
cannot drive a coordinate swipe. Stage 6 provider work uses a separate bounded
executor so a blocked content provider cannot stall accessibility observation.

Returning a replacement URI from the picker retires the previous attachment.
The new target must fit the same 256 UTF-16 unit limit used at execution.
Interruption requires another choice or an explicit skip. Cancellation removes
listeners and invalidates the task synchronously. A bounded cancellation
executor handles provider signals and potentially blocking stream closure.
The reader retains cleanup responsibility if submission is rejected. The
combined notification result ends at a complete Unicode code point.

Stage 6 record queries use `DeviceStage6Queries`, an operation-scoped owner of
the Android cancellation signal. It rechecks validity before every lookup and
unregisters on completion. Sensor cancellation wakes bounded capture waits;
the capture worker retains cleanup ownership. Android writes without a cancel
API remain in flight until the provider returns; cancellation discards their
results and forbids later steps, without retrying or claiming rollback. See
ADR 0026 for the remaining non-cooperative provider boundary.

The accessibility action catalog contains bounded navigation, pointer, waiting
and non-sensitive text-editor operations. `open_app` is constrained to the
explicitly selected target package. Stage 6 is a separate `ai-api` tool catalog
and `DeviceStage6Controller`, with its own capability switches, short-lived
target grant, one-use approval and foreground/unlock revalidation. The Android
adapter is `AndroidDeviceStage6Platform`; notification access is isolated in a
system-bound `DeviceStage6NotificationListenerService`, while one-shot camera
and microphone capture live in `DeviceStage6SensorCapture`. These adapters are
not exposed through the accessibility broker and cannot call arbitrary Android
APIs.

Stage 6 tools are limited to five current notifications for one package, a
single user-selected document/media URI, four non-security system settings,
one camera frame or up-to-one-second audio capture, one addressed SMS/call-log
record or send/dial action, and fixed single-contact/calendar record actions.
Reads and captures flow to the existing HTTPS provider only after the matching
tool approval. Text/media attachments share the existing 1 MB per-request
budget; selected URI metadata is not sent as a tool argument. URI, sensor and
result bytes are transient and cleared on task end, cancellation, invalidation
or failed delivery. No screen recording, background notification rule,
directory crawl, bulk provider scan, arbitrary file write, clipboard, payment,
permission grant, shell, root or ADB port is present. Full-support means the
complete fixed local catalog, not full device authority.

Screenshot consent is represented by a settings capability gate plus a fresh
per-task confirmation in `AiDeviceAgentActivity`. On API 30 and above the
adapter captures one bounded JPEG only while the task token, target window and
unlock checks remain valid; the provider codec sends it as a native image part
when present, and task/snapshot invalidation clears the bytes. Unsupported,
oversized or expired captures fail closed. Device-agent history is memory-only by
default. The user surface includes the isolated `AiWorkbenchPanelView` mode and
the standalone `AiDeviceAgentActivity`; the latter renders the bounded in-memory
action timeline and reattaches after rotation without starting another task. It may
remain behind the selected target app while that app stays foreground; leaving
that target revokes the task. See [ADR 0025](adr/0025-ai-device-agent-boundary.md).

### Personal suggestion learning and management

Personal priority is tracked separately from native candidate IDs. When a visible
candidate reaches the promotion threshold, the controller excludes that round
from optional model scoring and rejects late model winners. Republishing after a
data revision recalculates this flag; privacy revocation and empty compositions
clear it. Dictionary overlays preserve exact-code, frequency and recency ordering
of learned entries and rank the combined pool before bounded pagination, while
retaining override selection routes for duplicate words. These operations remain
on the existing personalization worker with the existing 20,000-entry bounds.

Composing candidates also consult the prepared exact-word frequency mirror in batches of eight (at most 60 already-produced native candidates). This preserves accumulated usage across full pinyin and initials: selecting `ceshi -> 测试` promotes the native `测试` candidate under both `ceshi` and `cs`. The total and the matching input-code frequency are combined by maximum, never added twice. Native selection routes, readings and base order remain intact. No private vocabulary is enumerated or added by this lookup, and no storage format changes. The personal-frequency promotion threshold and its current value are directly available beside learning settings and above the personal phrase list. The setting changes ranking only; the independent association switch controls next-word availability.

Personal suggestions are indexed by input code and queried through the bounded personalization worker. `PersonalCandidateRanking` combines the engine's rank prior, input match and a logarithmic frequency bonus starting at the configured threshold, which defaults to 1. Complete exact full-pinyin matches keep precedence over approximate native matches. The first personal page participates in reranking, and later personal pages append to it. The same frequency bonus reranks the bounded public next-word list. Worker completions emit a content-free notification, and the platform checks session identity and privacy before refreshing the composition or a still-visible association round. The English engine produces public prefix completions, and the controller owns its personal ranking.

Explicit candidate selection records usage by default. Space follows the highlighted built-in Chinese candidate when personal ranking changes the native default. Learning from implicit commits is an independent opt-in and requires editor acceptance and privacy eligibility. Fuzzy-only or corrected spellings learn the canonical reading. Enter commits literal input. The manager exposes 50-row pages, searches code/text prefixes and pinyin (including polyphones and initials), and edits phrase, language and weight while retaining repository identity. Pinyin matching uses a worker-loaded verified public character table. Private searches scan at most the repository's existing 20,000-term bound on a worker and return a single page to the UI.

## Input interaction repairs (2026-10-30)

The UI splits 13 offline symbol groups into pages of up to 27 symbols with
explicit page navigation and horizontal swipe cancellation. In the four-row
layout, short pages spread symbols across the first two rows in reading order
so both rows accept touch. Shift in the Chinese full keyboard renders and
commits half-width punctuation through the literal command; unshifted punctuation
retains the engine route. The selection shortcut reuses explicit private
selection import, including its existing session, sensitivity and authentication
checks. Android/host text-menu ordering is outside the IME's control.

The private temporary input panel reuses `LocalDraftInput` with an empty
personalization port, a fully masked committed draft display and visible
composition candidates, and a separate completion owner. Submit only uses the
current editor binding directly.
Settings consumes a fresh one-use system grant on either toggle. Explicit
completion can append a draft through `SecureClipboardVault` without reading
legacy bodies. A save captures the deletion generation before conversion.
The app verifies the original editor connection again before insertion.
Both submission paths ignore nested finish actions until the editor returns.
Direct submission checks the draft's edit revision before closing it. A save
remains busy through insertion and checks the original request and owner
before applying feedback. Entering and leaving the saving state cancels held
keys and pending gestures in both the preview row and the command row.
Ordinary draft refreshes preserve key repeat. See
[ADR 0036](adr/0036-private-temporary-input.md).

The shape lookup panel routes pinyin keys into an isolated query. It loads the
verified bundled Han shape index on a single worker, ranks direct and shared
components, and presents results in a recycled scrolling list using the expanded
candidate styling. Entering or leaving the results and explicitly clearing a
query retire held hardware and on-screen keys. Refreshing matches while typing
preserves key repeat. A reset press survives completion of the same search
and expires when the query, seed or definition changes. Opening a definition
retires list gestures. Back reveals the same list at its previous position.
Only a visible choice from the current revision can select a seed or commit
a result into the currently bound editor. The cell supplies a synchronous
visibility check for its binding and list revision. The service checks it
alongside the original session and connection before writing and again before
closing the panel. Shape lookup ignores nested selections during a write.
Opening a query also checks its generation after resetting the editor so
a synchronous restart cannot replace a newer query.

Backspace requests at most 64 UTF-16 units with style metadata. Complete visible
replacement spans with a known left boundary can be deleted as one unit. A span
starting at offset zero needs a short window whose length matches the acknowledged
cursor position. The adapter examines at most 64 replacement spans at the
cursor. Beyond that limit it uses the ordinary grapheme boundary. For a
multi-unit deletion starting inside the window, it also checks up to 64 spans
at the proposed start. A boundary cutting an earlier icon, or too many spans
at that boundary, delegates deletion to the editor.
The chosen span must begin at a grapheme boundary. For newer emoji, the
bundled suffix matcher also checks sequences crossing the span start, even
when the span includes a trailing label. A split character or uncertain flag
pairing delegates one Delete gesture to the editor without a length fallback.
A label-like suffix can request a host Delete key with a one-character fallback
on explicit rejection.
For missing, empty or oversized responses, a split surrogate pair or an exposed
combining mark with a missing base, only the host may determine what to delete.
The same applies when the response exceeds the acknowledged cursor offset or
a clipped emoji sequence leaves a joiner immediately before the proposed
boundary with no visible base. A complete character after that sequence
remains eligible for direct deletion.

Backspace replaces an acknowledged selection with empty text when no composing
region is reported or the region exactly matches that selection in either
direction. Otherwise the composing region can redirect either a replacement
or a surrounding-text deletion away from the selection or cursor. With a
conflicting or malformed region the adapter sends one Delete gesture without
reading text or retrying by length. Only a current, valid selection report
can release this protection.

The adapter sets the same guard before sending a nonempty preedit or
reopening a word. Android may apply the region before reporting its position.
If cleanup fails in that interval, the guard survives loss of the cursor
anchor. A no-span report for an earlier edit cannot release it while later
edits are pending. A distinct final cursor can acknowledge the entire batch.

The cursor after clearing a preedit can equal the cursor after the preceding
commit. The editor can even deliver the commit notification while rejecting
the clear. If the offsets are ambiguous or the origin was lost, the deletion
guard counts earlier edits without a composing region. The cursor queues
retain at most 32 entries each. When a long burst evicts an earlier commit,
a fixed-size counter preserves the number of possible delayed reports even
if the initial cursor was unknown. An unambiguous acknowledgement retires
that count. Otherwise each possible earlier report leaves Backspace with
the host until a further valid report restores normal deletion. A new
selection or a reported composing region takes precedence. The count has
no role in cursor prediction or learning confirmation.

Before replacing a selection, the adapter withdraws the range. If both
the replacement and the fallback
Delete key are explicitly rejected and the edit is still current, the next
press can target the same selection. When a replacement is unconfirmed, the
host may still have selected text. Until a valid selection update arrives,
Backspace sends only a Delete key. Android's surrounding-text deletion would
skip the selection and remove adjacent text instead.

The adapter checks both the bound connection and the edit revision before
dispatch and fallback. A cursor move, another edit or session cancellation
advances the revision. A duplicate cursor report during the read leaves the
operation intact. Exceptions and accepted keys are never replayed.
For synthesized Delete and Enter gestures, the adapter rechecks the connection
after key down. Unbinding stops the gesture before key up. On the same
connection the adapter balances an accepted key down with one key up.
Both calls share the original edit revision for failure handling, so a
key-up exception preserves any newer selection or commit confirmation.

After a phrase addition, edit, removal or import commits, the lexicon repository
signals the application outside its write lock. The application invalidates
queued learning, prepared frequencies and candidate pages even if the settings
page has stopped. The page callback only updates the interface. Ordinary learning
and global deletion retain their own queue completion paths.

Dictionary replacement selections bind the original entry, displayed text and
replacement reading in a transient ID. The personalization worker resolves the
active edit and verifies the same text and reading before learning into the
encrypted lexicon. A weight-only edit preserves the selection.
Their displayed frequency uses the maximum of the public weight and
learned word frequency. Public dictionary weights and persisted formats do not
change.

## Symbol groups

The UI owns a curated offline catalog of 13 named groups, starting with a
27-symbol common page. A lifecycle-dismissed popup selects the group directly.
The previous and next buttons and horizontal swipes share continuous paging.
The editor adapter places the caret inside a pair using its tracked insertion
range and checks that the range and bound connection still match after commit.
The replacement starts at the composing region when the host reports one,
even if the selection lies elsewhere. Only an IME-owned preedit may be cleared
on cancellation. Malformed span coordinates or an unrepresentable end offset
leave the caret with the host until a usable selection update arrives.
If placement fails, only the original edit can lose its cursor prediction.
A selection or edit reported synchronously during placement remains available
for the next Backspace or reconversion. The accepted pair is never replayed.

## Direct text encryption (2026-12-28)

The toolbar and private draft both open `ime-ui/CipherPanelView`. The private
route finishes pending composition and checks the UTF-8 budget before leaving
the source draft. A successful transfer borrows a character array during
the synchronous panel transition. It bypasses the private save and submit
commands, so the vault preference cannot create a copy.

`app/textstego/KeyboardMessageWorkspace` routes keyboard events to exactly one
of `CipherWorkspace` and `StegoWorkspace`. They share the protected window,
editor eligibility checks, bounded selection reader, operation gate semantics
and single crypto worker. Each owns its drafts and callbacks. Ciphertext
selection is an explicit decrypt action. The credential field consumes literal
keys independently of conversion. `CipherCryptoTask` receives transient
buffers and configuration. Only the foreground owner can consume a successful
encryption and attempt a single commit to the original editor. Decryption has
no editor commit action.

`security/message` owns the three [ADR 0049](adr/0049-direct-text-encryption.md)
codecs. The private file picker returns one bounded factor through
`StegoHandoff`, with a separate purpose for direct input carrying the format,
credential mode and direction. Only an opaque token crosses the internal
launch Intent. The private host keeps the system picker's URI temporary.
The IME does not persist operation settings or message keys.

[ADR 0050](adr/0050-cipher-clipboard.md) adds explicit field replacement
and saving a decrypted result. `CipherWorkspace` uses the shared system and
vault paste switches. A source choice applies only to the plaintext or
ciphertext field. `StegoSystemPaste` reads a single bounded plain-text item
on the source worker. `StegoSourceActivity` requires authentication followed
by foreground confirmation for each vault read or save. It can pair one
authorized vault read with the selected key file and return both together.
`StegoHandoff` limits the result to one direct-panel opening for the original
editor within 30 seconds. Explicit save passes the original decryption result
deadline to the source host. The vault uses its existing encrypted format.

## Offline text steganography (2026-11-18)

`security/message` owns the portable authenticated envelope and pinned lightweight
Bouncy Castle/Tink primitives, separate from Keystore storage. `ime-core/stego`
owns exact-text transport and expiring operation phases, with no provider/Android
dependency. `ime-ui/StegoPanelView` contains focus-free presentation only.
`app/textstego/StegoWorkspace` binds isolated drafts to a live editor; the service
only supplies lifecycle, selection and commit adapters. Secret editing uses
NoPersonalization. No new user-data format, key alias or module dependency is added.

Audit follow-up (2026-11-19): LocalDraftInput optionally enforces an exact UTF-8
budget and omits committed-text rendering copies when the workspace projects its
own fields. Hidden fields use lengths without allocating complete secret strings.
Submission diagnostics distinguish a rejected budget from unfinished composition
without copying draft text. Stego opts into first-backspace cancellation of
budget-rejected direct input without deleting accepted characters, matching
pending-candidate cancellation; later backspaces delete normally. Other draft
consumers retain their existing deletion behavior. Submission remains blocked
until cancellation.
The operation gate renews its working deadline on begin, retaining strict editing
and result expiry. Private-host explicit draft interactions renew its own editing
deadline; authentication/confirmation each have independent 30-second windows.
IME finish/session teardown revoke the atomic workspace validity before other
reconciliation; source reads check it, operation lifetime, vault generation and
device readiness off-thread, then recheck full main-thread eligibility on delivery.
Vault paste publication passes the captured read generation into the handoff;
the handoff rejects mismatches and globally disabled vault access before staging.

The private source Activity consumes one-use opaque handoffs from the existing
share/PROCESS_TEXT gateway or the keyboard. It reads only an explicitly selected
temporary SAF file or an authenticated vault entry, and saves only after separate
authentication/confirmation. Crypto and source workers each keep one process-wide
slot until completion, even after UI cancellation. Weak owner references and
operation leases prevent late publication and retain no destroyed UI/connection.
The initially declined system-body import is superseded by the explicit 2026-11-19 two-field paste exception below.
Release keeps the two approved exact transports. See [ADR 0039](adr/0039-text-steganography.md).

The Debug verse workbench has three variant-scoped components. `ime-core`
implements the frozen GB18030 packet and canonical five-character surface in
plain Kotlin. `security` exposes a Debug adapter for the public fixture envelope
through the shared message primitives. `app` loads pinned public assets on a
bounded worker and presents the result in a private Settings page. The Debug
workspace reuses the five-character surface with its own body codec and
authenticated binding. Explicit selection, one-use vault return and preview
publication reuse the current workspace lifetime and editor checks.
The verse editor places validation beside its preview action. Published verse
uses the protected panel viewport with the typing keyboard hidden.
The maintained Debug profiles use wrapped per-layer keys with five-character verse,
seven-character verse or window observations. Senders and receivers share the Natural
wording style picker. Starting decryption on unmarked text opens that picker directly.
Preview measures the original body and entire rendered text in UTF-8 bytes.
The profiles use pinned public resources
and recover the envelope length from a canonical integer frame. The workspace
checks credential and cost requirements on the worker before deriving any keys.
The Debug word-context writer uses a pinned public model to select direct
Huffman or one of two message-local rANS predictors by wrapped size. The
current profile binding includes both the carrier surface and model hashes.
The authenticated body selects one of these three decoders. The standalone
fixture workbench loads its GB18030 resources independently.
The window profile ranks sentences over a frozen grammar. The host joins the
locked Wanxiang lexicon with a tagged window scene corpus and uses public
n-gram and Mini scores for ordering eligible variants. The Debug build
stages verified assets, then synchronizes only the current surface, model
and public fixture files into the Debug asset source directory. Additional reviewed pairs use nonaccepting
intermediate states for relative depth and local physical effects.
The isolated crypto worker computes exact
suffix counts up to the current carrier length and reuses them for the
sender's immediate readback. The grammar can be shared across operations.
Counts are discarded after readback and before receiver key derivation.
The wrapped verse surfaces check the same revocable worker lease during
ranking, parsing and canonical readback. Taking a queued result rechecks
the deadline and clears expired output buffers.
The private source host also handles standalone random key-file generation and
one-use import returns through Android's document picker. The earlier single-layer
format belongs to the public fixture workbench.
[Debug profiles and release criteria](adr/0041-natural-wording-trial.md) ·
[Scope and verification](themed-verse/android-test-build.md)

The approved usability completion keeps one bounded `StegoOutputs` bundle during
the existing 30-second preview/result window. The worker creates it only after
encryption self-check or complete decryption; the workspace owns and clears it.
Four direct save commands copy only the selected plaintext/cover/ciphertext/carrier
to the existing authenticated private host, consuming the old workspace first.
Current noncredential draft fields may use the same save route. `StegoCarrierCodec`
reuses the canonical visible block for detached ciphertext and requires an explicit
exact cover for its worker decode; bootstrap inspection cannot bypass cover binding.
No encrypted envelope, vault format, key alias or dependency changes.
The external editor's prepared-engine adoption is deferred while this isolated
workspace is open. Its separate draft engines remain available; the unrelated
external warmup cannot advance the interaction revision and revoke a prepared
carrier insertion. Normal warmup retry resumes on subsequent editor input.

## Audit hardening (2026-11-18)

The follow-up audit keeps engine recovery scoped to exceptions raised by engine
operations. Cancellation, interruption and fatal errors propagate without
committing preedit or replaying a key; ordinary rendering/storage failures do not
retire the engine. An ordinary engine-operation failure retains the controlled
literal fallback: preserve the last preedit without learning, retire the failed
engine and process the explicit key. Sensitive sessions take the independent
editor path before engine dispatch. Language changes share the explicit switch's accepted-commit
guard. When dictionary filters are unverified or hide every candidate, Space
preserves fixed characters and the unfinished input before a literal space.
Browsing and personalization retain
distinct native candidate routes even when their displayed text is identical.

The existing AI transport now uses the already bundled OkHttp implementation
with connect/read/write/call deadlines, platform TLS, no proxy, cookies, cache,
redirect or retry. A network interceptor rejects response-driven follow-ups too.
Only the existing adapter may send model data; request buffers remain owned by
the worker and are cleared after the bounded call returns. Cancellation-executor
rejection performs direct cancellation instead of abandoning the connection.

An asynchronous personalization clear rejected by its bounded worker throws a
content-free rejection and keeps old reads blocked until explicit retry. It does
not perform storage work on the caller; the existing settings-worker durable
clear retains its synchronous final attempt. Uncertain ContentObserver
registration is owned before the platform call and released on failure/close.

Language-pack text dictionaries are decoded and hashed from the same bounded
stream, with a 4096-character line buffer and validation after the entry budget.
JSON dictionaries now fold strict parser events into bounded rows instead of
building a whole document String and org.json tree. Manifests reuse the same
syntax reader before their small document parse. Depth is capped at 16, retained
scalar text at 4096 characters, keys per object at 50,000 and simultaneously retained keys
at 100,000. All files share a budget of 50,000 distinct pairs of normalized
code and candidate text, in manifest order. The JSON reader checks each row
against the entries from earlier files before limiting nested lists. It
merges new rows in encounter order after parsing the document. Parsing and
hashing continue past the limit. Invalid trailing data or a checksum failure
rejects the entire dictionary.
Dictionary values beyond the retained-text limit are skipped with full syntax
validation; object keys and manifest tokens still fail at the limit.
Registry refresh callers remain the existing initialization/settings workers.

Build privacy scans also classify owned CMake, Python, PowerShell, shell and
version-catalog files. CMake cannot add network fetch/link/shell operations;
host fetches remain restricted to the existing reviewed build/release scripts.
The approved OkHttp catalog declaration is exact. Vendored dependencies retain
their pinned source/hash and selected-target boundary; scanning unused upstream
network examples as application transports would not describe the built app.
These source checks remain static heuristics.

Application AI configuration snapshots contain provider metadata and key-presence
flags only. The encrypted repository has no plaintext configuration cache. Each
explicit request resolves its selected credential on the transport worker and
checks the exact submitted snapshot before and after loading. Settings retain
editable credentials only while their protected foreground window is active;
stopping it dismisses drafts and drops the loaded configuration. The encrypted
format and key aliases are unchanged. JVM strings cannot be reliably erased.

Reloading equal redacted configuration preserves the submitted snapshot identity;
explicit saves and revocation still replace it. After a failed save, only the
protected settings editor may reload durable providers with both activation
switches forced off. That recovery does not publish usable transport state, and
stale revisions are rejected. Further edits wait for a successful reload so an
empty error placeholder cannot overwrite saved providers.

Every native Rime JNI export translates C++ failures to fixed Java exceptions,
preserves pending Java exceptions and stops JNI allocation sequences immediately
on failure. String, context, commit, candidate iterator and unselected-session
leases release resources during unwinding. The APK verifier requires Rime,
C++ shared runtime and both ONNX libraries in every requested ABI.

## Steganography single-page workflow (2026-11-19)

`ime-ui/StegoFieldView` owns labelled full-width draft presentation and local
text expansion only. It retains no draft model, creates no input connection and
clears display/expansion state with the workspace. `StegoPanelView` separately
folds cipher controls and secondary actions; collapsed cipher summaries contain
only public algorithm descriptors. Field switching scrolls the active surface
into view; generation/result transitions return the scroll area to its start.

The focus-free panel now presents all applicable draft fields together in one
bounded scrollable page. Six inline algorithm checkboxes emit typed selection
intents; the workspace appends newly checked ciphers in selection order, supports
width changes and moves a checked stage earlier without a cascade dialog.
The primary Encrypt and insert intent captures the actual editor binding before
background encryption. After self-check, the workspace consumes the prepared phase
before one bound commit and clears all local outputs. Generate only retains the
existing preview/save window. Decryption still requires a separate warning before
plaintext insertion, and authenticated private-save coordination is unchanged.

## Explicit stego paste and master material lengths (2026-11-19)

The shared steganography and direct encryption settings persist only public cipher/width
descriptors, random master length and independent vault/system paste switches in
the existing settings repository. `StegoPreferences` validates the complete
ordered cascade and length before saving and restores safe defaults for malformed
configuration. Both paste switches default on. `StegoSettingsView` emits complete
configuration updates; a new workspace copies defaults without persisting its
temporary edits. Decrypt parameters remain carrier-owned.

The approved paste targets now include SECRET as well as COVER/CARRIER.
`StegoPastePolicy` shares exact UTF-8 budgets across system acquisition, vault
publication, handoff and isolated field replacement. The source host's existing
authentication/foreground-confirmation workflow returns only a one-use result to
the requested field of a new editor-bound workspace; secret display stays masked.
System acquisition rechecks the user's setting before and after reads.

Long press on COVER/SECRET/CARRIER emits a source intention, without an Android editor
or native selection menu. `StegoSystemPaste` handles field paste through one explicit
menu click, one plain-text item, no URI/Intent coercion, no listener/write/cache.
Reads run on the bounded source worker. Workspace lease/current editor, lock,
settings, deletion generation and completion checks reject revoked delivery.
The Debug receive workspace can stage bounded unmarked text before the user
chooses the wording profile. Profile selection submits a structural inspection
to the crypto worker. The inspection returns only public credential and cost
hints for the current workspace. A separate Start decryption click verifies
the selected profile and authenticates the envelope.
The IME's protected dialogs leave input focus with the editor. A choice or
confirmation is bound to the interaction that opened the dialog. The shared
keyboard route dismisses the dialog and consumes the editing press, including
repeats. Closing the dialog or changing the editor revokes the action.
COVER is limited to 512 UTF-16 units / 1536 UTF-8 bytes, SECRET to 2048 units /
2048 bytes, and CARRIER to 8192 units / 16384 bytes; malformed Unicode/NUL fails.
Vault navigation clears drafts and retains only the public target/editor
identity (and a validated detached ciphertext if its exact cover is requested).
Fresh system authentication and a separate foreground read confirmation remain.
A one-use at-most-30-second return buffer populates only a newly opened isolated
workspace after the user returns to the matching eligible editor and taps Stego.
It never commits to InputConnection; close/settings/lock/generation/expiry wipes it.

MessageRandomKey creates 256..4096-bit master material, multiples of 8, on the
crypto worker. Canonical unpadded Base64url accepts 32..512 decoded bytes. The
existing HKDF extraction and stage keys are unchanged, as are message envelopes,
vault data and old 32-byte credential behavior. Longer master material does not
raise cipher widths or the 256-bit derivation ceiling. UI presets and focus-free
numeric entry share the existing protected page. No new permissions/dependencies.

## Personal stego credentials (2026-11-20)

The [local credential decision](adr/0040-local-biometric-message.md) assigns
Keystore operation creation to security, foreground biometric prompts to the
workspace, and the passphrase and device factor combination to MessageKeys.
The cover editor can append a reviewed Wanxiang couplet entirely in memory.

## Distributed exact-text exchange (2026-11-22)

The exact-text codec distributes bounded frames using the portable layout in
[ADR 0042](adr/0042-distributed-exact-carriers.md). Detached ciphertext uses
its separately entered authenticated cover.


## Mapped encrypted messages

The workspace selects one of six local 16-token theme alphabets or a four-token custom dictionary for outgoing mapped messages. ZIM2 maps one envelope byte to two four-bit tokens. ZIM1 remains readable with its original four two-bit tokens per byte, including the original built-in alphabets and custom dictionaries. Both markers carry an ordered-token SHA-256 identifier and UTF-16 cover length. New messages set cover length to zero and authenticate a public context derived from the dictionary identifier. Earlier messages may include an authenticated public cover after the header. Receivers match their local dictionaries by identifier and format version. The existing message envelope authenticates the cover and ciphertext. Custom names and tokens are public settings. The typed drafts and credentials stay in the foreground workspace.

### AI entry and enablement (2026-12-10)

The existing AI launcher component starts disabled. AppGraph synchronizes its visibility on the serial AI persistence worker after configuration reads and control operations. No extra APK or exported component is created. Basic AI capability information is shown until the separately disclosed device agent is enabled. Each agent enable action requires fresh unchecked acknowledgement in a scrollable dialog, with configuration, generation and lifecycle checks at confirmation.

## Initials with experimental correction

Only full pinyin with both abbreviations and experimental correction enabled
sets `protect_initials` in generated schema 6.1 or 6.2. Schema 6.2 is used
when nasal-final fuzzy rules are enabled. The native rules and fallback
matcher compare complete finals so each pair remains independent. If the leading spelling is
not exact, a whole segment of two to four consonants can query the current
public dictionary through abbreviation edges. Each edge must decode to the
original initial. A lookup declines beyond 128 mappings per position and
examines at most 16 whole entries. Projected phrases use the existing spelling,
span and selection path. Nine-key, double pinyin and default full pinyin keep
their original behavior.
