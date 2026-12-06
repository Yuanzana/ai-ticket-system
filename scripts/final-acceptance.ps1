# ============================================================
# 端到端验收脚本（覆盖架构评审清单中已落地项的关键断言）
#
# 用法：
#   pwsh -NoProfile -ExecutionPolicy Bypass -File scripts\final-acceptance.ps1
#
# 前置：Docker 中 ticket-redis(6380)、milvus-standalone(19530) 已运行（docker compose up -d）；
#       Nginx(80) / Prometheus(9090) 若在运行会额外验收，不在运行则记 SKIP。
# 必填环境变量：MYSQL_PASSWORD、REDIS_PASSWORD；可选：MYSQL_EXE、DB_NAME（默认 ticket_agent）、SKIP_PACKAGE=1
# 行为：启动后端 jar / Agent API / Agent Worker → 执行断言 → 停止应用进程（容器保持运行）
# 退出码：0 全部通过；1 存在失败项
# ============================================================
$ErrorActionPreference = "Continue"

$root       = Split-Path -Parent $PSScriptRoot
$backendDir = Join-Path $root "backend"
$agentDir   = Join-Path $root "agent"
$base       = "http://localhost:8080/api"
$mgmt       = "http://localhost:8081"
$agentBase  = "http://localhost:8000"
$nginxBase  = "http://localhost"
$promBase   = "http://localhost:9090"
$redisName  = "ticket-redis"
# 共享 Redis 已启用 requirepass：口令必须显式注入，不能在脚本里保留历史默认值
if (-not $env:REDIS_PASSWORD) {
    Write-Host "缺少 REDIS_PASSWORD 环境变量。用法：`$env:REDIS_PASSWORD='***'; .\scripts\final-acceptance.ps1"
    exit 1
}
$redisPwd   = $env:REDIS_PASSWORD
$mysqlExe   = if ($env:MYSQL_EXE) { $env:MYSQL_EXE } else { "D:\MySQL\MySQL Server 8.0\bin\mysql.exe" }
# 脚本不保存任何口令：MySQL 口令必须由环境变量提供
$mysqlPwd   = $env:MYSQL_PASSWORD
if (-not $mysqlPwd) {
    Write-Host "缺少 MYSQL_PASSWORD 环境变量。用法：`$env:MYSQL_PASSWORD='***'; .\scripts\final-acceptance.ps1"
    exit 1
}
$dbName     = if ($env:DB_NAME) { $env:DB_NAME } else { "ticket_agent" }
$jarPath    = Join-Path $backendDir "target\ticket-backend-1.0.0.jar"

# 内部令牌：优先环境变量，否则从 agent/.env 读取（脚本本身不保存密钥）
$internalToken = $env:INTERNAL_TOKEN
if (-not $internalToken) {
    $envFile = Join-Path $agentDir ".env"
    if (Test-Path $envFile) {
        # 必须显式 -Encoding UTF8：.env 是无 BOM 的 UTF8，PowerShell 5.1 默认按系统 ANSI(GBK) 读，
        # 中文注释的尾字节会把换行符一起吞掉，导致 (?m)^ 锚点在 INTERNAL_TOKEN 前失效（A14 恒为 -1）。
        # 用 -Raw 整读再正则：逐行 Where-Object 在部分编码/换行下取不到值（A14 曾因此恒为 -1）
        $envText = Get-Content $envFile -Raw -Encoding UTF8 -ErrorAction SilentlyContinue
        if ($envText -and $envText -match '(?m)^\s*INTERNAL_TOKEN\s*=\s*(\S+)') {
            $internalToken = $Matches[1].Trim()
        }
    }
}

$results = @()

function Add-Check($id, $name, $ok, $detail, $skip = $false) {
    $tag = if ($skip) { "SKIP" } elseif ($ok) { "PASS" } else { "FAIL" }
    $script:results += [pscustomobject]@{ ID = $id; Item = $name; Result = $tag; Detail = $detail }
    Write-Host ("[{0}] {1} {2} :: {3}" -f $tag, $id, $name, $detail)
}

function Api($method, $path, $token, $bodyObj, $extraHeaders) {
    $headers = @{}
    if ($token) { $headers["Authorization"] = "Bearer $token" }
    if ($extraHeaders) {
        foreach ($k in $extraHeaders.Keys) { $headers[$k] = $extraHeaders[$k] }
    }
    $params = @{
        Uri = "$base$path"; Method = $method; Headers = $headers; TimeoutSec = 90
    }
    if ($null -ne $bodyObj) {
        $params.ContentType = "application/json;charset=UTF-8"
        # 直接在这里构造 byte[]：若经由函数返回，PowerShell 会把数组展开成 Object[]，
        # 传给 Invoke-RestMethod 后会变成 "123 34 ..." 这样的文本，导致 JSON 解析失败。
        $params.Body = [System.Text.Encoding]::UTF8.GetBytes(($bodyObj | ConvertTo-Json -Compress))
    }
    return Invoke-RestMethod @params
}

