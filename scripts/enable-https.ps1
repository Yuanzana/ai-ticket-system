# ============================================================
# 一键启用 Nginx HTTPS（自签证书）
#
# 背景：HTTPS 此前只有一个 .example 配置，没有生成证书的路径，
# 而默认部署只监听 80 —— JWT 与口令在局域网明文传输。
#
# 用法：
#   powershell -ExecutionPolicy Bypass -File scripts\enable-https.ps1
#   powershell -ExecutionPolicy Bypass -File scripts\enable-https.ps1 -Domain ticket.internal
#
# 做的事：
#   1. 在 deploy/nginx/certs/ 生成自签证书（server.crt / server.key）
#      —— certs/ 已被 .gitignore 忽略，私钥不会进仓库
#   2. 把 deploy/nginx/conf.d/https.conf.example 复制为 https.conf
#      —— conf.d/*.conf 会被 nginx.conf 自动 include
#
# 生产环境请把正式证书放到同一位置覆盖自签证书，不要用自签证书对外提供服务。
#
# 注意：默认不强制 80 → 443 跳转，原有 http://localhost 访问不受影响。
#       需要强制跳转时，见脚本末尾打印的提示。
# ============================================================
param(
    [string]$Domain = "localhost",
    [int]$Days = 825
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$nginxDir = Join-Path $root "deploy\nginx"
$certsDir = Join-Path $nginxDir "certs"
$example = Join-Path $nginxDir "conf.d\https.conf.example"
$target = Join-Path $nginxDir "conf.d\https.conf"

if (-not (Test-Path $example)) { throw "找不到模板 $example" }

if (-not (Test-Path $certsDir)) { New-Item -ItemType Directory -Path $certsDir | Out-Null }

$crt = Join-Path $certsDir "server.crt"
$key = Join-Path $certsDir "server.key"

if ((Test-Path $crt) -and (Test-Path $key)) {
    Write-Host "证书已存在，跳过生成：$crt"
} else {
    $openssl = Get-Command openssl -ErrorAction SilentlyContinue
    if (-not $openssl) {
        throw "未找到 openssl。请安装 Git for Windows（自带 openssl）或 OpenSSL 后重试；" +
              "也可以手动把正式证书放到 $certsDir\server.crt 与 server.key 再运行本脚本。"
    }
    Write-Host "正在生成自签证书（CN=$Domain，有效期 $Days 天）..."
    & $openssl.Source req -x509 -nodes -newkey rsa:2048 `
        -keyout $key -out $crt -days $Days `
        -subj "/CN=$Domain" `
        -addext "subjectAltName=DNS:$Domain,DNS:localhost,IP:127.0.0.1"
    if ($LASTEXITCODE -ne 0) { throw "openssl 生成证书失败（exit=$LASTEXITCODE）" }
    Write-Host "已生成：$crt"
}

if (Test-Path $target) {
    Write-Host "配置已存在，保留现有内容（如模板有更新请手工合并）：$target" -ForegroundColor Yellow
} else {
    Copy-Item -Path $example -Destination $target
    Write-Host "已生成：$target"
}

Write-Host ""
Write-Host "接下来："
Write-Host "  1. docker compose up -d nginx"
Write-Host "  2. 浏览器访问 https://localhost/ （自签证书需手动信任一次）"
Write-Host ""
Write-Host "如需强制 80 → 443 跳转：把 deploy/nginx/nginx.conf 里 port 80 的 server 块"
Write-Host "  在 server_name 之后加一行：  return 301 https://`$host`$request_uri;"
Write-Host "  （加完后 80 端口将不再提供 HTTP 服务，务必先确认 443 可用）"
Write-Host ""
Write-Host "生产环境请用正式证书覆盖 $certsDir 下的 server.crt / server.key。"
