# Public Mandarin vectors on Android and the host

This standalone experiment checks the [frozen Mandarin context vector](../interval-reference.md#frozen-mandarin-context-vector),
the [compact drawing questions](../interval-reference.md#compact-public-answers-from-the-visible-question)
or the [botanical drawing vector](../interval-reference.md#botanical-drawing-vector-and-two-controls).
All three public samples failed factual review. A successful run shows agreement
for the selected sample only. The probe,
credential fixture and reference kernels stay out of the application.

## Previously unseen public messages

The [independent receipt contract](public-receipt.md) reuses the compact
Mandarin context profile. Build the current probe below with both incremental
prediction and batch replay. Build the ordinary Debug app from the same
checkout first. The command line uses its compiled executor, AI request
handle, security and IME classes. Android uses those classes in the matching
Debug APK. Keep these experiments on dedicated
offline test devices. No personal data or user credentials are accepted by
the Python commands.

Set `$model` to the pinned public model, `$hostProbe` to the host executable,
`$probe` to the matching Android executable, `$apk` to the Debug APK and
`$writerSerial` and `$readerSerial` to distinct offline devices of that ABI.
Use fresh directories and stop on any nonzero exit.

```powershell
$ref = 'tools/local-models/reference'
$out = 'build/public-fresh'
python -I -S -B "$ref/art/build_fresh.py" "$out/host"
python -I -S -B "$ref/art/check_fresh.py" "$out/host"
python -I -S -B "$ref/art/fresh.py" --build "$out/host" --model $model --probe $hostProbe
python -I -S -B "$ref/art/build_fresh.py" "$out/android" --android
python -I -S -B "$ref/art/check_fresh.py" "$out/android" --serial $writerSerial --apk $apk
python -I -S -B "$ref/art/fresh.py" --build "$out/android" --model $model --probe $probe --apk $apk --sender $writerSerial --reader $readerSerial --scene 3 --negative
python -I -S -B "$ref/art/fresh.py" --build "$out/android" --model $model --probe $probe --apk $apk --sender $readerSerial --reader $writerSerial --scene 9
```

Build the reader first. Its digest covers the DEX or concatenated JVM
classes in filename order. The judge chooses a public issue number, a
random 16-byte credential identifier and 1–156 random bytes (default 25)
after checking the reader. Scenes 0–11 cover everyday descriptions,
times, objects and notices. They share drawing questions and do not count
as independent quality evidence. The sender generates its own salts and
nonce. The receiver reads only the credential identifier and a big-endian
u16 length followed by exact visible UTF-8. The sender also independently
replays the final bytes through batch prediction and checks the recovered
payload before output. Both roles run in fresh directories. Android uses
lowercase hexadecimal in both directions to avoid Windows adb translating
control bytes. The host uses binary input and hex output. The judge checks
the openings and compares the original bytes after receipt. It also checks
the [public prediction tables](public-receipt.md#prediction-agreement).
Require `same_rows` on each successful delivery. Missing, duplicate or
different evidence fails the test even when the returned bytes match.

For a separate timing comparison add `--reuse`. In this mode the sender
retains up to 8 × 512 public candidate rows in memory for this request
only. It retokenizes the completed document, compares every opening,
prefix and answer token, then verifies interval completion, stop positions,
canonical tail, authentication and payload with the retained rows. This
saves a second model pass on the sender but cannot test single-step versus
batch agreement there. The independent reader always regenerates its
own predictions from visible text in a fresh process. Keep full replay
as the default and report the two timings separately.

Use `--workspace` to run each role on an isolated instance of the app's
single model executor. The existing IME operation gate starts before
model verification. The carrier reservation takes the remaining budget.
Probe requests check cancellation and the judge checks the gate again
after release. A running native batch may finish before cancellation
takes effect. Expiry (exit 5) suppresses all output bytes. The judge
consumes the preview or result once and verifies a duplicate is denied.
The command-line process alone waits for completion. This tests scheduling
and publication without an editor binding, model store, UI or human review.
The parser smoke tests require exit 10 for unavailable weights so that
startup failures cannot pass as a missing model.

To check the Android store separately, stage the pinned public GGUF as
`no_backup/local-model-cpu-probe/Qwen3-0.6B-Q4_K_M.gguf` in the Debug app
on the disposable offline emulator. Run the instrumentation class
`dev.zeroinput.ime.localmodel.LocalModelCarrierPlatformTest` with
`-e publicCarrierLease true`. It uses an isolated store, a real lease and
synthetic output to test low memory, deletion during work and reopening.
Remove the staged fixture after the test.

Require a delivery record and successful exit. With `--negative`, also
require four silent rejections (wrong credential, changed heading, body
and tail), an injected one-step capacity limit and cancellation after the
first prediction. The judge then simulates NFC, NFKC, folded paragraph
breaks, removal of the last character and a section swap. A byte-identical
result is marked unchanged. Each changed document must be rejected in a
fresh reader without output. These are local transformations only.
No extra generation attempts are made. Elapsed process times
exclude file staging. Phase times include model verification and first
tokenization in preparation, inner and outer derivations in sealing, then
generation, full self-check and receiver recovery. The per-run 100-second
screen is a pilot measurement. P95 requires a separate series.
Without `--workspace` only the outer reference timeout applies.

### In-flight CPU cancellation

Use a fresh output directory per run. The lifecycle executable and DEX
are separate from both trial roles. Use the pinned weights and the same
CPU probe as the timed short trials.

```powershell
python -I -S -B "$ref/art/check_lifecycle.py" "$out/stop-host" --model $model --probe $hostProbe
python -I -S -B "$ref/art/check_lifecycle.py" "$out/stop-device" --model $model --probe $probe --serial $writerSerial --apk $apk
```

Each case loads the real model and dispatches a prediction for one public
question. The test closes the workspace and separately signals cancellation,
low memory or deadline expiry through the shared executor. Pressure and
expiry are injected directly into the task. The five-second release bound
is a test timeout. Check that another job is refused during prediction,
the child process terminates, late synthetic bytes are erased, the old
workspace token cannot publish and a new prediction completes on the same
worker. The report gives milliseconds from stop initiation to the terminal
callback. This measures the standalone child process on that device.
It does not exercise a real system memory warning or an in-app JNI session.

### Short public prompt comparison

The [short profile](public-receipt.md#short-prompt-variant) uses a separate
build directory. Both roles must select it explicitly. Keep the baseline
reader from the previous steps for the mismatch test.

```powershell
python -I -S -B "$ref/art/build_fresh.py" "$out/short" --android --short
python -I -S -B "$ref/art/fresh.py" --build "$out/short" --short --model $model --probe $probe --apk $apk --sender $writerSerial --reader $readerSerial --scene 3 --workspace --reuse
python -I -S -B "$ref/art/fresh.py" --build "$out/short" --short --model $model --probe $probe --apk $apk --sender $readerSerial --reader $writerSerial --scene 9 --workspace --reuse --mismatch "$out/android"
```

`--mismatch` runs one explicitly selected negative check **after**
successful receipt. Require `profile_rejected` and process success.
The test fails if the other reader times out, exits abnormally or
returns any bytes. The judge never uses another profile to recover
from a failed delivery.

#### Checking all eight sections

Use the separate [per-section profile](public-receipt.md#per-section-public-trial)
with the same short prompt and two offline devices. Keep the original
short build available for the explicit mismatch check.

```powershell
python -I -S -B "$ref/art/build_fresh.py" "$out/sectioned" --android --short --sectioned
python -I -S -B "$ref/art/fresh.py" --build "$out/sectioned" --short --sectioned --model $model --probe $probe --apk $apk --sender $writerSerial --reader $readerSerial --group brief --size 25 --workspace --reuse --prefix both --section-check
python -I -S -B "$ref/art/fresh.py" --build "$out/sectioned" --short --sectioned --model $model --probe $probe --apk $apk --sender $readerSerial --reader $writerSerial --group brief --scene 3 --size 12 --workspace --reuse --prefix both --mismatch "$out/short"
```

`--section-check` selects scenes 0, 1, 5 and 11, the four failed sends
in an earlier 25-byte comparison. It also works with the original short
build when `--sectioned` is omitted. Each slot draws new public inputs
once. Report `generated / attempted` for eight-section completion and
`delivered / generated` for verified recovery. Keep this selected group
separate from full pilots. It cannot establish an overall success rate.

#### Full short-prompt pilot

To measure a first pass over all twelve public scenarios, run the following
after a successful single case. Each document has its own credential,
payload and salts. The two dedicated devices can work on different
documents concurrently. The reader has at most one pending document.

```powershell
python -I -S -B "$ref/art/fresh.py" --build "$out/short" --short --model $model --probe $probe --apk $apk --sender $writerSerial --reader $readerSerial --size 1 --workspace --reuse --pilot
```

The final JSON counts attempts, complete carriers and exact deliveries.
No completion means a null recovery rate. The report lists per-scene
outcomes including early model stops, empty candidate rows, capacity
limits, incomplete section coverage, other invalid results and expiry.
For a capacity failure, each new sender reports a fixed exit code. The
judge records the corresponding `limit` and counts it in `capacity_limits`.

| Exit | Limit | Stop condition |
| --- | --- | --- |
| 11 | `sections` | Another section was needed after the eighth |
| 12 | `answer_tokens` | One reply reached 512 tokens |
| 13 | `predictions` | The prediction budget was exhausted |
| 14 | `block_steps` | One block needed more than 2,048 steps |
| 15 | `tail_tokens` | No sentence ending was reached within 64 extra tokens |

Earlier exit 4 counts as `unspecified`. An early finish before all eight
sections are used remains `incomplete_sections` (exit 8). Failed runs
emit no partial carrier or prediction digest. Rebuild both trial roles
before running `--negative`, which requires exit 13 for the one-step
budget check. The host `check_fresh.py` tests all five limits with
synthetic predictions confined to a temporary JVM classpath.

Failed receipt stops the run
with a nonzero exit. A send already in flight can finish but no further
receipt is scheduled. The median and nearest-rank P95 cover delivered
cases only. For this small sample P95 equals the maximum. Report every
failure separately and retain the denominator. These timings do not
establish handset performance.

After single-case negative checks, replace `--size 1 --pilot` with
`--series` for the full sequence. The judge runs two independent passes
of all twelve scenes at each of 1, 12 and 25 bytes in that order. It
never replaces a failed sample. It stops after a pass with no delivery,
a workspace expiry or either direction over the 100-second P95 screen.
An incorrect receipt still aborts immediately. Check the final `stop`
field, attempted count and per-size denominators. A stopped sequence
must not be reported as 72 completed attempts.

If device staging fails, stop and recheck both dedicated devices,
including offline state. Keep the partial reports. Only after resolving
an infrastructure interruption, use `--skip-trials N` with the original
`--series` (1 to 71) or `--pilot` (1 to 11) to run the unattempted suffix
in schedule order. Include failed and in-flight slots in N. No earlier
carrier, credential or process state is restored. The new report counts
only that suffix and identifies its starting point. Combine the
individual case records once for overall percentiles. Keep every missing
receipt visible. Never use an offset to bypass a timing screen or a
failed protocol comparison.

### Public question groups and instruction reuse

Use `--group drawing` (default), `--group brief` or `--group phrases` for
the same twelve scenes. Each group keeps the original fact visible in the
first opening. The second uses shorter, topic-specific questions. The third
keeps the second group's situations and uses original alternative questions.
Before any third-group trial the judge checks their 32 selected words against
the prepared Wanxiang base table and its digest in
[sources.lock.json](../../dictionaries/sources.lock.json). This requires
the existing public dictionary assets from the build. No frequencies,
personal vocabulary or dictionary files enter either model process.

Build the probe from this checkout. Run the following comparison first on
each target. Omit `--serial` and supply a host executable for the host check.

```powershell
python -I -S -B "$ref/art/check_prefix.py" --serial $writerSerial --probe $probe --model $model
python -I -S -B "$ref/art/fresh.py" --build "$out/short" --short --model $model --probe $probe --apk $apk --sender $writerSerial --reader $readerSerial --group brief --scene 3 --size 25 --workspace --reuse --prefix sender --control --negative --mismatch "$out/android"
python -I -S -B "$ref/art/fresh.py" --build "$out/short" --short --model $model --probe $probe --apk $apk --sender $readerSerial --reader $writerSerial --group brief --scene 9 --size 12 --workspace --reuse --prefix reader --control
```

Require equal end flags, candidate IDs and relative scores for every row
across cold and reused, single-step and batched passes. Run the default
scene 3 first and require `pinned: true`. Its two batch passes must match
the Windows reference digest
`155460559d3a2f6cdf6d53879e43461fee1be7917e3a401e1f1debdfb77ff79d`.
This covers the eight brief prompts and suffixes of one through eight
tokens in the raw replay format below, including all 44 rows. Other
scenes are local comparisons only. The hash is confined to the judge.
It cannot verify or authorize a new message. The comparison also
requires rejection of an oversized, reassigned or mismatched instruction
and a replay that would need logits inside it. `--prefix` selects the
sender, reader or both for an isolated trial. It requires the short build
and the timed workspace. Keep this option separate from `--reuse`, which
only changes how the sender checks its own output. A divergent independent
receipt fails the run.

For a single Android trial, `--control` starts a separate ordinary model
process on the idle sender while the other device reads. This process
uses the same eight prompts. It samples the first 24 unfiltered ranked
tokens with the existing integer masses and a reproducible Python RNG
seed of `1301 + 8 * scene + section` (zero-based). It receives no payload,
credential, carrier answers or prediction history. A natural stop must
occur within 512 predictions per section and 120 seconds per document.
The judge reports an incomplete control separately. After a successful
receipt it reports only aggregate reply length, sections mentioning the
subject literally, review flags and repeated four-gram share in basis
points. These descriptive measures cannot establish factual correctness,
naturalness or readiness for real messages.

To include every scene in the ordinary comparison, run a separate
12-scene pilot with both flags. Keep its counts separate from the series.

```powershell
python -I -S -B "$ref/art/fresh.py" --build "$out/short" --short --model $model --probe $probe --apk $apk --sender $writerSerial --reader $readerSerial --pilot --control --size 25 --prefix both --group brief --workspace --reuse
```

The judge keeps the original openings for the ordinary arm even on an
expected generation failure. It runs both models on the sender in sequence.
Each independent receipt can overlap the corresponding ordinary control.
A receipt error aborts the pilot before publishing that comparison.
`controls.ordinary_outcomes` counts the controls separately. Only verified
deliveries with complete ordinary replies contribute to `controls.paired`
and the two sets of matched metrics. Both metric sets are null when there
are no pairs. Literal subject mentions count sections. Review flags count
rule hits, including multiple hits per section. The length and four-gram
statistics are medians across paired documents.

## Build

Use a trusted local checkout and a dedicated offline Android test device
without personal data. The examples use PowerShell on Windows with Python
3.11 or later, JDK 21, Android platform tools, NDK 28.2.13676358 and CMake
3.22.1. Run from the repository root after building the regular Debug app
with its pinned native sources. The commands reuse the existing Gradle
cache and local llama.cpp archive. Use a fresh build directory per ABI.

```powershell
$ref = 'tools/local-models/reference'
$abi = 'arm64-v8a'
$out = "build/public-replay-$abi"
$sdk = $env:ANDROID_HOME
$ndk = "$sdk/ndk/28.2.13676358"
$bin = "$sdk/cmake/3.22.1/bin"
$llvm = "$ndk/toolchains/llvm/prebuilt/windows-x86_64/bin"
$flags = @()
if ($abi -eq 'arm64-v8a') { $flags += '-DCMAKE_EXE_LINKER_FLAGS=-static' }
python -I -S -B "$ref/prepare_reference.py" $out
& "$bin/cmake.exe" -S $ref -B $out -G Ninja "-DCMAKE_MAKE_PROGRAM=$bin/ninja.exe" `
    "-DCMAKE_TOOLCHAIN_FILE=$ndk/build/cmake/android.toolchain.cmake" `
    -DCMAKE_BUILD_TYPE=Release "-DANDROID_ABI=$abi" -DANDROID_PLATFORM=android-26 `
    -DANDROID_STL=c++_static @flags
& "$bin/cmake.exe" --build $out --target context-probe --parallel 4
& "$llvm/llvm-strip.exe" --strip-unneeded -o "$out/probe" "$out/context-probe"
Get-FileHash "$out/probe" -Algorithm SHA256
```

Stop on any failed command. For an Android x86_64 emulator, set `$abi`
to `x86_64` before running the block. Use only the executable you built
and reviewed. The runner checks the ELF architecture and verifies the
bytes after copying. Those checks cannot establish its provenance.

The preparation step reads two exact upstream files, generates new
translation units and the 2,048-position RoPE table inside the build
directory, and leaves the app sources alone. CMake verifies the three
digest pins plus the locked upstream archive. The default CPU reference
uses one thread, FP32 attention caches, batches of 32, no flash attention,
strict floating point evaluation and the fixed implementations of the
dot product, softmax, SiLU and SwiGLU. On ARM64, three link wrappers
select the generic quantization routines described in the
[kernel comparison](../interval-reference.md#android-arm64-reference-arithmetic).

## Run the check

Set `$model` to the local approved Qwen3-0.6B Q4_K_M file. It must contain
396,705,472 bytes and have SHA-256
`ac2d97712095a558e31573f62f466a3f9d93990898b0ec79d7c974c1780d524a`.
Set `$serial` to the dedicated test device from `adb devices`. Turn off
Wi-Fi and mobile data. The runner checks for a single offline default
network status before copying files and again after the probe exits.
An unrecognized status at either check stops the test.
Allow roughly 401 MB of free device storage for the temporary files.

```powershell
./gradlew.bat :security:testDebugUnitTest --offline --no-parallel
$cp = python -I -S -B "$ref/prepare_host.py" "$out/host"
python -I -S -B "$ref/replay.py" --serial $serial --probe "$out/probe" `
    --model $model --carrier "$out/host/carrier.txt" --classpath $cp
```

The host preparation command needs a fresh output directory. It compiles
`PublicContext.java` against the existing Debug security classes and
exports only the visible carrier from the fixture. Keep the returned
classpath local. To repeat a run in the same shell reuse `$cp`.

The receiver gets no original paragraphs, predicted rows, sender state
or message file. It uses only the carrier, fixed public password and
matching profile with its model. Only the probe and public model are
copied to a random test directory under `/data/local/tmp`. The host
passes public tokenizer and prediction requests over ADB. It attempts
to remove both files and the directory on every exit. Disconnecting the
device can prevent cleanup.

Progress on stderr includes each device batch duration in milliseconds.
The probe times model evaluation, choice extraction and row output for
each section. The sum excludes loading, tokenization and host checks.
The whole check runs from device setup through cleanup and JVM verification.
Timing does not enter the trace or the final JSON on stdout. Only a
successful final report establishes a match for this run.

Expect eight sections, 733 rows including seven explicit stops and a
trace digest of `75502e1297874c1c5b100786d57cc991ee9ae4f5a04abd894599f5217a9fd39f`.
The digest covers exact visible text, token IDs, UTF-8 widths and every
conditioned frequency in order, including alternatives the encoder did
not select. It does not cover discarded logits. The JVM must recover the
expected 25 public bytes and reject the wrong password and changed tag
before the host prints a result. No test accepts a user password or draft.
Keep physical device results separate from CPU emulation.

### Compact drawing questions on Android

Use the same model and executable. Select `--drawing` explicitly in
both commands. The host builds the compact verifier with the Debug
classes from `security` and `ime-core`. The fresh output directory
contains only the compiled verifier and a 3,002-byte visible document.
Keep the original profile and this one separate. Neither mode attempts
to recognize or try the other carrier.

```powershell
./gradlew.bat :security:testDebugUnitTest :ime-core:compileDebugKotlin --offline --no-parallel
$drawingCp = python -I -S -B "$ref/prepare_host.py" "$out/drawing" --drawing
python -I -S -B "$ref/replay.py" --drawing --serial $serial --probe "$out/probe" `
    --model $model --carrier "$out/drawing/carrier.txt" --classpath $drawingCp
```

Expect eight sections, 410 predictions and zero explicit stops.
The expected trace digest is
`35fe44bb25717283f08a3ae3bfd5fe700ddec5137c9ba0b12169f8badbe8d6ad`.
The final prediction of each section is included even when it carries
no bits. After the trace matches, the compact reader must recover the
88-byte envelope and pass the public JVM checks for 25 bytes, including
rejection of changed binding, wrong passphrase and damaged tag. The
runner prints a JSON report only after all checks succeed.

### One-paragraph botanical questions on Android

Use the same executable and public model. Select only `--botanical` in
both commands. This uses the compact JVM checker with a different prompt,
filter and exact profile. No other profile is tried.

```powershell
$plantCp = python -I -S -B "$ref/prepare_host.py" "$out/botanical" --botanical
python -I -S -B "$ref/replay.py" --botanical --serial $serial --probe "$out/probe" `
    --model $model --carrier "$out/botanical/carrier.txt" --classpath $plantCp
```

The 3,331-byte document requires 457 predictions, including four explicit
stops. The expected trace digest is
`8e39b6a445d6ceea5f6c972f8e648bcc6cfa72d8b5b7dc1685fabd7177e9f1c8`.
The host checker below also verifies this second compact transport
vector. Neither control document is an input to the recipient.

## Regenerate both compact samples with live model predictions

Use the compact JVM checker from the drawing example above. Run one
sample at a time. These commands use the Android probe built above and
the same dedicated offline device. The host coordinates both processes.

```powershell
python -I -S -B "$ref/send_public.py" --profile drawing --serial $serial --probe "$out/probe" `
    --model $model --classpath $drawingCp
python -I -S -B "$ref/send_public.py" --profile botanical --serial $serial --probe "$out/probe" `
    --model $model --classpath $drawingCp
```

For Windows x64 with Visual Studio 2022 and CMake on the path, omit
`--serial` and use a native build in a separate directory.

```powershell
$win = 'build/public-sender-x64'
python -I -S -B "$ref/prepare_reference.py" $win
cmake -S $ref -B $win -G "Visual Studio 17 2022" -A x64
cmake --build $win --config Release --target context-probe --parallel 4
python -I -S -B "$ref/send_public.py" --profile drawing --probe "$win/Release/context-probe.exe" `
    --model $model --classpath $drawingCp
```

The test first authenticates a frozen public fixture to obtain the
opening paragraphs, outer salt, binding and envelope. A fresh sender
uses those inputs and asks the live model for every prediction. It
reuses the attention cache only for a single token appended to the
previous prefix. The host checks the resulting UTF-8 digest before
starting a fresh receiver. That receiver reconstructs its predictions
from the visible document. The host checks the frozen trace, verifies
the recovered payload and compares every visited sender row, including
the frequencies of unselected alternatives. The receiver also evaluates
the final prefix of each section, which a sender can skip at punctuation.

Only the final JSON indicates success. The times include host work and
pipe traffic. They exclude initial fixture validation and device staging.
This calibration deliberately reproduces two public samples that failed
quality review. It cannot take a custom message, password or prompt.

## Compare host replay with the single-thread reference

The host can replay the three frozen public documents with either one or
four batch workers. Use the Windows build above. For the compact drawing
document, reuse the visible file and JVM checker from the drawing example.

```powershell
foreach ($workers in 1, 4) {
    python -I -S -B "$ref/replay.py" --host-threads $workers --drawing `
        --probe "$win/Release/context-probe.exe" --model $model `
        --carrier "$out/drawing/carrier.txt" --classpath $drawingCp
    if ($LASTEXITCODE) { throw 'Public drawing replay failed' }
}
```

Use the corresponding carrier and classpath for each other document.
Select `--botanical` for the botanical sample and omit both profile flags
for the original Mandarin sample. The host option and Android `--serial`
are mutually exclusive. The four-worker executable mode rejects the sender
prediction command. Android builds exclude that mode.

Each host run checks `raw_sha256` against the frozen single-thread result
before calling the JVM. The digest covers an ordered JSON array with one
`[first, tokens, rows]` entry per visible section. The zero-based index
`first` selects the final prompt token. The integer array `tokens` includes
the entire prompt and answer. Each row lists the stop field and all 64
ranked token and score-difference strings exactly as emitted, including
on a stop. Serialization uses ASCII, commas and colons without whitespace.
Timings are excluded. This checks the quantized output of the probe.
It cannot compare unreported logits or certify a different model or CPU.

The existing conditioned trace, envelope and recovered public payload
must also match. A disagreement ends the run without trying another
thread count or profile. No new model or carrier format is enabled.

The Windows x64 Qwen3-0.6B Q4_K_M comparison produced byte-identical
batch arrays for all three documents. Both runs recovered the expected
25 public bytes per document. A second four-worker run reproduced each
raw digest and conditioned trace. The table shows the sum of batch times
in seconds. Some runs overlapped other builds and model processes, so
these measurements cannot predict phone latency.

| Public document | Rows | Stops | One worker | Four workers | Four workers, repeat |
| --- | ---: | ---: | ---: | ---: | ---: |
| Mandarin context | 733 | 7 | 482.767 | 133.854 | 123.333 |
| Drawing | 410 | 0 | 343.035 | 90.789 | 95.254 |
| Botanical | 457 | 4 | 370.475 | 103.021 | 95.622 |

The samples still fail factual review. Replaying them does not add
independent cases to the naturalness evaluation.

## Complete compact receipt on Android

This second path runs the tokenizer, model, candidate filtering, integer
interval decoder and authenticated opening on the test device. It uses
Android Runtime (ART) from the shell. The regular Debug APK supplies the
existing security classes on the classpath. The command neither installs
the APK nor launches the keyboard. Use only the trusted local Debug build,
probe and test DEX you built yourself. The copy checks detect changes in
transit and cannot establish that executable inputs are safe.

Use the same prerequisites and offline device as above, plus SDK platform
36, Build Tools 36.0.0 and about 510 MB of free device storage. Set
`$apk` to the locally built Debug APK. Use a fresh output directory.

```powershell
python -I -S -B "$ref/art/prepare.py" "$out/art"
foreach ($name in 'drawing', 'botanical') {
    python -I -S -B "$ref/art/run.py" --serial $serial --probe "$out/probe" `
        --model $model --apk $apk --dex "$out/art/classes.dex" `
        --profile $name --carrier "$out/art/$name.txt"
    if ($LASTEXITCODE) { throw 'Public replay failed' }
}
```

The preparation script exports the two visible documents separately
from the receiver DEX. That DEX includes the public calibration passphrase,
the model and profile identifiers, the two allowed document hashes and
the fixed prediction rules. It contains no recorded predictions, opening
paragraphs, salts or sender output. Preparation and the runner reject a
receiver DEX containing any of the expected prediction trace, envelope
or payload digests as literal hex or raw bytes. Rebuild older DEX files
before running this check. It guards against accidental inclusion and
assumes trusted local builds. The runner copies just the selected document,
model, probe, DEX and Debug APK to an isolated directory.
It attempts cleanup even on failure. A disconnected device may need
manual cleanup under `/data/local/tmp/zi-context-*`.

Both sides require an exact public carrier digest before inference.
The receiver derives the questions from the visible document, regenerates
the prediction trace, recovers the salt, length and envelope, and authenticates
the payload. It also requires rejection of the wrong public passphrase,
the other interval profile, changed binding and a modified tag. Only then
does it report the three digests it computed. The host compares them with
the frozen answers and checks both the row and stop counts. Require a
successful host exit and the final JSON report. The elapsed time includes
file transfers, inference, negative checks and cleanup.
These two calibration samples failed factual review and contribute no
independent cases to the language evaluation. This tool cannot process
private messages or certify a handset from an emulator run.

## Regenerating both compact samples in Android Runtime

This optional test performs the interval encoding and decoding on the
device in separate ART processes. It uses the same offline prerequisites
as the preceding receipt test. Use the incremental probe built for the
live sender test, the ordinary Debug APK, the receiver DEX from the
preceding example and the public JVM checker classpath `$drawingCp`.
The two public test documents have known factual errors.

```powershell
python -I -S -B "$ref/art/prepare.py" "$out/sender" --sender-classpath $drawingCp
if ($LASTEXITCODE) { throw 'Public sender preparation failed' }
foreach ($name in 'drawing', 'botanical') {
    python -I -S -B "$ref/art/run.py" --serial $serial --probe "$out/probe" `
        --model $model --apk $apk --dex "$out/art/classes.dex" `
        --sender-dex "$out/sender/classes.dex" --profile $name
    if ($LASTEXITCODE) { throw 'Public generation or receipt failed' }
}
```

During preparation the host recovers the original public salt and sealed
envelope from each authenticated test vector. Only the sender DEX includes
these inputs and the eight openings per vector. Neither DEX includes the
generated replies or recorded prediction rows. The build checks both
documents for accidental inclusion of the literal text in the DEX files.
These checks assume trusted local builds.

The sender accepts only a fixed profile name. It verifies the model,
binding and authenticated public payload before computing live rows.
The test reuses the frozen ciphertext and does not seal a new message.
The native predictor receives the public prompts and generated tokens.
The sender checks the complete document digest before writing its UTF-8
bytes as one hexadecimal line to preserve line endings across ADB.
The host checks and transfers just that document after cleaning up the
sender directory. A new process uses the separate receiver DEX with
the original model and profile. It receives no sender state or input
length. The receiver performs the same trace and negative checks as
above. The two documents have 3,002 and 3,331 bytes respectively.
`sender_ms` includes the first transfer and cleanup. `elapsed_ms` covers
both stages, including starting the second model process.

### Transfer between two offline Android devices

Prepare both DEX files as above. Connect two dedicated devices without
personal data. Disable Wi-Fi and mobile data on both. Build the probe for
each ABI in a separate directory. Set `$writerSerial` and `$readerSerial`
to distinct entries from `adb devices`, and `$writerProbe` and `$readerProbe`
to their matching binaries. Devices of the same ABI can use the same binary.
The APK only provides Java classes. Each device runs its own native probe.

```powershell
python -I -S -B "$ref/art/run.py" --profile drawing --model $model --apk $apk `
    --sender-serial $writerSerial --sender-probe $writerProbe --sender-dex "$out/sender/classes.dex" `
    --serial $readerSerial --probe $readerProbe --dex "$out/art/classes.dex"
if ($LASTEXITCODE) { throw 'Public device transfer failed' }
```

For the reverse test select `botanical` and swap the serials and probes.
Keep the DEX files in their original roles. Wait for the devices to cool
between runs. The reader must pass the offline, ABI and file checks before
generation and again before receipt. The sender directory must be removed
before the reader receives any files. Only the verified visible UTF-8
carrier passes between the two runs. Each side uses the same pinned model.

Require a final JSON report with `separate_devices` true. The `sender_abi`
and `abi` fields identify the sending and receiving architectures. The two
probe digests can differ. The sender time includes receiver preflight.
The elapsed time includes both transfers and cleanup. The script checks
distinct ADB serials without recording them. Confirm the physical devices
and their Android versions separately. Neither two emulators nor a mock
ABI test establishes interoperability between handsets.

## Compact envelope calibration on the host

This separate experiment uses synthetic rows and two recorded public CPU
traces. Build the Debug classes for `security` and `ime-core` first.
Use the same Gradle user home
and a local Rust toolchain with the locked dependencies already cached.

```powershell
cargo build --offline --locked --release --manifest-path tools/stego-vectors/Cargo.toml --bin compact-verse-fixture
python -B tools/local-models/reference/check_compact.py tools/stego-vectors/target/release/compact-verse-fixture.exe
```

The checker compiles both Java helpers in a temporary directory. It
regenerates the frozen carrier from the existing synthetic row fixture,
checks its SHA-256 and replays it on a new reader with no source argument.
For the [drawing questions](../interval-reference.md#compact-public-answers-from-the-visible-question)
it checks the frozen digest, decodes the recorded Qwen3-0.6B rows, opens the
recovered envelope with both implementations and reconstructs the exact
carrier. The `Public drawing capacity` line reports the
[per-section and per-block measurements](../interval-reference.md#measuring-capacity-on-a-public-path)
for this fixed path. The recorded test runs without inference and uses
the same compact profile as the Android replay with `--drawing`.
The [boundary fixtures](../fixtures/compact-context-boundaries-v1.json)
cover 1, 25, 28, 29, 92, 93 and 156 public bytes. Each case runs twice
through the synthetic predictor. One run uses the frozen Rust envelope
and outer salt. The other uses a fresh JVM envelope and outer salt.
Rust also opens the fresh JVM envelope, and the JVM opens a fresh Rust
envelope at each length.

Each synthetic receipt starts a new Python interpreter. Its only input
besides the fixed test code and classpath is the visible UTF-8 document
on standard input. The synthetic predictor contains no source paragraphs.
The JVM checker takes the recovered binding and wire, determines the
payload length after authentication and checks the public byte pattern.
The test runner compares the returned digest with the intended sample.
It requires empty output for a changed time in each bucket, truncation,
an extra newline and an envelope sealed with a different public password.
The next bucket exceeds the one-byte wire length. Synthetic rows provide
no evidence of language quality or the capacity of a real model.

### Compact length boundaries on Android

Use a dedicated offline device with the matching full Debug APK built
locally. Set `$serial` to its adb serial and `$apk` to the APK path.
Start with a fresh output directory. This exercise uses the existing
security and IME Debug classes, JDK 21 and Android build tools 36.0.0.
It requires no model download or native reference executable.

```powershell
$ref = 'tools/local-models/reference'
$out = 'build/public-lengths'
$cp = python -I -S -B "$ref/prepare_host.py" "$out/host" --drawing
if ($LASTEXITCODE) { throw 'Public JVM build failed' }
python -I -S -B "$ref/art/boundaries.py" "$out/reader" --serial $serial --apk $apk --sender-classpath $cp
```

The host reconstructs the seven frozen carriers and checks their hashes
before compiling a separate test DEX. Only that DEX and the Debug APK
are staged on the device. A fresh ART process reads each visible document
on standard input. It accepts only the seven reviewed document hashes.
The process reconstructs four synthetic choices using the Mandarin
filter and the integer weight rules. It uses the public test credential
and the compact context profile. The sender's JVM classpath, source,
salt, wire bytes, intended message length and answer digests stay on the
host. A literal scan of the DEX checks for accidental fixture inclusion.

For each document the reader checks the wrong phrase, wrong profile,
modified binding and tag. It also removes the final character and appends
a full stop in separate trials inside the reader. The parser must reject
both. Changing the visible time leaves the synthetic predictions unchanged
and must reach authentication and fail. Only then does the reader return
the two SHA-256 digests for the original envelope and authenticated payload.
The host checks both and rejects extra output. Separate process checks
require empty standard output for empty input, a truncated document, an
extra newline and a changed time in the largest case.

The seven cases passed on an offline Android 10 x86_64 emulator. The
156-byte case exercises a synthetic 216-byte envelope. It does not
establish a 156-byte payload capacity for Qwen or handset interoperability.
