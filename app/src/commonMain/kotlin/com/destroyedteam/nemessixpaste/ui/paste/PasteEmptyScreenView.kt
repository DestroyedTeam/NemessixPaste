package com.destroyedteam.nemessixpaste.ui.paste

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import org.koin.compose.koinInject

/**
 * Direction B's bounded, non-actionable empty result status.
 *
 * Compose Desktop has no public `Role.Status`; a named polite live region is the
 * native semantics equivalent and keeps the query/filter controls enabled.
 */
@Composable
fun PasteEmptyScreenView() {
    val copywriter = koinInject<GlobalCopywriter>()
    val title = copywriter.getText("no_matching_clipboard_items")
    val supportingText = copywriter.getText("no_matching_clipboard_items_desc")

    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Column(
            modifier =
                Modifier
                    .width(520.dp)
                    .height(120.dp)
                    .offset(y = (-12).dp)
                    .testTag("uios.empty-state")
                    .semantics(mergeDescendants = true) {
                        contentDescription = title
                        stateDescription = supportingText
                        liveRegion = LiveRegionMode.Polite
                    },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = title,
                color = AppUIColors.searchOnSurface,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                modifier = Modifier.padding(top = 6.dp),
                text = supportingText,
                color = AppUIColors.searchSecondary,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}
