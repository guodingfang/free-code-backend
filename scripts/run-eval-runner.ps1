# 评测 runner：从页面「跑评测」按钮发出的任务里领一条来执行，跑完上报。
#
# 为什么需要它：页面点「跑评测」只是把任务写进 Mongo（ai_eval_run_tasks），
# 真正执行要有进程去跑生成（full 模式还要浏览器）。应用容器里通常两样都没有，
# 所以执行侧做成**拉模式**：谁有环境谁就来领，应用只依赖 Mongo。
#
# ⚠️ 这不是「前端服务」。前端 dev server（pnpm dev:web）与本脚本**毫无关系**：
#   - 本脚本要的是 Node 18+（用到 fetch / AbortSignal.timeout）与到网关的网络；
#   - struct 模式**不需要 Chrome**，任何一台能访问网关的机器都行；
#   - full 模式（浏览器烟测）才需要 Chrome + 能访问编辑器 9538 的机器。
#
# 用法（在仓库根目录）：
#   # 常驻轮询（推荐：放进计划任务 / 服务，开机自启）
#   powershell -File scripts\run-eval-runner.ps1
#
#   # 只跑一轮就退出（适合计划任务 / CI）
#   powershell -File scripts\run-eval-runner.ps1 -Once
#
#   # 有 Chrome 的机器上跑 full（会额外做浏览器烟测）
#   powershell -File scripts\run-eval-runner.ps1 -Mode full
#
# 前置：
#   $env:FREE_AGENT_TEST_USER / $env:FREE_AGENT_TEST_PASSWORD  （或写到仓库根 .env）
#   网关可达（默认 http://192.168.9.147:8080，可用 -Gateway 覆盖）
#
# ⚠️ 本文件必须保存为 **UTF-8 with BOM**：Windows PowerShell 5.1 在没有 BOM 时
#    按系统 ANSI（本机 GBK）读 .ps1，UTF-8 中文会被解成乱码字节并**吞掉后面的引号**，
#    表现为「字符串缺少终止符」这类莫名其妙的语法错误。
#
# 日志：logs/eval-runner.out.log / .err.log（logs/ 已在 .gitignore 里）

