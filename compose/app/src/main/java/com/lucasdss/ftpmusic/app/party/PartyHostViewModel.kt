package com.lucasdss.ftpmusic.app.party

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.ui.player.PartyHubTab
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class PartyHostViewModel @Inject constructor(
    private val controller: PartySessionController,
    private val health: PartyHealthProbe,
    private val mirror: PartySessionMirror,
    private val commander: PartyHostCommander,
    private val api: PartyApiClient,
) : ViewModel() {
    val partyAvailable: StateFlow<Boolean> = health.available
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), health.isAvailable())

    val partyState: StateFlow<PartyHostState> = controller.state
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PartyHostState())

    val pendingSuggestions: StateFlow<List<PartySuggestion>> = mirror.pendingSuggestions
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val resolvedSuggestions: StateFlow<List<PartySuggestion>> = mirror.resolvedSuggestions
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val members: StateFlow<List<PartyMember>> = mirror.members
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** trackId → queuedBy display label for host queue attribution. */
    val queuedByByTrackId: StateFlow<Map<String, String>> = mirror.queuedByByTrackId
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val _showConfirm = MutableStateFlow(false)
    val showConfirm: StateFlow<Boolean> = _showConfirm.asStateFlow()

    private val _showEndConfirm = MutableStateFlow(false)
    val showEndConfirm: StateFlow<Boolean> = _showEndConfirm.asStateFlow()

    private val _showHub = MutableStateFlow(false)
    val showHub: StateFlow<Boolean> = _showHub.asStateFlow()

    private val _hubTab = MutableStateFlow(PartyHubTab.Invite)
    val hubTab: StateFlow<PartyHubTab> = _hubTab.asStateFlow()

    /** Pre-start history sheet (from confirm dialog) — not the live hub. */
    private val _showHistoryStandalone = MutableStateFlow(false)
    val showHistoryStandalone: StateFlow<Boolean> = _showHistoryStandalone.asStateFlow()

    private val _resolvingSuggestionIds = MutableStateFlow<Set<String>>(emptySet())
    val resolvingSuggestionIds: StateFlow<Set<String>> = _resolvingSuggestionIds.asStateFlow()

    private val _historyItems = MutableStateFlow<List<PartyHistorySummary>>(emptyList())
    val historyItems: StateFlow<List<PartyHistorySummary>> = _historyItems.asStateFlow()

    private val _historyDetail = MutableStateFlow<PartyHistoryDetail?>(null)
    val historyDetail: StateFlow<PartyHistoryDetail?> = _historyDetail.asStateFlow()

    private val _historyLoading = MutableStateFlow(false)
    val historyLoading: StateFlow<Boolean> = _historyLoading.asStateFlow()

    private val _historyError = MutableStateFlow<String?>(null)
    val historyError: StateFlow<String?> = _historyError.asStateFlow()

    init {
        viewModelScope.launch {
            runCatching { health.probe() }
        }
    }

    /** User tapped Start Party — ask confirm unless already live (re-open invite). */
    fun onStartPartyClicked() {
        if (partyState.value.active) {
            openHub(PartyHubTab.Invite)
            return
        }
        if (partyState.value.starting) return
        _showConfirm.value = true
    }

    fun dismissConfirm() {
        _showConfirm.value = false
    }

    fun confirmStartParty(
        context: Context,
        listeningMode: PartyListeningMode = PartyListeningMode.HostSpeaker,
    ) {
        _showConfirm.value = false
        viewModelScope.launch {
            val result = controller.startParty(listeningMode = listeningMode)
            if (result.active && !result.spaUrl.isNullOrBlank()) {
                openHub(PartyHubTab.Invite)
            } else if (result.active) {
                openHub(PartyHubTab.Invite)
            } else if (!result.error.isNullOrBlank()) {
                android.widget.Toast.makeText(
                    context,
                    result.error,
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    fun openHub(tab: PartyHubTab) {
        if (!partyState.value.active) return
        if (tab == PartyHubTab.History) {
            loadHistoryList(contextMessageUnavailable = true)
        }
        _hubTab.value = tab
        _showHub.value = true
        _showHistoryStandalone.value = false
    }

    fun setHubTab(tab: PartyHubTab) {
        if (tab == PartyHubTab.History) {
            loadHistoryList(contextMessageUnavailable = true)
        }
        _hubTab.value = tab
    }

    fun dismissHub() {
        _showHub.value = false
    }

    fun openInvite() {
        if (partyState.value.active) openHub(PartyHubTab.Invite)
    }

    /** User tapped End Party — ask confirm before tearing down the session. */
    fun onEndPartyClicked() {
        if (!partyState.value.active) return
        _showEndConfirm.value = true
    }

    fun dismissEndConfirm() {
        _showEndConfirm.value = false
    }

    fun confirmEndParty(context: Context) {
        _showEndConfirm.value = false
        _showHub.value = false
        viewModelScope.launch {
            controller.endParty()
            android.widget.Toast.makeText(
                context,
                context.getString(R.string.player_party_ended),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    fun sharePartyLink(context: Context, spaUrl: String? = partyState.value.spaUrl) {
        val url = spaUrl?.takeIf { it.isNotBlank() } ?: return
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(
            shareIntent,
            context.getString(R.string.player_party_share_chooser),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }

    fun copyPartyLink(context: Context) {
        val url = partyState.value.spaUrl?.takeIf { it.isNotBlank() } ?: return
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Web Jam", url))
        android.widget.Toast.makeText(
            context,
            context.getString(R.string.player_party_link_copied),
            android.widget.Toast.LENGTH_SHORT,
        ).show()
    }

    fun copyJoinCode(context: Context) {
        val code = partyState.value.joinCode?.takeIf { it.isNotBlank() } ?: return
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Party join code", code))
        android.widget.Toast.makeText(
            context,
            context.getString(R.string.player_party_join_code_copied),
            android.widget.Toast.LENGTH_SHORT,
        ).show()
    }

    fun openSuggestionInbox() {
        if (!partyState.value.active) return
        openHub(PartyHubTab.Suggestions)
    }

    fun openMembers() {
        if (!partyState.value.active) return
        openHub(PartyHubTab.People)
    }

    fun openHistory() {
        if (partyState.value.active) {
            openHub(PartyHubTab.History)
            return
        }
        _showHistoryStandalone.value = true
        loadHistoryList(contextMessageUnavailable = true)
    }

    fun openHistoryDetail(id: String) {
        viewModelScope.launch {
            _historyLoading.value = true
            _historyError.value = null
            val detail = withContext(Dispatchers.IO) {
                runCatching { api.getHistory(id) }.getOrNull()
            }
            _historyDetail.value = detail
            _historyLoading.value = false
            if (detail == null) {
                _historyError.value = "load_failed"
            }
        }
    }

    fun backHistoryList() {
        _historyDetail.value = null
        _historyError.value = null
    }

    fun dismissHistoryStandalone() {
        _showHistoryStandalone.value = false
        _historyDetail.value = null
        _historyError.value = null
    }

    fun retryHistory() {
        val detailId = _historyDetail.value?.summary?.id
        if (detailId != null) {
            openHistoryDetail(detailId)
        } else {
            loadHistoryList(contextMessageUnavailable = true)
        }
    }

    fun resolveSuggestion(context: Context, suggestionId: String, action: PartySuggestionAction) {
        _resolvingSuggestionIds.update { it + suggestionId }
        commander.resolveSuggestion(suggestionId, action) { ok ->
            _resolvingSuggestionIds.update { it - suggestionId }
            if (!ok) {
                android.widget.Toast.makeText(
                    context,
                    context.getString(R.string.player_party_cas_failed),
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private fun loadHistoryList(contextMessageUnavailable: Boolean) {
        _historyDetail.value = null
        _historyError.value = null
        viewModelScope.launch {
            _historyLoading.value = true
            val result = withContext(Dispatchers.IO) {
                runCatching { api.listHistory() }
            }
            _historyLoading.value = false
            result.onSuccess { items ->
                _historyItems.value = items
                if (items.isEmpty() && !health.isAvailable() && contextMessageUnavailable) {
                    _historyError.value = "unavailable"
                }
            }.onFailure {
                _historyItems.value = emptyList()
                _historyError.value = if (!health.isAvailable()) "unavailable" else "load_failed"
            }
        }
    }
}
