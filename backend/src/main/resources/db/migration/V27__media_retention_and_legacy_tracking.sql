-- Preserve original locators for verified migration/rollback, independently of live image references.
ALTER TABLE media_assets ADD COLUMN legacy_key VARCHAR(255);
ALTER TABLE meal_posts ADD COLUMN legacy_media_key VARCHAR(255);
ALTER TABLE user_profiles ADD COLUMN legacy_photo_media_key VARCHAR(255);
CREATE INDEX idx_media_assets_legacy_key ON media_assets(legacy_key);
CREATE INDEX idx_meal_posts_expiry_scan ON meal_posts(posted_at, id);