function Status-Of($scriptBlock) {
    try { & $scriptBlock | Out-Null; return 200 }
    catch {
        if ($_.Exception.Response) { return [int]$_.Exception.Response.StatusCode }
        return 0
    }
}

# 任意 URL 的状态码（用于 Nginx / Agent / Prometheus）
function Http-Status($method, $url, $headers, $body) {
    try {
        $p = @{ Uri = $url; Method = $method; Headers = $headers; TimeoutSec = 15; UseBasicParsing = $true }
        if ($null -ne $body) { $p.ContentType = "application/json"; $p.Body = $body }
        $r = Invoke-WebRequest @p
        return [int]$r.StatusCode
    } catch {
        if ($_.Exception.Response) { return [int]$_.Exception.Response.StatusCode }
        return 0
    }
}

function Login($user, $pwd) {
    return Api "POST" "/user/login" $null @{ username = $user; password = $pwd }
}

function Login-RateKey([string]$scope, [string]$username) {
    # 与 UserService 一致：对用户名做 SHA-256 后再作为 Redis key。
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $hash = [System.BitConverter]::ToString(
            $sha.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($username))
        ).Replace("-", "").ToLowerInvariant()
        return "ticket:rl:login:${scope}:$hash"
    } finally {
        $sha.Dispose()
    }
}

function Redis-Cmd([string[]]$cmd) {
    # -a 传密码 + --no-auth-warning 抑制 "Using a password" 警告
    return (& docker exec $redisName redis-cli -a $redisPwd --no-auth-warning @cmd) 2>$null
}

function Sql($sql) {
    $previousMysqlPwd = $env:MYSQL_PWD
    try {
        $env:MYSQL_PWD = $mysqlPwd
        return (& $mysqlExe -uroot -D $dbName -N -e $sql) 2>$null
    } finally {
        $env:MYSQL_PWD = $previousMysqlPwd
    }
}

function Port-Listening($port) {
    return (Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue | Measure-Object).Count -gt 0
}

function Stop-AppProcesses {
    foreach ($port in @(8080, 8000, 8001)) {
        $owner = (Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue).OwningProcess
        if ($owner) { Stop-Process -Id $owner -Force -ErrorAction SilentlyContinue }
    }
    Get-CimInstance Win32_Process |
        Where-Object { $_.CommandLine -like "*app.worker*" } |
        ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
    Start-Sleep -Seconds 2
}

Write-Host "=== 1. 启动服务 ==="
Stop-AppProcesses

# 每次重新打包：验收必须针对当前源码，复用旧 jar 会让断言结果不可复现（曾漏掉 SecretGuard.class）
if ($env:SKIP_PACKAGE -ne "1") {
    Write-Host "重新打包后端 jar（mvn -q -DskipTests package）"
    Push-Location $backendDir
    & mvn -q -DskipTests package 2>&1 | Out-Null
    Pop-Location
}
if (-not (Test-Path $jarPath)) {
    Write-Host "后端 jar 仍不存在，请先在 backend 目录执行 mvn package"
    exit 1
}

# 密钥通过环境变量注入，不写进命令行
$env:INTERNAL_TOKEN = $internalToken
Start-Process -FilePath "java" `
    -ArgumentList "-jar", $jarPath, "--spring.profiles.active=dev" `
    -WorkingDirectory $backendDir `
    -RedirectStandardOutput "$backendDir\target\final.log" `
    -RedirectStandardError "$backendDir\target\final.err" | Out-Null

Start-Process -FilePath "$agentDir\.venv\Scripts\python.exe" `
    -ArgumentList "main.py" -WorkingDirectory $agentDir `
    -RedirectStandardOutput "$agentDir\.final-api.log" `
    -RedirectStandardError "$agentDir\.final-api.err" | Out-Null

Start-Process -FilePath "$agentDir\.venv\Scripts\python.exe" `
    -ArgumentList "-m", "app.worker" -WorkingDirectory $agentDir `
    -RedirectStandardOutput "$agentDir\.final-worker.log" `
    -RedirectStandardError "$agentDir\.final-worker.err" | Out-Null

$ready = $false
for ($i = 0; $i -lt 120; $i++) {
    Start-Sleep -Seconds 1
    $b = Port-Listening 8080
    $a = Port-Listening 8000
    # Worker 就绪判据：指标端口已监听（预热在指标端口之前完成）或日志出现「预热完成」
    $w = (Port-Listening 8001) -or (Select-String -Path "$agentDir\.final-worker.err","$agentDir\.final-worker.log" -Pattern "预热完成" -Quiet -ErrorAction SilentlyContinue)
    if ($b -and $a -and $w) { $ready = $true; break }
}
Add-Check "A0" "服务就绪" $ready "backend=$b api=$a workerReady=$w wait=${i}s"
if (-not $ready) {
    Write-Host "服务未就绪，终止验收（可查看 backend\target\final.log 与 agent\.final-*.err）"
    Stop-AppProcesses
    exit 1
}

