package com.hippo.ehviewer.download

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.widget.ImageView
import com.hippo.ehviewer.ui.scene.download.part.LocalThumbnails
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class LocalThumbnailsTest {
    @Test(timeout = 10000) fun sharedWorkCannotOverwriteAReboundView() {
        val first = ImageView(RuntimeEnvironment.getApplication())
        val second = ImageView(RuntimeEnvironment.getApplication())
        val old = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        val fresh = Bitmap.createBitmap(15, 10, Bitmap.Config.ARGB_8888)
        val calls = AtomicInteger()
        val release = CountDownLatch(1)
        val thumbnails = LocalThumbnails()
        try {
            for (target in listOf(first, second)) {
                thumbnails.load(target, "old") {
                    calls.incrementAndGet()
                    release.await(4, TimeUnit.SECONDS)
                    old
                }
            }
            thumbnails.load(first, "new") { fresh }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
            while (first.drawable == null && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            release.countDown()
            while (second.drawable == null && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals(1, calls.get())
            assertSame(fresh, (first.drawable as BitmapDrawable).bitmap)
            assertSame(old, (second.drawable as BitmapDrawable).bitmap)
        } finally {
            release.countDown()
            thumbnails.close()
        }
    }
}
