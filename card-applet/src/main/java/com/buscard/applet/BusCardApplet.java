package com.buscard.applet;

import javacard.framework.APDU;
import javacard.framework.Applet;
import javacard.framework.ISO7816;
import javacard.framework.ISOException;
import javacard.framework.JCSystem;
import javacard.framework.OwnerPIN;
import javacard.framework.Util;
import javacard.security.AESKey;
import javacard.security.KeyBuilder;
import javacard.security.KeyPair;
import javacard.security.MessageDigest;
import javacard.security.RSAPublicKey;
import javacard.security.RandomData;
import javacard.security.Signature;
import javacardx.crypto.Cipher;

/**
 * Bus card applet.
 *
 * <p>Holds only the core card data: identity, status, wallet balance, monthly pass, current trip,
 * and an AES-encrypted passenger profile + photo. Detailed history lives in the backend.
 *
 * <p>Security model:
 * <ul>
 *   <li>Card RSA key pair is generated on-card at personalization; the private key never leaves.</li>
 *   <li>INTERNAL_AUTH signs a reader challenge to prove the card is genuine.</li>
 *   <li>Every balance-changing command returns a card-signed transaction record with a monotonic counter.</li>
 *   <li>Issuer-authorized commands (top-up, status change, PIN unblock...) must carry an RSA signature by the
 *       issuer (backend) over a fresh card challenge.</li>
 *   <li>Profile/photo are encrypted with a random DEK, wrapped by KEK = SHA-256(PIN || salt)[0..16].</li>
 * </ul>
 *
 * <p>This class owns all card state and dispatches each APDU to a command class:
 * <ul>
 *   <li>{@link IdentityCommands}: public info, card public key, INTERNAL_AUTH.</li>
 *   <li>{@link IssuerAuth}: card challenge and issuer signature checks.</li>
 *   <li>{@link LifecycleCommands}: personalize, activate, status and parameter changes.</li>
 *   <li>{@link PinCommands}: PIN verification, change, unblock and the data key.</li>
 *   <li>{@link ProfileCommands}: encrypted profile and photo.</li>
 *   <li>{@link WalletCommands}: top-up, monthly pass, signed transaction records.</li>
 *   <li>{@link TripCommands}: tap-in and tap-out.</li>
 * </ul>
 * The command classes are stateless: the fields stay here so that a persisted simulator image keeps its layout.
 *
 * <p>Only Java Card classic API is used (byte/short arithmetic, no allocation after install).
 * Constants live in {@link AppletConstants}.
 */
public class BusCardApplet extends Applet implements AppletConstants {

    // ---------------------------------------------------------------- persistent state
    byte state;
    byte lockReason;
    /** State the card had when it entered LOCKED (PERSONALIZED or ACTIVE); restored when the lock is lifted. */
    byte stateBeforeLock;
    final byte[] cardId;
    final byte[] cardExpiry;
    byte category;
    final byte[] balance;
    final byte[] maxBalance;
    final byte[] txCounter;

    byte passType;
    final byte[] passRoute;
    final byte[] passExpiry;

    byte onBoard;
    final byte[] tripRoute;
    final byte[] tripStation;
    final byte[] tripTime;

    final byte[] lastRecord;

    final OwnerPIN pin;
    final byte[] pinSalt;
    final byte[] wrappedDek;

    short profileLen;
    final byte[] profileIv;
    final byte[] profileCt;
    short photoLen;
    final byte[] photoIv;
    final byte[] photoCt;

    final KeyPair cardKeyPair;
    final RSAPublicKey issuerKey;

    // ---------------------------------------------------------------- crypto engines & RAM
    final AESKey kek;
    final AESKey dek;
    final Cipher aesEcb;
    final Cipher aesCbc;
    final MessageDigest sha256;
    final RandomData rng;
    final Signature cardSigner;
    final Signature issuerVerifier;

