-- Transport & fleet — milestone M4: trips, crew and dispatch
-- (docs/scopes/TRANSPORT_MILESTONES.md §2; scope §4 "Phase 1 — fleet", tickets T5).
--
--   trips      one departure: a route, a vehicle, a crew, a scheduled window and an odometer
--   trip_crew  who worked it, in what role, from when to when
--
-- A trip carries both a scheduled window (what the dispatcher planned) and the actual instants
-- (what happened). Overlap is checked on the scheduled window, inside the transaction, after
-- locking the vehicle row — the same shape as a room booking. A trip that crosses midnight
-- overlaps any trip whose window it shares, because the check is on instants, not dates.
--
-- service_date is derived when the trip is created: the Nairobi date of its departure, measured
-- from transport_settings.day_starts_at_minute, so a 23:40 departure belongs to the day that
-- started that morning, not to the next calendar day.
--
-- client_trip_id is the till/outbox idempotency key: a replayed create returns the trip that
-- already exists instead of making a second one. It is nullable and unique per business.
--
-- Forward fix: nothing needs a DROP. A trip is never deleted; a mistake is aborted with a reason.

CREATE TABLE IF NOT EXISTS trips (
  id                   CHAR(36)     NOT NULL PRIMARY KEY,
  business_id          CHAR(36)     NOT NULL,
  branch_id            CHAR(36)     NULL,
  route_id             CHAR(36)     NOT NULL,
  vehicle_id           CHAR(36)     NULL,
  service_date         DATE         NOT NULL,
  scheduled_departure  TIMESTAMP    NOT NULL,
  scheduled_arrival    TIMESTAMP    NOT NULL,
  actual_departure     TIMESTAMP    NULL,
  actual_arrival       TIMESTAMP    NULL,
  odometer_open_km     INT          NULL,
  odometer_close_km    INT          NULL,
  status               VARCHAR(16)  NOT NULL DEFAULT 'PLANNED',
  client_trip_id       VARCHAR(64)  NULL,
  abort_reason         VARCHAR(300) NULL,
  notes                VARCHAR(1000) NULL,
  version              BIGINT       NOT NULL DEFAULT 0,
  created_at           TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at           TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uq_trips_client_trip (business_id, client_trip_id),
  KEY idx_trips_business_day (business_id, service_date, scheduled_departure),
  KEY idx_trips_vehicle_window (business_id, vehicle_id, scheduled_departure),
  KEY idx_trips_route (business_id, route_id),
  CONSTRAINT fk_trips_business FOREIGN KEY (business_id) REFERENCES businesses (id),
  CONSTRAINT fk_trips_route FOREIGN KEY (route_id) REFERENCES routes (id),
  CONSTRAINT fk_trips_vehicle FOREIGN KEY (vehicle_id) REFERENCES vehicles (id)
);

CREATE TABLE IF NOT EXISTS trip_crew (
  id               CHAR(36)    NOT NULL PRIMARY KEY,
  business_id      CHAR(36)    NOT NULL,
  trip_id          CHAR(36)    NOT NULL,
  staff_profile_id CHAR(36)    NOT NULL,
  role             VARCHAR(16) NOT NULL,
  started_at       TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
  ended_at         TIMESTAMP   NULL,
  created_at       TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at       TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  -- One person cannot sit in two roles on the same trip at the same time; the active-role rule
  -- ("one driver, one conductor") is enforced by the service, because a swapped driver keeps
  -- history rows and an ended_at, so a unique (trip_id, role) would forbid the history.
  KEY idx_trip_crew_trip (trip_id, role, ended_at),
  KEY idx_trip_crew_staff (business_id, staff_profile_id, ended_at),
  CONSTRAINT fk_trip_crew_business FOREIGN KEY (business_id) REFERENCES businesses (id),
  CONSTRAINT fk_trip_crew_trip FOREIGN KEY (trip_id) REFERENCES trips (id)
);
