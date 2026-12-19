# DECISIONS · 实现决策记录

> 规则：文档未覆盖的细节，选**最小实现**并在此追加一行。格式固定四列，按时间倒序（最新在上）。
> 不要删除历史条目——被推翻的决策标注「已废弃」并说明原因。

| 日期 | 问题 | 选择 | 理由 |
|---|---|---|---|
| 2026-12-19 | 周报 `stats` 三个数字怎么算、统计区间怎么定 | `prCount` = 区间内新建 PR 数（全部状态）；`poAmount` = 区间内新建且非 `DRAFT/CANCELLED` 的 PO `total_amount` 之和，按 `docs/03` 3.11 示例取 2 位小数 `HALF_UP` 字符串；`anomalyCount` = 区间内 `st_match_result.result <> MATCHED` 的记录数；区间取 `[from 00:00, to 次日 00:00)`（含首尾日）；三个数字全部由系统 SQL 直算 | `docs/03` 3.11 只给响应示例，未定义口径。PR 全部状态计入体现流程活跃度；PO 金额排除草稿与取消是财务口径（与价格统计一致）。`anomalyCount` 只能从已有持久化的三单差异表取数——交期延误与报价偏离目前实时计算不落异常表，记为已知边界，待后续异常表再扩口径 |
| 2026-12-19 | 周报里模型负责什么、无 Key 或失败怎么返回 | 统计数字与 `stats` 永取系统结果，模型只负责把事实组织成 Markdown；无 Key 时不调模型、不写 `as_ai_call_log`，直接返回规则模板；模型两次失败或输出为空 → `recordFailure(90003)` 后降级模板；空输出或调用异常重试一次；输出首尾 ```markdown 围栏剥离后返回；周报端点登录即可，无额外角色限制 | `docs/04` S 系列与 `docs/08` T5.4 要求「统计数字与数据库一致、Markdown 可直接渲染」；模型只做排版不会碰审计数字。周报是辅助汇报，模型不可用不应让端点报错；模板保证零 Key 也有可渲染正文。与比价推荐/异常解释保持同一套降级与计量口径 |
| 2026-12-19 | 非法 JSON / 日期格式请求体如何响应 | `GlobalExceptionHandler` 增加 `HttpMessageNotReadableException` → `10001`（HTTP 400），消息 `"请求体格式错误"`（全局生效，不只周报） | 原先未显式处理会落到 `500/10000`，让前端无法区分客户端格式错误与服务端故障；`HttpMessageNotReadableException` 在 `@Valid` 之前发生，统一归到 `PARAM_INVALID` 符合 `docs/07` 参数校验语义 |
| 2026-12-19 | 异常解释的 `refId` 指向什么、`type` 怎么解析 | `DELAY` → 采购订单 id；`PRICE_DEVIATION` → 报价单（`sc_quote`）id；`MATCH_DIFF` → 发票（`st_invoice`）id（读其最新一条匹配结果）；`type` 忽略大小写，非法值或缺失 `10001`，在闸门之前拦截 | `docs/03` 3.11 只给 `{type, refId}`，没定义 `refId` 的实体；挂到各异常的**权威单据**上，事实才能从库直接算出来。在闸门前拦截参数错误，避免无意义占用并发位与日限；小写归一化让前端不必做字符串转换 |
| 2026-12-19 | 异常解释里"是否异常"和事实数字由谁决定 | 全部由规则引擎判定与计算并写入 `facts`；模型只生成 `summary`、`possibleCauses`、`suggestedActions`（各清洗为非空、最多 3 条），响应中的 `facts` 永远取规则结果，不采纳模型输出 | 异常判定与数字是审计口径，`docs/04` S-5 要求 facts 与规则一致；把数字交给模型会幻觉且不可复现。模型的价值只在把结构化事实翻译成业务语言与跟进动作 |
| 2026-12-19 | 异常解释各类型的判定口径 | `DELAY`：逐 PO 行取 `expectDate`（为空退 `order_date + 供应商 leadTimeDays`），已收满的行取**已过账收货的最晚收货日**、否则取今日，`max(0, actual−expect)` 最大延误 >3 天为异常；`PRICE_DEVIATION`：逐报价行对近 12 个月成交均价 `avgPrice` 算 `(unitPrice−avg)/avg×100`，绝对值 >15% 且样本 >0 记为异常行；`MATCH_DIFF`：官方结果直接取该发票最新一条 `st_match_result`，`result != MATCHED` 即异常，`amountGap = Σ unitPrice×diffQty`，该发票无匹配记录 `10004` | 阈值与统计窗口来自 `docs/04` S-5（延误 >3 天、偏离 ±15%、近 12 个月）；未收货订单按今日持续累计延误，避免放过未过账的拖延。已收满按真实到货日，防止"刚收到货但已超期"被当天日期掩盖 |
| 2026-12-19 | 异常解释非异常 / 无 Key / 模型失败怎么返回 | 非异常 → 直接返回 `summary="无异常"` + 规则 `facts`，不调模型、不写调用日志；无 Key → 规则模板的中文解释与建议，不调模型；模型或解析两次失败 → `recordFailure(90003)` 后降级为规则模板（HTTP 200/code 0）；三类 `10004` 透传为 404 | 非异常没有可解释内容，调模型既浪费配额又可能被"编"出一个异常；无 Key 时接口仍应可用（`docs/04` 只要求异常时事实一致），所以模板降级比抛错更符合"辅助解释"定位 |
| 2026-12-19 | 比价推荐的推荐供应商由谁定、多物料 RFQ 怎么选 | 代码按每行 `SourcingScore` 加权分（含绩效）选行内最优，跨行取全局加权分最高的一条报价作为唯一 `recommendedSupplierCode`（同分按 `supplierCode`→`itemCode`→单价升序）；模型只写 `reason`/`risk`，返回的 `supplierCode` 必须等于规则结果，否则重试一次，两次不一致则丢弃模型输出并降级 | `docs/04` S-3 要求推荐与规则最优一致；模型不能决定中标供应商，但可把比价数据翻译成可读理由。多物料 RFQ 契约只给一个 `supplierCode`，取全行加权最高与比价表停在行级不矛盾（逐行比较用于展示，推荐用于整单） |
| 2026-12-19 | 无 Key / 模型失败 / 无有效报价时推荐接口怎么返回 | 无 Key：不调模型、不写调用日志，直接返回规则结论 + 模板化 reason/risk；模型异常或两次输出不合规：`recordFailure(90003)` 后同样降级为规则结论 + 模板文案（HTTP 200/code 0）；RFQ 无有效报价抛 `90007`（HTTP 200，message 含"无有效报价"），RFQ 不存在 `10004` 透传；`rfqId` 缺失/非正 `10001` 且在闸门之前拦截 | 推荐是辅助决策，不应因模型不可用而让比价页报错（`docs/04` S-3 验收只要求一致率）；90007 让前端区分"没报价"与"网关拒绝"。闸门前校验避免无意义占用并发位与日限 |
| 2026-12-19 | `GET /sourcing/rfqs/{id}/comparison` 的 `aiRecommendation` 是否自动填充 | 保持 `null`，推荐只走显式 `POST /ai/sourcing/recommend`；`ComparisonView.ScoreDetail` 字段由 `String` 改为 `BigDecimal`（输出 JSON 数字，2 位小数） | 比价表是只读查询，随时自动调用模型会消耗配额、放大延迟且让 `verify-b4` 依赖 Key；显式端点方便前端按需调用。`ScoreDetail` 改用数值与比价表 `score`/性能率（字符串）分工明确，加权分直接可比 |
| 2026-12-19 | 模型 `supplierCode` 不一致的证据怎么留 | 新增 V9 幂等迁移给 `as_ai_call_log` 补 `detail json` 列，记录 `{"action":"DISCARDED_SUPPLIER_MISMATCH","ruleSupplierCode":...,"modelSupplierCode":...,"note":...}`；`docs/02` DDL 同步 | `as_ai_call_log` 原有列（scene/model/token/cost/latency/tool_chain/error_code）没有放模型返回摘要的位置；不一致是模型可靠性问题，需要能从日志反查是哪次调用、模型报的是谁，否则"降级了"没有证据 |
| 2026-12-18 | 报价单 OCR 端点放哪儿、要不要直接落 `sc_quote` | 移到 `ai` 包 `QuoteOcrController`（路径仍是 `/sourcing/rfqs/{id}/quotes/ocr`），`QuoteOcrService` **只返回 `QuoteDraft` 草稿、不写库**；确认后仍走 `POST /sourcing/rfqs/{id}/quotes` | 写入路径只有一条，避免 OCR 与手工录入两套校验口径打架；`docs/03` 3.6 对 OCR 的定位就是"辅助录入"，草稿带 `unmatched/needConfirm` 等人工确认。`SourcingController` 去掉占位后 RFQ 仍是 6 个端点 |
| 2026-12-18 | 报价单文件格式与大小怎么定、PDF 怎么喂模型 | 扩展名白名单 `pdf/jpg/jpeg/png`，上限 10MB；PDF 先用 Tika 抽文本层（截断 12000 字），文本层为空时才用 PDFBox 渲染前 5 页（150 DPI）转 PNG 走多模态；图片直接走多模态 | 扫描版报价单是常态，直接拒掉不合理；文本层优先省 token 且精度高。限 5 页 + 10MB 是为避免一份长附件把一次调用撑爆，超页在日志里记下 |
| 2026-12-18 | OCR 行如何对齐主数据、置信度怎么算 | 物料：编码精确 0.95；名称精确 0.85（带规格同命中 0.95）；名称包含 0.75（带规格同命中 0.80）；低于 `ai.ocr.confidence-threshold`（默认 0.6）或并列多候选的行进 `unmatched`（附原因）；供应商按 code/name 在 30 家中精确/包含匹配，匹配不上置 `supplierCode=null`，不默认取第一家；整单置信度为匹配行均值，`needConfirm` 在 supplier 为空、有 `unmatched`、均值 <0.85 或存在非精确编码命中时为 true | 宁可不认，也不能把猜出来的编码写进比价表；未对齐行进 `unmatched` 让用户补录。供应商不默认取第一家，避免把报价记到错误供应商名下 |
| 2026-12-18 | 模型不可用 / 输出不是 JSON / 文件解析失败怎么返回 | 统一 `80005`（`QUOTE_OCR_FAILED`）并带「请手工录入」文案；无 Key 时不调模型直接 80005；模型输出用 `.call().content()` 手工剥 `json` 围栏后严格解析，一次重试后仍失败记 `as_ai_call_log` 并抛 80005 | `docs/04` S-4 要求整单失败统一 80005，前端是"重试/手工录入"两种动作，不区分 90001 与 80001 免得误导。多模态消息里的 `.entity()` 在部分兼容端点会带围栏，手工剥离更可控 |
| 2026-12-18 | `KB_QA` 场景怎么接 RAG | 不引入 Spring AI 的 `QuestionAnswerAdvisor`；在 `AiChatService` 里显式调 `KbService.search`，再由 `KbQaSupport` 把命中拼成 `<context>` 追加到 `system` | `QuestionAnswerAdvisor` 会把检索内容拼进 user 消息并走自己的模板，既改写用户原文、又难以在 SSE 里于 `delta` 之前精确逐个发 `citation`。服务端编号（模型只看到 `[n]`）才能保证 `chunkId/documentId/pageNo` 不被模型编造（docs/04 4.6），且无命中时可直接跳过模型 |
| 2026-12-18 | `KB_QA` 检索无命中 / 检索服务失败怎么办 | 无命中 → 固定话术「知识库中未找到相关依据。」直接 `delta → done`，`tokenIn/tokenOut=0`、不调模型；检索抛 `BizException` → `error` 事件沿用其错误码（如 `80002`）、`RuntimeException` → `90001`，并 `recordFailure` 记调用日志，不落 500 | 拒答比让模型在无证据时自由发挥安全；跳过模型省 token 且避免编造。`docs/07` 边界 41 要求 PG/检索不可用时 `KB_QA` 返回"检索服务暂不可用"而其它功能正常，所以必须走 SSE `error` 事件而不是 `GlobalExceptionHandler` |
| 2026-12-18 | `citations` 何时落库、SSE 里放哪儿 | `citation` 事件在 `meta` 之后、模型 `delta` 之前按命中顺序发（`index` 从 1 连续，`{index,title,pageNo,chunkId,documentId}`）；只有 `KB_QA` 分支把 `citations` 写入 `as_message.citations`，其它场景保持 NULL | 前端按 `meta → citation* → delta* → done` 解析；模型只输出 `[n]`，引用对象由服务端映射。非 RAG 场景写空数组会被误读成"已检索且无引用"，NULL 才表示"未走检索" |
| 2026-12-18 | RAG 上下文的预算 | 单条切片截断到 `KbQaSupport.MAX_HIT_CHARS=1200` 字符（超长加 `…`），命中条数沿用 `ai.rag.final-top-n`（默认 6）与 `KbService.search` 同口径；`topK` 默认 20、阈值 `ai.rag.similarity-threshold` | 防止一份长文档把上下文吃满；不另设第二套 topN 参数，避免 `/kb/search` 与对话引用条数不一致 |
| 2026-12-11 | 物料向量存哪儿 | 新建 `vec_item(item_id, embedding)` 独立表，**不复用 `vec_chunk`** | `vec_chunk` 的生命周期挂在文档上（重建/软删时整批删除），物料向量的生命周期挂在主数据上；混在一张表里，一次文档重建就会把 200 条物料向量连带清掉，且 `chunk_id` 与 `item_id` 语义不同没法共存主键 |
| 2026-12-11 | 物料向量存哪儿 | 新建 `vec_item(item_id, embedding)` 独立表，**不复用 `vec_chunk`** | `vec_chunk` 的生命周期挂在文档上（重建/软删时整批删除），物料向量的生命周期挂在主数据上；混在一张表里，一次文档重建就会把 200 条物料向量连带清掉，且 `chunk_id` 与 `item_id` 语义不同没法共存主键 |
| 2026-12-11 | 首次去重时向量表还是空的怎么办 | **懒回填**：`dedupe` 入口比对 `vec_item` 条数与 `mdm_item` 条数，不一致就整表重建（200 条几十毫秒） | 放启动期会拖慢冷启动、且主数据日后新增仍会不一致；放单独的运维按钮则"忘了点"就等于功能失效。懒回填把一致性检查放到真正用它的那一刻，代价只有首次请求多几十毫秒 |
| 2026-12-11 | 模型裁决不可用时，去重接口要不要报错 | **不报错**：返回相似度候选 + `verdict=null` + `degraded=true`，不抛 `90003` | 去重是"帮人工判断"的辅助能力，相似度列表本身就有用；而 `90003` 是"结构化输出失败"的语义，会让前端把整个面板标红。`degraded` 单独表示"没查过/没判过"，避免与"查过且确实没有相似物料"混淆 |
| 2026-12-11 | 模型漏判某个候选时，`verdict` 填什么 | 留 `null`，**不预填 `DIFFERENT`** | 预填等于把"模型没说"当成"模型说不同"，最坏情况是人工照单录入重复物料。`null` 在契约里是合法值（`docs/03` 3.11 的 `verdict` 可为空），前端按"待人工判断"渲染 |
| 2026-12-08 | 评测的 TOOL/SCENE 两类怎么在没有 `AI_API_KEY` 的情况下评 | 先写一层确定性规则路由（`EvalRouter`），把它当作**基线**，模型接入后再比增量 | 这两类用例本来是想验"模型选得对不对"，但没 Key 时模型调不通，整批就永远是"跳过"，评测等于没做。规则层能把 30 条工具选择与 10 条场景识别变成可执行的回归：规则答不对的用例说明问句本身含糊，值得回看提示词；后续模型的增量也才有对照系 |
| 2026-12-08 | 需要真实模型才能评的用例（`STRUCT`）没 Key 时算失败还是跳过 | 跳过（`SKIP`），且通过率分母**不含**跳过项 | 把"没测"当"没通过"会让通过率变成"Key 配没配"的度量，而不是"系统好不好用"的度量。报告里单列 skip 数并写明原因，既诚实又不污染分数 |
| 2026-12-08 | KB 类评测基线 18/20 要不要为了全绿去调阈值或改问句 | 不调。如实记 18/20，并把 2 条失败写进报告与文档 | 失败的 2 条（"质量异议期是多久""公司的营业执照信息在哪份材料里"）正是 `local-hash` 没有语义泛化的证据：问句一长，字符 n-gram 相似度被稀释，"质量保证协议"根本进不了候选。改阈值只是把噪声当信号，改问句则是把测试改成迁就实现。留着这 2 条，换真实 embedding 后它就是可量化的提升证明 |
| 2026-12-08 | 软删的文档怎么"恢复" | 不提供恢复接口，只能重新上传原文件（生成新文档，旧记录保持 `DELETED`） | 软删的语义是"这份内容作废"，复活旧记录会让 `contentHash` 唯一性与审计轨迹变得模糊；重新上传走的是同一条去重/切片路径，行为一致且可审计。代价是验收脚本每跑一遍会多留一份 `cert-02.txt`（开发库可接受，脚本断言已改成相对基准） |
| 2026-12-08 | 上传/重建后异步索引为什么全部卡在 `PENDING` | 把触发点从"事务内"移到 `TransactionSynchronization.afterCommit`（新增 `KbService.triggerIndex`） | `upload`/`rebuild` 标了 `@Transactional`，而 `KbIndexService.index` 是 `@Async` + `REQUIRES_NEW`：异步线程的新事务读不到尚未提交的文档行，`findById` 为空 → 方法直接 return，任务永远 PENDING，且**没有任何异常日志**（20 份文档全部卡住才被发现）。`isSynchronizationActive()` 为 false 时（单测无事务）仍直接调用，行为不变 |
| 2026-12-08 | 内容相同的文档重复上传，元数据（有效期等）要不要覆盖 | **不覆盖**：命中 `contentHash` 且状态为 READY 时直接返回已有文档；但**入参格式校验前置**到去重之前 | 去重的目的是"同一份制度不要灌两遍向量"，覆盖元数据会让"复用了哪一版"变得不可预期。反过来说，校验必须前置——`validTo="2027/12/31"` 这种非法值原先因为走了复用分支被静默吞掉，接口返回 200，实测才发现 |
| 2026-12-08 | 没有 `AI_API_KEY` 时知识库检索怎么验收 | `ai.embedding.provider=local-hash`：零依赖的字符 n-gram 哈希向量（512 维），默认值；切 `openai` 走真实 `bge-m3` | RAG 的验收点是"索引能建起来、检索能召回、过期/软删能过滤"，这些与向量质量无关。`local-hash` 让整条链路在没有 Key、没有外网的环境里也能跑完 54 条断言；换成真实 embedding 只需改一个配置项。代价是它没有语义泛化能力（同义改写召回差），所以 `docs/10` 把"换真实模型复测召回率"列为遗留项 |
| 2026-12-08 | SSE 流为什么"只收到 meta 就断" | `publishOn(Schedulers.boundedElastic())` + `onErrorResume(...)` + `subscribe()` 三件套 | 原先在 Worker 线程用 `blockLast()` 且只挂 `doOnError`：Reactor 的错误会继续向下传播，末端抛 `ErrorCallback` 直接掐连接；`blockLast()` 又占住线程让 delta 攒在缓冲区。改成 `subscribe()` 后入口立即返回，meta 先 flush；`onErrorResume` 把模型异常转成 SSE 的 `error` 事件 |
| 2026-12-08 | 流式响应提交后 Spring Security 又抛 `AuthorizationDeniedException` | `SecurityConfig` 加 `.dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()` | SSES 走 Servlet 异步派发，`ON_COMPLETED` 时容器会再进一次过滤器链；`anyRequest().authenticated()` 此时没有 SecurityContext，于是记 "Access Denied" 且 "response already committed"。异步/错误派发不需要重新鉴权，放行即可 |
| 2026-12-08 | 闸门拒绝要不要走 SSE `error` 事件 | 要。`chat()` 里闸门 `BizException` 也经 `failStream` 发 `error` 事件并 `complete()`，**绝不** 让它冒到 `GlobalExceptionHandler` | 端点 `produces=text/event-stream` 已锁定响应类型，此时改回 JSON 会 500；且前端统一按事件名解析，闸门拒绝与模型失败用同一套契约更稳 |
| 2026-12-08 | 未知场景（`scene` 非法）为什么会 500 | `AiScene.of` 返回 `null` 时不能直接 `scene.name()`；先算 `sceneCode`（null 用原始入参），再交给 `gate.ensureScene` 抛 `90009` | 建 `AiCallLog` 草稿发生在闸门之前，`scene.name()` 的 NPE 绕过了闸门，被兜底成 10000/500。日志字段用原始入参还能反查是哪个值写错了 |
| 2026-12-08 | Flyway 在已经手工执行过 DDL 的库上怎么办 | 迁移一律写成幂等：`information_schema` 探测 + `prepare/execute` 动态 SQL | dev 库曾手工建过 `as_ai_call_log` 的列与索引，V6/V7 直接 `alter` 会报 `Duplicate column name`（1060），整个应用起不来。幂等探测让迁移在任何起点都能跑 |
| 2026-12-08 | 并发位与熔断用什么状态 | 内存态（`ConcurrentHashMap<userId,AtomicInteger>` + `AtomicLong circuitOpenUntil`），按 `userId` 隔离 | 熔断的目的是"别再打坏下游"，不是精确配额；多实例各熔各的可以接受。做全局熔断得先有 Redis，属 B9 之外。**绝不**用全局并发计数，否则一个人开满名额别人永远 90010 |
| 2026-12-08 | 会话归属校验放在闸门之前还是之后 | 之后 | 闸门里"开关/场景/长度/日限/并发"都是便宜的判断，先挡掉明显不合法的请求再查库；同时保证闸门拒绝的 `Lease` 尚未分配，不需要归还 |
| 2026-12-08 | 三单匹配按"单张票"还是"累计"口径比对 | **累计口径**：数量比 `ΣPO行数量` vs `Σ已过账收货`，金额比 `该 PO 累计开票净额` vs `Σ(收货数×PO单价)` | `st_invoice` 没有明细行，逐张票比对会让"分次开票"永远判 `AMOUNT_DIFF`（每张都不足额）；累计口径下第二张补足即 `MATCHED`，与 `docs/07` 边界 25"分次开票允许"一致。代价是单张票的金额差异会被累计掩盖，故同时保留 110% 超额告警 |
| 2026-12-08 | `PRICE_DIFF` 在 S1 是否产生 | 暂不产生，枚举保留 | 无发票明细行时，"价格差"与"金额差"是同一判据（都落到 `Σ收货×单价 vs 累计开票`），强行区分会让同一事实出现两种结论。等 S2 加 `st_invoice_line` 后再启用，`docs/07` L54 与 `docs/03` 3.9 的 `MISMATCH/QTY_DIFF` 冲突也一并回填 |
| 2026-12-08 | 匹配差异抛异常后，差异记录如何保住 | `@Transactional(noRollbackFor = BizException.class)` | 差异要走 `HTTP 200 + code=70001 + data`（`docs/07` 边界 24"差异不阻断"），只能抛 `BizException`；若参与回滚，刚写的 `st_match_result` 和发票状态会被一起撤销，接口返回体也就丢了证据 |
| 2026-12-08 | 测试如何分层 | 用 JUnit `@Tag` 分 `unit` / `it` 两层；`mvn test` 默认排除 `it`，`mvn test -Dtest.excludedGroups=` 跑全量 | 现有 6 个用例都 `@SpringBootTest` 连真库，改一行代码也要等 Docker；分层后业务单测 0.13s 出结果，集成测试仍能一条命令跑全。不引入 Testcontainers，与用户「要求 compose 已起」的约定一致 |
| 2026-12-08 | 实体公共字段怎么复用 | `BaseEntity` 抽象类承载 `id/version/created_at/created_by/updated_at/updated_by`，`@PrePersist`/`@PreUpdate` 填充 | 5 个审计列在 V1 里几乎每张表都有，逐表复制既易错又易漏；放在 `@MappedSuperclass` 上零成本。`created_by` 为 `not null`，无登录态（Flyway、定时任务）回退 `system` |
| 2026-12-08 | 金额怎么序列化给前端 | `BigDecimal` 一律 4 位小数**字符串**（`MoneySerializer`，`Money` 工具类统一 scale/舍入） | JS 的 number 只有 53 位精度，采购单价常为 `0.0810` 这类 4 位小数，序列化成 JSON 数字会丢精度；字符串化与 docs/03 3.1 一致 |
| 2026-12-08 | `/sourcing/rfqs/{id}/quotes/ocr` 是否在 S1 做 | 不做，S1 期间该端点返回 `80005`，真实 OCR 推迟到 S5 | OCR 依赖 MinIO 上传 + 多模态模型 + 人工校对 UI，属 KB/AI 范畴；S1 验收只看采购闭环。保留端点是因为 docs 3.4 已列出契约，前端联调需要稳定响应而非 404 |
| 2026-12-08 | 前端工程放哪里、用什么栈 | 独立仓库 `D:\Project\procure-mate-web`：Vue 3 + TypeScript + Vite + Element Plus + Pinia + Vue Router | 与 docs/01 第 90 行「前端为独立 Vue3 静态站点」一致；后端只提供 `/api/v1` 与 CORS，前后端可独立发版 |
| 2026-12-07 | 幂等键如何判断"同 key 不同 body" | 新增 V4 迁移，`pf_idempotency.request_hash` 存请求体 SHA-256 | 原表只有响应字段，无法区分重复重试与参数被改；哈希列最小改动且可索引 |
| 2026-12-07 | 并发重复请求如何只执行一次 | 先插入 `response_status=0` 的占位记录，业务完成后再补全；5xx 删除占位 | 唯一键天然互斥；失败不缓存，避免客户端重试永远拿到同一个 500 |
| 2026-12-07 | 审计日志如何写入 | `@Audit` 注解 + AOP 切面（SpEL 取 entityId/detail），写库失败只告警 | 业务代码零侵入；审计不是主链路，不能因它失败 |
| 2026-12-07 | 访问不存在路径返回 500 | `GlobalExceptionHandler` 增加 `NoResourceFoundException` → `10004` | Spring Boot 3.2+ 静态资源未命中抛该异常，此前被兜底成 10000 |
| 2026-12-07 | V2 造数脚本怎么维护 | 由 `tools/seed/generate_seed.py` 以固定随机种子生成 SQL | 900+ 行手写易错；固定种子保证重复生成一致，便于评审与调数 |
| 2026-12-07 | 20 份知识库 PDF 是否放进 V2 | 不放，推迟到 S4 | PDF 需要真实文件 + MinIO 上传 + 解析入库，属于 KB 功能；S1 验收不依赖知识库 |
| 2026-12-07 | MinIO 官方镜像从 Docker Hub 下架（`minio/minio` 拉取失败） | compose 改用 `ghcr.io/coollabsio/minio:latest`（官方二进制 RELEASE.2025-10-15 的自动构建） | 保留 MinIO 的 S3 兼容与 console 行为，`minio` SDK 无需改动；镜像内容与官方一致 |
| 2026-12-07 | Docker Hub 在本机网络不可达 | 配置 registry 镜像 `docker.m.daocloud.io` / `docker.1ms.run` / `hub.rat.dev`（`~/.docker/daemon.json`） | 直连 `registry-1.docker.io` 超时；镜像加速后 mysql/pgvector/minio 均可拉取 |
| 2026-12-07 | 本地开发依赖怎么跑 | 全部走 `docker compose`（MySQL 8.4 / pgvector:pg16 / MinIO）；本机原有 MySQL 8.4 已卸载清理，数据备份在 `D:\DevCache\mysql-backup-20261207-1635.zip` | 与交付形态一致，3306/5432/9000 端口独占，避免本机服务与容器混用 |
| 2026-12-07 | 镜像与依赖缓存放哪 | Docker Desktop 装到 `D:\dev\docker`，镜像/卷数据目录 `D:\DevCache\docker\data`；Maven 本地仓库 `D:\dev\maven\repo`（阿里云镜像） | C 盘空间紧张，镜像、依赖、数据全部落 D 盘 |
| 2026-12-07 | 数据库选型：纯 PG 还是 MySQL + PG | MySQL 8 业务主库 + PG 向量派生库 | 市场适配性（国内企业以 MySQL 为主）；PG 只承担 pgvector 检索，定位为可丢弃的派生索引，不引入跨库事务 |
| 2026-12-07 | 是否使用 `spring-ai-starter-vector-store-pgvector` | 不用，自实现 `PgVectorStore` | 该 starter 自动配置 `DataSource` 与 JPA 冲突，与双数据源不兼容；自实现约 150 行，且能控制过滤算子范围 |
| 2026-12-07 | 物料历史价格的数据来源 | 从 `po_line` 聚合，不建独立价格历史表 | 避免冗余数据源；历史 PO 本身就是价格事实，造数时生成 60 张历史 PO 即可 |
| 2026-12-07 | 比价推荐由谁决定中标供应商 | 代码算加权分，模型只生成推荐理由 | 避免模型输出不可复现的决策；`supplierCode` 以代码结果为准，模型返回不一致时丢弃 |
| 2026-12-07 | 中间件引入方式 | 全部做成可插拔增强，各有 `enabled` 开关 | 中间件故障不得影响主链路；`docker compose -f docker-compose.core.yml up` 必须完整可用 |
| 2026-12-07 | PG 表结构由谁管理 | 启动时执行 `pg/schema-pg.sql`（幂等），不用 Flyway | 避免双 Flyway bean 的配置复杂度；PG 只有两张表，`if not exists` 足够 |
| 2026-12-07 | 双数据源如何装配 | 排除 4 个自动配置，全部 Bean 手工定义 | 存在两个 `DataSource` 时，Boot 的 `DataSourceAutoConfiguration` 会整体退让导致主库缺失；手工装配行为可预期 |
| 2026-12-07 | MySQL 连接池参数放哪 | 代码里设置（`DatabaseConfig`），yml 不写 `hikari.*` | `DataSourceProperties` 只绑 `url/username/password/driver-class-name`，嵌套的 `hikari.*` 不会生效，写在 yml 里会误导 |
| 2026-12-07 | 单号生成用行锁还是 upsert | `insert ... on duplicate key update cur_val = cur_val + 1` | 一条语句完成"初始化或自增"，InnoDB 自动加锁，避免两段式 `for update` 的空结果竞态 |
| 2026-12-08 | 定标后询价单进入什么状态 | `POST /rfqs/{id}/awards` 成功后 RFQ 直接 `CLOSED`；此后改价返回 **`30001`（状态非法）而不是 `40005`** | 与"未定标也能 `close`"共用同一终态，实现只有一条关闭路径；`40005 QUOTE_DUPLICATED` 因此在本接口不可达（录入一直是按供应商覆盖更新），按 docs/07「未走更新语义」保留分支不加逻辑 |
| 2026-12-08 | 未全部行定标能否关闭 | 可以，`close` 不校验定标完整性，直接 `CLOSED`、`sc_award` 保持 0 条 | 现实中常有"流标/改用其他渠道"，强制全量定标会让流程卡死；`awards` 的分批定标语义由 `sc_award` 按行累积承担 |
| 2026-12-08 | 比价加权分缺少历史绩效怎么办 | onTimeRate / qualityRate 缺失时取中性 0.5，price/delivery 缺失该维度权重为 0 | 供应商没有绩效记录不等于差评；中性值让新供应商不被系统性压低，且分数可解释、可单测 |
| 2026-12-08 | PR 明细与审批的约束 | 明细**全量替换**（`delete` 后 `insert`，按 `lineNo` 重排）；审批仅部门经理（`APPROVER`）；`REJECTED` 必须带意见（`30004`） | PR 是草稿态对象，全量替换比 diff 简单且与本项目规模匹配；审批权限收窄到经理，避免采购员自审 |
| 2026-12-08 | 建 RFQ 后采购申请的状态 | PR `APPROVED → SOURCING`；同一张 PR 状态离开 `APPROVED` 后不能再建 RFQ（`30001` 带 `currentStatus`） | `sc_rfq.pr_id` 不是唯一键（允许"先建单再作废重建"的将来需求），状态机才是防重入的权威 |
| 2026-12-08 | `BizException` 两个构造器各管什么 | 两参是 `(ErrorCode, Object data)`——第二参是**结构化 data**；自定义 message 必须用三参 `(ErrorCode, String message, Object data)` | `ErrorCode` 自带默认 message，两参若传字符串会被当 data 序列化进响应，前端读到的是默认文案；B4 定标/关闭等 8 处文案靠三参落地 |
| 2026-12-08 | 收货过账的并发控制 | `IbReceiptRepository.lockById` 用 `@Lock(PESSIMISTIC_WRITE)` 对收货单行 `SELECT ... FOR UPDATE`，并发过账串行化，后到的一笔重读状态后 `60003` | 只靠 `@Version` 乐观锁并发失败会抛 `ObjectOptimisticLockingFailureException`，落到 500——既不满足 `docs/07` 的 `60003` 语义，也无法保证库存不被双写；行锁把冲突变成可预期的业务分支。E2E 两笔并发过账实测 `200/0` + `409/60003`，库存只加一次 |
| 2026-12-08 | 库存两张表为什么用 JdbcTemplate | `iv_stock`/`iv_stock_move` 无审计列、无 version，且库存是派生数据；`StockStore` 直接用 NamedParameterJdbcTemplate 写 `insert ... on duplicate key update on_hand = on_hand + values(on_hand)` | 走 JPA 要为两张事实表补 `@Version` 与审计列，收益为零；原子 upsert 让并发入库不丢更新，重建则是“清零 + 按流水分组求和回填” |
| 2026-12-08 | 验收脚本与容器操作的三个硬约定 | ① Windows PowerShell 5.1 无 `pwsh`，脚本以 `powershell -NoProfile -ExecutionPolicy Bypass -File` 跑；② `.ps1` 含中文必须存 **UTF-8 with BOM**，否则 5.1 按 ANSI 读、中文全乱；③ 连容器 MySQL 用 `docker exec -e MYSQL_PWD=... -i pm-mysql mysql ...` | `docker exec` 不转发宿主环境变量，只在宿主设 `MYSQL_PWD` 会报 `Access denied (using password: NO)`；`-p` 传参又会让 mysql 往 stderr 写警告，在 `$ErrorActionPreference='Stop'` 下被当成异常中断脚本 |

---

## 待定项（实现过程中需确认）

| 问题 | 倾向 | 何时决定 |
|---|---|---|
| `kb_document.chunk_count` 是否实时维护 | 异步更新，允许短暂不一致 | S4 实现索引时 |
| MCP Server 是否做 | 作为 S6 加分项，可选 | S6 开始前 |
