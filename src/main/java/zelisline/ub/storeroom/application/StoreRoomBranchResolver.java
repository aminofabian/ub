package zelisline.ub.storeroom.application;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.tenancy.application.BranchResolutionService;

/**
 * Chooses the branch whose store room an operation is reading or writing.
 *
 * <p>Store rooms are per branch. A branch-locked role may only touch its own
 * branch; an owner may pick any branch this business has. When the caller names
 * no branch, the signed-in user's branch and then the shop's default are used.
 */
@Service
@RequiredArgsConstructor
public class StoreRoomBranchResolver {

    private final BranchResolutionService branchResolutionService;

    public String resolve(
            String businessId,
            String requestedBranchId,
            String sessionBranchId,
            String actorRoleId
    ) {
        String requested = blankToNull(requestedBranchId);
        if (branchResolutionService.isBranchLockedRole(actorRoleId)) {
            String assigned = blankToNull(sessionBranchId);
            if (assigned == null) {
                throw new ResponseStatusException(
                        HttpStatus.FORBIDDEN,
                        "Your account needs a shop location. Ask an owner to assign you a branch, then try again.");
            }
            if (requested != null && !requested.equals(assigned)) {
                throw new ResponseStatusException(
                        HttpStatus.FORBIDDEN,
                        "You can only operate on your assigned branch. Branch switching is disabled for your role.");
            }
            return assigned;
        }

        String effective = branchResolutionService.resolveEffectiveBranch(
                businessId, requested, actorRoleId);
        if (effective != null && !effective.isBlank()) {
            return effective;
        }
        String session = blankToNull(sessionBranchId);
        if (session != null) {
            String fromSession = branchResolutionService.resolveEffectiveBranch(
                    businessId, session, actorRoleId);
            if (fromSession != null && !fromSession.isBlank()) {
                return fromSession;
            }
        }
        String fallback = branchResolutionService.resolveDefaultBranch(businessId);
        if (fallback == null || fallback.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "This shop has no location to store from yet. Add a branch first.");
        }
        return fallback;
    }

    /** A movement already knows its branch; this still stops a branch-locked role reading another. */
    public void requireAccessToBranch(
            String branchId,
            String sessionBranchId,
            String actorRoleId
    ) {
        if (branchId == null || branchId.isBlank()
                || !branchResolutionService.isBranchLockedRole(actorRoleId)) {
            return;
        }
        String assigned = blankToNull(sessionBranchId);
        if (assigned == null || !assigned.equals(branchId)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "You can only operate on your assigned branch. Branch switching is disabled for your role.");
        }
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
