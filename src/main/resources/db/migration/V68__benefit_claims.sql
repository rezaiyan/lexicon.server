-- What someone already received, kept for a year after they delete their account, so that coming back
-- continues where they left off. identity_hash is a keyed hash (HMAC) of the Apple id or email address;
-- neither can be read back from it. One row per identity, so an account with both has two.
CREATE TABLE benefit_claims (
    identity_hash     VARCHAR(64) PRIMARY KEY,
    -- The running credit month and how much of its allowance was used
    period_start      TIMESTAMP   NOT NULL,
    period_end        TIMESTAMP   NOT NULL,
    allowance_used    INT         NOT NULL,
    conversation_used BOOLEAN     NOT NULL,
    invites_rewarded  INT         NOT NULL,
    expires_at        TIMESTAMP   NOT NULL
);
CREATE INDEX idx_benefit_claims_expires ON benefit_claims (expires_at);

-- Allowance used this period outside this wallet's own ledger: before coming back, or by the account
-- a subscription moved from
ALTER TABLE credit_wallets ADD COLUMN carried_use INT NOT NULL DEFAULT 0 CHECK (carried_use >= 0);

-- Friends this learner was rewarded for; a friend's account deletion must not lower it
ALTER TABLE invite_codes ADD COLUMN rewarded INT NOT NULL DEFAULT 0;
UPDATE invite_codes c SET rewarded =
    (SELECT COUNT(*) FROM invites i WHERE i.inviter_id = c.user_id AND i.rewarded_at IS NOT NULL);
