# Threat model

## Code review follow-up (2027-01-01)

- Holding Enter through a composition change must not submit a host action.
  A rejected clear can be retried only against the same editor and selection.
  An ambiguous result cannot trigger another automatic edit. A failed AI
  transfer discards its temporary copy.
- Keyboard selection review lasts up to 120 seconds. Starting authentication
  creates a separate 30-second window. Confirmation expires at the earlier
  of 30 seconds and the grant deadline. Expiry and cancellation invalidate
  pending work. A repeated subtype notification can surface a completed
  private save only in its original eligible session and vault generation.
  A full paste queue reports failure only while its binding remains current.
- Interrupted imports retain a review flag across recreation, without
  retaining the selected file or replaying the import. A GitHub dictionary
  download must match the installed revision and file. A matching receipt
  can support direct retrieval on a metadata read failure. Relays require
  a verifiable archive identity. The normalized word-list hash is insufficient.
- Oversized edits cannot silently replace drafts, configuration or skill
  text with a prefix. Explicit non-assistant roles are rejected in streamed
  and complete chat responses. Tool round 20 cannot authorize a new action.
  Previously completed operations remain visible after a failed summary.
- A keyboard device answer stays in the active panel until dismissal or
  invalidation. It cannot become an insertable chat answer or appear in a
  transient system message. Device drafts have no editor selection actions.
  CSV decoding and size errors end the read without retrying the URI.

## Code review follow-up (2026-12-31)

- A declined final preedit deletion is retryable only while the original
  connection owns the previous span. Uncertain writes, including secure
  paste, shape lookup and emoji, are never replayed or learned. Repeating
  the active subtype may keep an eligible foreground private draft on the
  same editor. A real subtype change, privacy change or lock clears it.
- A rejected edit in an isolated field remains unresolved until the user
  acknowledges it or replaces the field. Shared receive-only workflows
  carry their mode across file selection without retaining the old text.
  A late completion cannot dismiss a replacement workspace.
- A foreground clipboard inspection does not acknowledge a background
  change. An eligible listener can handle it once if the inspection loses
  focus before dispatch. An uncertain clearing attempt still blocks replay.
  Consent deadlines start at authentication, including callback delay.
- External labels, dictionary edits and AI references reject an oversized
  edit as a whole. Explicit dictionary columns require a supported list with
  distinct entries. Invalid references cannot replace a pending batch.
  Context capacity is checked again on receipt. A recreated expression
  importer remembers only an interruption flag. An unrelated edit preserves
  a foreground draft, while clearing the library invalidates it.
- Local speech reader failure stops capture and retires the PCM buffer.
  Removing a model disables it before cleanup. Active readers retain their
  leases, and failed file removal remains retryable. A fallback Rime reader
  must own a matching grammar lease before opening a dependent dictionary.
- Chat, tool and device decoders validate any explicit choice index as
  integer zero. Schema string limits count code points within independent
  local size bounds. Empty or incomplete answers cannot be inserted.
- Screenshot conversion failure releases the buffer and completes the wait
  without returning the original frame. A redacted scroll target is checked
  using a service-local label digest tied to that snapshot. No label or
  digest is forwarded for the masked target.
- Device deletion checks the approved single document, its ID, MIME type,
  delete support, temporary write access and live authorization before one
  DocumentsContract call. Uncertain outcomes are never retried. Metadata
  cancellation revokes late results even when the provider stays blocked.
  The final model round cannot authorize or execute another action.

## Worktree review (2026-12-29)

- Restore checks a process-local token for the displayed dictionary under
  the same lock that publishes edits. A conflicting edit survives even
  when replacing the bundled table has already succeeded. Global deletion
  keeps its separate revocation generation.
- An editor exception can follow a successful write. Private drafts and
  dictation report uncertainty separately from refusal, with no automatic
  replay. An accepted vault save has its own outcome. A keyboard copy
  receipt retains no text, grant or editor identity. Deletion and service
  destruction retire the receipt. Changed settings revoke first-time
  enablement. A detached guard listener cannot advance the change counter.
- The text dictionary reader accepts one initial UTF-8 BOM, keeps strict
  decoding and observes interruption during comments. Resource updates
  retain the disabled state of recognized installations. Download cleanup
  targets known staging names on first use and leaves active downloads
  alone. Local model cancellation includes metadata and shard checks.
- Leaving a key-file operation revokes delivery immediately. Cancellation
  runs off the main thread. A provider that ignores cancellation can still
  occupy an I/O worker. A dispatched write may be partial. Only a one-time
  in-process flag survives to prompt a check in steganography settings.
  It contains no path or key. A timed-out workflow picker cannot attach
  its document to a new approval.
- Overlong AI drafts are rejected as a whole. Assistant answer parsing
  distinguishes inline backticks from fenced code. An explicit chat choice
  index must be integer zero. A conflicting terminal reasoning summary
  fails the response. An uncertain library write is checked without replay.
  Missing Skill requirements never select tools automatically.
- An active conversation save blocks device-task entry. Page capture and
  its expiry cannot replace the device draft. Reconnecting an accessibility
  service refreshes readiness without granting any scope or starting work.
  No permission, network route or exported component was added.

## Review follow-up (2026-12-29)

- An explicit pack disable or removal revokes its in-memory engine before
  another scan. Restoring a dictionary checks the original edit revision,
  distinguishing its own publications from an external clear. Imported
  weights are checked as bounded decimals before truncation.
- Backup exports and imports have separate bounded workers. A 120-second
  timeout revokes delivery and requests cancellation off the UI thread.
  A provider can ignore interruption and close, occupying up to two I/O
  workers per direction. After write dispatch the destination may be partial.
  The app requests verification and never retries the write automatically.
- Clipboard guard registration is independent of foreground metadata checks.
  A new focus can request one replacement check after validating eligibility.
  An uncertain cleanup is not replayed for the same timestamp in that session.
  The vault still exposes only the non-content index before authentication.
  Ties use the entry ID in both views. Overlong edits are rejected in full,
  and capacity failure grants no new authorization.
- The attachment list follows the sendable selection. Removing the last page
  reference permits a later page-free request to retire the stale binding.
  Revocation still fences page-dependent saves and insertion. A history
  preview never grants insertion. Local generation must reach an end marker
  within its budget before any answer can be inserted or saved.
- Leaving AI settings dismisses pending deletion. A failed configuration
  read or launcher update permits retry without editing a default profile.
  Skill reads revoke delivery immediately and cancel off the main thread.
  A stale file-name lookup cannot attach to or stop a newer tool task.
  Interrupted tool writes retain only a generic warning after revocation.
- Observation requires an explicit selection. Screenshot consent also
  requires API 30 or newer and an image-capable model. Hidden scope fields
  cannot change an allowlist. Consumed approvals survive executor rejection
  until their owning task ends. No permissions or network routes were added.

Personalization writes carry the originating session or management authorization through encryption to the pre-publication check. A deletion invalidates a pending form or export even when the picker returns later. Export approval lives in the current process. An uncertain document write prompts the user to inspect the destination. Password and unknown-field deletion dispatches a host Delete gesture without reading surrounding text. Ordinary AI configuration callbacks carry redacted profiles.

The bundled reading-map decoder bounds map entries, reading and row lengths, restored bytes and XZ memory. A row may span several reads, but must end with a newline within 8,192 bytes. An incomplete or oversized row aborts deployment. Before activation the archive must match its manifest and the restored table must match the reviewed source hash.

The APK checker also validates the deployed dictionary identity, the base dictionary definition, the archive manifest and its declared lengths and digests. It applies the runtime's single-stream XZ rule before checking the restored bytes against the reviewed source lock.

Lexicon and personal expression imports retain the deletion generation from
the moment the user opens the picker. A result can arrive before the page
resumes or while a list refresh is pending. Opening the source, reading
each chunk, decrypting and publishing the update all require the original
generation. Deletion or process recreation requires a fresh selection.
An in-progress provider read or decryption can finish after cancellation.
The reader closes the source and checks the request before copying out the
backup. An incomplete deletion blocks decryption. Both repositories check
the request again before parsing and wipe the decrypted byte array before
merging. Decoded strings remain subject to garbage collection. If an export
is revoked during encryption, the repository wipes the unclaimed ciphertext.
These checks cannot undo a write already dispatched to a document provider.

The queue blocks new learning after a failed deletion and cancels queued deletion futures on shutdown so callers can report an interrupted deletion.

Privacy changes and deletion can revoke learning while the repository is encrypting an update. If the final write guard cancels an obsolete learning or usage update, the queue ends that task without retrying or publishing a frequency snapshot. An uncaught cancellation at this point could otherwise terminate the IME process. Cancellation of a current write still propagates. Durable deletion keeps its separate completion and failure reporting.

Language pack enablement reads strictly bounded UTF-8 JSON. A damaged state file, including a directory in its place, permits only previously verified flags. The parser keeps exact decimal values for manifest integer checks on supported Android versions. Pack names reject supplementary Unicode formatting controls. Document approval views escape those controls in provider-supplied names and search terms.

Explicit removal can repair a corrupt regular enablement file atomically. It
preserves verified in-process flags and records disabled flags for other installed
packs before removal, so recovery cannot enable an unverified pack. A directory
at the state-file path remains an error and is never replaced by this recovery.
Staging cleanup failures abort the current operation visibly and are retried by
later recovery without activating unverified data or hiding the original failure.

A replacement dictionary can reuse a pack ID and version. The registry assigns a new in-memory revision when the verified manifest or file hashes change, or when a disabled pack returns. The editor checks that revision before accepting a prepared engine and closes stale results. An existing composition can finish with the previous engine.

Cancelling preparation can race the worker's final offer. The delivery queue
rejects retired tickets even if the worker already passed its ownership check.
It detaches queued results before removing callbacks or closing engines. A
late callback cannot take the next result, and a duplicate offer cannot close
an engine while the owner thread is handing it to the controller.

E6 (ADR 0035) addresses accidental main-screen mirroring, foreign-app fallback
and stale display resources. Private OWN_CONTENT_ONLY flags, a fixed public
Presentation, no launch/input port and bounded lifecycle cleanup isolate the
preview. Display creation does not establish third-party observation/control.

E5 (ADR 0034) covers stale notification intents, background task ownership,
service timeouts and system assistant invocation. Task nonces, immutable actions,
independent opt-in, generic notification text, a 120-second bound and revocation
on lock/configuration/service loss protect transient state. Background approvals
are forbidden. Assistant services discard all caller context and cannot capture
the screen or microphone through invocation.

E4 remote tools (ADR 0033) add malicious MCP servers, DNS rebinding, credential
forwarding and search-result injection to the task boundary. The exact
AiRemoteHttpsTransport adapter binds public-only DNS to actual sockets, rejects
redirects/proxies/retries, separates endpoint tokens, bounds JSON/SSE, and never
interprets server content as authority. Catalog changes revoke reviewed calls.
Connection storage has its own key and is included in AI deletion. No input,
clipboard, device grant, local root or arbitrary page-fetch capability is exposed.

## Foreground vault import and assembly

A visible vault manager can outlive a clear in another window. The manager
revokes authenticated rows, private dialogs and pending additions when the
vault is disabled or its deletion generation advances. Reads and dependent
actions retain the original generation. The main-thread callback checks it
before rendering even when the deletion notification is still queued.
An initial grant may already be queued while the user disables and then
reenables the vault. Each change to that setting invalidates the pending
request and its callback generation before any metadata has to exist.
Reenabling never restores the previous grant. The authenticated first-enable
flow consumes its callback before enabling the vault. Unrelated preferences
do not grant access or interfere with this check. After removal the user
must authenticate again to see remaining labels.

A system picker, permission dialog or settings screen may be unavailable or
denied by device policy. A failed launch reports the error and retires any
pending request. Failure never grants file access, starts dictation or
enables a background notification task. Retrying follows the original
disclosure, eligibility and confirmation checks.

The foreground import page acquires one item per focused click. Frozen text bypasses external share, AI and stego routing. Auth detours clear visible views, hold only bounded in-process data and expire by elapsed time. Each vault operation validates the deletion generation under its lock. An observed clipboard change revokes cleanup. Equal timestamps cannot identify ownership and replacement can race the last check. Uncertain saves and cleanup attempts are never replayed. See [ADR 0046](adr/0046-foreground-vault-import.md).

Clipboard import and keyboard selection check draft and grant expiry against
the same elapsed clock, including device sleep. Losing focus during a private
save revokes its foreground lease and clears the preview. A status-only message
can direct the user to unlock the vault and check the outcome if the write
may already have passed its last commit check.

Automatic clipboard capture and replacement were withdrawn under [ADR 0047](adr/0047-opt-in-clipboard-capture.md). The implementation could observe and replace only the current clipboard item. It could not establish that a manufacturer history, pinned entry or cloud copy had been deleted, and a new copy racing the final check could be overwritten. Current production code has no capture listener, automatic vault write, bait item or capture notification. Explicit foreground import under [ADR 0046](adr/0046-foreground-vault-import.md) reads one bounded current plain-text item after a user click, then requires authentication, preview and a separate save confirmation. It cannot recover items already replaced or erase OEM history. Existing authenticated vault reads and keyboard paste remain unchanged.

The enable guide displays static local text. Continuing starts the original authentication flow. Opening the guide confers no read or write authorization and does not renew a pending draft. The keyboard retains its editor and interaction checks. The exported share page reveals the authenticated preview only with window focus and revokes a visible preview on focus loss.

## Protected assets

- 用户输入习惯、词组、词频和 emoji 最近使用记录。
- 安全剪贴板中的私密片段。
- 当前敏感输入会话中的文本。
- 本地导入的语言包和用户主动导出的数据。

## Optional speech models and GitHub relays

[ADR 0051](adr/0051-offline-dictation-downloads.md) extends the public
file boundary. A relay learns a network address, timing and public file
path. It could return a wrong file, a stale range, an HTML response or
an untrusted redirect. Each download and resume starts with direct access
selected. Only gh-proxy.com can be chosen as a relay. Shorter requests
on slow links still require exact range and length checks. The relay
cannot redirect, supply catalogs, receive signed links or
silently replace a failed route. The app verifies downloaded content against
an independent direct catalog or APK pins before use. Dynamic text tables
use Git's blob ID for the exact revision or the original release digest.
The Git identity is a consistency check and does not authenticate a publisher.
The existing bounded parser remains mandatory. Loss of the source catalog
can still block a download. There is no guarantee of improved throughput.

SenseVoice and both ncnn models use project releases with fixed paths, lengths
and SHA-256 digests. Zipformer filenames include the model ID on GitHub.
For these releases the upstream repository and revision provide provenance only.
[ADR 0052](adr/0052-offline-speech-readers.md) adds two directly fetched
tinyasr files. Only their exact names, revision, compressed lengths and
SHA-256 digests are accepted. Redirects and relays are forbidden. Native
expansion requires an exact 49,852,403 or 2,204,103 bytes respectively.
The VoxNexus SDK and its local test profile are excluded from ordinary
builds. The model converter never runs on the device.
The two SenseVoice readers share storage. Removal cancels by physical
model ID, while the editor binding checks the actual reader selection.
A known corrupt or unavailable selection blocks
a hold. Changing selection cancels the previous worker, and the final
delivery checks the selected ID. The CPU reader sees only verified file
descriptors and bounded audio. PCM copies and returned UTF-8 bytes are
wiped after use. Temporary native intermediate buffers belong to the
reader until destruction. A native call in progress can delay cleanup.
The native parser is part of the APK trust boundary.

## Local dictation capture

Only a sustained touch on the enabled space key can request capture. A tap,
a synthetic click and the permission result cannot start the recorder. Leaving
the key or adding a second pointer revokes the hold. The keyboard root checks
for a second pointer even when Android routes it to the header and sends the
key rows only one pointer. Space checks each batched move for excursions
outside its bounds, including when the finger has already returned. A batch
with more than 32 historical samples cancels the hold to bound input work.
The caller
must supply a current, separately enabled keyboard session and revoke it on focus,
editor, settings, lock or model changes. A permission result grants no gesture.
The editor policy rejects credentials, unknown fields, incognito mode and an
explicit editor opt-out from personalized learning. Email, URI and global learning
preferences grant no editor read access and do not prevent explicit dictation.

Before opening the microphone the worker pins the selected version,
checks the directory, regular files and their attributes, and requests
a fresh editor and permission check. Only an unchanged version previously
verified at installation or on the storage worker can start capture
without repeating the full read first. The loader then hashes every file
again, checking the lease against the current version before invoking
native code. Attributes alone cannot authorize inference. If an in-place
change evades the metadata check, recording may already have started when
the digest check fails. The reader must reject the model and discard
the audio without delivering a result. A failed preflight, an overdue
check or release during preparation prevents recording.
Platform startup can block. When it returns, the worker
rejects an expired preparation or a stopped hold and asks the IME to check
the binding and permission again before reading samples or loading the model.
Only a valid start gets a fresh 30-second recording interval. The Android
buffer can retain the first second during this check. Nonblocking reads
still consume up to 20 ms at a time. No microphone is opened for model
preparation alone. A single
background loader may prepare the verified graph and token table under
that same lease. It receives no audio or editor reference. Cancellation
invalidates delivery immediately.
The reservation and lease remain held through native cleanup, including when
a cancelled load is still returning from session creation.

Lifecycle and gesture callbacks may arrive late. At capture start and on
each recording timer update, the IME rechecks the original binding, keyboard
visibility, device state, settings, model availability and microphone permission.
The timer runs on the main thread at one-second intervals and can be delayed.
A failed check cancels the hold and signals the worker to close the recorder
and wipe its samples. Restoring eligibility cannot revive that hold.

Release checks the editor and microphone authorization again. A release
can precede the end of model loading, so the worker requests another IME
check before decoding. Only the same released hold can proceed. While
the worker waits for the model and this check, cancellation can still
clear the captured PCM. The final commit has its own session check.
The hold is bound to the keyboard view that received the press. After
release, loss of window focus, system cancellation of pending input,
detachment, replacement or disabling dictation cancels the pending result.
Returning to the same editor or showing another keyboard cannot revive it.
Queued cancel taps expire with their request.

An unresolved editor commit blocks the microphone gesture and transcript
delivery. The recognizer receives no typed prefix or editor text. Only the
current input session joins its own unfinished input to the nonblank transcript
of at most 4,096 UTF-16 units. The combined edit bypasses personalization,
ranking and automatic announcements. A rejected edit retains only the original
composition. An uncertain result never creates a retry containing speech.
Starting the edit also revokes earlier learning callbacks. A candidate
refresh during dispatch cannot keep the typed prefix active after an
accepted or uncertain write, which would duplicate it on the next key.

An independent worker checks Android memory pressure during capture,
loading and recognition. It receives no audio or editor data. A positive
check on the same active hold cancels recording or inference and prevents
commit. Closing that watch invalidates delayed checks. A non-interruptible
session creation may finish after cancellation, with the lease still held.

The permitted data flow is single-channel 16 kHz PCM to the local recognizer.
The score tensor contains speech-derived data. Its native storage is limited
to 504 rows of 25,055 floats and cannot outlive the synchronous decoder call.
The borrowed view must never escape. The caller closes the result and tensor
before native cleanup wipes the storage, including after a Java exception.
The countdown is display-only. It cannot extend the capture, authorize a new
hold or deliver an expired transcript. The recorder stops at release, interruption
or 30 seconds. A failed capture check ends the attempt even if eligibility
returns while the recorder is closing. App-owned PCM is cleared on failure
or cancellation. Only a normal release that remains valid after audio
processing transfers a single closeable buffer to the caller. Digital silence is
rejected before decoding. Shortening silent edges never extends recording or
allocates another PCM buffer. Compaction clears the old tail immediately,
and closing the buffer still wipes the entire array. The consuming IME must
revalidate the original editor binding and interaction before committing
one transcript without learning.
The capture component has no network, workspace, provider attachment or storage
port.

## Optional local model data and generation

The storage worker can still be verifying files when the user requests
deletion. A pending removal immediately disables new chat and dictation
requests for that model, cancels its worker and prevents a late inference
lease. The storage snapshot stays protected until removal finishes. If
the queue rejects deletion, the prior availability checks apply again.
Existing readers retain their files until they close.

A carrier reservation can outlive cancellation while the reader releases
its files. It holds the shared worker until cleanup and clears cancelled
output before the terminal callback. Memory pressure applies only to its
current reader. Chat cancellation is scoped by task kind, while removal
revokes all tasks using the model. Any later publication must still validate
the workspace token. Only the isolated public harness exercises the carrier
reservation. No user input or editor route has been approved.

The standalone public reader or sender may be waiting on a native pipe
when its worker is cancelled. Its task hook terminates only its own child
process. The worker checks between model hash blocks and around pipe reads,
waits for native exit during cleanup and discards late results. The lifecycle
fixture is a separate build. It simulates pressure and expiry during real
inference and verifies that cancellation cannot publish into a closed gate.
It supplies no evidence about a future in-process JNI cancellation path.

Stopping a transfer can make a blocked socket report a timeout or connection
failure. The store checks for explicit cancellation before retaining any
partial file, even when the socket reports a retryable error. A deadline
alone still allows the user to confirm a retry on the same page.

An incorrect, oversized or interrupted HTTP response cannot publish weights.
The independent download transport only requests reviewed public paths and
validates range responses and every permitted HTTPS hop. Private files, drafts
and credentials stay outside this transport. The model store verifies source
content hashes and split metadata before publishing, then verifies leased
files before passing them to a native parser. Invalid replacement leaves the
previous verified release available. Download and inference can be cancelled.

A timeout or connection failure can retain incomplete public weights only for
the current settings page. A new confirmation is required for each retry.
The worker rehashes retained bytes and checks each response against the
requested offset, exact length and pinned source before atomic installation.
Cancellation, deletion, discarding progress or stopping the page revokes the
in-memory owner and schedules removal. After process death, store recovery
deletes abandoned staging data without attempting to resume it.

