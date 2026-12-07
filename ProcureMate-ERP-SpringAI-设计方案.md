# ProcureMate — 面向 Spring AI 练手的采购型 ERP 设计方案

> 定位：一个能在 8 周内由 1～3 人独立完成、可完整演示、能把 Spring AI 主要能力都跑一遍的**模块化单体** ERP。
> 技术基线：Java 21 + Spring Boot 3.5.x + Spring AI 1.1.x（2.0 有里程碑版，练手不建议跟）。
>
> **v2.0 架构变更**：数据库已改为 **MySQL 8.0（业务主库）+ PostgreSQL 16/pgvector（向量派生库）**，本文中"纯 PostgreSQL 单库"的表述以 `docs/02-数据模型与DDL.md`、`docs/06-配置项与运行环境.md` 为准。变更理由与双库边界见 02 文档 2.0 节。

---

## 一、业务方向选择

### 1.1 候选方向对比

评分 1～5 分，"领域门槛"越低越好。

| 候选方向 | 业务闭环 | AI 场景密度 | 领域门槛 | 造数成本 | 可演示性 | 合计 |
|---|---|---|---|---|---|---|
| **采购到付款 P2P + 库存** | 5 | 5 | 4（低） | 4（低） | 5 | **23** |
| 销售订单到收款 O2C | 4 | 3 | 4 | 4 | 4 | 19 |
| 费用报销 / 发票管理 | 3 | 3 | 3 | 3 | 3 | 15 |
| 生产制造 MES / 排产 | 4 | 3 | 1（高） | 2 | 3 | 13 |
| 库存补货与预测 | 2 | 3 | 4 | 3 | 3 | 15 |

### 1.2 结论：做「采购到付款（P2P）+ 库存」

场景设定：一家中小型电子制造企业的**备件与元器件采购**。业务链路：

```
需求申请 PR → 询价比价 RFQ → 采购订单 PO → 收货入库 GR → 三单匹配与付款申请
```

### 1.3 选择理由

1. **闭环短但完整**。五步链路一周能跑通，却天然包含主数据、单据、状态机、审批、库存变动、跨模块引用——ERP 的骨架全在里面，不需要为了"像 ERP"而堆模块。
2. **数据形态最丰富，正好喂饱 Spring AI**。结构化数据（物料、历史价、供应商绩效）+ 非结构化数据（合同、制度、供应商资质、报价单 PDF、验收单照片）+ 时序数据（12 个月价格与交期）。RAG、多模态、结构化输出、工具调用四类能力都有真实落点，不用硬凑。
3. **AI 价值可量化**。比价推荐省了几个点、报价录入快了几分钟、合同问答命中率多少，都能算出来。练手项目最怕"AI 加得很炫但说不清有什么用"。
4. **领域知识门槛低**。不需要懂工艺路线、会计准则、税码；业务规则可以自造并在文档里写清楚，评审时不会被"你不懂业务"卡住。
5. **演示效果最好**。一句"下个月产线要换 200 个贴片电容，找三家比价"→ 生成采购申请 → 自动比价 → 生成订单，60 秒讲完整个价值主张。
6. **反向排除**：MES 的 AI 点集中在排产解释，需要真实工艺约束才有说服力，造数成本极高；报销/发票是 OCR 单点能力，撑不起"ERP"；O2C 的 AI 场景（信用评估、催收话术）偏浅。

---

## 二、Spring AI 能力覆盖矩阵

