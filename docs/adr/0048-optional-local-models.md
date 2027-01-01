# ADR 0048 — Optional on-device models

[ADR 0051](0051-offline-dictation-downloads.md) updates speech model
selection, download sources, preflight checks and availability in Release. The original
measurements below describe the earlier model set.

Approved in the local-model work session on 2026-12-10. The two largest
GGUF models use split files on a dedicated release of `yixunfei/zero-fish-input`.
The user approved redistributing the unchanged Qwen3-1.7B on 2026-12-13
and SenseVoiceSmall and Qwen3-0.6B on 2026-12-14 after repeated direct
connection timeouts. Each model retains its own download confirmation,
license, availability gate and upstream revision.

## Runtime and data

The app compiles a CPU-only llama.cpp core for text generation. SenseVoiceSmall
2024 INT8 uses the existing reduced ONNX Runtime with the required speech
operators, plus kaldi-native-fbank and KissFFT for waveform features. The native
source archive, runtime and operator locks are kept under `tools/`. All three
Android ABI builds use these inputs. The five optional weight sets are separate
from all APKs, including Debug and instrumentation packages.

`ai-api/LocalTextGenerator` takes an explicit model identifier, a draft, one of
three permitted actions, and selected chat turns. The desktop assistant and IME
panel use this port for on-device responses. An app-wide worker admits one local
model task at a time, shared with dictation. One newly submitted text request
can wait for a cancelled text request to release its native reader. The waiting
request uses the same owner cancellation and deadline as other text requests.
After the native reader and file lease close, the worker cancels the deadline
and releases the reservation before delivering a terminal result. A request
already waiting for cancellation cleanup takes priority. Delivery runs outside
the reservation lock on the same serial worker, so a listener can submit a new
request without running two readers at once. Progress remains inside the
reservation. Dictation still posts completion to the IME thread and rechecks
the recording token and editor before insertion. Neither path retries by itself.

Model loads and inference have input, output
and time bounds. The local model has no editor, clipboard, user dictionary,
device-agent, tool or network interface. Conversation saving continues to
require explicit opt-in. Local history uses a dedicated encrypted store, and
changing routes clears the current draft and output. AI-data clearing cancels
inference and clears both histories. Model files have their own removal action.

The two panels show preparation while waiting for the worker, verifying
files and loading weights. Only a successful native load signals generation.
Both stages use one 120-second budget starting at submission. The first
stop reason wins. Deadline expiry and memory pressure have separate messages
after cleanup. Manual cancellation invalidates pending progress and results.
The keyboard keeps the current draft available for an explicit retry while
its original editor session remains valid.

Both local entry points select at most 12 history messages totaling 4,096
UTF-16 code units. The 4,096-unit draft limit is separate. If a complete
new turn cannot fit, the existing selection is kept and the context review
flags the omitted turn. The tokenizer checks the entire formatted input
against 1,536 tokens before inference. On overflow neither entry point
truncates the request or retries automatically. The keyboard keeps its
draft and the assistant makes the failed message available for editing.

Each text request creates a fresh inference context after tokenization.
It reserves the formatted prompt plus the entire 256-token reply budget,
rounded up to the next multiple of 512 positions, up to 2,048. Short
requests therefore use a smaller attention cache. No previous prompt,
model reader or attention cache is reused. Weight verification, input
limits and the shared deadline are unchanged.

The assistant and keyboard remember the last local selection independently
across process restarts. A missing ID on the local route requires the user to
select an installed model. An explicit return to the network route clears that
entry's local preference. Deleting weights clears the matching ID while keeping
the local route. Clearing AI data removes both preferences. The preferences
contain no draft or history.

Chinese questions ask for a concise answer and a calculation for arithmetic.
Chinese editing prompts distinguish polishing from restructuring, instruct
the model to preserve facts and repeat the action immediately before the draft.
Qwen3-0.6B uses separate Chinese editing instructions. Polishing asks for
both the previous and revised times and retains questions. Rewriting asks
for complete sentences, keeping negation, questions, names, quantities,
units and URLs. These instructions apply only to the current editing task.
Tests use public messages to check date order, question marks, decimal
amounts and complete URLs. The user must still review the preview. The
larger models retain their prompts because a more literal copying instruction
often caused Qwen3-1.7B to return the original message unchanged.

