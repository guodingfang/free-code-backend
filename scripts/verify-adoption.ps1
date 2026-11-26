# 采用率上报链路端到端验证（messageId 统一后）
#
# 为什么要有这个脚本：采用率是唯一能回答"质量行不行"的信号，
# 而它之前几乎没数据（2/401）。链路里任何一环（SSE 字段名 / 落库字段名 /
# adoption 匹配）改名出错，都不会报错 —— 只会静默不命中，数据变少且查不出来。
# 所以每一步都要**断言**，不能只看"没报错"。
#
# 用法（本机只有 Windows PowerShell 5.1，没有 pwsh）：
#   powershell -ExecutionPolicy Bypass -File scripts\verify-adoption.ps1

$ErrorActionPreference = 'Stop'
$gateway = 'http://127.0.0.1:8080'
$script:passed = 0
$script:failed = 0

function Step($name) { Write-Host ""; Write-Host "=== $name ===" -ForegroundColor Cyan }
function Ok($msg)   { Write-Host "  [PASS] $msg" -ForegroundColor Green; $script:passed++ }
function Bad($msg)  { Write-Host "  [FAIL] $msg" -ForegroundColor Red;   $script:failed++ }

# 在 free-mongodb 里跑一段 JS（内容通过文件传入，避免任何转义问题）
function RunMongoJs([string]$js) {
    $tmp = Join-Path $env:TEMP ('vad_' + [guid]::NewGuid().ToString('N') + '.js')
    [IO.File]::WriteAllText($tmp, $js, (New-Object Text.UTF8Encoding($false)))
    docker cp $tmp free-mongodb:/tmp/vad_run.js 2>&1 | Out-Null
    $out = docker exec free-mongodb mongosh --quiet free_ai /tmp/vad_run.js 2>&1
    Remove-Item $tmp -Force -ErrorAction SilentlyContinue
    return $out
}

# ---------- 登录 ----------
Step "登录"
$login = Invoke-RestMethod -Uri "$gateway/api/auth/login" -Method Post `
    -ContentType 'application/json' -TimeoutSec 15 `
    -Body '{"username":"admin","password":"admin123"}'
$token = $login.data.token
$headers = @{ Authorization = "Bearer $token" }
Ok "登录成功"

# ---------- step1: 调生成，解析 SSE ----------
Step "step1 调 /api/ai/chat/stream，解析 meta 与 done"

$pageSchema = '{"pageId":"","pageName":"","config":{},"events":[],"apis":{},"variables":[],"elements":[],"elementsMap":{},"dicts":{},"version":1}'
$body = '{"scene":"page_generate","message":"做一个只有标题的页面","context":{"pageSchema":' + $pageSchema + '}}'

$metaId = $null
$doneId = $null
$errMsg = $null

try {
    $req = [System.Net.HttpWebRequest]::Create("$gateway/api/ai/chat/stream")
    $req.Method = 'POST'
    $req.ContentType = 'application/json'
    $req.Headers.Add('Authorization', "Bearer $token")
    $req.Timeout = 180000
    $bytes = [Text.Encoding]::UTF8.GetBytes($body)
    $req.ContentLength = $bytes.Length
    $rs = $req.GetRequestStream()
    $rs.Write($bytes, 0, $bytes.Length)
    $rs.Close()

    $resp = $req.GetResponse()
    $reader = New-Object IO.StreamReader($resp.GetResponseStream(), [Text.Encoding]::UTF8)
    $curEvent = $null
    $deadline = (Get-Date).AddSeconds(170)
    while (-not $reader.EndOfStream -and (Get-Date) -lt $deadline) {
        $line = $reader.ReadLine()
        if ($null -eq $line) { continue }
        if ($line -like 'event:*') { $curEvent = $line.Substring(6).Trim(); continue }
        if ($line -like 'data:*') {
            $data = $line.Substring(5).Trim()
            if ($curEvent -eq 'meta') {
                $j = $data | ConvertFrom-Json
                if ($j.messageId)          { $metaId = $j.messageId }
                if ($j.assistantMessageId) { $metaId = $j.assistantMessageId; Write-Host "  (旧名仍在 meta 里)" }
            }
            elseif ($curEvent -eq 'done') {
                $j = $data | ConvertFrom-Json
                $doneId = $j.messageId
                break
            }
            elseif ($curEvent -eq 'error') {
                $j = $data | ConvertFrom-Json
                $errMsg = $j.message
                break
            }
        }
    }
    $reader.Close(); $resp.Close()
} catch {
    $errMsg = $_.Exception.Message
}

if ($errMsg) { Bad "生成返回错误：$errMsg" }
if ($metaId)  { Ok "meta.messageId = $metaId" } else { Bad "meta 事件里没有 messageId（字段名未统一？）" }
if ($doneId)  { Ok "done.messageId = $doneId" } else { Bad "done 事件里没有 messageId" }
if ($metaId -and $doneId -and ($metaId -eq $doneId)) {
    Ok "meta 与 done 的 messageId 一致（改名后最关键的一致性）"
} elseif ($metaId -and $doneId) {
    Bad "meta($metaId) 与 done($doneId) 不一致"
}

