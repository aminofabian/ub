package zelisline.ub.tenancy.application;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import lombok.RequiredArgsConstructor;
import zelisline.ub.tenancy.api.dto.BranchReceiptSettingsPatch;
import zelisline.ub.tenancy.api.dto.BranchReceiptSettingsResponse;
import zelisline.ub.tenancy.api.dto.ReceiptPaybillLine;

@Service
@RequiredArgsConstructor
public class BranchReceiptSettingsService {

    private static final String KEY_PHONE = "phone";
    private static final String KEY_EMAIL = "email";
    private static final String KEY_WEBSITE = "website";
    private static final String KEY_TILL_NUMBER = "tillNumber";
    private static final String KEY_FOOTER_NOTE = "footerNote";
    private static final String KEY_PRINTER_CUPS_NAME = "printerCupsName";
    private static final String KEY_WHATSAPP_RECEIPT_ENABLED = "whatsappReceiptEnabled";
    private static final String KEY_CUSTOMER_NAME_ON_RECEIPT = "customerNameOnReceipt";
    private static final String KEY_TEMPLATE = "template";
    private static final String KEY_TAGLINE = "tagline";
    private static final String KEY_RETURNS_NOTE = "returnsNote";
    private static final String KEY_RECEIPT_PREFIX = "receiptPrefix";
    private static final String KEY_HEADER_QR = "headerQr";
    private static final String KEY_PAYBILLS = "paybills";
    private static final String KEY_CLERK_SELL = "clerkSellEnabled";
    private static final String KEY_CLERK_FORWARD = "clerkForwardEnabled";
    private static final String KEY_CLERK_PRINT = "clerkPrintReceipt";
    private static final String KEY_CLERK_PRINT_USER = "clerkPrintUserId";
    private static final String SLIP = "slip";

    private final ObjectMapper objectMapper;

    public BranchReceiptSettingsResponse read(String receiptSettingsJson) {
        if (receiptSettingsJson == null || receiptSettingsJson.isBlank()) {
            return BranchReceiptSettingsResponse.empty();
        }
        try {
            JsonNode root = objectMapper.readTree(receiptSettingsJson);
            if (!root.isObject()) {
                return BranchReceiptSettingsResponse.empty();
            }
            return new BranchReceiptSettingsResponse(
                    textOrNull(root.get(KEY_PHONE)),
                    textOrNull(root.get(KEY_EMAIL)),
                    textOrNull(root.get(KEY_WEBSITE)),
                    textOrNull(root.get(KEY_TILL_NUMBER)),
                    textOrNull(root.get(KEY_FOOTER_NOTE)),
                    textOrNull(root.get(KEY_PRINTER_CUPS_NAME)),
                    booleanOrFalse(root.get(KEY_WHATSAPP_RECEIPT_ENABLED)),
                    booleanOrFalse(root.get(KEY_CUSTOMER_NAME_ON_RECEIPT)),
                    slipOrNull(root.get(KEY_TEMPLATE)),
                    textOrNull(root.get(KEY_TAGLINE)),
                    textOrNull(root.get(KEY_RETURNS_NOTE)),
                    textOrNull(root.get(KEY_RECEIPT_PREFIX)),
                    textOrNull(root.get(KEY_HEADER_QR)),
                    paybillsOrEmpty(root.get(KEY_PAYBILLS)),
                    booleanOrDefault(root.get(KEY_CLERK_SELL), true),
                    booleanOrDefault(root.get(KEY_CLERK_FORWARD), true),
                    booleanOrDefault(root.get(KEY_CLERK_PRINT), false),
                    textOrNull(root.get(KEY_CLERK_PRINT_USER))
            );
        } catch (Exception e) {
            return BranchReceiptSettingsResponse.empty();
        }
    }

