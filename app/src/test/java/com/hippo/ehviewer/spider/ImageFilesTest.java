package com.hippo.ehviewer.spider;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import com.hippo.unifile.UniFile;
import java.io.*;
import java.nio.file.Files;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class ImageFilesTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();
    private final byte[] old = {42, 43, 44};
    private byte[] image;
    private File target;
    private UniFile dir;

    @Before public void prepare() throws Exception {
        target = folder.newFile("00000001.png");
        Files.write(target.toPath(), old);
        dir = UniFile.fromFile(folder.getRoot());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, bytes);
        image = bytes.toByteArray();
    }

    @Test public void partialResponseKeepsPreviousPage() throws Exception {
        assertThrows(IOException.class, () -> ImageFiles.write(dir, target.getName(),
                new ByteArrayInputStream(image), image.length + 1, null));
        assertArrayEquals(old, Files.readAllBytes(target.toPath()));
        assertEquals(1, folder.getRoot().list().length);
    }

    @Test public void cancellationRejectsEvenAnUnknownLengthResponse() throws Exception {
        assertThrows(InterruptedIOException.class, () -> ImageFiles.write(dir, target.getName(),
                new ByteArrayInputStream(image), -1, (done, delta) -> { throw new InterruptedIOException(); }));
        assertArrayEquals(old, Files.readAllBytes(target.toPath()));
        assertEquals(1, folder.getRoot().list().length);
    }

    @Test public void textResponseIsNotAnImage() throws Exception {
        assertThrows(IOException.class, () -> ImageFiles.write(dir, target.getName(),
                new ByteArrayInputStream("<html>error</html>".getBytes()), -1, null));
        assertArrayEquals(old, Files.readAllBytes(target.toPath()));
    }

    @Test public void missingTrailerWithoutADeclaredLengthDoesNotReplaceAnOldPage() throws Exception {
        byte[] truncated = java.util.Arrays.copyOf(image, image.length - 12);
        assertThrows(IOException.class, () -> ImageFiles.write(dir, target.getName(),
                new ByteArrayInputStream(truncated), -1, null));
        assertArrayEquals(old, Files.readAllBytes(target.toPath()));
        Files.write(target.toPath(), truncated);
        assertFalse(ImageFiles.isComplete(UniFile.fromFile(target)));
        Files.write(target.toPath(), image);
        assertTrue(ImageFiles.isComplete(UniFile.fromFile(target)));
    }

    @Test public void cacheWriteFailureLeavesTheOldEntryReadable() throws Exception {
        com.hippo.beerbelly.SimpleDiskCache cache =
                new com.hippo.beerbelly.SimpleDiskCache(folder.newFolder(), 1024 * 1024);
        assertTrue(cache.put("page", new ByteArrayInputStream(image)));
        assertThrows(IOException.class, () -> cache.write("page", out -> {
            out.write(old);
            throw new IOException("interrupted");
        }));
        com.hippo.streampipe.InputStreamPipe pipe = cache.getInputStreamPipe("page");
        assertNotNull(pipe);
        pipe.obtain();
        try {
            assertArrayEquals(image, pipe.open().readAllBytes());
        } finally {
            pipe.close();
            pipe.release();
        }
    }

    @Test public void successReplacesOnlyTheRequestedFile() throws Exception {
        UniFile result = ImageFiles.write(dir, target.getName(), new ByteArrayInputStream(image), image.length, null);
        assertEquals(target.getName(), result.getName());
        assertArrayEquals(image, Files.readAllBytes(target.toPath()));
        assertEquals(1, folder.getRoot().list().length);
    }
}
