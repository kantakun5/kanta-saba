# Self-test for apply-axminions-minion-config.ps1 (B-302).
# Builds a synthetic server tree under %TEMP%, runs apply twice (idempotency),
# an unexpected-value abort, a refused restore, a generation restore, and the
# messages-absent seed path. ASCII-only on purpose (PowerShell 5.1 ANSI reads).
$ErrorActionPreference = "Continue"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$Apply = Join-Path $PSScriptRoot "apply-axminions-minion-config.ps1"
$SeedDir = Join-Path $Root "distribution\configs\axminions"
$failures = New-Object 'System.Collections.Generic.List[string]'
function Fail([string]$M) { $script:failures.Add($M) | Out-Null; Write-Host "FAIL $M" }
function Pass([string]$M) { Write-Host "PASS $M" }
function Check([bool]$Ok, [string]$M) { if ($Ok) { Pass $M } else { Fail $M } }
function Get-Sha([string]$Path) {
  return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}
function Get-Snapshot([string]$PluginDir) {
  $snap = @{}
  foreach ($f in @(Get-ChildItem -LiteralPath $PluginDir -Recurse -File)) {
    $rel = $f.FullName.Substring($PluginDir.Length).TrimStart('\')
    $snap[$rel] = Get-Sha $f.FullName
  }
  return $snap
}
function Snapshot-Equal($A, $B) {
  if ($A.Count -ne $B.Count) { return $false }
  foreach ($k in @($A.Keys)) {
    if (-not $B.ContainsKey($k) -or ([string]$A[$k] -cne [string]$B[$k])) { return $false }
  }
  return $true
}
function Invoke-Apply([string]$TargetPath, [string[]]$Extra) {
  $argsList = @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $Apply, "-Target", $TargetPath) + $Extra
  $out = & powershell.exe @argsList 2>&1
  return @{ ExitCode = $LASTEXITCODE; Output = ($out -join "`n") }
}

