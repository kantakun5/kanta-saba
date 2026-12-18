#Requires -Version 5.1
<#
.SYNOPSIS
  ネットワーク安定性計測 (ICMP soak) ツール。管理者不要・読み取り専用。
.DESCRIPTION
  指定時間、複数ターゲットへ ICMP を定期送信し、遅延・ジッタ・ロスを
  時系列 (samples.csv) と集計 (summary.json / report.md) で保存する。
  Paper / playit ログの警告件数は任意で集計でき、生ログ行は保存しない。
  DNS 解決は開始時に 1 回だけ行い、未解決ターゲットは記録して継続する。
.EXAMPLE
  powershell -File network-soak.ps1 -Label baseline -DurationSeconds 60
.EXAMPLE
  powershell -File network-soak.ps1 -SelfTest
#>

param(
  [int]$DurationSeconds = 60,
  [int]$IntervalSeconds = 1,
  [string[]]$Targets,
  [string]$Label = "",
  [string]$OutputDirectory = "",
  [string]$PaperLogPath = "",
  [string]$PlayitLogPath = "",
  [int]$PingTimeoutMs = 1000,
  [switch]$SelfTest
)

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch {}

$script:Warnings = New-Object System.Collections.ArrayList

function Add-Warning([string]$Message) {
  if ($null -eq $script:Warnings) {
    $script:Warnings = New-Object System.Collections.ArrayList
  }
  [void]$script:Warnings.Add($Message)
}

function Format-JstIso([DateTimeOffset]$UtcDt) {
  $jst = $UtcDt.ToOffset([TimeSpan]::FromHours(9))
  return $jst.ToString("yyyy-MM-ddTHH:mm:ss.fffzzz", [System.Globalization.CultureInfo]::InvariantCulture)
}

function Round3($Value) {
  if ($null -eq $Value) { return $null }
  return [Math]::Round([double]$Value, 3)
}

function Format-Metric($Value) {
  if ($null -eq $Value) { return "-" }
  return ([double]$Value).ToString("0.###", [System.Globalization.CultureInfo]::InvariantCulture)
}

function Write-Utf8NoBomFile([string]$Path, [string]$Text) {
  $enc = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllText($Path, $Text, $enc)
}

function ConvertTo-CsvField([object]$Value) {
  if ($null -eq $Value) { return "" }
  $s = [string]$Value
  if ($s.Contains(",") -or $s.Contains('"') -or $s.Contains("`n") -or $s.Contains("`r")) {
    return '"' + $s.Replace('"', '""') + '"'
  }
  return $s
}

