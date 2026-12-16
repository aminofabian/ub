-- A super-admin tenant block is permanent: the shop is taken offline and its
-- identifying values are recorded so they cannot be used to sign up again.
-- blocked_at also tells the console and the tenant update path that the block
-- must not be undone by reactivating the shop.
ALTER TABLE businesses
  ADD COLUMN blocked_at TIMESTAMP NULL,
  ADD COLUMN blocked_by CHAR(36) NULL;

CREATE INDEX ix_businesses_blocked_at ON businesses (blocked_at);

-- Platform-wide sign-up denial list. Values are normalised by the application:
-- shop names are case/whitespace folded, emails lower-cased, phones digits only.
-- source_business_id is deliberately not a foreign key: deleting the tenant must
-- not make its identities available to sign up again.
CREATE TABLE signup_blacklist_entries (
  id                 CHAR(36)     NOT NULL,
  source_business_id CHAR(36)     NOT NULL,
  kind               VARCHAR(16)  NOT NULL,
  normalized_value   VARCHAR(255) NOT NULL,
  blocked_by         CHAR(36)     NULL,
  created_at         TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uq_signup_blacklist_kind_value (kind, normalized_value),
  KEY idx_signup_blacklist_source_business (source_business_id)
);
