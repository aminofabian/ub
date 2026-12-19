-- F-01p (expand): email_verification_tokens, password_reset_tokens and
-- user_item_types inherit tenant scope from users. Add nullable keys now; the
-- registration/token writers and department-assignment writers stamp them.
ALTER TABLE email_verification_tokens
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
ALTER TABLE password_reset_tokens
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
ALTER TABLE user_item_types
  ADD COLUMN business_id CHAR(36) NULL;