param(
    # 留空 = 不声明能力，领不需要浏览器的任务（struct 结构评测 + ab 变体 A/B）。
    # 要跑浏览器烟测传 -Mode full（那台机器必须有 Chrome + 能访问编辑器）。
    [string]$Mode = '',
    [string]$Gateway = '192.168.9.147:8080',
    [string]$Ai = '127.0.0.1:8083',
    [string]$RunnerId = $env:COMPUTERNAME,
    [int]$PollSeconds = 30,
    [switch]$Once
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$logs = Join-Path $root 'logs'
New-Item -ItemType Directory -Force -Path $logs | Out-Null

$script = Join-Path $root 'scripts\eval\run-p2-generation-eval.mjs'
if (-not (Test-Path $script)) {
    throw "找不到评测脚本：$script"
}

$node = (Get-Command node -ErrorAction SilentlyContinue)
if (-not $node) {
    throw '找不到 node。runner 需要 Node 18+（用到 fetch / AbortSignal.timeout），与前端工程无关'
}

$major = [int](& $node.Source -p "process.versions.node.split('.')[0]")
if ($major -lt 18) {
    throw "Node 版本过低（当前 $major），需要 18+"
}

# 凭据优先取环境变量；缺失时尝试仓库根 .env（与 free-ai 的读取习惯一致）
if (-not $env:FREE_AGENT_TEST_USER -or -not $env:FREE_AGENT_TEST_PASSWORD) {
    $envFile = Join-Path $root '.env'
    if (Test-Path $envFile) {
        foreach ($line in Get-Content $envFile) {
            if ($line -match '^\s*FREE_AGENT_TEST_USER\s*=\s*(.+)$') {
                $env:FREE_AGENT_TEST_USER = $Matches[1].Trim()
            }
            if ($line -match '^\s*FREE_AGENT_TEST_PASSWORD\s*=\s*(.+)$') {
                $env:FREE_AGENT_TEST_PASSWORD = $Matches[1].Trim()
            }
        }
    }
}
if (-not $env:FREE_AGENT_TEST_USER -or -not $env:FREE_AGENT_TEST_PASSWORD) {
    throw '缺少 FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD（环境变量或仓库根 .env）'
}

if ([string]::IsNullOrWhiteSpace($RunnerId)) {
    $RunnerId = "runner-$PID"
}

$outLog = Join-Path $logs 'eval-runner.out.log'
$errLog = Join-Path $logs 'eval-runner.err.log'

Write-Host "评测 runner 启动：mode=$(if ($Mode) { $Mode } else { '默认（struct + ab，不含 full）' }) runnerId=$RunnerId gateway=$Gateway"
Write-Host "日志：$outLog / $errLog"
if ($Mode -eq 'full') {
    Write-Host '⚠️ full 模式需要本机有 Chrome，且能访问编辑器（默认 9538）'
} elseif (-not $Mode) {
    Write-Host '默认不声明能力：只接不需要浏览器的任务（结构评测 + 变体 A/B）；要跑浏览器烟测用 -Mode full'
}
if (-not $Once) {
    Write-Host "轮询间隔 $PollSeconds 秒；Ctrl+C 停止"
}

$arguments = @(
    $script,
    '--claim',
    "--runner-id=$RunnerId",
    "--gateway=http://$Gateway",
    "--ai=http://$Ai"
)
# 不传 -Mode 时**不要**加 --mode：加了会被后端当成"只接这一种"，
# 于是默认 runner 永远领不到 ab（变体 A/B）任务 —— 而 A/B 恰好也不需要浏览器。
if ($Mode) {
    $arguments += "--mode=$Mode"
}

$round = 0

# 追加一行 UTF-8（无 BOM）文本。
# 不用 Out-File：PS 5.1 的 Out-File -Encoding utf8 会写 BOM，
# 与下面 cmd 追加的原始字节混在一起，编辑器打开就是乱码。
function Write-Log([string]$line) {
    [System.IO.File]::AppendAllText($outLog, $line + "`r`n",
        (New-Object System.Text.UTF8Encoding($false)))
}

# 为什么用 cmd 重定向而不是 PowerShell 的 `1>>`：
# PS 5.1 的 `>>`/`1>>` 默认以 **UTF-16LE** 写文件，而 node 输出的是 UTF-8 字节，
# 两者拼在同一个文件里 → 日志变成「[ e v a l ]  r u n I d」这种交错乱码，完全没法看。
# cmd 的 `>>` 是纯字节追加，node 写什么就存什么，编码由 node 自己决定（UTF-8）。
# 同时 cmd 的退出码就是 node 的退出码，$LASTEXITCODE 依然可用。
$command = '"{0}" "{1}" {2} 1>>"{3}" 2>>"{4}"' -f `
    $node.Source, $script, ($arguments[1..($arguments.Count - 1)] -join ' '), $outLog, $errLog

while ($true) {
    $round++
    $stamp = (Get-Date).ToString('yyyy-MM-dd HH:mm:ss')
    Write-Log "===== [$stamp] 第 $round 轮 ====="

    & cmd /c $command
    $code = $LASTEXITCODE
    Write-Log "退出码 $code"

    if ($Once) {
        exit $code
    }
    # 退出码 2 = 有用例未通过（正常业务结果，任务已上报 failed），不该中断轮询；
    # 只有脚本自身崩溃（其它非 0）才多等一会儿，避免狂刷日志。
    if ($code -ne 0 -and $code -ne 2) {
        Write-Log "非预期退出码，$($PollSeconds * 4) 秒后重试"
        Start-Sleep -Seconds ($PollSeconds * 4)
        continue
    }
    Start-Sleep -Seconds $PollSeconds
}