if (-not $doneId) {
    Write-Host ""
    Write-Host "生成未成功，后续步骤跳过：$script:passed 通过 / $script:failed 失败" -ForegroundColor Yellow
    exit 1
}

# ---------- step2: 确认落库 ----------
Step "step2 确认落库（字段名应为 messageId，且旧名残留为 0）"

Start-Sleep -Seconds 2
$js2 = "var m = db.ai_gen_metrics.findOne({ messageId: '" + $doneId + "' });" + "`n" +
       "print('FOUND=' + (m ? 'YES' : 'NO'));" + "`n" +
       "if (m) { print('SCENE=' + m.scene); print('CONV=' + m.conversationId); }" + "`n" +
       "print('OLDLEFT=' + db.ai_gen_metrics.countDocuments({ assistantMessageId: { `$exists: true } }));"
$out2 = RunMongoJs $js2

if ($out2 | Select-String 'FOUND=YES') {
    Ok "库里能按 messageId 查到这条生成"
} else {
    Bad "库里查不到 messageId=$doneId（新写入可能仍用旧字段名）"
}
if ($out2 | Select-String 'OLDLEFT=0') {
    Ok "assistantMessageId 残留 = 0"
} else {
    Bad "库里仍有 assistantMessageId 残留"
}

# ---------- step3: 上报采用 ----------
Step "step3 POST /api/ai/quality/adoption（action=asIs）"

$adopt = Invoke-RestMethod -Uri "$gateway/api/ai/quality/adoption" -Method Post `
    -Headers $headers -ContentType 'application/json' -TimeoutSec 20 `
    -Body ('{"messageId":"' + $doneId + '","action":"asIs"}')
if ($adopt.code -eq 0 -and $adopt.data.updated -eq $true) {
    Ok "updated=true（精确命中）"
} else {
    Bad "updated=$($adopt.data.updated) reason=$($adopt.data.reason)"
}
if ($adopt.data.messageId -eq $doneId) {
    Ok "响应回传 messageId（新字段名）"
} else {
    Bad "响应 messageId 不符：$($adopt.data.messageId)"
}

# ---------- step4: 复查库里 ----------
Step "step4 复查库里 adoption 已回写"

$js4 = "var m = db.ai_gen_metrics.findOne({ messageId: '" + $doneId + "' });" + "`n" +
       "print('ADOPTION=' + (m ? String(m.adoption) : 'NO_RECORD'));"
$out4 = RunMongoJs $js4
if ($out4 | Select-String 'ADOPTION=asIs') {
    Ok "库里该条 adoption=asIs（不只是接口返回 true）"
} else {
    Bad "库里没有回写：$out4"
}

# ---------- step5: 传错 id 不许降级 ----------
Step "step5 反向：传不存在的 messageId + 真实 conversationId → 必须 updated=false"

$convLine = ($out2 | Select-String 'CONV=' | Select-Object -First 1)
$conv = if ($convLine) { ($convLine -split 'CONV=')[1].Trim() } else { '' }
$badBody = '{"messageId":"no-such-id-000000000000","action":"asIs","conversationId":"' + $conv + '"}'
$bad = Invoke-RestMethod -Uri "$gateway/api/ai/quality/adoption" -Method Post `
    -Headers $headers -ContentType 'application/json' -TimeoutSec 20 -Body $badBody
if ($bad.code -eq 0 -and $bad.data.updated -eq $false) {
    Ok "updated=false 且 code=0（fail-open，不打断保存）"
} else {
    Bad "应返回 updated=false，实际 updated=$($bad.data.updated)"
}

# ---------- step6: 旧名容忍 ----------
Step "step6 反向：只传旧名 assistantMessageId → 仍应命中（输入容忍）"

$js6 = "db.ai_gen_metrics.updateOne({ messageId: '" + $doneId + "' }, { `$unset: { adoption: '' } });" + "`n" +
       "print('RESET_OK');"
RunMongoJs $js6 | Out-Null

$legacy = Invoke-RestMethod -Uri "$gateway/api/ai/quality/adoption" -Method Post `
    -Headers $headers -ContentType 'application/json' -TimeoutSec 20 `
    -Body ('{"assistantMessageId":"' + $doneId + '","action":"edited","editedRatio":0.25}')
if ($legacy.code -eq 0 -and $legacy.data.updated -eq $true) {
    Ok "旧名也能命中（部署窗口期/旧脚本不会丢数据）"
} else {
    Bad "旧名未命中：updated=$($legacy.data.updated)"
}

# ---------- 结果 ----------
Write-Host ""
Write-Host "========================================" -ForegroundColor Cyan
if ($script:failed -eq 0) {
    Write-Host "全部通过：$script:passed 项" -ForegroundColor Green
    exit 0
} else {
    Write-Host "有失败：$script:passed 通过 / $script:failed 失败" -ForegroundColor Red
    exit 1
}
