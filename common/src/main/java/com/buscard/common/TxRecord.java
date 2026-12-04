package com.buscard.common;

import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardConstants.TxType;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.Signature;
import java.time.LocalDateTime;
import java.util.Arrays;

/**
 * Bản ghi giao dịch có chữ ký thẻ (40 byte + chữ ký RSA-SHA256 128 byte).
 *
 * <p>Bố cục: cardId(16) counter(4) type(1) amount(4) balanceAfter(4) route(2) station(2) dateTime(6) flags(1).
 */
public record TxRecord(
        String cardId,
        long counter,
        TxType type,
        long amount,
        long balanceAfter,
        int route,
        int station,
        LocalDateTime time,
        int flags,
        byte[] raw,
        byte[] signature) {

    public static final int LENGTH = 40;

    /** Phân tích phản hồi của TOP_UP / TAP_IN / TAP_OUT / BUY_PASS / GET_LAST_TX. */
    public static TxRecord parse(byte[] response) {
        if (response.length != LENGTH + CardConstants.RSA_LEN) {
            throw new IllegalArgumentException("Tx response length " + response.length);
        }
        byte[] raw = Arrays.copyOf(response, LENGTH);
        byte[] sig = Arrays.copyOfRange(response, LENGTH, response.length);
        return fromRaw(raw, sig);
    }

    public static TxRecord fromRaw(byte[] raw, byte[] sig) {
        if (raw.length != LENGTH) {
            throw new IllegalArgumentException("Tx record length " + raw.length + ", expected " + LENGTH);
        }
        String id = CardIds.toText(Arrays.copyOf(raw, CardConstants.CARD_ID_LEN));
        return new TxRecord(id,
                CardCodec.readAmount(raw, 16),
                TxType.of(raw[20]),
                CardCodec.readAmount(raw, 21),
                CardCodec.readAmount(raw, 25),
                CardCodec.readU16(raw, 29),
                CardCodec.readU16(raw, 31),
                CardCodec.readDateTime(raw, 33),
                raw[39] & 0xFF,
                raw.clone(),
                sig.clone());
    }

    /**
     * True nếu chuyến đi này được vé tháng bao phủ ({@link CardConstants#FLAG_PASS_USED}). Luôn false với
     * lần mua vé tháng, vì byte cờ của nó chứa loại vé (xem {@link #purchasedPassType()}).
     */
    public boolean passUsed() {
        return rideFlag(CardConstants.FLAG_PASS_USED);
    }

    /** True nếu số tiền gồm tiền phạt của chuyến quên quẹt. Luôn false với lần mua vé tháng. */
    public boolean penaltyApplied() {
        return rideFlag(CardConstants.FLAG_PENALTY);
    }

    /**
     * Với bản ghi BUY_PASS, loại vé tháng đã mua (thẻ lưu mã của nó trong byte cờ); null với mọi
     * loại bản ghi khác, hoặc nếu byte cờ không phải loại vé mua được.
     */
    public PassType purchasedPassType() {
        if (type != TxType.BUY_PASS) {
            return null;
        }
        if (flags == PassType.SINGLE_ROUTE.code) {
            return PassType.SINGLE_ROUTE;
        }
        return flags == PassType.INTERLINE.code ? PassType.INTERLINE : null;
    }

    private boolean rideFlag(int mask) {
        return purchasedPassType() == null && (flags & mask) != 0;
    }

    /** Xác minh chữ ký của thẻ bằng khóa công khai của thẻ đã đăng ký lúc phát hành. */
    public boolean verify(PublicKey cardKey) {
        try {
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initVerify(cardKey);
            s.update(raw);
            return s.verify(signature);
        } catch (GeneralSecurityException e) {
            return false;
        }
    }
}
