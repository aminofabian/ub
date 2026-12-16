-- A store-room take-out or put-in sent from an offline phone is retried until it
-- is acknowledged. The client keeps the same key for that attempt, so a retry
-- after a lost answer returns the movement it already made instead of moving
-- stock a second time.
--
-- NULL is allowed for older rows and for callers that do not send a key; the
-- unique index ignores NULLs.

ALTER TABLE store_room_movements
  ADD COLUMN idempotency_key VARCHAR(80) NULL AFTER id,
  ADD UNIQUE INDEX uq_srm_business_idempotency (business_id, idempotency_key);
