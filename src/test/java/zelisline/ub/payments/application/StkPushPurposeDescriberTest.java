package zelisline.ub.payments.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import zelisline.ub.payments.domain.GatewayStkPush;
import zelisline.ub.payments.domain.StkPushContextType;

class StkPushPurposeDescriberTest {

    @Test
    void namesTheSmsPackAndWhoWasPaid() {
        GatewayStkPush row = push("p", "biz-a", StkPushContextType.SMS_CREDIT_PURCHASE, "buy-1");
        StkPushPurpose purpose = describe(row, new StkPushPurposeFacts(
                Map.of("buy-1", 500),
                null, null, null, null, null, null, null, null, null, null, null, null, null));

        assertThat(purpose.headline()).isEqualTo("500 SMS credits");
        assertThat(purpose.settlesTo()).isEqualTo(StkPushPurpose.KIOSK);
        assertThat(purpose.lines()).isNull();
    }

    @Test
    void singularCreditAndAMissingPurchaseStayReadable() {
        GatewayStkPush one = push("p1", "biz-a", StkPushContextType.SMS_CREDIT_PURCHASE, "buy-1");
        GatewayStkPush missing = push("p2", "biz-a", StkPushContextType.SMS_CREDIT_PURCHASE, "gone");

        assertThat(describe(one, new StkPushPurposeFacts(
                Map.of("buy-1", 1),
                null, null, null, null, null, null, null, null, null, null, null, null, null)).headline())
                .isEqualTo("1 SMS credit");
        assertThat(describe(missing, StkPushPurposeFacts.empty()).headline()).isEqualTo("SMS credits");
    }

    @Test
    void namesThePlanAndHowLongItCovers() {
        GatewayStkPush row = push("p", "biz-a", StkPushContextType.SUBSCRIPTION_RENEWAL, "ord-1");
        StkPushPurpose known = describe(row, new StkPushPurposeFacts(
                null,
                Map.of("ord-1", new StkPushPurposeFacts.SubscriptionRenewal("growth", 12)),
                Map.of("growth", "Growth"),
                null, null, null, null, null, null, null, null, null, null, null));
        assertThat(known.headline()).isEqualTo("Growth");
        assertThat(known.detail()).isEqualTo("12 months");

        GatewayStkPush unknown = push("p2", "biz-a", StkPushContextType.SUBSCRIPTION_RENEWAL, "ord-2");
        StkPushPurpose fallback = describe(unknown, new StkPushPurposeFacts(
                null,
                Map.of("ord-2", new StkPushPurposeFacts.SubscriptionRenewal("growth_plus", 1)),
                null, null, null, null, null, null, null, null, null, null, null, null));
        assertThat(fallback.headline()).isEqualTo("Growth Plus");
        assertThat(fallback.detail()).isEqualTo("1 month");
    }

    @Test
    void namesTheDomainTheThemeAndTheLicence() {
        GatewayStkPush domain = push("d", "biz-a", StkPushContextType.DOMAIN_ORDER, "dom-1");
        assertThat(describe(domain, new StkPushPurposeFacts(
                null, null, null,
                Map.of("dom-1", "palmart.co.ke"),
                null, null, null, null, null, null, null, null, null, null)).headline())
                .isEqualTo("palmart.co.ke");

        GatewayStkPush offer = push("o", "biz-a", StkPushContextType.DOMAIN_THEME_OFFER, "off-1");
        StkPushPurpose themed = describe(offer, new StkPushPurposeFacts(
                null, null, null, null,
                Map.of("off-1", new StkPushPurposeFacts.DomainOffer("shop.co.ke", "market_day")),
                null, null, null, null, null, null, null, null, null));
        assertThat(themed.headline()).isEqualTo("shop.co.ke");
        assertThat(themed.detail()).isEqualTo("Market Day theme");

        GatewayStkPush licence = push("l", "biz-a", StkPushContextType.DESKTOP_LICENSE_PURCHASE, "lic-1");
        StkPushPurpose desk = describe(licence, new StkPushPurposeFacts(
                null, null, null, null, null,
                Map.of("lic-1", new StkPushPurposeFacts.DesktopLicence("Till", 365)),
                null, null, null, null, null, null, null, null));
        assertThat(desk.headline()).isEqualTo("Desktop licence · Till");
        assertThat(desk.detail()).isEqualTo("1 year");
        assertThat(desk.settlesTo()).isEqualTo(StkPushPurpose.KIOSK);

        GatewayStkPush annual = push("l2", "biz-a", StkPushContextType.DESKTOP_LICENSE_PURCHASE, "lic-2");
        assertThat(describe(annual, new StkPushPurposeFacts(
                null, null, null, null, null,
                Map.of("lic-2", new StkPushPurposeFacts.DesktopLicence("Annual", 365)),
                null, null, null, null, null, null, null, null)).detail())
                .isNull();
    }

