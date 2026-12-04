package com.buscard.applet;

import static com.buscard.applet.CardFixture.DISTANCE_ROUTE;
import static com.buscard.applet.CardFixture.FLAT_ROUTE;
import static com.buscard.applet.CardFixture.ISSUER;
import static com.buscard.applet.CardFixture.NOW;
import static com.buscard.applet.CardFixture.PIN;
import static com.buscard.applet.CardFixture.TODAY;
import static com.buscard.applet.CardFixture.hex;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.CardCodec;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardConstants.TxType;
import com.buscard.common.CardIds;
import com.buscard.common.CardInfo;
import com.buscard.common.CardStatusException;
import com.buscard.common.RsaKeys;
import com.buscard.common.TxRecord;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.smartcardio.ResponseAPDU;
import org.junit.jupiter.api.Test;

/** Đặc tả 8: khóa RSA riêng của thẻ, chuỗi thử thách chống sao chép và bản ghi giao dịch có chữ ký. */
class SignatureAndKeyTest {

    private static final byte[] NONE = new byte[0];

    /** Mỗi loại giao dịch một lần, theo thứ tự. */
    private static List<TxRecord> fullDay(CardFixture f) {
        List<TxRecord> txs = new ArrayList<>();
        f.client.verifyPin(PIN);
        txs.add(f.client.topUp(ISSUER, 300_000, NOW));
        txs.add(f.tapFlat(FLAT_ROUTE, 7_000, NOW));
        txs.add(f.tapDistance(DISTANCE_ROUTE, 5_000, NOW.plusMinutes(1)));
        txs.add(f.client.tapOut(DISTANCE_ROUTE, 9, NOW.plusMinutes(30), 12_000));
        txs.add(f.client.buyPass(ISSUER, PassType.SINGLE_ROUTE, FLAT_ROUTE, TODAY.plusDays(30), 200_000, NOW.plusMinutes(31)));
        txs.add(f.tapFlat(FLAT_ROUTE, 7_000, NOW.plusMinutes(32)));
        return txs;
    }

    // ------------------------------------------------------------------ bản ghi

    @Test
    void everyRecordVerifiesAndChainsCounterAndBalance() {
        CardFixture f = CardFixture.active();
        List<TxRecord> txs = fullDay(f);
        long counter = 0;
        long balance = 0;
        for (TxRecord tx : txs) {
            assertTrue(tx.verify(f.cardKey), tx.type().name());
            assertEquals(f.cardId, tx.cardId());
            assertEquals(++counter, tx.counter());
            balance += tx.type() == TxType.TOP_UP ? tx.amount() : -tx.amount();
            assertEquals(balance, tx.balanceAfter(), "record " + counter);
        }
        assertEquals(counter, f.client.getInfo().txCounter());
        assertEquals(balance, f.client.getInfo().balance());
        assertEquals(81_000, balance);
    }

    @Test
    void getLastTxReturnsTheVeryRecordOfEveryTransaction() {
        CardFixture f = CardFixture.active();
        f.client.verifyPin(PIN);
        assertLast(f, f.client.topUp(ISSUER, 300_000, NOW));
        assertLast(f, f.tapFlat(FLAT_ROUTE, 7_000, NOW));
        assertLast(f, f.tapDistance(DISTANCE_ROUTE, 5_000, NOW));
        assertLast(f, f.client.tapOut(DISTANCE_ROUTE, 9, NOW, 12_000));
        TxRecord pass = f.client.buyPass(ISSUER, PassType.INTERLINE, 0, TODAY.plusDays(30), 200_000, NOW);
        assertLast(f, pass);

        // Không đổi khi bị từ chối, chọn lại applet, reset và khóa thẻ.
        assertThrows(CardStatusException.class, () -> f.client.tapOut(DISTANCE_ROUTE, 9, NOW, 1));
        assertThrows(CardStatusException.class, () -> f.client.topUp(ISSUER, 0, NOW));
        assertLast(f, pass);
        f.sim.reset();
        f.client.select();
        assertLast(f, pass);
        f.client.setStatus(ISSUER, CardState.LOCKED);
        assertLast(f, pass);
    }

