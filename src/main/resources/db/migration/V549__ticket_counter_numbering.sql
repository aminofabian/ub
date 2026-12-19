-- F-10: ticket numbering now uses serving_ticket_counters under PESSIMISTIC_WRITE.
-- Make the existing singleton safe before the application starts using it:
-- its next_number must be at least one above the highest ticket already issued.

UPDATE serving_ticket_counters c
   JOIN (SELECT COALESCE(MAX(ticket_number), 1000) + 1 AS candidate FROM serving_tickets) t
    SET c.next_number = GREATEST(c.next_number, t.candidate)
  WHERE c.id = 'default';

INSERT IGNORE INTO serving_ticket_counters (id, next_number)
SELECT 'default', COALESCE(MAX(ticket_number), 1000) + 1
  FROM serving_tickets
 WHERE NOT EXISTS (SELECT 1 FROM serving_ticket_counters WHERE id = 'default');