Each entry point remembers its own local catalog ID without retaining a draft.
A missing or disabled local model cannot redirect the next request to a network
provider. Deletion drops matching IDs and AI data clearing resets both choices.
An unexpected cursor move revokes pending generation and insertion, clears
the draft and result and may leave the empty local panel visible only within
the same eligible editor. A new binding still invalidates the workspace.

Local generation sees bounded drafts and user-selected history from its own
route. The app rechecks authorization after worker completion. A model can
become unavailable before the keyboard processes its posted refresh. The
workbench rechecks the selected model, configuration, context and session
when insertion starts and again after resetting composition, which can
trigger synchronous editor callbacks. The IME checks the original binding
before writing and before acting on the outcome. An editor may reopen the
panel during the write. The old callback cannot dismiss the new draft or
display a retry warning there. A rejected edit can restore the preview for
a manual retry only while the same request remains eligible. The app uses the existing remote
provider for requests only after switching to the remote route and authorizing
it. Models carry no tool calls or executable libraries. Native parsers still
share the application process and require updates if upstream fixes parsing or
CPU-runtime issues. [ADR 0048](adr/0048-optional-local-models.md)

## Enforced controls

### Worktree review (2026-12-28)

| Attack or failure | Control and remaining limits |
| --- | --- |
| An outgoing SMS is included in an approved incoming-message read | Query the inbox for the specified address only, ordered by descending date and row ID. An empty inbox yields no message. Existing one-use approval, cancellation and delivery checks still apply. |
| A draft reaches the old chat or a new chat while history is loading | Both hosts and the controller block sending during a pending transition or unresolved selection. A failed load requires a fresh choice. Ordinary context edits preserve the completed save. Privacy revocation still invalidates it. Rename cancellation is scoped to the affected row. |
| A pre-clear index is stamped with the post-clear generation | Publish the new generation and read barrier atomically in the clipboard, expression and lexicon stores. Retire requests again on completion and reject stale caches, including frequency lookups and keyboard clipboard rows. Failed deletion keeps the store closed until a successful clear. |
| A late import overwrites data or occupies the page worker | Cancel the picker open or close its stream asynchronously, cap reads at 120 seconds, wipe discarded backup bytes and recheck eligibility before publishing. A provider ignoring both interruption and close may still occupy up to two reader threads. |
| A catalog update changes identity or drops installed words | Count ambiguous names before size filtering, reject unrepresentable comment-like entries before publication and strictly parse supported language tags. Check registered files before offering same-version repair. Deleted built-ins require explicit offline restoration. |
| A stale dialog enables foreground clipboard import | Dismiss on pause. Require the active resumed dialog, an enabled vault and the same guard preference revision before publishing consent. |

### Review follow-up (2026-12-26)

| Attack or failure | Control and remaining limits |
| --- | --- |
| History navigation cancels the last saved turn | Defer a single user transition until the answer is committed. A failed save cancels that transition. Clear, lock and policy revocation invalidate pending work immediately. A repeated ordinary tool stop cannot consume or cancel an already queued outcome. |
| A replacement attachment or a sensor produces unsupported data | Intersect category, model and protocol before selection and dispatch. Check sensor support and permissions, bind the selected MIME type and recheck it before opening data. Final sending still checks provider capabilities. |
| Approval could name a different action or target | Match directional scroll actions exactly. Validate names, control characters and positive event timestamps before approval. Show distinct call and SMS verbs. Require read access as well as write access for operations that locate records. |
| A delayed camera callback arrives after timeout | The platform delivers state callbacks on a longer-lived looper. The capture owner closes resources independently and hands late handles to the cleanup executor. A rejected cleanup uses direct close. Platform callback and close latency still vary by device. |
| A late scan republishes a closed pack, or duplicate catalog names replace a dictionary | Serialize registry closure with publication only. Omit ambiguous source names, validate bounded metadata before download and distinguish committed installs from receipt failures. Existing installs and private edit identifiers keep their format. |
| An incomplete page looks empty or complete | Missing children count against the original budget and mark the result incomplete. An incomplete empty result has its own prompt. No additional traversal, capture or transmission is authorized. |
| An old overlay dialog restores automatic cleanup | Check the current foreground dialog and preference revision, including changes that return to the old value. Merge only the overlay flag. The refresh worker rechecks revisions after releasing its queue slot. |
| An unlabeled vault entry is mistaken for another | The authenticated list, accessibility action and delete confirmation share the current ordinal, time and available length. The ordinal can change on refresh. Deletion still requires the original entry ID, generation and fresh authentication. Cancelling the stego vault picker or failing to display it ends that request. |
| A second chat window saves over a changed or deleted record | Check the saved snapshot inside the storage lock. Retire the matching selection on deletion. The handoff timer wipes unclaimed text and attachments. Sleep or a busy main loop can delay cleanup, so claims independently check elapsed time. |
| A stale history row authorizes deletion or rename | Bind both actions to the reviewed repository revision, retire it on every successful mutation and recheck under lock. Hiding the list cancels pending confirmation. New chat can await saving without delaying privacy revocation. |
| A history action discards an unrelated reply or queued questions | Only a matching selection or pending load triggers cleanup on deletion. Unrelated deletion checks workspace, data and configuration validity before commit. Block rename during generation and saving. Disable stale controls when a transition is pending or saving fails. |
| An old appearance control restores an obsolete image reference | Merge only the requested edit into current settings. Image publication and removal update the reference and background mode together. |
| Attachment verification is interrupted or the target is too long | Retire the previous selection on a new URI. Reject invalid targets before approval. Require reselection or explicit removal after interruption. Never truncate a URI. |
| Stopping an approved read blocks the UI | Revoke delivery immediately and cancel the provider off the UI thread. A saturated cancellation queue or an unresponsive provider can delay resource release until the reader exits. Merged notification text is bounded at a code point boundary. |
| Invalid model output or mismatched device approval | Require string types before interpreting device protocol fields. Format the complete reviewed calendar values before offering approval. Failure to build a review ends the task. Restrict attachment MIME types to enabled capabilities and recheck on return and at launch. |
| A search snippet supplies an unrelated link | Build buttons only from separately validated result URL fields. Titles and snippets remain untrusted text. Validation does not vouch for the destination's content. |
| A preflight failure looks like an uncertain write | Validate Save As names and Unicode before approval and encode strictly. Track MCP catalog review separately from target dispatch. Revoke task state before scheduling document cancellation off the main thread. A provider may still delay cleanup or complete a dispatched write. No automatic replay occurs. |

- A callback can restart input during a commit or preedit update. The controller
  discards superseded results and learning callbacks. A closed controller
  rejects late keys and releases incoming prepared engines. The adapter gives
  up the previous composing span before dispatch. A definite rejection in
  the same edit can restore it. An older cleanup cannot finish a newer span.
  A synchronous subtype notification alone does not transfer ownership of
  the composing span. The adapter checks the edit boundary and connection
  before allowing a later clear. A lost reply or a rejected first preedit
  cannot authorize replacing an ordinary selection.
  A refusal preserves earlier composing expectations only while the refused
  replacement is still pending. If the editor already reported the replacement,
  the old span cannot authorize a clear. Retaining earlier expectations does
  not restore a learning receipt or a range for reconversion.
  Clearing a span during restart or finish can itself start a new session.
  The interrupted callback must neither replace the new controller nor
  finish its composition. A reused connection alone cannot authorize an
  old controller to clear the new candidates or update predictions.

- Engine selection can advance before an editor rejects its commit. One session-local
  pending update freezes engine operations and candidate routing until explicit
  retry or cancellation when the adapter receives an explicit rejection. Android
  remote dispatch may succeed before the editor applies the commit. Learning
  therefore waits at most two seconds for a matching selection and composing-span
  transition, using the current connection and session. Commit dispatch and the
  selection transition must both complete. Missing, stale and conflicting
  transitions cannot trigger the prepared write. A cursor update without both
  previous offsets can establish a new position for later edits only. A partial,
  empty or reversed composing span is never a valid replacement origin. An old
  callback cannot use a superseded origin to confirm the next selection.
  The callback binds the original personalization deletion generation.
  The adapter reads no editor text to
  verify the transition. Overlapping commits wait for a fresh observed preedit
  before allowing new learning. Privacy tightening and session disposal revoke pending
  state. A throwing or missing Android dispatch result
  is UNKNOWN and cannot authorize replay. Backspace ends that pending state without
  deleting potentially accepted text. A retry blocks reentrant keys and recovery
  actions until the editor replies or the session changes. Repeated rejection
  cannot turn the recovery label into permission to clear or finish a composing
  span. Bounded local drafts reject partial exports
  while a composition or capacity failure remains. Regression cases cover candidate
  and Space rejection, partial engine updates, explicit retry/cancel, uncertain writes,
  stale candidate identifiers and privacy revocation. Pending text is never persisted
  or included in generic failure feedback.

- A queued expression list can outlive a clear or replacement. The manager
  discards stale rows before binding them or opening a requested editor.
  A dismissed or replaced dialog cannot confirm a deletion or an export.
  Clearing the library invalidates an open export confirmation even before
  the document picker starts.
- Expression export destinations remain ephemeral, foreground-only and bound to the
  current request and deletion generation. Picker delivery before resume waits for
  the task queue; list refresh cannot cancel the pending export. Bytes are cleared
  after writing. Cancellation, recreation or uncertain provider writes have no
  automatic retry, and visible failure feedback warns that the file may be incomplete.
  A document provider's write cannot be rolled back or guaranteed atomic. Tests use
  public fixtures for importable output, picker cancellation, recreation, deletion
  and destination failure. No storage grant or persisted URI permission is added.

- Stego composition projection uses the committed caret and displayed (including
  formatting spaces) preedit length for both rendering and touch mapping. Hidden
  fields keep masking and publish no caret/preedit metadata. Public-fixture tests
  cover middle insertion, emoji boundaries, formatted preedit, reveal/mask and busy
  touch rejection; this grants no new editor, clipboard or AI access.

- APK delivery checks preserve the full/lite contract, all core tables and the
  exact reviewed prebuilt startup manifest/archives. Bundled optional-model
  hashes and reduced native runtime hashes are verified in the final ZIP.
  Integrity and size checks remain active under optimized Python. A physical
  byte budget, native ELF debug-section detection and bounded ZIP overhead
  prevent symbol leakage or stale incremental archive space from silently
  inflating deliveries. Packaging reset rejects links and touches only the
  allowlisted generated Debug ZIP directories; native caches, delivered APKs
  and application data are outside its scope. Budget overrides remain explicit
  and cannot relabel the fixed 80,000,000-byte target as met.
  A split for a particular screen density cannot stand in for an unfiltered
  APK or an ABI-only split. The full/lite Debug script checks the native
  libraries against the requested ABI in each staged copy. Both copies must
  pass resource, package and signature checks before either replaces a delivery.

- ADR 0032 treats model tool calls as untrusted requests. Tool identity and
  effects come from the reviewed app catalog, with closed schemas, bounded JSON,
  single-use approvals, serial dispatch and task/data/configuration fences.
  Duplicate IDs, unknown names, extra arguments and unsupported schemas reject
  execution. Task deadlines and UI-delivery failure close the task. Source file
  IDs bind only selected SAF URIs; no model path or URI is accepted. Display
  names stay in the local task snapshot. Approval quotes names and search terms
  and escapes formatting controls. An unresolved read or search target can
  only be declined. Save As requires a fresh document URI and destination
  review, rejects known/reused URI targets, and verifies a zero-length file
  on the non-truncating descriptor before writing. A provider that cannot
  confirm the file size is rejected. Failures after dispatch are uncertain
  and are never retried. Expiring tasks retain only an interruption status for
  the current foreground owner. Metadata/read/write work is
  off the main thread. Picker cancellation, timeout, screen-off and recreation
  release pending state; no model request proceeds while awaiting the picker.
  Document providers can still misrepresent files or perform their own network
  access; the app does not claim transactional rollback of provider operations.

- ADR 0031 adds explicitly saved Skills as protected AI assets. A malicious
  document cannot load code, YAML extensions, archives or dependencies. Import
  validates content URI, MIME, UTF-8 and byte limits and observes cancellation,
  deadlines and data/activity generations. Review precedes save and per-chat
  selection; library changes invalidate selection approval. Unsupported tool
  requirements fail closed. Definitions use a separate encrypted file/key and
  participate in AI deletion. Compaction previews both source and output;
  forged, stale, revoked or oversized proposals cannot change context. It
  retains original messages and excludes role/memory/file/page content from
  the summarization request. Model summaries are fallible reference data.

- Enabling incognito mode requires explicit acknowledgement that source-app Copy
  and Cut still use the system clipboard. Cancellation and recreation do not
  enable the setting. This disclosure does not intercept source menus or protect
  system clipboard contents. Internal private-selection drafts deny AI extraction
  independently of button visibility; only validated external imports may opt in.

- Pinyin cursor/range editing is confined to current bounded engine input. Its
  focus-free view has no platform editing menus, clipboard access, saved view
  text, autofill or content capture. Input/selection changes cancel gestures;
  routing checks expected input and valid offsets. Offset-zero Backspace never
  falls through to external editor deletion. Sensitive sessions expose no
  composition editing. AI and expression drafts keep separate controllers.

- A held hardware key could keep deleting or typing after a search draft closed,
  a shape query was cleared or resumed, a steganography field changed or
  Android restarted the editor. A pending keyboard touch could also type
  into public text after leaving a masked field.
  The workspace cancels keyboard gestures when its editable target changes.
  A held Backspace in the AI title editor could also delete the end of the
  restored question. The keyboard cancels both hardware and touch input when
  switching between a title and a question or replacing the active conversation.
  The IME retires held hardware keys on these transitions and when the
  keyboard window loses focus, Android cancels pending input or the input
  view detaches. Matching repeats and releases cannot edit text or navigate
  back, even if the same panel later regains focus.
  A repeat without an owned press cannot start an edit. A numeric keypad
  Enter routed to the host could submit the underlying form during draft input.
  It follows the same draft routing as the main Enter key. Isolated drafts
  consume dedicated editing shortcuts even when the connection is missing,
  without reading or writing the clipboard. An unhandled legacy batch can
  deliver an entire string to the host or turn a delayed Backspace into a
  fresh press after search closes. Isolated targets consume character and
  editing batches without reading the string or replaying the count.
  Matching batches cannot revive retired keys. Up to 16 press records
  hold device ID, key code, down time and routing flags in memory. A matching
  release or replacement down removes the record. Lost releases cannot grow
  the list beyond its limit. The router keeps no text, event objects, views or
  editor connections. Credential delegation and service destruction clear it.

- Explicit public dictionary downloads are the separately approved network
  exception in [ADR 0020](adr/0020-public-dictionaries.md). Catalog HTML is parsed
  without execution. A bounded history stores only parsed public catalog rows
  in the management Activity. The separate browser action opens a fixed source page.
  All file requests use HTTPS on the source host allowlist. The QQ download
  endpoint's legacy HTTP address is upgraded only for its known CDN package path.
  Bounded responses, strict format validation, SQLite size limits and atomic
  registry publication protect against malformed downloads. No editor or private
  data is available to the transport. The source observes IP/file choices.
  Runtime imports cannot load schemas, executable code or grammar binaries.
  The pinned bundled model is hash-verified before native deployment. Cancellation
  before registry publication preserves the old item; after publication the new
  item persists even when the settings Activity disappears. Source locks protect
  generation copies from deletion races. Failed native updates retain the last
  verified generation (also recorded for subsequent process starts); if none is
  usable, the existing fallback remains available.

- Dictionary update proposals preserve sixteen named tables across the upstream
  source split: fourteen pinned data-repository inputs and two explicitly retained
  reviewed tables. Missing/duplicate ownership, empty tables, symlinks, changed
  license bytes, oversized files and digest/size mismatches fail closed. Upstream
  programs are never executed. Candidate resolution cannot overwrite the lock;
  handled preparation/publication failures retain or restore existing generated
  data. Interrupted directory/lock publication still requires all existing build
  verifiers. Fixed asset-ID URLs avoid silently following replaced LTS files.
  The update job verifies matching prebuilt artifacts, checks bot ownership and an
  exact Git lease, and has no approval/merge or resource-publication step.

- Manifest 为用户主动开启的 AI 网络工作台、ADR 0033 远程工具及显式公开词库下载声明 `INTERNET`。
  本地 Gradle `privacyCheck` 与测试包脚本扫描源码中的联网权限、连接/DNS 和系统剪贴板 API，
  并解析 Debug/Release 合并清单执行权限白名单校验；现有公开词库/资源 CI 工作流并未调用该任务。
  模型网络仅由 `OpenAiCompatibleProvider` 执行，只接受 HTTPS、禁止明文、查询参数、片段、
  用户信息和重定向，并限制请求、超时、SSE 单行及整体响应大小。远程工具仅由
  `AiRemoteHttpsTransport` 按 ADR 0033 校验实际连接 DNS、禁代理/重定向/重试；公开词库仅由
  `DictionaryDownloadTransport` 按来源白名单和固定资源校验执行，二者的获批查询参数不扩大模型端点规则。系统剪贴板
  正文读取仅新增 ADR 0039 的隐写三字段显式粘贴例外，系统粘贴入口默认开启且可关闭；专用防护适配器可在用户开启后监听、检查时间戳和清理。AndroidX 文本控件
  只可能在用户明确执行标准粘贴操作时进入系统编辑路径。
- 除启动页、输入法服务和只接收待确认文本的剪贴板导入页外，Android 组件均不导出；输入法服务只使用系统要求的绑定权限。导入页不能查询或返回私有库内容。
- `allowBackup=false` 且不启用数据提取规则。
- 密码、PIN、可见密码及应用请求的无个性化输入上下文强制禁用学习和个性化数据读取；邮箱、
  URI、隐身模式及用户关闭学习时同样不读取个人词组或 emoji 历史。运行中收紧隐私设置会立即
  取消当前组合状态。系统语言切换通知可能早于排队的设置刷新到达，切换前也要检查最新隐私设置，
  避免把刚取消的拼音或英文单词提交给编辑器。如果清除组合时编辑器重启，即使它复用同一个
  `InputConnection`，原会话的切换和清除操作也随之失效。
- `TYPE_TEXT_FLAG_NO_SUGGESTIONS` does not disable Chinese conversion in known
  non-sensitive text fields. The user-approved ADR 0038 permits only bounded
  composing-candidate personal reads and accepted explicit-choice learning in
  NO_SUGGESTIONS, AUTO_COMPLETE and FILTER editors. General history, English
  personal completions, implicit learning, model context and next-word predictions
  receive no new permission. Password/PIN, unknown, email/URI, explicit no-learning,
  incognito and disabled learning take precedence even when flags are combined.
  The capability is not an app allowlist and cannot authorize AI or draft access.
  Existing session/deletion revocation applies to reads, pending writes and stale
  selections; rejected editor commits never learn. Negative tests cover those
  combinations, implicit commits with opt-in enabled, and English isolation.
- The preparation notice contains only static resource text,
  never editor input, and owns no editor connection or pending key replay.
- Prediction permission travels with the immutable editor context and prepared
  engine identity. `NO_SUGGESTIONS` suppresses public English completions in both
  built-in and language-pack engines while preserving Chinese conversion. A
  no-personalized-learning request alone still allows public completions.
- Native readiness is verified off the IME thread using fixed public input and
  candidate selection, with learning disabled and no editor connection. The
  probe is reset before handoff and never logs input or candidates. A missing
  dictionary fails readiness even if librime can create a session; the private
  data boundary is unchanged and the memory-only fallback remains usable.
- Double-pinyin schema generation uses only the bundled public syllable list on
  the engine worker. No typed text is saved in schema files. Scheme changes use
  the existing idle-composition handoff; native verification uses fixed public
  input. Kaomoji injection reads only a bounded public keyword index plus an
  already permitted personal snapshot. Privacy tightening removes personal
  candidates, and a stale personal candidate is rechecked before selection.
  Password and unknown editors continue to bypass composition candidates.
- 常规用户数据和安全剪贴板使用不同的 Keystore 密钥。
- librime 内建用户词典关闭，候选学习只通过加密的 `PersonalizationStore`。
- 安全剪贴板默认关闭；读取由用户点击发起并要求系统身份认证。
- 私有片段粘贴采用认证与返回后确认两阶段。系统认证导航仅保留条目 ID、原编辑器公开标识、
  删除代次和未消费授权，不保留正文或旧输入连接。返回源应用后用户必须在 30 秒内确认，
  才绑定当前会话、实际 `InputConnection` 与交互序号并读取正文；读取前、完成后再次校验。
  临时凭据编辑器不参与绑定。返回绑定后的输入、会话/面板切换以及设置或默认输入法变化使
  待确认操作失效。字段 ID 和包名仅限制返回范围，不能证明编辑器身份，因而必须明确确认。
  确认后收起键盘或收到意外选区变化同样取消后台读取；仓库取得串行锁后以及解密完成后再次
  检查取消状态与删除代次，避免等待锁期间失效的请求仍读取正文。
  清理拼音和提交正文都可能触发编辑器的同步回调。粘贴请求在这两个步骤中仍可撤销，
  取消时释放排队的正文与界面回调。写入前再次核对原输入连接、会话、交互序号、面板、
  默认输入法、设备解锁状态和库的删除代次。写入期间失效时不重试、不关闭新面板，
  也不向新会话提示旧结果。已交给编辑器的文字无法撤回。
- 安全剪贴板不向 Android 系统剪贴板同步内容，也不导出内容 Provider 或管理组件。
- 未认证面板只读取独立的无标签索引；安全剪贴板正文不会为生成列表摘要而解密。
  列表重载复用同一索引。工作线程在获取库锁后检查请求是否仍有效，渲染前重新核对当前输入会话和功能状态。
  索引修复仍需在管理页通过系统认证。
