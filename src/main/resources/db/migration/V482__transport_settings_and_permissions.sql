-- Transport & fleet — milestone M1: the settings row a transport tenant runs on, and the permission
-- keys the whole vertical uses (docs/scopes/TRANSPORT_MILESTONES.md §3, T1).
--
-- One table, transport_settings: one row per business, created on the first save rather than seeded at
-- signup, so no existing business needs a backfill. The business carries transport as one of its
-- formats (store-type code `transport`); the row only holds how that business runs.
--
-- Permissions are seeded here rather than one migration per ticket: a key whose feature has not
-- shipped is inert, and five separate permission migrations would be five chances to collide.
--   owner, admin      all nine
--   manager           all but transport.remit and transport.settings.manage (scope §8)
--   everyone else     none by default; a conductor is given the two collection keys per user
--
-- Forward fix: nothing needs a DROP. Clearing a settings row's values switches each behaviour off.

CREATE TABLE IF NOT EXISTS transport_settings (
  business_id                          CHAR(36)      NOT NULL PRIMARY KEY,
  day_starts_at_minute                 INT           NOT NULL DEFAULT 0,
  target_model                         VARCHAR(16)   NOT NULL DEFAULT 'NONE',
  default_crew_target                  DECIMAL(14,2) NULL,
  default_crew_commission_percent      DECIMAL(5,2)  NULL,
  collections_require_verification     BOOLEAN       NOT NULL DEFAULT TRUE,
  block_dispatch_on_expired_document   BOOLEAN       NOT NULL DEFAULT FALSE,
  default_transport_category           VARCHAR(16)   NULL,
  updated_at                           TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  CONSTRAINT fk_transport_settings_business FOREIGN KEY (business_id) REFERENCES businesses (id)
);

INSERT IGNORE INTO permissions (id, permission_key, description) VALUES
  ('11111111-0000-0000-0000-000000000790', 'transport.fleet.read',
   'View vehicles, owners, vehicle documents and their status.'),
  ('11111111-0000-0000-0000-000000000791', 'transport.fleet.manage',
   'Add and change vehicles, owners and vehicle documents.'),
  ('11111111-0000-0000-0000-000000000792', 'transport.routes.manage',
   'Create routes, stages and the fare matrix.'),
  ('11111111-0000-0000-0000-000000000793', 'transport.trips.dispatch',
   'Create trips and assign vehicles and crew.'),
  ('11111111-0000-0000-0000-000000000794', 'transport.collections.declare',
   'Declare the cash and M-Pesa a trip or a service day collected.'),
  ('11111111-0000-0000-0000-000000000795', 'transport.collections.verify',
   'Verify a declared collection and close a handover.'),
  ('11111111-0000-0000-0000-000000000796', 'transport.remit',
   'Record a remittance to a vehicle owner.'),
  ('11111111-0000-0000-0000-000000000797', 'transport.reports.read',
   'See fleet, route, crew and owner reports.'),
  ('11111111-0000-0000-0000-000000000798', 'transport.settings.manage',
   'Change how transport runs: service day, targets, verification and dispatch rules.');

INSERT IGNORE INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id
FROM roles r
CROSS JOIN permissions p
WHERE p.permission_key LIKE 'transport.%'
  AND r.business_id IS NULL
  AND r.role_key IN ('owner', 'admin');

INSERT IGNORE INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id
FROM roles r
CROSS JOIN permissions p
WHERE p.permission_key LIKE 'transport.%'
  AND p.permission_key NOT IN ('transport.remit', 'transport.settings.manage')
  AND r.business_id IS NULL
  AND r.role_key = 'manager';
