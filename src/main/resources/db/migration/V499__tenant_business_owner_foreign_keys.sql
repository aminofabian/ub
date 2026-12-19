-- F-01b: every direct tenant table must point at a real business.
--
-- 88 tables carry business_id but have no FK from it to businesses(id). This adds the missing
-- FK. Nullable business_id columns are included: NULL remains legal for the deliberate global
-- rows, while every non-NULL value must resolve. The FK uses the default RESTRICT delete rule.
-- For the 17 tables with no index whose leftmost column is business_id, an index is added in
-- the same ALTER so the new FK is not left to an implicitly named index.
--
-- SAFETY: the guard sums orphan business_id values before any DDL. A temporary table CHECK
-- requires zero, so this aborts before adding any constraint if the data is not ready.
-- Forward-only. See docs/ops/DATABASE_MIGRATIONS.md if the guard fails.

CREATE TEMPORARY TABLE f01b_business_owner_guard (
  orphan_rows BIGINT NOT NULL,
  CONSTRAINT f01b_business_owner_guard_zero CHECK (orphan_rows = 0)
);

INSERT INTO f01b_business_owner_guard (orphan_rows)
SELECT COALESCE(SUM(bad.orphan_rows), 0)
FROM (
  SELECT COUNT(*) AS orphan_rows FROM `ai_knowledge_chunk` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `ai_knowledge_document` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `ai_request_log` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `audit_events` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `business_ai_logo_usage` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `business_sms_credit_accounts` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `cash_drawer_opens` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `crm_ai_settings` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `crm_automation_run` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `crm_broadcast_recipient` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `crm_note` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `crm_quick_reply` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `crm_tag` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `crm_webhook_event` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `customer_kplc_meters` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `customer_kplc_tokens` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `daily_stock_audits` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `desktop_log_uploads` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `desktop_trade_action_log` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `desktop_trade_actions` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `device_tokens` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `dispensing_record_lines` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `expense_disbursements` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `export_jobs` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `grocery_draft_lines` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `item_barcode_claims` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `item_pack_options` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `item_price_breaks` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `kitchen_print_jobs` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `marketplace_suppliers` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `mv_inventory_snapshot` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `mv_sales_daily` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `mv_supplier_monthly` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `notification_batches` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `notification_campaigns` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `notification_deliveries` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `notification_events` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `notification_preferences` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `notification_quiet_hours` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `notification_subscriptions` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `notification_templates` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `notifications` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `oauth_login_states` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `payroll_automation_settings` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `pickup_mtaani_quotes` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `platform_request_log` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `pos_draft_lines` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `prescription_lines` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `profit_pocket_days` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `profit_pocket_settings` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `profit_pockets` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `realtime_ws_tickets` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `report_subscriptions` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `reporting_refresh_runs` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `restock_suggestions` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `room_maintenance_issues` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `room_types` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `sales_credit_notes` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `sales_invoices` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `sales_order_lines` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `sales_orders` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `sales_receipts` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `serving_tickets` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `shopper_checkout_profiles` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `sms_credit_ledger` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `sms_credit_purchases` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `stock_count_cycles` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `stock_take_restock_items` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `stocktake_checklist_items` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `subscription_expiry_campaigns` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `subscription_pre_expiry_notifications` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `subscription_renewal_orders` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `supplier_contributions` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `supplier_disbursements` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `supplier_identity_index` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `supplier_milestones` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `supplier_notification_log` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `supplier_payout_phone_verifications` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `supplier_payout_settings` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `supplier_performance_events` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `support_conversations` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `support_message_reactions` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `till_print_jobs` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `trade_account_prices` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `trade_accounts` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `user_oauth_identities` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `web_checkout_sessions` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
UNION ALL
  SELECT COUNT(*) AS orphan_rows FROM `web_order_shipments` c LEFT JOIN `businesses` b ON b.`id` = c.`business_id` WHERE c.`business_id` IS NOT NULL AND b.`id` IS NULL
) bad;
DROP TEMPORARY TABLE f01b_business_owner_guard;

