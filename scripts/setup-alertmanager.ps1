# ============================================================
# 生成 Alertmanager 配置（把内部令牌写进 alertmanager.yml）
#
# Alertmanager 的配置文件不支持环境变量替换，而 /api/internal/** 必须带 X-Internal-Token，
# 所以用一个脚本从 agent/.env 读取令牌并渲染模板。
# 用法：powershell -ExecutionPolicy Bypass -File scripts\setup-alertmanager.ps1
# 生成物 deploy/observability/alertmanager/alertmanager.yml 已被 .gitignore 忽略，不会进仓库。
# ============================================================
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$tpl = Join-Path $root "deploy\observability\alertmanager\alertmanager.yml.tpl"
$out = Join-Path $root "deploy\observability\alertmanager\alertmanager.yml"
$envFile = Join-Path $root "agent\.env"

if (-not (Test-Path $envFile)) { throw "找不到 agent\.env，无法读取 INTERNAL_TOKEN" }
$text = Get-Content $envFile -Raw
if ($text -notmatch '(?m)^\s*INTERNAL_TOKEN\s*=\s*(\S+)') { throw "agent\.env 里没有 INTERNAL_TOKEN" }
$token = $Matches[1].Trim()

(Get-Content $tpl -Raw).Replace('{{INTERNAL_TOKEN}}', $token) | Set-Content -Path $out -Encoding utf8
Write-Host "已生成 $out（令牌长度 $($token.Length)）"
Write-Host "接着执行：docker compose up -d alertmanager prometheus"
