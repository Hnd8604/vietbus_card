package com.buscard.applet;

import static com.buscard.applet.CardFixture.CARD_EXPIRY;
import static com.buscard.applet.CardFixture.ISSUER;
import static com.buscard.applet.CardFixture.PIN;
import static com.buscard.applet.CardFixture.TODAY;
import static com.buscard.applet.CardFixture.expectSw;
import static com.buscard.applet.CardFixture.hex;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.CardCodec;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.LockReason;
import com.buscard.common.CardIds;
import com.buscard.common.CardStatusException;
import com.buscard.common.RsaKeys;
import com.buscard.common.TxRecord;
import java.security.interfaces.RSAPublicKey;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.smartcardio.ResponseAPDU;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Ma trận vòng đời và khung lệnh, theo bảng APDU trong README.md. Mọi lệnh gửi ở đây đều đúng về
 * mọi mặt khác (phiên PIN hợp lệ khi có thể, chữ ký bên phát hành hợp lệ), nên chỉ trạng thái mới giải thích được lần từ chối.
 */
class ApduContractTest {

    private static final int OK = CardConstants.SW_OK;
    private static final int COND = CardConstants.SW_CONDITIONS;
    private static final int BLOCKED = CardConstants.SW_CARD_BLOCKED;
    private static final int PIN_BLOCKED = CardConstants.SW_PIN_BLOCKED;
    private static final int SECURITY = CardConstants.SW_SECURITY_STATUS;
    private static final int WRONG_LENGTH = 0x6700;
    private static final int WRONG_DATA = 0x6A80;
    private static final byte[] NONE = new byte[0];

    private static final Map<Integer, String> NAMES = names();

    private static Map<Integer, String> names() {
        Map<Integer, String> m = new LinkedHashMap<>();
        m.put(CardConstants.INS_GET_INFO, "GET_INFO");
        m.put(CardConstants.INS_GET_PUBLIC_KEY, "GET_PUBLIC_KEY");
        m.put(CardConstants.INS_INTERNAL_AUTH, "INTERNAL_AUTH");
        m.put(CardConstants.INS_GET_CHALLENGE, "GET_CHALLENGE");
        m.put(CardConstants.INS_VERIFY_PIN, "VERIFY_PIN");
        m.put(CardConstants.INS_CHANGE_PIN, "CHANGE_PIN");
        m.put(CardConstants.INS_UNBLOCK_PIN, "UNBLOCK_PIN");
        m.put(CardConstants.INS_READ_PROFILE, "READ_PROFILE");
        m.put(CardConstants.INS_UPDATE_PROFILE, "UPDATE_PROFILE");
        m.put(CardConstants.INS_READ_PHOTO, "READ_PHOTO");
        m.put(CardConstants.INS_WRITE_PHOTO, "WRITE_PHOTO");
        m.put(CardConstants.INS_TOP_UP, "TOP_UP");
        m.put(CardConstants.INS_TAP_IN, "TAP_IN");
        m.put(CardConstants.INS_TAP_OUT, "TAP_OUT");
        m.put(CardConstants.INS_BUY_PASS, "BUY_PASS");
        m.put(CardConstants.INS_GET_LAST_TX, "GET_LAST_TX");
        m.put(CardConstants.INS_SET_STATUS, "SET_STATUS");
        m.put(CardConstants.INS_UPDATE_PARAMS, "UPDATE_PARAMS");
        m.put(CardConstants.INS_PERSONALIZE, "PERSONALIZE");
        m.put(CardConstants.INS_ACTIVATE, "ACTIVATE");
        return m;
    }

