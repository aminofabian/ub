-- A staff member who adds or changes their own phone files a request; an admin with
-- users.update approves it before it becomes users.phone. The profile page is unlocked with an
-- SMS code sent to that approved phone (page_seal_unlocks, scope staff_profile, subject = the
-- sign-in session). See ADR 0061.
CREATE TABLE staff_phone_requests (
  id            VARCHAR(36)  NOT NULL PRIMARY KEY,
  business_id   VARCHAR(36)  NOT NULL,
  user_id       VARCHAR(36)  NOT NULL,
  phone         VARCHAR(32)  NOT NULL,
  status        VARCHAR(16)  NOT NULL,
  requested_at  TIMESTAMP(6) NOT NULL,
  resolved_by   VARCHAR(36)  NULL,
  resolved_at   TIMESTAMP(6) NULL,
  KEY idx_staff_phone_req_business_status (business_id, status, requested_at),
  KEY idx_staff_phone_req_user_status (business_id, user_id, status),
  CONSTRAINT fk_staff_phone_req_business FOREIGN KEY (business_id) REFERENCES businesses(id),
  CONSTRAINT fk_staff_phone_req_user     FOREIGN KEY (user_id)     REFERENCES users(id),
  CONSTRAINT fk_staff_phone_req_resolver FOREIGN KEY (resolved_by) REFERENCES users(id)
);

INSERT INTO notification_templates (
  id, business_id, type, locale, version,
  title_template, body_template, action_url_template,
  notification_class, category, default_channels, active
) VALUES
  ('aaaaaaaa-0001-0000-0000-00000000a611', NULL, 'staff.phone_requested', 'en', 1,
   '{{staffName}} added a phone number',
   '{{staffName}} wants {{phoneHint}} as their number at {{shopName}}. It is used to unlock their profile. Approve it under Users.',
   NULL, 'TRANSACTIONAL', 'operational',
   '["IN_APP","WEB_PUSH"]', TRUE)
ON DUPLICATE KEY UPDATE
  title_template = VALUES(title_template),
  body_template = VALUES(body_template),
  action_url_template = VALUES(action_url_template),
  default_channels = VALUES(default_channels),
  active = TRUE;
