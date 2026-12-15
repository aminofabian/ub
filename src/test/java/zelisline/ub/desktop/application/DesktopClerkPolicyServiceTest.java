package zelisline.ub.desktop.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.desktop.api.dto.ClerkPolicyRequest;
import zelisline.ub.tenancy.api.dto.BranchReceiptSettingsPatch;
import zelisline.ub.tenancy.api.dto.PatchBranchRequest;
import zelisline.ub.tenancy.application.TenancyService;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.repository.BranchRepository;

class DesktopClerkPolicyServiceTest {

    private final BranchRepository branchRepository = mock(BranchRepository.class);
    private final TenancyService tenancyService = mock(TenancyService.class);
    private final CloudSyncSession cloudSyncSession = mock(CloudSyncSession.class);
    private final RestClient.Builder restClientBuilder = RestClient.builder();
    private MockRestServiceServer server;

    private DesktopClerkPolicyService service;

    @BeforeEach
    void setUp() {
        server = MockRestServiceServer.bindTo(restClientBuilder).build();
        Branch branch = new Branch();
        branch.setId("b1");
        branch.setBusinessId("biz-1");
        when(branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull("b1", "biz-1"))
            .thenReturn(Optional.of(branch));
        service = new DesktopClerkPolicyService(
            branchRepository, tenancyService, cloudSyncSession, restClientBuilder);
    }

    @Test
    void localOnlyTillSavesThePolicyWithoutCallingTheCloud() {
        when(cloudSyncSession.load()).thenReturn(Optional.empty());

        service.save("biz-1", "b1", new ClerkPolicyRequest(true, false, true, "u2"), "role-owner");

        ArgumentCaptor<PatchBranchRequest> patch = ArgumentCaptor.forClass(PatchBranchRequest.class);
        verify(tenancyService).patchBranch(
            org.mockito.ArgumentMatchers.eq("biz-1"),
            org.mockito.ArgumentMatchers.eq("b1"),
            patch.capture(),
            org.mockito.ArgumentMatchers.eq("role-owner"));
        assertThat(patch.getValue().receipt().clerkSellEnabled()).isTrue();
        assertThat(patch.getValue().receipt().clerkForwardEnabled()).isFalse();
        assertThat(patch.getValue().receipt().clerkPrintReceipt()).isTrue();
        assertThat(patch.getValue().receipt().clerkPrintUserId()).isEqualTo("u2");
        server.verify();
    }

    @Test
    void linkedTillWritesTheCloudBranchBeforeSavingLocally() {
        when(cloudSyncSession.load()).thenReturn(Optional.of(session()));
        server.expect(requestTo("https://shop.test/api/v1/branches/b1"))
            .andExpect(method(HttpMethod.PATCH))
            .andExpect(header("Authorization", "Bearer cloud-token"))
            .andExpect(header("X-Tenant-Id", "cloud-biz"))
            .andRespond(withSuccess());

        service.save("biz-1", "b1", new ClerkPolicyRequest(true, true, false, null), "role-owner");

        verify(tenancyService).patchBranch(
            org.mockito.ArgumentMatchers.eq("biz-1"),
            org.mockito.ArgumentMatchers.eq("b1"),
            any(PatchBranchRequest.class),
            org.mockito.ArgumentMatchers.eq("role-owner"));
        server.verify();
    }

    @Test
    void genericReceiptPatchWritesTheCloudBeforeTheLocalBranch() {
        when(cloudSyncSession.load()).thenReturn(Optional.of(session()));
        server.expect(requestTo("https://shop.test/api/v1/branches/b1"))
            .andExpect(method(HttpMethod.PATCH))
            .andRespond(withSuccess());
        BranchReceiptSettingsPatch receipt = new BranchReceiptSettingsPatch(
            "0712345678", null, null, null, null, "Kitchen", null, null);
        PatchBranchRequest patch = new PatchBranchRequest("Main", null, receipt, null);

        service.saveBranchPatch("biz-1", "b1", patch, "role-owner");

        verify(tenancyService).patchBranch(
            org.mockito.ArgumentMatchers.eq("biz-1"),
            org.mockito.ArgumentMatchers.eq("b1"),
            org.mockito.ArgumentMatchers.same(patch),
            org.mockito.ArgumentMatchers.eq("role-owner"));
        server.verify();
    }

    @Test
    void aBranchOnlyOnTheTillAppliesItsPolicyLocallyWhenTheCloudDoesNotKnowIt() {
        when(cloudSyncSession.load()).thenReturn(Optional.of(session()));
        server.expect(requestTo("https://shop.test/api/v1/branches/b1"))
            .andRespond(withStatus(HttpStatus.NOT_FOUND));

        service.save("biz-1", "b1", new ClerkPolicyRequest(true, false, false, null), "role-owner");

        verify(tenancyService).patchBranch(
            org.mockito.ArgumentMatchers.eq("biz-1"),
            org.mockito.ArgumentMatchers.eq("b1"),
            any(PatchBranchRequest.class),
            org.mockito.ArgumentMatchers.eq("role-owner"));
        server.verify();
    }

    @Test
    void aRefusedCloudPolicyLeavesTheLocalPolicyUntouched() {
        when(cloudSyncSession.load()).thenReturn(Optional.of(session()));
        server.expect(requestTo("https://shop.test/api/v1/branches/b1"))
            .andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThatThrownBy(() -> service.save(
            "biz-1", "b1", new ClerkPolicyRequest(true, true, false, null), "role-owner"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("owner or admin");
        verify(tenancyService, never()).patchBranch(
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString(),
            any(PatchBranchRequest.class),
            org.mockito.ArgumentMatchers.anyString());
        server.verify();
    }

    private static CloudSyncSession.Session session() {
        return new CloudSyncSession.Session(
            "https://shop.test", "cloud-biz", "cloud-token", "refresh-token",
            null, List.of(), null, null, null, null, null);
    }
}
