-- F-01: tenant-aware foreign keys for the core commercial tables.
--
-- The existing FKs on these rows reference the globally unique id only. A row in business A
-- can therefore point at a row owned by business B. This migration adds UNIQUE (business_id,id)
-- to every referenced parent (the key MySQL needs for a composite FK), then replaces the old
-- foreign keys with (business_id, parent_id) references to the same parent and id, preserving
-- the ON DELETE CASCADE rules where the old FK had one.
--
-- Scope: 137 existing FKs from 87 child tables to 42 parent tables. Every child and parent here
-- already has a non-null business_id. FK shapes deliberately left for a later slice:
--   * SET NULL relationships: a composite FK would ask MySQL to null business_id, which is NOT
--     NULL (5 existing FKs: categories.default_tax, store_items.branch, store_items.item,
--     store_room_movements.item, store_room_movements.store_item). They need a nullable scope
--     design, not a forced constraint.
--   * marketplace identities and escrow (the two sides can be different tenants).
--   * tables that inherit scope only through a parent, and identity/roles tables.
--
-- SAFETY: the first statement is a data check. It inserts the count of cross-tenant references
-- into a temporary table whose CHECK requires zero, so MySQL/MariaDB abort before any DDL if the
-- existing data would make a new composite FK fail. If this migration fails there, repair the
-- offending relationships first; do not add constraints around bad data.
--
-- This is a forward-only migration. It is not idempotent: an interrupted run should be inspected
-- and repaired before retry (see docs/ops/DATABASE_MIGRATIONS.md).

