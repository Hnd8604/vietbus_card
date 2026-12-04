package com.buscard.applet;

import static com.buscard.applet.CardFixture.CARD_EXPIRY;
import static com.buscard.applet.CardFixture.DISTANCE_ROUTE;
import static com.buscard.applet.CardFixture.FLAT_ROUTE;
import static com.buscard.applet.CardFixture.ISSUER;
import static com.buscard.applet.CardFixture.NOW;
import static com.buscard.applet.CardFixture.PIN;
import static com.buscard.applet.CardFixture.TODAY;
import static com.buscard.applet.CardFixture.expectSw;
import static com.buscard.applet.CardFixture.hex;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.CardCodec;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardConstants.RouteMode;
import com.buscard.common.CardConstants.TxType;
import com.buscard.common.CardIds;
import com.buscard.common.CardInfo;
import com.buscard.common.TxRecord;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Đặc tả 4-7: ví, quẹt thẻ, vé tháng và các kiểm tra khi quẹt. */
class WalletAndTripTest {

    private static final int NO_FUNDS = CardConstants.SW_INSUFFICIENT_FUNDS;
    private static final int LIMIT = CardConstants.SW_BALANCE_LIMIT;
    private static final int EXPIRED = CardConstants.SW_CARD_EXPIRED;
    private static final int NOT_ON_BOARD = CardConstants.SW_NOT_ON_BOARD;
    private static final long CAP = 10_000_000L;

    private static int topUpSw(CardFixture f, long amount) {
        return f.sw(CardConstants.INS_TOP_UP, f.signed(CardConstants.INS_TOP_UP, CardFixture.topUpPayload(amount)));
    }

    private static void refusedTopUp(CardFixture f, int sw, long amount) {
        byte[] before = f.snapshot();
        assertEquals(hex(sw), hex(topUpSw(f, amount)), "top-up " + amount);
        assertArrayEquals(before, f.snapshot());
    }

    private static CardFixture withPass(PassType type, int route, LocalDate expiry, long balanceLeft) {
        CardFixture f = CardFixture.activeWithBalance(100_000 + balanceLeft);
        f.client.verifyPin(PIN);
        f.client.buyPass(ISSUER, type, route, expiry, 100_000, NOW);
        f.client.select();
        return f;
    }

    // ------------------------------------------------------------------ nạp tiền

    @Test
    void theWalletCapCanBeReachedButNotExceeded() {
        CardFixture f = CardFixture.active();
        f.client.verifyPin(PIN);
        refusedTopUp(f, LIMIT, CAP + 1);
        assertEquals(CAP, f.client.topUp(ISSUER, CAP, NOW).balanceAfter());
        refusedTopUp(f, LIMIT, 1);
        f.tapFlat(FLAT_ROUTE, 1, NOW);
        refusedTopUp(f, LIMIT, 2);
        assertEquals(CAP, f.client.topUp(ISSUER, 1, NOW).balanceAfter());
    }

    @ParameterizedTest
    @ValueSource(longs = {0xFFFFFFFFL, 0xFFFFFFFEL, 0xFFFFD8F1L, 0xFFFFD8F0L, 0xFFFFD8EFL, 0x80000000L, 0x7FFFFFFFL})
    void amountsThatWrapA32BitBalanceAreRefused(long amount) {
        CardFixture f = CardFixture.activeWithBalance(10_000); // 10_000 + 0xFFFFD8F0 == 2^32
        f.client.verifyPin(PIN);
        refusedTopUp(f, LIMIT, amount);
    }

