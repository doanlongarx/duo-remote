param(
    [ValidateSet("install", "uninstall", "setcount", "status")]
    [string]$Action = "install",
    [int]$Count = 2
)

$ErrorActionPreference = "Continue"
$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$targetDir = "C:\VirtualDisplayDriver"
$infPath = Join-Path $scriptDir "MttVDD.inf"
$catPath = Join-Path $scriptDir "MttVDD.cat"
$nefcon = Join-Path $scriptDir "nefconw.exe"
$xmlSrc = Join-Path $scriptDir "vdd_settings.xml"
$xmlDest = Join-Path $targetDir "vdd_settings.xml"

function Ensure-VddXml([int]$monCount) {
    New-Item -ItemType Directory -Path $targetDir -Force | Out-Null
    $clamped = [Math]::Max(1, [Math]::Min(8, $monCount))
    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    if (Test-Path $xmlSrc) {
        $content = Get-Content -Raw -Path $xmlSrc
        $content = [regex]::Replace($content, '<count>\d+</count>', "<count>$clamped</count>")
        [System.IO.File]::WriteAllText($xmlDest, $content, $utf8NoBom)
    } elseif (Test-Path $xmlDest) {
        $content = Get-Content -Raw -Path $xmlDest
        $content = [regex]::Replace($content, '<count>\d+</count>', "<count>$clamped</count>")
        [System.IO.File]::WriteAllText($xmlDest, $content, $utf8NoBom)
    }
}

if ($Action -eq "status") {
    $dev = Get-PnpDevice -Class Display -ErrorAction SilentlyContinue | Where-Object {
        $_.InstanceId -like "*MTTVDD*" -or $_.FriendlyName -like "*Virtual Display Driver*"
    } | Select-Object -First 1
    if ($dev) {
        Write-Output "INSTALLED|$($dev.Status)|$($dev.FriendlyName)|$($dev.InstanceId)"
    } else {
        Write-Output "NOT_INSTALLED"
    }
    exit 0
}

if ($Action -eq "setcount") {
    Ensure-VddXml -monCount $Count
    $dev = Get-PnpDevice -Class Display -ErrorAction SilentlyContinue | Where-Object {
        $_.InstanceId -like "*MTTVDD*" -or $_.FriendlyName -like "*Virtual Display Driver*"
    }
    if ($dev) {
        $dev | Disable-PnpDevice -Confirm:$false -ErrorAction SilentlyContinue | Out-Null
        Start-Sleep -Milliseconds 600
        $dev | Enable-PnpDevice -Confirm:$false -ErrorAction SilentlyContinue | Out-Null
    }
    exit 0
}

if ($Action -eq "uninstall") {
    if (Test-Path $nefcon) {
        & $nefcon --remove-device-node --hardware-id "Root\MttVDD" --class-guid "4D36E968-E325-11CE-BFC1-08002BE10318" | Out-Null
        if (Test-Path $infPath) {
            & $nefcon --uninstall-driver --inf-path $infPath | Out-Null
        }
    }
    exit 0
}

# === INSTALL SIGNED VIRTUAL DISPLAY DRIVER (MttVDD) ===
Ensure-VddXml -monCount $Count

# 1. Import signed catalog certificates to TrustedPublisher & Root so Windows installs silently
if (Test-Path $catPath) {
    try {
        $catBytes = [System.IO.File]::ReadAllBytes($catPath)
        $certs = New-Object System.Security.Cryptography.X509Certificates.X509Certificate2Collection
        $certs.Import($catBytes)
        $certTmp = Join-Path $env:TEMP "duo_vdd_certs"
        New-Item -ItemType Directory -Path $certTmp -Force | Out-Null
        foreach ($c in $certs) {
            $cerFile = Join-Path $certTmp "$($c.Thumbprint).cer"
            [System.IO.File]::WriteAllBytes($cerFile, $c.Export([System.Security.Cryptography.X509Certificates.X509ContentType]::Cert))
            Import-Certificate -FilePath $cerFile -CertStoreLocation "Cert:\LocalMachine\TrustedPublisher" -ErrorAction SilentlyContinue | Out-Null
            Import-Certificate -FilePath $cerFile -CertStoreLocation "Cert:\LocalMachine\Root" -ErrorAction SilentlyContinue | Out-Null
        }
        Remove-Item -Path $certTmp -Recurse -Force -ErrorAction SilentlyContinue
    } catch {}
}

# 2. Check if already installed; if not, install Root\MttVDD device node + driver via nefconw
$existing = Get-PnpDevice -Class Display -ErrorAction SilentlyContinue | Where-Object {
    $_.InstanceId -like "*MTTVDD*" -or $_.FriendlyName -like "*Virtual Display Driver*"
} | Select-Object -First 1

if ($existing) {
    if ($existing.Status -ne "OK") {
        $existing | Enable-PnpDevice -Confirm:$false -ErrorAction SilentlyContinue | Out-Null
    }
} else {
    Push-Location $scriptDir
    & $nefcon install $infPath "Root\MttVDD"
    Pop-Location
}

Start-Sleep -Seconds 2
exit 0
