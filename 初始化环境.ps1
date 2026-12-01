# ============================================================
# 智能工单 · 一键初始化脚本
# 作用：恢复整合时排除的可再生依赖
#   1) 前端 node_modules（npm install）
#   2) Agent 虚拟环境 .venv + requirements.txt 钉住依赖
# 用法：在 D:\智能工单 目录下执行  .\初始化环境.ps1
# 说明：后端依赖由 mvn spring-boot:run 首次运行自动下载；
#       Milvus 数据卷由 docker compose up -d 首次启动自动创建。
# ============================================================
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot

Write-Host '== 1/2 安装前端依赖（npm install） ==' -ForegroundColor Cyan
Push-Location (Join-Path $root 'frontend')
npm install
Pop-Location

Write-Host '== 2/2 重建 Agent 虚拟环境 ==' -ForegroundColor Cyan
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

Write-Host ''
Write-Host '初始化完成！按 README.md 的顺序启动：Milvus -> 后端 -> Agent -> 前端' -ForegroundColor Green