-- ai_knowledge_chunk
ALTER TABLE `ai_knowledge_chunk`
  ADD CONSTRAINT `fk_tntbiz_001_ai_knowledge_chunk` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- ai_knowledge_document
ALTER TABLE `ai_knowledge_document`
  ADD CONSTRAINT `fk_tntbiz_002_ai_knowledge_document` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- ai_request_log
ALTER TABLE `ai_request_log`
  ADD CONSTRAINT `fk_tntbiz_003_ai_request_log` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- audit_events
ALTER TABLE `audit_events`
  ADD CONSTRAINT `fk_tntbiz_004_audit_events` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- business_ai_logo_usage
ALTER TABLE `business_ai_logo_usage`
  ADD CONSTRAINT `fk_tntbiz_005_business_ai_logo_usage` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- business_sms_credit_accounts
ALTER TABLE `business_sms_credit_accounts`
  ADD CONSTRAINT `fk_tntbiz_006_business_sms_credit_accounts` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- cash_drawer_opens
ALTER TABLE `cash_drawer_opens`
  ADD CONSTRAINT `fk_tntbiz_007_cash_drawer_opens` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- crm_ai_settings
ALTER TABLE `crm_ai_settings`
  ADD CONSTRAINT `fk_tntbiz_008_crm_ai_settings` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- crm_automation_run
ALTER TABLE `crm_automation_run`
  ADD CONSTRAINT `fk_tntbiz_009_crm_automation_run` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- crm_broadcast_recipient
ALTER TABLE `crm_broadcast_recipient`
  ADD KEY `fk_tntbiz_010_crm_broadcast_recipient` (`business_id`),
  ADD CONSTRAINT `fk_tntbiz_010_crm_broadcast_recipient` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- crm_note
ALTER TABLE `crm_note`
  ADD KEY `fk_tntbiz_011_crm_note` (`business_id`),
  ADD CONSTRAINT `fk_tntbiz_011_crm_note` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- crm_quick_reply
ALTER TABLE `crm_quick_reply`
  ADD CONSTRAINT `fk_tntbiz_012_crm_quick_reply` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- crm_tag
ALTER TABLE `crm_tag`
  ADD CONSTRAINT `fk_tntbiz_013_crm_tag` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- crm_webhook_event
ALTER TABLE `crm_webhook_event`
  ADD CONSTRAINT `fk_tntbiz_014_crm_webhook_event` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- customer_kplc_meters
ALTER TABLE `customer_kplc_meters`
  ADD CONSTRAINT `fk_tntbiz_015_customer_kplc_meters` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- customer_kplc_tokens
ALTER TABLE `customer_kplc_tokens`
  ADD CONSTRAINT `fk_tntbiz_016_customer_kplc_tokens` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- daily_stock_audits
ALTER TABLE `daily_stock_audits`
  ADD CONSTRAINT `fk_tntbiz_017_daily_stock_audits` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- desktop_log_uploads
ALTER TABLE `desktop_log_uploads`
  ADD KEY `fk_tntbiz_018_desktop_log_uploads` (`business_id`),
  ADD CONSTRAINT `fk_tntbiz_018_desktop_log_uploads` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- desktop_trade_action_log
ALTER TABLE `desktop_trade_action_log`
  ADD CONSTRAINT `fk_tntbiz_019_desktop_trade_action_log` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- desktop_trade_actions
ALTER TABLE `desktop_trade_actions`
  ADD CONSTRAINT `fk_tntbiz_020_desktop_trade_actions` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- device_tokens
ALTER TABLE `device_tokens`
  ADD CONSTRAINT `fk_tntbiz_021_device_tokens` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- dispensing_record_lines
ALTER TABLE `dispensing_record_lines`
  ADD CONSTRAINT `fk_tntbiz_022_dispensing_record_lines` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- expense_disbursements
