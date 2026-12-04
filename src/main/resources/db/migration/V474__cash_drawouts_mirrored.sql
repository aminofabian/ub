-- Desktop sync: cash drawouts copied from the other side (a till shift's
-- drawouts on the cloud, an online shift's drawouts on a till) are display
-- copies. Approve / reject / void / expense actions refuse them. See ADR 0072.
ALTER TABLE cash_drawouts
  ADD COLUMN mirrored BOOLEAN NOT NULL DEFAULT FALSE;
