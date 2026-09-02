package com.crosspaste.ui.paste.side.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.crosspaste.paste.PasteSyncProcessManager
import com.crosspaste.ui.base.PasteProgressbar
import com.crosspaste.ui.paste.PasteDataScope
import com.crosspaste.ui.theme.AppUIColors
import com.crosspaste.ui.theme.LocalSearchShelfReducedMotion
import com.valentinilk.shimmer.shimmer
import org.koin.compose.koinInject

@Composable
fun PasteDataScope.PreSidePreviewView() {
    val pasteSyncProcessManager = koinInject<PasteSyncProcessManager<Long>>()
    val reducedMotion = LocalSearchShelfReducedMotion.current

    val processMap by pasteSyncProcessManager.processMap.collectAsState()

    val singleProcess = processMap[pasteData.id]

    val process = singleProcess?.process?.collectAsState()

    SidePasteLayoutView {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(AppUIColors.searchFieldBackground)
                    .then(if (reducedMotion) Modifier else Modifier.shimmer()),
        ) {
            process?.let {
                PasteProgressbar(it.value)
            }
        }
    }
}