CREATE TEMPORARY TABLE f01_tenant_fk_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01_tenant_fk_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01_tenant_fk_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM `business_supplier_connections` c JOIN `suppliers` p ON c.`local_supplier_id` = p.`id` WHERE c.`local_supplier_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `buying_prices` c JOIN `items` p ON c.`item_id` = p.`id` WHERE c.`item_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `buying_prices` c JOIN `suppliers` p ON c.`supplier_id` = p.`id` WHERE c.`supplier_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `cash_drawer_daily_summaries` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `cash_drawer_daily_summaries` c JOIN `shifts` p ON c.`shift_id` = p.`id` WHERE c.`shift_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `cash_drawer_opens` c JOIN `shifts` p ON c.`shift_id` = p.`id` WHERE c.`shift_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `categories` c JOIN `categories` p ON c.`parent_id` = p.`id` WHERE c.`parent_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `category_supplier_links` c JOIN `categories` p ON c.`category_id` = p.`id` WHERE c.`category_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `category_supplier_links` c JOIN `suppliers` p ON c.`supplier_id` = p.`id` WHERE c.`supplier_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `credit_accounts` c JOIN `customers` p ON c.`customer_id` = p.`id` WHERE c.`customer_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `credit_reminders` c JOIN `credit_accounts` p ON c.`credit_account_id` = p.`id` WHERE c.`credit_account_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `credit_transactions` c JOIN `credit_accounts` p ON c.`credit_account_id` = p.`id` WHERE c.`credit_account_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `customer_email_campaign_recipients` c JOIN `customer_email_campaigns` p ON c.`campaign_id` = p.`id` WHERE c.`campaign_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `customer_phones` c JOIN `customers` p ON c.`customer_id` = p.`id` WHERE c.`customer_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `customer_service_packages` c JOIN `customers` p ON c.`customer_id` = p.`id` WHERE c.`customer_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `customer_service_packages` c JOIN `services` p ON c.`service_id` = p.`id` WHERE c.`service_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `customer_sms_campaign_recipients` c JOIN `customer_sms_campaigns` p ON c.`campaign_id` = p.`id` WHERE c.`campaign_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `dispensing_record_corrections` c JOIN `dispensing_records` p ON c.`record_id` = p.`id` WHERE c.`record_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `dispensing_record_lines` c JOIN `dispensing_records` p ON c.`record_id` = p.`id` WHERE c.`record_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `dispensing_records` c JOIN `sales` p ON c.`sale_id` = p.`id` WHERE c.`sale_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `expense_schedule_occurrences` c JOIN `expenses` p ON c.`expense_id` = p.`id` WHERE c.`expense_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `expense_schedule_occurrences` c JOIN `expense_schedules` p ON c.`schedule_id` = p.`id` WHERE c.`schedule_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `expense_schedules` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `expense_schedules` c JOIN `ledger_accounts` p ON c.`expense_ledger_account_id` = p.`id` WHERE c.`expense_ledger_account_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `expenses` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `expenses` c JOIN `ledger_accounts` p ON c.`expense_ledger_account_id` = p.`id` WHERE c.`expense_ledger_account_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `expenses` c JOIN `journal_entries` p ON c.`journal_entry_id` = p.`id` WHERE c.`journal_entry_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `fare_rules` c JOIN `route_stages` p ON c.`from_stage_id` = p.`id` WHERE c.`from_stage_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `fare_rules` c JOIN `routes` p ON c.`route_id` = p.`id` WHERE c.`route_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `fare_rules` c JOIN `route_stages` p ON c.`to_stage_id` = p.`id` WHERE c.`to_stage_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `goods_receipts` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `goods_receipts` c JOIN `purchase_orders` p ON c.`purchase_order_id` = p.`id` WHERE c.`purchase_order_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `grocery_draft_lines` c JOIN `items` p ON c.`item_id` = p.`id` WHERE c.`item_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `grocery_drafts` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `grocery_invoices` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `grocery_invoices` c JOIN `sales` p ON c.`sale_id` = p.`id` WHERE c.`sale_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `inventory_batches` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `inventory_batches` c JOIN `items` p ON c.`item_id` = p.`id` WHERE c.`item_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `inventory_batches` c JOIN `suppliers` p ON c.`supplier_id` = p.`id` WHERE c.`supplier_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `inventory_batches` c JOIN `supply_batches` p ON c.`supply_batch_id` = p.`id` WHERE c.`supply_batch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `item_medicine_details` c JOIN `items` p ON c.`item_id` = p.`id` WHERE c.`item_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `item_pack_options` c JOIN `items` p ON c.`item_id` = p.`id` WHERE c.`item_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `items` c JOIN `categories` p ON c.`category_id` = p.`id` WHERE c.`category_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `items` c JOIN `items` p ON c.`variant_of_item_id` = p.`id` WHERE c.`variant_of_item_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `kitchen_ticket_lines` c JOIN `kitchen_tickets` p ON c.`ticket_id` = p.`id` WHERE c.`ticket_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `loyalty_transactions` c JOIN `credit_accounts` p ON c.`credit_account_id` = p.`id` WHERE c.`credit_account_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `loyalty_transactions` c JOIN `sales` p ON c.`sale_id` = p.`id` WHERE c.`sale_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `menu_item_modifier_groups` c JOIN `modifier_groups` p ON c.`group_id` = p.`id` WHERE c.`group_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `menu_item_modifier_groups` c JOIN `menu_items` p ON c.`menu_item_id` = p.`id` WHERE c.`menu_item_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `modifier_options` c JOIN `modifier_groups` p ON c.`group_id` = p.`id` WHERE c.`group_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `mpesa_stk_intents` c JOIN `credit_accounts` p ON c.`credit_account_id` = p.`id` WHERE c.`credit_account_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `mpesa_stk_intents` c JOIN `sales` p ON c.`sale_id` = p.`id` WHERE c.`sale_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `order_bill_lines` c JOIN `order_bills` p ON c.`bill_id` = p.`id` WHERE c.`bill_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `order_pad_items` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `order_pad_items` c JOIN `items` p ON c.`item_id` = p.`id` WHERE c.`item_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `payslips` c JOIN `staff_profiles` p ON c.`staff_profile_id` = p.`id` WHERE c.`staff_profile_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `pharmacy_scheme_claims` c JOIN `dispensing_records` p ON c.`record_id` = p.`id` WHERE c.`record_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `pharmacy_scheme_claims` c JOIN `pharmacy_schemes` p ON c.`scheme_id` = p.`id` WHERE c.`scheme_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `pharmacy_supplier_licences` c JOIN `suppliers` p ON c.`supplier_id` = p.`id` WHERE c.`supplier_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `pos_draft_lines` c JOIN `pos_drafts` p ON c.`draft_id` = p.`id` WHERE c.`draft_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `pos_draft_lines` c JOIN `items` p ON c.`item_id` = p.`id` WHERE c.`item_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `pos_drafts` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `pos_drafts` c JOIN `sales` p ON c.`sale_id` = p.`id` WHERE c.`sale_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `pos_drafts` c JOIN `shifts` p ON c.`shift_id` = p.`id` WHERE c.`shift_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `prescription_lines` c JOIN `prescriptions` p ON c.`prescription_id` = p.`id` WHERE c.`prescription_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `public_payment_claims` c JOIN `credit_accounts` p ON c.`credit_account_id` = p.`id` WHERE c.`credit_account_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `purchase_orders` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `purchase_orders` c JOIN `suppliers` p ON c.`supplier_id` = p.`id` WHERE c.`supplier_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `raw_purchase_sessions` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `raw_purchase_sessions` c JOIN `suppliers` p ON c.`supplier_id` = p.`id` WHERE c.`supplier_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `refunds` c JOIN `journal_entries` p ON c.`journal_entry_id` = p.`id` WHERE c.`journal_entry_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `refunds` c JOIN `sales` p ON c.`sale_id` = p.`id` WHERE c.`sale_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `restock_runs` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `restock_suggestions` c JOIN `items` p ON c.`item_id` = p.`id` WHERE c.`item_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `restock_suggestions` c JOIN `suppliers` p ON c.`supplier_id` = p.`id` WHERE c.`supplier_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `route_stages` c JOIN `routes` p ON c.`route_id` = p.`id` WHERE c.`route_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `salaries` c JOIN `staff_profiles` p ON c.`staff_profile_id` = p.`id` WHERE c.`staff_profile_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `salary_advance_repayments` c JOIN `salary_advances` p ON c.`advance_id` = p.`id` WHERE c.`advance_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `salary_advance_repayments` c JOIN `payslips` p ON c.`payslip_id` = p.`id` WHERE c.`payslip_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `salary_advances` c JOIN `payslips` p ON c.`repaid_in_payslip_id` = p.`id` WHERE c.`repaid_in_payslip_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `salary_advances` c JOIN `staff_profiles` p ON c.`staff_profile_id` = p.`id` WHERE c.`staff_profile_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `sales` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `sales` c JOIN `customers` p ON c.`customer_id` = p.`id` WHERE c.`customer_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `sales` c JOIN `journal_entries` p ON c.`journal_entry_id` = p.`id` WHERE c.`journal_entry_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `sales` c JOIN `shifts` p ON c.`shift_id` = p.`id` WHERE c.`shift_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `sales` c JOIN `journal_entries` p ON c.`void_journal_entry_id` = p.`id` WHERE c.`void_journal_entry_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `sales_credit_notes` c JOIN `sales_invoices` p ON c.`invoice_id` = p.`id` WHERE c.`invoice_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `sales_order_lines` c JOIN `sales_orders` p ON c.`order_id` = p.`id` WHERE c.`order_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `sales_receipts` c JOIN `sales_invoices` p ON c.`invoice_id` = p.`id` WHERE c.`invoice_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `selling_prices` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `selling_prices` c JOIN `items` p ON c.`item_id` = p.`id` WHERE c.`item_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `service_resources` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `service_staff` c JOIN `staff_profiles` p ON c.`staff_profile_id` = p.`id` WHERE c.`staff_profile_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `service_staff` c JOIN `services` p ON c.`service_id` = p.`id` WHERE c.`service_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `services` c JOIN `service_categories` p ON c.`category_id` = p.`id` WHERE c.`category_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `shift_handovers` c JOIN `shifts` p ON c.`shift_id` = p.`id` WHERE c.`shift_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `shift_till_transfers` c JOIN `shifts` p ON c.`shift_id` = p.`id` WHERE c.`shift_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `shifts` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `shifts` c JOIN `journal_entries` p ON c.`close_journal_entry_id` = p.`id` WHERE c.`close_journal_entry_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `staff_ledger_entries` c JOIN `staff_profiles` p ON c.`staff_profile_id` = p.`id` WHERE c.`staff_profile_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `stock_adjustment_requests` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `stock_adjustment_requests` c JOIN `items` p ON c.`item_id` = p.`id` WHERE c.`item_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `stock_movements` c JOIN `inventory_batches` p ON c.`batch_id` = p.`id` WHERE c.`batch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `stock_movements` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `stock_movements` c JOIN `items` p ON c.`item_id` = p.`id` WHERE c.`item_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `stock_take_restock_items` c JOIN `daily_stock_audits` p ON c.`daily_audit_id` = p.`id` WHERE c.`daily_audit_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `stock_take_restock_items` c JOIN `items` p ON c.`item_id` = p.`id` WHERE c.`item_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `stock_take_restock_items` c JOIN `suppliers` p ON c.`supplier_id` = p.`id` WHERE c.`supplier_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `stock_take_sessions` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `stock_take_sessions` c JOIN `daily_stock_audits` p ON c.`daily_audit_id` = p.`id` WHERE c.`daily_audit_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `stock_transfers` c JOIN `branches` p ON c.`from_branch_id` = p.`id` WHERE c.`from_branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `stock_transfers` c JOIN `branches` p ON c.`to_branch_id` = p.`id` WHERE c.`to_branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `stocktake_checklist_items` c JOIN `items` p ON c.`item_id` = p.`id` WHERE c.`item_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `store_room_movements` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `supplier_invoices` c JOIN `goods_receipts` p ON c.`goods_receipt_id` = p.`id` WHERE c.`goods_receipt_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `supplier_invoices` c JOIN `raw_purchase_sessions` p ON c.`raw_purchase_session_id` = p.`id` WHERE c.`raw_purchase_session_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `supplier_invoices` c JOIN `suppliers` p ON c.`supplier_id` = p.`id` WHERE c.`supplier_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `supplier_order_activities` c JOIN `purchase_orders` p ON c.`purchase_order_id` = p.`id` WHERE c.`purchase_order_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `supplier_order_activities` c JOIN `suppliers` p ON c.`supplier_id` = p.`id` WHERE c.`supplier_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `supplier_payments` c JOIN `suppliers` p ON c.`supplier_id` = p.`id` WHERE c.`supplier_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `supplier_payout_phone_verifications` c JOIN `suppliers` p ON c.`supplier_id` = p.`id` WHERE c.`supplier_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `supply_batch_expenses` c JOIN `supply_batches` p ON c.`supply_batch_id` = p.`id` WHERE c.`supply_batch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `supply_batches` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `supply_batches` c JOIN `suppliers` p ON c.`supplier_id` = p.`id` WHERE c.`supplier_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `till_access_requests` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `till_devices` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `trip_crew` c JOIN `trips` p ON c.`trip_id` = p.`id` WHERE c.`trip_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `trips` c JOIN `routes` p ON c.`route_id` = p.`id` WHERE c.`route_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `trips` c JOIN `vehicles` p ON c.`vehicle_id` = p.`id` WHERE c.`vehicle_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `users` c JOIN `branches` p ON c.`branch_id` = p.`id` WHERE c.`branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `vehicle_documents` c JOIN `vehicles` p ON c.`vehicle_id` = p.`id` WHERE c.`vehicle_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `vehicles` c JOIN `vehicle_owners` p ON c.`owner_id` = p.`id` WHERE c.`owner_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `wallet_transactions` c JOIN `credit_accounts` p ON c.`credit_account_id` = p.`id` WHERE c.`credit_account_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `wallet_transactions` c JOIN `sales` p ON c.`sale_id` = p.`id` WHERE c.`sale_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `web_carts` c JOIN `branches` p ON c.`catalog_branch_id` = p.`id` WHERE c.`catalog_branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `web_orders` c JOIN `branches` p ON c.`catalog_branch_id` = p.`id` WHERE c.`catalog_branch_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
UNION ALL
  SELECT COUNT(*) AS bad_rows FROM `webhook_deliveries` c JOIN `webhook_subscriptions` p ON c.`subscription_id` = p.`id` WHERE c.`subscription_id` IS NOT NULL AND NOT (c.`business_id` <=> p.`business_id`)
) bad;
DROP TEMPORARY TABLE f01_tenant_fk_guard;

-- One extra unique key per parent. id alone is already unique; MySQL needs this exact
-- two-column key as the referenced key of the composite FK.

ALTER TABLE `branches` ADD UNIQUE KEY `uq_tnt_001_branches_bizid` (`business_id`, `id`);
ALTER TABLE `categories` ADD UNIQUE KEY `uq_tnt_002_categories_bizid` (`business_id`, `id`);
ALTER TABLE `credit_accounts` ADD UNIQUE KEY `uq_tnt_003_credit_accounts_bizid` (`business_id`, `id`);
ALTER TABLE `customer_email_campaigns` ADD UNIQUE KEY `uq_tnt_004_customer_email_campaigns_bizid` (`business_id`, `id`);
ALTER TABLE `customer_sms_campaigns` ADD UNIQUE KEY `uq_tnt_005_customer_sms_campaigns_bizid` (`business_id`, `id`);
ALTER TABLE `customers` ADD UNIQUE KEY `uq_tnt_006_customers_bizid` (`business_id`, `id`);
ALTER TABLE `daily_stock_audits` ADD UNIQUE KEY `uq_tnt_007_daily_stock_audits_bizid` (`business_id`, `id`);
ALTER TABLE `dispensing_records` ADD UNIQUE KEY `uq_tnt_008_dispensing_records_bizid` (`business_id`, `id`);
ALTER TABLE `expense_schedules` ADD UNIQUE KEY `uq_tnt_009_expense_schedules_bizid` (`business_id`, `id`);
ALTER TABLE `expenses` ADD UNIQUE KEY `uq_tnt_010_expenses_bizid` (`business_id`, `id`);
ALTER TABLE `goods_receipts` ADD UNIQUE KEY `uq_tnt_011_goods_receipts_bizid` (`business_id`, `id`);
ALTER TABLE `inventory_batches` ADD UNIQUE KEY `uq_tnt_012_inventory_batches_bizid` (`business_id`, `id`);
ALTER TABLE `items` ADD UNIQUE KEY `uq_tnt_013_items_bizid` (`business_id`, `id`);
ALTER TABLE `journal_entries` ADD UNIQUE KEY `uq_tnt_014_journal_entries_bizid` (`business_id`, `id`);
ALTER TABLE `kitchen_tickets` ADD UNIQUE KEY `uq_tnt_015_kitchen_tickets_bizid` (`business_id`, `id`);
ALTER TABLE `ledger_accounts` ADD UNIQUE KEY `uq_tnt_016_ledger_accounts_bizid` (`business_id`, `id`);
ALTER TABLE `menu_items` ADD UNIQUE KEY `uq_tnt_017_menu_items_bizid` (`business_id`, `id`);
ALTER TABLE `modifier_groups` ADD UNIQUE KEY `uq_tnt_018_modifier_groups_bizid` (`business_id`, `id`);
ALTER TABLE `order_bills` ADD UNIQUE KEY `uq_tnt_019_order_bills_bizid` (`business_id`, `id`);
ALTER TABLE `payslips` ADD UNIQUE KEY `uq_tnt_020_payslips_bizid` (`business_id`, `id`);
ALTER TABLE `pharmacy_schemes` ADD UNIQUE KEY `uq_tnt_021_pharmacy_schemes_bizid` (`business_id`, `id`);
ALTER TABLE `pos_drafts` ADD UNIQUE KEY `uq_tnt_022_pos_drafts_bizid` (`business_id`, `id`);
ALTER TABLE `prescriptions` ADD UNIQUE KEY `uq_tnt_023_prescriptions_bizid` (`business_id`, `id`);
ALTER TABLE `purchase_orders` ADD UNIQUE KEY `uq_tnt_024_purchase_orders_bizid` (`business_id`, `id`);
ALTER TABLE `raw_purchase_sessions` ADD UNIQUE KEY `uq_tnt_025_raw_purchase_sessions_bizid` (`business_id`, `id`);
ALTER TABLE `route_stages` ADD UNIQUE KEY `uq_tnt_026_route_stages_bizid` (`business_id`, `id`);
ALTER TABLE `routes` ADD UNIQUE KEY `uq_tnt_027_routes_bizid` (`business_id`, `id`);
ALTER TABLE `salary_advances` ADD UNIQUE KEY `uq_tnt_028_salary_advances_bizid` (`business_id`, `id`);
ALTER TABLE `sales` ADD UNIQUE KEY `uq_tnt_029_sales_bizid` (`business_id`, `id`);
ALTER TABLE `sales_invoices` ADD UNIQUE KEY `uq_tnt_030_sales_invoices_bizid` (`business_id`, `id`);
ALTER TABLE `sales_orders` ADD UNIQUE KEY `uq_tnt_031_sales_orders_bizid` (`business_id`, `id`);
ALTER TABLE `service_categories` ADD UNIQUE KEY `uq_tnt_032_service_categories_bizid` (`business_id`, `id`);
ALTER TABLE `services` ADD UNIQUE KEY `uq_tnt_033_services_bizid` (`business_id`, `id`);
ALTER TABLE `shifts` ADD UNIQUE KEY `uq_tnt_034_shifts_bizid` (`business_id`, `id`);
ALTER TABLE `staff_profiles` ADD UNIQUE KEY `uq_tnt_035_staff_profiles_bizid` (`business_id`, `id`);
ALTER TABLE `suppliers` ADD UNIQUE KEY `uq_tnt_036_suppliers_bizid` (`business_id`, `id`);
ALTER TABLE `supply_batches` ADD UNIQUE KEY `uq_tnt_037_supply_batches_bizid` (`business_id`, `id`);
ALTER TABLE `trips` ADD UNIQUE KEY `uq_tnt_038_trips_bizid` (`business_id`, `id`);
ALTER TABLE `vehicle_owners` ADD UNIQUE KEY `uq_tnt_039_vehicle_owners_bizid` (`business_id`, `id`);
ALTER TABLE `vehicles` ADD UNIQUE KEY `uq_tnt_040_vehicles_bizid` (`business_id`, `id`);
ALTER TABLE `webhook_subscriptions` ADD UNIQUE KEY `uq_tnt_041_webhook_subscriptions_bizid` (`business_id`, `id`);

-- Child-side work. Indexes are added only where no existing left-prefix can support
-- (business_id, child_id). Old single-column FK indexes remain for child-column queries.

-- business_supplier_connections -> suppliers.local_supplier_id
ALTER TABLE `business_supplier_connections`
  ADD KEY `fk_tnt_001_fk_bsc_local` (`business_id`, `local_supplier_id`),
  DROP FOREIGN KEY `fk_bsc_local`,
  ADD CONSTRAINT `fk_tnt_001_fk_bsc_local` FOREIGN KEY (`business_id`, `local_supplier_id`) REFERENCES `suppliers` (`business_id`, `id`);

-- buying_prices -> items.item_id, suppliers.supplier_id
ALTER TABLE `buying_prices`
  DROP FOREIGN KEY `fk_buying_prices_item`,
  ADD CONSTRAINT `fk_tnt_002_fk_buying_prices_item` FOREIGN KEY (`business_id`, `item_id`) REFERENCES `items` (`business_id`, `id`) ON DELETE CASCADE,
  ADD KEY `fk_tnt_003_fk_buying_prices_supplier` (`business_id`, `supplier_id`),
  DROP FOREIGN KEY `fk_buying_prices_supplier`,
  ADD CONSTRAINT `fk_tnt_003_fk_buying_prices_supplier` FOREIGN KEY (`business_id`, `supplier_id`) REFERENCES `suppliers` (`business_id`, `id`);

-- cash_drawer_daily_summaries -> branches.branch_id, shifts.shift_id
ALTER TABLE `cash_drawer_daily_summaries`
  ADD KEY `fk_tnt_004_fk_cash_drawer_summary_branch` (`business_id`, `branch_id`),
  DROP FOREIGN KEY `fk_cash_drawer_summary_branch`,
  ADD CONSTRAINT `fk_tnt_004_fk_cash_drawer_summary_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`),
  ADD KEY `fk_tnt_005_fk_cash_drawer_summary_shift` (`business_id`, `shift_id`),
  DROP FOREIGN KEY `fk_cash_drawer_summary_shift`,
  ADD CONSTRAINT `fk_tnt_005_fk_cash_drawer_summary_shift` FOREIGN KEY (`business_id`, `shift_id`) REFERENCES `shifts` (`business_id`, `id`);

-- cash_drawer_opens -> shifts.shift_id
ALTER TABLE `cash_drawer_opens`
  DROP FOREIGN KEY `fk_cdo_shift`,
  ADD CONSTRAINT `fk_tnt_006_fk_cdo_shift` FOREIGN KEY (`business_id`, `shift_id`) REFERENCES `shifts` (`business_id`, `id`);

-- categories -> categories.parent_id
ALTER TABLE `categories`
  ADD KEY `fk_tnt_007_fk_categories_parent` (`business_id`, `parent_id`),
  DROP FOREIGN KEY `fk_categories_parent`,
  ADD CONSTRAINT `fk_tnt_007_fk_categories_parent` FOREIGN KEY (`business_id`, `parent_id`) REFERENCES `categories` (`business_id`, `id`);

-- category_supplier_links -> categories.category_id, suppliers.supplier_id
ALTER TABLE `category_supplier_links`
  DROP FOREIGN KEY `fk_csl_category`,
  ADD CONSTRAINT `fk_tnt_008_fk_csl_category` FOREIGN KEY (`business_id`, `category_id`) REFERENCES `categories` (`business_id`, `id`) ON DELETE CASCADE,
  ADD KEY `fk_tnt_009_fk_csl_supplier` (`business_id`, `supplier_id`),
  DROP FOREIGN KEY `fk_csl_supplier`,
  ADD CONSTRAINT `fk_tnt_009_fk_csl_supplier` FOREIGN KEY (`business_id`, `supplier_id`) REFERENCES `suppliers` (`business_id`, `id`) ON DELETE CASCADE;

-- credit_accounts -> customers.customer_id
ALTER TABLE `credit_accounts`
  ADD KEY `fk_tnt_010_fk_credit_accounts_customer` (`business_id`, `customer_id`),
  DROP FOREIGN KEY `fk_credit_accounts_customer`,
  ADD CONSTRAINT `fk_tnt_010_fk_credit_accounts_customer` FOREIGN KEY (`business_id`, `customer_id`) REFERENCES `customers` (`business_id`, `id`) ON DELETE CASCADE;

-- credit_reminders -> credit_accounts.credit_account_id
ALTER TABLE `credit_reminders`
  ADD KEY `fk_tnt_011_fk_credit_reminders_account` (`business_id`, `credit_account_id`),
  DROP FOREIGN KEY `fk_credit_reminders_account`,
  ADD CONSTRAINT `fk_tnt_011_fk_credit_reminders_account` FOREIGN KEY (`business_id`, `credit_account_id`) REFERENCES `credit_accounts` (`business_id`, `id`);

-- credit_transactions -> credit_accounts.credit_account_id
ALTER TABLE `credit_transactions`
  ADD KEY `fk_tnt_012_fk_credit_txn_account` (`business_id`, `credit_account_id`),
  DROP FOREIGN KEY `fk_credit_txn_account`,
  ADD CONSTRAINT `fk_tnt_012_fk_credit_txn_account` FOREIGN KEY (`business_id`, `credit_account_id`) REFERENCES `credit_accounts` (`business_id`, `id`);

-- customer_email_campaign_recipients -> customer_email_campaigns.campaign_id
ALTER TABLE `customer_email_campaign_recipients`
  ADD KEY `fk_tnt_013_fk_customer_email_recipients_campaign` (`business_id`, `campaign_id`),
  DROP FOREIGN KEY `fk_customer_email_recipients_campaign`,
  ADD CONSTRAINT `fk_tnt_013_fk_customer_email_recipients_campaign` FOREIGN KEY (`business_id`, `campaign_id`) REFERENCES `customer_email_campaigns` (`business_id`, `id`);

-- customer_phones -> customers.customer_id
ALTER TABLE `customer_phones`
  ADD KEY `fk_tnt_014_fk_customer_phones_customer` (`business_id`, `customer_id`),
  DROP FOREIGN KEY `fk_customer_phones_customer`,
  ADD CONSTRAINT `fk_tnt_014_fk_customer_phones_customer` FOREIGN KEY (`business_id`, `customer_id`) REFERENCES `customers` (`business_id`, `id`) ON DELETE CASCADE;

-- customer_service_packages -> customers.customer_id, services.service_id
ALTER TABLE `customer_service_packages`
  DROP FOREIGN KEY `fk_customer_service_packages_customer`,
  ADD CONSTRAINT `fk_tnt_015_fk_customer_service_packages_customer` FOREIGN KEY (`business_id`, `customer_id`) REFERENCES `customers` (`business_id`, `id`),
  ADD KEY `fk_tnt_016_fk_customer_service_packages_service` (`business_id`, `service_id`),
  DROP FOREIGN KEY `fk_customer_service_packages_service`,
  ADD CONSTRAINT `fk_tnt_016_fk_customer_service_packages_service` FOREIGN KEY (`business_id`, `service_id`) REFERENCES `services` (`business_id`, `id`);

-- customer_sms_campaign_recipients -> customer_sms_campaigns.campaign_id
ALTER TABLE `customer_sms_campaign_recipients`
  ADD KEY `fk_tnt_017_fk_customer_sms_recipients_campaign` (`business_id`, `campaign_id`),
  DROP FOREIGN KEY `fk_customer_sms_recipients_campaign`,
  ADD CONSTRAINT `fk_tnt_017_fk_customer_sms_recipients_campaign` FOREIGN KEY (`business_id`, `campaign_id`) REFERENCES `customer_sms_campaigns` (`business_id`, `id`);

-- dispensing_record_corrections -> dispensing_records.record_id
ALTER TABLE `dispensing_record_corrections`
  DROP FOREIGN KEY `fk_drc_record`,
  ADD CONSTRAINT `fk_tnt_018_fk_drc_record` FOREIGN KEY (`business_id`, `record_id`) REFERENCES `dispensing_records` (`business_id`, `id`);

-- dispensing_record_lines -> dispensing_records.record_id
ALTER TABLE `dispensing_record_lines`
  ADD KEY `fk_tnt_019_fk_drl_record` (`business_id`, `record_id`),
  DROP FOREIGN KEY `fk_drl_record`,
  ADD CONSTRAINT `fk_tnt_019_fk_drl_record` FOREIGN KEY (`business_id`, `record_id`) REFERENCES `dispensing_records` (`business_id`, `id`);

-- dispensing_records -> sales.sale_id
ALTER TABLE `dispensing_records`
  DROP FOREIGN KEY `fk_dr_sale`,
  ADD CONSTRAINT `fk_tnt_020_fk_dr_sale` FOREIGN KEY (`business_id`, `sale_id`) REFERENCES `sales` (`business_id`, `id`);

-- expense_schedule_occurrences -> expenses.expense_id, expense_schedules.schedule_id
ALTER TABLE `expense_schedule_occurrences`
  ADD KEY `fk_tnt_021_fk_expense_occ_expense` (`business_id`, `expense_id`),
  DROP FOREIGN KEY `fk_expense_occ_expense`,
  ADD CONSTRAINT `fk_tnt_021_fk_expense_occ_expense` FOREIGN KEY (`business_id`, `expense_id`) REFERENCES `expenses` (`business_id`, `id`),
  ADD KEY `fk_tnt_022_fk_expense_occ_schedule` (`business_id`, `schedule_id`),
  DROP FOREIGN KEY `fk_expense_occ_schedule`,
  ADD CONSTRAINT `fk_tnt_022_fk_expense_occ_schedule` FOREIGN KEY (`business_id`, `schedule_id`) REFERENCES `expense_schedules` (`business_id`, `id`) ON DELETE CASCADE;

-- expense_schedules -> branches.branch_id, ledger_accounts.expense_ledger_account_id
ALTER TABLE `expense_schedules`
  ADD KEY `fk_tnt_023_fk_expense_sched_branch` (`business_id`, `branch_id`),
  DROP FOREIGN KEY `fk_expense_sched_branch`,
  ADD CONSTRAINT `fk_tnt_023_fk_expense_sched_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`),
  ADD KEY `fk_tnt_024_fk_expense_sched_expense_account` (`business_id`, `expense_ledger_account_id`),
  DROP FOREIGN KEY `fk_expense_sched_expense_account`,
  ADD CONSTRAINT `fk_tnt_024_fk_expense_sched_expense_account` FOREIGN KEY (`business_id`, `expense_ledger_account_id`) REFERENCES `ledger_accounts` (`business_id`, `id`);

-- expenses -> branches.branch_id, ledger_accounts.expense_ledger_account_id, journal_entries.journal_entry_id
ALTER TABLE `expenses`
  DROP FOREIGN KEY `fk_expenses_branch`,
  ADD CONSTRAINT `fk_tnt_025_fk_expenses_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`),
  ADD KEY `fk_tnt_026_fk_expenses_expense_account` (`business_id`, `expense_ledger_account_id`),
  DROP FOREIGN KEY `fk_expenses_expense_account`,
  ADD CONSTRAINT `fk_tnt_026_fk_expenses_expense_account` FOREIGN KEY (`business_id`, `expense_ledger_account_id`) REFERENCES `ledger_accounts` (`business_id`, `id`),
  ADD KEY `fk_tnt_027_fk_expenses_journal_entry` (`business_id`, `journal_entry_id`),
  DROP FOREIGN KEY `fk_expenses_journal_entry`,
  ADD CONSTRAINT `fk_tnt_027_fk_expenses_journal_entry` FOREIGN KEY (`business_id`, `journal_entry_id`) REFERENCES `journal_entries` (`business_id`, `id`);

-- fare_rules -> route_stages.from_stage_id, routes.route_id, route_stages.to_stage_id
ALTER TABLE `fare_rules`
  ADD KEY `fk_tnt_028_fk_fare_rules_from_stage` (`business_id`, `from_stage_id`),
  DROP FOREIGN KEY `fk_fare_rules_from_stage`,
  ADD CONSTRAINT `fk_tnt_028_fk_fare_rules_from_stage` FOREIGN KEY (`business_id`, `from_stage_id`) REFERENCES `route_stages` (`business_id`, `id`),
  DROP FOREIGN KEY `fk_fare_rules_route`,
  ADD CONSTRAINT `fk_tnt_029_fk_fare_rules_route` FOREIGN KEY (`business_id`, `route_id`) REFERENCES `routes` (`business_id`, `id`),
  ADD KEY `fk_tnt_030_fk_fare_rules_to_stage` (`business_id`, `to_stage_id`),
  DROP FOREIGN KEY `fk_fare_rules_to_stage`,
  ADD CONSTRAINT `fk_tnt_030_fk_fare_rules_to_stage` FOREIGN KEY (`business_id`, `to_stage_id`) REFERENCES `route_stages` (`business_id`, `id`);

-- goods_receipts -> branches.branch_id, purchase_orders.purchase_order_id
ALTER TABLE `goods_receipts`
  ADD KEY `fk_tnt_031_fk_grn_branch` (`business_id`, `branch_id`),
  DROP FOREIGN KEY `fk_grn_branch`,
  ADD CONSTRAINT `fk_tnt_031_fk_grn_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`),
  ADD KEY `fk_tnt_032_fk_grn_po` (`business_id`, `purchase_order_id`),
  DROP FOREIGN KEY `fk_grn_po`,
  ADD CONSTRAINT `fk_tnt_032_fk_grn_po` FOREIGN KEY (`business_id`, `purchase_order_id`) REFERENCES `purchase_orders` (`business_id`, `id`);

-- grocery_draft_lines -> items.item_id
ALTER TABLE `grocery_draft_lines`
  DROP FOREIGN KEY `fk_gdl_item`,
  ADD CONSTRAINT `fk_tnt_033_fk_gdl_item` FOREIGN KEY (`business_id`, `item_id`) REFERENCES `items` (`business_id`, `id`);

-- grocery_drafts -> branches.branch_id
ALTER TABLE `grocery_drafts`
  DROP FOREIGN KEY `fk_gd_branch`,
  ADD CONSTRAINT `fk_tnt_034_fk_gd_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`);

-- grocery_invoices -> branches.branch_id, sales.sale_id
ALTER TABLE `grocery_invoices`
  DROP FOREIGN KEY `fk_gi_branch`,
  ADD CONSTRAINT `fk_tnt_035_fk_gi_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`),
  ADD KEY `fk_tnt_036_fk_gi_sale` (`business_id`, `sale_id`),
  DROP FOREIGN KEY `fk_gi_sale`,
  ADD CONSTRAINT `fk_tnt_036_fk_gi_sale` FOREIGN KEY (`business_id`, `sale_id`) REFERENCES `sales` (`business_id`, `id`);

-- inventory_batches -> branches.branch_id, items.item_id, suppliers.supplier_id, supply_batches.supply_batch_id
ALTER TABLE `inventory_batches`
  ADD KEY `fk_tnt_037_fk_ib_branch` (`business_id`, `branch_id`),
  DROP FOREIGN KEY `fk_ib_branch`,
  ADD CONSTRAINT `fk_tnt_037_fk_ib_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`),
  DROP FOREIGN KEY `fk_ib_item`,
  ADD CONSTRAINT `fk_tnt_038_fk_ib_item` FOREIGN KEY (`business_id`, `item_id`) REFERENCES `items` (`business_id`, `id`),
  ADD KEY `fk_tnt_039_fk_ib_supplier` (`business_id`, `supplier_id`),
  DROP FOREIGN KEY `fk_ib_supplier`,
  ADD CONSTRAINT `fk_tnt_039_fk_ib_supplier` FOREIGN KEY (`business_id`, `supplier_id`) REFERENCES `suppliers` (`business_id`, `id`),
  ADD KEY `fk_tnt_040_fk_ib_supply_batch` (`business_id`, `supply_batch_id`),
  DROP FOREIGN KEY `fk_ib_supply_batch`,
  ADD CONSTRAINT `fk_tnt_040_fk_ib_supply_batch` FOREIGN KEY (`business_id`, `supply_batch_id`) REFERENCES `supply_batches` (`business_id`, `id`);

-- item_medicine_details -> items.item_id
ALTER TABLE `item_medicine_details`
  ADD KEY `fk_tnt_041_fk_imd_item` (`business_id`, `item_id`),
  DROP FOREIGN KEY `fk_imd_item`,
  ADD CONSTRAINT `fk_tnt_041_fk_imd_item` FOREIGN KEY (`business_id`, `item_id`) REFERENCES `items` (`business_id`, `id`);

-- item_pack_options -> items.item_id
ALTER TABLE `item_pack_options`
  DROP FOREIGN KEY `fk_item_pack_options_item`,
  ADD CONSTRAINT `fk_tnt_042_fk_item_pack_options_item` FOREIGN KEY (`business_id`, `item_id`) REFERENCES `items` (`business_id`, `id`) ON DELETE CASCADE;

-- items -> categories.category_id, items.variant_of_item_id
ALTER TABLE `items`
  ADD KEY `fk_tnt_043_fk_items_category` (`business_id`, `category_id`),
  DROP FOREIGN KEY `fk_items_category`,
  ADD CONSTRAINT `fk_tnt_043_fk_items_category` FOREIGN KEY (`business_id`, `category_id`) REFERENCES `categories` (`business_id`, `id`),
  ADD KEY `fk_tnt_044_fk_items_variant_parent` (`business_id`, `variant_of_item_id`),
  DROP FOREIGN KEY `fk_items_variant_parent`,
  ADD CONSTRAINT `fk_tnt_044_fk_items_variant_parent` FOREIGN KEY (`business_id`, `variant_of_item_id`) REFERENCES `items` (`business_id`, `id`);

-- kitchen_ticket_lines -> kitchen_tickets.ticket_id
ALTER TABLE `kitchen_ticket_lines`
  DROP FOREIGN KEY `fk_kitchen_ticket_lines_ticket`,
  ADD CONSTRAINT `fk_tnt_045_fk_kitchen_ticket_lines_ticket` FOREIGN KEY (`business_id`, `ticket_id`) REFERENCES `kitchen_tickets` (`business_id`, `id`);

-- loyalty_transactions -> credit_accounts.credit_account_id, sales.sale_id
ALTER TABLE `loyalty_transactions`
  ADD KEY `fk_tnt_046_fk_lt_account` (`business_id`, `credit_account_id`),
  DROP FOREIGN KEY `fk_lt_account`,
  ADD CONSTRAINT `fk_tnt_046_fk_lt_account` FOREIGN KEY (`business_id`, `credit_account_id`) REFERENCES `credit_accounts` (`business_id`, `id`),
  ADD KEY `fk_tnt_047_fk_lt_sale` (`business_id`, `sale_id`),
  DROP FOREIGN KEY `fk_lt_sale`,
  ADD CONSTRAINT `fk_tnt_047_fk_lt_sale` FOREIGN KEY (`business_id`, `sale_id`) REFERENCES `sales` (`business_id`, `id`);

-- menu_item_modifier_groups -> modifier_groups.group_id, menu_items.menu_item_id
ALTER TABLE `menu_item_modifier_groups`
  DROP FOREIGN KEY `fk_mimg_group`,
  ADD CONSTRAINT `fk_tnt_048_fk_mimg_group` FOREIGN KEY (`business_id`, `group_id`) REFERENCES `modifier_groups` (`business_id`, `id`),
  DROP FOREIGN KEY `fk_mimg_menu_item`,
  ADD CONSTRAINT `fk_tnt_049_fk_mimg_menu_item` FOREIGN KEY (`business_id`, `menu_item_id`) REFERENCES `menu_items` (`business_id`, `id`);

-- modifier_options -> modifier_groups.group_id
ALTER TABLE `modifier_options`
  DROP FOREIGN KEY `fk_modifier_options_group`,
  ADD CONSTRAINT `fk_tnt_050_fk_modifier_options_group` FOREIGN KEY (`business_id`, `group_id`) REFERENCES `modifier_groups` (`business_id`, `id`);

-- mpesa_stk_intents -> credit_accounts.credit_account_id, sales.sale_id
ALTER TABLE `mpesa_stk_intents`
  ADD KEY `fk_tnt_051_fk_stk_account` (`business_id`, `credit_account_id`),
  DROP FOREIGN KEY `fk_stk_account`,
  ADD CONSTRAINT `fk_tnt_051_fk_stk_account` FOREIGN KEY (`business_id`, `credit_account_id`) REFERENCES `credit_accounts` (`business_id`, `id`),
  ADD KEY `fk_tnt_052_fk_stk_sale` (`business_id`, `sale_id`),
  DROP FOREIGN KEY `fk_stk_sale`,
  ADD CONSTRAINT `fk_tnt_052_fk_stk_sale` FOREIGN KEY (`business_id`, `sale_id`) REFERENCES `sales` (`business_id`, `id`);

-- order_bill_lines -> order_bills.bill_id
ALTER TABLE `order_bill_lines`
  DROP FOREIGN KEY `fk_order_bill_lines_bill`,
  ADD CONSTRAINT `fk_tnt_053_fk_order_bill_lines_bill` FOREIGN KEY (`business_id`, `bill_id`) REFERENCES `order_bills` (`business_id`, `id`);

-- order_pad_items -> branches.branch_id, items.item_id
ALTER TABLE `order_pad_items`
  DROP FOREIGN KEY `fk_opi_branch`,
  ADD CONSTRAINT `fk_tnt_054_fk_opi_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`),
  DROP FOREIGN KEY `fk_opi_item`,
  ADD CONSTRAINT `fk_tnt_055_fk_opi_item` FOREIGN KEY (`business_id`, `item_id`) REFERENCES `items` (`business_id`, `id`);

-- payslips -> staff_profiles.staff_profile_id
ALTER TABLE `payslips`
  ADD KEY `fk_tnt_056_fk_payslips_profile` (`business_id`, `staff_profile_id`),
  DROP FOREIGN KEY `fk_payslips_profile`,
  ADD CONSTRAINT `fk_tnt_056_fk_payslips_profile` FOREIGN KEY (`business_id`, `staff_profile_id`) REFERENCES `staff_profiles` (`business_id`, `id`);

-- pharmacy_scheme_claims -> dispensing_records.record_id, pharmacy_schemes.scheme_id
ALTER TABLE `pharmacy_scheme_claims`
  DROP FOREIGN KEY `fk_pscl_record`,
  ADD CONSTRAINT `fk_tnt_057_fk_pscl_record` FOREIGN KEY (`business_id`, `record_id`) REFERENCES `dispensing_records` (`business_id`, `id`),
  ADD KEY `fk_tnt_058_fk_pscl_scheme` (`business_id`, `scheme_id`),
  DROP FOREIGN KEY `fk_pscl_scheme`,
  ADD CONSTRAINT `fk_tnt_058_fk_pscl_scheme` FOREIGN KEY (`business_id`, `scheme_id`) REFERENCES `pharmacy_schemes` (`business_id`, `id`);

-- pharmacy_supplier_licences -> suppliers.supplier_id
ALTER TABLE `pharmacy_supplier_licences`
  DROP FOREIGN KEY `fk_psl_supplier`,
  ADD CONSTRAINT `fk_tnt_059_fk_psl_supplier` FOREIGN KEY (`business_id`, `supplier_id`) REFERENCES `suppliers` (`business_id`, `id`);

-- pos_draft_lines -> pos_drafts.draft_id, items.item_id
ALTER TABLE `pos_draft_lines`
  ADD KEY `fk_tnt_060_fk_pdl_draft` (`business_id`, `draft_id`),
  DROP FOREIGN KEY `fk_pdl_draft`,
  ADD CONSTRAINT `fk_tnt_060_fk_pdl_draft` FOREIGN KEY (`business_id`, `draft_id`) REFERENCES `pos_drafts` (`business_id`, `id`) ON DELETE CASCADE,
  DROP FOREIGN KEY `fk_pdl_item`,
  ADD CONSTRAINT `fk_tnt_061_fk_pdl_item` FOREIGN KEY (`business_id`, `item_id`) REFERENCES `items` (`business_id`, `id`);

-- pos_drafts -> branches.branch_id, sales.sale_id, shifts.shift_id
ALTER TABLE `pos_drafts`
  DROP FOREIGN KEY `fk_pd_branch`,
  ADD CONSTRAINT `fk_tnt_062_fk_pd_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`),
  ADD KEY `fk_tnt_063_fk_pd_sale` (`business_id`, `sale_id`),
  DROP FOREIGN KEY `fk_pd_sale`,
  ADD CONSTRAINT `fk_tnt_063_fk_pd_sale` FOREIGN KEY (`business_id`, `sale_id`) REFERENCES `sales` (`business_id`, `id`),
  ADD KEY `fk_tnt_064_fk_pd_shift` (`business_id`, `shift_id`),
  DROP FOREIGN KEY `fk_pd_shift`,
  ADD CONSTRAINT `fk_tnt_064_fk_pd_shift` FOREIGN KEY (`business_id`, `shift_id`) REFERENCES `shifts` (`business_id`, `id`);

-- prescription_lines -> prescriptions.prescription_id
ALTER TABLE `prescription_lines`
  DROP FOREIGN KEY `fk_prescription_lines_rx`,
  ADD CONSTRAINT `fk_tnt_065_fk_prescription_lines_rx` FOREIGN KEY (`business_id`, `prescription_id`) REFERENCES `prescriptions` (`business_id`, `id`);

-- public_payment_claims -> credit_accounts.credit_account_id
ALTER TABLE `public_payment_claims`
  ADD KEY `fk_tnt_066_fk_ppc_account` (`business_id`, `credit_account_id`),
  DROP FOREIGN KEY `fk_ppc_account`,
  ADD CONSTRAINT `fk_tnt_066_fk_ppc_account` FOREIGN KEY (`business_id`, `credit_account_id`) REFERENCES `credit_accounts` (`business_id`, `id`);

-- purchase_orders -> branches.branch_id, suppliers.supplier_id
ALTER TABLE `purchase_orders`
  ADD KEY `fk_tnt_067_fk_po_branch` (`business_id`, `branch_id`),
  DROP FOREIGN KEY `fk_po_branch`,
  ADD CONSTRAINT `fk_tnt_067_fk_po_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`),
  DROP FOREIGN KEY `fk_po_supplier`,
  ADD CONSTRAINT `fk_tnt_068_fk_po_supplier` FOREIGN KEY (`business_id`, `supplier_id`) REFERENCES `suppliers` (`business_id`, `id`);

-- raw_purchase_sessions -> branches.branch_id, suppliers.supplier_id
ALTER TABLE `raw_purchase_sessions`
  ADD KEY `fk_tnt_069_fk_rps_branch` (`business_id`, `branch_id`),
  DROP FOREIGN KEY `fk_rps_branch`,
  ADD CONSTRAINT `fk_tnt_069_fk_rps_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`),
  ADD KEY `fk_tnt_070_fk_rps_supplier` (`business_id`, `supplier_id`),
  DROP FOREIGN KEY `fk_rps_supplier`,
  ADD CONSTRAINT `fk_tnt_070_fk_rps_supplier` FOREIGN KEY (`business_id`, `supplier_id`) REFERENCES `suppliers` (`business_id`, `id`);

-- refunds -> journal_entries.journal_entry_id, sales.sale_id
ALTER TABLE `refunds`
  ADD KEY `fk_tnt_071_fk_refunds_journal` (`business_id`, `journal_entry_id`),
  DROP FOREIGN KEY `fk_refunds_journal`,
  ADD CONSTRAINT `fk_tnt_071_fk_refunds_journal` FOREIGN KEY (`business_id`, `journal_entry_id`) REFERENCES `journal_entries` (`business_id`, `id`),
  ADD KEY `fk_tnt_072_fk_refunds_sale` (`business_id`, `sale_id`),
  DROP FOREIGN KEY `fk_refunds_sale`,
  ADD CONSTRAINT `fk_tnt_072_fk_refunds_sale` FOREIGN KEY (`business_id`, `sale_id`) REFERENCES `sales` (`business_id`, `id`);

-- restock_runs -> branches.branch_id
ALTER TABLE `restock_runs`
  ADD KEY `fk_tnt_073_fk_restock_run_branch` (`business_id`, `branch_id`),
  DROP FOREIGN KEY `fk_restock_run_branch`,
  ADD CONSTRAINT `fk_tnt_073_fk_restock_run_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`);

-- restock_suggestions -> items.item_id, suppliers.supplier_id
ALTER TABLE `restock_suggestions`
  ADD KEY `fk_tnt_074_fk_restock_sugg_item` (`business_id`, `item_id`),
  DROP FOREIGN KEY `fk_restock_sugg_item`,
  ADD CONSTRAINT `fk_tnt_074_fk_restock_sugg_item` FOREIGN KEY (`business_id`, `item_id`) REFERENCES `items` (`business_id`, `id`),
  ADD KEY `fk_tnt_075_fk_restock_sugg_supplier` (`business_id`, `supplier_id`),
  DROP FOREIGN KEY `fk_restock_sugg_supplier`,
  ADD CONSTRAINT `fk_tnt_075_fk_restock_sugg_supplier` FOREIGN KEY (`business_id`, `supplier_id`) REFERENCES `suppliers` (`business_id`, `id`);

-- route_stages -> routes.route_id
ALTER TABLE `route_stages`
  DROP FOREIGN KEY `fk_route_stages_route`,
  ADD CONSTRAINT `fk_tnt_076_fk_route_stages_route` FOREIGN KEY (`business_id`, `route_id`) REFERENCES `routes` (`business_id`, `id`);

-- salaries -> staff_profiles.staff_profile_id
ALTER TABLE `salaries`
  ADD KEY `fk_tnt_077_fk_salaries_profile` (`business_id`, `staff_profile_id`),
  DROP FOREIGN KEY `fk_salaries_profile`,
  ADD CONSTRAINT `fk_tnt_077_fk_salaries_profile` FOREIGN KEY (`business_id`, `staff_profile_id`) REFERENCES `staff_profiles` (`business_id`, `id`);

-- salary_advance_repayments -> salary_advances.advance_id, payslips.payslip_id
ALTER TABLE `salary_advance_repayments`
  ADD KEY `fk_tnt_078_fk_advance_repayments_advance` (`business_id`, `advance_id`),
  DROP FOREIGN KEY `fk_advance_repayments_advance`,
  ADD CONSTRAINT `fk_tnt_078_fk_advance_repayments_advance` FOREIGN KEY (`business_id`, `advance_id`) REFERENCES `salary_advances` (`business_id`, `id`),
  ADD KEY `fk_tnt_079_fk_advance_repayments_payslip` (`business_id`, `payslip_id`),
  DROP FOREIGN KEY `fk_advance_repayments_payslip`,
  ADD CONSTRAINT `fk_tnt_079_fk_advance_repayments_payslip` FOREIGN KEY (`business_id`, `payslip_id`) REFERENCES `payslips` (`business_id`, `id`);

-- salary_advances -> payslips.repaid_in_payslip_id, staff_profiles.staff_profile_id
ALTER TABLE `salary_advances`
  ADD KEY `fk_tnt_080_fk_salary_advances_payslip` (`business_id`, `repaid_in_payslip_id`),
  DROP FOREIGN KEY `fk_salary_advances_payslip`,
  ADD CONSTRAINT `fk_tnt_080_fk_salary_advances_payslip` FOREIGN KEY (`business_id`, `repaid_in_payslip_id`) REFERENCES `payslips` (`business_id`, `id`),
  ADD KEY `fk_tnt_081_fk_salary_advances_profile` (`business_id`, `staff_profile_id`),
  DROP FOREIGN KEY `fk_salary_advances_profile`,
  ADD CONSTRAINT `fk_tnt_081_fk_salary_advances_profile` FOREIGN KEY (`business_id`, `staff_profile_id`) REFERENCES `staff_profiles` (`business_id`, `id`);

-- sales -> branches.branch_id, customers.customer_id, journal_entries.journal_entry_id, shifts.shift_id, journal_entries.void_journal_entry_id
ALTER TABLE `sales`
  DROP FOREIGN KEY `fk_sales_branch`,
  ADD CONSTRAINT `fk_tnt_082_fk_sales_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`),
  DROP FOREIGN KEY `fk_sales_customer`,
  ADD CONSTRAINT `fk_tnt_083_fk_sales_customer` FOREIGN KEY (`business_id`, `customer_id`) REFERENCES `customers` (`business_id`, `id`),
  ADD KEY `fk_tnt_084_fk_sales_journal` (`business_id`, `journal_entry_id`),
  DROP FOREIGN KEY `fk_sales_journal`,
  ADD CONSTRAINT `fk_tnt_084_fk_sales_journal` FOREIGN KEY (`business_id`, `journal_entry_id`) REFERENCES `journal_entries` (`business_id`, `id`),
  ADD KEY `fk_tnt_085_fk_sales_shift` (`business_id`, `shift_id`),
  DROP FOREIGN KEY `fk_sales_shift`,
  ADD CONSTRAINT `fk_tnt_085_fk_sales_shift` FOREIGN KEY (`business_id`, `shift_id`) REFERENCES `shifts` (`business_id`, `id`),
  ADD KEY `fk_tnt_086_fk_sales_void_je` (`business_id`, `void_journal_entry_id`),
  DROP FOREIGN KEY `fk_sales_void_je`,
  ADD CONSTRAINT `fk_tnt_086_fk_sales_void_je` FOREIGN KEY (`business_id`, `void_journal_entry_id`) REFERENCES `journal_entries` (`business_id`, `id`);

-- sales_credit_notes -> sales_invoices.invoice_id
ALTER TABLE `sales_credit_notes`
  ADD KEY `fk_tnt_087_fk_sales_credit_notes_invoice` (`business_id`, `invoice_id`),
  DROP FOREIGN KEY `fk_sales_credit_notes_invoice`,
  ADD CONSTRAINT `fk_tnt_087_fk_sales_credit_notes_invoice` FOREIGN KEY (`business_id`, `invoice_id`) REFERENCES `sales_invoices` (`business_id`, `id`);

-- sales_order_lines -> sales_orders.order_id
ALTER TABLE `sales_order_lines`
  ADD KEY `fk_tnt_088_fk_sales_order_lines_order` (`business_id`, `order_id`),
  DROP FOREIGN KEY `fk_sales_order_lines_order`,
  ADD CONSTRAINT `fk_tnt_088_fk_sales_order_lines_order` FOREIGN KEY (`business_id`, `order_id`) REFERENCES `sales_orders` (`business_id`, `id`);

-- sales_receipts -> sales_invoices.invoice_id
ALTER TABLE `sales_receipts`
  ADD KEY `fk_tnt_089_fk_sales_receipts_invoice` (`business_id`, `invoice_id`),
  DROP FOREIGN KEY `fk_sales_receipts_invoice`,
  ADD CONSTRAINT `fk_tnt_089_fk_sales_receipts_invoice` FOREIGN KEY (`business_id`, `invoice_id`) REFERENCES `sales_invoices` (`business_id`, `id`);

-- selling_prices -> branches.branch_id, items.item_id
ALTER TABLE `selling_prices`
  ADD KEY `fk_tnt_090_fk_selling_prices_branch` (`business_id`, `branch_id`),
  DROP FOREIGN KEY `fk_selling_prices_branch`,
  ADD CONSTRAINT `fk_tnt_090_fk_selling_prices_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`),
  DROP FOREIGN KEY `fk_selling_prices_item`,
  ADD CONSTRAINT `fk_tnt_091_fk_selling_prices_item` FOREIGN KEY (`business_id`, `item_id`) REFERENCES `items` (`business_id`, `id`) ON DELETE CASCADE;

-- service_resources -> branches.branch_id
ALTER TABLE `service_resources`
  DROP FOREIGN KEY `fk_service_resources_branch`,
  ADD CONSTRAINT `fk_tnt_092_fk_service_resources_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`);

-- service_staff -> staff_profiles.staff_profile_id, services.service_id
ALTER TABLE `service_staff`
  DROP FOREIGN KEY `fk_service_staff_profile`,
  ADD CONSTRAINT `fk_tnt_093_fk_service_staff_profile` FOREIGN KEY (`business_id`, `staff_profile_id`) REFERENCES `staff_profiles` (`business_id`, `id`),
  ADD KEY `fk_tnt_094_fk_service_staff_service` (`business_id`, `service_id`),
  DROP FOREIGN KEY `fk_service_staff_service`,
  ADD CONSTRAINT `fk_tnt_094_fk_service_staff_service` FOREIGN KEY (`business_id`, `service_id`) REFERENCES `services` (`business_id`, `id`);

-- services -> service_categories.category_id
ALTER TABLE `services`
  DROP FOREIGN KEY `fk_services_category`,
  ADD CONSTRAINT `fk_tnt_095_fk_services_category` FOREIGN KEY (`business_id`, `category_id`) REFERENCES `service_categories` (`business_id`, `id`);

-- shift_handovers -> shifts.shift_id
ALTER TABLE `shift_handovers`
  ADD KEY `fk_tnt_096_fk_shift_handovers_shift` (`business_id`, `shift_id`),
  DROP FOREIGN KEY `fk_shift_handovers_shift`,
  ADD CONSTRAINT `fk_tnt_096_fk_shift_handovers_shift` FOREIGN KEY (`business_id`, `shift_id`) REFERENCES `shifts` (`business_id`, `id`);

-- shift_till_transfers -> shifts.shift_id
ALTER TABLE `shift_till_transfers`
  ADD KEY `fk_tnt_097_fk_shift_till_transfers_shift` (`business_id`, `shift_id`),
  DROP FOREIGN KEY `fk_shift_till_transfers_shift`,
  ADD CONSTRAINT `fk_tnt_097_fk_shift_till_transfers_shift` FOREIGN KEY (`business_id`, `shift_id`) REFERENCES `shifts` (`business_id`, `id`);

-- shifts -> branches.branch_id, journal_entries.close_journal_entry_id
ALTER TABLE `shifts`
  DROP FOREIGN KEY `fk_shifts_branch`,
  ADD CONSTRAINT `fk_tnt_098_fk_shifts_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`),
  ADD KEY `fk_tnt_099_fk_shifts_close_je` (`business_id`, `close_journal_entry_id`),
  DROP FOREIGN KEY `fk_shifts_close_je`,
  ADD CONSTRAINT `fk_tnt_099_fk_shifts_close_je` FOREIGN KEY (`business_id`, `close_journal_entry_id`) REFERENCES `journal_entries` (`business_id`, `id`);

-- staff_ledger_entries -> staff_profiles.staff_profile_id
ALTER TABLE `staff_ledger_entries`
  DROP FOREIGN KEY `fk_staff_ledger_profile`,
  ADD CONSTRAINT `fk_tnt_100_fk_staff_ledger_profile` FOREIGN KEY (`business_id`, `staff_profile_id`) REFERENCES `staff_profiles` (`business_id`, `id`);

-- stock_adjustment_requests -> branches.branch_id, items.item_id
ALTER TABLE `stock_adjustment_requests`
  ADD KEY `fk_tnt_101_fk_sar_branch` (`business_id`, `branch_id`),
  DROP FOREIGN KEY `fk_sar_branch`,
  ADD CONSTRAINT `fk_tnt_101_fk_sar_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`),
  ADD KEY `fk_tnt_102_fk_sar_item` (`business_id`, `item_id`),
  DROP FOREIGN KEY `fk_sar_item`,
  ADD CONSTRAINT `fk_tnt_102_fk_sar_item` FOREIGN KEY (`business_id`, `item_id`) REFERENCES `items` (`business_id`, `id`);

-- stock_movements -> inventory_batches.batch_id, branches.branch_id, items.item_id
ALTER TABLE `stock_movements`
  ADD KEY `fk_tnt_103_fk_sm_batch` (`business_id`, `batch_id`),
  DROP FOREIGN KEY `fk_sm_batch`,
  ADD CONSTRAINT `fk_tnt_103_fk_sm_batch` FOREIGN KEY (`business_id`, `batch_id`) REFERENCES `inventory_batches` (`business_id`, `id`),
  ADD KEY `fk_tnt_104_fk_sm_branch` (`business_id`, `branch_id`),
  DROP FOREIGN KEY `fk_sm_branch`,
  ADD CONSTRAINT `fk_tnt_104_fk_sm_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`),
  DROP FOREIGN KEY `fk_sm_item`,
  ADD CONSTRAINT `fk_tnt_105_fk_sm_item` FOREIGN KEY (`business_id`, `item_id`) REFERENCES `items` (`business_id`, `id`);

-- stock_take_restock_items -> daily_stock_audits.daily_audit_id, items.item_id, suppliers.supplier_id
ALTER TABLE `stock_take_restock_items`
  DROP FOREIGN KEY `fk_restock_daily_audit`,
  ADD CONSTRAINT `fk_tnt_106_fk_restock_daily_audit` FOREIGN KEY (`business_id`, `daily_audit_id`) REFERENCES `daily_stock_audits` (`business_id`, `id`),
  ADD KEY `fk_tnt_107_fk_restock_item` (`business_id`, `item_id`),
  DROP FOREIGN KEY `fk_restock_item`,
  ADD CONSTRAINT `fk_tnt_107_fk_restock_item` FOREIGN KEY (`business_id`, `item_id`) REFERENCES `items` (`business_id`, `id`),
  DROP FOREIGN KEY `fk_restock_supplier`,
  ADD CONSTRAINT `fk_tnt_108_fk_restock_supplier` FOREIGN KEY (`business_id`, `supplier_id`) REFERENCES `suppliers` (`business_id`, `id`);

-- stock_take_sessions -> branches.branch_id, daily_stock_audits.daily_audit_id
ALTER TABLE `stock_take_sessions`
  ADD KEY `fk_tnt_109_fk_stake_sessions_branch` (`business_id`, `branch_id`),
  DROP FOREIGN KEY `fk_stake_sessions_branch`,
  ADD CONSTRAINT `fk_tnt_109_fk_stake_sessions_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`),
  ADD KEY `fk_tnt_110_fk_stock_take_session_daily_audit` (`business_id`, `daily_audit_id`),
  DROP FOREIGN KEY `fk_stock_take_session_daily_audit`,
  ADD CONSTRAINT `fk_tnt_110_fk_stock_take_session_daily_audit` FOREIGN KEY (`business_id`, `daily_audit_id`) REFERENCES `daily_stock_audits` (`business_id`, `id`);

-- stock_transfers -> branches.from_branch_id, branches.to_branch_id
ALTER TABLE `stock_transfers`
  ADD KEY `fk_tnt_111_fk_stock_transfers_from_branch` (`business_id`, `from_branch_id`),
  DROP FOREIGN KEY `fk_stock_transfers_from_branch`,
  ADD CONSTRAINT `fk_tnt_111_fk_stock_transfers_from_branch` FOREIGN KEY (`business_id`, `from_branch_id`) REFERENCES `branches` (`business_id`, `id`),
  ADD KEY `fk_tnt_112_fk_stock_transfers_to_branch` (`business_id`, `to_branch_id`),
  DROP FOREIGN KEY `fk_stock_transfers_to_branch`,
  ADD CONSTRAINT `fk_tnt_112_fk_stock_transfers_to_branch` FOREIGN KEY (`business_id`, `to_branch_id`) REFERENCES `branches` (`business_id`, `id`);

-- stocktake_checklist_items -> items.item_id
ALTER TABLE `stocktake_checklist_items`
  DROP FOREIGN KEY `fk_checklist_item`,
  ADD CONSTRAINT `fk_tnt_113_fk_checklist_item` FOREIGN KEY (`business_id`, `item_id`) REFERENCES `items` (`business_id`, `id`);

-- store_room_movements -> branches.branch_id
ALTER TABLE `store_room_movements`
  ADD KEY `fk_tnt_114_fk_srm_branch` (`business_id`, `branch_id`),
  DROP FOREIGN KEY `fk_srm_branch`,
  ADD CONSTRAINT `fk_tnt_114_fk_srm_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`);

-- supplier_invoices -> goods_receipts.goods_receipt_id, raw_purchase_sessions.raw_purchase_session_id, suppliers.supplier_id
ALTER TABLE `supplier_invoices`
  ADD KEY `fk_tnt_115_fk_si_grn` (`business_id`, `goods_receipt_id`),
  DROP FOREIGN KEY `fk_si_grn`,
  ADD CONSTRAINT `fk_tnt_115_fk_si_grn` FOREIGN KEY (`business_id`, `goods_receipt_id`) REFERENCES `goods_receipts` (`business_id`, `id`),
  ADD KEY `fk_tnt_116_fk_si_rps` (`business_id`, `raw_purchase_session_id`),
  DROP FOREIGN KEY `fk_si_rps`,
  ADD CONSTRAINT `fk_tnt_116_fk_si_rps` FOREIGN KEY (`business_id`, `raw_purchase_session_id`) REFERENCES `raw_purchase_sessions` (`business_id`, `id`),
  DROP FOREIGN KEY `fk_si_supplier`,
  ADD CONSTRAINT `fk_tnt_117_fk_si_supplier` FOREIGN KEY (`business_id`, `supplier_id`) REFERENCES `suppliers` (`business_id`, `id`);

-- supplier_order_activities -> purchase_orders.purchase_order_id, suppliers.supplier_id
ALTER TABLE `supplier_order_activities`
  DROP FOREIGN KEY `fk_supplier_order_activity_order`,
  ADD CONSTRAINT `fk_tnt_118_fk_supplier_order_activity_order` FOREIGN KEY (`business_id`, `purchase_order_id`) REFERENCES `purchase_orders` (`business_id`, `id`) ON DELETE CASCADE,
  DROP FOREIGN KEY `fk_supplier_order_activity_supplier`,
  ADD CONSTRAINT `fk_tnt_119_fk_supplier_order_activity_supplier` FOREIGN KEY (`business_id`, `supplier_id`) REFERENCES `suppliers` (`business_id`, `id`);

-- supplier_payments -> suppliers.supplier_id
ALTER TABLE `supplier_payments`
  DROP FOREIGN KEY `fk_sp_supplier`,
  ADD CONSTRAINT `fk_tnt_120_fk_sp_supplier` FOREIGN KEY (`business_id`, `supplier_id`) REFERENCES `suppliers` (`business_id`, `id`);

-- supplier_payout_phone_verifications -> suppliers.supplier_id
ALTER TABLE `supplier_payout_phone_verifications`
  DROP FOREIGN KEY `fk_spp_verif_supplier`,
  ADD CONSTRAINT `fk_tnt_121_fk_spp_verif_supplier` FOREIGN KEY (`business_id`, `supplier_id`) REFERENCES `suppliers` (`business_id`, `id`);

-- supply_batch_expenses -> supply_batches.supply_batch_id
ALTER TABLE `supply_batch_expenses`
  ADD KEY `fk_tnt_122_fk_sbe_supply_batch` (`business_id`, `supply_batch_id`),
  DROP FOREIGN KEY `fk_sbe_supply_batch`,
  ADD CONSTRAINT `fk_tnt_122_fk_sbe_supply_batch` FOREIGN KEY (`business_id`, `supply_batch_id`) REFERENCES `supply_batches` (`business_id`, `id`);

-- supply_batches -> branches.branch_id, suppliers.supplier_id
ALTER TABLE `supply_batches`
  ADD KEY `fk_tnt_123_fk_sb_branch` (`business_id`, `branch_id`),
  DROP FOREIGN KEY `fk_sb_branch`,
  ADD CONSTRAINT `fk_tnt_123_fk_sb_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`),
  DROP FOREIGN KEY `fk_sb_supplier`,
  ADD CONSTRAINT `fk_tnt_124_fk_sb_supplier` FOREIGN KEY (`business_id`, `supplier_id`) REFERENCES `suppliers` (`business_id`, `id`);

-- till_access_requests -> branches.branch_id
ALTER TABLE `till_access_requests`
  DROP FOREIGN KEY `fk_till_access_branch`,
  ADD CONSTRAINT `fk_tnt_125_fk_till_access_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`);

-- till_devices -> branches.branch_id
ALTER TABLE `till_devices`
  DROP FOREIGN KEY `fk_till_devices_branch`,
  ADD CONSTRAINT `fk_tnt_126_fk_till_devices_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`);

-- trip_crew -> trips.trip_id
ALTER TABLE `trip_crew`
  ADD KEY `fk_tnt_127_fk_trip_crew_trip` (`business_id`, `trip_id`),
  DROP FOREIGN KEY `fk_trip_crew_trip`,
  ADD CONSTRAINT `fk_tnt_127_fk_trip_crew_trip` FOREIGN KEY (`business_id`, `trip_id`) REFERENCES `trips` (`business_id`, `id`);

-- trips -> routes.route_id, vehicles.vehicle_id
ALTER TABLE `trips`
  DROP FOREIGN KEY `fk_trips_route`,
  ADD CONSTRAINT `fk_tnt_128_fk_trips_route` FOREIGN KEY (`business_id`, `route_id`) REFERENCES `routes` (`business_id`, `id`),
  DROP FOREIGN KEY `fk_trips_vehicle`,
  ADD CONSTRAINT `fk_tnt_129_fk_trips_vehicle` FOREIGN KEY (`business_id`, `vehicle_id`) REFERENCES `vehicles` (`business_id`, `id`);

-- users -> branches.branch_id
ALTER TABLE `users`
  ADD KEY `fk_tnt_130_fk_users_branch` (`business_id`, `branch_id`),
  DROP FOREIGN KEY `fk_users_branch`,
  ADD CONSTRAINT `fk_tnt_130_fk_users_branch` FOREIGN KEY (`business_id`, `branch_id`) REFERENCES `branches` (`business_id`, `id`);

-- vehicle_documents -> vehicles.vehicle_id
ALTER TABLE `vehicle_documents`
  ADD KEY `fk_tnt_131_fk_vehicle_documents_vehicle` (`business_id`, `vehicle_id`),
  DROP FOREIGN KEY `fk_vehicle_documents_vehicle`,
  ADD CONSTRAINT `fk_tnt_131_fk_vehicle_documents_vehicle` FOREIGN KEY (`business_id`, `vehicle_id`) REFERENCES `vehicles` (`business_id`, `id`);

-- vehicles -> vehicle_owners.owner_id
ALTER TABLE `vehicles`
  DROP FOREIGN KEY `fk_vehicles_owner`,
  ADD CONSTRAINT `fk_tnt_132_fk_vehicles_owner` FOREIGN KEY (`business_id`, `owner_id`) REFERENCES `vehicle_owners` (`business_id`, `id`);

-- wallet_transactions -> credit_accounts.credit_account_id, sales.sale_id
ALTER TABLE `wallet_transactions`
  ADD KEY `fk_tnt_133_fk_wt_account` (`business_id`, `credit_account_id`),
  DROP FOREIGN KEY `fk_wt_account`,
  ADD CONSTRAINT `fk_tnt_133_fk_wt_account` FOREIGN KEY (`business_id`, `credit_account_id`) REFERENCES `credit_accounts` (`business_id`, `id`),
  ADD KEY `fk_tnt_134_fk_wt_sale` (`business_id`, `sale_id`),
  DROP FOREIGN KEY `fk_wt_sale`,
  ADD CONSTRAINT `fk_tnt_134_fk_wt_sale` FOREIGN KEY (`business_id`, `sale_id`) REFERENCES `sales` (`business_id`, `id`);

-- web_carts -> branches.catalog_branch_id
ALTER TABLE `web_carts`
  ADD KEY `fk_tnt_135_fk_web_carts_catalog_branch` (`business_id`, `catalog_branch_id`),
  DROP FOREIGN KEY `fk_web_carts_catalog_branch`,
  ADD CONSTRAINT `fk_tnt_135_fk_web_carts_catalog_branch` FOREIGN KEY (`business_id`, `catalog_branch_id`) REFERENCES `branches` (`business_id`, `id`);

-- web_orders -> branches.catalog_branch_id
ALTER TABLE `web_orders`
  ADD KEY `fk_tnt_136_fk_web_orders_catalog_branch` (`business_id`, `catalog_branch_id`),
  DROP FOREIGN KEY `fk_web_orders_catalog_branch`,
  ADD CONSTRAINT `fk_tnt_136_fk_web_orders_catalog_branch` FOREIGN KEY (`business_id`, `catalog_branch_id`) REFERENCES `branches` (`business_id`, `id`);

-- webhook_deliveries -> webhook_subscriptions.subscription_id
ALTER TABLE `webhook_deliveries`
  ADD KEY `fk_tnt_137_fk_webhook_deliveries_subscription` (`business_id`, `subscription_id`),
  DROP FOREIGN KEY `fk_webhook_deliveries_subscription`,
  ADD CONSTRAINT `fk_tnt_137_fk_webhook_deliveries_subscription` FOREIGN KEY (`business_id`, `subscription_id`) REFERENCES `webhook_subscriptions` (`business_id`, `id`);

-- F-01 remaining (NOT in this migration deliberately):
--   * 56 tenant-owned child tables needing a new business_id column and backfill.
--   * 5 SET NULL relationships (cannot null a NOT NULL business_id via a composite FK).
--   * marketplace identities / escrow, nullable-scope and identity/roles tables.
--   * 88 direct-tenant tables that still have no FK from business_id to businesses (F-01b).
