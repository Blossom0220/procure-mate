-- ============================================================================
-- ProcureMate · V1 初始化脚本（MySQL 8.0.30+）
-- 依据：docs/02-数据模型与DDL.md 第 2.2 ~ 2.8 节
-- 说明：本脚本管理【业务主库】。PostgreSQL 向量库见 resources/pg/schema-pg.sql
-- ============================================================================

set names utf8mb4;
set foreign_key_checks = 0;

-- ---------------------------------------------------------------------------
-- 1. 平台与基础
-- ---------------------------------------------------------------------------

create table mdm_dept (
  id          bigint       not null auto_increment,
  code        varchar(32)  not null comment '部门编码',
  name        varchar(100) not null,
  parent_code varchar(32)  null,
  created_at  datetime(3)  not null default current_timestamp(3),
  created_by  varchar(64)  not null default 'system',
  updated_at  datetime(3)  not null default current_timestamp(3) on update current_timestamp(3),
  updated_by  varchar(64)  not null default 'system',
  version     int          not null default 0,
  primary key (id),
  unique key uk_dept_code (code)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='部门';

create table mdm_user (
  id                 bigint       not null auto_increment,
  username           varchar(64)  not null,
  password_hash      varchar(100) not null comment 'BCrypt',
  real_name          varchar(64)  not null,
  role               varchar(32)  not null,
  dept_code          varchar(32)  null,
  visible_categories json         null comment '可见品类编码数组，null 表示全部',
  is_enabled         tinyint(1)   not null default 1,
  created_at         datetime(3)  not null default current_timestamp(3),
  created_by         varchar(64)  not null default 'system',
  updated_at         datetime(3)  not null default current_timestamp(3) on update current_timestamp(3),
  updated_by         varchar(64)  not null default 'system',
  version            int          not null default 0,
  primary key (id),
  unique key uk_user_username (username),
  constraint ck_user_role check (role in ('ADMIN','BUYER_MANAGER','BUYER','WAREHOUSE'))
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='用户';

create table pf_file (
  id           bigint       not null auto_increment,
  object_key   varchar(255) not null comment 'MinIO 键',
  file_name    varchar(255) not null,
  content_type varchar(128) not null,
  size_bytes   bigint       not null,
  sha256       varchar(64)  not null,
  uploaded_by  bigint       not null,
  created_at   datetime(3)  not null default current_timestamp(3),
  primary key (id),
  unique key uk_file_key (object_key),
  key idx_file_sha (sha256)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='文件';

create table pf_audit_log (
  id          bigint      not null auto_increment,
  trace_id    varchar(32) not null,
  user_id     bigint      null,
  action      varchar(64) not null comment 'PR_SUBMIT / PO_APPROVE / AI_CALL',
  entity_type varchar(64) not null,
  entity_id   varchar(64) not null,
  detail      json        null,
  created_at  datetime(3) not null default current_timestamp(3),
  primary key (id),
  key idx_audit_entity (entity_type, entity_id),
  key idx_audit_time (created_at)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='审计日志（只增不改）';

create table pf_idempotency (
  id              bigint       not null auto_increment,
  user_id         bigint       not null,
  request_path    varchar(255) not null,
  idem_key        varchar(128) not null,
  response_status int          not null,
  response_body   text         not null,
  created_at      datetime(3)  not null default current_timestamp(3),
  primary key (id),
  unique key uk_idem (user_id, request_path, idem_key)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='幂等记录';

create table pf_biz_seq (
  biz_type varchar(16) not null comment 'PR/RFQ/PO/GR/INV',
  period   varchar(6)  not null comment 'yyyyMM',
  cur_val  int         not null default 0,
  primary key (biz_type, period)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='单号序列';

create table pf_dict (
  id         bigint      not null auto_increment,
  dict_type  varchar(64) not null,
  dict_code  varchar(64) not null,
  dict_label varchar(64) not null,
  sort_no    int         not null default 0,
  primary key (id),
  unique key uk_dict (dict_type, dict_code)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='字典';

-- ---------------------------------------------------------------------------
-- 2. 主数据
-- ---------------------------------------------------------------------------

create table mdm_category (
  id          bigint       not null auto_increment,
  code        varchar(32)  not null comment 'ELEC-CAP-0402',
  name        varchar(100) not null,
  parent_code varchar(32)  null,
  level       int          not null,
  created_at  datetime(3)  not null default current_timestamp(3),
  created_by  varchar(64)  not null default 'system',
  updated_at  datetime(3)  not null default current_timestamp(3) on update current_timestamp(3),
  updated_by  varchar(64)  not null default 'system',
  version     int          not null default 0,
  primary key (id),
  unique key uk_cat_code (code),
  key idx_cat_parent (parent_code),
  constraint ck_cat_level check (level between 1 and 3)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='品类';

create table mdm_item (
  id            bigint        not null auto_increment,
  code          varchar(64)   not null comment 'CAP-0402-10UF-25V',
  name          varchar(200)  not null,
  spec          varchar(500)  null,
  category_code varchar(32)   not null,
  unit          varchar(16)   not null comment 'PCS/KG/M',
  safety_stock  decimal(18,4) not null default 0,
  is_enabled    tinyint(1)    not null default 1,
  created_at    datetime(3)   not null default current_timestamp(3),
  created_by    varchar(64)   not null default 'system',
  updated_at    datetime(3)   not null default current_timestamp(3) on update current_timestamp(3),
  updated_by    varchar(64)   not null default 'system',
  version       int           not null default 0,
  primary key (id),
  unique key uk_item_code (code),
  key idx_item_category (category_code),
  key idx_item_name (name),
  constraint fk_item_cat foreign key (category_code) references mdm_category (code)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='物料（向量见 PG vec_item）';

create table mdm_supplier (
  id             bigint        not null auto_increment,
  code           varchar(32)   not null comment 'SUP0001',
  name           varchar(200)  not null,
  contact_name   varchar(64)   null,
  contact_phone  varchar(32)   null,
  payment_terms  int           not null default 30 comment '账期天数',
  lead_time_days int           not null default 7,
  rating         decimal(3,1)  not null default 3.0,
  is_enabled     tinyint(1)    not null default 1,
  created_at     datetime(3)   not null default current_timestamp(3),
  created_by     varchar(64)   not null default 'system',
  updated_at     datetime(3)   not null default current_timestamp(3) on update current_timestamp(3),
  updated_by     varchar(64)   not null default 'system',
  version        int           not null default 0,
  primary key (id),
  unique key uk_sup_code (code)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='供应商';

create table mdm_supplier_category (
  supplier_code varchar(32) not null,
  category_code varchar(32) not null,
  primary key (supplier_code, category_code),
  key idx_sc_cat (category_code),
  constraint fk_sc_sup foreign key (supplier_code) references mdm_supplier (code),
  constraint fk_sc_cat foreign key (category_code) references mdm_category (code)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='供应商品类';

-- ---------------------------------------------------------------------------
-- 3. 需求申请
-- ---------------------------------------------------------------------------

create table pr_requisition (
  id           bigint        not null auto_increment,
  no           varchar(32)   not null comment 'PR2026120001',
  dept_code    varchar(32)   not null,
  requester_id bigint        not null,
  status       varchar(32)   not null default 'DRAFT',
  expect_date  date          null,
  total_amount decimal(18,4) not null default 0,
  source       varchar(16)   not null default 'MANUAL',
  remark       varchar(500)  null,
  created_at   datetime(3)   not null default current_timestamp(3),
  created_by   varchar(64)   not null,
  updated_at   datetime(3)   not null default current_timestamp(3) on update current_timestamp(3),
  updated_by   varchar(64)   not null,
  version      int           not null default 0,
  primary key (id),
  unique key uk_pr_no (no),
  key idx_pr_status (status, created_at desc),
  constraint ck_pr_status check (status in
    ('DRAFT','SUBMITTED','APPROVED','REJECTED','SOURCING','ORDERED','CLOSED','CANCELLED'))
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='需求申请';

create table pr_line (
  id        bigint        not null auto_increment,
  pr_id     bigint        not null,
  line_no   int           not null,
  item_id   bigint        not null,
  item_code varchar(64)   not null,
  item_name varchar(200)  not null,
  qty       decimal(18,4) not null,
  unit      varchar(16)   not null,
  est_price decimal(18,4) not null default 0,
  amount    decimal(18,4) not null default 0,
  remark    varchar(500)  null,
  primary key (id),
  unique key uk_pr_line (pr_id, line_no),
  key idx_pr_line_item (item_code),
  constraint fk_pr_line_pr foreign key (pr_id) references pr_requisition (id) on delete cascade,
  constraint ck_pr_line_qty check (qty > 0)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='需求申请明细';

-- ---------------------------------------------------------------------------
-- 4. 询价比价
-- ---------------------------------------------------------------------------

create table sc_rfq (
  id         bigint      not null auto_increment,
  no         varchar(32) not null comment 'RFQ2026120001',
  pr_id      bigint      not null,
  status     varchar(32) not null default 'DRAFT',
  deadline   datetime(3) null,
  created_at datetime(3) not null default current_timestamp(3),
  created_by varchar(64) not null,
  updated_at datetime(3) not null default current_timestamp(3) on update current_timestamp(3),
  updated_by varchar(64) not null,
  version    int         not null default 0,
  primary key (id),
  unique key uk_rfq_no (no),
  key idx_rfq_pr (pr_id),
  constraint ck_rfq_status check (status in ('DRAFT','SENT','QUOTING','CLOSED')),
  constraint fk_rfq_pr foreign key (pr_id) references pr_requisition (id)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='询价单';

create table sc_rfq_line (
  id      bigint        not null auto_increment,
  rfq_id  bigint        not null,
  line_no int           not null,
  item_id bigint        not null,
  qty     decimal(18,4) not null,
  primary key (id),
  unique key uk_rfq_line (rfq_id, line_no),
  constraint fk_rfq_line_rfq foreign key (rfq_id) references sc_rfq (id) on delete cascade
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='询价明细';

create table sc_rfq_supplier (
  rfq_id        bigint      not null,
  supplier_code varchar(32) not null,
  primary key (rfq_id, supplier_code),
  constraint fk_rfq_sup_rfq foreign key (rfq_id) references sc_rfq (id) on delete cascade
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='询价受邀供应商';

create table sc_quote (
  id             bigint        not null auto_increment,
  rfq_id         bigint        not null,
  supplier_code  varchar(32)   not null,
  status         varchar(32)   not null default 'DRAFT',
  valid_until    date          null,
  total_amount   decimal(18,4) not null default 0,
  lead_time_days int           null,
  source         varchar(16)   not null default 'MANUAL',
  file_id        bigint        null,
  created_at     datetime(3)   not null default current_timestamp(3),
  created_by     varchar(64)   not null,
  updated_at     datetime(3)   not null default current_timestamp(3) on update current_timestamp(3),
  updated_by     varchar(64)   not null,
  version        int           not null default 0,
  primary key (id),
  unique key uk_quote (rfq_id, supplier_code),
  constraint ck_quote_status check (status in ('DRAFT','SUBMITTED','EXPIRED')),
  constraint fk_quote_rfq foreign key (rfq_id) references sc_rfq (id)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='报价';

create table sc_quote_line (
  id             bigint        not null auto_increment,
  quote_id       bigint        not null,
  item_id        bigint        not null,
  item_code      varchar(64)   not null,
  unit_price     decimal(18,4) not null,
  qty            decimal(18,4) not null,
  amount         decimal(18,4) not null,
  lead_time_days int           null,
  primary key (id),
  key idx_ql_quote (quote_id),
  constraint fk_ql_quote foreign key (quote_id) references sc_quote (id) on delete cascade,
  constraint ck_ql_price check (unit_price >= 0)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='报价明细';

create table sc_award (
  id            bigint        not null auto_increment,
  rfq_id        bigint        not null,
  item_id       bigint        not null,
  supplier_code varchar(32)   not null,
  unit_price    decimal(18,4) not null,
  score         decimal(6,2)  null,
  reason        varchar(1000) null,
  decided_by    varchar(16)   not null default 'USER' comment 'USER/AI_SUGGEST',
  created_at    datetime(3)   not null default current_timestamp(3),
  created_by    varchar(64)   not null,
  primary key (id),
  unique key uk_award (rfq_id, item_id),
  constraint fk_award_rfq foreign key (rfq_id) references sc_rfq (id)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='定标结果';

-- ---------------------------------------------------------------------------
-- 5. 采购订单
-- ---------------------------------------------------------------------------

create table po_order (
  id            bigint        not null auto_increment,
  no            varchar(32)   not null comment 'PO2026120001',
  supplier_code varchar(32)   not null,
  pr_id         bigint        null,
  rfq_id        bigint        null,
  status        varchar(32)   not null default 'DRAFT',
  order_date    date          not null,
  total_amount  decimal(18,4) not null default 0,
  currency      varchar(8)    not null default 'CNY',
  payment_terms int           not null default 30,
  source        varchar(16)   not null default 'MANUAL',
  remark        varchar(500)  null,
  created_at    datetime(3)   not null default current_timestamp(3),
  created_by    varchar(64)   not null,
  updated_at    datetime(3)   not null default current_timestamp(3) on update current_timestamp(3),
  updated_by    varchar(64)   not null,
  version       int           not null default 0,
  primary key (id),
  unique key uk_po_no (no),
  key idx_po_supplier (supplier_code, order_date desc),
  key idx_po_status (status),
  constraint ck_po_status check (status in
    ('DRAFT','PENDING_APPROVAL','APPROVED','PARTIAL_RECEIVED','RECEIVED','CLOSED','CANCELLED')),
  constraint fk_po_sup foreign key (supplier_code) references mdm_supplier (code)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='采购订单';

create table po_line (
  id           bigint        not null auto_increment,
  po_id        bigint        not null,
  line_no      int           not null,
  item_id      bigint        not null,
  item_code    varchar(64)   not null,
  qty          decimal(18,4) not null,
  unit_price   decimal(18,4) not null,
  amount       decimal(18,4) not null,
  received_qty decimal(18,4) not null default 0,
  expect_date  date          null,
  primary key (id),
  unique key uk_po_line (po_id, line_no),
  key idx_po_line_item (item_code),
  constraint fk_po_line_po foreign key (po_id) references po_order (id) on delete cascade,
  constraint ck_po_line_qty check (qty > 0),
  constraint ck_po_line_recv check (received_qty >= 0 and received_qty <= qty)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='采购订单明细';

create table po_change_log (
  id         bigint       not null auto_increment,
  po_id      bigint       not null,
  field      varchar(64)  not null,
  old_value  varchar(500) null,
  new_value  varchar(500) null,
  reason     varchar(500) null,
  created_at datetime(3)  not null default current_timestamp(3),
  created_by varchar(64)  not null,
  primary key (id),
  key idx_pcl_po (po_id),
  constraint fk_pcl_po foreign key (po_id) references po_order (id)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='订单变更日志';

-- ---------------------------------------------------------------------------
-- 6. 收货与库存
-- ---------------------------------------------------------------------------

create table ib_receipt (
  id             bigint       not null auto_increment,
  no             varchar(32)  not null comment 'GR2026120001',
  po_id          bigint       not null,
  warehouse_code varchar(32)  not null default 'WH01',
  status         varchar(32)  not null default 'DRAFT',
  received_at    datetime(3)  null,
  remark         varchar(500) null,
  created_at     datetime(3)  not null default current_timestamp(3),
  created_by     varchar(64)  not null,
  updated_at     datetime(3)  not null default current_timestamp(3) on update current_timestamp(3),
  updated_by     varchar(64)  not null,
  version        int          not null default 0,
  primary key (id),
  unique key uk_gr_no (no),
  key idx_gr_po (po_id),
  constraint ck_gr_status check (status in ('DRAFT','POSTED','REVERSED')),
  constraint fk_gr_po foreign key (po_id) references po_order (id)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='收货单';

create table ib_receipt_line (
  id            bigint        not null auto_increment,
  receipt_id    bigint        not null,
  line_no       int           not null,
  po_line_id    bigint        not null,
  item_id       bigint        not null,
  qty           decimal(18,4) not null,
  qualified_qty decimal(18,4) not null default 0,
  reject_qty    decimal(18,4) not null default 0,
  primary key (id),
  unique key uk_gr_line (receipt_id, line_no),
  constraint fk_gr_line_gr foreign key (receipt_id) references ib_receipt (id) on delete cascade,
  constraint ck_gr_line_qty check (qty > 0 and qualified_qty + reject_qty = qty)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='收货明细';

create table iv_stock (
  id             bigint        not null auto_increment,
  item_id        bigint        not null,
  warehouse_code varchar(32)   not null,
  on_hand        decimal(18,4) not null default 0,
  allocated      decimal(18,4) not null default 0,
  updated_at     datetime(3)   not null default current_timestamp(3) on update current_timestamp(3),
  primary key (id),
  unique key uk_stock (item_id, warehouse_code)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='库存余额（可由流水重算）';

create table iv_stock_move (
  id             bigint        not null auto_increment,
  item_id        bigint        not null,
  warehouse_code varchar(32)   not null,
  biz_type       varchar(16)   not null comment 'GR/ISSUE/ADJUST/REVERSE',
  qty            decimal(18,4) not null comment '入库为正，出库为负',
  ref_type       varchar(16)   not null comment 'RECEIPT/ORDER/MANUAL',
  ref_id         bigint        null,
  occurred_at    datetime(3)   not null default current_timestamp(3),
  created_by     varchar(64)   not null,
  primary key (id),
  key idx_move_item (item_id, occurred_at desc),
  key idx_move_ref (ref_type, ref_id)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='库存流水（唯一事实来源）';

-- ---------------------------------------------------------------------------
-- 7. 对账
-- ---------------------------------------------------------------------------

create table st_invoice (
  id            bigint        not null auto_increment,
  no            varchar(32)   not null comment 'INV2026120001',
  supplier_code varchar(32)   not null,
  po_id         bigint        null,
  amount        decimal(18,4) not null,
  tax_amount    decimal(18,4) not null default 0,
  invoice_date  date          not null,
  status        varchar(32)   not null default 'REGISTERED',
  created_at    datetime(3)   not null default current_timestamp(3),
  created_by    varchar(64)   not null,
  updated_at    datetime(3)   not null default current_timestamp(3) on update current_timestamp(3),
  updated_by    varchar(64)   not null,
  version       int           not null default 0,
  primary key (id),
  unique key uk_inv_no (no),
  key idx_inv_po (po_id),
  constraint ck_inv_status check (status in ('REGISTERED','MATCHED','MISMATCH','PAID'))
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='发票';

create table st_match_result (
  id          bigint      not null auto_increment,
  invoice_id  bigint      not null,
  po_id       bigint      not null,
  result      varchar(32) not null,
  diff_detail json        null,
  created_at  datetime(3) not null default current_timestamp(3),
  primary key (id),
  key idx_match_inv (invoice_id),
  constraint ck_match_result check (result in ('MATCHED','QTY_DIFF','PRICE_DIFF','AMOUNT_DIFF'))
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='三单匹配结果';

-- ---------------------------------------------------------------------------
-- 8. 知识库与 AI
-- ---------------------------------------------------------------------------

create table kb_document (
  id             bigint       not null auto_increment,
  title          varchar(200) not null,
  doc_type       varchar(32)  not null,
  supplier_code  varchar(32)  null,
  category_code  varchar(32)  null,
  version        int          not null default 1 comment '业务版本号',
  content_hash   varchar(64)  not null,
  status         varchar(16)  not null default 'INDEXING',
  valid_from     date         null,
  valid_to       date         null,
  file_id        bigint       null,
  chunk_count    int          not null default 0 comment '冗余统计，真实数据在 PG',
  editing_status varchar(16)  not null default 'IDLE' comment 'IDLE/EDITING',
  created_at     datetime(3)  not null default current_timestamp(3),
  created_by     varchar(64)  not null,
  updated_at     datetime(3)  not null default current_timestamp(3) on update current_timestamp(3),
  updated_by     varchar(64)  not null,
  row_version    int          not null default 0 comment '乐观锁',
  primary key (id),
  key idx_kb_meta (doc_type, supplier_code, status),
  key idx_kb_hash (content_hash),
  constraint ck_kb_doc_type check (doc_type in ('policy','contract','cert','quote','case')),
  constraint ck_kb_doc_status check (status in ('INDEXING','READY','FAILED','EXPIRED','DELETED'))
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='知识库文档（切片见 PG vec_chunk）';

create table as_conversation (
  id         bigint       not null auto_increment,
  user_id    bigint       not null,
  scene      varchar(32)  not null default 'GENERAL',
  title      varchar(200) null,
  created_at datetime(3)  not null default current_timestamp(3),
  updated_at datetime(3)  not null default current_timestamp(3) on update current_timestamp(3),
  primary key (id),
  key idx_conv_user (user_id, updated_at desc)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='会话';

create table as_message (
  id              bigint      not null auto_increment,
  conversation_id bigint      not null,
  role            varchar(16) not null,
  content         text        null,
  tool_calls      json        null,
  citations       json        null,
  token_in        int         not null default 0,
  token_out       int         not null default 0,
  created_at      datetime(3) not null default current_timestamp(3),
  primary key (id),
  key idx_msg_conv (conversation_id, created_at),
  constraint ck_msg_role check (role in ('user','assistant','tool')),
  constraint fk_msg_conv foreign key (conversation_id) references as_conversation (id) on delete cascade
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='消息';

create table as_ai_call_log (
  id         bigint        not null auto_increment,
  trace_id   varchar(32)   not null,
  scene      varchar(32)   not null,
  model      varchar(64)   not null,
  token_in   int           not null default 0,
  token_out  int           not null default 0,
  cost       decimal(12,6) not null default 0,
  latency_ms int           not null default 0,
  tool_chain json          null,
  is_success tinyint(1)    not null default 1,
  error_code varchar(16)   null,
  created_at datetime(3)   not null default current_timestamp(3),
  primary key (id),
  key idx_ai_log_scene (scene, created_at desc)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='AI 调用日志';

create table as_prompt_template (
  id         bigint      not null auto_increment,
  scene      varchar(32) not null,
  version    int         not null,
  content    text        not null,
  is_active  tinyint(1)  not null default 0,
  created_at datetime(3) not null default current_timestamp(3),
  primary key (id),
  unique key uk_prompt (scene, version)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='提示词模板';

create table as_eval_case (
  id         bigint      not null auto_increment,
  scene      varchar(32) not null,
  input_text text        not null,
  expected   json        not null,
  tags       json        null,
  created_at datetime(3) not null default current_timestamp(3),
  primary key (id),
  key idx_eval_scene (scene)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='评测用例';

create table as_index_task (
  id          bigint        not null auto_increment,
  document_id bigint        not null,
  status      varchar(16)   not null default 'PENDING',
  stage       varchar(16)   not null default 'PENDING',
  progress    int           not null default 0,
  error_msg   varchar(1000) null,
  created_at  datetime(3)   not null default current_timestamp(3),
  updated_at  datetime(3)   not null default current_timestamp(3) on update current_timestamp(3),
  primary key (id),
  key idx_task_doc (document_id, created_at desc),
  constraint ck_task_status check (status in ('PENDING','RUNNING','SUCCESS','FAILED')),
  constraint ck_task_stage check (stage in ('PENDING','PARSING','CHUNKING','EMBEDDING','DONE'))
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='索引任务';

set foreign_key_checks = 1;
