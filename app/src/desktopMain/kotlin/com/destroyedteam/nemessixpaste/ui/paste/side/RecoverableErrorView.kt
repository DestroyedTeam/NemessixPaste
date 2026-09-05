package com.destroyedteam.nemessixpaste.ui.paste.side

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import com.destroyedteam.nemessixpaste.ui.search.side.LocalShelfRuntimeTarget
import com.destroyedteam.nemessixpaste.ui.search.side.shelfRuntimeTag
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.small3XRoundedCornerShape
import org.koin.compose.koinInject

/**
 * Shelf-scoped recoverable search failure. The assertive named live region is
 * the Compose Desktop equivalent of an alert/status node; Retry remains its own
 * keyboard-focusable button and therefore stays last in the error focus order.
 */
@Composable
fun RecoverableErrorView(onRetry: () -> Unit) {
    val copywriter = koinInject<GlobalCopywriter>()
    val runtimeTarget = LocalShelfRuntimeTarget.current
    val title = copywriter.getText("clipboard_history_load_error")
    val supportingText = copywriter.getText("clipboard_history_load_error_desc")
    val retry = copywriter.getText("retry")

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .semantics {
                    contentDescription = title
                    stateDescription = supportingText
                    liveRegion = LiveRegionMode.Assertive
                },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = title,
            color = AppUIColors.searchError,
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
        OutlinedButton(
            modifier =
                Modifier
                    .padding(top = 16.dp)
                    .width(84.dp)
                    .height(34.dp)
                    .testTag(shelfRuntimeTag("retry", runtimeTarget)),
            onClick = onRetry,
            shape = small3XRoundedCornerShape,
            border = BorderStroke(1.dp, AppUIColors.searchError),
            colors =
                ButtonDefaults.outlinedButtonColors(
                    containerColor = AppUIColors.searchFieldBackground,
                    contentColor = AppUIColors.searchOnSurface,
                ),
        ) {
            Text(
                text = retry,
                color = AppUIColors.searchOnSurface,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}
