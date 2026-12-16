[CmdletBinding()]
param([ValidateSet('arm64-v8a', 'armeabi-v7a', 'x86_64')][string]$Abi = 'arm64-v8a')
$ErrorActionPreference = 'Stop'
$repositoryRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
. (Join-Path $PSScriptRoot 'lib/TestApkArtifact.ps1')
Push-Location $repositoryRoot
try {
    New-ResourceApkPair -RepositoryRoot $repositoryRoot -Abi $Abi -BuildAndVerify {
        param($bundle, $path)
        Reset-TestApkPackaging -RepositoryRoot $repositoryRoot
        & ./gradlew.bat :app:assembleDebug -PrequireRime=true "-PresourceBundle=$bundle" "-Pandroid.injected.build.abi=$Abi" "-Pandroid.injected.testOnly=false" --no-parallel
        if ($LASTEXITCODE -ne 0) { throw 'Variant build failed' }
        $artifact = Resolve-TestApkArtifact -RepositoryRoot $repositoryRoot -Abi $Abi
        Copy-Item -LiteralPath $artifact.Path -Destination $path
        & python tools/resources/verify-apk.py $bundle $path --abis $Abi
        if ($LASTEXITCODE -ne 0) { throw 'Variant contents failed validation' }
        & ./tools/check-apk-installable.ps1 -ApkPath $path -ExpectedPackage 'dev.zeroinput.ime.debug' -ExpectedAbi $Abi |
            Write-Verbose
    }
} finally { Pop-Location }
