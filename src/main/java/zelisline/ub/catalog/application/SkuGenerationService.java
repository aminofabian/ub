package zelisline.ub.catalog.application;

import java.util.Locale;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.catalog.domain.Category;
import zelisline.ub.catalog.repository.CategoryRepository;
import zelisline.ub.catalog.repository.ItemRepository;

/**
 * The single source of truth for auto-generated item SKUs.
 *
 * <p>A generated SKU is the category prefix plus a running number that starts at
 * {@code 0001} for each business and prefix: {@code CAKES-0001}, {@code CAKES-0002}, ...
 * The number is zero-padded to four digits and is not truncated once it passes 9999.
 * Brand, size and variant name never appear in a generated SKU (ADR 0097).
 *
 * <p>Numbers already present on items — including manually entered and imported
 * SKUs — count as taken, so generation never reuses a live SKU. Prefixes that two
 * categories share (for example two slugs that both shorten to {@code BEVERA}) share
 * one series, because SKUs are unique per business.
 */
@Service
@RequiredArgsConstructor
public class SkuGenerationService {

    static final long FIRST_SEQUENCE = 1L;
    static final int SEQUENCE_WIDTH = 4;
    static final int MAX_CATEGORY_PREFIX_CHARS = 6;
    static final String FALLBACK_PREFIX = "SKU";

    private final CategoryRepository categoryRepository;
    private final ItemRepository itemRepository;

    /** The SKU a new item in this category would receive now. Does not reserve it. */
    public String peekNextSku(String businessId, String categoryId) {
        return nextSku(businessId, resolvePrefix(businessId, categoryId), false);
    }

    /** The next free SKU for a new item in this category. Does not persist the item. */
    public String allocateSku(String businessId, String categoryId) {
        return nextSku(businessId, resolvePrefix(businessId, categoryId), true);
    }

    private String resolvePrefix(String businessId, String categoryId) {
        if (categoryId == null || categoryId.isBlank()) {
            return FALLBACK_PREFIX;
        }
        return categoryRepository.findByIdAndBusinessId(categoryId, businessId)
                .map(Category::getSlug)
                .map(SkuGenerationService::slugToCategoryPrefix)
                .orElse(FALLBACK_PREFIX);
    }

    /**
     * Uppercases the slug, strips everything but A-Z0-9, prefixes short results with
     * {@code CAT} and keeps at most six characters. Mirrors the SQL in
     * V497__item_skus_renumber_by_category.sql exactly.
     */
    static String slugToCategoryPrefix(String slug) {
        if (slug == null || slug.isBlank()) {
            return FALLBACK_PREFIX;
        }
        String u = slug.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        if (u.length() < 3) {
            u = ("CAT" + u).toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        }
        if (u.isEmpty()) {
            return FALLBACK_PREFIX;
        }
        return u.length() > MAX_CATEGORY_PREFIX_CHARS
                ? u.substring(0, MAX_CATEGORY_PREFIX_CHARS)
                : u;
    }

    static String formatSequence(long sequence) {
        if (sequence < FIRST_SEQUENCE) {
            throw new IllegalArgumentException("SKU sequence must be >= 1");
        }
        if (sequence < 10_000L) {
            return String.format(Locale.ROOT, "%0" + SEQUENCE_WIDTH + "d", sequence);
        }
        return Long.toString(sequence);
    }

    private String nextSku(String businessId, String prefix, boolean claim) {
        String pfx = prefix.toUpperCase(Locale.ROOT) + "-";
        long max = 0;
        for (String sku : itemRepository.findSkusByBusinessIdAll(businessId)) {
            if (sku == null || sku.isBlank() || !sku.startsWith(pfx)) {
                continue;
            }
            String tail = sku.substring(pfx.length());
            if (!isAllAsciiDigits(tail)) {
                continue;
            }
            try {
                long v = Long.parseLong(tail);
                if (v > max) {
                    max = v;
                }
            } catch (NumberFormatException ignored) {
                // A tail too large for a long cannot be a number this service produced.
            }
        }
        long candidate = max < FIRST_SEQUENCE ? FIRST_SEQUENCE : max + 1;
        if (candidate < FIRST_SEQUENCE) {
            throw new ResponseStatusException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "Could not allocate a unique SKU for prefix " + prefix
            );
        }
        if (!claim) {
            return pfx + formatSequence(candidate);
        }
        int guard = 0;
        while (itemRepository.existsByBusinessIdAndSku(businessId, pfx + formatSequence(candidate))) {
            candidate++;
            if (++guard > 10_000) {
                throw new ResponseStatusException(
                        HttpStatus.INTERNAL_SERVER_ERROR,
                        "Could not allocate a unique SKU for prefix " + prefix
                );
            }
        }
        return pfx + formatSequence(candidate);
    }

    private static boolean isAllAsciiDigits(String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }
}
