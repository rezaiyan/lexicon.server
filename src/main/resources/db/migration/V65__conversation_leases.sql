-- One model call at a time per conversation, and one start at a time per learner. A lease is taken
-- with a single conditional UPDATE before the model is called; busy_until in the past = free, so a
-- crashed server can't lock anyone out for longer than one lease.
ALTER TABLE conversation_sessions ADD COLUMN busy_until TIMESTAMP;

CREATE TABLE conversation_start_leases (
    user_id    BIGINT    PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    busy_until TIMESTAMP
);