    @Test
    void itemisesAStorefrontOrderAndStopsAfterEightLines() {
        List<StkPushPurposeFacts.ItemLine> lines = new ArrayList<>();
        for (int i = 1; i <= 9; i++) {
            lines.add(new StkPushPurposeFacts.ItemLine(BigDecimal.ONE, "Item " + i));
        }
        lines.set(0, new StkPushPurposeFacts.ItemLine(new BigDecimal("2.0000"), "Sugar · 2kg"));
        GatewayStkPush row = push("p", "biz-a", StkPushContextType.WEB_ORDER, "ord-1");
        StkPushPurpose purpose = describe(row, new StkPushPurposeFacts(
                null, null, null, null, null, null,
                Map.of("ord-1", new StkPushPurposeFacts.NamedSubject("A12", "Jane Wanjiku")),
                Map.of("ord-1", lines),
                null, null, null, null, null, null));

        assertThat(purpose.headline()).isEqualTo("Order A12");
        assertThat(purpose.detail()).isEqualTo("Jane Wanjiku");
        assertThat(purpose.settlesTo()).isEqualTo(StkPushPurpose.SHOP);
        assertThat(purpose.lines()).hasSize(9);
        assertThat(purpose.lines().get(0)).isEqualTo("2 × Sugar · 2kg");
        assertThat(purpose.lines().get(8)).isEqualTo("and 1 more");
    }

    @Test
    void attachesATillSaleOnlyForTheSameShop() {
        StkPushPurposeFacts.TillSale mine = new StkPushPurposeFacts.TillSale(
                "sale-1",
                "biz-a",
                1042L,
                "Jane Wanjiku",
                List.of(
                        new StkPushPurposeFacts.ItemLine(new BigDecimal("2"), "Sugar"),
                        new StkPushPurposeFacts.ItemLine(new BigDecimal("0.5"), "Milk")));
        StkPushPurposeFacts.TillSale theirs = new StkPushPurposeFacts.TillSale(
                "sale-2", "biz-b", 1042L, "Someone else",
                List.of(new StkPushPurposeFacts.ItemLine(BigDecimal.ONE, "Bread")));

        GatewayStkPush row = push("p", "biz-a", StkPushContextType.POS_PAYMENT, null);
        row.setGatewayTransactionId("QKZ1234567");
        StkPushPurpose purpose = describe(row, new StkPushPurposeFacts(
                null, null, null, null, null, null, null, null, null, null, null, null,
                Map.of(),
                Map.of(
                        StkPushPurposeDescriber.codeKey("biz-a", "QKZ1234567"), mine,
                        StkPushPurposeDescriber.codeKey("biz-b", "QKZ1234567"), theirs)));

        assertThat(purpose.headline()).isEqualTo("Receipt 1042");
        assertThat(purpose.detail()).isEqualTo("Jane Wanjiku");
        assertThat(purpose.lines()).containsExactly("2 × Sugar", "0.5 × Milk");

        GatewayStkPush collided = push("p2", "biz-a", StkPushContextType.POS_PAYMENT, null);
        collided.setGatewayTransactionId("QKZ1234567");
        StkPushPurpose rejected = describe(collided, new StkPushPurposeFacts(
                null, null, null, null, null, null, null, null, null, null, null, null,
                Map.of(),
                Map.of(StkPushPurposeDescriber.codeKey("biz-a", "QKZ1234567"), theirs)));
        assertThat(rejected.headline()).isEqualTo("Till sale");
        assertThat(rejected.lines()).isNull();
    }

