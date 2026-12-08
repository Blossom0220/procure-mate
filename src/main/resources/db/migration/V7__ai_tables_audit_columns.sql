-- as_* 三表在 V1 里就没有 BaseEntity 的审计列。这里补齐 version/created_by/
-- updated_at/updated_by，让 AiConversation/AiMessage/AiCallLog 能统一继承 BaseEntity。
-- 注意：dev 库已手工执行过同名 DDL（先于本脚本），所以脚本必须先探测再加，保证幂等。
set @sql := (select if(count(*) = 0, 'alter table as_message add column version int not null default 0 after token_out', 'select 1')
             from information_schema.columns
             where table_schema = database() and table_name = 'as_message' and column_name = 'version');
prepare s from @sql; execute s; deallocate prepare s;

set @sql := (select if(count(*) = 0, 'alter table as_message add column created_by varchar(64) not null default ''system'' after created_at', 'select 1')
             from information_schema.columns
             where table_schema = database() and table_name = 'as_message' and column_name = 'created_by');
prepare s from @sql; execute s; deallocate prepare s;

set @sql := (select if(count(*) = 0, 'alter table as_message add column updated_at datetime(3) not null default current_timestamp(3) after created_by', 'select 1')
             from information_schema.columns
             where table_schema = database() and table_name = 'as_message' and column_name = 'updated_at');
prepare s from @sql; execute s; deallocate prepare s;

set @sql := (select if(count(*) = 0, 'alter table as_message add column updated_by varchar(64) not null default ''system'' after updated_at', 'select 1')
             from information_schema.columns
             where table_schema = database() and table_name = 'as_message' and column_name = 'updated_by');
prepare s from @sql; execute s; deallocate prepare s;

set @sql := (select if(count(*) = 0, 'alter table as_conversation add column version int not null default 0 after title', 'select 1')
             from information_schema.columns
             where table_schema = database() and table_name = 'as_conversation' and column_name = 'version');
prepare s from @sql; execute s; deallocate prepare s;

set @sql := (select if(count(*) = 0, 'alter table as_conversation add column created_by varchar(64) not null default ''system'' after created_at', 'select 1')
             from information_schema.columns
             where table_schema = database() and table_name = 'as_conversation' and column_name = 'created_by');
prepare s from @sql; execute s; deallocate prepare s;

set @sql := (select if(count(*) = 0, 'alter table as_conversation add column updated_by varchar(64) not null default ''system'' after updated_at', 'select 1')
             from information_schema.columns
             where table_schema = database() and table_name = 'as_conversation' and column_name = 'updated_by');
prepare s from @sql; execute s; deallocate prepare s;

set @sql := (select if(count(*) = 0, 'alter table as_ai_call_log add column version int not null default 0 after error_code', 'select 1')
             from information_schema.columns
             where table_schema = database() and table_name = 'as_ai_call_log' and column_name = 'version');
prepare s from @sql; execute s; deallocate prepare s;

set @sql := (select if(count(*) = 0, 'alter table as_ai_call_log add column created_by varchar(64) not null default ''system'' after created_at', 'select 1')
             from information_schema.columns
             where table_schema = database() and table_name = 'as_ai_call_log' and column_name = 'created_by');
prepare s from @sql; execute s; deallocate prepare s;

set @sql := (select if(count(*) = 0, 'alter table as_ai_call_log add column updated_at datetime(3) not null default current_timestamp(3) on update current_timestamp(3) after created_by', 'select 1')
             from information_schema.columns
             where table_schema = database() and table_name = 'as_ai_call_log' and column_name = 'updated_at');
prepare s from @sql; execute s; deallocate prepare s;

set @sql := (select if(count(*) = 0, 'alter table as_ai_call_log add column updated_by varchar(64) not null default ''system'' after updated_at', 'select 1')
             from information_schema.columns
             where table_schema = database() and table_name = 'as_ai_call_log' and column_name = 'updated_by');
prepare s from @sql; execute s; deallocate prepare s;

set @sql := (select if(count(*) = 0, 'create index idx_ai_log_created on as_ai_call_log (created_at, is_success)', 'select 1')
             from information_schema.statistics
             where table_schema = database() and table_name = 'as_ai_call_log' and index_name = 'idx_ai_log_created');
prepare s from @sql; execute s; deallocate prepare s;
