# APK size optimization

## Full dictionary set with twelve reading maps, 2026-12-16

All three standard full Release splits passed the 80,000,000-byte gate
without an extra recompression step. Build them together from the
repository root with
`./gradlew.bat :app:assembleRelease -PrequireRime=true --no-parallel`.
These 0.8.0 APKs are unsigned. Check the final size again after signing.

| Full Release ABI | Physical bytes | Bytes under target |
| --- | ---: | ---: |
| arm64-v8a | 78,839,593 | 1,160,407 |
| armeabi-v7a | 78,067,439 | 1,932,561 |
| x86_64 | 79,153,822 | 846,178 |

Each APK passed alignment, Release manifest, native library and resource
checks. All 3,972 emoji images and the catalog matched their pinned hashes.
The 36 license and source notices matched the files in the repository.
The ARM64 APK SHA-256 was
`8b66204480e6dd78f847a543a0c24f15618b15e285d510437060d7d3befd7072`.

The sixteen dictionary archives now occupy 12,201,224 bytes, down from
13,772,664. The packer uses the existing per-table reading map for ten
more phrase tables. The largest saving comes from `lianxiang` (799,688
bytes). Direct XZ compression remains smaller for `zi`, `cuoyin`, `fangyan`
and `taifeng`. All streams retain preset 6 and CRC64. Each table restores
to the original size and reviewed SHA-256, totaling 70,601,147 bytes.

The x86_64 full Debug APK went from 94,864,472 to 93,293,300 bytes.
Of its 5,005 entries, only the ten archives, their manifest and one DEX
file changed content. Lite Debug went from 82,650,611 to 81,079,443 bytes.
Both still exceed 80 MB.

On one API 36 x86_64 emulator, each run measured three fresh deployments
with native verification and three reuses. Expanding more tables with the
old byte-at-a-time reader gave an 8,675 ms cold median. Scanning complete
rows in the existing 8 KiB row buffer avoids that per-byte stream call.
The decoder retains only an unfinished row between reads.

| Full Debug | Fresh deployment and native verification (ms) | Reuse (ms) |
| --- | --- | --- |
| Two maps, original reader | 6,705 / 6,417 / 6,504 | 707 / 715 / 738 |
| Two maps, original reader, repeat | 8,948 / 6,494 / 7,439 | 773 / 686 / 773 |
| Twelve maps, final reader | 6,304 / 6,240 / 6,958 | 717 / 759 / 782 |

Every run selected the reviewed generation `ae165bd3c065ad102852eda9`.
These small samples describe the emulator only. The final full APK passed
39 device tests including Mini inference, custom dictionary compilation
and recovery after corruption. Lite passed 31 tests including offline
pinyin, reconversion and English spelling.

## Compact ARM64 Release, 2026-12-16

The compact build now passes `-Pandroid.injected.testOnly=false` alongside
the ABI selection. Earlier single-ABI builds could carry `android:testOnly="true"`
even for Release. Recompression preserved that flag along with the rest of the
manifest. Rebuild those APKs before signing.

The script uses Build Tools 36.0.0 `aapt2` to check the final manifest for the
`dev.zeroinput.ime` application. Both `testOnly` and `debuggable` must be
absent or explicitly false. The alignment, content and physical size checks
still run before the script returns the unsigned APK path.

Both 0.8.0 builds below used ARM64 alone with native Rime required.
The full package has 416,607 bytes left under the 80,000,000-byte target
before signing. Measure the signed APK again before distribution.

| ARM64 Release | Gradle bytes | Repacked bytes | Bytes saved | Entries compared |
| --- | ---: | ---: | ---: | ---: |
| Full | 80,401,709 | 79,583,393 | 818,316 | 4,912 |
| Lite | 68,381,676 | 67,852,448 | 529,228 | 4,910 |

Each comparison checked entry order, names, storage methods, uncompressed
lengths and SHA-256 digests. All 36 bundled license and source notices
matched the repository files in both APKs.

## Optional local models, 2026-12-14

The full ARM64 unsigned Release measured **79,577,345 bytes** after
recompression, 422,655 bytes below the 80,000,000-byte target.
Run the following command from the repository root before signing.

```powershell
./tools/package-compact-release.ps1 -Bundle full
```

