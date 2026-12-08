package zelisline.ub.tenancy.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import zelisline.ub.tenancy.api.dto.BranchReceiptSettingsPatch;
import zelisline.ub.tenancy.api.dto.BranchReceiptSettingsResponse;
import zelisline.ub.tenancy.api.dto.ReceiptPaybillLine;

class BranchReceiptSettingsServiceTest {

    private final BranchReceiptSettingsService service =
            new BranchReceiptSettingsService(new ObjectMapper());

    @Test
    void read_missingFlags_defaultFalse() {
        BranchReceiptSettingsResponse r = service.read("{\"phone\":\"0712\"}");
        assertThat(r.whatsappReceiptEnabled()).isFalse();
        assertThat(r.customerNameOnReceipt()).isFalse();
        assertThat(r.phone()).isEqualTo("0712");
    }

    @Test
    void merge_enablesWhatsAppReceipt() {
        String json = service.merge(
                null,
                new BranchReceiptSettingsPatch(null, null, null, null, null, null, true, null)
        );
        BranchReceiptSettingsResponse r = service.read(json);
        assertThat(r.whatsappReceiptEnabled()).isTrue();
        assertThat(r.customerNameOnReceipt()).isFalse();
    }

    @Test
    void merge_disablesWhatsAppReceipt() {
        String enabled = service.merge(
                null,
                new BranchReceiptSettingsPatch(null, null, null, null, null, null, true, null)
        );
        String disabled = service.merge(
                enabled,
                new BranchReceiptSettingsPatch(null, null, null, null, null, null, false, null)
        );
        assertThat(service.read(disabled).whatsappReceiptEnabled()).isFalse();
    }

    @Test
    void merge_enablesCustomerNameOnReceipt() {
        String json = service.merge(
                null,
                new BranchReceiptSettingsPatch(null, null, null, null, null, null, null, true)
        );
        BranchReceiptSettingsResponse r = service.read(json);
        assertThat(r.customerNameOnReceipt()).isTrue();
        assertThat(r.whatsappReceiptEnabled()).isFalse();
    }

    @Test
    void merge_disablesCustomerNameOnReceipt() {
        String enabled = service.merge(
                null,
                new BranchReceiptSettingsPatch(null, null, null, null, null, null, null, true)
        );
        String disabled = service.merge(
                enabled,
                new BranchReceiptSettingsPatch(null, null, null, null, null, null, null, false)
        );
        assertThat(service.read(disabled).customerNameOnReceipt()).isFalse();
    }

    @Test
    void merge_slipTemplate_roundTripsPaybillsAndCopy() {
        String json = service.merge(
                null,
                new BranchReceiptSettingsPatch(
                        "0115381729/0701953249/0735759383",
                        "joyanelectronic@gmail.com",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        "slip",
                        "YOU ARE POWER. OUR PROFESSIONAL TOUCH",
                        "GOODS ONCE SOLD ARE NOT RETURNABLE!",
                        "26-200-",
                        "https://shop.example/pay",
                        List.of(
                                new ReceiptPaybillLine("522533", "7517534"),
                                new ReceiptPaybillLine("247247", "0766503070"),
                                new ReceiptPaybillLine("  ", " ")
                        ),
                        null,
                        null,
                        null,
                        null
                )
        );
        BranchReceiptSettingsResponse read = service.read(json);
        assertThat(read.slipTemplate()).isTrue();
        assertThat(read.phone()).isEqualTo("0115381729/0701953249/0735759383");
        assertThat(read.tagline()).isEqualTo("YOU ARE POWER. OUR PROFESSIONAL TOUCH");
        assertThat(read.returnsNote()).isEqualTo("GOODS ONCE SOLD ARE NOT RETURNABLE!");
        assertThat(read.receiptPrefix()).isEqualTo("26-200-");
        assertThat(read.headerQr()).isEqualTo("https://shop.example/pay");
        assertThat(read.paybills()).containsExactly(
                new ReceiptPaybillLine("522533", "7517534"),
                new ReceiptPaybillLine("247247", "0766503070")
        );
    }

    @Test
    void merge_printerOnly_keepsSlipChoice() {
        String saved = service.merge(
                null,
                new BranchReceiptSettingsPatch(
                        null, null, null, null, null, null, null, null,
                        "slip", "Power", null, null, null, null,
                        null, null, null, null
                )
        );
        String printer = service.merge(
                saved,
                new BranchReceiptSettingsPatch(null, null, null, null, null, "Caysn", null, null)
        );
        BranchReceiptSettingsResponse read = service.read(printer);
        assertThat(read.slipTemplate()).isTrue();
        assertThat(read.tagline()).isEqualTo("Power");
        assertThat(read.printerCupsName()).isEqualTo("Caysn");
    }

    @Test
    void merge_standard_clearsSlipChoiceAndEmptyCopy() {
        String saved = service.merge(
                null,
                new BranchReceiptSettingsPatch(
                        null, null, null, null, null, null, null, null,
                        "slip", "Power", "No returns", "26-200-", null,
                        List.of(new ReceiptPaybillLine("522533", "1")),
                        null, null, null, null
                )
        );
        String cleared = service.merge(
                saved,
                new BranchReceiptSettingsPatch(
                        null, null, null, null, null, null, null, null,
                        "standard", "", "", "", "", List.of(),
                        null, null, null, null
                )
        );
        BranchReceiptSettingsResponse read = service.read(cleared);
        assertThat(read.template()).isNull();
        assertThat(read.slipTemplate()).isFalse();
        assertThat(read.tagline()).isNull();
        assertThat(read.returnsNote()).isNull();
        assertThat(read.paybills()).isEmpty();
        assertThat(read.clerkSellEnabled()).isTrue();
        assertThat(read.clerkForwardEnabled()).isTrue();
        assertThat(read.clerkPrintReceipt()).isFalse();
    }

    @Test
    void merge_clerkCounter_isSharedAndSurvivesAReceiptEdit() {
        String saved = service.merge(
                null,
                new BranchReceiptSettingsPatch(
                        null, null, null, null, null, null, null, null,
                        null, null, null, null, null, null,
                        false, true, true, "till-user-1"
                )
        );
        BranchReceiptSettingsResponse read = service.read(saved);
        assertThat(read.clerkSellEnabled()).isFalse();
        assertThat(read.clerkForwardEnabled()).isTrue();
        assertThat(read.clerkPrintReceipt()).isTrue();
        assertThat(read.clerkPrintUserId()).isEqualTo("till-user-1");

        String phoneOnly = service.merge(
                saved,
                new BranchReceiptSettingsPatch(null, null, null, null, null, null, null, null)
        );
        BranchReceiptSettingsResponse kept = service.read(phoneOnly);
        assertThat(kept.clerkSellEnabled()).isFalse();
        assertThat(kept.clerkPrintUserId()).isEqualTo("till-user-1");

        String clearedTill = service.merge(
                phoneOnly,
                new BranchReceiptSettingsPatch(
                        null, null, null, null, null, null, null, null,
                        null, null, null, null, null, null,
                        null, null, false, ""
                )
        );
        BranchReceiptSettingsResponse off = service.read(clearedTill);
        assertThat(off.clerkPrintReceipt()).isFalse();
        assertThat(off.clerkPrintUserId()).isNull();
        assertThat(off.clerkSellEnabled()).isFalse();
    }
}
