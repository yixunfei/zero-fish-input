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

### Offline typing quality

Run `:engine-english:test` after preparing the toolchain. Inspect the
`quality_en`, `quality_messages` and `quality_cost` lines in
`engine-english/build/test-results/test/TEST-*.xml`. The SHA-256 checks in
[EnglishQualityTest](engine-english/src/test/kotlin/dev/zeroinput/engine/english/EnglishQualityTest.kt)
pin the project's public association table, its 224 English continuations
and the 691-word reference. After warm-up, three keys must preserve the
literal and expose at least 202 targets in the next seven slots, including
all 112 reference hits. The [100 original messages](engine-english/src/test/resources/english-messages.tsv)
must complete on both engines with fewer actions overall and no group cost
increase. JVM allocations and timings are diagnostic only.

Use a disposable offline device and Python 3.10 or newer. Run twice on the
same ABI and public resources. Keep both reports and the fingerprint of
[the resource lock](tools/dictionaries/sources.lock.json). This PowerShell
example saves only numeric fixture results and runner status.

```powershell
$device = 'emulator-5554'  # Replace with the dedicated test serial.
$classes = 'MatchingQualityTest','TypingTasksTest','TypingSurfaceTest' |
    ForEach-Object { "dev.zeroinput.ime.$_" }
New-Item -ItemType Directory -Force .tmp-evidence | Out-Null
Get-FileHash tools/dictionaries/sources.lock.json
foreach ($i in 1,2) {
    $file = ".tmp-evidence/typing-$i.txt"
    $run = ./tools/test-input-experience.ps1 -Serial $device -TestClass ($classes -join ',') -Verbose 4>&1
    $run | Where-Object { $_ -is [System.Management.Automation.VerboseRecord] } |
        ForEach-Object { $_.Message -split "`n" } |
        Where-Object { $_ -match '^(INSTRUMENTATION_STATUS: (quality_|road_|visible_)|INSTRUMENTATION_STATUS_CODE: |OK \(|FAILURES!!!)' } |
        Set-Content -Encoding utf8 $file
    $run | Where-Object { $_ -like 'Device test report:*' }
    foreach ($split in 'dev','check') {
        python tools/typing-quality.py $split $file
        if ($LASTEXITCODE) { throw "Invalid $split run" }
    }
}
```

[MatchingQualityTest](app/src/androidTest/kotlin/dev/zeroinput/ime/MatchingQualityTest.kt)
requires native Rime, all 16 protected spellings in first place with correction
off and on, and at least 4 and 8 of the 8 typos in the top five respectively.
With correction on, at least 5 typos must rank first. Its second test feeds
incomplete and degraded rankings to the same checks.

[TypingTasksTest](app/src/androidTest/kotlin/dev/zeroinput/ime/TypingTasksTest.kt)
checks the digest of [600 authored tasks](app/src/androidTest/assets/typing-tasks.tsv).
IDs divisible by five are reserved for acceptance. A first-page target can
still fail if input remains pending. Each task allows up to three pages per
attempt and one scripted typo repair. Mixed tasks must commit both parts.
Nine-key has one configuration. All other groups run with correction off
and on. Counts include page changes, language changes and individual deletes.

To evaluate the initials change against a saved run from before that fix,
append `--before path/to/reference.txt` to the Python command for each split.
The comparison pairs identical completed IDs, reports gains and losses and
rejects a lost completion, increased paired cost, a lost full-spelling first
choice or no net gain for initials with correction enabled. For two repeats
of the same build, compare the counts without this improvement requirement.
Keep input text and personal data out of reports.

## Assets and third-party code

The original project artwork is `logo.jpg`. Regenerate the Android launcher
artwork on Windows with `./tools/generate-launcher-icon.ps1`; inspect its framing
on a launcher before submitting. Do not replace third-party license notices.

New dependencies require a clear purpose, pinned versions, compatible licensing
and an offline/privacy assessment. Contributions to project code are made under
the repository's Apache-2.0 license. Third-party data retain their original terms.
