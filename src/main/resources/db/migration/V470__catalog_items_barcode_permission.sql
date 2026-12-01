-- Lets till staff set or clear a product's barcode from a turned-over till card, without the wider
-- catalog.items.write (prices, names, deletes). Used only by PUT /api/v1/items/{id}/barcode. See ADR 0066.
INSERT INTO permissions (id, permission_key, description)
SELECT '5b0c7a3e-2f41-4d6b-9c2e-8a1f4e7d0470', 'catalog.items.barcode',
       'Set or clear a product''s barcode from the till.'
WHERE NOT EXISTS (SELECT 1 FROM permissions WHERE permission_key = 'catalog.items.barcode');

-- System roles and every business's own copy of them (same role_key).
INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id
  FROM roles r
 CROSS JOIN permissions p
 WHERE p.permission_key = 'catalog.items.barcode'
   AND r.role_key IN ('owner', 'admin', 'manager', 'cashier', 'butcher_cashier')
   AND NOT EXISTS (
     SELECT 1 FROM role_permissions rp
      WHERE rp.role_id = r.id AND rp.permission_id = p.id
   );