| # | 能力 | 项目落点 | 难度 | 关键 API |
|---|---|---|---|---|
| 1 | ChatClient 基础对话 + 流式输出 | AI 助手面板（SSE 打字机） | ★ | `ChatClient.Builder`、`.stream()`、`Flux<String>` |
| 2 | Prompt 模板与角色设定 | 各场景系统提示词外置 | ★ | `PromptTemplate`、`classpath:prompts/*.st`、`.system()` |
| 3 | 结构化输出 | 自然语言 → 采购申请 DTO | ★★ | `.entity(PurchaseRequisitionDraft.class)`、`@Description` 字段说明 |
| 4 | Tool Calling | 查库存、查历史价、查供应商绩效、查物料编码 | ★★ | `@Tool`、`.tools(orderTools)`、`ToolContext` |
| 5 | Chat Memory 多轮会话 | 助手记住"刚才那三家供应商" | ★★ | `ChatMemory`、`MessageChatMemoryAdvisor`、`JdbcChatMemoryRepository` |
| 6 | RAG 检索增强 | 合同/制度/资质问答 + 原文引用 | ★★★ | ETL：`DocumentReader`→`TokenTextSplitter`→`VectorStore`；检索：`QuestionAnswerAdvisor` / `RetrievalAugmentationAdvisor` |
| 7 | Advisor 链 | 日志、查询改写、安全护栏、动态元数据过滤 | ★★★ | `SimpleLoggerAdvisor`、`RewriteQueryTransformer`、`SafeGuardAdvisor`、`FilterExpression` |
| 8 | 多模态输入 | 报价单 PDF / 验收单照片 → 明细结构化 | ★★★ | `Media`、PDF/图片读取、视觉模型 |
| 9 | Embedding 语义检索 | 新物料申请时找相似物料、品类自动归类 | ★★ | `EmbeddingModel`、`VectorStore.similaritySearch` |
| 10 | 异步与批处理 | 文档上传后台向量化、进度回传 | ★★ | `@Async` + 任务表、`@TransactionalEventListener` |
| 11 | 可观测性 | 每次模型调用的 token、耗时、工具链 | ★★ | Micrometer、`ChatClient` Advisor 拦截 + 自建 `ai_call_log` |
| 12 | 评测 | 抽取准确率、引用正确率回归 | ★★★ | `Evaluator`、自建 golden set |
| 13 | MCP | 把 ERP 只读能力暴露给外部 Agent（可选加分项） | ★★★ | `spring-ai-starter-mcp-server`、`@Tool` 复用 |
| 14 | 降级与成本控制 | 模型不可用切规则、语义缓存、限流 | ★★ | 自定义 Advisor、Caffeine、Resilience4j |

> 覆盖度说明：1～11 是必做主线，12 是"能证明你做对了"的关键，13/14 是拉开差距的加分项。这样一套下来，Spring AI 的 Chat / Tool / RAG / Memory / Advisor / 多模态 / 观测 七条主线全部踩到。

---

## 三、核心业务模块划分

模块化单体，**包边界即未来微服务边界**。

| 模块 | 职责 | 核心聚合 | 对外能力 |
|---|---|---|---|
| `mdm` 主数据 | 物料、供应商、品类、组织与用户 | Item、Supplier、Category | 只读查询为主，被所有模块依赖 |
| `pr` 需求申请 | 需求提出、审批、转询价/转订单 | PurchaseRequisition（含行） | 创建/提交/审批/关闭 |
| `sourcing` 询价比价 | 询价单、报价、比价结果 | Rfq、Quote（含行） | 发起询价、录入报价、生成比价建议 |
| `po` 采购订单 | 下单、变更、审批、跟踪 | PurchaseOrder（含行） | 下单/变更/关闭、对账数据源 |
| `inbound` 收货与库存 | 收货、质检、入库、库存台账 | GoodsReceipt、Stock、StockMove | 收货过账、可用库存查询 |
| `settlement` 对账付款 | 发票登记、三单匹配、差异处理 | Invoice、MatchResult | 匹配校验、差异清单 |
| `kb` 知识库 | 合同/制度/资质文档、切片、向量 | Document、Chunk | 上传、索引、检索 |
| `assistant` AI 助手 | 会话、工具审计、提示词版本、评测集 | Conversation、AiCallLog | 统一对话入口、场景化调用 |
| `platform` 平台 | 文件、审计日志、字典、异常处理 | — | 横切能力 |

**依赖方向**：`assistant` 与 `kb` 依赖各业务模块的**只读查询接口**；业务模块**不依赖** AI 模块。这条规则是整个架构的命门——保证 AI 出问题不影响主流程，也保证你能随时把 AI 关掉做对比演示。

---

## 四、AI 功能的嵌入方式

### 4.1 三条铁律

1. **AI 不做确定性计算**。金额、税额、折扣、库存扣减、账期，一律 Java 代码算。LLM 只做理解、抽取、生成、解释。
2. **AI 不直接写库**。所有写操作走「AI 生成草稿 → 前端展示待确认 → 用户点击 → 普通 REST 接口落库」的 Human-in-the-loop 路径。
3. **AI 必须可关闭**。每个场景一个开关（`ai.feature.xxx.enabled`），关掉后走规则兜底，主流程不报错。

