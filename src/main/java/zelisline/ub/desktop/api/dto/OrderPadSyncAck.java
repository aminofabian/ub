package zelisline.ub.desktop.api.dto;

import java.util.List;

/**
 * Accepted order-pad ids are stamped as synced on the till. Rejected ids stay
 * local and are retried; the till never assumes a row arrived.
 */
public record OrderPadSyncAck(List<String> acceptedIds, List<String> rejectedIds) {}