The script built ARM64 alone, producing 80,394,709 bytes. Recompression
and alignment saved 817,364 bytes. All 4,912 entries retained the same
order, paths, storage methods, uncompressed lengths and SHA-256 digests.
The CPU library occupies 963,778 compressed bytes after this step and
the two ONNX libraries occupy 3,529,947. The unsigned APK SHA-256 was
`35ed14d3b1cb64ceda5b377e258dfc4c580364ac2a2a56e53e8aaf8dc4a36f84`.
Measure again after signing.

The following comparison uses the standard split APKs from building
all three ABIs together with `-PrequireRime=true`, before recompression.
The ARM64 split was 16 bytes smaller than the single-ABI build and
17,605,307 bytes below the 98,000,000-byte ceiling. The baseline is the
December 10 full Release. Native library sizes are compressed bytes.

| ABI | Baseline APK | Current APK | APK increase | New CPU library | ONNX and JNI increase |
| --- | ---: | ---: | ---: | ---: | ---: |
| arm64-v8a | 79,199,194 | 80,394,693 | 1,195,499 | 1,008,140 | 98,987 |
| armeabi-v7a | 78,537,658 | 79,622,539 | 1,084,881 | 905,486 | 91,018 |
| x86_64 | 79,416,826 | 80,708,918 | 1,292,092 | 1,098,607 | 105,120 |

On ARM64 the shared ONNX libraries grew from 3,567,456 to 3,666,443
bytes. The new CPU library includes text generation and speech feature
extraction. The remaining 88,372 bytes of growth include changes outside
these libraries. Mini and its vocabulary remain at 12,019,776 bytes.
The five optional weight sets are separate downloads.

The [APK verifier](../tools/resources/verify-apk.py) checks the local
library's ELF target and seven exported JNI functions for each packaged ABI.
The dedicated timing build has extra JNI exports and fails the ordinary
delivery check. The verifier also rejects GGUF files and ONNX files
outside the reviewed Mini path.

For an ARM64 timing run, keep the ordinary Debug APK and its SHA-256
alongside the matching instrumentation APK and timing build. Check that
both main APKs use the same signing certificate and compare uncompressed
entries. In this build only `AndroidManifest.xml` (the test-only flag)
and `lib/arm64-v8a/libzeroinput_local_inference.so` differed across
5,005 entries. The two instrumentation APKs were byte-identical.
Restore the ordinary APK from the same build after measuring. A matching
version name alone cannot distinguish these builds.

## Lossless public reading maps (2026-12-02)

The full ARM64 unsigned Release measured 79,106,806 bytes with native
Rime required, 893,194 bytes below the target.

The full ARM64 baseline measured 84,649,006 bytes. The new APK saves 5,542,200 bytes. The build encodes common character readings in the jichu and shici tables and stores exceptional lines verbatim. The deployment worker expands bounded rows and checks the original size and SHA-256. Verification recovered every reviewed table hash and checked the prebuilt Rime, bundled Mini, emoji set and native runtime. The APK SHA-256 is `e0efd44f0d317e8d16d13280da2f82fabccc45a4f214e53b35c115735787070a`.

On the isolated x86_64 emulator three fresh deployments with native verification took 5,668 / 5,370 / 5,370 ms. Reusing the verified generation took 710 / 658 / 687 ms. All three selected the reviewed prebuilt generation `ae165bd3c065ad102852eda9` and converted `nihao` offline. These timings apply to the emulator. The ARM64 artifact was verified on the host.

## ARM64 Release repacking, 2026-12-01

Measured the current 0.7.8 working tree with the same source, ABI, R8 configuration
and required native Rime for both resource bundles. Each comparison uses the
physical unsigned APK before and after Build Tools 36.0.0 `zipalign -z -P 16 4`.
The optional host-side step recompresses DEFLATE entries before signing. Android
continues to use the original entry names, storage methods and decoded bytes.

| ARM64 package | Gradle APK (bytes) | Repacked APK (bytes) | Saved | 80,000,000-byte target |
| --- | ---: | ---: | ---: | --- |
| Full Release | 84,260,606 | 83,503,990 | 756,616 (0.90%) | 3,503,990 over |
| Lite Release | 72,240,573 | 71,773,045 | 467,528 (0.65%) | 8,226,955 under |

The December 1 full ARM64 Debug delivery measured 97,954,586 bytes. The archived
November 23 universal Debug delivery measured 109,417,270 bytes across ARM64,
ARMv7 and x86_64. These Debug builds include Debug code and wording fixtures.
The universal archive predates the current source.

