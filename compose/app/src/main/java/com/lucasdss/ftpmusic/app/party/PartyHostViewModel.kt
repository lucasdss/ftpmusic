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
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class PartyHostViewModel @Inject constructor(
    private val controller: PartySessionController,
    private val health: PartyHealthProbe,
) : ViewModel() {
    val partyAvailable: StateFlow<Boolean> = health.available
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), health.isAvailable())

    val partyState: StateFlow<PartyHostState> = controller.state
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PartyHostState())

    init {
        viewModelScope.launch {
            runCatching { health.probe() }
        }
    }

    fun startParty(context: Context) {
        viewModelScope.launch {
            val result = controller.startParty()
            if (result.active && !result.spaUrl.isNullOrBlank()) {
                sharePartyLink(context, result.spaUrl)
            } else if (!result.error.isNullOrBlank()) {
                android.widget.Toast.makeText(
                    context,
                    result.error,
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    fun endParty(context: Context) {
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
}