    @Test
    void zeroTopUpIsRefused() {
        CardFixture f = CardFixture.activeWithBalance(10_000);
        f.client.verifyPin(PIN);
        refusedTopUp(f, 0x6A80, 0);
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 255, 256, 65_535, 65_536, 1_000, 5_000_000})
    void topUpAddsExactlyTheSignedAmount(long amount) {
        CardFixture f = CardFixture.activeWithBalance(255);
        TxRecord tx = f.topUp(amount);
        assertEquals(TxType.TOP_UP, tx.type());
        assertEquals(amount, tx.amount());
        assertEquals(255 + amount, tx.balanceAfter());
        assertEquals(255 + amount, f.client.getInfo().balance());
        assertEquals(0, tx.route());
        assertEquals(0, tx.station());
        assertEquals(NOW, tx.time());
    }

    // ------------------------------------------------------------------ cho phép của bên phát hành

    @Test
    void aTopUpCannotBeReplayedWithOrWithoutANewChallenge() {
        CardFixture f = CardFixture.active();
        f.client.verifyPin(PIN);
        byte[] cmd = f.signed(CardConstants.INS_TOP_UP, CardFixture.topUpPayload(20_000));
        assertEquals(CardConstants.SW_OK, f.sw(CardConstants.INS_TOP_UP, cmd));
        byte[] before = f.snapshot();
        assertEquals(hex(CardConstants.SW_CONDITIONS), hex(f.sw(CardConstants.INS_TOP_UP, cmd)), "no challenge");
        f.challenge();
        assertEquals(hex(CardConstants.SW_ISSUER_AUTH_FAILED), hex(f.sw(CardConstants.INS_TOP_UP, cmd)));
        assertArrayEquals(before, f.snapshot());
    }

    @Test
    void anIssuerSignatureForAnotherCardIsRefused() {
        CardFixture f = CardFixture.active();
        f.client.verifyPin(PIN);
        byte[] payload = CardFixture.topUpPayload(20_000);
        // Kẻ trộm xin bên phát hành cho phép thẻ 2, nhưng dùng chuỗi thử thách của thẻ 1.
        byte[] sig = ISSUER.sign(f.challenge(), CardIds.toBytes("BC2026000002"), CardConstants.INS_TOP_UP, payload);
        byte[] before = f.snapshot();
        assertEquals(hex(CardConstants.SW_ISSUER_AUTH_FAILED),
                hex(f.sw(CardConstants.INS_TOP_UP, CardCodec.concat(payload, sig))));
        assertArrayEquals(before, f.snapshot());
    }

    @Test
    void aTopUpMadeForOneCardFailsOnAnother() {
        CardFixture a = CardFixture.active("BC2026000001", CARD_EXPIRY);
        CardFixture b = CardFixture.active("BC2026000002", CARD_EXPIRY);
        a.client.verifyPin(PIN);
        b.client.verifyPin(PIN);
        b.challenge();
        byte[] cmd = a.signed(CardConstants.INS_TOP_UP, CardFixture.topUpPayload(20_000));
        assertEquals(hex(CardConstants.SW_ISSUER_AUTH_FAILED), hex(b.sw(CardConstants.INS_TOP_UP, cmd)));
        assertEquals(0, b.client.getInfo().balance());
    }

    @Test
    void aSignatureForOneInsIsUselessForEveryOther() {
        int[] issuerIns = {CardConstants.INS_TOP_UP, CardConstants.INS_SET_STATUS, CardConstants.INS_UPDATE_PARAMS,
            CardConstants.INS_UNBLOCK_PIN, CardConstants.INS_ACTIVATE};
        for (int sent : issuerIns) {
            CardFixture f = sent == CardConstants.INS_ACTIVATE ? CardFixture.personalized() : CardFixture.active();
            byte[] payload = switch (sent) {
                case CardConstants.INS_TOP_UP -> CardFixture.topUpPayload(5_000);
                case CardConstants.INS_SET_STATUS -> new byte[] {(byte) CardState.LOCKED.code};
                case CardConstants.INS_UPDATE_PARAMS -> CardFixture.updateParamsPayload(3, CARD_EXPIRY.plusYears(1));
                case CardConstants.INS_UNBLOCK_PIN -> CardFixture.unblockPayload("9999");
                default -> new byte[0];
            };
            f.client.verifyPin(PIN);
            for (int signedFor : issuerIns) {
                if (signedFor == sent) {
                    continue;
                }
                byte[] before = f.snapshot();
                byte[] cmd = CardCodec.concat(payload, f.issuerSignature(f.challenge(), signedFor, payload));
                assertEquals(hex(CardConstants.SW_ISSUER_AUTH_FAILED), hex(f.sw(sent, cmd)),
                        hex(signedFor) + " signature used for " + hex(sent));
                assertArrayEquals(before, f.snapshot());
            }
            f.client.verifyPin(PIN); // PIN cũng không đổi
            byte[] good = CardCodec.concat(payload, f.issuerSignature(f.challenge(), sent, payload));
            assertEquals(CardConstants.SW_OK, f.sw(sent, good), "control: the right signature works");
        }
    }

    @Test
    void everyTamperedByteOfASignedTopUpIsDetected() {
        CardFixture f = CardFixture.activeWithBalance(1_000);
        f.client.verifyPin(PIN);
        byte[] payload = CardFixture.topUpPayload(20_000);
        byte[] before = f.snapshot();
        int total = payload.length + CardConstants.RSA_LEN;
        for (int i = 0; i < total; i++) {
            byte[] cmd = f.signed(CardConstants.INS_TOP_UP, payload);
            cmd[i] ^= 0x01;
            int sw = f.sw(CardConstants.INS_TOP_UP, cmd);
            assertNotEquals(hex(CardConstants.SW_OK), hex(sw), "byte " + i);
            if (i < payload.length) {
                assertEquals(hex(CardConstants.SW_ISSUER_AUTH_FAILED), hex(sw), "byte " + i);
            }
        }
        assertArrayEquals(before, f.snapshot());
    }

    @Test
    void aFailedAttemptBurnsTheChallenge() {
        CardFixture f = CardFixture.active();
        f.client.verifyPin(PIN);
        byte[] payload = CardFixture.topUpPayload(20_000);
        byte[] good = f.signed(CardConstants.INS_TOP_UP, payload);
        byte[] bad = good.clone();
        bad[3] ^= 1;
        assertEquals(hex(CardConstants.SW_ISSUER_AUTH_FAILED), hex(f.sw(CardConstants.INS_TOP_UP, bad)));
        assertEquals(hex(CardConstants.SW_CONDITIONS), hex(f.sw(CardConstants.INS_TOP_UP, good)));
        assertEquals(0, f.client.getInfo().balance());
    }

    @Test
    void onlyTheLatestChallengeCounts() {
        CardFixture f = CardFixture.active();
        f.client.verifyPin(PIN);
        byte[] payload = CardFixture.topUpPayload(20_000);
        byte[] stale = f.signed(CardConstants.INS_TOP_UP, payload);
        f.challenge();
        assertEquals(hex(CardConstants.SW_ISSUER_AUTH_FAILED), hex(f.sw(CardConstants.INS_TOP_UP, stale)));
    }

    @Test
    void aChallengeDoesNotOutliveTheSession() {
        CardFixture f = CardFixture.active();
        byte[] cmd = f.signed(CardConstants.INS_TOP_UP, CardFixture.topUpPayload(20_000));
        f.client.select();
        f.client.verifyPin(PIN);
        assertEquals(hex(CardConstants.SW_CONDITIONS), hex(f.sw(CardConstants.INS_TOP_UP, cmd)));
        // ... và chuỗi thử thách đã xóa (toàn 0) cũng không được chấp nhận.
        byte[] payload = CardFixture.topUpPayload(20_000);
        byte[] zero = CardCodec.concat(payload, f.issuerSignature(new byte[16], CardConstants.INS_TOP_UP, payload));
        assertEquals(hex(CardConstants.SW_CONDITIONS), hex(f.sw(CardConstants.INS_TOP_UP, zero)));
        assertEquals(0, f.client.getInfo().balance());
    }

    // ------------------------------------------------------------------ thiếu một đồng

    @Test
    void flatFareOneVndShort() {
        CardFixture f = CardFixture.activeWithBalance(6_999);
        f.assertRefusedUnchanged(NO_FUNDS, () -> f.tapFlat(FLAT_ROUTE, 7_000, NOW));
        f.topUp(1);
        assertEquals(0, f.tapFlat(FLAT_ROUTE, 7_000, NOW).balanceAfter());
        f.assertRefusedUnchanged(NO_FUNDS, () -> f.tapFlat(FLAT_ROUTE, 1, NOW));
    }

    @Test
    void distanceMinimumOneVndShort() {
        CardFixture f = CardFixture.activeWithBalance(4_999);
        f.assertRefusedUnchanged(NO_FUNDS, () -> f.tapDistance(DISTANCE_ROUTE, 5_000, NOW));
        f.topUp(1);
        TxRecord in = f.tapDistance(DISTANCE_ROUTE, 5_000, NOW);
        assertEquals(0, in.amount());
        assertEquals(5_000, in.balanceAfter());
    }

    @Test
    void tapOutOneVndShortKeepsTheTripOpen() {
        CardFixture f = CardFixture.activeWithBalance(8_999);
        f.tapDistance(DISTANCE_ROUTE, 5_000, NOW);
        f.assertRefusedUnchanged(NO_FUNDS, () -> f.client.tapOut(DISTANCE_ROUTE, 9, NOW, 9_000));
        assertTrue(f.client.getInfo().onBoard());
        f.topUp(1);
        assertEquals(0, f.client.tapOut(DISTANCE_ROUTE, 9, NOW, 9_000).balanceAfter());
    }

    @Test
    void passPriceOneVndShortLeavesThePreviousPass() {
        CardFixture f = withPass(PassType.SINGLE_ROUTE, FLAT_ROUTE, TODAY.plusDays(30), 199_999);
        f.client.verifyPin(PIN);
        f.assertRefusedUnchanged(NO_FUNDS,
                () -> f.client.buyPass(ISSUER, PassType.INTERLINE, 0, TODAY.plusDays(60), 200_000, NOW));
        assertEquals(PassType.SINGLE_ROUTE, f.client.getInfo().passType());
        f.topUp(1);
        f.client.verifyPin(PIN);
        assertEquals(0, f.client.buyPass(ISSUER, PassType.INTERLINE, 0, TODAY.plusDays(60), 200_000, NOW).balanceAfter());
    }

    @Test
    void penaltyPlusFareOneVndShort() {
        CardFixture f = CardFixture.activeWithBalance(21_999);
        f.tapDistance(DISTANCE_ROUTE, 5_000, NOW);
        f.assertRefusedUnchanged(NO_FUNDS,
                () -> f.client.tapIn(FLAT_ROUTE, 1, NOW.plusHours(1), 7_000, 15_000, RouteMode.FLAT));
        assertTrue(f.client.getInfo().onBoard());
        f.topUp(1);
        TxRecord tx = f.client.tapIn(FLAT_ROUTE, 1, NOW.plusHours(1), 7_000, 15_000, RouteMode.FLAT);
        assertEquals(22_000, tx.amount());
        assertEquals(0, tx.balanceAfter());
    }

    @Test
    void penaltyPlusMinimumBalanceOneVndShort() {
        CardFixture f = CardFixture.activeWithBalance(19_999);
        f.tapDistance(DISTANCE_ROUTE, 5_000, NOW);
        f.assertRefusedUnchanged(NO_FUNDS,
                () -> f.client.tapIn(DISTANCE_ROUTE, 1, NOW.plusHours(1), 5_000, 15_000, RouteMode.DISTANCE));
        f.topUp(1);
        TxRecord tx = f.client.tapIn(DISTANCE_ROUTE, 1, NOW.plusHours(1), 5_000, 15_000, RouteMode.DISTANCE);
        assertEquals(15_000, tx.amount(), "only the penalty is charged now");
        assertEquals(5_000, tx.balanceAfter());
        assertTrue(f.client.getInfo().onBoard());
    }

    // ------------------------------------------------------------------ biên 32 bit trong giá vé

    @ParameterizedTest
    @ValueSource(longs = {10_000_001L, 0x7FFFFFFFL, 0x80000000L, 0xFFFFFFFFL})
    void hugeFaresNeverWrapTheBalance(long fare) {
        CardFixture f = CardFixture.activeWithBalance(CAP);
        f.assertRefusedUnchanged(NO_FUNDS, () -> f.tapFlat(FLAT_ROUTE, fare, NOW));
        f.assertRefusedUnchanged(NO_FUNDS, () -> f.tapDistance(DISTANCE_ROUTE, fare, NOW));
        f.client.verifyPin(PIN);
        f.assertRefusedUnchanged(NO_FUNDS,
                () -> f.client.buyPass(ISSUER, PassType.INTERLINE, 0, TODAY.plusDays(30), fare, NOW));
        f.tapDistance(DISTANCE_ROUTE, 0, NOW);
        f.assertRefusedUnchanged(NO_FUNDS, () -> f.client.tapOut(DISTANCE_ROUTE, 3, NOW, fare));
    }

    @ParameterizedTest
    @CsvSource({"4294967295, 1", "1, 4294967295", "2147483648, 2147483648", "4294960296, 7001"})
    void penaltyPlusFareMustNotWrapToASmallCharge(long penalty, long fare) {
        CardFixture f = CardFixture.activeWithBalance(50_000);
        f.tapDistance(DISTANCE_ROUTE, 5_000, NOW);
        f.assertRefusedUnchanged(NO_FUNDS,
                () -> f.client.tapIn(FLAT_ROUTE, 1, NOW.plusHours(1), fare, penalty, RouteMode.FLAT));
    }

    // ------------------------------------------------------------------ chuyến đồng hạng

    @Test
    void flatTapRecordsRouteStationAndTimeAndOpensNoTrip() {
        CardFixture f = CardFixture.activeWithBalance(20_000);
        TxRecord tx = f.client.tapIn(0xFFFF, 0x8001, LocalDateTime.of(2026, 12, 31, 23, 59), 7_000, 0, RouteMode.FLAT);
        assertEquals(TxType.TAP_IN, tx.type());
        assertEquals(0xFFFF, tx.route());
        assertEquals(0x8001, tx.station());
        assertEquals(LocalDateTime.of(2026, 12, 31, 23, 59), tx.time());
        assertEquals(0, tx.flags());
        assertFalse(f.client.getInfo().onBoard());
        f.assertRefusedUnchanged(NOT_ON_BOARD, () -> f.client.tapOut(0xFFFF, 2, NOW, 1_000));
    }

    @Test
    void penaltyIsIgnoredWhenNoTripIsOpen() {
        CardFixture f = CardFixture.activeWithBalance(20_000);
        TxRecord tx = f.client.tapIn(FLAT_ROUTE, 1, NOW, 7_000, 15_000, RouteMode.FLAT);
        assertEquals(7_000, tx.amount());
        assertFalse(tx.penaltyApplied());
        // Chuyến đã đóng không để lại tiền phạt.
        f.tapDistance(DISTANCE_ROUTE, 5_000, NOW);
        f.client.tapOut(DISTANCE_ROUTE, 2, NOW, 5_000);
        assertFalse(f.client.tapIn(FLAT_ROUTE, 1, NOW, 1_000, 15_000, RouteMode.FLAT).penaltyApplied());
    }

    @Test
    void aFullDiscountIsARideForZeroNotAPassRide() {
        CardFixture f = CardFixture.active(); // ví rỗng
        TxRecord flat = f.tapFlat(FLAT_ROUTE, 0, NOW);
        assertEquals(0, flat.amount());
        assertFalse(flat.passUsed());
        assertEquals(1, flat.counter());
        f.tapDistance(DISTANCE_ROUTE, 0, NOW);
        TxRecord out = f.client.tapOut(DISTANCE_ROUTE, 7, NOW, 0);
        assertEquals(0, out.amount());
        assertFalse(out.passUsed());
        assertEquals(3, out.counter());
        assertTrue(out.verify(f.cardKey));
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3, 0x7F, 0x80, 0xFF})
    void unknownRouteModesAreRefused(int mode) {
        CardFixture f = CardFixture.activeWithBalance(20_000);
        byte[] before = f.snapshot();
        assertEquals("6A80", hex(f.sw(CardConstants.INS_TAP_IN, CardFixture.tapInData(mode))));
        assertArrayEquals(before, f.snapshot());
    }

    // ------------------------------------------------------------------ chuyến theo chặng

    @Test
    void boardingRecordsTheTripInPublicInfo() {
        CardFixture f = CardFixture.activeWithBalance(20_000);
        f.client.tapIn(DISTANCE_ROUTE, 0x0102, NOW, 5_000, 0, RouteMode.DISTANCE);
        CardInfo info = f.client.getInfo();
        assertTrue(info.onBoard());
        assertEquals(DISTANCE_ROUTE, info.tripRoute());
        assertEquals(0x0102, info.tripStation());
        assertEquals(NOW, info.tripTime());
        assertEquals(20_000, info.balance());
    }

    @Test
    void theOpenTripSurvivesReselectAndReset() {
        CardFixture f = CardFixture.activeWithBalance(20_000);
        f.tapDistance(DISTANCE_ROUTE, 5_000, NOW);
        f.sim.reset();
        f.client.select();
        assertTrue(f.client.getInfo().onBoard());
        assertEquals(9_000, f.client.tapOut(DISTANCE_ROUTE, 4, NOW.plusMinutes(9), 9_000).amount());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 32, 85, 87, 0x5600, 0x0156, 0xFFFF})
    void tapOutOnAnotherRouteIsRefusedAndKeepsTheTrip(int route) {
        CardFixture f = CardFixture.activeWithBalance(20_000);
        f.tapDistance(DISTANCE_ROUTE, 5_000, NOW);
        f.assertRefusedUnchanged(NOT_ON_BOARD, () -> f.client.tapOut(route, 4, NOW, 9_000));
    }

    @Test
    void aSecondTapOutIsRefusedWithoutCharge() {
        CardFixture f = CardFixture.activeWithBalance(20_000);
        f.tapDistance(DISTANCE_ROUTE, 5_000, NOW);
        f.client.tapOut(DISTANCE_ROUTE, 4, NOW, 9_000);
        f.assertRefusedUnchanged(NOT_ON_BOARD, () -> f.client.tapOut(DISTANCE_ROUTE, 4, NOW, 9_000));
    }

    @Test
    void tapOutWithoutAnyTapInIsRefused() {
        CardFixture f = CardFixture.activeWithBalance(20_000);
        f.assertRefusedUnchanged(NOT_ON_BOARD, () -> f.client.tapOut(0, 0, NOW, 0));
    }

    @Test
    void aSecondBoardingChargesThePenaltyOnceAndRestartsTheTrip() {
        CardFixture f = CardFixture.activeWithBalance(60_000);
        f.tapDistance(DISTANCE_ROUTE, 5_000, NOW);
        TxRecord again = f.client.tapIn(DISTANCE_ROUTE, 5, NOW.plusHours(3), 5_000, 15_000, RouteMode.DISTANCE);
        assertTrue(again.penaltyApplied());
        assertEquals(15_000, again.amount());
        assertEquals(5, f.client.getInfo().tripStation());
        TxRecord out = f.client.tapOut(DISTANCE_ROUTE, 8, NOW.plusHours(4), 9_000);
        assertEquals(9_000, out.amount());
        assertFalse(out.penaltyApplied());
        assertEquals(36_000, out.balanceAfter());
    }

    // ------------------------------------------------------------------ hạn thẻ

    @ParameterizedTest
    @CsvSource({"2026-11-30, 2026-12-01", "2026-12-31, 2027-01-01", "2028-02-29, 2028-03-01", "2027-12-31, 2028-01-01",
        "2047-12-31, 2048-01-01", "2026-11-21, 2026-11-22"})
    void theExpiryDayWorksAndTheNextDayDoesNot(LocalDate expiry, LocalDate next) {
        CardFixture f = CardFixture.active("BC2026000003", expiry);
        f.client.verifyPin(PIN);
        assertEquals(50_000, f.client.topUp(ISSUER, 50_000, expiry.atTime(23, 59)).balanceAfter());
        f.client.buyPass(ISSUER, PassType.SINGLE_ROUTE, 999, expiry.plusDays(30), 10_000, expiry.atTime(23, 59));
        f.tapFlat(FLAT_ROUTE, 7_000, expiry.atTime(0, 0));
        f.tapFlat(FLAT_ROUTE, 7_000, expiry.atTime(23, 59));
        f.tapDistance(DISTANCE_ROUTE, 5_000, expiry.atTime(23, 59));
        f.client.tapOut(DISTANCE_ROUTE, 2, expiry.atTime(23, 59), 5_000);

        LocalDateTime late = next.atTime(0, 0);
        f.assertRefusedUnchanged(EXPIRED, () -> f.tapFlat(FLAT_ROUTE, 0, late));
        f.assertRefusedUnchanged(EXPIRED, () -> f.tapDistance(DISTANCE_ROUTE, 0, late));
        f.assertRefusedUnchanged(EXPIRED,
                () -> f.client.buyPass(ISSUER, PassType.INTERLINE, 0, next.plusDays(30), 1_000, late));
        long balance = f.client.getInfo().balance();
        expectSw(EXPIRED, () -> f.client.topUp(ISSUER, 1_000, late));
        assertEquals(balance, f.client.getInfo().balance());
    }

    @Test
    void aPassDoesNotOverrideAnExpiredOrLockedCard() {
        CardFixture f = withPass(PassType.INTERLINE, 0, CARD_EXPIRY.plusDays(60), 0);
        f.assertRefusedUnchanged(EXPIRED, () -> f.tapFlat(FLAT_ROUTE, 0, CARD_EXPIRY.plusDays(1).atTime(0, 0)));
        f.client.setStatus(ISSUER, CardState.LOCKED);
        f.assertRefusedUnchanged(CardConstants.SW_CARD_BLOCKED, () -> f.tapFlat(FLAT_ROUTE, 0, NOW));
    }

    @Test
    void renewingTheExpiryLetsTheCardTapAgain() {
        CardFixture f = CardFixture.active("BC2026000003", TODAY.minusDays(1));
        f.assertRefusedUnchanged(EXPIRED, () -> f.tapFlat(FLAT_ROUTE, 0, NOW));
        f.client.updateParams(ISSUER, CardConstants.Category.STUDENT, TODAY);
        f.tapFlat(FLAT_ROUTE, 0, NOW);
    }

    // ------------------------------------------------------------------ vé tháng

    @Test
    void buyingAPassDebitsAndRecordsIt() {
        CardFixture f = CardFixture.activeWithBalance(250_000);
        f.client.verifyPin(PIN);
        TxRecord tx = f.client.buyPass(ISSUER, PassType.SINGLE_ROUTE, FLAT_ROUTE, TODAY.plusDays(30), 200_000, NOW);
        assertEquals(TxType.BUY_PASS, tx.type());
        assertEquals(200_000, tx.amount());
        assertEquals(50_000, tx.balanceAfter());
        assertEquals(FLAT_ROUTE, tx.route());
        assertEquals(2, tx.counter());
        CardInfo info = f.client.getInfo();
        assertEquals(PassType.SINGLE_ROUTE, info.passType());
        assertEquals(FLAT_ROUTE, info.passRoute());
        assertEquals(TODAY.plusDays(30), info.passExpiry());
        assertEquals(50_000, info.balance());
    }

    @Test
    void renewalExtendsTheExpiryAndDebitsAgain() {
        CardFixture f = CardFixture.activeWithBalance(400_000);
        f.client.verifyPin(PIN);
        f.client.buyPass(ISSUER, PassType.SINGLE_ROUTE, FLAT_ROUTE, TODAY.plusDays(30), 200_000, NOW);
        TxRecord tx = f.client.buyPass(ISSUER, PassType.SINGLE_ROUTE, FLAT_ROUTE, TODAY.plusDays(60), 200_000, NOW);
        assertEquals(0, tx.balanceAfter());
        assertEquals(TODAY.plusDays(60), f.client.getInfo().passExpiry());
    }

    @ParameterizedTest
    @CsvSource({"2026-11-30, 2026-12-01", "2026-12-31, 2027-01-01", "2028-02-29, 2028-03-01"})
    void aPassCoversItsExpiryDayAndNotTheNext(LocalDate expiry, LocalDate next) {
        CardFixture f = withPass(PassType.SINGLE_ROUTE, FLAT_ROUTE, expiry, 20_000);
        TxRecord last = f.tapFlat(FLAT_ROUTE, 7_000, expiry.atTime(23, 59));
        assertEquals(0, last.amount());
        assertTrue(last.passUsed());
        assertEquals(20_000, last.balanceAfter());
        TxRecord after = f.tapFlat(FLAT_ROUTE, 7_000, next.atTime(0, 0));
        assertEquals(7_000, after.amount());
        assertFalse(after.passUsed());
    }

    @Test
    void anExpiredPassWithAnEmptyWalletIsPlainInsufficientFunds() {
        CardFixture f = withPass(PassType.SINGLE_ROUTE, FLAT_ROUTE, TODAY.plusDays(30), 0);
        f.tapFlat(FLAT_ROUTE, 7_000, TODAY.plusDays(30).atTime(12, 0));
        f.assertRefusedUnchanged(NO_FUNDS, () -> f.tapFlat(FLAT_ROUTE, 7_000, TODAY.plusDays(31).atTime(12, 0)));
        f.assertRefusedUnchanged(NO_FUNDS, () -> f.tapFlat(DISTANCE_ROUTE, 7_000, TODAY.plusDays(31).atTime(12, 0)));
    }

    @Test
    void aSingleRoutePassWithAnEmptyWalletOnAnotherRouteIsReportedAsWrongRoute() {
        CardFixture f = withPass(PassType.SINGLE_ROUTE, FLAT_ROUTE, TODAY.plusDays(30), 6_999);
        f.assertRefusedUnchanged(CardConstants.SW_PASS_WRONG_ROUTE, () -> f.tapFlat(DISTANCE_ROUTE, 7_000, NOW));
        f.assertRefusedUnchanged(CardConstants.SW_PASS_WRONG_ROUTE, () -> f.tapDistance(DISTANCE_ROUTE, 7_000, NOW));
    }

    @Test
    void aSingleRoutePassMatchesBothBytesOfTheRoute() {
        CardFixture f = withPass(PassType.SINGLE_ROUTE, 0x0120, TODAY.plusDays(30), 100_000);
        for (int route : new int[] {0x0020, 0x2001, 0x0121, 0x0220}) {
            assertEquals(7_000, f.tapFlat(route, 7_000, NOW).amount(), hex(route));
        }
        assertEquals(0, f.tapFlat(0x0120, 7_000, NOW).amount());
    }

    @Test
    void anInterlinePassCoversEveryRouteWithAnEmptyWallet() {
        CardFixture f = withPass(PassType.INTERLINE, 0, TODAY.plusDays(30), 0);
        for (int route : new int[] {0, 1, FLAT_ROUTE, 0xFFFF}) {
            TxRecord tx = f.tapFlat(route, 7_000, NOW);
            assertEquals(0, tx.amount());
            assertTrue(tx.passUsed());
        }
        f.tapDistance(DISTANCE_ROUTE, 5_000, NOW);
        TxRecord out = f.client.tapOut(DISTANCE_ROUTE, 9, NOW, 20_000);
        assertEquals(0, out.amount());
        assertTrue(out.passUsed());
    }

    @Test
    void aForgottenTapOutCoveredByThePassCostsNothing() {
        CardFixture f = withPass(PassType.SINGLE_ROUTE, DISTANCE_ROUTE, TODAY.plusDays(30), 0);
        f.tapDistance(DISTANCE_ROUTE, 5_000, NOW);
        TxRecord tx = f.client.tapIn(DISTANCE_ROUTE, 2, NOW.plusHours(2), 5_000, 15_000, RouteMode.DISTANCE);
        assertEquals(0, tx.amount());
        assertFalse(tx.penaltyApplied());
    }

    @Test
    void aForgottenTripMadeWhileThePassWasValidIsNotPenalizedAfterThePassExpires() {
        // Đặc tả 6: chuyến đi khi vé tháng còn hạn là miễn phí. docs/API.md: tiền phạt thuộc về chuyến quên quẹt.
        LocalDate expiry = TODAY.plusDays(30);
        CardFixture f = withPass(PassType.SINGLE_ROUTE, DISTANCE_ROUTE, expiry, 50_000);
        assertTrue(f.tapDistance(DISTANCE_ROUTE, 5_000, expiry.atTime(8, 0)).passUsed());
        TxRecord next = f.client.tapIn(FLAT_ROUTE, 1, expiry.plusDays(1).atTime(8, 0), 7_000, 15_000, RouteMode.FLAT);
        assertFalse(next.penaltyApplied());
        assertEquals(7_000, next.amount());
    }

    @Test
    void aChargedRideIsNotMarkedAsAPassRide() {
        // Chuyến đang mở trên tuyến của vé tháng (miễn phí), rồi một chuyến trừ tiền bình thường trên tuyến vé tháng không bao phủ.
        CardFixture f = withPass(PassType.SINGLE_ROUTE, DISTANCE_ROUTE, TODAY.plusDays(30), 50_000);
        f.tapDistance(DISTANCE_ROUTE, 5_000, NOW);
        TxRecord tx = f.client.tapIn(FLAT_ROUTE, 1, NOW.plusHours(1), 7_000, 15_000, RouteMode.FLAT);
        assertEquals(7_000, tx.amount());
        assertFalse(tx.passUsed(), "a ride charged in full counts as a pass ride in the statistics");
    }

    @Test
    void notHavingThePenaltyIsNotReportedAsAPassForAnotherRoute() {
        // Vé tháng có bao phủ tuyến này; thứ còn thiếu là tiền cho tiền phạt của chuyến trước.
        CardFixture f = withPass(PassType.SINGLE_ROUTE, FLAT_ROUTE, TODAY.plusDays(30), 5_000);
        f.tapDistance(DISTANCE_ROUTE, 5_000, NOW);
        f.assertRefusedUnchanged(NO_FUNDS,
                () -> f.client.tapIn(FLAT_ROUTE, 1, NOW.plusHours(1), 7_000, 15_000, RouteMode.FLAT));
    }

    @Test
    void aPassRideStillPaysThePenaltyOfAnUncoveredTrip() {
        CardFixture f = withPass(PassType.SINGLE_ROUTE, FLAT_ROUTE, TODAY.plusDays(30), 20_000);
        f.tapDistance(DISTANCE_ROUTE, 5_000, NOW);
        TxRecord tx = f.client.tapIn(FLAT_ROUTE, 1, NOW.plusHours(1), 7_000, 15_000, RouteMode.FLAT);
        assertEquals(15_000, tx.amount());
        assertTrue(tx.penaltyApplied());
        assertTrue(tx.passUsed());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 3, 0x7F, 0x80, 0xFF})
    void unknownPassTypesAreRefused(int type) {
        CardFixture f = CardFixture.activeWithBalance(100_000);
        f.client.verifyPin(PIN);
        byte[] before = f.snapshot();
        assertEquals("6A80", hex(f.sw(CardConstants.INS_BUY_PASS,
                f.signed(CardConstants.INS_BUY_PASS, CardFixture.buyPassData(type, TODAY.plusDays(30), 1_000)))));
        assertArrayEquals(before, f.snapshot());
    }

    @Test
    void aPassThatIsAlreadyOverCannotBeSold() {
        CardFixture f = CardFixture.activeWithBalance(100_000);
        f.client.verifyPin(PIN);
        f.assertRefusedUnchanged(0x6A80,
                () -> f.client.buyPass(ISSUER, PassType.INTERLINE, 0, TODAY.minusDays(1), 1_000, NOW));
        f.assertRefusedUnchanged(0x6A80,
                () -> f.client.buyPass(ISSUER, PassType.INTERLINE, 0, TODAY.minusYears(1), 1_000, NOW));
        f.client.buyPass(ISSUER, PassType.INTERLINE, 0, TODAY.plusDays(1), 1_000, NOW);
    }
}
