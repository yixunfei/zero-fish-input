# Third-party notices

ZeroInput 自有源码使用 Apache-2.0。下列运行时组件和数据保持各自许可证；Rime 依赖由
`tools/bootstrap-rime.ps1` 固定并校验，模型资产由对应准备脚本及构建任务校验。
完整许可原文位于 [`LICENSES`](LICENSES)。

| Component | Pinned version | License | License text | Purpose |
| --- | --- | --- | --- | --- |
| Bouncy Castle lightweight crypto | 1.87 | MIT | `bouncycastle-MIT.txt` | Offline message AES/Kuznyechik/Twofish/Camellia/SM4 GCM, Argon2id and HKDF; no provider installation |
| Tink Android | 1.21.0 | Apache-2.0 | `Apache-2.0.txt` | Offline XChaCha20-Poly1305 with message-owned fresh nonces; no keyset storage or network adapters |
| OkHttp / Okio JVM | 4.12.1 / 3.6.0 | Apache-2.0 | `Apache-2.0.txt` | E4 opt-in HTTPS tools with socket-bound public DNS checks; no initialization networking or Android components |
| librime | 1.13.1 (`1c233581`) | BSD-3-Clause | `librime-BSD-3-Clause.txt` | 中文输入引擎 |
| llama.cpp and ggml | b7415 (`c45f89d5`) | MIT | `llama.cpp-MIT.txt` | Pure CPU generation for explicitly selected GGUF data. Build disables runtime backends, RPC, HTTP, tools and server. |
| [sherpa-ncnn](https://github.com/k2-fsa/sherpa-ncnn/tree/v2.1.15) | 2.1.15 | Apache-2.0 | [Apache-2.0](LICENSES/Apache-2.0.txt) | Streaming CPU recognizer. The build converts fatal reader exits into exceptions. |
| [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx/tree/330609dab49be6ee8b30702918ca7abbbad1286a) | 1.13.3 | Apache-2.0 | [Apache-2.0](LICENSES/Apache-2.0.txt) | Source-built CPU SenseVoice reader with local error handling and the existing reduced ORT. |
| [Eigen](https://github.com/eigen-mirror/eigen/tree/1d8b82b0740839c0de7f1242a3585e3390ff5f33) | 1d8b82b0 | MPL-2.0 | [Notices](LICENSES/onnxruntime-ThirdPartyNotices.txt) | Unchanged headers, same source as ORT, EIGEN_MPL2_ONLY. |
| [tinyasr](https://github.com/dkaraush/tinyasr/tree/c2e03f26442ab2e4b9e14c3919a85eede2f86d84) | c2e03f26 | Apache-2.0 | [Terms](LICENSES/tinyasr.txt) | Static Rust reader. Mandarin INT4 and Silero VAD (MIT) are downloaded separately. |
| [Rust standard library](https://github.com/rust-lang/rust/tree/1.99.1/library) | 1.99.1 | Apache-2.0 or MIT with third-party terms | [Notices](LICENSES/rust-stdlib.txt) | Linked statically into the tinyasr reader. |
| [VoxNexus-sherpa-mnn](https://github.com/VoxNexusAI/VoxNexus-sherpa-mnn/releases/tag/v0.1.1) | 0.1.1 | Apache-2.0 and bundled notices | [Notices](LICENSES/voxnexus.txt) | Local Debug verification only. MNN 3.6.2 and the C API. No official VoxNexus weights. |
| [ncnn](https://github.com/Tencent/ncnn/tree/c4193aadbbb56582aa87b1850dd3d98fb8fd936d) | c4193aad | BSD-3-Clause and bundled notices | [ncnn](LICENSES/ncnn.txt) | Static CPU kernels for Zipformer. OpenMP and Vulkan disabled. |
| kaldi-native-fbank | 1.22.3 | Apache-2.0 | `Apache-2.0.txt` | Offline log-mel feature extraction for keyboard dictation. |
| KissFFT | `febd4cae` | BSD-3-Clause | `kissfft-BSD-3-Clause.txt` | CPU FFT for kaldi-native-fbank. |
| darts-clone | librime bundled copy | BSD-3-Clause | `darts-clone-BSD-3-Clause.txt` | librime 数据结构 |
| rime-luna-pinyin | `46acf031` | LGPL-3.0 | `rime-data-LGPL-3.0.txt`, `GPL-3.0.txt` | 全拼词典 |
| rime-essay | `0766c929` | LGPL-3.0 | `rime-data-LGPL-3.0.txt`, `GPL-3.0.txt` | 词频数据 |
| Boost | 1.89.0 | BSL-1.0 | `Boost-1.0.txt` | librime 构建依赖 |
| OpenCC | `e5d6c5f1` | Apache-2.0 | `Apache-2.0.txt` | 离线简繁转换及 TS/ST 字符、词组数据 |
| LevelDB | `99b3c03b` | BSD-3-Clause | `leveldb-BSD-3-Clause.txt` | librime 用户数据 |
| yaml-cpp | `f7320141` | MIT | `yaml-cpp-MIT.txt` | 配置解析 |
| marisa-trie | `0d4e8ab5` | BSD-2-Clause（本项目采用双许可证中的 BSD 选项） | `marisa-trie-COPYING.md` | 词典数据结构 |
| AndroidX libraries | 见 `gradle/libs.versions.toml` | Apache-2.0 | `Apache-2.0.txt` | Android 运行时支持 |
| AndroidX ExifInterface | 1.4.1 | Apache-2.0 | `Apache-2.0.txt` | Bounded local photo orientation parsing; replaces the legacy platform EXIF parser, no networking or components. Small AndroidX library, pinned Maven coordinate; metadata is stripped after import. |
| AndroidX Test runner / JUnit extension | 1.6.2 / 1.2.1 | Apache-2.0 | `Apache-2.0.txt` | 仅模拟器/设备测试 APK；使用已有缓存，不进入应用运行时，无联网或采集路径 |
| Robolectric | 4.16.1 | MIT | `robolectric-MIT.txt` | Host JVM tests using Android JSON parsing; not included in application or device-test APKs. |
| Material Components | 1.12.0 | Apache-2.0 | `Apache-2.0.txt` | Android UI |
| kotlinx-coroutines core / core-jvm / android | 1.6.4 | Apache-2.0 | `kotlinx-coroutines-Apache-2.0.txt` | Transitive AndroidX coroutine runtime; offline, no implicit networking |
| Kotlin runtime | 2.1.21 | Apache-2.0 | `Apache-2.0.txt` | Kotlin 运行时 |
| PaddlePaddle PP-OCRv5 mobile recognition model | `ed152b8b495f84de93cda5709d768548a9127622` | Apache-2.0 (model card) | `Apache-2.0.txt` | 离线中文单字手写识别模型与派生字符表 |
| CMUdict spellings | `74790861f652b15e4ac49015a90074ad62a27690` | BSD-style | `cmudict-LICENSE.txt` | Offline English glide dictionary |
| Unicode Emoji / CLDR annotations | Emoji 18.0 / CLDR 48 (`acd6d88a`) | Unicode License V3 | `Unicode-V3.txt` | Complete RGI sequences and localized search metadata |
| Noto Emoji artwork | `e20cbc2bbec1926686be9f9bee7d1d2cfa1fea0e` | Apache-2.0 artwork; upstream flag terms | `noto-emoji-artwork-LICENSE.txt`, `noto-flags-LICENSE.txt`, `noto-emoji-OFL-1.1.txt` | Offline WebP images; no font binary bundled |
| Zinnia feature/scoring algorithm | `581faa8f6f15e4a7b21964be3a5ec36265c80e5b` | BSD-3-Clause | `Zinnia-BSD-3-Clause.txt` | Kotlin stroke recognizer adaptation |
| Tegaki Chinese stroke model data | 0.3 simplified-light / traditional | LGPL-2.1 | `Tegaki-LGPL-2.1.txt` | Offline simplified/traditional handwriting tables |
| rimeinn/rime-kaomoji expression data | `e66d8f26ee47b4a2a840983b7d71ed69b5ecf756` | LGPL-3.0 | `rime-kaomoji-LGPL-3.0.txt`, `GPL-3.0.txt` | 离线颜文字分类数据，原始与适配后的数据源码随 APK 分发 |
| Android NDK runtime | 28.2.13676358 | 多许可证 | `android-ndk-NOTICE.txt` | `libc++_shared.so` 与 native 运行时 |

The message implementation requires maintained Argon2id, generic GCM and XChaCha
primitives that Android's platform providers do not supply together. Bouncy Castle
and Tink are pinned Maven JARs, without Android components, initializers, native
libraries or automatic networking. Only lightweight engines and Tink's explicit
nonce AEAD are used; the system security provider list is unchanged. Tink's unused
optional Gson/annotation dependencies are not requested. Debug JAR input sizes are
7,337,657 and 3,334,699 bytes; release shrinking determines APK overhead. This
managed implementation retains provider/VM memory-erasure and side-channel limits;
the unusual generic GCM profiles carry no certification claim. Upstream sources:
https://github.com/bcgit/bc-java/tree/r1rv87 and
https://github.com/tink-crypto/tink-java/tree/v1.21.0.
Reviewed SHA-256 values on 2026-11-18:
`12d2d3dd82a9ec15e92ec7c7943ee64f6097c6dc12c07e984f1693b77565b9aa`
and `61d60f28640b16a92f74c5c34191432f639da4fd79ce7b50a4b7af35fbafaf7d`.
The independent host-only RustCrypto vector tool pins its crate graph in
`tools/stego-vectors/Cargo.lock`; none of those crates is shipped in an APK.

OkHttp is needed for actual-socket DNS enforcement; a separate DNS preflight with
the platform URL connection would permit rebinding. The maintained 4.x patch
keeps the project's Kotlin baseline and includes the upstream 4.12.1 certificate
distrust patch. Maven coordinates are fixed, no dynamic versions. Downloaded JAR
sizes are 791,976 bytes (OkHttp) and 359,580 bytes (Okio JVM); release shrinking
determines actual APK overhead. SHA-256 values reviewed on 2026-11-02:
`86706f20171c58167b4acca46a66a4039d6b7927543b5ed944b7311c3cb52de0`
and `67543f0736fc422ae927ed0e504b98bc5e269fda0d3500579337cb713da28412`.
The adapter retains platform TLS, has no telemetry, and disables retries,
redirects, proxies, cookies, caches and idle connection reuse. Offline input is
independent of both libraries. Sources remain Apache-2.0 compatible.

Rime 与颜文字的 LGPL 源数据随 APK 提供；Tegaki 笔画表的原始训练 XML、模型、构建文件和
适配脚本另随对应源码归档提供。ZeroInput 的独立源码仍采用 Apache-2.0。分发二进制时必须同时
提供本目录、`NOTICE`、`SOURCES.md` 及对应源码归档。

Robolectric is a maintained Android testing framework, pinned to Maven coordinate
`org.robolectric:robolectric:4.16.1`. It supplies Android API 28 behavior for AI
repository/controller JVM tests instead of mocking away parsing. Its MIT license
is compatible with this project. It adds host test dependencies and a large Android
framework cache, but no APK size, permissions, telemetry or runtime network path.
First setup resolves Maven dependencies/framework artifacts; cached tests run offline.
Updates require explicit version review; upstream license is retained from tag
`robolectric-4.16.1`.

OpenCC 的 `TSCharacters.txt`、`TSPhrases.txt`、`STCharacters.txt` 与 `STPhrases.txt`
从已固定且校验的 OpenCC 源码生成 APK 资产；每个文件的 SHA-256 同时固定在
`engine-rime/build.gradle.kts`。这些数据沿用 Apache-2.0，无新增运行时依赖、权限或联网路径。

九键的 `pinyin-syllables.txt` 在构建时由同一固定版本的 Luna Pinyin 词典提取，沿用该数据的
LGPL-3.0 许可；原始词典继续随 APK 提供。`engine-dictionary` 的算法和有限参考词表为 ZeroInput
自有 Apache-2.0 源码/数据，没有引入另一个第三方运行时或词典。

颜文字数据参考并改编自固定版本 `rimeinn/rime-kaomoji/opencc/kaomoji_category.txt`，保留文本中的
空格并调整分组，增加问候与晚安项；`KaomojiCatalog.kt` 数据文件采用 LGPL-3.0。原始文件 SHA-256
为 `0772e42f7410b4ed452b1103bcf2d9360ec952318383631d0702bc0418931d62`，构建时校验。
APK 的 `assets/expressions/` 包含原始数据与可修改重建的 Kotlin 数据源码；界面、搜索、加密存储
代码仍采用项目 Apache-2.0 许可。没有新增运行时库、权限或下载路径。
`aoguai/rime_kaomoji_dict` 和 `overmind1980/-` 仅作参考，未将其收集数据打包分发。

## Offline Chinese handwriting

Offline handwriting bundles PaddlePaddle's `PP-OCRv5_mobile_rec_onnx` graph at
revision `ed152b8b495f84de93cda5709d768548a9127622`. The fixed model card
declares Apache-2.0; see `LICENSES/Apache-2.0.txt`. The ONNX graph is 16,534,782
bytes (SHA-256 `da72dc72ca4dc220df0dfde68c1dedc31c58d3e76a25871122e5056227d50092`).
Its derived character table is 74,012 bytes (SHA-256
`d1979e9f794c464c0d2e0b70a7fe14dd978e9dc644c0e71f14158cdf8342af1b`).
The pinned source YAML is SHA-256
`5dfeb2777f6d0db8177d8128a8acfcf6e6276dc4ac73ea3bf0dc06d6a5e85d8e`.
ONNX Runtime is already included for the short-word scorer;
full builds bundle the data; lightweight builds offer explicit resource downloads. The upstream line-recognition benchmark does
not establish accuracy for this single-character touch UI.

The hybrid recognizer also adapts Zinnia's feature/scoring algorithm in Kotlin
(copyright 2005-2007 Taku Kudo, BSD-3-Clause) and repacks Tegaki 0.3 Chinese model
data under LGPL-2.1. Simplified and traditional runtime tables total 46,068,784
bytes. `tools/prepare-handwriting-stroke-model.py` records source archive and model
hashes, filters valid Han labels, and converts sparse weights to a bounded
feature-major table. This adds no native library or runtime network path.
The exact source archives include training XML, original models, COPYING and
build files; `tools/package-test-apk.ps1` distributes them together with the
adaptation scripts. Rebuild/replacement instructions and exact hashes are in
`SOURCES.md` and `docs/handwriting-quality-validation.md`. The larger public data
improves the measured stroke fixtures at a package/memory cost; the small test
corpus is not a general accuracy claim.

## Glide dictionary and complete emoji

The English glide lexicon derives 124,082 unique ASCII spellings from pinned
CMUdict, dropping pronunciation columns and variant markers. The source SHA-256
is `81917843c7f44ce2b094ac63873c2c7a4cf802040792c455ba3ca406891c3d22`;
the derived 1,050,045-byte text resource is
`44b7f9daf8d99d18eeca42523c3922a140562a6e7ef0a695530942ddf8818948`.
The runtime checks its hash. Chinese glide reuses the existing LGPL Rime data;
no additional runtime SDK is introduced.

Emoji uses the exact 3,963 fully-qualified RGI sequences plus 9 components in
the pinned Unicode Emoji 18.0 fixture. Noto images are converted to 3,972 lossless
128px WebP files totaling 15,533,352 bytes. Artwork remains Apache-2.0; flag
attribution and the upstream OFL text are preserved, although no font is bundled.
CLDR 48 supplies public names/keywords; local labels cover newer missing entries.
`tools/emoji/sources.lock.json` pins all commits, source and generated hashes.
`tools/prepare-emoji.py --verify` and the Gradle asset audit require exact coverage.
Public image/data repositories are maintained upstream, but updates are explicit
and hash-reviewed. These resources increase package size; they add no permission,
runtime dependency, network download or personal-data access. See
`docs/rgi-emoji-validation.md` and `docs/glide-decoder-validation.md`.

## Experimental model scoring and evaluation

The `model-scoring` module and separate `tools/model-benchmark` project use
`com.microsoft.onnxruntime:onnxruntime-android:1.26.0` under MIT
([license](LICENSES/onnxruntime-MIT.txt)). Its runtime is initialized explicitly
on a bounded worker and adds no network permission, telemetry configuration or
exported application component. The IME uses the runtime through an engine-api
scoring port. The standalone benchmark itself is excluded from the IME APK.
The runtime is necessary for the evaluated ONNX graph; its AAR is pinned to
1.26.0 and SHA-256 `09c0780ae8d734ef2774bdf498b624729a855e6f9a8e488a0e7398a4e7396032`.
It is maintained upstream, but its full CPU native libraries add 19.58--33.30 MB
per ABI before APK compression. Model/runtime size and limitations are reported
separately; reduced runtimes require a fresh numerical and ABI evaluation.
The runtime's upstream third-party notices from tag `v1.26.0` are preserved in
`LICENSES/onnxruntime-ThirdPartyNotices.txt` (Git blob
`fbd9f9a95f6013d8ecaef81e02b0033e5882a675`) and bundled with both applications.

Host export uses ONNX 1.19.0 (Apache-2.0), ml_dtypes 0.5.3 (Apache-2.0), the
existing host PyTorch 2.12.0+cpu and ONNX Runtime 1.26.0. These host packages are
not bundled. Public UER Tiny/Mini checkpoints are downloaded for local conversion
at pinned revisions with content hashes. The user confirmed the UER
project's Apache-2.0 license as the model licensing basis on 2026-09-08; the
separate model cards do not declare license metadata. The IME bundles only the
Mini INT8 derivative and vocabulary (15,008,304 bytes combined); generated graphs
are staged from ignored build directories with strict size and SHA-256 checks.
Source revision, conversion changes, hashes and the accepted experimental quality
exception are in [model evaluation](docs/small-model-evaluation.md),
[model integration](docs/model-integration.md), and NOTICE.
# Public dictionary additions (2026-10-09)

| Component | Version | License | Use |
| --- | --- | --- | --- |
| amzxyz/rime-wanxiang | reviewed sources.lock.json | CC-BY-4.0 | All 16 core tables; tone marks normalized |
| amzxyz/RIME-LMDG | reviewed LTS asset/hash | CC-BY-4.0 | Simplified Chinese grammar model |
| amzxyz/rime-wanxiang-data | reviewed source commit and asset IDs in update proposals | CC-BY-4.0 (data only) | Fourteen current tables and LTS; upstream program code is excluded |
| lotem/librime-octagram | 57d18b9f58e5284bd891d559f6bdd16cf60341e9 | BSD-3-Clause | Static grammar reader |
| org.yaml:snakeyaml | 2.4 | Apache-2.0 | Bounded safe dictionary header parsing |
| org.jsoup:jsoup | 1.18.3 | MIT | Nonexecuting public HTML catalog parsing |

SnakeYAML/jsoup are small maintained parsers, add no implicit network components
and operate offline; they avoid ad-hoc YAML/HTML parsing. Downloads are isolated
in the application's explicit transport. Full source/model checksums are pinned;
weekly updates remain review PRs. Ice, zhwiki, QQ and Sogou are device-only
opt-in sources, not APK data. Ice repository licensing and per-file notices and
Wikimedia data attribution must not be confused with generator licensing.

The 2026-11-01 approved source split retains the independently pinned historical
lianxiang and renming tables rather than dropping categories. See
[ADR 0028](docs/adr/0028-dictionary-source-split.md) and
[upstream license scope](LICENSES/wanxiang-data-LICENSE-SCOPE.md). The new
repository's original program code is not licensed by its data grant and is not
copied or executed. Existing main pins remain authoritative until a data PR is
reviewed and merged; this source policy does not itself update bundled data.

The Debug wording profiles derive verse lines from the CC BY 4.0 shici table.
The window grammar joins scene corpus terms with the locked CC BY 4.0
Wanxiang tables. Their GB18030 byte dictionary
contains excerpts of government abstracts
under the Taiwan Open Government Data License v1.0 and historical Chinese
works retrieved from Project Gutenberg. The word-context model derives
vocabulary and token counts from the same locked training split and
ZeroInput's public association data. Per-work credits and transformation
details ship with the Debug assets. [Verse asset notices](tools/themed-verse/android-test-profile/ATTRIBUTION.md)


## Offline Han shape lookup

The bundled shape index combines Gavin Grover's
[CJK Decomposition Data](https://github.com/amake/cjk-decomp/blob/c29b391fd6267e7a3541387e03a3dd60b1cd34d1/README.md)
under its Apache-2.0 option with Mandarin readings, English definitions and frequency from
[Unihan 17.0.0](https://www.unicode.org/Public/17.0.0/ucd/Unihan.zip) under
Unicode License V3. The licenses are included in `LICENSES/`.

`tools/prepare-shape-index.py` accepts the pinned
[`cjk-decomp.txt`](https://raw.githubusercontent.com/amake/cjk-decomp/c29b391fd6267e7a3541387e03a3dd60b1cd34d1/cjk-decomp.txt)
and `Unihan.zip`. For polyphonic characters it selects two-character examples
by reading and frequency from the pinned Wanxiang v18.1.1 base and polyphonic
tables (CC BY 4.0). Run the project's dictionary preparation to cache the
archive, or pass its path with `--phrases`. The generator verifies all three
source SHA-256 values before deriving the table.
It includes 41,876 characters present in both datasets. The 2,257,998-byte
TSV is build-verified and compressed in the APK. The decomposition source is
archived, so coverage is limited to its recorded character forms and the
reading intersection.

## Optional local models

The APK contains the CPU runtimes and catalog. Users choose each model
download separately. The model details screen lists exact filenames,
sizes and SHA-256 digests. The following revisions identify the source
weights for those downloads.

The [Zipformer release](https://github.com/yixunfei/zero-fish-input/releases/tag/resources-zipformer-20261231-v1)
redistributes the two sets of seven model files unchanged with the Apache
2.0 license. A model ID prefix distinguishes the two sets of asset names.

The local VoxNexus test uses a separate
[Mandarin 14M ONNX export](https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-zh-14M-2023-02-23/tree/204ad334e2e683fd295359930cc16fc0432a23ac)
under [Apache-2.0](LICENSES/Apache-2.0.txt). The
[fixture procedure](tools/local-models/speech.md) uses the GitHub archive
and the pinned MNN converter to create three W8 models. The token table
is unchanged. These files are local test inputs only.

| Model | Source and conversion | License |
| --- | --- | --- |
| Zipformer ZH 14M | [marcoyang, streaming Mandarin 2023-02-23](https://huggingface.co/marcoyang/sherpa-ncnn-streaming-zipformer-zh-14M-2023-02-23/tree/caf018c3b4ab7fabb313cbf89066283d38324682) | [Apache-2.0](LICENSES/Apache-2.0.txt) |
| Zipformer ZH-EN | [csukuangfj, small bilingual 2023-02-16](https://huggingface.co/csukuangfj/sherpa-ncnn-streaming-zipformer-small-bilingual-zh-en-2023-02-16/tree/5fb2fb06fe78a776dbda78226c42d435359064f7) | [Apache-2.0](LICENSES/Apache-2.0.txt) |
| [SenseVoiceSmall](https://huggingface.co/FunAudioLLM/SenseVoiceSmall) | FunAudioLLM model, [sherpa-onnx 2024-07-17 INT8 export and tokens](https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/tree/2365baeacb507f821a0c8120fcee3d484dba7a07) | [FunASR Model Open Source License 1.1](LICENSES/FunASR-Model-1.1.txt) |
| [Qwen3-0.6B](https://huggingface.co/Qwen/Qwen3-0.6B) | [Unsloth Q4_K_M](https://huggingface.co/unsloth/Qwen3-0.6B-GGUF/tree/50968a4468ef4233ed78cd7c3de230dd1d61a56b) | [Apache-2.0](LICENSES/Apache-2.0.txt) |
| [Qwen3-1.7B](https://huggingface.co/Qwen/Qwen3-1.7B) | [Unsloth Q4_K_M](https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/tree/d7f544eead698dbd1f15126ef60b45a1e1933222) | [Apache-2.0](LICENSES/Apache-2.0.txt) |
| [Phi-4-mini-instruct](https://huggingface.co/microsoft/Phi-4-mini-instruct) | [Unsloth Q4_K_M](https://huggingface.co/unsloth/Phi-4-mini-instruct-GGUF/tree/78eb92a46fc37e6b524df991ed9aca9bc6aa7b80) | [MIT](LICENSES/phi-4-mini-MIT.txt) |
| [Qwen3-4B](https://huggingface.co/Qwen/Qwen3-4B) | [Qwen team Q4_K_M](https://huggingface.co/Qwen/Qwen3-4B-GGUF/tree/bc640142c66e1fdd12af0bd68f40445458f3869b) | [Apache-2.0](LICENSES/Apache-2.0.txt) |

ZeroInput split Phi-4-mini-instruct and Qwen3-4B into two GGUF files each
without requantizing the tensors. The [model resource release](https://github.com/yixunfei/zero-fish-input/releases/tag/resources-local-gguf-20261210-v1)
includes the ordered shards, licenses, upstream notices and checksums.

The [SenseVoiceSmall and Qwen3-0.6B resource release](https://github.com/yixunfei/zero-fish-input/releases/tag/resources-local-models-20261214-v1)
contains the original INT8 export and token table by csukuangfj and the
original Unsloth Q4_K_M file. The two licenses, attribution and SHA-256
manifest accompany the files. Each download requires separate confirmation.

The separate [Qwen3-1.7B resource release](https://github.com/yixunfei/zero-fish-input/releases/tag/resources-local-gguf-20261213-v1)
redistributes the original Unsloth Q4_K_M file unchanged, together with
its Apache-2.0 license, attribution and SHA-256 manifest.

## Resource delivery variants

LTS and handwriting data are bundled only in full APKs and optionally downloaded
from this repository's Releases in lightweight APKs. Their licenses, fixed hashes
and sources are unchanged. Release companion archives include relevant notices,
Tegaki source archives and rebuild scripts. Native ONNX/Octagram libraries remain
inside both APK variants; no runtime library is downloaded. Luna/essay source files
remain development references; production glide readings derive from Wanxiang.

## Compressed data and reduced runtime (2026-10-09)

Developer-only OCR research additionally stages the PP-OCRv5 mobile detector
from RapidAI/RapidOCR v3.10.0, 4,819,576 bytes, SHA-256
`4d97c44a20d30a81aad087d6a396b08f786c4635742afc391f6621f5c6ae78ae`.
PaddleOCR and RapidOCR use Apache-2.0 (`LICENSES/Apache-2.0.txt`);
Copyright (c) 2021 RapidOCR Authors. It is not a production APK asset or runtime
download. Preparation, provenance and remaining adoption review are recorded in
`tools/prepare-ocr-evaluation.py` and `docs/ocr-feasibility-2026-10-31.md`.

XZ for Java 1.10 (`org.tukaani:xz:1.10`) is 0BSD, with license in
`LICENSES/xz-java-0BSD.txt`. JAR SHA-256:
`95c63c1a55b22dd6453890a419cc1a640f790bbf7d8ae82db1e30aefefb08888`.
The 168,569-byte host artifact supplies only bounded offline XZ decoding; it adds
no network, native loader or background component. The Android platform does not
provide an XZ decoder, so this small dependency enables lossless table compression.

ONNX Runtime remains 1.26.0/MIT at commit
`8c546c37b43caaca1fa25db430dab94b901cf277`, now built with the reviewed Mini and
handwriting CPU operator set. Native dependency archives have SHA-256 locks in
`tools/onnxruntime/dependencies.lock.json`. Existing runtime/third-party notices
remain bundled; Java classes use the same hash-pinned upstream AAR; JNI is rebuilt from the
same source revision for CPU-only operation. Build and
redistribution instructions are in `tools/onnxruntime/README.md`. Mini derivative
and vocabulary are Apache-2.0 under the already reviewed UER licensing basis and
are now available as explicit downloads in lite; full retains them offline.
