package zelisline.ub.purchasing.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.notifications.application.NotificationService;
import zelisline.ub.platform.realtime.SessionRegistry;
import zelisline.ub.purchasing.api.dto.TillPrintDtos.DispatchTillPrintRequest;
import zelisline.ub.purchasing.api.dto.TillPrintDtos.TillPrintSlip;
import zelisline.ub.purchasing.api.dto.TillPrintDtos.TillPrintSlipLine;
import zelisline.ub.purchasing.domain.TillPrintJob;
import zelisline.ub.purchasing.repository.TillPrintJobRepository;

@ExtendWith(MockitoExtension.class)
class TillPrintServiceTest {

    private static final String BIZ = "biz-a";

    @Mock private UserRepository userRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private TillPrintJobRepository tillPrintJobRepository;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private NotificationService notificationService;
    @Mock private SessionRegistry sessionRegistry;

    private TillPrintService service;

    @BeforeEach
    void setUp() {
        service = new TillPrintService(
                userRepository,
                roleRepository,
                tillPrintJobRepository,
                eventPublisher,
                notificationService,
                sessionRegistry);
    }

    @Test
    void clerkMaySendAnInvoiceAndMayNotSendAnOrder() {
        assertThatCode(() -> TillPrintService.assertCallerMayDispatch("invoice", false, true))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> TillPrintService.assertCallerMayDispatch("order", false, true))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> TillPrintService.assertCallerMayDispatch("receipt", false, true))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> TillPrintService.assertCallerMayDispatch("invoice", false, false))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.FORBIDDEN));
        assertThatCode(() -> TillPrintService.assertCallerMayDispatch("order", true, false))
                .doesNotThrowAnyException();
    }

    @Test
    void invoicePrintsToOneCashierInTheSameBusiness() {
        User cashier = new User();
        cashier.setId("cashier-1");
        cashier.setBusinessId(BIZ);
        cashier.setName("Amina");
        cashier.setStatus(UserStatus.ACTIVE);
        cashier.setRoleId("role-cashier");
        when(userRepository.findByBusinessIdAndDeletedAtIsNull(BIZ)).thenReturn(List.of(cashier));
        when(roleRepository.findVisibleForTenant(BIZ)).thenReturn(List.of());
        when(sessionRegistry.findSessionsByUser(anyString(), anyString())).thenReturn(Set.of());
        when(tillPrintJobRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service.dispatch(BIZ, request(List.of("cashier-1"), "Asha", "Butchery"));

        ArgumentCaptor<TillPrintJob> saved = ArgumentCaptor.forClass(TillPrintJob.class);
        verify(tillPrintJobRepository).save(saved.capture());
        TillPrintJob job = saved.getValue();
        assertThat(job.getBusinessId()).isEqualTo(BIZ);
        assertThat(job.getTargetUserId()).isEqualTo("cashier-1");
        assertThat(job.getKind()).isEqualTo(TillPrintService.KIND_INVOICE);
        assertThat(job.getReferenceNo()).isEqualTo("GI-100");
        assertThat(job.getPayloadJson()).contains("Asha").contains("Butchery");
    }

    @Test
    void invoiceRefusesASecondTillAndAPersonFromAnotherBusiness() {
        User cashier = new User();
        cashier.setId("cashier-1");
        cashier.setBusinessId(BIZ);
        cashier.setName("Amina");
        cashier.setStatus(UserStatus.ACTIVE);
        cashier.setRoleId("role-cashier");
        when(userRepository.findByBusinessIdAndDeletedAtIsNull(BIZ)).thenReturn(List.of(cashier));
        when(roleRepository.findVisibleForTenant(BIZ)).thenReturn(List.of());

        assertThatThrownBy(() -> service.dispatch(
                BIZ, request(List.of("cashier-1", "cashier-2"), null, null)))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));

        assertThatThrownBy(() -> service.dispatch(
                BIZ, request(List.of("other-business-user"), null, null)))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));

        verify(tillPrintJobRepository, never()).save(any());
    }

    private static DispatchTillPrintRequest request(
            List<String> targets,
            String customerName,
            String department
    ) {
        return new DispatchTillPrintRequest(
                "invoice",
                "branch-1",
                targets,
                new TillPrintSlip(
                        "GI-100",
                        null,
                        "Palmart",
                        "Mirema",
                        "Wanjiku",
                        "KES",
                        List.of(new TillPrintSlipLine(
                                "Tomatoes",
                                new BigDecimal("2"),
                                new BigDecimal("50"),
                                new BigDecimal("100"))),
                        customerName,
                        department));
    }
}
