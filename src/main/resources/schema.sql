-- ============================================================
-- chat_sessions: 会话主表
-- ============================================================
CREATE TABLE IF NOT EXISTS chat_sessions (
    id          VARCHAR(255) PRIMARY KEY,
    title       VARCHAR(255) NOT NULL DEFAULT '新对话',
    create_time TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- ============================================================
-- chat_messages: 消息明细表
-- ============================================================
CREATE TABLE IF NOT EXISTS chat_messages (
    id          BIGSERIAL    PRIMARY KEY,
    session_id  VARCHAR(255) NOT NULL,
    role        VARCHAR(32)  NOT NULL,
    content     TEXT         NOT NULL DEFAULT '',
    thinking_trace TEXT,
    create_time TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_chat_messages_session_id ON chat_messages(session_id);

-- 已有库升级：补充思考过程列（JSON 字符串数组，仅 assistant 使用）
ALTER TABLE chat_messages ADD COLUMN IF NOT EXISTS thinking_trace TEXT;

-- ============================================================
-- ltm_vector_store: 语义长期记忆表（由 Spring AI PgVectorStore 自动管理）
-- 此表由 LtmVectorStoreConfig#initializeSchema=true 自动创建
-- 以下 SQL 仅用于手动初始化或查阅表结构参考
-- ============================================================
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

CREATE TABLE IF NOT EXISTS ltm_vector_store (
    id        UUID        PRIMARY KEY DEFAULT uuid_generate_v4(),
    content   TEXT        NOT NULL,
    metadata  JSONB       NOT NULL DEFAULT '{}',
    embedding vector(1536)
);

-- 对 metadata.userId 建立 GIN 索引，加速按用户过滤
CREATE INDEX IF NOT EXISTS idx_ltm_metadata_gin
    ON ltm_vector_store USING GIN (metadata);

-- 对 embedding 列建立 HNSW 向量索引，加速 ANN 近似最近邻搜索
CREATE INDEX IF NOT EXISTS idx_ltm_embedding_hnsw
    ON ltm_vector_store USING hnsw (embedding vector_cosine_ops);

-- ============================================================
-- user_profiles: 用户结构化画像表（JSONB 存储，支持动态字段扩展）
-- ============================================================
CREATE TABLE IF NOT EXISTS user_profiles (
    user_id     VARCHAR(255) PRIMARY KEY,
    profile_data JSONB        NOT NULL DEFAULT '{}',
    update_time TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_user_profiles_update_time ON user_profiles(update_time);
