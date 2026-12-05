# Shared environment and path helpers for Fugu PowerShell 5.1 scripts.
# Keep this file pure 7-bit ASCII so PowerShell 5.1 reads it identically with or without UTF-8 BOM.

if (-not ("Fugu.NativePath" -as [type])) {
  Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
using System.Text;

namespace Fugu {
  public static class NativePath {
    private static readonly IntPtr INVALID_HANDLE_VALUE = new IntPtr(-1);
    private const uint FILE_SHARE_READ = 0x00000001;
    private const uint FILE_SHARE_WRITE = 0x00000002;
    private const uint FILE_SHARE_DELETE = 0x00000004;
    private const uint OPEN_EXISTING = 3;
    private const uint FILE_FLAG_BACKUP_SEMANTICS = 0x02000000;
    private const uint FILE_NAME_NORMALIZED = 0x0;

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr CreateFileW(
      string lpFileName,
      uint dwDesiredAccess,
      uint dwShareMode,
      IntPtr lpSecurityAttributes,
      uint dwCreationDisposition,
      uint dwFlagsAndAttributes,
      IntPtr hTemplateFile);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern uint GetFinalPathNameByHandleW(
      IntPtr hFile,
      StringBuilder lpszFilePath,
      uint cchFilePath,
      uint dwFlags);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool CloseHandle(IntPtr hObject);

    public static string GetFinalPath(string path) {
      string full = System.IO.Path.GetFullPath(path);
      IntPtr h = CreateFileW(
        full,
        0,
        FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
        IntPtr.Zero,
        OPEN_EXISTING,
        FILE_FLAG_BACKUP_SEMANTICS,
        IntPtr.Zero);
      if (h == INVALID_HANDLE_VALUE) {
        return full;
      }
      try {
        uint cap = 512;
        StringBuilder sb = new StringBuilder((int)cap);
        uint len = GetFinalPathNameByHandleW(h, sb, cap, FILE_NAME_NORMALIZED);
        if (len == 0) {
          return full;
        }
        if (len >= cap) {
          cap = len + 1;
          sb = new StringBuilder((int)cap);
          len = GetFinalPathNameByHandleW(h, sb, cap, FILE_NAME_NORMALIZED);
          if (len == 0 || len >= cap) {
            return full;
          }
        }
        string res = sb.ToString();
        if (res.StartsWith("\\\\?\\UNC\\", StringComparison.OrdinalIgnoreCase)) {
          res = "\\\\" + res.Substring(8);
        } else if (res.StartsWith("\\\\?\\", StringComparison.Ordinal)) {
          res = res.Substring(4);
        }
        return res;
      } finally {
        CloseHandle(h);
      }
    }
  }
}
"@
}

function ConvertTo-FuguFullPath {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $trimmed = $PathText.Trim()
  return $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($trimmed)
}