- 安全剪贴板正文解密、索引读取和 emoji 历史读取均在 IME 主线程之外执行；仅无正文的展示模型
  缓存在进程内，并在会话或隐私状态变化时隐藏或清空。清除个性化数据会使已排队的 emoji
  历史写入失效。会话或隐私策略变化同样会使已排队的词组、词频和 emoji 写入失效。
  加密期间也可能发生撤销。最近使用、收藏和自定义颜文字在加密文件提交前再次核对清除代次和
  发起操作的会话或管理页是否仍有效。撤销时放弃临时文件，保留已提交的记录和原有排序。用户主动
  清除会删除用户词组和 emoji 历史的专用 Keystore 密钥，实现密文与密钥一并擦除。
- 输入会话首帧只使用轻量内存引擎；Rime 会话和语言包词典由共享有界后台队列创建、启动。
  同配置编辑器重启可保留数字/符号页面选择，但仍销毁旧会话并重新绑定连接；不保留
  组合、候选、Shift 状态、认证授权或异步任务代次。页面选择不作为编辑器身份依据。
  成对符号使用已有的选区位置。提交后仅在原连接和提交区间仍有效时移动光标。
  退格删除选区时先撤销旧选区位置。仅当替换和退格键均被明确拒绝、连接和编辑代次仍一致时恢复该位置。
  选区位置失效后，仅保留可能仍有选区或组合区间的标记，不能据此读取选中文字或删除选区前的内容。
  编辑器报告组合区间时，只有它与已确认的非空选区完全重合，才允许用空文本替换。
  区间冲突或异常时只向原编辑器发送一次退格，不读取正文，也不在按键被拒后按长度补删。
  编辑器可能已经显示了拼音，却还没回报组合区间。这时若清除失败，按长度删除可能误删拼音前的文字。
  因此发起组合或重新选词时就启用上述退格保护。较早一次提交的回报不能解除后续组合的保护。
  会话初始语言从当前 ZeroInput subtype（`zh-CN`/`en-US`）解析，回调缺失或乱序时才使用本地
  语言设置，避免系统显示的 subtype 与实际引擎状态分离。
  键盘上的语言切换同步系统子类型；系统回调仍执行交互失效和个性化任务取消，旧认证结果不能
  因语言恢复或窗口重建而继续提交。若子类型通知在提交返回前到达，同一段组合不能被再次提交。
  通知仍撤销学习回执和重选资格。只有原连接明确拒绝且期间仅发生子类型通知，才保留这次拒绝结果。
  连接更换、光标外移、其他编辑或异常均不能据此恢复提交资格。
  已准备引擎必须匹配会话令牌、编辑器包名、语言包键和隐私快照。通常只在无组合文本时接管；
  内置轻量全拼降级引擎的未分词纯拼音组合可由已准备的全拼引擎恢复。恢复失败、已选分词、语言包
  或不支持组合恢复的引擎均保留当前组合；
  会话切换、隐私收紧或任务取消会关闭过期 native/data 引擎，避免跨编辑器状态泄露和句柄泄漏。
  后台结果在投递到 IME 线程前由生命周期所有权交接器托管；服务销毁、Handler 回调移除或投递
  拒绝时会关闭仍未交接的引擎。
- 所有应用层后台队列均有明确容量，取消时移除排队 Future；队列满时不回退到 IME 主线程，
  仅丢弃可重试的预热、历史刷新或可选学习任务。用户主动清除个性化数据会先清理排队的旧
  操作并串行执行删除；若耐久清除提交被拒绝，只允许设置页后台线程作最后一次同步重试。
- 导入器对归档和展开内容限制文件大小、条目数、路径、扩展名和校验和；manifest
  通过有界字节流严格按 UTF-8 解码，实际读取字节仍会在激活前复核，防止 zip slip、zip
  bomb 和压缩条目元数据失真。
  归档复制结束后，解压、文件校验和词典读取仍分块检查导入请求。若在替换前检测到取消，
  安装器清理暂存文件，保留旧目录和已发布的快照。
  替换已安装语言包时，只有成功暂存旧包后
  才允许恢复备份；暂存失败保留原目录，新包激活后的备份清理失败不会回滚有效新包。
  注册表后台刷新期间，校验文件和加载词典与安装、启停、删除操作互斥。若在发布前取消，
  本次扫描不会改写安装快照或引擎代次，已有会话仍可使用上一次验证通过的词典。
- release 构建关闭调试，源码不得记录输入文本。
- 首页试打框请求禁止个性化，并关闭自动填充、内容捕获和界面状态保存。它只核对自身编辑器的固定公开样例，离开练习后清空。
- AI 工作台默认关闭，只有用户同时打开 AI 总开关和联网开关后才可发起网络请求。请求只携带
  用户在 AI 面板主动提交的文本与用户明确选择的会话历史；会话列表的显式加载会默认选中预算内
  的最近历史供继续对话，并可在上下文面板逐条撤选。不读取宿主编辑器周边内容或选区、系统
  剪贴板、安全剪贴板、个人词库、emoji 历史或其他输入历史。密码、PIN、邮箱、URI、隐身、
  未知或隐私收紧的输入会 fail-closed。流式结果只显示在面板，必须再次点击“插入结果”才可
  写入当前编辑器。
- AI 配置（含 API key）与可选会话历史使用相互独立的 AES-256-GCM/Keystore 别名，位于
  `noBackupFilesDir`；会话保存默认关闭。API key 不进入日志、Intent、异常文本或诊断。会话、
  设置、输入法服务销毁、清除 AI 数据或编辑器切换都会使旧请求和排队写入失效。
- AI 配置的发布与撤销使用同一短锁及独立版本，过期读取和保存不能重新启用旧联网配置；
  编辑器隐私变化只撤销请求和数据任务，不会误丢初始化配置。回归测试覆盖撤销后旧读取、
  新配置生效后旧保存以及编辑器代次独立性。