    /** Thân lệnh đúng định dạng cho INS, có chữ ký bên phát hành trên chuỗi thử thách mới khi INS cần. */
    private static byte[] body(CardFixture f, int ins) {
        return switch (ins) {
            case CardConstants.INS_INTERNAL_AUTH -> new byte[16];
            case CardConstants.INS_VERIFY_PIN -> PIN.getBytes();
            case CardConstants.INS_CHANGE_PIN -> "654321".getBytes();
            case CardConstants.INS_UPDATE_PROFILE -> CardFixture.profile().encode();
            case CardConstants.INS_WRITE_PHOTO -> new byte[224];
            case CardConstants.INS_TAP_IN -> CardFixture.tapInData(0);
            case CardConstants.INS_TAP_OUT -> CardFixture.tapOutData();
            case CardConstants.INS_PERSONALIZE -> CardFixture.personalizeData("BC2026000002", CARD_EXPIRY, 1,
                    PIN.getBytes());
            default -> isIssuerCommand(ins) ? f.signed(ins, issuerPayload(ins)) : NONE;
        };
    }

    private static boolean isIssuerCommand(int ins) {
        return ins == CardConstants.INS_UNBLOCK_PIN || ins == CardConstants.INS_TOP_UP
                || ins == CardConstants.INS_BUY_PASS
                || ins == CardConstants.INS_SET_STATUS || ins == CardConstants.INS_UPDATE_PARAMS
                || ins == CardConstants.INS_ACTIVATE;
    }

    private static byte[] issuerPayload(int ins) {
        return switch (ins) {
            case CardConstants.INS_UNBLOCK_PIN -> CardFixture.unblockPayload("2468");
            case CardConstants.INS_TOP_UP -> CardFixture.topUpPayload(10_000);
            case CardConstants.INS_BUY_PASS -> CardFixture.buyPassData(2, TODAY.plusDays(30), 1_000);
            case CardConstants.INS_SET_STATUS -> new byte[] {(byte) CardState.ACTIVE.code};
            case CardConstants.INS_UPDATE_PARAMS -> CardFixture.updateParamsPayload(2, CARD_EXPIRY.minusYears(1));
            default -> NONE;
        };
    }

    // ------------------------------------------------------------------ ma trận

    private interface CardMaker {
        CardFixture make();
    }

    /** Có chuyến đang mở và, khi có thể, một phiên PIN còn hiệu lực, để không gì ngoài trạng thái gây ra lần từ chối. */
    private static CardFixture usedActiveCard() {
        CardFixture f = CardFixture.activeWithBalance(100_000);
        f.client.verifyPin(PIN);
        f.client.updateProfile(CardFixture.profile());
        f.client.writePhoto(new byte[300]);
        f.tapDistance(CardFixture.DISTANCE_ROUTE, 5_000, CardFixture.NOW);
        return f;
    }

    private static CardFixture installedCard() {
        return CardFixture.installed();
    }

    private static CardFixture personalizedCardWithPin() {
        CardFixture f = CardFixture.personalized();
        f.client.verifyPin(PIN);
        f.client.updateProfile(CardFixture.profile());
        f.client.writePhoto(new byte[300]);
        return f;
    }

    private static CardFixture pinLockedCard() {
        CardFixture f = usedActiveCard();
        f.blockPin();
        return f;
    }

    private static CardFixture adminLockedCard() {
        CardFixture f = usedActiveCard();
        f.client.setStatus(ISSUER, CardState.LOCKED);
        return f;
    }

    private static CardFixture revokedCard() {
        CardFixture f = usedActiveCard();
        f.client.setStatus(ISSUER, CardState.REVOKED);
        return f;
    }

    @TestFactory
    Stream<DynamicTest> installed() {
        Map<Integer, Integer> sw = all(COND);
        put(sw, OK, CardConstants.INS_GET_INFO, CardConstants.INS_GET_CHALLENGE, CardConstants.INS_PERSONALIZE);
        return matrix("INSTALLED", ApduContractTest::installedCard, sw);
    }

    @TestFactory
    Stream<DynamicTest> personalized() {
        Map<Integer, Integer> sw = all(OK);
        put(sw, COND, CardConstants.INS_TOP_UP, CardConstants.INS_TAP_IN, CardConstants.INS_TAP_OUT,
                CardConstants.INS_BUY_PASS, CardConstants.INS_SET_STATUS, CardConstants.INS_PERSONALIZE);
        sw.remove(CardConstants.INS_GET_LAST_TX); // chưa thể có giao dịch nào; xem lastTxOfAFreshCard...
        return matrix("PERSONALIZED", ApduContractTest::personalizedCardWithPin, sw);
    }