For Qwen3-0.6B, Chinese polishing of a statement with two or more clock
times uses the existing reminder to keep each clock in order. Questions
skip this hint because a test question reversed the change. A non-Han
rewrite with one HTTP or HTTPS link asks for the full URL once in plain
text. A final question mark keeps the existing request to edit without
answering. Only the current draft selects a hint. These are instructions
to the model. A preview can still lose a fact, change a time or repeat a
link. The [host comparison](../../tools/local-models/quality/README.md)
uses the same prompt code on public examples. Outputs can vary across CPUs.

For Chinese ASK on Qwen3-0.6B, a current draft containing `只输出`,
`仅输出`, `只返回` or `仅返回` can request a bare result. A separate
instruction emphasizes the requested format and the supplied facts.
Drafts with either question mark, `或` or `单位` keep the usual prompt.
Trials with the separate instruction reversed some negative answers,
truncated a URL query and lost a unit. These literal checks cannot
guarantee correctness. The app never strips text from the generated
answer to force a match. The role delimiters, selection of history,
editing tasks and model fingerprints are unchanged.

The v3 Qwen and Phi chat contracts ask the model to rewrite non-Han drafts in
its own words and turn fragments into complete sentences. The prior contract
could return English notes verbatim. Both editing actions still direct the
model to preserve stated facts. Model-conditioned carriers use a separate
profile.

The offline Android API 29 x86_64 checks exercised all four pinned text
models in both the desktop assistant and the keyboard. The English note
rewrites kept the weekday, time, place, pen count and color, and signup form.
The keyboard left the source editor empty during preview and inserted the
exact preview after confirmation. The two larger models loaded both verified
GGUF shards for these checks.

Explicit text and dictation requests check Android memory pressure on the model
worker. When Android reports low memory, the request stops before loading
weights or starting the microphone. The worker checks again before invoking a
native model. While a text reader is loading or generating, a separate
worker checks Android's low-memory flag at one-second intervals. The query
runs outside the cancellation lock. A positive result can stop only the
reader registered when the check began. Closing the reader or stopping it
manually invalidates the pending check. The model worker releases the
native reader and lease before reporting low memory without partial output.
The app keeps the installed weights and lets the user retry explicitly.

During each runtime watch, the application also listens for
`onLowMemory` and exactly `TRIM_MEMORY_RUNNING_CRITICAL`. Either signal
uses the same task-scoped stop path as a positive memory check. UI hiding
and other trim levels do not trigger it. The callback is removed when
that watch closes and cannot select a later request. Polling remains
active on devices that omit these callbacks. Android can still reclaim
the process before the model releases its memory.

Dictation uses the same background memory checks once the editor has
authorized capture. The watcher covers one hold, including cold loading
and inference. A low-memory signal stops capture even if the user has
not released Space. During decoding it signals the current ONNX run.
The watcher ends before cleanup. A pending check cannot cancel a later
hold, and the exclusive model reservation still covers native cleanup.

Dictation has an independent switch that starts off. The permission activity
returns without starting a recording. The keyboard requires a fresh long
press on Space. A short tap retains ordinary keyboard behavior. Sliding off the
key cancels recording. While the keyboard header shows preparation, the worker verifies the installed weights
and token table and obtains a fresh session check from the IME thread.
Releasing the key during preparation cancels the request. The timer starts
when the recorder starts. A single background thread can then prepare the
session under the existing exclusive reservation. The header shows recording
time, pending model loading and local transcription without moving the keys.
The keyboard records up to 30 seconds of mono 16 kHz PCM in memory.
SenseVoice can transcribe a steady hum or hiss as a word. After the
existing silence check, the worker looks at complete 20 ms windows
between the first and last nonzero samples. For at least half a second
of signal, it returns the no-speech status if the largest window energy
is at most twice the smallest. This check uses the original samples,
leaves short utterances alone and never sends rejected audio to the
decoder. It can miss varying noise or reject an unusually steady
sustained voice. The PCM buffer is wiped on either rejection path.

