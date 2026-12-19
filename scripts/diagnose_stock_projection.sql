-- F-04 read-only diagnostic. The scheduled StockProjectionService repairs only the
-- first query automatically (items.current_stock from active inventory batches).
-- Do not use this script to mass-edit stock.

-- 1. Items whose business-wide current_stock differs from active-batch quantity.
SELECT i.business_id, i.id AS item_id, i.sku, i.name,
       i.current_stock AS stored_current_stock,
       COALESCE(b.qty, 0) AS active_batch_qty,
       i.current_stock - COALESCE(b.qty, 0) AS projection_drift
  FROM items i
  LEFT JOIN (
        SELECT ib.business_id, ib.item_id, SUM(ib.quantity_remaining) AS qty
          FROM inventory_batches ib
         WHERE ib.status = 'active'
           AND (ib.supply_batch_id IS NULL OR ib.supply_batch_id NOT IN (
                 SELECT sb.id FROM supply_batches sb WHERE sb.status = 'closed'))
         GROUP BY ib.business_id, ib.item_id
  ) b ON b.business_id = i.business_id AND b.item_id = i.id
 WHERE i.current_stock <> COALESCE(b.qty, 0)
 ORDER BY i.business_id, i.id
 LIMIT 500;

-- 2. Review only: the stock-movement ledger total differs from active-batch total.
-- These are distinct responsibilities (ledger history vs allocation guard); a
-- non-zero row here is an incident candidate, not something to overwrite.
SELECT i.business_id, i.id AS item_id, i.sku, i.name,
       COALESCE(m.qty, 0) AS ledger_quantity,
       COALESCE(b.qty, 0) AS active_batch_qty,
       COALESCE(m.qty, 0) - COALESCE(b.qty, 0) AS ledger_batch_drift
  FROM items i
  LEFT JOIN (
        SELECT ib.business_id, ib.item_id, SUM(ib.quantity_remaining) AS qty
          FROM inventory_batches ib
         WHERE ib.status = 'active'
           AND (ib.supply_batch_id IS NULL OR ib.supply_batch_id NOT IN (
                 SELECT sb.id FROM supply_batches sb WHERE sb.status = 'closed'))
         GROUP BY ib.business_id, ib.item_id
  ) b ON b.business_id = i.business_id AND b.item_id = i.id
  LEFT JOIN (
        SELECT sm.business_id, sm.item_id, SUM(sm.quantity_delta) AS qty
          FROM stock_movements sm
         GROUP BY sm.business_id, sm.item_id
  ) m ON m.business_id = i.business_id AND m.item_id = i.id
 WHERE COALESCE(m.qty, 0) <> COALESCE(b.qty, 0)
 ORDER BY i.business_id, i.id
 LIMIT 500;
