package com.destroyedteam.nemessixpaste.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.ui.LocalSmallSettingItemState
import com.destroyedteam.nemessixpaste.ui.base.IconData
import com.destroyedteam.nemessixpaste.ui.management.ManagementPreferenceRow
import com.destroyedteam.nemessixpaste.ui.management.ManagementPreferenceSwitch
import org.koin.compose.koinInject

private val SettingsRowMinimumHeight = 52.dp

@Composable
actual fun SettingListItem(
    title: String,
    subtitle: String?,
    icon: IconData?,
    trailingContent: @Composable (() -> Unit)?,
    semanticId: String?,
    onClick: (() -> Unit)?,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    DesktopSettingListItem(
        headlineContent = {
            Text(
                text = copywriter.getText(title),
                maxLines = 2,
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        supportingContent =
            subtitle?.let {
                {
                    Text(
                        text = copywriter.getText(it),
                        maxLines = 3,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
        icon = icon,
        trailingContent = trailingContent,
        semanticId = semanticId ?: "settings.row.$title",
        onClick = onClick,
    )
}

@Composable
actual fun SettingListItem(
    titleContent: @Composable (() -> Unit),
    subtitle: String?,
    icon: IconData?,
    trailingContent: @Composable (() -> Unit)?,
    semanticId: String?,
    onClick: (() -> Unit)?,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    DesktopSettingListItem(
        headlineContent = titleContent,
        supportingContent =
            subtitle?.let {
                {
                    Text(
                        text = copywriter.getText(it),
                        maxLines = 3,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
        icon = icon,
        trailingContent = trailingContent,
        semanticId = semanticId ?: "settings.row.custom",
        onClick = onClick,
    )
}

@Composable
actual fun SettingListItem(
    title: String,
    subtitleContent: @Composable (() -> Unit),
    icon: IconData?,
    trailingContent: @Composable (() -> Unit)?,
    semanticId: String?,
    onClick: (() -> Unit)?,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    DesktopSettingListItem(
        headlineContent = {
            Text(
                text = copywriter.getText(title),
                maxLines = 2,
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        supportingContent = subtitleContent,
        icon = icon,
        trailingContent = trailingContent,
        semanticId = semanticId ?: "settings.row.$title",
        onClick = onClick,
    )
}

@Composable
private fun DesktopSettingListItem(
    headlineContent: @Composable () -> Unit,
    supportingContent: (@Composable () -> Unit)?,
    icon: IconData?,
    trailingContent: (@Composable () -> Unit)?,
    semanticId: String,
    onClick: (() -> Unit)?,
) {
    if (LocalManagementPreferenceRows.current) {
        ManagementPreferenceRow(
            id = LocalManagementControlIds.current[semanticId] ?: semanticId,
            focusId = semanticId,
            label = "",
            labelContent = headlineContent,
            supporting = supportingContent,
            onClick = onClick,
            action = if (onClick == null) Modifier.focusable() else Modifier,
        ) { trailingContent?.invoke() }
        return
    }
    val isSmallItem = LocalSmallSettingItemState.current
    val actionModifier =
        if (onClick != null) {
            Modifier.clickable(role = Role.Button, onClick = onClick)
        } else {
            Modifier.focusable()
        }

    ListItem(
        modifier =
            Modifier
                .settingsFocusTarget(semanticId)
                .heightIn(min = SettingsRowMinimumHeight)
                .then(actionModifier),
        headlineContent = headlineContent,
        supportingContent = supportingContent,
        leadingContent = icon?.let { { it.IconContent(isSmallItem) } },
        trailingContent = trailingContent,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@Composable
actual fun SettingListSwitchItem(
    title: String,
    subtitle: String?,
    icon: IconData?,
    semanticId: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val isSmallItem = LocalSmallSettingItemState.current
    val resolvedTitle = copywriter.getText(title)

    if (LocalManagementPreferenceRows.current) {
        val focusId = semanticId ?: "settings.row.$title"
        ManagementPreferenceSwitch(
            id = LocalManagementControlIds.current[focusId] ?: focusId,
            focusId = focusId,
            label = resolvedTitle,
            checked = checked,
            stateLabel = copywriter.getText(if (checked) "settings_state_on" else "settings_state_off"),
            supporting =
                subtitle?.let {
                    {
                        Text(
                            copywriter.getText(it),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            onChange = onCheckedChange,
        )
        return
    }

    ListItem(
        modifier =
            Modifier
                .settingsFocusTarget(semanticId ?: "settings.row.$title")
                .heightIn(min = SettingsRowMinimumHeight)
                .semantics {
                    stateDescription =
                        copywriter.getText(
                            if (checked) "settings_state_on" else "settings_state_off",
                        )
                }.toggleable(
                    value = checked,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                ),
        headlineContent = {
            Text(
                text = resolvedTitle,
                maxLines = 2,
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        supportingContent =
            subtitle?.let {
                {
                    Text(
                        text = copywriter.getText(it),
                        maxLines = 3,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
        leadingContent = icon?.let { { it.IconContent(isSmallItem) } },
        trailingContent = {
            Switch(
                modifier = Modifier.clearAndSetSemantics {},
                checked = checked,
                onCheckedChange = null,
            )
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

/** One checkbox focus/semantics owner; the visual checkbox never becomes a second keyboard stop. */
@Composable
actual fun SettingListCheckboxItem(
    title: String,
    icon: IconData?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val focusId = "settings.row.$title"
    val action = Modifier.toggleable(checked, role = Role.Checkbox, onValueChange = onCheckedChange)
    val indicator: @Composable () -> Unit = {
        Checkbox(checked, onCheckedChange = null, modifier = Modifier.clearAndSetSemantics { })
    }
    if (LocalManagementPreferenceRows.current) {
        ManagementPreferenceRow(
            id = LocalManagementControlIds.current[focusId] ?: focusId,
            label = copywriter.getText(title),
            focusId = focusId,
            action = action,
            trailing = { indicator() },
        )
    } else {
        ListItem(
            modifier = Modifier.settingsFocusTarget(focusId).then(action),
            headlineContent = { Text(copywriter.getText(title)) },
            leadingContent = icon?.let { { it.IconContent(LocalSmallSettingItemState.current) } },
            trailingContent = indicator,
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

@Composable
actual fun SettingListActionItem(
    title: String,
    enabled: Boolean,
    semanticId: String,
    onClick: () -> Unit,
) {
    val text = koinInject<GlobalCopywriter>().getText(title)
    if (LocalManagementPreferenceRows.current) {
        ManagementPreferenceRow(
            id = semanticId,
            label = text,
            enabled = enabled,
            onClick = onClick,
        ) { Text("›") }
    } else {
        Button(onClick = onClick, enabled = enabled) { Text(text) }
    }
}
