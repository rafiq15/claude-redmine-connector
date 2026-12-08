<#
.SYNOPSIS
  One-step setup of the Redmine MCP server for Claude Desktop (Windows).

.DESCRIPTION
  Asks for YOUR OWN Redmine API key, checks Java 21+, builds the JAR if needed, verifies the key
  against Redmine, and adds/updates the "redmine" entry in claude_desktop_config.json
  (other servers in that file are kept; a backup is made first).

  Run from the project folder:
      powershell -ExecutionPolicy Bypass -File .\setup.ps1

.PARAMETER ApiKey          Your Redmine API key. If omitted you are asked (input is hidden).
.PARAMETER RedmineUrl      Redmine base URL.
.PARAMETER EnableWrite     Allow create/update/comment/delete tools (default: read-only).
.PARAMETER Rebuild         Force a rebuild of the JAR.
.PARAMETER SkipValidation  Do not test the key against Redmine.
.PARAMETER JavaPath        Full path to a Java 21+ java.exe (if the one on PATH is older).
.PARAMETER JarPath         Path to redmine-mcp-server-1.0.0.jar (default: next to this script, or .\target).
.PARAMETER ConfigPath    Override the Claude Desktop config file location.
#>
[CmdletBinding()]
param(
    [string]$ApiKey,
    [string]$RedmineUrl = "https://redmine.bjitgroup.com/redmine",
    [switch]$EnableWrite,
    [switch]$Rebuild,
    [switch]$SkipValidation,
    [string]$JavaPath,
    [string]$JarPath,
    [string]$ConfigPath = (Join-Path $env:APPDATA "Claude\claude_desktop_config.json")
)

$ErrorActionPreference = "Stop"
$ProjectDir = $PSScriptRoot
$JarName = "redmine-mcp-server-1.0.0.jar"
if (-not $JarPath) {
    # JAR-only distribution: JAR sits next to this script. Source checkout: target\ folder.
    $JarPath = Join-Path $ProjectDir $JarName
    if (-not (Test-Path $JarPath)) { $JarPath = Join-Path $ProjectDir "target\$JarName" }
}

function Step($msg) { Write-Host "`n== $msg" -ForegroundColor Cyan }
function Fail($msg) { Write-Host "ERROR: $msg" -ForegroundColor Red; exit 1 }

