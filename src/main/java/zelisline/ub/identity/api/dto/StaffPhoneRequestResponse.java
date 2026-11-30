package zelisline.ub.identity.api.dto;

import java.time.Instant;

/** A pending staff phone number, for approvers with users.update. */
public record StaffPhoneRequestResponse(
        String id,
        String userId,
        String userName,
        String userEmail,
        String phone,
        String currentPhone,
        Instant requestedAt
) {
}
