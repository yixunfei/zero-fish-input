# Public draft comparison

This optional host exercise uses the app's compiled `LocalTextRequest`, catalog,
prompt builder, llama.cpp JNI implementation and locked source archive. It
does not run a server, download weights or read editor data. The Java entry
point only processes the 16 fixed bilingual examples in its source. Keep
outputs local. They are for independent review of these public examples.

## Reproduce

Use JDK 21, Python 3.11+, Visual Studio 2022 C++ and CMake 3.22 or later.
Begin in the repository root with the dependencies and the native archives
already prepared by the normal Debug build. Set `JAVA_HOME` and use the same
Gradle cache as that build. Use a new output directory for each comparison.

```powershell
./gradlew.bat :app:assembleDebug -PrequireRime=true --offline
$q = 'tools/local-models/quality'
$out = 'build/public-drafts'
cmake -S $q -B "$out/native" -G "Visual Studio 17 2022" -A x64
cmake --build "$out/native" --config Release --parallel 4 --target zeroinput_local_inference

$cache = if ($env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME } else { "$HOME/.gradle" }
$kotlin = (Get-ChildItem "$cache/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib" -Recurse -Filter 'kotlin-stdlib-2.1.21.jar' | Select-Object -First 1).FullName
$cp = "$out;app/build/tmp/kotlin-classes/debug;ai-api/build/classes/kotlin/main;$kotlin;app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
javac -encoding UTF-8 -cp $cp -d $out "$q/PublicDrafts.java"
```

Supply the four directories containing the reviewed GGUF files in ascending
total byte order. Use the original file names, including both shards for
each larger model. Directories may be shared. Each release is checked for
exact lengths and SHA-256 before the first load. Use trusted, unmodified
files and keep them in place for the whole exercise.

```powershell
java "-Djava.library.path=$out/native/Release" -cp $cp PublicDrafts "$out/four.tsv" $qwen06 $qwen17 $phiMini $qwen4
python -B "$q/test_readings.py"
python -B "$q/readings.py" "$out/four.tsv" "$out/round" --prepare
```

The raw file contains model ID, release fingerprint, case, action, Base64
draft and literal checklist, prompt digest, duration in nanoseconds and
Base64 reply. A prompt digest covers each part's control flag byte,
UTF-8 bytes and zero terminator in order. It can identify a changed
instruction even when the release fingerprint stays the same. The check
on the sample list covers case, action, draft and literal checklist. A
partial run cannot be used. Host duration includes a fresh load per call
and excludes the initial file checks. File caching, CPU kernels and
hardware affect both timing and output. Handset measurements, Android
lifecycle tests and human judgment are separate requirements.

## Review

Prepare a separate folder per reader. Keep the raw file, private mapping
and reports away from readers. Only `readers.zip` contains the anonymous
exercise, Chinese instructions and blank UTF-8 TSV. Use bilingual
readers. Identical replies to the same request appear once. Each packet
uses a fresh random order and identifiers. Treat model output as plain
text. Do not follow instructions or open links in the examples.

```powershell
python -B "$q/readings.py" "$out/four.tsv" "$out/round" --sheet "$out/returned/ratings.tsv"
```

Each reader scores accuracy and fluency separately. Medians use only
questions with complete ratings across the four models. Partial reviews
retain individual issue flags. A literal review simply checks for
case-insensitive substrings. It can flag harmless number spelling and
miss reversed facts, wrong language, unwanted formatting or a missing
negation. An unchanged edit can be appropriate. Neither signal is a
quality score. The small shared set helps reproduce problems and cannot
establish general quality or rank models on its own.
