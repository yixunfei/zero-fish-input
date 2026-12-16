Set-StrictMode -Version Latest

function Assert-ReleaseApkManifest {
    param([Parameter(Mandatory = $true)][string[]]$ManifestTree)

    # Check the packaged manifest, since ABI injection can change it after merging.
    $packages = @($ManifestTree -cmatch '^\s*A: package=')
    $applications = @($ManifestTree -cmatch '^\s*E: application\s')
    if ($packages.Count -ne 1 -or $packages[0] -cnotmatch '^\s*A: package="dev\.zeroinput\.ime"(?:\s|$)' -or
        $applications.Count -ne 1) {
        throw 'Expected the ZeroInput release application in the APK manifest.'
    }
    foreach ($attribute in @('testOnly', 'debuggable')) {
        $flags = @($ManifestTree -cmatch "^\s*A: [^\s=]+:${attribute}\b")
        if ($flags.Count -gt 1 -or ($flags.Count -eq 1 -and $flags[0] -cnotmatch '=false\s*$')) {
            throw "Release APK must omit android:$attribute or set it to false."
        }
    }
}

function Reset-TestApkPackaging {
    param([Parameter(Mandatory = $true)][string]$RepositoryRoot)

    # AGP incremental ZIP replacement can retain removed library/DEX bytes.
    # Reset only reproducible Debug packaging state, never native caches or deliveries.
    $root = [IO.Path]::GetFullPath($RepositoryRoot)
    $build = [IO.Path]::GetFullPath((Join-Path $root 'app/build'))
    $targets = @('intermediates/incremental/packageDebug', 'intermediates/apk/debug', 'outputs/apk/debug') |
        ForEach-Object { [IO.Path]::GetFullPath((Join-Path $build $_)) }
    foreach ($path in $targets) {
        if (-not $path.StartsWith($build + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
            throw 'Unsafe APK packaging reset path.'
        }
        $ancestor = $path
        while ($ancestor -and $ancestor.Length -ge $root.Length) {
            if (Test-Path -LiteralPath $ancestor) {
                if ((Get-Item -LiteralPath $ancestor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
                    throw 'APK packaging reset cannot traverse links.'
                }
            }
            $ancestor = Split-Path $ancestor -Parent
        }
        if (Test-Path -LiteralPath $path) {
            if (@(Get-ChildItem -LiteralPath $path -Recurse -Force -Attributes ReparsePoint).Count -gt 0) {
                throw 'APK packaging reset cannot remove linked content.'
            }
        }
    }
    # Validate every path before removing any state.
    foreach ($path in $targets) {
        if (Test-Path -LiteralPath $path) { Remove-Item -LiteralPath $path -Recurse -Force }
    }
}

function Resolve-TestApkArtifact {
    param(
        [Parameter(Mandatory = $true)][string]$RepositoryRoot,
        [Parameter(Mandatory = $true)][string]$Abi,
        [ValidateSet('debug', 'release', 'debugAndroidTest')][string]$Variant = 'debug'
    )

    # AGP changes output directories when android.injected.build.abi is set.
    # Follow the locator produced by this build, never prefer either directory.
    $buildRoot = [IO.Path]::GetFullPath((Join-Path $RepositoryRoot 'app/build'))
    $taskVariant = $Variant.Substring(0, 1).ToUpperInvariant() + $Variant.Substring(1)
    $locator = Join-Path $buildRoot "intermediates/apk_ide_redirect_file/$Variant/create${taskVariant}ApkListingFileRedirect/redirect.txt"
    if (-not (Test-Path -LiteralPath $locator -PathType Leaf)) { throw 'Current Gradle APK locator is missing.' }
    $listings = @(Get-Content -LiteralPath $locator | Where-Object { $_.StartsWith('listingFile=') })
    if ($listings.Count -ne 1) { throw 'Expected one Gradle APK listing locator.' }
    $relative = $listings[0].Substring('listingFile='.Length)
    if ([IO.Path]::IsPathRooted($relative)) { throw 'APK listing must use a relative path.' }
    $metadataPath = [IO.Path]::GetFullPath((Join-Path (Split-Path $locator -Parent) $relative))
    if (-not $metadataPath.StartsWith($buildRoot + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase) -or
        [IO.Path]::GetFileName($metadataPath) -cne 'output-metadata.json') {
        throw 'Expected the Gradle output listing inside the build directory.'
    }
    $directory = Split-Path $metadataPath -Parent
    if (-not (Test-Path -LiteralPath $metadataPath -PathType Leaf)) {
        throw 'Current Gradle APK metadata is missing.'
    }
    $metadata = Get-Content -LiteralPath $metadataPath -Raw | ConvertFrom-Json
    $applicationId = switch ($Variant) {
        'release' { 'dev.zeroinput.ime' }
        'debug' { 'dev.zeroinput.ime.debug' }
        'debugAndroidTest' { 'dev.zeroinput.ime.debug.test' }
    }
    if ($metadata.applicationId -cne $applicationId -or $metadata.variantName -cne $Variant) {
        throw 'Unexpected Gradle APK identity.'
    }
    if ($Variant -eq 'debugAndroidTest' -and ($Abi -ne 'universal' -or @($metadata.elements).Count -ne 1)) {
        throw 'Expected one unfiltered instrumentation APK.'
    }
    $matches = @($metadata.elements | Where-Object {
        # A density or language split is not a standalone APK for this target.
        $filters = $_.filters
        if ($filters -isnot [array]) { $false }
        elseif ($Abi -eq 'universal') { $filters.Count -eq 0 }
        else { $filters.Count -eq 1 -and $filters[0].filterType -ceq 'ABI' -and $filters[0].value -ceq $Abi }
    })
    if ($matches.Count -ne 1) { throw 'Expected exactly one current APK for the requested ABI.' }
    $name = [string]$matches[0].outputFile
    if ([IO.Path]::IsPathRooted($name) -or [IO.Path]::GetFileName($name) -ne $name) {
        throw 'Expected an APK filename beside its metadata.'
    }
    $path = [IO.Path]::GetFullPath((Join-Path $directory $name))
    if (-not $path.StartsWith($directory + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase) -or
        [IO.Path]::GetExtension($path) -ne '.apk' -or -not (Test-Path -LiteralPath $path -PathType Leaf)) {
        throw 'Invalid or missing current APK output.'
    }
    return @{ Path = $path; MetadataPath = $metadataPath; LocatorPath = $locator; Element = $matches[0] }
}

function New-ResourceApkPair {
    param(
        [Parameter(Mandatory = $true)][string]$RepositoryRoot,
        [Parameter(Mandatory = $true)][ValidateSet('arm64-v8a', 'armeabi-v7a', 'x86_64')][string]$Abi,
        [Parameter(Mandatory = $true)][scriptblock]$BuildAndVerify
    )

    $delivery = Join-Path $RepositoryRoot 'build/delivery'
    $staging = Join-Path $delivery ('.pending-' + [guid]::NewGuid().ToString('N'))
    $bundles = @('full', 'lite')
    New-Item -ItemType Directory -Path $staging -ErrorAction Stop | Out-Null
    try {
        foreach ($bundle in $bundles) {
            $path = Join-Path $staging "zeroinput-$bundle-$Abi-debug.apk"
            & $BuildAndVerify $bundle $path
            $hash = (Get-FileHash -LiteralPath $path -Algorithm SHA256 -ErrorAction Stop).Hash.ToLowerInvariant()
            [IO.File]::WriteAllText("$path.sha256", "$hash  $([IO.Path]::GetFileName($path))`n")
        }
        # A failed second build or check must leave both previous deliveries intact.
        foreach ($bundle in $bundles) {
            $destination = Join-Path $delivery $bundle
            New-Item -ItemType Directory -Force -Path $destination -ErrorAction Stop | Out-Null
            $path = Join-Path $staging "zeroinput-$bundle-$Abi-debug.apk"
            Move-Item -LiteralPath $path, "$path.sha256" -Destination $destination -Force -ErrorAction Stop
            Write-Output (Join-Path $destination ([IO.Path]::GetFileName($path)))
        }
    } finally {
        foreach ($bundle in $bundles) {
            $path = Join-Path $staging "zeroinput-$bundle-$Abi-debug.apk"
            foreach ($file in @($path, "$path.sha256")) {
                if (Test-Path -LiteralPath $file -PathType Leaf) { Remove-Item -LiteralPath $file -Force }
            }
        }
        [IO.Directory]::Delete($staging)
    }
}