The IME checks editor eligibility and microphone permission at release
and again once the recognizer is ready. Only the worker waits for this
check. A hold that lost authorization during loading returns to idle
without starting transcription. Cancellation, an ineligible editor, a lost binding or an expired
hold discards the recording. Transcription rechecks the editor and interaction
sequence before a single direct commit without learning. See the local
dictation capture section of the threat model for the editor restrictions.

## Measuring an installed model

Use a dedicated, unlocked device without personal data. Instrumentation
restarts the app, so switch to another keyboard and close the assistant
first. Build the matching Debug app and test APK together. The timing
interface is opt-in and absent from ordinary builds.

```powershell
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest -PpublicLocalTextBenchmark=true -PrequireRime=true --no-parallel
```

Install the matching ABI app and test APK with adb on the test device.
Install one reviewed model through settings, enable AI and local text,
disable AI networking and disconnect both Wi-Fi and mobile data. With
`$serial` set to the test device serial, run the following command from
the repository root.

```powershell
./tools/local-models/measure-installed.ps1 -Serial $serial -Model qwen3-0-6b
```

The probe uses fixed public prompts. It checks the installed fingerprint
and both model choices before and after the run. Output includes the
model ID, fingerprint, total RAM and numeric measurements. For completed
requests the probe uses one native monotonic clock on both threads. It
records only durations in the report. For example, the initial question
produces the following measurements.

| Metric | Start | End |
| --- | --- | --- |
| `first_before_load_us` | Submission to the local generator | Start of native model loading |
| `first_load_us` | Start of native model loading | End of native model loading |
| `first_first_token_us` | Start of native model loading | First generated token |
| `first_request_to_first_token_us` | Submission to the local generator | First generated token |
| `first_ms` | Start of the measured request | Worker release and completion checks |

The submission interval includes scheduling, memory checks and verification
of installed files. The first token can precede the full answer preview.
Library initialization for the timing probe happens before submission.
File pages may already be cached. The probe sums durations before rounding
down to microseconds, so the reported sum can differ by one microsecond
from the sum of the two displayed intervals. Use a matching pair of app
and test APKs built together with the current measurement script.

Peak PSS is sampled every 200 ms and
may miss shorter peaks. Interrupting the long request measures cancellation
through worker release, excluding user interaction time.

On Android 10 or newer, add `-RepeatPolish` to repeat the same polishing
request five times in total. Each run opens a fresh session. The probe
checks thermal status before each request in this mode and refuses to
start another at severe or higher status. Compare all five output lengths,
decode rates and thermal samples. Short runs and emulator data do not
establish sustained performance on a handset. Remove the test APK and
restore the normal Debug app after measurement.

### Typing during a local request

On a dedicated offline Android 10+ device use the matching Debug app
and instrumentation APK. The native timing hook is optional for this
check. Follow the installed-model setup above. Enable learning, leave
incognito mode and select the Debug IME with built-in Chinese full Pinyin.
Keep the screen unlocked, close the assistant and use the following
command from the repository root.

```powershell
./tools/local-models/measure-typing.ps1 -Serial $serial -Model qwen3-0-6b
```

This restarts the app. The test opens its own empty editor, warms up
the keyboard, then compares ordinary keys before a request, during
generation and after cancellation and worker release. Each phase
uses the same visible keyboard for three 19-key sequences, checks
the composing span and letters, then clears composition without
selecting a candidate. The model receives a separate fixed public
question. It never receives editor data. The handset path does not
switch IMEs or enable settings. Restore the original keyboard afterwards.

The report gives median, p95 and maximum times in microseconds for
touch dispatch, dispatch thread CPU time, the editor callback and the
next frame callback. Dispatch includes finding a visible key. Frame
callbacks do not measure display presentation. The active phase starts
after the loading callback and includes any remaining prompt processing.
A short generation that ends before cancellation invalidates the run.
This is a contention test, separate from checking whether an application
restarts the input connection or the system kills the IME.

## Download authority

The user confirms each download after seeing the source, revision, exact sizes
and applicable license. `LocalModelDownloadTransport` issues bounded public GET
requests from exactly three reviewed project release tags on GitHub.
Only the exact file URL can redirect, once, to a repository-bound release
asset over HTTPS on port 443. Upstream links are attribution only.
Requests carry no credentials, cookies,
drafts or device content. The transport validates each redirect and requires
unambiguous range and encoding headers. Each HTTP call is bounded by the time
remaining in the 45-minute transfer window and the normal per-call limit.