# ---- 1. Java 21+ ----
Step "Checking Java"
if ($JavaPath) {
    if (-not (Test-Path $JavaPath)) { Fail "JavaPath not found: $JavaPath" }
    $javaExe = (Resolve-Path $JavaPath).Path
} else {
    $javaCmd = Get-Command java -ErrorAction SilentlyContinue
    if (-not $javaCmd) {
        Fail "Java not found on PATH. Install JDK 21 (https://adoptium.net/, tick 'Add to PATH'), open a NEW PowerShell, and re-run (or pass -JavaPath)."
    }
    $javaExe = $javaCmd.Source
}
$verText = (cmd /c "`"$javaExe`" -version 2>&1") -join "`n"
if ($verText -notmatch 'version "(\d+)(?:\.(\d+))?') { Fail "Could not read the Java version from: $verText" }
$javaMajor = [int]$Matches[1]
if ($javaMajor -eq 1 -and $Matches[2]) { $javaMajor = [int]$Matches[2] }   # old style 1.8 -> 8
if ($javaMajor -lt 21) {
    Fail "Java $javaMajor found at $javaExe, but Java 21 or newer is required. Install JDK 21 or pass -JavaPath 'C:\path\to\jdk-21\bin\java.exe'."
}
Write-Host "Java $javaMajor OK ($javaExe)"

# ---- 2. JAR ----
Step "Checking the server JAR"
$canBuild = Test-Path (Join-Path $ProjectDir "mvnw.cmd")
if (-not (Test-Path $JarPath) -and -not $canBuild) {
    Fail "JAR not found. Put $JarName in the same folder as setup.ps1 (or pass -JarPath 'C:\path\$JarName')."
}
if ($canBuild -and ($Rebuild -or -not (Test-Path $JarPath))) {
    Write-Host "Building (first build downloads Maven and dependencies, needs internet)..."
    Push-Location $ProjectDir
    try {
        & (Join-Path $ProjectDir "mvnw.cmd") clean package -DskipTests
        if ($LASTEXITCODE -ne 0) { Fail "Build failed (exit code $LASTEXITCODE). See the output above." }
    } finally { Pop-Location }
    if (-not (Test-Path $JarPath)) { Fail "Build finished but $JarPath was not created." }
}
$JarPath = (Resolve-Path $JarPath).Path
Write-Host "JAR: $JarPath (keep it at this location; Claude Desktop runs it from here)"

# ---- 3. API key ----
Step "Redmine API key"
$RedmineUrl = $RedmineUrl.Trim().TrimEnd('/')
if ([string]::IsNullOrWhiteSpace($ApiKey)) {
    Write-Host "Redmine -> My account -> API access key -> Show. Use YOUR OWN key; do not share it."
    $secure = Read-Host "Paste your Redmine API key (hidden)" -AsSecureString
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { $ApiKey = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
}
$ApiKey = "$ApiKey".Trim()
if ($ApiKey -eq "") { Fail "No API key given." }
if ($ApiKey -notmatch '^[0-9a-fA-F]{40}$') {
    Write-Host "Note: Redmine keys are normally 40 hex characters; yours looks different." -ForegroundColor Yellow
}

if (-not $SkipValidation) {
    Write-Host "Testing the key against $RedmineUrl ..."
    try {
        $me = Invoke-RestMethod -Uri "$RedmineUrl/users/current.json" -Headers @{ "X-Redmine-API-Key" = $ApiKey } -TimeoutSec 20
        Write-Host "Key OK. Logged in as: $($me.user.firstname) $($me.user.lastname) ($($me.user.login))" -ForegroundColor Green
    } catch {
        Write-Host "Could not validate the key: $($_.Exception.Message)" -ForegroundColor Yellow
        Write-Host "Check VPN/network, the URL, that Redmine's REST API is enabled, and the key itself."
        $answer = Read-Host "Continue anyway? (y/N)"
        if ($answer -notmatch '^[yY]') { Fail "Aborted. Nothing was changed." }
    }
}

# ---- 4. Claude Desktop config ----
Step "Updating Claude Desktop config"
$configDir = Split-Path $ConfigPath -Parent
if (-not (Test-Path $configDir)) { New-Item -ItemType Directory -Path $configDir -Force | Out-Null }

$config = $null
if (Test-Path $ConfigPath) {
    $raw = Get-Content $ConfigPath -Raw -Encoding UTF8
    if (-not [string]::IsNullOrWhiteSpace($raw)) {
        try { $config = $raw | ConvertFrom-Json }
        catch { Fail "$ConfigPath is not valid JSON, so it was left untouched. Fix it (or rename it) and re-run." }
    }
    $backup = "$ConfigPath.bak-" + (Get-Date -Format "yyyyMMdd-HHmmss")
    Copy-Item $ConfigPath $backup
    Write-Host "Backup: $backup"
}
if ($null -eq $config) { $config = [pscustomobject]@{} }
if (-not ($config.PSObject.Properties.Name -contains "mcpServers") -or $null -eq $config.mcpServers) {
    $config | Add-Member -NotePropertyName mcpServers -NotePropertyValue ([pscustomobject]@{}) -Force
}

$writeFlag = "false"
if ($EnableWrite) { $writeFlag = "true" }
$entry = [pscustomobject]@{
    command = $javaExe
    args    = @("-jar", ($JarPath -replace '\\', '/'))
    env     = [pscustomobject]@{
        REDMINE_URL           = $RedmineUrl
        REDMINE_API_KEY       = $ApiKey
        REDMINE_WRITE_ENABLED = $writeFlag
    }
}
$config.mcpServers | Add-Member -NotePropertyName redmine -NotePropertyValue $entry -Force

$json = $config | ConvertTo-Json -Depth 20
[IO.File]::WriteAllText($ConfigPath, $json, (New-Object Text.UTF8Encoding($false)))
Write-Host "Saved: $ConfigPath"

# ---- 5. Done ----
Step "Done"
if ($EnableWrite) {
    Write-Host "Mode: WRITE ENABLED. Never choose 'Always allow' for the write tools in Claude Desktop." -ForegroundColor Yellow
} else {
    Write-Host "Mode: read-only (re-run with -EnableWrite to allow edits)."
}
Write-Host @"

Next:
  1. Fully QUIT Claude Desktop (system tray icon -> Quit), then start it again.
  2. In a new chat, ask: "List my Redmine projects."

Your API key is stored only in $ConfigPath on this PC. Keep that file private.
"@
