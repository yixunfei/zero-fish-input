# ADR 0051 — Selectable offline dictation and public file relays

Accepted 2026-12-31. Extends [public dictionaries](0020-public-dictionaries.md),
[optional resources](0021-optional-public-resources.md) and
[local models](0048-optional-local-models.md).
See [ADR 0052](0052-offline-speech-readers.md) for the shared SenseVoice
installation, direct-only tinyasr source and local VoxNexus verification.

## Context

The existing 239.5 MB SenseVoiceSmall model is useful for multilingual
speech. Smaller Mandarin and Mandarin-English models can share a CPU
runtime. Large GitHub downloads can also be unreliable on some networks.

## Decision

Keep the microphone gesture, 30-second limit, cancellation, editor checks
and single local worker. Select one installed speech model in settings.
The default ID remains SenseVoiceSmall. A missing or damaged selection
blocks recording. Deleting a model does not select a different one.
No automatic fallback, network recognition, transcript learning or audio files.

Build sherpa-ncnn 2.1.15 with the pinned ncnn source, the existing fbank
and FFT inputs, and a private JNI reader. The upstream Android binary
aborted during OpenMP affinity initialization on an x86_64 emulator.
Compile without OpenMP, Vulkan or runtime CPU dispatch. The build converts
explicit fatal reader exits into exceptions. The Android app downloads
only the seven named files of each reviewed model. The source archive,
scripts, samples and alternative exports are excluded. Android never
downloads executable code. The selection and the provider settings are
independent. Speech models are available in Debug and Release after
licensing and offline tests. Text downloads stay restricted to Debug.

| Profile | Bytes | Fixed model tree |
| --- | ---: | --- |
| Mandarin | 24,958,874 | [Zipformer 14M](https://huggingface.co/marcoyang/sherpa-ncnn-streaming-zipformer-zh-14M-2023-02-23/tree/caf018c3b4ab7fabb313cbf89066283d38324682) |
| Mandarin and English | 53,023,752 | [Small bilingual Zipformer](https://huggingface.co/csukuangfj/sherpa-ncnn-streaming-zipformer-small-bilingual-zh-en-2023-02-16/tree/5fb2fb06fe78a776dbda78226c42d435359064f7) |

The app downloads both sets of weights from the dedicated
[project release](https://github.com/yixunfei/zero-fish-input/releases/tag/resources-zipformer-20261231-v1).
Asset names start with the model ID and a hyphen. Original filenames,
sizes, digests and installed fingerprints are unchanged. The 14 files
and Apache 2.0 license were verified before publication. The upstream tree
links above provide provenance only. No app download needs Hugging Face.

Voice input has a dedicated home row and a private settings view separate
from text models. SenseVoice appears first. Switching pages never changes
the selected ID. The keyboard may verify installed speech files on the
storage worker before a hold. The store remembers the immutable directory,
release and file attributes of a successful verification. A fresh long
press still requires an eligible editor and permission. Only a matching
installation can overlap the per-use digest check with microphone capture.
A cold or changed installation must first pass full verification.
Every native load requires a successful hash check for the exact lease.
No audio, file handles or recognizer sessions are cached between gestures.

Download and resume dialogs list GitHub direct access and gh-proxy.com
above the file details. Direct access is selected every time. We removed
ghproxy.net after a model transfer timed out on Android and independent
range transfers showed widely varying speeds. A relay can
see the IP address and public file path. No catalog, credential, signed
redirect, private data, AI request, Hugging Face request or general URL
is sent to a relay. Reject relay redirects. A retry requires a new choice.
The original source determines file identity across routes.

| Public file | Independent check |
| --- | --- |
| Project models | APK-pinned lengths, SHA-256 and inference contract |
| LTS, Mini, handwriting | Directly fetched catalog, archive and extracted file SHA-256 |
| Built-in table replacement | Pinned archive SHA-256 and fixed table entry |
| Wanxiang and Rime Ice text | Direct Git tree blob ID for the exact commit and path |
| Zhwiki | Direct release metadata with a SHA-256 asset digest |

Redownloads use the original revision when a receipt exists. Unverifiable
relay downloads stop before parsing or publication. Existing bounded
parsers and atomic activation remain in force. Only the direct source
can supply metadata. An unavailable catalog can still prevent browsing.

## Consequences and alternatives

One additional CPU runtime increases APK size. Installing several models
uses additional private storage. Native decoders still have a memory cost.
A cancellation takes effect between native steps. A relay may be slower
or unavailable and cannot be assumed to support partial content.

Adding four runtimes would duplicate CPU libraries. The two selected
models meet the speech requirements with a single new runtime. The existing
SenseVoice ONNX path stays independent. Dynamic libraries, arbitrary
mirrors, automatic route changes and account-gated downloads would change
the code or privacy boundary and are excluded.
