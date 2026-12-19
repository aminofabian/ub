-- F-01p (contract): finish tenant scope on identity tokens and department rows.
--
-- Bounded backfill from users, guard business/user/item-type ownership, add the
-- missing item_types(business_id,id) key, and make the existing user and
-- item-type FKs tenant-aware. Token delete rules are preserved.

CREATE PROCEDURE f01p_backfill_identity_children_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE email_verification_tokens
           SET business_id = (SELECT u.business_id FROM users u WHERE u.id = email_verification_tokens.user_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE password_reset_tokens
           SET business_id = (SELECT u.business_id FROM users u WHERE u.id = password_reset_tokens.user_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE user_item_types
           SET business_id = (SELECT u.business_id FROM users u WHERE u.id = user_item_types.user_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01p_backfill_identity_children_business_id();
DROP PROCEDURE f01p_backfill_identity_children_business_id;

CREATE TEMPORARY TABLE f01p_identity_children_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01p_identity_children_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01p_identity_children_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM email_verification_tokens x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM email_verification_tokens x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM email_verification_tokens x JOIN users u ON u.id = x.user_id
   WHERE NOT (x.business_id <=> u.business_id)
  UNION ALL
  SELECT COUNT(*) FROM password_reset_tokens x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM password_reset_tokens x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM password_reset_tokens x JOIN users u ON u.id = x.user_id
   WHERE NOT (x.business_id <=> u.business_id)
  UNION ALL
  SELECT COUNT(*) FROM user_item_types x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM user_item_types x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM user_item_types x JOIN users u ON u.id = x.user_id
   WHERE NOT (x.business_id <=> u.business_id)
  UNION ALL
  SELECT COUNT(*) FROM user_item_types x JOIN item_types it ON it.id = x.item_type_id
   WHERE NOT (x.business_id <=> it.business_id)
) bad;

DROP TEMPORARY TABLE f01p_identity_children_guard;

ALTER TABLE item_types
  ADD UNIQUE KEY uq_f01p_item_types_bizid (business_id, id);

ALTER TABLE email_verification_tokens
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_evt_business_user (business_id, user_id),
  DROP FOREIGN KEY fk_email_verif_user,
  ADD CONSTRAINT fk_evt_user_tnt FOREIGN KEY (business_id, user_id)
      REFERENCES users (business_id, id) ON DELETE CASCADE,
  ADD CONSTRAINT fk_evt_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE password_reset_tokens
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_prt_business_user (business_id, user_id),
  DROP FOREIGN KEY fk_pwd_reset_user,
  ADD CONSTRAINT fk_prt_user_tnt FOREIGN KEY (business_id, user_id)
      REFERENCES users (business_id, id) ON DELETE RESTRICT,
  ADD CONSTRAINT fk_prt_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE user_item_types
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_uit_business_user (business_id, user_id),
  ADD KEY idx_uit_business_item_type (business_id, item_type_id),
  DROP FOREIGN KEY fk_uit_item_type,
  ADD CONSTRAINT fk_uit_item_type_tnt FOREIGN KEY (business_id, item_type_id)
      REFERENCES item_types (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_uit_user,
  ADD CONSTRAINT fk_uit_user_tnt FOREIGN KEY (business_id, user_id)
      REFERENCES users (business_id, id) ON DELETE CASCADE,
  ADD CONSTRAINT fk_uit_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);
