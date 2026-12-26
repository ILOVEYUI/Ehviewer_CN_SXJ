package com.hippo.ehviewer.download

import android.content.Context
import android.util.Log
import android.util.SparseArray
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.gallery.GalleryProvider2
import com.hippo.ehviewer.spider.ImageFiles
import com.hippo.ehviewer.spider.SpiderDen
import com.hippo.ehviewer.spider.SpiderInfo
import com.hippo.ehviewer.spider.SpiderQueen
import com.hippo.lib.yorozuya.FileUtils as YorozuyaFileUtils
import com.hippo.lib.yorozuya.StringUtils
import com.hippo.lib.yorozuya.Utilities
import com.hippo.unifile.UniFile
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

object ArchiverDownloadCompleter {
    private const val TAG = "ArchiverDownloadCompleter"
    private const val EXTRACT_BUFFER_SIZE = 8192

    @JvmStatic
    fun createFileName(name: String?, gid: Long): String {
        val suffix = "-$gid"
        // Leave room for "-<taskId>.zip" and never truncate the gallery identifier.
        val title = YorozuyaFileUtils.sanitizeFilename(name.orEmpty()).ifBlank { "archiver" }
        return truncateUtf8ToMaxBytes(title, 255 - suffix.length - 25) + suffix
    }

    /** Executed by the transfer worker. The original ZIP stays available on import failure. */
    internal fun importDownloadedZip(context: Context, zip: File, info: GalleryInfo, taskId: Long): Int {
        val work = File(context.cacheDir, "archive-${info.gid}-$taskId")
        try {
            // A partial ZIP can have readable entries but no central directory.
            ZipFile(zip).use { if (it.size() == 0) throw IOException("Empty archive") }
            if (!unzipArchive(zip, work)) throw IOException("Cannot unpack archive")
            val images = work.listFiles()?.sortedBy { it.name } ?: throw IOException("Cannot list pages")
            if (images.isEmpty() || (info.pages > 0 && images.size != info.pages)) {
                throw IOException("Wrong page count: ${images.size}/${info.pages}")
            }

            val den = SpiderDen(info)
            den.setMode(SpiderQueen.MODE_DOWNLOAD)
            if (!den.prepareDownloadStorage()) throw IOException("Cannot prepare download directory")
            val dir = den.getDownloadDir() ?: throw IOException("Missing download directory")
            // Persist enough information to open the complete download offline.
            val metadata = SpiderInfo.read(dir.findFile(SpiderQueen.SPIDER_INFO_FILENAME))
                ?.takeIf { it.gid == info.gid && it.token == info.token }
                ?: SpiderInfo().apply {
                    gid = info.gid
                    token = info.token
                }
            metadata.pages = images.size
            if (metadata.pTokenMap == null) metadata.pTokenMap = SparseArray()
            copyPages(images, dir) { metadata.writeToDirectory(dir) }
            for (index in images.indices) den.removeFromCache(index)
            return images.size
        } finally {
            if (work.exists()) deleteTempDir(work)
        }
    }

    class PageFailure(val page: Int, val count: Int, cause: Exception) :
        IOException("Archive page $page of $count failed", cause)

    /** Stage every page before changing a live gallery. Preserve old names until metadata commits. */
    internal fun copyPages(images: List<File>, dir: UniFile, commitMetadata: () -> Unit = {}) {
        val staged = ArrayList<UniFile>(images.size)
        val backups = mutableListOf<Pair<UniFile, String>>()
        val batch = java.util.UUID.randomUUID()
        var page = 0
        var committed = false
        try {
            for ((index, source) in images.withIndex()) {
                page = index + 1
                source.inputStream().use { staged.add(ImageFiles.stage(dir, it, source.length(), null)) }
            }
            for ((index, pending) in staged.withIndex()) {
                page = index + 1
                val name = SpiderDen.generateImageFilename(index, getImageExtension(images[index].name))
                for (ext in GalleryProvider2.SUPPORT_IMAGE_EXTENSIONS) {
                    val oldName = SpiderDen.generateImageFilename(index, ext)
                    val previous = dir.findFile(oldName) ?: continue
                    if (!previous.isFile || !previous.renameTo("eh-$batch-$oldName.bak")) {
                        throw IOException("Cannot preserve $oldName")
                    }
                    backups.add(previous to oldName)
                }
                if (!pending.renameTo(name) || pending.name != name) throw IOException("Cannot publish $name")
            }
            commitMetadata()
            committed = true
        } catch (e: Exception) {
            throw PageFailure(page, images.size, e)
        } finally {
            if (committed) {
                for ((old, _) in backups) if (!old.delete()) Log.w(TAG, "Cannot remove old archive page")
            } else {
                for (pending in staged) if (!pending.delete()) Log.w(TAG, "Cannot clean staged page")
                for ((old, name) in backups.asReversed()) {
                    if (!old.renameTo(name)) Log.w(TAG, "Previous page retained under its backup name")
                }
            }
        }
    }

