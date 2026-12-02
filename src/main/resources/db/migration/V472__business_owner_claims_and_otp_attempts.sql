-- Self-serve sign-up hardening (ADR 0069).
-- 1. One-time owner claim per new shop. POST /public/host/onboard returns the raw token once; only its
--    SHA-256 is stored. The first registration at an ownerless shop must present and consume it.
--    New, empty table: no backfill.
CREATE TABLE business_owner_claims (
  id           CHAR(36)  PRIMARY KEY,
  business_id  CHAR(36)  NOT NULL,
  token_hash   CHAR(64)  NOT NULL,
  expires_at   TIMESTAMP NOT NULL,
  consumed_at  TIMESTAMP NULL,
  created_at   TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uq_business_owner_claims_token_hash (token_hash),
  KEY idx_business_owner_claims_business (business_id),
  CONSTRAINT fk_business_owner_claims_business FOREIGN KEY (business_id) REFERENCES businesses(id) ON DELETE CASCADE
);

-- 2. Wrong 6-digit codes are counted per verification row; at the cap the code stops working and the
--    user must ask for a new one. Small table; adding a defaulted column is instant on MySQL 8 / MariaDB 10.11.
ALTER TABLE email_verification_tokens
  ADD COLUMN otp_failed_attempts INT NOT NULL DEFAULT 0;
