<#
.SYNOPSIS
  Start free-knowledge (8084) locally with OCR / Yuque / embedding env vars set.

.DESCRIPTION
  Run Configuration in the IDE loses env vars easily and is hard to review, so keep one
  copy here.

  This file is intentionally ASCII-only: Windows PowerShell 5.1 reads .ps1 as ANSI
  unless the file has a BOM, and any CJK comment would be mangled into a syntax error.

  Credentials are NOT stored here:
    - Yuque cookie is read at runtime from $env:YUQUE_COOKIE_FILE (default ~/.yuque/.yuque-cookie)
    - Confluence base-url / token are inherited from the current process environment

  Each capability degrades independently:
    - OCR off        -> scanned PDF / images return 1203, other formats unaffected
    - Yuque off      -> frontend greys out the entry (reads /documents/yuque/status)
    - Confluence off -> Confluence entry greyed out

.PARAMETER Jar
  Path to the free-knowledge fat jar. Defaults to the snapshot jar under target/.

.PARAMETER Port
  Listen port, default 8084.

.PARAMETER NoOcr / NoYuque / NoConfluence
  Explicitly disable one capability (for troubleshooting).

.PARAMETER SkipEmbedding

  Disable embedding + Qdrant (saves resources when only testing OCR / Yuque).

.PARAMETER Detach

  Start java as a detached process and return immediately, instead of running in
  the foreground.

  Why this exists: when this script runs in the foreground (`& $java ...`), java is
  a child of this PowerShell process. If the caller is a background job / task that
  gets stopped (DSH job cleanup, closed terminal, stopped IDE run config), the whole
  process tree is killed and the service silently disappears. Detach breaks that
  parent link so the service keeps running.

  The pid is written to <repo>/.run/free-knowledge.pid, so you can stop it later
  without hunting for the port owner.

.EXAMPLE
  pwsh -File scripts/run-knowledge-dev.ps1
  pwsh -File scripts/run-knowledge-dev.ps1 -NoYuque -SkipEmbedding
  pwsh -File scripts/run-knowledge-dev.ps1 -Detach
