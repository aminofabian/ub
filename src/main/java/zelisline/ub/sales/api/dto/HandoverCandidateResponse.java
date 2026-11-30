package zelisline.ub.sales.api.dto;

/** A colleague who could take this till: active, allowed to open shifts, and working this branch. */
public record HandoverCandidateResponse(String userId, String name) {
}
