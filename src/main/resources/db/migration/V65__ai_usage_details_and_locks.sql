-- Who a model call was for, how much of its prompt came from the provider's cache, why the answer
-- ended (`length` = cut off) and how long it took. Rows outlive the account they belonged to.
ALTER TABLE ai_usage ADD COLUMN user_id       BIGINT      NULL REFERENCES users(id) ON DELETE SET NULL;
ALTER TABLE ai_usage ADD COLUMN cached_tokens INT         NULL;
ALTER TABLE ai_usage ADD COLUMN finish_reason VARCHAR(32) NULL;
ALTER TABLE ai_usage ADD COLUMN latency_ms    BIGINT      NULL;

CREATE INDEX idx_ai_usage_user ON ai_usage (user_id);
-- Today's total, read before model calls (DailyAiBudget)
CREATE INDEX idx_ai_usage_created ON ai_usage (created_at);

-- Named locks shared by every server (NamedLocks). A lock past locked_until (epoch ms) is free.
CREATE TABLE named_locks (
    name         VARCHAR(100) PRIMARY KEY,
    owner        VARCHAR(36)  NOT NULL,
    locked_until BIGINT       NOT NULL
);

-- Old transcripts are found by their last turn (TranscriptCleanup)
CREATE INDEX idx_conversation_sessions_last_turn ON conversation_sessions (last_turn_at);
