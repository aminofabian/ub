-- Mark a session created by a desktop till's link to its online shop. Desktop
-- till sessions are exempt from the browser idle window (the PC can be off for
-- days) while keeping the absolute refresh expiry, logout-all and password
-- change revocation. Null means an ordinary browser/native session.
ALTER TABLE user_sessions
  ADD COLUMN client_kind VARCHAR(32) NULL AFTER user_agent;
