# Dedicated test device only. Instrumentation restarts the app, so close the IME and assistant first.
# Requires the Debug app built with -PpublicLocalTextBenchmark=true and its matching test APK.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidatePattern('^[a-zA-Z0-9._:-]+$')][string]$Serial,
    [Parameter(Mandatory)][ValidateSet('qwen3-0-6b','qwen3-1-7b','phi-4-mini-instruct','qwen3-4b')][string]$Model,
    [switch]$RepeatPolish
)
$ErrorActionPreference = 'Stop'
$target = 'dev.zeroinput.ime.localmodel.InstalledLocalModelPlatformTest#measureInstalledTextModel'
$runner = 'dev.zeroinput.ime.debug.test/androidx.test.runner.AndroidJUnitRunner'
$Model = $Model.ToLowerInvariant()
$options = @('-e', 'publicInstalledModelBenchmark', 'true', '-e', 'localModelTextId', $Model)
if ($RepeatPolish) { $options += @('-e', 'publicRepeatPolish', 'true') }
$lines = & adb -s $Serial shell am instrument -w -r -e class $target @options $runner
if ($LASTEXITCODE -or $lines -notcontains 'OK (1 test)' -or $lines -notcontains 'INSTRUMENTATION_CODE: -1' -or
    ($lines -match '^INSTRUMENTATION_STATUS_CODE: -')) {
    throw 'Measurement failed. Check the benchmark build, installed model, offline settings and thermal status.'
}

# Only the public model ID, fingerprint and named measurements may leave the test output.
$metrics = [ordered]@{}
$fields = 'ms|before_load_us|load_us|first_token_us|request_to_first_token_us|output_tokens|' +
    'prompt_tokens|context_tokens|tokens_per_second|decode_span_us|' +
    'peak_sampled_pss_kib|inference_pss_samples|baseline_pss_kib|thermal_before|thermal_peak|thermal_after'
$numeric = '^INSTRUMENTATION_STATUS: installed_(total_ram_bytes|cancel_to_release_us|' +
    '(?:first|stop|retry|polish[2-5]?)_(?:' + $fields + '))=([0-9]+(?:\.[0-9]+)?(?:E-?[0-9]+)?)$'
foreach ($line in $lines) {
    if ($line -cmatch '^INSTRUMENTATION_STATUS: installed_model_id=([a-z0-9-]+)$') {
        if ($Matches[1] -cne $Model) { throw 'Unexpected model ID' }
        $metrics.Add('model_id', $Model)
    } elseif ($line -cmatch '^INSTRUMENTATION_STATUS: installed_fingerprint=([a-f0-9]{64})$') {
        $metrics.Add('fingerprint', $Matches[1])
    } elseif ($line -cmatch $numeric) {
        $value = [double]::Parse($Matches[2], [cultureinfo]::InvariantCulture)
        if ([double]::IsInfinity($value)) { throw 'Invalid measurement' }
        $metrics.Add($Matches[1], $value)
    }
}
$required = @('model_id','fingerprint','total_ram_bytes','cancel_to_release_us')
$steps = @('first','stop','retry','polish')
if ($RepeatPolish) { $steps += @('polish2','polish3','polish4','polish5') }
foreach ($step in $steps) {
    $names = @('ms','peak_sampled_pss_kib','baseline_pss_kib','inference_pss_samples')
    if ($step -ne 'stop') {
        $names += @('before_load_us','load_us','first_token_us','request_to_first_token_us',
            'output_tokens','prompt_tokens','context_tokens','decode_span_us')
    }
    if ($step.StartsWith('polish')) { $names += 'tokens_per_second' }
    if ($RepeatPolish) { $names += @('thermal_before','thermal_peak','thermal_after') }
    foreach ($name in $names) { $required += "${step}_$name" }
}
foreach ($key in $required) {
    if (!$metrics.Contains($key)) { throw "Incomplete report. Missing $key" }
}
foreach ($step in $steps) {
    if ($step -eq 'stop') { continue }
    $nativeFirst = $metrics["${step}_first_token_us"]
    $sum = $metrics["${step}_before_load_us"] + $nativeFirst
    $requestFirst = $metrics["${step}_request_to_first_token_us"]
    # The probe floors each interval to microseconds after adding the original nanoseconds.
    if ($nativeFirst -lt $metrics["${step}_load_us"] -or $requestFirst -lt $sum -or $requestFirst -gt ($sum + 1)) {
        throw "Inconsistent first token timing for $step"
    }
}
$metrics | ConvertTo-Json