### 4.2 三种嵌入形态

| 形态 | 说明 | 适用场景 |
|---|---|---|
| **Copilot 对话式** | 右侧常驻助手，可带上下文（当前单据 ID） | 问答、查询、多轮操作 |
| **Inline 单据内嵌** | 表单里的"AI 填充/建议"按钮，结果落在表单字段 | 建申请、报价识别、物料去重 |
| **Background 后台任务** | 事件触发、异步执行、结果进消息中心 | 异常预警、周报生成、文档索引 |

### 4.3 六个 AI 场景卡

**A1 一句话建申请（结构化输出 + 工具调用）**
- 输入："下个月 A 线要换 200 个 0402 封装 10uF 电容，最好月底前到"
- 流程：抽取意图 → 调 `searchItem` 补物料编码（多个候选时反问）→ 调 `getLastPrice` 填参考价 → 输出 `PurchaseRequisitionDraft`
- 输出：可编辑的申请草稿（物料、数量、期望交期、建议供应商）
- 兜底：字段缺失返回 `needMoreInfo` 列表，前端高亮待填
- 指标：字段级准确率 ≥ 90%

**A2 智能比价推荐（工具调用 + 推理）**
- 输入：PR 单号
- 流程：拉取候选报价 → 工具查询历史成交价、准时交付率、质量合格率、账期 → 生成加权对比表 + 推荐理由
- 关键：**打分由代码算，LLM 只写推荐理由和风险提示**（避免模型编数字）
- 指标：推荐与规则最优一致率、理由可追溯（每条理由能指到数据来源）

**A3 合同与制度问答（RAG + 引用 + 权限过滤）**
- 语料：采购管理制度、框架合同、供应商资质文件
- 流程：上传 → Tika 解析 → 分片 → 向量化 → 检索（按品类/供应商元数据过滤）→ 生成带 `[文件名#页码]` 引用的答案
- 兜底：检索分数低于阈值直接回"知识库中没有依据"，不硬答
- 指标：引用正确率、拒答率（该拒的要拒）

**A4 报价单识别（多模态）**
- 输入：PDF / 手机拍的报价单
- 流程：解析为文本或图片 → 视觉模型抽取 → 与物料主数据模糊匹配 → 输出报价明细草稿 + 匹配置信度
- 兜底：置信度低的行走人工确认队列
- 指标：明细行召回率、金额字段准确率

**A5 异常预警与解释（规则 + LLM 解释）**
- 触发：PO 交期延误、报价偏离历史均价 ±15%、三单匹配差异
- 流程：规则引擎先判定"是不是异常"，LLM 只负责写"为什么可能异常 + 建议动作"
- 价值：把"数字异常"翻译成"人能看懂的判断"，这是 LLM 最稳的用法

**A6 物料语义去重（Embedding）**
- 输入：新物料名称/规格
- 流程：向量相似度 Top5 → LLM 判断"是否同一物料/替代关系" → 提示复用已有编码
- 价值：直接减少主数据脏数据，ERP 里最实在的 AI 收益

**A7 审批意见与采购周报（生成式，可选）**
- 基于本周 PR/PO/异常数据生成结构化摘要，输出 Markdown
- 注意：数据由 SQL 聚合，LLM 只做组织语言

---

## 五、整体设计流程

```
① 需求分析          ② 领域建模           ③ 契约设计          ④ AI 场景卡
用户故事+角色  →  聚合/状态机/事件  →  REST + DTO + 错误码  →  输入输出/工具/兜底/指标
                                                                      ↓
⑥ 迭代开发  ←  ⑤ 数据造数（先造数，再写 AI）  ←  提示词与评测集同步产出
```

**① 需求分析**：只写 3 个角色（采购员、采购经理、仓管）× 12 条用户故事。每条故事必须能映射到一个状态流转。

**② 领域建模**：画出 PR/PO/GR 三个聚合的状态机（`DRAFT → SUBMITTED → APPROVED → ORDERED → RECEIVED → CLOSED`，外加 `REJECTED/CANCELLED` 旁支）。状态机是 ERP 的骨架，先画图再写代码。

