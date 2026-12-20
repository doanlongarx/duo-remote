$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$repoRoot = Split-Path -Parent $root

$env:Path = "D:\DevTools\go\bin;$env:USERPROFILE\go\bin;D:\DevTools\llvm-mingw\bin;" + $env:Path
$env:ANDROID_HOME = "C:\Users\ADMIN\AppData\Local\Android\Sdk"
$env:ANDROID_NDK_HOME = "C:\Users\ADMIN\AppData\Local\Android\Sdk\ndk\27.2.12479018"
if (Test-Path "D:\DevTools\jdk-21") {
    $env:JAVA_HOME = "D:\DevTools\jdk-21"
    $env:Path = "D:\DevTools\jdk-21\bin;" + $env:Path
}

Set-Location $root

Write-Output "=== 1. Go Unit Tests ==="
go test -v -count=1 ./...
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Output "=== 2. Build Windows DLL (c-shared) & Watchdog Stub ==="
$winOut = Join-Path $root "dist\windows"
New-Item -ItemType Directory -Force $winOut | Out-Null
$env:CGO_ENABLED = "1"
$env:GOOS = "windows"
$env:GOARCH = "amd64"
$env:CC = "D:\DevTools\llvm-mingw\bin\gcc.exe"
go build -buildmode=c-shared -o (Join-Path $winOut "duo_bonding.dll") ./cmd/winffi
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
$env:CGO_ENABLED = "0"
go build -o (Join-Path $winOut "duo-watchdog.exe") ./cmd/watchdog
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Output "=== 3. Build Android AAR via gomobile (arm64, arm, API 26) ==="
$andLibs = Join-Path $repoRoot "android-app\app\libs"
New-Item -ItemType Directory -Force $andLibs | Out-Null
gomobile bind -v "-target=android/arm64,android/arm" -androidapi 26 -o (Join-Path $andLibs "duo_bonding.aar") ./mobile
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
Write-Output "=== Core Build Complete ==="
