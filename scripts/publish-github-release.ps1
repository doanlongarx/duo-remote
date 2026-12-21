param(
    [string]$Version = "",
    [ValidateSet("", "patch", "minor", "major")]
    [string]$Bump = "",
    [string]$Notes = "",
    [switch]$SkipBuild,
    [switch]$SkipWindowsBuild,
    [switch]$SkipAndroidBuild,
    [switch]$SkipRelease,
    [switch]$PortableOnly
)

$ErrorActionPreference = "Continue"

$Root = Split-Path -Parent $PSScriptRoot
$WinDir = Join-Path $Root "windows-app"
$AndDir = Join-Path $Root "android-app"
$PkgJsonPath = Join-Path $WinDir "package.json"
$WinUpdaterPath = Join-Path $WinDir "electron\updater.ts"
$WinMainPath = Join-Path $WinDir "electron\main.ts"
$GradlePath = Join-Path $AndDir "app\build.gradle.kts"
$AndUpdaterPath = Join-Path $AndDir "app\src\main\java\com\duo\remote\core\AppUpdater.kt"

function Read-CurrentVersion {
    $pkg = [System.IO.File]::ReadAllText($PkgJsonPath, [System.Text.UTF8Encoding]::new($false)) | ConvertFrom-Json
    return [string]$pkg.version
}

function Bump-SemVer([string]$cur, [string]$mode) {
    $parts = ($cur -replace '^v', '').Split('.') | ForEach-Object { [int]$_ }
    while ($parts.Count -lt 3) { $parts += 0 }
    switch ($mode) {
        "major" { return "$($parts[0] + 1).0.0" }
        "minor" { return "$($parts[0]).$($parts[1] + 1).0" }
        "patch" { return "$($parts[0]).$($parts[1]).$($parts[2] + 1)" }
        default { return $cur }
    }
}

