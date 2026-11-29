package zelisline.ub.payments.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Which open till-awaits a new one closes: per till, or per cart tab on a till (ADR 0059). */
class TillAwaitOwnerTest {

    private static final String TILL_A = "3f0c1a52-8f0e-4c53-9a43-0d8f0e7c1a11";
    private static final String TILL_B = "9b7d2c10-1a2b-4c3d-8e9f-001122334455";
    private static final String TAB_1 = "6a1f6f0e-5b7c-4a44-9f0a-aaaaaaaaaaa1";
    private static final String TAB_2 = "6a1f6f0e-5b7c-4a44-9f0a-aaaaaaaaaaa2";

    @Test
    void ownerKeyIsTheTillWhenNoSlotIsSent() {
        assertThat(GatewayStkPushService.tillAwaitOwnerKey(TILL_A, null)).isEqualTo(TILL_A);
        assertThat(GatewayStkPushService.tillAwaitOwnerKey(TILL_A, "  ")).isEqualTo(TILL_A);
        assertThat(GatewayStkPushService.tillAwaitOwnerKey(null, TAB_1)).isNull();
        assertThat(GatewayStkPushService.tillAwaitOwnerKey(" ", TAB_1)).isNull();
    }

    @Test
    void ownerKeyWithSlotIsStableDistinctPerTabAndFitsTheColumn() {
        String one = GatewayStkPushService.tillAwaitOwnerKey(TILL_A, TAB_1);
        String two = GatewayStkPushService.tillAwaitOwnerKey(TILL_A, TAB_2);

        assertThat(one).startsWith(TILL_A + "#").hasSizeLessThanOrEqualTo(64);
        assertThat(one).isEqualTo(GatewayStkPushService.tillAwaitOwnerKey(TILL_A, " " + TAB_1 + " "));
        assertThat(two).isNotEqualTo(one);
        assertThat(GatewayStkPushService.tillAwaitOwnerKey(TILL_A, "x".repeat(500)))
                .hasSizeLessThanOrEqualTo(64);
    }

    @Test
    void ownerKeyFallsBackToPerTillWhenTheTillIdLeavesNoRoom() {
        String longTill = "t".repeat(60);
        assertThat(GatewayStkPushService.tillAwaitOwnerKey(longTill, TAB_1)).isEqualTo(longTill);
    }

    @Test
    void aTabReplacesItsOwnAwaitAndTheTillsSingleOneButNotOtherTabs() {
        String tab1 = GatewayStkPushService.tillAwaitOwnerKey(TILL_A, TAB_1);
        String tab2 = GatewayStkPushService.tillAwaitOwnerKey(TILL_A, TAB_2);

        assertThat(GatewayStkPushService.tillAwaitReplaces(tab1, TILL_A, tab1)).isTrue();
        assertThat(GatewayStkPushService.tillAwaitReplaces(TILL_A, TILL_A, tab1)).isTrue();
        assertThat(GatewayStkPushService.tillAwaitReplaces(tab2, TILL_A, tab1)).isFalse();
    }

    @Test
    void aPerTillAwaitReplacesEverythingOfThatTill() {
        String tab1 = GatewayStkPushService.tillAwaitOwnerKey(TILL_A, TAB_1);

        assertThat(GatewayStkPushService.tillAwaitReplaces(TILL_A, TILL_A, TILL_A)).isTrue();
        assertThat(GatewayStkPushService.tillAwaitReplaces(tab1, TILL_A, TILL_A)).isTrue();
    }

    @Test
    void anotherTillIsNeverTouched() {
        String otherTab = GatewayStkPushService.tillAwaitOwnerKey(TILL_B, TAB_1);
        String myTab = GatewayStkPushService.tillAwaitOwnerKey(TILL_A, TAB_1);

        assertThat(GatewayStkPushService.tillAwaitReplaces(TILL_B, TILL_A, TILL_A)).isFalse();
        assertThat(GatewayStkPushService.tillAwaitReplaces(otherTab, TILL_A, TILL_A)).isFalse();
        assertThat(GatewayStkPushService.tillAwaitReplaces(TILL_B, TILL_A, myTab)).isFalse();
        assertThat(GatewayStkPushService.tillAwaitReplaces(otherTab, TILL_A, myTab)).isFalse();
        assertThat(GatewayStkPushService.isTillAwaitOfTill(otherTab, TILL_A)).isFalse();
        assertThat(GatewayStkPushService.isTillAwaitOfTill(myTab, TILL_A)).isTrue();
    }

    @Test
    void unownedAwaitsAreStillReplacedByAnyone() {
        String tab1 = GatewayStkPushService.tillAwaitOwnerKey(TILL_A, TAB_1);

        assertThat(GatewayStkPushService.tillAwaitReplaces(null, TILL_A, tab1)).isTrue();
        assertThat(GatewayStkPushService.tillAwaitReplaces("", TILL_A, TILL_A)).isTrue();
        assertThat(GatewayStkPushService.tillAwaitReplaces(TILL_B, null, null)).isTrue();
    }

    @Test
    void aTabThatIsNoLongerOpenOnItsTillIsOrphaned() {
        String tab1 = GatewayStkPushService.tillAwaitOwnerKey(TILL_A, TAB_1);
        String tab2 = GatewayStkPushService.tillAwaitOwnerKey(TILL_A, TAB_2);
        String otherTillTab = GatewayStkPushService.tillAwaitOwnerKey(TILL_B, TAB_2);
        var live = GatewayStkPushService.tillAwaitLiveOwnerKeys(TILL_A, java.util.List.of(TAB_1));

        assertThat(GatewayStkPushService.tillAwaitOrphaned(tab1, TILL_A, live)).isFalse();
        assertThat(GatewayStkPushService.tillAwaitOrphaned(tab2, TILL_A, live)).isTrue();
        // The till's single per-till await and other tills' awaits are not this rule's business.
        assertThat(GatewayStkPushService.tillAwaitOrphaned(TILL_A, TILL_A, live)).isFalse();
        assertThat(GatewayStkPushService.tillAwaitOrphaned(otherTillTab, TILL_A, live)).isFalse();
    }

    @Test
    void aTillThatDoesNotListItsOpenTabsOrphansNothing() {
        String tab2 = GatewayStkPushService.tillAwaitOwnerKey(TILL_A, TAB_2);

        assertThat(GatewayStkPushService.tillAwaitLiveOwnerKeys(TILL_A, null)).isNull();
        assertThat(GatewayStkPushService.tillAwaitOrphaned(tab2, TILL_A, null)).isFalse();
    }
}
