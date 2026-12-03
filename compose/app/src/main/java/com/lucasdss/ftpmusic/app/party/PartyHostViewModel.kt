package com.lucasdss.ftpmusic.app.party

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lucasdss.ftpmusic.app.R
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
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

    private val _showConfirm = MutableStateFlow(false)
    val showConfirm: StateFlow<Boolean> = _showConfirm.asStateFlow()

    private val _showEndConfirm = MutableStateFlow(false)
    val showEndConfirm: StateFlow<Boolean> = _showEndConfirm.asStateFlow()

    private val _showInvite = MutableStateFlow(false)
    val showInvite: StateFlow<Boolean> = _showInvite.asStateFlow()

    private val _showSuggestionInbox = MutableStateFlow(false)
    val showSuggestionInbox: StateFlow<Boolean> = _showSuggestionInbox.asStateFlow()

    private val _showMembers = MutableStateFlow(false)
    val showMembers: StateFlow<Boolean> = _showMembers.asStateFlow()

    private val _showHistory = MutableStateFlow(false)
    val showHistory: StateFlow<Boolean> = _showHistory.asStateFlow()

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
        viewModelScope.launch {
            mirror.suggestions.collect { list ->
                if (list.isEmpty()) _showSuggestionInbox.value = false
            }
        }
    }

    /** User tapped Start Party — ask confirm unless already live (re-open invite). */
    fun onStartPartyClicked() {
        if (partyState.value.active) {
            _showInvite.value = true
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
                _showInvite.value = true
            } else if (!result.error.isNullOrBlank()) {
                android.widget.Toast.makeText(
                    context,
                    result.error,
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    fun dismissInvite() {
        _showInvite.value = false
    }

    fun openInvite() {
        if (partyState.value.active) {
            _showInvite.value = true
        }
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
        _showInvite.value = false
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

    fun openSuggestionInbox() {
        if (mirror.suggestions.value.isEmpty()) return
        _showSuggestionInbox.value = true
    }

    fun dismissSuggestionInbox() {
        _showSuggestionInbox.value = false
    }

    fun openMembers() {
        if (!partyState.value.active) return
        _showMembers.value = true
    }

    fun dismissMembers() {
        _showMembers.value = false
    }

    fun openHistory() {
        _showHistory.value = true
        _historyDetail.value = null
        _historyError.value = null
        viewModelScope.launch {
            _historyLoading.value = true
            val items = withContext(Dispatchers.IO) {
                runCatching { api.listHistory() }.getOrElse { emptyList() }
            }
            _historyItems.value = items
            _historyLoading.value = false
            if (items.isEmpty() && !health.isAvailable()) {
                _historyError.value = "Web Jam unavailable"
            }
        }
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
                _historyError.value = "Couldn’t load party history"
            }
        }
    }

    fun backHistoryList() {
        _historyDetail.value = null
        _historyError.value = null
    }

    fun dismissHistory() {
        _showHistory.value = false
        _historyDetail.value = null
        _historyError.value = null
    }

    fun resolveSuggestion(suggestionId: String, action: PartySuggestionAction) {
        // Keep inbox item until CAS succeeds; commander restores on failure.
        commander.resolveSuggestion(suggestionId, action)
    }
}
