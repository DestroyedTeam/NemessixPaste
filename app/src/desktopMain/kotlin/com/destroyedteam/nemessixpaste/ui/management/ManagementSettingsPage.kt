package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.ui.NavigationManager
import com.destroyedteam.nemessixpaste.ui.settings.LocalManagementControlIds
import com.destroyedteam.nemessixpaste.ui.settings.LocalManagementPreferenceRows
import org.koin.compose.koinInject

@Composable
internal fun ManagementIntegrationChild(
    titleKey: String,
    content: @Composable () -> Unit,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val navigation = koinInject<NavigationManager>()
    ManagementSettingsPage(
        title = copywriter.getText(titleKey),
        subtitle = copywriter.getText("management_settings_description"),
        group = copywriter.getText("management_preferences"),
        backLabel = copywriter.getText("management_child_back"),
        // Named parent works even when an external entry opened this child without a back stack.
        onBack = { navigation.navigateAndClearStack(ManagementDestination.INTEGRATIONS.route()) },
        content = content,
    )
}

/** One header and one content owner for settings roots and named child entrypoints. */
@Composable
internal fun ManagementSettingsPage(
    title: String,
    subtitle: String,
    group: String,
    groupId: String = "group.57907a69fc",
    controlSurface: String = "",
    backLabel: String = "",
    onBack: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(start = 32.dp, end = 32.dp, top = 29.dp, bottom = 24.dp)) {
        ManagementPageHeader(title, subtitle) {
            onBack?.let { ManagementAction("management.back", backLabel, onClick = it) }
        }
        Spacer(Modifier.height(27.dp))
        Text(
            group,
            Modifier.fillMaxWidth().testTag(groupId).semantics { heading() },
            color = LocalManagementPalette.current.secondary,
            fontSize = 12.sp,
            lineHeight = 20.sp,
        )
        Spacer(Modifier.height(7.dp))
        Box(Modifier.fillMaxWidth().weight(1f)) {
            CompositionLocalProvider(
                LocalManagementPreferenceRows provides true,
                LocalManagementControlIds provides managementControlIds(controlSurface),
                content = content,
            )
        }
    }
}
