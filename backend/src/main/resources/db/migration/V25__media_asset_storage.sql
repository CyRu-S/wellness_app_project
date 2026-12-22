CREATE TABLE media_assets (
 id UUID PRIMARY KEY,
 owner_user_id BIGINT REFERENCES users(id) ON DELETE SET NULL,
 purpose VARCHAR(16),
 backend VARCHAR(16) NOT NULL CHECK (backend IN ('LEGACY_DB','S3','FILESYSTEM')),
 state VARCHAR(16) NOT NULL CHECK (state IN ('PENDING','READY','EXPIRED','DELETING','DELETED','FAILED')),
 object_key VARCHAR(255) NOT NULL UNIQUE,
 thumbnail_key VARCHAR(255),
 content_type VARCHAR(80) NOT NULL,
 byte_size BIGINT NOT NULL,
 sha256 VARCHAR(64) NOT NULL,
 thumbnail_size BIGINT,
 thumbnail_sha256 VARCHAR(64),
 original_created_at TIMESTAMP WITH TIME ZONE NOT NULL,
 expires_at TIMESTAMP WITH TIME ZONE,
 version BIGINT NOT NULL DEFAULT 0,
 created_at TIMESTAMP WITH TIME ZONE NOT NULL,
 updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
 CHECK (purpose IS NULL OR purpose IN ('MEAL','PROFILE')),
 CHECK (purpose IS NULL OR purpose <> 'PROFILE' OR expires_at IS NULL)
);
CREATE INDEX idx_media_assets_owner ON media_assets(owner_user_id);
CREATE INDEX idx_media_assets_pending ON media_assets(state, created_at);
CREATE INDEX idx_media_assets_expiry ON media_assets(state, expires_at);
CREATE TABLE media_deletion_tasks (
 id UUID PRIMARY KEY,
 asset_id UUID REFERENCES media_assets(id) ON DELETE SET NULL,
 backend VARCHAR(16) NOT NULL,
 object_key VARCHAR(255) NOT NULL,
 reason VARCHAR(40) NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
 attempts INTEGER NOT NULL DEFAULT 0,
 next_attempt_at TIMESTAMP WITH TIME ZONE NOT NULL,
 lease_until TIMESTAMP WITH TIME ZONE,
 claim_token UUID,
 safe_error VARCHAR(80),
 created_at TIMESTAMP WITH TIME ZONE NOT NULL,
 completed_at TIMESTAMP WITH TIME ZONE,
 UNIQUE (backend, object_key)
);
CREATE INDEX idx_media_deletion_ready ON media_deletion_tasks(status, next_attempt_at);
ALTER TABLE meal_posts ADD COLUMN media_asset_id UUID REFERENCES media_assets(id);
ALTER TABLE user_profiles ADD COLUMN photo_asset_id UUID REFERENCES media_assets(id);
CREATE INDEX idx_meal_posts_asset ON meal_posts(media_asset_id);
CREATE INDEX idx_user_profiles_asset ON user_profiles(photo_asset_id);
ALTER TABLE meal_posts ALTER COLUMN media_key DROP NOT NULL;
ALTER TABLE meal_posts ALTER COLUMN media_content_type DROP NOT NULL;
ALTER TABLE meal_posts ALTER COLUMN media_size DROP NOT NULL;
