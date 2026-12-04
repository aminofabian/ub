package zelisline.ub.credits;

/**
 * Where a customer-money movement row ({@code credit_transactions}, {@code wallet_transactions},
 * {@code loyalty_transactions}) came from, for the till/cloud movement sync (ADR 0078). Rows written
 * before that sync existed have no origin and never travel.
 */
public final class MovementOrigins {

    /** Written on this side; sent to the other side once movement sync is active. */
    public static final String LOCAL = "local";
    /** Received from the other side; never sent back. */
    public static final String REMOTE = "remote";
    /** This side's one-off cut-over adjustment; the other side already holds the chosen figure. */
    public static final String CUTOVER = "cutover";

    private MovementOrigins() {
    }
}
