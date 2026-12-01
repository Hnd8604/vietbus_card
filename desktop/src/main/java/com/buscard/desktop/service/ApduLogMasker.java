package com.buscard.desktop.service;

import java.util.Set;

/**
 * Removes secrets from the APDU log lines produced by {@code BusCardClient}: PINs in commands, and decrypted
 * personal data in commands and responses. Everything after CLA INS P1 P2 is hidden, including the length.
 */
public final class ApduLogMasker {

    private static final String HIDDEN = " [đã che]";
    private static final Set<String> SECRET_COMMANDS = Set.of("VERIFY_PIN", "CHANGE_PIN", "UNBLOCK_PIN",
            "PERSONALIZE", "UPDATE_PROFILE", "WRITE_PHOTO");
    private static final Set<String> SECRET_RESPONSES = Set.of("READ_PROFILE", "READ_PHOTO");

    private ApduLogMasker() {
    }

    public static String mask(String entry) {
        String name = entry.trim().split("\\s+", 2)[0];
        String out = entry;
        if (SECRET_COMMANDS.contains(name)) {
            out = out.replaceFirst("(>> [0-9A-F]{8})[0-9A-F]*", "$1" + HIDDEN);
        }
        if (SECRET_RESPONSES.contains(name)) {
            out = out.replaceFirst("<< [0-9A-F]+ ([0-9A-F]{4})\\s*$", "<<" + HIDDEN + " $1");
        }
        return out;
    }
}
