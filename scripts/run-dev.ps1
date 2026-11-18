# 本地开发一键启动：5 个服务 + 向量化所需的 dev 环境变量
#
# 为什么需要这个脚本：free-knowledge 的 embedding / qdrant 默认是关闭的
# （application.yml 里 `enabled: ${KNOWLEDGE_EMBEDDING_ENABLED:false}`、`base-url` 为空），
# Nacos 里也只导入了 free-ai.yml，所以这两个开关**只能靠环境变量**打开。
# 从 IDE 或 `java -jar` 直接启动时如果没带这些变量，向量运维页面就会显示
# 「embedding 未启用 / 维度 —」，`embedding/rebuild` 也会直接报错。
#
# 用法（在仓库根目录）：
#   pwsh -File scripts/run-dev.ps1              # 起全部 5 个
#   pwsh -File scripts/run-dev.ps1 -Only ai,knowledge
#   pwsh -File scripts/run-dev.ps1 -SkipGateway
#
# 前置：
#   docker compose up -d mysql mongodb redis nacos
#   docker compose up -d ollama qdrant && docker exec free-ollama ollama pull bge-m3
#   注意 IDE 直连需要 docker-compose.override.yml 把 11434 / 6333 映射到 127.0.0.1。
#
# 日志：logs/<service>.out.log / .err.log（logs/ 已在 .gitignore 里）

param(
    [string[]]$Only = @('system', 'page', 'knowledge', 'ai', 'gateway'),
    [switch]$SkipGateway,
    [int]$WaitSeconds = 120
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$logs = Join-Path $root 'logs'
New-Item -ItemType Directory -Force -Path $logs | Out-Null

$java = $env:JAVA_HOME
if (-not $java -or -not (Test-Path (Join-Path $java 'bin\java.exe'))) {
    throw 'JAVA_HOME 未指向有效的 JDK 17'
}

# -- 向量化 dev 环境（仅子进程继承，不污染当前 shell）--------------
# 本地 Ollama 的模型 ID 是 bge-m3，不是 BAAI/bge-m3（后者在 Ollama 返回 404）
$env:KNOWLEDGE_EMBEDDING_ENABLED     = 'true'
$env:KNOWLEDGE_EMBEDDING_BASE_URL    = 'http://localhost:11434/v1'
$env:KNOWLEDGE_EMBEDDING_MODEL       = 'bge-m3'
$env:KNOWLEDGE_EMBEDDING_DIM         = '1024'
# CPU 推理单批容易超过默认 15s
$env:KNOWLEDGE_EMBEDDING_BATCH_SIZE  = '4'
$env:KNOWLEDGE_EMBEDDING_READ_TIMEOUT = '120s'
$env:QDRANT_ENABLED                  = 'true'
$env:QDRANT_URL                      = 'http://localhost:6333'
$env:QDRANT_API_KEY                  = 'free-code-qdrant-dev'

$services = @(
    @{ key = 'system';    name = 'free-system';    port = 8081; module = 'free-system' },
    @{ key = 'page';      name = 'free-page';      port = 8082; module = 'free-page' },
    @{ key = 'knowledge'; name = 'free-knowledge'; port = 8084; module = 'free-knowledge' },
    @{ key = 'ai';        name = 'free-ai';        port = 8083; module = 'free-ai' },
    @{ key = 'gateway';   name = 'free-gateway';   port = 8080; module = 'free-gateway' }
)
if ($SkipGateway) { $Only = $Only | Where-Object { $_ -ne 'gateway' } }

$started = @()
foreach ($svc in $services) {
    if ($Only -notcontains $svc.key) { continue }

    $jar = Join-Path $root "$($svc.module)\target\$($svc.module)-0.0.1-SNAPSHOT.jar"
    if (-not (Test-Path $jar)) {
        Write-Warning "缺少 $jar，先跑 mvn -o -B -DskipTests package"
        continue
    }

    # 薄 jar 守卫：repackage 没跑时 jar 只有几十 KB、没有 Main-Class，
    # `java -jar` 会报「jar 中没有主清单属性」，日志里看不出是构建问题。
    # 正常 fat jar 都带 BOOT-INF，体积几十 MB。
    $sizeMb = [math]::Round((Get-Item $jar).Length / 1MB, 1)
    if ($sizeMb -lt 5) {
        Write-Warning "$($svc.name) 的 jar 只有 ${sizeMb}MB，像是没跑 spring-boot repackage（缺主清单）。先执行：mvn -pl $($svc.module) -DskipTests package"
        continue
    }

    # 端口被占：先停掉（只停本机监听该端口的进程）
    $conn = Get-NetTCPConnection -State Listen -LocalPort $svc.port -ErrorAction SilentlyContinue
    if ($conn) {
        Stop-Process -Id $conn.OwningProcess -Force -ErrorAction SilentlyContinue
        Write-Host "stopped old $($svc.name) (pid=$($conn.OwningProcess))"
        Start-Sleep -Seconds 2
    }

    Start-Process -FilePath (Join-Path $java 'bin\java.exe') `
        -ArgumentList '-Dfile.encoding=UTF-8', '-jar', $jar `
        -WorkingDirectory (Join-Path $root $svc.module) `
        -RedirectStandardOutput (Join-Path $logs "$($svc.name).out.log") `
        -RedirectStandardError  (Join-Path $logs "$($svc.name).err.log") `
        -WindowStyle Hidden
    Write-Host "started $($svc.name) -> http://127.0.0.1:$($svc.port)"
    $started += $svc
}

# -- 等健康检查 ------------------------------------------------
$deadline = (Get-Date).AddSeconds($WaitSeconds)
$pending = [System.Collections.ArrayList]::new()
$started | ForEach-Object { [void]$pending.Add($_) }
while ($pending.Count -gt 0 -and (Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 3
    foreach ($svc in @($pending)) {
        try {
            $status = (Invoke-WebRequest "http://127.0.0.1:$($svc.port)/health" -TimeoutSec 3 -UseBasicParsing).StatusCode
            if ($status -eq 200) {
                Write-Host "  UP   $($svc.name)"
                [void]$pending.Remove($svc)
            }
        } catch { }
    }
}
if ($pending.Count -gt 0) {
    Write-Warning ("未就绪: " + (($pending | ForEach-Object { $_.name }) -join ', ') + "；看 logs/*.err.log")
}

Write-Host ''
Write-Host "向量化: embedding=$env:KNOWLEDGE_EMBEDDING_ENABLED model=$env:KNOWLEDGE_EMBEDDING_MODEL qdrant=$env:QDRANT_ENABLED"
Write-Host '自检: curl -X POST http://127.0.0.1:8084/api/knowledge/embedding/probe'