| Full Release component | Before (compressed bytes) | After (compressed bytes) |
| --- | ---: | ---: |
| Rime prebuilt assets | 25,545,742 | 25,545,709 |
| Rime dictionary archives | 19,319,192 | 19,319,192 |
| Emoji artwork, catalog and notices | 15,927,657 | 15,887,649 |
| Mini INT8 model and vocabulary | 12,019,776 | 11,730,689 |
| Native libraries | 4,856,708 | 4,667,674 |
| Code and Android resources | 4,468,799 | 4,333,413 |
| Other asset groups | 1,340,767 | 1,237,514 |
| ZIP overhead | 781,965 | 782,150 |

Rime, Emoji and Mini together account for 86.8% of the optimized full
APK. All 3,972 WebPs contain a single lossless VP8L chunk. The 19 XZ entries
already use ZIP storage without another compression layer. The largest gains
from this step came from Mini (289,087 bytes), native libraries (189,034)
and code/resources (135,386). Further asset-format work would need separate
deployment and latency measurements.

The verifier compared all 4,906 full and 4,904 lite entries against their
Gradle inputs, checking order, paths, storage methods, lengths and SHA-256 of
decoded content. Both APKs passed ARM64 resource verification and alignment.
Separate test-key copies passed v2/v3 signature verification and post-signing
alignment. No ARM64 device installation or startup benchmark was performed.
The unpacked data size is identical. The figures measure transfer size.

From the repository root, use the following opt-in commands. The full example
explicitly uses the measured Gradle baseline as the delivery ceiling. The size
report always retains the project's independent 80,000,000-byte target.

```powershell
./tools/package-compact-release.ps1 -Bundle full -MaxApkBytes 84260606
./tools/package-compact-release.ps1 -Bundle lite
```

Each invocation creates a separate `build/compact-release/` run directory with
the unsigned APK and `APK-SIZE.json`. A failed size gate exits with an error
and leaves the diagnostic report in that directory. Set `-SdkRoot` if the SDK
is configured only in `local.properties`. Run the command before release signing.

Measured optimized APK SHA-256 values:

- Full: `b6e6b1287b526600a524e3bf6b863b2902e58655f2854fdbc2e4b4d880c9b814`.
- Lite: `1011183bcebfe80c2d85eabb82845f0e76641ec9c9b3f46ac5f6fe503aa11f77`.

## Steganography review, 2026-11-22

Inspected the archived full ARM64 Debug 0.7.7 delivery (97,773,670 bytes).
Physical compressed payload includes 25,545,767 bytes of prebuilt Rime data,
19,319,192 of source dictionaries, 16,003,194 of emoji, 12,213,601 of Mini
INT8 assets, and 1,209,952 for all three Debug wording profiles and fixtures.
The shared profile data powers the keyboard. Removing its settings sample
button cannot recover the profile size.

Grouping nonempty ZIP entries by SHA-256 found 104,617 compressed bytes in
duplicate copies across the APK. Deduplicating those entries would require
preserving named resources, lookup behavior and license paths. A separate
in-memory test compressed the original ONNX model with XZ preset 6 and a
4 MiB dictionary. It recovered identical bytes under a 16 MiB decoder limit.
The XZ payload measured 11,434,756 bytes against 12,154,663 in the APK,
saving 719,907 bytes before packaging. One host decode took 370 ms versus
41 ms for ZIP. These timings are illustrative host measurements. The app
keeps the current model path and offline resources. Neither experiment
establishes a way to reach 80 MB while preserving startup performance.

The rebuilt full ARM64 Debug is 97,777,830 bytes, 4,160 bytes larger than the
archive above. The rebuilt full ARM64 unsigned Release is 84,179,882 bytes, exceeding the
80,000,000-byte target by 4,179,882 bytes. Full-resource verification passed.

## Goal and scope

Target a physical APK size of at most **80,000,000 bytes** (80 decimal MB,
76.29 MiB). Prioritize the ARM64 full package; measure Debug, unsigned Release
and universal packages separately. A size estimate is not an accepted artifact.

Preserve all sixteen exact Wanxiang source tables and weights, all 3,972 Emoji
images, bundled Mini INT8, reviewed default prebuilt Rime artifacts and offline
input. LTS/handwriting keep their existing explicit-download boundary. Do not
change personal-data formats, permissions, network paths or production signing.
Do not trade the accepted cold-start acceleration or decoder bounds for size.