    private static void assertLast(CardFixture f, TxRecord tx) {
        TxRecord last = f.client.getLastTx();
        assertArrayEquals(tx.raw(), last.raw());
        assertTrue(last.verify(f.cardKey));
        assertEquals(tx.counter(), f.client.getInfo().txCounter(), "reading the record is not a transaction");
    }

    @Test
    void rawRecordFollowsTheDocumentedLayout() {
        CardFixture f = CardFixture.activeWithBalance(20_000);
        TxRecord tx = f.client.tapIn(0x1234, 0x5678, NOW, 7_000, 0, CardConstants.RouteMode.FLAT);
        byte[] expected = CardCodec.concat(CardIds.toBytes(f.cardId), CardCodec.amount(2),
                new byte[] {(byte) TxType.TAP_IN.code}, CardCodec.amount(7_000), CardCodec.amount(13_000),
                CardCodec.u16(0x1234), CardCodec.u16(0x5678), CardCodec.dateTime(NOW), new byte[] {0});
        assertArrayEquals(expected, tx.raw());
    }

    @Test
    void everyChangedByteOfRecordOrSignatureFailsVerification() {
        CardFixture f = CardFixture.activeWithBalance(20_000);
        TxRecord tx = f.tapFlat(FLAT_ROUTE, 7_000, NOW);
        assertTrue(RsaKeys.verify(f.cardKey, tx.signature(), tx.raw()));
        for (int i = 0; i < tx.raw().length; i++) {
            byte[] raw = tx.raw().clone();
            raw[i] ^= 0x01;
            assertFalse(RsaKeys.verify(f.cardKey, tx.signature(), raw), "record byte " + i);
        }
        for (int i = 0; i < tx.signature().length; i++) {
            byte[] sig = tx.signature().clone();
            sig[i] ^= 0x01;
            assertFalse(TxRecord.fromRaw(tx.raw(), sig).verify(f.cardKey), "signature byte " + i);
        }
        assertFalse(TxRecord.fromRaw(tx.raw(), new byte[128]).verify(f.cardKey));
        assertFalse(TxRecord.fromRaw(tx.raw(), NONE).verify(f.cardKey));
        assertFalse(TxRecord.fromRaw(tx.raw(), Arrays.copyOf(tx.signature(), 127)).verify(f.cardKey));
    }

    @Test
    void aRecordDoesNotVerifyUnderAnotherCardsKeyOrAnotherRecordsSignature() {
        CardFixture a = CardFixture.activeWithBalance(20_000);
        CardFixture b = CardFixture.activeWithBalance(20_000);
        TxRecord first = a.tapFlat(FLAT_ROUTE, 7_000, NOW);
        TxRecord second = a.tapFlat(FLAT_ROUTE, 7_000, NOW);
        assertFalse(first.verify(b.cardKey));
        assertFalse(TxRecord.fromRaw(first.raw(), second.signature()).verify(a.cardKey));
        assertFalse(Arrays.equals(first.raw(), second.raw()), "equal rides still differ by counter");
    }

    @Test
    void refusedCommandsDoNotConsumeCounterValues() {
        CardFixture f = CardFixture.activeWithBalance(5_000);
        for (int i = 0; i < 5; i++) {
            assertThrows(CardStatusException.class, () -> f.tapFlat(FLAT_ROUTE, 7_000, NOW));
            assertThrows(CardStatusException.class, () -> f.client.tapOut(DISTANCE_ROUTE, 1, NOW, 0));
            assertThrows(CardStatusException.class, () -> f.client.topUp(ISSUER, 1_000, NOW));
        }
        assertEquals(2, f.tapFlat(FLAT_ROUTE, 5_000, NOW).counter());
    }

    @Test
    void theCounterCarriesPastOneByte() {
        CardFixture f = CardFixture.activeWithBalance(1_000_000);
        long last = 1;
        for (int i = 0; i < 300; i++) {
            TxRecord tx = f.tapFlat(FLAT_ROUTE, 1_000, NOW);
            assertEquals(++last, tx.counter());
        }
        assertEquals(301, f.client.getInfo().txCounter());
        assertEquals(700_000, f.client.getInfo().balance());
    }