- AI configuration persistence rejects invalid ports and API-key control characters
  before replacing saved data, matching the transport validation. A rejected edit
  retains saved credentials while the UI keeps activation switches off. Empty or
  oversized completion events cannot become insertable results. Regression
  coverage is recorded in [the code audit](https://github.com/yixunfei/zero-fish-input/blob/379a463d8e5e2207815cd289c5c532d7211b99c2/docs/code-audit-2026-09-28.md).
- Debug-only 输入诊断只显示编辑器包名、公开 `EditorInfo` 类型/选项、subtype 及当前会话的
  隐私、语言和引擎状态；不显示输入文本、拼音、候选词、周边文本或异常堆栈，不写入日志/文件，
  会话结束时清除。Release 构建不渲染该诊断。

## Review follow-up controls (2026-09-28)

- Authentication results remain cancellable until the owner-thread callback is
  consumed. Cancelling or timing out after success was queued delivers denial
  once; duplicate or late completions cannot revive the grant. Regression tests
  exercise the real Android Handler without launching or bypassing authentication.
  The original 30-second request lifetime is rechecked using elapsed realtime
  at delivery, independently of the Handler timeout. Device sleep or a delayed
  main-thread callback cannot turn an expired request into a fresh authorization.
  Controlled-clock regressions cover fresh grants arriving at the deadline,
  queued success delivered after expiry, timely success and normal timeout.
- Private clipboard management dialogs protect their own windows with FLAG_SECURE;
  the Activity flag alone does not protect a dialog window. Dialogs and metadata
  views disable state saving, autofill and content capture. Dismissal clears editable
  drafts, and stopping the page dismisses private dialogs. Tests use public fixtures.
- A delayed tap could open a deletion prompt for a newly bound row. The manager
  clears old labels and actions before replacing its list and cancels pending
  clicks when rebinding a delete button. Leaving or rebuilding the keyboard
  clipboard panel removes its listeners so a retired control cannot confirm
  another copy or paste. The service still checks the editor and grant separately.
- AI SSE responses reject non-string content and explicit truncated, filtered or
  tool-call finish reasons even when followed by DONE. Such output is not an
  insertable or persistable completion. Conversation titles do not split UTF-16
  surrogate pairs at the existing length bound.
- Language-pack manifests and JSON dictionaries share a strict syntax reader
  with a maximum of 16 container levels and standard JSON tokens. Bare
  keys, single-quoted strings, comments, NUL and trailing documents are rejected.
  JSON dictionaries use bounded strict UTF-8 decoding; invalid JSON cannot be
  reinterpreted as a line dictionary or activated alongside otherwise valid rows.
  Dictionary JSON folds events into bounded rows without a full document tree.
  Tokens have at most 4096 characters; each object has at most 50,000 distinct
  keys and at most 100,000 keys remain live across nested objects. The pack
  counts up to 50,000 distinct code and value pairs across all files. Repeated
  entries cannot crowd out new rows in a later JSON file. Syntax, UTF-8,
  duplicate-key and hash validation continue after the limit.
- Optional ranking worker-construction failures wipe pending owned inputs and
  reset scheduling state, allowing later retry without retaining model context.
- Settings mutations report content-free failures for storage errors and rejected
  execution. A destroyed page cannot receive pending callbacks; an error cannot
  produce a success notification or expose a parser exception to the user.

## Encrypted storage failure boundaries

- Conversation saves, renames and deletions and the context, connection and
  Skill libraries recheck task and deletion state at the encrypted store's
  final precommit callback. Cancellation before that check discards the staged
  version. The check and filesystem publication are separate operations.
  Revocation after the check can suppress UI delivery while the write succeeds.
  A new session reads the committed revision. No expired request is replayed.
- A failure to open a system document picker retires its waiting state. A
  rejected launch cannot authorize a later import or export. An uncertain
  provider write continues to require manual verification.
- Language-pack JSON rejects unpaired UTF-16 surrogates after unescaping,
  including in keys and discarded oversized values. Only complete, typeable
  shortcuts count toward availability. A leading digit or symbol cannot start
  composition. Non-ASCII digits cannot extend it. These rows consume no
  entry slots. A malformed or overlong code cannot trigger a column swap
  and promote an English value to a usable shortcut. Only a first field
  containing Han text identifies a value-first pair. JSON fields use quoted
  strings for codes and candidates. Nulls, other primitives and containers
  cannot supply text. Missing columns in a tab-delimited row invalidate it
  before a frequency can become a candidate. A pack with no usable rows
  cannot replace a working pack, be enabled again or register an engine.
  Unsupported public dictionary rows stay outside the local edit model.
  Invalid private data still fails closed.

- First creation and deletion of Android Keystore aliases are serialized within
  the app process. An existing alias with no usable AES key is a storage failure.
  File decryption and authentication failures surface as content-free I/O errors.
- Authenticated single-item reads of the existing shared clipboard envelope
  retain only the requested row after validating the bounded document. That
  envelope still decrypts as a unit. Independent private drafts already use
  separate encrypted files.

- AI configuration and conversation readers reject duplicate object fields and
  missing required current-format fields. Invalid data cannot silently become
  default configuration or empty message history and is never rewritten on read.
  Strict UTF-8 decoding owns its mutable buffer before decoding, including partial
  failure; that buffer and caller-owned decrypted bytes are cleared on exit.
- A repeated internal selection import first revokes the previous draft, grant, callbacks
  and timeout, then starts a fresh review. The replacement requires its own
  authentication and explicit save; invalid or replayed selection tokens fail closed.
  Repeated external exported imports retain their reject-and-close behavior.
- Management additions retain one owned mutable draft until a background write
  consumes it. Authentication denial, executor rejection and Activity destruction
  cancel and clear pending drafts. In-flight writes recheck cancellation through
  the vault port and clear their buffer on completion without blocking the UI.
  Regression tests cover delayed writes, cancellation, write failure and repeated
  selection import. JVM/JSON strings still cannot be reliably erased.

- Ciphertext reads require the existing dedicated Keystore key. Missing keys,
  invalid envelopes, wrong AAD and failed GCM authentication cannot produce
  plaintext or silently create a replacement key. Malformed envelope headers are
  surfaced as storage I/O failures so repository parsers cannot treat them as
  empty data. Envelope format 1 is unchanged.
- One-use authorization is consumed atomically, including failed expiry checks.
  Callers cannot extend the 30-second maximum. This remains an application-layer
  gate; Keystore keys are not newly bound to biometric/credential authentication.
- Unreadable existing files are not treated as an empty repository. AtomicFile
  commit and deletion results are checked for surviving base/backup/new files as
  appropriate. Failed file deletion still attempts key deletion; no error claims
  a successful erase. Owned plaintext and intermediate byte buffers are wiped.
  The storage primitive bounds the ciphertext before allocating a read buffer
  and rejects a file whose length changes during the read. The envelope budget
  covers the largest existing 12 MiB payload plus format 1 overhead.
- An unreadable independent private draft contributes only its opaque ID and
  timestamp to the authenticated management list. Its content remains unavailable.
  Removing that row still requires a fresh authentication grant, and healthy
  entries remain manageable. The encrypted vault body continues to fail closed.
- Vault JSON errors use content-free messages without parser causes. Malformed
  input cannot be silently replaced by a new empty vault. JVM strings and parser
  objects remain subject to garbage collection; complete memory erasure is not
  guaranteed.
- Clear revokes queued operations before waiting for active storage work. Both
  body and index deletion are attempted, and incomplete clear blocks access until
  retry in the current instance. Metadata/removal/addition recheck the deletion
  generation after storage work; management tasks capture it before queuing and
  Save captures it before authentication. Failed index refresh hides stale rows
  until authenticated reconciliation.
- Body and index are separate atomic files, not a cross-file transaction. Pending
  deletion and index-repair flags are not persisted. Process death after partial
  failure can leave a stale body-free index or require another explicit clear;
  this change does not claim crash-proof erasure or durable rollback.
- Negative tests cover missing keys, malformed/tampered envelopes, failed atomic
  commits/deletes, buffer cleanup, grant races, failed clear/retry and concurrent
  clear against metadata/removal. Only public fixtures and test-only key aliases
  are used. API 26 AtomicFile behavior, physical biometric/key invalidation and
  power-loss recovery remain unverified. See [validation](https://github.com/yixunfei/zero-fish-input/blob/379a463d8e5e2207815cd289c5c532d7211b99c2/docs/security-storage-validation.md).

## Input configuration and interaction controls

- Explicit last-word reselection retains at most one 128-unit Chinese draft in
  mutable buffers, within the current session. Another edit, cursor/selection
  change, settings/session invalidation, destruction or the 30-second timeout
  clears it. Reopening requires the original connection, acknowledged collapsed
  selection, no current composing region and exact preceding text. The adapter
  checks the returned length before comparing individual UTF-16 units. A
  throwing or oversized reply ends the request. Cursor movement during the
  check revokes the request even if the cursor returns to the same position.
  The adapter uses `setComposingRegion` and never independently deletes an assumed word.
  Uncooperative editors fail closed. Android offers no atomic cross-process
  compare-and-replace, so a malicious editor is outside this guarantee.
- Candidate history is bounded and selection verifies the restored page before
  submission. Personal pagination stays on the existing generation-checked
  encrypted worker; a changed data revision discards retained pages even if the
  replacement query is pending. Clear makes unavailable pages ready-empty
  immediately, before its worker executes. A fixed partial phrase suppresses
  whole-input personal phrase suggestions. Whole-reading kaomoji remain
  selectable and replace the full preedit. Space rechecks the highlighted
  expression's identity, text and availability just as a tap does. A changed
  or removed expression cannot silently select a different row or commit the
  reading in its place.
- When dictionary filtering is unverified or removes every choice, a punctuation
  key must not let the engine commit a hidden candidate. The controller preserves
  fixed segments and the unfinished reading without learning them. A rejected
  replacement leaves the composition editable. An uncertain result blocks replay.
  A failed Chinese page query or a revision revoked during ranking also leaves
  filtering unverified. The controller discards cached personal pages so an
  unresolved follow-up query cannot restore stale rows.
- Default-off typo rules and related-reading enumeration use only public Rime
  resources. The correction-only initials lookup uses the current public prism,
  checks canonical readings and has a fixed input and result bound. It never
  inspects editor contents or private frequencies.
  Temporary alternate input belongs to an isolated session and is
  cleared on reset/close. No coordinates, key history, model context, private
  training corpus or new permission is persisted. Canonical reading metadata
  prevents learning corrected output under the misspelled input.
- Automatic full-pinyin segmentation uses the current session's public prism
  and a bounded search. An alternate candidate keeps the original raw-input
  offsets and respects manually inserted delimiters. Display-only spaces and
  match hints are scoped to the composition view. Space uses the same visible
  candidate route as a tap, with its own opt-in learning gate and the existing
  editor-acceptance and privacy checks.

- Chinese preferences are immutable snapshots included in warm-up identity.
  Changing options invalidates old preparation results and authenticated actions.
  The IME checks whether the current composition can transfer before cancelling
  pending interactions. If that check fails, the IME closes the incoming
  engine without interrupting dictation. Otherwise it cancels queued
  editor writes and rechecks eligibility before attempting the handoff.
  An unused paste consent has no engine state and still requires a fresh user tap;
  neither engine adoption nor an idle native-session release can trigger a paste.
  Non-private settings wait for the current composition to finish; privacy
  tightening still cancels composition and personalization immediately.
- Generated Rime schemas contain only allowlisted switches and bounded pinyin
  rules. They are created with a structured parser under noBackupFilesDir and
  compiled on the bounded worker. Deployment never overwrites an index used by a
  live native session; unused generated schemas and prisms are removed. User
  dictionaries remain disabled in every generated schema.
- Simplified/traditional conversion uses bundled, hash-verified OpenCC data.
  Converters are initialized off the input thread. Personal suggestions are
  converted only when personalization is permitted; conversion failures hide
  those suggestions, and do not expose the underlying error or text.
- Retry uses the lifecycle-owned preparation queue. Delayed completion after a
  configuration/session change is rejected. Tests cover independent fuzzy flags,
  disabled abbreviation/fuzzy behavior, delayed old configurations, and a live
  session preventing deployment.
- Candidate clicks carry their original binding generation. Removed views release
  candidate text. Backspace timers stop on release, cancellation, focus loss,
  panel changes, privacy changes, input-view closure and session end. A move
  outside the key stops deletion even if the finger returns in the same batch.
  A cancelled release cannot submit dictation or trigger a final deletion.
  A hold that clears composition cannot also delete committed editor text.
- Performance instrumentation is device-test-only and uses fixed public fixtures.
  Reports contain durations and sample counts, never editor text or personal data.
- Engine selection and Chinese layout are included in preparation identity.
  Delayed results from another engine or layout are closed. The offline dictionary
  engine loads only bundled public data and uses the existing encrypted
  personalization port; it has no private dictionary, downloads or logging.
- Nine-key reading replacement accepts only bounded Latin letters, telephone
  digits and apostrophes across JNI. Reading history is bounded to 64 choices,
  scoped to one engine and cleared on reset/commit/close. A fixed partial
  candidate cannot be overwritten by reading replacement. Sensitive editors do
  not instantiate a nine-key engine. Literal numeric input follows the same
  editor privacy checks as ordinary keys. Hidden reading buttons cannot dispatch
  selections. Starting an editor or switching between chat and task drafts
  clears the previous choices before the new session publishes its candidates.
- New debug fixtures are nonexported and save no editor state. Layout images are
  generated only by instrumentation from constructed public fixtures; runtime
  input is never captured. Tests cover overlapping pointers, cancellation,
  literal digits, rapid input and delayed old engine/layout preparation.

## Editor and user lexicon hardening

- Panel Back navigation and expression category gestures use the existing
  interaction callback, revoking pending authenticated actions. Predictive Back
  callbacks unregister on root navigation, view release and window detach.
  Shared panel buttons discard a system-cancelled lift before Android can
  queue a click. Such a lift cannot reveal or submit a private draft, confirm
  a paste, retry or discard a rejected edit, or send a handwriting command.
  During panel navigation the IME may recheck privacy or finish a composing
  span. If either callback restarts input, the previous request cannot open
  the workbench, show tools or expand handwriting in the replacement editor.
  Horizontal drags cancel candidate/expression clicks and reject cancelled or
  multi-pointer streams; empty private-expression states do not expose data.
  Candidate presses check batched movement as well as the release position.
  Hiding the row, cancelling pending input or receiving a cancelled lift
  ends the press even if the same candidate reappears. Cancellation also
  revokes queued paging and grid prefetch. It reaches the AI draft row even
  when the keyboard hosts that row outside the workbench. A new accessibility
  scroll can request the same page without reusing a cancelled callback.
  Candidate lists, expression cells and category swipes treat a split
  pointer's cancelled lift as a cancellation. They leave the original event
  intact so other pointers can finish normally. A category swipe cannot
  resume after a window focus loss or a pending-input cancellation.
  Recycled expression cells reject earlier presses. A privacy callback may
  rebind the same expression at the same position. Taps, favorites, edits
  and variant choices recheck the originating binding when the callback
  returns. A detached or rebound anchor loses its open menus. Switching panels cancels
  pending clicks and invalidates menu callbacks even if the same panel opens
  again before Android delivers a click.
- External cursor changes end the visible preedit without reading surrounding
  text, learning its contents or replacing the new selection. Engine/candidate
  state is reset so a later Backspace cannot use the old composing position.
- The fuzzy master updates the existing boolean and rule mask together: all pairs
  on enable, no pairs on disable; individual selection remains supported.
  It uses existing configuration generations and never changes privacy eligibility.

- Editor classes and variations have an explicit allowlist. Unknown classes,
  `TYPE_NULL` and unknown variations are treated as sensitive before any user
  preference can allow suggestions or learning. Session replacement clears old
  composition/candidates and routes basic editing without creating an engine.
- User dictionary import has a 5 MiB plaintext limit plus bounded AES-GCM framing for encrypted input, 20,000-term limit, bounded scalar
  lengths and a fixed three-container JSON structure. Unknown/duplicate fields,
  nested scalar values, trailing documents, malformed UTF-8 and invalid language
  names fail closed without retaining parser messages or causes. All validation
  and merge-capacity checks finish before any persisted or cached data changes.
  Automatic learning also rejects malformed UTF-16 before serialization, so cached
  text cannot diverge from the UTF-8 data restored after restart.
- Imported IDs cannot identify a different local candidate. Matching phrase
  identities preserve their local ID; new identities receive a fresh ID.
- A Unicode shortcut can expand when lowercased. Using a different comparison
  when writing could create a duplicate that prevents the entire dictionary
  from reopening, or credit a different row. Manual edits and learning use
  the reader's whole-string lowercase key with the same language and exact
  phrase. Conflicting edits fail before persistence or cache publication.
- Repository writes publish memory only after encrypted persistence succeeds.
  Clearing invalidates older waiting operations before serializing with in-flight
  writes, then removes the ciphertext and key. Read and write byte buffers are
  cleared in finally blocks; failed reads never become an empty cached dictionary.
- User-initiated phrase and personal-expression exports contain only their
  validated local data and are encrypted with separate Android Keystore export
  aliases. The formats are device-bound: clearing app data or deleting the
  corresponding alias makes an existing export unrecoverable. A confirmation
  requires a new destination. The worker verifies an empty whole-file descriptor opened
  without truncation, checks the foreground generation before writing once, and verifies
  the size on the same descriptor before reporting success. Document providers can
  expose/synchronize a user-selected destination outside ZeroInput's control.
  ZeroInput itself never uploads or shares the file.
- Device tests use in-memory fault injection and isolated fixture directories/key
  aliases to verify capacity, malformed imports, failed writes, clear/write races,
  ciphertext truncation/tampering and missing keys. Layout images contain only
  constructed public fixtures, not personal dictionary contents.
- A failed dictionary deletion blocks further reads and writes until deletion
  succeeds, preventing a false empty export or a later update over incomplete erasure.

## Private text import boundary

Screen-off revokes a confirmed keyboard paste while decryption is queued or
in progress. A late worker result is discarded before it can reach the editor.

- The keyboard copy action reads only the active nonsensitive editor's explicitly
  selected range. A selection move between pressing Copy and dispatching its
  click could target another range of equal length. The IME cancels pending
  presses and posted clicks at both entry points on a reported move.
  Known and returned lengths must match and remain within 8192
  UTF-16 units. A bounded worker avoids blocking keys. Session/connection, selection,
  interaction and settings changes cancel acceptance, including late IPC responses.
- The IME holds one frozen selection with its original vault deletion generation
  and shows length and state only. A draft expires after 120 seconds in review and
  after 30 seconds in either authentication or authorized state. System credential
  navigation can unbind the source; returning to a matching nonsensitive editor
  requires a fresh save tap bound to the current session. Public editor metadata
  only narrows the return destination. The callback does not write. Switching
  editors, continuing input after binding, settings changes, cancellation, screen
  off and service destruction invalidate the draft. The frozen text is never
  reread, put in an Intent or restored from state. See ADR 0012.

- The exported text import Activity treats every Intent as untrusted. It accepts
  only PROCESS_TEXT/SEND text/plain payloads of at most 8,192 UTF-16 code units;
  malformed, blank, NUL-containing, URI/stream and unsupported payloads fail
  closed. It discards spans and never resolves providers, links or attachments.
- Incoming calls cannot read vault labels, entries or authentication state.
  Authentication and a subsequent foreground Save confirmation are both required.
  Repeated clicks/callbacks cannot save twice. A callback while the host is covered
  cannot write. Backgrounding outside authentication, new Intents, settings changes,
  recreation and destruction invalidate the request and clear mutable drafts.
- FLAG_SECURE, excluded recents and disabled view/content capture protect the
  confirmation surface. No draft is placed in saved instance state or results;
  launch Intent references are cleared. The authentication flow has a timeout.
- Single-task launch mode bounds the import flow to one screen. A new external
  launch cancels the existing draft instead of replacing an authenticated payload.
- The serial vault checks cancellation and deletion generation before reading
  existing content and before committing an addition. A clear invalidates queued
  imports and deletes after any already committing write. Invalid/corrupt data,
  missing keys and rejected execution never become an empty vault to overwrite.

- AI conversation history is optional and is cleared whenever the saved-history
  setting is disabled, including on the storage worker's startup reconciliation.
  The encrypted history key is deleted with the file; a failed purge keeps the
  repository unavailable until an explicit retry succeeds. A transient in-memory
  conversation may continue only for the current workbench session and is never
  written while persistence is disabled.
- Selection menu availability belongs to the source application. The system IPC,
  source application's own storage and text already submitted to a destination
  remain outside ZeroInput's private storage boundary. See ADR 0006.

## Optional system clipboard cleanup boundary

P1 (2026-10-31) permits body acquisition only in the exact androidTest source
`SystemClipboardImportPrototypeTest`, using fixed public samples in a disposable
emulator after explicit runner opt-in and metadata-only empty preflight. Tests
never back up or restore an existing payload and have no vault or AI wiring.
Negative scan checks reject moving/renaming the exception into production or
other tests, and reject arbitrary fixture writes. Test-local action probes cover
missing, cancelled, expired, repeated and mid-read revoked requests, null and
SecurityException results; these are not evidence of production authorization or
OEM permission behavior. Production vault import follows the separately approved ADR 0046.

The P1 self-audit adds live eligibility revalidation after acquisition and
metadata-guarded cleanup only after fixture writes, never after empty preflight
alone. The fixture refuses observed replacement between samples and restores
IME enablement. Character-comparison failures must not print payloads. These
controls do not make platform metadata an atomic ownership proof; tests remain
restricted to disposable devices. Payload-token scans include spaced and
receiver-free Kotlin property access, including in the approved metadata adapter.
Fixture cleanup observations come from the returned and verified public snapshot;
a later metadata read cannot attach another item's timestamp to that body.
Platform parser-rejection tests fail if their fixed raw sample was never acquired.
The direct-selection handoff independently checks its five-second monotonic
deadline on consumption and wipes expired drafts, even when main-thread expiry
callbacks have been delayed.

- Guard monitoring and all active behaviors default off. Its metadata adapter may
  register callbacks, inspect timestamp/empty metadata and clear the clipboard.
  It never requests text, labels, source packages or URIs. The guard cannot query,
  decrypt or populate the private vault. Metadata is not persisted or logged.
- The guard uses POST_NOTIFICATIONS for independently enabled generic
  reminders. Permission denial and disabled channels are visible in settings.
  Notifications hide on the lock screen and contain no clipboard preview. Their
  immutable PendingIntents open nonexported pages and cannot directly clear data.
  A bounded channel, notification and cancelled stale intents prevent accumulation.
- Automatic cleanup requires an explicit mode choice and destructive-effect
  warning. Authentication forces confirmation mode; a biometric/credential result
  alone cannot clear. Confirmation carries an opaque, in-memory ticket and one-use
  grant, checks current metadata again, and expires on cancellation, new clipboard
  content, changed settings, recreation or leaving the page outside authentication.
- Background operations check default-IME identity and a live service. Foreground
  operations instead require a revocable window-focus lease and monitoring opt-in.
  A page cannot grant background eligibility; losing focus revokes queued work.
  Disabling
  monitoring, changing options, detaching the service and default-IME changes
  revoke the worker lease. Queued and delayed work cannot retain authorization.
  Automatic startup processes the existing current item; other modes establish a
  baseline without deletion. Duplicate
  callbacks and empty updates do not cause repeated clears.
- An explicit foreground inspection can issue a fresh, user-requested ticket for
  an existing item even when no callback arrived. Inspection never auto-clears;
  confirmation and optional authentication remain required. Cancelling the page,
  settings changes or default-IME changes invalidate queued inspection results.
  Locked devices and explicit platform denials are distinguished from generic
  failures. A null metadata response is described as empty or unavailable, since
  public APIs do not consistently distinguish an empty clipboard from denial.
- After explicit automatic-mode consent, the focused settings page can request
  processing of the existing current item without another confirmation, including
  with another keyboard selected. This request still requires the foreground lease
  and current automatic options. Authentication cannot be combined with this mode.
- An explicit keyboard private copy is an equivalent automatic-mode authorization
  moment. After the selection snapshot is captured for the private vault, the IME
  queues one silent inspection that clears a stale current item only under
  current automatic options. It holds an input-session lease, carries no captured
  text or grant, and an editing-context change revokes it before execution.
  Without monitoring opt-in or under any non-automatic mode this path leaves the
  current item untouched, which the platform regression suite asserts.
- Cleanup feedback reports a request for the current item and explicitly states
  that history was not deleted. The confirmation and automatic-mode warnings name
  system/keyboard history, pinned items and cloud copies. The platform clear API
  returns no success receipt; a null metadata result is not proof of erasing any
  independent history. No extra permission or cross-application deletion is added.
- Android offers no atomic compare-and-clear. Timestamp checks reduce stale
  requests, but timestamps may collide and a new write between check and clear may
  also be erased. Callbacks cannot distinguish intentional Copy from an accident.
  Process death, platform access restrictions and vendor lifecycle policies can
  delay or prevent callbacks. Cleanup cannot stop access at the instant of writing,
  recall prior reads or erase other clipboard histories. Random overwriting adds
  no such protection and is not used. API 26-27 clear with literal empty text.
- Negative tests cover default-off, cancellation during blocked work, service and
  default-IME changes, stale tickets, authentication denial, duplicate callbacks,
  unavailable APIs, disallowed source access and arbitrary writes. Device tests
  use synthetic metadata or a single fixed public fixture, skipping platform
  mutation when existing clipboard metadata is present. No real clipboard body
  is read or included in tests, snapshots or diagnostics. See ADR 0007.
- Platform mutation tests establish a visible, real ZeroInput IME before enabling
  monitoring or writing their public fixture. Bounded input reconnection requests
  exist only in the test driver; they do not bypass the production service lease.
  Regressions verify that an unattached service cannot subscribe and that cancelling
  confirmation or disabling monitoring preserves the current public fixture.

## Optional application overlay

- SYSTEM_ALERT_WINDOW is user-approved solely for a separately enabled, default-off
  clipboard reminder. A reason-and-limit dialog precedes opening system permission
  settings, including retries. Cancelling education never enables the option or
  launches the system page. Permission denial leaves the reminder unavailable.
- The window contains generic status, a dismiss control and a navigation action.
  It never contains clipboard text, source names, authentication state or selected
  page text. FLAG_NOT_FOCUSABLE avoids capturing input and FLAG_SECURE prevents
  screenshots of the live window. Its touch region is bounded to its visible box.
- Only one window exists; events coalesce by opaque identity and time out after
  3, 5 or 10 seconds. Settings/lifecycle invalidation, lock screen, permission
  revocation, dismissal and entering a ZeroInput Activity remove the window.
  Test preview is an explicit exception for the nonsensitive guard settings page.
- A tap navigates to the existing secure confirmation page; it cannot issue a
  cleanup or authenticate in the background. There is no new exported production
  component, foreground service, accessibility service, polling or full-screen
  notification. System/OEM hiding and background lifecycle restrictions still
  apply. The permission cannot recover missing clipboard callbacks or erase other
  applications' histories. See ADR 0008.
- The instrumentation APK has a separate-UID source Activity containing only a
  fixed public fixture, native selection/copy and a text-share action. It is absent
  from both production variants. Tests never inspect another app's private data.

## Personal expression controls

- Favorites, custom text, names and keywords use a dedicated AES-GCM file/key
  under noBackupFilesDir. They are excluded from phrase exports and Android
  backups. The new management Activity is nonexported, excluded from recents and
  FLAG_SECURE; it disables autofill, content capture and saved drafts.
- A stale management dialog could overwrite a newer edit or delete its favorite.
  Under the repository lock, edits and deletions require an exact match for the
  displayed entry, including its ID and metadata. A mismatch leaves storage and
  revision unchanged. Reloading the list never retries the rejected operation.
- The fixed binary decoder limits bytes, entries and every UTF-8 string before
  allocation. Invalid lengths, malformed UTF-8, duplicate entries, controls,
  trailing data and unknown versions fail closed with content-free errors.
- Reads and writes use background workers. A snapshot/operation must match the
  session/privacy generation at execution and delivery. Custom selections must
  also match the current library revision. Ending the input view clears personal
  rows, queries and caches; stale views and delayed callbacks cannot expose them.
- Explicitly managed entries obey the same IME privacy policy as recent history:
  passwords, PIN, email, URI, no-personalization flags, incognito and disabled
  learning hide all personal expressions and prevent IME history/favorite writes.
- Clear personal data invalidates queued mutations and deletes the new file/key
  as well as phrases/history. Failed deletion blocks access until retry. History
  reads and writes cannot use a new revision while a clear waits for the storage
  lock. Reads carry the clear revision through main-thread delivery and cache reuse.
  A clear after decryption invalidates the pending rows even before the next
  library notification. When history clears, the grid uses the source of
  the displayed rows even if a different category is loading. It removes
  Recent text, artwork, favorite indicators, accessibility descriptions
  and actions before the next search callback can run.
  A nested editor callback cannot repeat a selection, and
  an obsolete panel cannot record a selection after the editor returns. History
  format 1 is preserved with a larger text bound and strict decoding. Unsaved
  mutations cannot appear as successful history; old custom history values are
  not offered after the associated custom entry is removed or edited.
- No system clipboard, authentication grant, runtime network, exported component
  or permission is added for expressions. Public source data and notices are
  bundled and hash-checked during the build. Keystore fault, cancellation,
  clear/write race and privacy-revocation tests use constructed public fixtures.

## Keyboard appearance and editor layout

The toolbar stores a bounded choice of built-in actions, order, visibility
and spacing. A saved layout cannot make a restricted action eligible, hide
More or replace the fixed keyboard dismissal control. Reordering or hiding
an action cannot confer access to a clipboard, AI, microphone or resource.
An eligible setup prompt for disabled AI, missing handwriting resources
or unavailable lightweight dictation can navigate to its designated settings
page only after confirmation. The route cannot start a download, send a
request or open the microphone. Leaving the session revokes the prompt.

Appearance preferences contain nonsensitive style values and an opaque image UUID.
An explicit system-picker grant permits one content URI; no URI is retained and no
storage permission or app network transport is added. The picker requests local
sources; a document provider's own synchronization remains outside app control.
Raster decoding accepts only PNG/JPEG/WebP signatures, at most 12 MiB, 40 million
source pixels and a 16384-pixel edge. Sampling caps the decoded edge at 1280 pixels.
AndroidX EXIF orientation parsing and re-encoding strip metadata before persistence.
The byte count is enforced against the stream, independent of provider metadata.
If the provider specifies an asset length, an early EOF also rejects the import.
The importer checks PNG chunk lengths and CRCs through IEND, skips length-delimited
JPEG segments to find the main image's end marker, and bounds padded WebP chunks
within the RIFF length. These checks cover container truncation. Pixel decoding
and dimension checks still apply, and the platform may tolerate damaged pixel data
inside a complete container.
Detected format errors, short reads, oversized files, denied access, timeouts and
cancellation leave the selected image unchanged. Decode/blur/storage run on a bounded serial
worker; a 15-second UI deadline and descriptor cancellation revoke stale publication.
A provider or native decoder that ignores cancellation can occupy that single worker;
queue limits prevent unbounded work, and ordinary keyboard input remains usable.

Each image revision is atomically encrypted with AES-256-GCM and the isolated
`zeroinput.keyboard-background.v1` Keystore alias under noBackupFilesDir. Ciphertext
size is checked before loading; tampering, truncation or key loss falls back to the
palette. No original file, EXIF, source URI, path or pixels enter logs, preferences,
AI, exports or backups. Removing/resetting the background revokes old imports and
serially deletes files and the dedicated key. Queued previews yield to removal
and old results cannot publish pixels. A directory listing failure counts as
incomplete removal. An undeletable file does not prevent attempts to remove the
other revisions or the key. Success requires verifying the key is absent.
The active settings page reports incomplete removal and allows retry even
after the image identifier has been cleared.
Unpublished encrypted revisions are removed on cancellation or subsequent startup.
Temporary byte/pixel arrays are wiped; exclusively owned display bitmaps are released
on view hide/replacement/destruction. Native decoder/renderer copies cannot be reliably
zeroed; the chosen image is intentionally visible as keyboard decoration to anyone
looking at the screen. The secure settings window prevents system previews/screenshots.

The preview has no editor, engine or personal-data callbacks. Appearance changes use
the existing invalidation for pending authentication/personalization. Opacity affects
only the background within the opaque IME surface, never the labels or other apps.
Frosted glass uses only the keyboard's own background and captures no screen content.
Numeric layouts and conservative editor privacy classification remain unchanged.
Tests render only synthetic public images and nonexported Debug fixtures.

## Experimental model context

Offline handwriting uses only the user's current touch strokes and fixed public
model assets. It does not read editor text, clipboard, personal dictionaries or
history, and does not learn or transmit strokes even for sensitive editors. The
panel stores bounded strokes only in memory; cancellation, panel/session/settings
changes invalidate queued work and stale results. Application-owned buffers are
wiped, but native allocator copies cannot be verified as fully erased. Only a
size/hash-verified public model is cached under `noBackupFilesDir`. A failed model
shows an unavailable state and cannot insert an old candidate into a new editor.
An unfinished stroke consumes a panel Delete before it can reach the editor.
Cancelling pending input or lifting the writing pointer with Android's
cancellation flag discards its unfinished points before recognition.
Window focus loss cancels queued presses and unfinished strokes. During a
button action, synchronous callbacks cannot trigger another panel button.
Interrupted selections cannot clear newer handwriting or forward Space or
Enter. An accepted or uncertain write retires the original row even if the
gesture was cancelled during dispatch. Only a definite rejection on the
same editor permits a fresh attempt with those strokes.
See [ADR 0016](adr/0016-offline-chinese-handwriting.md).

The default-off short-word scorer adds at most 16 transient Chinese characters
successfully committed by this IME in the current editor. It never queries the
editor, clipboard or stored personal history for context. Sensitive, unknown,
identifier, incognito and learning-disabled policies reject context and scoring.
Private snippet and emoji entry paths invalidate context before direct commits.

One bounded worker receives owned character buffers, later replaced by token IDs.
Session/view/settings/cursor/reconversion/privacy changes revoke generations,
wipe pending buffers and clear context. Running inference may finish its bounded
16-row workload, then wipes inputs and discards stale outputs. Only revision and
winner index reach a coalesced main-thread delivery; core rechecks eligibility and
candidate routes. User browsing and held touches suppress promotion. No context,
candidate, score or token ID is logged, saved, backed up or sent off-device.

The native session and tensors are explicitly closed. Application buffers are
wiped; the third-party allocator does not provide a verifiable erasure contract
for every internal temporary copy. This is a process-memory limitation, not a
disk cache. Only the fixed public model is copied to noBackupFilesDir. Source,
graph, vocabulary and runtime are pinned; size/hash checks precede activation.
Malformed/missing assets and runtime errors keep baseline input working. No new
permission, component, network path or personal-data format is introduced.

## Offline association context

Coverage expansion uses only project-authored public phrase pairs; no user data,
external corpus, runtime dependency or additional permission is introduced. The
existing row/field/query/candidate limits remain unchanged. One-character Chinese
anchors now require a full-context match, reducing spurious suffix matches.
The developer evaluation uses fixed synthetic fixtures and records only case
identifiers, ranks and counts. Evaluation fixtures and baseline reports are test
resources and are absent from application packages.

The default-on association setting permits a maximum of 32 UTF-16 units from
successful IME commits in the current normal text editor. A borrowed read-only
view is used synchronously against a bounded, immutable public phrase index;
there is no private-context background task. Failed commits, sensitive/unknown
editors, numeric/phone/date layouts, identifiers, no-learning/no-suggestions,
incognito and disabled learning cannot seed or query this context. The feature
never reads surrounding editor text, clipboard bodies or private history.

Session/view/connection, cursor/selection, deletion, language/engine, settings,
panel, reconversion and literal/private insertion boundaries wipe the mutable
buffer and revoke candidate identities. Typing hides old predictions. An old
click cannot accept a replacement candidate; Space/Enter cannot accept an idle
prediction. Selection can only commit the currently visible public continuation.
Late public-index readiness has no session callback and cannot resurrect
candidates.

Association order may follow learned personal frequency (ADR 0014). The lookup
is read-only, covers only the public top eight rows, and is answered from the
prepared in-memory mirror under the same personalization gate as the strip
itself; it cannot enumerate the personal store, inject a private word into the
strip, or perform disk, keystore or decryption work on the input thread. A cold
lookup preserves editorial order until the prepared snapshot is ready.
Revocation during a lookup discards the old frequencies even if the next
session has already prepared the same lookup object. Cached candidate rows
copied during revocation are discarded too. A queued or rejected clear
withholds the prior dictionary filters and marks Chinese candidates
unverified until the worker can establish the current edits again.
Content-free readiness notifications refresh only the active composition or
still-visible association round after session and privacy checks; hidden rounds
cannot reappear. Composing candidates consult the same prepared mirror in
batches of eight, limited to the 60 already-produced native candidates. This
reuses a word's frequency across input spellings without scanning private terms
on the input thread, injecting new words or changing native selection routes. An
explicit, adapter-accepted click on a visible public continuation
also learns that word through the existing encrypted `PersonalizationStore`
with the session's learning flag — the same channel, gates and deletion
semantics as learning a typed commit. Chinese continuations are learned with
their own text as the shortcut (no reading is fabricated), so they cannot
resurface through pinyin prefix matching; they only feed frequency reranking
and the phrase management screen. Failed, stale or gated clicks write nothing,
and write-back failures are counted without affecting the commit.

The bounded phrase resource is loaded off the input thread. Malformed/missing
data and lookup failures leave ordinary input usable. Context is never persisted,
logged, backed up or transmitted; temporary JVM lookup strings remain subject to
garbage collection, and JSON decoding necessarily creates JVM `String` copies
that cannot be reliably zeroed. No new permission, exported component, dependency or stored
personal format is added. Unit and device regressions use constructed public
phrases. See ADR 0013, ADR 0014 and the [word-association quality report](word-association-quality.md).

## Offline glide, placement and RGI additions

Glide input owns only bounded current-touch coordinates and public key geometry.
There is no editor-text lookup, private dictionary access, runtime networking,
gesture training, logging or persistent trace. One worker uses public pinned
English/Rime data. Atomic generation revocation can originate on a data-clear
worker, while UI/replay cleanup stays on the IME thread. Delivery, explicit choice,
each replay slice and final English commit recheck the same session/layout and
actual connection. New touches, panels, settings, privacy, cursor, service/view
and data-clear boundaries invalidate prior choices. Sensitive, unknown and
nontext editors reject the path; no-predictions English editors reject it too.
An accepted tap queues letters that may still be pending after the choices
disappear. Losing window focus, cancelling pending input or detaching the
keyboard revokes remaining letters and the final English space. Regaining
focus cannot resume the old stroke.

Floating/single-hand geometry contains no text or application identity. The IME
touchable region is restricted to the visible surface so an empty full-screen
host cannot consume other application's touches. Safe bounds are recomputed after
rotation/resize; malformed stored fractions fail to safe clamped defaults.
Placement controls use the existing interaction invalidation boundary and do not
create any application overlay or permission. Cancelling a drag, losing focus
or changing layouts discards the preview without writing preferences. A late
release cannot overwrite a newer layout. All secret-panel protections still
apply to the same IME window.

Official Emoji/CLDR metadata and Noto artwork are public, hash-checked and bundled.
An AndroidX dependency can register an initializer that contacts a font
provider such as Google Play services when the first activity resumes.
The app removes that initializer. `privacyCheck` checks both merged manifests
and allows only the process lifecycle and profile installer entries in
AndroidX Startup.
Parsing, filtering and decoding have byte/row/query/queue/cache limits. Stale cell
callbacks cannot replace a newly bound image; stale query results cannot restore
personal rows. A synchronous session reset during privacy review cancels the
current expression action, including public selections. Before inserting text,
the service rechecks the panel, editor and custom library revision after
composition cleanup. Variants grant no personal-data access. Explicit Backspace reads
at most 64 UTF-16 units before the cursor to delete one grapheme/RGI sequence,
without retaining, learning, logging or transmitting that cursor-local text.
The receiver controls its own font. No encrypted-store format, permission or
exported component is added. See ADR 0017 and the scoped validation reports.

## Out of scope

- The initial v0.1.0 prerelease APK is debug-signed and debuggable. Authorized ADB
  debugging can access a debug application's sandbox; this artifact is intended
  for synthetic-data testing and does not carry production-release guarantees.
  Production Release builds remain nondebuggable and unsigned until a maintainer
  supplies a release key outside the repository. Signing keys are never published.
  License/source notices are bundled in APK assets and alongside release downloads.

- root、解锁 bootloader 后的系统级攻击。
- 被恶意系统组件截屏、录屏或注入的输入。
- 用户主动导出文件交给文档提供方或外部同步后的存储安全。
- 目标应用自身读取已经提交给它的文本。


## AI workbench additions

The content review Activity is currently nonexported. Earlier plans described an
external SEND/PROCESS_TEXT route; its parser remains defensive, but the manifest
does not publish that route. Intent actions, MIME and text length are validated; arbitrary
URIs/streams from senders are never opened. The Activity shows a protected review
and uses only OpenDocument grants for attachments. It has no network or editor write
port and always returns RESULT_CANCELED. A confirmed draft expires after two minutes
and requires another explicit claim in an eligible IME session. Password, PIN, email,
URI, unknown and privacy-tightened sessions cannot claim, submit or insert content.

Malicious document providers can lie about length/type or stall reads. Actual byte
count and strict text decoding are enforced, reads run on one bounded worker and
cancellation closes the active descriptor. Unsupported types, too many/large files,
invalid UTF-8 and stale callbacks fail closed. Attachments are transient, excluded
from saved conversations and wiped on removal/session revocation. Provider processing
of malformed media is outside this application's control; no local media decoder runs.
The OS-selected document provider may itself synchronize remote files; this is not
an additional app network transport. New tests cover import validation, explicit
confirmation, expiring one-time ownership and editor privacy transitions.

Multiple provider profiles use the dedicated encrypted configuration store. Missing
selection cannot fall through to another profile's credentials. Image/audio capabilities
belong to the selected model, and mismatches are rejected before opening a connection.
Settings revoke queued network requests and imported content. Failed saves preserve
the protected edit draft and leave networking revoked until a successful explicit save.

See [ADR 0015](adr/0015-ai-workbench-boundary.md). The AI draft uses a separate
local conversion session and an empty personalization port. It has no external
editor or clipboard read port. Email, URI, no-personalization,
incognito and learning-disabled sessions are rejected alongside sensitive inputs.
Only ordinary NO_SUGGESTIONS text editors may use independent AI drafts; every
combined restriction is evaluated before granting this exception. Public conversion
does not enable personal reads or learning. UI and request checks share the policy.
Prepared public engines can restore a draft's unfinished plain pinyin only through
the controller's language/privacy and composition checks. Partially selected
segments reject migration and retry after clearing or finishing. Closed or replaced
drafts revoke delivery ownership; old callbacks cannot restore text or change the
new draft's language. These handoffs retain the empty personal-data port and never
read or write the host editor. Regression fixtures cover delayed preparation,
partial selection, close/restart and public Chinese conversion.
The AI draft itself may expose a selected range through its own contextual action;
the service verifies that the exact source and offsets still match its committed
draft before replacing the local draft. This action sends nothing; the user must
still explicitly submit the draft. It does not read the host editor's selection.
Answer-section checks operate only on the displayed, bounded plain text;
empty selections are not insertable, and insertion still validates the result
generation and active editor connection. Saved transcript text and context controls
remain collapsed by default. Conversation deletion keeps the active transcript until
the encrypted delete succeeds, so storage failure cannot silently discard the view.
The always-discoverable AI icon is only an explanation action in those contexts:
it displays a fixed, localized restriction message without opening the workbench,
loading AI history, reading editor/clipboard content or creating a request. The
entry rechecks privacy after the interaction callback, so a concurrent policy
change cannot use a previously available icon to enter AI.

One bounded worker handles transport; a separate serial worker owns encrypted
storage. Stream deltas coalesce into one pending UI callback. Both enqueue-time
and delivery-time generations reject stale results. Malformed or truncated streams
cannot produce an insertable result; duplicate terminal callbacks are discarded.
Settings changes revoke old requests before saving. Clear reports success only
after both stores and dedicated keys are deleted; a failed deletion blocks access
until an explicit retry. All store work stays off the input thread.

Each provider request has one absolute deadline covering queue wait, connect, write
and streaming read. A bounded deadline worker disconnects the active connection;
terminal events are deduplicated. Attachment bytes are owned by the provider after
submission and wiped once, after a running serializer exits or immediately when a
queued or rejected request is removed. The workbench keeps only independent draft
copies and never submits its draft array as provider-owned storage.

The IME verifies the active `InputConnection` before processing selection callbacks
and rejects callbacks whose previous selection cannot belong to the current anchor.
An unrelated previous selection cannot trigger a new caps query or cancel
the current hint. An external move also retires pending edits sent before
the first known cursor, so they cannot mask a later move. Android supplies
no session token in a selection callback. Matching offsets alone cannot
distinguish two editors with identical selection histories.

Dictionary updates and personal data clearing can post an editor reset just
before input restarts. The reset is bound to the session active at notification
time. It cannot target a later session on the same connection or attach to an
editor that started while the notification was pending.
Settings changes still revoke pending work immediately. The queued cleanup
checks the original session token before closing panels or cancelling gestures.
Language-pack and AI configuration callbacks also require that token, even
when a restart reuses the editor connection. Screen protection continues
to follow the current settings and visible panel across restarts.

Clearing an unfinished composition can reopen the same panel on the same
view before the original request returns. A failed transfer may clear only
its own AI draft. Opening a steganography workspace must recheck its
generation and editor binding before consuming a one-use return. Queued
settings cleanup must revoke the old workspace without closing a new one.

The settings model probe reuses the sole transport and sends only a fixed public
prompt to the saved selected model after an explicit click and enabled network
switches. It has no editor, draft, history, attachment or persistence ports. Output
tokens and timeout are capped; dismissal/background/configuration/data-clear revoke
callbacks and cancel transport. HTTP status categories expose no server bodies,
credentials or content. Negative tests cover disabled networking, cancellation,
stale/empty responses and combined editor restrictions.

The bounded encrypted history file is temporarily decoded when listing; only
summaries leave that operation. Selecting a chat loads messages, without a global
plaintext cache. The active chat and draft are released on panel/session changes.
API-key windows always use FLAG_SECURE. The IME window, including the AI
workbench, uses FLAG_SECURE only in incognito mode, as explicitly requested for
user-controlled screenshots and recordings. Captures made outside incognito mode
can contain the visible AI draft, context and response. Saved drafts, autofill and
content capture remain disabled. Results are plain text and never execute tools, render HTML or fetch URLs.
Provider configuration fields may remain in their protected dialog while the user
temporarily switches apps to obtain configuration details. This bounded draft
stays only in the live Activity's views; it is neither automatically persisted
nor put in a Bundle. Cancel, page finish or destruction clears the editable
fields. Only explicit Save updates the encrypted configuration. Platform tests
cover background/foreground retention, no implicit persistence, cancellation,
destruction and continued secure-window protection.

Explicitly submitted text and selected history leave the device for the configured
provider. Provider retention, connection metadata, malicious model replies and JVM
string zeroization limits are documented in the assessment. A prompt cannot bypass
local insertion, session checks or clipboard authentication.

### Bounded local program execution

Program source and JSON parameters are untrusted data. A typed expression tree
and a fixed set of pure operations constrain execution. Input bytes, depth, nodes,
decimal range, collection lengths, cumulative steps and temporary allocations
limit denial of service. Allocation checks run before string expansion, list
construction and sort preparation. Sorting also meters key evaluation and actual
comparisons. The worker checks a monotonic deadline from admission and a stop
token across parsing, evaluation and output encoding.

The private foreground page uses a single admitted worker and a new request
identity for each execution. Edit, focus loss, lock, page exit, settings changes
and AI data clear invalidate publication. The page disables saved content state,
autofill, text capture and clipboard or share menu actions. Error messages use
fixed categories and positions. The worker and preview keep no durable content.
Transient immutable text remains subject to VM garbage collection. The host
trusts the Android keyboard chosen by the device user for text typed on the page.
[ADR 0043](adr/0043-bounded-local-programs.md)

### Explicit local workflow approvals

The second stage has two host-side effects with separate approvals.
Its untrusted surface includes CSV bytes, column selections, template edits,
picker result URIs and provider-controlled metadata. The reader accepts a
single task-selected document with byte, shape and type limits. Only parsed
explicit values enter the pure evaluator, with a local preview before any write.
URIs and grants stay with the foreground host. Display labels are bounded plain
text and grant ownership follows the picker token and provider authority.

A stale or reversed picker result, argument or destination swap, nested
work amplification and replay of consent are explicit negative cases. A
single-use approval captures the task owner, generation, step, verified
template and program, canonical inputs and exact document. Write approval also
binds the preview bytes. The host checks the JSON media type at selection and again after approval. The adapter verifies a non-truncating empty destination
before the first write. An uncertain write terminates the task and may leave an
empty or partial document. Provider synchronization is a separate trust
boundary disclosed at selection. Lock, settings, loss of owner, cancellation
and expiry drain pending approvals and discard late results. The program page
and the pure evaluator have only value inputs.
[ADR 0044](adr/0044-explicit-local-workflow-approvals.md)

### Approved target-app workflow

The fixed sequence uses the existing selected-app launch, device
window lease, approval surface and action validator. User-controlled marker
text is compared only with bounded visible non-editable text in a fresh
snapshot for the same target. Receiving a marker or opening the preview
does not authorize a scroll. A scroll approval binds the lease, window,
snapshot, action and direction. Target/window changes, screen lock,
service loss and policy changes supersede the outstanding approval. The
broker denies a second dispatch and gates the first downward scroll on
explicit approval, even under the autonomous setting for existing safe
actions. The local route requests no screenshot or model response. It stops
after one scroll and keeps the marker and result on device. Unknown dispatch
outcomes have no replay. [ADR 0045](adr/0045-approved-target-app-workflow.md)

## Internal search and panel expansion

Expression search uses an isolated local draft (64 UTF-16 units), full-pinyin or
English conversion, and no personalization or learning. Search keys and candidate
commands never reach the external editor. Selecting an expression still uses the
existing explicit insertion and privacy checks. A pending search retires old
presses, menu callbacks and accessibility actions before filtering starts.
Leaving search, ending or changing the editor, hiding or replacing the view,
changing settings/subtype/privacy, and
clearing personal data revoke draft work and remove queries. Delayed warm-up
callbacks cannot restore a closed draft. Mutable committed buffers are overwritten;
JVM composition/display strings remain subject to garbage collection. No draft is
saved, logged, sent to AI, or read from an editor/clipboard.

Panel expansion uses the existing IME window and bounded visible touch region.
It adds no overlay, permission or persisted setting. System bars/cutouts and current
parent constraints limit fullscreen handwriting; resizing retains the established
stroke invalidation rule. Candidate prefetch keeps six engine and six personal
pages at most, preserves ID checks, and clears retained personal pages on revision
or privacy changes. Device tests use public fixtures to verify real window growth,
internal search isolation, stale-session clearing, bounded drafts and scroll anchors.

## AI remote model discovery and protocol repair (2026-10-07)

The explicit provider-editor discovery action sends only the draft credential to
the user-entered HTTPS origin. Both saved network switches are required. It never
sends editor text, drafts, conversation history, attachments or stored model lists.
No background discovery, redirects or cross-origin credential forwarding exist.
Changing endpoint/key/model draft, dismissal, backgrounding, settings revocation
or clearing AI data cancels the operation and invalidates queued UI results.

Catalog data is untrusted: at most 512 Ki characters and 2,048 entries, strict
string identifiers of at most 128 characters, no control characters, deduplication,
no executable content or capability inference. Users explicitly select at most 32
models and save; unsuccessful discovery preserves manual choices. HTML success
pages and malformed/oversized catalogs fail closed. Non-streaming JSON generation
requires one completed text choice with a stop finish; partial/tool results remain
unavailable for insertion. Server error bodies are not read or displayed.

A request binds its configuration when queued and cannot acquire a replacement
provider's key later. Queue time consumes the absolute deadline. Cancellation
cannot silently discard other queued operations. Workbench configuration changes
revoke pending delivery, insertion and history writes. Tests cover HTML 200,
authentication failure, redirect rejection, bounded catalogs, cancelled/stale
UI callbacks, replacement credentials and late persistence.

The temporary live fixture is opt-in instrumentation only and receives credentials
through explicit runtime arguments. It uses public text, never persists keys or
responses, and prints only counts/pass categories. Host debugging infrastructure
and the user's temporary credential lifetime remain outside application storage.

The opt-in live settings acceptance fixture additionally exercises the actual
protected settings editor and encrypted save. Its temporary credential exists in
the normal encrypted configuration only during the test; a finally block restores
the original configuration. It requires an emulator without saved AI conversations,
uses public draft text and disabled history persistence, and captures no live
credential/response screenshot. It restores the prior keyboard and privacy settings.

Quick model selection exposes only the current provider's saved identifiers, never
credentials. It starts fresh context, cancels the old operation, rejects queued
UI/history delivery, and clears draft and attachment buffers. A model ID supplied
by the UI cannot select an unsaved model or inherit another model's capabilities.
Configuration/session revocation dismisses stale model menus. New chat is available
during generation and discards pending output without deleting saved conversations.
Tests cover unknown/restricted selections, default restoration, late completion,
new-chat history isolation and effective-model attachment capability checks.

Chat Completions streaming completion requires both a normal text stop and the DONE event. Mixed
tool/text chunks, content after stop, multiple choices and trailing JSON cannot
create a successful model probe or insertable answer. Bounded multiline SSE events
and usage-only chunks are accepted. Live follow-up tests assert a public word from
prior context, not merely a nonempty response.


## Explicit page references and selected history (2026-10-07)

The approved exception in ADR 0019 adds access to another application's visible
noneditable accessibility labels only after an explicit action in an eligible IME
session. The separate default-off preference and platform accessibility grant are
both required, as are AI/network enablement and existing editor privacy gates.
The system-bound service has no network, file storage, clipboard or editor-write
port. Node collection has no gesture, key-filter or scrolling capability. The
separately authorized screenshot amendment permits one user-triggered frame only;
the frame remains in memory, is passed to local OCR and is recycled after the OCR
callback. There is no automatic capture, upload or persistent image cache.

Protected assets include unselected page labels, transient selected references,
source window identity and the user's question. Malicious source applications may
expose misleading text, huge trees, duplicate blocks or instruction-like content.
Collection excludes nonmatching packages, invisible/editable/password and marked
sensitive subtrees before accessing node text, bounds traversal and selected text,
and does not expand to another window when source identity is uncertain. Blocks
under the keyboard or other higher windows are excluded. Text remains plain data.
Quotes cannot supply message roles, execute tools or change provider credentials;
prompt injection may still influence model output, so no automatic effects exist.

Platform node IPC and Android internals can temporarily hold additional data or
outlive application deadlines. API 33+ disables node caching and prefetch; older
platform copies and immutable JVM strings cannot be reliably zeroed. The app does
not inspect excluded node text, retain nodes after traversal, or persist raw page
references. App code releases snapshot/UI strings on cancellation or expiry. The
application timeout rejects late callbacks without spawning replacement workers.

The broker generation invalidates on settings/data clear, source window changes,
lock, disconnection, IME panel/session changes and chat/model changes. Source events
never read text or enumerate windows. Both window-state and window-set events revoke
review even if a source package/window ID is reused; the only exception is the
package-less bounds-only event emitted while the IME is resized. Unselected snapshots expire in
30 seconds. Generation validity is
checked synchronously before Send and Insert, preventing a queued revocation UI
callback from leaving an old result usable. Repeated capture cancels pending reads.
The source package and window ID remain local and are never sent or logged. Review
text is shown in the checklist only as a bounded preview; the complete snapshot
remains in the binding until explicit confirmation or expiry.
Imported references share the immutable JVM string limitation; temporary mutable
import buffers and attachment bytes are wiped on consumption or rejection. No raw
page or imported reference is added to the saved conversation format.

Context selection has its own revision so stale checkboxes cannot modify a later
conversation. Saved messages are separate from the selected request projection;
opening a saved conversation sends nothing and selects only the bounded recent
history by default so the user can continue it, with per-message review available.
Changing context revokes active output. Over-budget selections are rejected intact.
Only explicit submission sends checked references/history and the question.

Rename preserves conversation format 1; configuration format 4 is unchanged. Reads,
rename, delete and clear retain serialized storage and generation checks. Missing
or failed renames do not recreate deleted chats. Raw references are not persisted,
but ordinary saved questions/answers may include information from those references;
the UI discloses this retention distinction. Source sensitivity labeling and the
provider's retention policies remain outside the application's guarantees.

Tests use fixed public content from a separate-UID test Activity, which is absent
from the main APK. Unit tests cover bounds, cancellation, unchecked data, context
roles, stale revisions, failed rename and clear/delete races. Platform verification
covers actual node filtering, opt-in/disconnection, keyboard layout and draft
isolation. See the [historical page-reference validation](https://github.com/yixunfei/zero-fish-input/blob/379a463d8e5e2207815cd289c5c532d7211b99c2/docs/ai-page-context-validation.md).
Screenshot broker tests cover disabled policy, detached sources and generation
invalidation; full-page OCR accuracy remains unverified until a fixed public model
and its licence/hash are added.


## Second-round review controls (2026-10-08)

- Whole secure-clipboard deletion is an explicit Settings confirmation, available
  even while the feature is disabled. It requires no read grant, reads no plaintext,
  and deletes the body/index and their separate keys on a background worker. Old
  generations are invalidated before lock acquisition. Both deletions are attempted;
  failures block in-process access until retry and are surfaced without contents.
  Revoked paste consent is cancelled on the main thread independently of the
  storage result. The delayed cleanup leaves any newer-generation consent alone.
  Disabling the feature preserves encrypted data; personalization clear does not
  broaden its documented scope. Deletion-pending state is still process-local,
  and physical flash erasure is not guaranteed. See ADR 0002.
- Pending management additions expire after 30 seconds; a scheduled callback wipes
  waiting buffers and cancels authentication. Monotonic deadline checks also reject
  late callbacks/workers if UI timer delivery is delayed. A running worker owns its
  buffer until finally cleanup and checks cancellation before persistence. Immutable
  temporary label/JSON strings remain a documented JVM limitation.
- Package loading fails as a whole on missing, unreadable, truncated, over-budget,
  malformed UTF-8 or hash-mismatched dictionary files, including after an earlier
  valid file. ZIP entry type metadata is explicitly checked; symlinks, devices,
  sockets and FIFOs cannot enter staging. Existing path, size, hash and atomic
  replacement checks remain. Central-directory bounds reject ZIP64 and multi-disk
  archives; no dependency or executable-content exception is introduced.
- A corrupt enablement file cannot default newly installed packages to enabled.
  A last known valid in-memory state may still be used for known package keys.
- Invalid current page capture releases loading/review immediately; stale captures
  cannot clear newer requests. Service unbind releases its screen-off receiver.
  Context reference labels default to bounded previews and explicit full preview
  is closed on pane exit and panel reset. Focus revalidation also recycles its
  temporary root node. Controller strings and older Android node-cache copies
  cannot be reliably zeroed; no claim of complete heap wiping is made.

Negative tests cover deletion failures and retries, old generations, draft expiry,
malformed/changed/missing package payloads, ZIP special types and corrupt enablement,
storage errors and delayed page delivery. Platform results and remaining physical
acceptance are recorded in the [historical review validation](https://github.com/yixunfei/zero-fish-input/blob/379a463d8e5e2207815cd289c5c532d7211b99c2/docs/review-round2-validation.md).

Conversation-storage failure reports only a fixed message or list error state;
it cannot erase a valid completed answer. This does not extend result lifetime:
editor/context/configuration/data revocation still rejects insertion and delayed
storage callbacks, including failure notifications. Editing keeps revoking queued
work even when the output is already empty and no redraw is required. The page
entry consults the broker's current availability policy without reading nodes;
restricted sessions still return before settings navigation or capture.

## Optional resources (ADR 0021)

An explicitly fetched repository catalog and GitHub Release archives are new public
data inputs. HTTPS alone does not validate data: supported IDs, exact file sets,
format version, allowed license identifiers, declared byte limits and archive/file
SHA-256 checks precede atomic publication. Extraction uses hash filenames, never
archive paths. Unknown/duplicate entries and interrupted downloads reject the
transaction. Source-repository compromise remains a supply-chain risk requiring
review and fixed content versions. Models execute only through bundled readers;
no remote code/native libraries are accepted. Public-resource leases protect active
readers from deletion. Handwriting generations reject results after a resource
change; Rime switches only without live editor engines. Reviewed Emoji artwork is
bundled and hash-checked with the catalog. These operations cannot
read private input, clipboard or learned vocabulary. Network tests and corrupted
archive/cancellation/removal tests cover the boundary.

The resource catalog validates its format version and byte counts as exact JSON
numbers before checking their ranges. Fractional values and quoted numbers fail
validation. Imported language-pack toggles compare the displayed manifest with
the verified installed manifest under the installer lock before changing state.
An old settings row cannot select a replacement or open its removal dialog
solely because the key and version still match. The activity also rejects
late confirmations from dismissed or superseded dialogs. The worker checks
the displayed manifest under the installer lock before removing any files.

Registry writes confirm the atomic rename before emitting a revision or
collecting blobs. A malformed resource registry makes all packs unavailable
until the user explicitly enables a bundled pack or reinstalls verified data.
Unknown pack IDs and unexpected fields in a resource selection row count as
damage. The disabled view of a damaged registry cannot authorize removal or
file cleanup. A verified recovery install defers collection to a later mutation
with a readable registry. If a publication callback installs another version,
the earlier operation cannot delete files using its superseded list.
An unreadable registry or invalid backup path cannot select first-use defaults.
Optional resource readers disable access while storage is unavailable. Only
confirmed absence of both committed file and backup permits first-use defaults.
Strict UTF-8 and JSON parsing rejects trailing documents and duplicate keys.
Installed dictionary flags must be booleans and sizes and counts must be exact
integers. Invalid records cannot authorize deletion of dictionary files.
Offline dictionary restoration checks both registries before changing either.
A failed selection write aborts the staged download list and skips cleanup.
The two files commit separately. A crash or failed final rename can leave the
new table selection with the previous download list. The replacement files
remain available for another explicit restore in that case.
Language-pack imports reject zero-progress reads and invalid byte counts.
The picker stream and ZIP must close successfully before activation.
Copying and extraction check interruption between reads and the installer
checks again before replacing the directory. An in-flight provider read may
still block until the provider returns. A failed import never retries itself.
Language-pack recovery restores a moved prior version if activation was
interrupted, revalidates it on scan, and discards orphaned staging data.
After activation, a failed backup cleanup can leave an older dictionary
beside the active one. Moving the active directory again could make that
backup look like an interrupted activation, even after a successful removal.
The installer keeps the active directory in place and rejects removal or
replacement of that exact ID and version until cleanup succeeds. Discovery
and operations on unrelated versions remain available.
Imported display names reject controls and directional formatting.
An incomplete directory listing aborts language-pack recovery and discovery.
After a committed removal, failure to delete the staged files must not
keep the old engine registered. Recovery retries cleanup and reserves the
affected version to prevent a later enablement entry from restoring the
discarded files. When an old staging name could also identify a replacement
backup, recovery checks the manifest and moves a confirmed removal to an
unambiguous name before deleting any files. An unreadable owner or a naming
conflict stops recovery.
Cancellation during discovery also prevents publishing new registrations or
changing the selected pack. Only the previously verified in-memory engines
remain available until a successful refresh. A completed scan still excludes
missing packs and packs that fail manifest or payload checks.

## Compressed tables and Mini downloads (ADR 0022)

XZ decoder memory is bounded to 16 MiB, each output to 50 MB, and original and
compressed hashes/lengths are verified. Concatenated streams, trailing bytes,
interruption and malformed streams reject the unpublished generation. Original
core table hashes are rechecked before activation; no dictionary weights change.
Mini downloads reuse explicit GitHub HTTPS, size/hash checks and atomic storage.
Mini and handwriting graph hashes are app-pinned to the reduced native kernel
contract. Resource revisions reject queued rankings and release/recreate the
scorer on its owner worker. Native code remains bundled; compressed APK libraries
are extracted by Android, not a custom loader. Negative tests cover decoder bounds,
corruption, cancellation, graph rejection, missing-model retry and stale results.

## Reviewed default Rime build artifacts (ADR 0027)

Prebuilt table/prism/reverse data is generated from locked public sources using
the pinned host librime deployer. Its manifest binds exact source/generation
identity, normalized schema and primary dictionary header bytes, grammar absence,
runtime version/commit, formats, lengths and hashes. These are data caches, not a
new dictionary source or executable/native loader. The app retains all source
tables and has no new network or personal-data input.

Only the exact managed/no-grammar default generation uses this path. Bounded XZ
reads, archive/original SHA-256 checks, format validation and unpublished staging
precede atomic activation. Native maintenance, session creation and fixed public
conversion still precede `READY`. Corruption can cause bounded redeployment,
source recompilation or readiness failure with the existing fallback; a marker
alone is not proof of conversion. Custom generations retain their compiled data
and do not use the default artifact hashes. Archive cache cleanup is limited to
canonical app-owned base/shared `prebuilt` directories after native conversion;
it does not search or delete user-generation content. Compromise of the
APK/build toolchain remains a supply-chain review boundary; asset hashes are not
an authenticity mechanism against a fully modified installed package.

Requested default reuse still verifies all three installed files by length and
SHA-256. After a failed deployment, a runtime without the prior in-process
generation verifies the persisted default fallback again before native recovery.
The receipt becomes current after native conversion. A marked default file with
a same-length byte change fails the fallback check even when the new request
cannot deploy.

The build gate's manifest and archive checks remain active with `python -O` or
`PYTHONOPTIMIZE`; they do not rely on removable assertions. Negative tests reject
an unreviewed runtime commit and an archive hash mismatch in optimized mode.
Loss of the entire default shared build directory invalidates the cache even
when `.installed` survives. Recovery redeploys reviewed assets before native
verification and preserves the user-generation boundary.

## Review hardening (2026-10-10)

- A compromised generated runtime AAR plus a matching generated verification stamp
  cannot redefine expected hashes. Source-controlled `runtime.lock.json` pins AAR,
  source/config and all ABI runtime/JNI hashes. Gradle checks the actual variant;
  APK checks reject changed, missing, mismatched or unsupported runtime libraries.
  Repository/lock or trusted toolchain compromise still requires separate review;
  this is not a claim of arbitrary-host reproducible builds or protection from a
  fully compromised build machine.
- Public catalog URLs are checked on parsing and again on resolution/download.
  HTTPS host/userinfo/fragment/port restrictions apply to GitHub asset URLs too.
  Negative fixtures cover each disallowed address; no download whitelist is widened.
- Index I/O/decryption failure is reported with fixed UI text, without body/label
  access or automatic authentication. Transient failure is not cached as empty;
  later refresh may recover. Authenticated management validates and repairs missing,
  corrupt or mismatched index data only when needed. Body load and one-use grant
  checks still precede repair, and the deletion generation is rechecked after index
  I/O. Tests cover consumed grants, failed writes, transient failures, clear during
  repair and clearing returned byte buffers. The global vault lock remains in place.
- Replacing an AI test dialog explicitly cancels the prior request. A delayed
  dismiss callback is bound to its own window and cannot cancel a newer request;
  stale probe results cannot enable its replacement's retry button or update status.

## Dictionary management and local edits

Local dictionary names, terms, readings, weights and tombstones are personal data.
They use a dedicated AES-GCM/Keystore store in noBackupFilesDir, separate from public
originals and user phrase keys. They never enter native YAML, public receipts,
network requests or logs. Private editors and disabled personalization bypass all
overlay reads; dictionary disable/delete excludes its overrides. Secure editor UI
disables saved text, autofill and content capture, clears stopped forms and revokes
stale callbacks. Global clear deletes file/key and generation-checks queued saves.
Forms bind their deletion generation before editing or renaming, not when Save
is clicked. Even if the UI revocation notification is delayed, an old form cannot
adopt the new generation and recreate reset edits. The device regression delays
that notification and verifies rejection at persistence. Search cancellation is
checked before private reads and opening public originals; retained overrides
stay manageable even if their upstream original disappears after redownload.
Malformed, truncated, duplicate, oversized or unauthenticated edit data fails closed.

Cancellation can arrive while the encrypted edit file is being staged. The
last check before publication covers the originating management task, thread
interruption and the edit generation. A rejected write discards the staged
file without notifying observers of a change. Reads check for pending resets
and clears before and after loading so older rows cannot be returned under a
new deletion generation. Failed global deletion blocks access until a
successful retry.

Two open forms can share a deletion generation. A local edit must still
match the displayed row, including weight and deletion state, before it
can be changed or undone. Creating a local edit cannot displace an existing
one. A rename checks the displayed local name, including its absence when
the list showed the public title. A conflict leaves the encrypted file
untouched and the page offers a reload.

A queued selection can outlive a change to a replacement under the same original
dictionary key. The worker discards the selection if the current display text or
reading differs. The selection ID stays in memory and must never be logged.

Management worker exceptions and executor rejection produce localized,
content-free failure states rather than empty lists or raw exception strings.
The reload action reads the list only: uncertain writes, deletes, imports and
downloads require another explicit user action. Private clipboard failures hide
all old metadata, and reload obtains a new one-use authentication grant; an old
grant is never retained for retry. Page cancellation revokes queued work and
posted callbacks. Personal phrase rows/drafts are scrubbed on stop, and retired
phrase/expression bindings reject stale clicks. A pending list diff cannot
rebind a withdrawn phrase. Android can deliver a posted click to a replacement
listener, so both management lists cancel queued clicks and pressed state
before reusing a row for another entry. The public association scene
fixtures and before reports contain synthetic public samples only and remain in
test resources. No personal format, permission or network boundary is extended.

An open phrase dialog can outlive an edit or a learning update to the same ID.
The repository compares the displayed row with the current row while holding
the write lock. A stale edit cannot restore an older weight, and an earlier
deletion confirmation cannot remove a changed phrase. Reload performs no write.

A settings page can stop after an encrypted phrase change commits and before
the UI receives the result. The repository signals the committed change directly
to the application. This revokes earlier learning confirmations and invalidates
the cached phrase pages and frequency lookup independently of page lifetime.
Failed writes and stale removal requests cannot announce a successful change.

Redownload retains encrypted edits and enabled state. Bundled restore uses verified
APK data; remote replacement requires the locked archive hash before selecting one
bounded data entry. Archive paths never become output paths. Download cancellation,
wrong hashes and parse failures retain published originals. Native activation remains
separate and preserves a last verified deployment on failure. The base character
table cannot be disabled/deleted; original APK bytes cannot be physically erased.
Same-text/same-reading candidates lack source provenance and are suppressed together.
Native canonical readings cover corrected spellings; deleting one entry does not
remove other synthesized phrases containing that word.
See [ADR 0023](adr/0023-dictionary-management.md) and the negative/platform tests.

## Explicit AI protocols (2026-10-14)

Anthropic stream block numbers must be integer JSON values in sequence.
Strings, fractional values and oversized numbers cannot select a block via
coercion. Chat streams share the ordinary JSON error check. An absent or
null error permits further validation, and a non-null error aborts the stream.

Protocol confusion can send a correct credential to the wrong same-origin route
or misreport catalog failure as model failure. Explicit protocol selection and
matching endpoint validation prevent route concatenation across formats. Editing
protocol or streaming cancels the editor's pending tests/discovery; the captured
configuration also rejects queued work after a protocol change. No automatic
fallback or redirect forwards a credential or repeats user content.

Responses disables remote response storage and uses no server conversation state.
Only selected local history, references and attachments enter the request. Protocol
media constraints supplement the model capability gate. New parsers bound framing,
JSON, output and deadline; malformed, incomplete, tool and mismatched final output
cannot become insertable. Error bodies remain unread. Actual vendor retention and
credential validity are outside the app's control.

The approved format-5 reset deletes only the old AI configuration file/key.
Conversation keys and content are not touched. Failed purge blocks reads/writes;
unknown protocols, missing required fields and unknown formats fail closed.
Negative tests cover reset failure, protocol switching, schema mismatch, truncation,
redirect rejection, oversized events, cancellation and separate catalog/generation
404 status. See [ADR 0024](adr/0024-ai-provider-protocols.md).

## Review hardening (2026-10-18)

- Vault writes stage the body-free index, then atomically commit the body. Failed
  precommit work rolls back without crossing a newer deletion generation; failed
  body rollback blocks access. Tests cover index/body failures, cancellation around
  commit, rollback failure and concurrent clear. Process death can leave stale
  body-free metadata; authenticated reconciliation remains necessary. This does
  not provide a crash-atomic transaction across the two files.
- User lexicon and emoji decoding use bounded readers over wipeable buffers rather
  than an immutable whole-file plaintext String. Individual parsed model strings
  still cannot be reliably erased by the JVM. Keystore provider failure propagates
  instead of being mistaken for key absence. Capacity and cancellation are distinct
  from storage failure; saved AI conversations are not silently evicted at capacity.
- AI requests apply actual editor privacy at submission; the no-suggestions text
  exception retains its independent draft and disabled personalization. Inbox claims
  consume data only on acceptance. JSON depth is capped at 32 before recursive
  parsing; malformed/deep responses terminate without insertable output. Queue and
  deadline exhaustion report capacity. Negative tests cover policy, rejected claims,
  malformed streams and token-budget bounds; real endpoints remain unverified.
- Cancelled clipboard management authentication clears metadata and closes the page.
  Bounded cleanup reserves a slot after obsolete queued work is cancelled. Settings
  deletion results survive Activity recreation only while the process survives.
  Platform editor exceptions invalidate uncertain editing context and do not replay
  a mutation that may already have reached the target editor.
- Public resource cache entries are bounded, process-local and established only
  after full digest checks. Reuse requires matching dev/ino/size/mtime/ctime; without
  this metadata every acquisition is hashed. Cold reads and unsupported filesystems
  retain the original cost. Mutation/identity/unsupported-metadata tests check this
  boundary. Language-pack indices use linear space and corrupt enablement fails closed.
- Privacy gates inspect Debug/Release merged manifests, backup exclusions, exported
  components and permissions, and reject unknown qualified privacy-resource overrides
  or accessibility key filtering. Negative fixtures accompany these checks. Source
  archive reuse verifies archive and tree contents. Wrapper and Linux publication
  wheels are hash-pinned; publication checks reviewed main ancestry and separates
  read-only builds from write-authorized uploads. CI execution/publication and a
  compromised trusted host remain outside local verification.

### Provider form and invisible routes (2026-10-15)

Pasted zero-width or bidirectional format characters can make a route look like
`/v1` while requesting a different path. `AiEndpoint` rejects Unicode format
characters before I/O, in addition to control characters and encoded path
ambiguity. It does not silently remove hidden characters or retry another route.
Leading/trailing ordinary whitespace, including a nonbreaking space, retains its
existing normalization. New providers require an explicitly entered destination;
credentials are never sent to a prefilled default service.

Material field labels and errors are separate from password text. Fields and
choice values remain excluded from saved state, autofill and content capture by
the protected form owner. No plaintext persistence, new permission or configuration
reset is introduced. Negative regressions cover invisible paths, catalog 404,
edited credentials, protocol changes and stale results. Live catalog acceptance
now requires a successful parsed list containing the requested model separately
from successful generation; a passing generation cannot conceal failed discovery.

## Standalone AI launcher and chat (2026-11-01)

ADR 0030 adds roles and memory as protected AI assets. Shared memory requires
explicit per-item sharing and selection; role-scoped items cannot cross roles.
Structured preferences cannot become protocol system messages or tool authority.
All selected text shares the existing context limit. The atomic library uses a
separate Keystore alias, strict bounded parsing and no plaintext cache. Revision
checks reject stale edits; data clear revokes queued operations and deletes the
file/key; failed deletion blocks access until retry. Review surfaces disable
state saving, autofill and content capture and use secure windows. No automatic
memory learning or new editor/clipboard/network access is introduced.

The new public launcher is a content-free gateway (ADR 0029). Only MAIN with
exactly LAUNCHER and no data/MIME type is accepted. Incoming extras, ClipData,
commands and URI grants are not inspected or forwarded. The private chat and
device task components cannot be externally started. Opening/reopening never
starts a request, enables a setting or replays a device action. Privacy checks
validate the exact gateway filter and the private chat's export/recents flags;
negative scanner cases mutate these boundaries.

Standalone chat is an explicit draft source, with no fabricated editor identity
and no personalization grant. It retains the existing default-off network/history
settings and fails closed on learning-off, incognito, lock, configuration change,
backgrounding and data revocation. Its independent request coordinator prevents
IME cancellation from substituting for its lifecycle. FLAG_SECURE, disabled
autofill/content capture and empty saved state protect transient content. History
uses the existing encrypted repository and reviewed bounded context.

Launcher visibility is limited to MAIN/LAUNCHER activities; local choices are
bounded and filtered by the existing target policy. No inventory is uploaded.
The pending-start guard is single-use, checks elapsed realtime before dispatch
and binds configuration/policy/data generation. A late timer or configuration
callback cannot restart an expired/cancelled request with new credentials.
Stop works without a retained Activity-owned handle. Foreground task revocation
and the existing approval overlay still apply, including Stage 6 one-use consent.

## AI device agent boundary (2026-10-19)

Tool argument strings pass through the same JSON nesting limit as provider
responses before recursive parsing. Editable nodes with non-text input types
are protected in both snapshot collection and live action validation.

The accepted 2026-11-01 interaction follow-up adds a bounded memory-only queue
to ordinary standalone chat. Pending text is user-authored, never persisted as
drafts or copied from an editor/clipboard. Four pending messages share the existing
input-character budget. Editing retrieves and removes an item, and refuses to
overwrite an existing draft. Interrupt cancels the old generation before sending
the replacement. Posted continuation is revoked on leave/lock, settings/model/
context changes, data deletion, failure or explicit stop; configuration and data
generation are revalidated before dispatch. Optional persistence must settle
before the next request, so request cancellation cannot silently skip that save.
After a request failure or explicit stop, recovery can hold the active prompt
and four unsent messages in memory. Only a fresh user action can dispatch a
recovered item. Recovery checks focus, current configuration, unlocked state
and AI data generation before returning text. Screen-off and host exit clear it.
A save failure exposes only unsent items for recovery.
No queue, steering or automatic retry is added to device actions.

Capability discovery reads configuration/permission/feature metadata only, never
notifications, files, contacts or other protected category data. Viewing the
overview or choosing an example cannot enable a tool or start a task. Search is
limited to the existing local launcher selection. Expandable task rows retain
the existing bounded transient presentation lifetime, and never restore approvals
or make claims that cancellation rolled back already dispatched operations.

The device agent is an explicit side-load/private-distribution capability. It is
disabled by default and requires an in-app disclosure, a selected target package,
an application policy, and Android accessibility authorization. Authorization
alone does not capture a screen or run an action. The operation service is
separate from the read-only page-reference service and is protected by
`BIND_ACCESSIBILITY_SERVICE`.

Missing action-category preferences grant no observation or action categories.
Opening settings and enabling the agent do not write implicit grants. Existing
explicit empty, subset and full selections are preserved; unknown stored names
grant nothing. Regression tests cover fresh preferences, enabling without a
category choice, reload and unknown values. Swipe coordinates use bounded
shared validation at the final platform entrance and non-throwing parsing at
the use site; missing, non-integer, overflowing and out-of-range values are
rejected before dispatch.

The model sees only the independent device-task draft, a bounded snapshot of the
current focused window, and redacted action results. The snapshot is limited to
512 nodes, 32 levels and 512 characters per element text; the task, model rounds,
actions, tool results and wall time are bounded. Snapshot/package/window/session
generation checks run before every action. Events, lock screen, service loss,
foreground-app changes, setting changes, cancellation and timeout revoke pending
work. Accessibility cache is disabled where supported and nodes are recycled
inside the service boundary. Idle events retain only bounded window ID and
package metadata in memory. Task start and action validation still resolve the
live window. Revocation during the initial window lookup prevents lease creation.
An observation tied to an old lease cannot revoke a new lease.
The IME ignores outcomes for a retired handle or draft session. A newly
attached timeline receives only the bounded replay for prior events. A queued
answer, approval prompt or action result cannot cross that registration boundary.
Visible leaf text and notification title/text are
screened for credential nouns before entering the model request; an incomplete
snapshot cannot drive coordinate swipes. A locally denied action is returned as a
bounded rejected turn without executing, while authority loss or a stale snapshot
still terminates the task. SMS, call-log, contact and calendar queries share an
operation-owned cancellation signal on the separate bounded Stage 6 executor;
the signal remains registered until all cursors are consumed. Cancellation
blocks later lookups and suppresses stale results. A provider that ignores the
signal, or an Android write/send/dial API without cancellation support, can still
occupy that worker until it returns. Invalidation does not roll back a dispatched
write, and uncertain writes are never automatically retried. Sensor cancellation
wakes capture waits and clears transient bytes; platform startup and cleanup
latency still require physical-device acceptance.

Contact names mean full display names. Renaming clears obsolete structured and
phonetic components, without changing phone or email records. Mutation of an
aggregate with multiple raw contacts is rejected before writing, so account
selection cannot silently expand the approved target. Platform regression tests
cover cooperative query cancellation, no fallback write after invalidation,
exact-name lookup after rename, and unchanged multi-raw records after rejection.

The static catalog has only waiting, navigation, pointer, and non-sensitive text
editor actions. The local evaluator blocks the ZeroInput package, Android/system
settings, permission controller and package installer, even in full-support scope.
Input text requires an editable, enabled, visible element and rejects password,
platform-sensitive and conservative label matches such as password, PIN, payment,
OTP and verification code. The service rechecks the live node before performing
the action. Unknown tools, unknown arguments, missing arguments, duplicate call
IDs and stale snapshots are rejected by the protocol/policy layer.

The provider reuses the sole existing HTTPS transport and supports only the
already selected Chat Completions, Responses, or Anthropic Messages protocol.
There is no new WebView, MCP endpoint, telemetry, shell, root, ADB, Shizuku,
clipboard, payment, install or permission-grant path. Device-agent history is
not persisted by default. The screenshot switch is a separately stored
capability gate, and the standalone device-task page requires a fresh per-task
confirmation. On API 30 and above the service may capture one bounded JPEG
while the task token, target window and unlock checks remain valid; the provider
codec sends it only as a native image part, never stores it, and clears the
bytes when the snapshot or task is invalidated. Unsupported, oversized or
expired captures fail closed.

The AI panel and standalone Activity use separate task drafts. The Activity owns
only rendering and reattaches to the coordinator's bounded in-memory timeline
after recreation. It may remain behind the selected target app while that app
stays foreground; changing away from the target app revokes the task. Android 16
emulator tests exercise the public fixture, snapshot redaction, screenshot bounds,
one-use approval/click, screen-off, foreground switching and service revocation.
Physical-device behavior, Activity recreation and live-provider acceptance remain
separate and are not implied by unit, privacy or lint checks. See [ADR 0025](adr/0025-ai-device-agent-boundary.md)
and [the implementation plan](https://github.com/yixunfei/zero-fish-input/blob/379a463d8e5e2207815cd289c5c532d7211b99c2/docs/ai-device-agent-plan.md).

### Stage 6 direct-capability boundary

Android runtime permission requests originate from an explicit operation in
agent settings. The AI master switch, agent policy and selected capability are
checked again before launching the system prompt. Entering the IME or AI panel
and dismissing the disclosure cannot authorize a request. Android may retain
previously granted permissions; execution still needs the task approval.

Record-query cancellation is propagated to Android providers using a single
signal per operation. Tests cover cancellation during a blocked provider read,
worker reuse, cancellation before access and signal release after completion.
A provider that ignores cancellation, or an already dispatched write/send/dial
without a cancellation API, can still block or complete after task invalidation.
No rollback is promised and no automatic retry is made; old results remain
subject to generation checks. Sensor cancellation wakes capture waits and clears
the transient image buffer; OS initialization/cleanup latency remains a device
acceptance item. Contact renaming replaces the full name rather than retaining
old surname/phonetic components. Multi-raw aggregates fail closed before update
or deletion, with an explicit unsupported-target result.

Stage 6 is implemented as independent, default-off capabilities. Each operation
requires the stage 6 disclosure, category switch, explicit task target,
foreground and unlock checks, the relevant Android runtime/special permission,
and a fresh one-use approval. `DeviceStage6Controller` owns the short-lived
grant and generation checks; the model cannot supply a grant or an Android API.

The current direct limits are: at most five active notifications for one named
package; one user-selected content URI for bounded read/delete; four
non-security `Settings.System` keys; one in-memory camera JPEG or one-second
microphone WAV; one addressed SMS/call-log read or one send/dial action; and
fixed single-contact/calendar operations. Notification access is provided by a
system-bound listener and retains no history. Selected URI metadata is held only
for the task and the URI is not sent as a model argument. Sensor and provider
bytes are cleared on task end, cancellation, invalidation, failed delivery and
provider attachment-budget rejection. Existing provider requests cap all
attachments at 1 MB total.

The user-visible approval names the capability, operation, target and bounded
fields. The result may be sent to the configured AI provider only after that
approval; provider retention is outside ZeroInput's control. Screen recording,
background notification rules, bulk provider scans, arbitrary file management,
clipboard access, payment, installation and system-security changes remain
excluded. See [ADR 0026](adr/0026-ai-device-agent-stage6-minimal-capabilities.md).

Telephone targets accept only a conventional number with 3–15 digits and an
optional leading `+`; `*`/`#` service strings (including USSD codes) and invalid
characters or plus placement are rejected before any SMS or dial operation. Stage 6 action approval
is bound to the captured snapshot token, so a changed scene cannot consume an old
approval. Approval/status overlays set `FLAG_SECURE` to exclude their target and
operation details from ordinary screen capture.

SMS dispatch accepts one platform-sized message for the approved recipient.
Bodies requiring multiple SMS segments are rejected before dispatch. Rejection
callbacks run after releasing the stage 6 controller's lock.

The personal suggestion manager uses `FLAG_SECURE`, disables autofill/content capture and saved field state, and returns at most 50 rows per worker query. Pinyin matching loads only the verified public character dictionary, with bounded reading alternatives; private words and search strings are never persisted outside the existing encrypted lexicon. Queries may inspect at most the repository's 20,000 terms off the input thread. Editing/deleting invalidates queued learning, preserves repository generation checks, and rejects duplicate identities, invalid weights and deleted edit targets. Worker callbacks use immutable form values rather than reading Views. Personalization notifications contain no phrase data; the IME checks captured session identity and reevaluates privacy before refreshing. Hidden association rounds cannot be resurrected. Implicit commit learning is opt-in and disabled for restricted editors; rejected editor commits never learn.

The phrase manager can stay visible while a different window clears personal
data. Both the change notification and a returning search check the clear
generation. A revoked page drops its query, unsaved form, row actions and
transfer confirmations. Failed deletion keeps the list unavailable. A reload
can read the current page but cannot replay an interrupted document write.

The keyboard may still show a personal row while a change notification waits
on the main thread. The queued store revokes old page revisions on clearing
or replacement, even if a new preload finishes before the tap. Explicit taps
and implicit acceptance check the revision before editor dispatch. A revoked
choice stops the edit, including any attached symbol, and skips usage recording.
The check cannot retract text already dispatched to an editor.

Personal-frequency priority survives native-route deduplication: model requests
and winner delivery both reject rounds with an active personal priority. The
marker is recalculated from the permitted bounded snapshot and cleared on privacy
revocation or composition reset. Overlay reranking retains the existing worker,
query limits, tombstones and disabled-dictionary filters; it grants no new private
read or write access. Regression cases cover threshold changes, late model results,
restricted editors, empty queries and removed dictionary selection routes.

## Interaction repair review (2026-10-30)

The prominent private-copy toolbar button grants no new read authority. It uses
the existing bounded selection reader, session/connection/settings generations,
non-sensitive editor gate and authenticated save confirmation. Incognito remains
compatible with explicit private import but never enables personal learning.

Private temporary input accepts only keys directed to the eligible keyboard
draft, with an empty personalization port and a screenshot-protected IME window.
Ordinary text, chat and search fields can use the isolated draft with predictions disabled or with app-supplied completions. The keyboard shortcut for system clipboard import continues to exclude completion and filter fields. Incognito and the no-personalized-learning flag still
prevent opening the draft.
The secure IME shows the current composition and candidates while editing.
The default draft display masks every committed character, including one- and
two-character drafts; it does not expose a recent suffix. Explicit reveal lasts for the current draft and resets on close.
Caret editing uses only the isolated buffer. Masked prefix taps are rejected;
revealing text explicitly enables positioning there. Masking again hides a caret
inside the prefix. Views carry display offsets and revisions, and retire gestures
on every render, including equal revisions from different draft owners. Closed
or restarted drafts reject old requests. Rejected caret requests cannot
interrupt preedit transfer or submission, cancel chat output or renew the
steganography workspace's activity deadline. A hidden secret field rejects
requests from its earlier visible state. Teardown releases only the previous
session's controller and queued results. A restart interrupted by a callback
cannot reopen a closed draft or overwrite a newer preedit.
A synchronous edit during rendering
can replace the contents of an open draft. The interrupted submission cannot
return that replacement as a string or character array, and a pending caret
move cannot reposition into newly masked text. Busy private views cannot emit caret
requests. A held Backspace could resume deleting when a failed save restores
editing. A queued reveal or submit tap could also affect a replacement draft.
The keyboard cancels held keys and pending taps when saving starts, editing
resumes or the panel closes. Backspace clears vacated buffer units after
preserving the suffix.
Deletion examines the bounded local prefix without cutting a surrogate or long
grapheme at an artificial lookbehind boundary. Local caret and deletion checks
read the buffer through synchronous iterators without making an immutable
draft copy. A middle edit can join characters across the caret. Positioning
after the resulting grapheme prevents a second Backspace from splitting it.
These checks read no external editor data.
Device regressions cover mask/reveal, busy and stale touches, replacement drafts,
grapheme boundaries and capacity failure. See
[ADR 0037](adr/0037-isolated-draft-caret.md).
Private candidates skip automatic accessibility announcements.
The shared draft and candidate area above the keys excludes saved view state,
autofill and content capture. Steganography moves the existing field view and
keeps its field-specific masking, accessibility and gesture handling. The
appearance preview uses public sample content and has no draft controller.
Locking, switching editors, leaving the panel or changing settings retires the
buffer and cancels pending writes. The draft never reads the external editor,
clipboard or AI data. Only the authenticated default setting and explicit finish
enable an append. The vault encrypts a new item without loading any existing
body and checks consent, request and deletion generation at commit. Private
paste still requires its own authentication and current-editor confirmation.
Pending draft writes and direct editor submission require an interactive,
unlocked device at commit. The authenticated toggle result is discarded if the
device has locked or stopped being interactive.
The encrypted draft is staged before publication on every supported API level.
Appending fails closed while the legacy clipboard index needs authenticated
repair or while existing draft files lack their original key.
Submit only follows the editor connection checks and bypasses the vault.
Resetting an editor while opening a draft can synchronously start another
session. The original open checks its revision before initializing the buffer.
An editor callback cannot submit the same draft again during a write or close
a replacement on the same keyboard view. A rejected direct submission retains
the original draft for explicit retry. A rejected submission after a successful
save leaves the encrypted copy available through normal authenticated access.
While a system prompt is authenticating, hardware keys are delegated to Android
so the retiring IME binding cannot route credentials as editor input.
See [ADR 0036](adr/0036-private-temporary-input.md).

Shape lookup processes public index data offline. The typed query only exists
for the active panel and is never used for learning. Stale results are dropped
on close or query change. Only a currently displayed choice may be committed
after revalidating the current editor. A synchronous editor callback could
repeat a selection or close a new query. Nested selections are blocked until
the write returns. An accepted write can close only the original result list
while the selected cell is still visible in the same editor session.

Deletion style metadata comes only from the existing 64-unit cursor-local read.
Formatting spans and plain bracketed text cannot authorize larger deletion. A
possible textual label delegates one Delete gesture to its host. Explicit
rejection of that gesture permits a one-character fallback. Null, empty and
oversized results delegate one Delete gesture without inspecting characters
or retrying a rejected key. The same no-retry rule applies when the proposed
boundary splits a surrogate pair or the visible suffix lacks its base character.
An editor reply longer than the acknowledged cursor offset is rejected before
copying the text. A clipped joiner with no preceding base cannot authorize
deletion of just the final pictograph of a compound emoji.
A replacement span that starts inside a grapheme or a bundled emoji sequence
cannot authorize partial deletion. The same applies if a clipped run of
regional indicators leaves flag pairing unknown at the start of the span.
An overlapping replacement or a combining mark following a replacement can
also put the deletion boundary inside an earlier icon. The keyboard checks
that boundary in the same cursor window. It never expands deletion to include
the earlier icon. In these cases the editor receives one Delete gesture
without a guessed retry.
For ordinary text, a clipped flag run cannot authorize deleting two indicators
even when a combining mark follows the last one. The check uses the same
bounded cursor response and does not request more text.
A host can truncate even a short result. A replacement
span at its left edge requires a window shorter than the limit and an acknowledged
cursor position equal to its length before it can expand deletion. No cursor
text or span is cached, learned, logged, persisted or transmitted. Host editors
may omit spans or ignore key events, so universal custom-label deletion cannot
be guaranteed.

A connection change, a reported cursor move or a new edit during invalidation,
reading or boundary calculation cancels the pending deletion. Returning to
the previous cursor position does not restore the old request. A rejected
operation cannot authorize a fallback Delete or Enter after such a change.
An uncertain edit or an exception during text or span access ends the old
gesture while preserving any newer edit's confirmation.
An editor can report a new selection or start another edit while handling
Delete or Enter. If the matching key up throws, only the original edit can
lose its cursor prediction. The IME never retries that key or treats the
exception as a receipt for the newer commit.

A delayed commit callback can report the same cursor as a later request to
clear a composing region. Even a short cursor-local read can then fit the
stale offset and cause Android to delete text before the region. When the
origin is lost or those callbacks are indistinguishable, a bounded count of
earlier edits keeps Backspace on the host's Delete path without a read or
length fallback. A long burst of preedit updates can evict an earlier
commit before its callback arrives. Both known and unknown initial cursor
positions use a saturating counter to account for these evictions. It
carries no text or offsets and grants no selection or reconversion access.
Coalesced callbacks can extend host handling until the next unambiguous update.

Dictionary replacement learning rejects disabled/removed entries and respects
the existing learning flag and queued-write generations. Tests cover persistence,
unchanged public weights, disabled learning and stale selection IDs. Existing
queue/privacy/clear regressions continue to apply; no format, permission or
authentication change is introduced.

## Audit controls and residual limits (2026-11-18)

- Follow-up fixes preserve cancellation and interruption through optional input,
  personal paging, observers, language-pack and runtime operations; fatal errors
  cannot be converted into successful empty states or engine-triggered commits.
  Cleanup-and-rethrow boundaries still release owned native and worker resources.
- A rejected asynchronous personalization deletion is observable and does not
  claim durable success. Reads stay unavailable until explicit retry. No disk or
  Keystore fallback is added to an IME caller. Clipboard deletion still consumes
  its one-use grant before reading existing encrypted bodies; failure requires
  fresh authentication. Encrypted writes consume their buffers on every exit.
- Model requests have bounded write and whole-call timeouts in the existing
  adapter, in addition to the monotonic application deadline. The bundled OkHttp
  client disables proxy, cookies, cache, redirects and retries; a network
  interceptor rejects extra dispatches. Rejected cancellation still cancels the
  active call. No model endpoint, credential source or permission is added.
- Privacy checks cover native sources, root/buildSrc source trees, data assets
  and Gradle build logic, owned CMake/host scripts and version catalogs. New host
  HTTP fetches outside existing reviewed tools are rejected; CMake fetches,
  network libraries and shell commands are rejected. Vendor sources remain
  pinned inputs with selected build targets, not an application adapter allowlist.
  Native socket/shell patterns and forbidden capabilities
  inside approved transports are rejected; adapter constraints have negative
  tests. Data checks distinguish qualified capabilities from dictionary words.
  These remain static heuristics, not proof against arbitrary obfuscation.
- Signed staging names are valid under the existing backtracking regex. Legacy
  AI configuration deletion remains the user-approved ADR 0024 reset; no migration
  or persistent-format change is introduced. A missing provider selection is an
  editable state with no active provider and cannot supply request credentials.

- AI repository reads are uncached. Published application snapshots strip every
  provider key; only key-presence metadata remains. Request workers resolve the
  selected key after submission and reject a revoked/replaced snapshot both
  before and after decryption. Failed/rejected saves leave application state
  revoked; settings drop credentials on stop and failed saves. No storage format
  or key alias changes. Active request/edit strings remain immutable JVM strings
  and cannot be guaranteed erased from heap memory.
- Equal metadata reloads preserve request snapshot identity. Revocation and
  explicit saves still invalidate older submissions. Failed settings saves
  disable editing until durable configuration is reloaded; recovery is limited
  to the protected editor, forces AI/network switches off and cannot publish
  transport authorization. Stale recovery revisions are rejected. This prevents
  saving an empty error placeholder over existing providers.
- Text language-pack dictionaries reject lines over 4096 characters or 16 fields
  before splitting, including records beyond the output-entry budget. Invalid
  files reject the entire loaded dictionary. Existing file/hash limits remain.
- JNI entry points contain C++ failures, retain pending Java exceptions, and
  stop allocation/lookup chains on failure. RAII releases acquired resources;
  error messages contain no native diagnostic, path or input text.
- Android 8 empty-write deduplication captures metadata immediately after the
  write, only accepts a timestamp within the write interval, and expires after
  1000 monotonic milliseconds or any observed timestamp change. Android has no
  atomic clear-and-identify operation: an external replacement within the same
  write interval can still be indistinguishable briefly. No payload or length
  is read; suppression is never retained for the adapter lifetime. An old empty
  item may subsequently be reported as present. Compare-and-clear races also
  remain platform limitations.
- Packaging checks the complete required library set for each explicitly
  requested ABI. ABI presence alone does not establish native Rime availability.

## Direct text encryption (2026-12-28)

[ADR 0049](adr/0049-direct-text-encryption.md) protects the local draft,
credential, derived file factor and decrypted result. The destination sees
the ciphertext and its length. It can change, discard or replay that text.
Authentication of a message does not authenticate an individual sender.

| Threat | Control and remaining exposure |
| --- | --- |
| A private draft reaches the host or vault before encryption | Only the dedicated action transfers an eligible draft within the IME. Finish composition and reject oversized transfers before closing the original. The normal private submit actions still disclose plaintext, which the private guide explains. |
| Selection reads unrelated text or a delayed result replaces another draft | Require explicit selection import in decrypt mode, bound length and format checks, and a current session, connection, interaction and workspace. This action reads neither surrounding text nor the system clipboard. |
| A third-party copy changes before paste, or a credential becomes the target | Read only the current single plain-text item after an explicit source choice. Reject URI, Intent, malformed and oversized payloads. Bind the result to the requested plaintext or ciphertext field. Reject stale results. The current item can change before acquisition and may already exist in system history. |
| A vault read crosses between workspaces or file requests | Require a fresh read grant and a foreground click. Retire prior drafts and credentials. Bind format, direction, target, editor identity and deletion generation. For a combined request deliver the entry and factor together or neither. Accept once within 30 seconds into a new direct panel. |
| Revealing a result accidentally saves it or renews its lifetime | Saving requires a separate command, fresh authentication and foreground confirmation within the original result deadline. An explicitly saved entry remains in the encrypted vault until deleted. Neither system clipboard output nor an editor plaintext command is available. |
| An attacker substitutes an algorithm or requests excessive derivation work | A single selected codec checks its envelope and cost profile before derivation. Limit JWE iterations and Argon2id profiles, check heap headroom and serialize work. Authenticate every required layer before publishing. Reject unsupported parameters and incomplete data without trying another format. |
| An older picker returns into a different workflow | One temporary URI, one bounded stream and an owner check before publishing the factor. Separate direct and stego purposes, require a matching editor identity and a fresh panel opening within 30 seconds. Revoke on lock, settings or generation change. Treat the factor as a secret. |
| A late or duplicate completion writes into the wrong editor | Check the live binding again and consume the encryption operation before the editor call. Never retry uncertain insertion. The decrypted result is masked until explicitly shown. |
| A physical key edits a hidden field behind a pending choice | The shared IME route for encryption and steganography dismisses the dialog and consumes the press and its repeats. The dialog still checks its identity and opening interaction before applying a choice. |
| A short password, public file or lost random key defeats the user's intent | Allow nonempty passwords with an advisory. Salts cannot supply missing entropy. A shared file must remain secret. The IME has no credential recovery path. |

The source switches in [ADR 0050](adr/0050-cipher-clipboard.md) are shared
with steganography. Disabling either source applies to both workspaces.
The secure window reduces capture by ordinary Android screenshot paths.
Composition, candidates and explicitly revealed text can be visible nearby.
Managed strings, engine state and crypto library copies can outlive the
mutable buffers that the app clears. A compromised device remains outside
the protection boundary.

## Text steganography (ADR 0039, 2026-11-18)

The separate [binary verse host experiment](themed-verse/prototype.md) uses
public fixtures, a disposable raw key and a frozen resource profile bound to
the authenticated envelope. Untrusted verse must have a unique canonical
layout and a bounded frame size. Both tags are verified before parsing the
codec selector or decompressing. The decoder checks original length, trailing
bytes and exact UTF-8. Negative tests alter metadata, payload, tag, profile,
layout and output bounds. Compression can expose length buckets and the verse
can be recognizable. Python buffers, host files and this experimental binding
are unsuitable for production secrets. Android imports and providers have no
path to this host tool.

The [P1 joint host experiment](themed-verse/p1.md) checks a pinned manifest
digest and every consumed asset before decoding. The receiver loads the full
reverse index from the agreed public configuration. It re-renders the recovered
envelope and compares the whole surface, checks both authentication tags, then
bounds the inflated position stream to three times the declared input length.
Only a complete result reaches the output file. The published vectors use a
public fixture key. The visible length exposes the padded envelope bucket
chosen after compression. Formal binary framing and surface binding require
the planned protocol review.

The [P2 public regression experiment](themed-verse/p2-results.md) binds its
bit layouts, frequency tables and dictionaries to a separate profile digest.
It checks the canonical carrier and authenticates the envelope before parsing
bounded fields, inflating streams or replaying keys. The experiment permits at most 128 distinct
lowercase key sequences of up to 12 letters per message and resolves the first
32 candidates in a separate locked emulator deployment. The receiver rebuilds
only the queries specified by the authenticated stream, then publishes a
complete result after the bounds and UTF-8 checks.

The [Android Debug verse workbench](themed-verse/android-test-build.md)
consumes bundled public fixtures in a private page. The Kotlin receiver
validates the frozen pool asset, canonical full verse, unique envelope bucket
and authenticated AES-256 stage before accepting the bounded GB18030 stream.
The receiver rejects trailing compressed data, malformed byte sequences and a
mismatch with the declared UTF-8 length. Fixture credentials are public. The
page owns its result in memory, cancels publication on backgrounding and
clears on screen lock or recreation. Its source set and assets are Debug-only.

Additional protected assets are secret drafts, message credentials/file factors,
the fully authenticated local result, and pending authenticated vault saves.
Carriers are untrusted public text. The cover, lengths, credential/KDF IDs and
encrypted-metadata length are public; ciphertext does not hide the existence of
the Unicode/Base64 carrier. No body/credential/algorithm failure detail is logged.

The 2026-11-19 follow-up enforces identical UTF-8 input/paste budgets without
allocating plaintext copies for byte counting. Hidden projection uses length only.
Expired editing cannot start work; a fresh working window cannot extend a result
beyond 30 seconds. Authentication callbacks immediately clear the detour exemption;
leaving before confirmation clears the owned request even if focus has not returned.
IME teardown revokes workspace validity before UI reconciliation, and source-worker
checks include the captured deletion generation. Full eligibility remains a
main-thread delivery check: no Android View/InputConnection is read on the worker.
Vault paste handoffs require the read's captured deletion generation, including
at offer time; an old result cannot be relabelled with a newer generation. Offer,
take and availability checks also require the global vault feature to remain on.
Rejected mutable text and accompanying detached ciphertext are cleared.
File navigation, external selection change and recreation still clear drafts.
Explicit warnings explain this; no new retention/export/credential-paste path exists.

| Attack or failure | Control and observable result |
| --- | --- |
| Changed cover, payload/tag, stage order/width, metadata or inner layer | Domain-separated keys/AAD, authenticated metadata and all layer tags; no partial secret or trial fallback |
| Hostile bootstrap/KDF/UTF-8/size | Public budgets and enum pairs checked before derivation; fixed profiles, resource acknowledgement and worker headroom check; refuse without lowering cost |
| KDF allocation failure after the headroom check | Clear partial output and publish a memory failure so the foreground operation leaves WORKING immediately; never reduce the requested profile |
| Preflight checks omit pending carrier composition or decrypt options are edited | Finish composition before inspection, derive credential/KDF requirements from the carrier, and revalidate the exact owned worker buffer before dispatch |
| Rejected input silently disappears when submitting an otherwise valid prefix | Keep submission blocked until explicit cancellation. Candidate and direct-input budget rejection both consume the first backspace without deleting accepted text; subsequent backspaces delete normally. Distinguish unfinished conversion from a budget rejection without exposing content |
| Rapid cancellation/reopen or blocked file provider | One process-wide slot per crypto/source worker until work exits; revocable operation lease, cancellation signal/descriptor close, late owned buffers cleared |
| Stale preview, cursor/session/connection change or duplicate tap | Exact live binding and interaction checks; consume before one external commit; no Send, retry, reread, learning or plaintext fallback |
| External input-engine warmup finishes during isolated editing | Dispose and defer that adoption until ordinary input resumes; the separate draft engine is unaffected and a valid prepared commit keeps its interaction binding |
| An editor combines auto-complete or filter mode with a restricted field or privacy request | The stego workspace checks the text class, allowed variation, explicit no-personalization flag and session privacy before opening, importing a selection or committing. Only eligible ordinary text fields can use isolated drafts on an unlocked device. |
| Selected carrier overwritten when entering mode | Clear only a real existing composition; never issue an empty composing replacement for a plain selection |
| Private candidates reappear after closing the mode | Replace the shared strip with the external editor snapshot before status rendering; clear the stego snapshot on close/release and retain no extra panel text-state object |
| Malicious external Intent or AI crossover | Existing bounded plain-text-only gateway, explicit local branch and denied AI permission for carrier markers; private nonexported host returns no plaintext |
| Key file changed, truncated, misreported or slow | Actual streamed 32-byte..1-MiB budget, length-delimited digest, exact factors, bounded deadline and temporary single-URI grant; no persisted path/permission |
| Key export is interrupted | The writer distinguishes rejection before dispatch from an uncertain dispatched write. The expiry path revokes the writer before reporting the outcome. The generic notice asks the user to check the selected destination when the outcome is uncertain |
| Slow authentication exhausts a save buffer before confirmation | Private-host draft has a 120-second pre-authentication budget; starting authentication renews an independent 30-second budget matching the broker; successful authentication starts a new at-most-30-second confirmation window. The one-use write buffer is created only on the foreground confirmation click. Cancellation returns to a fresh 120-second foreground draft budget; expiry clears with a phase-specific notice |
| Internal source Activity cannot launch | Discard the matching opaque handoff immediately and wipe its owned text; a failed old launch cannot clear a newer handoff |
| Delayed source launch replays an older or missing token | Reject without touching the current handoff; only its matching token can consume it. Expiry, screen-off, settings and deletion-generation revocation still clear the owned draft |
| Vault deletion/auth replay/background result | New one-use grant per read/save, another foreground click, captured generation and active/deadline checks before and after I/O; auth callback stages only a grant |
| Lock, settings change, recreation or leaving the mode | Drop drafts, credentials, factors and results; mutable worker results clear on cancellation; no saved view state/autofill/content capture |
| Untrusted destination strips selectors | Local self-check cannot prove channel retention; report detectable/unverified transport, never automatically resubmit or substitute plaintext |
| Save chooses the wrong intermediate content or a credential | Explicit output buttons select an owned typed result. Separate cover and detached ciphertext are available for the exact transports. Draft save rejects credentials. The selected buffer transfers after consuming the phase, before host authentication and foreground save confirmation |
| Wording trial text or profile changes | Decode the bounded canonical surface using the frozen pools, authenticate the selected trial binding and complete frame before decompressing, then check original length and UTF-8. A changed layout, profile or key yields no plaintext |
| Stale markerless selection or vault result | A wording read starts only in the explicitly selected receive mode. Selection publication rechecks the editor, workspace and draft revision. Vault return keeps the selected mode in its one-use, authenticated handoff |
| Additional plaintext retained after encryption | Only the bounded result bundle remains for the existing 30-second preview; close/edit/lock/session/settings/deletion revocation and late/duplicate/OOM delivery dispose mutable outputs. No persistent cache is created |
| Detached ciphertext uses an invented cover or changes normalization | Worker requires the exact user-entered original cover; metadata and every layer still authenticate it. Public bootstrap inspection only reads requirements and releases no plaintext. Empty, malformed or oversized covers reject before KDF |

The initial system-body-read refusal is superseded only by the explicit two-field
paste exception of 2026-11-19 below. No new permission, export, network or AI path is present.
Result insertion deliberately exposes plaintext to the chosen external editor
after a separate warning; standalone decryption supports local view or separately
authenticated save only. The Debug wording trial uses bounded local inputs and
explicit mode selection. The markerless surface can reveal compression buckets,
and its text can be recognized or altered in other applications. Release activation
requires the separate review in [ADR 0041](adr/0041-natural-wording-trial.md). Managed providers and strings
do not guarantee complete erasure or constant-time execution. Generic GCM profiles
and layered encryption carry no certification or additive-strength claim.

Key-file reading now allows at most 120 seconds instead of five; the same byte,
foreground, lock, cancellation and publication checks remain mandatory. Ordinary
shared text has no decrypt action; recognized or damaged carrier markers still
deny AI import. Streaming dictionaries discard overlong scalar values while
validating their entire syntax and the remaining file/hash. Manifest values and
object keys retain strict token limits, and structural errors still reject the pack.

## Steganography automatic encoded insertion (2026-11-19)

The panel's field/cipher/action expansion is presentation state only: folding
does not read sources, expose private plaintext, change draft ownership or extend
authorization. Private fields still require explicit Reveal; the focus-free
views remain excluded from text capture/state saving and clear on close.

The user explicitly requests Encrypt and insert. That click authorizes one encoded
carrier insertion after successful self-check into the captured original session,
actual connection and interaction; it does not authorize Send or plaintext output.
Session/selection/settings/lock revocation still rejects the worker delivery and
commit. A refused or uncertain commit consumes the attempt and is never retried.
Generate only has no automatic editor write. Inline fields remain display-only,
excluded from state persistence, autofill, content capture and accessibility text;
no editable Android field or additional input connection is introduced. Secret and
credential displays are masked by default and wiped on workspace close. Checkbox
IDs accept only the fixed cipher registry; empty selection is rejected before KDF.

## Explicit two-field paste and variable master material (2026-11-19)

The user's subsequent three-field approval adds SECRET without granting access
to CREDENTIAL/KEY_BITS. System paste is now independently configurable and default-on and checked
before acquisition and publication; vault paste is independently configurable.
Both sources reject invalid UTF-8/NUL and field-specific character/byte overflow
without truncation. Secret paste is bounded to 2048 UTF-8 bytes, stays masked and
does not write the external editor. Vault navigation continues to wipe old drafts
and requires fresh authentication plus another foreground click. Source setting
changes revoke handoffs and reject queued vault reads/results. Saved defaults
contain only public length/cipher descriptors and source permissions, never text
or key material; invalid stored descriptors cannot authorize unsupported ciphers.

| Attack or failure | Control |
| --- | --- |
| Hidden system collection or paste into a credential | Exact adapter allowlist; user-controlled setting and only COVER/SECRET/CARRIER explicit source-menu selection can begin one read; no listener, write, coercion or AI access |
| URI/Intent/multiple/oversized/NUL/malformed system text | Reject without provider access or truncation; preserve exact characters for accepted plain text |
| Session/lock/settings change during source read | Revocable one-use worker lease, device check before/after read, main-thread workspace/editor/deletion-generation checks before use |
| Vault authentication loses original workspace | Wipe all secret drafts/credentials; retain only target/editor and validated detached ciphertext; fresh auth plus foreground confirmation reads one entry |
| Vault return used by a different editor or after expiry | At-most-30-second one-use buffer; matched eligible editor and explicit new Stego open; generation/settings/lock/close clear mutable text; no external-editor insertion |
| Stale or duplicate random-key result | Workspace generation and operation token; weak owner; owned characters wiped on all callbacks including stale publication |
| Oversized or misleading master length | 256..4096 bits, multiples of 8; bounded canonical Base64url; cipher widths and HKDF ceiling unchanged; no additive strength claim |

System paste changes neither the system clipboard nor the private vault. OS/JVM
clipboard Strings cannot be guaranteed erased. Vault saves still authenticate and
confirm separately. Existing 32-byte random credentials derive identical roots;
new longer material does not change serialized envelopes or persisted data.

## Personal stego notes (2026-11-20)

Copying a mode-6 envelope and obtaining the passphrase still requires the
original device key. New biometric enrollment, key loss or uninstall can
destroy access. An attacker already enrolled on the device can authorize the
device factor and would also need the passphrase. Workspace closure cancels
the prompt and generation checks reject stale callbacks. See
[ADR 0040](adr/0040-local-biometric-message.md).

## Wrapped natural wording in Debug (2026-11-22)

The [short metrical verse host study](natural-wording-steganography.md#short-metrical-verse)
uses public fixtures and the separate research AEAD binding. Each envelope is
sealed once. Its canonical stanza ranking binds the public table, scoring rules
by version, and selection budget. The receiver re-renders the bounded surface
to reject alternate spellings of the same ciphertext. The short arithmetic body
is decoded after authentication, with a 128-byte stream limit, a 64-byte output
limit and an exact canonical tail check. Observable rhyme and score selection
change the distribution of the public carrier.

The [compact verse feasibility study](natural-wording-steganography.md#compact-verse-budget)
authenticates a fixed suite, public header and locally reconstructed profile.
The Rust fixture checks public length bounds and the expected suite before the
password KDF, then authenticates before reading the packet length or decompressing.
Its 24-byte nonce is freshly sampled, and the passphrase suite adds an independent
16-byte Argon2id salt. A public decoder can determine the exact envelope size
from the poem. The tested padding preserves the previous compressed-packet length
classes for a given body selector. Smaller alignments disclose finer classes.
The fixed suite gives up independent wrapped layer keys and algorithm diversity.
Persistent ratchet state would add rollback, synchronization and recovery risks.

The [paired trial](natural-wording-steganography.md#compact-verse-paired-trial)
found a fixed four-line ending at the 136-byte shared-key and 152-byte
passphrase sizes. Each of these sizes accounted for 94 of 192 short carriers
in its suite. Fresh nonces still mapped to the same ending within each affected
size. This observable pattern contributed to withdrawing the candidate from
Android consideration. The trial measured repetition on public samples.

The [separate host ablations](natural-wording-steganography.md#compact-surface-ablation)
authenticated the raw bypass bit inside the encrypted length field with a
distinct profile binding. The receiver validates UTF-8 and size for raw and
compressed bodies after authentication. The host length-routing trial requires
one unique canonical interpretation with a matching public wire size and suite
before deriving a key. The short route retained its fixed endings. Comparing
surface arms used one shared study binding on public fixtures.

The [original-table protocol review](natural-wording-steganography.md#compact-seven-protocol-review)
binds one specific seven-character table, body model and compressed format.
The public header permits identification of the candidate suite and size class.
The random-key suite consumes the full decoded factor. The password suite
uses a separate salt for Argon2id and the nonce for HKDF extraction.
One AEAD protects the body. A compromised shared credential exposes retained
messages and a valid carrier can be replayed. A separate Debug profile would
need explicit selection to preserve the meaning of file factors, KDF settings
and selected algorithm stages. The public fixture interop exercises the host
implementations. Revocation and memory pressure on a device remain open.

The [v2 host capacity fix](natural-wording-steganography.md#compact-seven-capacity-repair)
binds the frozen GB18030 mapping and preset dictionary into key derivation and
associated data. Both receivers reject messages sealed under the v1 binding.
Only an authenticated packet reaches body decoding. For mode 4 the receiver
checks the preset dictionary, limits inflation to four times the declared UTF-8
size, requires an exact stream end and validates conversion to the declared
1–2,048 UTF-8 bytes without NUL. An observer still sees the resulting size class.

| Threat | Control |
| --- | --- |
| Offline guessing of a user-selected short passphrase | The preview flow accepts nonempty passphrases and shows the guessing risk. Password credentials use Argon2id and a fresh salt. A separately kept random key file supplies an additional independent factor. The credential protecting the metadata determines the cost of guessing it |
| Key reuse across stages or messages | Generate a fresh valid-width key and nonce for each stage and wrap the keys in authenticated metadata. Bind the profile and descriptor to the transcript, verify every layer and clear mutable secret buffers |
| Attacker requests an expensive derivation with a forged carrier | Bound and canonically re-encode the complete carrier before inspecting the credential and cost. Gate higher cost profiles with foreground confirmation and worker memory checks. Authenticate the bootstrap, metadata and body before decoding plaintext |
| Forged or oversized window observation graph or text | Pin the Debug graph by size and SHA-256. Check sentence membership, order and required continuation before allocating exact count rows. Bound each accepted BMP sentence stream by both carrier limits and cap the recovered envelope at 833 bytes. The 896-state graph uses 15 count rows. Check cancellation while building rows and ranking sentences. The send path checks capacity before KDF and builds rows after sealing. The receive path releases rows before any credential check or KDF |
| Cancelled verse operation or queued result past its deadline | Check the worker lease while ranking, parsing and verifying the canonical verse. Clear the recovered envelope when this verification aborts. The receiver rechecks the deadline when taking a queued delivery and wipes the mutable buffers on expiry |
| Canonical ciphertext rendered under an alternate profile | The v3 digests bind the selected frozen surface and current model hash. The keyboard uses a single binding and rejects old or mismatched bindings during authentication. Malformed, overlong and noncanonical surfaces fail closed. The public fixture workbench has its own independent assets |
| Forged body mode, mismatched model or compressed expansion | Dispatch compression only after successful AEAD open. Modes 5–7 identify the pinned public model and bounded UTF-8 packet. Unknown modes, invalid terminal states, length mismatches and trailing data fail closed |
| Message context affects later messages or surfaces in shared state | A cache lives inside a single compression or recovery operation, uses only its own earlier symbols, and is cleared with candidate buffers. Public models carry no editor or personalization state. Compression retains the existing 64-byte encrypted body buckets and visible length behavior |
| Unmarked or malformed text entered through explicit paste or selection | The bounded unmarked draft stays in the protected Debug workspace. Starting decryption opens the style picker and requires an explicit profile selection. Exact carrier markers route through the exact parser. The selected surface and header provide untrusted credential hints only. KDF and authenticated open require Start decryption and current operation checks |
| Input session restarted by a chooser, or a stale click after an outside edit | IME dialogs accept touch without taking editor focus. The secure dialog flag stays in force. A callback must match the displayed dialog and draft interaction, as well as the live workspace. The carrier picker closes its first level before presenting the style picker. Real editor rebinding still revokes its drafts and pending reads |
| Wrong destination, cancellation or interruption during file export | A private host takes an opaque one-use ID and obtains one temporary local document URI. Foreground confirmation authorizes generation and a single write to a verifiably empty file. Lock, expiry, navigation or settings revoke the lease and close provider I/O. Uncertain writes require the user to check the file. Persistent grants and automatic retries are absent |
| Disclosure of the exported raw file | The export page explains the file's sensitivity before selection. It contains independently generated random bytes and can be used as a key-file credential. The file provider and anyone with access to its contents can obtain those bytes. The app does not persist an extra copy |

The public carrier size depends on the encrypted frame bucket and layer
overhead. The independent window language review covers three-sentence
excerpts. Whole-carrier naturalness and detector evaluation remain open.
[ADR 0041](adr/0041-natural-wording-trial.md#window-observation-profile)

### Host-only scene calibration (2026-11-22)

The public-fixture scene check uses a separate host research binding and
version; it is not an Android receive mode or release protocol. It writes
only locked public samples to a local evidence directory. A fresh receiver
rebuilds the public scene pools, checks the fixed model hash and authenticates
the envelope before decoding a bounded body. Its controls reject changed or
missing model resources, a wrong key or profile digest, truncated or changed
surface text, and mutations of the header, metadata, body and outer tag. It
publishes no output on rejection. The receiver uses the same host codec as the
sender in a separate process; this check does not establish independent
implementation interoperability or human readability.

The isolated [per-section public trial](../tools/local-models/reference/public-receipt.md#per-section-public-trial)
binds a distinct profile to mapping and authentication. Moving an unfinished
block based only on visible punctuation could allow a false boundary. The
receiver reconstructs the model stop and verifies the sentence ending before
carrying a remainder. At a scheduled boundary it checks every continuation
token and the exact end of the reply. A missing or added section, changed
tail, exceeded budget or failed authentication publishes no partial result.
Coarse limit codes are for public tests only. They could reveal progress on
private input. The ordinary keyboard has no entry to this experiment.

The sparse host comparison binds the schedule, public line order and pair
tables to distinct profile digests. Source couplets are rebuilt from a pinned
public Tang shard with pinned normalization tables. A partial pair, a pair
outside the designated table or a rank outside the canonical byte frame is
rejected. Invalid UTF-8 and oversized files are per-carrier failures and do
not prevent processing a later valid fixture. The Kotlin body check accepts
only public calibration packets opened under the host fixture key and synthetic
boundary controls. The host Tang data and research bindings stay outside the APK.

The host Essay experiment binds the public frequency source, character mapping
and body rule version to each route digest. Only authenticated packets may
select the added modes. The decoder confines a copy to the already recovered
prefix of this message, caps expansion at the declared 1–2,048 original
bytes, checks final UTF-8 and rejects trailing bytes or nonzero padding.
Character mapping applies to dictionary leaves and never rewrites literals.
The separate JVM implementation checks the pinned inputs and withholds output
until all checks pass. The new modes are limited to the offline fixture tools.

## Distributed exact-text exchange (2026-11-22)

The public layout can be detected, copied or stripped by a destination. Each
column is bounded before reconstruction, the complete framing is checked before
KDF selection, and the existing AEAD authenticates the original cover and
envelope before releasing plaintext. Share/selection import treats surviving
dense start/end markers and visible version prefixes as local carrier input,
including damaged messages. Unmarked text cannot reliably be classified.

The reviewed Android route accepts bounded text and displays native Views.
The stego source Activity is nonexported. Import discards URI/Intent payloads,
and the dialogs filter obscured touches and abandon a revoked window token.
The repository privacy check scans for embedded WebView APIs. Compromised OS
components and destination apps retaining a message are outside this boundary.


## Mapped carrier validation

Dictionary order and symbols are public configuration. The receiver bounds the full text, requires an exact dictionary identifier and canonical cover length, and rejects ambiguous prefixes, unknown tokens, incomplete groups and oversized decoded envelopes. ZIM1 retains the original four-token/two-bit encoding; ZIM2 uses a version-bound 16-token/four-bit encoding. New builds retain the original built-in dictionaries for ZIM1 reads while sending with the expanded ZIM2 alphabets. The envelope verifier authenticates the recovered bytes against the dictionary-specific context for coverless messages, or against the exact public cover for older mapped messages. Short or predictable passphrases remain vulnerable to offline guessing. The sender sees an advisory and can continue with any nonempty passphrase within the existing input limits. Share imports reserve both ZIM1 and ZIM2 markers for encrypted content. A transport that strips tags can make a message unrecoverable.

### Temporary PIN editors

The system can open the selected IME to confirm a device PIN. Restoring a
different system subtype at that point could overwrite the saved language,
remove the selected pack and cancel the pending private operation. Android
can bind a text password field, a numeric PIN field and an empty editor in
succession. Automatic language restoration waits for a known, non-sensitive
editor, including when Android repeats a subtype callback. The temporary
editors still deny private tools. Explicit subtype changes and settings
changes still invalidate pending actions.

### Optional AI entry and consent (2026-12-10)

An installation must not expose an enabled standalone AI launcher by default. Its visibility follows the published AI master configuration through the serial storage worker, including disable and clear operations. Launcher visibility grants no network or device capabilities. Risk acknowledgement is initially unchecked on each device-agent enable attempt, including re-enablement and the accessibility-settings route. Backgrounding dismisses pending consent. Confirmation rejects revoked configuration or AI-data generations and inactive activities. Basic capability information avoids implying device-operation permissions for ordinary chat. Disclosure distinguishes offline local input from explicitly requested AI transfers and explains external-provider retention and unintended-action risks.
