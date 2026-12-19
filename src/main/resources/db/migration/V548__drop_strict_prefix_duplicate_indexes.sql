-- F-09: remove non-unique indexes that are strict left prefixes of a longer
-- index on the same table. The longer index serves every lookup the prefix
-- could serve; removing the shorter form saves write amplification and space.
-- The list was derived from the schema after V547. Review performance_schema
-- index usage before rerunning on a busy primary if needed.

ALTER TABLE `aisles` DROP INDEX `idx_aisles_business`;
ALTER TABLE `api_keys` DROP INDEX `idx_api_keys_business`;
ALTER TABLE `categories` DROP INDEX `idx_categories_business`;
ALTER TABLE `category_supplier_links` DROP INDEX `idx_csl_business`;
ALTER TABLE `domain_offer_orders` DROP INDEX `idx_domain_offer_business`;
ALTER TABLE `domain_orders` DROP INDEX `idx_domain_orders_business`;
ALTER TABLE `expenses` DROP INDEX `idx_expenses_business_source`;
ALTER TABLE `grocery_draft_lines` DROP INDEX `idx_gdl_draft`;
ALTER TABLE `item_types` DROP INDEX `idx_item_types_business`;
ALTER TABLE `journal_entries` DROP INDEX `idx_journal_entries_business_source`;
ALTER TABLE `ledger_accounts` DROP INDEX `idx_ledger_accounts_business`;
ALTER TABLE `merchant_onboarding_send` DROP INDEX `idx_mos_business_step`;
ALTER TABLE `mv_inventory_snapshot` DROP INDEX `idx_mvin_branch`, DROP INDEX `idx_mvin_business`;
ALTER TABLE `mv_sales_daily` DROP INDEX `idx_mvsd_business_branch_day`;
ALTER TABLE `pos_draft_lines` DROP INDEX `idx_pdl_draft`;
ALTER TABLE `restock_suggestions` DROP INDEX `idx_restock_sugg_run`;
ALTER TABLE `room_types` DROP INDEX `ix_room_types_business_branch`;
ALTER TABLE `sale_payments` DROP INDEX `idx_sale_payments_sale`;
ALTER TABLE `sales_credit_notes` DROP INDEX `fk_tntbiz_058_sales_credit_notes`;
ALTER TABLE `sales_order_lines` DROP INDEX `fk_tntbiz_060_sales_order_lines`;
ALTER TABLE `sales_receipts` DROP INDEX `fk_tntbiz_062_sales_receipts`;
ALTER TABLE `shift_denominations` DROP INDEX `idx_shift_denominations_shift`;
ALTER TABLE `stock_take_lines` DROP INDEX `idx_stake_lines_session`;
ALTER TABLE `stock_take_sessions` DROP INDEX `idx_stake_sessions_business`;
ALTER TABLE `stock_transfers` DROP INDEX `idx_stock_transfers_business`;
ALTER TABLE `subscription_expiry_campaign_deliveries` DROP INDEX `idx_subscription_expiry_deliveries_campaign`;
ALTER TABLE `support_message_reactions` DROP INDEX `idx_support_reaction_msg`;
ALTER TABLE `user_item_types` DROP INDEX `idx_uit_user`;
ALTER TABLE `user_oauth_identities` DROP INDEX `idx_uoi_user`;
ALTER TABLE `user_sessions` DROP INDEX `idx_user_sessions_business`;
ALTER TABLE `web_cart_lines` DROP INDEX `idx_web_cart_lines_cart`;
ALTER TABLE `web_carts` DROP INDEX `idx_web_carts_business`;
ALTER TABLE `webhook_subscriptions` DROP INDEX `idx_webhook_subscriptions_business`;

-- Add near the end of a migration window; building is not needed for DROP INDEX.