    @Test
    void aPassPurchaseIsNeitherAPassRideNorAPenalty() {
        CardFixture f = CardFixture.activeWithBalance(300_000);
        f.client.verifyPin(PIN);
        TxRecord single = f.client.buyPass(ISSUER, PassType.SINGLE_ROUTE, FLAT_ROUTE, TODAY.plusDays(30), 100_000, NOW);
        TxRecord interline = f.client.buyPass(ISSUER, PassType.INTERLINE, 0, TODAY.plusDays(30), 100_000, NOW);
        assertFalse(single.passUsed(), "SINGLE_ROUTE purchase read as a pass ride");
        assertFalse(interline.penaltyApplied(), "INTERLINE purchase read as a penalty");
    }

    // ------------------------------------------------------------------ khóa RSA

    @Test
    void everyCardGeneratesItsOwn1024BitKey() {
        Set<PublicKey> keys = new HashSet<>();
        for (int i = 0; i < 8; i++) {
            RSAPublicKey key = (RSAPublicKey) CardFixture.active().cardKey;
            assertEquals(1024, key.getModulus().bitLength());
            assertEquals(65537, key.getPublicExponent().intValueExact());
            keys.add(key);
        }
        assertEquals(8, keys.size());
    }

    @Test
    void theKeyNeverChangesAfterPersonalization() {
        CardFixture f = CardFixture.active();
        fullDay(f);
        f.client.changePin("8888");
        f.client.unblockPin(ISSUER, "9999");
        f.client.updateParams(ISSUER, CardConstants.Category.STUDENT, TODAY.plusYears(1));
        f.sim.reset();
        f.client.select();
        assertEquals(f.cardKey, f.client.getPublicKey());
        assertTrue(f.client.authenticate(f.cardKey, f.client.getInfo()));
    }

    @Test
    void aCloneWithTheSamePublicDataFailsAuthentication() {
        CardFixture real = CardFixture.activeWithBalance(20_000);
        CardFixture clone = CardFixture.activeWithBalance(20_000);
        assertArrayEquals(real.raw(CardConstants.INS_GET_INFO, NONE).getData(),
                clone.raw(CardConstants.INS_GET_INFO, NONE).getData(), "the clone copies all public data");
        assertTrue(real.client.authenticate(real.cardKey, real.client.getInfo()));
        assertFalse(clone.client.authenticate(real.cardKey, clone.client.getInfo()));
    }

    @Test
    void internalAuthBindsChallengeCardIdAndCounter() {
        CardFixture f = CardFixture.active();
        byte[] challenge = new byte[16];
        challenge[0] = 1;
        byte[] sig = f.raw(CardConstants.INS_INTERNAL_AUTH, challenge).getData();
        assertEquals(128, sig.length);
        byte[] id = CardIds.toBytes(f.cardId);
        assertTrue(RsaKeys.verify(f.cardKey, sig, challenge, id, CardCodec.amount(0)));
        assertFalse(RsaKeys.verify(f.cardKey, sig, new byte[16], id, CardCodec.amount(0)));
        assertFalse(RsaKeys.verify(f.cardKey, sig, challenge, CardIds.toBytes("BC2026000002"), CardCodec.amount(0)));
        assertFalse(RsaKeys.verify(f.cardKey, sig, challenge, id, CardCodec.amount(1)));

        f.topUp(1_000);
        byte[] later = f.raw(CardConstants.INS_INTERNAL_AUTH, challenge).getData();
        assertFalse(Arrays.equals(sig, later), "an old response must not be replayable after a transaction");
        assertTrue(RsaKeys.verify(f.cardKey, later, challenge, id, CardCodec.amount(1)));
    }

    @Test
    void aRecordedAuthenticationCannotBeReplayedToAReader() {
        CardFixture f = CardFixture.active();
        CardInfo info = f.client.getInfo();
        byte[] recorded = f.raw(CardConstants.INS_INTERNAL_AUTH, new byte[16]).getData();
        com.buscard.common.BusCardClient replayer = new com.buscard.common.BusCardClient(
                cmd -> new ResponseAPDU(CardCodec.concat(recorded, new byte[] {(byte) 0x90, 0x00})));
        assertFalse(replayer.authenticate(f.cardKey, info));
    }

