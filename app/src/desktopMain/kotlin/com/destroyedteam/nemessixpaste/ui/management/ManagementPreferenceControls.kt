package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.destroyedteam.nemessixpaste.ui.settings.settingsFocusTarget

/** D4 preference rows; intentionally separate from the edge shelf and legacy list components. */
@Composable
internal fun ManagementPreferenceRow(
    id: String,
    label: String,
    focusId: String = id,
    modifier: Modifier = Modifier,
    action: Modifier = Modifier,
    enabled: Boolean = true,
    role: Role = Role.Button,
    onClick: (() -> Unit)? = null,
    labelContent: (@Composable () -> Unit)? = null,
    supporting: (@Composable () -> Unit)? = null,
    trailing: @Composable BoxScope.() -> Unit,
) {
    val palette = LocalManagementPalette.current
    val shape = RoundedCornerShape(palette.groupRadius)
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier
            .fillMaxWidth()
            .testTag(id)
            .settingsFocusTarget(focusId)
            .onFocusChanged { focused = it.hasFocus }
            .clip(shape)
            .background(palette.card, shape)
            .border(if (focused) 2.dp else 1.dp, if (focused) palette.focus else palette.border, shape)
            .then(
                if (onClick !=
                    null
                ) {
                    Modifier.clickable(enabled = enabled, role = role, onClick = onClick)
                } else {
                    Modifier
                },
            ).then(action)
            .heightIn(min = (56 + (LocalDensity.current.fontScale - 1f).coerceAtLeast(0f) * 16).dp)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (labelContent != null) {
                Box(Modifier.testTag("$id.label")) { labelContent() }
            } else {
                Text(
                    label,
                    Modifier.testTag("$id.label"),
                    color = if (enabled) palette.text else palette.disabledText,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            supporting?.invoke()
        }
        // A bounded value column preserves a usable label at compact widths and 2× text.
        Box(Modifier.widthIn(max = 172.dp), contentAlignment = Alignment.CenterEnd, content = trailing)
    }
}

@Composable
internal fun ManagementPreferenceValue(text: String) {
    Text(
        text,
        Modifier.width(172.dp),
        color = LocalManagementPalette.current.secondary,
        fontSize = 12.sp,
        lineHeight = 20.sp,
    )
}

@Composable
internal fun ManagementPreferenceSwitch(
    id: String,
    label: String,
    focusId: String = id,
    checked: Boolean,
    enabled: Boolean = true,
    stateLabel: String,
    supporting: (@Composable () -> Unit)? = null,
    onChange: (Boolean) -> Unit,
) {
    val palette = LocalManagementPalette.current
    ManagementPreferenceRow(
        id = id,
        label = label,
        focusId = focusId,
        enabled = enabled,
        supporting = supporting,
        modifier = Modifier.semantics { stateDescription = stateLabel },
        trailing = {
            Box(
                Modifier
                    .padding(end = 6.dp)
                    .size(42.dp, 24.dp)
                    .background(
                        if (checked) {
                            palette.focus
                        } else if (palette.isHighContrast) {
                            palette.buttonFace
                        } else {
                            palette.controlBoundary
                        },
                        CircleShape,
                    ).then(
                        if (palette.isHighContrast) {
                            Modifier.border(
                                1.dp,
                                palette.controlBoundary,
                                CircleShape,
                            )
                        } else {
                            Modifier
                        },
                    ).padding(3.dp),
                contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
            ) {
                Box(
                    Modifier.size(18.dp).background(
                        if (palette.isHighContrast) {
                            if (!enabled) {
                                palette.disabledText
                            } else if (checked) {
                                palette.onSelection
                            } else {
                                palette.buttonText
                            }
                        } else {
                            Color.White
                        },
                        CircleShape,
                    ),
                )
            }
        },
        // The row is the only focusable switch; its visual thumb is not a second action.
        action = Modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
    )
}
