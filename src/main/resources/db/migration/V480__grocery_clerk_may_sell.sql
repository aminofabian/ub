-- A grocery clerk could only forward a bill. The counter now also takes payment
-- (cash or an M-Pesa code) and records the sale, the same pay path the cashier uses.
-- Opening a shift is required when the shop still uses shifts, so the clerk can open one.
-- Closing the shift stays with the cashier, owner and manager.
--
-- Additive and safe to run twice: a grant that is already there is skipped.

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id
FROM roles r
CROSS JOIN permissions p
WHERE p.permission_key IN (
    'grocery.invoices.pay',
    'shifts.open',
    'shifts.read'
  )
  AND r.role_key = 'grocery_clerk'
  AND NOT EXISTS (
    SELECT 1 FROM role_permissions rp
    WHERE rp.role_id = r.id AND rp.permission_id = p.id
  );