function Get-FuguRepoRoot {
  param([string]$StartDir = "")
  if ([string]::IsNullOrWhiteSpace($StartDir)) {
    $fallback = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot "..\.."))
    if ($fallback.Length -gt 3) { $fallback = $fallback.TrimEnd('\', '/') }
    return $fallback
  }
  $cur = ConvertTo-FuguFullPath $StartDir
  if (Test-Path -LiteralPath $cur -PathType Leaf) {
    $cur = Split-Path -Parent $cur
  }
  while (-not [string]::IsNullOrEmpty($cur)) {
    $gitMarker = Join-Path $cur ".git"
    $gradleMarker = Join-Path $cur "settings.gradle.kts"
    if ((Test-Path -LiteralPath $gitMarker) -or (Test-Path -LiteralPath $gradleMarker)) {
      if ($cur.Length -gt 3) { $cur = $cur.TrimEnd('\', '/') }
      return $cur
    }
    $parent = Split-Path -Parent $cur
    if ([string]::IsNullOrEmpty($parent) -or ($parent -eq $cur)) { break }
    $cur = $parent
  }
  $resolved = ConvertTo-FuguFullPath $StartDir
  if ($resolved.Length -gt 3) { $resolved = $resolved.TrimEnd('\', '/') }
  return $resolved
}

function Resolve-FuguRealPath {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) {
    throw "PathText is required"
  }
  $full = ConvertTo-FuguFullPath $PathText
  $cur = $full
  $suffix = New-Object System.Collections.Generic.List[string]
  while (-not [string]::IsNullOrEmpty($cur)) {
    if (Test-Path -LiteralPath $cur) {
      try {
        $resolvedBase = [Fugu.NativePath]::GetFinalPath($cur)
      } catch {
        $resolvedBase = $cur
      }
      if ($suffix.Count -eq 0) {
        return $resolvedBase
      }
      $res = $resolvedBase
      for ($i = $suffix.Count - 1; $i -ge 0; $i--) {
        $res = Join-Path $res $suffix[$i]
      }
      return $res
    }
    $leaf = Split-Path -Leaf $cur
    $parent = Split-Path -Parent $cur
    if ([string]::IsNullOrEmpty($parent) -or ($parent -eq $cur)) {
      break
    }
    if (-not [string]::IsNullOrEmpty($leaf)) {
      [void]$suffix.Add($leaf)
    }
    $cur = $parent
  }
  return $full
}

function Get-FuguBuildRoot {
  param([string]$RepoRoot = "")
  if ([string]::IsNullOrWhiteSpace($RepoRoot)) {
    $RepoRoot = Get-FuguRepoRoot
  }
  $localAppData = if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    $env:LOCALAPPDATA
  } else {
    "C:/Users/12100f/AppData/Local"
  }
  $localAppData = $localAppData.Trim().Replace('\', '/').TrimEnd('/')

  if (-not [string]::IsNullOrWhiteSpace($env:FUGU_BUILD_ROOT)) {
    $normalized = (ConvertTo-FuguFullPath $env:FUGU_BUILD_ROOT).Replace('\', '/')
    if ($normalized.Length -gt 3) { $normalized = $normalized.TrimEnd('/') }
    return $normalized
  }

  if ($env:FUGU_BUILD_LEGACY -and ($env:FUGU_BUILD_LEGACY.Trim() -eq "1")) {
    return "$localAppData/Temp/fugu-build"
  }

  $realPath = Resolve-FuguRealPath $RepoRoot
  $normalizedReal = $realPath.Replace('\', '/').TrimEnd('/').ToLowerInvariant()

  $sha = [System.Security.Cryptography.SHA256]::Create()
  try {
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($normalizedReal)
    $hashBytes = $sha.ComputeHash($bytes)
  } finally {
    $sha.Dispose()
  }
  $sb = New-Object System.Text.StringBuilder
  foreach ($b in $hashBytes) {
    [void]$sb.Append($b.ToString("x2"))
  }
  $hash8 = $sb.ToString().Substring(0, 8)

  $lastSlash = $normalizedReal.LastIndexOf('/')
  $leaf = if ($lastSlash -ge 0) { $normalizedReal.Substring($lastSlash + 1) } else { $normalizedReal }
  $slug = ($leaf -replace '[^a-zA-Z0-9_-]', '').ToLowerInvariant()
  if ([string]::IsNullOrEmpty($slug)) { $slug = "root" }
  if ($slug.Length -gt 24) { $slug = $slug.Substring(0, 24) }

  return "$localAppData/Temp/fugu-build/$slug-$hash8"
}

function Get-FuguJavaHome {
  param([string]$RepoRoot = "")
  if ([string]::IsNullOrWhiteSpace($RepoRoot)) {
    $RepoRoot = Get-FuguRepoRoot
  }
  $candidates = @()
  if (-not [string]::IsNullOrWhiteSpace($env:FUGU_JAVA_HOME)) {
    $candidates += $env:FUGU_JAVA_HOME.Trim()
  }
  $candidates += "C:\fugu-work\tools\jdk-25"
  $candidates += (Join-Path $RepoRoot "tools\jdk-25")
  if (-not [string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
    $candidates += $env:JAVA_HOME.Trim()
  }
  foreach ($candidate in $candidates) {
    if ([string]::IsNullOrWhiteSpace($candidate)) { continue }
    $javaExe = Join-Path $candidate "bin\java.exe"
    if (Test-Path -LiteralPath $javaExe) {
      return $candidate
    }
  }
  throw "Missing JDK 25 (checked C:\fugu-work\tools\jdk-25 and $(Join-Path $RepoRoot 'tools\jdk-25'))"
}

function Get-FuguGradleUserHome {
  if (-not [string]::IsNullOrWhiteSpace($env:FUGU_GRADLE_USER_HOME)) {
    return $env:FUGU_GRADLE_USER_HOME.Trim()
  }
  if (-not [string]::IsNullOrWhiteSpace($env:GRADLE_USER_HOME)) {
    return $env:GRADLE_USER_HOME.Trim()
  }
  return "C:\gradle-home-fugu"
}

function Test-FuguIsProductionPath {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return $false }
  $full = ConvertTo-FuguFullPath $PathText
  $real = Resolve-FuguRealPath $PathText
  $pieces = @($PathText, $full, $real) + @($full -split "[\\/]") + @($real -split "[\\/]")
  foreach ($piece in $pieces) {
    if ([string]::IsNullOrEmpty($piece)) { continue }
    if ($piece.StartsWith("26.2 - ") -or $piece.Contains("26.2 - ")) {
      return $true
    }
  }
  $needle = [byte[]](0xE3, 0x82, 0xB3, 0xE3, 0x83, 0x94, 0xE3, 0x83, 0xBC)
  foreach ($candidate in @($PathText, $full, $real)) {
    if ([string]::IsNullOrEmpty($candidate)) { continue }
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($candidate)
    if ($bytes.Length -lt $needle.Length) { continue }
    for ($i = 0; $i -le ($bytes.Length - $needle.Length); $i++) {
      $match = $true
      for ($j = 0; $j -lt $needle.Length; $j++) {
        if ($bytes[$i + $j] -ne $needle[$j]) {
          $match = $false
          break
        }
      }
      if ($match) {
        return $true
      }
    }
  }
  return $false
}

function Assert-FuguNotProduction {
  param([string]$PathText)
  if (Test-FuguIsProductionPath $PathText) {
    throw "REFUSAL: production path refused: $PathText"
  }
}

function Get-FuguMainRepoRoot {
  param([string]$RepoRoot = "")
  if ([string]::IsNullOrWhiteSpace($RepoRoot)) {
    $RepoRoot = Get-FuguRepoRoot
  } else {
    $RepoRoot = ConvertTo-FuguFullPath $RepoRoot
  }
  if ($RepoRoot -match '^[A-Za-z]:[\\/]*$') {
    $RepoRoot = $RepoRoot.Substring(0, 2) + '\'
  } else {
    $RepoRoot = $RepoRoot.TrimEnd('\', '/')
  }
  try {
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = "git"
    $psi.Arguments = "-c core.quotepath=false -C `"$RepoRoot`" worktree list --porcelain"
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8
    $psi.StandardErrorEncoding = [System.Text.Encoding]::UTF8
    $proc = [System.Diagnostics.Process]::Start($psi)
    if ($null -eq $proc) { return $RepoRoot }
    try {
      $stdout = $proc.StandardOutput.ReadToEnd()
      $null = $proc.StandardError.ReadToEnd()
      $proc.WaitForExit()
      if ($proc.ExitCode -ne 0 -or [string]::IsNullOrWhiteSpace($stdout)) {
        return $RepoRoot
      }
    } finally {
      $proc.Dispose()
    }
    $firstPath = ""
    $currentPath = ""
    $lines = $stdout -split "`r?`n"
    foreach ($line in $lines) {
      if ([string]::IsNullOrWhiteSpace($line)) {
        $currentPath = ""
        continue
      }
      if ($line.StartsWith("worktree ")) {
        $currentPath = $line.Substring(9).Trim()
        if ([string]::IsNullOrEmpty($firstPath) -and -not [string]::IsNullOrEmpty($currentPath)) {
          $firstPath = $currentPath
        }
      } elseif ($line.Trim() -eq "branch refs/heads/main" -and -not [string]::IsNullOrEmpty($currentPath)) {
        return (ConvertTo-FuguFullPath $currentPath)
      }
    }
    if (-not [string]::IsNullOrEmpty($firstPath)) {
      return (ConvertTo-FuguFullPath $firstPath)
    }
    return $RepoRoot
  } catch {
    return $RepoRoot
  }
}

function Ensure-FuguWorktreeArtifacts {
  param([string]$RepoRoot = "")
  if ([string]::IsNullOrWhiteSpace($RepoRoot)) {
    $RepoRoot = Get-FuguRepoRoot
  } else {
    $RepoRoot = ConvertTo-FuguFullPath $RepoRoot
  }
  if ($RepoRoot -match '^[A-Za-z]:[\\/]*$') {
    $RepoRoot = $RepoRoot.Substring(0, 2) + '\'
  } else {
    $RepoRoot = $RepoRoot.TrimEnd('\', '/')
  }
  $dst = Join-Path $RepoRoot "distribution\artifacts"
  if (Test-Path -LiteralPath $dst) {
    $item = Get-Item -LiteralPath $dst -Force -ErrorAction SilentlyContinue
    $isReparse = $item -and (($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0)
    $hasItems = @(Get-ChildItem -LiteralPath $dst -Force -ErrorAction SilentlyContinue | Select-Object -First 1).Count -gt 0
    if ($isReparse -or $hasItems) {
      return $dst
    }
  }
  $mainRoot = Get-FuguMainRepoRoot $RepoRoot
  if ([string]::IsNullOrWhiteSpace($mainRoot)) { return $dst }
  $realRepo = (Resolve-FuguRealPath $RepoRoot).TrimEnd('\', '/').ToLowerInvariant()
  $realMain = (Resolve-FuguRealPath $mainRoot).TrimEnd('\', '/').ToLowerInvariant()
  if ($realRepo -eq $realMain) {
    return $dst
  }
  $src = Join-Path $mainRoot "distribution\artifacts"
  if (-not (Test-Path -LiteralPath $src)) {
    return $dst
  }
  $srcHasItems = @(Get-ChildItem -LiteralPath $src -Force -ErrorAction SilentlyContinue | Select-Object -First 1).Count -gt 0
  if (-not $srcHasItems) {
    return $dst
  }
  if (Test-Path -LiteralPath $dst) {
    Remove-Item -LiteralPath $dst -Force
  }
  $parentDir = Split-Path -Parent $dst
  if (-not (Test-Path -LiteralPath $parentDir)) {
    New-Item -ItemType Directory -Force -Path $parentDir | Out-Null
  }
  $null = & cmd.exe /c mklink /J $dst $src
  if ($LASTEXITCODE -ne 0) {
    throw "Failed to create artifacts junction: $dst -> $src (exit=$LASTEXITCODE)"
  }
  return $dst
}
