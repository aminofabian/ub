package zelisline.ub.desktop.application;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.desktop.api.dto.ClerkPolicyRequest;
import zelisline.ub.tenancy.api.dto.BranchReceiptSettingsPatch;
import zelisline.ub.tenancy.api.dto.BranchResponse;
import zelisline.ub.tenancy.api.dto.PatchBranchRequest;
import zelisline.ub.tenancy.application.TenancyService;
import zelisline.ub.tenancy.repository.BranchRepository;

/**
 * Desktop only. A branch patch that carries receipt settings is written to the
 * online shop before it is saved locally.
 *
 * <p>The master sync is cloud→till for branch receipt settings. A local edit
 * made only through {@code PATCH /api/v1/branches/{id}} was therefore replaced
 * by the next full sync. This path makes the online shop the shared owner
 * first; if the online shop cannot be reached or refuses the change, the local
 * row is left unchanged rather than silently diverging. A till with no
 * online-shop link keeps editing locally.
 *
 * <p>The dedicated {@link #save} entry point is the clerk's four sell/forward/
 * print switches (ADR 0089). {@link #saveBranchPatch} covers the rest of the
 * receipt settings when the desktop frontend sends a branch patch that includes
 * a receipt object (ADR 0090). Other branch fields sent without a receipt keep
 * the existing local-only path.
 */
@Service
@Profile("desktop")
@RequiredArgsConstructor
public class DesktopClerkPolicyService {

    private final BranchRepository branchRepository;
    private final TenancyService tenancyService;
    private final CloudSyncSession cloudSyncSession;
    private final RestClient.Builder restClientBuilder;

    public BranchResponse save(
            String businessId,
            String branchId,
            ClerkPolicyRequest request,
            String actorRoleId
    ) {
        BranchReceiptSettingsPatch receipt = BranchReceiptSettingsPatch.clerkPolicy(
                request.sellEnabled(),
                request.forwardEnabled(),
                request.printReceipt(),
                request.printUserId() == null ? "" : request.printUserId().trim());
        PatchBranchRequest patch = new PatchBranchRequest(null, null, receipt, null);
        return saveBranchPatch(businessId, branchId, patch, actorRoleId);
    }

    /**
     * Apply a desktop branch patch. A receipt patch is sent to the online shop
     * first when linked; a name/address-only patch uses the same cloud-first
     * path when this entry point is called directly, but the desktop frontend
     * routes only receipt patches here.
     */
    public BranchResponse saveBranchPatch(
            String businessId,
            String branchId,
            PatchBranchRequest patch,
            String actorRoleId
    ) {
        if (patch == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No branch changes supplied");
        }
        branchRepository
                .findByIdAndBusinessIdAndDeletedAtIsNull(branchId, businessId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Branch not found"));

        BranchReceiptSettingsPatch receipt = patch.receipt();
        if (receipt != null && receipt.touchesClerkCounter()) {
            tenancyService.assertMayChangeClerkCounter(actorRoleId);
            if (Boolean.FALSE.equals(receipt.clerkSellEnabled())
                    && Boolean.FALSE.equals(receipt.clerkForwardEnabled())) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "The clerk counter needs selling or forwarding.");
            }
        }

        CloudSyncSession.Session session = cloudSyncSession.load().orElse(null);
        if (session != null) {
            pushToCloud(session, branchId, patch);
        }
        return tenancyService.patchBranch(businessId, branchId, patch, actorRoleId);
    }

    private void pushToCloud(
            CloudSyncSession.Session session,
            String branchId,
            PatchBranchRequest patch
    ) {
        RestClient client = restClientBuilder.baseUrl(session.origin()).build();
        try {
            doPush(client, session, branchId, patch);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == 404) {
                // The branch was created on this till and has not reached the
                // cloud. There is no cloud copy to keep in step, so the local
                // patch may proceed.
                return;
            }
            if (status != 401) {
                throw translate(e);
            }
            CloudSyncSession.Session refreshed;
            try {
                refreshed = cloudSyncSession.refresh(client, session).orElse(null);
            } catch (ResourceAccessException ex) {
                throw unreachable();
            } catch (RuntimeException ex) {
                throw expired();
            }
            if (refreshed == null) {
                throw expired();
            }
            try {
                doPush(client, refreshed, branchId, patch);
            } catch (RestClientResponseException retry) {
                if (retry.getStatusCode().value() == 404) {
                    return;
                }
                throw translate(retry);
            } catch (ResourceAccessException ex) {
                throw unreachable();
            }
        } catch (ResourceAccessException e) {
            throw unreachable();
        }
    }

    private void doPush(
            RestClient client,
            CloudSyncSession.Session session,
            String branchId,
            PatchBranchRequest patch
    ) {
        client.patch()
                .uri("/api/v1/branches/{branchId}", branchId)
                .header("Authorization", "Bearer " + session.accessToken())
                .header("X-Tenant-Id", session.cloudBusinessId())
                .contentType(MediaType.APPLICATION_JSON)
                .body(patch)
                .retrieve()
                .toBodilessEntity();
    }

    private static ResponseStatusException translate(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        if (status == 403) {
            return new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Only the online shop's owner or admin can change these branch settings.");
        }
        if (status == 401) {
            return expired();
        }
        if (status == 400 || status == 404 || status == 409) {
            return new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "The online shop rejected these branch settings.");
        }
        return new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                status >= 500
                        ? "The online shop could not save these branch settings. Try again when online."
                        : "The online shop could not save these branch settings.");
    }

    private static ResponseStatusException expired() {
        return new ResponseStatusException(
                HttpStatus.UNAUTHORIZED,
                "The online-shop sign-in has expired. Reconnect in Settings → Desktop.");
    }

    private static ResponseStatusException unreachable() {
        return new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "The online shop could not be reached. The branch settings were not changed.");
    }
}
