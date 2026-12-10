package com.bookshelf.framework.http;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;

/**
 * Bounds the <em>total</em> time spent reading a request, not just the gap between bytes.
 * A plain {@code SO_TIMEOUT} lets a slowloris client hold a worker forever by sending one
 * byte just before each timeout; here every read only gets whatever is left of the deadline.
 */
final class DeadlineInputStream extends FilterInputStream {

    private final Socket socket;
    private final long deadlineNanos;

    DeadlineInputStream(InputStream in, Socket socket, long timeoutMs) {
        super(in);
        this.socket = socket;
        this.deadlineNanos = System.nanoTime() + timeoutMs * 1_000_000L;
    }

    private void armTimeout() throws IOException {
        long remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L;
        if (remainingMs <= 0) {
            throw new SocketTimeoutException("request read deadline exceeded");
        }
        socket.setSoTimeout((int) Math.min(remainingMs, Integer.MAX_VALUE));
    }

    @Override
    public int read() throws IOException {
        armTimeout();
        return super.read();
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        armTimeout();
        return super.read(b, off, len);
    }
}
