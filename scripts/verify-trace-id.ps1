# 验证 X-Trace-Id 全链路：free-ai 是否接收并落库，以及 adoption 用 traceId 能否命中
#
# 这条链路对应「编辑器走 free-agent」的场景：前端只拿得到 Agent 的 runId，
# 由 agent 以 X-Trace-Id 透传给 free-ai，free-ai 存进 ai_gen_metrics.traceId，
# 前端上报采用时回传同一个 runId 即可精确命中。
$ErrorActionPreference = 'Stop'
$gateway = 'http://127.0.0.1:8080'
$passed = 0; $failed = 0

function Ok($m)  { Write-Host "  [PASS] $m" -ForegroundColor Green; $script:passed++ }
function Bad($m) { Write-Host "  [FAIL] $m" -ForegroundColor Red;   $script:failed++ }

function RunMongoJs([string]$js) {
    $tmp = Join-Path $env:TEMP ('tr_' + [guid]::NewGuid().ToString('N') + '.js')
    [IO.File]::WriteAllText($tmp, $js, (New-Object Text.UTF8Encoding($false)))
    docker cp $tmp free-mongodb:/tmp/tr_run.js 2>&1 | Out-Null
    $out = docker exec free-mongodb mongosh --quiet free_ai /tmp/tr_run.js 2>&1
    Remove-Item $tmp -Force -ErrorAction SilentlyContinue
    return $out
}

$login = Invoke-RestMethod -Uri "$gateway/api/auth/login" -Method Post `
    -ContentType 'application/json' -TimeoutSec 15 `
    -Body '{"username":"admin","password":"admin123"}'
$token = $login.data.token
$traceId = 'verify-trace-' + [DateTimeOffset]::Now.ToUnixTimeSeconds()

$pageSchema = '{"pageId":"","pageName":"","config":{},"events":[],"apis":{},"variables":[],"elements":[],"elementsMap":{},"dicts":{},"version":1}'
$body = '{"scene":"page_generate","message":"做一个只有标题的页面","context":{"pageSchema":' + $pageSchema + '}}'

$doneId = $null
try {
    $req = [System.Net.HttpWebRequest]::Create("$gateway/api/ai/chat/stream")
    $req.Method = 'POST'
    $req.ContentType = 'application/json'
    $req.Headers.Add('Authorization', "Bearer $token")
    # 关键：这就是 free-agent 会发的那颗头
    $req.Headers.Add('X-Trace-Id', $traceId)
    $req.Timeout = 180000
    $bytes = [Text.Encoding]::UTF8.GetBytes($body)
    $req.ContentLength = $bytes.Length
    $rs = $req.GetRequestStream(); $rs.Write($bytes, 0, $bytes.Length); $rs.Close()

    $resp = $req.GetResponse()
    $reader = New-Object IO.StreamReader($resp.GetResponseStream(), [Text.Encoding]::UTF8)
    $cur = $null
    $deadline = (Get-Date).AddSeconds(170)
    while (-not $reader.EndOfStream -and (Get-Date) -lt $deadline) {
        $line = $reader.ReadLine()
        if ($null -eq $line) { continue }
        if ($line -like 'event:*') { $cur = $line.Substring(6).Trim(); continue }
        if ($line -like 'data:*') {
            $data = $line.Substring(5).Trim()
            if ($cur -eq 'done') { $doneId = ($data | ConvertFrom-Json).messageId; break }
            if ($cur -eq 'error') { Write-Host "  error: $data"; break }
        }
    }
    $reader.Close(); $resp.Close()
} catch { Write-Host "  异常: $($_.Exception.Message)" }

if (-not $doneId) { Write-Host "  生成未成功，无法继续" -ForegroundColor Yellow; exit 1 }
Ok "生成完成 messageId=$doneId（本次带的 X-Trace-Id=$traceId）"

Start-Sleep -Seconds 2
$js = "var m = db.ai_gen_metrics.findOne({ messageId: '" + $doneId + "' });" + "`n" +
      "print('TRACE=' + (m ? String(m.traceId) : 'NORECORD'));" + "`n" +
      "print('EXPECTED=" + $traceId + "');"
$out = RunMongoJs $js
$traceLine = ($out | Select-String 'TRACE=' | Select-Object -First 1)
$actual = if ($traceLine) { ($traceLine -split 'TRACE=')[1].Trim() } else { '' }
if ($actual -eq $traceId) {
    Ok "free-ai 已把 X-Trace-Id 落库（traceId=$actual）"
} else {
    Bad "free-ai 没存 traceId：实际=$actual 期望=$traceId"
}

# adoption 用 traceId 命中（模拟 Agent 场景下的前端上报）
$adopt = Invoke-RestMethod -Uri "$gateway/api/ai/quality/adoption" -Method Post `
    -Headers @{ Authorization = "Bearer $token" } -ContentType 'application/json' -TimeoutSec 20 `
    -Body ('{"traceId":"' + $traceId + '","action":"asIs"}')
if ($adopt.code -eq 0 -and $adopt.data.updated -eq $true) {
    Ok "adoption 用 traceId 精确命中（Agent 场景可用）"
} else {
    Bad "adoption 用 traceId 未命中：updated=$($adopt.data.updated)"
}

Write-Host ""
if ($script:failed -eq 0) { Write-Host "全部通过：$script:passed 项" -ForegroundColor Green; exit 0 }
else { Write-Host "有失败：$script:passed 通过 / $script:failed 失败" -ForegroundColor Red; exit 1 }
