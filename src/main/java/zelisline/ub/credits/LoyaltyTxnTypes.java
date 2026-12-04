package zelisline.ub.credits;

public final class LoyaltyTxnTypes {

    public static final String EARN = "earn";
    public static final String REDEEM = "redeem";
    public static final String ADJUST_CLAW_VOID = "adjust_claw_void";
    public static final String ADJUST_REFUND = "adjust_refund";

    /** Customer merge on the cloud: one row out of each absorbed customer, one into the kept one; signed by delta. */
    public static final String MERGE = "merge";
    /** Movement-sync cut-over: brings this side to the figure the owner chose; signed by delta (ADR 0078 §3). */
    public static final String CUTOVER = "cutover";

    private LoyaltyTxnTypes() {
    }
}
