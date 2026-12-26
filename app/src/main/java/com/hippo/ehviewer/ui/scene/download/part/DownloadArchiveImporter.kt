/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hippo.ehviewer.ui.scene.download.part

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import com.hippo.ehviewer.download.ArchiveAccess
import com.hippo.util.IoThreadPoolExecutor
import com.hippo.unifile.UniFile
import android.widget.Toast
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import com.hippo.ehviewer.R
import com.hippo.ehviewer.ui.GalleryActivity
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.util.FileUtils.Companion.getFileName
import java.util.Locale

/**
 * 本地下载压缩包导入。
 */
class DownloadArchiveImporter(private val mHost: Host) {
    interface Host {
        val eHContext: Context?

        fun getString(resId: Int): String?

        fun runOnUiThread(runnable: Runnable?)

        fun updateForLabel()

        fun updateView()

        val downloadManager: DownloadManager?
        fun launchGalleryActivity(intent: Intent)
    }

    private val main = Handler(Looper.getMainLooper())
    var reconnectGid: Long = -1L
    private var offeredFolder = false

    fun importLocalArchive(launcher: ActivityResultLauncher<Intent?>) {
        val context = mHost.eHContext ?: return
        reconnectGid = -1L
        // Offer consolidation well before older Android versions' file-grant limit.
        if (!offeredFolder && context.contentResolver.persistedUriPermissions.count { !UniFile.isTreeUri(it.uri) } >= 96) {
            offeredFolder = true
            chooseAccess(context, launcher, R.string.archive_folder_access)
        } else pickFile(launcher)
    }

    fun open(info: DownloadInfo, launcher: ActivityResultLauncher<Intent?>) {
        val context = mHost.eHContext ?: return
        val uri = Uri.parse(info.archiveUri)
        IoThreadPoolExecutor.instance.execute {
            val available = ArchiveAccess.readable(context, uri)
            main.post {
                if (mHost.eHContext == null || mHost.downloadManager?.getDownloadInfo(info.gid) !== info) return@post
                if (available) {
                    mHost.launchGalleryActivity(Intent(context, GalleryActivity::class.java)
                        .setAction(Intent.ACTION_VIEW).setData(uri)
                        .putExtra(GalleryActivity.KEY_GALLERY_INFO, info))
                } else {
                    reconnectGid = info.gid
                    chooseAccess(context, launcher, R.string.archive_reconnect)
                }
            }
        }
    }

