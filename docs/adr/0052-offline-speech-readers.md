# ADR 0052 — Optional offline speech readers

Accepted 2026-12-31. Extends [ADR 0051](0051-offline-dictation-downloads.md).

## Decision

Keep installed versions, the default reader and the saved selection. A choice
identifies a reader. Recording, removal and digest verification reserve the
physical installation. Both SenseVoice readers use the existing model and
token table. Switching between them cancels the previous hold. Removal
disables both choices and never changes the saved selection.

* Compile the sherpa-onnx 1.13.3 SenseVoice recognizer with its own feature
  stream, normalization, model runner and greedy CTC decoder. Reuse the
  reduced ORT in the APK. Exclude TTS, external rules and model discovery.
  Disable upstream diagnostics and turn fatal reader errors into exceptions.
* Build tinyasr from pinned Rust sources. Only the Mandarin model and
  accompanying Silero VAD are selected. Direct access is restricted to
  two fixed GitHub gzip files at one upstream revision. Reject relays and
  redirects. The stored files stay compressed until bounded expansion
  under a verified lease. No editor context reaches either reader.
* Compile VoxNexus-sherpa-mnn 0.1.1 only for local Debug verification.
  Its four Zipformer files come from a host conversion of the public
  Apache-2.0 Mandarin 14M export. The official gated weights are excluded.
  Normal builds omit this option. A future download requires a verified
  project release, reviewed download contract and device tests.

All code ships in the corresponding APK. The 30-second hold, microphone
permission, editor and delivery checks remain in force. No new component,
permission, general import or automatic download is introduced.

## Consequences

The build needs Android Rust targets. Reader code adds to APK size and
native inference uses temporary memory. Cancellation invalidates delivery
immediately. Cleanup may wait for a synchronous native call to return.
Sharing SenseVoice saves a second 239,549,735-byte installation and
preserves all model fingerprints from ADR 0051.