    /**
     * 把档案解压到短文件名，避免 zip 内的长标题目录超过单级路径 255 字节。
     * 图片按条目顺序写成 %08d + 扩展名，非图片、目录和包含 ".." 的条目跳过。
     */
    @JvmStatic
    internal fun unzipArchive(zipFile: File, destDir: File): Boolean {
        if (destDir.exists() && !YorozuyaFileUtils.delete(destDir)) {
            Log.e(TAG, "Failed to delete leftover temp dir: ${destDir.path}")
            return false
        }
        if (!destDir.mkdirs() && !destDir.isDirectory) {
            Log.e(TAG, "Failed to create temp dir: ${destDir.path}")
            return false
        }
        var imageIndex = 0
        try {
            ZipInputStream(FileInputStream(zipFile)).use { inZip ->
                while (true) {
                    val entry = inZip.nextEntry ?: break
                    val name = entry.name ?: continue
                    if (entry.isDirectory || name.contains("..")) {
                        continue
                    }
                    val baseName = entryBaseName(name)
                    if (baseName.isEmpty() || !isSupportedImageName(baseName)) {
                        continue
                    }
                    val extension = getImageExtension(baseName)
                    val outFile = File(
                        destDir,
                        String.format(Locale.US, "%08d%s", imageIndex + 1, extension)
                    )
                    try {
                        FileOutputStream(outFile).use { output ->
                            val buffer = ByteArray(EXTRACT_BUFFER_SIZE)
                            while (true) {
                                val read = inZip.read(buffer)
                                if (read == -1) {
                                    break
                                }
                                output.write(buffer, 0, read)
                            }
                            output.flush()
                        }
                    } catch (e: Exception) {
                        deleteTempDir(destDir)
                        Log.e(TAG, "Failed to extract archive entry to: ${outFile.path}", e)
                        return false
                    }
                    imageIndex++
                }
            }
        } catch (e: Exception) {
            deleteTempDir(destDir)
            Log.e(TAG, "Failed to unzip archive: ${zipFile.path}", e)
            return false
        }
        if (imageIndex == 0) {
            deleteTempDir(destDir)
            Log.e(TAG, "No image files found in archive: ${zipFile.path}")
            return false
        }
        return true
    }

    private fun deleteTempDir(destDir: File) {
        if (destDir.exists() && !YorozuyaFileUtils.delete(destDir)) {
            Log.w(TAG, "Failed to delete temp dir: ${destDir.path}")
        }
    }

    private fun entryBaseName(name: String): String {
        val slash = maxOf(name.lastIndexOf('/'), name.lastIndexOf('\\'))
        return if (slash >= 0) name.substring(slash + 1) else name
    }

    private fun isSupportedImageName(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return StringUtils.endsWith(lower, GalleryProvider2.SUPPORT_IMAGE_EXTENSIONS)
    }

    private fun getImageExtension(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        val extension = if (dot >= 0) fileName.substring(dot).lowercase(Locale.ROOT) else ""
        return if (Utilities.contain(GalleryProvider2.SUPPORT_IMAGE_EXTENSIONS, extension)) {
            extension
        } else {
            GalleryProvider2.SUPPORT_IMAGE_EXTENSIONS[0]
        }
    }

    private fun truncateUtf8ToMaxBytes(s: String?, maxBytes: Int): String {
        if (s.isNullOrEmpty() || maxBytes <= 0) {
            return s ?: ""
        }
        var byteCount = 0
        var cutCharEnd = 0
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            val charUtf8Bytes: Int
            val charWidth: Int
            when {
                ch.code <= 0x7F -> {
                    charUtf8Bytes = 1
                    charWidth = 1
                }
                ch.code <= 0x7FF -> {
                    charUtf8Bytes = 2
                    charWidth = 1
                }
                Character.isHighSurrogate(ch) -> {
                    charUtf8Bytes = 4
                    charWidth = 2
                    if (i + 1 >= s.length) {
                        break
                    }
                }
                else -> {
                    charUtf8Bytes = 3
                    charWidth = 1
                }
            }
            if (byteCount + charUtf8Bytes > maxBytes) {
                break
            }
            byteCount += charUtf8Bytes
            i += charWidth
            cutCharEnd = i
        }
        return if (cutCharEnd < s.length) s.substring(0, cutCharEnd) else s
    }
}
