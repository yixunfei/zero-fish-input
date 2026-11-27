param(
    [Parameter(Mandatory)] [string] $OutputDirectory,
    [Parameter(Mandatory)] [string] $Sdk
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$sdk = (Resolve-Path $Sdk).Path
$out = (New-Item -ItemType Directory -Path $OutputDirectory).FullName
$tools = Join-Path $sdk 'build-tools/36.0.0'
$platform = Join-Path $sdk 'platforms/android-36/android.jar'
$classes = (New-Item -ItemType Directory -Path "$out/classes").FullName
$unsigned = "$out/fixture-unsigned.apk"
$aligned = "$out/fixture-aligned.apk"
$fixture = "$out/first-chinese-fixture.apk"
$debugKey = Join-Path $env:USERPROFILE '.android/debug.keystore'

& "$env:JAVA_HOME/bin/javac.exe" --release 17 -classpath $platform -d $classes "$PSScriptRoot/FirstChineseBenchmark.java"
$inputs = @(Get-ChildItem $classes -Recurse -Filter '*.class' | ForEach-Object FullName)
& "$tools/d8.bat" --min-api 29 --lib $platform --output $out @inputs
& "$tools/aapt2.exe" link -I $platform --manifest "$PSScriptRoot/AndroidManifest.xml" -o $unsigned
& "$env:JAVA_HOME/bin/jar.exe" --update --file $unsigned -C $out classes.dex
& "$tools/zipalign.exe" 4 $unsigned $aligned
& "$tools/apksigner.bat" sign --ks $debugKey --ks-key-alias androiddebugkey --ks-pass pass:android --out $fixture $aligned
& "$tools/apksigner.bat" verify $fixture
Get-FileHash $fixture
