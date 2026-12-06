# ============================================================
# 创建 / 加固 Agent 只读账号 ticket_ro
#
# 背景：ticket_ro 原本是 GRANT SELECT ON ticket_agent.*，能读到 user.password
# （PBKDF2 哈希）与 audit_log 全表。Agent 侧 SQL 校验器是应用层防线，
# 一旦被绕过或有人拿账号直连，口令哈希就能被拖走。
# 本脚本把防线下沉到数据库：user 表只给列级授权，password 列物理不可读。
#
# 用法：
#   $env:MYSQL_PASSWORD='***'; powershell -ExecutionPolicy Bypass -File scripts\setup-ticket-ro.ps1
# 可选：$env:MYSQL_EXE（默认 D:\MySQL\MySQL Server 8.0\bin\mysql.exe）、$env:DB_NAME（默认 ticket_agent）
#
# 脚本会生成随机口令、执行授权，并打印需要写进 agent/.env 的 MYSQL_RO_PASSWORD。
# 脚本本身不保存口令。
# ============================================================
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$tpl = Join-Path $root "scripts\setup-ticket-ro.sql.tpl"
$mysqlExe = if ($env:MYSQL_EXE) { $env:MYSQL_EXE } else { "D:\MySQL\MySQL Server 8.0\bin\mysql.exe" }
$dbName = if ($env:DB_NAME) { $env:DB_NAME } else { "ticket_agent" }
if ($dbName -notmatch '^[A-Za-z0-9_]+$') {
    throw "DB_NAME 只能包含字母、数字和下划线：$dbName"
}
$mysqlPwd = $env:MYSQL_PASSWORD

if (-not $mysqlPwd) {
    throw "缺少 MYSQL_PASSWORD 环境变量。用法：`$env:MYSQL_PASSWORD='***'; .\scripts\setup-ticket-ro.ps1"
}
if (-not (Test-Path $mysqlExe)) { throw "找不到 mysql 客户端：$mysqlExe（可用 MYSQL_EXE 指定）" }

# 48 位随机十六进制，避免口令里出现需要转义的字符
$bytes = New-Object byte[] 24
[System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
$roPwd = ($bytes | ForEach-Object { $_.ToString("x2") }) -join ""

$sql = (Get-Content $tpl -Raw -Encoding UTF8).
    Replace('{{TICKET_RO_PASSWORD}}', $roPwd).
    Replace('{{DB_NAME}}', $dbName)
$tmp = [System.IO.Path]::GetTempFileName()
$credTmp = [System.IO.Path]::GetTempFileName()
# UTF8 无 BOM：mysql 客户端会把 BOM 当成 SQL 内容
[System.IO.File]::WriteAllText($tmp, $sql, (New-Object System.Text.UTF8Encoding($false)))
# 口令不放进进程命令行，避免被同机其他用户通过进程列表读取。
$escapedPwd = $mysqlPwd.Replace('\', '\\').Replace('"', '\"')
[System.IO.File]::WriteAllText($credTmp, "[client]`r`npassword=`"$escapedPwd`"`r`n",
    (New-Object System.Text.UTF8Encoding($false)))

try {
    $out = Get-Content $tmp -Raw -Encoding UTF8 |
        & $mysqlExe "--defaults-extra-file=$credTmp" -uroot -D $dbName -N 2>&1
    $mysqlExit = $LASTEXITCODE
} finally {
    Remove-Item $tmp, $credTmp -Force -ErrorAction SilentlyContinue
}
if ($mysqlExit -ne 0) {
    throw "mysql 执行失败（exit=$mysqlExit），未确认授权生效：$($out -join [Environment]::NewLine)"
}

$out | Where-Object { $_ -notmatch 'Using a password' } | ForEach-Object { Write-Host $_ }

Write-Host ""
Write-Host "=== 授权已生效 ===" -ForegroundColor Green
Write-Host "请把下面这行写进 agent\.env（替换原 MYSQL_RO_PASSWORD）：" -ForegroundColor Yellow
Write-Host "MYSQL_RO_PASSWORD=$roPwd"
Write-Host ""
Write-Host "然后重启 Agent API 与 Worker（它们启动时读 .env）。"
Write-Host ""
Write-Host "自检（应被拒绝）：" -ForegroundColor Cyan
Write-Host "  mysql -uticket_ro -p<口令> -D $dbName -e `"SELECT password FROM user LIMIT 1;`""
Write-Host "  期望：SELECT command denied ... for column 'password'"