# Pinned AxMinions 1.0.20 jar messages.yml original (Base64 of the jar entry bytes).
$OriginalMessagesB64 = @'
cHJlZml4OiAiPGdyYWRpZW50OiMwMGFhZmY6IzAwY2NmZj5BeE1pbmlvbnM8L2dyYWRpZW50PiA8Z3JheT7CuzwvZ3JheT4gIgoK
cmVsb2FkOiAiPGdyZWVuPlBsdWdpbiBzdWNjZXNzZnVsbHkgcmVsb2FkZWQgaW4gPHdoaXRlPjx0aW1lPjwvd2hpdGU+bXMhIgoK
cGxhY2U6CiAgc3VjY2VzczogIjxncmVlbj5TdWNjZXNzZnVsbHkgcGxhY2VkIGEgbmV3IDx0eXBlPiBtaW5pb24hIDxncmF5Pig8
cGxhY2VkPi88bWF4PikiICMgVGhlcmUgYWxzbyBpcyBpc2xhbmQtcGxhY2VkIGFuZCBpc2xhbmQtbWF4IGZvciBpc2xhbmQgbGlt
aXRzCiAgbGltaXQtcmVhY2hlZDogIjxyZWQ+Q291bGQgbm90IHBsYWNlIG1pbmlvbiEgWW91IGhhdmUgcmVhY2hlZCB0aGUgbGlt
aXQhIDxncmF5Pig8cGxhY2VkPi88bWF4PikiCiAgbWluaW9uLWF0LWxvY2F0aW9uOiAiPHJlZD5Db3VsZCBub3QgcGxhY2UgbWlu
aW9uISBUaGVyZSBhbHJlYWR5IGlzIGEgbWluaW9uIGF0IHRoYXQgbG9jYXRpb24hIgogIG1pc3NpbmctcGVybWlzc2lvbjogIjxy
ZWQ+WW91IGRvIG5vdCBoYXZlIHRoZSByZXF1aXJlZCBwZXJtaXNzaW9ucyB0byBwbGFjZSB0aGlzIG1pbmlvbiEiCiAgaXNsYW5k
LWxpbWl0LXJlYWNoZWQ6ICI8cmVkPllvdSBoYXZlIHJlYWNoZWQgdGhlIGlzbGFuZCBsaW1pdCBmb3IgbWluaW9ucyEgPGdyYXk+
KDxwbGFjZWQ+LzxtYXg+KSIKCnBpY2t1cDoKICBzdWNjZXNzOiAiPGdyZWVuPlN1Y2Nlc3NmdWxseSBwaWNrZWQgdXAgYSBtaW5p
b24hIDxncmF5Pig8cGxhY2VkPi88bWF4PikiCgplcnJvcnM6CiAgaW52ZW50b3J5LWZ1bGw6ICI8cmVkPllvdSBkb24ndCBoYXZl
IGVub3VnaCBzcGFjZSBpbiB5b3VyIGludmVudG9yeSB0byBkbyB0aGlzISBHbywgYW5kIG1ha2Ugc29tZSBzcGFjZSEiCgpjb252
ZXJ0OgogIHN0YXJ0OiAiPGdyZWVuPlN0YXJ0aW5nIGRhdGEgY29udmVyc2lvbi4uLiAiCiAgZmluaXNoOiAiPGdyZWVuPlN1Y2Nl
c3NmdWxseSBmaW5pc2hlZCBkYXRhIGNvbnZlcnNpb24hIgoKd2FybmluZ3M6CiAgbm8tY29udGFpbmVyOiAiPCNGRjMzMzM+4pqg
IDwjRkZBQUFBPllvdSBtdXN0IGxpbmsgdGhlIG1pbmlvbiB0byBhIGNvbnRhaW5lciA8LyNGRkFBQUE+4pqgIgogIG5vLXRvb2w6
ICI8I0ZGMzMzMz7imqAgPCNGRkFBQUE+VGhlIG1pbmlvbiBuZWVkcyBhIHRvb2wgPC8jRkZBQUFBPuKaoCIKICBuby13YXRlci1u
ZWFyYnk6ICI8I0ZGMzMzMz7imqAgPCNGRkFBQUE+VGhlIG1pbmlvbiBuZWVkcyB3YXRlciBuZWFyYnkgPC8jRkZBQUFBPuKaoCIK
ICBjb250YWluZXItZnVsbDogIjwjRkYzMzMzPuKaoCA8I0ZGQUFBQT5UaGUgY29udGFpbmVyIG9mIHRoaXMgbWluaW9uIGlzIGZ1
bGwgPC8jRkZBQUFBPuKaoCIKICBuby1jaGFyZ2U6ICI8I0ZGMzMzMz7imqAgPCNGRkFBQUE+VGhlIG1pbmlvbiByYW4gb3V0IG9m
IGNoYXJnZSEgUmVmdWVsIGl0ITwvI0ZGQUFBQT7imqAiCgp0aW1lOgogIGRheTogImQiCiAgaG91cjogImgiCiAgbWludXRlOiAi
bSIKICBzZWNvbmQ6ICJzIgoKc3RhdGlzdGljczogfAogIDx3aGl0ZT5UaWNraW5nIG1pbmlvbnM6IDxncmFkaWVudDojMDBhYWZm
OiMwMGNjZmY+PHRpY2tpbmc+PC9ncmFkaWVudD4KICA8d2hpdGU+Tm90IHRpY2tpbmcgbWluaW9uczogPGdyYWRpZW50OiMwMGFh
ZmY6IzAwY2NmZj48bm90LXRpY2tpbmc+PC9ncmFkaWVudD4KICA8d2hpdGU+VG90YWw6IDxncmFkaWVudDojMDBhYWZmOiMwMGNj
ZmY+PHRvdGFsPjwvZ3JhZGllbnQ+Cgp1cGdyYWRlczoKICB1cGdyYWRlZDogIjxncmVlbj5TdWNjZXNzZnVsbHkgdXBncmFkZWQg
dGhlIG1pbmlvbiB0byBsZXZlbDogPHdoaXRlPjxsZXZlbD48L3doaXRlPiEiCiAgbGltaXQtcmVhY2hlZDogIjxyZWQ+WW91IGhh
dmUgbWF4ZWQgdGhpcyBtaW5pb24hIgogIGZhaWw6ICI8cmVkPllvdXIgbWluaW9uIGVpdGhlciBkb2Vzbid0IGhhdmUgZW5vdWdo
IGFjdGlvbnMsIG9yIHlvdSBkb24ndCBoYXZlIGVub3VnaCBtb25leSB0byBidXkgdGhpcyB1cGdyYWRlISIKCmxpbms6CiAgc3Vj
Y2VzczogIjxncmVlbj5TdWNjZXNzZnVsbHkgbGlua2VkIHRoZSBtaW5pb24gdG8gYSBjb250YWluZXIhIgogIHVubGluazogIjxn
cmVlbj5Zb3UgaGF2ZSB1bmxpa2VkIHRoZSBtaW5pb24uIgogIGZhaWw6ICI8cmVkPllvdSBjYW4ndCBsaW5rIHRvIHRoYXQgYmxv
Y2shIEl0J3MgZWl0aGVyIHRvbyBmYXIgYXdheSwgb3Igbm90IGEgY29udGFpbmVyISIKICBzdGFydDogIjxncmVlbj5TdGFydGVk
IGxpbmtpbmchIENsaWNrIG9uIGEgY29udGFpbmVyISIKCmxldmVsczoKICAxOiAiPCMzM0ZGMzM+IgogIDI6ICI8IzY2RkYwMD4i
CiAgMzogIjwjQUFGRjAwPiIKICA0OiAiPCNGRkZGMDA+IgogIDU6ICI8I0ZGQ0MwMD4iCiAgNjogIjwjRkZBQTAwPiIKICA3OiAi
PCNGRjg4MDA+IgogIDg6ICI8I0ZGNTUwMD4iCiAgOTogIjwjRkYzMzMzPiIKICAxMDogIjwjRkYwMDAwPiIKCmRpcmVjdGlvbnM6
CiAgbm9ydGg6ICJOb3J0aCIKICBlYXN0OiAiRWFzdCIKICBzb3V0aDogIlNvdXRoIgogIHdlc3Q6ICJXZXN0IgoKY2hhcmdlOgog
IGNoYXJnZTogIjxncmVlbj5Zb3UgaGF2ZSBhZGRlZCA8d2hpdGU+MzAgbWludXRlczwvd2hpdGU+IG9mIGNoYXJnZSB0byB5b3Vy
IG1pbmlvbiEiCiAgbm90LWVub3VnaC1tb25leTogIjxyZWQ+WW91IGRvbid0IGhhdmUgZW5vdWdoIG1vbmV5IHRvIGNoYXJnZSB0
aGlzIG1pbmlvbiEiCiAgbm90LWVub3VnaC10aW1lLXBhc3NlZDogIjxyZWQ+WW91ciBtaW5pb24gaXMgbmVhcmx5IGZ1bGx5IGNo
YXJnZWQhIFdhaXQgYSBiaXQgYmVmb3JlIGNoYXJnaW5nIGl0IGFnYWluISIKCnRvb2xzOgogIHdyb25nLXRvb2w6ICI8cmVkPllv
dSBjYW4ndCBwbGFjZSB0aGlzIGl0ZW0gYXMgdGhlIHRvb2wgaWYgdGhpcyBtaW5pb24hIgoKcmVzZXQ6ICI8Z3JlZW4+WW91IGhh
dmUgcmVzZXQgPHBsYXllcj4ncyBtaW5pb24gY291bnQhIgpub3Qtb24taXNsYW5kOiAiPCNGRjAwMDA+WW91IGFyZSBjdXJyZW50
bHkgbm90IG9uIGFuIGlzbGFuZCEiCnNsb3QtZ2l2ZTogIjxncmVlbj5Zb3UgaGF2ZSBnaXZlbiA8cGxheWVyPiA8YW1vdW50PiBp
c2xhbmQgbWluaW9uIHNsb3RzISIKc2xvdC1yZWNlaXZlOiAiPGdyZWVuPllvdSB3ZXJlIGdpdmVuIDxhbW91bnQ+IG5ldyBpc2xh
bmQgbWluaW9uIHNsb3RzISAoPGZyb20+IC0+IDx0bz4pIgoKbG9jYXRpb24tZm9ybWF0OiAiPHdvcmxkPjs8eD47PHk+Ozx6PiIK
CiMgRG8gbm90IGNoYW5nZSEKY29uZmlnLXZlcnNpb246IDk=
'@

