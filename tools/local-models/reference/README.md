# Android replay of the public Mandarin vector

This standalone experiment checks the [frozen Mandarin context vector](../interval-reference.md#frozen-mandarin-context-vector).
It accepts one rejected public calibration sample. Its text fails factual
review. A successful run only shows agreement for that sample. The probe,
credential fixture and reference kernels stay out of the application.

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
digest pins plus the locked upstream archive. The CPU reference uses
one thread, FP32 attention caches, batches of 32, no flash attention,
strict floating point evaluation and the fixed implementations of the
dot product, softmax, SiLU and SwiGLU. On ARM64, three link wrappers
select the generic quantization routines described in the
[kernel comparison](../interval-reference.md#android-arm64-reference-arithmetic).

## Run the check

Set `$model` to the local approved Qwen3-0.6B Q4_K_M file. It must contain
396,705,472 bytes and have SHA-256
`ac2d97712095a558e31573f62f466a3f9d93990898b0ec79d7c974c1780d524a`.
Set `$serial` to the dedicated test device from `adb devices`. Turn off
Wi-Fi and mobile data. An unrecognized network status stops the test.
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

Expect eight sections, 733 rows including seven explicit stops and a
trace digest of `75502e1297874c1c5b100786d57cc991ee9ae4f5a04abd894599f5217a9fd39f`.
The digest covers exact visible text, token IDs, UTF-8 widths and every
conditioned frequency in order, including alternatives the encoder did
not select. It does not cover discarded logits. The JVM must recover the
expected 25 public bytes and reject the wrong password and changed tag
before the host prints a result. No test accepts a user password or draft.
Keep physical device results separate from CPU emulation.

## Compact envelope calibration on the host

This separate experiment uses synthetic rows and a recorded public CPU
trace. Build the Debug
classes for `security` and `ime-core` first. Use the same Gradle user home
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
carrier. The recorded test runs without inference. It checks a different
profile from the Android replay above.
The JVM checks the recovered public sample and rejects changes to the
password, binding and tag. Rust and the JVM also exchange fresh envelopes
for 1, 25, 28, 29, 92, 93 and 156 bytes independently of the carrier.
The next bucket exceeds the one-byte wire length. These checks exercise
the transport only. They cannot establish language quality or model capacity.
