ALTER TABLE users ADD COLUMN can_view_plans BOOLEAN NOT NULL DEFAULT FALSE;
CREATE INDEX idx_missed_events_current_care ON missed_events (resolved, missed_at DESC, user_id);
