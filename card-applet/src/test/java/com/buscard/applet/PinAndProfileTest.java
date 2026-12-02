package com.buscard.applet;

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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.LockReason;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.PassengerProfile;
import com.licel.jcardsim.base.PersistentSimulatorRuntime;
import com.licel.jcardsim.smartcardio.CardSimulator;
import java.nio.file.Path;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Spec 2 (PIN) and spec 3 (encrypted passenger data). */
class PinAndProfileTest {

    private static final int SECURITY = CardConstants.SW_SECURITY_STATUS;
    private static final byte[] NONE = new byte[0];

    private CardFixture f;

    @BeforeEach
    void card() {
        f = CardFixture.active();
    }

    private int tries() {
        return f.client.getInfo().pinTriesRemaining();
    }

    private void wrongPin(int expectedLeft) {
        expectSw(0x63C0 | expectedLeft, () -> f.client.verifyPin("000000"));
        assertEquals(expectedLeft, tries());
    }

    // ------------------------------------------------------------------ retry counter

    @Test
    void theFifthWrongPinLocksTheCardAndTheFourthDoesNot() {
        for (int left = 4; left >= 1; left--) {
            wrongPin(left);
            assertEquals(CardState.ACTIVE, f.client.getInfo().state());
        }
        expectSw(CardConstants.SW_PIN_BLOCKED, () -> f.client.verifyPin("000000"));
        assertEquals(CardState.LOCKED, f.client.getInfo().state());
        assertEquals(LockReason.PIN, f.client.getInfo().lockReason());
        assertEquals(0, tries());
    }

    @Test
    void aCorrectPinAfterFourWrongOnesRestoresAllFiveTries() {
        for (int left = 4; left >= 1; left--) {
            wrongPin(left);
        }
        f.client.verifyPin(PIN);
        assertEquals(5, tries());
        wrongPin(4);
    }

    @Test
    void wrongTriesAccumulateAcrossReselectAndReset() {
        wrongPin(4);
        f.client.select();
        assertEquals(4, tries());
        wrongPin(3);
        f.sim.reset();
        f.client.select();
        assertEquals(3, tries());
        wrongPin(2);
        f.client.select();
        wrongPin(1);
        f.sim.reset();
        f.client.select();
        expectSw(CardConstants.SW_PIN_BLOCKED, () -> f.client.verifyPin("000000"));
        assertEquals(CardState.LOCKED, f.client.getInfo().state());
    }

    @Test
    void wrongTriesAndThePinLockSurviveARestartOfTheWholeSimulator(@TempDir Path dir) {
        BusCardClient c = boot(dir, true);
        c.personalize("BC2026000009", CardFixture.CARD_EXPIRY, Category.NORMAL,
                (RSAPublicKey) CardFixture.ISSUER_KEYS.getPublic(), PIN);
        c.activate(ISSUER);
        for (int i = 0; i < 4; i++) {
            assertThrows(RuntimeException.class, () -> c.verifyPin("000000"));
        }
        running.reset();
        BusCardClient second = boot(dir, false);
        assertEquals(1, second.getInfo().pinTriesRemaining());
        expectSw(CardConstants.SW_PIN_BLOCKED, () -> second.verifyPin("000000"));
        running.reset();
        BusCardClient third = boot(dir, false);
        assertEquals(CardState.LOCKED, third.getInfo().state());
        expectSw(CardConstants.SW_PIN_BLOCKED, () -> third.verifyPin(PIN));
    }

    private CardSimulator running;

    private BusCardClient boot(Path dir, boolean install) {
        System.setProperty(PersistentSimulatorRuntime.PERSISTENT_BASE_DIR, dir.toString());
        running = new CardSimulator(new PersistentSimulatorRuntime());
        if (install) {
            running.installApplet(CardFixture.APPLET_AID, BusCardApplet.class);
        } else {
            running.loadApplet(CardFixture.APPLET_AID, BusCardApplet.class);
        }
        BusCardClient c = new BusCardClient(running::transmitCommand);
        c.select();
        return c;
    }