    @TestFactory
    Stream<DynamicTest> active() {
        Map<Integer, Integer> sw = all(OK);
        put(sw, COND, CardConstants.INS_PERSONALIZE, CardConstants.INS_ACTIVATE);
        return matrix("ACTIVE", ApduContractTest::usedActiveCard, sw);
    }

    @TestFactory
    Stream<DynamicTest> lockedByPin() {
        Map<Integer, Integer> sw = locked();
        put(sw, PIN_BLOCKED, CardConstants.INS_VERIFY_PIN);
        put(sw, COND, CardConstants.INS_SET_STATUS); // chỉ UNBLOCK_PIN gỡ được khóa PIN
        return matrix("LOCKED(PIN)", ApduContractTest::pinLockedCard, sw);
    }

    @TestFactory
    Stream<DynamicTest> lockedByAdmin() {
        return matrix("LOCKED(ADMIN)", ApduContractTest::adminLockedCard, locked());
    }

    @TestFactory
    Stream<DynamicTest> revoked() {
        Map<Integer, Integer> sw = all(BLOCKED);
        put(sw, OK, CardConstants.INS_GET_INFO, CardConstants.INS_GET_CHALLENGE);
        put(sw, COND, CardConstants.INS_SET_STATUS, CardConstants.INS_PERSONALIZE, CardConstants.INS_ACTIVATE);
        sw.remove(CardConstants.INS_GET_LAST_TX); // README không nói thẻ đã thu hồi có còn báo điều này hay không
        return matrix("REVOKED", ApduContractTest::revokedCard, sw);
    }

    private static Map<Integer, Integer> locked() {
        Map<Integer, Integer> sw = all(BLOCKED);
        put(sw, OK, CardConstants.INS_GET_INFO, CardConstants.INS_GET_PUBLIC_KEY, CardConstants.INS_INTERNAL_AUTH,
                CardConstants.INS_GET_CHALLENGE, CardConstants.INS_GET_LAST_TX, CardConstants.INS_UNBLOCK_PIN,
                CardConstants.INS_SET_STATUS, CardConstants.INS_UPDATE_PARAMS);
        put(sw, COND, CardConstants.INS_PERSONALIZE, CardConstants.INS_ACTIVATE);
        return sw;
    }

    private static Map<Integer, Integer> all(int sw) {
        Map<Integer, Integer> m = new LinkedHashMap<>();
        NAMES.keySet().forEach(ins -> m.put(ins, sw));
        return m;
    }

    private static void put(Map<Integer, Integer> m, int sw, int... ins) {
        for (int i : ins) {
            m.put(i, sw);
        }
    }

    private static Stream<DynamicTest> matrix(String state, CardMaker maker, Map<Integer, Integer> expected) {
        return expected.entrySet().stream().map(e -> DynamicTest.dynamicTest(
                state + " " + NAMES.get(e.getKey()) + " -> " + hex(e.getValue()), () -> {
                    int ins = e.getKey();
                    CardFixture f = maker.make();
                    byte[] data = body(f, ins);
                    byte[] before = f.snapshot();
                    ResponseAPDU r = f.raw(ins, data);
                    assertEquals(hex(e.getValue()), hex(r.getSW()));
                    if (e.getValue() != OK) {
                        assertEquals(0, r.getData().length, "a refusal must not return data");
                        assertArrayEquals(before, f.snapshot(), "a refusal must not change the card");
                    }
                }));
    }

    @Test
    void everyDocumentedInsIsInTheMatrix() {
        assertEquals(20, NAMES.size());
    }

    // ------------------------------------------------------------------ chuyển trạng thái vòng đời

    @Test
    void unblockOfACardLockedBeforeActivationMustNotActivateIt() {
        // README: chỉ đến được ACTIVE qua ACTIVATE từ PERSONALIZED.
        CardFixture f = CardFixture.personalized();
        f.blockPin();
        f.client.unblockPin(ISSUER, "2468");
        assertNotEquals(CardState.ACTIVE, f.client.getInfo().state(),
                "PERSONALIZED -> 5 wrong PINs -> UNBLOCK_PIN reached ACTIVE without ACTIVATE");
    }

