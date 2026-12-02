package com.buscard.applet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardCodec;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.RouteMode;
import com.buscard.common.CardIds;
import com.buscard.common.CardStatusException;
import com.buscard.common.IssuerAuthority;
import com.buscard.common.PassengerProfile;
import com.buscard.common.RsaKeys;
import com.buscard.common.TxRecord;
import com.licel.jcardsim.smartcardio.CardSimulator;
import com.licel.jcardsim.utils.AIDUtil;
import java.security.KeyPair;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.time.LocalDate;
import java.time.LocalDateTime;
import javacard.framework.AID;
import javax.smartcardio.CommandAPDU;
import javax.smartcardio.ResponseAPDU;
import org.junit.jupiter.api.function.Executable;

/** One simulated card plus raw-APDU helpers, so tests can send commands the normal client would refuse to build. */
final class CardFixture {

    static final AID APPLET_AID = AIDUtil.create(CardConstants.AID_HEX);
    static final KeyPair ISSUER_KEYS = RsaKeys.generate1024();
    static final IssuerAuthority ISSUER = IssuerAuthority.withKey(ISSUER_KEYS.getPrivate());
    static final String CARD_ID = "BC2026000001";
    static final String PIN = "123456";
    static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 21, 7, 30);
    static final LocalDate TODAY = NOW.toLocalDate();
    static final LocalDate CARD_EXPIRY = LocalDate.of(2030, 12, 31);
    static final int FLAT_ROUTE = 32;
    static final int DISTANCE_ROUTE = 86;

    /** jcardsim's APDU buffer holds 260 bytes, so a short case-4 command carries at most 254 data bytes. */
    static final int MAX_DATA = 254;

    final CardSimulator sim;
    final BusCardClient client;
    final String cardId;
    PublicKey cardKey;

    private CardFixture(String cardId) {
        this.cardId = cardId;
        sim = new CardSimulator();
        sim.installApplet(APPLET_AID, BusCardApplet.class);
        client = new BusCardClient(sim::transmitCommand);
        client.select();
    }

    // ------------------------------------------------------------------ cards in a given lifecycle state

    static CardFixture installed() {
        return new CardFixture(CARD_ID);
    }

    static CardFixture personalized(String cardId, LocalDate expiry) {
        CardFixture f = new CardFixture(cardId);
        f.cardKey = f.client.personalize(cardId, expiry, Category.NORMAL, (RSAPublicKey) ISSUER_KEYS.getPublic(), PIN);
        return f;
    }

    static CardFixture personalized() {
        return personalized(CARD_ID, CARD_EXPIRY);
    }

    static CardFixture active(String cardId, LocalDate expiry) {
        CardFixture f = personalized(cardId, expiry);
        f.client.activate(ISSUER);
        return f;
    }

    static CardFixture active() {
        return active(CARD_ID, CARD_EXPIRY);
    }

    static CardFixture activeWithBalance(long balance) {
        CardFixture f = active();
        f.topUp(balance);
        return f;
    }

    // ------------------------------------------------------------------ business shortcuts

    /** Tops up in its own PIN session and ends that session. */
    TxRecord topUp(long amount) {
        client.verifyPin(PIN);
        TxRecord tx = client.topUp(ISSUER, amount, NOW);
        client.select();
        return tx;
    }

    TxRecord tapFlat(int route, long fare, LocalDateTime at) {
        return client.tapIn(route, 1, at, fare, 0, RouteMode.FLAT);
    }

    TxRecord tapDistance(int route, long minimumBalance, LocalDateTime at) {
        return client.tapIn(route, 1, at, minimumBalance, 0, RouteMode.DISTANCE);
    }

    void blockPin() {
        for (int i = 0; i < CardConstants.PIN_TRY_LIMIT; i++) {
            assertThrows(CardStatusException.class, () -> client.verifyPin("0000"));
        }
        assertEquals(CardState.LOCKED, client.getInfo().state());
    }

    static PassengerProfile profile() {
        return new PassengerProfile("Trần Thị Bình", LocalDate.of(1950, 1, 2), "0987654321", Category.ELDERLY);
    }

    // ------------------------------------------------------------------ raw APDUs

    ResponseAPDU raw(int cla, int ins, int p1, int p2, byte[] data) {
        return sim.transmitCommand(data.length == 0
                ? new CommandAPDU(cla, ins, p1, p2, 256)
                : new CommandAPDU(cla, ins, p1, p2, data, 256));
    }

    ResponseAPDU raw(int ins, byte[] data) {
        return raw(CardConstants.CLA, ins, 0, 0, data);
    }

    int sw(int ins, byte[] data) {
        return raw(ins, data).getSW();
    }

    byte[] challenge() {
        ResponseAPDU r = raw(CardConstants.INS_GET_CHALLENGE, new byte[0]);
        assertEquals(CardConstants.SW_OK, r.getSW());
        return r.getData();
    }

    byte[] issuerSignature(byte[] challenge, int ins, byte[] payload) {
        return ISSUER.sign(challenge, CardIds.toBytes(cardId), ins, payload);
    }

    /** Fetches a challenge and returns payload || valid issuer signature. */
    byte[] signed(int ins, byte[] payload) {
        return CardCodec.concat(payload, issuerSignature(challenge(), ins, payload));
    }

    static byte[] topUpPayload(long amount) {
        return CardCodec.concat(CardCodec.amount(amount), CardCodec.dateTime(NOW));
    }

    static byte[] tapInData(int mode) {
        return CardCodec.concat(CardCodec.u16(FLAT_ROUTE), CardCodec.u16(1), CardCodec.dateTime(NOW),
                CardCodec.amount(7_000), CardCodec.amount(0), new byte[] {(byte) mode});
    }

    static byte[] tapOutData() {
        return CardCodec.concat(CardCodec.u16(DISTANCE_ROUTE), CardCodec.u16(2), CardCodec.dateTime(NOW),
                CardCodec.amount(7_000));
    }

    static byte[] buyPassData(int type, LocalDate expiry, long price) {
        return CardCodec.concat(new byte[] {(byte) type}, CardCodec.u16(FLAT_ROUTE), CardCodec.date(expiry),
                CardCodec.amount(price), CardCodec.dateTime(NOW));
    }

    static byte[] updateParamsPayload(int category, LocalDate expiry) {
        return CardCodec.concat(new byte[] {(byte) category}, CardCodec.date(expiry));
    }

    static byte[] unblockPayload(String pin) {
        return CardCodec.concat(new byte[] {(byte) pin.length()}, pin.getBytes());
    }

    static byte[] personalizeData(String id, LocalDate expiry, int category, byte[] pin) {
        RSAPublicKey key = (RSAPublicKey) ISSUER_KEYS.getPublic();
        byte[] exp = RsaKeys.exponent(key);
        return CardCodec.concat(CardIds.toBytes(id), CardCodec.date(expiry), new byte[] {(byte) category},
                RsaKeys.modulus(key), new byte[] {(byte) exp.length}, exp, new byte[] {(byte) pin.length}, pin);
    }

    // ------------------------------------------------------------------ observation

    /** Everything publicly observable: GET_INFO plus the last transaction record (the signed part). */
    byte[] snapshot() {
        byte[] info = raw(CardConstants.INS_GET_INFO, new byte[0]).getData();
        ResponseAPDU last = raw(CardConstants.INS_GET_LAST_TX, new byte[0]);
        byte[] record = last.getSW() == CardConstants.SW_OK ? last.getData() : new byte[0];
        return CardCodec.concat(info, record);
    }

    /** The action must be refused with {@code sw} and leave balance, counter, trip, pass, PIN and record untouched. */
    void assertRefusedUnchanged(int sw, Executable action) {
        byte[] before = snapshot();
        expectSw(sw, action);
        assertArrayEquals(before, snapshot(), "a refused command changed the card");
    }

    static CardStatusException expectSw(int sw, Executable action) {
        CardStatusException e = assertThrows(CardStatusException.class, action);
        assertEquals(hex(sw), hex(e.sw()), e.getMessage());
        return e;
    }

    static String hex(int sw) {
        return String.format("%04X", sw);
    }
}
