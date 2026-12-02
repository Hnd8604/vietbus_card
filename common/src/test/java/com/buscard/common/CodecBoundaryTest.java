package com.buscard.common;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Wire formats: 4-byte dates, 6-byte date-times, unsigned 32-bit amounts, 2-byte ids, 16-byte card ids. */
class CodecBoundaryTest {

    @ParameterizedTest
    @ValueSource(strings = {"0001-01-01", "0255-12-31", "0256-01-01", "1900-02-28", "1950-01-02", "2000-02-29",
        "2026-12-31", "2027-01-01", "2028-02-29", "2047-12-31", "2048-01-01", "9999-12-31"})
    void datesRoundTrip(LocalDate d) {
        byte[] b = CardCodec.date(d);
        assertEquals(4, b.length);
        assertEquals(d, CardCodec.readDate(b, 0));
        assertEquals(d, CardCodec.readDate(CardCodec.concat(new byte[3], b), 3));
    }

    @Test
    void dateLayoutIsYearMonthDay() {
        assertArrayEquals(new byte[] {0x07, (byte) 0xEA, 0x0B, 0x15}, CardCodec.date(LocalDate.of(2026, 11, 21)));
        assertArrayEquals(new byte[] {0x07, (byte) 0xEA, 0x0B, 0x15, 0x17, 0x3B},
                CardCodec.dateTime(LocalDateTime.of(2026, 11, 21, 23, 59)));
    }

    @Test
    void everyDayOfFourYearsOrdersLikeItsBytes() {
        LocalDate d = LocalDate.of(2025, 12, 30);
        for (int i = 0; i < 1_500; i++, d = d.plusDays(1)) {
            assertTrue(Arrays.compareUnsigned(CardCodec.date(d), CardCodec.date(d.plusDays(1))) < 0, d.toString());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-01-01T00:00", "2026-12-31T23:59", "2028-02-29T12:30"})
    void dateTimesRoundTrip(LocalDateTime t) {
        assertEquals(t, CardCodec.readDateTime(CardCodec.dateTime(t), 0));
    }

    @Test
    void dateTimesKeepMinutesOnly() {
        LocalDateTime t = LocalDateTime.of(2026, 11, 21, 7, 30, 59, 999);
        assertEquals(LocalDateTime.of(2026, 11, 21, 7, 30), CardCodec.readDateTime(CardCodec.dateTime(t), 0));
    }

    @Test
    void allZeroMeansNoDate() {
        assertNull(CardCodec.readDate(new byte[4], 0));
        assertNull(CardCodec.readDateTime(new byte[6], 0));
    }

    @ParameterizedTest
    @CsvSource({"0,1", "13,1", "255,1", "2,30", "2,29", "4,31", "1,0", "1,32", "1,255"})
    void impossibleDatesAreRejected(int month, int day) {
        byte[] b = {0x07, (byte) 0xEA, (byte) month, (byte) day};
        assertThrows(DateTimeException.class, () -> CardCodec.readDate(b, 0));
    }

    @ParameterizedTest
    @CsvSource({"24,0", "0,60", "255,0", "0,255"})
    void impossibleTimesAreRejected(int hour, int minute) {
        byte[] b = {0x07, (byte) 0xEA, 1, 1, (byte) hour, (byte) minute};
        assertThrows(DateTimeException.class, () -> CardCodec.readDateTime(b, 0));
    }

    @Test
    void aYearThatDoesNotFitTwoBytesIsNotSilentlyStoredAsAnother() {
        LocalDate d = LocalDate.of(65_536 + 2026, 1, 1);
        assertThrows(IllegalArgumentException.class, () -> CardCodec.date(d));
    }

    // ------------------------------------------------------------------ amounts & ids

    @ParameterizedTest
    @ValueSource(longs = {0, 1, 127, 128, 255, 256, 65_535, 65_536, 0xFFFFFFL, 0x1000000L, 9_999_999, 10_000_000,
        10_000_001, 0x7FFFFFFFL, 0x80000000L, 0xFFFFFFFEL, 0xFFFFFFFFL})
    void amountsRoundTrip(long v) {
        byte[] b = CardCodec.amount(v);
        assertEquals(4, b.length);
        assertEquals(v, CardCodec.readAmount(b, 0));
        assertEquals(v, CardCodec.readAmount(CardCodec.concat(new byte[] {-1, -1}, b, new byte[] {-1}), 2));
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, Long.MIN_VALUE, 0x100000000L, Long.MAX_VALUE})
    void amountsOutsideUnsigned32BitAreRejected(long v) {
        assertThrows(IllegalArgumentException.class, () -> CardCodec.amount(v));
    }

    @Test
    void amountsAreBigEndian() {
        assertArrayEquals(new byte[] {0x00, (byte) 0x98, (byte) 0x96, (byte) 0x80},
                CardCodec.amount(CardConstants.MAX_BALANCE));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 127, 128, 255, 256, 0x7FFF, 0x8000, 0xFFFF})
    void u16RoundTrips(int v) {
        assertEquals(v, CardCodec.readU16(CardCodec.u16(v), 0));
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0x10000, Integer.MIN_VALUE, Integer.MAX_VALUE})
    void u16OutOfRangeIsRejected(int v) {
        assertThrows(IllegalArgumentException.class, () -> CardCodec.u16(v));
    }

    @Test
    void truncatedInputIsRejected() {
        assertThrows(RuntimeException.class, () -> CardCodec.readAmount(new byte[3], 0));
        assertThrows(RuntimeException.class, () -> CardCodec.readU16(new byte[1], 0));
        assertThrows(RuntimeException.class, () -> CardCodec.readDate(new byte[] {7, (byte) 0xEA, 1}, 0));
        assertThrows(RuntimeException.class, () -> CardCodec.readDateTime(new byte[] {7, (byte) 0xEA, 1, 1, 0}, 0));
    }

    @Test
    void hexRoundTripsAndRejectsGarbage() {
        byte[] all = new byte[256];
        for (int i = 0; i < 256; i++) {
            all[i] = (byte) i;
        }
        assertArrayEquals(all, CardCodec.unhex(CardCodec.hex(all)));
        assertThrows(IllegalArgumentException.class, () -> CardCodec.unhex("ABC"));
        assertThrows(IllegalArgumentException.class, () -> CardCodec.unhex("GG"));
    }

    // ------------------------------------------------------------------ card ids

    @ParameterizedTest
    @ValueSource(strings = {"A", "BC2026000001", "BC20260000000016"})
    void cardIdsRoundTrip(String id) {
        byte[] raw = CardIds.toBytes(id);
        assertEquals(16, raw.length);
        assertEquals(id, CardIds.toText(raw));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "BC202600000000017"})
    void cardIdsOfTheWrongLengthAreRejected(String id) {
        assertThrows(IllegalArgumentException.class, () -> CardIds.toBytes(id));
    }

    @ParameterizedTest
    @ValueSource(strings = {"THẺ01", "BC２０２６"})
    void nonAsciiCardIdsAreRejectedInsteadOfCollapsingToQuestionMarks(String id) {
        // Otherwise "THẺ01" and "THỂ01" become the same card id on the chip.
        assertThrows(IllegalArgumentException.class, () -> CardIds.toBytes(id));
    }

    @Test
    void aCardIdWithAnEmbeddedNulIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> CardIds.toBytes("BC01\0X"));
    }
}
