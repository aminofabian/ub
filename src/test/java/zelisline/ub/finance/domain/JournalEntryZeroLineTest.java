package zelisline.ub.finance.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

/**
 * V542 rejects journal lines with both debit and credit zero. Callers such as
 * zero-COGS sales used to add such no-op lines, so posting them must not create a
 * row that the new CHECK constraint refuses.
 */
class JournalEntryZeroLineTest {

    @Test
    void zeroDebitAndCreditDoNotAddLines() {
        JournalEntry entry = new JournalEntry();

        entry.debit("asset-account", BigDecimal.ZERO);
        entry.credit("expense-account", new BigDecimal("0.00"));

        assertThat(entry.getLines()).isEmpty();
        entry.assertBalanced();
    }

    @Test
    void nonZeroLinesAreStillAddedAndBalanced() {
        JournalEntry entry = new JournalEntry();

        entry.debit("asset-account", new BigDecimal("10.00"));
        entry.credit("revenue-account", new BigDecimal("10.00"));

        assertThat(entry.getLines()).hasSize(2);
        entry.assertBalanced();
    }
}
