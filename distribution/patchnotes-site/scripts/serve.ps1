#Requires -Version 5.1
<#
.SYNOPSIS
  Static file server for Fugu patch notes site (CGNAT-safe local bind).
#>
param(
  [int]$Port = 8780,
  [string]$Root = (Split-Path -Parent $PSScriptRoot)
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path $Root).Path

$mime = @{
  ".html"   = "text/html; charset=utf-8"
  ".css"    = "text/css; charset=utf-8"
  ".js"     = "application/javascript; charset=utf-8"
  ".json"   = "application/json; charset=utf-8"
  ".svg"    = "image/svg+xml"
  ".png"    = "image/png"
  ".ico"    = "image/x-icon"
  ".txt"    = "text/plain; charset=utf-8"
  ".zip"    = "application/zip"
  ".mrpack" = "application/zip"
}

function Get-ContentType([string]$path) {
  $ext = [System.IO.Path]::GetExtension($path).ToLowerInvariant()
  if ($mime.ContainsKey($ext)) { return $mime[$ext] }
  return "application/octet-stream"
}

function Send-Response($ctx, [int]$code, [string]$body, [string]$type) {
  $bytes = [System.Text.Encoding]::UTF8.GetBytes($body)
  $ctx.Response.StatusCode = $code
  $ctx.Response.ContentType = $type
  $ctx.Response.ContentLength64 = $bytes.Length
  if ($ctx.Request.HttpMethod -ne "HEAD") {
    $ctx.Response.OutputStream.Write($bytes, 0, $bytes.Length)
  }
  $ctx.Response.OutputStream.Close()
}

function Send-File($ctx, [string]$filePath) {
  if (-not (Test-Path -LiteralPath $filePath)) {
    Send-Response $ctx 404 "Not Found" "text/plain; charset=utf-8"
    return
  }
  $bytes = [System.IO.File]::ReadAllBytes($filePath)
  $ctx.Response.StatusCode = 200
  $ctx.Response.ContentType = Get-ContentType $filePath
  $ctx.Response.ContentLength64 = $bytes.Length
  $name = [IO.Path]::GetFileName($filePath)
  $ext = [IO.Path]::GetExtension($filePath).ToLowerInvariant()
  if ($name -eq "latest.json" -or $name -eq "data.json" -or $ext -eq ".html" -or $ext -eq ".css" -or $ext -eq ".js") {
    $ctx.Response.Headers.Add("Cache-Control", "no-store")
  }
  if ($ext -eq ".zip" -or $ext -eq ".mrpack") {
    $ctx.Response.Headers.Add("Content-Disposition", "attachment; filename=`"$name`"")
  }
  $ctx.Response.Headers.Add("Access-Control-Allow-Origin", "*")
  if ($ctx.Request.HttpMethod -ne "HEAD") {
    $ctx.Response.OutputStream.Write($bytes, 0, $bytes.Length)
  }
  $ctx.Response.OutputStream.Close()
}

$listener = New-Object System.Net.HttpListener
$prefix = "http://127.0.0.1:$Port/"
$listener.Prefixes.Add($prefix)
$listener.Start()

Write-Host "Patch notes site: $prefix"
Write-Host "Root: $Root"
Write-Host "Press Ctrl+C to stop."

try {
  while ($listener.IsListening) {
    $ctx = $listener.GetContext()
    $raw = $ctx.Request.Url.LocalPath.TrimStart("/")
    if ([string]::IsNullOrWhiteSpace($raw)) { $raw = "index.html" }
    $candidate = Join-Path $Root ($raw -replace "/", [IO.Path]::DirectorySeparatorChar)
    $full = [IO.Path]::GetFullPath($candidate)
    if (-not $full.StartsWith($Root, [StringComparison]::OrdinalIgnoreCase)) {
      Send-Response $ctx 403 "Forbidden" "text/plain; charset=utf-8"
      continue
    }
    if (Test-Path -LiteralPath $full -PathType Container) {
      if (-not $ctx.Request.Url.LocalPath.EndsWith("/")) {
        $location = $ctx.Request.Url.LocalPath + "/" + $ctx.Request.Url.Query
        $ctx.Response.StatusCode = 301
        $ctx.Response.RedirectLocation = $location
        $ctx.Response.ContentLength64 = 0
        $ctx.Response.OutputStream.Close()
        continue
      }
      $full = Join-Path $full "index.html"
    }
    Send-File $ctx $full
  }
}
finally {
  $listener.Stop()
  $listener.Close()
}
