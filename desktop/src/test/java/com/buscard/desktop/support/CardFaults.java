package com.buscard.desktop.support;

import com.buscard.common.ApduTransport;
import com.buscard.common.BusCardClient;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import javax.smartcardio.CommandAPDU;
import javax.smartcardio.ResponseAPDU;

/** Client trên transport của thẻ mô phỏng thật, làm mất thẻ tại một APDU đã chọn. */
public final class CardFaults {

    /** Ném ra ở chỗ đầu đọc sẽ báo thẻ đã rời vùng đọc. */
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

    /** Đếm số lần trao đổi và làm mất thẻ ở một trong số đó. */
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
     * Lần trao đổi thứ {@code failAt} (đếm từ 1) của client trả về làm mất thẻ: trước khi chip thực hiện, hoặc
     * sau đó (chip đã thay đổi nhưng câu trả lời không bao giờ đến). Mọi lần trao đổi sau đó cũng thất bại.
     */
    public static Faulty losing(BusCardClient card, int failAt, boolean afterExecute) {
        return new Faulty(transportOf(card), failAt, afterExecute);
    }

    /** Client có các lần trao đổi được định tuyến bởi {@code route}, hàm chọn transport cho từng lệnh. */
    public static BusCardClient routed(Function<CommandAPDU, ApduTransport> route) {
        return new BusCardClient(cmd -> route.apply(cmd).transmit(cmd));
    }
}