**③ 契约设计**：先定 OpenAPI（Springdoc 自动生成），前端和 AI 工具共用同一套 DTO。**Tool 的入参出参直接复用查询 DTO**，不要为 AI 另造一套。

**④ AI 场景卡**：每个 AI 功能一张卡，写清触发点、输入、输出 schema、可调用的工具清单、失败兜底、验收指标。没有卡的 AI 功能不许写。

**⑤ 数据造数**：Flyway 迁移脚本生成 200 个物料、30 家供应商、12 个月历史价格与交期、20 份合同 PDF。**AI 功能的价值 80% 取决于数据是否像真的**，这一步不能省。

**⑥ 迭代开发**：见第八节。

---

## 六、技术架构

### 6.1 分层结构

```
interfaces    Controller / DTO / Assembler / SSE 端点
     ↓
application   UseCase 服务：事务边界、跨模块编排、AI 调用编排
     ↓
domain        实体·聚合·值对象·仓储接口·领域服务·状态机·领域事件
     ↑
infrastructure  JPA 实现 / AI 适配 / 文件 / 安全 / 消息
```

`ai` 作为 infrastructure 下的独立子包，绝不渗透进 domain：

```
infrastructure.ai
├── config      ChatClient、EmbeddingModel、VectorStore、Advisor Bean
├── prompt      *.st 模板 + 版本号（放 resources/prompts）
├── tool        @Tool 方法，全部只读，调用 application 查询服务
├── rag         ETL Pipeline、检索策略、元数据过滤
├── guard       输入输出护栏、PII 脱敏、限流
├── eval        golden set 与自动回归
└── observ     调用日志、token 计量、链路追踪
```

### 6.2 关键组件选型

| 关注点 | 选型 | 理由 |
|---|---|---|
| 运行时 | Java 21 + Spring Boot 3.5.x | 虚拟线程适合大量并发模型调用 |
| AI 框架 | Spring AI 1.1.x | 稳定版，Advisor/Tool/RAG API 已定型 |
| 模型接入 | OpenAI 兼容协议（DeepSeek / 通义 / 智谱），本地 Ollama 兜底 | 只改 `base-url` 就能切换，正好演示 provider 抽象 |
| Embedding | bge-m3（Ollama）或 text-embedding-3-small | 中文效果好、成本低 |
| 向量库 | PostgreSQL + pgvector | 一个库解决关系数据 + 向量，省一个中间件 |
| 持久化 | Spring Data JPA + Flyway | 练手够用；复杂报表查询用 JdbcTemplate |
| 文件 | MinIO（docker） | 合同/报价单原件存储，S3 协议 |
| 缓存/会话 | Caffeine（先）→ Redis（可选） | ChatMemory 先用 JDBC 仓储，够用 |
| 文档解析 | Apache Tika（Spring AI DocumentReader） | PDF/Word/Excel 通吃 |
| 安全 | Spring Security + JWT，4 个角色 | 简单 RBAC，够演示权限过滤 |
| 观测 | Micrometer + Actuator + `ai_call_log` 表 | token 成本可视化是加分项 |
| 测试 | JUnit5 + Testcontainers + WireMock 模拟模型 | 无 API Key 也能跑 CI |
| 前端 | Vue3 + Vite + EventSource | 只需 4 个页面 + 一个助手抽屉 |
| 部署 | docker compose（app + pg + minio） | 一条命令起环境 |

### 6.3 模块间交互

1. **同步调用**：Controller → AppService → 领域对象 → Repository。跨模块只调对方 AppService 的只读方法，不跨库表 JOIN。
2. **领域事件**：`PO 已审批` → `@TransactionalEventListener` → 异步生成收货待办、触发知识库索引、写入消息中心。AI 相关动作全部挂在事件上，主事务不受影响。
3. **AI 调用链**：
   ```
   Controller → AssistantService
        → ChatClient.prompt().system(模板).user(问题)
            .tools(采购工具集)
            .advisors(记忆、日志、RAG、护栏)
            .call()/.stream()
        → 返回 ChatResponse（含工具调用轨迹）
        → 落 ai_call_log（模型、token、耗时、工具链、命中片段）
   ```
