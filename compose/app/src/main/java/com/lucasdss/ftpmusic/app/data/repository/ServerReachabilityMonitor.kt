package com.lucasdss.ftpmusic.app.data.repository

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.di.DynamicBaseUrl
import com.lucasdss.ftpmusic.app.di.NetworkAvailabilityHolder
import com.lucasdss.ftpmusic.app.di.ReachabilityStateHolder
import com.lucasdss.ftpmusic.app.di.SubsonicCredentials
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/**
 * Keeps [ReachabilityStateHolder] honest when the UI is idle.
 *
 * Stuck-offline root cause: transport failures flip unreachable, and recovery
 * needs a Subsonic-validated success (probe or requireOk) — raw HTTP proceed
 * alone does not clear the flag. Idle UI would linger Offline without this
 * keepalive. This monitor:
 *  - pings Subsonic on a keepalive timer (15s unreachable / 60s reachable)
 *  - probes immediately (debounced) when OS reports INTERNET via NetworkCallback
 *  - mirrors OS network up/down into [NetworkAvailabilityHolder] (airplane gate)
 *
 * Does NOT touch [OfflineModeManager] (intentional Simulate Offline stays sticky).
 */
@Singleton
class ServerReachabilityMonitor(
    private val api: SubsonicApi,
    private val offlineModeManager: OfflineModeManager,
    private val networkWatcher: NetworkWatcher,
    private val dispatcher: CoroutineDispatcher,
    private val clockMs: () -> Long,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        api: SubsonicApi,
        offlineModeManager: OfflineModeManager,
    ) : this(
        api = api,
        offlineModeManager = offlineModeManager,
        networkWatcher = ConnectivityNetworkWatcher(context),
        dispatcher = Dispatchers.IO,
        clockMs = { System.currentTimeMillis() },
    )

    companion object {
        const val INTERVAL_UNREACHABLE_MS = 15_000L
        const val INTERVAL_REACHABLE_MS = 60_000L
        /** Background keepalive while NetworkCallback stays registered. */
        const val INTERVAL_BACKGROUND_MS = 15 * 60_000L
        const val NETWORK_DEBOUNCE_MS = 1_000L
        const val PROBE_TIMEOUT_MS = 5_000L
        private const val TAG = "ftpmusic-reachability"
    }

    private val auth = SubsonicAuthHelper()
    private val probeMutex = Mutex()

    @Volatile
    private var started = false
    @Volatile
    private var appForeground = true
    private var scope: CoroutineScope? = null
    private var keepaliveJob: Job? = null
    private var lastDebouncedProbeAt = 0L

    fun start() {
        if (started) return
        started = true
        appForeground = true
        val s = CoroutineScope(dispatcher + SupervisorJob())
        scope = s
        try {
            networkWatcher.start(
                onAvailable = {
                    NetworkAvailabilityHolder.setAvailable(true)
                    onNetworkAvailable()
                },
                onLost = {
                    NetworkAvailabilityHolder.setAvailable(false)
                },
            )
        } catch (e: Exception) {
            Log.w(TAG, "NetworkCallback register failed: ${e.message}")
        }
        startKeepaliveLoop(s, probeImmediately = false)
        Log.i(TAG, "Reachability monitor started")
    }

    /**
     * Process foreground/background. Never unregisters [NetworkWatcher] —
     * only slows or resumes the Subsonic keepalive ping.
     */
    fun setAppForeground(foreground: Boolean) {
        if (!started) {
            appForeground = foreground
            return
        }
        if (appForeground == foreground) return
        appForeground = foreground
        val s = scope ?: return
        startKeepaliveLoop(s, probeImmediately = foreground)
        Log.i(TAG, "Reachability appForeground=$foreground interval=${currentIntervalMs()}ms")
    }

    private fun startKeepaliveLoop(s: CoroutineScope, probeImmediately: Boolean) {
        keepaliveJob?.cancel()
        keepaliveJob = s.launch {
            if (probeImmediately) {
                try {
                    probeOnce()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Foreground resume probe failed: ${e.message}")
                }
            }
            while (isActive) {
                delay(currentIntervalMs())
                try {
                    probeOnce()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Keepalive probe failed: ${e.message}")
                }
            }
        }
    }

    fun stop() {
        if (!started) return
        started = false
        keepaliveJob?.cancel()
        keepaliveJob = null
        try {
            networkWatcher.stop()
        } catch (e: Exception) {
            Log.w(TAG, "NetworkCallback unregister failed: ${e.message}")
        }
        scope?.cancel()
        scope = null
        Log.i(TAG, "Reachability monitor stopped")
    }

    /** Interval used by the keepalive loop (readable for tests). */
    fun currentIntervalMs(): Long {
        if (!appForeground) return INTERVAL_BACKGROUND_MS
        return if (ReachabilityStateHolder.isReachable.value) {
            INTERVAL_REACHABLE_MS
        } else {
            INTERVAL_UNREACHABLE_MS
        }
    }

    /**
     * OS network became available. Debounced so onAvailable + onCapabilitiesChanged
     * storms collapse to one probe.
     */
    fun onNetworkAvailable() {
        val now = clockMs()
        if (now - lastDebouncedProbeAt < NETWORK_DEBOUNCE_MS) return
        lastDebouncedProbeAt = now
        val s = scope
        if (s == null) {
            return
        }
        s.launch {
            try {
                probeOnce()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Debounced probe failed: ${e.message}")
            }
        }
    }

    /**
     * Single-flight Subsonic ping. Updates [ReachabilityStateHolder] explicitly
     * so unit tests (mocked API, no OkHttp interceptor) still flip UI state.
     *
     * @return true if ping succeeded; false if skipped or failed.
     */
    suspend fun probeOnce(): Boolean = probeMutex.withLock {
        // Pre-flight reads touch singletons that tests mock/unmock; a transient
        // read failure must not crash the background keepalive or leak an
        // uncaught exception. Treat it as "not ready" — do NOT mark the server down.
        val (username, password) = try {
            if (offlineModeManager.isOfflineEnabled()) return@withLock false
            if (!DynamicBaseUrl.isConfigured()) return@withLock false
            val u = SubsonicCredentials.username
            val p = SubsonicCredentials.password
            if (u.isBlank() || p.isBlank()) return@withLock false
            u to p
        } catch (e: CancellationException) {
            throw e // keep stop()/cancel cooperative
        } catch (e: Exception) {
            Log.w(TAG, "Probe pre-flight read failed: ${e.message}")
            return@withLock false // not a server-down signal
        }

        return@withLock try {
            withTimeout(PROBE_TIMEOUT_MS) {
                val params = auth.buildAuthParams(username, password)
                val response = api.ping(username, params.getValue("t"), params.getValue("s"))
                // Subsonic HTTP 200 + status=failed must not mark reachable (connect parity).
                auth.requireOk(response)
            }
            ReachabilityStateHolder.onProbeSuccess()
            true
        } catch (e: TimeoutCancellationException) {
            ReachabilityStateHolder.onProbeFailure()
            false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ReachabilityStateHolder.onProbeFailure()
            false
        }
    }
}

