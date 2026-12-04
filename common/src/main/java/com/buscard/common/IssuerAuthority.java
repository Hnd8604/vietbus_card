package com.buscard.common;

import java.security.PrivateKey;

/**
 * Ký các lệnh thẻ cần bên phát hành cho phép. Khi chạy thật đây là backend ({@code /api/issuer/sign});
 * test và demo ngoại tuyến có thể dùng {@link #withKey(PrivateKey)}.
 *
 * <p>Thông điệp được ký: challenge(16) || cardId(16) || INS(1) || payload, SHA256withRSA.
 */
@FunctionalInterface
public interface IssuerAuthority {

    byte[] sign(byte[] challenge, byte[] cardId, int ins, byte[] payload);

    static IssuerAuthority withKey(PrivateKey issuerKey) {
        return (challenge, cardId, ins, payload) ->
                RsaKeys.sign(issuerKey, challenge, cardId, new byte[] {(byte) ins}, payload);
    }
}