4. **写操作的闭环**：AI 只产出 `Draft` 对象 → 前端渲染成表单 → 用户确认 → 走正常 REST 写入。这条路径让"AI 幻觉"变成"用户看得见的草稿"，而不是脏数据。
5. **工具调用原则**：`@Tool` 方法必须幂等、只读、返回精简 DTO（不要返回整个实体，上下文会爆），并且带 `@ToolParam` 说明和单位。

### 6.4 关键代码骨架（示意）

```java
// 1. ChatClient 统一装配
@Bean
ChatClient chatClient(ChatClient.Builder builder,
                      ChatMemory memory,
                      VectorStore vectorStore,
                      OrderQueryTools tools) {
    return builder
        .defaultSystem("你是采购助手，只依据工具与知识库回答，不确定就说不知道。")
        .defaultAdvisors(
            MessageChatMemoryAdvisor.builder(memory).build(),
            QuestionAnswerAdvisor.builder(vectorStore)
                .searchRequest(SearchRequest.builder().topK(6).similarityThreshold(0.65).build())
                .build(),
            new SimpleLoggerAdvisor())
        .defaultTools(tools)
        .build();
}

// 2. 只读工具，返回精简 DTO
@Component
class OrderQueryTools {
    @Tool(description = "按名称或规格模糊查询物料，返回最多5条候选，含物料编码与单位")
    List<ItemBrief> searchItem(@ToolParam(description = "物料名称或规格关键词") String keyword) { ... }

    @Tool(description = "查询某物料近12个月成交均价，单位：元")
    PriceStat lastPrice(@ToolParam(description = "物料编码") String itemCode) { ... }

    @Tool(description = "查询供应商在某品类的准时交付率与质量合格率")
    SupplierScore supplierScore(@ToolParam(description = "供应商编码") String code) { ... }
}

// 3. 结构化输出：自然语言 → 申请草稿
PurchaseRequisitionDraft draft = chatClient.prompt()
    .user("下个月A线要换200个0402封装10uF电容，最好月底前到")
    .call()
    .entity(PurchaseRequisitionDraft.class);

public record PurchaseRequisitionDraft(
    @Description("需求部门") String dept,
    @Description("物料明细，每行含物料编码、名称、数量、单位") List<Line> lines,
    @Description("期望到货日期，ISO-8601") LocalDate expectDate,
    @Description("信息不足时列出需要用户补充的字段") List<String> needMoreInfo) { }
```

---

## 七、数据模型要点

核心表约 22 张，重点几张：

- `item` / `supplier` / `category`：主数据，`item` 带 `embedding vector(1024)` 用于语义去重
- `purchase_requisition` + `pr_line`：状态机字段 `status`、`version` 乐观锁
- `rfq` / `quote` / `quote_line`：报价带 `valid_until`，比价要按有效期过滤
- `purchase_order` + `po_line`：`unit_price`、`qty`、`received_qty`
- `goods_receipt` + `gr_line` + `stock` + `stock_move`：库存只认 `stock_move` 流水，`stock` 是物化结果
- `invoice` + `match_result`：三单匹配差异码
- `kb_document` + `kb_chunk`（pgvector）
- `conversation` + `chat_message`：ChatMemory 落库
- `ai_call_log`：模型、token、耗时、工具链、成本

**向量表统一用 pgvector，元数据字段（`category_code`、`supplier_code`、`doc_type`）放在同一张表**，方便做 Advisor 的元数据过滤——这是 RAG 从"玩具"到"能用"的分水岭。

---

## 八、开发迭代顺序

| 阶段 | 内容 | 验收标准 | 参考工期 |
|---|---|---|---|
| **S0 骨架** | 工程结构、docker compose、Flyway、认证、统一异常与返回体 | `docker compose up` 一条命令起来，Swagger 可访问 | 3 天 |
| **S1 采购闭环（无 AI）** | mdm → pr → po → gr → 库存台账，状态机 + 简单审批 | 手工走完 PR 到入库全链路，库存数正确 | 1.5 周 |
| **S2 AI 基座** | ChatClient 装配、SSE 流式、会话记忆、`ai_call_log`、3 个只读 Tool | 助手能回答"某物料还有多少库存"并流式输出 | 1 周 |
| **S3 结构化与工具** | A1 一句话建申请、A6 物料去重、提示词版本化 | 10 条测试语句里 ≥8 条生成正确草稿 | 1 周 |
| **S4 RAG** | kb 模块、ETL、pgvector、引用返回、元数据过滤、拒答阈值 | 20 条合同问题，引用正确率 ≥80%，无关问题能拒答 | 1.5 周 |
| **S5 多模态与推理** | A4 报价单识别、A2 比价推荐、A5 异常解释 | 报价单明细召回 ≥85%，推荐理由每条可溯源 | 1.5 周 |
| **S6 打磨** | 评测集自动回归、成本看板、MCP Server、README 与演示脚本 | 一键跑评测出报告；演示 3 分钟不卡壳 | 1 周 |

