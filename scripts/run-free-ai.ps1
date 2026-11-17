# Start free-ai with environment variables loaded from the repo-root .env.
#
# Why this exists: free-ai reads AI_API_KEY from the process environment, and
# Spring Boot does not read .env. Starting it by hand without the key yields a
# service that boots fine but reports enabled=false, and every generation fails
# with "1200: AI service is not configured with a key".
#
# Usage:
#   .\scripts\run-free-ai.ps1                 # foreground
#   .\scripts\run-free-ai.ps1 -Background     # background + wait until enabled=true
#   .\scripts\run-free-ai.ps1 -Restart        # kill whatever holds the port first
#
# Prereq: mvn -pl free-ai -am -DskipTests compile, and free-ai/target/cp.txt exists.

[CmdletBinding()]
param(
    [switch]$Background,
    [switch]$Restart,
    [int]$Port = 8083,
    [int]$HealthTimeoutSeconds = 120
)

$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$envFile = Join-Path $repo '.env'
$aiDir = Join-Path $repo 'free-ai'

if (-not (Test-Path $envFile)) {
    throw "missing $envFile (see .env.example)"
}

# .env -> current process environment only; never written back.
$loaded = 0
$quoteDouble = [char]34
$quoteSingle = [char]39
Get-Content $envFile -Encoding UTF8 | ForEach-Object {
    $line = $_.Trim()
    if (-not $line) { return }
    if ($line.StartsWith('#')) { return }
    $idx = $line.IndexOf('=')
    if ($idx -lt 1) { return }
    $name = $line.Substring(0, $idx).Trim()
    $value = $line.Substring($idx + 1).Trim()
    $value = $value.Trim($quoteDouble).Trim($quoteSingle)
    if ($name -match '^[A-Za-z_][A-Za-z0-9_]*$') {
        Set-Item -Path ("Env:" + $name) -Value $value
        $loaded++
    }
}
Write-Host ("loaded {0} vars from .env" -f $loaded)

if (-not $env:AI_API_KEY) {
    Write-Host "AI_API_KEY not in env; falling back to the dev default in application.yml / Nacos"
}

if ($Restart) {
    $conn = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue |
        Select-Object -First 1
    if ($conn) {
        Write-Host ("stopping pid {0} on :{1}" -f $conn.OwningProcess, $Port)
        Stop-Process -Id $conn.OwningProcess -Force -ErrorAction SilentlyContinue
        Start-Sleep -Seconds 3
    }
}

$jar = Join-Path $aiDir 'target\free-ai-0.0.1-SNAPSHOT.jar'
$classpathFile = Join-Path $aiDir 'target\cp.txt'
if (-not (Test-Path $jar) -and -not (Test-Path $classpathFile)) {
    throw "neither $jar nor $classpathFile exists: run mvn -pl free-ai -am -DskipTests package first"
}

$javaHome = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { 'C:\Users\guodi\.jdks\ms-17.0.20.1' }
$java = Join-Path $javaHome 'bin\java.exe'
if (-not (Test-Path $java)) { throw "java not found: $java (set JAVA_HOME)" }

# Prefer the packaged jar: cp.txt is wiped by `mvn clean`, and a stale/absent
# classpath was how this script used to fail after a rebuild.
if (Test-Path $jar) {
    $javaArgs = @('-Dfile.encoding=UTF-8', '-jar', $jar)
} else {
    $deps = (Get-Content $classpathFile -Raw).Trim()
    $classpath = @(
        (Join-Path $aiDir 'target\classes'),
        (Join-Path $repo 'free-common\target\classes'),
        $deps
    ) -join ';'
    $javaArgs = @('-Dfile.encoding=UTF-8', '-cp', $classpath, 'com.free.ai.AiApplication')
}

if (-not $Background) {
    & $java @javaArgs
    return
}

$log = Join-Path $env:TEMP 'free-ai.out.log'
$errLog = Join-Path $env:TEMP 'free-ai.err.log'
Start-Process -FilePath $java -ArgumentList $javaArgs -WorkingDirectory $aiDir `
    -RedirectStandardOutput $log -RedirectStandardError $errLog -WindowStyle Hidden | Out-Null

# enabled=true matters as much as a healthy port: a keyless instance is the
# failure mode this script exists to prevent.
$deadline = (Get-Date).AddSeconds($HealthTimeoutSeconds)
$configUrl = "http://127.0.0.1:$Port/api/ai/config"
while ((Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 2
    try {
        $cfg = Invoke-RestMethod $configUrl -TimeoutSec 3
        if ($cfg.data.enabled) {
            Write-Host ("free-ai ready on :{0} (enabled=true)" -f $Port)
            return
        }
        Write-Host "free-ai is up but enabled=false, still waiting..."
    } catch {
        # not up yet
    }
}
Write-Host ("free-ai never reported enabled=true within {0}s; see {1}" -f $HealthTimeoutSeconds, $errLog)
exit 1
