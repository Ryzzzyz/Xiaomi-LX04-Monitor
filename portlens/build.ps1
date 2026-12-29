param([string]$ZigExe)
$ErrorActionPreference = 'Stop'
if (!$ZigExe) {
    $ZigExe = Join-Path $PSScriptRoot '..\..\PORTLENS\.zig\ziglang\zig.exe'
    if (!(Test-Path -LiteralPath $ZigExe)) { $ZigExe = (Get-Command zig.exe).Source }
}
$ZigExe = (Resolve-Path -LiteralPath $ZigExe).Path
$oldCache = $env:ZIG_GLOBAL_CACHE_DIR
Push-Location -LiteralPath $PSScriptRoot
try {
    $env:ZIG_GLOBAL_CACHE_DIR = Join-Path $PSScriptRoot '.cache'
    & $ZigExe c++ -std=c++17 -O2 -s -DUNICODE -D_UNICODE -DNOMINMAX scan.cpp usb.cpp battery.cpp -lsetupapi -lhid -lole32 -luser32 -luuid -lcfgmgr32 -o scan.exe
    if ($LASTEXITCODE -ne 0) { throw "Zig build failed ($LASTEXITCODE)" }
} finally {
    Pop-Location
    $env:ZIG_GLOBAL_CACHE_DIR = $oldCache
}
