package zelisline.ub.tenancy.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.ObjectMapper;

import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.repository.BranchRepository;

@ExtendWith(MockitoExtension.class)
class ClerkCounterPolicyServiceTest {

    @Mock private BranchRepository branchRepository;

    private ClerkCounterPolicyService service;

    @BeforeEach
    void setUp() {
        service = new ClerkCounterPolicyService(
                branchRepository,
                new BranchReceiptSettingsService(new ObjectMapper()));
    }

    @Test
    void unsetBranch_letsAClerkSellAndDoesNotNameATill() {
        stub("{\"phone\":\"0712\"}");
        assertThatCode(() -> service.assertGroceryClerkMaySell("biz", "br", true))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> service.invoiceTill("biz", "br"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void sellingOff_blocksAClerkAndNotACashier() {
        stub("{\"clerkSellEnabled\":false}");
        assertThatThrownBy(() -> service.assertGroceryClerkMaySell("biz", "br", true))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.FORBIDDEN));
        assertThatCode(() -> service.assertGroceryClerkMaySell("biz", "br", false))
                .doesNotThrowAnyException();
    }

    @Test
    void printOn_usesTheSavedTill() {
        stub("{\"clerkPrintReceipt\":true,\"clerkPrintUserId\":\"till-user-1\"}");
        assertThat(service.invoiceTill("biz", "br")).containsExactly("till-user-1");
    }

    private void stub(String json) {
        Branch branch = new Branch();
        branch.setReceiptSettings(json);
        when(branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull("br", "biz"))
                .thenReturn(Optional.of(branch));
    }
}
