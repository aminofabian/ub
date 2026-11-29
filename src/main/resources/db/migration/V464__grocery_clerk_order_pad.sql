-- The counter may use the shop's order pad: see what is on it and add what has run out.
-- V199 gave these two permissions to the cashier and the stock manager; the grocery clerk
-- (shown as "department head") notices an empty shelf as often as either and was left out.
-- Marking a line as ordered (order_pad.manage) stays with the owner, admin and manager.
--
-- Additive and safe to run twice: a grant that is already there is skipped.
-- To take it back, delete these rows from role_permissions in a later migration.

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id
FROM roles r
CROSS JOIN permissions p
WHERE p.permission_key IN ('order_pad.write', 'order_pad.read')
  AND r.role_key = 'grocery_clerk'
  AND NOT EXISTS (
    SELECT 1 FROM role_permissions rp
    WHERE rp.role_id = r.id AND rp.permission_id = p.id
  );
