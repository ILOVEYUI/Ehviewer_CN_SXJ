package com.hippo.ehviewer.download

import com.hippo.ehviewer.DatabaseBackupTest
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.ehviewer.ui.scene.download.part.DownloadPaginationController
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = DatabaseBackupTest.App::class)
class DownloadLibraryTest {
    private lateinit var manager: DownloadManager
    @Before fun init() {
        val app = RuntimeEnvironment.getApplication()
        Settings.initialize(app)
        EhDB.initialize(app)
        manager = EhApplication.getDownloadManager(app)
    }

    @Test fun pagingNeverRepeatsOrLosesItemsWhenCrossing500() {
        val items = ArrayList<DownloadInfo>()
        val pages = DownloadPaginationController(object : DownloadPaginationController.Host {
            override val list = items
            override val notifyAdapter = null
            override val recyclerView = null
        })
        for (size in listOf(499, 500, 501, 1000)) {
            items.clear()
            repeat(size) { items.add(DownloadInfo(it.toLong())) }
            for (count in pages.perPageCountChoices) {
                pages.pageSize = count
                val visible = ArrayList<Long>()
                val last = if (size < 500) 1 else (size + count - 1) / count
                for (page in 1..last) {
                    pages.indexPage = page
                    val list = pages.currentPageList
                    assertEquals(list.first().gid, items[pages.positionInList(0)].gid)
                    for (item in list) visible.add(item.gid)
                }
                assertEquals(items.map { it.gid }, visible)
            }
        }
        pages.pageSize = 100
        pages.indexPage = 10
        items.subList(500, 1000).clear()
        assertEquals(400L, pages.currentPageList.first().gid)
        pages.isCanPagination = false
        assertEquals(500, pages.currentPageList.size)
        assertEquals(0, pages.positionInList(0))
    }

    @Test fun countersTrackMoveAndDelete() {
        manager.addLabel("a")
        manager.addLabel("b")
        manager.addDownload(GalleryInfo().apply { gid = 404 }, "a", DownloadInfo.STATE_FINISH)
        manager.changeLabel(listOf(manager.getDownloadInfo(404)), "b")
        assertEquals(0L, manager.getLabelCount("a"))
        assertEquals(1L, manager.getLabelCount("b"))
        manager.deleteDownload(404)
        assertEquals(0L, manager.getLabelCount("b"))
    }

    @Test fun completingArchiveUpdatesExistingGalleryAndItsGroup() {
        val gallery = GalleryInfo().apply { gid = 100; pages = 3 }
        manager.addLabel("archive")
        manager.addDownload(gallery, null, DownloadInfo.STATE_FAILED)
        manager.addDownload(gallery, "archive", DownloadInfo.STATE_FINISH)
        val row = EhDB.getAllDownloadInfo().single()
        assertEquals(DownloadInfo.STATE_FINISH, row.state)
        assertEquals("archive", row.label)
        assertEquals(1L, manager.getLabelCount("archive"))
    }

    @Test fun oneTreeGrantCoversFiveHundredAndTwentyFilesWithoutChangingTheirIdentity() {
        val tree = android.net.Uri.parse("content://library/tree/primary%3ABooks")
        val children = (1..520).map { number ->
            val id = "primary:Books/$number.cbz"
            val direct = android.provider.DocumentsContract.buildDocumentUri("library", id)
            val child = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, id)
            assertEquals(ArchiveAccess.key(direct.toString()), ArchiveAccess.key(child.toString()))
            child
        }
        assertEquals(1, children.map(ArchiveAccess::grant).distinct().size)
        assertEquals(520, children.map { ArchiveAccess.key(it.toString()) }.distinct().size)
        assertEquals(tree, ArchiveAccess.grant(children.first()))
        assertNotEquals(ArchiveAccess.key("content://other/document/one"), ArchiveAccess.key("content://library/document/one"))
    }

    @Test fun reconnectingTheSameLibraryEntryKeepsProgress() {
        val app = RuntimeEnvironment.getApplication()
        val record = DownloadInfo(63).apply { archiveUri = "content://library/document/old" }
        manager.addDownload(listOf(record))
        val old = com.hippo.ehviewer.gallery.ArchiveGalleryProvider(app, android.net.Uri.parse(record.archiveUri), 63)
        Settings.recordArchivePage(63, 11, 20)
        assertEquals(11, old.startPage)
        val next = android.net.Uri.parse("content://library/document/new")
        ArchiveAccess.relink(app, manager, mapOf(record to next))
        assertEquals(11, com.hippo.ehviewer.gallery.ArchiveGalleryProvider(app, next, 63).startPage)
        assertEquals(0, com.hippo.ehviewer.gallery.ArchiveGalleryProvider(app, next, -1).startPage)
        assertEquals("content://library/document/new", EhDB.getAllDownloadInfo().single().archiveUri)
    }

    @Test fun failedInsertLeavesNoGhostArchive() {
        val app = RuntimeEnvironment.getApplication()
        android.database.sqlite.SQLiteDatabase.openDatabase(app.getDatabasePath("eh.db").path, null, 0).use {
            it.execSQL("CREATE TRIGGER fail_download BEFORE INSERT ON DOWNLOADS BEGIN SELECT RAISE(ABORT,'test failure'); END")
        }
        val row = DownloadInfo(19).apply { archiveUri = "content://fixture.invalid/one" }
        assertThrows(android.database.sqlite.SQLiteException::class.java) { manager.addDownload(listOf(row)) }
        assertTrue(manager.allDownloadInfoList.isEmpty())
        assertNull(manager.findArchive(row.archiveUri))
    }

    @Test fun sameDocumentWithTwoIdsIsImportedOnce() {
        val records = listOf(181L, 182L).map {
            DownloadInfo(it).apply { archiveUri = "content://fixture.invalid/one" }
        }
        manager.addDownload(records)
        assertEquals(1, manager.allDownloadInfoList.size)
        assertEquals(1, EhDB.getAllDownloadInfo().size)
    }
}
