package com.hippo.ehviewer.download

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import com.hippo.ehviewer.AppConfig
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.util.IoThreadPoolExecutor
import okhttp3.Call
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong

class ArchiverDownloader internal constructor(
    private val appContext: Context,
    private val client: Call.Factory = EhApplication.getOkHttpClient(appContext)
) {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val active = mutableMapOf<Long, Task>()

    interface Listener {
        fun onProgress(gid: Long, downloaded: Long, total: Long, speed: Long, paused: Boolean)
        fun onSuccess(gid: Long, taskId: Long, zipFile: File)
        fun onFailure(gid: Long, taskId: Long, e: Exception?)
        fun onCancel(gid: Long, taskId: Long)
    }

    class Progress(
        @JvmField val gid: Long, @JvmField val taskId: Long,
        @JvmField val downloaded: Long, @JvmField val total: Long,
        @JvmField val speed: Long, @JvmField val paused: Boolean,
        @JvmField val importing: Boolean
    )

    private class Task(val id: Long, val info: GalleryInfo, val url: String, dir: File, name: String) {
        val gid = info.gid
        val part = File(dir, "$gid-$id.part")
        val zip = File(dir, "$name-$id.zip")
        @Volatile var call: Call? = null
        @Volatile var attempt = 0
        @Volatile var downloaded = part.length()
        @Volatile var total = Settings.getArchiverDownloadTotal(id)
        @Volatile var paused = Settings.getArchiverDownloadPaused(id)
        @Volatile var importing = zip.isFile && !paused
        @Volatile var speed = 0L
        var lastTime = 0L
        var lastBytes = 0L
    }

    fun addListener(listener: Listener) { listeners.add(listener) }
    fun removeListener(listener: Listener) { listeners.remove(listener) }

    @Synchronized fun getProgress(gid: Long): Progress? = active[gid]?.let {
        Progress(gid, it.id, it.downloaded, it.total, it.speed, it.paused, it.importing)
    }

    @Synchronized fun hasRunningTasks() = active.values.any { !it.paused }

    @Synchronized
    @JvmOverloads
    fun start(context: Context, info: GalleryInfo, url: String, fileName: String, label: String? = null): Long {
        // A completed ZIP is no longer cancellable while its pages are being committed.
        active[info.gid]?.takeIf { it.importing }?.let { return it.id }
        val manager = EhApplication.getDownloadManager(appContext)
        val current = manager.getDownloadInfo(info.gid)
        if (current != null && (current.state == DownloadInfo.STATE_DOWNLOAD ||
                current.state == DownloadInfo.STATE_WAIT || current.archiveUri != null)) {
            Toast.makeText(context, R.string.archive_in_use, Toast.LENGTH_LONG).show()
            return -1L
        }
        val dir = archiveDir() ?: run {
            Toast.makeText(context, R.string.download_state_failed, Toast.LENGTH_LONG).show()
            return -1L
        }
        cancel(info.gid)
        val id = nextId.incrementAndGet()
        Settings.saveArchiverTask(id, info, url, label)
        val task = Task(id, info, url, dir, fileName)
        active[info.gid] = task
        launch(task)
        return id
    }

    @Synchronized fun pause(gid: Long) {
        val task = active[gid] ?: return
        if (task.paused || task.importing) return
        task.paused = true
        task.attempt++
        task.speed = 0
        task.call?.cancel()
        Settings.putArchiverDownloadPaused(task.id, true)
        publish(task)
    }

    @Synchronized fun resume(gid: Long) {
        val task = active[gid] ?: return
        if (!task.paused || task.importing) return
        task.paused = false
        Settings.putArchiverDownloadPaused(task.id, false)
        launch(task)
    }

    @Synchronized fun cancel(gid: Long) {
        val task = active[gid] ?: return
        if (task.importing) return
        task.attempt++
        task.call?.cancel()
        active.remove(gid)
        Settings.clearArchiverTask(gid, task.id)
        if (task.part.exists() && !task.part.delete()) Log.w(TAG, "Cannot remove partial download")
        listeners.forEach { it.onCancel(gid, task.id) }
        refreshService()
    }

    // A resumed writer waits for the previous attempt to close before reading its offset.
    private fun launch(task: Task) {
        val attempt = ++task.attempt
        task.importing = task.zip.isFile
        ArchiverDownloadService.start(appContext, task.info.title, task.gid, task.info.token)
        IoThreadPoolExecutor.instance.execute {
            synchronized(task) {
                if (task.attempt != attempt) return@execute
                try {
                    if (!task.importing) download(task, attempt)
                    synchronized(this) {
                        if (!current(task, attempt)) return@execute
                        if (!task.importing && !task.part.renameTo(task.zip)) {
                            throw IOException("Cannot publish ZIP")
                        }
                        task.importing = true
                        task.total = task.zip.length()
                        task.downloaded = task.total
                        task.speed = 0
                        publish(task)
                    }
                    val pages = ArchiverDownloadCompleter.importDownloadedZip(appContext, task.zip, task.info, task.id)
                    main.post { finish(task, attempt, pages, null) }
                } catch (failure: Exception) {
                    main.post { finish(task, attempt, 0, failure) }
                } finally {
                    task.call = null
                }
            }
        }
    }

    private fun current(task: Task, attempt: Int) =
        active[task.gid] === task && task.attempt == attempt && !task.paused

    private fun download(task: Task, attempt: Int) {
        val validator = Settings.getArchiverValidator(task.id)
        val offset = if (validator == null) 0L else task.part.length()
        val request = Request.Builder().url(task.url)
        if (offset > 0) {
            request.header("Range", "bytes=$offset-")
            if (validator != null) request.header("If-Range", validator)
        }
        val call = client.newCall(request.build())
        synchronized(this) {
            if (!current(task, attempt)) return
            task.call = call
        }
        call.execute().use { response ->
            val code = response.code()
            val range = response.header("Content-Range")
            val entity = response.header("ETag")?.takeUnless { it.startsWith("W/") }
                ?: response.header("Last-Modified")
            if (code == 416 && offset > 0 && offset == task.total &&
                validator == entity && range == "bytes */$offset") return
            if (code != 200 && code != 206) throw IOException("HTTP $code")
            val body = response.body() ?: throw IOException("Empty archive response")
            val append = code == 206
            val total = if (append) {
                if (offset > 0 && entity != validator) throw IOException("Archive changed")
                rangeTotal(range, offset, body.contentLength(), if (offset > 0) task.total else -1L)
            } else body.contentLength()
            val start = if (append) offset else 0L
            val output = synchronized(this) {
                if (!current(task, attempt)) return
                task.total = total
                task.downloaded = start
                task.lastTime = SystemClock.elapsedRealtime()
                task.lastBytes = start
                Settings.putArchiverResponse(task.id, total, entity ?: if (append) validator else null)
                FileOutputStream(task.part, append)
            }
            output.use { out ->
                val input = body.byteStream()
                val bytes = ByteArray(32 * 1024)
                while (true) {
                    if (task.attempt != attempt) return
                    val n = input.read(bytes)
                    if (n < 0) break
                    out.write(bytes, 0, n)
                    task.downloaded += n
                    val now = SystemClock.elapsedRealtime()
                    val elapsed = now - task.lastTime
                    if (elapsed >= 500) {
                        synchronized(this) {
                            if (!current(task, attempt)) return
                            task.speed = (task.downloaded - task.lastBytes) * 1000L / elapsed
                            task.lastTime = now
                            task.lastBytes = task.downloaded
                            publish(task)
                        }
                    }
                }
                out.flush()
            }
            if (task.downloaded == 0L || total >= 0 && task.downloaded != total) {
                throw IOException("Incomplete archive")
            }
        }
    }

    @Synchronized
    private fun finish(task: Task, attempt: Int, pages: Int, failure: Exception?) {
        if (!current(task, attempt)) return
        var error = failure
        if (error == null) {
            try {
                val manager = EhApplication.getDownloadManager(appContext)
                val label = Settings.getArchiverDownloadLabel(task.id)?.ifEmpty { null }
                if (label != null) manager.addLabel(label)
                task.info.pages = pages
                manager.addDownload(task.info, label, DownloadInfo.STATE_FINISH)
                val saved = manager.getDownloadInfo(task.gid)
                check(saved != null && saved.state == DownloadInfo.STATE_FINISH && saved.label == label)
            } catch (e: RuntimeException) {
                error = e
            }
        }
        val canRetryImport = error != null && task.importing && task.zip.isFile
        if (!canRetryImport) {
            active.remove(task.gid)
            Settings.clearArchiverTask(task.gid, task.id)
        }
        if (error == null) {
            listeners.forEach { it.onSuccess(task.gid, task.id, task.zip) }
            Toast.makeText(appContext, appContext.getString(R.string.stat_download_done_line_succeeded,
                task.info.title.orEmpty()), Toast.LENGTH_LONG).show()
        } else {
            if (!task.importing && task.part.exists() && !task.part.delete()) Log.w(TAG, "Cannot clean failed part")
            Log.w(TAG, "Archive transfer or import failed", error)
            if (canRetryImport) {
                task.importing = false
                task.paused = true
                Settings.putArchiverDownloadPaused(task.id, true)
                publish(task)
            } else {
                listeners.forEach { it.onFailure(task.gid, task.id, error) }
            }
            val message = when {
                error is ArchiverDownloadCompleter.PageFailure -> appContext.getString(
                    R.string.archive_page_failed, error.page, error.count, task.zip.name)
                task.zip.isFile -> appContext.getString(R.string.archive_kept, task.zip.name)
                else -> appContext.getString(R.string.download_state_failed)
            }
            Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
        }
        if (!canRetryImport) refreshService()
    }

    private fun refreshService() {
        val visible = active.values.firstOrNull { !it.paused } ?: active.values.firstOrNull()
        if (visible == null) ArchiverDownloadService.stop(appContext) else publish(visible)
    }

    private fun publish(task: Task) {
        listeners.forEach { it.onProgress(task.gid, task.downloaded, task.total, task.speed, task.paused) }
        if (task.paused && hasRunningTasks()) {
            publish(active.values.first { !it.paused })
            return
        }
        val remaining = if (task.speed > 0 && task.total >= task.downloaded)
            (task.total - task.downloaded) * 1000L / task.speed else -1L
        ArchiverDownloadService.updateProgress(appContext, task.info.title, task.gid, task.info.token,
            task.downloaded, task.total, task.speed, remaining, task.paused)
    }

    @Synchronized private fun restore() {
        val dir = archiveDir() ?: return
        for ((gid, id) in Settings.pendingArchiverTasks()) {
            if (active.containsKey(gid)) continue
            val info = runCatching { Settings.getArchiverDownload(id) }.getOrNull()
            val url = Settings.getArchiverDownloadUrl(id)
            if (info == null || info.gid != gid || url.isNullOrEmpty()) {
                Settings.clearArchiverTask(gid, id)
                continue
            }
            val name = ArchiverDownloadCompleter.createFileName(info.title, gid)
            val task = Task(id, info, url, dir, name)
            active[gid] = task
            if (task.paused) publish(task) else launch(task)
        }
    }

    companion object {
        private const val TAG = "ArchiverDownloader"
        private val nextId = AtomicLong(System.currentTimeMillis())
        private var instance: ArchiverDownloader? = null

        private fun archiveDir() = AppConfig.getExternalArchiverDir() ?: AppConfig.getArchiverDir()

        @JvmStatic @Synchronized
        fun getInstance(context: Context?): ArchiverDownloader? {
            if (instance == null && context != null) instance = ArchiverDownloader(context.applicationContext)
            return instance
        }

        @JvmStatic fun resumePending(context: Context) {
            if (Settings.pendingArchiverTasks().isNotEmpty()) getInstance(context)?.restore()
        }

        private val rangeFormat = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)")
        internal fun rangeTotal(header: String?, offset: Long, length: Long, previousTotal: Long): Long {
            val match = rangeFormat.matchEntire(header.orEmpty().trim()) ?: throw IOException("Invalid Content-Range")
            val (start, end, total) = match.destructured
            val size = total.toLongOrNull() ?: throw IOException("Invalid total")
            if (start.toLongOrNull() != offset || offset >= size || end.toLongOrNull() != size - 1 ||
                length >= 0 && length != size - offset || previousTotal > 0 && previousTotal != size) {
                throw IOException("Unexpected archive range")
            }
            return size
        }
    }
}
