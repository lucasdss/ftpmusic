package com.lucasdss.ftpmusic.app.data.backup

import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Safe zip extraction for config backup restore.
 * Rejects zip-slip paths and caps total uncompressed bytes.
 */
object BackupZipExtractor {
    /** Soft cap against zip bombs (~512 MiB uncompressed). */
    const val MAX_TOTAL_UNCOMPRESSED_BYTES: Long = 512L * 1024L * 1024L

    sealed class Result {
        data class Ok(val root: File) : Result()

        data class Failed(val message: String) : Result()
    }

    fun extract(
        input: InputStream,
        staging: File,
        maxTotalUncompressedBytes: Long = MAX_TOTAL_UNCOMPRESSED_BYTES,
    ): Result {
        val stagingCanonical = try {
            staging.canonicalFile
        } catch (e: Exception) {
            return Result.Failed("Invalid staging dir: ${e.message}")
        }
        if (!stagingCanonical.exists() && !stagingCanonical.mkdirs()) {
            return Result.Failed("Could not create staging dir")
        }
        var totalBytes = 0L
        try {
            ZipInputStream(BufferedInputStream(input)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val name = entry.name.trimStart('/')
                    if (name.isEmpty()) {
                        zip.closeEntry()
                        entry = zip.nextEntry
                        continue
                    }
                    if (hasDotDotSegment(name)) {
                        return Result.Failed("Unsafe zip entry path: $name")
                    }
                    val outFile = File(stagingCanonical, name)
                    val outCanonical = try {
                        outFile.canonicalFile
                    } catch (e: Exception) {
                        return Result.Failed("Invalid zip entry path: $name")
                    }
                    val rootPath = stagingCanonical.path
                    if (outCanonical.path != rootPath &&
                        !outCanonical.path.startsWith(rootPath + File.separator)
                    ) {
                        return Result.Failed("Zip entry escapes staging: $name")
                    }
                    if (entry.isDirectory) {
                        if (!outCanonical.exists() && !outCanonical.mkdirs()) {
                            return Result.Failed("Could not create directory: $name")
                        }
                    } else {
                        outCanonical.parentFile?.let { parent ->
                            if (!parent.exists() && !parent.mkdirs()) {
                                return Result.Failed("Could not create parent for: $name")
                            }
                        }
                        FileOutputStream(outCanonical).use { out ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                val read = zip.read(buffer)
                                if (read < 0) break
                                totalBytes += read
                                if (totalBytes > maxTotalUncompressedBytes) {
                                    return Result.Failed("Backup zip exceeds size limit")
                                }
                                out.write(buffer, 0, read)
                            }
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
            return Result.Ok(stagingCanonical)
        } catch (e: Exception) {
            return Result.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /** True when any path segment is `..` (allows benign names like `foo..bar.png`). */
    internal fun hasDotDotSegment(name: String): Boolean {
        val normalized = name.replace('\\', '/')
        return normalized.split('/').any { it == ".." }
    }
}