    @Test
    void adminLockAndUnlockMustNotLiftAPinLock() {
        // Đặc tả 2: 5 lần sai PIN khóa thẻ; chỉ UNBLOCK_PIN (PIN mới) được gỡ khóa đó.
        CardFixture f = CardFixture.activeWithBalance(20_000);
        f.blockPin();
        f.client.setStatus(ISSUER, CardState.LOCKED);
        f.raw(CardConstants.INS_SET_STATUS,
                f.signed(CardConstants.INS_SET_STATUS, new byte[] {(byte) CardState.ACTIVE.code}));
        assertEquals(0, f.client.getInfo().pinTriesRemaining());
        assertEquals(CardState.LOCKED, f.client.getInfo().state(), "card is ACTIVE with a blocked PIN");
    }

    @Test
    void unblockPinKeepsAnAdminLock() {
        CardFixture f = CardFixture.active();
        f.client.setStatus(ISSUER, CardState.LOCKED);
        f.client.unblockPin(ISSUER, "2468");
        assertEquals(CardState.LOCKED, f.client.getInfo().state());
        assertEquals(LockReason.ADMIN, f.client.getInfo().lockReason());
        f.client.setStatus(ISSUER, CardState.ACTIVE);
        f.client.verifyPin("2468");
    }

    @Test
    void setStatusAcceptsOnlyTheThreeDocumentedTargets() {
        CardFixture f = CardFixture.active();
        for (int target : new int[] {0, 1, 2, 6, 0x7F, 0xFF}) {
            byte[] cmd = f.signed(CardConstants.INS_SET_STATUS, new byte[] {(byte) target});
            byte[] before = f.snapshot();
            assertEquals(hex(WRONG_DATA), hex(f.sw(CardConstants.INS_SET_STATUS, cmd)), "target " + target);
            assertArrayEquals(before, f.snapshot());
        }
    }

    @Test
    void revokedIsFinalForEveryTarget() {
        CardFixture f = revokedCard();
        for (CardState target : CardState.values()) {
            byte[] cmd = f.signed(CardConstants.INS_SET_STATUS, new byte[] {(byte) target.code});
            assertEquals(hex(COND), hex(f.sw(CardConstants.INS_SET_STATUS, cmd)));
        }
        assertEquals(CardState.REVOKED, f.client.getInfo().state());
    }

    @Test
    void statusAndBalanceSurviveLockAndUnlock() {
        CardFixture f = CardFixture.activeWithBalance(42_000);
        f.client.setStatus(ISSUER, CardState.LOCKED);
        assertEquals(42_000, f.client.getInfo().balance());
        f.client.setStatus(ISSUER, CardState.ACTIVE);
        assertEquals(42_000, f.client.getInfo().balance());
        assertEquals(LockReason.NONE, f.client.getInfo().lockReason());
    }

    @Test
    void updateParamsChangesCategoryAndExpiryOnly() {
        CardFixture f = CardFixture.activeWithBalance(42_000);
        f.client.updateParams(ISSUER, Category.DISABLED, LocalDate.of(2031, 2, 28));
        assertEquals(Category.DISABLED, f.client.getInfo().category());
        assertEquals(LocalDate.of(2031, 2, 28), f.client.getInfo().cardExpiry());
        assertEquals(42_000, f.client.getInfo().balance());
        assertEquals(1, f.client.getInfo().txCounter());
    }

    // ------------------------------------------------------------------ CLA / INS

    @ParameterizedTest
    @ValueSource(ints = {0x00, 0x01, 0x10, 0x7F, 0x81, 0x84, 0x90, 0xA0, 0xB0, 0xFE})
    void otherClassBytesAreRefusedForEveryCommand(int cla) {
        CardFixture f = usedActiveCard();
        for (int ins : NAMES.keySet()) {
            byte[] data = body(f, ins);
            byte[] before = f.snapshot();
            int sw = f.raw(cla, ins, 0, 0, data).getSW();
            assertNotEquals(OK, sw, NAMES.get(ins));
            assertArrayEquals(before, f.snapshot(), NAMES.get(ins));
            f.client.verifyPin(PIN);
        }
        assertEquals("6E00", hex(f.raw(cla == 0 ? 0xC0 : cla, 0x10, 0, 0, NONE).getSW()));
    }

