# 由 scripts/setup-alertmanager.ps1 生成（把 {{INTERNAL_TOKEN}} 替换成 agent/.env 里的值）
# 不要把真实令牌提交进仓库。
global:
  resolve_timeout: 5m

route:
  receiver: ticket-webhook
  group_by: ['alertname', 'instance']
  group_wait: 30s
  group_interval: 5m
  repeat_interval: 2h

receivers:
  - name: ticket-webhook
    webhook_configs:
      - url: 'http://host.docker.internal:8080/api/internal/alerts'
        send_resolved: false
        http_config:
          headers:
            X-Internal-Token: '{{INTERNAL_TOKEN}}'
