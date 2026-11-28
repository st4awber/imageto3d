param(
  [Parameter(Mandatory=$true)][string]$Apk,
  [int]$MinAlign = 16384
)

# 检查 APK 内所有 arm64 native 库的 ELF PT_LOAD 段对齐，
# Android 15+ 要求 16 KB page size 兼容（p_align >= 16384）。

Add-Type -AssemblyName System.IO.Compression.FileSystem
if (-not (Test-Path $Apk)) { Write-Host "APK not found: $Apk"; exit 1 }

$tmp = Join-Path $env:TEMP ("elfalign_" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $tmp | Out-Null

$z = [IO.Compression.ZipFile]::OpenRead((Resolve-Path $Apk))
$libs = $z.Entries | Where-Object { $_.FullName -like "lib/*/*.so" }
if (-not $libs) { Write-Host "No native libs found"; $z.Dispose(); exit 0 }
foreach ($e in $libs) {
  $out = Join-Path $tmp ([IO.Path]::GetFileName($e.FullName))
  [IO.Compression.ZipFileExtensions]::ExtractToFile($e, $out, $true)
}
$z.Dispose()

$failed = 0
Get-ChildItem $tmp -Filter *.so | Sort-Object Name | ForEach-Object {
  $b = [IO.File]::ReadAllBytes($_.FullName)
  if ($b.Length -lt 64 -or $b[0] -ne 0x7F) { Write-Host ("SKIP " + $_.Name + " (not ELF)"); return }
  $is64 = $b[4] -eq 2
  if ($is64) {
    $phoff = [BitConverter]::ToUInt64($b, 0x20)
    $esz = [BitConverter]::ToUInt16($b, 0x36)
    $n = [BitConverter]::ToUInt16($b, 0x38)
    $alignOffset = 48
  } else {
    $phoff = [BitConverter]::ToUInt32($b, 0x1C)
    $esz = [BitConverter]::ToUInt16($b, 0x2A)
    $n = [BitConverter]::ToUInt16($b, 0x2C)
    $alignOffset = 28
  }
  $bad = @()
  for ($i = 0; $i -lt $n; $i++) {
    $off = [int]$phoff + ($i * $esz)
    if ($off + $esz -gt $b.Length) { break }
    $type = [BitConverter]::ToUInt32($b, $off)
    if ($type -ne 1) { continue }   # PT_LOAD only
    if ($is64) { $al = [BitConverter]::ToUInt64($b, $off + $alignOffset) }
    else { $al = [BitConverter]::ToUInt32($b, $off + $alignOffset) }
    if ($al -lt $MinAlign) { $bad += $al }
  }
  if ($bad.Count -gt 0) {
    Write-Host ("BAD  " + $_.Name + "  PT_LOAD aligns=" + ($bad -join ","))
    $script:failed++
  } else {
    Write-Host ("OK   " + $_.Name)
  }
}

Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue

if ($failed -gt 0) {
  Write-Host ""
  Write-Host ("FAILED: $failed library(ies) not aligned to $MinAlign bytes")
  Write-Host "Android 15+ requires 16 KB page size support: https://developer.android.com/16kb-page-size"
  exit 1
}
Write-Host ""
Write-Host "PASSED: all native libs aligned to $MinAlign bytes"
exit 0