package com.hippo.ehviewer.download

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.unifile.UniFile

/** A SAF document keeps its identity when its access changes from a file grant to a tree grant. */
object ArchiveAccess {
    private const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
    private const val WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    @JvmStatic fun key(value: String): String {
        if (!value.startsWith("content://")) return value
        val uri = Uri.parse(value)
        val id = documentId(uri) ?: return value
        return DocumentsContract.buildDocumentUri(uri.authority, id).toString()
    }

    private fun documentId(uri: Uri): String? = try {
        DocumentsContract.getDocumentId(uri)
    } catch (e: IllegalArgumentException) {
        null
    }

    fun grant(uri: Uri): Uri = if (UniFile.isTreeUri(uri))
        DocumentsContract.buildTreeDocumentUri(uri.authority, DocumentsContract.getTreeDocumentId(uri))
    else uri

    /** Reuse an existing tree only after its provider confirms this document is readable. */
    fun coveredDocument(context: Context, file: Uri): Uri? {
        val id = documentId(file) ?: return null
        for (p in context.contentResolver.persistedUriPermissions) {
            if (!p.isReadPermission || p.uri.authority != file.authority || !UniFile.isTreeUri(p.uri)) continue
            val child = DocumentsContract.buildDocumentUriUsingTree(p.uri, id)
            if (readable(context, child)) return child
        }
        return null
    }

    fun readable(context: Context, uri: Uri): Boolean = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
    } catch (e: Exception) {
        false
    }

    /** List only direct children explicitly granted by the picker, with no filename guessing. */
    @JvmOverloads
    fun children(context: Context, tree: Uri, requested: Set<String>? = null): Map<String, Uri> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val result = HashMap<String, Uri>()
        context.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use {
            while (it.moveToNext()) {
                val id = it.getString(0) ?: continue
                val child = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                val key = DocumentsContract.buildDocumentUri(tree.authority, id).toString()
                if ((requested == null || key in requested) && readable(context, child)) result[key] = child
            }
        }
        return result
    }

    /** A failed write must leave both the old record and its read grant intact. */
    fun relink(context: Context, manager: DownloadManager, updates: Map<DownloadInfo, Uri>) {
        val before = updates.keys.associateWith { it.archiveUri }
        try {
            for ((row, uri) in updates) row.archiveUri = uri.toString()
            EhDB.updateArchiveLinks(updates.keys)
        } catch (e: RuntimeException) {
            for ((row, value) in before) row.archiveUri = value
            throw e
        }
        releaseUnused(context, before.values.filterNotNull(), manager.allDownloadInfoList)
    }

    @JvmStatic fun releaseUnused(context: Context, old: Collection<String>, remaining: List<DownloadInfo>) {
        val candidates = old.filter { it.startsWith("content://") }.map { grant(Uri.parse(it)) }.toMutableSet()
        if (candidates.isEmpty()) return
        Settings.getDownloadLocation()?.uri?.let { candidates.remove(grant(it)) }
        for (info in remaining) {
            if (info.archiveUri?.startsWith("content://") == true) {
                candidates.remove(grant(Uri.parse(info.archiveUri)))
            }
        }
        if (candidates.isEmpty()) return
        val resolver = context.contentResolver
        for (permission in resolver.persistedUriPermissions) {
            if (permission.uri !in candidates) continue
            val flags = (if (permission.isReadPermission) READ else 0) or (if (permission.isWritePermission) WRITE else 0)
            try {
                if (flags != 0) resolver.releasePersistableUriPermission(permission.uri, flags)
            } catch (e: SecurityException) {
                Log.w("ArchiveAccess", "Document grant has already expired")
            }
        }
    }
}
