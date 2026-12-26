package com.hippo.ehviewer.ui.scene.download.part

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import android.widget.ImageView
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadPoolExecutor

/** One adapter owns the bindings. Only decoding runs off the UI thread. */
internal class LocalThumbnails {
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2) as ThreadPoolExecutor
    private val targets = mutableMapOf<ImageView, String>()
    private val jobs = mutableMapOf<String, FutureTask<Bitmap?>>()
    private val cache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    fun load(view: ImageView, key: String, decode: () -> Bitmap?) {
        unbind(view)
        cache.get(key)?.takeUnless { it.isRecycled }?.let {
            view.setImageBitmap(it)
            return
        }
        targets[view] = key
        if (jobs.containsKey(key)) return
        val job = object : FutureTask<Bitmap?>(Callable { decode() }) {
            override fun done() {
                main.post {
                    if (jobs[key] !== this) return@post
                    jobs.remove(key)
                    val bitmap = try {
                        get()?.takeUnless { it.isRecycled }
                    } catch (e: Exception) {
                        Log.w("LocalThumbnails", "Cannot decode cover", e)
                        null
                    }
                    if (bitmap != null) cache.put(key, bitmap)
                    val views = targets.filterValues { it == key }.keys
                    for (target in views) {
                        targets.remove(target)
                        if (bitmap != null) target.setImageBitmap(bitmap)
                    }
                }
            }
        }
        jobs[key] = job
        executor.execute(job)
    }

    fun unbind(view: ImageView) {
        val key = targets.remove(view) ?: return
        if (!targets.containsValue(key)) {
            jobs.remove(key)?.let {
                it.cancel(true)
                executor.remove(it)
            }
        }
    }

    fun close() {
        targets.clear()
        jobs.clear()
        executor.shutdownNow()
        cache.evictAll()
    }
}
