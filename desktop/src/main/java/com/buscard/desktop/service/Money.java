package com.buscard.desktop.service;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;

/** VND formatting, independent of the machine's locale. */
public final class Money {

    private Money() {
    }

    public static String format(long vnd) {
        return number(vnd) + " đ";
    }

    public static String number(long n) {
        DecimalFormatSymbols symbols = DecimalFormatSymbols.getInstance(Locale.ROOT);
        symbols.setGroupingSeparator('.');
        symbols.setDecimalSeparator(',');
        return new DecimalFormat("#,##0", symbols).format(n);
    }
}
