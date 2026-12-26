package com.hippo.ehviewer.download

import android.graphics.Bitmap
import android.os.Looper
import com.hippo.ehviewer.*
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.ehviewer.spider.SpiderInfo
import com.hippo.unifile.UniFile
import okhttp3.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = DatabaseBackupTest.App::class)
class ArchiveTransferTest {
    private val app = RuntimeEnvironment.getApplication()
    private val sample by lazy {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("1.png"))
            Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                .compress(Bitmap.CompressFormat.PNG, 100, zip)
            zip.closeEntry()
        }
        out.toByteArray()
    }

    @Before fun prepare() {
        Settings.initialize(app)
        AppConfig.initialize(app)
        EhDB.initialize(app)
        Settings.putDownloadLocation(UniFile.fromFile(File(app.filesDir, "downloads").apply { mkdirs() })!!)
    }

    private fun gallery(id: Long) = GalleryInfo().apply {
        gid = id
        title = "Test"
        token = "local"
        pages = 1
    }

    @Test fun staleCleanupDoesNotEraseTheNextTask() {
        val info = gallery(42)
        Settings.saveArchiverTask(101, info, "https://example.invalid/1", null)
        Settings.saveArchiverTask(102, info, "https://example.invalid/2", "label")
        Settings.clearArchiverTask(42, 101)
        assertEquals(102L, Settings.getArchiverDownloadId(42))
        assertEquals("label", Settings.getArchiverDownloadLabel(102))
        assertNull(Settings.getArchiverDownload(101))
    }

    @Test fun rangeMustMatchTheRequestedOffsetAndTotal() {
        assertEquals(500L, ArchiverDownloader.rangeTotal("bytes 100-499/500", 100, 400, 500))
        for (range in listOf("bytes 0-499/500", "bytes 100-498/500", "bytes 100-499/600", "")) {
            assertThrows(IOException::class.java) { ArchiverDownloader.rangeTotal(range, 100, 400, 500) }
        }
    }

    @Test fun incompleteGalleryKeepsTheZipAndDoesNotMarkItComplete() {
        val zip = File(app.cacheDir, "partial.zip").apply { writeBytes(sample) }
        val info = gallery(19).apply { pages = 2 }
        assertThrows(IOException::class.java) { ArchiverDownloadCompleter.importDownloadedZip(app, zip, info, 123L) }
        assertTrue(zip.isFile)
        assertTrue(EhDB.getAllDownloadInfo().isEmpty())
    }

    @Test fun laterPageFailureKeepsEveryOldPage() {
        val oldDir = File(app.cacheDir, "prior").apply { mkdirs() }
        val first = File(oldDir, "00000001.png").apply { writeText("old1") }
        val second = File(oldDir, "00000002.png").apply { writeText("old2") }
        val good = File(app.cacheDir, "ok.png")
        good.outputStream().use { Bitmap.createBitmap(3, 3, Bitmap.Config.ARGB_8888)
            .compress(Bitmap.CompressFormat.PNG, 100, it) }
        val bad = File(app.cacheDir, "bad.png").apply { writeBytes(good.readBytes().copyOf(24)) }
        assertThrows(IOException::class.java) {
            ArchiverDownloadCompleter.copyPages(listOf(good, bad), UniFile.fromFile(oldDir)!!)
        }
        assertEquals("old1", first.readText())
        assertEquals("old2", second.readText())
        assertEquals(2, oldDir.listFiles()!!.size)
    }

    @Test fun metadataFailureRollsBackAllPublishedPages() {
        val dir = File(app.cacheDir, "previous").apply { mkdirs() }
        val old = File(dir, "00000001.jpg").apply { writeText("old") }
        val page = File(app.cacheDir, "ok.png")
        page.outputStream().use { Bitmap.createBitmap(3, 3, Bitmap.Config.ARGB_8888)
            .compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertThrows(IOException::class.java) {
            ArchiverDownloadCompleter.copyPages(listOf(page, page), UniFile.fromFile(dir)!!) {
                throw IOException("metadata write failed")
            }
        }
        assertEquals("old", old.readText())
        assertEquals(1, dir.listFiles()!!.size)
    }

    @Test(timeout = 20000) fun failedImportResumesFromCompleteZipWithoutAnotherTransfer() {
        val bytes = sample
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val downloader = ArchiverDownloader(app, OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            Response.Builder().protocol(Protocol.HTTP_1_1).request(chain.request()).code(200).message("ok")
                .body(ResponseBody.create(MediaType.parse("application/zip"), bytes)).build()
        }.build())
        val info = gallery(300)
        val blocker = File(app.filesDir, "downloads/blocked").apply { writeText("original") }
        assertEquals(blocker.parentFile!!.absolutePath, Settings.getDownloadLocation()!!.uri.path)
        EhDB.putDownloadDirname(info.gid, "blocked")
        downloader.start(app, info, "https://example.invalid/archive",
            ArchiverDownloadCompleter.createFileName(info.title, info.gid))
        fun waitUntil(done: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(7)
            while (!done() && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertTrue(done())
        }
        waitUntil { downloader.getProgress(info.gid)?.paused == true }
        assertTrue(EhDB.getAllDownloadInfo().isEmpty())
        assertEquals("original", blocker.readText())
        assertTrue(blocker.renameTo(File(app.cacheDir, "saved-original")))
        downloader.resume(info.gid)
        waitUntil { downloader.getProgress(info.gid) == null }
        assertEquals(1, calls.get())
        assertEquals(DownloadInfo.STATE_FINISH, EhDB.getAllDownloadInfo().single().state)
    }

    @Test(timeout = 20000) fun cancellingOneSameTitleTaskDoesNotStopTheOther() {
        val bothStarted = CountDownLatch(2)
        val allow = CountDownLatch(1)
        val bytes = sample
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            bothStarted.countDown()
            check(allow.await(10, TimeUnit.SECONDS))
            Response.Builder().protocol(Protocol.HTTP_1_1).request(chain.request()).code(200).message("ok")
                .body(ResponseBody.create(MediaType.parse("application/zip"), bytes)).build()
        }.build()
        val downloader = ArchiverDownloader(app, client)
        val first = gallery(11)
        val other = gallery(12)
        for (g in listOf(first, other)) {
            downloader.start(app, g, "https://example.invalid/archive", ArchiverDownloadCompleter.createFileName(g.title, g.gid), "test")
        }
        try {
            assertTrue(bothStarted.await(7, TimeUnit.SECONDS))
            downloader.cancel(first.gid)
            assertTrue(downloader.hasRunningTasks())
            assertNull(downloader.getProgress(first.gid))
        } finally {
            allow.countDown()
        }
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (downloader.getProgress(other.gid) != null && System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertFalse(downloader.hasRunningTasks())
        val result = EhDB.getAllDownloadInfo().single()
        assertEquals(12L, result.gid)
        assertEquals("test", result.label)
        assertEquals(DownloadInfo.STATE_FINISH, result.state)
        assertEquals(1, SpiderInfo.getSpiderInfo(other).pages)
        assertTrue(Settings.pendingArchiverTasks().isEmpty())
    }
}