Existing uncommitted assistant and keyboard work must be preserved. This document
is the detailed work plan; [project-progress.md](project-progress.md) remains the
authoritative progress entry.

## Measured baseline

Historical delivered artifacts, inspected on 2026-11-05:

| Artifact | Physical bytes | Interpretation |
| --- | ---: | --- |
| 20261102-131603 ARM64 full Debug | 113,717,612 | Current delivered AI expansion build |
| 20261031-100310 universal full Debug | 168,017,805 | Earlier build; not an identical-source ABI comparison |
| v0.7.0 ARM64 full Debug | 65,103,499 | Historical package without default prebuilt assets |

ARM64 compressed payload: prebuilt Rime 25,545,760 bytes; Rime source tables
19,319,192; Emoji 16,003,194; Mini 12,213,601; Rime native library 21,988,738;
C++ runtime 2,613,806; ONNX runtime 3,895,115; remaining code/resources about
10.4 MB. ZIP overhead is about 0.84 MB, not the main cause of growth.

On extracted copies, the installed pinned NDK's `llvm-strip --strip-unneeded`
reduced Rime from 67,130,936 to 6,291,872 uncompressed bytes and libc++ from
9,236,352 to 1,253,544. DEFLATE experiments suggest 22,398,726 bytes of ARM64
APK savings, or 66,433,454 bytes across three ABIs. These are payload experiments,
not built/signed APK measurements. Raw libraries remain available in native
build outputs for debugging.

## Work stages and acceptance

1. Restore normal native symbol stripping. Align app packaging with engine-rime's
   pinned NDK, inspect final ELF sections, and reject retained debug/symbol tables.
   Preserve native caches; repair obsolete local cache links without deleting
   their targets. Build a new ARM64 full package and record its exact contents.
2. Measure further lossless opportunities. Retain the existing 16 MiB XZ decoder
   memory limit and original resource hashes. Evaluate changes on copies first;
   reject negligible savings, slower startup or increased runtime memory.
   Existing R8/resource shrinking remains enabled for Release. Any retained
   compression change must pass cold native deployment, conversion and reuse.
3. Add repeatable physical-size/component reports and an explicit 80 MB delivery
   gate. Include bytes, MB/MiB, ABI, SHA-256, debug sections and ZIP slack. Connect
   the gate to packaging before copying a deliverable. Keep resource, license,
   runtime-integrity and privacy checks intact. Report over-budget variants
   honestly rather than relabelling lite as full.
4. Validate relevant unit/negative tests, privacyCheck, Lint, all three native
   ABIs and full Release packaging with `requireRime=true`. Use an isolated
   emulator for actual offline native input, prebuilt startup and Mini inference;
   do not overwrite the owner's active emulator. Physical ARM validation and
   production signing require owner-managed devices/keys and remain explicit
   limits when unavailable.

If the full ARM64 package remains above budget after useful lossless changes,
record the smallest verified artifact and the remaining gap. Removing Mini,
Emoji/source tables or prebuilt startup acceleration requires a separate product
decision. Existing lite can be measured as an alternative, not substituted for
the agreed full-package target.

## Verified results

| Full package | Physical bytes | Decimal MB | MiB | Strict 80 MB target |
| --- | ---: | ---: | ---: | --- |
| ARM64 Debug, signed test delivery | 91,601,352 | 91.601 | 87.358 | Exceeded |
| ARM64 unsigned Release | 83,248,958 | 83.249 | 79.392 | Exceeded by 3,248,958 bytes |
| ARMv7 unsigned Release | 82,587,674 | 82.588 | 78.762 | Exceeded |
| x86_64 unsigned Release | 83,465,578 | 83.466 | 79.599 | Exceeded |
| Universal unsigned Release | 92,487,766 | 92.488 | 88.203 | Exceeded |

The new ARM64 Debug is 22,116,260 bytes (19.45%) smaller than the last delivered
Debug, including subsequent keyboard changes. This is a historical delivery
comparison, not a same-source Debug/Release compression ratio.

App NDK alignment restored normal symbol stripping. A subsequent Debug build
still physically occupied 113,651,367 bytes while its live ZIP payload was only
90,987,953 bytes: 22,663,414 bytes of framing/obsolete space. Replacing DEX with
an experimental minified build grew that gap further. Resetting only generated
Debug packaging state brought ZIP overhead below 0.84 MB. Native caches and
`outputs/test-apk/` deliveries are excluded from reset, and links are rejected.

