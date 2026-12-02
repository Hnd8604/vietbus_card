package com.buscard.common;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.LockReason;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardConstants.TxType;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.smartcardio.CommandAPDU;
import javax.smartcardio.ResponseAPDU;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** GET_INFO, transaction records, the profile TLV, key formats and the client, including malformed input. */
class ParsingTest {

    private static final KeyPair KEYS = RsaKeys.generate1024();
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 21, 7, 30);
    private static final LocalDate TODAY = NOW.toLocalDate();

    private static byte[] info(int state, int lock, int category, int passType) {
        return CardCodec.concat(new byte[] {(byte) state, (byte) lock}, CardIds.toBytes("BC2026000001"),
                CardCodec.date(LocalDate.of(2030, 12, 31)), new byte[] {(byte) category},
                CardCodec.amount(0xFFFFFFFFL), new byte[] {(byte) passType}, CardCodec.u16(0xFFFE),
                CardCodec.date(TODAY), new byte[] {1}, CardCodec.u16(0x8001), CardCodec.u16(0x8002),
                CardCodec.dateTime(NOW), CardCodec.amount(0x80000000L), new byte[] {5}, CardCodec.u16(8288));
    }

    private static byte[] record(int type) {
        return CardCodec.concat(CardIds.toBytes("BC2026000001"), CardCodec.amount(0xFFFFFFFFL),
                new byte[] {(byte) type}, CardCodec.amount(0x80000000L), CardCodec.amount(10_000_000),
                CardCodec.u16(0xFFFF), CardCodec.u16(0x8000), CardCodec.dateTime(NOW), new byte[] {(byte) 0x83});
    }

    // ------------------------------------------------------------------ GET_INFO

    @Test
    void cardInfoReadsEveryFieldAtItsOffset() {
        byte[] b = info(4, 1, 2, 1);
        assertEquals(52, b.length);
        CardInfo i = CardInfo.parse(b);
        assertEquals(CardState.LOCKED, i.state());
        assertEquals(LockReason.PIN, i.lockReason());
        assertEquals("BC2026000001", i.cardId());
        assertEquals(LocalDate.of(2030, 12, 31), i.cardExpiry());
        assertEquals(Category.ELDERLY, i.category());
        assertEquals(0xFFFFFFFFL, i.balance());
        assertEquals(PassType.SINGLE_ROUTE, i.passType());
        assertEquals(0xFFFE, i.passRoute());
        assertEquals(TODAY, i.passExpiry());
        assertTrue(i.onBoard());
        assertEquals(0x8001, i.tripRoute());
        assertEquals(0x8002, i.tripStation());
        assertEquals(NOW, i.tripTime());
        assertEquals(0x80000000L, i.txCounter());
        assertEquals(5, i.pinTriesRemaining());
        assertEquals(8288, i.photoLength());
    }

    @Test
    void aBlankCardParses() {
        byte[] b = new byte[52];
        b[0] = 1;
        CardInfo i = CardInfo.parse(b);
        assertEquals(CardState.INSTALLED, i.state());
        assertEquals("", i.cardId());
        assertNull(i.cardExpiry());
        assertNull(i.passExpiry());
        assertFalse(i.isExpiredOn(TODAY));
        assertFalse(i.hasValidPass(TODAY));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 51, 53, 256})
    void cardInfoOfAnotherLengthIsRejected(int len) {
        assertThrows(IllegalArgumentException.class, () -> CardInfo.parse(new byte[len]));
    }

    @Test
    void cardInfoWithUnknownCodesIsRejected() {
        for (int bad : new int[] {0, 6, 0x7F, 0xFF}) {
            assertThrows(IllegalArgumentException.class, () -> CardInfo.parse(info(bad, 0, 0, 0)), "state " + bad);
        }
        assertThrows(IllegalArgumentException.class, () -> CardInfo.parse(info(3, 3, 0, 0)));
        assertThrows(IllegalArgumentException.class, () -> CardInfo.parse(info(3, 0, 4, 0)));
        assertThrows(IllegalArgumentException.class, () -> CardInfo.parse(info(3, 0, 0, 3)));
    }

    @Test
    void cardExpiryDayIsInclusive() {
        CardInfo i = CardInfo.parse(info(3, 0, 0, 0));
        assertFalse(i.isExpiredOn(LocalDate.of(2030, 12, 30)));
        assertFalse(i.isExpiredOn(LocalDate.of(2030, 12, 31)));
        assertTrue(i.isExpiredOn(LocalDate.of(2031, 1, 1)));
    }

    @Test
    void passCoverageByDateAndRoute() {
        CardInfo single = CardInfo.parse(info(3, 0, 0, 1));
        assertTrue(single.passCoversRoute(0xFFFE, TODAY));
        assertFalse(single.passCoversRoute(0xFFFE, TODAY.plusDays(1)));
        assertFalse(single.passCoversRoute(0xFFFF, TODAY));
        CardInfo interline = CardInfo.parse(info(3, 0, 0, 2));
        assertTrue(interline.passCoversRoute(1, TODAY));
        assertFalse(interline.passCoversRoute(1, TODAY.plusDays(1)));
        assertFalse(CardInfo.parse(info(3, 0, 0, 0)).passCoversRoute(0xFFFE, TODAY));
    }

    // ------------------------------------------------------------------ transaction records

    @ParameterizedTest
    @EnumSource(TxType.class)
    void recordsReadEveryFieldAtItsOffset(TxType type) {
        byte[] raw = record(type.code);
        TxRecord tx = TxRecord.parse(CardCodec.concat(raw, RsaKeys.sign(KEYS.getPrivate(), raw)));
        assertEquals("BC2026000001", tx.cardId());
        assertEquals(0xFFFFFFFFL, tx.counter());
        assertEquals(type, tx.type());
        assertEquals(0x80000000L, tx.amount());
        assertEquals(10_000_000, tx.balanceAfter());
        assertEquals(0xFFFF, tx.route());
        assertEquals(0x8000, tx.station());
        assertEquals(NOW, tx.time());
        assertEquals(0x83, tx.flags());
        assertTrue(tx.passUsed());
        assertTrue(tx.penaltyApplied());
        assertTrue(tx.verify(KEYS.getPublic()));
        assertFalse(tx.verify(RsaKeys.generate1024().getPublic()));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 40, 128, 167, 169, 256})
    void responsesOfAnotherLengthAreRejected(int len) {
        assertThrows(IllegalArgumentException.class, () -> TxRecord.parse(new byte[len]));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 5, 0x42, 0x7F, 0x80, 0xFF})
    void unknownTransactionTypesAreRejected(int type) {
        assertThrows(IllegalArgumentException.class, () -> TxRecord.fromRaw(record(type), new byte[128]));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 16, 21, 39, 41, 100})
    void rawRecordsOfAnotherLengthAreRejected(int len) {
        byte[] raw = Arrays.copyOf(record(1), len);
        assertThrows(RuntimeException.class, () -> TxRecord.fromRaw(raw, new byte[128]));
    }

    @Test
    void aRecordIsIsolatedFromTheCallersArrays() {
        byte[] raw = record(1);
        byte[] sig = RsaKeys.sign(KEYS.getPrivate(), raw);
        TxRecord tx = TxRecord.fromRaw(raw, sig);
        raw[25] ^= 1;
        sig[0] ^= 1;
        assertTrue(tx.verify(KEYS.getPublic()));
    }

    // ------------------------------------------------------------------ profile TLV

    @ParameterizedTest
    @EnumSource(Category.class)
    void profilesRoundTripForEveryCategory(Category c) {
        for (String name : List.of("", "A", "Nguyễn Thị Ánh Tuyết", "😀 emoji")) {
            PassengerProfile p = new PassengerProfile(name, LocalDate.of(1936, 2, 29), "", c);
            assertEquals(p, PassengerProfile.decode(p.encode()));
        }
    }

    @Test
    void profileSizeLimitIsExactly192Bytes() {
        LocalDate dob = LocalDate.of(2000, 1, 1);
        assertEquals(192, new PassengerProfile("x".repeat(169), dob, "0912345678", Category.NORMAL).encode().length);
        assertThrows(IllegalArgumentException.class,
                () -> new PassengerProfile("x".repeat(170), dob, "0912345678", Category.NORMAL).encode());
        assertThrows(IllegalArgumentException.class,
                () -> new PassengerProfile("x".repeat(300), dob, "0912345678", Category.NORMAL).encode());
    }

    @Test
    void unknownTagsAreSkipped() {
        PassengerProfile p = new PassengerProfile("An", LocalDate.of(2000, 1, 1), "09", Category.STUDENT);
        byte[] extended = CardCodec.concat(new byte[] {0x7F, 3, 1, 2, 3}, p.encode(), new byte[] {0x55, 0});
        assertEquals(p, PassengerProfile.decode(extended));
    }

    @Test
    void aTruncatedProfileIsRejectedNotPaddedWithNulCharacters() {
        byte[] b = {0x01, 10, 'A', 'n'};
        assertThrows(RuntimeException.class, () -> PassengerProfile.decode(b));
    }

    @Test
    void malformedProfileFieldsAreRejected() {
        assertThrows(RuntimeException.class, () -> PassengerProfile.decode(new byte[] {0x04, 1, 9}));
        assertThrows(RuntimeException.class, () -> PassengerProfile.decode(new byte[] {0x04, 0}));
        assertThrows(RuntimeException.class, () -> PassengerProfile.decode(new byte[] {0x02, 2, 7, 1}));
    }

    // ------------------------------------------------------------------ keys

    @Test
    void keysRoundTripThroughCardFormatAndBase64() {
        for (int i = 0; i < 5; i++) {
            RSAPublicKey k = (RSAPublicKey) RsaKeys.generate1024().getPublic();
            assertEquals(128, RsaKeys.modulus(k).length);
            byte[] exp = RsaKeys.exponent(k);
            byte[] card = CardCodec.concat(CardCodec.u16(128), RsaKeys.modulus(k), CardCodec.u16(exp.length), exp);
            assertEquals(k, RsaKeys.fromCardFormat(card));
            assertEquals(k, RsaKeys.fromBase64(RsaKeys.toBase64(k)));
        }
        assertNotEquals(RsaKeys.generate1024().getPublic(), RsaKeys.generate1024().getPublic());
    }

    @Test
    void truncatedCardKeysAreRejectedInsteadOfBecomingAnotherKey() {
        RSAPublicKey k = (RSAPublicKey) KEYS.getPublic();
        byte[] exp = RsaKeys.exponent(k);
        byte[] card = CardCodec.concat(CardCodec.u16(128), RsaKeys.modulus(k), CardCodec.u16(exp.length), exp);
        List<Integer> accepted = new ArrayList<>();
        for (int len = 0; len < card.length; len++) {
            try {
                RsaKeys.fromCardFormat(Arrays.copyOf(card, len));
                accepted.add(len);
            } catch (RuntimeException rejected) {
                // expected
            }
        }
        assertEquals(List.of(), accepted, "truncated lengths accepted");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "AAAA", "not base64!", "MIGfMA0="})
    void garbageBase64KeysAreRejected(String s) {
        assertThrows(IllegalArgumentException.class, () -> RsaKeys.fromBase64(s));
    }

    @Test
    void verifyReturnsFalseForAnyMalformedSignature() {
        byte[] msg = {1, 2, 3};
        byte[] sig = RsaKeys.sign(KEYS.getPrivate(), msg);
        assertTrue(RsaKeys.verify(KEYS.getPublic(), sig, new byte[] {1}, new byte[] {2, 3}));
        assertFalse(RsaKeys.verify(KEYS.getPublic(), sig, new byte[] {1, 2}));
        assertFalse(RsaKeys.verify(KEYS.getPublic(), new byte[0], msg));
        assertFalse(RsaKeys.verify(KEYS.getPublic(), new byte[127], msg));
        assertFalse(RsaKeys.verify(KEYS.getPublic(), new byte[129], msg));
        byte[] ff = new byte[128];
        Arrays.fill(ff, (byte) 0xFF);
        assertFalse(RsaKeys.verify(KEYS.getPublic(), ff, msg));
    }

    @Test
    void issuerSignatureCoversChallengeCardInsAndPayload() {
        byte[] ch = new byte[16];
        byte[] id = CardIds.toBytes("BC2026000001");
        byte[] payload = {9, 8, 7};
        byte[] sig = IssuerAuthority.withKey(KEYS.getPrivate()).sign(ch, id, 0x40, payload);
        assertTrue(RsaKeys.verify(KEYS.getPublic(), sig, ch, id, new byte[] {0x40}, payload));
        assertFalse(RsaKeys.verify(KEYS.getPublic(), sig, ch, id, new byte[] {0x50}, payload));
    }

    // ------------------------------------------------------------------ client

    private static final class FakeCard implements ApduTransport {
        final List<CommandAPDU> sent = new ArrayList<>();
        final byte[] reply;

        FakeCard(int sw, byte... data) {
            reply = CardCodec.concat(data, new byte[] {(byte) (sw >> 8), (byte) sw});
        }

        @Override
        public ResponseAPDU transmit(CommandAPDU command) {
            sent.add(command);
            return new ResponseAPDU(reply);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "123", "123456789", "12a4", "١٢٣٤", " 1234", "1234\n"})
    void badPinsNeverReachTheCard(String pin) {
        FakeCard card = new FakeCard(0x9000);
        BusCardClient c = new BusCardClient(card);
        assertThrows(IllegalArgumentException.class, () -> c.verifyPin(pin));
        assertThrows(IllegalArgumentException.class, () -> c.changePin(pin));
        assertThrows(IllegalArgumentException.class, () -> c.verifyPin(null));
        assertEquals(0, card.sent.size());
    }

    @Test
    void outOfRangeArgumentsNeverReachTheCard() {
        FakeCard card = new FakeCard(0x9000);
        BusCardClient c = new BusCardClient(card);
        assertThrows(IllegalArgumentException.class,
                () -> c.tapIn(0x10000, 1, NOW, 0, 0, CardConstants.RouteMode.FLAT));
        assertThrows(IllegalArgumentException.class, () -> c.tapIn(1, -1, NOW, 0, 0, CardConstants.RouteMode.FLAT));
        assertThrows(IllegalArgumentException.class, () -> c.tapOut(1, 1, NOW, -1));
        assertThrows(IllegalArgumentException.class, () -> c.tapOut(1, 1, NOW, 0x100000000L));
        assertEquals(0, card.sent.size());
    }

    @Test
    void tapCommandsFollowTheDocumentedLayout() {
        FakeCard card = new FakeCard(0x6A90);
        BusCardClient c = new BusCardClient(card);
        CardStatusException e = assertThrows(CardStatusException.class,
                () -> c.tapIn(0x0102, 0x0304, NOW, 7_000, 15_000, CardConstants.RouteMode.DISTANCE));
        assertEquals(0x6A90, e.sw());
        CommandAPDU cmd = card.sent.get(0);
        assertEquals(0x80, cmd.getCLA());
        assertEquals(0x41, cmd.getINS());
        assertEquals("01020304" + "07EA0B15071E" + "00001B58" + "00003A98" + "01", CardCodec.hex(cmd.getData()));
    }

    @Test
    void aShortTransactionResponseIsRejected() {
        BusCardClient c = new BusCardClient(new FakeCard(0x9000, new byte[40]));
        assertThrows(IllegalArgumentException.class, () -> c.tapOut(1, 1, NOW, 0));
    }

    @Test
    void everyDocumentedStatusWordHasItsOwnMessage() {
        int[] sws = {0x6A90, 0x6A91, 0x6A92, 0x6A93, 0x6A94, 0x6A95, 0x6A96, 0x6983, 0x6982, 0x6985};
        long distinct = Arrays.stream(sws).mapToObj(CardStatusException::describe).distinct().count();
        assertEquals(sws.length, distinct);
        for (int sw : sws) {
            assertNotEquals("Lỗi thẻ", CardStatusException.describe(sw));
            assertEquals(-1, new CardStatusException(sw, "X").pinTriesRemaining());
        }
        assertEquals("Lỗi thẻ", CardStatusException.describe(0x6F00));
    }

    @Test
    void wrongPinStatusCarriesTheRemainingTries() {
        for (int left = 0; left <= 5; left++) {
            CardStatusException e = new CardStatusException(0x63C0 | left, "VERIFY_PIN");
            assertEquals(left, e.pinTriesRemaining());
            assertTrue(e.userMessage().contains("còn " + left + " lần"));
        }
    }

    @Test
    void walletCapIsTenMillion() {
        assertEquals(10_000_000L, CardConstants.MAX_BALANCE);
        assertArrayEquals(CardCodec.unhex("F04255534341524401"), CardCodec.unhex(CardConstants.AID_HEX));
    }
}
