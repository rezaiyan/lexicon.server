-- What the voice partner remembers about a learner, per practised language, between sessions.
--   facts      : JSON array of short facts the learner said about themselves
--   patterns   : JSON array of recurring mistake patterns {pattern, example, count, lastWrong, streak}
--   level      : CEFR level the learner showed last time
--   next_focus : the pattern to work into the next conversation
CREATE TABLE conversation_learner_memory (
    id          BIGSERIAL    PRIMARY KEY,
    user_id     BIGINT       NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    language    VARCHAR(16)  NOT NULL,
    facts       TEXT         NOT NULL,
    patterns    TEXT         NOT NULL,
    level       VARCHAR(8),
    next_focus  TEXT,
    sessions    INT          NOT NULL DEFAULT 0,
    updated_at  TIMESTAMP    NOT NULL,
    CONSTRAINT uq_conversation_learner_memory UNIQUE (user_id, language)
);
