package com.hippo.lib.image

import android.graphics.Bitmap
import com.hippo.lib.glview.image.ImageWrapper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ImageLifetimeTest {
    @Test fun cachedDrawableRemainsValidWhileTheViewHoldsIt() {
        val b = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
        val image = Image.create(b)!!
        assertTrue(image.obtain())
        val viewDrawable = image.getDrawable() as android.graphics.drawable.BitmapDrawable
        image.release()
        assertFalse(viewDrawable.bitmap.isRecycled)
    }

    @Test fun lastReleaseCannotBeReacquired() {
        val b = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        val image = Image.create(b)!!
        val first = ImageWrapper(image)
        val second = ImageWrapper(image)
        assertTrue(first.obtain())
        assertTrue(second.obtain())
        first.release()
        assertFalse(b.isRecycled)
        second.release()
        assertTrue(b.isRecycled)
        assertTrue(first.isRecycled)
        assertFalse(second.obtain())
        assertFalse(image.obtain())
        second.release()
        assertTrue(image.isRecycled)
    }
}
