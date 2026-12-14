package com.lucasdss.ftpmusic.app.data.export

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.lucasdss.ftpmusic.app.data.cache.AudioCacheValidation
import com.lucasdss.ftpmusic.app.data.cache.CacheService
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Materialize a named audio file from SimpleCache or stream, then share via
 * FileProvider or save into system Downloads (ADR-0170).
 */
@Singleton
class TrackFileExporter @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val cacheService: CacheService,
) {
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addInterceptor(com.lucasdss.ftpmusic.app.data.network.RequestTraceInterceptor())
            .addInterceptor(com.lucasdss.ftpmusic.app.data.network.CustomHeadersInterceptor())
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    private val exportDir: File
        get() = File(appContext.cacheDir, EXPORT_DIR_NAME).also { it.mkdirs() }

    sealed class ExportResult {
        data class Ready(val file: File, val mimeType: String, val displayName: String) : ExportResult()
        data class Failed(val reason: FailReason) : ExportResult()
    }

    enum class FailReason {
        OFFLINE_NO_CACHE,
        INVALID_AUDIO,
        IO,
        MEDIASTORE,
    }

    data class ShareIntentReady(
        val intent: Intent,
        val chooserTitle: String,
    )

    /**
     * Resolve bytes to a named file under [exportDir]. Does not pin offline downloads.
     */
    suspend fun materialize(
        trackId: String,
        title: String,
        artist: String?,
        suffix: String?,
        contentType: String?,
        streamUrl: String?,
    ): ExportResult {
        val mime = resolveMime(contentType, suffix)
        val displayName = buildDisplayName(title, artist, suffix, mime)
        return try {
            val dest = File(exportDir, uniqueFileName(displayName))
            val cachedPath = cacheService.getCachedPath(trackId)
            if (cachedPath != null) {
                val src = File(cachedPath)
                if (!src.exists() || src.length() < AudioCacheValidation.MIN_CACHED_AUDIO_BYTES) {
                    return fetchOrFail(streamUrl, dest, mime, displayName)
                }
                src.copyTo(dest, overwrite = true)
                if (!AudioCacheValidation.looksLikeAudio(dest) &&
                    AudioCacheValidation.classify(dest) == AudioCacheValidation.PayloadVerdict.POISON
                ) {
                    dest.delete()
                    return ExportResult.Failed(FailReason.INVALID_AUDIO)
                }
                ExportResult.Ready(dest, mime, displayName)
            } else {
                fetchOrFail(streamUrl, dest, mime, displayName)
            }
        } catch (_: Exception) {
            ExportResult.Failed(FailReason.IO)
        }
    }

    fun buildShareIntent(ready: ExportResult.Ready): Intent {
        val uri = FileProvider.getUriForFile(
            appContext,
            "${appContext.packageName}.fileprovider",
            ready.file,
        )
        return Intent(Intent.ACTION_SEND).apply {
            type = ready.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, ready.displayName)
            clipData = ClipData.newUri(appContext.contentResolver, ready.displayName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun saveToDownloads(ready: ExportResult.Ready): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveViaMediaStore(ready)
            } else {
                saveViaLegacyDownloads(ready)
            }
        } catch (_: Exception) {
            false
        } finally {
            // Share-exports copy is disposable after save.
            ready.file.delete()
        }
    }

    /** Best-effort cleanup of prior share_exports files (keep [keep]). */
    fun sweepExports(keep: File? = null) {
        try {
            exportDir.listFiles()?.forEach { f ->
                if (keep == null || f.absolutePath != keep.absolutePath) {
                    f.delete()
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun fetchOrFail(
        streamUrl: String?,
        dest: File,
        mime: String,
        displayName: String,
    ): ExportResult {
        if (streamUrl.isNullOrBlank()) {
            return ExportResult.Failed(FailReason.OFFLINE_NO_CACHE)
        }
        return try {
            val request = Request.Builder().url(streamUrl).build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return ExportResult.Failed(FailReason.IO)
                }
                val body = response.body ?: return ExportResult.Failed(FailReason.IO)
                val ct = response.header("Content-Type")
                if (!AudioCacheValidation.isAcceptableStreamContentType(ct)) {
                    return ExportResult.Failed(FailReason.INVALID_AUDIO)
                }
                body.byteStream().use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
            }
            if (dest.length() < AudioCacheValidation.MIN_CACHED_AUDIO_BYTES ||
                AudioCacheValidation.classify(dest) == AudioCacheValidation.PayloadVerdict.POISON
            ) {
                dest.delete()
                return ExportResult.Failed(FailReason.INVALID_AUDIO)
            }
            ExportResult.Ready(dest, mime, displayName)
        } catch (_: Exception) {
            dest.delete()
            ExportResult.Failed(FailReason.IO)
        }
    }

    private fun saveViaMediaStore(ready: ExportResult.Ready): Boolean {
        val resolver = appContext.contentResolver
        var name = ready.displayName
        var uri: Uri? = null
        repeat(3) { attempt ->
            if (attempt > 0) {
                name = uniquifyDisplayName(ready.displayName)
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, ready.mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) return@repeat
        }
        val target = uri ?: return false
        return try {
            resolver.openOutputStream(target)?.use { out ->
                FileInputStream(ready.file).use { input -> input.copyTo(out) }
            } ?: return false
            val done = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(target, done, null, null)
            true
        } catch (_: Exception) {
            resolver.delete(target, null, null)
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun saveViaLegacyDownloads(ready: ExportResult.Ready): Boolean {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!dir.exists() && !dir.mkdirs()) return false
        var dest = File(dir, ready.displayName)
        if (dest.exists()) {
            dest = File(dir, uniquifyDisplayName(ready.displayName))
        }
        return try {
            ready.file.copyTo(dest, overwrite = false)
            true
        } catch (_: IOException) {
            false
        }
    }

    companion object {
        const val EXPORT_DIR_NAME = "share_exports"

        fun resolveMime(contentType: String?, suffix: String?): String {
            val ct = contentType?.substringBefore(';')?.trim()?.takeIf { it.isNotBlank() }
            if (ct != null && ct.startsWith("audio/", ignoreCase = true)) return ct.lowercase()
            return when (suffix?.lowercase()?.removePrefix(".")) {
                "mp3", "mpg", "mpeg" -> "audio/mpeg"
                "flac" -> "audio/flac"
                "m4a", "mp4", "aac" -> "audio/mp4"
                "ogg", "oga", "opus" -> "audio/ogg"
                "wav" -> "audio/wav"
                "aiff", "aif" -> "audio/aiff"
                "wv" -> "audio/x-wavpack"
                else -> "audio/mpeg"
            }
        }

        fun suffixFromMime(mime: String): String = when (mime.lowercase()) {
            "audio/flac" -> "flac"
            "audio/mp4", "audio/aac", "audio/x-m4a" -> "m4a"
            "audio/ogg", "audio/opus", "application/ogg" -> "ogg"
            "audio/wav", "audio/x-wav" -> "wav"
            "audio/aiff", "audio/x-aiff" -> "aiff"
            "audio/x-wavpack" -> "wv"
            else -> "mp3"
        }

        fun buildDisplayName(title: String, artist: String?, suffix: String?, mime: String): String {
            val safeTitle = sanitizeSegment(title).ifBlank { "track" }
            val safeArtist = sanitizeSegment(artist).takeIf { it.isNotBlank() }
            val base = if (safeArtist != null) "$safeTitle - $safeArtist" else safeTitle
            val ext = suffix?.removePrefix(".")?.lowercase()?.takeIf { it.matches(Regex("[a-z0-9]{1,8}")) }
                ?: suffixFromMime(mime)
            return "$base.$ext"
        }

        fun sanitizeSegment(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            return raw
                .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(120)
        }

        fun uniquifyDisplayName(displayName: String): String {
            val dot = displayName.lastIndexOf('.')
            val stem = if (dot > 0) displayName.substring(0, dot) else displayName
            val ext = if (dot > 0) displayName.substring(dot) else ""
            return "$stem-${System.currentTimeMillis()}$ext"
        }

        private fun uniqueFileName(displayName: String): String {
            val safe = displayName.replace(Regex("[\\\\/]"), "_")
            return "${System.currentTimeMillis()}_$safe"
        }
    }
}
