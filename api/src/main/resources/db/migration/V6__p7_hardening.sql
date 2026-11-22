-- P7 hardening: onboarding grandfathering, review moderation, image thumbs,
-- and a single unread notification row per busy group chat.

-- Grandfather accounts that already had a usable pre-P7 profile so nobody has
-- to repeat onboarding. New registrations still start incomplete.
UPDATE users u
   SET onboarding_completed = true,
       onboarding_step = 4
 WHERE u.onboarding_completed = false
   AND u.display_name IS NOT NULL
   AND btrim(u.display_name) <> ''
   AND u.location IS NOT NULL
   AND u.availability IS NOT NULL
   AND jsonb_typeof(u.availability) = 'array'
   AND jsonb_array_length(u.availability) > 0
   AND EXISTS (SELECT 1 FROM user_interests ui WHERE ui.user_id = u.id);

ALTER TABLE reviews
  ADD COLUMN hidden boolean NOT NULL DEFAULT false,
  ADD COLUMN moderated_by uuid REFERENCES users(id) ON DELETE SET NULL,
  ADD COLUMN moderated_at timestamptz;

CREATE INDEX reviews_group_visible ON reviews (group_id, created_at DESC) WHERE hidden = false;

ALTER TABLE image_assets ADD COLUMN thumb_key text;
ALTER TABLE image_assets
  ADD CONSTRAINT image_assets_review_fk FOREIGN KEY (review_id) REFERENCES reviews(id) ON DELETE CASCADE;
CREATE INDEX image_assets_review ON image_assets (review_id);

ALTER TABLE notifications
  ADD COLUMN group_key text,
  ADD COLUMN occurrence_count integer NOT NULL DEFAULT 1;

CREATE UNIQUE INDEX notifications_one_unread_chat
  ON notifications (user_id, group_key)
  WHERE read_at IS NULL AND group_key IS NOT NULL;
