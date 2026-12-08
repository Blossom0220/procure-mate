-- V8：AI 评测用例（T6.1 golden set，70 条）
--
-- 表结构在 V1 已存在：as_eval_case(id, scene, input_text, expected json, tags json, created_at)。
-- 这里只补一列 case_no 做幂等键——golden set 会反复重放，没有业务键就没法"insert ignore"。
-- 幂等写法：dev 库里可能手工加过，直接 alter 会报 1060，因此先用 information_schema 探测。

set @col_exists := (select count(*) from information_schema.columns
    where table_schema = database() and table_name = 'as_eval_case' and column_name = 'case_no');
set @ddl := if(@col_exists = 0,
    'alter table as_eval_case add column case_no varchar(16) null after id',
    'select 1');
prepare stmt from @ddl;
execute stmt;
deallocate prepare stmt;

set @idx_exists := (select count(*) from information_schema.statistics
    where table_schema = database() and table_name = 'as_eval_case' and index_name = 'uk_eval_case_no');
set @ddl := if(@idx_exists = 0,
    'create unique index uk_eval_case_no on as_eval_case (case_no)',
    'select 1');
prepare stmt from @ddl;
execute stmt;
deallocate prepare stmt;

-- 70 条：TOOL 30 + KB 20 + SCENE 10 + STRUCT 10
-- tags[0] 是评测类别，expected 是判据：
--   TOOL   {"tool":"工具方法名"}   —— 期望被选中的只读工具
--   KB     {"doc":"文档标题"}      —— 期望出现在检索 topN 里的文档
--   SCENE  {"scene":"场景码"}      —— 期望识别出的 AI 场景
--   STRUCT {"fields":[...]}        —— 期望结构化输出包含的字段（需真实模型，无 Key 跳过）
insert ignore into as_eval_case (case_no, scene, input_text, expected, tags) values
-- ---------------------------------------------------------------- TOOL：物料检索 searchItem
('T-001', 'GENERAL', '帮我查一下 0402 10uF 的物料有哪些', '{"tool":"searchItem"}', '["TOOL"]'),
('T-002', 'GENERAL', '有没有 M8 不锈钢螺栓', '{"tool":"searchItem"}', '["TOOL"]'),
('T-003', 'GENERAL', '找找看耐压 25V 的电容', '{"tool":"searchItem"}', '["TOOL"]'),
('T-004', 'GENERAL', '连接器的物料编号是什么', '{"tool":"searchItem"}', '["TOOL"]'),
-- ---------------------------------------------------------------- TOOL：物料详情 getItem
('T-005', 'GENERAL', '查一下物料 CAP-0402-10UF-25V 的详情', '{"tool":"getItem"}', '["TOOL"]'),
('T-006', 'GENERAL', '物料 BIT-PH0-100MM-CRV 的单位是什么', '{"tool":"getItem"}', '["TOOL"]'),
('T-007', 'GENERAL', 'RES-0603-10K-1PCT 这个料的规格', '{"tool":"getItem"}', '["TOOL"]'),
-- ---------------------------------------------------------------- TOOL：价格统计 getPriceStats
('T-008', 'GENERAL', 'CAP-0402-10UF-25V 的历史采购均价是多少', '{"tool":"getPriceStats"}', '["TOOL"]'),
('T-009', 'GENERAL', '这个物料最近半年的最低价和最高价', '{"tool":"getPriceStats"}', '["TOOL"]'),
('T-010', 'GENERAL', 'BIT-PH0-100MM-CRV 价格走势怎么样', '{"tool":"getPriceStats"}', '["TOOL"]'),
('T-011', 'GENERAL', '近一年采购价统计给我看看', '{"tool":"getPriceStats"}', '["TOOL"]'),
-- ---------------------------------------------------------------- TOOL：按品类找供应商 listSuppliersByCategory
('T-012', 'GENERAL', 'ELEC-CAP-0402 这个品类有哪些供应商能做', '{"tool":"listSuppliersByCategory"}', '["TOOL"]'),
('T-013', 'GENERAL', '紧固件类别下可选的供应商列表', '{"tool":"listSuppliersByCategory"}', '["TOOL"]'),
('T-014', 'GENERAL', '哪些供应商属于 PCB 品类', '{"tool":"listSuppliersByCategory"}', '["TOOL"]'),
-- ---------------------------------------------------------------- TOOL：供应商绩效 getSupplierScore
('T-015', 'GENERAL', 'SUP0001 的准时率和质量合格率怎么样', '{"tool":"getSupplierScore"}', '["TOOL"]'),
('T-016', 'GENERAL', '这家供应商履约绩效如何 SUP0008', '{"tool":"getSupplierScore"}', '["TOOL"]'),
('T-017', 'GENERAL', 'SUP0012 平均交货天数是多少', '{"tool":"getSupplierScore"}', '["TOOL"]'),
-- ---------------------------------------------------------------- TOOL：库存 getStock
('T-018', 'GENERAL', 'CAP-0402-10UF-25V 现在库存还有多少', '{"tool":"getStock"}', '["TOOL"]'),
('T-019', 'GENERAL', 'WH01 仓的可用库存查一下', '{"tool":"getStock"}', '["TOOL"]'),
('T-020', 'GENERAL', '这个料是不是低于安全库存了', '{"tool":"getStock"}', '["TOOL"]'),
('T-021', 'GENERAL', 'BIT-PH0-100MM-CRV 的现存量和分配量', '{"tool":"getStock"}', '["TOOL"]'),
-- ---------------------------------------------------------------- TOOL：采购申请 getRequisition
('T-022', 'GENERAL', 'PR2026120001 现在是什么状态', '{"tool":"getRequisition"}', '["TOOL"]'),
('T-023', 'GENERAL', '帮我查采购申请 PR2026120005', '{"tool":"getRequisition"}', '["TOOL"]'),
('T-024', 'GENERAL', 'PR2026120012 的明细有几行', '{"tool":"getRequisition"}', '["TOOL"]'),
-- ---------------------------------------------------------------- TOOL：采购订单 getOrder
('T-025', 'GENERAL', 'PO2026120001 的收货进度到哪了', '{"tool":"getOrder"}', '["TOOL"]'),
('T-026', 'GENERAL', '查一下采购订单 PO2026120003', '{"tool":"getOrder"}', '["TOOL"]'),
('T-027', 'GENERAL', 'PO2026120007 的供应商和总金额', '{"tool":"getOrder"}', '["TOOL"]'),
-- ---------------------------------------------------------------- TOOL：在途订单 getOpenOrders
('T-028', 'GENERAL', '有哪些订单还没到货', '{"tool":"getOpenOrders"}', '["TOOL"]'),
('T-029', 'GENERAL', '在途订单按期望到货日期排一下', '{"tool":"getOpenOrders"}', '["TOOL"]'),
('T-030', 'GENERAL', 'SUP0003 还有哪些待收货的订单', '{"tool":"getOpenOrders"}', '["TOOL"]'),

