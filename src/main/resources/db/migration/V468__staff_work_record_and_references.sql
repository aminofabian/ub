-- Staff work record (what they add to the facts Kiosk records) and references from an owner or
-- admin of the same shop. Private to the staff member; they download a CV from it. ADR 0063.
CREATE TABLE staff_cv_profiles (
  id               VARCHAR(36)   NOT NULL PRIMARY KEY,
  business_id      VARCHAR(36)   NOT NULL,
  user_id          VARCHAR(36)   NOT NULL,
  headline         VARCHAR(160)  NULL,
  summary          VARCHAR(2000) NULL,
  skills_json      TEXT          NULL,
  experience_json  TEXT          NULL,
  education_json   TEXT          NULL,
  updated_at       TIMESTAMP(6)  NOT NULL,
  UNIQUE KEY uq_staff_cv_profiles_user (business_id, user_id),
  CONSTRAINT fk_staff_cv_business FOREIGN KEY (business_id) REFERENCES businesses(id),
  CONSTRAINT fk_staff_cv_user     FOREIGN KEY (user_id)     REFERENCES users(id)
);

CREATE TABLE staff_references (
  id               VARCHAR(36)   NOT NULL PRIMARY KEY,
  business_id      VARCHAR(36)   NOT NULL,
  user_id          VARCHAR(36)   NOT NULL,
  referee_user_id  VARCHAR(36)   NOT NULL,
  status           VARCHAR(16)   NOT NULL,
  request_note     VARCHAR(500)  NULL,
  reference_text   TEXT          NULL,
  referee_name     VARCHAR(255)  NULL,
  referee_title    VARCHAR(120)  NULL,
  share_contact    TINYINT(1)    NOT NULL DEFAULT 0,
  include_on_cv    TINYINT(1)    NOT NULL DEFAULT 0,
  requested_at     TIMESTAMP(6)  NOT NULL,
  responded_at     TIMESTAMP(6)  NULL,
  KEY idx_staff_refs_user (business_id, user_id, status),
  KEY idx_staff_refs_referee (business_id, referee_user_id, status),
  CONSTRAINT fk_staff_refs_business FOREIGN KEY (business_id)     REFERENCES businesses(id),
  CONSTRAINT fk_staff_refs_user     FOREIGN KEY (user_id)         REFERENCES users(id),
  CONSTRAINT fk_staff_refs_referee  FOREIGN KEY (referee_user_id) REFERENCES users(id)
);

INSERT INTO notification_templates (
  id, business_id, type, locale, version,
  title_template, body_template, action_url_template,
  notification_class, category, default_channels, active
) VALUES
  ('aaaaaaaa-0001-0000-0000-00000000a631', NULL, 'staff.reference_requested', 'en', 1,
   '{{staffName}} asked you for a reference',
   '{{staffName}} would like a reference from you for their work at {{shopName}}. Write it or decline under Users.',
   NULL, 'TRANSACTIONAL', 'operational',
   '["IN_APP","WEB_PUSH"]', TRUE),
  ('aaaaaaaa-0001-0000-0000-00000000a632', NULL, 'staff.reference_written', 'en', 1,
   '{{refereeName}} wrote your reference',
   '{{refereeName}} wrote a reference for your work at {{shopName}}. You can add it to your CV under My profile.',
   NULL, 'TRANSACTIONAL', 'operational',
   '["IN_APP","WEB_PUSH"]', TRUE)
ON DUPLICATE KEY UPDATE
  title_template = VALUES(title_template),
  body_template = VALUES(body_template),
  action_url_template = VALUES(action_url_template),
  default_channels = VALUES(default_channels),
  active = TRUE;
