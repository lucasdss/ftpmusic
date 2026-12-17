package com.lucasdss.ftpmusic.app.data.cover

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.lucasdss.ftpmusic.app.data.cache.CoverArtFallbackService
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * On-device themed cover variants. Never writes into authentic `covers/`.
 * Keys: themeId + algorithm version + size bucket + **stable art identity**
 * (not the resolved Coil URL).
 */
@Singleton
class ThemedCoverArtCache @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    companion object {
        private const val DIR_NAME = "covers_themed"
        private const val JPEG_QUALITY = 88
        /** Cap concurrent filter/decode work so Library scroll cannot OOM. */
        private const val MAX_IN_FLIGHT = 2
        private const val EVICT_MIN_INTERVAL_MS = 5_000L

        @Volatile private var instance: ThemedCoverArtCache? = null

        fun getInstance(context: Context): ThemedCoverArtCache {
            instance?.let { return it }
            val app = context.applicationContext
            val hilt = try {
                EntryPointAccessors.fromApplication(app, ThemedCoverArtEntryPoint::class.java)
                    .themedCoverArtCache()
            } catch (_: Exception) {
                null
            }
            if (hilt != null) {
                instance = hilt
                return hilt
            }
            return synchronized(this) {
                instance ?: ThemedCoverArtCache(app).also { instance = it }
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val keyMutexes = ConcurrentHashMap<String, Mutex>()
    private val keyVersions = ConcurrentHashMap<String, MutableIntState>()
    /** Hot path: avoid repeated exists() and survive URL churn for the same art. */
    private val pathIndex = ConcurrentHashMap<String, String>()
    /** Reverse map so corrupt-file deletes can bump the right observeVersion. */
    private val pathToKey = ConcurrentHashMap<String, String>()
    private val inFlight = Semaphore(MAX_IN_FLIGHT)
    private val lastEvictAtMs = AtomicLong(0L)

    val rootDir: File
        get() = File(context.cacheDir, DIR_NAME).also { if (!it.isDirectory) it.mkdirs() }

    fun observeVersion(cacheKey: String): Int {
        return keyVersions.getOrPut(cacheKey) { mutableIntStateOf(0) }.intValue
    }

    fun bumpVersion(cacheKey: String) {
        val state = keyVersions.getOrPut(cacheKey) { mutableIntStateOf(0) }
        state.intValue = state.intValue + 1
    }

    fun cacheKey(themeId: String, sourceKey: String, sizeBucket: Int): String =
        "v${ThemeArtFilterRecipe.ALGORITHM_VERSION}|$themeId|$sizeBucket|$sourceKey"

    fun themedFile(themeId: String, sourceKey: String, sizeBucket: Int): File {
        val dir = File(rootDir, themeId).also { if (!it.isDirectory) it.mkdirs() }
        val hash = cacheKey(themeId, sourceKey, sizeBucket).hashCode()
        return File(dir, "$hash.jpg")
    }

    /**
     * Existing themed path, or null. Memory index first, then composition-cheap
     * exists/length (ADR 0096).
     */
    fun existingPath(themeId: String, sourceKey: String, sizeBucket: Int): String? {
        val key = cacheKey(themeId, sourceKey, sizeBucket)
        pathIndex[key]?.let { cached ->
            val f = File(cached)
            if (f.exists() && f.length() > 0L) return cached
            pathIndex.remove(key, cached)
            pathToKey.remove(cached, key)
        }
        val file = themedFile(themeId, sourceKey, sizeBucket)
        return if (file.exists() && file.length() > 0L) {
            val path = file.absolutePath
            rememberPath(key, path)
            path
        } else {
            null
        }
    }

    /**
     * Drop a corrupt/evicted themed file from disk + index and bump observers
     * so sticky UI paths re-request instead of looping on a dead file.
     */
    fun invalidatePath(path: String?) {
        if (path.isNullOrBlank()) return
        val file = when {
            path.startsWith("file:") -> File(path.removePrefix("file://"))
            path.startsWith("/") -> File(path)
            else -> return
        }
        val absolute = file.absolutePath
        val key = pathToKey.remove(absolute)
        if (key != null) {
            pathIndex.remove(key, absolute)
        } else {
            pathIndex.entries.removeIf { it.value == absolute }
        }
        runCatching { if (file.exists()) file.delete() }
        when {
            key != null -> withMainBump(key)
            else -> {
                // Index already cleared — match filename hash to cacheKey.hashCode().
                val hash = file.name.removeSuffix(".jpg").toIntOrNull()
                var matched = false
                if (hash != null) {
                    keyVersions.forEach { (k, _) ->
                        if (k.hashCode() == hash) {
                            withMainBump(k)
                            matched = true
                        }
                    }
                }
                if (!matched) {
                    withMainBumpAll()
                }
            }
        }
    }

    /**
     * Ensure a themed variant exists. Returns the path when ready, or null on
     * skip/failure. Coalesces in-flight work per cache key (not globally).
     */
    suspend fun ensureThemed(
        themeId: String,
        sourceKey: String,
        sourceData: Any,
        sizePx: Int,
    ): String? = withContext(Dispatchers.IO) {
        val recipe = ThemeArtFilterRecipe.recipeFor(themeId) ?: return@withContext null
        val bucket = ThemeArtFilterRecipe.sizeBucket(sizePx)
        existingPath(themeId, sourceKey, bucket)?.let { return@withContext it }

        val key = cacheKey(themeId, sourceKey, bucket)
        val mutex = keyMutexes.getOrPut(key) { Mutex() }
        mutex.withLock {
            existingPath(themeId, sourceKey, bucket)?.let { return@withContext it }
            inFlight.withPermit {
                existingPath(themeId, sourceKey, bucket)?.let { return@withContext it }
                val decoded = decodeSource(sourceData, bucket) ?: return@withContext null
                try {
                    val filtered = ThemeArtFilterRecipe.apply(decoded, recipe)
                    try {
                        val out = themedFile(themeId, sourceKey, bucket)
                        atomicWriteJpeg(filtered, out)
                        val path = out.absolutePath
                        rememberPath(key, path)
                        // Never withContext(Main) here — callers may be runBlocking on
                        // Main (tests) or otherwise hold the main thread.
                        withMainBump(key)
                        evictIfNeeded()
                        path
                    } finally {
                        if (!filtered.isRecycled) filtered.recycle()
                    }
                } catch (_: Exception) {
                    null
                }
            }
        }
    }

    /** Fire-and-forget ensure; bumps [observeVersion] when a new file lands. */
    fun requestThemed(
        themeId: String,
        sourceKey: String,
        sourceData: Any,
        sizePx: Int,
    ) {
        if (ThemeArtFilterRecipe.recipeFor(themeId) == null) return
        val bucket = ThemeArtFilterRecipe.sizeBucket(sizePx)
        if (existingPath(themeId, sourceKey, bucket) != null) return
        val key = cacheKey(themeId, sourceKey, bucket)
        lateinit var job: Job
        job = scope.launch {
            try {
                ensureThemed(themeId, sourceKey, sourceData, sizePx)
            } finally {
                jobs.remove(key, job)
            }
        }
        val prev = jobs.putIfAbsent(key, job)
        if (prev != null) {
            if (prev.isActive) {
                job.cancel()
            } else if (!jobs.replace(key, prev, job)) {
                job.cancel()
            }
        }
    }

    fun clearCache() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        pathIndex.clear()
        pathToKey.clear()
        keyMutexes.clear()
        try {
            rootDir.deleteRecursively()
        } catch (_: Exception) {
        }
        rootDir.mkdirs()
        withMainBumpAll()
    }

    fun totalBytes(): Long {
        if (!rootDir.isDirectory) return 0L
        return rootDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private suspend fun decodeSource(sourceData: Any, sizeBucket: Int): Bitmap? {
        when (sourceData) {
            is Bitmap -> {
                if (sourceData.isRecycled) return null
                return scaleToBucket(sourceData, sizeBucket)
            }
            is File -> {
                if (!sourceData.exists() || sourceData.length() <= 0L) return null
                val opts = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                BitmapFactory.decodeFile(sourceData.absolutePath, opts)
                if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
                opts.inSampleSize = sampleSizeFor(opts.outWidth, opts.outHeight, sizeBucket)
                opts.inJustDecodeBounds = false
                opts.inPreferredConfig = Bitmap.Config.ARGB_8888
                val bmp = BitmapFactory.decodeFile(sourceData.absolutePath, opts) ?: return null
                return scaleToBucket(bmp, sizeBucket).also {
                    if (it !== bmp && !bmp.isRecycled) bmp.recycle()
                }
            }
            is String -> {
                val stripped = sourceData.removePrefix("file://")
                // Absolute / file:// paths must never fall through to Coil — a
                // missing local file would hang ImageLoader.execute.
                val looksLocal = sourceData.startsWith("file:") ||
                    stripped.startsWith("/")
                if (looksLocal) {
                    val asFile = File(stripped)
                    if (!asFile.exists() || asFile.length() <= 0L) return null
                    return decodeSource(asFile, sizeBucket)
                }
                val request = ImageRequest.Builder(context)
                    .data(sourceData)
                    .size(sizeBucket)
                    .allowHardware(false)
                    .build()
                val result = context.imageLoader.execute(request)
                if (result !is SuccessResult) return null
                val drawable = result.drawable
                val bmp = (drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                    ?: return null
                if (bmp.isRecycled) return null
                return scaleToBucket(bmp, sizeBucket)
            }
            else -> return null
        }
    }

    private fun scaleToBucket(source: Bitmap, sizeBucket: Int): Bitmap {
        val max = maxOf(source.width, source.height)
        if (max <= sizeBucket) return source
        val scale = sizeBucket.toFloat() / max.toFloat()
        val nw = (source.width * scale).toInt().coerceAtLeast(1)
        val nh = (source.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, nw, nh, true)
    }

    private fun sampleSizeFor(width: Int, height: Int, target: Int): Int {
        var sample = 1
        var w = width
        var h = height
        while (w / 2 >= target && h / 2 >= target) {
            sample *= 2
            w /= 2
            h /= 2
        }
        return sample.coerceAtLeast(1)
    }

    private fun atomicWriteJpeg(bitmap: Bitmap, dest: File) {
        val parent = dest.parentFile ?: return
        if (!parent.isDirectory) parent.mkdirs()
        val tmp = File(parent, "${dest.name}.tmp")
        FileOutputStream(tmp).use { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                tmp.delete()
                error("jpeg compress failed")
            }
            out.flush()
        }
        if (!tmp.renameTo(dest)) {
            dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
        }
    }

    /** Soft cap: themed cache stays under ~25% of the cover-art quota setting. */
    private fun evictIfNeeded() {
        val now = System.currentTimeMillis()
        val last = lastEvictAtMs.get()
        if (now - last < EVICT_MIN_INTERVAL_MS && last != 0L) return
        if (!lastEvictAtMs.compareAndSet(last, now)) return

        val coverMax = try {
            CoverArtFallbackService.getInstance(context).maxCacheBytes
        } catch (_: Exception) {
            CoverArtFallbackService.DEFAULT_QUOTA_MB.toLong() * 1024L * 1024L
        }
        val maxThemed = (coverMax / 4L).coerceAtLeast(16L * 1024L * 1024L)
        var total = totalBytes()
        if (total <= maxThemed) return
        val files = rootDir.walkTopDown().filter { it.isFile && it.extension == "jpg" }
            .sortedBy { it.lastModified() }
            .toList()
        for (f in files) {
            if (total <= (maxThemed * 80L) / 100L) break
            val len = f.length()
            if (f.delete()) {
                total -= len
                forgetPath(f.absolutePath)
            }
        }
    }

    private fun rememberPath(key: String, path: String) {
        pathIndex[key]?.let { old -> pathToKey.remove(old, key) }
        pathIndex[key] = path
        pathToKey[path] = key
    }

    private fun forgetPath(absolute: String) {
        val key = pathToKey.remove(absolute)
        if (key != null) pathIndex.remove(key, absolute)
        else pathIndex.entries.removeIf { it.value == absolute }
    }

    private fun withMainBump(key: String) {
        val main = android.os.Looper.getMainLooper()
        if (android.os.Looper.myLooper() == main) {
            bumpVersion(key)
        } else {
            android.os.Handler(main).post { bumpVersion(key) }
        }
    }

    private fun withMainBumpAll() {
        val bump = {
            keyVersions.values.forEach { it.intValue = it.intValue + 1 }
        }
        val main = android.os.Looper.getMainLooper()
        if (android.os.Looper.myLooper() == main) {
            bump()
        } else {
            android.os.Handler(main).post(bump)
        }
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ThemedCoverArtEntryPoint {
    fun themedCoverArtCache(): ThemedCoverArtCache
    fun themedCoverArtPreference(): ThemedCoverArtPreference
}
