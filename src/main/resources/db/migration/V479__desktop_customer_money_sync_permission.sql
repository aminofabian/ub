-- Who may move customer money between a Kiosk Desktop PC and the online shop (ADR 0078 §2, §3).
-- The customer-movement and cut-over endpoints under /api/v1/desktop/sync/customer-movements add to
-- tabs, store credit and points without journals, so a signed-in user of the shop is not enough: the
-- PC must be connected by someone holding this permission. Owners and admins get it; a shop can grant
-- it to another role.
INSERT INTO permissions (id, permission_key, description)
SELECT '7c3e9a51-0b2d-4f6e-8a47-d1e5f0a90479', 'desktop.sync.customer_money',
       'Let Kiosk Desktop sync customer tabs, store credit and points with the online shop.'
WHERE NOT EXISTS (SELECT 1 FROM permissions WHERE permission_key = 'desktop.sync.customer_money');

-- System roles and every business's own copy of them (same role_key).
INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id
  FROM roles r
 CROSS JOIN permissions p
 WHERE p.permission_key = 'desktop.sync.customer_money'
   AND r.role_key IN ('owner', 'admin')
   AND NOT EXISTS (
     SELECT 1 FROM role_permissions rp
      WHERE rp.role_id = r.id AND rp.permission_id = p.id
   );
