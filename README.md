# ProcureMate

面向中小电子制造企业的**采购到付款（P2P）**系统，含主数据、需求申请、询价比价、采购订单、收货入库、三单匹配，并内嵌 6 个 Spring AI 能力。

技术栈：Java 21 · Spring Boot 3.5 · Spring AI 1.1 · MySQL 8.0 · PostgreSQL 16 + pgvector · MinIO

---

## 当前状态

> **本仓库目前包含「设计文档 + 建表脚本 + S0 骨架 + S1 采购业务闭环 + S2 AI 基座」。58 个端点、
> 229 例单测、9 个端到端脚本（359 项断言）全部通过，工作树干净。**
> 进度真相与批次台账见 [docs/10](docs/10-开发进度与后续计划.md)；下一步是 S3（结构化输出与语义去重），
> 按 `docs/08-实现步骤与验收标准.md` 的 S0 → S6 顺序推进。

| 项 | 状态 |
|---|---|
| 设计文档（10 份） | ✅ 完成，v2.0 冻结 |
| MySQL 建表脚本（V1 / V2 / V3） | ✅ 完成 |
| PostgreSQL 向量表脚本 | ✅ 完成 |
| docker-compose | ✅ 完成 |
| **S0 工程骨架** | ✅ 完成 |
| 双库连通 + 4 角色登录 | ✅ 本机实测通过（V1→V3 迁移、Swagger 200、5 个账号可登录） |
| C 盘外缓存 | ✅ Maven `D:\dev\maven\repo`、Docker `D:\DevCache\docker` |
| S0 剩余基础设施 | ✅ 幂等拦截器、审计切面、`@RequireRole`、`visible_categories` |
| **S1 采购业务闭环** | ✅ 主数据 / PR / 询价比价 / PO / 收货库存 / 三单匹配，39 个端点，6 个脚本 245 项断言 |
| **S2 AI 基座** | ✅ 基座 / 9 个只读 Tool / SSE 对话 / 知识库与 RAG / 评测与指标，16 个端点，3 个脚本 114 项断言 |
| S3 起（结构化输出、多模态、打磨） | ⬜ 待实现（见 [docs/10](docs/10-开发进度与后续计划.md) 10.8、10.10） |
| 造数脚本 V2 | ✅ 完成（20 品类 / 200 物料 / 30 供应商 / 60 张历史 PO / 5 账号） |
| 前端工程 | ✅ 独立仓库 `D:\Project\procure-mate-web`（Vue 3 + Vite + Element Plus，登录 + 工作台） |

### S0 已包含什么

| 能力 | 位置 |
|---|---|
| 统一响应体 / 分页体 | `common/api/Result`、`PageResult` |
| 错误码字典（52 个）与业务异常 | `common/error/ErrorCode`、`BizException` |
| 全局异常处理（含 401/403 统一 JSON） | `common/error/GlobalExceptionHandler`、`SecurityConfig` |
| traceId 过滤器 | `common/web/TraceIdFilter` |
| 双数据源手工装配（MySQL + PG） | `common/config/DatabaseConfig`、`PgVectorConfig` |
| JWT 认证与 RBAC | `common/security/*`、`auth/api/AuthController` |
| MinIO 客户端与文件门面 | `common/config/MinioConfig`、`platform/storage/StorageService` |
| 单号生成器 | `platform/seq/BizSeqGenerator` |

**验证结果**：`mvn compile` BUILD SUCCESS；启动时能完成全部 Bean 装配，最终停在 Flyway 连接 MySQL（未启动数据库，属预期）。

**S0 已完成**：幂等拦截器（`Idempotency-Key`，24h 回放 + 10007 冲突）、审计切面（`@Audit`）、
`@RequireRole` 方法级 RBAC、用户实体 `visible_categories` 映射。

---

## 目录结构

