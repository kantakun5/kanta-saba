# B-234a Lane A2: generate & verify the offline Fugu TV sync test fixture.
#
# Synthesizes a 10s 640x360/24fps control video (testsrc2 + flash bands + visible
# frame id/time text) and a 440Hz pulse audio track via aevalsrc sample-time gating
# (the default `volume` eval=once gate is forbidden), encodes H.264/AAC-LC MP4 with
# ffmpeg only (fully offline), then verifies common-origin PTS / A/V sync and the
# visible id on all 240 frames via verify_tv_test_fixture.py.
#
# Default output: %LOCALAPPDATA%\Temp\fugu-tv-verify\<repo-slug>-<hash8>\fixture\
# (git-untracked). Exit code propagates the verifier result.
[CmdletBinding()]
param(
    [string]$OutDir = "",
    [string]$Ffmpeg = "C:\fugu-work\tools\ffmpeg\bin\ffmpeg.exe",
    [string]$Ffprobe = "C:\fugu-work\tools\ffmpeg\bin\ffprobe.exe",
    [string]$Python = "python"
)

$ErrorActionPreference = "Stop"

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if ([string]::IsNullOrWhiteSpace($OutDir)) {
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $hex = ([System.BitConverter]::ToString($sha.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($RepoRoot)))).Replace("-", "").ToLower()
    } finally { $sha.Dispose() }
    $slug = (Split-Path $RepoRoot -Leaf) -replace '[^A-Za-z0-9_.-]', '-'
    $OutDir = Join-Path $env:LOCALAPPDATA ("Temp\fugu-tv-verify\{0}-{1}\fixture" -f $slug, $hex.Substring(0, 8))
}
$OutDirFull = [System.IO.Path]::GetFullPath($OutDir)
if ($OutDirFull -notlike "*\Temp\fugu-tv-verify\*") {
    throw "Refusing output dir outside Temp\fugu-tv-verify: $OutDirFull"
}
if (Test-Path -LiteralPath $OutDirFull) {
    Remove-Item -LiteralPath $OutDirFull -Recurse -Force
}
New-Item -ItemType Directory -Force -Path $OutDirFull | Out-Null

if (-not (Test-Path -LiteralPath $Ffmpeg)) { throw "ffmpeg not found: $Ffmpeg" }
if (-not (Test-Path -LiteralPath $Ffprobe)) { throw "ffprobe not found: $Ffprobe" }
if (-not (Test-Path -LiteralPath "C:\Windows\Fonts\consola.ttf")) { throw "consola.ttf not found" }

$Mp4 = Join-Path $OutDirFull "fugu-tv-sync-test-10s.mp4"

$Vf = "drawbox=x=16:y=16:w=460:h=44:color=black@1.0:t=fill," +
      "drawbox=x=20:y=290:w=600:h=50:color=black@1.0:t=fill," +
      "drawbox=x=20:y=290:w=600:h=50:color=white@1.0:t=fill:enable='lt(mod(t,1),0.125)'," +
      "drawtext=fontfile='C\:/Windows/Fonts/consola.ttf':fontsize=24:fontcolor=white:x=24:y=26:text='F=%{eif\:n\:d\:3}/240 T=%{pts\:hms}'"

$Ae = "aevalsrc='if(lt(mod(t,1),0.12),0.5*sin(2*PI*440*t),0)|if(lt(mod(t,1),0.12),0.5*sin(2*PI*440*t),0)':s=48000:c=stereo:d=10"

Write-Host "Encoding fixture -> $Mp4"
& $Ffmpeg -y -v error -stats -f lavfi -i "testsrc2=size=640x360:rate=24:duration=10" `
    -f lavfi -i $Ae `
    -vf $Vf -map 0:v -map 1:a `
    -c:v libx264 -pix_fmt yuv420p -r 24 -g 24 -video_track_timescale 12288 -movflags +faststart `
    -c:a aac -b:a 128k -ar 48000 -ac 2 $Mp4
if ($LASTEXITCODE -ne 0) { throw "ffmpeg encode failed ($LASTEXITCODE)" }

$VerifyPy = Join-Path $RepoRoot "distribution\spikes\tv-models\verify_tv_test_fixture.py"
Write-Host "Verifying fixture..."
& $Python $VerifyPy --mp4 $Mp4 --out-dir $OutDirFull --ffmpeg $Ffmpeg --ffprobe $Ffprobe
$code = $LASTEXITCODE
if ($code -ne 0) {
    Write-Host "FAIL: verifier exit $code"
    exit $code
}
Write-Host "PASS: fixture generated and verified in $OutDirFull"
exit 0
