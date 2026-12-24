-- Voice conversations are paid in blocks of turns (CreditAction.CONVERSATION_BLOCK). turns_paid
-- grows by one block on start and on each "keep talking"; a turn past it needs a new block.
ALTER TABLE conversation_sessions ADD COLUMN turns_paid INT NOT NULL DEFAULT 0;

-- Sessions started before credits get one free block from where they are.
UPDATE conversation_sessions SET turns_paid = turns_used + 20;
