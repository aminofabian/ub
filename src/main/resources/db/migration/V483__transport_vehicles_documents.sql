-- Transport & fleet — milestone M2: vehicles, their owners, and the papers that let them work
-- (docs/scopes/TRANSPORT_MILESTONES.md §2; scope §4 "Phase 1 — fleet").
--
-- Three tables, one settings column:
--   vehicle_owners     the person a vehicle belongs to when it is not the business (no login, no portal)
--   vehicles           the vehicle itself; uniqueness is on registration_key, which is NULL once retired
--   vehicle_documents  insurance, PSV, inspection, permit, other — replaced, never overwritten
--   transport_settings.document_warning_days   how early a paper is flagged (default 30)
--
-- registration_key is the plate normalised (upper case, no spaces) and is NULL for a retired vehicle:
-- MySQL and MariaDB have no partial unique index, and NULLs do not collide in a unique key, so this
-- gives "unique among the living" without a behaviour branch. The plate a person reads stays in
-- registration, which is never cleared.
--
-- Forward fix: nothing needs a DROP. Deactivating a document row (active = 0) retires it from every
-- read; a wrong vehicle is edited with an audit entry.

CREATE TABLE IF NOT EXISTS vehicle_owners (
  id           CHAR(36)     NOT NULL PRIMARY KEY,
  business_id  CHAR(36)     NOT NULL,
  name         VARCHAR(160) NOT NULL,
  phone        VARCHAR(32)  NULL,
  customer_id  CHAR(36)     NULL,
  payout_notes VARCHAR(500) NULL,
  notes        VARCHAR(1000) NULL,
  active       BOOLEAN      NOT NULL DEFAULT TRUE,
  created_at   TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at   TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_vehicle_owners_business (business_id, name),
  CONSTRAINT fk_vehicle_owners_business FOREIGN KEY (business_id) REFERENCES businesses (id)
);

CREATE TABLE IF NOT EXISTS vehicles (
  id                 CHAR(36)     NOT NULL PRIMARY KEY,
  business_id        CHAR(36)     NOT NULL,
  branch_id          CHAR(36)     NULL,
  registration       VARCHAR(32)  NOT NULL,
  registration_key   VARCHAR(32)  NULL,
  category           VARCHAR(16)  NOT NULL,
  approved_capacity  INT          NOT NULL,
  make               VARCHAR(80)  NULL,
  model              VARCHAR(80)  NULL,
  model_year         INT          NULL,
  chassis_no         VARCHAR(64)  NULL,
  engine_no          VARCHAR(64)  NULL,
  fuel_type          VARCHAR(16)  NULL,
  ownership          VARCHAR(16)  NOT NULL DEFAULT 'OWNED',
  owner_id           CHAR(36)     NULL,
  revenue_model      VARCHAR(16)  NOT NULL DEFAULT 'OWNER_OPERATOR',
  status             VARCHAR(16)  NOT NULL DEFAULT 'AVAILABLE',
  odometer_km        INT          NOT NULL DEFAULT 0,
  active             BOOLEAN      NOT NULL DEFAULT TRUE,
  version            BIGINT       NOT NULL DEFAULT 0,
  created_at         TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at         TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uq_vehicles_business_registration (business_id, registration_key),
  KEY idx_vehicles_business_status (business_id, status),
  KEY idx_vehicles_business_owner (business_id, owner_id),
  CONSTRAINT fk_vehicles_business FOREIGN KEY (business_id) REFERENCES businesses (id),
  CONSTRAINT fk_vehicles_owner FOREIGN KEY (owner_id) REFERENCES vehicle_owners (id)
);

CREATE TABLE IF NOT EXISTS vehicle_documents (
  id          CHAR(36)     NOT NULL PRIMARY KEY,
  business_id CHAR(36)     NOT NULL,
  vehicle_id  CHAR(36)     NOT NULL,
  doc_type    VARCHAR(16)  NOT NULL,
  number      VARCHAR(64)  NULL,
  issuer      VARCHAR(120) NULL,
  issued_on   DATE         NULL,
  expires_on  DATE         NULL,
  file_key    VARCHAR(255) NULL,
  file_url    VARCHAR(500) NULL,
  verified_by CHAR(36)     NULL,
  verified_at TIMESTAMP    NULL,
  notes       VARCHAR(1000) NULL,
  active      BOOLEAN      NOT NULL DEFAULT TRUE,
  created_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_vehicle_documents_vehicle (vehicle_id, active, doc_type),
  KEY idx_vehicle_documents_business_expiry (business_id, active, expires_on),
  CONSTRAINT fk_vehicle_documents_business FOREIGN KEY (business_id) REFERENCES businesses (id),
  CONSTRAINT fk_vehicle_documents_vehicle FOREIGN KEY (vehicle_id) REFERENCES vehicles (id)
);

ALTER TABLE transport_settings
  ADD COLUMN document_warning_days INT NOT NULL DEFAULT 30;
