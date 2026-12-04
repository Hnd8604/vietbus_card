package com.buscard.desktop.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Proxy HTTP giữa desktop và backend, có thể làm mất yêu cầu trước khi đến backend, làm mất câu trả lời
 * sau khi backend đã xử lý, làm trễ hoặc treo. Cũng biến câu trả lời rỗng của lệnh không có dữ liệu thành 204,
 * đúng như docs/API.md yêu cầu.
 */
public final class FlakyProxy implements AutoCloseable {

    public enum Fault { NONE, DROP_BEFORE, DROP_AFTER }

    private final String target;
    private final HttpServer server;
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2)).build();
    /** "METHOD path" của mọi yêu cầu đã đến proxy, theo thứ tự. */
    public final List<String> calls = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger counter = new AtomicInteger();

    private volatile int faultAt = -1;
    private volatile Fault fault = Fault.NONE;
    private volatile String faultPrefix = "";
    private volatile boolean faultFired;
    private volatile boolean down;
    private volatile long delayMillis;
    private volatile String delayPrefix = "";
    private volatile CountDownLatch hang;
    /** Các luồng đang phục vụ một yêu cầu trong lúc nó chạy. */
    public final Set<String> servingThreads = Collections.synchronizedSet(new java.util.HashSet<>());

    public FlakyProxy(String target) {
        this.target = target;
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/", this::handle);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "flaky-proxy");
            t.setDaemon(true);
            return t;
        }));
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** Yêu cầu thứ {@code n} kể từ bây giờ (đếm từ 1) có "METHOD path" bắt đầu bằng {@code prefix} sẽ thất bại. */
    public void failAt(int n, Fault how, String prefix) {
        faultFired = false;
        faultPrefix = prefix;
        counter.set(0);
        fault = how;
        faultAt = n;
    }

    public void failAt(int n, Fault how) {
        failAt(n, how, "");
    }

    public boolean faultFired() {
        return faultFired;
    }

    public void clearFault() {
        fault = Fault.NONE;
        faultAt = -1;
    }

    /** Khi đang sập, mọi kết nối đều bị ngắt. */
    public void setDown(boolean down) {
        this.down = down;
    }

    public void delay(String prefix, long millis) {
        delayPrefix = prefix;
        delayMillis = millis;
    }

    /** Mọi yêu cầu chờ cho đến {@link #release()}. */
    public void hang() {
        hang = new CountDownLatch(1);
    }

    public void release() {
        CountDownLatch h = hang;
        hang = null;
        if (h != null) {
            h.countDown();
        }
    }

    private void handle(HttpExchange ex) {
        try (ex) {
            String method = ex.getRequestMethod();
            String path = ex.getRequestURI().getRawPath();
            String query = ex.getRequestURI().getRawQuery();
            String call = method + " " + path;
            byte[] body = ex.getRequestBody().readAllBytes();
            calls.add(call);
            CountDownLatch h = hang;
            if (h != null) {
                h.await(60, TimeUnit.SECONDS);
            }
            if (delayMillis > 0 && call.startsWith(delayPrefix)) {
                Thread.sleep(delayMillis);
            }
            if (down) {
                return;
            }
            Fault now = Fault.NONE;
            if (fault != Fault.NONE && call.startsWith(faultPrefix) && counter.incrementAndGet() == faultAt) {
                now = fault;
                faultFired = true;
            }
            if (now == Fault.DROP_BEFORE) {
                return;
            }
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(target + path + (query == null ? "" : "?" + query)))
                    .timeout(Duration.ofSeconds(30))
                    .method(method, body.length == 0 ? HttpRequest.BodyPublishers.noBody()
                            : HttpRequest.BodyPublishers.ofByteArray(body));
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            if (auth != null) {
                req.header("Authorization", auth);
            }
            String type = ex.getRequestHeaders().getFirst("Content-Type");
            if (type != null) {
                req.header("Content-Type", type);
            }
            HttpResponse<byte[]> resp = http.send(req.build(), HttpResponse.BodyHandlers.ofByteArray());
            if (now == Fault.DROP_AFTER) {
                return; // backend đã xử lý, câu trả lời bị mất
            }
            int status = resp.statusCode();
            byte[] out = resp.body();
            boolean noData = method.equals("DELETE") || path.endsWith("/photo") && method.equals("PUT")
                    || path.equals("/api/auth/logout");
            if (status == 200 && noData) {
                ex.sendResponseHeaders(204, -1);
                return;
            }
            resp.headers().firstValue("Content-Type").ifPresent(v -> ex.getResponseHeaders().set("Content-Type", v));
            ex.sendResponseHeaders(status, out.length == 0 ? -1 : out.length);
            if (out.length > 0) {
                ex.getResponseBody().write(out);
            }
        } catch (IOException ignored) {
            // client đã bỏ đi
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        release();
        server.stop(0);
    }
}