# 清理限流计数，避免历史调用影响断言（对话限流 20 次/小时，验收会消耗 2 次）
# 限流器已改为滑动窗口（Redis ZSET）+ 按维度拆键，每个键还有一个 :seq 伴随键，都要一起删
@(
    # 登录：账号维度只统计失败；不存在的账号走 ghost 独立键；另有 IP 维度
    (Login-RateKey "user" "employee"), (Login-RateKey "user" "employee2"), (Login-RateKey "user" "admin"),
    (Login-RateKey "ghost" "employee"), (Login-RateKey "ghost" "employee2"), (Login-RateKey "ghost" "admin"),
    "ticket:rl:login:ip:127.0.0.1", "ticket:rl:login:ip:::1", "ticket:rl:login:ip:unknown",
    "ticket:rl:submit:1", "ticket:rl:submit:2", "ticket:rl:chat:1"
) | ForEach-Object { Redis-Cmd @("DEL", $_, "$($_):seq") | Out-Null }

Write-Host "=== 2. 健康检查与认证 ==="
# 管理端点在独立端口 8081，不再经 /api 暴露
$health = Invoke-RestMethod -Uri "$mgmt/actuator/health" -TimeoutSec 15
Add-Check "A1" "健康检查" ($health.status -eq "UP" -and $health.components.redis.status -eq "UP" -and $health.components.db.status -eq "UP") `
    "overall=$($health.status) redis=$($health.components.redis.status) db=$($health.components.db.status) agent=$($health.components.agent.status)"

$employee  = Login "employee" "123456"
$admin     = Login "admin" "admin123"
$employee2 = Login "employee2" "123456"
Add-Check "A2" "三类账号登录" ($employee.code -eq 200 -and $admin.code -eq 200 -and $employee2.code -eq 200) `
    "employee=$($employee.code) admin=$($admin.code) employee2=$($employee2.code)"

$empToken  = $employee.data.token
$adminToken = $admin.data.token
$emp2Token = $employee2.data.token

# 伪造身份头不再被信任：带 X-User-Id/X-User-Role 但无令牌 → 401
$forged = Status-Of { Api "GET" "/ticket?page=1&size=10" $null $null @{ "X-User-Id" = "3"; "X-User-Role" = "admin" } }
Add-Check "A2b" "伪造身份头无效" ($forged -eq 401) "status=$forged"

Write-Host "=== 3. 异步分析与幂等 ==="
$unique  = [guid]::NewGuid().ToString('N').Substring(0, 8)
$title   = "验收-$unique"
$idemKey = [guid]::NewGuid().ToString()
$sw = [System.Diagnostics.Stopwatch]::StartNew()
$created = Api "POST" "/ticket" $empToken @{ title = $title; description = "笔记本开机后蓝屏，错误码 MEMORY_MANAGEMENT，重启两次仍复现"; faultType = "hardware" } @{ "Idempotency-Key" = $idemKey }
$sw.Stop()
$tid = $created.data.id
Add-Check "A3" "提交秒回 + 用户类型落库" ($created.data.aiStatus -eq "QUEUED" -and $sw.ElapsedMilliseconds -lt 1000 -and $created.data.faultType -eq "hardware") `
    "id=$tid aiStatus=$($created.data.aiStatus) faultType=$($created.data.faultType) cost=$($sw.ElapsedMilliseconds)ms"

$duplicated = Api "POST" "/ticket" $empToken @{ title = $title; description = "笔记本开机后蓝屏，错误码 MEMORY_MANAGEMENT，重启两次仍复现" } @{ "Idempotency-Key" = $idemKey }
$dbCount = (Sql "select count(*) from ticket where title='$title';").Trim()
Add-Check "A4" "提交幂等" ($duplicated.data.id -eq $tid -and $dbCount -eq "1") `
    "sameId=$($duplicated.data.id -eq $tid) dbCount=$dbCount"

$sw2 = [System.Diagnostics.Stopwatch]::StartNew()
$aiStatus = ""
for ($i = 0; $i -lt 360; $i++) {   # 最多 180s：机器冷启动时 Worker 需先预热 Embedding（约 70s）
    Start-Sleep -Milliseconds 500
    $s = Api "GET" "/ticket/$tid/ai-status" $empToken $null $null
    if ($s.data.aiStatus -in @("DONE", "FAILED")) { $aiStatus = $s.data.aiStatus; break }
}
$sw2.Stop()
# 终态后拉完整详情（轻量接口只含 id/aiStatus/aiError）
$full = Api "GET" "/ticket/$tid" $empToken $null $null
Add-Check "A5" "异步分析完成" ($aiStatus -eq "DONE" -and $full.data.aiStatus -eq "DONE") `
    "status=$aiStatus elapsed=$($sw2.ElapsedMilliseconds)ms faultType=$($full.data.faultType) suggestionLen=$("$($full.data.aiSuggestion)".Length) aiError=$($s.data.aiError)"

Write-Host "=== 4. 会话吊销 ==="
$tempLogin = Login "employee" "123456"
$tempToken = $tempLogin.data.token
$before = Status-Of { Api "GET" "/user/me" $tempToken $null $null }
Api "POST" "/user/logout" $tempToken $null $null | Out-Null
$after = Status-Of { Api "GET" "/user/me" $tempToken $null $null }
$blackKeys = (Redis-Cmd @("KEYS", "ticket:auth:black:*")) | Measure-Object
Add-Check "A6" "登出后令牌失效" ($before -eq 200 -and $after -eq 401 -and $blackKeys.Count -ge 1) `
    "before=$before after=$after blacklistKeys=$($blackKeys.Count)"

