package com.hippo.ehviewer.spider;

import android.graphics.Bitmap;
import android.util.SparseArray;
import com.hippo.ehviewer.*;
import com.hippo.ehviewer.client.data.GalleryInfo;
import com.hippo.unifile.UniFile;

import java.io.*;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(application = DatabaseBackupTest.App.class)
public class DownloadStorageTest {
    private final GalleryInfo info = new GalleryInfo();
    private byte[] data;
    private SpiderDen den;

    @Before public void prepare() throws Exception {
        android.app.Application app = RuntimeEnvironment.getApplication();
        AppConfig.initialize(app);
        Settings.initialize(app);
        EhDB.initialize(app);
        File root = new File(app.getFilesDir(), "downloads");
        assertTrue(root.isDirectory() || root.mkdir());
        Settings.putDownloadLocation(UniFile.fromFile(root));
        SpiderDen.initialize(app);
        info.gid = 77;
        info.token = "demo";
        info.title = "fixture";
        EhDB.putDownloadDirname(info.gid, "gallery");
        den = new SpiderDen(info);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, bytes);
        data = bytes.toByteArray();
    }

    @Test public void cachedPageMustReachDiskBeforeItCountsForDownload() throws Exception {
        den.setMode(SpiderQueen.MODE_READ);
        assertFalse(den.writeImage(0, ".png", false, new ByteArrayInputStream(data), data.length, null));
        assertTrue(den.containsExistingImage(0, SpiderQueen.MODE_READ));
        den.setMode(SpiderQueen.MODE_DOWNLOAD);
        assertTrue(den.prepareDownloadStorage());
        assertFalse(den.containsExistingImage(0, SpiderQueen.MODE_DOWNLOAD));
        assertTrue(den.ensureDownloaded(0));
        den.removeFromCache(0);
        assertTrue(den.containsExistingImage(0, SpiderQueen.MODE_DOWNLOAD));
        try (InputStream in = SpiderDen.findImageFile(den.getDownloadDir(), 0).openInputStream()) {
            assertArrayEquals(data, in.readAllBytes());
        }
    }

    @Test public void badOlderExtensionCannotMaskAValidNewPage() throws Exception {
        den.setMode(SpiderQueen.MODE_DOWNLOAD);
        assertTrue(den.prepareDownloadStorage());
        UniFile dir = den.getDownloadDir();
        try (OutputStream out = dir.createFile("00000001.jpg").openOutputStream()) { out.write(1); }
        assertFalse(den.containsExistingImage(0, SpiderQueen.MODE_DOWNLOAD));
        assertTrue(den.writeImage(0, ".png", false, new ByteArrayInputStream(data), data.length, null));
        assertEquals("00000001.png", SpiderDen.findImageFile(dir, 0).getName());
        assertThrows(IOException.class, () -> den.writeImage(0, ".png", true,
                new ByteArrayInputStream(data), data.length + 1, null));
        try (InputStream in = SpiderDen.findImageFile(dir, 0).openInputStream()) {
            assertArrayEquals(data, in.readAllBytes());
        }
    }

    @Test public void savedMetadataRetainsProgressAndSparseTokens() throws Exception {
        den.setMode(SpiderQueen.MODE_DOWNLOAD);
        assertTrue(den.prepareDownloadStorage());
        SpiderInfo meta = new SpiderInfo();
        meta.gid = info.gid;
        meta.token = info.token;
        meta.pages = 101;
        meta.startPage = 38;
        meta.pTokenMap = new SparseArray<>();
        meta.pTokenMap.put(100, "token");
        meta.writeToDirectory(den.getDownloadDir());
        SpiderInfo read = SpiderInfo.read(den.getDownloadDir().findFile(SpiderQueen.SPIDER_INFO_FILENAME));
        assertEquals(38, read.startPage);
        assertEquals("token", read.pTokenMap.get(100));
    }
}