For a project release the first range starts from the pinned GitHub URL.
Only a permitted redirect followed by valid range headers allows further
ranges of that open file to use the same asset URL. The URL remains in
memory only. Reuse requires a single parseable UTC expiry (`se`) more
than 90 seconds away. The monotonic window ends 90 seconds before that
expiry or after 30 minutes, whichever comes first. Reads do not extend
the window. Every GET still requires the server to authorize it. The next
range after local expiry starts at the pinned release again. File changes, closure and a new
confirmation always start fresh. The asset cannot redirect again. This
does not authorize retry on failure or resumption after leaving the page.
Each range requires independent length, encoding and offset checks.
Publication requires all file digests and the model metadata checks.

The first range of each model file is at most 1 MiB on GitHub or
512 KiB through the relay. This applies to individual decoder files
and confirmed resumes too. After twice the starting size has arrived,
a range taking less than six seconds doubles the next size up to 8 MiB.
Above 24 seconds the next size halves, bounded by 256 KiB and the initial
size. This reduces the risk of exceeding the 75-second call limit. The next range always starts at the exact
offset reached. No failed request is retried automatically.

| Source | Revision | Bytes | License |
| --- | --- | ---: | --- |
| `csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17` | `2365baeacb507f821a0c8120fcee3d484dba7a07` | 239,549,735 | FunASR Model Open Source License 1.1 |
| `unsloth/Qwen3-0.6B-GGUF` | `50968a4468ef4233ed78cd7c3de230dd1d61a56b` | 396,705,472 | Apache-2.0 |
| `unsloth/Qwen3-1.7B-GGUF` | `d7f544eead698dbd1f15126ef60b45a1e1933222` | 1,107,409,472 | Apache-2.0 |
| `unsloth/Phi-4-mini-instruct-GGUF`, split for ZeroInput | `78eb92a46fc37e6b524df991ed9aca9bc6aa7b80` | 2,491,874,464 | MIT |
| `Qwen/Qwen3-4B-GGUF`, split for ZeroInput | `bc640142c66e1fdd12af0bd68f40445458f3869b` | 2,497,280,448 | Apache-2.0 |

