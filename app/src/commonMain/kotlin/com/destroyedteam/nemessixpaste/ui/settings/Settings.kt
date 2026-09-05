package com.destroyedteam.nemessixpaste.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Chevron_right
import com.destroyedteam.nemessixpaste.ui.LocalSmallSettingItemState
import com.destroyedteam.nemessixpaste.ui.base.IconData
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.huge
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxLarge
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxxxLarge

internal data class SettingsFocusRequest(
    val categoryId: String,
    val targetId: String,
    val generation: Long,
    val contentItemIndex: Int,
)

internal val LocalSettingsFocusRequest = compositionLocalOf<SettingsFocusRequest?> { null }

/**
 * The category pane owns this state so search can scroll an off-screen lazy item into composition
 * before the matching row consumes [LocalSettingsFocusRequest]. Non-workspace callers retain their
 * own list state through the fallback in [rememberSettingsLazyListState].
 */
internal val LocalSettingsLazyListState = compositionLocalOf<LazyListState?> { null }

/** The generation whose category scroll has completed and is safe to focus. */
internal val LocalSettingsFocusReadyGeneration = compositionLocalOf<Long?> { null }

/** Opt-in embedding; never changes the clipboard shelf or callers outside management. */
internal val LocalManagementPreferenceRows = compositionLocalOf { false }
internal val LocalManagementControlIds = compositionLocalOf { emptyMap<String, String>() }

@Composable
fun SettingsDivider(
    modifier: Modifier = Modifier,
    thickness: Dp = 1.dp,
    color: Color = MaterialTheme.colorScheme.outlineVariant,
) {
    if (!LocalManagementPreferenceRows.current) HorizontalDivider(modifier, thickness, color)
}

@Composable
internal fun rememberSettingsLazyListState(): LazyListState =
    LocalSettingsLazyListState.current ?: rememberLazyListState()

/** Attaches a stable UIOS locator and consumes matching settings-search focus requests. */
@Composable
internal fun Modifier.settingsFocusTarget(stableId: String): Modifier {
    val focusRequester = remember(stableId) { FocusRequester() }
    val bringIntoViewRequester = remember(stableId) { BringIntoViewRequester() }
    return settingsFocusTarget(stableId, focusRequester, bringIntoViewRequester)
}

@Composable
internal fun Modifier.settingsFocusTarget(
    stableId: String,
    focusRequester: FocusRequester,
    bringIntoViewRequester: BringIntoViewRequester = remember(stableId) { BringIntoViewRequester() },
): Modifier {
    val focusRequest = LocalSettingsFocusRequest.current
    val readyGeneration = LocalSettingsFocusReadyGeneration.current

    LaunchedEffect(focusRequest?.generation, focusRequest?.targetId, readyGeneration) {
        if (
            focusRequest?.targetId == stableId &&
            readyGeneration == focusRequest.generation
        ) {
            bringIntoViewRequester.bringIntoView()
            focusRequester.requestFocus()
        }
    }

    return testTag(stableId)
        .bringIntoViewRequester(bringIntoViewRequester)
        .focusRequester(focusRequester)
}

@Composable
fun SettingSectionCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalManagementPreferenceRows.current) {
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
        return
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(13.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.62f)),
        tonalElevation = 0.dp,
        content = { Column(content = content) },
    )
}

@Composable
expect fun SettingListItem(
    title: String,
    subtitle: String? = null,
    icon: IconData? = null,
    trailingContent: @Composable (() -> Unit)? = {
        Icon(MaterialSymbols.Rounded.Chevron_right, null)
    },
    semanticId: String? = null,
    onClick: (() -> Unit)? = null,
)

@Composable
expect fun SettingListItem(
    titleContent: @Composable (() -> Unit),
    subtitle: String? = null,
    icon: IconData? = null,
    trailingContent: @Composable (() -> Unit)? = {
        Icon(MaterialSymbols.Rounded.Chevron_right, null)
    },
    semanticId: String? = null,
    onClick: (() -> Unit)? = null,
)

@Composable
expect fun SettingListItem(
    title: String,
    subtitleContent: @Composable (() -> Unit),
    icon: IconData? = null,
    trailingContent: @Composable (() -> Unit)? = {
        Icon(MaterialSymbols.Rounded.Chevron_right, null)
    },
    semanticId: String? = null,
    onClick: (() -> Unit)? = null,
)

@Composable
expect fun SettingListSwitchItem(
    title: String,
    subtitle: String? = null,
    icon: IconData? = null,
    semanticId: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
)

@Composable
fun <T> SegmentedControlSettingsRow(
    title: String,
    options: List<T>,
    selectedOptionIndex: Int,
    onOptionSelected: (Int, T) -> Unit,
    modifier: Modifier = Modifier,
    icon: IconData? = null,
    semanticId: String? = null,
    twoLine: Boolean = false,
    optionLabel: (T) -> String = { it.toString() },
) {
    val isSmallItem = LocalSmallSettingItemState.current
    val focusId = semanticId ?: "settings.row.${title.lowercase().replace(' ', '-')}"

    val segmentedRow: @Composable () -> Unit = {
        SingleChoiceSegmentedButtonRow(
            modifier = if (twoLine) Modifier.fillMaxWidth().padding(horizontal = medium) else Modifier,
        ) {
            options.forEachIndexed { index, item ->
                SegmentedButton(
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                    onClick = { onOptionSelected(index, item) },
                    selected = index == selectedOptionIndex,
                    label = {
                        Text(
                            text = optionLabel(item),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                        )
                    },
                )
            }
        }
    }

    if (twoLine) {
        Column(
            modifier =
                modifier
                    .settingsFocusTarget(focusId)
                    .fillMaxWidth()
                    .padding(medium),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (icon != null) {
                    icon.IconContent(isSmallItem)
                    Spacer(Modifier.width(medium))
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                )
            }
            Spacer(Modifier.height(medium))
            segmentedRow()
        }
    } else {
        Row(
            modifier =
                modifier
                    .settingsFocusTarget(focusId)
                    .fillMaxWidth()
                    .heightIn(min = if (isSmallItem) xxxxLarge else huge)
                    .padding(horizontal = medium),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (icon != null) {
                    icon.IconContent(isSmallItem)
                    Spacer(Modifier.width(medium))
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                )
                Spacer(Modifier.width(medium))
            }

            SingleChoiceSegmentedButtonRow(
                modifier =
                    Modifier
                        .weight(1f)
                        .then(if (isSmallItem) Modifier.height(xxLarge) else Modifier),
            ) {
                options.forEachIndexed { index, item ->
                    SegmentedButton(
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                        onClick = { onOptionSelected(index, item) },
                        selected = index == selectedOptionIndex,
                        label = {
                            Text(
                                text = optionLabel(item),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
expect fun SettingListCheckboxItem(
    title: String,
    icon: IconData? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
)

@Composable
expect fun SettingListActionItem(
    title: String,
    enabled: Boolean = true,
    semanticId: String,
    onClick: () -> Unit,
)
