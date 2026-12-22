<#
.SYNOPSIS
  Batch-publish pages with one publish call per page (all target environments atomically).

.DESCRIPTION
  Uses POST /api/pages/publish with the `envs` array (2026-12-22):
  one new version per page, and every environment pointer is updated in that call.

  Select pages either explicitly with -PageIds, or by module with -ModuleSlug.
  With -ModuleSlug, pages are read from POST /api/pages/list and filtered by
  -RequireEnv (default: pages that already have a test pointer, which matches
  the 46 migrated pages of the 2026-12-22 StyleSet token migration). Pass
  -RequireEnv '' to publish every page of the module.

  This script is ASCII-only on purpose: Windows PowerShell 5.1 reads BOM-less
  .ps1 files as ANSI.

.EXAMPLE
  # Look first (no write)
  powershell -File scripts/publish-pages.ps1 -ModuleSlug new-energy-shaanxi `
    -Envs test -RequireEnv test -DryRun -Username admin -Password admin123

.EXAMPLE
  # Publish those pages to test and pre (one new version per page)
  powershell -File scripts/publish-pages.ps1 -ModuleSlug new-energy-shaanxi `
    -Envs "test,pre" -RequireEnv test -Username admin -Password admin123
#>
param(
    [string]$BaseUrl = 'http://127.0.0.1:8080',
    [string]$Username = '',
    [string]$Password = '',
    [string]$Token = '',
    [string]$ModuleSlug = '',
    [string[]]$PageIds = @(),
    [string]$Envs = 'test',
    [string]$RequireEnv = 'test',
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'

function Post-Json([string]$Url, [hashtable]$Body, [hashtable]$Headers) {
    $json = $Body | ConvertTo-Json -Depth 8 -Compress
    return Invoke-RestMethod -Method Post -Uri $Url -Headers $Headers `
        -ContentType 'application/json; charset=utf-8' `
        -Body ([Text.Encoding]::UTF8.GetBytes($json)) -TimeoutSec 120
}

$targetEnvs = @($Envs.Split(',') | ForEach-Object { $_.Trim() } | Where-Object { $_ })
if ($targetEnvs.Count -eq 0) { throw '-Envs must not be empty' }
foreach ($e in $targetEnvs) {
    if ($e -notin @('test', 'pre', 'prod')) { throw "env must be test/pre/prod: $e" }
}

$headers = @{}
if ($Token) {
    $headers.Authorization = "Bearer $Token"
} else {
    if (-not $Username -or -not $Password) {
        throw 'Provide -Token, or -Username and -Password'
    }
    $login = Post-Json "$BaseUrl/api/auth/login" @{ username = $Username; password = $Password } @{}
    if ($login.code -ne 0) { throw "login failed: $($login.code) $($login.message)" }
    $headers.Authorization = "Bearer $($login.data.token)"
}

$ids = @()
foreach ($raw in $PageIds) {
    foreach ($part in ([string]$raw).Split(',')) {
        $id = $part.Trim()
        if ($id) { $ids += $id }
    }
}

if ($ids.Count -eq 0) {
    if (-not $ModuleSlug) { throw 'Provide -PageIds or -ModuleSlug' }
    $slug = [uri]::EscapeDataString($ModuleSlug)
    $menu = Invoke-RestMethod -Method Get -Uri "$BaseUrl/api/pages/published/menu?moduleSlug=$slug&env=dev" `
        -Headers $headers -TimeoutSec 60
    if ($menu.code -ne 0) { throw "menu failed: $($menu.code) $($menu.message)" }
    $moduleId = [string]$menu.data.module.id
    $body = @{ page = 1; pageSize = 200; moduleId = $moduleId }
    $listed = Post-Json "$BaseUrl/api/pages/list" $body $headers
    if ($listed.code -ne 0) { throw "list failed: $($listed.code) $($listed.message)" }
    foreach ($page in @($listed.data.list)) {
        if (-not $page.id) { continue }
        if ($RequireEnv) {
            $envHit = $false
            foreach ($pointer in @($page.envs)) {
                if ($pointer.env -eq $RequireEnv) { $envHit = $true }
            }
            if (-not $envHit) { continue }
        }
        $ids += [string]$page.id
    }
}

if ($ids.Count -eq 0) {
    Write-Host 'No target pages found.'
    exit 0
}

Write-Host ("Targets: {0} page(s), envs: {1}{2}" -f $ids.Count, ($targetEnvs -join ','), $(if ($DryRun) { ' [DRY RUN]' } else { '' }))
$failed = @()
foreach ($id in $ids) {
    if ($DryRun) {
        Write-Host ("  DRY page={0} envs={1}" -f $id, ($targetEnvs -join ','))
        continue
    }
    try {
        $body = @{ id = $id; envs = $targetEnvs }
        $r = Post-Json "$BaseUrl/api/pages/publish" $body $headers
        if ($r.code -ne 0) {
            $failed += $id
            Write-Host ("  FAIL page={0} code={1} message={2}" -f $id, $r.code, $r.message)
        } else {
            Write-Host ("  OK   page={0} version={1} deployed={2}" -f $id, $r.data.version, (@($r.data.deployedEnvs) -join ','))
        }
    } catch {
        $failed += $id
        Write-Host ("  FAIL page={0} error={1}" -f $id, $_.Exception.Message)
    }
}

if ($failed.Count -gt 0) {
    Write-Host ("Done with failures: {0}/{1} failed: {2}" -f $failed.Count, $ids.Count, ($failed -join ','))
    exit 1
}
Write-Host ("Done: {0} page(s) published to {1}." -f $ids.Count, ($targetEnvs -join ','))
