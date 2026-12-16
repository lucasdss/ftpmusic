package com.lucasdss.ftpmusic.app.ui

import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

/**
 * Canonical [ModalBottomSheet] content-body insets (matches ArtistAboutSheet).
 *
 * Clears the OS navigation / gesture bar, then adds [extraBottom] breathing room.
 * Tall sheet bodies should also use [androidx.compose.foundation.verticalScroll]
 * or a [androidx.compose.foundation.lazy.LazyColumn] so last actions stay reachable.
 */
@Composable
fun Modifier.ftpSheetBody(extraBottom: Dp = spacing3XL()): Modifier =
    this
        .navigationBarsPadding()
        .padding(bottom = extraBottom)
