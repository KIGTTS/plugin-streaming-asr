#Requires -Version 7.0
param([string]$SourceDirectory)
$ErrorActionPreference = 'Stop'
$source = 'https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07'
$target = Join-Path $PSScriptRoot 'src/main/assets/models/sensevoice'
$hashes = @{
    'model.int8.onnx' = 'c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51'
    'tokens.txt' = 'f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc'
}
foreach ($name in $hashes.Keys) {
    $file = Join-Path $target $name
    if (-not (Test-Path -LiteralPath $file -PathType Leaf)) {
        $temp = Join-Path ([IO.Path]::GetTempPath()) ([IO.Path]::GetRandomFileName())
        try {
            if ($SourceDirectory) {
                Copy-Item -LiteralPath (Join-Path $SourceDirectory $name) -Destination $temp
            } else {
                Invoke-WebRequest -Uri "$source/$name" -OutFile $temp -MaximumRetryCount 2
            }
            if ((Get-FileHash -LiteralPath $temp -Algorithm SHA256).Hash -ne $hashes[$name]) {
                throw "SenseVoice download checksum mismatch: $name"
            }
            Copy-Item -LiteralPath $temp -Destination $file
        } finally {
            if (Test-Path -LiteralPath $temp) { Remove-Item -LiteralPath $temp }
        }
    }
    if ((Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash -ne $hashes[$name]) {
        throw "Bundled SenseVoice checksum mismatch: $name"
    }
}