ALTER TABLE `expense_disbursements`
  ADD CONSTRAINT `fk_tntbiz_023_expense_disbursements` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- export_jobs
ALTER TABLE `export_jobs`
  ADD CONSTRAINT `fk_tntbiz_024_export_jobs` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- grocery_draft_lines
ALTER TABLE `grocery_draft_lines`
  ADD CONSTRAINT `fk_tntbiz_025_grocery_draft_lines` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- item_barcode_claims
ALTER TABLE `item_barcode_claims`
  ADD CONSTRAINT `fk_tntbiz_026_item_barcode_claims` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- item_pack_options
ALTER TABLE `item_pack_options`
  ADD CONSTRAINT `fk_tntbiz_027_item_pack_options` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- item_price_breaks
ALTER TABLE `item_price_breaks`
  ADD CONSTRAINT `fk_tntbiz_028_item_price_breaks` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- kitchen_print_jobs
ALTER TABLE `kitchen_print_jobs`
  ADD CONSTRAINT `fk_tntbiz_029_kitchen_print_jobs` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- marketplace_suppliers
ALTER TABLE `marketplace_suppliers`
  ADD CONSTRAINT `fk_tntbiz_030_marketplace_suppliers` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- mv_inventory_snapshot
ALTER TABLE `mv_inventory_snapshot`
  ADD CONSTRAINT `fk_tntbiz_031_mv_inventory_snapshot` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- mv_sales_daily
ALTER TABLE `mv_sales_daily`
  ADD CONSTRAINT `fk_tntbiz_032_mv_sales_daily` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- mv_supplier_monthly
ALTER TABLE `mv_supplier_monthly`
  ADD CONSTRAINT `fk_tntbiz_033_mv_supplier_monthly` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- notification_batches
ALTER TABLE `notification_batches`
  ADD CONSTRAINT `fk_tntbiz_034_notification_batches` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- notification_campaigns
ALTER TABLE `notification_campaigns`
  ADD CONSTRAINT `fk_tntbiz_035_notification_campaigns` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- notification_deliveries
ALTER TABLE `notification_deliveries`
  ADD KEY `fk_tntbiz_036_notification_deliveries` (`business_id`),
  ADD CONSTRAINT `fk_tntbiz_036_notification_deliveries` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- notification_events
ALTER TABLE `notification_events`
  ADD CONSTRAINT `fk_tntbiz_037_notification_events` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- notification_preferences
ALTER TABLE `notification_preferences`
  ADD CONSTRAINT `fk_tntbiz_038_notification_preferences` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- notification_quiet_hours
ALTER TABLE `notification_quiet_hours`
  ADD KEY `fk_tntbiz_039_notification_quiet_hours` (`business_id`),
  ADD CONSTRAINT `fk_tntbiz_039_notification_quiet_hours` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- notification_subscriptions
ALTER TABLE `notification_subscriptions`
  ADD CONSTRAINT `fk_tntbiz_040_notification_subscriptions` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- notification_templates
ALTER TABLE `notification_templates`
  ADD CONSTRAINT `fk_tntbiz_041_notification_templates` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- notifications
ALTER TABLE `notifications`
  ADD CONSTRAINT `fk_tntbiz_042_notifications` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- oauth_login_states
ALTER TABLE `oauth_login_states`
  ADD KEY `fk_tntbiz_043_oauth_login_states` (`business_id`),
  ADD CONSTRAINT `fk_tntbiz_043_oauth_login_states` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- payroll_automation_settings
ALTER TABLE `payroll_automation_settings`
  ADD CONSTRAINT `fk_tntbiz_044_payroll_automation_settings` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- pickup_mtaani_quotes
ALTER TABLE `pickup_mtaani_quotes`
  ADD CONSTRAINT `fk_tntbiz_045_pickup_mtaani_quotes` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- platform_request_log
ALTER TABLE `platform_request_log`
  ADD KEY `fk_tntbiz_046_platform_request_log` (`business_id`),
  ADD CONSTRAINT `fk_tntbiz_046_platform_request_log` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- pos_draft_lines
