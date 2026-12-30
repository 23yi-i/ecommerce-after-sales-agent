# 电商售后 Agent 工作台

选择一笔演示订单，咨询退货政策、展开条款来源、确认退货申请并查询售后进度。店铺政策和订单均为演示数据。

## 本地启动

需要 Java 17+、Maven、Python 3.10+ 和 Node.js 20+。以下命令从「新项目」目录运行，在三个终端分别执行。

**终端 1 · Java 业务服务**

```powershell
cd business
mvn package
java -jar target/business-1.0.0.jar
```

**终端 2 · Python Agent**

```powershell
cd ai
python -m pip install --target ../.deps -r requirements.txt
$env:PYTHONPATH = (Resolve-Path ../.deps).Path
python -m uvicorn app:app --host 127.0.0.1 --port 8765
```

**终端 3 · React 工作台**

```powershell
cd frontend
npm ci
npm run dev
```

访问 http://127.0.0.1:5173。建议选中「澄空无线耳机」，先勾选「商品已拆封」并询问拆封规则，再取消勾选并点击「能退的话，帮我申请退货」。看到草稿后可以刷新页面，再确认提交。每笔演示订单只允许创建一张退货申请。

## 后端架构

| 服务 | 技术与职责 |
|---|---|
| Java | Spring Boot、MyBatis、JWT、Spring 事务。每次读写校验订单归属，提交时加订单行锁，结合请求键和数据库唯一约束实现幂等 |
| Python | FastAPI、Pydantic、LangGraph、SSE。查订单 → 检索 → 解释 → 按资格和意图路由 → 暂停确认 → 调用 Java 提交 |
| RAG | 按政策版本及品类约束候选。BM25 和 BGE 向量两路召回，Qdrant 元数据过滤，RRF 融合，BGE Cross-Encoder 重排。回答附条款编号和原文 |
| 持久化 | 本地业务数据用 H2 文件库，LangGraph 检查点用 SQLite。可分别切换 MySQL 和 PostgreSQL，Redis 可启用为 JWT 会话白名单 |

售后单在 Java 事务中提交，Python 检查点保存草稿和执行进度。默认运行 BM25 与原文证据摘录，便于无模型密钥演示。

## 启用完整混合 RAG

在 `ai` 目录执行以下命令后启动 Python 服务。第一次会下载 BGE 模型。缺省使用 Qdrant 内存模式，设置 `QDRANT_URL` 可切换到外部实例。

```powershell
python -m pip install --target ../.deps --upgrade -r requirements-models.txt
$env:PYTHONPATH = (Resolve-Path ../.deps).Path
$env:AFTERCARE_HYBRID = '1'
python -m uvicorn app:app --host 127.0.0.1 --port 8765
```

启用模型生成时，在启动前设置 `LLM_API_KEY` 和 `LLM_MODEL`，自定义 OpenAI 兼容服务时另设 `LLM_BASE_URL`。模型无法返回包含引用的回答时，界面展示对应政策原文。

| 配置项 | 用法 |
|---|---|
| `AFTERCARE_DB_URL`、`AFTERCARE_DB_USER`、`AFTERCARE_DB_PASSWORD` | 切换 MySQL，例如 `jdbc:mysql://127.0.0.1:3306/aftercare`。先创建空数据库 |
| `CHECKPOINT_DSN` | 切换 PostgreSQL 检查点，例如 `postgresql://user:password@127.0.0.1/aftercare` |
| `AFTERCARE_REDIS_ENABLED`、`AFTERCARE_REDIS_URL` | 启用 Redis 会话白名单，例如 `true` 和 `redis://127.0.0.1:6379` |
| `AFTERCARE_DEMO`、`AFTERCARE_JWT_SECRET` | 关闭演示发令牌及订单初始化时需配置至少 32 字节的签名密钥，并对接身份系统和真实订单来源 |

## 验证

在 `ai` 目录配置好上述 `PYTHONPATH` 后，运行 `python evaluate.py` 检查政策版本、品类过滤及 Recall@3。已安装模型时，可以用 `python evaluate.py --hybrid` 跑同一问题集。

在全新演示数据库上启动两个后端后，运行 `python smoke.py` 可验证订单鉴权、政策版本过滤、草稿取消、确认恢复、重复提交幂等和售后状态。此脚本会在演示背包订单上创建一条售后记录。

售后进度展示当前申请状态。此项目的范围到售后单提交，退款、物流和人工审批由后续业务系统接入。
