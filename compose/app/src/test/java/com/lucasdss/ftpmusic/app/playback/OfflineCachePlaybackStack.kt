package com.lucasdss.ftpmusic.app.playback

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.SimpleCache
import com.lucasdss.ftpmusic.app.data.cache.AdjustableCacheEvictor
import com.lucasdss.ftpmusic.app.data.cache.CacheService
import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.repository.WaveformRepository
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * CacheDataSource + [OfflineAwareHttpDataSourceFactory] wired the same way as
 * [MediaService] onCreate (~2498). The innermost factory counts [DataSource.open]
 * and would return marker bytes if it were ever used as a successful source.
 * It stands in for DefaultHttpDataSource so the test never opens a socket.
 */
@OptIn(UnstableApi::class)
internal class OfflineCachePlaybackStack(
    val dir: File,
    val cache: SimpleCache,
    val opens: AtomicInteger,
    val offline: OfflineModeManager,
    val service: CacheService,
) {
    fun newDataSource(): DataSource = newFactory().createDataSource()

    /** Same flags, fragment size, and cache-key factory as MediaService. */
    fun newFactory(): DataSource.Factory {
        val counting = object : DataSource.Factory {
            override fun createDataSource(): DataSource = object : DataSource {
                private var served = false
                override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {}
                override fun open(dataSpec: DataSpec): Long {
                    opens.incrementAndGet()
                    served = false
                    return UPSTREAM_MARKER.size.toLong()
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (length <= 0) return 0
                    if (served) return -1
                    served = true
                    val n = minOf(length, UPSTREAM_MARKER.size)
                    UPSTREAM_MARKER.copyInto(buffer, offset, endIndex = n)
                    return n
                }
                override fun getUri(): Uri? = null
                override fun close() {}
            }
        }
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(
                OfflineAwareHttpDataSourceFactory(offline, counting),
            )
            .setCacheWriteDataSinkFactory(
                CacheDataSink.Factory().setCache(cache).setFragmentSize(1024L * 1024L),
            )
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .setCacheKeyFactory { dataSpec -> streamCacheKey(dataSpec.uri.toString()) }
    }

    fun streamSpec(trackId: String): DataSpec {
        val url = "https://music.example/rest/stream?id=$trackId"
        val uri = Uri.parse(url)
        check(streamCacheKey(uri.toString()) == trackId) {
            "cache key drifted from track id: ${uri.toString()}"
        }
        return DataSpec.Builder().setUri(uri).build()
    }

    fun plant(trackId: String, data: ByteArray) {
        val length = data.size.toLong()
        val probe = cache.startReadWriteNonBlocking(trackId, 0, length)!!
        if (probe.isHoleSpan) cache.releaseHoleSpan(probe)
        cache.removeResource(trackId)
        val hole = cache.startReadWriteNonBlocking(trackId, 0, length)!!
        val mutations = ContentMetadataMutations()
        ContentMetadataMutations.setContentLength(mutations, length)
        cache.applyContentMetadataMutations(trackId, mutations)
        val cacheFile = cache.startFile(trackId, 0, length)
        cacheFile.writeBytes(data)
        cache.commitFile(cacheFile, length)
        cache.releaseHoleSpan(hole)
    }

    fun spanFile(trackId: String): File? =
        cache.getCachedSpans(trackId).firstOrNull { it.isCached && it.file != null }?.file

    fun release() {
        try {
            cache.release()
        } catch (_: Exception) {
        }
        dir.deleteRecursively()
        File(dir.parentFile, "${dir.name}_tmp").deleteRecursively()
    }

    companion object {
        val UPSTREAM_MARKER = "UPSTREAM".toByteArray()

        @Suppress("DEPRECATION")
        fun open(): OfflineCachePlaybackStack {
            val dir = File(System.getProperty("java.io.tmpdir"), "ftpmusic-offline-cache-${System.nanoTime()}")
            dir.mkdirs()
            val evictor = AdjustableCacheEvictor { 100L * 1024 * 1024 }
            val cache = SimpleCache(dir, evictor)
            // SecureStorage.put returns Boolean and OfflineModeManager fails closed —
            // relaxed MockK defaults Boolean to false, so enable() would no-op.
            val storage = mockk<SecureStorage>(relaxed = true)
            every { storage.put(any(), any()) } returns true
            every { storage.putAll(any()) } returns true
            val offline = OfflineModeManager(storage)
            val service = CacheService(
                mockk<TrackDao>(relaxed = true),
                mockk<WaveformRepository>(relaxed = true),
                dir,
                cache,
                evictor,
                storage,
            )
            return OfflineCachePlaybackStack(dir, cache, AtomicInteger(0), offline, service)
        }
    }
}

@OptIn(UnstableApi::class)
internal fun readToEnd(source: DataSource): ByteArray {
    val buf = ByteArray(8 * 1024)
    val out = ByteArrayOutputStream()
    var total = 0
    while (true) {
        val n = source.read(buf, 0, buf.size)
        if (n == -1) break
        check(n > 0) { "DataSource.read returned $n" }
        out.write(buf, 0, n)
        total += n
        check(total <= 8 * 1024 * 1024) { "cache read ran away ($total bytes)" }
    }
    return out.toByteArray()
}

internal fun Throwable.messages(): String {
    val parts = ArrayList<String>()
    var current: Throwable? = this
    var depth = 0
    while (current != null && depth < 8) {
        current.message?.let { parts.add(it) }
        current = current.cause
        depth++
    }
    return parts.joinToString(" | ")
}
