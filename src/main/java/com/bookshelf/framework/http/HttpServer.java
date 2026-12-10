package com.bookshelf.framework.http;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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

    public void start() throws IOException {
        serverSocket = new ServerSocket(port, SOCKET_BACKLOG, bindAddress);
        threadPool = Executors.newFixedThreadPool(THREAD_POOL_SIZE);
        running = true;

        Thread acceptThread = new Thread(() -> {
            while (running) {
                try {
                    Socket clientSocket = serverSocket.accept();
                    threadPool.submit(() -> handleConnection(clientSocket));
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

    private static final int THREAD_POOL_SIZE = 10;
    private static final int SOCKET_BACKLOG = 50; // java.net.ServerSocket default
    private static final int READ_TIMEOUT_MS = 30_000;

    private void handleConnection(Socket socket) {
        HttpRequest request = null;
        HttpResponse response = null;
        long startTime = System.nanoTime();
        String clientIp = socket.getInetAddress().getHostAddress();
        try {
            socket.setSoTimeout(READ_TIMEOUT_MS);
            InputStream buffered = new BufferedInputStream(socket.getInputStream());
            request = RequestParser.parse(buffered);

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