    @Test
    void everyUndocumentedInsIsRefused() {
        CardFixture f = usedActiveCard();
        byte[] before = f.snapshot();
        for (int ins = 0; ins <= 0xFF; ins++) {
            if (!NAMES.containsKey(ins)) {
                assertEquals("6D00", hex(f.sw(ins, NONE)), "INS " + Integer.toHexString(ins));
                assertEquals("6D00", hex(f.sw(ins, new byte[16])), "INS " + Integer.toHexString(ins));
            }
        }
        assertArrayEquals(before, f.snapshot());
    }

    // ------------------------------------------------------------------ độ dài

    @TestFactory
    Stream<DynamicTest> fixedLengthCommandsRefuseEveryOtherLength() {
        // BUY_PASS có chữ ký bên phát hành: khung lệnh của nó được test lệnh có chữ ký bên dưới bao phủ.
        return Stream.of(CardConstants.INS_TAP_IN, CardConstants.INS_TAP_OUT)
                .map(ins -> DynamicTest.dynamicTest(NAMES.get(ins), () -> {
                    CardFixture f = usedActiveCard();
                    byte[] good = body(f, ins);
                    byte[] before = f.snapshot();
                    for (int len = 0; len <= 60; len++) {
                        if (len != good.length) {
                            assertEquals("6700", hex(f.sw(ins, Arrays.copyOf(good, len))), "length " + len);
                        }
                    }
                    assertEquals("6700", hex(f.sw(ins, Arrays.copyOf(good, CardFixture.MAX_DATA))));
                    assertArrayEquals(before, f.snapshot());
                    assertEquals(OK, f.sw(ins, good));
                }));
    }

