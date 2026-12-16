package zelisline.ub.tenancy.application;

import java.text.Normalizer;
import java.util.Collection;
import java.util.Locale;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.tenancy.domain.SignupBlacklistEntry;
import zelisline.ub.tenancy.domain.SignupBlacklistKind;
import zelisline.ub.tenancy.repository.SignupBlacklistRepository;

/**
 * Platform-wide sign-up denial list. A blocked tenant contributes its shop name
 * and its owners' sign-up identifiers. Every public door checks here before it
 * creates a business or account; sign-in is intentionally not checked, so an
 * unrelated existing account at another tenant still works.
 */
@Service
@RequiredArgsConstructor
public class SignupBlacklistService {

    private static final String NAME_REFUSED =
            "This shop name can't be used to sign up. Contact Kiosk support if you think this is a mistake.";
    private static final String EMAIL_REFUSED =
            "This email address can't be used to sign up. Contact Kiosk support if you think this is a mistake.";
    private static final String PHONE_REFUSED =
            "This phone number can't be used to sign up. Contact Kiosk support if you think this is a mistake.";

    private final SignupBlacklistRepository repository;

    @Transactional(readOnly = true)
    public void assertBusinessNameAllowed(String rawName) {
        assertNotBlocked(SignupBlacklistKind.NAME, normalizeName(rawName), NAME_REFUSED);
    }

    @Transactional(readOnly = true)
    public void assertEmailAllowed(String rawEmail) {
        assertNotBlocked(SignupBlacklistKind.EMAIL, normalizeEmail(rawEmail), EMAIL_REFUSED);
    }

    @Transactional(readOnly = true)
    public void assertPhoneAllowed(String rawPhone) {
        assertNotBlocked(SignupBlacklistKind.PHONE, normalizePhone(rawPhone), PHONE_REFUSED);
    }

    /**
     * Records every supplied identity for this tenant. Repeats and values that
     * already exist from another blocked tenant are no-ops.
     */
    @Transactional
    public void blacklistTenant(
            String sourceBusinessId,
            String name,
            Collection<String> emails,
            Collection<String> phones,
            String blockedBy
    ) {
        add(sourceBusinessId, SignupBlacklistKind.NAME, normalizeName(name), blockedBy);
        for (String email : safe(emails)) {
            add(sourceBusinessId, SignupBlacklistKind.EMAIL, normalizeEmail(email), blockedBy);
        }
        for (String phone : safe(phones)) {
            add(sourceBusinessId, SignupBlacklistKind.PHONE, normalizePhone(phone), blockedBy);
        }
    }

    private void assertNotBlocked(SignupBlacklistKind kind, String value, String message) {
        if (value == null || value.isBlank()) {
            return;
        }
        if (repository.existsByKindAndValue(kind, value)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, message);
        }
    }

    private void add(
            String sourceBusinessId,
            SignupBlacklistKind kind,
            String value,
            String blockedBy
    ) {
        if (value == null || value.isBlank()
                || repository.existsByKindAndValue(kind, value)) {
            return;
        }
        SignupBlacklistEntry entry = new SignupBlacklistEntry();
        entry.setSourceBusinessId(sourceBusinessId);
        entry.setKind(kind);
        entry.setValue(value);
        entry.setBlockedBy(blockedBy);
        repository.save(entry);
    }

    private static Collection<String> safe(Collection<String> values) {
        return values == null ? Set.of() : values;
    }

    static String normalizeName(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String folded = Normalizer.normalize(raw, Normalizer.Form.NFKC)
                .trim()
                .replaceAll("\\s+", " ")
                .toLowerCase(Locale.ROOT);
        return folded.isBlank() ? null : folded;
    }

    static String normalizeEmail(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return normalized.isBlank() ? null : normalized;
    }

    /**
     * A comparison key for a phone, not a display number. It accepts the local
     * Kenyan forms ({@code 0712…}, {@code 712…}), {@code +254…} and numbers with
     * another country code; those all become digits so formatting cannot evade a
     * block. Returns null for a value that is too short or too long to be a phone.
     */
    static String normalizePhone(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String digits = raw.replaceAll("\\D", "");
        if (digits.startsWith("00")) {
            digits = digits.substring(2);
        }
        if (digits.startsWith("0")) {
            digits = "254" + digits.substring(1);
        }
        // "+254 07xx…" keeps the trunk 0 after the country code.
        if (digits.matches("2540[17]\\d{8}")) {
            digits = "254" + digits.substring(4);
        }
        if (digits.length() == 9 && (digits.startsWith("7") || digits.startsWith("1"))) {
            digits = "254" + digits;
        }
        return digits.length() >= 8 && digits.length() <= 15 ? digits : null;
    }
}
