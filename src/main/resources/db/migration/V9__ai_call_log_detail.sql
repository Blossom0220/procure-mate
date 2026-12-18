-- V9：as_ai_call_log 补 detail 列。
--
-- docs/04 4.10 / S-3 要求：模型返回的 supplierCode 与规则不一致时丢弃并记录
-- ai_call_log.detail。V1 建表时没有这列，这里幂等补上（dev 库可能手工加过，
-- 直接 alter 会报 1060，因此先探测 information_schema）。

set @col_exists := (select count(*) from information_schema.columns
    where table_schema = database() and table_name = 'as_ai_call_log' and column_name = 'detail');
set @ddl := if(@col_exists = 0,
    'alter table as_ai_call_log add column detail json null after tool_chain',
    'select 1');
prepare stmt from @ddl;
execute stmt;
deallocate prepare stmt;
