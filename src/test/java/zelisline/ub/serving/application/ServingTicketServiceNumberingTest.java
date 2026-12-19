package zelisline.ub.serving.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import zelisline.ub.serving.domain.ServingTicket;
import zelisline.ub.serving.domain.ServingTicketCounter;
import zelisline.ub.serving.repository.ServingTicketCounterRepository;
import zelisline.ub.serving.repository.ServingTicketRepository;

@ExtendWith(MockitoExtension.class)
class ServingTicketServiceNumberingTest {

    @Mock
    private ServingTicketRepository ticketRepository;
    @Mock
    private ServingTicketCounterRepository ticketCounterRepository;
    @InjectMocks
    private ServingTicketService service;

    @Test
    void allocatesTheLockedCounterValueAndAdvancesIt() {
        ServingTicketCounter counter = new ServingTicketCounter();
        when(ticketCounterRepository.lockById(ServingTicketCounter.DEFAULT_ID)).thenReturn(counter);
        when(ticketRepository.findTopByOrderByTicketNumberDesc()).thenReturn(Optional.empty());

        int allocated = ReflectionTestUtils.invokeMethod(service, "nextNumber");

        assertThat(allocated).isEqualTo(ServingTicketCounter.FIRST_NUMBER);
        assertThat(counter.getNextNumber()).isEqualTo(ServingTicketCounter.FIRST_NUMBER + 1);
        verify(ticketCounterRepository).save(counter);
    }

    @Test
    void recoversIfTheCounterLagsTheExistingMaximum() {
        ServingTicketCounter counter = new ServingTicketCounter();
        ServingTicket existing = new ServingTicket();
        existing.setTicketNumber(1500);
        when(ticketCounterRepository.lockById(ServingTicketCounter.DEFAULT_ID)).thenReturn(counter);
        when(ticketRepository.findTopByOrderByTicketNumberDesc()).thenReturn(Optional.of(existing));

        int allocated = ReflectionTestUtils.invokeMethod(service, "nextNumber");

        assertThat(allocated).isEqualTo(1501);
        assertThat(counter.getNextNumber()).isEqualTo(1502);
    }
}
