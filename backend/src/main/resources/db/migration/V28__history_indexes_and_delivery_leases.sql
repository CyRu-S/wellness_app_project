CREATE INDEX idx_meal_posts_user_history ON meal_posts (user_id, posted_at DESC, id DESC);
CREATE INDEX idx_meals_user_consumed_date ON meals (user_id, consumed, meal_date);

ALTER TABLE push_deliveries ADD COLUMN claim_token UUID;
ALTER TABLE push_deliveries ADD COLUMN lease_until TIMESTAMP WITH TIME ZONE;

CREATE TABLE account_email_outbox (
    id UUID PRIMARY KEY,
    verification_otp_id BIGINT UNIQUE REFERENCES email_verification_otps(id) ON DELETE CASCADE,
    reset_otp_id BIGINT UNIQUE REFERENCES password_reset_otps(id) ON DELETE CASCADE,
    next_attempt_at TIMESTAMP WITH TIME ZONE NOT NULL,
    claim_token UUID,
    lease_until TIMESTAMP WITH TIME ZONE,
    attempts INTEGER NOT NULL DEFAULT 0,
    CHECK ((verification_otp_id IS NULL) <> (reset_otp_id IS NULL))
);
CREATE INDEX idx_account_email_outbox_ready ON account_email_outbox(next_attempt_at, id);
