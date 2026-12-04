-- Desktop sync: on the cloud, a shift uploaded by a Kiosk Desktop till is a
-- copy the till owns. Selling into it, closing it, moving it to a web till,
-- handing it over and editing its float are refused online; an online shift
-- may be opened beside it. Tills keep marking their copies of online shifts
-- with status open_remote (ADR 0072). See ADR 0077 (S4).
--
-- No backfill: the cloud sets the flag on every upload, and a till re-sends
-- an open shift with each sale, so open till shifts are marked on their next
-- upload. Closed ones can't be sold into, closed or moved anyway.
ALTER TABLE shifts
  ADD COLUMN mirrored BOOLEAN NOT NULL DEFAULT FALSE;
