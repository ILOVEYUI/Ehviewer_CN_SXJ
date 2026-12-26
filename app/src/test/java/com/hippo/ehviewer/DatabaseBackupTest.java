package com.hippo.ehviewer;

import static org.junit.Assert.*;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.os.Handler;
import android.os.Looper;

import com.hippo.ehviewer.dao.DaoMaster;
import java.io.File;
import java.nio.file.Files;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(application = DatabaseBackupTest.App.class)
public class DatabaseBackupTest {
    public static class App extends EhApplication {
        @Override public void onCreate() { /* No native reader or background services in database tests. */ }
    }

    private App app;
    private File backup;
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Before public void init() {
        app = (App) RuntimeEnvironment.getApplication();
        Settings.initialize(app);
        EhDB.initialize(app);
        backup = new File(app.getCacheDir(), "backup.db");
    }

    private SQLiteDatabase live() {
        return SQLiteDatabase.openDatabase(app.getDatabasePath("eh.db").getPath(), null, 0);
    }

    private static long rows(SQLiteDatabase db, String table) {
        return DatabaseUtils.longForQuery(db, "SELECT count(*) FROM " + table, null);
    }

    @Test public void exportAndRepeatedImportPreserveAllUserTables() throws Exception {
        try (SQLiteDatabase db = live()) {
            db.execSQL("INSERT INTO Black_List (BADGAYNAME, MODE) VALUES('fixture',1)");
            db.execSQL("INSERT INTO Gallery_Tags (GID, LOCATION) VALUES(121,'xyz')");
            db.execSQL("INSERT INTO BOOKMARKS (GID,CATEGORY,RATING,PAGE,TIME) VALUES(122,1,0,4,1)");
            db.execSQL("INSERT INTO DOWNLOADS (GID,CATEGORY,RATING,STATE,LEGACY,TIME) VALUES(123,1,0,0,0,1)");
            db.execSQL("INSERT INTO DOWNLOAD_DIRNAME (GID,DIRNAME) VALUES(123,'old')");
            assertTrue(EhDB.exportDB(app, backup));
            try (SQLiteDatabase copy = SQLiteDatabase.openDatabase(backup.getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
                for (String table : new String[]{"Black_List","Gallery_Tags","BOOKMARKS","DOWNLOADS","DOWNLOAD_DIRNAME"}) {
                    assertEquals(table, 1, rows(copy, table));
                }
            }
            byte[] before = Files.readAllBytes(backup.toPath());
            db.execSQL("DELETE FROM Black_List");
            db.execSQL("DELETE FROM Gallery_Tags");
            db.execSQL("DELETE FROM BOOKMARKS");
            db.execSQL("UPDATE DOWNLOAD_DIRNAME SET DIRNAME='new'");
            for (int i = 0; i < 2; i++) assertNull(EhDB.importDB(app, backup, handler));
            assertEquals(1, rows(db, "BOOKMARKS WHERE GID=122 AND PAGE=4"));
            assertEquals(1, rows(db, "Gallery_Tags WHERE GID=121 AND LOCATION='xyz'"));
            assertEquals(1, rows(db, "Black_List"));
            assertEquals("new", EhDB.getDownloadDirname(123));
            assertArrayEquals(before, Files.readAllBytes(backup.toPath()));
        }
    }

    @Test public void importingALargeHistoryDoesNotTrimEitherLibrary() throws Exception {
        try (SQLiteDatabase db = live()) {
            db.beginTransaction();
            try {
                for (int i = 1; i <= 500; i++) {
                    db.execSQL("INSERT INTO HISTORY(GID,CATEGORY,RATING,MODE,TIME) VALUES(?,0,0,0,?)",
                            new Object[]{i, i});
                }
                db.execSQL("INSERT INTO DOWNLOAD_DIRNAME(GID,DIRNAME) VALUES(777,'standalone')");
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            assertTrue(EhDB.exportDB(app, backup));
            db.execSQL("DELETE FROM HISTORY");
            db.execSQL("DELETE FROM DOWNLOAD_DIRNAME");
            db.execSQL("INSERT INTO HISTORY(GID,CATEGORY,RATING,MODE,TIME) VALUES(901,0,0,0,0)");
            assertNull(EhDB.importDB(app, backup, handler));
            assertEquals(501, rows(db, "HISTORY"));
            assertEquals("standalone", EhDB.getDownloadDirname(777));
            assertTrue(Settings.getHistoryInfoSize() >= 501);
        }
    }

    @Test public void midMergeFailureRollsBackRowsAndLeavesSourceUntouched() throws Exception {
        try (SQLiteDatabase db = live()) {
            db.execSQL("INSERT INTO DOWNLOAD_LABELS VALUES(1,'fixture',1)");
            db.execSQL("INSERT INTO BOOKMARKS (GID,CATEGORY,RATING,PAGE,TIME) VALUES(99,0,0,1,1)");
            assertTrue(EhDB.exportDB(app, backup));
            db.execSQL("DELETE FROM DOWNLOAD_LABELS");
            db.execSQL("DELETE FROM BOOKMARKS");
            db.execSQL("CREATE TRIGGER fail_bookmark BEFORE INSERT ON BOOKMARKS BEGIN SELECT RAISE(ABORT,'test write error'); END");
            byte[] before = Files.readAllBytes(backup.toPath());
            assertNotNull(EhDB.importDB(app, backup, handler));
            assertEquals(0L, rows(db, "DOWNLOAD_LABELS"));
            assertTrue(EhDB.getAllDownloadLabelList().isEmpty());
            assertArrayEquals(before, Files.readAllBytes(backup.toPath()));
        }
    }

    @Test public void importingCsvFiltersDuplicatesBeforeUpdatingTheVisibleLibrary() {
        com.hippo.ehviewer.client.data.GalleryInfo gallery = new com.hippo.ehviewer.client.data.GalleryInfo();
        gallery.gid = 77;
        gallery.title = "row";
        assertEquals(1, EhDB.importDownloadList(java.util.Arrays.asList(gallery, gallery)).size());
        assertTrue(EhDB.importDownloadList(java.util.Collections.singletonList(gallery)).isEmpty());
        assertEquals(77L, EhDB.getAllDownloadInfo().get(0).gid);
    }

    @Test public void missingTablesDoNotLeakEarlierRowsToStorageOrMemory() {
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(backup, null)) {
            db.setVersion(DaoMaster.SCHEMA_VERSION);
            db.execSQL("CREATE TABLE DOWNLOAD_LABELS (_id INTEGER PRIMARY KEY, LABEL TEXT, TIME INTEGER NOT NULL)");
            db.execSQL("INSERT INTO DOWNLOAD_LABELS VALUES (1,'partial',5)");
        }
        assertNotNull(EhDB.importDB(app, backup, handler));
        assertTrue(EhDB.getAllDownloadLabelList().isEmpty());
        assertFalse(EhApplication.getDownloadManager(app).containLabel("partial"));
    }

    @Test public void legacyColumnRepairSucceedsOnFirstRead() {
        try (SQLiteDatabase db = live()) {
            db.execSQL("ALTER TABLE DOWNLOADS RENAME TO original");
            db.execSQL("CREATE TABLE DOWNLOADS AS SELECT GID,TOKEN,TITLE,TITLE_JPN,THUMB,CATEGORY,POSTED," +
                    "UPLOADER,RATING,SIMPLE_LANGUAGE,STATE,LEGACY,TIME,LABEL FROM original");
            db.execSQL("INSERT INTO DOWNLOADS (GID,CATEGORY,RATING,STATE,LEGACY,TIME) VALUES(55,0,0,0,0,0)");
            assertEquals(55, EhDB.getAllDownloadInfo().get(0).gid);
        }
    }
}