Write-Host "=== 5. 数据权限 ==="
$permTitle = "权限-$unique"
$permTicket = Api "POST" "/ticket" $emp2Token @{ title = $permTitle; description = "财务系统无法导出报表，点击导出无响应" } @{ "Idempotency-Key" = [guid]::NewGuid().ToString() }
$pid2 = $permTicket.data.id
$cross = Status-Of { Api "GET" "/ticket/$pid2" $empToken $null $null }
$listEmp = Api "GET" "/ticket?page=1&size=100" $empToken $null $null
$empIds = @($listEmp.data.list | ForEach-Object { $_.id })
$listAdmin = Api "GET" "/ticket?page=1&size=100" $adminToken $null $null
$adminIds = @($listAdmin.data.list | ForEach-Object { $_.id })
Add-Check "A7" "员工越权拦截（读）" ($cross -eq 403 -and ($empIds -notcontains $pid2) -and ($adminIds -contains $pid2)) `
    "cross=$cross employeeTotal=$($listEmp.data.total) adminTotal=$($listAdmin.data.total)"

Write-Host "=== 5b. 字段级更新权限 ==="
$detail0 = Api "GET" "/ticket/$pid2" $emp2Token $null $null
$ver0 = $detail0.data.version
# 提交人（PENDING）不能写处理结果 / 改状态；非提交人更不能
$ownResolution = Status-Of { Api "PUT" "/ticket/$pid2" $emp2Token @{ resolution = "should-403"; version = $ver0 } $null }
$ownStatus     = Status-Of { Api "PUT" "/ticket/$pid2" $emp2Token @{ status = "PROCESSING"; version = $ver0 } $null }
$otherClose    = Status-Of { Api "PUT" "/ticket/$pid2" $empToken @{ status = "CLOSED"; version = $ver0 } $null }
$illegalField  = Status-Of { Api "PUT" "/ticket/$pid2" $adminToken @{ assignee = "someone"; version = $ver0 } $null }
Add-Check "A7b" "员工越权写拦截（403）" ($ownResolution -eq 403 -and $ownStatus -eq 403 -and $otherClose -eq 403) `
    "submitterResolution=$ownResolution submitterStatus=$ownStatus nonSubmitterClose=$otherClose (admin unknown-field=$illegalField, 仅记录)"

Write-Host "=== 6. 乐观锁 / 状态机 / 审计（管理员） ==="
$detail = Api "GET" "/ticket/$pid2" $adminToken $null $null
$ver = $detail.data.version
$updateOk = Api "PUT" "/ticket/$pid2" $adminToken @{ resolution = "lock-ok"; version = $ver } $null
$staleStatus = Status-Of { Api "PUT" "/ticket/$pid2" $adminToken @{ resolution = "lock-stale"; version = $ver } $null }
Add-Check "A8" "乐观锁冲突 + 增量更新" ($updateOk.code -eq 200 -and $staleStatus -eq 409 -and $updateOk.data.resolution -eq "lock-ok") `
    "version=$ver newVersion=$($updateOk.data.version) staleStatus=$staleStatus"

$ver2 = $updateOk.data.version
$closeStatus  = Status-Of { Api "PUT" "/ticket/$pid2" $adminToken @{ status = "CLOSED"; version = $ver2 } $null }
$reopenStatus = Status-Of { Api "PUT" "/ticket/$pid2" $adminToken @{ status = "PENDING" } $null }
$auditCount = (Sql "select count(*) from ticket_log where ticket_id=$pid2;").Trim()
Add-Check "A9" "状态机与审计" ($closeStatus -eq 200 -and $reopenStatus -eq 409 -and [int]$auditCount -ge 1) `
    "close=$closeStatus reopen=$reopenStatus auditRows=$auditCount"

