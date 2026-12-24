-- Voice conversation partner: one row per spoken session, one per exchange.
--   client_session_id / client_turn_id : client-generated ids, so retries return the stored result
--   focus_words                         : JSON array of the learner's due words the partner may weave in
--   recap                               : JSON summary written when the session ends
CREATE TABLE conversation_sessions (
    id                BIGSERIAL    PRIMARY KEY,
    user_id           BIGINT       NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    client_session_id VARCHAR(64)  NOT NULL,
    language          VARCHAR(16)  NOT NULL,
    native_language   VARCHAR(16)  NOT NULL,
    level             VARCHAR(8)   NOT NULL,
    scenario          VARCHAR(32)  NOT NULL,
    opt_corrections   BOOLEAN      NOT NULL,
    opt_due_words     BOOLEAN      NOT NULL,
    opt_recap         BOOLEAN      NOT NULL,
    focus_words       TEXT         NOT NULL,
    opening           TEXT         NOT NULL,
    status            VARCHAR(16)  NOT NULL,
    turns_used        INT          NOT NULL DEFAULT 0,
    recap             TEXT,
    started_at        TIMESTAMP    NOT NULL,
    last_turn_at      TIMESTAMP    NOT NULL,
    ended_at          TIMESTAMP,
    CONSTRAINT uq_conversation_sessions_client UNIQUE (user_id, client_session_id)
);

CREATE TABLE conversation_turns (
    id             BIGSERIAL   PRIMARY KEY,
    session_id     BIGINT      NOT NULL REFERENCES conversation_sessions(id) ON DELETE CASCADE,
    seq            INT         NOT NULL,
    client_turn_id VARCHAR(64) NOT NULL,
    user_text      TEXT        NOT NULL,
    reply          TEXT        NOT NULL,
    correction     TEXT,
    created_at     TIMESTAMP   NOT NULL,
    CONSTRAINT uq_conversation_turns_client UNIQUE (session_id, client_turn_id),
    CONSTRAINT uq_conversation_turns_seq UNIQUE (session_id, seq)
);
