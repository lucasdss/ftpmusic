package com.lucasdss.ftpmusic.app.playback

import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyState
import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.network.CustomHeadersInterceptor
import com.lucasdss.ftpmusic.app.data.network.RequestTraceInterceptor
import com.lucasdss.ftpmusic.app.di.NetworkAvailabilityHolder
import com.lucasdss.ftpmusic.app.di.ReachabilityStateHolder
import java.io.IOException
import okhttp3.OkHttpClient

/**
 * Upstream data source that fails fast (IOException) before opening a socket when:
 * - software offline mode is enabled ([OfflineModeManager]), OR
 * - OS has no INTERNET capability ([NetworkAvailabilityHolder]), OR
 * - cellular + [CellularMediaPolicy.LOCAL_ONLY] (ADR-0105), OR
 * - the Subsonic server is marked unreachable ([ReachabilityStateHolder]).
 *
 * Outside-LAN / 5G with a home Navidrome: phone has cellular but ping fails →
 * reachability false. Airplane: OS network false immediately (no socket stall).
 * Cache hits never reach this source — CacheDataSource serves them from disk.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class OfflineAwareHttpDataSource(
    private val offlineModeManager: OfflineModeManager,
    private val delegate: DataSource,
    private val isServerReachable: () -> Boolean = { ReachabilityStateHolder.isReachable.value },
    private val hasOsNetwork: () -> Boolean = { NetworkAvailabilityHolder.hasOsNetwork.value },
    private val isCellularHardLocal: () -> Boolean = { NetworkPolicyState.isCellularHardLocal() },
) : DataSource by delegate {

    override fun open(dataSpec: DataSpec): Long {
        if (offlineModeManager.isQueueEnabled()) {
            throw IOException("Offline mode — network blocked")
        }
        if (!hasOsNetwork()) {
            throw IOException("No network — network blocked")
        }
        if (isCellularHardLocal()) {
            throw IOException("Cellular local-only — network blocked")
        }
        if (!isServerReachable()) {
            throw IOException("Server unreachable — network blocked")
        }
        return delegate.open(dataSpec)
    }
}

/**
 * [DataSource.Factory] for [OfflineAwareHttpDataSource]. Wraps the default
 * HTTP factory so ExoPlayer's upstream can never open a socket while offline
 * mode is on, OS network is down, or the server is known unreachable.
 *
 * Default upstream is OkHttp with [CustomHeadersInterceptor] so reverse-proxy
 * headers match the Subsonic Retrofit client.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class OfflineAwareHttpDataSourceFactory(
    private val offlineModeManager: OfflineModeManager,
    private val upstreamFactory: DataSource.Factory = defaultUpstreamFactory(),
) : DataSource.Factory {
    override fun createDataSource(): DataSource {
        val upstream = upstreamFactory.createDataSource()
        val traced = (upstream as? DefaultHttpDataSource)?.let { TracingHttpDataSource(it) } ?: upstream
        return OfflineAwareHttpDataSource(offlineModeManager, traced)
    }

    companion object {
        fun defaultUpstreamFactory(): DataSource.Factory {
            val client = OkHttpClient.Builder()
                .addInterceptor(RequestTraceInterceptor())
                .addInterceptor(CustomHeadersInterceptor())
                .build()
            return OkHttpDataSource.Factory(client)
        }
    }
}

/**
 * Sets a fresh [RequestTraceInterceptor.HEADER] on each playback open so a
 * stream failure shares `req` with ftpmusic-session. The path is logged
 * without the query.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class TracingHttpDataSource(
    private val delegate: DefaultHttpDataSource,
) : DataSource by delegate {
    override fun open(dataSpec: DataSpec): Long {
        val reqId = RequestTraceInterceptor.newRequestId()
        delegate.setRequestProperty(RequestTraceInterceptor.HEADER, reqId)
        val path = dataSpec.uri.path ?: "/"
        return try {
            val opened = delegate.open(dataSpec)
            val code = delegate.responseCode
            if (RequestTraceInterceptor.shouldLogStatus(path, code)) {
                RequestTraceInterceptor.logOutcome(reqId, "GET", path, "status=$code")
            }
            opened
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            if (RequestTraceInterceptor.shouldLogStatus(path, e.responseCode)) {
                RequestTraceInterceptor.logOutcome(reqId, "GET", path, "status=${e.responseCode}")
            }
            throw e
        } catch (e: IOException) {
            if (RequestTraceInterceptor.shouldLogIOException(e)) {
                RequestTraceInterceptor.logOutcome(reqId, "GET", path, "err=${e.javaClass.simpleName}", e)
            }
            throw e
        }
    }
}
