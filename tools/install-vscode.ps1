# Install VS Code (user scope, no admin) and a small frontend extension set.
# Safe to re-run: skips download if a valid setup already exists.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$out = Join-Path $env:TEMP 'vscode-setup-x64.exe'
$url = 'https://update.code.visualstudio.com/latest/win32-x64-user/stable'

# Candidate proxies: direct first, then common local proxy ports.
$proxyList = @('__DIRECT__', 'http://127.0.0.1:7897', 'http://127.0.0.1:10809', 'http://127.0.0.1:10808', 'http://127.0.0.1:1080')

function Test-IsVsCodeSetup {
    param([string]$Path)
    if (-not (Test-Path $Path)) { return $false }
    if ((Get-Item $Path).Length -lt 30MB) { return $false }
    $sig = Get-AuthenticodeSignature $Path
    if ($sig.Status -ne 'Valid') { Write-Host "  signature status: $($sig.Status)"; return $false }
    if ($sig.SignerCertificate.Subject -notmatch 'Microsoft Corporation') {
        Write-Host "  unexpected signer: $($sig.SignerCertificate.Subject)"; return $false
    }
    Write-Host "  signature OK: $($sig.SignerCertificate.Subject)"
    return $true
}

$usedProxy = $null

if (Test-IsVsCodeSetup $out) {
    Write-Host "Reusing existing setup package: $out"
}
else {
    $ok = $false
    foreach ($p in $proxyList) {
        try {
            Remove-Item $out -ErrorAction SilentlyContinue
            Write-Host "Downloading via $p ..."
            if ($p -eq '__DIRECT__') {
                Invoke-WebRequest -Uri $url -OutFile $out -UseBasicParsing -TimeoutSec 180
            }
            else {
                Invoke-WebRequest -Uri $url -OutFile $out -UseBasicParsing -Proxy $p -TimeoutSec 180
            }
            if (Test-IsVsCodeSetup $out) { $usedProxy = $p; $ok = $true; break }
            Write-Host "  downloaded file failed verification, retrying"
        }
        catch {
            Write-Host "  failed: $($_.Exception.Message)"
        }
    }
    if (-not $ok) { throw "Could not download a verified VS Code installer from any route." }
    Write-Host "Downloaded OK via $usedProxy ($([math]::Round((Get-Item $out).Length/1MB,1)) MB)"
}

# --- install ---
$installerArgs = @(
    '/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', '/NOCANCEL',
    '/MERGETASKS=!runcode,addcontextmenufiles,addcontextmenufolders,associatewithfiles,addtopath',
    "/LOG=$env:TEMP\vscode-install.log"
)
Write-Host "Running installer ..."
$proc = Start-Process -FilePath $out -ArgumentList $installerArgs -Wait -PassThru
Write-Host "Installer exit code: $($proc.ExitCode)"

$codeExe = Join-Path $env:LOCALAPPDATA 'Programs\Microsoft VS Code\Code.exe'
if (-not (Test-Path $codeExe)) {
    $alt = Join-Path ${env:ProgramFiles} 'Microsoft VS Code\Code.exe'
    if (Test-Path $alt) { $codeExe = $alt } else { throw "Code.exe not found after install (see $env:TEMP\vscode-install.log)" }
}
Write-Host "Installed at: $codeExe"
& $codeExe --version

# --- extensions (non-fatal) ---
$codeCmd = Join-Path $env:LOCALAPPDATA 'Programs\Microsoft VS Code\bin\code.cmd'
if (-not (Test-Path $codeCmd)) { Write-Host "code.cmd missing, skipping extensions"; return }

if ($usedProxy -and $usedProxy -ne '__DIRECT__') {
    $env:HTTP_PROXY = $usedProxy
    $env:HTTPS_PROXY = $usedProxy
}

$exts = @(
    'Vue.volar',
    'dbaeumer.vscode-eslint',
    'esbenp.prettier-vscode',
    'christian-kohler.path-intellisense',
    'formulahendry.auto-rename-tag',
    'dsznajder.es7-react-js-snippets'
)
foreach ($e in $exts) {
    try {
        Write-Host "Installing extension $e ..."
        & $codeCmd '--install-extension' $e '--force' 2>&1 | Out-String -Width 200 | Write-Host
    }
    catch { Write-Host "  extension $e failed: $($_.Exception.Message)" }
}

Write-Host "=== installed extensions ==="
try { & $codeCmd '--list-extensions' 2>&1 | Out-String | Write-Host } catch { }
