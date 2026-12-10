package com.bookshelf.framework.http;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class HttpServer {

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(HttpServer.class);

    private final int port;
    private final Router router;
    private final AuthMiddleware authMiddleware;
    private final InetAddress bindAddress;
    private final LocalOnlyGuard localOnlyGuard;
    private volatile ServerSocket serverSocket;
    private volatile ExecutorService threadPool;
    private volatile boolean running;
    private volatile RateLimiter rateLimiter;
    private volatile int maxConnectionsPerIp = DEFAULT_MAX_CONNECTIONS_PER_IP;
    private volatile long requestReadDeadlineMs = DEFAULT_REQUEST_READ_DEADLINE_MS;
    private final ConcurrentHashMap<String, Integer> connectionsPerIp = new ConcurrentHashMap<>();

    public HttpServer(int port, Router router) {
        this(port, router, null);
    }

    public HttpServer(int port, Router router, AuthMiddleware authMiddleware) {
        this(port, router, authMiddleware, null);
    }

    /**
     * @param authMiddleware null disables authentication entirely (local dev mode)
     * @param bindAddress interface to listen on; null = all interfaces
     */
    public HttpServer(int port, Router router, AuthMiddleware authMiddleware, InetAddress bindAddress) {
        this(port, router, authMiddleware, bindAddress, null);
    }

    /**
     * @param localOnlyGuard if non-null, checked before auth/routing on every request
     *        (used in dev mode, where there is no authentication)
     */
    public HttpServer(int port, Router router, AuthMiddleware authMiddleware, InetAddress bindAddress,
                      LocalOnlyGuard localOnlyGuard) {
        this.localOnlyGuard = localOnlyGuard;
        this.port = port;
        this.router = router;
        this.authMiddleware = authMiddleware;
        this.bindAddress = bindAddress;
    }

    /** Per-IP limit checked before auth on every request (e.g. login brute force). Call before start(). */
    public HttpServer withRateLimiter(RateLimiter rateLimiter) {
        this.rateLimiter = rateLimiter;
        return this;
    }

    /**
     * Slowloris protection. Call before start().
     *
     * @param maxConnectionsPerIp concurrent connections one client IP may hold; extra ones get 503
     * @param requestReadDeadlineMs total time allowed to receive a whole request (headers + body)
     */
    public HttpServer withConnectionLimits(int maxConnectionsPerIp, long requestReadDeadlineMs) {
        this.maxConnectionsPerIp = maxConnectionsPerIp;
        this.requestReadDeadlineMs = requestReadDeadlineMs;
        return this;
    }

    public void start() throws IOException {
        serverSocket = new ServerSocket(port, SOCKET_BACKLOG, bindAddress);
        threadPool = new ThreadPoolExecutor(WORKER_THREADS, WORKER_THREADS, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(WORK_QUEUE_SIZE));
        running = true;

        Thread acceptThread = new Thread(() -> {
            while (running) {
                try {
                    Socket clientSocket = serverSocket.accept();
                    dispatch(clientSocket);
                } catch (IOException e) {
                    if (running) {
                        logger.warn("Error accepting connection: {}", e.getMessage());
                    }
                }
            }
        });
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    // Each connection holds a worker while its request is read, so the pool is sized well above
    // what a single browser uses (~6 connections); idle/slow clients are bounded by the
    // per-IP cap and the read deadline rather than by the pool size.
    private static final int WORKER_THREADS = 64;
    private static final int WORK_QUEUE_SIZE = 128;
    private static final int SOCKET_BACKLOG = 50; // java.net.ServerSocket default
    static final int DEFAULT_MAX_CONNECTIONS_PER_IP = 16;
    static final long DEFAULT_REQUEST_READ_DEADLINE_MS = 30_000;
    private static final int REJECT_WRITE_TIMEOUT_MS = 1_000;

    /** Runs on the accept thread: enforce the per-IP cap, then hand the socket to a worker. */
    private void dispatch(Socket socket) {
        String clientIp = socket.getInetAddress().getHostAddress();
        if (!acquireConnection(clientIp)) {
            logger.warn("Rejecting connection from {}: more than {} concurrent connections", clientIp, maxConnectionsPerIp);
            reject(socket, HttpResponse.serviceUnavailable("too many connections"));
            return;
        }
        try {
            threadPool.execute(() -> {
                try {
                    handleConnection(socket, clientIp);
                } finally {
                    releaseConnection(clientIp);
                }
            });
        } catch (RejectedExecutionException e) {
            releaseConnection(clientIp);
            logger.warn("Rejecting connection from {}: server busy", clientIp);
            reject(socket, HttpResponse.serviceUnavailable("server busy"));
        }
    }

    /**
     * Increments and checks the per-IP count in one atomic {@code compute}, so a concurrent
     * release can never remove a counter that another connection has just taken.
     */
    private boolean acquireConnection(String clientIp) {
        boolean[] acquired = {false};
        connectionsPerIp.compute(clientIp, (ip, count) -> {
            int current = count == null ? 0 : count;
            if (current >= maxConnectionsPerIp) {
                return count;
            }
            acquired[0] = true;
            return current + 1;
        });
        return acquired[0];
    }

    private void releaseConnection(String clientIp) {
        connectionsPerIp.computeIfPresent(clientIp, (ip, count) -> count <= 1 ? null : count - 1);
    }

    private static void reject(Socket socket, HttpResponse response) {
        try {
            socket.setSoTimeout(REJECT_WRITE_TIMEOUT_MS);
            ResponseWriter.write(socket.getOutputStream(), response);
            socket.shutdownOutput();
        } catch (IOException ignored) {
        } finally {
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    /** Number of client IPs currently holding at least one connection (for tests). */
    int trackedClientCount() {
        return connectionsPerIp.size();
    }

    private void handleConnection(Socket socket, String clientIp) {
        HttpRequest request = null;
        HttpResponse response = null;
        long startTime = System.nanoTime();
        try {
            InputStream buffered = new BufferedInputStream(
                new DeadlineInputStream(socket.getInputStream(), socket, requestReadDeadlineMs));
            request = RequestParser.parse(buffered);

            RateLimiter limiter = rateLimiter;
            if (limiter != null) {
                HttpResponse limited = limiter.check(clientIp, request);
                if (limited != null) {
                    response = limited;
                    ResponseWriter.write(socket.getOutputStream(), response);
                    socket.shutdownOutput();
                    return;
                }
            }

            // Dev-mode guard (DNS rebinding / CSRF) when running without auth
            if (localOnlyGuard != null) {
                HttpResponse guardError = localOnlyGuard.check(request);
                if (guardError != null) {
                    response = guardError;
                    ResponseWriter.write(socket.getOutputStream(), response);
                    socket.shutdownOutput();
                    return;
                }
            }

            // Auth check
            if (authMiddleware != null) {
                HttpResponse authError = authMiddleware.enforceAuth(request);
                if (authError != null) {
                    response = authError;
                    ResponseWriter.write(socket.getOutputStream(), response);
                    socket.shutdownOutput();
                    return;
                }
            }

            response = router.route(request);
            ResponseWriter.write(socket.getOutputStream(), response);
            socket.shutdownOutput();
        } catch (SocketTimeoutException e) {
            response = HttpResponse.requestTimeout("Request timeout");
            try {
                ResponseWriter.write(socket.getOutputStream(), response);
                socket.shutdownOutput();
            } catch (IOException ignored) {}
        } catch (RequestTooLargeException e) {
            response = HttpResponse.payloadTooLarge("Request body too large");
            try {
                ResponseWriter.write(socket.getOutputStream(), response);
                socket.shutdownOutput();
            } catch (IOException ignored) {}
        } catch (IOException e) {
            response = HttpResponse.badRequest("Bad request");
            try {
                ResponseWriter.write(socket.getOutputStream(), response);
                socket.shutdownOutput();
            } catch (IOException ignored) {}
        } catch (Exception e) {
            logger.error("Unhandled exception processing request", e);
            response = HttpResponse.internalServerError("Internal server error");
            try {
                ResponseWriter.write(socket.getOutputStream(), response);
                socket.shutdownOutput();
            } catch (IOException ignored) {}
        } finally {
            long elapsedMs = (System.nanoTime() - startTime) / 1_000_000;
            RequestLogger.log(request, response, elapsedMs, clientIp);
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    public void stop() {
        running = false;
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException e) {
            logger.error("Error closing server socket: {}", e.getMessage());
        }
        if (threadPool != null) {
            threadPool.shutdown();
            try {
                if (!threadPool.awaitTermination(5, TimeUnit.SECONDS)) {
                    threadPool.shutdownNow();
                }
            } catch (InterruptedException e) {
                threadPool.shutdownNow();
            }
        }
    }

    public InetAddress getBindAddress() {
        return serverSocket != null ? serverSocket.getInetAddress() : bindAddress;
    }

    public int getPort() {
        return serverSocket != null ? serverSocket.getLocalPort() : port;
    }
}