function ConvertTo-MdCell([object]$Value) {
  # report.md の表・箇条書き用エスケープ (改行・パイプ・バッククォート・バックスラッシュ)
  if ($null -eq $Value) { return "" }
  $s = [string]$Value
  $s = $s.Replace("`r", " ").Replace("`n", " ")
  $s = $s.Replace("\", "\\")
  $s = $s.Replace("|", "\|")
  $s = $s.Replace('`', '\`')
  return $s
}

function Assert-OutputDirectoryReady([string]$OutDir) {
  # 計測開始前に出力先を作成し、既存ファイルの無言上書きを防ぎ、書き込み可否を検査する。
  if (-not (Test-Path -LiteralPath $OutDir)) {
    [void](New-Item -ItemType Directory -Force -Path $OutDir)
  }
  foreach ($fname in @("summary.json", "samples.csv", "report.md")) {
    if (Test-Path -LiteralPath (Join-Path $OutDir $fname)) {
      throw "出力ファイルが既に存在します: $fname 。無言上書きを避けるため、別の -OutputDirectory を指定してください ($OutDir)"
    }
  }
  $probe = Join-Path $OutDir (".network-soak-write-test-" + [guid]::NewGuid().ToString("N").Substring(0, 8) + ".tmp")
  try {
    $enc = New-Object System.Text.UTF8Encoding $false
    [System.IO.File]::WriteAllText($probe, "ok", $enc)
  } catch {
    throw "出力ディレクトリに書き込めません: $OutDir ($($_.Exception.Message))"
  } finally {
    try {
      if (Test-Path -LiteralPath $probe) {
        Remove-Item -LiteralPath $probe -Force -ErrorAction SilentlyContinue
      }
    } catch { }
  }
}

function Get-SanitizedLabel([string]$RawLabel) {
  if ([string]::IsNullOrWhiteSpace($RawLabel)) { return "run" }
  $s = $RawLabel.Trim() -replace "[^a-zA-Z0-9_-]", "-"
  $s = $s.Trim("-")
  if ([string]::IsNullOrEmpty($s)) { return "run" }
  if ($s.Length -gt 40) { $s = $s.Substring(0, 40) }
  return $s
}

function Test-IsTunnelInterface([object]$InterfaceIndex, [object]$InterfaceAlias) {
  try {
    if ($null -ne $InterfaceIndex) {
      $ad = @(Get-NetAdapter -InterfaceIndex ([int]$InterfaceIndex) -ErrorAction SilentlyContinue | Select-Object -First 1)
      if ($ad.Count -gt 0 -and $null -ne $ad[0]) {
        if ($null -ne $ad[0].PSObject.Properties["MediaType"]) {
          if ([string]$ad[0].MediaType -match "Tunnel") { return $true }
        }
        $desc = [string]$ad[0].InterfaceDescription
        if (-not [string]::IsNullOrWhiteSpace($desc) -and $desc -match "Tailscale|WireGuard|OpenVPN|Tunnel") { return $true }
      }
    }
  } catch { }
  if (-not [string]::IsNullOrWhiteSpace([string]$InterfaceAlias)) {
    if ([string]$InterfaceAlias -match "^(Tailscale|Loopback)") { return $true }
  }
  return $false
}

function Get-DefaultGatewayIp {
  # 1) Get-NetRoute 優先: 0.0.0.0/0 の NextHop を (RouteMetric + InterfaceMetric) 最小順に選び、
  #    トンネル/仮想系インターフェースは除外して物理アダプタのゲートウェイを優先する。
  try {
    $routes = @(Get-NetRoute -DestinationPrefix "0.0.0.0/0" -ErrorAction Stop)
    $candidates = New-Object System.Collections.ArrayList
    foreach ($route in $routes) {
      $nextHop = [string]$route.NextHop
      if ([string]::IsNullOrWhiteSpace($nextHop) -or $nextHop -eq "0.0.0.0") { continue }
      $metricSum = 0
      if ($null -ne $route.RouteMetric) { $metricSum += [int]$route.RouteMetric }
      if ($null -ne $route.InterfaceMetric) { $metricSum += [int]$route.InterfaceMetric }
      [void]$candidates.Add([ordered]@{
        nextHop = $nextHop
        metricSum = $metricSum
        interfaceIndex = $route.InterfaceIndex
        interfaceAlias = $route.InterfaceAlias
      })
    }
    $sorted = @($candidates.ToArray() | Sort-Object -Property @{ Expression = { [int]$_["metricSum"] } })
    foreach ($cand in $sorted) {
      if (Test-IsTunnelInterface $cand["interfaceIndex"] $cand["interfaceAlias"]) { continue }
      return [string]$cand["nextHop"]
    }
  } catch { }

  # 2) フォールバック: NetworkInterface 列挙 (Tunnel/Loopback 除外、Ethernet > Wireless > その他)
  try {
    $fallback = New-Object System.Collections.ArrayList
    $ifaces = [System.Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()
    foreach ($nic in @($ifaces)) {
      if ($nic.OperationalStatus -ne [System.Net.NetworkInformation.OperationalStatus]::Up) { continue }
      $nicType = $nic.NetworkInterfaceType
      if ($nicType -eq [System.Net.NetworkInformation.NetworkInterfaceType]::Tunnel) { continue }
      if ($nicType -eq [System.Net.NetworkInformation.NetworkInterfaceType]::Loopback) { continue }
      $priority = 2
      if ($nicType -eq [System.Net.NetworkInformation.NetworkInterfaceType]::Ethernet) { $priority = 0 }
      elseif ($nicType -eq [System.Net.NetworkInformation.NetworkInterfaceType]::Wireless80211) { $priority = 1 }
      try {
        $props = $nic.GetIPProperties()
        foreach ($gw in @($props.GatewayAddresses)) {
          $ip = $gw.Address
          if ($null -ne $ip -and $ip.AddressFamily -eq [System.Net.Sockets.AddressFamily]::InterNetwork) {
            $text = $ip.ToString()
            if ($text -ne "0.0.0.0") {
              [void]$fallback.Add([ordered]@{ ip = $text; priority = $priority })
            }
          }
        }
      } catch { }
    }
    $sortedFb = @($fallback.ToArray() | Sort-Object -Property @{ Expression = { [int]$_["priority"] } })
    if ($sortedFb.Count -gt 0) { return [string]$sortedFb[0]["ip"] }
  } catch { }
  return $null
}

function Get-DnsAddresses([string]$Name) {
  # DNS 解決を約 3 秒で打ち切る (GetHostAddressesAsync + Wait)。未対応環境では同期解決へフォールバック。
  $asyncMethod = $null
  try {
    $asyncMethod = [System.Net.Dns].GetMethod("GetHostAddressesAsync", [Type[]]@([string]))
  } catch { }
  if ($null -ne $asyncMethod) {
    try {
      $task = [System.Net.Dns]::GetHostAddressesAsync($Name)
      if ($null -eq $task) { return $null }
      $done = $task.Wait(3000)
      if (-not $done) { return $null }
      # カンマで包まず素の配列を返す (パイプラインで IPAddress 要素ごとに展開され、呼び出し側の @() で要素として集まる)
      return $task.Result
    } catch {
      return $null
    }
  }
  try {
    return [System.Net.Dns]::GetHostAddresses($Name)
  } catch {
    return $null
  }
}

function Get-DefaultTargetNames {
  return ,@("gateway", "1.1.1.1", "8.8.8.8", "atoms-buy.tun.ply.gg", "practically-terrier.tun.ply.gg")
}

function Resolve-TargetName([string]$Name) {
  $resolvedIp = $null
  $resolved = $false
  try {
    if ($Name -eq "gateway") {
      $gw = Get-DefaultGatewayIp
      if (-not [string]::IsNullOrWhiteSpace($gw)) {
        $resolvedIp = $gw
        $resolved = $true
      }
    } else {
      $ipObj = $null
      $isIp = [System.Net.IPAddress]::TryParse($Name, [ref]$ipObj)
      if ($isIp) {
        $resolvedIp = $ipObj.ToString()
        $resolved = $true
      } else {
        $addrs = @(Get-DnsAddresses $Name)
        foreach ($a in $addrs) {
          if ($null -ne $a -and $a.AddressFamily -eq [System.Net.Sockets.AddressFamily]::InterNetwork) {
            $resolvedIp = $a.ToString()
            $resolved = $true
            break
          }
        }
        if (-not $resolved) {
          foreach ($a in $addrs) {
            if ($null -ne $a) {
              $resolvedIp = $a.ToString()
              $resolved = $true
              break
            }
          }
        }
      }
    }
  } catch {
    $resolved = $false
    $resolvedIp = $null
  }
  return [ordered]@{
    target = $Name
    resolvedIp = $resolvedIp
    resolved = $resolved
  }
}

function New-SyntheticSample([object]$Rtt) {
  if ($null -eq $Rtt) {
    return [ordered]@{ rttMs = $null; status = "timeout" }
  }
  return [ordered]@{ rttMs = [double]$Rtt; status = "success" }
}

function Get-TargetStats($Samples) {
  $list = @()
  if ($null -ne $Samples) { $list = @($Samples) }
  $sent = $list.Count

  $rtts = New-Object System.Collections.ArrayList
  foreach ($s in $list) {
    $rttVal = $null
    $statusVal = ""
    if ($s -is [System.Collections.IDictionary]) {
      if ($s.Contains("rttMs")) { $rttVal = $s["rttMs"] }
      if ($s.Contains("status")) { $statusVal = [string]$s["status"] }
    }
    if ($statusVal -eq "success" -and $null -ne $rttVal) {
      [void]$rtts.Add([double]$rttVal)
    }
  }
  $received = $rtts.Count

  $lossPercent = $null
  if ($sent -gt 0) {
    $lossPercent = [double](($sent - $received) * 100) / [double]$sent
  }

  $minMs = $null
  $avgMs = $null
  $maxMs = $null
  $jitterMs = $null
  $stddevMs = $null
  $spikeCount = 0

  if ($received -gt 0) {
    $sum = 0.0
    $minVal = [double]$rtts[0]
    $maxVal = [double]$rtts[0]
    foreach ($v in $rtts) {
      $dv = [double]$v
      $sum += $dv
      if ($dv -lt $minVal) { $minVal = $dv }
      if ($dv -gt $maxVal) { $maxVal = $dv }
    }
    $avgVal = $sum / [double]$received
    $minMs = $minVal
    $avgMs = $avgVal
    $maxMs = $maxVal

    # 母標準偏差 (population stddev)
    $sqSum = 0.0
    foreach ($v in $rtts) {
      $d = [double]$v - $avgVal
      $sqSum += $d * $d
    }
    $stdVal = [Math]::Sqrt($sqSum / [double]$received)
    $stddevMs = $stdVal

    # ジッタ: 連続するサンプル対が両方成功の場合のみ、それらの RTT 差分の絶対値平均。
    # 隣接する成功ペアが無ければ未定義 (null)。
    $diffSum = 0.0
    $diffCount = 0
    for ($i = 1; $i -lt $sent; $i++) {
      $prev = $list[$i - 1]
      $cur = $list[$i]
      $prevOk = $false
      $curOk = $false
      $prevRtt = $null
      $curRtt = $null
      if ($prev -is [System.Collections.IDictionary] -and $prev.Contains("rttMs") -and $prev.Contains("status")) {
        if ([string]$prev["status"] -eq "success" -and $null -ne $prev["rttMs"]) { $prevOk = $true; $prevRtt = [double]$prev["rttMs"] }
      }
      if ($cur -is [System.Collections.IDictionary] -and $cur.Contains("rttMs") -and $cur.Contains("status")) {
        if ([string]$cur["status"] -eq "success" -and $null -ne $cur["rttMs"]) { $curOk = $true; $curRtt = [double]$cur["rttMs"] }
      }
      if ($prevOk -and $curOk) {
        $diffSum += [Math]::Abs($curRtt - $prevRtt)
        $diffCount++
      }
    }
    if ($diffCount -gt 0) {
      $jitterMs = $diffSum / [double]$diffCount
    }

    if ($stdVal -gt 0) {
      $threshold = $avgVal + 3.0 * $stdVal
      foreach ($v in $rtts) {
        if ([double]$v -gt $threshold) { $spikeCount++ }
      }
    } else {
      $spikeCount = 0
    }
  }

  return [ordered]@{
    sent = $sent
    received = $received
    lossPercent = Round3 $lossPercent
    minMs = Round3 $minMs
    avgMs = Round3 $avgMs
    maxMs = Round3 $maxMs
    jitterMs = Round3 $jitterMs
    stddevMs = Round3 $stddevMs
    spikeCount = $spikeCount
  }
}

function Get-EnvironmentInfo {
  $adapters = New-Object System.Collections.ArrayList
  try {
    $nics = Get-NetAdapter -ErrorAction SilentlyContinue
    foreach ($nic in @($nics)) {
      if ([string]$nic.Status -ne "Up") { continue }
      $mtu = $null
      try {
        $idx = $null
        if ($null -ne $nic.InterfaceIndex) { $idx = [int]$nic.InterfaceIndex }
        if ($null -ne $idx) {
          $ipiList = @(Get-NetIPInterface -InterfaceIndex $idx -ErrorAction SilentlyContinue)
          if ($ipiList.Count -gt 0 -and $null -ne $ipiList[0]) {
            if ($null -ne $ipiList[0].NlMtu) { $mtu = [int]$ipiList[0].NlMtu }
          }
        }
      } catch { }
      $linkSpeed = $null
      try { if (-not [string]::IsNullOrWhiteSpace([string]$nic.LinkSpeed)) { $linkSpeed = [string]$nic.LinkSpeed } } catch { }
      [void]$adapters.Add([ordered]@{
        name = [string]$nic.Name
        description = [string]$nic.InterfaceDescription
        status = [string]$nic.Status
        linkSpeed = $linkSpeed
        mtu = $mtu
      })
    }
  } catch { }

  if ($adapters.Count -eq 0) {
    try {
      $allNics = [System.Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()
      foreach ($nic in @($allNics)) {
        if ($nic.OperationalStatus -ne [System.Net.NetworkInformation.OperationalStatus]::Up) { continue }
        $linkSpeed = $null
        try {
          if ($nic.Speed -gt 0) {
            $mbps = [Math]::Round(([double]$nic.Speed * 8.0) / 1000000.0)
            $linkSpeed = ([string]$mbps) + " Mbps"
          }
        } catch { }
        [void]$adapters.Add([ordered]@{
          name = [string]$nic.Name
          description = [string]$nic.Description
          status = [string]$nic.OperationalStatus
          linkSpeed = $linkSpeed
          mtu = $null
        })
      }
    } catch { }
  }

  return [ordered]@{
    adapters = @($adapters.ToArray())
    adapterCount = $adapters.Count
  }
}

function Get-LogCategoryCounts([string]$Path, [string[]]$Patterns, [string]$KindLabel) {
  $counts = [ordered]@{}
  foreach ($p in $Patterns) { $counts[$p] = 0 }

  if ([string]::IsNullOrWhiteSpace($Path)) {
    return [ordered]@{
      provided = $false
      found = $false
      truncated = $false
      totalMatchedLines = 0
      counts = $counts
    }
  }

  if (-not (Test-Path -LiteralPath $Path)) {
    Add-Warning ("$KindLabel log file not found; skipped")
    return [ordered]@{
      provided = $true
      found = $false
      truncated = $false
      totalMatchedLines = 0
      counts = $counts
    }
  }

  $total = 0
  $found = $false
  $truncated = $false
  $readAny = $false
  $maxBytes = 16 * 1024 * 1024
  $stream = $null
  $reader = $null
  try {
    $stream = [System.IO.File]::Open($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, ([System.IO.FileShare]::ReadWrite -bor [System.IO.FileShare]::Delete))
    $reader = New-Object System.IO.StreamReader($stream)
    while ($true) {
      $line = $reader.ReadLine()
      if ($null -eq $line) { break }
      $readAny = $true
      $matched = $false
      foreach ($p in $Patterns) {
        if ($line.IndexOf($p, [System.StringComparison]::OrdinalIgnoreCase) -ge 0) {
          $counts[$p] = [int]$counts[$p] + 1
          $matched = $true
        }
      }
      if ($matched) { $total++ }
      try {
        if ($stream.CanSeek -and $stream.Position -ge $maxBytes) {
          $truncated = $true
          Add-Warning ("$KindLabel log file exceeds 16MB; counted first 16MB only")
          break
        }
      } catch { }
    }
    $found = $true
  } catch {
    Add-Warning ("$KindLabel log file could not be read; skipped")
    $found = $readAny
  } finally {
    if ($null -ne $reader) { try { $reader.Dispose() } catch { } }
    if ($null -ne $stream) { try { $stream.Dispose() } catch { } }
  }

  return [ordered]@{
    provided = $true
    found = $found
    truncated = $truncated
    totalMatchedLines = $total
    counts = $counts
  }
}

function Invoke-PingRound($ResolvedTargets, [int]$TimeoutMs) {
  $results = New-Object System.Collections.ArrayList
  $pending = New-Object System.Collections.ArrayList

  foreach ($t in @($ResolvedTargets)) {
    if (-not [bool]$t["resolved"]) {
      [void]$results.Add([ordered]@{
        target = [string]$t["target"]
        resolvedIp = $t["resolvedIp"]
        rttMs = $null
        status = "unresolved"
      })
      continue
    }
    $ping = New-Object System.Net.NetworkInformation.Ping
    try {
      $ip = [System.Net.IPAddress]::Parse([string]$t["resolvedIp"])
      $task = $ping.SendPingAsync($ip, $TimeoutMs)
      [void]$pending.Add([ordered]@{
        targetInfo = $t
        ping = $ping
        task = $task
      })
    } catch {
      try { $ping.Dispose() } catch { }
      [void]$results.Add([ordered]@{
        target = [string]$t["target"]
        resolvedIp = $t["resolvedIp"]
        rttMs = $null
        status = "error"
      })
    }
  }

  foreach ($item in @($pending)) {
    $rtt = $null
    $status = "error"
    try {
      $reply = $item["task"].GetAwaiter().GetResult()
      if ($reply.Status -eq [System.Net.NetworkInformation.IPStatus]::Success) {
        $status = "success"
        $rtt = [double]$reply.RoundtripTime
      } elseif ($reply.Status -eq [System.Net.NetworkInformation.IPStatus]::TimedOut) {
        $status = "timeout"
      } else {
        $status = "error"
      }
    } catch {
      $status = "error"
      $rtt = $null
    } finally {
      try { $item["ping"].Dispose() } catch { }
    }
    $t = $item["targetInfo"]
    [void]$results.Add([ordered]@{
      target = [string]$t["target"]
      resolvedIp = $t["resolvedIp"]
      rttMs = $rtt
      status = $status
    })
  }

  return ,$results
}

function Invoke-SoakRun([string[]]$TargetNames, [int]$DurSec, [int]$IntSec, [int]$TimeoutMs, [string]$LabelText, [string]$OutDir, [string]$PaperPath, [string]$PlayitPath) {
  $script:Warnings = New-Object System.Collections.ArrayList
  # 計測開始前に出力先を検査する (既存ファイルがある場合は開始前に失敗させる)
  Assert-OutputDirectoryReady $OutDir
  $startedUtc = [DateTimeOffset]::UtcNow
  $timestampJst = Format-JstIso $startedUtc
  $labelValue = $LabelText
  if ([string]::IsNullOrWhiteSpace($labelValue)) { $labelValue = "run" }

  # ターゲット重複除去 (入力順を保持) と DNS 解決 (開始時 1 回のみ)
  $seen = @{}
  $uniqueNames = New-Object System.Collections.ArrayList
  foreach ($n in @($TargetNames)) {
    $tn = ([string]$n).Trim()
    if ([string]::IsNullOrEmpty($tn)) { continue }
    if (-not $seen.ContainsKey($tn)) {
      $seen[$tn] = $true
      [void]$uniqueNames.Add($tn)
    }
  }
  if ($uniqueNames.Count -eq 0) {
    throw "対象ターゲットがありません"
  }

  $resolvedList = New-Object System.Collections.ArrayList
  foreach ($tn in @($uniqueNames.ToArray())) {
    $r = Resolve-TargetName $tn
    [void]$resolvedList.Add($r)
    if (-not [bool]$r["resolved"]) {
      Add-Warning ("unresolved target: $tn")
    }
  }

  $environment = Get-EnvironmentInfo

  $allSamples = New-Object System.Collections.ArrayList
  $series = [ordered]@{}
  foreach ($t in @($resolvedList.ToArray())) {
    $series[[string]$t["target"]] = New-Object System.Collections.ArrayList
  }

  $paperPatterns = @("Can't keep up", "Timed out", "lost connection", "Connection reset", "Exception")
  $playitPatterns = @("timeout", "error", "reconnect", "disconnect")

  $sw = [System.Diagnostics.Stopwatch]::StartNew()
  while ($true) {
    $roundUtc = [DateTimeOffset]::UtcNow
    $roundTs = Format-JstIso $roundUtc
    $roundResults = Invoke-PingRound $resolvedList $TimeoutMs
    foreach ($res in @($roundResults)) {
      $sample = [ordered]@{
        timestamp = $roundTs
        target = [string]$res["target"]
        resolvedIp = $res["resolvedIp"]
        rttMs = $res["rttMs"]
        status = [string]$res["status"]
      }
      [void]$allSamples.Add($sample)
      $bucket = $series[[string]$res["target"]]
      if ($null -ne $bucket) {
        [void]$bucket.Add([ordered]@{ rttMs = $res["rttMs"]; status = [string]$res["status"] })
      }
    }

    $elapsed = $sw.Elapsed.TotalSeconds
    if ($elapsed -ge [double]$DurSec) { break }
    $remaining = [double]$DurSec - $elapsed
    $sleepMs = [Math]::Min([double]($IntSec * 1000), $remaining * 1000.0)
    $sleepMsInt = [int][Math]::Max(1, [Math]::Ceiling($sleepMs))
    Start-Sleep -Milliseconds $sleepMsInt
    if ($sw.Elapsed.TotalSeconds -ge [double]$DurSec) { break }
  }
  $sw.Stop()

  $paperLog = Get-LogCategoryCounts $PaperPath $paperPatterns "paper"
  $playitLog = Get-LogCategoryCounts $PlayitPath $playitPatterns "playit"
  $paperOut = $null
  if ([bool]$paperLog["provided"]) { $paperOut = $paperLog }
  $playitOut = $null
  if ([bool]$playitLog["provided"]) { $playitOut = $playitLog }

  $targetsAgg = New-Object System.Collections.ArrayList
  $allResolved = $true
  $anyLoss = $false
  foreach ($t in @($resolvedList.ToArray())) {
    $tName = [string]$t["target"]
    $stats = Get-TargetStats $series[$tName]
    if (-not [bool]$t["resolved"]) { $allResolved = $false }
    # 判定は丸め後の lossPercent ではなく sent/received の比較で行う (1件でもロスがあれば WARN)
    if ([int]$stats["sent"] -le 0 -or [int]$stats["sent"] -ne [int]$stats["received"]) { $anyLoss = $true }
    [void]$targetsAgg.Add([ordered]@{
      target = $tName
      resolvedIp = $t["resolvedIp"]
      resolved = [bool]$t["resolved"]
      sent = [int]$stats["sent"]
      received = [int]$stats["received"]
      lossPercent = $stats["lossPercent"]
      minMs = $stats["minMs"]
      avgMs = $stats["avgMs"]
      maxMs = $stats["maxMs"]
      jitterMs = $stats["jitterMs"]
      stddevMs = $stats["stddevMs"]
      spikeCount = [int]$stats["spikeCount"]
    })
  }

  $verdict = "WARN"
  $exitCode = 2
  if ($allResolved -and (-not $anyLoss) -and $targetsAgg.Count -gt 0) {
    $verdict = "PASS"
    $exitCode = 0
  }

  $summary = [ordered]@{
    timestamp = $timestampJst
    label = $labelValue
    verdict = $verdict
    exitCode = $exitCode
    parameters = [ordered]@{
      durationSeconds = $DurSec
      intervalSeconds = $IntSec
      pingTimeoutMs = $TimeoutMs
      targetCount = $uniqueNames.Count
      targets = @($uniqueNames.ToArray())
      paperLogSpecified = (-not [string]::IsNullOrWhiteSpace($PaperPath))
      playitLogSpecified = (-not [string]::IsNullOrWhiteSpace($PlayitPath))
    }
    environment = $environment
    targets = @($targetsAgg.ToArray())
    logCounts = [ordered]@{
      paper = $paperOut
      playit = $playitOut
    }
    warnings = @($script:Warnings.ToArray())
  }

  if (-not (Test-Path -LiteralPath $OutDir)) {
    [void](New-Item -ItemType Directory -Force -Path $OutDir)
  }

  # samples.csv
  $sbCsv = New-Object System.Text.StringBuilder
  [void]$sbCsv.AppendLine("timestamp,target,resolvedIp,rttMs,status")
  foreach ($s in @($allSamples.ToArray())) {
    $rttText = ""
    if ($null -ne $s["rttMs"]) {
      $rttText = ([double]$s["rttMs"]).ToString([System.Globalization.CultureInfo]::InvariantCulture)
    }
    $line = (ConvertTo-CsvField $s["timestamp"]) + "," + (ConvertTo-CsvField $s["target"]) + "," + (ConvertTo-CsvField $s["resolvedIp"]) + "," + (ConvertTo-CsvField $rttText) + "," + (ConvertTo-CsvField $s["status"])
    [void]$sbCsv.AppendLine($line)
  }
  Write-Utf8NoBomFile (Join-Path $OutDir "samples.csv") $sbCsv.ToString()

  # summary.json
  $jsonText = $summary | ConvertTo-Json -Depth 10
  Write-Utf8NoBomFile (Join-Path $OutDir "summary.json") $jsonText

  # report.md
  $sb = New-Object System.Text.StringBuilder
  [void]$sb.AppendLine("# ネットワーク計測レポート")
  [void]$sb.AppendLine("")
  [void]$sb.AppendLine("- 時刻 (JST): $timestampJst")
  [void]$sb.AppendLine("- ラベル: $(ConvertTo-MdCell $labelValue)")
  [void]$sb.AppendLine("- 判定: $verdict")
  [void]$sb.AppendLine("- 終了コード: $exitCode")
  [void]$sb.AppendLine("")
  [void]$sb.AppendLine("## 実行条件")
  [void]$sb.AppendLine("")
  [void]$sb.AppendLine("- 計測時間 (秒): $DurSec")
  [void]$sb.AppendLine("- 間隔 (秒): $IntSec")
  [void]$sb.AppendLine("- Ping タイムアウト (ms): $TimeoutMs")
  [void]$sb.AppendLine("- ターゲット数: $($uniqueNames.Count)")
  [void]$sb.AppendLine("")
  [void]$sb.AppendLine("## 環境")
  [void]$sb.AppendLine("")
  $envAdapters = @($environment["adapters"])
  if ($envAdapters.Count -eq 0) {
    [void]$sb.AppendLine("- ネットワークアダプタ情報を取得できませんでした")
  } else {
    foreach ($ad in $envAdapters) {
      $mtuText = "-"
      if ($null -ne $ad["mtu"]) { $mtuText = [string]$ad["mtu"] }
      $lsText = "-"
      if (-not [string]::IsNullOrWhiteSpace([string]$ad["linkSpeed"])) { $lsText = [string]$ad["linkSpeed"] }
      [void]$sb.AppendLine("- $(ConvertTo-MdCell $ad["name"]) / $(ConvertTo-MdCell $ad["description"]) / $(ConvertTo-MdCell $ad["status"]) / リンク速度 $lsText / MTU $mtuText")
    }
  }
  [void]$sb.AppendLine("")
  [void]$sb.AppendLine("## ターゲット別集計")
  [void]$sb.AppendLine("")
  [void]$sb.AppendLine("| ターゲット | 解決IP | 送信 | 受信 | ロス% | 最小ms | 平均ms | 最大ms | ジッタms | スパイク |")
  [void]$sb.AppendLine("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|")
  foreach ($ta in @($targetsAgg.ToArray())) {
    $ipText = "-"
    if (-not [string]::IsNullOrWhiteSpace([string]$ta["resolvedIp"])) { $ipText = [string]$ta["resolvedIp"] }
    $row = "| $(ConvertTo-MdCell $ta["target"]) | $(ConvertTo-MdCell $ipText) | $($ta["sent"]) | $($ta["received"]) | $(Format-Metric $ta["lossPercent"]) | $(Format-Metric $ta["minMs"]) | $(Format-Metric $ta["avgMs"]) | $(Format-Metric $ta["maxMs"]) | $(Format-Metric $ta["jitterMs"]) | $($ta["spikeCount"]) |"
    [void]$sb.AppendLine($row)
  }
  [void]$sb.AppendLine("")
  [void]$sb.AppendLine("- ジッタは連続する成功サンプル間の RTT 差分の絶対値平均です。")
  [void]$sb.AppendLine("- スパイクは 平均 + 3 × 標準偏差 (母標準偏差) を超えた件数です。")
  [void]$sb.AppendLine("")
  [void]$sb.AppendLine("## ログ集計 (件数のみ)")
  [void]$sb.AppendLine("")
  if ($null -eq $paperOut) {
    [void]$sb.AppendLine("- Paper ログ: 未指定")
  } else {
    [void]$sb.AppendLine("- Paper ログ: 合計一致行 $($paperOut["totalMatchedLines"]) 件 (ファイル有無: $($paperOut["found"]))")
    foreach ($k in @($paperOut["counts"].Keys)) {
      [void]$sb.AppendLine("  - $k : $($paperOut["counts"][$k]) 件")
    }
  }
  if ($null -eq $playitOut) {
    [void]$sb.AppendLine("- playit ログ: 未指定")
  } else {
    [void]$sb.AppendLine("- playit ログ: 合計一致行 $($playitOut["totalMatchedLines"]) 件 (ファイル有無: $($playitOut["found"]))")
    foreach ($k in @($playitOut["counts"].Keys)) {
      [void]$sb.AppendLine("  - $k : $($playitOut["counts"][$k]) 件")
    }
  }
  [void]$sb.AppendLine("")
  [void]$sb.AppendLine("## 警告")
  [void]$sb.AppendLine("")
  if ($script:Warnings.Count -eq 0) {
    [void]$sb.AppendLine("- なし")
  } else {
    foreach ($w in @($script:Warnings.ToArray())) {
      [void]$sb.AppendLine("- $(ConvertTo-MdCell $w)")
    }
  }
  [void]$sb.AppendLine("")
  Write-Utf8NoBomFile (Join-Path $OutDir "report.md") $sb.ToString()

  Write-Host "[network-soak] 完了: verdict=$verdict exitCode=$exitCode targets=$($targetsAgg.Count) output=$OutDir"
  return [ordered]@{
    exitCode = $exitCode
    verdict = $verdict
    outputDirectory = $OutDir
  }
}

function Invoke-SelfTestInternal {
  $script:Warnings = New-Object System.Collections.ArrayList
  $failures = New-Object System.Collections.ArrayList

  # 合成データ: loss / jitter / spike / null 処理
  $s1 = @((New-SyntheticSample 10), (New-SyntheticSample 20), (New-SyntheticSample 30))
  $st1 = Get-TargetStats $s1
  if ($st1["sent"] -ne 3) { [void]$failures.Add("case1 sent expected 3 actual $($st1["sent"])") }
  if ($st1["received"] -ne 3) { [void]$failures.Add("case1 received expected 3 actual $($st1["received"])") }
  if ($null -eq $st1["lossPercent"] -or [Math]::Abs([double]$st1["lossPercent"] - 0.0) -gt 0.001) { [void]$failures.Add("case1 lossPercent expected 0 actual $($st1["lossPercent"])") }
  if ($null -eq $st1["jitterMs"] -or [Math]::Abs([double]$st1["jitterMs"] - 10.0) -gt 0.001) { [void]$failures.Add("case1 jitterMs expected 10 actual $($st1["jitterMs"])") }
  if ($null -eq $st1["avgMs"] -or [Math]::Abs([double]$st1["avgMs"] - 20.0) -gt 0.001) { [void]$failures.Add("case1 avgMs expected 20 actual $($st1["avgMs"])") }
  if ([int]$st1["spikeCount"] -ne 0) { [void]$failures.Add("case1 spikeCount expected 0 actual $($st1["spikeCount"])") }

  $s2 = @((New-SyntheticSample 10), (New-SyntheticSample $null), (New-SyntheticSample 20))
  $st2 = Get-TargetStats $s2
  if ($st2["sent"] -ne 3 -or $st2["received"] -ne 2) { [void]$failures.Add("case2 sent/received expected 3/2 actual $($st2["sent"])/$($st2["received"])") }
  if ($null -eq $st2["lossPercent"] -or [Math]::Abs([double]$st2["lossPercent"] - 33.333) -gt 0.01) { [void]$failures.Add("case2 lossPercent expected 33.333 actual $($st2["lossPercent"])") }
  if ($null -ne $st2["jitterMs"]) { [void]$failures.Add("case2 jitterMs expected null (no adjacent success pair) actual $($st2["jitterMs"])") }

  $s3 = @((New-SyntheticSample 10), (New-SyntheticSample 20), (New-SyntheticSample $null), (New-SyntheticSample 30), (New-SyntheticSample 40))
  $st3 = Get-TargetStats $s3
  if ($null -eq $st3["jitterMs"] -or [Math]::Abs([double]$st3["jitterMs"] - 10.0) -gt 0.001) { [void]$failures.Add("case3 jitterMs expected 10 actual $($st3["jitterMs"])") }

  $spikeSamples = @()
  for ($i = 0; $i -lt 20; $i++) { $spikeSamples += ,(New-SyntheticSample 10) }
  $spikeSamples += ,(New-SyntheticSample 100)
  $stSpike = Get-TargetStats $spikeSamples
  if ([int]$stSpike["spikeCount"] -ne 1) { [void]$failures.Add("spike spikeCount expected 1 actual $($stSpike["spikeCount"])") }

  $sFlat = @((New-SyntheticSample 10), (New-SyntheticSample 10), (New-SyntheticSample 10), (New-SyntheticSample 10), (New-SyntheticSample 10))
  $stFlat = Get-TargetStats $sFlat
  if ($null -eq $stFlat["jitterMs"] -or [Math]::Abs([double]$stFlat["jitterMs"] - 0.0) -gt 0.001) { [void]$failures.Add("flat jitterMs expected 0 actual $($stFlat["jitterMs"])") }
  if ([int]$stFlat["spikeCount"] -ne 0) { [void]$failures.Add("flat spikeCount expected 0 (stddev 0) actual $($stFlat["spikeCount"])") }

  $sAllLost = @((New-SyntheticSample $null), (New-SyntheticSample $null))
  $stLost = Get-TargetStats $sAllLost
  if ($null -eq $stLost["lossPercent"] -or [Math]::Abs([double]$stLost["lossPercent"] - 100.0) -gt 0.001) { [void]$failures.Add("allLost lossPercent expected 100 actual $($stLost["lossPercent"])") }
  if ($null -ne $stLost["minMs"] -or $null -ne $stLost["avgMs"] -or $null -ne $stLost["maxMs"] -or $null -ne $stLost["jitterMs"]) { [void]$failures.Add("allLost min/avg/max/jitter expected null") }
  if ([int]$stLost["spikeCount"] -ne 0) { [void]$failures.Add("allLost spikeCount expected 0") }

  $stEmpty = Get-TargetStats @()
  if ($stEmpty["sent"] -ne 0 -or $null -ne $stEmpty["lossPercent"] -or $null -ne $stEmpty["jitterMs"]) { [void]$failures.Add("empty stats expected sent 0 and null loss/jitter") }

  $stSingle = Get-TargetStats @(New-SyntheticSample 5)
  if ($null -ne $stSingle["jitterMs"]) { [void]$failures.Add("single jitterMs expected null actual $($stSingle["jitterMs"])") }
  if ([int]$stSingle["spikeCount"] -ne 0) { [void]$failures.Add("single spikeCount expected 0") }

  # 解決系の回帰テスト (外部ネットワークへは出ない: localhost / 127.0.0.1 / gateway のみ)
  try {
    $rLocalhost = Resolve-TargetName "localhost"
    if (-not [bool]$rLocalhost["resolved"]) { [void]$failures.Add("resolve localhost expected resolved=true") }
    if ([string]::IsNullOrWhiteSpace([string]$rLocalhost["resolvedIp"])) { [void]$failures.Add("resolve localhost resolvedIp expected non-empty") }
    if ([string]$rLocalhost["resolvedIp"] -match "System\.") { [void]$failures.Add("resolve localhost resolvedIp malformed: $($rLocalhost["resolvedIp"])") }
  } catch {
    [void]$failures.Add("resolve localhost exception: $($_.Exception.Message)")
  }
  try {
    $rLoop = Resolve-TargetName "127.0.0.1"
    if (-not [bool]$rLoop["resolved"]) { [void]$failures.Add("resolve 127.0.0.1 expected resolved=true") }
    if ([string]$rLoop["resolvedIp"] -ne "127.0.0.1") { [void]$failures.Add("resolve 127.0.0.1 resolvedIp expected 127.0.0.1 actual $($rLoop["resolvedIp"])") }
    if ([string]$rLoop["resolvedIp"] -match "System\.") { [void]$failures.Add("resolve 127.0.0.1 resolvedIp malformed: $($rLoop["resolvedIp"])") }
  } catch {
    [void]$failures.Add("resolve 127.0.0.1 exception: $($_.Exception.Message)")
  }
  try {
    $gwIp = Get-DefaultGatewayIp
    if (-not [string]::IsNullOrWhiteSpace([string]$gwIp)) {
      $rGw = Resolve-TargetName "gateway"
      if (-not [bool]$rGw["resolved"]) { [void]$failures.Add("resolve gateway expected resolved=true when gateway ip exists ($gwIp)") }
      if ([string]$rGw["resolvedIp"] -ne [string]$gwIp) { [void]$failures.Add("resolve gateway resolvedIp expected $gwIp actual $($rGw["resolvedIp"])") }
      if ([string]$rGw["resolvedIp"] -match "System\.") { [void]$failures.Add("resolve gateway resolvedIp malformed: $($rGw["resolvedIp"])") }
    }
  } catch {
    [void]$failures.Add("resolve gateway exception: $($_.Exception.Message)")
  }

  # ログ集計 (一時ファイル・件数のみ。行内容は出力しない)
  $tmpRoot = Join-Path ([System.IO.Path]::GetTempPath()) ("network-soak-selftest-" + [guid]::NewGuid().ToString("N").Substring(0, 8))
  [void](New-Item -ItemType Directory -Force -Path $tmpRoot)
  try {
    $tmpLog = Join-Path $tmpRoot "sample.log"
    $logText = "Can't keep up!`nnormal line`nTimed out waiting`nlost connection: x`nConnection reset by peer`njava.lang.Exception example`n"
    Write-Utf8NoBomFile $tmpLog $logText
    $logRes = Get-LogCategoryCounts $tmpLog @("Can't keep up", "Timed out", "lost connection", "Connection reset", "Exception") "paper"
    if (-not [bool]$logRes["found"]) { [void]$failures.Add("logAgg found expected true") }
    if ([int]$logRes["totalMatchedLines"] -ne 5) { [void]$failures.Add("logAgg totalMatchedLines expected 5 actual $($logRes["totalMatchedLines"])") }
    if ([int]$logRes["counts"]["Can't keep up"] -ne 1) { [void]$failures.Add("logAgg Can't keep up count expected 1") }
    if ([int]$logRes["counts"]["Exception"] -ne 1) { [void]$failures.Add("logAgg Exception count expected 1") }

    $missingRes = Get-LogCategoryCounts (Join-Path $tmpRoot "missing.log") @("timeout") "playit"
    if ([bool]$missingRes["found"]) { [void]$failures.Add("logAgg missing file found expected false") }

    # ローカル短時間実行 (127.0.0.1 のみ・外部ネットワークへ出ない)
    $outDir = Join-Path $tmpRoot "out"
    $runRes = Invoke-SoakRun @("127.0.0.1") 1 1 1000 "selftest" $outDir "" ""
    if ([int]$runRes["exitCode"] -ne 0) { [void]$failures.Add("local run exitCode expected 0 actual $($runRes["exitCode"])") }
    foreach ($fname in @("summary.json", "samples.csv", "report.md")) {
      if (-not (Test-Path -LiteralPath (Join-Path $outDir $fname))) {
        [void]$failures.Add("local run missing file: $fname")
      }
    }
    $summaryPath = Join-Path $outDir "summary.json"
    if (Test-Path -LiteralPath $summaryPath) {
      try {
        $rawJson = [System.IO.File]::ReadAllText($summaryPath, (New-Object System.Text.UTF8Encoding $false))
        $parsed = $rawJson | ConvertFrom-Json
        if ([int]$parsed.exitCode -ne 0) { [void]$failures.Add("local summary exitCode expected 0 actual $($parsed.exitCode)") }
        if ([string]$parsed.verdict -ne "PASS") { [void]$failures.Add("local summary verdict expected PASS actual $($parsed.verdict)") }
      } catch {
        [void]$failures.Add("local summary JSON parse failed: $($_.Exception.Message)")
      }
    }
  } catch {
    [void]$failures.Add("selftest exception: $($_.Exception.Message)")
  } finally {
    try {
      if (Test-Path -LiteralPath $tmpRoot) {
        Remove-Item -LiteralPath $tmpRoot -Recurse -Force -ErrorAction SilentlyContinue
      }
    } catch { }
  }

  if ($failures.Count -eq 0) {
    Write-Host "[network-soak] SelfTest PASS (集計ロジック + ログ集計 + 127.0.0.1 短時間実行)"
    return $true
  }
  foreach ($f in @($failures.ToArray())) {
    Write-Host "[network-soak] SelfTest FAIL: $f"
  }
  return $false
}

try {
  if ($SelfTest) {
    $selfOk = Invoke-SelfTestInternal
    if ($selfOk) { exit 0 } else { exit 1 }
  }

  if ($DurationSeconds -lt 1) {
    Write-Host "[network-soak] エラー: -DurationSeconds は 1 以上を指定してください (指定値: $DurationSeconds)"
    exit 1
  }
  if ($IntervalSeconds -lt 1) {
    Write-Host "[network-soak] エラー: -IntervalSeconds は 1 以上を指定してください (指定値: $IntervalSeconds)"
    exit 1
  }
  if ($PingTimeoutMs -lt 1) {
    Write-Host "[network-soak] エラー: -PingTimeoutMs は 1 以上を指定してください (指定値: $PingTimeoutMs)"
    exit 1
  }

  $targetNames = $null
  if (-not $PSBoundParameters.ContainsKey("Targets")) {
    # 未指定時のみ既定 5 ターゲット。明示指定で有効ターゲット 0 件の場合は既定に戻さずエラーにする。
    $targetNames = Get-DefaultTargetNames
  } else {
    $cleaned = New-Object System.Collections.ArrayList
    foreach ($t in @($Targets)) {
      $tn = ([string]$t).Trim()
      if (-not [string]::IsNullOrEmpty($tn)) { [void]$cleaned.Add($tn) }
    }
    if ($cleaned.Count -eq 0) {
      Write-Host "[network-soak] エラー: -Targets に有効なターゲットがありません"
      exit 1
    }
    $targetNames = @($cleaned.ToArray())
  }

  $labelValue = $Label
  if ([string]::IsNullOrWhiteSpace($labelValue)) { $labelValue = "run" }
  $labelSanitized = Get-SanitizedLabel $labelValue

  $outDirValue = $OutputDirectory
  if ([string]::IsNullOrWhiteSpace($outDirValue)) {
    $stamp = (Get-Date).ToString("yyyyMMdd-HHmmss")
    $baseDir = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot "..\artifacts\network-soak"))
    $outDirValue = Join-Path $baseDir ("$stamp-$labelSanitized")
  } else {
    $outDirValue = [System.IO.Path]::GetFullPath($outDirValue)
  }

  $result = Invoke-SoakRun $targetNames $DurationSeconds $IntervalSeconds $PingTimeoutMs $labelValue $outDirValue $PaperLogPath $PlayitLogPath
  exit ([int]$result["exitCode"])
} catch {
  Write-Host "[network-soak] エラー: $($_.Exception.Message)"
  exit 1
}
