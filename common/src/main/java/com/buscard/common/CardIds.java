package com.buscard.common;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Card ids are printable ASCII (e.g. "BC2026000001"), right-padded with zero bytes to 16 bytes on the card.
 */
public final class CardIds {

    private CardIds() {
    }

    /** Rejects ids that are empty, longer than 16, or contain anything but printable ASCII (0x20..0x7E). */
    public static byte[] toBytes(String cardId) {
        if (cardId.isEmpty() || cardId.length() > CardConstants.CARD_ID_LEN
                || !cardId.chars().allMatch(c -> c >= 0x20 && c <= 0x7E)) {
            throw new IllegalArgumentException("Card id must be 1..16 printable ASCII chars: " + cardId);
        }
        byte[] ascii = cardId.getBytes(StandardCharsets.US_ASCII);
        return Arrays.copyOf(ascii, CardConstants.CARD_ID_LEN);
    }

    public static String toText(byte[] raw) {
        int n = 0;
        while (n < raw.length && raw[n] != 0) {
            n++;
        }
        return new String(raw, 0, n, StandardCharsets.US_ASCII);
    }
}