Stronger prebuilt compression within the same 8 MiB LZMA dictionary saved only
6,720 bytes; delta and literal/position experiments made it larger. They were
not adopted. Extra Debug R8 shrinking caused Android test-runner loading failure
(`kotlin.LazyKt` missing) and was reverted. Final Debug remains normally
debuggable and instrumentation-compatible; Release retains its existing R8 and
resource shrinking. Diagnostic/failed experimental APKs are not deliveries.

No tested bounded lossless change bridged the remaining 3.25 MB Release gap.
Further work can profile solid artwork encoding or shared asset storage, with
decode-memory/latency and exact-image acceptance before changing runtime formats.
The existing lite resource delivery could remove bundled Mini, but that would
change the agreed full-package target and requires a separate owner decision.
Deleting default prebuilt artifacts would regress accepted first-input latency.

## Verification and artifacts

- Full JVM inventory: 1,934 cases, 1,930 passed, four live-provider skips; some
  unchanged Gradle tasks reuse valid results. Python gate/integrity tests: 13
  passed. PowerShell locator/reset tests preserve unrelated directories and
  reject linked outputs. Privacy checks include merged Debug/Release manifests;
  Lint and all three native ABI/Release builds passed with `requireRime=true`.
- Fifteen final-source API 37 emulator tests passed for reviewed identity,
  cold/reuse/corruption deployment, native pinyin, Mini/editor commits and keyboard
  continuity. Cold deployment: 6,751 / 7,225 / 7,363 ms; reuse: 730 / 746 / 778 ms.
  The isolated task-owned emulator was stopped after acceptance.
- Every delivered Debug/Release APK retains all sixteen original tables, exact
  prebuilt artifacts, Mini and 3,972 image hashes from the reviewed Emoji lock.
  All Release APKs are non-debuggable. The optional full Pillow decode audit
  could not run because host Python lacks PIL; no artwork was changed, and all
  final image bytes were verified against the reviewed SHA-256 values instead.
- Strict 80 MB rejection is verified. Packaging at an explicitly selected
  95,000,000-byte test-delivery limit passed signature/ABI/permission/resource
  checks; report and provenance retain `targetBytes=80000000`, `targetMet=false`.
  Physical ARM/OEM execution and production signing were not available.

Run the gate tests from the repository root:

```powershell
python -m unittest discover -s tools/resources -p 'test_*.py'
./tools/test-test-apk-artifact.ps1
```

Full ARM64 signed Debug:
`app/build/outputs/test-apk/20261105-191408/zero-fish-input-0.7.1-debug-arm64-v8a.apk`.
SHA-256: `008c57dc4906937a44be85712ccb52d706ba2d191635c2a669a44b7759289f43`.
APK-SIZE.json, BUILD-PROVENANCE.json, notices and corresponding source archives
are beside the APK. The artifact was produced by:

```powershell
./tools/package-test-apk.ps1 -Abi arm64-v8a -MaxApkBytes 95000000
```

Unsigned Release copies, physical-size reports and SHA-256 checksums are under
`build/apk-size-analysis/release-full/`. Reports are generated by
`tools/resources/apk_size.py`; final contents are checked by
`tools/resources/verify-apk.py`. Size and resource checks cannot be bypassed by
Python `-O`. `--report-only` measures without accepting a deliverable. A custom
`--max-bytes` changes only that invocation's delivery limit, not the fixed target.

Evidence: `.tmp-evidence/apk-size-arm64-delivery.log`,
`apk-size-all-abi-final.log`, `apk-size-final-platform-build.log`,
`apk-size-final-platform.log`, `apk-size-python-tests.log`, and
`build/apk-size-analysis/artifact-validation.json`. Failed/experimental logs
remain diagnostic only. The original historical measurements above are retained.

## References

- [Accepted resource delivery](adr/0021-optional-public-resources.md)
- [Bounded compression and reduced runtime](adr/0022-compressed-resources-and-reduced-runtime.md)
- [Accepted default prebuilt artifacts](adr/0027-reviewed-default-rime-artifacts.md)
- [Historical package measurements](https://github.com/yixunfei/zero-fish-input/blob/379a463d8e5e2207815cd289c5c532d7211b99c2/docs/package-compression-validation.md)
- [Android APK size guidance](https://developer.android.com/topic/performance/reduce-apk-size)
- [Separate native debug symbols](https://developer.android.com/build/include-native-symbols)
