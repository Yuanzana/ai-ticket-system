# 一次性脚本：刷新工单 #3 的 AI 分析（其提交时 Milvus 尚在启动窗口，similar 为空）
import json
import os
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from app.agent import run_agent

r = run_agent(
    3,
    "另一台电脑开机蓝屏重启循环",
    "市场部一台台式机开机就蓝屏，错误提示 MEMORY_MANAGEMENT，反复重启偶尔能进系统，和之前财务部的故障很像。",
)
print("faultType:", r["faultType"])
print("similar条数:", len(json.loads(r["similar"])))

# 写回数据库（单引号按 SQL 规则双写转义）
sim = r["similar"].replace("'", "''")
sug = r["suggestion"].replace("'", "''")
sql = (
    "UPDATE ticket_agent.ticket SET fault_type='" + r["faultType"]
    + "', ai_suggestion='" + sug
    + "', similar_tickets='" + sim + "' WHERE id=3;"
)
mysql_password = os.environ.get("MYSQL_PASSWORD")
if not mysql_password:
    raise SystemExit("请设置 MYSQL_PASSWORD 环境变量")
mysql_env = os.environ.copy()
mysql_env["MYSQL_PWD"] = mysql_password
p = subprocess.run(
    [r"D:\MySQL\MySQL Server 8.0\bin\mysql.exe", "-uroot",
     "--default-character-set=utf8mb4", "-e", sql],
    capture_output=True, text=True, env=mysql_env,
)
print("DB更新:", "OK" if p.returncode == 0 else p.stderr)
sys.exit(p.returncode)