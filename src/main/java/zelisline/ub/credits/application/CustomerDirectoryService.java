package zelisline.ub.credits.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.audit.AuditEventTypes;
import zelisline.ub.audit.application.AuditEventBuilder;
import zelisline.ub.audit.application.AuditEventPublisher;
import zelisline.ub.audit.domain.AuditEventActorType;
import zelisline.ub.audit.domain.AuditEventCategory;
import zelisline.ub.audit.domain.AuditEventSeverity;
import zelisline.ub.credits.api.dto.AddCustomerPhoneRequest;
import zelisline.ub.credits.api.dto.CreateCustomerRequest;
import zelisline.ub.credits.api.dto.CreditAccountSummaryResponse;
import zelisline.ub.credits.api.dto.CustomerPhoneDraft;
import zelisline.ub.credits.api.dto.CustomerPhoneResponse;
import zelisline.ub.credits.api.dto.CustomerResponse;
import zelisline.ub.credits.api.dto.OutstandingTabRowResponse;
import zelisline.ub.credits.api.dto.PatchCustomerRequest;
import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.domain.Customer;
import zelisline.ub.credits.domain.CustomerOrigins;
import zelisline.ub.credits.domain.CustomerPhone;
import zelisline.ub.credits.domain.CustomerPhoneNormalizer;
import zelisline.ub.credits.domain.MaskedMsisdn;
import zelisline.ub.credits.domain.PayerNameNormalizer;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.credits.repository.CustomerPhoneRepository;
import zelisline.ub.credits.repository.CustomerRepository;

@Service
@RequiredArgsConstructor
public class CustomerDirectoryService {

    private static final Pattern UUID_LIKE =
            Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final CustomerRepository customerRepository;
    private final CustomerPhoneRepository customerPhoneRepository;
    private final CreditAccountRepository creditAccountRepository;
    private final AuditEventPublisher auditEventPublisher;
    private final AuditEventBuilder auditEventBuilder;
    private final CustomerPhoneVerificationService customerPhoneVerificationService;
    private final MpesaPayerIdentityService mpesaPayerIdentityService;

    @Transactional(readOnly = true)
    public Page<CustomerResponse> list(
            String businessId,
            String phoneQuery,
            String q,
            Instant createdFrom,
            Instant createdToExclusive,
            Pageable pageable
    ) {
        String flexible = q != null && !q.isBlank() ? q.trim() : null;
        String phoneOnly = phoneQuery != null && !phoneQuery.isBlank() ? phoneQuery.trim() : null;
        if (flexible == null && phoneOnly != null) {
            String normalized = CustomerPhoneNormalizer.normalize(phoneOnly);
            if (normalized.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Phone search requires digits");
            }
        }
        Page<Customer> page = resolveListPage(
                businessId, phoneOnly, flexible, createdFrom, createdToExclusive, pageable);
        List<Customer> rows = page.getContent();
        Map<String, List<CustomerPhone>> phonesByCustomer = phonesGroupedByCustomer(rows);
        Map<String, CreditAccount> creditByCustomer = creditByCustomer(rows);
        List<CustomerResponse> mapped = rows.stream()
                .map(c -> assembleResponse(c, phonesByCustomer.get(c.getId()), creditByCustomer.get(c.getId())))
                .toList();
        return new PageImpl<>(mapped, page.getPageable(), page.getTotalElements());
    }

