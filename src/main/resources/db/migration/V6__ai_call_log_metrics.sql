-- 补索引：docs/04 4.10 要求的 cost/tool_chain/is_success/error_code 四列 V1 已建全，
-- 原 V6 重复加列触发 1060 失败；这里只补「场景 + 时间」联合索引，供日限额与熔断查询。
create index idx_ai_log_scene_time on as_ai_call_log (scene, created_at);