    @Test
    void twoSalesSharingAReceiptAreLeftUnmatched() {
        StkPushPurposeFacts.TillSale first = new StkPushPurposeFacts.TillSale(
                "sale-1", "biz-a", 1L, null, List.of());
        StkPushPurposeFacts.TillSale second = new StkPushPurposeFacts.TillSale(
                "sale-2", "biz-a", 2L, null, List.of());

        Map<String, StkPushPurposeFacts.TillSale> indexed = StkPushPurposeLookup.indexByCode(List.of(
                new StkPushPurposeLookup.CodeHit("biz-a", "QKZ1234567", first),
                new StkPushPurposeLookup.CodeHit("biz-a", "QKZ1234567", second)));
        assertThat(indexed).isEmpty();

        Map<String, StkPushPurposeFacts.TillSale> sameSale = StkPushPurposeLookup.indexByCode(List.of(
                new StkPushPurposeLookup.CodeHit("biz-a", "QKZ1234567", first),
                new StkPushPurposeLookup.CodeHit("biz-a", "QKZ1234567", first)));
        assertThat(sameSale).hasSize(1);
    }

    @Test
    void namesTabAirtimeAndADeliveryBill() {
        GatewayStkPush tab = push("t", "biz-a", StkPushContextType.CREDIT_AR, "intent-1");
        assertThat(describe(tab, new StkPushPurposeFacts(
                null, null, null, null, null, null, null, null,
                Map.of("intent-1", new StkPushPurposeFacts.CustomerPayment("ar", "Jane Wanjiku")),
                null, null, null, null, null)).detail())
                .isEqualTo("Jane Wanjiku");

        GatewayStkPush airtime = push("a", "biz-a", StkPushContextType.AIRTIME_ORDER, "air-1");
        StkPushPurpose topUp = describe(airtime, new StkPushPurposeFacts(
                null, null, null, null, null, null, null, null, null,
                Map.of("air-1", new StkPushPurposeFacts.AirtimeTopUp("safaricom", "0712345678")),
                null, null, null, null));
        assertThat(topUp.headline()).isEqualTo("Safaricom airtime");
        assertThat(topUp.detail()).isEqualTo("To 0712345678");

        GatewayStkPush bill = push("g", "biz-a", StkPushContextType.GROCERY_INVOICE, "inv-1");
        StkPushPurpose grocery = describe(bill, new StkPushPurposeFacts(
                null, null, null, null, null, null, null, null, null, null,
                Map.of("inv-1", new StkPushPurposeFacts.NamedSubject("88421", "0712000000")),
                Map.of("inv-1", List.of(new StkPushPurposeFacts.ItemLine(BigDecimal.ONE, "Bread"))),
                null, null));
        assertThat(grocery.headline()).isEqualTo("Delivery bill");
        assertThat(grocery.detail()).isEqualTo("Bill 88421 · 0712000000");
        assertThat(grocery.lines()).containsExactly("Bread");
    }

    @Test
    void aPushWithNoContextStillSaysWhatKindOfPaymentItIs() {
        GatewayStkPush row = push("p", "biz-a", null, null);
        StkPushPurpose purpose = describe(row, StkPushPurposeFacts.empty());
        assertThat(purpose.headline()).isEqualTo("Payment");
        assertThat(purpose.settlesTo()).isEqualTo(StkPushPurpose.SHOP);

        GatewayStkPush topUp = push("k", "biz-a", StkPushContextType.KIOSK_PAY_TOPUP, null);
        assertThat(describe(topUp, StkPushPurposeFacts.empty()).headline()).isEqualTo("Kiosk Pay float");
        assertThat(describe(topUp, StkPushPurposeFacts.empty()).settlesTo()).isEqualTo(StkPushPurpose.KIOSK);
    }

    private static StkPushPurpose describe(GatewayStkPush row, StkPushPurposeFacts facts) {
        return StkPushPurposeDescriber.describe(List.of(row), facts).get(row.getId());
    }

    private static GatewayStkPush push(
            String id, String businessId, StkPushContextType type, String contextId) {
        GatewayStkPush row = new GatewayStkPush();
        row.setId(id);
        row.setBusinessId(businessId);
        row.setContextType(type);
        row.setContextId(contextId);
        row.setGatewayCheckoutId("chk-" + id);
        row.setMerchantReference("ref-" + id);
        row.setAmount(new BigDecimal("100.00"));
        row.setPhoneNumber("254700000000");
        return row;
    }
}