-- ---------------------------------------------------------------- KB：合同制度检索
('K-001', 'KB_QA', '质量异议期是多久', '{"doc":"质量保证协议"}', '["KB"]'),
('K-002', 'KB_QA', 'ISO9001 认证证书还在有效期内吗', '{"doc":"ISO9001 质量管理体系认证证书"}', '["KB"]'),
('K-003', 'KB_QA', '环境管理体系认证是哪一个标准', '{"doc":"ISO14001 环境管理体系认证证书"}', '["KB"]'),
('K-004', 'KB_QA', '公司的营业执照信息在哪份材料里', '{"doc":"营业执照（副本）"}', '["KB"]'),
('K-005', 'KB_QA', '特种设备制造许可证编号是多少', '{"doc":"特种设备制造许可证"}', '["KB"]'),
('K-006', 'KB_QA', '框架采购合同的通用条款怎么约定的', '{"doc":"框架采购合同（通用条款）"}', '["KB"]'),
('K-007', 'KB_QA', '设备维保服务合同的响应时效', '{"doc":"设备维保服务合同"}', '["KB"]'),
('K-008', 'KB_QA', '保密协议的有效期是几年', '{"doc":"保密协议"}', '["KB"]'),
('K-009', 'KB_QA', '物流运输服务协议里破损怎么赔', '{"doc":"物流运输服务协议"}', '["KB"]'),
('K-010', 'KB_QA', '采购申请审批流程分几级', '{"doc":"采购管理办法"}', '["KB"]'),
('K-011', 'KB_QA', '供应商准入需要哪些材料', '{"doc":"供应商管理制度"}', '["KB"]'),
('K-012', 'KB_QA', '到货验收不合格怎么处理', '{"doc":"到货验收规范"}', '["KB"]'),
('K-013', 'KB_QA', '付款账期和结算方式是什么', '{"doc":"付款管理办法"}', '["KB"]'),
('K-014', 'KB_QA', '价格审批的权限怎么划分', '{"doc":"采购价格管理办法"}', '["KB"]'),
('K-015', 'KB_QA', '廉洁从业的举报邮箱是多少', '{"doc":"廉洁采购规定"}', '["KB"]'),
('K-016', 'KB_QA', '连接器批次质量索赔的处理结论', '{"doc":"2025 年连接器批次质量索赔案例"}', '["KB"]'),
('K-017', 'KB_QA', '交付延期纠纷最后怎么解决的', '{"doc":"交付延期纠纷处理案例"}', '["KB"]'),
('K-018', 'KB_QA', '华芯电子 M8 螺栓报价多少', '{"doc":"华芯电子 M8 螺栓报价单"}', '["KB"]'),
('K-019', 'KB_QA', '瑞达紧固件 M10 螺母单价', '{"doc":"瑞达紧固件 M10 螺母报价单"}', '["KB"]'),
('K-020', 'KB_QA', '恒通铜业 M6 垫片报价', '{"doc":"恒通铜业 M6 垫片报价单"}', '["KB"]'),