Write-Host "=== 6b. 员工确认关闭（RESOLVED → CLOSED） ==="
$ownTicket = Api "POST" "/ticket" $emp2Token @{ title = "确认关闭-$unique"; description = "显示器间歇黑屏，更换线缆后恢复" } @{ "Idempotency-Key" = [guid]::NewGuid().ToString() }
$oid = $ownTicket.data.id
$od = Api "GET" "/ticket/$oid" $adminToken $null $null
$resolved = Status-Of { Api "PUT" "/ticket/$oid" $adminToken @{ status = "RESOLVED"; resolution = "已更换线缆"; version = $od.data.version } $null }
$od2 = Api "GET" "/ticket/$oid" $emp2Token $null $null
$confirmClose = Status-Of { Api "PUT" "/ticket/$oid" $emp2Token @{ status = "CLOSED"; version = $od2.data.version } $null }
$od3 = Api "GET" "/ticket/$oid" $emp2Token $null $null
Add-Check "A9b" "提交人确认关闭" ($resolved -eq 200 -and $confirmClose -eq 200 -and $od3.data.status -eq "CLOSED") `
    "adminResolve=$resolved submitterClose=$confirmClose finalStatus=$($od3.data.status)"

Write-Host "=== 7. 限流 ==="
# 限流器已改为滑动窗口（Redis ZSET：score=毫秒时间戳，member 唯一），
# 旧的「SET 字符串计数器」预置方式对 ZSET 无效（Lua 会 WRONGTYPE → 降级进程内计数 → 断言失败）。
$nowMs = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
# 登录账号维度：只统计失败，上限 10 次/15min → 预置 10 条即触发 429（即使密码正确也会被拦）
$employee2RateKey = Login-RateKey "user" "employee2"
1..10 | ForEach-Object { Redis-Cmd @("ZADD", $employee2RateKey, "$nowMs", "seed-$_") | Out-Null }
$loginLimited = Status-Of { Login "employee2" "123456" }
Redis-Cmd @("DEL", $employee2RateKey, "$($employee2RateKey):seq") | Out-Null
# 提交维度：上限 10 次/1min
1..10 | ForEach-Object { Redis-Cmd @("ZADD", "ticket:rl:submit:2", "$nowMs", "seed-$_") | Out-Null }
$submitLimited = Status-Of { Api "POST" "/ticket" $emp2Token @{ title = "限流-$unique"; description = "不应被创建" } $null }
Redis-Cmd @("DEL", "ticket:rl:submit:2", "ticket:rl:submit:2:seq") | Out-Null
Add-Check "A10" "登录与提交限流" ($loginLimited -eq 429 -and $submitLimited -eq 429) `
    "login=$loginLimited submit=$submitLimited"

Write-Host "=== 8. 知识向量化与对账（Outbox 异步） ==="
$kbTitle = "验收知识-$unique"
$kb = Api "POST" "/knowledge" $adminToken @{ title = $kbTitle; content = "VPN 连接失败时先检查客户端版本与证书有效期，再确认账号是否锁定。"; category = "network" } $null
$kbId = $kb.data.id
# 保存只落库 + 入队，vectorId 由 Worker 异步补写：轮询最多 60 秒
$kbVector = ""
for ($i = 0; $i -lt 60; $i++) {
    $kbVector = (Sql "select ifnull(vector_id,'') from knowledge where id=$kbId;").Trim()
    if ($kbVector.Length -gt 0) { break }
    Start-Sleep -Seconds 1
}
Add-Check "A11" "知识异步向量化" ($kbVector.Length -gt 0) `
    "knowledgeId=$kbId vectorId=$($kbVector.Substring(0, [Math]::Min(16, $kbVector.Length)))... wait=${i}s"

$staleTitle = "对账-$unique"
Sql "INSERT INTO knowledge(title,content,category,created_by,create_time,update_time) VALUES('$staleTitle','用于验收向量补偿','network',3,NOW(),NOW());" | Out-Null
$staleId = (Sql "select id from knowledge where title='$staleTitle';").Trim()
$r1 = Api "POST" "/knowledge/reconcile" $adminToken $null $null
$staleVector = ""
for ($i = 0; $i -lt 60; $i++) {
    $staleVector = (Sql "select ifnull(vector_id,'') from knowledge where id=$staleId;").Trim()
    if ($staleVector.Length -gt 0) { break }
    Start-Sleep -Seconds 1
}
$r2 = Api "POST" "/knowledge/reconcile" $adminToken $null $null
Add-Check "A12" "向量对账自愈" ($r1.data.staleFound -ge 1 -and $r2.data.staleFound -eq 0 -and $staleVector.Length -gt 0) `
    "staleFound=$($r1.data.staleFound) created=$($r1.data.tasksCreated) secondStale=$($r2.data.staleFound) pending=$($r2.data.pendingTasks) vectorIdOk=$($staleVector.Length -gt 0) wait=${i}s"