/** Abstraction over ConnectivityManager so unit tests can fire net-up/down without Robolectric. */
interface NetworkWatcher {
    fun start(onAvailable: () -> Unit, onLost: () -> Unit = {})
    fun stop()
}

class ConnectivityNetworkWatcher(
    private val connectivity: ConnectivityManager,
    private val request: NetworkRequest? = null,
) : NetworkWatcher {
    constructor(context: Context) : this(
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager,
    )

    private var callback: ConnectivityManager.NetworkCallback? = null

    override fun start(onAvailable: () -> Unit, onLost: () -> Unit) {
        // Seed before callbacks so airplane-at-boot is honest immediately.
        NetworkAvailabilityHolder.initialize(connectivity)
        com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyState.updateTransport(connectivity)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyState.updateTransport(connectivity)
                onAvailable()
            }

            override fun onLost(network: Network) {
                // WiFi drop while cell still up → re-check activeNetwork (ADR 0051).
                reconcileOsNetwork(onAvailable, onLost)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyState.updateTransport(connectivity)
                if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    onAvailable()
                } else {
                    reconcileOsNetwork(onAvailable, onLost)
                }
            }
        }
        callback = cb
        val req = request ?: NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        connectivity.registerNetworkCallback(req, cb)
    }

    /** Lost/caps-down for one iface must not flip local-only if another still has INTERNET. */
    private fun reconcileOsNetwork(onAvailable: () -> Unit, onLost: () -> Unit) {
        com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyState.updateTransport(connectivity)
        if (NetworkAvailabilityHolder.hasInternetCapability(connectivity)) {
            onAvailable()
        } else {
            onLost()
        }
    }

    override fun stop() {
        val cb = callback ?: return
        callback = null
        connectivity.unregisterNetworkCallback(cb)
    }
}