    private fun chooseAccess(context: Context, launcher: ActivityResultLauncher<Intent?>, message: Int) {
        AlertDialog.Builder(context).setMessage(message)
            .setPositiveButton(R.string.archive_pick_folder) { _, _ ->
                try {
                    launcher.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
                } catch (_: android.content.ActivityNotFoundException) {
                    pickFile(launcher)
                }
            }
            .setNeutralButton(R.string.archive_pick_file) { _, _ -> pickFile(launcher) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun pickFile(filePickerLauncher: ActivityResultLauncher<Intent?>) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        intent.setType("*/*")
        intent.putExtra(
            Intent.EXTRA_MIME_TYPES, arrayOf<String>(
                "application/zip",
                "application/x-zip-compressed",
                "application/x-rar-compressed",
                "application/vnd.rar",
                "application/x-rar",
                "application/rar",
                "application/x-cbz",
                "application/x-cbr"
            )
        )
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        // CRITICAL: Add flags to enable persistent URI permissions
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)

        try {
            filePickerLauncher.launch(
                Intent.createChooser(
                    intent,
                    mHost.getString(R.string.import_archive_title)
                )
            )
        } catch (e: Exception) {
            val context: Context? = mHost.eHContext
            if (context != null) {
                Toast.makeText(context, R.string.import_archive_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun handleSelectedFile(result: ActivityResult) {
        val gid = reconnectGid
        reconnectGid = -1L
        val selected = result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK } ?: return
        val context = mHost.eHContext ?: return
        val manager = mHost.downloadManager ?: return
        val folder = UniFile.isTreeUri(selected) && selected.pathSegments.size == 2
        val requested = if (folder) manager.allDownloadInfoList.mapNotNull { it.archiveUri }
            .filter { it.startsWith("content://") }.map(ArchiveAccess::key).toSet() else emptySet()
        Toast.makeText(context, R.string.import_archive_processing, Toast.LENGTH_SHORT).show()
        IoThreadPoolExecutor.instance.execute {
            try {
                if (folder) {
                    val children = ArchiveAccess.children(context, selected, requested)
                    main.post {
                        val changes = manager.allDownloadInfoList.mapNotNull { row ->
                            val key = row.archiveUri?.let(ArchiveAccess::key) ?: return@mapNotNull null
                            children[key]?.let { row to it }
                        }.toMap()
                        if (changes.isEmpty() || (gid >= 0 && changes.keys.none { it.gid == gid })) {
                            Toast.makeText(context, R.string.archive_not_accessible, Toast.LENGTH_LONG).show()
                            return@post
                        }
                        withGrant(context, manager, selected) {
                            ArchiveAccess.relink(context, manager, changes)
                            context.getString(R.string.archive_folder_reconnected, changes.size)
                        }
                    }
                } else {
                    val uri = ArchiveAccess.coveredDocument(context, selected) ?: selected
                    val fileName = getFileName(context, uri)
                    if (fileName == null || !isValidArchiveFormat(fileName) || !ArchiveAccess.readable(context, uri)) {
                        main.post { Toast.makeText(context, R.string.import_archive_invalid_format, Toast.LENGTH_LONG).show() }
                        return@execute
                    }
                    main.post {
                        val previous = manager.findArchive(uri.toString())
                        if (previous != null && previous.gid != gid && previous.archiveUri == uri.toString() &&
                            resolverHasGrant(context, uri)) {
                            Toast.makeText(context, R.string.import_archive_already_imported, Toast.LENGTH_SHORT).show()
                            return@post
                        }
                        val existing = if (gid >= 0) manager.getDownloadInfo(gid) else previous
                        if ((gid >= 0 && existing == null) || (previous != null && existing !== previous)) {
                            Toast.makeText(context, R.string.import_archive_failed, Toast.LENGTH_LONG).show()
                            return@post
                        }
                        withGrant(context, manager, uri) {
                            if (existing != null) {
                                ArchiveAccess.relink(context, manager, mapOf(existing to uri))
                            } else {
                                val row = createArchiveDownloadInfo(uri, fileName)
                                while (manager.containDownloadInfo(row.gid)) row.gid++
                                manager.addDownload(listOf(row))
                            }
                            context.getString(R.string.import_archive_success)
                        }
                    }
                }
            } catch (_: Exception) {
                main.post { Toast.makeText(context, R.string.import_archive_failed, Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun resolverHasGrant(context: Context, uri: Uri): Boolean {
        val grant = ArchiveAccess.grant(uri)
        return context.contentResolver.persistedUriPermissions.any { it.uri == grant && it.isReadPermission }
    }

    private fun withGrant(context: Context, manager: DownloadManager, uri: Uri, save: () -> String) {
        val grant = ArchiveAccess.grant(uri)
        val resolver = context.contentResolver
        val alreadyHeld = resolverHasGrant(context, uri)
        val message = try {
            if (!alreadyHeld) resolver.takePersistableUriPermission(grant, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            save()
        } catch (_: Exception) {
            if (!alreadyHeld) ArchiveAccess.releaseUnused(context, listOf(grant.toString()), manager.allDownloadInfoList)
            Toast.makeText(context, R.string.import_archive_failed, Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        if (mHost.eHContext != null) {
            mHost.updateForLabel()
            mHost.updateView()
        }
    }

    private fun isValidArchiveFormat(fileName: String?): Boolean {
        if (fileName == null) return false
        val lowerName = fileName.lowercase(Locale.getDefault())
        return lowerName.endsWith(".zip") || lowerName.endsWith(".rar") ||
                lowerName.endsWith(".cbz") || lowerName.endsWith(".cbr")
    }

    private fun createArchiveDownloadInfo(uri: Uri, fileName: String) = DownloadInfo().apply {
        gid = System.currentTimeMillis()
        token = ""
        title = fileName.substringBeforeLast('.')
        category = EhUtils.UNKNOWN
        uploader = "Local Archive"
        rating = -1f
        state = DownloadInfo.STATE_FINISH
        time = gid
        archiveUri = uri.toString()
    }
}