    final byte[] scratch;
    final byte[] challenge;
    /** [0] issuer challenge valid, [1] DEK unlocked. Cleared on deselect. */
    final boolean[] flags;

    protected BusCardApplet() {
        state = ST_INSTALLED;
        lockReason = LOCK_NONE;
        stateBeforeLock = ST_ACTIVE;
        cardId = new byte[CARD_ID_LEN];
        cardExpiry = new byte[DATE_LEN];
        balance = new byte[AMOUNT_LEN];
        // 10,000,000 VND wallet cap = 0x00989680
        maxBalance = new byte[] {(byte) 0x00, (byte) 0x98, (byte) 0x96, (byte) 0x80};
        txCounter = new byte[4];
        passRoute = new byte[2];
        passExpiry = new byte[DATE_LEN];
        tripRoute = new byte[2];
        tripStation = new byte[2];
        tripTime = new byte[DATETIME_LEN];
        lastRecord = new byte[REC_LEN];

        pin = new OwnerPIN(PIN_TRY_LIMIT, PIN_MAX);
        pinSalt = new byte[16];
        wrappedDek = new byte[16];
        profileIv = new byte[16];
        profileCt = new byte[PROFILE_MAX];
        photoIv = new byte[16];
        photoCt = new byte[PHOTO_MAX];

        cardKeyPair = new KeyPair(KeyPair.ALG_RSA_CRT, RSA_BITS);
        issuerKey = (RSAPublicKey) KeyBuilder.buildKey(KeyBuilder.TYPE_RSA_PUBLIC, RSA_BITS, false);

        kek = (AESKey) KeyBuilder.buildKey(KeyBuilder.TYPE_AES_TRANSIENT_DESELECT, KeyBuilder.LENGTH_AES_128, false);
        dek = (AESKey) KeyBuilder.buildKey(KeyBuilder.TYPE_AES_TRANSIENT_DESELECT, KeyBuilder.LENGTH_AES_128, false);
        aesEcb = Cipher.getInstance(Cipher.ALG_AES_BLOCK_128_ECB_NOPAD, false);
        aesCbc = Cipher.getInstance(Cipher.ALG_AES_BLOCK_128_CBC_NOPAD, false);
        sha256 = MessageDigest.getInstance(MessageDigest.ALG_SHA_256, false);
        rng = RandomData.getInstance(RandomData.ALG_SECURE_RANDOM);
        cardSigner = Signature.getInstance(Signature.ALG_RSA_SHA_256_PKCS1, false);
        issuerVerifier = Signature.getInstance(Signature.ALG_RSA_SHA_256_PKCS1, false);

        scratch = JCSystem.makeTransientByteArray(SCRATCH_LEN, JCSystem.CLEAR_ON_DESELECT);
        challenge = JCSystem.makeTransientByteArray(CHALLENGE_LEN, JCSystem.CLEAR_ON_DESELECT);
        flags = JCSystem.makeTransientBooleanArray((short) 2, JCSystem.CLEAR_ON_DESELECT);
    }

    public static void install(byte[] bArray, short bOffset, byte bLength) {
        new BusCardApplet().register();
    }

    public boolean select() {
        clearSession();
        return true;
    }

    public void deselect() {
        clearSession();
    }

    /**
     * Explicitly clears session security state. The transient arrays are CLEAR_ON_DESELECT already, but a
     * persisted simulator image (jcardsim + Kryo) may restore them as plain arrays, so do not rely on that.
     */
    private void clearSession() {
        pin.reset();
        flags[0] = false;
        flags[1] = false;
        Util.arrayFillNonAtomic(challenge, (short) 0, CHALLENGE_LEN, (byte) 0);
        Util.arrayFillNonAtomic(scratch, (short) 0, SCRATCH_LEN, (byte) 0);
        dek.clearKey();
        kek.clearKey();
    }

