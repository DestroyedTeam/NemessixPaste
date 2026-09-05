package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.ui.base.UISupport
import com.destroyedteam.nemessixpaste.utils.DesktopResourceUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

internal fun readManagementNotices(): String =
    DesktopResourceUtils.readResourceBytes("legal/UPSTREAM_NOTICES.md").decodeToString() + "\n\n" +
        DesktopResourceUtils.readResourceBytes("legal/LICENSE.txt").decodeToString()

@Composable
internal fun ManagementNoticesPane() {
    val copywriter = koinInject<GlobalCopywriter>()
    val support = koinInject<UISupport>()
    val palette = LocalManagementPalette.current
    var notices by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        failed = false
        try {
            // Reading and decoding the complete license must never block a window reveal.
            notices = withContext(Dispatchers.IO) { readManagementNotices() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    Column(Modifier.fillMaxSize().testTag("control.licenses.129"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ManagementPreferenceRow(
            "licenses.source",
            copywriter.getText("management_source"),
            onClick = { support.openUrlInBrowser(ManagementSourceUrl) },
        ) { ManagementPreferenceValue("DestroyedTeam ›") }
        if (failed) {
            Text(copywriter.getText("management_notices_failed"), color = palette.danger)
            ManagementAction("licenses.retry", copywriter.getText("retry")) { attempt++ }
        } else if (notices == null) {
            Text("…", color = palette.secondary, modifier = Modifier.testTag("licenses.loading"))
        } else {
            SelectionContainer(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                Text(
                    notices!!,
                    Modifier.testTag("licenses.full-text"),
                    color = palette.text,
                    fontSize = 12.sp,
                    lineHeight = 19.sp,
                )
            }
        }
    }
}

@Composable
internal fun ManagementServerPlanPane() {
    val copywriter = koinInject<GlobalCopywriter>()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ManagementCardRow(
            "server.plan",
            copywriter.getText("management_child_server_plan"),
            copywriter.getText("management_server_plan_description"),
            icon = "sync",
        )
    }
}