function Update-VersionFiles([string]$newVer) {
    Write-Host "[DUO Release] Updating version strings to $newVer..." -ForegroundColor Cyan
    $utf8NoBom = [System.Text.UTF8Encoding]::new($false)

    # 1. windows-app/package.json
    $pkgRaw = [System.IO.File]::ReadAllText($PkgJsonPath, $utf8NoBom)
    $pkgUpdated = [regex]::Replace($pkgRaw, '("version"\s*:\s*")[^"]+(")', "`${1}$newVer`${2}", 1)
    [System.IO.File]::WriteAllText($PkgJsonPath, $pkgUpdated, $utf8NoBom)

    # 2. windows-app/electron/updater.ts
    $updRaw = [System.IO.File]::ReadAllText($WinUpdaterPath, $utf8NoBom)
    $updUpdated = [regex]::Replace($updRaw, "(export const APP_VERSION = ')[^']+(')", "`${1}$newVer`${2}")
    [System.IO.File]::WriteAllText($WinUpdaterPath, $updUpdated, $utf8NoBom)

    # 3. windows-app/electron/main.ts (log banners)
    if (Test-Path $WinMainPath) {
        $mainRaw = [System.IO.File]::ReadAllText($WinMainPath, $utf8NoBom)
        $mainUpdated = [regex]::Replace($mainRaw, '(DUO (?:Windows )?v)\d+\.\d+\.\d+', "`${1}$newVer")
        [System.IO.File]::WriteAllText($WinMainPath, $mainUpdated, $utf8NoBom)
    }

    # 4. android-app/app/build.gradle.kts (versionName + increment versionCode)
    $grRaw = [System.IO.File]::ReadAllText($GradlePath, $utf8NoBom)
    $vcMatch = [regex]::Match($grRaw, 'versionCode\s*=\s*(\d+)')
    if ($vcMatch.Success) {
        $nextCode = ([int]$vcMatch.Groups[1].Value) + 1
        $grRaw = [regex]::Replace($grRaw, 'versionCode\s*=\s*\d+', "versionCode = $nextCode", 1)
    }
    $grRaw = [regex]::Replace($grRaw, 'versionName\s*=\s*"[^"]+"', "versionName = `"$newVer`"", 1)
    [System.IO.File]::WriteAllText($GradlePath, $grRaw, $utf8NoBom)

    # 5. android-app/.../AppUpdater.kt
    $andUpdRaw = [System.IO.File]::ReadAllText($AndUpdaterPath, $utf8NoBom)
    $andUpdUpdated = [regex]::Replace($andUpdRaw, '(const val CURRENT_VERSION = ")[^"]+(")', "`${1}$newVer`${2}")
    [System.IO.File]::WriteAllText($AndUpdaterPath, $andUpdUpdated, $utf8NoBom)
}

Set-Location $Root

$CurrentVer = Read-CurrentVersion
if (-not [string]::IsNullOrWhiteSpace($Version)) {
    $TargetVer = $Version.TrimStart('v', 'V')
} elseif (-not [string]::IsNullOrWhiteSpace($Bump)) {
    $TargetVer = Bump-SemVer $CurrentVer $Bump
} else {
    $TargetVer = $CurrentVer
}

$TagName = "v$TargetVer"
$Branch = (git rev-parse --abbrev-ref HEAD).Trim()
Write-Host "[DUO Release] Branch: $Branch | Current: $CurrentVer -> Target: $TargetVer ($TagName)" -ForegroundColor Green

if ($TargetVer -ne $CurrentVer) {
    Update-VersionFiles $TargetVer
}

$OutDirName = "release-$TagName"
$WinOutDir = Join-Path $WinDir $OutDirName

if (-not $SkipBuild) {
    if (-not $SkipWindowsBuild) {
        Write-Host "[DUO Release] Building Windows app ($TargetVer)..." -ForegroundColor Cyan
        Set-Location $WinDir
        npm run build
        if ($LASTEXITCODE -ne 0) { throw "Windows tsc/vite build failed" }

        if ($PortableOnly) {
            npx electron-builder --win portable --x64 "-c.npmRebuild=false" "-c.directories.output=$OutDirName"
        } else {
            npx electron-builder --win --x64 "-c.npmRebuild=false" "-c.directories.output=$OutDirName"
        }
        if ($LASTEXITCODE -ne 0) { throw "Windows electron-builder failed" }
    }

    if (-not $SkipAndroidBuild) {
        Write-Host "[DUO Release] Building Android APK ($TargetVer)..." -ForegroundColor Cyan
        Set-Location $AndDir
        if (Test-Path (Join-Path $AndDir "app\build")) {
            cmd /c "attrib -R /S /D `"$AndDir\app\build\*`"" 2>$null | Out-Null
        }
        .\gradlew.bat testDebugUnitTest assembleDebug --no-daemon
        if ($LASTEXITCODE -ne 0) {
            Write-Host "[DUO Release] Retrying Android Gradle build after stopping daemons..." -ForegroundColor Yellow
            .\gradlew.bat --stop | Out-Null
            Start-Sleep -Seconds 2
            if (Test-Path (Join-Path $AndDir "app\build")) {
                cmd /c "attrib -R /S /D `"$AndDir\app\build\*`"" 2>$null | Out-Null
            }
            .\gradlew.bat testDebugUnitTest assembleDebug --no-daemon
        }
        if ($LASTEXITCODE -ne 0) { throw "Android Gradle build/test failed" }
    }
}

Set-Location $Root

# Stage and commit version bump or pending tracked updates if needed
$dirty = git status --porcelain
if ($dirty) {
    git add windows-app/package.json windows-app/electron/updater.ts windows-app/electron/main.ts android-app/app/build.gradle.kts android-app/app/src/main/java/com/duo/remote/core/AppUpdater.kt scripts/publish-github-release.ps1 2>$null
    $staged = git diff --cached --name-only
    if ($staged) {
        $env:DUO_SKIP_AUTO_PUSH = "1"
        git commit -m "chore(release): bump DUO to $TagName"
        $commitExit = $LASTEXITCODE
        Remove-Item Env:DUO_SKIP_AUTO_PUSH -ErrorAction SilentlyContinue
        if ($commitExit -ne 0) { throw "Git commit failed" }
    }
}

Write-Host "[DUO Release] Pushing branch '$Branch' to origin..." -ForegroundColor Cyan
git push -u origin $Branch
if ($LASTEXITCODE -ne 0) { throw "git push branch failed" }

if ($SkipRelease) {
    Write-Host "[DUO Release] Done (SkipRelease set)." -ForegroundColor Green
    exit 0
}

# Create or update tag pointing at HEAD
git tag -f $TagName HEAD
git push -f origin "refs/tags/$TagName"
if ($LASTEXITCODE -ne 0) { throw "git push tag failed" }

# Collect release assets
$Assets = @()
$StageDir = Join-Path $env:TEMP "duo-release-assets-$TagName"
New-Item -ItemType Directory -Force -Path $StageDir | Out-Null

$ApkSource = Join-Path $AndDir "app\build\outputs\apk\debug\app-debug.apk"
if (Test-Path $ApkSource) {
    $ApkNamed = Join-Path $StageDir "DUO-$TagName.apk"
    Copy-Item -Force $ApkSource $ApkNamed
    $Assets += $ApkNamed
}

$SetupExe = Join-Path $WinOutDir "DUO-Setup-$TargetVer.exe"
if (Test-Path $SetupExe) { $Assets += $SetupExe }

$PortableExe = Join-Path $WinOutDir "DUO-Portable-$TargetVer.exe"
if (Test-Path $PortableExe) { $Assets += $PortableExe }

# Build release notes from recent commits if none provided
if ([string]::IsNullOrWhiteSpace($Notes)) {
    $recentCommits = (git log --oneline -n 10) -join "`n- "
    $Notes = "## DUO $TagName`n`n### Thay doi gan nhat`n- $recentCommits"
}

$ghCmd = Get-Command gh -ErrorAction SilentlyContinue
if (-not $ghCmd) {
    throw "GitHub CLI (gh) not found. Install gh or upload assets manually."
}

Write-Host "[DUO Release] Publishing GitHub Release $TagName with $($Assets.Count) asset(s)..." -ForegroundColor Cyan
$exists = $true
& gh release view $TagName 2>$null | Out-Null
if ($LASTEXITCODE -ne 0) { $exists = $false }

if ($exists) {
    & gh release edit $TagName --title "DUO $TagName" --notes $Notes --latest
    if ($Assets.Count -gt 0) {
        & gh release upload $TagName @Assets --clobber
    }
} else {
    $createArgs = @("release", "create", $TagName, "--target", $Branch, "--title", "DUO $TagName", "--notes", $Notes, "--latest")
    if ($Assets.Count -gt 0) { $createArgs += $Assets }
    & gh @createArgs
}

if ($LASTEXITCODE -ne 0) { throw "GitHub Release publish failed" }

$url = (& gh release view $TagName --json url -q .url)
Write-Host "[DUO Release] Published successfully: $url" -ForegroundColor Green
