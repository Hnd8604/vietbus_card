package com.buscard.desktop.support;

import com.buscard.common.ApduTransport;
import com.buscard.common.BusCardClient;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import javax.smartcardio.CommandAPDU;
import javax.smartcardio.ResponseAPDU;

/** Clients over the transport of a real simulated card that lose the card at a chosen APDU. */
public final class CardFaults {

    /** Thrown where a reader would report that the card left the field. */
    public static final class CardRemoved extends RuntimeException {
        public CardRemoved(String message) {
            super(message);
        }
    }

    private CardFaults() {
    }

    public static ApduTransport transportOf(BusCardClient client) {
        try {
            Field f = BusCardClient.class.getDeclaredField("transport");
            f.setAccessible(true);
            return (ApduTransport) f.get(client);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Counts exchanges and loses the card at one of them. */
    public static final class Faulty {
        public final BusCardClient client;
        private final AtomicInteger seen = new AtomicInteger();
        private volatile boolean fired;

        Faulty(ApduTransport real, int failAt, boolean afterExecute) {
            client = new BusCardClient(cmd -> {
                if (fired) {
                    throw new CardRemoved("Thẻ đã rời đầu đọc");
                }
                int n = seen.incrementAndGet();
                if (n == failAt && !afterExecute) {
                    fired = true;
                    throw new CardRemoved("Thẻ đã rời đầu đọc");
                }
                ResponseAPDU r = real.transmit(cmd);
                if (n == failAt) {
                    fired = true;
                    throw new CardRemoved("Thẻ đã rời đầu đọc (mất phản hồi)");
                }
                return r;
            });
        }

        public boolean fired() {
            return fired;
        }

        public int exchanges() {
            return seen.get();
        }
    }

    /**
     * The {@code failAt}-th exchange (1-based) of the returned client loses the card: before the chip executes it, or
     * after (the chip changed but the answer never arrived). Every later exchange fails too.
     */
    public static Faulty losing(BusCardClient card, int failAt, boolean afterExecute) {
        return new Faulty(transportOf(card), failAt, afterExecute);
    }

    /** A client whose exchanges are routed by {@code route}, which picks the transport per command. */
    public static BusCardClient routed(Function<CommandAPDU, ApduTransport> route) {
        return new BusCardClient(cmd -> route.apply(cmd).transmit(cmd));
    }
}
