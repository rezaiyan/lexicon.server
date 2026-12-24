-- The learner picked daily_reminder_time themselves: it then beats the learned send hour.
-- Everyone starts on the learned hour, as before.
ALTER TABLE user_settings ADD COLUMN reminder_time_chosen BOOLEAN NOT NULL DEFAULT FALSE;
