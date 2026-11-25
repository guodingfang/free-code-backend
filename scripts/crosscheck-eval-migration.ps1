# ============================================================
# 评测迁移交叉验证：证明「判定从 Node 搬到 Java」没有改变结论
#
# 做法：同一批真实 schema + 同一批用例 expect，两边各自判定，逐条比对。
#   1. 从库里取生效用例的 expect
#   2. Java 侧导出事实快照 + 逐条判定
#   3. JS  侧导出事实快照（按历史脚本口径）
#   4. 比对事实（15 字段）与判定（每条检查项）
#
# 为什么需要它：断言原来只在 Node 脚本里，改成 Java 动词后如果结论不同，
# 必须在切流**之前**发现。切流之后才发现，看到的就是"看板上的数忽然不一样，
# 但没人知道哪个对"。
#
# 用法：
#   powershell -File scripts\crosscheck-eval-migration.ps1 `
#       -SchemaDir "$env:TEMP\policy-schemas" `
#       -RecordedRun "$env:TEMP\policy-full.json"
#
# 前置：网关可达、admin 可登录；-RecordedRun 来自一次 `--dump-dir` 的评测。
# ============================================================
param(
    [Parameter(Mandatory = $true)][string]$SchemaDir,
    [Parameter(Mandatory = $true)][string]$RecordedRun,
    [string]$UrlPrefixes = '/api/newEnergyShaanxi/'
)

$ErrorActionPreference = 'Stop'

if (-not (Test-Path $SchemaDir)) { throw "schema 目录不存在: $SchemaDir" }
if (-not (Test-Path $RecordedRun)) { throw "历史评测结果不存在: $RecordedRun" }
if (-not (Test-Path 'free-eval')) { throw "请在仓库根目录执行（找不到 free-eval）" }

$gateway = if ($env:EVAL_GATEWAY) { $env:EVAL_GATEWAY } else { 'http://127.0.0.1:8080' }
$py = Join-Path (Split-Path (Get-Location).Path -Parent) 'free-code-python\.venv\Scripts\python.exe'
if (-not (Test-Path $py)) { throw "找不到 Python: $py（用于导出 expect 与比对）" }
# 控制台默认 GBK，Python 打印 ✓ 会 UnicodeEncodeError，统一按 UTF-8
$env:PYTHONIOENCODING = 'utf-8'

Write-Host '=== 1/4 导出用例 expect ===' -ForegroundColor Cyan
$expectFile = Join-Path $env:TEMP 'crosscheck-expects.json'
$dumpPy = Join-Path $PSScriptRoot 'crosscheck-eval-migration-dump-expects.py'
& $py $dumpPy $gateway > $expectFile
if ($LASTEXITCODE -ne 0 -or -not (Test-Path $expectFile)) {
    throw '导出 expect 失败（检查网关是否可达、admin 账号是否可用）'
}
Write-Host "  -> $expectFile"

Write-Host '=== 2/4 Java 侧判定 ===' -ForegroundColor Cyan
$env:JAVA_HOME = 'C:\Users\guodi\.jdks\ms-17.0.20.1'
$mvn = 'D:\app\IntelliJ IDEA 2026.1.3\plugins\maven-plugin\lib\maven3\bin\mvn.cmd'
$env:EVAL_CROSSCHECK_DIR = (Resolve-Path $SchemaDir).Path
$env:EVAL_CROSSCHECK_EXPECT = (Resolve-Path $expectFile).Path
$env:EVAL_CROSSCHECK_URL_PREFIXES = $UrlPrefixes
& $mvn -o -q -pl free-eval test | Out-Null
if (-not (Test-Path 'free-eval\target\crosscheck-checks.json')) { throw 'Java 侧未产出判定结果' }
Write-Host '  -> free-eval\target\crosscheck-checks.json'

Write-Host '=== 3/4 JS 侧事实 ===' -ForegroundColor Cyan
$jsFacts = Join-Path $env:TEMP 'crosscheck-js-facts.json'
node (Join-Path $PSScriptRoot 'eval\crosscheck-js-facts.mjs') $SchemaDir $jsFacts
if ($LASTEXITCODE -ne 0) { throw 'JS 事实导出失败（需要 Node 18+）' }

Write-Host '=== 4/4 比对 ===' -ForegroundColor Cyan
& $py (Join-Path $PSScriptRoot 'crosscheck-eval-migration-compare.py') $jsFacts $RecordedRun
exit $LASTEXITCODE
