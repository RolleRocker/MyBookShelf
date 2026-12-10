package com.bookshelf.framework.http;

import static org.junit.jupiter.api.Assertions.*;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Slowloris protection: idle or slow clients must not be able to tie up every worker.
 * Uses raw sockets so the tests control exactly when (and whether) bytes are sent.
 */
class HttpServerLimitsTest {

    private HttpServer server;
    private final List<Socket> idle = new ArrayList<>();

    private void start(int maxPerIp, long deadlineMs) throws IOException {
        Router router = new Router();
        router.addRoute("GET", "/health", req -> HttpResponse.ok("{\"status\":\"ok\"}"));
        server = new HttpServer(0, router, null, InetAddress.getLoopbackAddress())
            .withConnectionLimits(maxPerIp, deadlineMs);
        server.start();
    }

    @AfterEach
    void tearDown() {
        for (Socket s : idle) {
            try { s.close(); } catch (IOException ignored) {}
        }
        if (server != null) server.stop();
    }

    private Socket connect() throws IOException {
        Socket s = new Socket(InetAddress.getLoopbackAddress(), server.getPort());
        s.setSoTimeout(5_000);
        return s;
    }

    private void openIdleConnections(int n) throws IOException {
        for (int i = 0; i < n; i++) idle.add(connect());
    }

    private static int readStatus(Socket s) throws IOException {
        String line = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII)).readLine();
        assertNotNull(line, "server closed the connection without a response");
        return Integer.parseInt(line.split(" ")[1]);
    }

    private int healthCheck() throws IOException {
        try (Socket s = connect()) {
            s.getOutputStream().write("GET /health HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            return readStatus(s);
        }
    }

    @Test
    void idleConnectionsDoNotStarveOtherClients() throws Exception {
        start(32, 30_000);
        openIdleConnections(20); // twice the old fixed pool of 10 workers

        assertEquals(200, healthCheck(), "a normal request must still be served promptly");
    }

    @Test
    void connectionsBeyondThePerIpCapAreRejectedImmediately() throws Exception {
        start(3, 30_000);
        openIdleConnections(3);

        try (Socket extra = connect()) {
            assertEquals(503, readStatus(extra));
        }
    }

    @Test
    void capIsReleasedWhenConnectionsClose() throws Exception {
        start(3, 30_000);
        openIdleConnections(3);
        for (Socket s : idle) s.close();
        idle.clear();

        long deadline = System.currentTimeMillis() + 5_000;
        int status;
        do {
            status = healthCheck();
        } while (status != 200 && System.currentTimeMillis() < deadline);
        assertEquals(200, status);
        assertTrue(waitFor(() -> server.trackedClientCount() == 0), "per-IP counters must not leak");
    }

    @Test
    void slowDripClientIsCutOffAtTheTotalDeadline() throws Exception {
        // A per-read timeout would be reset by every byte; the deadline must cover the whole request.
        start(16, 800);
        try (Socket s = connect()) {
            long startNs = System.nanoTime();
            OutputStream out = s.getOutputStream();
            out.write("GET /health HTTP/1.1\r\nX-Slow: ".getBytes(StandardCharsets.US_ASCII));
            for (int i = 0; i < 6; i++) { // one byte every 100 ms, well inside any per-read timeout
                Thread.sleep(100);
                out.write('a');
                out.flush();
            }
            int status = readStatus(s);
            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000;

            assertEquals(408, status);
            // Deadline is 800 ms from connect; a per-read timeout of 800 ms would only fire ~1400 ms in.
            assertTrue(elapsedMs < 1_300, "cut off after " + elapsedMs + " ms");
        }
    }

    @Test
    void silentClientGetsTimedOut() throws Exception {
        start(16, 500);
        try (Socket s = connect()) {
            try {
                assertEquals(408, readStatus(s));
            } catch (SocketTimeoutException e) {
                fail("server kept a silent connection open past the deadline");
            }
        }
    }

    @Test
    void perIpCapHoldsUnderConcurrentChurn() throws Exception {
        // Many short connections opening and closing at once must not corrupt the counter:
        // afterwards the cap is still enforced exactly and no counter is left behind.
        start(3, 30_000);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            futures.add(pool.submit(() -> {
                try { healthCheck(); } catch (IOException | AssertionError ignored) {}
                return null;
            }));
        }
        for (var f : futures) f.get();
        pool.shutdown();
        assertTrue(waitFor(() -> server.trackedClientCount() == 0), "counters must return to zero");

        openIdleConnections(3);
        try (Socket extra = connect()) {
            assertEquals(503, readStatus(extra), "cap must still be exact after churn");
        }
    }

    @Test
    void defaultsAreSensible() {
        assertTrue(HttpServer.DEFAULT_MAX_CONNECTIONS_PER_IP >= 8, "browsers open ~6 connections per host");
        assertTrue(HttpServer.DEFAULT_REQUEST_READ_DEADLINE_MS <= 30_000);
    }

    private static boolean waitFor(java.util.function.BooleanSupplier cond) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            if (cond.getAsBoolean()) return true;
            Thread.sleep(20);
        }
        return cond.getAsBoolean();
    }
}