    @Transactional(readOnly = true)
    public List<OutstandingTabRowResponse> listOutstandingTabs(String businessId, String query) {
        List<CreditAccount> accounts = creditAccountRepository.findOutstandingByBusinessId(businessId);
        if (accounts.isEmpty()) {
            return List.of();
        }
        List<String> customerIds = accounts.stream().map(CreditAccount::getCustomerId).distinct().toList();
        Map<String, Customer> customers = new HashMap<>();
        for (Customer c : customerRepository.findAllById(customerIds)) {
            if (c.getDeletedAt() == null) {
                customers.put(c.getId(), c);
            }
        }
        Map<String, String> primaryPhone = new HashMap<>();
        Map<String, String> primaryPhoneId = new HashMap<>();
        Set<String> verifiedCustomers = new HashSet<>();
        for (CustomerPhone p : customerPhoneRepository.findByCustomerIdIn(customerIds)) {
            if (p.isPrimary() || !primaryPhone.containsKey(p.getCustomerId())) {
                primaryPhone.put(p.getCustomerId(), p.getPhone());
                primaryPhoneId.put(p.getCustomerId(), p.getId());
            }
            if (p.getVerifiedAt() != null) {
                verifiedCustomers.add(p.getCustomerId());
            }
        }
        String q = query == null ? "" : query.trim().toLowerCase();
        String qDigits = CustomerPhoneNormalizer.normalize(query == null ? "" : query);
        List<OutstandingTabRowResponse> out = new ArrayList<>();
        for (CreditAccount acc : accounts) {
            Customer c = customers.get(acc.getCustomerId());
            if (c == null) {
                continue;
            }
            String phone = primaryPhone.get(c.getId());
            if (!q.isEmpty()) {
                boolean nameHit = c.getName() != null && c.getName().toLowerCase().contains(q);
                boolean phoneHit = phone != null && !qDigits.isEmpty() && phone.contains(qDigits);
                if (!nameHit && !phoneHit) {
                    continue;
                }
            }
            out.add(new OutstandingTabRowResponse(
                    c.getId(),
                    c.getName(),
                    phone,
                    acc.getBalanceOwed(),
                    acc.isCreditSuspended(),
                    verifiedCustomers.contains(c.getId()),
                    primaryPhoneId.get(c.getId())
            ));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public CustomerResponse get(String businessId, String customerId) {
        Customer customer = loadActive(businessId, customerId);
        return toResponseSingle(businessId, customer);
    }

    /**
     * Resolve a customer id from either:
     * - a UUID customer id, or
     * - a phone string (normalized to digits) that must match exactly one active customer in the tenant.
     *
     * Returns 404 if not found; 409 if the phone matches multiple customers.
     */
    @Transactional(readOnly = true)
    public String resolveCustomerIdOrThrow(String businessId, String idOrPhone) {
        String key = idOrPhone == null ? "" : idOrPhone.trim();
        if (key.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Customer identifier required");
        }
        if (UUID_LIKE.matcher(key).matches()) {
            // Ensure it exists and belongs to this tenant.
            loadActive(businessId, key);
            return key;
        }
        String normalized = CustomerPhoneNormalizer.normalize(key);
        if (normalized.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Phone search requires digits");
        }
        Page<Customer> page = customerRepository.findByBusinessIdAndPhoneNormalized(
                businessId, normalized, PageRequest.of(0, 2));
        List<Customer> rows = page.getContent();
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found");
        }
        if (rows.size() > 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Phone matches multiple customers");
        }
        return rows.getFirst().getId();
    }

    /** The result of looking a customer up by phone: none on file, exactly one, or several. */
    public record PhoneMatch(String customerId, boolean ambiguous) {
        public static final PhoneMatch NONE = new PhoneMatch(null, false);

        public boolean isNone() {
            return customerId == null && !ambiguous;
        }
    }

    /**
     * Look an active customer up by phone: {@code NONE} when the number is blank or no one has it, one
     * id when exactly one does, or {@code ambiguous} when several do (the caller decides rather than
     * guess which). Unlike {@link #resolveCustomerIdOrThrow} this never throws, so it is safe to call
     * inside a wider transaction without marking it rollback-only.
     */
    @Transactional(readOnly = true)
    public PhoneMatch findByPhone(String businessId, String phone) {
        String normalized = CustomerPhoneNormalizer.normalize(phone == null ? "" : phone.trim());
        if (normalized.isEmpty()) {
            return PhoneMatch.NONE;
        }
        List<Customer> rows = customerRepository
                .findByBusinessIdAndPhoneNormalized(businessId, normalized, PageRequest.of(0, 2)).getContent();
        if (rows.isEmpty()) {
            return PhoneMatch.NONE;
        }
        return rows.size() == 1 ? new PhoneMatch(rows.getFirst().getId(), false) : new PhoneMatch(null, true);
    }

    @Transactional
    public CustomerResponse create(String businessId, CreateCustomerRequest request) {
        return create(businessId, request, null);
    }

    @Transactional
    public CustomerResponse create(String businessId, CreateCustomerRequest request, String actorUserId) {
        List<CustomerPhoneDraft> drafts = normalizedPrimaryDrafts(request.phones());
        assertDistinctNormalizedInRequest(drafts);
        for (CustomerPhoneDraft d : drafts) {
            assertPhoneAvailable(businessId, d.phone());
        }

        Instant verifiedAt = null;
        String token = request.phoneVerificationToken();
        if (token != null && !token.isBlank()) {
            CustomerPhoneDraft primary = drafts.stream()
                    .filter(d -> Boolean.TRUE.equals(d.primary()))
                    .findFirst()
                    .orElse(drafts.getFirst());
            customerPhoneVerificationService.consumeRegistrationToken(businessId, token, primary.phone());
            verifiedAt = Instant.now();
        }

        String primaryPhone = drafts.isEmpty() ? null : drafts.getFirst().phone();
        Optional<Customer> inferred = mpesaPayerIdentityService.attachStaffRegistration(
                businessId, request.name().trim(), primaryPhone);
        if (inferred.isPresent()) {
            Customer existing = inferred.get();
            if (verifiedAt != null) {
                mpesaPayerIdentityService.markSelfVerified(existing, primaryPhone);
            }
            publishCustomerEvent(businessId, existing, actorUserId, AuditEventTypes.CUSTOMER_UPDATED, null);
            return toResponseSingle(businessId, existing);
        }

        Customer customer = new Customer();
        customer.setBusinessId(businessId);
        customer.setCustomerNo(customerRepository.nextCustomerNo(businessId).map(n -> n + 1).orElse(1L));
        customer.setName(request.name().trim());
        String[] parts = PayerNameNormalizer.splitDisplayName(request.name());
        customer.setFirstName(parts[0].isEmpty() ? null : parts[0]);
        customer.setLastName(parts[1].isEmpty() ? null : parts[1]);
        customer.setFirstNameNorm(PayerNameNormalizer.normalize(parts[0]));
        customer.setLastNameNorm(PayerNameNormalizer.normalize(parts[1]));
        customer.setOrigin(verifiedAt != null ? CustomerOrigins.SELF_VERIFIED : CustomerOrigins.STAFF);
        customer.setEmail(blankToNull(request.email()));
        customer.setNotes(blankToNull(request.notes()));
        customerRepository.save(customer);

        persistPhonesFromDrafts(businessId, customer.getId(), drafts, verifiedAt);
        String fp = MaskedMsisdn.fingerprint(primaryPhone);
        String identityKey = PayerNameNormalizer.identityKey(
                customer.getFirstNameNorm(), customer.getLastNameNorm(), fp);
        if (identityKey != null
                && customerRepository.findByBusinessIdAndMpesaIdentityKeyAndDeletedAtIsNull(businessId, identityKey)
                        .isEmpty()) {
            customer.setMpesaIdentityKey(identityKey);
            customerRepository.save(customer);
        }
        openCreditAccount(businessId, customer.getId(), request.creditLimit());
        publishCustomerEvent(businessId, customer, actorUserId, AuditEventTypes.CUSTOMER_CREATED, null);
        if (request.creditLimit() != null && request.creditLimit().signum() >= 0) {
            publishCustomerEvent(businessId, customer, actorUserId, AuditEventTypes.CUSTOMER_CREDIT_LIMIT_CHANGED,
                    map("creditLimit", map("old", null, "new", request.creditLimit().toPlainString())));
        }
        return toResponseSingle(businessId, customer);
    }

    @Transactional
    public CustomerResponse patch(String businessId, String customerId, PatchCustomerRequest patch) {
        return patch(businessId, customerId, patch, null);
    }

    @Transactional
    public CustomerResponse patch(String businessId, String customerId, PatchCustomerRequest patch, String actorUserId) {
        Customer customer = loadActive(businessId, customerId);
        Map<String, Object> oldState = customerSnapshot(customer);
        BigDecimal oldCreditLimit = null;
        Boolean oldSuspended = null;
        if (patch.creditLimit() != null || patch.creditSuspended() != null) {
            CreditAccount account = creditAccountRepository
                    .findByCustomerIdAndBusinessId(customerId, businessId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Credit account not found"));
            oldCreditLimit = account.getCreditLimit();
            oldSuspended = account.isCreditSuspended();
            if (patch.creditAccountVersion() != null && patch.creditAccountVersion() != account.getVersion()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Stale credit account version");
            }
            if (patch.creditLimit() != null) {
                account.setCreditLimit(patch.creditLimit());
            }
            if (patch.creditSuspended() != null) {
                account.setCreditSuspended(patch.creditSuspended());
            }
            if (!java.util.Objects.equals(oldCreditLimit, account.getCreditLimit())
                    || oldSuspended != account.isCreditSuspended()) {
                // Last writer wins between the till and the cloud (ADR 0078 D4).
                account.setCreditSettingsChangedAt(java.time.Instant.now());
            }
            creditAccountRepository.save(account);
        }
        if (patch.version() != null && patch.version() != customer.getVersion()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Stale customer version");
        }
        if (patch.name() != null && !patch.name().isBlank()) {
            String trimmed = patch.name().trim();
            customer.setName(trimmed);
            String[] parts = PayerNameNormalizer.splitDisplayName(trimmed);
            customer.setFirstName(parts[0].isEmpty() ? null : parts[0]);
            customer.setLastName(parts[1].isEmpty() ? null : parts[1]);
            customer.setFirstNameNorm(PayerNameNormalizer.normalize(parts[0]));
            customer.setLastNameNorm(PayerNameNormalizer.normalize(parts[1]));
        }
        if (patch.email() != null) {
            customer.setEmail(blankToNull(patch.email()));
        }
        if (patch.notes() != null) {
            customer.setNotes(blankToNull(patch.notes()));
        }
        if (patch.tags() != null) {
            customer.setTags(CustomerTags.serialize(patch.tags()));
        }
        customerRepository.save(customer);

        Map<String, Object> newState = customerSnapshot(customer);
        Map<String, Object> diff = compactDiff(oldState, newState);
        if (!diff.isEmpty()) {
            publishCustomerEvent(businessId, customer, actorUserId, AuditEventTypes.CUSTOMER_UPDATED, diff);
        }
        if (patch.creditLimit() != null && oldCreditLimit != null
                && oldCreditLimit.compareTo(patch.creditLimit()) != 0) {
            publishCustomerEvent(businessId, customer, actorUserId, AuditEventTypes.CUSTOMER_CREDIT_LIMIT_CHANGED,
                    map("creditLimit", map(
                            "old", oldCreditLimit.toPlainString(),
                            "new", patch.creditLimit().toPlainString())));
        }
        if (patch.creditSuspended() != null && oldSuspended != null
                && oldSuspended != patch.creditSuspended()) {
            publishCustomerEvent(businessId, customer, actorUserId, AuditEventTypes.CUSTOMER_CREDIT_SUSPENDED,
                    map("creditSuspended", map("old", oldSuspended, "new", patch.creditSuspended())));
        }
        return toResponseSingle(businessId, customer);
    }

    @Transactional
    public void softDelete(String businessId, String customerId) {
        softDelete(businessId, customerId, null);
    }

    @Transactional
    public void softDelete(String businessId, String customerId, String actorUserId) {
        Customer customer = loadActive(businessId, customerId);
        customer.setDeletedAt(Instant.now());
        customerRepository.save(customer);
        customerPhoneRepository.deleteByCustomerId(customerId);
        publishCustomerEvent(businessId, customer, actorUserId, AuditEventTypes.CUSTOMER_DELETED, null);
    }

    @Transactional
    public CustomerResponse addPhone(String businessId, String customerId, AddCustomerPhoneRequest request) {
        return addPhone(businessId, customerId, request, null);
    }

    @Transactional
    public CustomerResponse addPhone(String businessId, String customerId, AddCustomerPhoneRequest request, String actorUserId) {
        Customer customer = loadActive(businessId, customerId);
        String normalized = normalizedPhoneOrThrow(request.phone());
        assertPhoneAvailable(businessId, normalized);
        boolean wantsPrimary = Boolean.TRUE.equals(request.primary());
        if (wantsPrimary) {
            clearPrimary(customerId);
        }
        CustomerPhone row = new CustomerPhone();
        row.setBusinessId(businessId);
        row.setCustomerId(customerId);
        row.setPhone(normalized);
        boolean primary = wantsPrimary || !anyPrimary(customerId);
        row.setPrimary(primary);
        customerPhoneRepository.save(row);
        if (primary) {
            demoteOtherPrimaries(customerId, row.getId());
        }
        publishCustomerEvent(businessId, customer, actorUserId, AuditEventTypes.CUSTOMER_UPDATED,
                map("phoneAdded", map("phone", normalized, "primary", primary)));
        return toResponseSingle(businessId, customerRepository.findById(customerId).orElseThrow());
    }

    @Transactional
    public CustomerResponse setPrimaryPhone(String businessId, String customerId, String phoneId) {
        return setPrimaryPhone(businessId, customerId, phoneId, null);
    }

    @Transactional
    public CustomerResponse setPrimaryPhone(String businessId, String customerId, String phoneId, String actorUserId) {
        Customer customer = loadActive(businessId, customerId);
        CustomerPhone row = customerPhoneRepository.findById(phoneId)
                .filter(p -> businessId.equals(p.getBusinessId()) && customerId.equals(p.getCustomerId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Phone not found"));
        clearPrimary(customerId);
        row.setPrimary(true);
        customerPhoneRepository.save(row);
        publishCustomerEvent(businessId, customer, actorUserId, AuditEventTypes.CUSTOMER_UPDATED,
                map("primaryPhone", map("phoneId", phoneId, "phone", row.getPhone())));
        return toResponseSingle(businessId, customerRepository.findById(customerId).orElseThrow());
    }

    private Page<Customer> resolveListPage(
            String businessId,
            String phoneRaw,
            String flexibleQuery,
            Instant createdFrom,
            Instant createdToExclusive,
            Pageable pageable
    ) {
        if (flexibleQuery != null && !flexibleQuery.isBlank()) {
            String trimmed = flexibleQuery.trim();
            String digits = CustomerPhoneNormalizer.normalize(trimmed);
            // Name part only when the query has letters (avoid matching every name on "07").
            boolean hasLetters = trimmed.chars().anyMatch(Character::isLetter);
            String namePart = hasLetters ? trimmed.toLowerCase() : null;
            String phoneDigits = digits.isEmpty() ? null : digits;
            Long customerNo = parseCustomerNoQuery(trimmed);
            if (namePart == null && phoneDigits == null && customerNo == null) {
                return Page.empty(pageable);
            }
            return customerRepository.findByBusinessIdAndNameOrPhoneContains(
                    businessId,
                    namePart,
                    phoneDigits,
                    customerNo,
                    createdFrom,
                    createdToExclusive,
                    pageable);
        }
        boolean hasRange = createdFrom != null || createdToExclusive != null;
        if (phoneRaw == null || phoneRaw.isBlank()) {
            if (!hasRange) {
                return customerRepository.findByBusinessIdAndDeletedAtIsNullOrderByCustomerNoAscNameAsc(
                        businessId, pageable);
            }
            return customerRepository.findByBusinessIdAndDeletedAtIsNullAndCreatedAtRange(
                    businessId, createdFrom, createdToExclusive, pageable);
        }
        String normalized = CustomerPhoneNormalizer.normalize(phoneRaw);
        if (!hasRange) {
            return customerRepository.findByBusinessIdAndPhoneNormalized(
                    businessId, normalized, pageable);
        }
        return customerRepository.findByBusinessIdAndPhoneNormalizedAndCreatedAtRange(
                businessId, normalized, createdFrom, createdToExclusive, pageable);
    }

    private static Long parseCustomerNoQuery(String trimmed) {
        if (trimmed == null || trimmed.isBlank()) {
            return null;
        }
        String raw = trimmed.trim();
        if (raw.startsWith("#")) {
            raw = raw.substring(1);
        } else if (raw.length() >= 2 && (raw.charAt(0) == 'C' || raw.charAt(0) == 'c')
                && (raw.charAt(1) == '-' || raw.charAt(1) == '#')) {
            raw = raw.substring(2);
        }
        if (raw.isEmpty() || !raw.chars().allMatch(Character::isDigit)) {
            return null;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Customer loadActive(String businessId, String customerId) {
        return customerRepository.findByIdAndBusinessIdAndDeletedAtIsNull(customerId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found"));
    }

    /**
     * Marks one of a customer's numbers as verified by a person, or takes that mark away.
     *
     * <p>The same status a customer earns by entering their own code, given by someone trusted instead: the phone row gets
     * its `verifiedAt`, the shop can see who did it in the customer's audit trail, and the badge that follows is the one
     * the profile, the credit screens and the counter all read.
     */
    @Transactional
    public CustomerResponse setPhoneVerified(
            String businessId,
            String customerId,
            String phoneId,
            boolean verified,
            String actorUserId
    ) {
        Customer customer = loadActive(businessId, customerId);
        CustomerPhone phone = customerPhoneRepository.findById(phoneId)
                .filter((row) -> customerId.equals(row.getCustomerId()) && businessId.equals(row.getBusinessId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "That number is not on this customer"));
        Instant now = Instant.now();
        if (verified && phone.getVerifiedAt() == null) {
            phone.setVerifiedAt(now);
        } else if (!verified) {
            phone.setVerifiedAt(null);
        } else {
            // Already verified: say so without moving the date, so the record keeps the first time it happened.
            return toResponseSingle(businessId, customer);
        }
        customerPhoneRepository.save(phone);
        publishCustomerEvent(businessId, customer, actorUserId, AuditEventTypes.CUSTOMER_UPDATED, null);
        return toResponseSingle(businessId, customer);
    }

    private CustomerResponse toResponseSingle(String businessId, Customer customer) {
        List<CustomerPhone> phones = customerPhoneRepository.findByCustomerIdOrderByCreatedAtAsc(customer.getId());
        CreditAccount acc = creditAccountRepository
                .findByCustomerIdAndBusinessId(customer.getId(), businessId)
                .orElse(null);
        return assembleResponse(customer, phones, acc);
    }

    private Map<String, List<CustomerPhone>> phonesGroupedByCustomer(List<Customer> customers) {
        if (customers.isEmpty()) {
            return Map.of();
        }
        List<String> ids = customers.stream().map(Customer::getId).toList();
        List<CustomerPhone> all = customerPhoneRepository.findByCustomerIdIn(ids);
        Map<String, List<CustomerPhone>> map = new HashMap<>();
        for (CustomerPhone p : all) {
            map.computeIfAbsent(p.getCustomerId(), k -> new ArrayList<>()).add(p);
        }
        return map;
    }

    private Map<String, CreditAccount> creditByCustomer(List<Customer> customers) {
        if (customers.isEmpty()) {
            return Map.of();
        }
        List<String> ids = customers.stream().map(Customer::getId).toList();
        return creditAccountRepository.findByCustomerIdIn(ids).stream()
                .collect(Collectors.toMap(CreditAccount::getCustomerId, a -> a, (a, b) -> a));
    }

    private CustomerResponse assembleResponse(Customer c, List<CustomerPhone> phones, CreditAccount acc) {
        List<CustomerPhoneResponse> phoneResponses = Optional.ofNullable(phones).orElse(List.of()).stream()
                .map(p -> new CustomerPhoneResponse(
                        p.getId(),
                        p.getPhone(),
                        p.getMaskedMsisdn(),
                        p.getAssignedMsisdn(),
                        p.getMaskedMsisdn() != null
                                ? MaskedMsisdn.displayMasked(p.getMaskedMsisdn())
                                : null,
                        p.isPrimary(),
                        p.getVerifiedAt(),
                        p.getCreatedAt()))
                .toList();
        return new CustomerResponse(
                c.getId(),
                c.getCustomerNo(),
                c.getName(),
                c.getFirstName(),
                c.getLastName(),
                c.getOrigin(),
                c.getEmail(),
                c.getNotes(),
                CustomerTags.parse(c.getTags()),
                c.getVersion(),
                c.getCreatedAt(),
                c.getUpdatedAt(),
                phoneResponses,
                toCreditSummary(acc)
        );
    }

    private static CreditAccountSummaryResponse toCreditSummary(CreditAccount a) {
        if (a == null) {
            return new CreditAccountSummaryResponse(BigDecimal.ZERO, BigDecimal.ZERO, 0, null, false, 0);
        }
        return new CreditAccountSummaryResponse(
                a.getBalanceOwed(),
                a.getWalletBalance(),
                a.getLoyaltyPoints(),
                a.getCreditLimit(),
                a.isCreditSuspended(),
                a.getVersion()
        );
    }

    private void openCreditAccount(String businessId, String customerId, BigDecimal creditLimit) {
        CreditAccount row = new CreditAccount();
        row.setBusinessId(businessId);
        row.setCustomerId(customerId);
        row.setCreditLimit(creditLimit);
        creditAccountRepository.save(row);
    }

    public CreditAccount ensureCreditAccount(String businessId, String customerId) {
        return creditAccountRepository.findByCustomerIdAndBusinessId(customerId, businessId)
                .orElseGet(() -> {
                    openCreditAccount(businessId, customerId, null);
                    return creditAccountRepository
                            .findByCustomerIdAndBusinessId(customerId, businessId)
                            .orElseThrow(() -> new ResponseStatusException(
                                    HttpStatus.INTERNAL_SERVER_ERROR, "Could not open a tab for this customer"));
                });
    }

    private void persistPhonesFromDrafts(
            String businessId,
            String customerId,
            List<CustomerPhoneDraft> drafts,
            Instant verifiedAt
    ) {
        for (CustomerPhoneDraft d : drafts) {
            String normalized = normalizedPhoneOrThrow(d.phone());
            CustomerPhone row = new CustomerPhone();
            row.setBusinessId(businessId);
            row.setCustomerId(customerId);
            row.setPhone(normalized);
            row.setPrimary(Boolean.TRUE.equals(d.primary()));
            if (Boolean.TRUE.equals(d.primary()) && verifiedAt != null) {
                row.setVerifiedAt(verifiedAt);
            }
            customerPhoneRepository.save(row);
        }
        ensureSinglePrimary(customerId);
    }

    private void ensureSinglePrimary(String customerId) {
        List<CustomerPhone> list = customerPhoneRepository.findByCustomerIdOrderByCreatedAtAsc(customerId);
        long prim = list.stream().filter(CustomerPhone::isPrimary).count();
        if (prim == 0 && !list.isEmpty()) {
            CustomerPhone first = list.getFirst();
            first.setPrimary(true);
            customerPhoneRepository.save(first);
            demoteOtherPrimaries(customerId, first.getId());
            return;
        }
        if (prim > 1) {
            String winner = list.stream().filter(CustomerPhone::isPrimary).findFirst().orElseThrow().getId();
            demoteOtherPrimaries(customerId, winner);
        }
    }

    private void demoteOtherPrimaries(String customerId, String winnerId) {
        List<CustomerPhone> list = customerPhoneRepository.findByCustomerIdOrderByCreatedAtAsc(customerId);
        boolean dirty = false;
        for (CustomerPhone p : list) {
            if (p.isPrimary() && !p.getId().equals(winnerId)) {
                p.setPrimary(false);
                dirty = true;
            }
        }
        if (dirty) {
            customerPhoneRepository.saveAll(list);
        }
    }

    private void clearPrimary(String customerId) {
        List<CustomerPhone> list = customerPhoneRepository.findByCustomerIdOrderByCreatedAtAsc(customerId);
        boolean dirty = false;
        for (CustomerPhone p : list) {
            if (p.isPrimary()) {
                p.setPrimary(false);
                dirty = true;
            }
        }
        if (dirty) {
            customerPhoneRepository.saveAll(list);
        }
    }

    private boolean anyPrimary(String customerId) {
        return customerPhoneRepository.findByCustomerIdOrderByCreatedAtAsc(customerId).stream()
                .anyMatch(CustomerPhone::isPrimary);
    }

    private static List<CustomerPhoneDraft> normalizedPrimaryDrafts(List<CustomerPhoneDraft> phones) {
        List<CustomerPhoneDraft> normalized = phones.stream()
                .map(d -> new CustomerPhoneDraft(CustomerPhoneNormalizer.normalize(d.phone()), d.primary()))
                .toList();
        int winner = IntStream.range(0, normalized.size())
                .filter(i -> Boolean.TRUE.equals(normalized.get(i).primary()))
                .findFirst()
                .orElse(-1);
        if (winner < 0) {
            return IntStream.range(0, normalized.size())
                    .mapToObj(i -> new CustomerPhoneDraft(normalized.get(i).phone(), i == 0))
                    .toList();
        }
        final int w = winner;
        return IntStream.range(0, normalized.size())
                .mapToObj(i -> new CustomerPhoneDraft(normalized.get(i).phone(), i == w))
                .toList();
    }

    private static void assertDistinctNormalizedInRequest(List<CustomerPhoneDraft> drafts) {
        Set<String> seen = new HashSet<>();
        for (CustomerPhoneDraft d : drafts) {
            if (d.phone().isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Each phone must contain digits");
            }
            if (!seen.add(d.phone())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Duplicate phone in request");
            }
        }
    }

    private void assertPhoneAvailable(String businessId, String normalizedPhone) {
        if (normalizedPhone.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Phone must contain digits");
        }
        if (customerPhoneRepository.existsByBusinessIdAndPhone(businessId, normalizedPhone)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Phone already in use for this business");
        }
    }

    private static String normalizedPhoneOrThrow(String raw) {
        String n = CustomerPhoneNormalizer.normalize(raw);
        if (n.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Phone must contain digits");
        }
        return n;
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private Map<String, Object> customerSnapshot(Customer customer) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("name", customer.getName());
        snapshot.put("email", customer.getEmail());
        snapshot.put("notes", customer.getNotes());
        snapshot.put("tags", CustomerTags.parse(customer.getTags()));
        return snapshot;
    }

    private Map<String, Object> compactDiff(Map<String, Object> oldState, Map<String, Object> newState) {
        Map<String, Object> diff = new LinkedHashMap<>();
        for (String key : oldState.keySet()) {
            Object oldVal = oldState.get(key);
            Object newVal = newState.get(key);
            if (!Objects.equals(oldVal, newVal)) {
                diff.put(key, map("old", oldVal, "new", newVal));
            }
        }
        return diff;
    }

    private static Map<String, Object> map(Object... entries) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) {
            map.put((String) entries[i], entries[i + 1]);
        }
        return map;
    }

    private void publishCustomerEvent(String businessId, Customer customer, String actorUserId,
                                      String eventType, Object diff) {
        AuditEventActorType actorType = actorUserId != null && !actorUserId.isBlank()
                ? AuditEventActorType.USER
                : AuditEventActorType.SYSTEM;
        auditEventPublisher.publish(auditEventBuilder.builder(AuditEventCategory.CUSTOMERS, eventType, AuditEventSeverity.INFO)
                .businessId(businessId)
                .actor(actorUserId, actorType)
                .target("customer", customer.getId())
                .targetLabel(customer.getName())
                .source("web_admin")
                .diff(diff)
                .build());
    }
}
