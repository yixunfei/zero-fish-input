[CmdletBinding()]
param(
    [ValidateSet('full','lite')][string]$Bundle = 'full',
    [ValidateSet('arm64-v8a','armeabi-v7a','x86_64')][string]$Abi = 'arm64-v8a',
    [string]$SdkRoot = $env:ANDROID_SDK_ROOT,
    [ValidateRange(1, [long]::MaxValue)][long]$MaxApkBytes = 80000000
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
. (Join-Path $PSScriptRoot 'lib/TestApkArtifact.ps1')
if (-not $SdkRoot) { $SdkRoot = $env:ANDROID_HOME }
if (-not $SdkRoot) { throw 'Specify the Android SDK with -SdkRoot or ANDROID_SDK_ROOT.' }
$zipalign = Join-Path $SdkRoot 'build-tools/36.0.0/zipalign.exe'
$aapt2 = Join-Path $SdkRoot 'build-tools/36.0.0/aapt2.exe'
if (-not (Test-Path -LiteralPath $zipalign -PathType Leaf)) { throw "Missing $zipalign" }
if (-not (Test-Path -LiteralPath $aapt2 -PathType Leaf)) { throw "Missing $aapt2" }

Push-Location $root
try {
    & ./gradlew.bat :app:assembleRelease --no-parallel -PrequireRime=true "-PresourceBundle=$Bundle" `
        "-Pandroid.injected.build.abi=$Abi" "-Pandroid.injected.testOnly=false"
    if ($LASTEXITCODE -ne 0) { throw 'Release build failed.' }
    $artifact = Resolve-TestApkArtifact -RepositoryRoot $root -Abi $Abi -Variant release
    if (-not $artifact.Path.EndsWith('-unsigned.apk')) { throw 'Expected the unsigned Gradle release output.' }

    $run = New-Item -ItemType Directory -Path "build/compact-release/$Bundle-$Abi-$([guid]::NewGuid().ToString('N'))"
    $apk = Join-Path $run.FullName "zeroinput-$Bundle-$Abi-unsigned.apk"
    & $zipalign -z -P 16 4 $artifact.Path $apk
    if ($LASTEXITCODE -ne 0) { throw 'APK recompression failed.' }
    & $zipalign -c -P 16 4 $apk
    if ($LASTEXITCODE -ne 0) { throw 'APK alignment failed.' }
    $manifestTree = @(& $aapt2 dump xmltree --file AndroidManifest.xml $apk)
    if ($LASTEXITCODE -ne 0) { throw 'Cannot read the repacked AndroidManifest.xml.' }
    Assert-ReleaseApkManifest -ManifestTree $manifestTree
    & python tools/resources/verify-apk.py $Bundle $apk --abis $Abi --same-payload-as $artifact.Path
    if ($LASTEXITCODE -ne 0) { throw 'Repacked APK contents failed verification.' }
    & python tools/resources/apk_size.py $apk --max-bytes $MaxApkBytes --report (Join-Path $run.FullName 'APK-SIZE.json')
    if ($LASTEXITCODE -ne 0) { throw 'APK delivery gate failed. See APK-SIZE.json in the run directory.' }
    Write-Output $apk
} finally {
    Pop-Location
}