    @TestFactory
    Stream<DynamicTest> signedCommandsRefuseAWrongPayloadLengthEvenWhenTheIssuerSignedIt() {
        return Stream.of(CardConstants.INS_TOP_UP, CardConstants.INS_BUY_PASS, CardConstants.INS_SET_STATUS,
                        CardConstants.INS_UPDATE_PARAMS, CardConstants.INS_UNBLOCK_PIN, CardConstants.INS_ACTIVATE)
                .map(ins -> DynamicTest.dynamicTest(NAMES.get(ins), () -> {
                    CardFixture f = ins == CardConstants.INS_ACTIVATE ? CardFixture.personalized() : usedActiveCard();
                    byte[] good = issuerPayload(ins);
                    byte[] before = f.snapshot();
                    for (int len : new int[] {0, good.length - 1, good.length + 1, good.length + 20, 100}) {
                        if (len < 0 || len == good.length) {
                            continue;
                        }
                        byte[] cmd = f.signed(ins, Arrays.copyOf(good, len));
                        assertEquals("6700", hex(f.sw(ins, cmd)), "payload length " + len);
                    }
                    for (int len : new int[] {0, 1, 64, 127}) {
                        f.challenge();
                        assertEquals("6700", hex(f.sw(ins, new byte[len])), "total length " + len);
                    }
                    assertArrayEquals(before, f.snapshot());
                }));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 7, 33, 64, CardFixture.MAX_DATA})
    void internalAuthRefusesChallengesOutside8To32Bytes(int len) {
        assertEquals("6700", hex(CardFixture.active().sw(CardConstants.INS_INTERNAL_AUTH, new byte[len])));
    }

    @ParameterizedTest
    @ValueSource(ints = {8, 16, 32})
    void internalAuthSignsTheWholeChallenge(int len) {
        CardFixture f = CardFixture.active();
        byte[] c = new byte[len];
        Arrays.fill(c, (byte) 0x5A);
        byte[] sig = f.raw(CardConstants.INS_INTERNAL_AUTH, c).getData();
        byte[] tail = CardCodec.concat(CardIds.toBytes(f.cardId), new byte[4]);
        assertTrue(RsaKeys.verify(f.cardKey, sig, c, tail));
    }

    @Test
    void getInfoIsExactly52Bytes() {
        assertEquals(52, CardFixture.installed().raw(CardConstants.INS_GET_INFO, NONE).getData().length);
        assertEquals(52, usedActiveCard().raw(CardConstants.INS_GET_INFO, NONE).getData().length);
    }

    // ------------------------------------------------------------------ đầu vào PERSONALIZE

    @Test
    void personalizeRefusesMalformedDataAndLeavesTheCardBlank() {
        byte[] good = CardFixture.personalizeData(CardFixture.CARD_ID, CARD_EXPIRY, 0, PIN.getBytes());
        List<byte[]> bad = new ArrayList<>();
        for (int len : new int[] {0, 1, 16, 149, 150, 151, 153, good.length - 1, good.length + 1, CardFixture.MAX_DATA}) {
            bad.add(Arrays.copyOf(good, len));
        }
        byte[] zeroExponent = good.clone();
        zeroExponent[149] = 0;
        bad.add(zeroExponent);
        byte[] longExponent = good.clone();
        longExponent[149] = 5;
        bad.add(longExponent);
        bad.add(CardFixture.personalizeData(CardFixture.CARD_ID, CARD_EXPIRY, 0, "123".getBytes()));
        bad.add(CardFixture.personalizeData(CardFixture.CARD_ID, CARD_EXPIRY, 0, "123456789".getBytes()));
        bad.add(CardFixture.personalizeData(CardFixture.CARD_ID, CARD_EXPIRY, 0, NONE));
        CardFixture f = CardFixture.installed();
        for (byte[] data : bad) {
            int sw = f.sw(CardConstants.INS_PERSONALIZE, data);
            assertTrue(sw == WRONG_LENGTH || sw == WRONG_DATA, "length " + data.length + " gave " + hex(sw));
            assertEquals(CardState.INSTALLED, f.client.getInfo().state());
            assertEquals(hex(COND), hex(f.sw(CardConstants.INS_VERIFY_PIN, PIN.getBytes())));
        }
        // Một lần thử sạch sau đó hoạt động đầy đủ.
        f.client.personalize(CardFixture.CARD_ID, CARD_EXPIRY, Category.NORMAL,
                (RSAPublicKey) CardFixture.ISSUER_KEYS.getPublic(), PIN);
        f.client.activate(ISSUER);
        f.topUp(1_000);
    }

    @ParameterizedTest
    @ValueSource(ints = {4, 8})
    void personalizeAcceptsBoundaryPinLengths(int len) {
        CardFixture f = CardFixture.installed();
        String pin = "12345678".substring(0, len);
        assertEquals(OK, f.sw(CardConstants.INS_PERSONALIZE,
                CardFixture.personalizeData(CardFixture.CARD_ID, CARD_EXPIRY, 0, pin.getBytes())));
        f.client.verifyPin(pin);
    }

    @Test
    void aFullLengthCardIdIsStoredAndSignedWhole() {
        CardFixture f = CardFixture.active("BC20260000000016", CARD_EXPIRY);
        assertEquals("BC20260000000016", f.client.getInfo().cardId());
        assertEquals("BC20260000000016", f.topUp(1_000).cardId());
    }

    @Test
    void unknownCategoryIsRefusedBecauseNoHostCouldReadTheCardAfterwards() {
        assertNotEquals(hex(OK), hex(CardFixture.installed().sw(CardConstants.INS_PERSONALIZE,
                CardFixture.personalizeData(CardFixture.CARD_ID, CARD_EXPIRY, 9, PIN.getBytes()))), "PERSONALIZE");
    }

    @Test
    void updateParamsRefusesAnUnknownCategory() {
        CardFixture f = CardFixture.active();
        byte[] cmd = f.signed(CardConstants.INS_UPDATE_PARAMS, CardFixture.updateParamsPayload(9, CARD_EXPIRY));
        byte[] before = f.snapshot();
        assertNotEquals(hex(OK), hex(f.sw(CardConstants.INS_UPDATE_PARAMS, cmd)));
        assertArrayEquals(before, f.snapshot());
    }

    @Test
    void lastTxOfAFreshCardDoesNotSurfaceAsAParseFailure() {
        // Chưa có giao dịch nào: host nên nhận một status hoặc null, không phải "Unknown tx type 0".
        CardFixture f = CardFixture.active();
        TxRecord last = null;
        try {
            last = f.client.getLastTx();
        } catch (CardStatusException expected) {
            // status "không có dữ liệu" tường minh là được
        }
        assertNull(last);
    }

    // ------------------------------------------------------------------ bản sao phía host

    @Test
    void hostConstantsMatchTheApplet() {
        assertEquals(CardConstants.PIN_TRY_LIMIT, BusCardApplet.PIN_TRY_LIMIT);
        assertEquals(5, BusCardApplet.PIN_TRY_LIMIT);
        assertEquals(CardConstants.PROFILE_MAX, BusCardApplet.PROFILE_MAX);
        assertEquals(CardConstants.PHOTO_CHUNK, BusCardApplet.PHOTO_CHUNK);
        assertEquals(CardConstants.PHOTO_MAX, BusCardApplet.PHOTO_MAX);
        assertEquals(CardConstants.FLAG_PASS_USED, BusCardApplet.FLAG_PASS_USED);
        assertEquals(CardConstants.FLAG_PENALTY, BusCardApplet.FLAG_PENALTY);
        assertEquals(CardConstants.SW_INSUFFICIENT_FUNDS, BusCardApplet.SW_INSUFFICIENT_FUNDS & 0xFFFF);
        assertEquals(CardConstants.SW_CARD_EXPIRED, BusCardApplet.SW_CARD_EXPIRED & 0xFFFF);
        assertEquals(CardConstants.SW_CARD_BLOCKED, BusCardApplet.SW_CARD_BLOCKED & 0xFFFF);
        assertEquals(CardConstants.SW_NOT_ON_BOARD, BusCardApplet.SW_NOT_ON_BOARD & 0xFFFF);
        assertEquals(CardConstants.SW_PASS_WRONG_ROUTE, BusCardApplet.SW_PASS_WRONG_ROUTE & 0xFFFF);
        assertEquals(CardConstants.SW_BALANCE_LIMIT, BusCardApplet.SW_BALANCE_LIMIT & 0xFFFF);
        assertEquals(CardConstants.SW_ISSUER_AUTH_FAILED, BusCardApplet.SW_ISSUER_AUTH_FAILED & 0xFFFF);
        assertEquals(CardConstants.SW_PIN_BLOCKED, BusCardApplet.SW_PIN_BLOCKED & 0xFFFF);
        assertEquals(CardConstants.CardState.REVOKED.code, BusCardApplet.ST_REVOKED);
        assertEquals(CardConstants.TxType.BUY_PASS.code, BusCardApplet.TX_BUY_PASS);
    }

    @Test
    void sensitiveCommandsNeedThePinAndTapsDoNot() {
        CardFixture f = CardFixture.activeWithBalance(100_000); // kết thúc bằng chọn lại applet: không có phiên PIN
        for (int ins : new int[] {CardConstants.INS_CHANGE_PIN, CardConstants.INS_READ_PROFILE,
                CardConstants.INS_UPDATE_PROFILE, CardConstants.INS_READ_PHOTO, CardConstants.INS_WRITE_PHOTO,
                CardConstants.INS_TOP_UP, CardConstants.INS_BUY_PASS}) {
            byte[] data = body(f, ins);
            byte[] before = f.snapshot();
            assertEquals(hex(SECURITY), hex(f.sw(ins, data)), NAMES.get(ins));
            assertArrayEquals(before, f.snapshot(), NAMES.get(ins));
        }
        f.tapFlat(CardFixture.FLAT_ROUTE, 7_000, CardFixture.NOW);
        f.tapDistance(CardFixture.DISTANCE_ROUTE, 5_000, CardFixture.NOW);
        f.client.tapOut(CardFixture.DISTANCE_ROUTE, 4, CardFixture.NOW, 9_000);
        expectSw(SECURITY, f.client::readProfile);
    }
}
