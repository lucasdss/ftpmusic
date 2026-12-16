package com.lucasdss.ftpmusic.app.ui.library

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyHolder
import com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyState
import com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao
import com.lucasdss.ftpmusic.app.data.db.DailyMixEntity
import com.lucasdss.ftpmusic.app.data.db.GenreMixDao
import com.lucasdss.ftpmusic.app.data.db.LibrarySyncMode
import com.lucasdss.ftpmusic.app.data.db.LyricsCacheDao
import com.lucasdss.ftpmusic.app.data.db.MetadataSyncWorker
import com.lucasdss.ftpmusic.app.data.db.PlaylistDao
import com.lucasdss.ftpmusic.app.data.db.SyncExitGate
import com.lucasdss.ftpmusic.app.data.db.SyncStatus
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.components.FittingText
import com.lucasdss.ftpmusic.app.ui.textBodyM
import com.lucasdss.ftpmusic.app.ui.textDisplay
import com.lucasdss.ftpmusic.app.ui.textHeadingL
import com.lucasdss.ftpmusic.app.ui.textHeadingM
import com.lucasdss.ftpmusic.app.ui.textHeadingS
import com.lucasdss.ftpmusic.app.ui.textLabelL
import com.lucasdss.ftpmusic.app.ui.textLabelM
import com.lucasdss.ftpmusic.app.ui.textMicro
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class CellularSyncWarn {
    FIRST_LOGIN,
    BLOCKED_LOCAL_ONLY,
}

data class DailyMixState(
    val buildingDailyMix: Boolean = false,
    val dailyMixProgress: Int = 0,
    val dailyMixTotal: Int = 0,
)

