package zelisline.ub.desktop.api.dto;

import java.util.List;

/**
 * Accepted invoice ids are stamped as synced on the till. Rejected ids stay
 * local and are retried; a payment whose sale has not reached the cloud yet is
 * rejected here and retried after the sale ingest.
 */
public record GroceryInvoiceSyncAck(List<String> acceptedIds, List<String> rejectedIds) {}
