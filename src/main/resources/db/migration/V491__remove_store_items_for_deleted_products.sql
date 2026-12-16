-- A store-room row mirrors a catalogue product. When the product is soft-deleted,
-- its register row must not linger and open a product that is gone.
-- Movement history is kept: store_room_movements.store_item_id is ON DELETE SET NULL.
DELETE si
FROM store_items si
JOIN items i ON i.id = si.item_id
WHERE i.deleted_at IS NOT NULL;