#>
param(
    [string]$Jar = "",
    [int]$Port = 8084,
    [switch]$NoOcr,
    [switch]$NoYuque,
    [switch]$NoConfluence,
    [switch]$SkipEmbedding,
    [switch]$Detach
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

# ---- repo .env ----
# Spring Boot does not read .env by itself. Without KNOWLEDGE_INTERNAL_TOKEN
# every /internal/** call is rejected (1002); free-ai then silently gets NO
# reference pages, NO citations and NO metric definitions -> generated pages
# get markedly worse (invented APIs, empty bindings) with nothing in the UI
# saying why. Keep this in sync with run-free-ai.ps1 / run-free-eval.ps1.
$envFile = Join-Path $root '.env'
if (Test-Path $envFile) {
    $loaded = 0
    Get-Content $envFile -Encoding UTF8 | ForEach-Object {
        $line = $_.Trim()
        if (-not $line -or $line.StartsWith('#')) { return }
        $idx = $line.IndexOf('=')
        if ($idx -lt 1) { return }
        $name = $line.Substring(0, $idx).Trim()
        $value = $line.Substring($idx + 1).Trim()
        if (($value.StartsWith('"') -and $value.EndsWith('"')) -or
            ($value.StartsWith("'") -and $value.EndsWith("'"))) {
            $value = $value.Substring(1, $value.Length - 2)
        }
        if ($name -match '^[A-Za-z_][A-Za-z0-9_]*$') {
            Set-Item -Path ("Env:" + $name) -Value $value
            $loaded++
        }
    }
    Write-Host ("loaded {0} vars from .env" -f $loaded)
} else {
    Write-Host ".env not found at $envFile"
}
if (-not $env:KNOWLEDGE_INTERNAL_TOKEN) {
    Write-Warning 'KNOWLEDGE_INTERNAL_TOKEN is empty: /internal/** will reject all calls (1002) and free-ai will lose reference pages / citations / metrics.'
}

# ---- jar ----
if (-not $Jar) {
    $candidate = Join-Path $root 'free-knowledge\target\free-knowledge-0.0.1-SNAPSHOT.jar'
    if (-not (Test-Path $candidate)) {
        throw "jar not found: $candidate`nBuild it first: mvn -pl free-knowledge -am -DskipTests package"
    }
    $Jar = $candidate
}

# ---- java ----
if (-not $env:JAVA_HOME) {
    $env:JAVA_HOME = 'C:\Users\guodi\.jdks\ms-17.0.20.1'
}
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
if (-not (Test-Path $java)) {
    throw "java not found: $java (check JAVA_HOME)"
}

$env:SERVER_PORT = "$Port"

# ---- OCR (separate Python service free-ocr, default 8086) ----
if ($NoOcr) {
    $env:KNOWLEDGE_OCR_ENABLED = 'false'
    Write-Host '[ocr] disabled explicitly'
} else {
    $env:KNOWLEDGE_OCR_ENABLED = 'true'
    $env:KNOWLEDGE_OCR_BASE_URL = 'http://localhost:8086'
    # Set this only when free-ocr runs with FREE_OCR_INTERNAL_TOKEN.
    $env:KNOWLEDGE_OCR_API_KEY = ''
    $env:KNOWLEDGE_OCR_MAX_SYNC_PAGES = '5'
    # Page markers are required for chunk page_start / page_end (page-level citation).
    $env:KNOWLEDGE_OCR_PAGE_MARKERS = 'true'
    Write-Host '[ocr] enabled -> http://localhost:8086'
}

# ---- Yuque ----
if ($NoYuque) {
    $env:KNOWLEDGE_YUQUE_ENABLED = 'false'
    Write-Host '[yuque] disabled explicitly'
} else {
    if ($env:YUQUE_COOKIE_FILE) {
        $cookieFile = $env:YUQUE_COOKIE_FILE
    } else {
        $cookieFile = Join-Path $HOME '.yuque\.yuque-cookie'
    }
    if (-not (Test-Path $cookieFile)) {
        Write-Warning "[yuque] cookie file not found: $cookieFile -> staying disabled"
        $env:KNOWLEDGE_YUQUE_ENABLED = 'false'
    } else {
        # Cookie files often contain CRLF; the config item is a single HTTP header line.
        $cookie = ((Get-Content $cookieFile -Raw).Trim() -replace "`r?`n", '')
        $env:KNOWLEDGE_YUQUE_COOKIE = $cookie
        $env:KNOWLEDGE_YUQUE_ENABLED = 'true'
        $env:KNOWLEDGE_YUQUE_BASE_URL = 'https://fxcktc.yuque.com'
        $env:KNOWLEDGE_YUQUE_HOST_ALLOWLIST = 'fxcktc.yuque.com'
        Write-Host "[yuque] enabled -> https://fxcktc.yuque.com (cookie len=$($cookie.Length))"
    }
}

# ---- Confluence (credentials come from outside; never stored here) ----
if ($NoConfluence) {
    $env:KNOWLEDGE_CONFLUENCE_ENABLED = 'false'
    Write-Host '[confluence] disabled explicitly'
} elseif ($env:KNOWLEDGE_CONFLUENCE_BASE_URL -and $env:KNOWLEDGE_CONFLUENCE_TOKEN) {
    $env:KNOWLEDGE_CONFLUENCE_ENABLED = 'true'
    Write-Host "[confluence] enabled -> $($env:KNOWLEDGE_CONFLUENCE_BASE_URL)"
} else {
    $env:KNOWLEDGE_CONFLUENCE_ENABLED = 'false'
    Write-Host '[confluence] KNOWLEDGE_CONFLUENCE_BASE_URL / TOKEN not set -> staying disabled'
}

# ---- embedding ----
if ($SkipEmbedding) {
    $env:KNOWLEDGE_EMBEDDING_ENABLED = 'false'
    $env:QDRANT_ENABLED = 'false'
    Write-Host '[embedding] disabled'
} else {
    $env:KNOWLEDGE_EMBEDDING_ENABLED = 'true'
    $env:KNOWLEDGE_EMBEDDING_BASE_URL = 'http://localhost:11434/v1'
    $env:KNOWLEDGE_EMBEDDING_MODEL = 'bge-m3'
    $env:KNOWLEDGE_EMBEDDING_DIM = '1024'
    $env:KNOWLEDGE_EMBEDDING_BATCH_SIZE = '4'
    $env:KNOWLEDGE_EMBEDDING_READ_TIMEOUT = '120s'
    $env:QDRANT_ENABLED = 'true'
    $env:QDRANT_URL = 'http://localhost:6333'
    $env:QDRANT_API_KEY = 'free-code-qdrant-dev'
    Write-Host '[embedding] enabled -> ollama:11434 + qdrant:6333'
}

Write-Host ''
Write-Host "starting free-knowledge on :$Port  jar=$Jar"
Write-Host '------------------------------------------------------------'

if ($Detach) {
    # Detached: java must not be a child of this shell, otherwise stopping the
    # caller (job / terminal / IDE run config) takes the service down with it.
    $logDir = Join-Path $root '.run'
    New-Item -ItemType Directory -Force -Path $logDir | Out-Null
    $outLog = Join-Path $logDir 'free-knowledge.out.log'
    $errLog = Join-Path $logDir 'free-knowledge.err.log'
    $proc = Start-Process -FilePath $java `
        -ArgumentList '-Dfile.encoding=UTF-8', '-jar', $Jar `
        -RedirectStandardOutput $outLog -RedirectStandardError $errLog `
        -WindowStyle Hidden -PassThru
    $pidFile = Join-Path $logDir 'free-knowledge.pid'
    Set-Content -Path $pidFile -Value $proc.Id -Encoding ASCII

    # Do not trust "Start-Process returned" as "it started". Spring Boot binds the
    # port several seconds in, so a short liveness check misses the common failure
    # (port taken) and leaves a pid file pointing at a dead process while an older
    # instance keeps serving WITHOUT this script's env vars.
    #
    # Judge only by OUR OWN log: probing /health could hit the other instance and
    # look like success.
    $startedPattern = 'Started KnowledgeApplication'
    $failedPattern = 'APPLICATION FAILED TO START'
    $healthy = $false
    $deadline = (Get-Date).AddSeconds(120)
    while ((Get-Date) -lt $deadline) {
        if ($proc.HasExited) { break }
        $tail = Get-Content $outLog -ErrorAction SilentlyContinue
        if ($tail -and ($tail | Select-String -SimpleMatch $failedPattern -Quiet)) { break }
        if ($tail -and ($tail | Select-String -SimpleMatch $startedPattern -Quiet)) {
            $healthy = $true
            break
        }
        Start-Sleep -Seconds 2
    }

    if (-not $healthy) {
        Remove-Item $pidFile -Force -ErrorAction SilentlyContinue
        Write-Host 'FAILED: free-knowledge did not start.' -ForegroundColor Red
        $owner = Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue |
            Select-Object -First 1
        if ($owner -and $owner.OwningProcess -ne $proc.Id) {
            Write-Host ''
            Write-Host "Port $Port is held by pid $($owner.OwningProcess)."
            $oc = Get-CimInstance Win32_Process -Filter "ProcessId=$($owner.OwningProcess)" -ErrorAction SilentlyContinue
            if ($oc -and $oc.CommandLine) { Write-Host "  $($oc.CommandLine)" }
            Write-Host 'That instance does NOT have this script env vars (OCR / Yuque may be off).'
            Write-Host 'Stop it first, then re-run:'
            Write-Host "  Stop-Process -Id $($owner.OwningProcess) -Force"
        }
        Write-Host ''
        Write-Host "Last lines of $outLog :"
        Get-Content $outLog -ErrorAction SilentlyContinue | Select-Object -Last 15 |
            ForEach-Object { Write-Host "  $_" }
        exit 1
    }

    Write-Host "detached pid=$($proc.Id)  (started OK)"
    Write-Host "  stdout -> $outLog"
    Write-Host "  stderr -> $errLog"
    Write-Host "  pidfile -> $pidFile"
    Write-Host ''
    Write-Host 'Tail the log with:'
    Write-Host "  Get-Content '$outLog' -Wait -Tail 50"
    Write-Host 'Stop it with:'
    Write-Host "  Stop-Process -Id (Get-Content '$pidFile')"
    exit 0
}

& $java '-Dfile.encoding=UTF-8' -jar $Jar