    @Test
    void aReaderSendsADifferentChallengeEveryTime() {
        CardFixture f = CardFixture.active();
        CardInfo info = f.client.getInfo();
        Set<String> seen = new HashSet<>();
        com.buscard.common.BusCardClient reader = new com.buscard.common.BusCardClient(cmd -> {
            assertEquals(16, cmd.getNc());
            seen.add(CardCodec.hex(cmd.getData()));
            return f.sim.transmitCommand(cmd);
        });
        for (int i = 0; i < 20; i++) {
            assertTrue(reader.authenticate(f.cardKey, info));
        }
        assertEquals(20, seen.size());
    }

    @Test
    void cardChallengesNeverRepeatAcrossCommandsSessionsAndCards() {
        Set<String> seen = new HashSet<>();
        int n = 0;
        for (int c = 0; c < 3; c++) {
            CardFixture f = CardFixture.active();
            for (int i = 0; i < 100; i++, n++) {
                byte[] ch = f.challenge();
                assertEquals(16, ch.length);
                seen.add(CardCodec.hex(ch));
                if (i % 10 == 0) {
                    f.client.select();
                }
            }
        }
        assertEquals(n, seen.size());
    }

    @Test
    void theAuthenticationOracleCannotForgeATransactionRecord() {
        // challenge(20) || cardId(16) || counter(4) cũng dài 40 byte, giống bản ghi giao dịch. Kẻ tấn công
        // chọn 20 byte đầu (cardId, counter) và có được chữ ký thật của thẻ mà không cần PIN.
        CardFixture f = CardFixture.activeWithBalance(20_000);
        byte[] prefix = CardCodec.concat(CardIds.toBytes(f.cardId), CardCodec.amount(99));
        byte[] sig = f.raw(CardConstants.INS_INTERNAL_AUTH, prefix).getData();
        byte[] forged = CardCodec.concat(prefix, CardIds.toBytes(f.cardId), CardCodec.amount(1));
        assertEquals(TxRecord.LENGTH, forged.length);
        boolean accepted;
        try {
            accepted = TxRecord.fromRaw(forged, sig).verify(f.cardKey);
        } catch (IllegalArgumentException rejected) {
            accepted = false;
        }
        assertFalse(accepted);
    }

    // ------------------------------------------------------------------ khóa riêng nằm yên trong thẻ

    @Test
    void noApduReturnsPrivateKeyMaterial() throws Exception {
        CardInternals card = CardInternals.active();
        CardFixture f = card.f;
        fullDay(f);
        f.client.updateProfile(CardFixture.profile());
        f.client.writePhoto(new byte[300]);
        List<byte[]> secrets = new ArrayList<>();
        for (byte[] part : card.privateKeyParts()) {
            assertTrue(part.length >= 60, "got the real key parts");
            secrets.add(Arrays.copyOfRange(part, 8, 24));
            secrets.add(Arrays.copyOfRange(part, part.length - 16, part.length));
        }
        for (int pass = 0; pass < 2; pass++) {
            for (int ins = 0; ins <= 0xFF; ins++) {
                for (int p2 = 0; p2 < 3; p2++) {
                    for (int len : new int[] {0, 1, 14, 16, 17, 19, 32, 128, 138, 224}) {
                        ResponseAPDU r = f.raw(0x80, ins, 0, p2, new byte[len]);
                        for (byte[] secret : secrets) {
                            assertFalse(CardInternals.contains(r.getData(), secret), "INS " + hex(ins));
                        }
                    }
                }
            }
            f.client.select(); // lượt thứ hai: bất kể lượt đầu để thẻ ở trạng thái nào
        }
    }

    @Test
    void thePublicKeyResponseHoldsOnlyModulusAndExponent() {
        CardFixture f = CardFixture.active();
        RSAPublicKey key = (RSAPublicKey) f.cardKey;
        byte[] expected = CardCodec.concat(CardCodec.u16(128), RsaKeys.modulus(key), CardCodec.u16(3),
                new byte[] {1, 0, 1});
        assertArrayEquals(expected, f.raw(CardConstants.INS_GET_PUBLIC_KEY, NONE).getData());
    }

    @Test
    void responsesOfSignedCommandsAreOnlyRecordAndSignature() {
        CardFixture f = CardFixture.activeWithBalance(20_000);
        ResponseAPDU r = f.raw(CardConstants.INS_TAP_IN, CardFixture.tapInData(0));
        assertEquals(168, r.getData().length);
        assertNotEquals(0, r.getData()[40] | r.getData()[41] | r.getData()[42]);
    }
}
