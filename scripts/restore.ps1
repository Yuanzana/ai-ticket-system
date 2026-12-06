# ============================================================
# 恢复脚本（第二阶段）：从 backup.ps1 的产物还原
#
# 用法：
#   $env:MYSQL_PASSWORD='***'; powershell -ExecutionPolicy Bypass -File scripts\restore.ps1 -BackupDir backups\20261205-220000
#
# 风险提示：
#   * 数据库会被整体覆盖（mysqldump 的 DROP TABLE 会删掉当前表），务必先停掉后端与 Worker；
#   * Flyway 迁移没有 undo：恢复后如果备份版本比当前代码旧，需要评估是否回滚代码或补迁移；
#   * 脚本默认交互确认；批量/自动化场景可加 -Force。
# ============================================================
param(
    [Parameter(Mandatory = $true)][string]$BackupDir,
    [switch]$Force
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
if (-not (Test-Path $BackupDir)) { throw "备份目录不存在：$BackupDir" }
if (-not $env:MYSQL_PASSWORD) { throw "缺少 MYSQL_PASSWORD 环境变量" }

$manifest = Join-Path $BackupDir "manifest.txt"
if (Test-Path $manifest) {
    Write-Host "== 备份清单 =="
    Get-Content $manifest | ForEach-Object { Write-Host "  $_" }
}

if (-not $Force) {
    $answer = Read-Host "确认覆盖当前数据库与数据目录？输入 yes 继续"
    if ($answer -ne "yes") { Write-Host "已取消"; exit 0 }
}

# 1) 数据库
$mysqlExe = if ($env:MYSQL_EXE) { $env:MYSQL_EXE }
            elseif (Get-Command mysql.exe -ErrorAction SilentlyContinue) { (Get-Command mysql.exe).Source }
            else { Join-Path $env:ProgramFiles "MySQL\MySQL Server 8.0\bin\mysql.exe" }
$dbName = if ($env:DB_NAME) { $env:DB_NAME } else { "ticket_agent" }

Write-Host "==> 恢复数据库 $dbName"
$previousMysqlPwd = $env:MYSQL_PWD
try {
    # 不把口令放进命令行，避免通过进程列表泄露。
    $env:MYSQL_PWD = $env:MYSQL_PASSWORD
    Get-Content (Join-Path $BackupDir "db.sql") -Raw |
        & $mysqlExe -uroot --default-character-set=utf8mb4 $dbName
    if ($LASTEXITCODE -ne 0) { throw "数据库恢复失败（退出码 $LASTEXITCODE）" }
} finally {
    $env:MYSQL_PWD = $previousMysqlPwd
}

# 2) 附件卷
$srcAtt = Join-Path $BackupDir "attachments"
if (Test-Path $srcAtt) {
    Write-Host "==> 恢复附件卷"
    $attDir = Join-Path $root "backend\data\attachments"
    if (Test-Path $attDir) { Remove-Item $attDir -Recurse -Force }
    Copy-Item $srcAtt -Destination $attDir -Recurse -Force
}

# 3) Milvus 数据（需先停 Milvus 容器，否则文件被占用）
$srcMilvus = Join-Path $BackupDir "milvus"
if (Test-Path $srcMilvus) {
    Write-Host "==> 恢复 Milvus 数据（请确认 Milvus 容器已停止）"
    $milvusDir = Join-Path $root "agent\milvus\volumes\milvus"
    if (Test-Path $milvusDir) { Remove-Item $milvusDir -Recurse -Force }
    Copy-Item $srcMilvus -Destination $milvusDir -Recurse -Force
}

Write-Host "恢复完成。请按顺序启动：中间件容器 → 后端 → Agent → Worker，并观察 /actuator/health 与日志。"