ALTER TABLE `pos_draft_lines`
  ADD CONSTRAINT `fk_tntbiz_047_pos_draft_lines` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- prescription_lines
ALTER TABLE `prescription_lines`
  ADD CONSTRAINT `fk_tntbiz_048_prescription_lines` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- profit_pocket_days
ALTER TABLE `profit_pocket_days`
  ADD CONSTRAINT `fk_tntbiz_049_profit_pocket_days` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- profit_pocket_settings
ALTER TABLE `profit_pocket_settings`
  ADD CONSTRAINT `fk_tntbiz_050_profit_pocket_settings` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- profit_pockets
ALTER TABLE `profit_pockets`
  ADD CONSTRAINT `fk_tntbiz_051_profit_pockets` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- realtime_ws_tickets
ALTER TABLE `realtime_ws_tickets`
  ADD KEY `fk_tntbiz_052_realtime_ws_tickets` (`business_id`),
  ADD CONSTRAINT `fk_tntbiz_052_realtime_ws_tickets` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- report_subscriptions
ALTER TABLE `report_subscriptions`
  ADD CONSTRAINT `fk_tntbiz_053_report_subscriptions` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- reporting_refresh_runs
ALTER TABLE `reporting_refresh_runs`
  ADD KEY `fk_tntbiz_054_reporting_refresh_runs` (`business_id`),
  ADD CONSTRAINT `fk_tntbiz_054_reporting_refresh_runs` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- restock_suggestions
ALTER TABLE `restock_suggestions`
  ADD CONSTRAINT `fk_tntbiz_055_restock_suggestions` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- room_maintenance_issues
ALTER TABLE `room_maintenance_issues`
  ADD CONSTRAINT `fk_tntbiz_056_room_maintenance_issues` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- room_types
ALTER TABLE `room_types`
  ADD CONSTRAINT `fk_tntbiz_057_room_types` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- sales_credit_notes
ALTER TABLE `sales_credit_notes`
  ADD KEY `fk_tntbiz_058_sales_credit_notes` (`business_id`),
  ADD CONSTRAINT `fk_tntbiz_058_sales_credit_notes` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- sales_invoices
ALTER TABLE `sales_invoices`
  ADD CONSTRAINT `fk_tntbiz_059_sales_invoices` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- sales_order_lines
ALTER TABLE `sales_order_lines`
  ADD KEY `fk_tntbiz_060_sales_order_lines` (`business_id`),
  ADD CONSTRAINT `fk_tntbiz_060_sales_order_lines` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- sales_orders
ALTER TABLE `sales_orders`
  ADD CONSTRAINT `fk_tntbiz_061_sales_orders` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- sales_receipts
ALTER TABLE `sales_receipts`
  ADD KEY `fk_tntbiz_062_sales_receipts` (`business_id`),
  ADD CONSTRAINT `fk_tntbiz_062_sales_receipts` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- serving_tickets
ALTER TABLE `serving_tickets`
  ADD CONSTRAINT `fk_tntbiz_063_serving_tickets` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- shopper_checkout_profiles
ALTER TABLE `shopper_checkout_profiles`
  ADD CONSTRAINT `fk_tntbiz_064_shopper_checkout_profiles` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- sms_credit_ledger
ALTER TABLE `sms_credit_ledger`
  ADD CONSTRAINT `fk_tntbiz_065_sms_credit_ledger` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- sms_credit_purchases
ALTER TABLE `sms_credit_purchases`
  ADD CONSTRAINT `fk_tntbiz_066_sms_credit_purchases` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- stock_count_cycles
ALTER TABLE `stock_count_cycles`
  ADD CONSTRAINT `fk_tntbiz_067_stock_count_cycles` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- stock_take_restock_items
ALTER TABLE `stock_take_restock_items`
  ADD CONSTRAINT `fk_tntbiz_068_stock_take_restock_items` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- stocktake_checklist_items