    public String merge(String currentJson, BranchReceiptSettingsPatch patch) {
        if (patch == null) {
            return currentJson;
        }
        ObjectNode root = parseRoot(currentJson);
        if (patch.phone() != null) {
            putOrRemove(root, KEY_PHONE, patch.phone());
        }
        if (patch.email() != null) {
            putOrRemove(root, KEY_EMAIL, patch.email());
        }
        if (patch.website() != null) {
            putOrRemove(root, KEY_WEBSITE, patch.website());
        }
        if (patch.tillNumber() != null) {
            putOrRemove(root, KEY_TILL_NUMBER, patch.tillNumber());
        }
        if (patch.footerNote() != null) {
            putOrRemove(root, KEY_FOOTER_NOTE, patch.footerNote());
        }
        if (patch.printerCupsName() != null) {
            putOrRemove(root, KEY_PRINTER_CUPS_NAME, patch.printerCupsName());
        }
        if (patch.whatsappReceiptEnabled() != null) {
            if (Boolean.TRUE.equals(patch.whatsappReceiptEnabled())) {
                root.put(KEY_WHATSAPP_RECEIPT_ENABLED, true);
            } else {
                root.remove(KEY_WHATSAPP_RECEIPT_ENABLED);
            }
        }
        if (patch.customerNameOnReceipt() != null) {
            if (Boolean.TRUE.equals(patch.customerNameOnReceipt())) {
                root.put(KEY_CUSTOMER_NAME_ON_RECEIPT, true);
            } else {
                root.remove(KEY_CUSTOMER_NAME_ON_RECEIPT);
            }
        }
        if (patch.template() != null) {
            if (SLIP.equalsIgnoreCase(patch.template().trim())) {
                root.put(KEY_TEMPLATE, SLIP);
            } else {
                root.remove(KEY_TEMPLATE);
            }
        }
        if (patch.tagline() != null) {
            putOrRemove(root, KEY_TAGLINE, patch.tagline());
        }
        if (patch.returnsNote() != null) {
            putOrRemove(root, KEY_RETURNS_NOTE, patch.returnsNote());
        }
        if (patch.receiptPrefix() != null) {
            putOrRemove(root, KEY_RECEIPT_PREFIX, patch.receiptPrefix());
        }
        if (patch.headerQr() != null) {
            putOrRemove(root, KEY_HEADER_QR, patch.headerQr());
        }
        if (patch.clerkSellEnabled() != null) {
            root.put(KEY_CLERK_SELL, Boolean.TRUE.equals(patch.clerkSellEnabled()));
        }
        if (patch.clerkForwardEnabled() != null) {
            root.put(KEY_CLERK_FORWARD, Boolean.TRUE.equals(patch.clerkForwardEnabled()));
        }
        if (patch.clerkPrintReceipt() != null) {
            root.put(KEY_CLERK_PRINT, Boolean.TRUE.equals(patch.clerkPrintReceipt()));
        }
        if (patch.clerkPrintUserId() != null) {
            putOrRemove(root, KEY_CLERK_PRINT_USER, patch.clerkPrintUserId());
        }
        if (patch.paybills() != null) {
            List<ReceiptPaybillLine> clean = cleanPaybills(patch.paybills());
            if (clean.isEmpty()) {
                root.remove(KEY_PAYBILLS);
            } else {
                root.set(KEY_PAYBILLS, objectMapper.valueToTree(clean));
            }
        }
        if (root.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize branch receipt settings", e);
        }
    }

    private ObjectNode parseRoot(String currentJson) {
        if (currentJson == null || currentJson.isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            JsonNode node = objectMapper.readTree(currentJson);
            if (node.isObject()) {
                return (ObjectNode) node.deepCopy();
            }
        } catch (Exception ignored) {
            // fall through
        }
        return objectMapper.createObjectNode();
    }

    private static void putOrRemove(ObjectNode root, String key, String raw) {
        if (raw == null || raw.isBlank()) {
            root.remove(key);
        } else {
            root.put(key, raw.trim());
        }
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull() || !node.isTextual()) {
            return null;
        }
        String t = node.asText().trim();
        return t.isEmpty() ? null : t;
    }

    private static List<ReceiptPaybillLine> cleanPaybills(List<ReceiptPaybillLine> raw) {
        List<ReceiptPaybillLine> out = new ArrayList<>();
        for (ReceiptPaybillLine row : raw) {
            if (row == null || out.size() >= 4) {
                continue;
            }
            String number = row.number() == null ? "" : row.number().trim();
            String account = row.account() == null ? "" : row.account().trim();
            if (number.isEmpty() && account.isEmpty()) {
                continue;
            }
            out.add(new ReceiptPaybillLine(number, account));
        }
        return out;
    }

    private static List<ReceiptPaybillLine> paybillsOrEmpty(JsonNode node) {
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<ReceiptPaybillLine> raw = new ArrayList<>();
        for (JsonNode row : node) {
            if (row == null || !row.isObject()) {
                continue;
            }
            raw.add(new ReceiptPaybillLine(
                    textOrNull(row.get("number")),
                    textOrNull(row.get("account"))
            ));
        }
        return cleanPaybills(raw);
    }

    private static String slipOrNull(JsonNode node) {
        String text = textOrNull(node);
        if (text != null && SLIP.equalsIgnoreCase(text)) {
            return SLIP;
        }
        return null;
    }

    private static boolean booleanOrDefault(JsonNode node, boolean fallback) {
        if (node == null || node.isNull()) {
            return fallback;
        }
        return booleanOrFalse(node);
    }

    private static boolean booleanOrFalse(JsonNode node) {
        if (node == null || node.isNull()) {
            return false;
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        if (node.isTextual()) {
            return "true".equalsIgnoreCase(node.asText().trim())
                    || "1".equals(node.asText().trim());
        }
        return false;
    }
}
