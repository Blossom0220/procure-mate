-- ============================================================================
-- ProcureMate · V3 中间件相关表（S9 Kafka 阶段启用）
-- 依据：docs/09-中间件引入方案.md 第 9.5.2 节
-- 说明：V2 为造数脚本（由实现方按 docs/08 第 8.4 节生成），此处跳过编号。
-- ============================================================================

-- 消费幂等：至少一次投递下的去重表
create table pf_consumed_event (
  event_id    varchar(64) not null,
  topic       varchar(64) not null,
  consumed_at datetime(3) not null default current_timestamp(3),
  primary key (event_id)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='消费幂等';

-- 事务性发件箱：Kafka 发送失败时兜底，定时任务补发
create table pf_outbox (
  id            bigint      not null auto_increment,
  topic         varchar(64) not null,
  msg_key       varchar(64) not null,
  payload       text        not null,
  status        varchar(16) not null default 'PENDING' comment 'PENDING/SENT/FAILED',
  retry_count   int         not null default 0,
  next_retry_at datetime(3) not null default current_timestamp(3),
  created_at    datetime(3) not null default current_timestamp(3),
  primary key (id),
  key idx_outbox_status (status, next_retry_at)
) engine=innodb default charset=utf8mb4 collate=utf8mb4_0900_ai_ci comment='事务性发件箱';
