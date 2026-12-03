# Start free-eval with environment variables loaded from the repo-root .env.
#
# Why this exists: free-eval needs two things from the process environment that
# Spring Boot does NOT read from .env, and **both fail silently** when missing:
#
#   1. EVAL_AI_PASSWORD  -- the account free-eval logs in with to call free-ai.
#      Missing => every generation in a run fails with 401; the run "completes"
#      with actualCase 0 and looks like "the model produced nothing".
#
#   2. KNOWLEDGE_INTERNAL_TOKEN -- the internal credential for the
#      "case deleted => unlink candidate" callback to free-ai.
#      Missing => deleting a case does NOT notify free-ai, so the candidate stays
#      `accepted` with a dangling caseId and that page is **permanently locked**
#      (registering it again is blocked by "already a question", while the
#      library no longer has that question). The symptom is
#      "I deleted the case but still can't register it" -- nothing points at a
#      token. StartupConfigCheck logs a warning, and
#      POST /api/ai/eval/candidates/{id}/reset is the manual escape hatch.
#
# Usage:
#   .\scripts\run-free-eval.ps1                 # foreground
#   .\scripts\run-free-eval.ps1 -Background     # background + wait for health
#   .\scripts\run-free-eval.ps1 -Restart        # kill whatever holds the port first
#
# Prereq: mvn -pl free-eval -am -DskipTests package

[CmdletBinding()]
param(
    [switch]$Background,
    [switch]$Restart,
    [int]$Port = 8087,
    [int]$HealthTimeoutSeconds = 120
)

$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$envFile = Join-Path $repo '.env'
$evalDir = Join-Path $repo 'free-eval'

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

# Report the two silent failures up front instead of letting them surface later
# as "the model produced nothing" / "I can't register this page".
#
# NOTE the fallback chain in application.yml:
#   eval.ai.password: ${EVAL_AI_PASSWORD:${FREE_AGENT_TEST_PASSWORD:}}
# so an empty EVAL_AI_PASSWORD is NOT a problem when FREE_AGENT_TEST_PASSWORD is
# set (that is how the repo-root .env ships it). Warning on EVAL_AI_PASSWORD
# alone is a false alarm, and a false alarm teaches people to ignore warnings.
$aiPassword = if ($env:EVAL_AI_PASSWORD) { $env:EVAL_AI_PASSWORD } else { $env:FREE_AGENT_TEST_PASSWORD }
if (-not $aiPassword) {
    Write-Host "WARN: neither EVAL_AI_PASSWORD nor FREE_AGENT_TEST_PASSWORD is set --"
    Write-Host "      a run will log in anonymously and every generation will 401"
}
# knowledge.internal.token has no fallback chain (application.yml declares
# ${KNOWLEDGE_INTERNAL_TOKEN:}), so an empty value here is a real problem.
if (-not $env:KNOWLEDGE_INTERNAL_TOKEN) {
    Write-Host "WARN: KNOWLEDGE_INTERNAL_TOKEN is empty -- deleting a case will NOT unlink its candidate,"
    Write-Host "      so that page stays locked (register again => 'already a question')."
    Write-Host "      Manual escape hatch: POST /api/ai/eval/candidates/{id}/reset"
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

$jar = Join-Path $evalDir 'target\free-eval-0.0.1-SNAPSHOT.jar'
if (-not (Test-Path $jar)) {
    throw "missing ${jar} : run mvn -pl free-eval -am -DskipTests package first"
}

$javaHome = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { 'C:\Users\guodi\.jdks\ms-17.0.20.1' }
$java = Join-Path $javaHome 'bin\java.exe'
if (-not (Test-Path $java)) { throw "java not found: ${java} (set JAVA_HOME)" }

$javaArgs = @('-Dfile.encoding=UTF-8', '-jar', $jar)

if (-not $Background) {
    & $java @javaArgs
    return
}

$log = Join-Path $env:TEMP 'free-eval.out.log'
$errLog = Join-Path $env:TEMP 'free-eval.err.log'
Start-Process -FilePath $java -ArgumentList $javaArgs -WorkingDirectory $evalDir `
    -RedirectStandardOutput $log -RedirectStandardError $errLog -WindowStyle Hidden | Out-Null

$deadline = (Get-Date).AddSeconds($HealthTimeoutSeconds)
$healthUrl = "http://127.0.0.1:$Port/actuator/health"
while ((Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 2
    try {
        $health = Invoke-RestMethod $healthUrl -TimeoutSec 3
        if ($health.status -eq 'UP') {
            Write-Host ("free-eval ready on :{0}" -f $Port)
            return
        }
    } catch {
        # not up yet
    }
}
Write-Host ("free-eval never became healthy within {0}s; see {1}" -f $HealthTimeoutSeconds, $errLog)
exit 1