Large weights were split with the pinned llama.cpp revision using
`llama-gguf-split --split --split-max-size 1800M`. The largest resulting file
is 1,807,023,424 bytes. Split sizes include the new metadata. The source
license and attribution accompany the four assets and their SHA-256 manifest.
The source file pages publish the matching input SHA-256 values.
[Phi-4-mini Q4_K_M](https://huggingface.co/unsloth/Phi-4-mini-instruct-GGUF/blob/78eb92a46fc37e6b524df991ed9aca9bc6aa7b80/Phi-4-mini-instruct-Q4_K_M.gguf) · [Qwen3-4B Q4_K_M](https://huggingface.co/Qwen/Qwen3-4B-GGUF/blob/bc640142c66e1fdd12af0bd68f40445458f3869b/Qwen3-4B-Q4_K_M.gguf)

The adapter pins `resources-local-gguf-20261210-v1` for both split models,
`resources-local-gguf-20261213-v1` for Qwen3-1.7B and
`resources-local-models-20261214-v1` for SenseVoiceSmall and Qwen3-0.6B.
It accepts a direct HTTPS hop from that repository's `github.com` download entry to the
observed `release-assets.githubusercontent.com` object path for repository
ID `1358954728`. Anonymous 64 KiB range requests matched all four local shards.
[GGUF resource release](https://github.com/yixunfei/zero-fish-input/releases/tag/resources-local-gguf-20261210-v1)

The [Qwen3-1.7B release](https://github.com/yixunfei/zero-fish-input/releases/tag/resources-local-gguf-20261213-v1)
uses the original Unsloth filename and SHA-256
`b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897`.
The upstream revision remains visible alongside the distribution tag.
This change preserves the installed profile and never retries a failed
download through a second origin.

GitHub's upload digests matched the weight and all three companion files.
Anonymous HTTPS requests verified the first and last 64 KiB and the first
three full 8 MiB ranges against the local file. Several settings downloads
timed out. An API 29 x86_64 emulator subsequently cancelled a live transfer,
confirmed a fresh download and installed all 1,107,409,472 bytes through
settings. A fresh lease passed verification. With networking disabled, the
same installation passed desktop chat, Chinese editing, stop and retry,
consecutive keyboard replies and explicit insertion. Availability on other
networks and devices can vary.

The [SenseVoiceSmall and Qwen3-0.6B release](https://github.com/yixunfei/zero-fish-input/releases/tag/resources-local-models-20261214-v1)
contains the unchanged ONNX model, token table and GGUF file, both licenses,
upstream attribution and checksums. GitHub reported the expected sizes and
digests for all seven assets. Anonymous requests matched the first and last
64 KiB of each model file and the token table. Installed fingerprints stay
unchanged. Existing installations require no further download.

Both downloads passed through settings on an API 29 x86_64 emulator.
The first SenseVoice request failed before receiving data. On the next
attempt, four interruptions retained the complete 239,233,841-byte ONNX
file while waiting for the token table. Each retry required confirmation.
Offline transcription with that installation reproduced the public Mandarin
sample including punctuation. A separate silent microphone test covered
denial, grant, a new hold, cancellation, timeout and removal during recording.
The Qwen3-0.6B test cancelled a transfer and confirmed a new download. That
installation passed offline assistant chat, English polishing, Chinese
rewriting, stop and retry, consecutive keyboard replies and explicit insertion.

Before this change, the pinned SenseVoice export passed a complete Windows source verification.
All 29 model ranges reached the approved CDN through the Hugging Face origin
and combined to the declared ONNX length and SHA-256. The token table matched
its own length and SHA-256. This host evidence and direct Android source
availability are recorded independently. The cellular emulator probe had a
default route and still timed out before receiving bytes. An ARM64 tester subsequently
downloaded and used SenseVoiceSmall in the app and confirmed basic offline
chat with Qwen3-0.6B. The Debug catalog also allows Qwen3-1.7B,
Phi-4-mini-instruct and Qwen3-4B. Each split model passed installation with
both pinned shards, offline keyboard follow-ups, explicit insertion, Chinese
editing, cancellation and leased deletion on API 29 x86_64 with verified
files staged offline. In separate API 29 x86_64 runs the settings screen
downloaded both split models from the pinned project release. Each run
cancelled a partial download, required a new confirmation, installed both
shards, verified a fresh lease and removed the model. Direct handset
downloads of the three larger models remain to be tested. Release downloads
stay closed.

The catalog pins each file's original name, exact length and SHA-256. The store
stages and verifies files under `noBackupFilesDir` before switching the active
pointer. Cancellation or an invalid update preserves the last verified
version. Removing a model unpublishes it and postpones deletion for any native
reader that still has a lease. Release availability is checked in ascending
download order after real-device-runtime and model-management verification.

The offline list rounds download totals to decimal MB or GB. Both the details
and download confirmation retain exact bytes. The list, details and consent
(including resume) recommend total device RAM for chat models only. The
initial targets are 4 GB for Qwen3-0.6B, 6 GB for Qwen3-1.7B and 8 GB for
Qwen3-4B. Phi-4-mini provisionally shares the 8 GB target based on the same
estimated working set. These are planning estimates pending handset tests.
Displaying them reads no device RAM, starts no inference and has no effect on
download eligibility or the release fingerprint.

The model details dialog reads the compiled catalog offline, including for
candidates that are still under review. It shows the model's role, published
parameter scale, weight format, languages, download and installed file sizes,
source revision, license, model card, release fingerprint and ordered file
digests. For both split models it shows the upstream quantization repository
and exact revision alongside the GitHub download tag. The confirmation uses
the same text. The release fingerprint identifies the installed weights and the
app's inference contract. The confirmation dialog shows the model's purpose
and the additional space needed to stage an update alongside the active
version.

Model settings show the initial connection, cumulative decimal MB and
percentage across the download, the current file for multi-file models,
and verification before publication. A request timeout or expiration of
the 45-minute transfer deadline produces the timeout message. Connection
failure, cancellation, low storage and failed verification have separate
messages on the affected row. A retry asks for consent again. The status
uses local resource strings, without response URLs or exception details.

On 2026-12-13 the user approved manual resume within the current settings
page. An interrupted connection or timeout can leave one incomplete staging
directory per model. The row displays retained and remaining bytes. Only the
same live row for the exact release can reclaim that directory. Continuing
requires another confirmation and a fresh request to the pinned origin.
The worker evicts idle sockets from its dedicated client before the first
request of each transfer. A socket from a lost network can otherwise still
be available in the pool. Ranges within that transfer can reuse connections.
There is no background retry, saved download URL or persistent resume index.
The worker checks remaining space, verifies completed files again, hashes
the partial file from byte zero and requests only its missing suffix. All
file digests and model metadata must pass before publication.

Cancel, discard, removal and stopping the settings page revoke the row.
Cleanup runs on the storage worker. A new page cannot reuse those files,
even during cleanup. A process restart removes abandoned staging directories
on the next store recovery. Verification or storage failure discards staging
and leaves the active installation intact.

The optional screen-on checkbox starts unchecked for every confirmation,
including retries. Only the corresponding transfer while the settings
activity is resumed can hold the window flag. The flag covers the final
installation checks and clears on pause, cancellation, failure or completion.
The application does not change the system timeout or acquire a wake lock.
Manual screen-off still stops the page and discards the partial download.

On a disposable API 29 x86_64 emulator, the host disconnected the data
network during a live Phi-4-mini download. After the connection returned,
the settings confirmation resumed the same file from 2,016,256 bytes.
The file grew to 2,573,294 bytes before explicit cancellation removed it.
A second run with Qwen3-4B advanced from 1,018,727 to 1,634,934 bytes.
The complete suffix, digest and installation checks used offline range
replay with all three project-hosted models.

For the split-file installation test, set `publicModelInterruptionId` to
the reviewed split model ID and `publicFinishSplitDownload=true` on a
disposable emulator. The host disables and restores the network on the
`disconnect` and `reconnect` events. The test verifies a new confirmation,
installation, release identity, file order, lengths and a fresh verified
lease. Setting `publicSplitPrefixReplay=true` additionally requires the
approved files in the private CPU test fixture directory. In this mode
the test reports a `seeded` byte count before downloading the actual
suffix from the project release. Only that suffix tests the live network.

With prefix replay, the second file of Phi-4-mini resumed at a cumulative
2,480,340,288 bytes and Qwen3-4B at 2,485,304,406 bytes on API 29 x86_64.
Both installations passed offline desktop questions, polishing and
keyboard insertion. A separate attempt to start Phi-4-mini without fixtures
timed out before the planned interruption.

The opt-in `installFromAnEmptyPageWithExplicitNetworkRetries`
test takes `publicModelFromZeroId` on an isolated emulator. It rejects
installed or staged files for that model and the CPU fixture directory.
The test can press the download or resume button and accept the terms up
to seven times in one hour. Only a displayed timeout or unavailable source
allows another confirmation. The app has no automatic retry. The test
records public byte counts, verifies the ordered files on a new lease
and removes the installation unless `keepPublicModel=true` is specified.

With adaptive ranges on API 29 x86_64, Phi-4-mini resumed from
1,368,391,680 bytes after one network failure. The first Qwen3-4B run,
including three controlled disconnections, exhausted the test's retry
budget at 138,914,349 bytes. On a new page it timed out twice before
receiving data, then downloaded both files. These successful runs installed
2,491,874,464 and 2,497,280,448 bytes respectively, all from the pinned
project release. This verifies the current emulator path and leaves
handset network behavior to be tested separately.

An explicit offline check verifies the length and SHA-256 of every installed
file on the storage worker. Leaving settings cancels the scan. Ordinary
refreshes inspect active pointers, file types and lengths on the same worker
without reading model contents. Acquisition checks all files for missing or
truncated shards before hashing any weights. A failed refresh check, scan
or acquisition excludes that installation from inference and leaves its
files available for rechecking, replacement or removal. The in-memory failure
belongs to the exact installation directory. A stale reader cannot flag a
replacement with the same fingerprint. After process restart, inference
verifies the files again before loading them.

## Model-conditioned carriers

The public interval reference is retained under `tools/local-models/`. It is a
host research artifact. Both carrier menus explain that model generation and
recovery are unavailable. Production eligibility requires
independent protocol review, corpus and cross-ABI evidence, and explicit
approval.
