# ============================================================
# 智能工单 · 一键初始化脚本
# 作用：恢复整合时排除的可再生依赖
#   1) 前端 node_modules（npm install）
#   2) Agent 虚拟环境 .venv + requirements.txt 钉住依赖
#   3) 后端本机开发密钥文件（从模板复制，不入库）
# 用法：在 D:\智能工单 目录下执行  .\初始化环境.ps1
# 说明：后端依赖由 mvn spring-boot:run 首次运行自动下载；
#       Milvus 数据卷由 docker compose up -d 首次启动自动创建。
# ============================================================
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot

Write-Host '== 1/3 安装前端依赖（npm install） ==' -ForegroundColor Cyan
Push-Location (Join-Path $root 'frontend')
npm install
Pop-Location

Write-Host '== 2/3 重建 Agent 虚拟环境 ==' -ForegroundColor Cyan
Push-Location (Join-Path $root 'agent')

# 优先使用与原环境一致的 Python 3.13（本机安装路径），
# 不存在时退回 py 启动器 / PATH 中的 python
$basePython = 'C:\Users\Administrator\AppData\Local\Programs\Python\Python313\python.exe'
if (Test-Path $basePython) {
    & $basePython -m venv .venv
} elseif (Get-Command py -ErrorAction SilentlyContinue) {
    py -3.13 -m venv .venv
} else {
    python -m venv .venv
}

# 用虚拟环境自己的 pip 安装钉住版本的依赖（torch 等较大，耐心等待）
& .\.venv\Scripts\python.exe -m pip install --upgrade pip
& .\.venv\Scripts\python.exe -m pip install -r requirements.txt
# 对话 Agent 的 Prometheus 只读 MCP 需要 uvx（uv）拉起独立子进程；装进 venv 即可，Agent 会自动在 .venv\Scripts 找到它
& .\.venv\Scripts\python.exe -m pip install uv
Pop-Location

Write-Host '== 3/3 准备后端本机开发密钥文件 ==' -ForegroundColor Cyan
# dev profile 的密钥值已从 application-dev.yml 移出（仓库里出现过的密钥等于已泄露），
# 改放这个被 .gitignore 排除的本地文件；这里只复制模板，值需要手工填。
$devLocal = Join-Path $root 'backend\config\application-dev-local.yml'
$devTpl = Join-Path $root 'backend\config\application-dev-local.yml.example'
if (Test-Path $devLocal) {
    Write-Host '  已存在 backend\config\application-dev-local.yml，跳过'
} elseif (Test-Path $devTpl) {
    Copy-Item $devTpl $devLocal
    Write-Host '  已从模板复制 backend\config\application-dev-local.yml'
    Write-Host '  ⚠ 请打开该文件，把 change-me-* 换成本机真实值（DB / Redis 口令、INTERNAL_TOKEN、JWT_SECRET）' -ForegroundColor Yellow
} else {
    Write-Host '  未找到模板 backend\config\application-dev-local.yml.example，跳过' -ForegroundColor Yellow
}

Write-Host ''
Write-Host '初始化完成！按 README.md 的顺序启动：Milvus -> 后端 -> Agent -> 前端' -ForegroundColor Green