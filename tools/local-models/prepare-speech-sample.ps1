# Reproduce only the fixed public phrase used in the Android speech tests.
param([Parameter(Mandatory)][string]$OutputFile)
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Speech
$format = [System.Speech.AudioFormat.SpeechAudioFormatInfo]::new(
    16000, [System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen, [System.Speech.AudioFormat.AudioChannel]::Mono
)
$voice = [System.Speech.Synthesis.SpeechSynthesizer]::new()
$audio = [System.IO.MemoryStream]::new()
try {
    $voice.SelectVoice("Microsoft Huihui Desktop")
    $voice.SetOutputToAudioStream($audio, $format)
    $voice.Speak("明天早上我们一起去公园")
    $voice.SetOutputToNull()
    $pcm = $audio.ToArray()
} finally {
    $voice.Dispose()
    $audio.Dispose()
}
$first = 0
while ($first -lt $pcm.Length -and [Math]::Abs([int][BitConverter]::ToInt16($pcm, $first)) -le 90) { $first += 2 }
$last = $pcm.Length
while ($last -gt 0 -and [Math]::Abs([int][BitConverter]::ToInt16($pcm, $last - 2)) -le 90) { $last -= 2 }
$start = [Math]::Max(0, $first - 320)
$length = [Math]::Min($pcm.Length, $last + 1600) - $start
$stream = [System.IO.MemoryStream]::new()
$writer = [System.IO.BinaryWriter]::new($stream)
try {
    $writer.Write([Text.Encoding]::ASCII.GetBytes("RIFF"))
    $writer.Write([int](36 + $length))
    $writer.Write([Text.Encoding]::ASCII.GetBytes("WAVEfmt "))
    $writer.Write([int]16)
    $writer.Write([int16]1)
    $writer.Write([int16]1)
    $writer.Write([int]16000)
    $writer.Write([int]32000)
    $writer.Write([int16]2)
    $writer.Write([int16]16)
    $writer.Write([Text.Encoding]::ASCII.GetBytes("data"))
    $writer.Write([int]$length)
    $writer.Write($pcm, $start, $length)
    $stream.Position = 0
    if ((Get-FileHash -InputStream $stream -Algorithm SHA256).Hash -ne
        "a62ab574e1e4168883ddb14d5284b9b5c15f05096671f469583a045ea0d82f77") {
        throw "The installed voice does not match the fixed recording."
    }
    $file = [IO.File]::Open($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputFile),
        [IO.FileMode]::CreateNew, [IO.FileAccess]::Write)
    try { $stream.WriteTo($file) } finally { $file.Dispose() }
} finally {
    $writer.Dispose()
    $stream.Dispose()
}
