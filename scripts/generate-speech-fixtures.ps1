param([Parameter(Mandatory=$true)][string]$CasesJson,[Parameter(Mandatory=$true)][string]$OutputDirectory)
$ErrorActionPreference='Stop'
Add-Type -AssemblyName System.Speech
New-Item -ItemType Directory -Path $OutputDirectory -Force | Out-Null
$cases=Get-Content -LiteralPath $CasesJson -Raw -Encoding utf8 | ConvertFrom-Json
$synth=[System.Speech.Synthesis.SpeechSynthesizer]::new()
try{
    $format=[System.Speech.AudioFormat.SpeechAudioFormatInfo]::new(16000,[System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen,[System.Speech.AudioFormat.AudioChannel]::Mono)
    foreach($voice in @('Microsoft Huihui Desktop','Microsoft Kangkang','Microsoft Yaoyao')){
        $synth.SelectVoice($voice)
        foreach($case in $cases){
            $file=Join-Path $OutputDirectory (($voice -replace ' ','_')+'-'+$case.id+'.wav')
            $synth.SetOutputToWaveFile($file,$format)
            $synth.Speak([string]$case.text)
            $synth.SetOutputToNull()
        }
    }
}finally{$synth.Dispose()}
Write-Output 'Synthetic Mandarin fixtures generated locally.'
