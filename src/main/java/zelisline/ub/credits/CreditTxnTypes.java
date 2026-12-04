package zelisline.ub.credits;

public final class CreditTxnTypes {

    public static final String DEBT = "debt";
    public static final String PAYMENT = "payment";
    public static final String PAYMENT_REVERSAL = "payment_reversal";
    public static final String ADJUSTMENT = "adjustment";

    /** Customer merge on the cloud: one row out of each absorbed customer, one into the kept one; signed by delta. */
    public static final String MERGE = "merge";
    /** Movement-sync cut-over: brings this side to the figure the owner chose; signed by delta (ADR 0078 §3). */
    public static final String CUTOVER = "cutover";

    private CreditTxnTypes() {
    }
}
