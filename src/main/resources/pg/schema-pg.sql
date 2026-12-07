-- ============================================================================
-- ProcureMate · PostgreSQL 向量库初始化（pgvector 0.7+）
-- 依据：docs/02-数据模型与DDL.md 第 2.10 节
-- 说明：本库是【派生索引】，所有数据均可由 MySQL + MinIO 重建。
--       由 PgSchemaInitializer 在应用启动时执行，必须幂等。
-- ============================================================================

create extension if not exists vector;

-- ---------------------------------------------------------------------------
-- 文档切片：向量 + 原文 + 冗余元数据（避免检索时跨库查询）
-- ---------------------------------------------------------------------------
create table if not exists vec_chunk (
  id            bigserial primary key,
  document_id   bigint      not null,
  chunk_index   int         not null,
  content       text        not null,
  embedding     vector(1024),
  page_no       int,
  char_start    int,
  char_end      int,
  doc_type      varchar(32) not null,
  supplier_code varchar(32),
  category_code varchar(32),
  tsv           tsvector generated always as (to_tsvector('simple', content)) stored,
  created_at    timestamptz not null default now(),
  unique (document_id, chunk_index)
);

create index if not exists idx_vec_chunk_embedding
  on vec_chunk using hnsw (embedding vector_cosine_ops);

create index if not exists idx_vec_chunk_tsv
  on vec_chunk using gin (tsv);

create index if not exists idx_vec_chunk_meta
  on vec_chunk (doc_type, supplier_code, category_code);

-- ---------------------------------------------------------------------------
-- 物料向量：语义去重用
-- ---------------------------------------------------------------------------
create table if not exists vec_item (
  item_id    bigint       primary key,
  embedding  vector(1024) not null,
  updated_at timestamptz  not null default now()
);

create index if not exists idx_vec_item_embedding
  on vec_item using hnsw (embedding vector_cosine_ops);
