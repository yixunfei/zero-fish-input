# Dedicated offline Android 10+ device with the Debug IME already selected.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidatePattern('^[a-zA-Z0-9._:-]+$')][string]$Serial,
    [Parameter(Mandatory)][ValidateSet('qwen3-0-6b','qwen3-1-7b','phi-4-mini-instruct','qwen3-4b')][string]$Model
)
$ErrorActionPreference = 'Stop'
$target = 'dev.zeroinput.ime.localmodel.InstalledLocalModelPlatformTest#compareTypingDuringGeneration'
$runner = 'dev.zeroinput.ime.debug.test/androidx.test.runner.AndroidJUnitRunner'
$Model = $Model.ToLowerInvariant()
$lines = & adb -s $Serial shell am instrument -w -r -e class $target -e publicLocalTyping true -e localModelTextId $Model $runner
if ($LASTEXITCODE -or $lines -notcontains 'OK (1 test)' -or $lines -notcontains 'INSTRUMENTATION_CODE: -1' -or
    ($lines -match '^INSTRUMENTATION_STATUS_CODE: -')) {
    throw 'No typing result. Check the offline model, Debug IME, Chinese full layout and test device.'
}

# Discard all other instrumentation output, including diagnostics and stack traces.
$metrics = [ordered]@{}
foreach ($line in $lines) {
    if ($line -cmatch '^INSTRUMENTATION_STATUS: typing_model_id=([a-z0-9-]+)$') {
        if ($Matches[1] -cne $Model) { throw 'Unexpected model' }
        $metrics.Add('model_id', $Model)
    } elseif ($line -cmatch '^INSTRUMENTATION_STATUS: typing_fingerprint=([a-f0-9]{64})$') {
        $metrics.Add('fingerprint', $Matches[1])
    } elseif ($line -cmatch '^INSTRUMENTATION_STATUS: typing_((before|active|after)_(dispatch|frame|editor|cpu)_(p50|p95|max)_us)=([0-9]+)$') {
        $metrics.Add($Matches[1], [long]$Matches[5])
    }
}
if ($metrics.Count -ne 38) { throw 'Incomplete typing report' }
foreach ($phase in 'before','active','after') {
    foreach ($item in 'dispatch','frame','editor','cpu') {
        $prefix = "${phase}_${item}"
        if ($metrics["${prefix}_p50_us"] -gt $metrics["${prefix}_p95_us"] -or
            $metrics["${prefix}_p95_us"] -gt $metrics["${prefix}_max_us"]) {
            throw 'Inconsistent typing measurements'
        }
    }
}
$metrics | ConvertTo-Json
