package com.lucasdss.ftpmusic.app.ui.player

import android.util.Log
import androidx.compose.runtime.mutableStateOf
import com.google.android.gms.cast.CastDevice
import com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyState
import com.lucasdss.ftpmusic.app.playback.PlayerHolder

/**
 * Global holder for Cast button state — accessible from any screen without prop drilling.
 * Similar pattern to PlayerHolder.
 */
object CastButtonState {
    /** Whether the Cast device picker dialog is currently shown. */
    val showDialog = mutableStateOf(false)

    /** Currently discovered Cast devices on the network. */
    val discoveredDevices = mutableStateOf<List<CastDevice>>(emptyList())

    /** Whether a Cast session is currently active. */
    val isCasting = mutableStateOf(false)

    /** Name of the connected Cast device (null if not connected). */
    val connectedDeviceName = mutableStateOf<String?>(null)

    /** Error message to show in a dialog when Cast connection fails. */
    val castErrorMessage = mutableStateOf<String?>(null)

    /** Device name currently attempting to connect (null = not connecting). */
    val connectingDeviceName = mutableStateOf<String?>(null)

    /** True while a user-forced MediaRouter active scan is in flight (~5s). */
    val isScanning = mutableStateOf(false)

    /** Soft signal: live-session requestStatus heartbeat missed (not a hard disconnect). */
    val connectionWeak = mutableStateOf(false)

    /**
     * ADR-0124: user aborted an in-flight connect. MediaService session callbacks
     * reject late onSessionStarted / remote=true while this is true.
     */
    @Volatile
    var connectUserAborted: Boolean = false

    /**
     * Visible on Wi‑Fi/Ethernet, or while casting/connecting (ADR-0172).
     * Zero discoveries on LAN still show the button so the picker can open and
     * request ACTIVE_SCAN (passive discovery alone must not hide the affordance).
     */
    val isButtonVisible: Boolean
        get() =
            NetworkPolicyState.wifiOrEthernet ||
                isCasting.value ||
                connectingDeviceName.value != null

    /**
     * Close the picker when the Cast affordance is no longer visible (e.g. left
     * Wi‑Fi while idle). Cancels an in-flight connect if one was armed.
     */
    fun dismissPickerIfNotVisible() {
        if (isButtonVisible || !showDialog.value) return
        showDialog.value = false
        onConnectCancelled?.invoke()
    }

    /**
     * Fired at the start of [disconnect], **before** `Player.stop()`.
     * MediaService captures the mapped Dual index + receiver playhead while
     * CastPlayer is still READY and arms the handoff flag so pause
     * `saveQueueState` cannot persist a window index.
     */
    var onDisconnectPrepare: (() -> Unit)? = null

    /**
     * Callback invoked immediately when the user initiates Cast disconnection.
     * MediaService registers here to update the notification
     * and PlayerHolder before the async Cast SDK disconnect completes.
     * Runs **after** [onDisconnectPrepare] and `Player.stop()`.
     */
    var onDisconnectRequested: (() -> Unit)? = null

    /**
     * Callback for the device-switch flow (A→B): tears down the CURRENT Cast
     * SDK session + deselects its MediaRouter route WITHOUT clearing app state,
     * so route.select(B) creates a fresh connection. MediaService registers here
     * to call endCurrentCastSession(). Distinct from onDisconnectRequested,
     * which also resets state and switches to local playback.
     */
    var onEndSessionForSwitchRequested: (() -> Unit)? = null

    /**
     * Callback for a manual connect request. MediaService registers here to own
     * route selection: it ends any stale/desynced session BEFORE route.select()
     * (so the select is never a no-op) and arms a connect timeout that clears
     * the "Connecting…" state on failure — the reconnect hang fix.
     */
    var onConnectRequested: ((CastDevice) -> Unit)? = null

    /**
     * Callback when the user cancels a pending connect (picker Cancel/dismiss).
     * MediaService cancels the connect timeout and clears connecting state.
     */
    var onConnectCancelled: (() -> Unit)? = null

    /**
     * Callback for user-forced device rediscovery (picker "Search again").
     * NavHost registers here to re-toggle MediaRouter discovery + refresh routes.
     */
    var onForceScanRequested: (() -> Unit)? = null

    /** Request a force scan if one is not already running. */
    fun requestForceScan() {
        if (isScanning.value) return
        onForceScanRequested?.invoke()
    }

    /** Disconnects the active Cast session. */
    fun disconnect() {
        try {
            // 1. Snapshot Dual index + approx playhead BEFORE stop (Cast disconnect handoff plan).
            try {
                onDisconnectPrepare?.invoke()
            } catch (e: Exception) {
                Log.w("ftpmusic-cast", "[CastButtonState] Disconnect prepare failed: ${e.message}")
            }

            // 2. Stop playback on Cast device while CastPlayer is still the active player
            try {
                PlayerHolder.player?.stop()
            } catch (_: Exception) {}

            // 3. Clear UI state
            isCasting.value = false
            connectedDeviceName.value = null
            connectingDeviceName.value = null
            connectionWeak.value = false
            connectUserAborted = false

            // 4. MediaService handles switch to ExoPlayer, Cast SDK handles session
            onDisconnectRequested?.invoke()

            Log.d("ftpmusic-cast", "[CastButtonState] Disconnected from Cast session")
        } catch (e: Exception) {
            Log.w("ftpmusic-cast", "[CastButtonState] Disconnect failed: ${e.message}")
        }
    }

    /** Ends the current Cast session WITHOUT clearing state — for device switch A→B. */
    fun endSessionForSwitch() {
        try {
            onEndSessionForSwitchRequested?.invoke()
            android.util.Log.d("ftpmusic-cast", "[CastButtonState] Ended session for device switch")
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-cast", "[CastButtonState] End-session-for-switch failed: ${e.message}")
        }
    }
}
