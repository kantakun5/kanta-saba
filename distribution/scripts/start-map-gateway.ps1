#Requires -Version 5.1
<#
.SYNOPSIS
  B-242e: standalone start / stop / status for FuguMapGateway (fugu-map-gateway).
.DESCRIPTION
  User-scope by default. Production paths are refused unless -AllowProduction is
  given in this invocation. Secret file contents are never printed; only
  exists / too-short / placeholder / pair-match results are reported.
  Ports by slot: slot-1 and prod = 8789/8790, slot-2 = 8889/8890, slot-3 = 8989/8990.
  -PublicPort / -PaperPort override the slot ports when greater than zero.
  -Production passes --production true and fail-closed-checks the three secret
  files plus the map-gateway secret pair before starting. It refuses
  -AllowDevMockAuth. Status exits 0 only when the pid file process is alive
  and /map/health reports ok=true; otherwise it exits 1.
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File distribution\scripts\start-map-gateway.ps1 -Action status -Slot slot-2
  powershell -ExecutionPolicy Bypass -File distribution\scripts\start-map-gateway.ps1 -Action start -Slot slot-2
  powershell -ExecutionPolicy Bypass -File distribution\scripts\start-map-gateway.ps1 -Action stop -Slot slot-2
#>

param(
  [ValidateSet("start", "stop", "status")][string]$Action = "status",
  [string]$Target = "",
  [ValidateSet("auto", "slot-1", "slot-2", "slot-3", "prod")][string]$Slot = "auto",
  [switch]$Production,
  [switch]$AllowDevMockAuth,
  [switch]$AllowProduction,
  [int]$PublicPort = 0,
  [int]$PaperPort = 0
)

$ErrorActionPreference = "Stop"
$script:ExitCode = 0

$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
if (Test-Path -LiteralPath $EnvScript) {
  . $EnvScript
}

# B-221c: managed targets join the .fugu-infra/ exclusion gate. This script
# stays a manual standalone tool: it is never auto-started and never becomes
# a Watchdog target. Production refusal below is unchanged and runs first.
$InfraCommon = Join-Path $PSScriptRoot "lib\infra-common.ps1"
$script:MapGwInfraCommonOk = (Test-Path -LiteralPath $InfraCommon)
if ($script:MapGwInfraCommonOk) {
  . $InfraCommon
}
$script:MapGwOpLock = $null

