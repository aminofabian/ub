-- Transport & fleet — milestone M3: routes, their stages, and the fare matrix
-- (docs/scopes/TRANSPORT_MILESTONES.md §2; scope §4 "Phase 1 — fleet").
--
--   routes        a named way a vehicle runs, optionally tied to a depot (branch)
--   route_stages  the stops in order; unique per route on name and on sequence
--   fare_rules    what a passenger pays from one stage to another, for a window of dates
--
-- Fares reference stage ids, never positions, so reordering the stages cannot move a fare to a
-- different pair. A pair is directional: "2 → 5" and "5 → 2" are separate rules; writing one with
-- bothWays writes the mirror in the same transaction.
--
-- Only one live rule may cover a pair at a time. That is enforced in the service (a window can
-- overlap only for a different category, which is a deliberate fare class), not by a unique key:
-- MySQL cannot express "no overlapping date ranges" as an index.
--
-- Nothing is deleted: a route is deactivated, and a fare is deleted only while it has never been
-- live (from M8 a ticket keeps a fare snapshot, so the rules behind it stop mattering).
--
-- Forward fix: nothing needs a DROP.

CREATE TABLE IF NOT EXISTS routes (
  id          CHAR(36)     NOT NULL PRIMARY KEY,
  business_id CHAR(36)     NOT NULL,
  branch_id   CHAR(36)     NULL,
  name        VARCHAR(120) NOT NULL,
  code        VARCHAR(32)  NULL,
  direction   VARCHAR(16)  NULL,
  notes       VARCHAR(1000) NULL,
  active      BOOLEAN      NOT NULL DEFAULT TRUE,
  created_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_routes_business (business_id, active, name),
  KEY idx_routes_branch (business_id, branch_id),
  CONSTRAINT fk_routes_business FOREIGN KEY (business_id) REFERENCES businesses (id)
);

CREATE TABLE IF NOT EXISTS route_stages (
  id          CHAR(36)     NOT NULL PRIMARY KEY,
  business_id CHAR(36)     NOT NULL,
  route_id    CHAR(36)     NOT NULL,
  sequence    INT          NOT NULL,
  name        VARCHAR(120) NOT NULL,
  is_terminal BOOLEAN      NOT NULL DEFAULT FALSE,
  created_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uq_route_stages_sequence (route_id, sequence),
  UNIQUE KEY uq_route_stages_name (route_id, name),
  KEY idx_route_stages_business (business_id, route_id),
  CONSTRAINT fk_route_stages_business FOREIGN KEY (business_id) REFERENCES businesses (id),
  CONSTRAINT fk_route_stages_route FOREIGN KEY (route_id) REFERENCES routes (id)
);

CREATE TABLE IF NOT EXISTS fare_rules (
  id            CHAR(36)      NOT NULL PRIMARY KEY,
  business_id   CHAR(36)      NOT NULL,
  route_id      CHAR(36)      NOT NULL,
  from_stage_id CHAR(36)      NOT NULL,
  to_stage_id   CHAR(36)      NOT NULL,
  amount        DECIMAL(12,2) NOT NULL,
  category      VARCHAR(16)   NULL,
  valid_from    DATE          NOT NULL,
  valid_to      DATE          NULL,
  active        BOOLEAN       NOT NULL DEFAULT TRUE,
  created_at    TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at    TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_fare_rules_lookup (route_id, from_stage_id, to_stage_id, valid_from),
  KEY idx_fare_rules_business (business_id, route_id),
  CONSTRAINT fk_fare_rules_business FOREIGN KEY (business_id) REFERENCES businesses (id),
  CONSTRAINT fk_fare_rules_route FOREIGN KEY (route_id) REFERENCES routes (id),
  CONSTRAINT fk_fare_rules_from_stage FOREIGN KEY (from_stage_id) REFERENCES route_stages (id),
  CONSTRAINT fk_fare_rules_to_stage FOREIGN KEY (to_stage_id) REFERENCES route_stages (id)
);
