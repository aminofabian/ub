package zelisline.ub.desktop.api.dto;

import java.util.List;

/**
 * Accepted movements are stamped as synced on the till. Rejected ones (an
 * unknown item/branch, a foreign tenant's id, or a reference type the cloud
 * does not accept) stay unsent and are retried.
 */
public record InventoryMovementPushAck(List<String> acceptedIds, List<String> rejectedIds) {}