    @Test
    void refusedSensitiveCommandsDoNotConsumeTries() {
        for (int i = 0; i < 10; i++) {
            expectSw(SECURITY, f.client::readProfile);
        }
        assertEquals(5, tries());
    }

    @Test
    void aWrongPinEndsAnOpenSession() {
        f.client.verifyPin(PIN);
        f.client.updateProfile(CardFixture.profile());
        wrongPin(4);
        expectSw(SECURITY, f.client::readProfile);
        expectSw(SECURITY, () -> f.client.changePin("9999"));
    }

    @Test
    void pinPrefixesAndExtensionsAreWrong() {
        for (String pin : new String[] {"12345", "1234567", "12345678", "654321", "1234"}) {
            assertEquals(0x63C0, sw(pin) & 0xFFF0, pin);
            expectSw(SECURITY, f.client::readProfile);
            f.client.verifyPin(PIN);
            f.client.select();
        }
    }

    private int sw(String pin) {
        return f.sw(CardConstants.INS_VERIFY_PIN, pin.getBytes());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 3, 9, 16, 64, CardFixture.MAX_DATA})
    void pinsOfImpossibleLengthNeverOpenASession(int len) {
        byte[] data = new byte[len];
        System.arraycopy(PIN.getBytes(), 0, data, 0, Math.min(len, PIN.length()));
        assertNotEquals(hex(CardConstants.SW_OK), hex(f.sw(CardConstants.INS_VERIFY_PIN, data)));
        expectSw(SECURITY, f.client::readProfile);
        assertTrue(tries() <= 5 && tries() >= 4, "tries " + tries());
    }

    // ------------------------------------------------------------------ session

    @Test
    void reselectAndResetEndThePinSession() {
        f.client.verifyPin(PIN);
        f.client.readProfile();
        f.client.select();
        expectSw(SECURITY, f.client::readProfile);
        f.client.verifyPin(PIN);
        f.sim.reset();
        f.client.select();
        expectSw(SECURITY, f.client::readProfile);
        byte[] topUp = f.signed(CardConstants.INS_TOP_UP, CardFixture.topUpPayload(1_000));
        assertEquals(hex(SECURITY), hex(f.sw(CardConstants.INS_TOP_UP, topUp)));
    }

    @Test
    void tapsWorkWithNoPinSessionAndAfterFourWrongPins() {
        f.topUp(50_000);
        for (int left = 4; left >= 1; left--) {
            wrongPin(left);
        }
        assertEquals(7_000, f.tapFlat(CardFixture.FLAT_ROUTE, 7_000, NOW).amount());
        f.tapDistance(CardFixture.DISTANCE_ROUTE, 5_000, NOW);
        f.client.tapOut(CardFixture.DISTANCE_ROUTE, 5, NOW, 8_000);
        assertEquals(1, tries(), "a tap must not refund PIN tries");
    }

    // ------------------------------------------------------------------ change PIN

    @ParameterizedTest
    @ValueSource(strings = {"4321", "87654321", "123456"})
    void changePinAcceptsBoundaryLengthsAndKeepsTheData(String newPin) {
        byte[] photo = randomBytes(1_000);
        f.client.verifyPin(PIN);
        f.client.updateProfile(CardFixture.profile());
        f.client.writePhoto(photo);
        f.client.changePin(newPin);
        assertEquals(CardFixture.profile(), f.client.readProfile(), "same session");

        f.client.select();
        if (!newPin.equals(PIN)) {
            assertEquals("63C4", hex(sw(PIN)));
        }
        f.client.verifyPin(newPin);
        assertEquals(5, tries());
        assertEquals(CardFixture.profile(), f.client.readProfile());
        assertArrayEquals(photo, f.client.readPhoto(f.client.getInfo().photoLength()));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 3, 9, 16, CardFixture.MAX_DATA})
    void changePinRefusesOtherLengthsAndKeepsTheOldPin(int len) {
        f.client.verifyPin(PIN);
        f.client.updateProfile(CardFixture.profile());
        byte[] data = new byte[len];
        Arrays.fill(data, (byte) '7');
        assertNotEquals(hex(CardConstants.SW_OK), hex(f.sw(CardConstants.INS_CHANGE_PIN, data)));
        f.client.select();
        f.client.verifyPin(PIN);
        assertEquals(CardFixture.profile(), f.client.readProfile());
    }

    @Test
    void changePinTwiceInOneSessionThenOnlyTheLastPinWorks() {
        f.client.verifyPin(PIN);
        f.client.updateProfile(CardFixture.profile());
        f.client.changePin("1111");
        f.client.changePin("22222222");
        f.client.select();
        assertEquals("63C4", hex(sw(PIN)));
        assertEquals("63C3", hex(sw("1111")));
        f.client.verifyPin("22222222");
        assertEquals(CardFixture.profile(), f.client.readProfile());
    }

    // ------------------------------------------------------------------ unblock

    @Test
    void unblockRestoresTriesAndWipesProfileAndPhoto() {
        f.topUp(30_000);
        f.client.verifyPin(PIN);
        f.client.updateProfile(CardFixture.profile());
        f.client.writePhoto(randomBytes(500));
        f.client.select();
        f.blockPin();

        f.client.unblockPin(ISSUER, "2468");
        assertEquals(5, tries());
        assertEquals(CardState.ACTIVE, f.client.getInfo().state());
        assertEquals(LockReason.NONE, f.client.getInfo().lockReason());
        assertEquals(0, f.client.getInfo().photoLength());
        assertEquals(30_000, f.client.getInfo().balance());
        assertEquals(1, f.client.getInfo().txCounter());
        assertEquals("63C4", hex(sw(PIN)), "the old PIN is dead");
        f.client.verifyPin("2468");
        assertNull(f.client.readProfile());
        assertEquals("6A83", hex(f.sw(CardConstants.INS_READ_PHOTO, NONE)));
        f.client.updateProfile(CardFixture.profile());
        assertEquals(CardFixture.profile(), f.client.readProfile());
    }

    @Test
    void unblockEndsThePinSessionOfTheOldHolder() {
        f.client.verifyPin(PIN);
        f.client.unblockPin(ISSUER, "2468");
        expectSw(SECURITY, f.client::readProfile);
    }

    @Test
    void unblockNeedsAValidIssuerSignature() {
        f.blockPin();
        byte[] payload = CardFixture.unblockPayload("2468");
        f.challenge();
        assertEquals(hex(CardConstants.SW_ISSUER_AUTH_FAILED),
                hex(f.sw(CardConstants.INS_UNBLOCK_PIN, Arrays.copyOf(payload, payload.length + 128))));
        assertEquals(CardState.LOCKED, f.client.getInfo().state());
        assertEquals(0, tries());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 3, 9, 100})
    void unblockRefusesPinsOfOtherLengths(int len) {
        f.client.verifyPin(PIN);
        f.client.updateProfile(CardFixture.profile());
        f.blockPin();
        byte[] payload = new byte[len + 1];
        Arrays.fill(payload, (byte) '5');
        payload[0] = (byte) len;
        byte[] cmd = f.signed(CardConstants.INS_UNBLOCK_PIN, payload);
        byte[] before = f.snapshot();
        assertEquals("6A80", hex(f.sw(CardConstants.INS_UNBLOCK_PIN, cmd)));
        assertArrayEquals(before, f.snapshot());
    }

    // ------------------------------------------------------------------ profile

    @ParameterizedTest
    @ValueSource(ints = {1, 15, 16, 17, 191, 192})
    void profileBlobsUpTo192BytesComeBackExactly(int len) {
        byte[] blob = randomBytes(len);
        f.client.verifyPin(PIN);
        assertEquals(CardConstants.SW_OK, f.sw(CardConstants.INS_UPDATE_PROFILE, blob));
        f.client.select();
        f.client.verifyPin(PIN);
        assertArrayEquals(blob, f.raw(CardConstants.INS_READ_PROFILE, NONE).getData());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 193, 208, CardFixture.MAX_DATA})
    void otherProfileLengthsAreRefusedAndTheOldProfileStays(int len) {
        f.client.verifyPin(PIN);
        f.client.updateProfile(CardFixture.profile());
        assertEquals("6700", hex(f.sw(CardConstants.INS_UPDATE_PROFILE, new byte[len])));
        assertEquals(CardFixture.profile(), f.client.readProfile());
    }

    @Test
    void aShorterProfileLeavesNoTailOfTheLongerOne() {
        f.client.verifyPin(PIN);
        f.sw(CardConstants.INS_UPDATE_PROFILE, randomBytes(192));
        byte[] shorter = randomBytes(20);
        f.sw(CardConstants.INS_UPDATE_PROFILE, shorter);
        assertArrayEquals(shorter, f.raw(CardConstants.INS_READ_PROFILE, NONE).getData());
    }

    @Test
    void aCardWithoutProfileReturnsNone() {
        f.client.verifyPin(PIN);
        assertNull(f.client.readProfile());
        assertNull(f.client.readPhoto(f.client.getInfo().photoLength()));
    }

    @Test
    void theLongestAllowedVietnameseProfileRoundTrips() {
        // name(2+n) + dob(6) + phone(12) + category(3) = 192
        PassengerProfile p = new PassengerProfile("ễ".repeat(56) + "x", TODAY, "0912345678", Category.DISABLED);
        assertEquals(192, p.encode().length);
        f.client.verifyPin(PIN);
        f.client.updateProfile(p);
        assertEquals(p, f.client.readProfile());
    }

    @Test
    void profileAndPhotoBytesNeverAppearInAnyUnauthenticatedResponse() {
        byte[] marker = "HANH-KHACH-BI-MAT".getBytes();
        f.client.verifyPin(PIN);
        f.sw(CardConstants.INS_UPDATE_PROFILE, marker);
        f.client.writePhoto(marker);
        f.client.select();
        for (int ins = 0; ins <= 0xFF; ins++) {
            for (byte[] data : new byte[][] {NONE, new byte[16], new byte[19]}) {
                if (ins == CardConstants.INS_VERIFY_PIN || ins == CardConstants.INS_GET_CHALLENGE) {
                    continue;
                }
                assertFalse(CardInternals.contains(f.raw(ins, data).getData(), marker), "INS " + hex(ins));
            }
        }
    }

    // ------------------------------------------------------------------ photo

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 13, 14, 15, 222, 223, 446, 8_192, 8_285, 8_286})
    void photosUpToTheMaximumRoundTrip(int len) {
        byte[] photo = randomBytes(len);
        f.client.verifyPin(PIN);
        f.client.writePhoto(photo);
        f.client.select();
        f.client.verifyPin(PIN);
        assertArrayEquals(photo, f.client.readPhoto(f.client.getInfo().photoLength()));
    }

    @Test
    void aPhotoOneByteTooLargeIsRefusedBeforeTouchingTheCard() {
        byte[] photo = randomBytes(100);
        f.client.verifyPin(PIN);
        f.client.writePhoto(photo);
        assertThrows(IllegalArgumentException.class, () -> f.client.writePhoto(new byte[8_287]));
        assertArrayEquals(photo, f.client.readPhoto(f.client.getInfo().photoLength()));
    }

    @Test
    void photoChunksOutsideTheAreaAreRefused() {
        f.client.verifyPin(PIN);
        f.client.writePhoto(randomBytes(8_286));
        for (int index : new int[] {37, 38, 255, 256, 0x7FFF, 0x8000, 0xFFFF}) {
            assertEquals("6A86", hex(f.raw(0x80, CardConstants.INS_WRITE_PHOTO, index >> 8, index & 0xFF,
                    new byte[224]).getSW()), "write " + index);
            assertEquals("6A86", hex(f.raw(0x80, CardConstants.INS_READ_PHOTO, index >> 8, index & 0xFF,
                    NONE).getSW()), "read " + index);
        }
        assertEquals(8_288, f.client.getInfo().photoLength());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 15, 17, 223, 225, 240, CardFixture.MAX_DATA})
    void photoChunksMustBeWholeBlocksUpTo224Bytes(int len) {
        f.client.verifyPin(PIN);
        assertEquals("6700", hex(f.sw(CardConstants.INS_WRITE_PHOTO, new byte[len])));
        assertEquals(0, f.client.getInfo().photoLength());
    }

    @Test
    void photoChunksMustBeSequential() {
        f.client.verifyPin(PIN);
        assertEquals("6A86", hex(chunk(1)), "no chunk 0 yet");
        assertEquals("9000", hex(chunk(0)));
        assertEquals("6A86", hex(chunk(2)), "gap");
        assertEquals("9000", hex(chunk(1)));
        assertEquals("6A86", hex(chunk(1)), "repeat");
        assertEquals(448, f.client.getInfo().photoLength());
        assertEquals("6A83", hex(f.raw(0x80, CardConstants.INS_READ_PHOTO, 0, 2, NONE).getSW()));
    }

    private int chunk(int index) {
        return f.raw(0x80, CardConstants.INS_WRITE_PHOTO, 0, index, new byte[224]).getSW();
    }

    /** Card removed after {@code chunks} chunks of a photo write. */
    private void interruptedPhotoWrite(byte[] image, int chunks) {
        int[] sent = {0};
        BusCardClient unplugged = new BusCardClient(cmd -> {
            if (cmd.getINS() == CardConstants.INS_WRITE_PHOTO && sent[0]++ == chunks) {
                throw new IllegalStateException("card removed");
            }
            return f.sim.transmitCommand(cmd);
        });
        assertThrows(IllegalStateException.class, () -> unplugged.writePhoto(image));
        f.sim.reset();
        f.client.select();
    }

    @Test
    void anInterruptedPhotoWriteIsNotReadBackAsACompleteImage() {
        f.client.verifyPin(PIN);
        byte[] image = randomBytes(2_000);
        interruptedPhotoWrite(image, 3);
        f.client.verifyPin(PIN);
        byte[] back;
        try {
            back = f.client.readPhoto(f.client.getInfo().photoLength());
        } catch (RuntimeException detected) {
            return; // reporting the damage is fine
        }
        assertNull(back, "a truncated photo came back as a full-size image padded with zeros");
    }

    @Test
    void anInterruptedPhotoWriteHarmsNothingElseAndCanBeRepeated() {
        f.topUp(20_000);
        f.client.verifyPin(PIN);
        f.client.updateProfile(CardFixture.profile());
        byte[] image = randomBytes(2_000);
        interruptedPhotoWrite(image, 3);
        assertEquals(20_000, f.client.getInfo().balance());
        f.client.verifyPin(PIN);
        assertEquals(CardFixture.profile(), f.client.readProfile());
        f.client.writePhoto(image);
        assertArrayEquals(image, f.client.readPhoto(f.client.getInfo().photoLength()));
    }

    @Test
    void aSmallerPhotoReplacesALargerOneCompletely() {
        f.client.verifyPin(PIN);
        f.client.writePhoto(randomBytes(3_000));
        byte[] small = randomBytes(10);
        f.client.writePhoto(small);
        assertEquals(16, f.client.getInfo().photoLength());
        assertArrayEquals(small, f.client.readPhoto(16));
        assertEquals("6A83", hex(f.raw(0x80, CardConstants.INS_READ_PHOTO, 0, 1, NONE).getSW()));
    }

    // ------------------------------------------------------------------ encryption at rest

    @Test
    void nothingPersistentHoldsPlaintextOrThePin() throws Exception {
        byte[] name = "NGUYEN VAN AN BI MAT".getBytes();
        byte[] photo = "ANH-THE-HANH-KHACH-0123456789ABCDEF-ANH-THE-HANH-KHACH".getBytes();
        CardInternals card = CardInternals.active();
        card.f.client.verifyPin(PIN);
        card.f.sw(CardConstants.INS_UPDATE_PROFILE, name);
        card.f.client.writePhoto(photo);
        card.f.client.select();
        for (byte[] area : card.byteArrays()) {
            assertFalse(CardInternals.contains(area, name), "profile in clear");
            assertFalse(CardInternals.contains(area, Arrays.copyOfRange(photo, 8, 24)), "photo in clear");
            assertFalse(CardInternals.contains(area, PIN.getBytes()), "PIN in clear");
        }
    }

    @Test
    void rewritingTheSameDataYieldsDifferentCiphertext() throws Exception {
        byte[] blob = randomBytes(64);
        CardInternals card = CardInternals.active();
        card.f.client.verifyPin(PIN);
        card.f.sw(CardConstants.INS_UPDATE_PROFILE, blob);
        card.f.client.writePhoto(blob);
        byte[] profile1 = card.field("profileCt").clone();
        byte[] photo1 = card.field("photoCt").clone();
        card.f.sw(CardConstants.INS_UPDATE_PROFILE, blob);
        card.f.client.writePhoto(blob);
        assertFalse(Arrays.equals(profile1, card.field("profileCt")), "profile IV reused");
        assertFalse(Arrays.equals(photo1, card.field("photoCt")), "photo IV reused");
    }

    @Test
    void identicalPhotoChunksDoNotEncryptAlike() throws Exception {
        CardInternals card = CardInternals.active();
        card.f.client.verifyPin(PIN);
        card.f.raw(0x80, CardConstants.INS_WRITE_PHOTO, 0, 0, new byte[224]);
        card.f.raw(0x80, CardConstants.INS_WRITE_PHOTO, 0, 1, new byte[224]);
        byte[] ct = card.field("photoCt");
        assertFalse(Arrays.equals(Arrays.copyOfRange(ct, 0, 224), Arrays.copyOfRange(ct, 224, 448)));
    }

    @Test
    void theDataKeyIsWrappedUnderThePinAndRewrappedOnChange() throws Exception {
        CardInternals card = CardInternals.active();
        byte[] wrapped1 = card.field("wrappedDek").clone();
        byte[] salt1 = card.field("pinSalt").clone();
        byte[] dek = CardInternals.unwrap(PIN, salt1, wrapped1);
        card.f.client.verifyPin(PIN);
        card.f.client.changePin("8888");
        assertFalse(Arrays.equals(salt1, card.field("pinSalt")), "salt must be renewed");
        // README: KEK = SHA-256(PIN || salt)[0..16]; changing the PIN only re-wraps the same DEK.
        assertArrayEquals(dek, CardInternals.unwrap("8888", card.field("pinSalt"), card.field("wrappedDek")));
        card.f.client.unblockPin(ISSUER, "8888");
        assertFalse(Arrays.equals(dek,
                CardInternals.unwrap("8888", card.field("pinSalt"), card.field("wrappedDek"))), "new DEK on reset");
    }

    @Test
    void twoCardsWithTheSamePinHaveDifferentKeysAndSalts() throws Exception {
        CardInternals a = CardInternals.active();
        CardInternals b = CardInternals.active();
        assertFalse(Arrays.equals(a.field("pinSalt"), b.field("pinSalt")));
        assertFalse(Arrays.equals(CardInternals.unwrap(PIN, a.field("pinSalt"), a.field("wrappedDek")),
                CardInternals.unwrap(PIN, b.field("pinSalt"), b.field("wrappedDek"))));
    }

    @Test
    void buyingAPassNeedsThePinInEverySession() {
        f.topUp(100_000);
        expectSw(SECURITY, () -> f.client.buyPass(ISSUER, PassType.INTERLINE, 0, TODAY.plusDays(30), 10_000, NOW));
        f.client.verifyPin(PIN);
        f.client.buyPass(ISSUER, PassType.INTERLINE, 0, TODAY.plusDays(30), 10_000, NOW);
        f.client.select();
        expectSw(SECURITY, () -> f.client.buyPass(ISSUER, PassType.INTERLINE, 0, TODAY.plusDays(60), 10_000, NOW));
    }

    private static byte[] randomBytes(int len) {
        byte[] b = new byte[len];
        new Random(len).nextBytes(b);
        return b;
    }
}
