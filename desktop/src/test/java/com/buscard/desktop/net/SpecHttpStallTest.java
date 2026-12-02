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
 * Every backend call blocks a card or network thread, so a backend that stops in the middle of an answer must turn
 * into "unavailable" within the client's timeout (5 s), never into a thread stuck for ever. Spec 2: taps must stay
 * fast, and the card thread is shared by every card operation.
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
                    in.read(buf); // the request; its content does not matter
                    OutputStream out = s.getOutputStream();
                    out.write(head.getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    // ... and then nothing more, keeping the connection open.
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