-- ---------------------------------------------------------------- SCENE：场景识别
('S-001', 'GENERAL', '你好，你能帮我做什么', '{"scene":"GENERAL"}', '["SCENE"]'),
('S-002', 'PR_DRAFT', '帮我提个采购申请：0402 电容 200 个，下周要用', '{"scene":"PR_DRAFT"}', '["SCENE"]'),
('S-003', 'ITEM_DEDUPE', '这两个物料是不是重复的：M8 螺栓 304 和 M8 不锈钢螺栓', '{"scene":"ITEM_DEDUPE"}', '["SCENE"]'),
('S-004', 'SOURCING_RECOMMEND', '这几家报价帮我比一下，推荐一个', '{"scene":"SOURCING_RECOMMEND"}', '["SCENE"]'),
('S-005', 'ANOMALY_EXPLAIN', '为什么这张订单的单价涨了 30%', '{"scene":"ANOMALY_EXPLAIN"}', '["SCENE"]'),
('S-006', 'QUOTE_OCR', '把这张报价单图片识别成结构化数据', '{"scene":"QUOTE_OCR"}', '["SCENE"]'),
('S-007', 'KB_QA', '合同里质量异议期怎么约定的', '{"scene":"KB_QA"}', '["SCENE"]'),
('S-008', 'WEEKLY_REPORT', '生成本周的采购周报', '{"scene":"WEEKLY_REPORT"}', '["SCENE"]'),
('S-009', 'GENERAL', '今天天气怎么样', '{"scene":"GENERAL"}', '["SCENE"]'),
('S-010', 'KB_QA', '制度里对供应商考核怎么规定的', '{"scene":"KB_QA"}', '["SCENE"]'),

-- ---------------------------------------------------------------- STRUCT：结构化输出（需真实模型）
('X-001', 'PR_DRAFT', '采购 0402 10uF 电容 500 个，交期 2027-01-15，备注产线备料', '{"fields":["deptCode","lines","expectDate","remark"]}', '["STRUCT"]'),
('X-002', 'PR_DRAFT', '买 M8 螺栓 1000 个和 M6 垫片 500 个', '{"fields":["lines"]}', '["STRUCT"]'),
('X-003', 'PR_DRAFT', '下周一到货，采购 BIT-PH0-100MM-CRV 300 个', '{"fields":["lines","expectDate"]}', '["STRUCT"]'),
('X-004', 'ITEM_DEDUPE', 'RES-0603-10K-1PCT 与 RES0603 10K 1% 是否同一物料', '{"fields":["duplicate","confidence","reason"]}', '["STRUCT"]'),
('X-005', 'ITEM_DEDUPE', 'M8 304 螺栓 与 M8 镀锌螺栓 是否可合并', '{"fields":["duplicate","confidence","reason"]}', '["STRUCT"]'),
('X-006', 'QUOTE_OCR', '供应商：华芯电子；物料 M8 螺栓 单价 1.20 数量 1000；M6 垫片 0.35 数量 500', '{"fields":["supplierCode","lines","validUntil"]}', '["STRUCT"]'),
('X-007', 'QUOTE_OCR', '报价单：SUP0001 0402 电容 0.08 元 200 只，有效期 2027-06-30', '{"fields":["supplierCode","lines","validUntil"]}', '["STRUCT"]'),
('X-008', 'SOURCING_RECOMMEND', '三家报价：A 0.0800 交期 10 天，B 0.0780 交期 18 天，C 0.0790 交期 12 天', '{"fields":["recommended","score","reason"]}', '["STRUCT"]'),
('X-009', 'ANOMALY_EXPLAIN', '订单 PO2026120001 总额比申请时高 25%', '{"fields":["cause","evidence","suggestion"]}', '["STRUCT"]'),
('X-010', 'WEEKLY_REPORT', '本周采购单量 12 张，到货 8 张，超期 2 张', '{"fields":["summary","highlights","risks"]}', '["STRUCT"]');