$TestRoot = Join-Path $env:TEMP ("fugu-ax302-test-" + [guid]::NewGuid().ToString("N"))
$ServerRoot = Join-Path $TestRoot "server"
$PluginDir = Join-Path $ServerRoot "plugins\AxMinions"
$MinionDir = Join-Path $PluginDir "minions"
New-Item -ItemType Directory -Force -Path $MinionDir | Out-Null
Copy-Item (Join-Path $SeedDir "config.yml") (Join-Path $PluginDir "config.yml") -Force
foreach ($f in @(Get-ChildItem -LiteralPath (Join-Path $SeedDir "minions") -File)) {
  Copy-Item $f.FullName (Join-Path $MinionDir $f.Name) -Force
}
$origMessagesBytes = [System.Convert]::FromBase64String(($OriginalMessagesB64 -replace "\s", ""))
[System.IO.File]::WriteAllBytes((Join-Path $PluginDir "messages.yml"), $origMessagesBytes)
$origShaExpected = "e5fd92ed002e6d5fe6c6941748b801d983830d959857b693d93c9b1f11dd0782"
Check ((Get-Sha (Join-Path $PluginDir "messages.yml")) -eq $origShaExpected) "embedded original messages.yml sha matches pinned jar entry"

$beforeFirst = Get-Snapshot $PluginDir
$r1 = Invoke-Apply $PluginDir @()
Check ($r1.ExitCode -eq 0) "first apply succeeds (exit $($r1.ExitCode))"
if ($r1.ExitCode -ne 0) { Write-Host $r1.Output }