**顺序设计原则**：先把业务闭环做完（S1），再上 AI。理由很实际——没有真实数据，AI 功能无法验收；而且先做业务能逼你把领域模型想清楚，后面 Tool 才写得干净。

---

## 九、复杂度控制清单

**明确不做**：多租户、多组织多币种、真实审批流引擎（用状态机 + 角色判断）、总账与税务、银行对接、微服务拆分、实时消息队列、复杂权限模型（数据权限只做"按品类/供应商过滤"一档）。

**必须做**：
- AI 功能开关 + 规则兜底（演示时能对比"有 AI / 无 AI"）
- Tool 返回精简 DTO，单次工具返回不超过 20 行
- 所有金额计算在 Java 侧，LLM 输出里禁止出现"计算得到"
- 提示词放 `resources/prompts/*.st` 并带版本号，改提示词不改代码
- golden set 先行：每个 AI 功能上线前先写 10 条测试用例

**常见坑**：
1. 上下文爆炸 —— Tool 返回整个实体，第 3 轮就超限。对策：DTO + 分页 + topK 限制。
2. RAG 答非所问 —— 分片太大（>800 token）或没有元数据过滤。对策：按合同条款边界切、加 `doc_type` 过滤。
3. 模型编数字 —— 让 LLM 算金额。对策：算好再喂给它，只让它解释。
4. 演示翻车 —— 依赖外网模型。对策：Ollama 本地模型兜底 + 预置录屏。

---

## 十、评测与观测

- **golden set**：40 条（A1 抽取 20、A3 问答 15、A5 解释 5），JSON 存库，JUnit 参数化跑
- **指标**：字段级准确率、工具调用成功率、RAG 引用正确率、拒答率、P95 延迟、单次会话 token 成本
- **回归**：`mvn verify -Pai-eval`，CI 里用 WireMock 固定模型响应，避免评测结果随机漂移
- **看板**：`ai_call_log` 聚合出"每天调用次数 / token / 成本 / 失败率"，面试或答辩时这是最有说服力的一页

---

# 附录 A：RAG / 向量库 / 知识库 详细设计

## A.1 三个概念在项目里的分工

很多人把这三件事混成一个"AI 问答功能"，其实是三层不同职责：

| 概念 | 在项目中的实体 | 职责 |
|---|---|---|
| **知识库** | `kb` 模块 + `kb_document` 表 | 文档生命周期：上传、解析、版本、权限标签、到期下架 |
| **向量库** | `kb_chunk` 表（pgvector） | 存储：向量 + 原文 + 元数据同表，负责相似度检索 |
| **RAG** | `infrastructure.ai.rag` + Advisor | 调用链：离线 ETL 入库、在线检索增强、引用回传 |

三者缺一：只有知识库没有向量库 → 只能关键词搜；有向量库没有 RAG 编排 → 检索到的片段塞不进上下文；有 RAG 没有知识库治理 → 文档乱、答得偏。

## A.2 向量库选型

| 方案 | 优点 | 缺点 | 结论 |
|---|---|---|---|
| `SimpleVectorStore` | 零依赖，10 行跑通 | 内存态，重启丢失 | 只用于写单测 |
| **pgvector** | 与业务表同库，可 JOIN 元数据，事务一致 | 千万级以上需调索引参数 | **选它** |
| Redis Vector | 快，适合会话缓存 | 元数据过滤弱，另起中间件 | 不选 |
| Milvus / Qdrant | 大规模、专业过滤 | 多一个组件要运维 | 不选 |