    public void process(APDU apdu) {
        if (selectingApplet()) {
            return;
        }
        byte[] buf = apdu.getBuffer();
        if (buf[ISO7816.OFFSET_CLA] != CLA) {
            ISOException.throwIt(ISO7816.SW_CLA_NOT_SUPPORTED);
        }
        switch (buf[ISO7816.OFFSET_INS]) {
            case INS_GET_INFO: IdentityCommands.getInfo(this, apdu); break;
            case INS_GET_PUBLIC_KEY: IdentityCommands.getPublicKey(this, apdu); break;
            case INS_INTERNAL_AUTH: IdentityCommands.internalAuth(this, apdu); break;
            case INS_GET_CHALLENGE: IssuerAuth.getChallenge(this, apdu); break;
            case INS_VERIFY_PIN: PinCommands.verifyPin(this, apdu); break;
            case INS_CHANGE_PIN: PinCommands.changePin(this, apdu); break;
            case INS_UNBLOCK_PIN: PinCommands.unblockPin(this, apdu); break;
            case INS_READ_PROFILE: ProfileCommands.readProfile(this, apdu); break;
            case INS_UPDATE_PROFILE: ProfileCommands.updateProfile(this, apdu); break;
            case INS_READ_PHOTO: ProfileCommands.readPhoto(this, apdu); break;
            case INS_WRITE_PHOTO: ProfileCommands.writePhoto(this, apdu); break;
            case INS_TOP_UP: WalletCommands.topUp(this, apdu); break;
            case INS_TAP_IN: TripCommands.tapIn(this, apdu); break;
            case INS_TAP_OUT: TripCommands.tapOut(this, apdu); break;
            case INS_BUY_PASS: WalletCommands.buyPass(this, apdu); break;
            case INS_GET_LAST_TX: WalletCommands.getLastTx(this, apdu); break;
            case INS_SET_STATUS: LifecycleCommands.setStatus(this, apdu); break;
            case INS_UPDATE_PARAMS: LifecycleCommands.updateParams(this, apdu); break;
            case INS_PERSONALIZE: LifecycleCommands.personalize(this, apdu); break;
            case INS_ACTIVATE: LifecycleCommands.activate(this, apdu); break;
            default: ISOException.throwIt(ISO7816.SW_INS_NOT_SUPPORTED);
        }
    }

    // ================================================================ shared guards & helpers

    /**
     * Requires state >= minState in lifecycle order (INSTALLED < PERSONALIZED < ACTIVE < LOCKED) and not REVOKED.
     * If {@code allowLocked} is false, LOCKED cards are rejected too.
     */
    void requireState(byte minState, boolean allowLocked) {
        if (state == ST_REVOKED || (!allowLocked && state == ST_LOCKED)) {
            ISOException.throwIt(SW_CARD_BLOCKED);
        }
        if (state < minState) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
    }

    void requireActive() {
        if (state == ST_LOCKED || state == ST_REVOKED) {
            ISOException.throwIt(SW_CARD_BLOCKED);
        }
        if (state != ST_ACTIVE) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
    }

    /** PIN verified in this session and the data key unwrapped. */
    void requirePin() {
        requireState(ST_PERSONALIZED, false);
        if (!pin.isValidated() || !flags[1]) {
            ISOException.throwIt(ISO7816.SW_SECURITY_STATUS_NOT_SATISFIED);
        }
    }

    void checkNotExpired(byte[] buf, short dtOff) {
        if (Util32.compare(buf, dtOff, cardExpiry, (short) 0) > 0) {
            ISOException.throwIt(SW_CARD_EXPIRED);
        }
    }

    /** The state to return to when a lock is lifted (old images without the field fall back to ACTIVE). */
    byte restoredState() {
        return stateBeforeLock == ST_PERSONALIZED ? ST_PERSONALIZED : ST_ACTIVE;
    }

    /** Receives the whole command data; data that does not fit in one APDU is refused. */
    static short receive(APDU apdu) {
        short len = apdu.setIncomingAndReceive();
        if (len != apdu.getIncomingLength()) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        return len;
    }
}
