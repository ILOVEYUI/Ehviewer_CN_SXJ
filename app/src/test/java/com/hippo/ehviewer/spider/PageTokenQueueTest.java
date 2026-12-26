package com.hippo.ehviewer.spider;

import static org.junit.Assert.*;
import android.util.SparseArray;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class PageTokenQueueTest {
    @Test(timeout = 10000) public void completionBeforeOrAfterWaitHasTheSameResult() throws Exception {
        PageTokenQueue queue = new PageTokenQueue();
        SparseArray<String> tokens = new SparseArray<>();
        try {
            for (int i = 0; i < 100; i++) {
                int page = i;
                FutureTask<String> request = new FutureTask<>(() -> queue.await(tokens, page));
                new Thread(request).start();
                assertEquals(page, queue.take());
                queue.complete(tokens, page, "ready");
                assertEquals("ready", request.get(2, TimeUnit.SECONDS));
                assertEquals("ready", queue.await(tokens, page));
            }
        } finally {
            queue.close();
        }
    }

    @Test(timeout = 10000) public void stoppingReleasesOutstandingRequests() throws Exception {
        PageTokenQueue queue = new PageTokenQueue();
        FutureTask<String> request = new FutureTask<>(() -> queue.await(new SparseArray<>(), 2));
        new Thread(request).start();
        assertEquals(2, queue.take());
        queue.close();
        assertNull(request.get(2, TimeUnit.SECONDS));
    }
}
