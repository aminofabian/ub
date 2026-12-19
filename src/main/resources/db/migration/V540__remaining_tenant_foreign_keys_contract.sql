-- F-01w (contract): close the remaining safe tenant-to-tenant FK gaps.
-- 52 FK groups whose child and parent both have non-null business_id are
-- converted to tenant-aware composite FKs. Five ON DELETE SET NULL FKs and
-- all nullable-parent/global relationships remain explicit scope exceptions.
--
-- Guard all existing references before any DDL. A cross-tenant reference or
-- an orphan child business aborts with error 4025.

CREATE TEMPORARY TABLE f01w_remaining_tenant_fk_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01w_remaining_tenant_fk_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01w_remaining_tenant_fk_guard (offending_rows)
SELECT COALESCE(SUM(x.bad_rows), 0) FROM (
  SELECT COUNT(*) AS bad_rows FROM api_keys c JOIN users p ON p.`id` = c.`user_id` WHERE c.`user_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM cash_drawer_opens c JOIN users p ON p.`id` = c.`performed_by` WHERE c.`performed_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM domain_offer_orders c JOIN domains p ON p.`id` = c.`domain_mapping_id` WHERE c.`domain_mapping_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM domain_orders c JOIN domains p ON p.`id` = c.`domain_mapping_id` WHERE c.`domain_mapping_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM drawout_approval_thresholds c JOIN users p ON p.`id` = c.`updated_by` WHERE c.`updated_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM expense_schedules c JOIN users p ON p.`id` = c.`created_by` WHERE c.`created_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM expenses c JOIN users p ON p.`id` = c.`created_by` WHERE c.`created_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM grocery_draft_lines c JOIN grocery_drafts p ON p.`id` = c.`draft_id` WHERE c.`draft_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM grocery_drafts c JOIN users p ON p.`id` = c.`created_by` WHERE c.`created_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM grocery_drafts c JOIN grocery_invoices p ON p.`id` = c.`invoice_id` WHERE c.`invoice_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM grocery_invoices c JOIN users p ON p.`id` = c.`cancelled_by` WHERE c.`cancelled_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM grocery_invoices c JOIN users p ON p.`id` = c.`created_by` WHERE c.`created_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM grocery_invoices c JOIN users p ON p.`id` = c.`locked_by` WHERE c.`locked_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM grocery_invoices c JOIN users p ON p.`id` = c.`paid_by` WHERE c.`paid_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM items c JOIN aisles p ON p.`id` = c.`aisle_id` WHERE c.`aisle_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM items c JOIN item_types p ON p.`id` = c.`item_type_id` WHERE c.`item_type_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM kiosk_pay_ledger_entries c JOIN kiosk_pay_accounts p ON p.`id` = c.`account_id` WHERE c.`account_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM kiosk_pay_withdrawals c JOIN kiosk_pay_accounts p ON p.`id` = c.`account_id` WHERE c.`account_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM marketplace_escrow_holds c JOIN kiosk_pay_accounts p ON p.`id` = c.`kiosk_pay_account_id` WHERE c.`kiosk_pay_account_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM marketplace_escrow_holds c JOIN suppliers p ON p.`id` = c.`supplier_id` WHERE c.`supplier_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM merchant_onboarding_enrollment c JOIN users p ON p.`id` = c.`owner_user_id` WHERE c.`owner_user_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM order_pad_items c JOIN users p ON p.`id` = c.`created_by` WHERE c.`created_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM order_pad_items c JOIN users p ON p.`id` = c.`ordered_by` WHERE c.`ordered_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM payslips c JOIN users p ON p.`id` = c.`created_by` WHERE c.`created_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM platform_custody_settlements c JOIN payment_gateway_configs p ON p.`id` = c.`gateway_config_id` WHERE c.`gateway_config_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM platform_custody_settlements c JOIN gateway_stk_pushes p ON p.`id` = c.`stk_push_id` WHERE c.`stk_push_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM pos_drafts c JOIN users p ON p.`id` = c.`created_by` WHERE c.`created_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM recurring_drawout_items c JOIN users p ON p.`id` = c.`created_by` WHERE c.`created_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM refunds c JOIN users p ON p.`id` = c.`refunded_by` WHERE c.`refunded_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM restock_suggestions c JOIN restock_runs p ON p.`id` = c.`run_id` WHERE c.`run_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM salaries c JOIN users p ON p.`id` = c.`created_by` WHERE c.`created_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM salary_advances c JOIN users p ON p.`id` = c.`created_by` WHERE c.`created_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM sales c JOIN users p ON p.`id` = c.`sold_by` WHERE c.`sold_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM sales c JOIN users p ON p.`id` = c.`voided_by` WHERE c.`voided_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM shift_handovers c JOIN users p ON p.`id` = c.`from_user_id` WHERE c.`from_user_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM shift_handovers c JOIN users p ON p.`id` = c.`to_user_id` WHERE c.`to_user_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM shifts c JOIN users p ON p.`id` = c.`closed_by` WHERE c.`closed_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM shifts c JOIN users p ON p.`id` = c.`opened_by` WHERE c.`opened_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM staff_cv_profiles c JOIN users p ON p.`id` = c.`user_id` WHERE c.`user_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM staff_phone_requests c JOIN users p ON p.`id` = c.`resolved_by` WHERE c.`resolved_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM staff_phone_requests c JOIN users p ON p.`id` = c.`user_id` WHERE c.`user_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM staff_profiles c JOIN users p ON p.`id` = c.`user_id` WHERE c.`user_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM staff_references c JOIN users p ON p.`id` = c.`referee_user_id` WHERE c.`referee_user_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM staff_references c JOIN users p ON p.`id` = c.`user_id` WHERE c.`user_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM stock_adjustment_requests c JOIN stock_take_lines p ON p.`id` = c.`stock_take_line_id` WHERE c.`stock_take_line_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM stock_take_restock_items c JOIN stock_take_lines p ON p.`id` = c.`stock_take_line_id` WHERE c.`stock_take_line_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM stock_take_restock_items c JOIN stock_take_sessions p ON p.`id` = c.`stock_take_session_id` WHERE c.`stock_take_session_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM till_access_requests c JOIN users p ON p.`id` = c.`resolved_by` WHERE c.`resolved_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM till_access_requests c JOIN users p ON p.`id` = c.`requested_by_user_id` WHERE c.`requested_by_user_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM till_devices c JOIN users p ON p.`id` = c.`registered_by` WHERE c.`registered_by` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM user_sessions c JOIN user_sessions p ON p.`id` = c.`rotated_to` WHERE c.`rotated_to` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) AS bad_rows FROM user_sessions c JOIN users p ON p.`id` = c.`user_id` WHERE c.`user_id` IS NOT NULL AND NOT (c.business_id <=> p.business_id)
) x;

DROP TEMPORARY TABLE f01w_remaining_tenant_fk_guard;

-- Drop old id-only FKs and the few FKs that use a column whose type must align.
ALTER TABLE `api_keys` DROP FOREIGN KEY `fk_api_keys_user`;
ALTER TABLE `cash_drawer_opens` DROP FOREIGN KEY `fk_cdo_performed_by`;
ALTER TABLE `domain_offer_orders` DROP FOREIGN KEY `fk_domain_offer_mapping`;
ALTER TABLE `domain_orders` DROP FOREIGN KEY `fk_domain_orders_mapping`;
ALTER TABLE `drawout_approval_thresholds` DROP FOREIGN KEY `fk_drawout_approval_thresholds_updated_by`;
ALTER TABLE `expense_schedules` DROP FOREIGN KEY `fk_expense_sched_created_by`;
ALTER TABLE `expenses` DROP FOREIGN KEY `fk_expenses_created_by`;
ALTER TABLE `grocery_draft_lines` DROP FOREIGN KEY `fk_gdl_draft`;
ALTER TABLE `grocery_drafts` DROP FOREIGN KEY `fk_gd_created_by`;
ALTER TABLE `grocery_drafts` DROP FOREIGN KEY `fk_gd_invoice`;
ALTER TABLE `grocery_invoices` DROP FOREIGN KEY `fk_gi_cancelled_by`;
ALTER TABLE `grocery_invoices` DROP FOREIGN KEY `fk_gi_created_by`;
ALTER TABLE `grocery_invoices` DROP FOREIGN KEY `fk_gi_locked_by`;
ALTER TABLE `grocery_invoices` DROP FOREIGN KEY `fk_gi_paid_by`;
ALTER TABLE `items` DROP FOREIGN KEY `fk_items_aisle`;
ALTER TABLE `items` DROP FOREIGN KEY `fk_items_item_type`;
ALTER TABLE `kiosk_pay_ledger_entries` DROP FOREIGN KEY `fk_kple_account`;
ALTER TABLE `kiosk_pay_withdrawals` DROP FOREIGN KEY `fk_kpw_account`;
ALTER TABLE `marketplace_escrow_holds` DROP FOREIGN KEY `fk_meh_kpa`;
ALTER TABLE `marketplace_escrow_holds` DROP FOREIGN KEY `fk_meh_supplier`;
ALTER TABLE `merchant_onboarding_enrollment` DROP FOREIGN KEY `fk_moe_owner`;
ALTER TABLE `order_pad_items` DROP FOREIGN KEY `fk_opi_created_by`;
ALTER TABLE `order_pad_items` DROP FOREIGN KEY `fk_opi_ordered_by`;
ALTER TABLE `payslips` DROP FOREIGN KEY `fk_payslips_created_by`;
ALTER TABLE `platform_custody_settlements` DROP FOREIGN KEY `fk_pcs_config`;
ALTER TABLE `platform_custody_settlements` DROP FOREIGN KEY `fk_pcs_stk`;
ALTER TABLE `pos_drafts` DROP FOREIGN KEY `fk_pd_created_by`;
ALTER TABLE `recurring_drawout_items` DROP FOREIGN KEY `fk_recurring_drawout_items_created_by`;
ALTER TABLE `refunds` DROP FOREIGN KEY `fk_refunds_user`;
ALTER TABLE `restock_suggestions` DROP FOREIGN KEY `fk_restock_sugg_run`;
ALTER TABLE `salaries` DROP FOREIGN KEY `fk_salaries_created_by`;
ALTER TABLE `salary_advances` DROP FOREIGN KEY `fk_salary_advances_created_by`;
ALTER TABLE `sales` DROP FOREIGN KEY `fk_sales_sold_by`;
ALTER TABLE `sales` DROP FOREIGN KEY `fk_sales_voided_by`;
ALTER TABLE `shift_handovers` DROP FOREIGN KEY `fk_shift_handovers_from`;
ALTER TABLE `shift_handovers` DROP FOREIGN KEY `fk_shift_handovers_to`;
ALTER TABLE `shifts` DROP FOREIGN KEY `fk_shifts_closed_by`;
ALTER TABLE `shifts` DROP FOREIGN KEY `fk_shifts_opened_by`;
ALTER TABLE `staff_cv_profiles` DROP FOREIGN KEY `fk_staff_cv_user`;
ALTER TABLE `staff_phone_requests` DROP FOREIGN KEY `fk_staff_phone_req_resolver`;
ALTER TABLE `staff_phone_requests` DROP FOREIGN KEY `fk_staff_phone_req_user`;
ALTER TABLE `staff_profiles` DROP FOREIGN KEY `fk_staff_profiles_user`;
ALTER TABLE `staff_references` DROP FOREIGN KEY `fk_staff_refs_referee`;
ALTER TABLE `staff_references` DROP FOREIGN KEY `fk_staff_refs_user`;
ALTER TABLE `stock_adjustment_requests` DROP FOREIGN KEY `fk_sar_line`;
ALTER TABLE `stock_take_restock_items` DROP FOREIGN KEY `fk_restock_line`;
ALTER TABLE `stock_take_restock_items` DROP FOREIGN KEY `fk_restock_session`;
ALTER TABLE `till_access_requests` DROP FOREIGN KEY `fk_till_access_resolver`;
ALTER TABLE `till_access_requests` DROP FOREIGN KEY `fk_till_access_user`;
ALTER TABLE `till_devices` DROP FOREIGN KEY `fk_till_devices_user`;
ALTER TABLE `user_sessions` DROP FOREIGN KEY `fk_user_sessions_rotated`;
ALTER TABLE `user_sessions` DROP FOREIGN KEY `fk_user_sessions_user`;
ALTER TABLE `shift_handovers` DROP FOREIGN KEY `fk_shift_handovers_business`;
ALTER TABLE `shift_handovers` DROP FOREIGN KEY `fk_tnt_096_fk_shift_handovers_shift`;
ALTER TABLE `staff_cv_profiles` DROP FOREIGN KEY `fk_staff_cv_business`;
ALTER TABLE `staff_phone_requests` DROP FOREIGN KEY `fk_staff_phone_req_business`;
ALTER TABLE `staff_references` DROP FOREIGN KEY `fk_staff_refs_business`;

-- Align legacy VARCHAR keys (the referenced id and, where needed, business_id) to CHAR(36).
ALTER TABLE `shift_handovers` MODIFY COLUMN `from_user_id` CHAR(36) NOT NULL;
ALTER TABLE `shift_handovers` MODIFY COLUMN `to_user_id` CHAR(36) NOT NULL;
ALTER TABLE `staff_cv_profiles` MODIFY COLUMN `user_id` CHAR(36) NOT NULL;
ALTER TABLE `staff_phone_requests` MODIFY COLUMN `resolved_by` CHAR(36) NULL;
ALTER TABLE `staff_phone_requests` MODIFY COLUMN `user_id` CHAR(36) NOT NULL;
ALTER TABLE `staff_references` MODIFY COLUMN `referee_user_id` CHAR(36) NOT NULL;
ALTER TABLE `staff_references` MODIFY COLUMN `user_id` CHAR(36) NOT NULL;
ALTER TABLE `stock_take_restock_items` MODIFY COLUMN `stock_take_line_id` CHAR(36) NOT NULL;
ALTER TABLE `stock_take_restock_items` MODIFY COLUMN `stock_take_session_id` CHAR(36) NOT NULL;
ALTER TABLE `shift_handovers` MODIFY COLUMN business_id CHAR(36) NOT NULL;
ALTER TABLE `staff_cv_profiles` MODIFY COLUMN business_id CHAR(36) NOT NULL;
ALTER TABLE `staff_phone_requests` MODIFY COLUMN business_id CHAR(36) NOT NULL;
ALTER TABLE `staff_references` MODIFY COLUMN business_id CHAR(36) NOT NULL;

-- Restore the pre-existing constraints that used those normalized columns.
ALTER TABLE `shift_handovers` ADD CONSTRAINT `fk_shift_handovers_business` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);
ALTER TABLE `shift_handovers` ADD CONSTRAINT `fk_tnt_096_fk_shift_handovers_shift` FOREIGN KEY (`business_id`, `shift_id`) REFERENCES `shifts` (`business_id`, `id`);
ALTER TABLE `staff_cv_profiles` ADD CONSTRAINT `fk_staff_cv_business` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);
ALTER TABLE `staff_phone_requests` ADD CONSTRAINT `fk_staff_phone_req_business` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);
ALTER TABLE `staff_references` ADD CONSTRAINT `fk_staff_refs_business` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- Parent composite keys needed by the new FKs (id is already PK).
ALTER TABLE `aisles` ADD UNIQUE KEY `uq_f01w_aisles_bizid` (business_id, id);
ALTER TABLE `domains` ADD UNIQUE KEY `uq_f01w_domains_bizid` (business_id, id);
ALTER TABLE `gateway_stk_pushes` ADD UNIQUE KEY `uq_f01w_gateway_stk_pushes_bizid` (business_id, id);
ALTER TABLE `kiosk_pay_accounts` ADD UNIQUE KEY `uq_f01w_kiosk_pay_accounts_bizid` (business_id, id);
ALTER TABLE `payment_gateway_configs` ADD UNIQUE KEY `uq_f01w_payment_gateway_configs_bizid` (business_id, id);
ALTER TABLE `restock_runs` ADD UNIQUE KEY `uq_f01w_restock_runs_bizid` (business_id, id);
ALTER TABLE `user_sessions` ADD UNIQUE KEY `uq_f01w_user_sessions_bizid` (business_id, id);

-- Child-side covering indexes where no (business_id, column) left-prefix existed.
ALTER TABLE `api_keys` ADD KEY `idx_f01w_01` (business_id, `user_id`);
ALTER TABLE `cash_drawer_opens` ADD KEY `idx_f01w_02` (business_id, `performed_by`);
ALTER TABLE `domain_offer_orders` ADD KEY `idx_f01w_03` (business_id, `domain_mapping_id`);
ALTER TABLE `domain_orders` ADD KEY `idx_f01w_04` (business_id, `domain_mapping_id`);
ALTER TABLE `drawout_approval_thresholds` ADD KEY `idx_f01w_05` (business_id, `updated_by`);
ALTER TABLE `expense_schedules` ADD KEY `idx_f01w_06` (business_id, `created_by`);
ALTER TABLE `expenses` ADD KEY `idx_f01w_07` (business_id, `created_by`);
ALTER TABLE `grocery_draft_lines` ADD KEY `idx_f01w_08` (business_id, `draft_id`);
ALTER TABLE `grocery_drafts` ADD KEY `idx_f01w_10` (business_id, `invoice_id`);
ALTER TABLE `grocery_invoices` ADD KEY `idx_f01w_11` (business_id, `cancelled_by`);
ALTER TABLE `grocery_invoices` ADD KEY `idx_f01w_12` (business_id, `created_by`);
ALTER TABLE `grocery_invoices` ADD KEY `idx_f01w_13` (business_id, `locked_by`);
ALTER TABLE `grocery_invoices` ADD KEY `idx_f01w_14` (business_id, `paid_by`);
ALTER TABLE `items` ADD KEY `idx_f01w_15` (business_id, `aisle_id`);
ALTER TABLE `items` ADD KEY `idx_f01w_16` (business_id, `item_type_id`);
ALTER TABLE `kiosk_pay_ledger_entries` ADD KEY `idx_f01w_17` (business_id, `account_id`);
ALTER TABLE `kiosk_pay_withdrawals` ADD KEY `idx_f01w_18` (business_id, `account_id`);
ALTER TABLE `marketplace_escrow_holds` ADD KEY `idx_f01w_19` (business_id, `kiosk_pay_account_id`);
ALTER TABLE `marketplace_escrow_holds` ADD KEY `idx_f01w_20` (business_id, `supplier_id`);
ALTER TABLE `merchant_onboarding_enrollment` ADD KEY `idx_f01w_21` (business_id, `owner_user_id`);
ALTER TABLE `order_pad_items` ADD KEY `idx_f01w_23` (business_id, `ordered_by`);
ALTER TABLE `payslips` ADD KEY `idx_f01w_24` (business_id, `created_by`);
ALTER TABLE `platform_custody_settlements` ADD KEY `idx_f01w_25` (business_id, `gateway_config_id`);
ALTER TABLE `platform_custody_settlements` ADD KEY `idx_f01w_26` (business_id, `stk_push_id`);
ALTER TABLE `recurring_drawout_items` ADD KEY `idx_f01w_28` (business_id, `created_by`);
ALTER TABLE `refunds` ADD KEY `idx_f01w_29` (business_id, `refunded_by`);
ALTER TABLE `restock_suggestions` ADD KEY `idx_f01w_30` (business_id, `run_id`);
ALTER TABLE `salaries` ADD KEY `idx_f01w_31` (business_id, `created_by`);
ALTER TABLE `salary_advances` ADD KEY `idx_f01w_32` (business_id, `created_by`);
ALTER TABLE `sales` ADD KEY `idx_f01w_33` (business_id, `sold_by`);
ALTER TABLE `sales` ADD KEY `idx_f01w_34` (business_id, `voided_by`);
ALTER TABLE `shift_handovers` ADD KEY `idx_f01w_35` (business_id, `from_user_id`);
ALTER TABLE `shift_handovers` ADD KEY `idx_f01w_36` (business_id, `to_user_id`);
ALTER TABLE `shifts` ADD KEY `idx_f01w_37` (business_id, `closed_by`);
ALTER TABLE `shifts` ADD KEY `idx_f01w_38` (business_id, `opened_by`);
ALTER TABLE `staff_phone_requests` ADD KEY `idx_f01w_40` (business_id, `resolved_by`);
ALTER TABLE `stock_adjustment_requests` ADD KEY `idx_f01w_45` (business_id, `stock_take_line_id`);
ALTER TABLE `stock_take_restock_items` ADD KEY `idx_f01w_46` (business_id, `stock_take_line_id`);
ALTER TABLE `stock_take_restock_items` ADD KEY `idx_f01w_47` (business_id, `stock_take_session_id`);
ALTER TABLE `till_access_requests` ADD KEY `idx_f01w_48` (business_id, `resolved_by`);
ALTER TABLE `till_access_requests` ADD KEY `idx_f01w_49` (business_id, `requested_by_user_id`);
ALTER TABLE `till_devices` ADD KEY `idx_f01w_50` (business_id, `registered_by`);
ALTER TABLE `user_sessions` ADD KEY `idx_f01w_51` (business_id, `rotated_to`);
ALTER TABLE `user_sessions` ADD KEY `idx_f01w_52` (business_id, `user_id`);

-- Recreate every FK with business_id in the key; preserve CASCADE rules.
ALTER TABLE `api_keys` ADD CONSTRAINT `fk_api_keys_user_tnt` FOREIGN KEY (business_id, `user_id`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `cash_drawer_opens` ADD CONSTRAINT `fk_cdo_performed_by_tnt` FOREIGN KEY (business_id, `performed_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `domain_offer_orders` ADD CONSTRAINT `fk_domain_offer_mapping_tnt` FOREIGN KEY (business_id, `domain_mapping_id`) REFERENCES `domains` (business_id, `id`);
ALTER TABLE `domain_orders` ADD CONSTRAINT `fk_domain_orders_mapping_tnt` FOREIGN KEY (business_id, `domain_mapping_id`) REFERENCES `domains` (business_id, `id`);
ALTER TABLE `drawout_approval_thresholds` ADD CONSTRAINT `fk_drawout_approval_thresholds_updated_by_tnt` FOREIGN KEY (business_id, `updated_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `expense_schedules` ADD CONSTRAINT `fk_expense_sched_created_by_tnt` FOREIGN KEY (business_id, `created_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `expenses` ADD CONSTRAINT `fk_expenses_created_by_tnt` FOREIGN KEY (business_id, `created_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `grocery_draft_lines` ADD CONSTRAINT `fk_gdl_draft_tnt` FOREIGN KEY (business_id, `draft_id`) REFERENCES `grocery_drafts` (business_id, `id`) ON DELETE CASCADE;
ALTER TABLE `grocery_drafts` ADD CONSTRAINT `fk_gd_created_by_tnt` FOREIGN KEY (business_id, `created_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `grocery_drafts` ADD CONSTRAINT `fk_gd_invoice_tnt` FOREIGN KEY (business_id, `invoice_id`) REFERENCES `grocery_invoices` (business_id, `id`);
ALTER TABLE `grocery_invoices` ADD CONSTRAINT `fk_gi_cancelled_by_tnt` FOREIGN KEY (business_id, `cancelled_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `grocery_invoices` ADD CONSTRAINT `fk_gi_created_by_tnt` FOREIGN KEY (business_id, `created_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `grocery_invoices` ADD CONSTRAINT `fk_gi_locked_by_tnt` FOREIGN KEY (business_id, `locked_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `grocery_invoices` ADD CONSTRAINT `fk_gi_paid_by_tnt` FOREIGN KEY (business_id, `paid_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `items` ADD CONSTRAINT `fk_items_aisle_tnt` FOREIGN KEY (business_id, `aisle_id`) REFERENCES `aisles` (business_id, `id`);
ALTER TABLE `items` ADD CONSTRAINT `fk_items_item_type_tnt` FOREIGN KEY (business_id, `item_type_id`) REFERENCES `item_types` (business_id, `id`);
ALTER TABLE `kiosk_pay_ledger_entries` ADD CONSTRAINT `fk_kple_account_tnt` FOREIGN KEY (business_id, `account_id`) REFERENCES `kiosk_pay_accounts` (business_id, `id`);
ALTER TABLE `kiosk_pay_withdrawals` ADD CONSTRAINT `fk_kpw_account_tnt` FOREIGN KEY (business_id, `account_id`) REFERENCES `kiosk_pay_accounts` (business_id, `id`);
ALTER TABLE `marketplace_escrow_holds` ADD CONSTRAINT `fk_meh_kpa_tnt` FOREIGN KEY (business_id, `kiosk_pay_account_id`) REFERENCES `kiosk_pay_accounts` (business_id, `id`);
ALTER TABLE `marketplace_escrow_holds` ADD CONSTRAINT `fk_meh_supplier_tnt` FOREIGN KEY (business_id, `supplier_id`) REFERENCES `suppliers` (business_id, `id`);
ALTER TABLE `merchant_onboarding_enrollment` ADD CONSTRAINT `fk_moe_owner_tnt` FOREIGN KEY (business_id, `owner_user_id`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `order_pad_items` ADD CONSTRAINT `fk_opi_created_by_tnt` FOREIGN KEY (business_id, `created_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `order_pad_items` ADD CONSTRAINT `fk_opi_ordered_by_tnt` FOREIGN KEY (business_id, `ordered_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `payslips` ADD CONSTRAINT `fk_payslips_created_by_tnt` FOREIGN KEY (business_id, `created_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `platform_custody_settlements` ADD CONSTRAINT `fk_pcs_config_tnt` FOREIGN KEY (business_id, `gateway_config_id`) REFERENCES `payment_gateway_configs` (business_id, `id`);
ALTER TABLE `platform_custody_settlements` ADD CONSTRAINT `fk_pcs_stk_tnt` FOREIGN KEY (business_id, `stk_push_id`) REFERENCES `gateway_stk_pushes` (business_id, `id`);
ALTER TABLE `pos_drafts` ADD CONSTRAINT `fk_pd_created_by_tnt` FOREIGN KEY (business_id, `created_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `recurring_drawout_items` ADD CONSTRAINT `fk_recurring_drawout_items_created_by_tnt` FOREIGN KEY (business_id, `created_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `refunds` ADD CONSTRAINT `fk_refunds_user_tnt` FOREIGN KEY (business_id, `refunded_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `restock_suggestions` ADD CONSTRAINT `fk_restock_sugg_run_tnt` FOREIGN KEY (business_id, `run_id`) REFERENCES `restock_runs` (business_id, `id`) ON DELETE CASCADE;
ALTER TABLE `salaries` ADD CONSTRAINT `fk_salaries_created_by_tnt` FOREIGN KEY (business_id, `created_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `salary_advances` ADD CONSTRAINT `fk_salary_advances_created_by_tnt` FOREIGN KEY (business_id, `created_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `sales` ADD CONSTRAINT `fk_sales_sold_by_tnt` FOREIGN KEY (business_id, `sold_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `sales` ADD CONSTRAINT `fk_sales_voided_by_tnt` FOREIGN KEY (business_id, `voided_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `shift_handovers` ADD CONSTRAINT `fk_shift_handovers_from_tnt` FOREIGN KEY (business_id, `from_user_id`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `shift_handovers` ADD CONSTRAINT `fk_shift_handovers_to_tnt` FOREIGN KEY (business_id, `to_user_id`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `shifts` ADD CONSTRAINT `fk_shifts_closed_by_tnt` FOREIGN KEY (business_id, `closed_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `shifts` ADD CONSTRAINT `fk_shifts_opened_by_tnt` FOREIGN KEY (business_id, `opened_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `staff_cv_profiles` ADD CONSTRAINT `fk_staff_cv_user_tnt` FOREIGN KEY (business_id, `user_id`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `staff_phone_requests` ADD CONSTRAINT `fk_staff_phone_req_resolver_tnt` FOREIGN KEY (business_id, `resolved_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `staff_phone_requests` ADD CONSTRAINT `fk_staff_phone_req_user_tnt` FOREIGN KEY (business_id, `user_id`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `staff_profiles` ADD CONSTRAINT `fk_staff_profiles_user_tnt` FOREIGN KEY (business_id, `user_id`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `staff_references` ADD CONSTRAINT `fk_staff_refs_referee_tnt` FOREIGN KEY (business_id, `referee_user_id`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `staff_references` ADD CONSTRAINT `fk_staff_refs_user_tnt` FOREIGN KEY (business_id, `user_id`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `stock_adjustment_requests` ADD CONSTRAINT `fk_sar_line_tnt` FOREIGN KEY (business_id, `stock_take_line_id`) REFERENCES `stock_take_lines` (business_id, `id`) ON DELETE CASCADE;
ALTER TABLE `stock_take_restock_items` ADD CONSTRAINT `fk_restock_line_tnt` FOREIGN KEY (business_id, `stock_take_line_id`) REFERENCES `stock_take_lines` (business_id, `id`);
ALTER TABLE `stock_take_restock_items` ADD CONSTRAINT `fk_restock_session_tnt` FOREIGN KEY (business_id, `stock_take_session_id`) REFERENCES `stock_take_sessions` (business_id, `id`);
ALTER TABLE `till_access_requests` ADD CONSTRAINT `fk_till_access_resolver_tnt` FOREIGN KEY (business_id, `resolved_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `till_access_requests` ADD CONSTRAINT `fk_till_access_user_tnt` FOREIGN KEY (business_id, `requested_by_user_id`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `till_devices` ADD CONSTRAINT `fk_till_devices_user_tnt` FOREIGN KEY (business_id, `registered_by`) REFERENCES `users` (business_id, `id`);
ALTER TABLE `user_sessions` ADD CONSTRAINT `fk_user_sessions_rotated_tnt` FOREIGN KEY (business_id, `rotated_to`) REFERENCES `user_sessions` (business_id, `id`);
ALTER TABLE `user_sessions` ADD CONSTRAINT `fk_user_sessions_user_tnt` FOREIGN KEY (business_id, `user_id`) REFERENCES `users` (business_id, `id`);