ALTER TABLE `stocktake_checklist_items`
  ADD CONSTRAINT `fk_tntbiz_069_stocktake_checklist_items` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- subscription_expiry_campaigns
ALTER TABLE `subscription_expiry_campaigns`
  ADD KEY `fk_tntbiz_070_subscription_expiry_campaigns` (`business_id`),
  ADD CONSTRAINT `fk_tntbiz_070_subscription_expiry_campaigns` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- subscription_pre_expiry_notifications
ALTER TABLE `subscription_pre_expiry_notifications`
  ADD CONSTRAINT `fk_tntbiz_071_subscription_pre_expiry_notifications` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- subscription_renewal_orders
ALTER TABLE `subscription_renewal_orders`
  ADD CONSTRAINT `fk_tntbiz_072_subscription_renewal_orders` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- supplier_contributions
ALTER TABLE `supplier_contributions`
  ADD CONSTRAINT `fk_tntbiz_073_supplier_contributions` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- supplier_disbursements
ALTER TABLE `supplier_disbursements`
  ADD CONSTRAINT `fk_tntbiz_074_supplier_disbursements` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- supplier_identity_index
ALTER TABLE `supplier_identity_index`
  ADD KEY `fk_tntbiz_075_supplier_identity_index` (`business_id`),
  ADD CONSTRAINT `fk_tntbiz_075_supplier_identity_index` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- supplier_milestones
ALTER TABLE `supplier_milestones`
  ADD CONSTRAINT `fk_tntbiz_076_supplier_milestones` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- supplier_notification_log
ALTER TABLE `supplier_notification_log`
  ADD CONSTRAINT `fk_tntbiz_077_supplier_notification_log` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- supplier_payout_phone_verifications
ALTER TABLE `supplier_payout_phone_verifications`
  ADD CONSTRAINT `fk_tntbiz_078_supplier_payout_phone_verifications` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- supplier_payout_settings
ALTER TABLE `supplier_payout_settings`
  ADD CONSTRAINT `fk_tntbiz_079_supplier_payout_settings` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- supplier_performance_events
ALTER TABLE `supplier_performance_events`
  ADD KEY `fk_tntbiz_080_supplier_performance_events` (`business_id`),
  ADD CONSTRAINT `fk_tntbiz_080_supplier_performance_events` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- support_conversations
ALTER TABLE `support_conversations`
  ADD KEY `fk_tntbiz_081_support_conversations` (`business_id`),
  ADD CONSTRAINT `fk_tntbiz_081_support_conversations` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- support_message_reactions
ALTER TABLE `support_message_reactions`
  ADD KEY `fk_tntbiz_082_support_message_reactions` (`business_id`),
  ADD CONSTRAINT `fk_tntbiz_082_support_message_reactions` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- till_print_jobs
ALTER TABLE `till_print_jobs`
  ADD CONSTRAINT `fk_tntbiz_083_till_print_jobs` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- trade_account_prices
ALTER TABLE `trade_account_prices`
  ADD CONSTRAINT `fk_tntbiz_084_trade_account_prices` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- trade_accounts
ALTER TABLE `trade_accounts`
  ADD CONSTRAINT `fk_tntbiz_085_trade_accounts` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- user_oauth_identities
ALTER TABLE `user_oauth_identities`
  ADD CONSTRAINT `fk_tntbiz_086_user_oauth_identities` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- web_checkout_sessions
ALTER TABLE `web_checkout_sessions`
  ADD CONSTRAINT `fk_tntbiz_087_web_checkout_sessions` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- web_order_shipments
ALTER TABLE `web_order_shipments`
  ADD CONSTRAINT `fk_tntbiz_088_web_order_shipments` FOREIGN KEY (`business_id`) REFERENCES `businesses` (`id`);

-- This closes the direct-owner FK slice of F-01. It does not add business_id to the 56 child
-- tables that inherit tenant scope, nor convert the remaining tenant-to-tenant FKs.
