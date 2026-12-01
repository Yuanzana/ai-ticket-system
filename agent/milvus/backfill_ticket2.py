# 一次性回填脚本：把 Milvus 缺席期间提交的工单 #2 补录进向量库
# 用法：在项目根目录执行  .\.venv\Scripts\python.exe milvus\backfill_ticket2.py
import sys
from pathlib import Path

# 脚本在 milvus/ 子目录下，把项目根加入模块搜索路径才能 import app
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from app.vector_store import ensure_collections, upsert_ticket

print("collections ready:", ensure_collections())
ok = upsert_ticket(
    2,
    "办公室电脑频繁蓝屏",
    "财务部台式機今天开机后反复蓝屏，错误代码 MEMORY_MANAGEMENT，重启后偶尔能进系统，怀疑内存条故障。",
    status="PROCESSING",
    fault_type="hardware",
)
print("ticket#2 upsert:", ok)