package zelisline.ub.identity.api.dto;

/**
 * {@code status}: {@code pending} (waits for an admin), {@code applied} (nobody else can approve,
 * so it took effect) or {@code unchanged} (already the number on file).
 */
public record PhoneChangeResponse(String status, String phoneHint) {
}
