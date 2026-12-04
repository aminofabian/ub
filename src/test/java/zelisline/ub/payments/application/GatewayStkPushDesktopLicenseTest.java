package zelisline.ub.payments.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Constructor;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import zelisline.ub.desktop.license.purchase.DesktopLicensePurchaseService;
import zelisline.ub.payments.domain.GatewayStkPush;
import zelisline.ub.payments.domain.GatewayStkPushStatuses;
import zelisline.ub.payments.domain.GatewayType;
import zelisline.ub.payments.domain.StkPushContextType;
import zelisline.ub.payments.domain.spi.StkStatusResponse;
import zelisline.ub.payments.repository.GatewayStkPushRepository;

/**
 * A confirmed or failed {@code DESKTOP_LICENSE_PURCHASE} push reaches the
 * licence order (ADR 0073). Driven through the public poll entry point
 * ({@link GatewayStkPushService#applyPollResult}); every other collaborator is
 * a plain mock.
 */
class GatewayStkPushDesktopLicenseTest {

    private final DesktopLicensePurchaseService licences = mock(DesktopLicensePurchaseService.class);
    private GatewayStkPushRepository pushRepository;
    private GatewayStkPushService service;
    private GatewayStkPush push;

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void setUp() throws Exception {
        Constructor<?> ctor = GatewayStkPushService.class.getDeclaredConstructors()[0];
        Type[] generic = ctor.getGenericParameterTypes();
        Class<?>[] raw = ctor.getParameterTypes();
        Object[] args = new Object[raw.length];
        for (int i = 0; i < raw.length; i++) {
            if (raw[i] == ObjectProvider.class
                    && generic[i] instanceof ParameterizedType pt
                    && pt.getActualTypeArguments()[0] == DesktopLicensePurchaseService.class) {
                ObjectProvider provider = mock(ObjectProvider.class);
                when(provider.getIfAvailable()).thenReturn(licences);
                args[i] = provider;
            } else {
                args[i] = mock(raw[i]);
            }
            if (raw[i] == GatewayStkPushRepository.class) {
                pushRepository = (GatewayStkPushRepository) args[i];
            }
        }
        service = (GatewayStkPushService) ctor.newInstance(args);

        push = new GatewayStkPush();
        push.setId("push-1");
        push.setBusinessId("biz-1");
        push.setGatewayType(GatewayType.DARAJA);
        push.setGatewayCheckoutId("ws_CO_1");
        push.setMerchantReference("dlic-abc");
        push.setContextType(StkPushContextType.DESKTOP_LICENSE_PURCHASE);
        push.setContextId("order-1");
        push.setAmount(new BigDecimal("600.00"));
        push.setStatus(GatewayStkPushStatuses.PENDING);
        when(pushRepository.findById("push-1")).thenReturn(Optional.of(push));
    }

    @Test
    void aConfirmedPushMarksTheLicenceOrderPaid() {
        service.applyPollResult("push-1",
            new StkStatusResponse("0", "ok", true, false, "QAB12CD34", "{}"));

        assertThat(push.getStatus()).isEqualTo(GatewayStkPushStatuses.SUCCESS);
        verify(licences).markPaid(eq("order-1"), eq("push-1"), eq("QAB12CD34"), eq(new BigDecimal("600.00")));
        verify(licences, never()).markFailed(anyString(), anyString(), anyString());
    }

    @Test
    void aFailedPushFreesTheLicenceOrder() {
        service.applyPollResult("push-1",
            new StkStatusResponse("1032", "Request cancelled by user", false, true, null, "{}"));

        assertThat(push.getStatus()).isEqualTo(GatewayStkPushStatuses.FAILED);
        verify(licences).markFailed(eq("order-1"), eq("push-1"), anyString());
        verify(licences, never()).markPaid(anyString(), anyString(), anyString(), org.mockito.ArgumentMatchers.any());
    }
}
