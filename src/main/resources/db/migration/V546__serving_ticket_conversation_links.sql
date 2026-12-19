-- F-07: serving_tickets already stores conversation_id and contact_message_id but
-- had no foreign keys. Guard existing links, then add nullable SET NULL FKs.

CREATE TEMPORARY TABLE f07_serving_ticket_links_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f07_serving_ticket_links_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f07_serving_ticket_links_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows
    FROM serving_tickets t
    LEFT JOIN support_conversations c ON c.id = t.conversation_id
   WHERE t.conversation_id IS NOT NULL AND c.id IS NULL
  UNION ALL
  SELECT COUNT(*)
    FROM serving_tickets t
    LEFT JOIN contact_messages m ON m.id = t.contact_message_id
   WHERE t.contact_message_id IS NOT NULL AND m.id IS NULL
) bad;

DROP TEMPORARY TABLE f07_serving_ticket_links_guard;

ALTER TABLE serving_tickets
  ADD KEY idx_f07_serving_tickets_conversation (conversation_id),
  ADD KEY idx_f07_serving_tickets_contact_message (contact_message_id),
  ADD CONSTRAINT fk_f07_serving_ticket_conversation FOREIGN KEY (conversation_id)
      REFERENCES support_conversations (id) ON DELETE SET NULL,
  ADD CONSTRAINT fk_f07_serving_ticket_contact_message FOREIGN KEY (contact_message_id)
      REFERENCES contact_messages (id) ON DELETE SET NULL;
