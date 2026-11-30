package zelisline.ub.identity.api.dto;

import java.time.Instant;

public record ProfileUnlockResponse(boolean unlocked, Instant unlockedUntil) {
}