Write-Host "=== 9. 缓存与队列状态 ==="
Api "GET" "/ticket/$tid" $empToken $null $null | Out-Null
$detailKeys = @(Redis-Cmd @("KEYS", "ticket:detail:*"))
$authKeys = @(Redis-Cmd @("KEYS", "ticket:auth:*"))
$aiKeys = @(Redis-Cmd @("KEYS", "ticket:ai:*"))
$pending = (Redis-Cmd @("XPENDING", "ticket:analyze", "ai-workers") | Select-Object -First 1)
$policy = (Redis-Cmd @("CONFIG", "GET", "maxmemory-policy") | Select-Object -Last 1)
Add-Check "A13" "缓存 / 队列 / 淘汰策略" ($detailKeys.Count -ge 1 -and $aiKeys.Count -ge 1 -and "$pending".Trim() -eq "0" -and "$policy".Trim() -eq "volatile-lru") `
    "detailKeys=$($detailKeys.Count) authKeys=$($authKeys.Count) aiKeys=$($aiKeys.Count) pending=$pending policy=$policy"

Write-Host "=== 9b. Agent 服务间鉴权与指标 ==="
$noToken = Http-Status "POST" "$agentBase/agent/analyze" @{} "{}"
$badToken = Http-Status "POST" "$agentBase/agent/analyze" @{ "X-Internal-Token" = "wrong-token" } "{}"
# 正确令牌 + 空请求体 → 422（参数校验失败），证明鉴权层已放行且不会真正调用 LLM
$goodToken = if ($internalToken) { Http-Status "POST" "$agentBase/agent/analyze" @{ "X-Internal-Token" = $internalToken } "{}" } else { -1 }
Add-Check "A14" "Agent 内部令牌鉴权" ($noToken -eq 401 -and $badToken -eq 401 -and $goodToken -eq 422) `
    "noToken=$noToken badToken=$badToken goodToken=$goodToken (期望 422=通过鉴权进入参数校验)"

$apiMetrics  = (Http-Status "GET" "$agentBase/metrics" @{} $null) -eq 200
$workerMetrics = (Http-Status "GET" "http://localhost:8001/metrics" @{} $null) -eq 200
$backendMetrics = (Http-Status "GET" "$mgmt/actuator/prometheus" @{} $null) -eq 200
Add-Check "A15" "三端 Prometheus 指标端点" ($apiMetrics -and $workerMetrics -and $backendMetrics) `
    "agent8000=$apiMetrics worker8001=$workerMetrics backend8081=$backendMetrics"

Write-Host "=== 9c. Nginx 统一入口（未运行则 SKIP） ==="
if (Port-Listening 80) {
    # 注意：PowerShell 的 $HOME 是只读自动变量，这里不能叫 $home
    $homeStatus = Http-Status "GET" "$nginxBase/" @{} $null
    $spa = Http-Status "GET" "$nginxBase/ticket/list" @{} $null
    $agentBlocked = Http-Status "GET" "$nginxBase/agent/health" @{} $null
    $internalBlocked = Http-Status "POST" "$nginxBase/api/internal/ticket/1/ai-result" @{} "{}"
    $apiViaNginx = Http-Status "GET" "$nginxBase/api/ticket?page=1&size=10" @{} $null
    Add-Check "A16" "Nginx 托管 + 反代 + 内部路径屏蔽" ($homeStatus -eq 200 -and $spa -eq 200 -and $agentBlocked -eq 404 -and $internalBlocked -eq 404 -and $apiViaNginx -eq 401) `
        "home=$homeStatus spa=$spa agentBlocked=$agentBlocked internalBlocked=$internalBlocked apiNoAuth=$apiViaNginx"
} else {
    Add-Check "A16" "Nginx 统一入口" $true "端口 80 未监听（docker compose up -d nginx 后可验收）" $true
}

Write-Host "=== 9d. Prometheus 抓取目标（未运行则 SKIP） ==="
if (Port-Listening 9090) {
    $targetsUp = $false
    $desc = ""
    for ($i = 0; $i -lt 4; $i++) {
        try {
            $t = Invoke-RestMethod -Uri "$promBase/api/v1/targets" -TimeoutSec 15
            $jobs = $t.data.activeTargets | Where-Object { $_.labels.job -in @("ticket-backend", "ticket-agent", "ticket-worker") }
            $desc = ($jobs | ForEach-Object { "$($_.labels.job)=$($_.health)" }) -join " "
            if ($jobs.Count -ge 3 -and @($jobs | Where-Object { $_.health -ne "up" }).Count -eq 0) { $targetsUp = $true; break }
        } catch { $desc = "prometheus api 不可达" }
        Start-Sleep -Seconds 5
    }
    Add-Check "A17" "Prometheus 抓取 backend/agent/worker" $targetsUp $desc
} else {
    Add-Check "A17" "Prometheus 抓取目标" $true "端口 9090 未监听（docker compose up -d 后可验收）" $true
}