$gen1 = Join-Path $ServerRoot "fugu-backups\axminions-migration\generation-1"
Check (Test-Path -LiteralPath (Join-Path $gen1 "manifest.json") -PathType Leaf) "generation-1 manifest exists"
Check (Test-Path -LiteralPath (Join-Path $gen1 "files\config.yml") -PathType Leaf) "generation-1 config backup exists"
Check (Test-Path -LiteralPath (Join-Path $gen1 "files\messages.yml") -PathType Leaf) "generation-1 messages backup exists"

$cfgText = [System.IO.File]::ReadAllText((Join-Path $PluginDir "config.yml"), [System.Text.Encoding]::UTF8)
Check ($cfgText -match "(?m)^place-permissions:\s*false\s*$") "place-permissions false after apply"
Check ($cfgText -match "(?m)^\s+economy:\s*custom\s*$") "hooks.economy custom after apply"
Check (-not [regex]::IsMatch($cfgText, "(?m)^\s{4}upgrade:\s*$")) "gui.items.upgrade removed after apply"
Check ($cfgText -match "(?m)^\s{4}statistics:\s*$") "gui.items.statistics kept after apply"

$staircase = @("1000", "3000", "10000", "20000", "50000", "150000", "500000", "1000000", "5000000")
$minions = @("miner", "lumber", "farmer", "fisher", "crafter", "collector", "slayer")
foreach ($m in $minions) {
  $text = [System.IO.File]::ReadAllText((Join-Path $MinionDir "$m.yml"), [System.Text.Encoding]::UTF8)
  $moneyVals = @([regex]::Matches($text, "(?m)^\s+money:\s*(\d+)\s*$") | ForEach-Object { $_.Groups[1].Value })
  Check (($moneyVals -join ",") -eq ($staircase -join ",")) "money staircase for $m (got $($moneyVals -join ','))"
}

