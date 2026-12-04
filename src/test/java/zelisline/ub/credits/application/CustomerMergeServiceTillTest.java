package zelisline.ub.credits.application;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.audit.application.AuditEventBuilder;
import zelisline.ub.audit.application.AuditEventPublisher;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.credits.repository.CustomerPhoneRepository;
import zelisline.ub.credits.repository.CustomerRepository;

/** ADR 0078 D5: customers are merged only online; a till merge sums totals without movements. */
class CustomerMergeServiceTillTest {

    @Test
    void aMergeOnTheTillIsRefusedBeforeAnythingChanges() {
        CustomerRepository customers = mock(CustomerRepository.class);
        CreditAccountRepository accounts = mock(CreditAccountRepository.class);
        Environment env = mock(Environment.class);
        when(env.acceptsProfiles(any(Profiles.class))).thenReturn(true);
        CustomerMergeService service = new CustomerMergeService(
                customers, mock(CustomerPhoneRepository.class), accounts, mock(CustomerDirectoryService.class),
                mock(AuditEventPublisher.class), mock(AuditEventBuilder.class), mock(CustomerMovementWriter.class), env);

        assertThatThrownBy(() -> service.merge("biz", "keep", List.of("absorb"), "owner"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("online shop");
        verifyNoInteractions(customers, accounts);
    }
}
