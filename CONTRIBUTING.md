# Contributing

Thanks for contributing to zero fish input. Read [AGENTS.md](AGENTS.md),
[the architecture](docs/architecture.md) and [the threat model](docs/threat-model.md)
before changing code. Project priorities are privacy, correct input, responsive
offline operation and maintainable module boundaries.

## Issues and pull requests

- Search existing issues before opening a report. Include Android version, device
  model, app version, keyboard mode, reproduction steps and expected behavior.
- Use invented public examples. Never attach personal input, dictionaries, secure
  snippets, keys, app data directories or unreviewed system logs.
- Report security vulnerabilities privately using [SECURITY.md](SECURITY.md).
- Discuss changes to data formats, permissions, engine contracts or privacy
  behavior before implementation. Keep each pull request focused.
- Add regression tests for fixes and negative tests for imports, authentication,
  encryption, deletion and asynchronous lifecycle changes.
- Keep visible strings in both Chinese and English resources. Use the existing
  Android Views, Material and ViewBinding patterns.

## Build and verification

Prepare the Windows toolchain, Rime and build assets using the
[build instructions](README.md#从源码构建). From the repository root, run:

```powershell
./gradlew.bat :app:assembleDebug testDebugUnitTest privacyCheck :app:lintDebug `
  "-Pandroid.injected.build.abi=x86_64" -PrequireRime=true
```

Use `./tools/test-input-experience.ps1 -Serial <device-serial>` for connected
device tests. With a JDK 21 host, also pass `-Jdk17Path <JDK17_HOME>` or set
`JDK17_HOME` for the compiler toolchain. It installs test APKs and temporarily
changes the selected keyboard, restoring it on exit. Use a development device
with synthetic data. The script verifies the app and test APK checksums before
and after execution. Each successful run prints its own report path under
`build/device-apk-verification/`, with both hashes, the device and separate
pass and skip counts. At least one test must pass. Pass `-Verbose` for raw
instrumentation output.

Gradle can keep older APKs in a second output directory when switching
between single-ABI and multi-ABI builds. The device test script follows the
Gradle listing for each APK separately. Use `-ApkPath` to test a specific
application build. The instrumentation APK still comes from Gradle.

To compare the [full and lite Debug builds](tools/resources/README.md#compare-the-two-debug-apks),
run `./tools/package-resource-variants.ps1 -Abi x86_64` for an x86_64 emulator.
Test the two printed paths separately with `-ApkPath`.

Before running the P0 emulator benchmarks or the offline model interruption
test, build `:app:assembleDebug` and `:app:assembleDebugAndroidTest` together
for the emulator ABI. Install the current app split. P0 also needs the
current test APK installed, while the interruption test installs it for
you. Both drivers verify the installed files against those listings before
and after the run. If a listing is missing or a checksum differs, rebuild
and reinstall the matching APKs.

For all ABIs and distribution checks, run
`./tools/package-test-apk.ps1 -Abi universal -MaxApkBytes 180000000` and
`./gradlew.bat :app:assembleRelease -PrequireRime=true --no-parallel`.
Release outputs are intentionally unsigned. Do not commit signing keys.

Describe the behavior changed, verification performed and any tests not run in
your pull request. Do not weaken privacyCheck, Lint, tests or native requirements
to make a build pass. Follow the runtime network and clipboard boundaries in
[AGENTS.md](AGENTS.md). Keep transient verification evidence in the ignored
`.tmp-evidence/` directory.

## Assets and third-party code

The original project artwork is `logo.jpg`. Regenerate the Android launcher
artwork on Windows with `./tools/generate-launcher-icon.ps1`; inspect its framing
on a launcher before submitting. Do not replace third-party license notices.

New dependencies require a clear purpose, pinned versions, compatible licensing
and an offline/privacy assessment. Contributions to project code are made under
the repository's Apache-2.0 license. Third-party data retain their original terms.
