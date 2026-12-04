package com.buscard.desktop.net;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Mọi lời gọi backend đều chặn một luồng thẻ hoặc luồng mạng, nên backend dừng giữa chừng câu trả lời phải
 * chuyển thành "không khả dụng" trong thời gian timeout của client (5 s), không bao giờ thành luồng bị treo mãi mãi. Đặc tả 2: quẹt thẻ phải
 * nhanh, và luồng thẻ được dùng chung cho mọi thao tác thẻ.
 */
class SpecHttpStallTest {

    private ServerSocket socket;
    private final List<Socket> open = new ArrayList<>();
    private volatile String head;

    @BeforeEach
    void start() throws IOException {
        socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            while (!socket.isClosed()) {
                try {
                    Socket s = socket.accept();
                    synchronized (open) {
                        open.add(s);
                    }
                    InputStream in = s.getInputStream();
                    byte[] buf = new byte[8192];
                    in.read(buf); // yêu cầu; nội dung của nó không quan trọng
                    OutputStream out = s.getOutputStream();
                    out.write(head.getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    // ... rồi không gửi gì thêm, giữ kết nối mở.
                } catch (IOException e) {
                    return;
                }
            }
        }, "stalling-backend");
        t.setDaemon(true);
        t.start();
    }

    @AfterEach
    void stop() throws IOException {
        socket.close();
        synchronized (open) {
            for (Socket s : open) {
                s.close();
            }
        }
    }

    private BackendClient client() {
        return new BackendClient("http://127.0.0.1:" + socket.getLocalPort());
    }

    @Test
    void answerThatStopsAfterTheHeadersIsAFailureNotAHang() {
        head = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 500\r\n\r\n{\"status\":";
        BackendClient c = client();
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertFalse(c.isOnline()),
                "health check hangs for ever on a half-sent answer");
    }

    @Test
    void loginThatStopsAfterTheHeadersFailsWithinTheTimeout() {
        head = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 500\r\n\r\n{\"cardId\":";
        BackendClient c = client();
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThrows(BackendException.class,
                () -> c.login("terminal", "terminal123")), "login hangs for ever on a half-sent answer");
    }

    @Test
    void noAnswerAtAllFailsWithinTheTimeout() {
        head = "";
        BackendClient c = client();
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertFalse(c.isOnline()));
    }
}