练手项目的文档量大概几百到几千个 chunk，pgvector 的 HNSW 索引完全够，且**元数据过滤能直接写进 SQL 的 `WHERE`**，这是它最大的优势。

## A.3 语料与分片策略

分片是 RAG 效果的第一决定因素，比换模型重要得多。不同语料必须用不同切法：

| 语料 | 切片单位 | chunk 大小 | overlap | 元数据 |
|---|---|---|---|---|
| 采购管理制度 | 按「章—条」标题切 | 600–800 token | 80 | `doc_type=policy`, `dept` |
| 框架合同 | 按条款切（一条一款） | 400–600 | 0（条款独立） | `supplier_code`, `category_code`, `valid_from/to` |
| 供应商资质 | 整份或整页 | ≈300 | 0 | `supplier_code`, `cert_type`, `expire_at` |
| 报价单 | 按行项目切，一行一 chunk | 一行 | 0 | `supplier_code`, `quote_no` |
| 历史采购案例 | 按单据切（摘要+明细） | 500 | 50 | `category_code`, `amount_band` |

**两条硬规则**：
1. **表格绝不按字符切**。先用 Tika 解析出表格，转成 Markdown 表再按行切，否则行列错位，模型读到的是乱码。
2. **overlap 只在叙述性文本上开**。条款、报价行这类结构化内容开了 overlap 反而制造重复召回。

## A.4 元数据表结构

```sql
create table kb_document (
  id bigserial primary key,
  title varchar(200) not null,
  doc_type varchar(32) not null,        -- policy / contract / cert / quote / case
  supplier_code varchar(32),
  category_code varchar(32),
  version int not null default 1,
  content_hash varchar(64) not null,    -- 增量索引判重用
  status varchar(16) not null,          -- INDEXING / READY / EXPIRED / DELETED
  valid_from date, valid_to date,
  file_key varchar(255),                -- MinIO 对象键
  created_at timestamptz default now()
);

create table kb_chunk (
  id bigserial primary key,
  document_id bigint not null references kb_document(id),
  chunk_index int not null,
  content text not null,
  embedding vector(1024),               -- 维度与所选 embedding 模型一致
  page_no int,
  char_start int, char_end int,          -- 用于前端原文高亮
  doc_type varchar(32) not null,         -- 冗余，避免检索时 JOIN
  supplier_code varchar(32),
  category_code varchar(32),
  tsv tsvector generated always as (to_tsvector('simple', content)) stored
);

create index idx_chunk_embedding on kb_chunk using hnsw (embedding vector_cosine_ops);
create index idx_chunk_tsv on kb_chunk using gin (tsv);
create index idx_chunk_meta on kb_chunk (doc_type, supplier_code, category_code);
```

`doc_type` / `supplier_code` 冗余到 chunk 表是刻意的：检索时过滤条件直接走索引，不 JOIN、不回表。

## A.5 在线检索策略

```
用户问题
  → ① 查询改写（多轮场景把「那它的账期呢」补全为「XX 供应商的账期是多少」）
  → ② 混合检索：向量 topK=20 ＋ 全文 tsvector topK=20
  → ③ RRF 融合排序
  → ④ 元数据过滤（权限 + 当前上下文，如当前 PO 的供应商）
  → ⑤ 相似度阈值 0.65，低于的直接丢弃
  → ⑥ 可选 rerank（bge-reranker，本地 Ollama 跑）
  → ⑦ 取 topN=6 拼上下文
```

**为什么必须混合检索**：物料编码 `CAP-0402-10UF-25V`、合同编号 `HT-2024-0817` 这类精确串，纯向量检索经常召回不到语义相近但编号不同的条款；反过来纯关键词检索又理解不了"能退货吗"和"质量异议期"的语义关联。两路召回 + RRF 融合是性价比最高的方案。

## A.6 引用回传（这是"能用"和"能信"的分界）

- chunk 表存 `page_no` + `char_start/end`，检索结果里带出来
- 提示词要求：**每个结论后标 `[n]`，无依据时明确写"知识库中未提及"**
- 接口返回结构化 `citations` 数组，前端渲染成可点击的角标，点击跳转 PDF 对应页并高亮
- **引用信息必须由代码回填，不能让模型自己写文件名和页码**——模型会编。做法是检索时给每个片段编号，模型只输出 `[1][2]`，代码再映射回真实出处

