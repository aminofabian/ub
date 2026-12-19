package zelisline.ub.finance.application;

import zelisline.ub.finance.domain.JournalEntry;

public interface LedgerPostingPort {

    /**
     * Persist a balanced journal entry with its lines.
     * Auto-ensures standard accounts exist for the business.
     *
     * @return the persisted journal entry id
     * @throws IllegalStateException if the entry is not balanced
     */
    String post(JournalEntry entry);

    /**
     * Post another journal for an existing source without rewriting its history.
     * Used for legitimate repeated events (for example a second payment reclass).
     */
    String postNextRevision(JournalEntry entry);

    /**
     * Replace an existing source journal with an immutable reversal plus a new revision.
     * The old entry and its lines stay in place; the returned id identifies the new revision.
     *
     * @return the reused journal entry id
     * @throws IllegalStateException if the entry is not balanced or not found
     */
    String replace(String businessId, String sourceType, String sourceId, JournalEntry entry);

    /**
     * Reverse the current journal for a source by posting its reversal.
     * No-op when no current (non-reversal) journal exists.
     */
    void reverseBySource(String businessId, String sourceType, String sourceId);

    /** Historical name retained as an alias; it now appends a reversal instead of deleting. */
    @Deprecated
    default void deleteBySource(String businessId, String sourceType, String sourceId) {
        reverseBySource(businessId, sourceType, sourceId);
    }
}
