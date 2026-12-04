package com.buscard.applet;

/**
 * Applet constants: APDU instructions, status words, card states, domain codes, sizes and memory layouts.
 * An interface of constants, like {@code javacard.framework.ISO7816}: the applet and its command classes
 * implement it, so {@code BusCardApplet.X} still names every constant.
 *
 * <p>Keep in sync with {@code com.buscard.common.CardConstants}.
 */
interface AppletConstants {

    // ---------------------------------------------------------------- APDU
    byte CLA = (byte) 0x80;

    byte INS_GET_INFO = (byte) 0x10;
    byte INS_GET_PUBLIC_KEY = (byte) 0x11;
    byte INS_INTERNAL_AUTH = (byte) 0x12;
    byte INS_GET_CHALLENGE = (byte) 0x13;
    byte INS_VERIFY_PIN = (byte) 0x20;
    byte INS_CHANGE_PIN = (byte) 0x21;
    byte INS_UNBLOCK_PIN = (byte) 0x22;
    byte INS_READ_PROFILE = (byte) 0x30;
    byte INS_UPDATE_PROFILE = (byte) 0x31;
    byte INS_READ_PHOTO = (byte) 0x32;
    byte INS_WRITE_PHOTO = (byte) 0x33;
    byte INS_TOP_UP = (byte) 0x40;
    byte INS_TAP_IN = (byte) 0x41;
    byte INS_TAP_OUT = (byte) 0x42;
    byte INS_BUY_PASS = (byte) 0x43;
    byte INS_GET_LAST_TX = (byte) 0x44;
    byte INS_SET_STATUS = (byte) 0x50;
    byte INS_UPDATE_PARAMS = (byte) 0x51;
    byte INS_PERSONALIZE = (byte) 0x60;
    byte INS_ACTIVATE = (byte) 0x61;

    // ---------------------------------------------------------------- status words
    short SW_INSUFFICIENT_FUNDS = (short) 0x6A90;
    short SW_CARD_EXPIRED = (short) 0x6A91;
    short SW_CARD_BLOCKED = (short) 0x6A92;
    short SW_NOT_ON_BOARD = (short) 0x6A93;
    short SW_PASS_WRONG_ROUTE = (short) 0x6A94;
    short SW_BALANCE_LIMIT = (short) 0x6A95;
    short SW_ISSUER_AUTH_FAILED = (short) 0x6A96;
    short SW_PIN_BLOCKED = (short) 0x6983;
    short SW_PIN_TRIES_BASE = (short) 0x63C0;
    /** GET_LAST_TX on a card that has not made any transaction yet. */
    short SW_NO_RECORD = (short) 0x6A88;

    // ---------------------------------------------------------------- card states
    byte ST_INSTALLED = 1;
    byte ST_PERSONALIZED = 2;
    byte ST_ACTIVE = 3;
    byte ST_LOCKED = 4;
    byte ST_REVOKED = 5;

    /** INTERNAL_AUTH P1: plain card authentication, or attestation that the PIN was verified in this session. */
    byte AUTH_PLAIN = 0x00;
    byte AUTH_PIN = 0x01;

    byte LOCK_NONE = 0;
    byte LOCK_PIN = 1;
    byte LOCK_ADMIN = 2;

    /** Passenger categories are 0..CATEGORY_MAX (NORMAL, STUDENT, ELDERLY, DISABLED). */
    byte CATEGORY_MAX = 3;

    // ---------------------------------------------------------------- domain codes
    byte PASS_NONE = 0;
    byte PASS_SINGLE_ROUTE = 1;
    byte PASS_INTERLINE = 2;

    byte ROUTE_FLAT = 0;      // fare charged at tap-in
    byte ROUTE_DISTANCE = 1;  // fare charged at tap-out by number of stations

    byte TX_TOP_UP = 1;
    byte TX_TAP_IN = 2;
    byte TX_TAP_OUT = 3;
    byte TX_BUY_PASS = 4;

    byte FLAG_PASS_USED = 0x01;
    byte FLAG_PENALTY = 0x02;

    // ---------------------------------------------------------------- sizes
    short CARD_ID_LEN = 16;
    short DATE_LEN = 4;        // YYYY(2) MM(1) DD(1)
    short DATETIME_LEN = 6;    // date(4) HH(1) mm(1)
    short AMOUNT_LEN = 4;      // unsigned 32-bit VND, big endian
    short CHALLENGE_LEN = 16;
    short RSA_BITS = 1024;
    short RSA_LEN = 128;
    byte PIN_TRY_LIMIT = 5;
    byte PIN_MIN = 4;
    byte PIN_MAX = 8;
    short PROFILE_MAX = 192;
    short BUY_PASS_LEN = 17;   // BUY_PASS payload, before the issuer signature
    short PHOTO_CHUNK = 224;
    short PHOTO_CHUNKS = 37;
    short PHOTO_MAX = (short) (PHOTO_CHUNKS * PHOTO_CHUNK); // 8288 bytes

    // Transaction record: cardId(16) counter(4) type(1) amount(4) balanceAfter(4)
    //                     route(2) station(2) dateTime(6) flags(1)
    short REC_COUNTER = 16;
    short REC_TYPE = 20;
    short REC_AMOUNT = 21;
    short REC_BALANCE = 25;
    short REC_ROUTE = 29;
    short REC_STATION = 31;
    short REC_TIME = 33;
    short REC_FLAGS = 39;
    short REC_LEN = 40;

    // Scratch (RAM) layout
    short S_DIGEST = 0;    // 32 bytes
    short S_KEY = 32;      // 16 bytes: DEK material / IV
    short S_AMOUNT = 48;   // 4 bytes: computed amount
    short S_AMOUNT2 = 52;  // 4 bytes: second operand / result
    short S_DATA = 64;     // 224 bytes: cipher in/out
    short SCRATCH_LEN = (short) (S_DATA + PHOTO_CHUNK);
}
