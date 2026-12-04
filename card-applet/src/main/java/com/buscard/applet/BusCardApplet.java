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
 * Applet thẻ xe buýt.
 *
 * <p>Chỉ giữ dữ liệu cốt lõi của thẻ: định danh, trạng thái, số dư ví, vé tháng, chuyến đi hiện tại,
 * và hồ sơ hành khách + ảnh được mã hóa AES. Lịch sử chi tiết nằm ở backend.
 *
 * <p>Mô hình bảo mật:
 * <ul>
 *   <li>Cặp khóa RSA của thẻ được sinh ngay trên thẻ lúc cá nhân hóa; khóa riêng không bao giờ rời thẻ.</li>
 *   <li>INTERNAL_AUTH ký chuỗi thử thách của máy đọc để chứng minh thẻ là thật.</li>
 *   <li>Mọi lệnh làm thay đổi số dư đều trả về bản ghi giao dịch có chữ ký thẻ kèm bộ đếm tăng đơn điệu.</li>
 *   <li>Lệnh cần bên phát hành cho phép (nạp tiền, đổi trạng thái, mở khóa PIN...) phải mang chữ ký RSA của
 *       bên phát hành (backend) trên một chuỗi thử thách mới của thẻ.</li>
 *   <li>Hồ sơ/ảnh được mã hóa bằng DEK ngẫu nhiên, DEK được bọc bởi KEK = SHA-256(PIN || salt)[0..16].</li>
 * </ul>
 *
 * <p>Lớp này sở hữu toàn bộ trạng thái thẻ và chuyển mỗi APDU cho một lớp lệnh:
 * <ul>
 *   <li>{@link IdentityCommands}: thông tin công khai, khóa công khai của thẻ, INTERNAL_AUTH.</li>
 *   <li>{@link IssuerAuth}: chuỗi thử thách của thẻ và kiểm tra chữ ký bên phát hành.</li>
 *   <li>{@link LifecycleCommands}: cá nhân hóa, kích hoạt, đổi trạng thái và tham số.</li>
 *   <li>{@link PinCommands}: xác minh, đổi, mở khóa PIN và khóa dữ liệu.</li>
 *   <li>{@link ProfileCommands}: hồ sơ và ảnh được mã hóa.</li>
 *   <li>{@link WalletCommands}: nạp tiền, vé tháng, bản ghi giao dịch có chữ ký.</li>
 *   <li>{@link TripCommands}: quẹt lên và quẹt xuống.</li>
 * </ul>
 * Các lớp lệnh không có trạng thái: các trường nằm ở đây để ảnh trình mô phỏng đã lưu giữ nguyên bố cục.
 *
 * <p>Chỉ dùng Java Card classic API (phép tính byte/short, không cấp phát sau khi cài đặt).
 * Hằng số nằm trong {@link AppletConstants}.
 */
public class BusCardApplet extends Applet implements AppletConstants {

    // ---------------------------------------------------------------- trạng thái lưu bền
    byte state;
    byte lockReason;
    /** Trạng thái của thẻ khi vào LOCKED (PERSONALIZED hoặc ACTIVE); được khôi phục khi gỡ khóa. */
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

    // ---------------------------------------------------------------- bộ máy mật mã & RAM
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
    /** [0] chuỗi thử thách bên phát hành hợp lệ, [1] DEK đã mở khóa. Bị xóa khi bỏ chọn applet. */
    final boolean[] flags;

    protected BusCardApplet() {
        state = ST_INSTALLED;
        lockReason = LOCK_NONE;
        stateBeforeLock = ST_ACTIVE;
        cardId = new byte[CARD_ID_LEN];
        cardExpiry = new byte[DATE_LEN];
        balance = new byte[AMOUNT_LEN];
        // hạn mức ví 10.000.000 VND = 0x00989680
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
     * Xóa tường minh trạng thái bảo mật của phiên. Các mảng tạm thời vốn đã là CLEAR_ON_DESELECT, nhưng
     * ảnh trình mô phỏng đã lưu (jcardsim + Kryo) có thể khôi phục chúng thành mảng thường, nên không dựa vào điều đó.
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

    // ================================================================ kiểm tra & hàm hỗ trợ dùng chung

    /**
     * Yêu cầu state >= minState theo thứ tự vòng đời (INSTALLED < PERSONALIZED < ACTIVE < LOCKED) và không phải REVOKED.
     * Nếu {@code allowLocked} là false thì thẻ LOCKED cũng bị từ chối.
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

    /** PIN đã được xác minh trong phiên này và khóa dữ liệu đã được mở bọc. */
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

    /** Trạng thái quay về khi gỡ khóa (ảnh cũ không có trường này thì dùng ACTIVE). */
    byte restoredState() {
        return stateBeforeLock == ST_PERSONALIZED ? ST_PERSONALIZED : ST_ACTIVE;
    }

    /** Nhận toàn bộ dữ liệu lệnh; dữ liệu không vừa một APDU bị từ chối. */
    static short receive(APDU apdu) {
        short len = apdu.setIncomingAndReceive();
        if (len != apdu.getIncomingLength()) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        return len;
    }
}