```
procure-mate/
├── README.md
├── docker-compose.yml
├── .env.example
├── docs/                                  # 设计文档包（实现依据）
│   ├── 00-总览与阅读指南.md               # ★ 先读这个
│   ├── 01-架构与模块划分.md
│   ├── 02-数据模型与DDL.md
│   ├── 03-接口契约.md
│   ├── 04-AI子系统设计.md
│   ├── 05-关键流程.md
│   ├── 06-配置项与运行环境.md
│   ├── 07-错误处理与边界情况.md
│   ├── 08-实现步骤与验收标准.md
│   ├── 09-中间件引入方案.md
│   └── DECISIONS.md                       # 实现过程中的决策记录
├── src/main/resources/
│   ├── db/migration/
│   │   ├── V1__init_schema.sql            # MySQL：35 张业务表
│   │   ├── V2__seed_data.sql              # 造数：主数据 + 5 账号 + 60 张历史 PO
│   │   └── V3__middleware.sql             # MySQL：outbox / 消费幂等（S9 用）
│   └── pg/
│       └── schema-pg.sql                  # PostgreSQL：vec_chunk / vec_item
└── tools/seed/generate_seed.py            # 造数生成器（固定种子，可重生成 V2）
```

---

## 快速开始

### 1. 前置要求

- JDK 21
- Maven 3.9+
- Docker 24+ 与 compose v2
- 可用内存 ≥ 5GB

### 2. 启动依赖

```bash
cp .env.example .env          # 填入 AI_API_KEY
docker compose up -d mysql postgres minio
```

三个容器起来后：

```bash
docker compose ps             # 三个都应为 healthy
```

### 3. 启动应用

```bash
mvn spring-boot:run
```

首次启动会自动执行：
- MySQL 的 Flyway 迁移（V1 → V3）
- PostgreSQL 的 `schema-pg.sql`（幂等，建 `vec_chunk` / `vec_item`）

访问 <http://localhost:8080/swagger-ui.html> 查看接口。

### 4. 默认账号（造数后可用）

| 用户名 | 密码 | 角色 |
|---|---|---|
| `admin` | `Passw0rd!` | ADMIN |
| `mgr01` | `Passw0rd!` | BUYER_MANAGER |
| `buyer01` | `Passw0rd!` | BUYER |
| `wh01` | `Passw0rd!` | WAREHOUSE |

> 账号由 `V2__seed_data.sql` 写入，该脚本需按 docs/08 第 8.4 节规格生成。

---

## 核心架构约束

实现时**违反以下任一条即为不合格**：

1. **MySQL 是唯一事实来源**。PostgreSQL 只存向量，必须能 `truncate` 后从 MySQL + MinIO 全量重建。
2. **业务事务只写 MySQL**。`@Transactional` 方法内禁止操作 PG。
3. **禁止跨库 JOIN**。检索出 `document_id` 后回 MySQL 批量补取（≤6 条）。
4. **AI 可关闭**。`ai.feature.enabled=false` 时，除 AI 外的全部功能必须正常。
5. **AI 不写库、不做确定性计算**。AI 只产出草稿，金额与评分由 Java 计算。

详见 `docs/00` 第 1.5.9 节与 `docs/06` 第 6.8 节。

---

## 实现路线

| 阶段 | 主题 | 出口标准 |
|---|---|---|
| S0 | 工程骨架与环境 | 双库连通、Swagger 可访问 |
| S1 | 采购业务闭环（无 AI） | PR→RFQ→PO→GR→匹配 全链路通，库存正确 |
| S2 | AI 基座 | 助手能流式回答并调用工具查库存 |
| S3 | 结构化输出与语义去重 | 一句话生成可用 PR 草稿 |
| S4 | 知识库与 RAG | 合同问答带正确引用，无关问题会拒答 |
| S5 | 多模态与智能决策 | 报价单识别、比价推荐、异常解释可用 |
| S6 | 评测、观测与打磨 | 一键评测出报告，3 分钟演示不卡壳 |
| S7–S10 | 中间件（可选） | Redis / ONLYOFFICE / Kafka / MongoDB |

详细任务分解与 DoD 见 `docs/08`；中间件见 `docs/09`。

---

## 验收

`docs/08` 第 8.5 节提供了 11 步 curl 全链路验收脚本，从登录到三单匹配到 AI 问答。通过标准：

- 全部返回 `code=0`
- 库存数字等于 `198.0000`
- 三单匹配结果 `MATCHED`

---

## 文档冲突怎么处理

优先级：`02 数据模型` > `03 接口契约` > `07 错误码` > 其他。

文档未覆盖的细节：**选最小实现**，并在 `docs/DECISIONS.md` 追加一行。不要因为文档缺失而阻塞。
