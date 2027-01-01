# Building and verifying offline speech

Start in the repository root with the [normal build prerequisites](../../README.md)
and the [locked reduced runtime](../onnxruntime/README.md). The host prepares
the source trees, headers and libraries. The phone only downloads model data.
Rust 1.99.1 was used with the following targets.

```powershell
rustup target add aarch64-linux-android thumbv7neon-linux-androideabi x86_64-linux-android
./gradlew.bat :app:assembleDebug :app:assembleRelease -PrequireRime=true -PresourceBundle=lite --no-parallel
```

The standard build includes tinyasr and the sherpa-onnx SenseVoice CPU
reader. The latter uses the existing model files and reduced ONNX Runtime.
The build extracts Eigen from the same revision used by ORT. It verifies
each Rust source file instead of fetching the upstream tree with all its
model weights. Rust compilation requires no additional crates. The
ARMv7 target enables the NEON instructions that tinyasr uses directly.
For Rust toolchain upgrades, check the bundled standard library notices
against `share/doc/rust/COPYRIGHT-library.html` in the selected sysroot.

## Local VoxNexus verification

Use an isolated Debug emulator with no installed models. A verification
build also contains the VoxNexus SDK. The model has no download source.
Do not publish these APKs or the generated files. The official gated
VoxNexus models are not used.

The two host inputs are the public
[14M Mandarin archive](https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-streaming-zipformer-zh-14M-2023-02-23.tar.bz2)
and the Windows CPython 3.12 x64 wheel from
[MNN 3.6.2](https://pypi.org/project/MNN/3.6.2/#files).
Place both under `.tmp-evidence/voice-inputs`. Use 64-bit Python 3.12
for the converter. The script verifies both inputs, extracts only the
converter and four data files, pins the generated metadata UUIDs and
checks the exact output hashes. It requires a new output directory.

```powershell
$inputs = ".tmp-evidence/voice-inputs"
python tools/local-models/prepare-vox-fixture.py "$inputs/sherpa-onnx-streaming-zipformer-zh-14M-2023-02-23.tar.bz2" "$inputs/mnn-3.6.2-cp312-cp312-win_amd64.whl" "$inputs/voxnexus-zipformer-zh"
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest -PverifyVoxNexus=true -PrequireRime=true -PresourceBundle=lite --no-parallel
```

Use the Debug app's private `no_backup/local-model-cpu-probe` directory
for instrumentation fixtures. Place the four MNN files under
`voxnexus-zipformer-zh/`, the two upstream gzip files under `tinyasr-zh/`
and the existing SenseVoice model and tokens at the root. Keep
[zh.tzf.gz](https://raw.githubusercontent.com/dkaraush/tinyasr/c2e03f26442ab2e4b9e14c3919a85eede2f86d84/models/zh.tzf.gz)
and [silero_vad.onnx.gz](https://raw.githubusercontent.com/dkaraush/tinyasr/c2e03f26442ab2e4b9e14c3919a85eede2f86d84/models/silero_vad.onnx.gz)
compressed. The app checks them against the
[reviewed file list](../../app/src/main/kotlin/dev/zeroinput/ime/localmodel/SpeechModels.kt).
Use the existing [SenseVoice release](https://github.com/yixunfei/zero-fish-input/releases/tag/resources-local-models-20261214-v1)
for `model.int8.onnx` and `tokens.txt`. The sample
`corpus/0.wav` is the same fixed synthetic Mandarin recording as the
quality test. The test checks its SHA-256 before use.

Disconnect the emulator and use the AndroidJUnitRunner arguments
`-e publicExtraSpeech <choice>` for
`LocalImeDictationPlatformTest#extraSpeechEnginesUseTheVerifiedLeaseAndRejectCancelledOrDamagedInput`.
Run each of `tinyasr-zh`, `sherpa-onnx-sensevoice` and
`voxnexus-zipformer-zh` separately. The latter requires the verification
build. Use `-e publicExtraChoices true` for
`LocalModelDownloadPlatformTest#extraSpeechChoicesSurviveRecreationAndOnlyRemoveTheirOwnInstallation`.
Only a clean test device should run installation and removal tests.

To regenerate the test recording locally, run PowerShell 7 on Windows
with Microsoft Huihui Desktop installed. The script checks the recorded
PCM against the pinned WAVE digest before creating a new output file.

```powershell
New-Item -ItemType Directory -Force "$inputs/corpus"
./tools/local-models/prepare-speech-sample.ps1 -OutputFile "$inputs/corpus/0.wav"
```

The Android tests replace microphone input with this recording. They
exercise the production hold, cancellation, inference and commit path.
Use a physical device for real microphone, latency and memory checks.

To test a live transfer separately, use a fresh, connected emulator
without any fixture directory. Run
`LocalModelDownloadPlatformTest#installFromAnEmptyPageWithExplicitNetworkRetries`
with `-e publicModelFromZeroId tinyasr-zh`. Each retry reopens the
confirmation dialog on the same direct source. A replay using local
fixtures only verifies installation, integrity and interruption handling.