function ConvertTo-MapGwFullPath([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  if (Get-Command ConvertTo-FuguFullPath -ErrorAction SilentlyContinue) {
    return ConvertTo-FuguFullPath $PathText
  }
  $trimmed = $PathText.Trim()
  if (-not [System.IO.Path]::IsPathRooted($trimmed)) {
    $trimmed = Join-Path (Get-Location).ProviderPath $trimmed
  }
  return [System.IO.Path]::GetFullPath($trimmed)
}

function Test-HasProdCopyMarker([string]$Text) {
  if ([string]::IsNullOrEmpty($Text)) { return $false }
  $needle = [byte[]](0xE3, 0x82, 0xB3, 0xE3, 0x83, 0x94, 0xE3, 0x83, 0xBC)
  $bytes = [System.Text.Encoding]::UTF8.GetBytes($Text)
  if ($bytes.Length -lt $needle.Length) { return $false }
  for ($i = 0; $i -le ($bytes.Length - $needle.Length); $i++) {
    $match = $true
    for ($j = 0; $j -lt $needle.Length; $j++) {
      if ($bytes[$i + $j] -ne $needle[$j]) { $match = $false; break }
    }
    if ($match) { return $true }
  }
  return $false
}

function Test-IsMapGwProductionPath([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return $false }
  if (Get-Command Test-FuguIsProductionPath -ErrorAction SilentlyContinue) {
    if (Test-FuguIsProductionPath $PathText) { return $true }
  }
  $full = ConvertTo-MapGwFullPath $PathText
  foreach ($piece in @($PathText, $full) + @($full -split "[\\/]")) {
    if ([string]::IsNullOrEmpty($piece)) { continue }
    if ($piece.StartsWith("26.2 - ")) { return $true }
    if (Test-HasProdCopyMarker $piece) { return $true }
  }
  return $false
}

function Get-MapGwSlotPorts([string]$SlotName) {
  switch ($SlotName) {
    "slot-2" { return @{ PublicPort = 8889; PaperPort = 8890 } }
    "slot-3" { return @{ PublicPort = 8989; PaperPort = 8990 } }
    default { return @{ PublicPort = 8789; PaperPort = 8790 } }
  }
}

function Resolve-MapGwSlot([string]$SlotParam, [string]$TargetPath) {
  if ($SlotParam -ne "auto") { return $SlotParam }
  $normTarget = (ConvertTo-MapGwFullPath $TargetPath).TrimEnd('\', '/').ToLowerInvariant()
  $slotsRoot = if (-not [string]::IsNullOrWhiteSpace($env:FUGU_VERIFY_SLOTS_ROOT)) {
    $env:FUGU_VERIFY_SLOTS_ROOT.Trim()
  } else {
    Join-Path $env:LOCALAPPDATA "fugu-verify"
  }
  $copyWord = -join @([char]0x30B3, [char]0x30D4, [char]0x30FC)
  $canonical = @{
    "slot-1" = "C:\Users\12100f\Desktop\26.2"
    "slot-2" = (Join-Path $slotsRoot "slot-2")
    "slot-3" = (Join-Path $slotsRoot "slot-3")
    "prod" = (Join-Path ([Environment]::GetFolderPath("Desktop")) ("26.2 - $copyWord"))
  }
  foreach ($slotKey in $canonical.Keys) {
    $slotNorm = (ConvertTo-MapGwFullPath $canonical[$slotKey]).TrimEnd('\', '/').ToLowerInvariant()
    if ($slotNorm -eq $normTarget) { return $slotKey }
  }
  return "custom"
}

function Test-PortListenMapGw([int]$Port) {
  if ($Port -le 0) { return $false }
  $probe = $null
  try {
    $probe = New-Object System.Net.Sockets.TcpListener ([System.Net.IPAddress]::Loopback, $Port)
    $probe.Start()
    return $false
  } catch {
    return $true
  } finally {
    if ($null -ne $probe) {
      try { $probe.Stop() } catch { }
    }
  }
}

function Get-MapGwHealth([int]$Port) {
  try {
    $health = Invoke-RestMethod -Uri ("http://127.0.0.1:" + $Port + "/map/health") -TimeoutSec 2 -ErrorAction Stop
    return $health
  } catch {
    return $null
  }
}

function Get-ProcessCreatedMapGw([int]$ProcessId) {
  $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$ProcessId" -ErrorAction SilentlyContinue
  if (-not $cim -or -not $cim.CreationDate) { return "" }
  return $cim.CreationDate.ToUniversalTime().ToString("o")
}

function Read-MapGwPidFile([string]$PidPath) {
  $result = [pscustomobject]@{ Pid = 0; Created = "" }
  if (-not (Test-Path -LiteralPath $PidPath)) { return $result }
  try {
    $lines = @(Get-Content -LiteralPath $PidPath -ErrorAction Stop)
    if ($lines.Count -ge 1) {
      $pidNum = 0
      if ([int]::TryParse(([string]$lines[0]).Trim(), [ref]$pidNum)) { $result.Pid = $pidNum }
    }
    if ($lines.Count -ge 2) { $result.Created = ([string]$lines[1]).Trim() }
  } catch { }
  return $result
}

function Test-SecretFileStrong([string]$SecretPath, [int]$MinLength, [string]$Label) {
  if (-not (Test-Path -LiteralPath $SecretPath -PathType Leaf)) {
    Write-Host "SECRET $Label missing (fail-closed)"
    return $false
  }
  $bytes = [System.IO.File]::ReadAllBytes($SecretPath)
  $enc = New-Object System.Text.UTF8Encoding $false
  $text = $enc.GetString($bytes)
  if ($text.Length -gt 0 -and $text[0] -eq [char]0xFEFF) { $text = $text.Substring(1) }
  $value = (($text -split "`r`n|`n|`r")[0]).Trim()
  if ($value.Length -lt $MinLength) {
    Write-Host "SECRET $Label too short (fail-closed)"
    return $false
  }
  $lower = $value.ToLowerInvariant()
  foreach ($weak in @("change-me", "changeme", "placeholder", "replaceme", "example", "dummy", "testsecret")) {
    if ($lower.Contains($weak)) {
      Write-Host "SECRET $Label looks like a placeholder (fail-closed)"
      return $false
    }
  }
  $distinct = @($value.ToCharArray() | Select-Object -Unique).Count
  if ($distinct -lt 8) {
    Write-Host "SECRET $Label too weak (fail-closed)"
    return $false
  }
  Write-Host "SECRET $Label present and strong enough (content not shown)"
  return $true
}

function Get-PaperDeploymentId([string]$CfgPath, [string]$Fallback) {
  if (-not (Test-Path -LiteralPath $CfgPath -PathType Leaf)) { return $Fallback }
  try {
    $bytes = [System.IO.File]::ReadAllBytes($CfgPath)
    $enc = New-Object System.Text.UTF8Encoding $false
    $text = $enc.GetString($bytes)
    if ($text.Length -gt 0 -and $text[0] -eq [char]0xFEFF) { $text = $text.Substring(1) }
    $inGateway = $false
    foreach ($line in ($text -split "`r`n|`n|`r")) {
      if ($line -match "^gateway:\s*(#.*)?$") { $inGateway = $true; continue }
      if ($inGateway -and ($line -match "^[^\s#]")) { $inGateway = $false }
      if ($inGateway) {
        $trimmed = $line.Trim()
        if ($trimmed.StartsWith("deployment-id:")) {
          $value = $trimmed.Substring(14).Trim()
          $value = $value.Trim([char]34)
          $value = $value.Trim([char]39)
          $parts = @($value -split "\s+")
          if ($parts.Count -ge 1 -and -not [string]::IsNullOrWhiteSpace([string]$parts[0])) {
            return [string]$parts[0]
          }
        }
      }
    }
  } catch { }
  return $Fallback
}

try {
  $slotsRoot = if (-not [string]::IsNullOrWhiteSpace($env:FUGU_VERIFY_SLOTS_ROOT)) {
    $env:FUGU_VERIFY_SLOTS_ROOT.Trim()
  } else {
    Join-Path $env:LOCALAPPDATA "fugu-verify"
  }
  if ([string]::IsNullOrWhiteSpace($Target)) {
    switch ($Slot) {
      "slot-2" { $Target = Join-Path $slotsRoot "slot-2" }
      "slot-3" { $Target = Join-Path $slotsRoot "slot-3" }
      "prod" {
        $copyWord = -join @([char]0x30B3, [char]0x30D4, [char]0x30FC)
        $Target = Join-Path ([Environment]::GetFolderPath("Desktop")) ("26.2 - $copyWord")
      }
      default {
        # Slot auto/slot-1 without an explicit -Target: the slot-1 default
        # fallback is abolished. Refuse instead of silently targeting slot-1.
        throw "REFUSAL: -Target is required when -Slot is auto/slot-1 (slot-1 fallback removed); specify -Target explicitly or use -Slot slot-2/slot-3/prod"
      }
    }
  }
  $TargetFull = ConvertTo-MapGwFullPath $Target
  $effectiveSlot = Resolve-MapGwSlot $Slot $TargetFull
  $slotPorts = Get-MapGwSlotPorts $effectiveSlot
  $resolvedPublicPort = [int]$slotPorts.PublicPort
  $resolvedPaperPort = [int]$slotPorts.PaperPort
  if ($PublicPort -gt 0) {
    if ($PublicPort -lt 1 -or $PublicPort -gt 65535) { throw "REFUSAL: -PublicPort out of range: $PublicPort" }
    $resolvedPublicPort = $PublicPort
  }
  if ($PaperPort -gt 0) {
    if ($PaperPort -lt 1 -or $PaperPort -gt 65535) { throw "REFUSAL: -PaperPort out of range: $PaperPort" }
    $resolvedPaperPort = $PaperPort
  }
  if ($resolvedPublicPort -eq $resolvedPaperPort) {
    throw "REFUSAL: public and paper ports must differ (both $resolvedPublicPort)"
  }
  $isProductionPath = Test-IsMapGwProductionPath $TargetFull
  if (($isProductionPath -or $effectiveSlot -eq "prod") -and (-not $AllowProduction)) {
    throw "REFUSAL: production target refused without -AllowProduction in this invocation: $TargetFull"
  }

  # B-221c gate participation for managed targets (verify slots, synthetic
  # isolated targets, or any target that already carries .fugu-infra/).
  # Mutations (start/stop) take op.lock; status only checks the gate state.
  $infraDirForGate = Join-Path $TargetFull ".fugu-infra"
  $gateManaged = $false
  if ($script:MapGwInfraCommonOk) {
    $mapIdentity = Resolve-FuguTargetIdentity -Target $TargetFull
    $gateManaged = (@("VERIFY_SLOT_2", "VERIFY_SLOT_3", "SYNTHETIC_ISOLATED") -contains [string]$mapIdentity.targetClass) -or (Test-Path -LiteralPath $infraDirForGate -PathType Container)
  } elseif (Test-Path -LiteralPath $infraDirForGate -PathType Container) {
    throw "REFUSAL: infra-common.ps1 not found; .fugu-infra gate unavailable for managed target: $TargetFull"
  }
  if ($gateManaged) {
    Assert-FuguMaintenanceFlagAbsent -Target $TargetFull
    $maintState = Get-FuguMaintenanceLockState -Target $TargetFull
    if ($maintState.corrupt) { throw "REFUSAL: maintenance lock is corrupt" }
    if ($maintState.exists -and ([string]$maintState.state -ne "CLEAR")) { throw "REFUSAL: maintenance lock is not CLEAR (state=$($maintState.state))" }
    if ($Action -ne "status") {
      $script:MapGwOpLock = Enter-FuguOpLock -Target $TargetFull -RunId (New-FuguRunId -Prefix ("mapgw-" + $Action))
    }
  }

  $mapGwDir = Join-Path $TargetFull "map-gateway"
  $jarPath = Join-Path $mapGwDir "FuguMapGateway.jar"
  $pidPath = Join-Path $mapGwDir "fugu-map-gateway.pid"
  $propsPath = Join-Path $mapGwDir "map-gateway.properties"
  $paperSecretPath = Join-Path $TargetFull "plugins\FuguMap\map-gateway.secret"
  $gwSecretPath = Join-Path $mapGwDir "map-gateway.secret"
  $discordSecretPath = Join-Path $mapGwDir "discord-oauth.secret"
  $cookieSecretPath = Join-Path $mapGwDir "cookie-signing.secret"
  $outLog = Join-Path $mapGwDir "fugu-map-gateway.out.log"
  $errLog = Join-Path $mapGwDir "fugu-map-gateway.err.log"

  Write-Host "MAPGW action=$Action slot=$effectiveSlot target=$TargetFull public=127.0.0.1:$resolvedPublicPort paper=127.0.0.1:$resolvedPaperPort production=$($Production.IsPresent)"

  if ($Action -eq "status") {
    $pidInfo = Read-MapGwPidFile $pidPath
    $pidAlive = $false
    $pidMatches = $false
    if ($pidInfo.Pid -gt 0) {
      $proc = Get-Process -Id $pidInfo.Pid -ErrorAction SilentlyContinue
      if ($proc) {
        $pidAlive = $true
        $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$($pidInfo.Pid)" -ErrorAction SilentlyContinue
        $cmd = ""
        if ($cim) { $cmd = [string]$cim.CommandLine }
        $pidMatches = ($cmd -match "FuguMapGateway\.jar")
      }
    }
    $health = Get-MapGwHealth $resolvedPublicPort
    $healthOk = ($null -ne $health -and $health.ok -eq $true)
    $paperOk = ($null -ne $health -and $health.paperConnected -eq $true)
    Write-Host "MAPGW pidFilePid=$($pidInfo.Pid) alive=$pidAlive jarMatch=$pidMatches healthOk=$healthOk paperConnected=$paperOk"
    if ($pidAlive -and $pidMatches -and $healthOk) {
      $script:ExitCode = 0
    } else {
      Write-Host "MAPGW not running or not healthy (see pid file $pidPath and logs $outLog / $errLog)"
      $script:ExitCode = 1
    }
  } elseif ($Action -eq "stop") {
    $pidInfo = Read-MapGwPidFile $pidPath
    if ($pidInfo.Pid -le 0) {
      Write-Host "MAPGW not running (no pid file): $pidPath"
      $script:ExitCode = 0
    } else {
      $proc = Get-Process -Id $pidInfo.Pid -ErrorAction SilentlyContinue
      if (-not $proc) {
        Write-Host "MAPGW pid $($pidInfo.Pid) is not alive; removing stale pid file"
        Remove-Item -LiteralPath $pidPath -Force -ErrorAction SilentlyContinue
        $script:ExitCode = 0
      } else {
        try { $proc.Refresh() } catch { }
        if ($proc.HasExited) {
          Remove-Item -LiteralPath $pidPath -Force -ErrorAction SilentlyContinue
          Write-Host "MAPGW pid $($pidInfo.Pid) already exited; removed stale pid file"
          $script:ExitCode = 0
        } else {
          $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$($pidInfo.Pid)" -ErrorAction SilentlyContinue
          $cmd = ""
          if ($cim) { $cmd = [string]$cim.CommandLine }
          if ($cmd -notmatch "FuguMapGateway\.jar") {
            throw "REFUSAL: pid $($pidInfo.Pid) command line does not match FuguMapGateway.jar; not stopping it"
          }
          if ((-not $AllowProduction) -and ((Test-HasProdCopyMarker $cmd) -or ($cmd -match "26\.2 - "))) {
            throw "REFUSAL: pid $($pidInfo.Pid) looks like production; not stopping it (pass -AllowProduction only for an intentional production stop)"
          }
          if ($pidInfo.Created -and $cim -and $cim.CreationDate) {
            $created = $cim.CreationDate.ToUniversalTime().ToString("o")
            if ($created -ne $pidInfo.Created) {
              throw "REFUSAL: pid $($pidInfo.Pid) creation time does not match pid file; not stopping it"
            }
          }
          Write-Host "MAPGW stopping pid=$($pidInfo.Pid)"
          try { Stop-Process -Id $pidInfo.Pid -ErrorAction Stop } catch { }
          try { $proc.WaitForExit(15000) | Out-Null } catch { }
          try { $proc.Refresh() } catch { }
          if (-not $proc.HasExited) {
            try { Stop-Process -Id $pidInfo.Pid -Force -ErrorAction Stop } catch { }
            try { $proc.WaitForExit(15000) | Out-Null } catch { }
          }
          Remove-Item -LiteralPath $pidPath -Force -ErrorAction SilentlyContinue
          Write-Host "MAPGW stopped pid=$($pidInfo.Pid)"
          $script:ExitCode = 0
        }
      }
    }
  } else {
    if ($Production.IsPresent -and $AllowDevMockAuth.IsPresent) {
      throw "REFUSAL: -Production with -AllowDevMockAuth is fail-closed refused"
    }
    if (-not (Test-Path -LiteralPath $jarPath -PathType Leaf)) {
      throw "FuguMapGateway.jar not found: $jarPath (stage it with stage-prod-26.2.ps1 -StageNext)"
    }
    $existingPid = Read-MapGwPidFile $pidPath
    if ($existingPid.Pid -gt 0) {
      $existingProc = Get-Process -Id $existingPid.Pid -ErrorAction SilentlyContinue
      if ($existingProc) {
        try { $existingProc.Refresh() } catch { }
        if (-not $existingProc.HasExited) {
          throw "REFUSAL: FuguMapGateway already running pid=$($existingPid.Pid) (pid file $pidPath); stop it first"
        }
      }
    }
    if (Test-PortListenMapGw $resolvedPublicPort) {
      throw "REFUSAL: public port $resolvedPublicPort is already listening; refusing to start a second gateway"
    }
    if (-not (Test-PortListenMapGw $resolvedPaperPort)) {
      Write-Host "WARN: paper internal port $resolvedPaperPort is not listening yet (Paper InternalGatewayServer may not be started; the gateway connects as a client and will retry)"
    }

    $gwSecretExists = Test-Path -LiteralPath $gwSecretPath -PathType Leaf
    $paperSecretExists = Test-Path -LiteralPath $paperSecretPath -PathType Leaf
    if ($gwSecretExists -and $paperSecretExists) {
      $gwHash = (Get-FileHash -LiteralPath $gwSecretPath -Algorithm SHA256).Hash
      $paperHash = (Get-FileHash -LiteralPath $paperSecretPath -Algorithm SHA256).Hash
      if ($gwHash -ne $paperHash) {
        throw "REFUSAL: map-gateway secret pair mismatch (map-gateway/map-gateway.secret vs plugins/FuguMap/map-gateway.secret differ); align both files without echoing either value"
      }
      Write-Host "SECRET pair map-gateway.secret matches on both sides (hashes not shown)"
    }

    if ($Production.IsPresent) {
      if (-not $gwSecretExists) {
        throw "REFUSAL: production requires map-gateway/map-gateway.secret (missing)"
      }
      if (-not $paperSecretExists) {
        throw "REFUSAL: production requires plugins/FuguMap/map-gateway.secret (missing; secret pair incomplete)"
      }
      if (-not (Test-SecretFileStrong $gwSecretPath 16 "map-gateway.secret")) {
        throw "REFUSAL: production secret check failed for map-gateway.secret"
      }
      if (-not (Test-SecretFileStrong $discordSecretPath 16 "discord-oauth.secret")) {
        throw "REFUSAL: production secret check failed for discord-oauth.secret"
      }
      if (-not (Test-SecretFileStrong $cookieSecretPath 32 "cookie-signing.secret")) {
        throw "REFUSAL: production secret check failed for cookie-signing.secret"
      }
      if (-not (Test-Path -LiteralPath $propsPath -PathType Leaf)) {
        Write-Host "WARN: map-gateway.properties is missing; production also needs a non-blank discordClientId (gateway will fail closed if it is blank)"
      }
    } else {
      if ($gwSecretExists -and (-not $paperSecretExists)) {
        Write-Host "WARN: secret pair incomplete (only map-gateway/map-gateway.secret exists); Paper plugins/FuguMap/map-gateway.secret is missing"
      }
      if ($paperSecretExists -and (-not $gwSecretExists)) {
        Write-Host "WARN: secret pair incomplete (only plugins/FuguMap/map-gateway.secret exists); map-gateway/map-gateway.secret is missing"
      }
      if ((-not $gwSecretExists) -and (-not $paperSecretExists)) {
        Write-Host "WARN: no map-gateway secret file found on either side; dev gateway may create its own internal secret under the data dir"
      }
    }

    $javaHome = ""
    if (Get-Command Get-FuguJavaHome -ErrorAction SilentlyContinue) {
      try { $javaHome = Get-FuguJavaHome } catch { $javaHome = "" }
    }
    if ([string]::IsNullOrWhiteSpace($javaHome)) {
      $javaHome = $env:JAVA_HOME
    }
    if ([string]::IsNullOrWhiteSpace($javaHome)) {
      $javaHome = "C:\fugu-work\tools\jdk-25"
    }
    $javaExe = Join-Path $javaHome "bin\java.exe"
    if (-not (Test-Path -LiteralPath $javaExe -PathType Leaf)) {
      throw "java.exe not found: $javaExe"
    }

    New-Item -ItemType Directory -Force -Path $mapGwDir | Out-Null
    $deploymentIdFallback = if ($Production.IsPresent) { "prod" } else { "dev" }
    $deploymentId = Get-PaperDeploymentId (Join-Path $TargetFull "plugins\FuguMap\config.yml") $deploymentIdFallback
    $publicOrigin = if ($Production.IsPresent) { "https://knt5.com" } else { "http://127.0.0.1:$resolvedPublicPort" }
    $productionArg = if ($Production.IsPresent) { "true" } else { "false" }
    $devMockArg = if ($AllowDevMockAuth.IsPresent) { "true" } else { "false" }
    $devMockToken = ""
    if ($AllowDevMockAuth.IsPresent) {
      if (-not [string]::IsNullOrWhiteSpace($env:FUGU_MAP_DEV_MOCK_TOKEN)) {
        $devMockToken = $env:FUGU_MAP_DEV_MOCK_TOKEN.Trim()
        Write-Host "MAPGW dev mock token taken from FUGU_MAP_DEV_MOCK_TOKEN env (not shown)"
      } else {
        $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
        try {
          $tokenBytes = New-Object byte[] 32
          $rng.GetBytes($tokenBytes)
        } finally {
          $rng.Dispose()
        }
        $devMockToken = -join ($tokenBytes | ForEach-Object { $_.ToString("x2") })
        Write-Host "WARN: dev mock token generated ephemerally for this process only and is NOT displayed; set FUGU_MAP_DEV_MOCK_TOKEN before start to use dev-login from another process"
      }
    }

    $argLine = "-jar `"$jarPath`""
    if (Test-Path -LiteralPath $propsPath -PathType Leaf) {
      $argLine += " --config `"$propsPath`""
    }
    $argLine += " --public-host 127.0.0.1 --public-port $resolvedPublicPort --paper-host 127.0.0.1 --paper-port $resolvedPaperPort --public-origin $publicOrigin --deployment-id $deploymentId --production $productionArg --allow-dev-mock-auth $devMockArg"
    $gatewaySecretArg = ""
    if ($gwSecretExists) { $gatewaySecretArg = $gwSecretPath }
    elseif ($paperSecretExists) { $gatewaySecretArg = $paperSecretPath }
    if (-not [string]::IsNullOrWhiteSpace($gatewaySecretArg)) {
      $argLine += " --map-gateway-secret-file `"$gatewaySecretArg`""
    }
    if (Test-Path -LiteralPath $discordSecretPath -PathType Leaf) {
      $argLine += " --discord-oauth-secret-file `"$discordSecretPath`""
    }
    if (Test-Path -LiteralPath $cookieSecretPath -PathType Leaf) {
      $argLine += " --cookie-signing-secret-file `"$cookieSecretPath`""
    }
    $argLine += " --data-dir `"$mapGwDir`""

    Write-Host "MAPGW starting deploymentId=$deploymentId publicOrigin=$publicOrigin production=$productionArg allowDevMockAuth=$devMockArg stdout=$outLog stderr=$errLog"
    $prevDevMockTokenEnv = $env:FUGU_MAP_DEV_MOCK_TOKEN
    try {
      if (-not [string]::IsNullOrWhiteSpace($devMockToken)) {
        $env:FUGU_MAP_DEV_MOCK_TOKEN = $devMockToken
      }
      $proc = Start-Process -FilePath $javaExe -ArgumentList $argLine -WorkingDirectory $TargetFull -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru -WindowStyle Hidden
    } finally {
      if ($null -eq $prevDevMockTokenEnv) {
        Remove-Item Env:\FUGU_MAP_DEV_MOCK_TOKEN -ErrorAction SilentlyContinue
      } else {
        $env:FUGU_MAP_DEV_MOCK_TOKEN = $prevDevMockTokenEnv
      }
    }
    $created = Get-ProcessCreatedMapGw $proc.Id
    $utf8NoBom = New-Object System.Text.UTF8Encoding $false
    [System.IO.File]::WriteAllText($pidPath, ("$($proc.Id)`n$created`n$resolvedPublicPort`n$resolvedPaperPort`n"), $utf8NoBom)
    Write-Host "MAPGW started pid=$($proc.Id)"

    $deadline = (Get-Date).AddSeconds(30)
    $healthy = $false
    $lastHealth = $null
    while ((Get-Date) -lt $deadline) {
      try { $proc.Refresh() } catch { }
      if ($proc.HasExited) {
        throw "FuguMapGateway exited during startup code=$($proc.ExitCode); see $errLog"
      }
      $lastHealth = Get-MapGwHealth $resolvedPublicPort
      if ($null -ne $lastHealth -and $lastHealth.ok -eq $true) {
        $healthy = $true
        break
      }
      Start-Sleep -Milliseconds 500
    }
    if (-not $healthy) {
      throw "FuguMapGateway /map/health did not report ok=true within 30s; see $outLog and $errLog"
    }
    $paperNow = ($null -ne $lastHealth -and $lastHealth.paperConnected -eq $true)
    if (-not $paperNow) {
      Write-Host "WARN: gateway healthy but paperConnected=false (Paper is not connected yet; start Paper on internal port $resolvedPaperPort)"
    }
    Write-Host "MAPGW ready pid=$($proc.Id) public=127.0.0.1:$resolvedPublicPort paperConnected=$paperNow"
    $script:ExitCode = 0
  }
} catch {
  $msg = $_.Exception.Message
  if (-not $msg) { $msg = "$_" }
  Write-Host "ERROR: $msg"
  if ($msg -like "REFUSAL:*") {
    $script:ExitCode = 2
  } else {
    $script:ExitCode = 1
  }
}

if ($null -ne $script:MapGwOpLock) {
  try { Release-FuguOpLock -Lock $script:MapGwOpLock } catch { }
  $script:MapGwOpLock = $null
}
Write-Host "EXIT $script:ExitCode"
exit $script:ExitCode
