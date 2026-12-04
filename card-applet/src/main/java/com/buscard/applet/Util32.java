package com.buscard.applet;

/**
 * Phép tính 32 bit không dấu big-endian trên mảng byte, chỉ dùng byte/short (Java Card không bắt buộc có int).
 * Cũng dùng để so sánh ngày 4 byte (YYYY MM DD), vì chúng có cùng thứ tự.
 */
final class Util32 {

    private Util32() {
    }

    /** So sánh không dấu a[aOff..+4] và b[bOff..+4]: -1, 0 hoặc 1. */
    static short compare(byte[] a, short aOff, byte[] b, short bOff) {
        for (short i = 0; i < 4; i++) {
            short x = (short) (a[(short) (aOff + i)] & 0xFF);
            short y = (short) (b[(short) (bOff + i)] & 0xFF);
            if (x != y) {
                return x < y ? (short) -1 : (short) 1;
            }
        }
        return 0;
    }

    /** out = a + b. Trả về true khi tràn. {@code out} có thể trùng {@code a} hoặc {@code b}. */
    static boolean add(byte[] a, short aOff, byte[] b, short bOff, byte[] out, short oOff) {
        short carry = 0;
        for (short i = 3; i >= 0; i--) {
            short s = (short) ((a[(short) (aOff + i)] & 0xFF) + (b[(short) (bOff + i)] & 0xFF) + carry);
            out[(short) (oOff + i)] = (byte) s;
            carry = (short) ((s >> 8) & 0x01);
        }
        return carry != 0;
    }

    /** out = a - b. Trả về true khi phải mượn (a < b). {@code out} có thể trùng {@code a} hoặc {@code b}. */
    static boolean sub(byte[] a, short aOff, byte[] b, short bOff, byte[] out, short oOff) {
        short borrow = 0;
        for (short i = 3; i >= 0; i--) {
            short d = (short) ((a[(short) (aOff + i)] & 0xFF) - (b[(short) (bOff + i)] & 0xFF) - borrow);
            out[(short) (oOff + i)] = (byte) d;
            borrow = d < 0 ? (short) 1 : (short) 0;
        }
        return borrow != 0;
    }

    /** a[aOff..+4] += 1 (quay vòng). */
    static void increment(byte[] a, short aOff) {
        for (short i = 3; i >= 0; i--) {
            short idx = (short) (aOff + i);
            a[idx]++;
            if (a[idx] != 0) {
                return;
            }
        }
    }

    static boolean isZero(byte[] a, short aOff) {
        return (short) (a[aOff] | a[(short) (aOff + 1)] | a[(short) (aOff + 2)] | a[(short) (aOff + 3)]) == 0;
    }
}
