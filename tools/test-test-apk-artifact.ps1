[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib/TestApkArtifact.ps1')
$fixture = Join-Path ([IO.Path]::GetTempPath()) ('zeroinput-apk-' + [Guid]::NewGuid().ToString('N'))
$currentDirectory = Join-Path $fixture 'app/build/intermediates/apk/debug'
$oldDirectory = Join-Path $fixture 'app/build/outputs/apk/debug'
$locatorDirectory = Join-Path $fixture 'app/build/intermediates/apk_ide_redirect_file/debug/createDebugApkListingFileRedirect'
New-Item -ItemType Directory -Path $currentDirectory, $oldDirectory, $locatorDirectory -Force | Out-Null
$locator = Join-Path $locatorDirectory 'redirect.txt'

function Write-FixtureMetadata([string]$Directory, [object[]]$Elements) {
    @{ applicationId = 'dev.zeroinput.ime.debug'; variantName = 'debug'; elements = $Elements } |
        ConvertTo-Json -Depth 8 | Set-Content (Join-Path $Directory 'output-metadata.json')
}
function Assert-Rejected([scriptblock]$Action) {
    $rejected = $false
    try { & $Action | Out-Null } catch { $rejected = $true }
    if (-not $rejected) { throw 'Expected artifact resolution to fail closed.' }
}

try {
    $package = '    A: package="dev.zeroinput.ime" (Raw: "dev.zeroinput.ime")'
    $application = '      E: application (line=57)'
    $manifest = @($package, $application)
    Assert-ReleaseApkManifest $manifest
    Assert-Rejected { Assert-ReleaseApkManifest @($package) }
    Assert-Rejected { Assert-ReleaseApkManifest @('A: package="dev.zeroinput.ime.debug"', $application) }
    foreach ($flag in @('testOnly(0x01010272)', 'debuggable(0x0101000f)')) {
        $prefix = "        A: http://schemas.android.com/apk/res/android:$flag="
        Assert-ReleaseApkManifest ($manifest + "${prefix}false")
        Assert-Rejected { Assert-ReleaseApkManifest ($manifest + "${prefix}true") }
        Assert-Rejected { Assert-ReleaseApkManifest ($manifest + "${prefix}@0x7f010001") }
        Assert-Rejected { Assert-ReleaseApkManifest ($manifest + "${prefix}false" + "${prefix}true") }
    }
    Write-Output 'PASS: release package identity and packaged testOnly/debuggable flags checked.'

    $element = @{ filters = @(@{ filterType = 'ABI'; value = 'arm64-v8a' }); outputFile = 'app.apk' }
    Write-FixtureMetadata $oldDirectory @($element)
    Set-Content (Join-Path $oldDirectory 'app.apk') 'stale'
    Assert-Rejected { Resolve-TestApkArtifact $fixture 'arm64-v8a' }
    Set-Content $locator 'listingFile=../../../apk/debug/output-metadata.json'
    Assert-Rejected { Resolve-TestApkArtifact $fixture 'arm64-v8a' }
    Write-FixtureMetadata $currentDirectory @($element)
    Set-Content (Join-Path $currentDirectory 'app.apk') 'current'
    $result = Resolve-TestApkArtifact $fixture 'arm64-v8a'
    if ((Get-Content $result.Path -Raw).Trim() -ne 'current') { throw 'Selected stale APK.' }
    Assert-Rejected { Resolve-TestApkArtifact $fixture 'x86_64' }
    $density = @{ filterType = 'DENSITY'; value = 'xxhdpi' }
    $densityOnly = @{ filters = @($density); outputFile = 'app.apk' }
    $mixed = @{ filters = @($element.filters[0], $density); outputFile = 'app.apk' }
    Write-FixtureMetadata $currentDirectory @($densityOnly, $mixed)
    Assert-Rejected { Resolve-TestApkArtifact $fixture 'universal' }
    Assert-Rejected { Resolve-TestApkArtifact $fixture 'arm64-v8a' }
    Write-FixtureMetadata $currentDirectory @($element, $mixed)
    $result = Resolve-TestApkArtifact $fixture 'arm64-v8a'
    if ($result.Element.filters.Count -ne 1) { throw 'Expected only the exact ABI split.' }
    Copy-Item -LiteralPath $result.MetadataPath -Destination (Join-Path $currentDirectory 'previous.json')
    Set-Content $locator 'listingFile=../../../apk/debug/previous.json'
    Assert-Rejected { Resolve-TestApkArtifact $fixture 'arm64-v8a' }
    Set-Content $locator 'listingFile=../../../apk/debug/output-metadata.json'
    Write-Output 'PASS: only the Gradle output listing and exact ABI or unfiltered outputs are accepted.'
    Write-FixtureMetadata $currentDirectory @($element, $element)
    Assert-Rejected { Resolve-TestApkArtifact $fixture 'arm64-v8a' }
    $element.outputFile = '../../../../../outside.apk'
    Write-FixtureMetadata $currentDirectory @($element)
    Assert-Rejected { Resolve-TestApkArtifact $fixture 'arm64-v8a' }
    Write-FixtureMetadata $currentDirectory @(@{ filters = @(); outputFile = 'app.apk' })
    $result = Resolve-TestApkArtifact $fixture 'universal'
    if ((Get-Content $result.Path -Raw).Trim() -ne 'current') { throw 'Universal selection failed.' }
    Write-FixtureMetadata $oldDirectory @(@{ filters = @(); outputFile = 'app.apk' })
    Set-Content $locator 'listingFile=../../../../outputs/apk/debug/output-metadata.json'
    $result = Resolve-TestApkArtifact $fixture 'universal'
    if ($result.Path -ne (Join-Path $oldDirectory 'app.apk')) { throw 'Current locator was not followed after output relocation.' }
    Set-Content $locator 'listingFile=../../../../../../outside.json'
    Assert-Rejected { Resolve-TestApkArtifact $fixture 'universal' }

    $testLocator = Join-Path $fixture 'app/build/intermediates/apk_ide_redirect_file/debugAndroidTest/createDebugAndroidTestApkListingFileRedirect/redirect.txt'
    New-Item -ItemType Directory -Path (Split-Path $testLocator -Parent) -Force | Out-Null
    $testElement = @{ filters = @(); outputFile = 'fixture.apk' }
    $testInfo = @{ applicationId = 'dev.zeroinput.ime.debug.test'; variantName = 'debugAndroidTest'; elements = @($testElement) }
    foreach ($location in @('intermediates', 'outputs')) {
        $directory = Join-Path $fixture "app/build/$location/apk/androidTest/debug"
        New-Item -ItemType Directory -Path $directory -Force | Out-Null
        $testInfo | ConvertTo-Json -Depth 8 | Set-Content (Join-Path $directory 'output-metadata.json')
        Set-Content (Join-Path $directory 'fixture.apk') $location
    }
    $resolveTest = { Resolve-TestApkArtifact $fixture 'universal' -Variant debugAndroidTest }
    Assert-Rejected $resolveTest
    foreach ($location in @('intermediates', 'outputs')) {
        Set-Content $testLocator "listingFile=../../../../$location/apk/androidTest/debug/output-metadata.json"
        $artifact = & $resolveTest
        if ((Get-Content $artifact.Path -Raw).Trim() -ne $location) { throw 'Selected stale test APK.' }
    }
    $testListing = Join-Path $directory 'output-metadata.json'
    $testInfo.elements = @($testElement, @{ filters = $element.filters; outputFile = 'other.apk' })
    $testInfo | ConvertTo-Json -Depth 8 | Set-Content $testListing
    Assert-Rejected $resolveTest
    $testInfo.elements = @($testElement)
    $testInfo.applicationId = 'dev.zeroinput.ime.debug'
    $testInfo | ConvertTo-Json -Depth 8 | Set-Content $testListing
    Assert-Rejected $resolveTest
    $testInfo.applicationId = 'dev.zeroinput.ime.debug.test'
    $testInfo | ConvertTo-Json -Depth 8 | Set-Content $testListing
    Remove-Item -LiteralPath (Join-Path $directory 'fixture.apk')
    Assert-Rejected $resolveTest
    Write-Output 'PASS: instrumentation APK follows its own locator and rejects stale, missing or ambiguous outputs.'

    $delivery = Join-Path $fixture 'build/delivery'
    foreach ($round in @('original', 'failed', 'updated')) {
        $build = {
            param($bundle, $path)
            [IO.File]::WriteAllText($path, "$round-$bundle")
            if ($round -eq 'failed' -and $bundle -eq 'lite') { throw 'Rejected lite fixture.' }
        }
        if ($round -eq 'failed') {
            try {
                New-ResourceApkPair $fixture 'x86_64' $build
                throw 'Expected lite rejection.'
            } catch {
                if ($_.Exception.Message -cne 'Rejected lite fixture.') { throw }
            }
        } else {
            $published = @(New-ResourceApkPair $fixture 'x86_64' $build)
            if ($published.Count -ne 2) { throw 'Expected two delivery paths.' }
        }
        $expected = if ($round -eq 'failed') { 'original' } else { $round }
        foreach ($bundle in @('full', 'lite')) {
            $name = "zeroinput-$bundle-x86_64-debug.apk"
            $apk = Join-Path $delivery "$bundle/$name"
            if ($apk -notin $published) { throw 'Unexpected delivery path.' }
            if ([IO.File]::ReadAllText($apk) -cne "$expected-$bundle") { throw 'Mixed APK deliveries.' }
            $hash = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
            if ([IO.File]::ReadAllText("$apk.sha256") -cne "$hash  $name`n") { throw 'Wrong delivery checksum.' }
        }
        if (Get-ChildItem -LiteralPath $delivery -Filter '.pending-*' -Force) { throw 'Staging data left behind.' }
    }
    Write-Output 'PASS: rejected lite build preserves both previous APKs and checksums; verified replacement succeeds.'

    $nativeSentinel = Join-Path $fixture 'engine-rime/build/native-sentinel'
    $deliverySentinel = Join-Path $fixture 'app/build/outputs/test-apk/sentinel'
    foreach ($sentinel in @($nativeSentinel, $deliverySentinel)) {
        New-Item -ItemType Directory -Path (Split-Path $sentinel -Parent) -Force | Out-Null
        Set-Content -LiteralPath $sentinel 'preserve'
    }
    New-Item -ItemType Directory -Path (Join-Path $fixture 'app/build/intermediates/incremental/packageDebug') -Force | Out-Null
    Reset-TestApkPackaging -RepositoryRoot $fixture
    if ((Test-Path -LiteralPath $currentDirectory) -or (Test-Path -LiteralPath $oldDirectory)) {
        throw 'Debug packaging output was not reset.'
    }
    foreach ($sentinel in @($nativeSentinel, $deliverySentinel)) {
        if ((Get-Content -LiteralPath $sentinel -Raw).Trim() -ne 'preserve') { throw 'Unrelated build data changed.' }
    }
    $linkedOutput = Join-Path $fixture 'app/build/outputs/apk/debug'
    New-Item -ItemType Directory -Path (Split-Path $linkedOutput -Parent) -Force | Out-Null
    $linkTarget = Join-Path $fixture 'protected-link-target'
    New-Item -ItemType Directory -Path $linkTarget -Force | Out-Null
    Set-Content -LiteralPath (Join-Path $linkTarget 'sentinel') 'preserve'
    New-Item -ItemType Junction -Path $linkedOutput -Target $linkTarget | Out-Null
    Assert-Rejected { Reset-TestApkPackaging -RepositoryRoot $fixture }
    if ((Get-Content -LiteralPath (Join-Path $linkTarget 'sentinel') -Raw).Trim() -ne 'preserve') {
        throw 'Linked output target was modified.'
    }
    Write-Output 'PASS: missing locator/listing rejected; stale output ignored; locator relocation followed; missing ABI, duplicate entries and path escapes rejected; universal selected.'
    Write-Output 'PASS: packaging reset removes only Debug ZIP state, rejects links and preserves native caches and deliveries.'
} finally {
    $resolved = [IO.Path]::GetFullPath($fixture)
    $tempRoot = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\') + '\'
    if (-not $resolved.StartsWith($tempRoot, [StringComparison]::OrdinalIgnoreCase) -or
        [IO.Path]::GetFileName($resolved) -notlike 'zeroinput-apk-*') { throw 'Unsafe fixture cleanup path.' }
    Remove-Item -LiteralPath $resolved -Recurse -Force
}
