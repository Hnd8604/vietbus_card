package com.buscard.common;

import javax.smartcardio.CommandAPDU;
import javax.smartcardio.ResponseAPDU;

/**
 * Một lần trao đổi APDU với thẻ. Được cài đặt bởi adapter jcardsim trong ứng dụng desktop; máy đọc PC/SC
 * ({@code javax.smartcardio.CardChannel}) cũng có thể cắm vào theo cách tương tự.
 */
@FunctionalInterface
public interface ApduTransport {

    ResponseAPDU transmit(CommandAPDU command);
}
