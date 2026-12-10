-- A table on the floor can carry a picture, the way a dish on the menu can.
-- Nullable and additive: every table made before this reads as having no picture.

ALTER TABLE service_resources
  ADD COLUMN image_url VARCHAR(2048) NULL,
  ADD COLUMN image_public_id VARCHAR(512) NULL;