$seedSha = Get-Sha (Join-Path $SeedDir "messages.yml")
Check ((Get-Sha (Join-Path $PluginDir "messages.yml")) -eq $seedSha) "messages.yml replaced by Japanese seed"

$afterFirst = Get-Snapshot $PluginDir
$r2 = Invoke-Apply $PluginDir @()
Check ($r2.ExitCode -eq 0) "second apply succeeds as no-op"
Check (-not (Test-Path -LiteralPath (Join-Path $ServerRoot "fugu-backups\axminions-migration\generation-2"))) "second apply creates no generation-2"
Check (Snapshot-Equal $afterFirst (Get-Snapshot $PluginDir)) "second apply changes nothing"

# Unexpected value: first money of miner.yml -> 999; apply must abort without writes.
$minerPath = Join-Path $MinionDir "miner.yml"
$minerText = [System.IO.File]::ReadAllText($minerPath, (New-Object System.Text.UTF8Encoding($false)))
$mutated = [regex]::Replace($minerText, "(?m)^(\s+money:\s*)1000(\s*)$", '${1}999${2}', 1)
[System.IO.File]::WriteAllText($minerPath, $mutated, (New-Object System.Text.UTF8Encoding($false)))
$preUnexpected = Get-Snapshot $PluginDir
$r3 = Invoke-Apply $PluginDir @()
Check ($r3.ExitCode -ne 0) "unexpected money value aborts apply"
Check (Snapshot-Equal $preUnexpected (Get-Snapshot $PluginDir)) "unexpected-value abort writes nothing"
Check (-not (Test-Path -LiteralPath (Join-Path $ServerRoot "fugu-backups\axminions-migration\generation-2"))) "unexpected-value abort creates no generation"

# Restore while a file differs from the applied candidate must be refused.
$r4 = Invoke-Apply $PluginDir @("-Restore", "-Generation", "1")
Check ($r4.ExitCode -ne 0) "restore refused while current sha differs from applied candidate"
Check (([System.IO.File]::ReadAllText($minerPath, [System.Text.Encoding]::UTF8)) -match "money:\s*999") "refused restore keeps later change"

# Roll the mutation back to the exact candidate bytes, then restore must succeed.
$minerText2 = [System.IO.File]::ReadAllText($minerPath, (New-Object System.Text.UTF8Encoding($false)))
$backToCandidate = [regex]::Replace($minerText2, "(?m)^(\s+money:\s*)999(\s*)$", '${1}1000${2}', 1)
[System.IO.File]::WriteAllText($minerPath, $backToCandidate, (New-Object System.Text.UTF8Encoding($false)))
Check (Snapshot-Equal $afterFirst (Get-Snapshot $PluginDir)) "mutation rollback returns to exact candidate snapshot"
$r5 = Invoke-Apply $PluginDir @("-Restore", "-Generation", "1")
Check ($r5.ExitCode -eq 0) "generation-1 restore succeeds at candidate shas"
if ($r5.ExitCode -ne 0) { Write-Host $r5.Output }
Check (Snapshot-Equal $beforeFirst (Get-Snapshot $PluginDir)) "restore reproduces pre-apply originals exactly"

# Messages-absent path: apply seeds Japanese messages.yml from nothing.
Remove-Item -LiteralPath (Join-Path $PluginDir "messages.yml") -Force
$r6 = Invoke-Apply $PluginDir @()
Check ($r6.ExitCode -eq 0) "apply with absent messages.yml succeeds"
Check ((Get-Sha (Join-Path $PluginDir "messages.yml")) -eq $seedSha) "absent messages.yml gets Japanese seed"

if ($failures.Count -gt 0) {
  Write-Host "RESULT FAIL ($($failures.Count)) test root kept: $TestRoot"
  exit 1
}
Remove-Item -LiteralPath $TestRoot -Recurse -Force
Write-Host "RESULT PASS"
exit 0
