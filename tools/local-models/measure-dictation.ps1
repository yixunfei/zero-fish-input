# Use a dedicated offline Debug device and the pinned public 2024 SenseVoice fixtures.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidatePattern('^[a-zA-Z0-9_.-]+$')][string]$Serial,
    [Parameter(Mandatory)][string]$FixtureDirectory
)
$ErrorActionPreference = 'Stop'
$app = 'dev.zeroinput.ime.debug'
$runner = "$app.test/androidx.test.runner.AndroidJUnitRunner"
$test = 'dev.zeroinput.ime.localmodel.LocalImeDictationPlatformTest#measurePublicMandarinTwice'
$id = [guid]::NewGuid().ToString('N')
$device = "/data/local/tmp/speech-probe-$id"
$private = "no_backup/speech-probe-$id"
$files = [ordered]@{
    'model.int8.onnx' = 'c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51'
    'tokens.txt' = 'f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc'
    'zh.wav' = 'b77f1794fe374a0ba1ee1dc458bfaf9349496cbbfc32780c50ba3c5a7ad8e373'
}

function Invoke-SpeechDevice {
    $output = & adb -s $Serial @args
    if ($LASTEXITCODE) { throw 'Speech test device command failed.' }
    $output
}

foreach ($name in $files.Keys) {
    if ((Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path $FixtureDirectory $name)).Hash -ne $files[$name]) {
        throw "Unexpected public fixture digest for $name."
    }
}
if (!(Invoke-SpeechDevice shell dumpsys connectivity | Select-String '^\s*Active default network: none\s*$')) {
    throw 'Disconnect the dedicated test device first.'
}
$hasPrivate = $false
$hasDevice = $false
try {
    Invoke-SpeechDevice shell run-as $app mkdir -p no_backup | Out-Null
    Invoke-SpeechDevice shell run-as $app mkdir $private | Out-Null
    $hasPrivate = $true
    Invoke-SpeechDevice shell mkdir $device | Out-Null
    $hasDevice = $true
    foreach ($name in $files.Keys) {
        Invoke-SpeechDevice push (Join-Path $FixtureDirectory $name) "$device/$name" | Out-Null
        Invoke-SpeechDevice shell run-as $app cp "$device/$name" "$private/$name" | Out-Null
        Invoke-SpeechDevice shell rm "$device/$name" | Out-Null
    }
    $lines = Invoke-SpeechDevice shell am instrument -w -r -e class $test -e publicDictationTiming $id $runner
    if ($lines -notcontains 'OK (1 test)' -or $lines -notcontains 'INSTRUMENTATION_CODE: -1' -or
        ($lines -match '^INSTRUMENTATION_STATUS_CODE: -')) { throw 'Public speech test failed.' }
    $report = [ordered]@{}
    $keys = @('prepare_us','hold_us','release_to_commit_us','transcribing_us','loading_after_release',
        'baseline_pss_kib','peak_sampled_pss_kib','inference_pss_samples','ms')
    foreach ($step in 'first','repeat') {
        foreach ($field in ($keys + @('thermal_before','thermal_peak','thermal_after'))) {
            $key = "speech_${step}_$field"
            $values = @($lines -cmatch "^INSTRUMENTATION_STATUS: $key=([0-9]+)$")
            if (!$values.Count -and $field.StartsWith('thermal_')) { continue }
            if ($values.Count -ne 1) { throw "Unexpected public metric count for $key." }
            $report.Add($key, [long]$values[0].Split('=')[-1])
        }
    }
} finally {
    try {
        if ($hasPrivate) {
            foreach ($name in $files.Keys) { Invoke-SpeechDevice shell run-as $app rm -f "$private/$name" | Out-Null }
            Invoke-SpeechDevice shell run-as $app rmdir $private | Out-Null
        }
    } finally {
        if ($hasDevice) {
            foreach ($name in $files.Keys) { Invoke-SpeechDevice shell rm -f "$device/$name" | Out-Null }
            Invoke-SpeechDevice shell rmdir $device | Out-Null
        }
    }
}
$report | ConvertTo-Json