## A.7 权限过滤必须在检索层做

用提示词说"不要回答其他供应商的合同"是无效的——文档已经进上下文了，模型只是被"请求"别说。正确做法是在检索前就把不可见的 chunk 排除：

```java
// 检索前按当前用户可见范围构造过滤条件
FilterExpression filter = new FilterExpressionBuilder()
    .and(
        b.in("doc_type", List.of("policy", "contract")),
        b.in("category_code", currentUser.visibleCategories()),
        b.eq("status", "READY"))
    .build();

SearchRequest request = SearchRequest.builder()
    .query(question)
    .topK(20)
    .similarityThreshold(0.65)
    .filterExpression(filter)
    .build();
```

## A.8 拒答与降级

| 情况 | 处理 |
|---|---|
| 检索结果为空 / 全部低于阈值 | 直接返回固定话术"知识库中没有相关依据"，**不进 LLM** |
| 检索有结果但模型说"未提及" | 正常返回，前端展示检索到的原文片段供用户自查 |
| 模型服务不可用 | 降级为纯检索模式，只返回片段列表 + 相似度，不生成答案 |
| 问题涉及金额计算 | 路由到工具，不进 RAG |

## A.9 增量索引与失效

- 上传时算 `content_hash`，相同则跳过；不同则**先软删旧 chunk 再写新的**（同一事务）
- 索引任务走任务表 + `@Async`，前端用 SSE 拿进度（`PARSING → CHUNKING → EMBEDDING → READY`）
- 定时任务扫 `valid_to < now()` 的合同，置为 `EXPIRED` 并从检索过滤条件里排除
- 文档删除只做软删，chunk 保留 7 天再物理清理，避免误删后无法回溯

## A.10 评测（RAG 项目最容易糊弄、也最该做的一步）

30 条问答对，每条标注标准答案与正确出处：

| 指标 | 含义 | 目标 |
|---|---|---|
| hit@5 | 正确 chunk 是否进前 5 | ≥ 85% |
| 引用正确率 | 答案引用的出处是否真是依据 | ≥ 80% |
| 拒答准确率 | 该拒的问题拒了、不该拒的答了 | ≥ 85% |
| 忠实度 | 答案内容能否在上下文中找到支撑 | 人工抽检 20 条 |

错误要归因到三类：**切片错**（chunk 里根本没有答案）、**检索漏**（有但没召回）、**生成编**（召回对了但答歪了）。三类问题的修法完全不同，不归因就会盲目换模型。

## A.11 五个必踩的坑

1. **切片太大**：1000+ token 的 chunk 检索命中率高但答不准，模型被无关内容带偏。制度类文档宁小勿大。
2. **没有元数据**：全库一把梭，问 A 供应商答出 B 供应商的条款。
3. **只做向量检索**：编号、型号、金额这类精确查询全军覆没。
4. **引用造假**：让模型自报出处，一定编。必须代码回填。
5. **语料混装**：制度、合同、报价单塞进一个索引，召回质量互相拖累。用 `doc_type` 分区过滤，必要时分索引。

## A.12 代码骨架

```java
// 离线：ETL 入库
@Component
class KbIndexer {
    void index(KbDocument doc, Resource file) {
        List<Document> docs = new TikaDocumentReader(file).get();
        List<Document> chunks = new TokenTextSplitter(700, 350, 5, 10000, true).apply(docs);
        chunks.forEach(c -> c.getMetadata().putAll(Map.of(
            "document_id", doc.getId(),
            "doc_type", doc.getDocType(),
            "supplier_code", nullSafe(doc.getSupplierCode()),
            "category_code", nullSafe(doc.getCategoryCode()))));
        vectorStore.add(chunks);   // 自动调 EmbeddingModel
    }
}

// 在线：Advisor 装配
QuestionAnswerAdvisor qa = QuestionAnswerAdvisor.builder(vectorStore)
    .searchRequest(SearchRequest.builder()
        .topK(6)
        .similarityThreshold(0.65)
        .filterExpression(userScopeFilter())
        .build())
    .build();

String answer = chatClient.prompt()
    .system(POLICY_QA_PROMPT)      // 含「必须标注 [n]，无依据说不知道」
    .user(question)
    .advisors(qa)
    .call()
    .content();
```
