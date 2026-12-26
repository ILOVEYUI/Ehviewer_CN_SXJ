package com.hippo.ehviewer.spider;

import android.util.SparseArray;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** The coordinator blocks on requests. Workers wait on the token map, never on an event alone. */
final class PageTokenQueue {
    private final LinkedBlockingQueue<Integer> requests = new LinkedBlockingQueue<>();
    private boolean closed;

    int take() throws InterruptedException {
        return requests.take();
    }

    synchronized String await(SparseArray<String> tokens, int page) throws InterruptedException {
        if (!closed && tokens.get(page) == null) {
            requests.add(page);
            long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(2);
            while (!closed && tokens.get(page) == null) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) return SpiderInfo.TOKEN_FAILED;
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
        }
        return closed ? null : tokens.get(page);
    }

    synchronized void complete(SparseArray<String> tokens, int page, String token) {
        if (tokens.get(page) == null) tokens.put(page, token);
        notifyAll();
    }

    synchronized void close() {
        closed = true;
        requests.clear();
        notifyAll();
    }
}
