package com.lucasdss.ftpmusic.app.data.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

@Singleton
class BackupFolderCopy @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun remember(uri: Uri): String? {
        return try {
            context.contentResolver.takePersistableUriPermission(uri, PERSIST_FLAGS)
            displayName(uri)
        } catch (_: SecurityException) {
            null
        }
    }

    fun release(uri: Uri) {
        try {
            context.contentResolver.releasePersistableUriPermission(uri, PERSIST_FLAGS)
        } catch (_: SecurityException) {
        }
    }

    suspend fun copyZip(tree: Uri, source: File, displayName: String): Boolean = withContext(Dispatchers.IO) {
        withTimeout(COPY_TIMEOUT_MS) {
            val resolver = context.contentResolver
            val parent = DocumentsContract.buildDocumentUriUsingTree(
                tree,
                DocumentsContract.getTreeDocumentId(tree),
            )
            val created = DocumentsContract.createDocument(
                resolver,
                parent,
                ConfigBackupService.MIME_ZIP,
                displayName,
            ) ?: return@withTimeout false
            try {
                val out = resolver.openOutputStream(created) ?: run {
                    deleteQuiet(created)
                    return@withTimeout false
                }
                out.use { stream ->
                    source.inputStream().use { input ->
                        val buf = ByteArray(8192)
                        while (isActive) {
                            val n = input.read(buf)
                            if (n < 0) break
                            stream.write(buf, 0, n)
                        }
                    }
                }
                ensureActive()
                true
            } catch (e: CancellationException) {
                deleteQuiet(created)
                throw e
            } catch (_: Exception) {
                deleteQuiet(created)
                false
            }
        }
    }

    fun prune(tree: Uri, days: Int, protectEpoch: Long) {
        val resolver = context.contentResolver
        val treeId = DocumentsContract.getTreeDocumentId(tree)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeId)
        val names = mutableListOf<String>()
        val idsByName = mutableMapOf<String, String>()
        resolver.query(
            children,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            if (idCol < 0 || nameCol < 0) return
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameCol) ?: continue
                val id = cursor.getString(idCol) ?: continue
                if (BackupRetention.epochOf(name) == null) continue
                names += name
                idsByName.putIfAbsent(name, id)
            }
        } ?: return
        val drop = BackupRetention.namesToDelete(
            names = names,
            nowMs = System.currentTimeMillis(),
            days = days,
            protectEpoch = protectEpoch,
        )
        for (name in drop) {
            val id = idsByName[name] ?: continue
            deleteQuiet(DocumentsContract.buildDocumentUriUsingTree(tree, id))
        }
    }

    private fun displayName(uri: Uri): String {
        return try {
            val doc = DocumentsContract.buildDocumentUriUsingTree(
                uri,
                DocumentsContract.getTreeDocumentId(uri),
            )
            context.contentResolver.query(
                doc,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() }
                else null
            }
        } catch (_: Exception) {
            null
        } ?: "Folder"
    }

    private fun deleteQuiet(uri: Uri) {
        try {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val PERSIST_FLAGS =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        private const val COPY_TIMEOUT_MS = 60_000L
    }
}
