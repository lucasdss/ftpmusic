package com.lucasdss.ftpmusic.app.data.cache

import android.net.ConnectivityManager
import com.lucasdss.ftpmusic.app.di.NetworkAvailabilityHolder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-wide network policy snapshot for sync / download / playback gates (ADR-0105).
 * Updated by [NetworkPolicyHolder] and [ConnectivityNetworkWatcher].
 */
object NetworkPolicyState {
    private val _cellularMediaPolicy = MutableStateFlow(CellularMediaPolicy.AUTO_CACHE)

    /** Emits when [cellularMediaPolicy] changes so browse can reload on LOCAL_ONLY. */
    val cellularMediaPolicyFlow: StateFlow<CellularMediaPolicy> = _cellularMediaPolicy.asStateFlow()

    var cellularMediaPolicy: CellularMediaPolicy
        get() = _cellularMediaPolicy.value
        set(value) {
            _cellularMediaPolicy.value = value
        }

    @Volatile
    var librarySyncWifiOnly: Boolean = false

    /**
     * Active network is Wi‑Fi or Ethernet with INTERNET. Optimistic true until first probe.
     * StateFlow so Cast UI (ADR-0172) recomposes on transport changes from NetworkCallback.
     */
    private val _wifiOrEthernet = MutableStateFlow(true)
    val wifiOrEthernetFlow: StateFlow<Boolean> = _wifiOrEthernet.asStateFlow()

    var wifiOrEthernet: Boolean
        get() = _wifiOrEthernet.value
        set(value) {
            _wifiOrEthernet.value = value
        }

    /** One-shot override after user confirms cellular sync warn (not persisted). */
    @Volatile
    private var oneShotCellularSyncOverride: Boolean = false

    fun updateTransport(connectivity: ConnectivityManager) {
        wifiOrEthernet = NetworkTransportPolicy.isWifiOrEthernet(connectivity)
    }

    fun isCellularActive(): Boolean = NetworkAvailabilityHolder.hasOsNetwork.value && !wifiOrEthernet

    fun grantCellularSyncOverride() {
        oneShotCellularSyncOverride = true
    }

    fun consumeCellularSyncOverride(): Boolean {
        val granted = oneShotCellularSyncOverride
        oneShotCellularSyncOverride = false
        return granted
    }

    /**
     * Skip automatic metadata sync on cellular when hard-local or Wi‑Fi-only
     * (unless [allowCellularOverride] bypasses the Wi‑Fi-only flag only).
     */
    fun shouldSkipMetadataSync(allowCellularOverride: Boolean = false): Boolean {
        if (!isCellularActive()) return false
        if (cellularMediaPolicy == CellularMediaPolicy.LOCAL_ONLY) return true
        if (librarySyncWifiOnly && !allowCellularOverride) return true
        return false
    }

    /** Hard local on cellular — browse/stream/sync must stay on cache. */
    fun isCellularHardLocal(): Boolean = isCellularActive() && cellularMediaPolicy == CellularMediaPolicy.LOCAL_ONLY

    /**
     * DownloadManager priority gate on current transport.
     * Priority 0 = queue urgent, 1 = pin download, 2 = cache warm.
     */
    fun allowsDownloadPriority(priority: Int): Boolean {
        if (!isCellularActive()) return true
        return when (cellularMediaPolicy) {
            CellularMediaPolicy.AUTO_CACHE -> true
            CellularMediaPolicy.MINIMAL -> priority == 0
            CellularMediaPolicy.LOCAL_ONLY -> false
        }
    }

    /** Test helper. */
    internal fun resetForTests(
        policy: CellularMediaPolicy = CellularMediaPolicy.AUTO_CACHE,
        syncWifiOnly: Boolean = false,
        wifiOrEthernet: Boolean = true,
    ) {
        cellularMediaPolicy = policy
        librarySyncWifiOnly = syncWifiOnly
        this.wifiOrEthernet = wifiOrEthernet
        oneShotCellularSyncOverride = false
    }
}
