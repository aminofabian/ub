package zelisline.ub.finance.application;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import zelisline.ub.finance.domain.JournalEntry;
import zelisline.ub.finance.domain.JournalLine;
import zelisline.ub.finance.repository.JournalEntryRepository;
import zelisline.ub.finance.repository.JournalLineRepository;

@Service
@RequiredArgsConstructor
public class LedgerPostingService implements LedgerPostingPort {

    private final LedgerBootstrapService ledgerBootstrapService;
    private final JournalEntryRepository journalEntryRepository;
    private final JournalLineRepository journalLineRepository;

    @Override
    @Transactional
    public String post(JournalEntry entry) {
        prepare(entry);
        entry.setRevision(1);
        entry.setReversalOfId(null);
        persist(entry);
        return entry.getId();
    }

    @Override
    @Transactional
    public String postNextRevision(JournalEntry entry) {
        prepare(entry);
        List<JournalEntry> history = history(entry.getBusinessId(), entry.getSourceType(), entry.getSourceId());
        entry.setRevision(history.isEmpty() ? 1 : history.getFirst().getRevision() + 1);
        entry.setReversalOfId(null);
        persist(entry);
        return entry.getId();
    }

    @Override
    @Transactional
    public String replace(String businessId, String sourceType, String sourceId, JournalEntry entry) {
        prepare(entry);
        List<JournalEntry> history = history(businessId, sourceType, sourceId);
        if (history.isEmpty()) {
            throw new IllegalStateException(
                    "Journal entry not found for replacement: " + sourceType + "/" + sourceId);
        }
        JournalEntry current = history.getFirst();
        if (current.getReversalOfId() != null) {
            throw new IllegalStateException(
                    "Journal entry is already reversed: " + current.getId());
        }
        persist(reversal(current, current.getRevision() + 1));
        entry.setBusinessId(businessId);
        entry.setSourceType(sourceType);
        entry.setSourceId(sourceId);
        entry.setRevision(current.getRevision() + 2);
        entry.setReversalOfId(null);
        persist(entry);
        return entry.getId();
    }

    @Override
    @Transactional
    public void reverseBySource(String businessId, String sourceType, String sourceId) {
        List<JournalEntry> history = history(businessId, sourceType, sourceId);
        if (history.isEmpty()) {
            return;
        }
        JournalEntry current = history.getFirst();
        if (current.getReversalOfId() != null) {
            return;
        }
        persist(reversal(current, current.getRevision() + 1));
    }

    private void prepare(JournalEntry entry) {
        ledgerBootstrapService.ensureStandardAccounts(entry.getBusinessId());
        entry.assertBalanced();
        for (JournalLine line : entry.getLines()) {
            line.setBusinessId(entry.getBusinessId());
        }
    }

    private void persist(JournalEntry entry) {
        journalEntryRepository.saveAndFlush(entry);
        for (JournalLine line : entry.getLines()) {
            line.setJournalEntryId(entry.getId());
        }
        journalLineRepository.saveAll(entry.getLines());
    }

    private List<JournalEntry> history(String businessId, String sourceType, String sourceId) {
        return journalEntryRepository
                .findAllByBusinessIdAndSourceTypeAndSourceIdOrderByRevisionDescIdDesc(
                        businessId, sourceType, sourceId);
    }

    private JournalEntry reversal(JournalEntry current, int revision) {
        List<JournalLine> oldLines = journalLineRepository.findByJournalEntryId(current.getId());
        if (oldLines.isEmpty()) {
            throw new IllegalStateException("Cannot reverse a journal with no lines: " + current.getId());
        }
        JournalEntry reversal = new JournalEntry();
        reversal.setBusinessId(current.getBusinessId());
        reversal.setBranchId(current.getBranchId());
        reversal.setEntryDate(LocalDate.now(ZoneOffset.UTC));
        reversal.setSourceType(current.getSourceType());
        reversal.setSourceId(current.getSourceId());
        reversal.setRevision(revision);
        reversal.setReversalOfId(current.getId());
        reversal.setMemo("Reversal of journal " + current.getId());
        List<JournalLine> lines = new ArrayList<>(oldLines.size());
        for (JournalLine line : oldLines) {
            JournalLine mirrored = new JournalLine();
            mirrored.setLedgerAccountId(line.getLedgerAccountId());
            mirrored.setDebit(line.getCredit());
            mirrored.setCredit(line.getDebit());
            lines.add(mirrored);
        }
        reversal.setLines(lines);
        for (JournalLine line : lines) {
            line.setBusinessId(current.getBusinessId());
        }
        reversal.assertBalanced();
        return reversal;
    }
}
