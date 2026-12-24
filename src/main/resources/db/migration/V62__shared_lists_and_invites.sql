-- A tag shared as a public link. The words are a snapshot taken when the learner shares (terms and
-- translations only), so words added to the tag later stay private until they share again.
--   token : random, unguessable part of the link
--   words : JSON array of {originalWord, translation, sourceLanguage, targetLanguage}
CREATE TABLE shared_word_lists (
    id         BIGSERIAL    PRIMARY KEY,
    user_id    BIGINT       NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    tag_id     BIGINT       NOT NULL REFERENCES tags(id) ON DELETE CASCADE,
    token      VARCHAR(32)  NOT NULL,
    name       VARCHAR(100) NOT NULL,
    words      TEXT         NOT NULL,
    created_at TIMESTAMP    NOT NULL,
    updated_at TIMESTAMP    NOT NULL,
    CONSTRAINT uq_shared_word_lists_tag UNIQUE (tag_id),
    CONSTRAINT uq_shared_word_lists_token UNIQUE (token)
);
CREATE INDEX idx_shared_word_lists_user_id ON shared_word_lists (user_id);

-- One invite code per learner.
CREATE TABLE invite_codes (
    id         BIGSERIAL   PRIMARY KEY,
    user_id    BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    code       VARCHAR(16) NOT NULL,
    created_at TIMESTAMP   NOT NULL,
    CONSTRAINT uq_invite_codes_user UNIQUE (user_id),
    CONSTRAINT uq_invite_codes_code UNIQUE (code)
);

-- Who joined through whose code. user_id is the friend: a learner can be invited once.
--   rewarded_at : when both got their credits (after the friend's first review); null until then
CREATE TABLE invites (
    id          BIGSERIAL PRIMARY KEY,
    user_id     BIGINT    NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    inviter_id  BIGINT    NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at  TIMESTAMP NOT NULL,
    rewarded_at TIMESTAMP,
    CONSTRAINT uq_invites_user UNIQUE (user_id)
);
CREATE INDEX idx_invites_inviter_id ON invites (inviter_id);
