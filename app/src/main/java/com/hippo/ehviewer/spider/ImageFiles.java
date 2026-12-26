package com.hippo.ehviewer.spider;

import android.util.Log;
import androidx.annotation.Nullable;
import com.hippo.unifile.UniFile;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.UUID;

/** A page becomes visible under its final name only after a complete, closed write. */
public final class ImageFiles {
    private ImageFiles() {}

    public interface Progress {
        void onBytes(long received, int delta) throws IOException;
    }

    public static UniFile write(UniFile dir, String name, InputStream source, long expected,
                                @Nullable Progress progress) throws IOException {
        UniFile pending = stage(dir, source, expected, progress);
        try {
            publish(dir, pending, name, UUID.randomUUID().toString());
            return pending;
        } catch (IOException | RuntimeException failure) {
            discard(pending);
            throw failure;
        }
    }

    /** Stage a page without changing the previous file. Used for all-or-nothing ZIP batches. */
    public static UniFile stage(UniFile dir, InputStream source, long expected,
                                @Nullable Progress progress) throws IOException {
        UniFile pending = dir.createFile("eh-" + UUID.randomUUID() + ".part");
        if (pending == null) throw new IOException("Cannot create temporary image");
        boolean complete = false;
        try {
            long bytes;
            try (OutputStream out = pending.openOutputStream()) {
                bytes = transfer(source, out, expected, progress);
            }
            long stored = pending.length();
            // Some document providers report 0 for an unknown size.
            if ((stored > 0 || UniFile.isFileUri(pending.getUri())) && bytes != stored) {
                throw new EOFException("Incomplete image write");
            }
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            complete = true;
            return pending;
        } finally {
            if (!complete) discard(pending);
        }
    }

    // RawFile uses same-directory rename. DocumentsContract providers may refuse to overwrite.
    static void publish(UniFile dir, UniFile pending, String name, String id) throws IOException {
        if (UniFile.isFileUri(pending.getUri()) && pending.renameTo(name)) return;
        UniFile previous = dir.findFile(name);
        if (previous != null && (!previous.isFile() || !previous.renameTo("eh-" + id + ".bak"))) {
            throw new IOException("Cannot preserve previous image");
        }
        try {
            if (!pending.renameTo(name) || !name.equals(pending.getName())) {
                throw new IOException("Provider cannot publish requested name");
            }
        } catch (IOException | RuntimeException failure) {
            if (previous != null && !previous.renameTo(name)) {
                Log.w("ImageFiles", "Provider kept previous image as backup");
            }
            throw failure;
        }
        if (previous != null) discard(previous);
    }

    static void discard(UniFile file) {
        if (!file.delete()) Log.w("ImageFiles", "Cannot remove obsolete image");
    }

    /** Probe both ends of existing pages without decoding a full bitmap. */
    public static boolean isComplete(UniFile file) {
        try (InputStream in = file.openInputStream()) {
            byte[] header = new byte[12];
            DataInputStream data = new DataInputStream(in);
            data.readFully(header);
            if (in instanceof FileInputStream) {
                java.nio.channels.FileChannel channel = ((FileInputStream) in).getChannel();
                long length = channel.size();
                if (length >= 20) {
                    byte[] tail = new byte[8];
                    channel.position(length - tail.length);
                    data.readFully(tail);
                    return valid(header, tail, length);
                }
            }
            // Providers without a seekable length can report 0 for a readable document.
            return copyBody(in, null, header, -1, null) > 0;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static String extension(byte[] h) {
        if ((h[0] & 255) == 255 && (h[1] & 255) == 216 && (h[2] & 255) == 255) return ".jpg";
        if (java.nio.ByteBuffer.wrap(h).getLong() == 0x89504e470d0a1a0aL) return ".png";
        if (h[0] == 'G' && h[1] == 'I' && h[2] == 'F' && h[3] == '8') return ".gif";
        if (h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F'
                && h[8] == 'W' && h[9] == 'E' && h[10] == 'B' && h[11] == 'P') return ".webp";
        return "";
    }

    static String extension(InputStream in) throws IOException {
        byte[] header = new byte[12];
        new DataInputStream(in).readFully(header);
        String result = extension(header);
        if (result.isEmpty()) throw new IOException("Not an image");
        return result;
    }

    private static boolean valid(byte[] h, byte[] t, long length) {
        if (length < 20) return false;
        switch (extension(h)) {
            case ".jpg":
                return (t[6] & 255) == 255 && (t[7] & 255) == 217;
            case ".png":
                return length >= 45 && java.nio.ByteBuffer.wrap(t).getLong() == 0x49454e44ae426082L;
            case ".gif":
                return t[7] == 0x3b;
            case ".webp":
                long declared = java.nio.ByteBuffer.wrap(h).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(4) & 0xffffffffL;
                return declared + 8 == length;
            default:
                return false;
        }
    }

    static long transfer(InputStream in, OutputStream out, long expected,
                         @Nullable Progress progress) throws IOException {
        byte[] header = new byte[12];
        new DataInputStream(in).readFully(header);
        return copyBody(in, out, header, expected, progress);
    }

    private static long copyBody(InputStream in, @Nullable OutputStream out, byte[] header, long expected,
                                 @Nullable Progress progress) throws IOException {
        byte[] buffer = header;
        byte[] tail = new byte[8];
        long received = 0;
        int count = 12;
        do {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            if (out != null) out.write(buffer, 0, count);
            int keep = Math.min(count, tail.length);
            if (keep < tail.length) System.arraycopy(tail, keep, tail, 0, tail.length - keep);
            System.arraycopy(buffer, count - keep, tail, tail.length - keep, keep);
            received += count;
            if (progress != null) progress.onBytes(received, count);
            if (buffer == header) buffer = new byte[32 * 1024];
        } while ((count = in.read(buffer)) != -1);
        if (expected >= 0 && received != expected) throw new EOFException("Incomplete image response");
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        if (!valid(header, tail, received)) throw new IOException("Invalid or incomplete image");
        if (out != null) out.flush();
        return received;
    }
}