Write-Host "=== 9e. Agent 独占 Redis 与对话记忆 ==="
# 独占实例密码从 agent/.env 的 AGENT_REDIS_URL 解析（脚本不保存密钥）
$agentRedisPwd = ""
$agentRedisLine = Get-Content (Join-Path $agentDir ".env") | Where-Object { $_ -match '^AGENT_REDIS_URL=' } | Select-Object -First 1
if ($agentRedisLine -match '^AGENT_REDIS_URL=redis://:([^@]+)@') { $agentRedisPwd = $Matches[1] }
$agentRedisName = "ticket-agent-redis"
$agentRedisExists = (docker ps --filter "name=$agentRedisName" --format "{{.Names}}" | Measure-Object).Count -gt 0
if ($agentRedisExists -and $agentRedisPwd) {
    $noAuth = (& docker exec $agentRedisName redis-cli ping 2>&1 | Select-Object -First 1)
    $authOk = (& docker exec $agentRedisName redis-cli -a $agentRedisPwd --no-auth-warning ping 2>$null)
    $agentPolicy = (& docker exec $agentRedisName redis-cli -a $agentRedisPwd --no-auth-warning CONFIG GET maxmemory-policy 2>$null | Select-Object -Last 1)
    $agentHealth = Invoke-RestMethod -Uri "$agentBase/health" -TimeoutSec 10
    Add-Check "A18" "Agent 独占 Redis（密码 + noeviction + 健康探活）" ("$noAuth" -match "NOAUTH" -and "$authOk" -eq "PONG" -and "$agentPolicy".Trim() -eq "noeviction" -and $agentHealth.agentRedis -eq $true -and $agentHealth.redis -eq $true) `
        "noAuth=$noAuth auth=$authOk policy=$agentPolicy health.redis=$($agentHealth.redis) health.agentRedis=$($agentHealth.agentRedis)"
} else {
    Add-Check "A18" "Agent 独占 Redis（密码 + noeviction）" $true "容器未运行或 .env 未配置密码（docker compose up -d 后可验收）" $true
}

# 两轮对话验证记忆：第一轮记住暗号，第二轮追问；再查历史接口与清空
$memSid = "acc-" + [guid]::NewGuid().ToString('N').Substring(0, 8)
$codeWord = "蓝鲸" + (Get-Random -Minimum 100 -Maximum 999)
$m1 = Api "POST" "/chat" $empToken @{ sessionId = $memSid; message = "请记住暗号是「$codeWord」，只回复：好的" } $null
$m2 = Api "POST" "/chat" $empToken @{ sessionId = $memSid; message = "我刚告诉你的暗号是什么？只回复暗号本身" } $null
$memOk = $m1.code -eq 200 -and $m2.code -eq 200 -and "$($m2.data.reply)" -like "*$codeWord*"
$hist = Api "GET" "/chat/history?sessionId=$memSid" $empToken $null $null
$histCount = @($hist.data.messages).Count
$cleared = Api "DELETE" "/chat/history?sessionId=$memSid" $empToken $null $null
$histAfter = Api "GET" "/chat/history?sessionId=$memSid" $empToken $null $null
$reply2 = "$($m2.data.reply)"
$reply2Short = if ($reply2.Length -gt 30) { $reply2.Substring(0, 30) } else { $reply2 }
Add-Check "A19" "多轮对话记忆 + 历史恢复 + 清空" ($memOk -and $histCount -ge 4 -and $cleared.data.success -eq $true -and @($histAfter.data.messages).Count -eq 0) `
    "turn2Reply=$reply2Short remembered=$memOk historyBefore=$histCount cleared=$($cleared.data.success) historyAfter=$(@($histAfter.data.messages).Count)"

# 会话列表：同一用户连开 6 个会话 → 只保留最近 5 个，最早的被删；会话归属：别人看不到；删除后从列表消失
$sids = @(); foreach ($i in 1..6) { $sids += "list-" + [guid]::NewGuid().ToString('N').Substring(0, 8) }
foreach ($s in $sids) {
    Api "POST" "/chat" $empToken @{ sessionId = $s; message = "会话列表测试，只回复：好" } $null | Out-Null
}
$listResp = Api "GET" "/chat/sessions" $empToken $null $null
$listIds = @($listResp.data.sessions | ForEach-Object { $_.sessionId })
$evictedHistory = Api "GET" "/chat/history?sessionId=$($sids[0])" $empToken $null $null
$firstTitle = "$($listResp.data.sessions[0].title)"
# 员工 2 读员工 1 的会话：应为空（归属校验）
$emp2Login2 = Login "employee2" "123456"
$crossHistory = Api "GET" "/chat/history?sessionId=$($sids[5])" $emp2Login2.data.token $null $null
$delSess = Api "DELETE" "/chat/history?sessionId=$($sids[5])" $empToken $null $null
$listAfter = Api "GET" "/chat/sessions" $empToken $null $null
$listOk = $listResp.code -eq 200 -and $listIds.Count -eq 5 -and $listIds[0] -eq $sids[5] -and $listIds -notcontains $sids[0] `
    -and @($evictedHistory.data.messages).Count -eq 0 -and $firstTitle.Length -gt 0 `
    -and @($crossHistory.data.messages).Count -eq 0 -and $delSess.data.success -eq $true -and @($listAfter.data.sessions).Count -eq 4
Add-Check "A20" "会话列表（保留 5 个 + 归属校验 + 删除）" $listOk `
    "maxSessions=$($listResp.data.maxSessions) count=$($listIds.Count) newestFirst=$($listIds[0] -eq $sids[5]) oldestEvicted=$($listIds -notcontains $sids[0]) evictedHistory=$(@($evictedHistory.data.messages).Count) crossUserHistory=$(@($crossHistory.data.messages).Count) afterDelete=$(@($listAfter.data.sessions).Count)"
# 清理：删掉剩余测试会话
foreach ($s in $sids[1..4]) { Api "DELETE" "/chat/history?sessionId=$s" $empToken $null $null | Out-Null }

# 对话 Agent 外部工具：健康检查里的三类开关；真实对话触发 SQL 只读统计 + Prometheus MCP 查询，结果与真值比对
$toolHealth = Invoke-RestMethod -Uri "$agentBase/health" -TimeoutSec 10
$mcpOk = "$($toolHealth.tools.prometheusMcp)" -match '^ok\((\d+) tools\)' -and [int]$Matches[1] -eq 5
$sqlSid = "tool-" + [guid]::NewGuid().ToString('N').Substring(0, 8)
$promSid = "tool-" + [guid]::NewGuid().ToString('N').Substring(0, 8)
$sqlReply = Api "POST" "/chat" $adminToken @{ sessionId = $sqlSid; message = "请用 SQL 只读工具统计 ticket 表里一共有多少条工单，只回复数字" } $null
$promReply = Api "POST" "/chat" $empToken @{ sessionId = $promSid; message = "请查询 Prometheus 监控里 count(up) 的值，只回复数字" } $null
$sqlCalls = @($sqlReply.data.toolCalls | Where-Object { $_.tool -eq "sql_readonly_query" -and $_.success -eq $true })
$promCalls = @($promReply.data.toolCalls | Where-Object { "$($_.tool)" -match '^prometheus_+execute_query$' -and $_.success -eq $true })
$sqlTruth = [int]((Sql "SELECT COUNT(*) FROM ticket").Trim())
try { $promTruth = [int](Invoke-RestMethod -Uri "http://127.0.0.1:9090/api/v1/query?query=count(up)" -TimeoutSec 10).data.result[0].value[1] } catch { $promTruth = -1 }
$toolsOk = $mcpOk -and "$($toolHealth.tools.mysqlReadonly)" -eq "on" -and "$($toolHealth.tools.webSearch)" -eq "on" `
    -and $sqlCalls.Count -ge 1 -and $promCalls.Count -ge 1 -and "$($sqlReply.data.reply)" -match "\b$sqlTruth\b" -and $promTruth -ge 0 -and "$($promReply.data.reply)" -match "\b$promTruth\b"
Add-Check "A21" "Agent 外部工具（Prometheus MCP 只读 5 个 + MySQL 只读统计）" $toolsOk `
    "mcp=$($toolHealth.tools.prometheusMcp) mysql=$($toolHealth.tools.mysqlReadonly) web=$($toolHealth.tools.webSearch) sqlTool=$($sqlCalls.Count) replyContains=$sqlTruth promTool=$($promCalls.Count) promTruth=$promTruth"
foreach ($s in @($sqlSid, $promSid)) { Api "DELETE" "/chat/history?sessionId=$s" $adminToken $null $null | Out-Null }

# 联网搜索：模型应调用 web_search 并在回答里给出来源链接
$webSid = "tool-" + [guid]::NewGuid().ToString('N').Substring(0, 8)
$webReply = Api "POST" "/chat" $empToken @{ sessionId = $webSid; message = "请联网搜索 DeepSeek API 官方文档的更新日志页面地址，只回复这个网址" } $null
$webCalls = @($webReply.data.toolCalls | Where-Object { $_.tool -eq "web_search" -and $_.success -eq $true })
$webOk = $webCalls.Count -ge 1 -and "$($webReply.data.reply)" -match 'https?://'
Add-Check "A22" "Agent 联网搜索（DeepSeek Search，按次计费）" $webOk "webTool=$($webCalls.Count) replyHasLink=$("$($webReply.data.reply)" -match 'https?://')"
Api "DELETE" "/chat/history?sessionId=$webSid" $empToken $null $null | Out-Null

Write-Host "=== 10. 停止应用进程 ==="
Stop-AppProcesses

$failed = @($results | Where-Object { $_.Result -eq "FAIL" }).Count
$skipped = @($results | Where-Object { $_.Result -eq "SKIP" }).Count
Write-Host ""
Write-Host "=== 验收汇总 ==="
$results | Format-Table -AutoSize
Write-Host ("TOTAL={0} PASS={1} FAIL={2} SKIP={3}" -f $results.Count, ($results.Count - $failed - $skipped), $failed, $skipped)
if ($failed -gt 0) { exit 1 }
exit 0
