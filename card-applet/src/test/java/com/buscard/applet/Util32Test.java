package com.buscard.applet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.buscard.common.CardCodec;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Phép tính 32 bit không dấu được đối chiếu với {@code long}, ở các biên nhớ/mượn và với giá trị ngẫu nhiên. */
class Util32Test {

    private static final long MOD = 1L << 32;
    private static final List<Long> VALUES = values();

    private static List<Long> values() {
        List<Long> v = new ArrayList<>(List.of(0L, 1L, 2L, 0x7FL, 0x80L, 0xFEL, 0xFFL, 0x100L, 0x101L, 0x7FFFL, 0x8000L,
                0xFF00L, 0xFFFFL, 0x10000L, 0xFFFFFFL, 0x1000000L, 0x7FFFFFFFL, 0x80000000L, 0x80000001L, 0xFF000000L,
                0xFFFFFF00L, 0xFFFFFFFEL, 0xFFFFFFFFL, 9_999_999L, 10_000_000L, 10_000_001L));
        Random r = new Random(7);
        for (int i = 0; i < 60; i++) {
            v.add(r.nextLong() & 0xFFFFFFFFL);
        }
        return v;
    }

    /** Giá trị ở offset 2 trong một vùng bảo vệ, để bắt các lần ghi ra ngoài bốn byte. */
    private static byte[] at2(long v) {
        return CardCodec.concat(new byte[] {0x55, 0x66}, CardCodec.amount(v), new byte[] {0x77});
    }

    @Test
    void compareIsUnsigned() {
        for (long a : VALUES) {
            for (long b : VALUES) {
                assertEquals(Long.compare(a, b), Util32.compare(at2(a), (short) 2, CardCodec.amount(b), (short) 0),
                        a + " ? " + b);
            }
        }
    }

    @Test
    void addWrapsAndReportsOverflow() {
        for (long a : VALUES) {
            for (long b : VALUES) {
                byte[] out = at2(0);
                boolean overflow = Util32.add(at2(a), (short) 2, CardCodec.amount(b), (short) 0, out, (short) 2);
                assertEquals(a + b >= MOD, overflow, a + " + " + b);
                assertArrayEquals(at2((a + b) % MOD), out, a + " + " + b);
            }
        }
    }

    @Test
    void subWrapsAndReportsBorrow() {
        for (long a : VALUES) {
            for (long b : VALUES) {
                byte[] out = at2(0);
                boolean borrow = Util32.sub(at2(a), (short) 2, CardCodec.amount(b), (short) 0, out, (short) 2);
                assertEquals(a < b, borrow, a + " - " + b);
                assertArrayEquals(at2(Math.floorMod(a - b, MOD)), out, a + " - " + b);
            }
        }
    }

    @Test
    void resultsMayAliasEitherOperand() {
        for (long a : VALUES) {
            for (long b : VALUES) {
                byte[] x = at2(a);
                Util32.add(x, (short) 2, CardCodec.amount(b), (short) 0, x, (short) 2);
                assertArrayEquals(at2((a + b) % MOD), x);
                byte[] y = at2(b);
                Util32.add(CardCodec.amount(a), (short) 0, y, (short) 2, y, (short) 2);
                assertArrayEquals(at2((a + b) % MOD), y);
                byte[] z = at2(a);
                Util32.sub(z, (short) 2, CardCodec.amount(b), (short) 0, z, (short) 2);
                assertArrayEquals(at2(Math.floorMod(a - b, MOD)), z);
                byte[] w = at2(b);
                Util32.sub(CardCodec.amount(a), (short) 0, w, (short) 2, w, (short) 2);
                assertArrayEquals(at2(Math.floorMod(a - b, MOD)), w);
            }
        }
    }

    @Test
    void incrementCarriesThroughEveryByte() {
        for (long a : VALUES) {
            byte[] x = at2(a);
            Util32.increment(x, (short) 2);
            assertArrayEquals(at2((a + 1) % MOD), x, "increment " + a);
        }
    }

    @Test
    void isZeroLooksAtAllFourBytesOnly() {
        for (long a : VALUES) {
            assertEquals(a == 0, Util32.isZero(at2(a), (short) 2));
        }
    }
}
