# ============================================================
# 备份脚本（第二阶段）：数据库 + 附件卷 + Milvus 数据
#
# 用法：
#   $env:MYSQL_PASSWORD='***'; powershell -ExecutionPolicy Bypass -File scripts\backup.ps1
#   可选：$env:BACKUP_DIR（默认 <仓库>/backups）、$env:MYSQL_EXE、$env:DB_NAME
#
# 产物：backups/<yyyyMMdd-HHmmss>/
#   db.sql            MySQL 逻辑备份（mysqldump，含建表与数据）
#   attachments/      工单附件本地卷
#   milvus/           Milvus 数据目录（体积较大，可按需跳过：$env:SKIP_MILVUS='1'）
#   manifest.txt      备份清单与校验信息
# ============================================================
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$backupRoot = if ($env:BACKUP_DIR) { $env:BACKUP_DIR } else { Join-Path $root "backups" }
$dest = Join-Path $backupRoot $stamp
New-Item -ItemType Directory -Path $dest -Force | Out-Null

if (-not $env:MYSQL_PASSWORD) { throw "缺少 MYSQL_PASSWORD 环境变量（脚本不内置口令）" }
$mysqlExe = if ($env:MYSQL_EXE) { $env:MYSQL_EXE }
            elseif (Get-Command mysqldump.exe -ErrorAction SilentlyContinue) { (Get-Command mysqldump.exe).Source }
            else { Join-Path $env:ProgramFiles "MySQL\MySQL Server 8.0\bin\mysqldump.exe" }
$dbName = if ($env:DB_NAME) { $env:DB_NAME } else { "ticket_agent" }

Write-Host "==> 备份数据库 $dbName"
$previousMysqlPwd = $env:MYSQL_PWD
try {
    # 不把口令放进命令行，避免通过进程列表泄露。
    $env:MYSQL_PWD = $env:MYSQL_PASSWORD
    & $mysqlExe -uroot --single-transaction --routines --triggers $dbName |
        Out-File -FilePath (Join-Path $dest "db.sql") -Encoding utf8
    if ($LASTEXITCODE -ne 0) { throw "mysqldump 失败（退出码 $LASTEXITCODE）" }
} finally {
    $env:MYSQL_PWD = $previousMysqlPwd
}

Write-Host "==> 备份附件卷"
$attDir = Join-Path $root "backend\data\attachments"
if (Test-Path $attDir) {
    Copy-Item $attDir -Destination (Join-Path $dest "attachments") -Recurse -Force
} else {
    Write-Host "    （无附件目录，跳过）"
}

if ($env:SKIP_MILVUS -ne "1") {
    Write-Host "==> 备份 Milvus 数据（可能较大）"
    $milvusDir = Join-Path $root "agent\milvus\volumes\milvus"
    if (Test-Path $milvusDir) {
        Copy-Item $milvusDir -Destination (Join-Path $dest "milvus") -Recurse -Force
    } else {
        Write-Host "    （无 Milvus 数据目录，跳过）"
    }
}

# 清单：记录时间、库名、各部分大小，恢复时先看它确认备份完整性
$lines = @(
    "backup_time=$(Get-Date -Format o)",
    "database=$dbName",
    "db_sql_bytes=$((Get-Item (Join-Path $dest 'db.sql')).Length)"
)
if (Test-Path (Join-Path $dest "attachments")) {
    $lines += "attachments_files=$((Get-ChildItem (Join-Path $dest 'attachments') -Recurse -File | Measure-Object).Count)"
}
if (Test-Path (Join-Path $dest "milvus")) {
    $lines += "milvus_bytes=$((Get-ChildItem (Join-Path $dest 'milvus') -Recurse -File | Measure-Object -Property Length -Sum).Sum)"
}
$lines | Set-Content -Path (Join-Path $dest "manifest.txt") -Encoding utf8

Write-Host "备份完成：$dest"
Write-Host "恢复：powershell -ExecutionPolicy Bypass -File scripts\restore.ps1 -BackupDir `"$dest`""
