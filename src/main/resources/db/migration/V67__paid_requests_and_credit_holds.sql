-- One answer per paid request. The app sends an Idempotency-Key with every paid AI call and repeats it
-- when the connection was lost, so the second call gets the first one's answer instead of a new charge.
-- Rows live for 24 hours. The request itself is never stored, only its hash.
CREATE TABLE paid_requests (
    id          BIGSERIAL    PRIMARY KEY,
    user_id     BIGINT       NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    request_key VARCHAR(64)  NOT NULL,
    fingerprint VARCHAR(64)  NOT NULL,
    -- NULL while the work is running
    response    TEXT,
    -- Running work past this moment died with its server; the next request may take over
    busy_until  TIMESTAMP    NOT NULL,
    created_at  TIMESTAMP    NOT NULL,
    CONSTRAINT uq_paid_requests_user_key UNIQUE (user_id, request_key)
);
CREATE INDEX idx_paid_requests_created ON paid_requests (created_at);

-- A spend whose work hasn't finished yet. Removed when the answer is there or the credits went back;
-- one left past expires_at (the server died in between) is refunded by CreditHoldRepair.
CREATE TABLE credit_holds (
    spend_id   BIGINT    PRIMARY KEY REFERENCES credit_transactions(id) ON DELETE CASCADE,
    user_id    BIGINT    NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    expires_at TIMESTAMP NOT NULL
);
CREATE INDEX idx_credit_holds_expires ON credit_holds (expires_at);

-- The spend that bought a conversation's first block, refunded when no turn was ever taken
ALTER TABLE conversation_sessions ADD COLUMN start_spend_id BIGINT;
CREATE INDEX idx_conversation_sessions_unused ON conversation_sessions (last_turn_at)
    WHERE status = 'ACTIVE' AND turns_used = 0 AND start_spend_id IS NOT NULL;