@HiltViewModel
class SyncingViewModel @Inject constructor(
    private val metadataSyncWorker: MetadataSyncWorker,
    private val metadataDao: CachedMetadataDao,
    private val trackDao: TrackDao,
    private val genreMixDao: GenreMixDao,
    private val playlistDao: PlaylistDao,
    private val lyricsCacheDao: LyricsCacheDao,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: Context,
    private val dailyMixRepository: com.lucasdss.ftpmusic.app.data.repository.DailyMixRepository,
    private val networkPolicyHolder: NetworkPolicyHolder,
) : ViewModel() {

    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private val _dailyMix = MutableStateFlow(DailyMixState())
    val dailyMix: StateFlow<DailyMixState> = _dailyMix.asStateFlow()

    private val _isDone = MutableStateFlow(false)
    val isDone: StateFlow<Boolean> = _isDone.asStateFlow()

    private val _isError = MutableStateFlow(false)
    val isError: StateFlow<Boolean> = _isError.asStateFlow()

    /** Soft-stop / incomplete drain — stay on screen; Continue skips mixes. */
    private val _isPartial = MutableStateFlow(false)
    val isPartial: StateFlow<Boolean> = _isPartial.asStateFlow()

    /** Cellular dialog dismissed without starting sync — paused, not success. */
    private val _isCancelled = MutableStateFlow(false)
    val isCancelled: StateFlow<Boolean> = _isCancelled.asStateFlow()

    /** null = no dialog; FIRST_LOGIN / BLOCKED_LOCAL_ONLY for cellular gates. */
    private val _cellularWarn = MutableStateFlow<CellularSyncWarn?>(null)
    val cellularWarn: StateFlow<CellularSyncWarn?> = _cellularWarn.asStateFlow()

    private var elapsedJob: kotlinx.coroutines.Job? = null
    private var syncJob: kotlinx.coroutines.Job? = null
    private var pendingUserTriggered: Boolean = false
    private var pendingRebuildOnly: Boolean = false
    private var observedRunId: Long = 0L

    fun startSync(userTriggered: Boolean = false, rebuildOnly: Boolean = false) {
        pendingUserTriggered = userTriggered
        pendingRebuildOnly = rebuildOnly
        // First-login FULL on cellular: warn (or block if hard local).
        if (!rebuildOnly && !userTriggered) {
            if (NetworkPolicyState.isCellularHardLocal()) {
                _cellularWarn.value = CellularSyncWarn.BLOCKED_LOCAL_ONLY
                return
            }
            if (networkPolicyHolder.shouldWarnFirstLoginOnCellular()) {
                _cellularWarn.value = CellularSyncWarn.FIRST_LOGIN
                return
            }
        }
        beginSync(userTriggered, rebuildOnly, allowCellularOverride = false)
    }

    fun confirmCellularSync() {
        val warn = _cellularWarn.value
        _cellularWarn.value = null
        if (warn == CellularSyncWarn.BLOCKED_LOCAL_ONLY) {
            _isError.value = true
            _isDone.value = true
            return
        }
        NetworkPolicyState.grantCellularSyncOverride()
        beginSync(pendingUserTriggered, pendingRebuildOnly, allowCellularOverride = true)
    }

    fun cancelCellularSync() {
        _cellularWarn.value = null
        _isCancelled.value = true
        _isError.value = false
        _isPartial.value = false
        _isDone.value = false
    }

    /** Soft-stop / cancelled Continue — leave without claiming success or rebuilding mixes. */
    fun continueIncomplete() {
        _isPartial.value = false
        _isCancelled.value = false
        _isDone.value = true
        _isError.value = false
        // Mark as cancelled-path for UI toast suppression via isPartial flag replay:
        // callers use continueIncompleteOnly onComplete without success toast.
        _status.update { it.copy(phase = "incomplete_continue", isRunning = false) }
    }

    private fun beginSync(userTriggered: Boolean, rebuildOnly: Boolean, allowCellularOverride: Boolean) {
        syncJob?.cancel()
        _isDone.value = false
        _isError.value = false
        _isPartial.value = false
        _isCancelled.value = false
        observedRunId = 0L
        syncJob = viewModelScope.launch {
            val existing = metadataDao.albumCount()
            // rebuildOnly: just regenerate Daily Mixes, no server sync
            if (rebuildOnly) {
                _status.value = SyncStatus(
                    albums = existing,
                    albumsTotal = existing,
                    artists = metadataDao.artistCount(),
                    trackCount = try {
                        trackDao.trackCountAll()
                    } catch (_: Exception) {
                        metadataDao.cachedTrackCount()
                    },
                    genres = genreMixDao.getTopGenres().size,
                    phase = "complete",
                    isRunning = false,
                    runId = 1L,
                    drainComplete = true,
                )
                startElapsedTimer()
                generateDailyMixesSync(manual = true)
                _isDone.value = true
                elapsedJob?.cancel()
                return@launch
            }
            val mixTotal = dailyMixRepository.getAll().size
            _status.value = SyncStatus(
                albumsTotal = 0,
                artistsTotal = 0,
                genresTotal = 0,
                albumTracksProgressTotal = 0,
                dailyMixTotal = mixTotal,
                phase = "albums",
                isRunning = true,
            )
            startElapsedTimer()
            // Retry loop (ADR-0106) for both first-login and user-triggered —
            // null syncNowAsync must not latch a stale prior phase=complete.
            // SyncingScreen owns this session: bypass cooldown; adopt an already-running job.
            // StateFlow keeps the latest status only. A run that reaches complete/error
            // before observe never replays isRunning=true, so that terminal (newer runId,
            // or the adopted run) must unblock the exit gate.
            val runFloor = metadataSyncWorker.status.value.runId
            var retries = 0
            var job: kotlinx.coroutines.Job? = null
            var adoptedRunId = 0L
            while (job == null && adoptedRunId == 0L && retries < 3) {
                job = if (userTriggered) {
                    metadataSyncWorker.syncNowAsync(
                        forceTrackResync = true,
                        allowCellularOverride = allowCellularOverride,
                        bypassCooldown = true,
                    )
                } else {
                    metadataSyncWorker.syncNowAsync(
                        mode = LibrarySyncMode.FULL,
                        allowCellularOverride = allowCellularOverride,
                        bypassCooldown = true,
                    )
                }
                if (job == null) {
                    val current = metadataSyncWorker.status.value
                    if (current.isRunning && current.runId > 0L) {
                        adoptedRunId = current.runId
                        break
                    }
                    metadataSyncWorker.status.first { !it.isRunning }
                    retries++
                }
            }
            if (job == null && adoptedRunId == 0L) {
                elapsedJob?.cancel()
                _isError.value = true
                _isDone.value = true
                return@launch
            }
            val started = awaitWorkerRun(runFloor, adoptedRunId)
            observedRunId = started.runId
            mergeWorkerStatus(started, mixTotal)
            metadataSyncWorker.status.collect { s ->
                mergeWorkerStatus(s, mixTotal)
                when {
                    SyncExitGate.shouldAutoComplete(s, observedRunId) -> {
                        appContext.getSharedPreferences(MetadataSyncWorker.PREFS_NAME, Context.MODE_PRIVATE).edit()
                            .putInt("sync_albums", s.albums)
                            .putInt("sync_artists", s.artists)
                            .putInt("sync_tracks", s.trackCount)
                            .putInt("sync_genres", s.genres)
                            .apply()
                        startDailyMixPhase()
                        generateDailyMixesSync()
                        _isDone.value = true
                        elapsedJob?.cancel()
                        return@collect
                    }
                    SyncExitGate.isSoftStopped(s, observedRunId) -> {
                        _isPartial.value = true
                        elapsedJob?.cancel()
                        return@collect
                    }
                    SyncExitGate.isErrorForRun(s, observedRunId) -> {
                        _isError.value = true
                        _isDone.value = true
                        elapsedJob?.cancel()
                        return@collect
                    }
                }
            }
        }
    }

    private suspend fun awaitWorkerRun(runFloor: Long, adoptedRunId: Long): SyncStatus =
        metadataSyncWorker.status.first { workerStatus ->
            isObservableWorkerStatus(workerStatus, runFloor, adoptedRunId)
        }

    /**
     * StateFlow keeps the latest status only, so a run that finishes before observe
     * is visible as complete/error with [SyncStatus.runId] above [runFloor].
     * A terminal still sitting on [runFloor] belongs to the previous run.
     */
    private fun isObservableWorkerStatus(
        workerStatus: SyncStatus,
        runFloor: Long,
        adoptedRunId: Long,
    ): Boolean {
        if (workerStatus.runId <= 0L) return false
        val terminal = workerStatus.phase == "complete" || workerStatus.phase == "error"
        if (adoptedRunId > 0L) {
            return workerStatus.runId == adoptedRunId && (workerStatus.isRunning || terminal)
        }
        if (!workerStatus.isRunning && workerStatus.runId > runFloor && terminal) return true
        return workerStatus.isRunning
    }

    private fun mergeWorkerStatus(s: SyncStatus, mixTotal: Int) {
        _status.update {
            it.copy(
                albums = s.albums, albumsTotal = s.albumsTotal,
                artists = s.artists, artistsTotal = s.artistsTotal,
                genres = s.genres, genresTotal = s.genresTotal,
                albumTracksProgress = s.albumTracksProgress,
                albumTracksProgressTotal = s.albumTracksProgressTotal,
                trackCount = s.trackCount,
                phase = s.phase, isRunning = s.isRunning,
                dailyMixTotal = mixTotal,
                runId = s.runId,
                drainComplete = s.drainComplete,
            )
        }
    }

    private fun startElapsedTimer() {
        elapsedJob?.cancel()
        elapsedJob = viewModelScope.launch {
            val startMs = System.currentTimeMillis()
            while (isActive) {
                _status.update { it.copy(elapsedMs = System.currentTimeMillis() - startMs) }
                delay(1000L)
            }
        }
    }

    private fun startDailyMixPhase() {
        _status.update { it.copy(phase = "dailyMix", isRunning = true) }
    }

    /** Generate/refresh every Custom Daily Mix, reporting per-mix progress. */
    private suspend fun generateDailyMixesSync(manual: Boolean = false) {
        var mixTotal = 0
        try {
            val today = java.time.LocalDate.now().toString()
            mixTotal = dailyMixRepository.getAll().size
            if (mixTotal == 0) return

            _dailyMix.value =
                DailyMixState(buildingDailyMix = true, dailyMixTotal = mixTotal, dailyMixProgress = 0)

            // DM-16: rebuild/manual activates; automatic sync post-phase only
            // builds pending so sticky Home cards are not swapped mid-session.
            dailyMixRepository.generateAll(
                today,
                manual = manual,
                activate = manual,
            ) { done, _ ->
                _dailyMix.value = _dailyMix.value.copy(dailyMixProgress = done)
                _status.value = _status.value.copy(dailyMixProgress = done)
                delay(300) // let UI show progress per mix
            }
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-dailymix",
                "syncScreen generateAll done date=$today total=$mixTotal manual=$manual activate=$manual",
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            android.util.Log.w("ftpmusic", "[DailyMix] generation failed: ${e.message}", e)
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.e(
                "ftpmusic-dailymix",
                "syncScreen generateAll fail total=$mixTotal manual=$manual",
                e,
            )
        } finally {
            _dailyMix.value = _dailyMix.value.copy(buildingDailyMix = false)
            _status.value = _status.value.copy(
                dailyMixProgress = mixTotal,
                dailyMixTotal = mixTotal,
                isRunning = false,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SyncingScreen(
    onComplete: () -> Unit,
    userTriggered: Boolean = false,
    rebuildOnly: Boolean = false,
    viewModel: SyncingViewModel = hiltViewModel(),
) {
    LaunchedEffect(Unit) { viewModel.startSync(userTriggered, rebuildOnly) }
    val status by viewModel.status.collectAsStateWithLifecycle()
    val isDone by viewModel.isDone.collectAsStateWithLifecycle()
    val isError by viewModel.isError.collectAsStateWithLifecycle()
    val isPartial by viewModel.isPartial.collectAsStateWithLifecycle()
    val isCancelled by viewModel.isCancelled.collectAsStateWithLifecycle()
    val cellularWarn by viewModel.cellularWarn.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // First-login: block system back (bottom bar also hidden on syncing*).
    if (!userTriggered && !rebuildOnly) {
        androidx.activity.compose.BackHandler(enabled = true) { /* no-op */ }
    }

    if (cellularWarn != null) {
        AlertDialog(
            onDismissRequest = { viewModel.cancelCellularSync() },
            title = {
                Text(
                    if (cellularWarn == CellularSyncWarn.BLOCKED_LOCAL_ONLY) {
                        "Wi-Fi required"
                    } else {
                        "Use mobile data?"
                    },
                )
            },
            text = {
                Text(
                    if (cellularWarn == CellularSyncWarn.BLOCKED_LOCAL_ONLY) {
                        "Cellular local-only is enabled. Connect to Wi-Fi to sync your library, or change Downloads settings."
                    } else {
                        "Library resync downloads catalog metadata only (not audio files) over your mobile network. Continue?"
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (cellularWarn == CellularSyncWarn.BLOCKED_LOCAL_ONLY) {
                            viewModel.cancelCellularSync()
                        } else {
                            viewModel.confirmCellularSync()
                        }
                    },
                ) {
                    Text(
                        if (cellularWarn == CellularSyncWarn.BLOCKED_LOCAL_ONLY) "OK" else "Sync anyway",
                    )
                }
            },
            dismissButton = {
                if (cellularWarn != CellularSyncWarn.BLOCKED_LOCAL_ONLY) {
                    TextButton(onClick = { viewModel.cancelCellularSync() }) {
                        Text("Cancel")
                    }
                }
            },
        )
    }

    LaunchedEffect(isDone, status.phase) {
        if (isDone) {
            val incompleteContinue = status.phase == "incomplete_continue"
            if (userTriggered) {
                Toast.makeText(
                    context,
                    if (isError) {
                        "Sync failed — check connection"
                    } else if (incompleteContinue) {
                        "Sync incomplete"
                    } else {
                        "Sync complete"
                    },
                    Toast.LENGTH_SHORT,
                ).show()
                return@LaunchedEffect
            }
            if (isError) {
                Toast.makeText(context, "Sync failed — check connection", Toast.LENGTH_SHORT).show()
                return@LaunchedEffect
            }
            if (incompleteContinue) {
                onComplete()
                return@LaunchedEffect
            }
            Toast.makeText(context, "Sync complete", Toast.LENGTH_SHORT).show()
            onComplete()
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.6f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse",
    )

    val rows = status.toRows()

    Box(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF0D0D14), Color(0xFF1A1A2E)))),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            // Logo pulse (unchanged)
            Text("♫", fontSize = 48.sp, color = MaterialTheme.colorScheme.primary.copy(alpha = pulse))
            Spacer(Modifier.height(24.dp))
            Text("Syncing your library…", color = Color.White, fontSize = textDisplay(), fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(
                "Metadata only — audio stays on your server until you play or download",
                color = Color(0xFF666666),
                fontSize = textBodyM(),
            )

            Spacer(Modifier.height(32.dp))

            // ── Row table ────────────────────────────────
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rows.forEach { row ->
                    SyncRowCard(row)
                }
            }

            Spacer(Modifier.height(24.dp))

            // ── Elapsed timer or status ──────────────────
            if (!isDone && !isPartial && !isCancelled) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Elapsed ${formatSyncDuration(status.elapsedMs)}",
                        color = Color(0xFF888888),
                        fontSize = textBodyM(),
                    )
                    if (status.isRunning) {
                        Spacer(Modifier.width(8.dp))
                        CircularProgressIndicator(
                            color = Color(0xFFFFA726),
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                }
            } else if (isPartial || isCancelled || isError || (isDone && userTriggered)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    when {
                        isCancelled -> {
                            Text(
                                "Sync paused",
                                color = Color(0xFFFFA726),
                                fontSize = textHeadingM(),
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Library sync was not started.\nResume when ready.",
                                color = Color(0xFF888888),
                                fontSize = textBodyM(),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        }
                        isPartial -> {
                            Text(
                                "Sync incomplete",
                                color = Color(0xFFFFA726),
                                fontSize = textHeadingM(),
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Some album tracks could not be fetched.\nRetry to finish, or continue with a partial library.",
                                color = Color(0xFF888888),
                                fontSize = textBodyM(),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        }
                        isError -> {
                            Text(
                                "Sync failed",
                                color = Color(0xFFE84040),
                                fontSize = textHeadingM(),
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Check your connection, then tap Retry.\nYour server settings stay saved.",
                                color = Color(0xFF888888),
                                fontSize = textBodyM(),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        }
                        else -> {
                            Text(
                                "Ready! 🎵",
                                color = MaterialTheme.colorScheme.primary,
                                fontSize = textHeadingM(),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (isError || isPartial || isCancelled) {
                            OutlinedButton(
                                onClick = { viewModel.startSync(userTriggered, rebuildOnly) },
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text(
                                    if (isCancelled) "Resume" else "Retry",
                                    fontSize = textHeadingS(),
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Button(
                                onClick = {
                                    if (isPartial || isCancelled) {
                                        viewModel.continueIncomplete()
                                    } else {
                                        onComplete()
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text(
                                    if (userTriggered && isError) "OK" else "Continue",
                                    color = Color.White,
                                    fontSize = textHeadingS(),
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        } else {
                            Button(
                                onClick = onComplete,
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text("OK", color = Color.White, fontSize = textHeadingS(), fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncRowCard(row: SyncStatus.Row) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(LocalFtpColors.current.surface)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Status icon
        Text(
            row.icon,
            fontSize = textHeadingS(),
            color = statusColor(row.icon, MaterialTheme.colorScheme.primary, LocalFtpColors.current.navUnselected),
            modifier = Modifier.width(24.dp),
        )
        Spacer(Modifier.width(12.dp))
        // Label + progress bar
        Column(Modifier.weight(1f)) {
            FittingText(
                text = row.label,
                color = Color.White,
                fontSize = textBodyM(),
                minFontSize = textMicro(),
                modifier = Modifier.fillMaxWidth(),
            )
            if (row.showProgress && row.total > 0) {
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { if (row.total > 0) row.progress.toFloat() / row.total else 0f },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = Color.White.copy(alpha = 0.1f),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        // Count
        val countText = if (row.total > 0) {
            "${formatNumber(row.progress)} / ${formatNumber(row.total)}"
        } else {
            formatNumber(row.progress)
        }
        Text(countText, color = Color(0xFF888888), fontSize = textLabelL())
    }
}

private fun statusColor(icon: String, accent: Color, idle: Color) = when (icon) {
    "✓" -> accent
    "⟳" -> Color(0xFFFFA726)
    else -> idle
}

private fun formatNumber(n: Int): String = if (n >= 1000) "%,d".format(java.util.Locale.US, n) else n.toString()

internal fun formatSyncDuration(ms: Long): String {
    val sec = ms / 1000
    val min = sec / 60
    val s = sec % 60
    return "%02d:%02d".format(min, s)
}
