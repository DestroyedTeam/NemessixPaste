package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun ManagementPageHeader(
    title: String,
    subtitle: String,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val palette = LocalManagementPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                Modifier.weight(1f).testTag("management.title").semantics { heading() },
                color = palette.text,
                fontSize = 26.sp,
                lineHeight = 40.sp,
                fontWeight = FontWeight.SemiBold,
            )
            actions()
        }
        Text(
            subtitle,
            Modifier.testTag("management.subtitle"),
            color = palette.secondary,
            fontSize = 13.sp,
            lineHeight = 20.sp,
        )
    }
}

@Composable
fun ManagementAction(
    id: String,
    label: String,
    primary: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = LocalManagementPalette.current
    val shape = RoundedCornerShape(palette.controlRadius)
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier
            .testTag(id)
            .onFocusChanged { focused = it.hasFocus }
            .clip(shape)
            .background(
                if (palette.isHighContrast &&
                    !enabled
                ) {
                    palette.buttonFace
                } else if (primary) {
                    palette.action
                } else {
                    palette.buttonFace
                },
                shape,
            ).border(
                BorderStroke(
                    if (focused) 2.dp else 1.dp,
                    if (focused) {
                        palette.focus
                    } else if (primary) {
                        palette.action
                    } else {
                        palette.border
                    },
                ),
                shape,
            ).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 34.dp)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color =
                if (palette.isHighContrast) {
                    if (!enabled) {
                        palette.disabledText
                    } else if (primary) {
                        palette.onAction
                    } else {
                        palette.buttonText
                    }
                } else {
                    (if (primary) Color.White else palette.text).copy(alpha = if (enabled) 1f else 0.45f)
                },
            fontSize = 13.sp,
            fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@Composable
fun ManagementCardRow(
    id: String,
    title: String,
    subtitle: String,
    trailingText: String? = null,
    icon: String? = null,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    minimumHeight: Int = 76,
) {
    val palette = LocalManagementPalette.current
    val selectedContrast = selected && palette.isHighContrast
    val shape = RoundedCornerShape(palette.groupRadius)
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier
            .fillMaxWidth()
            .testTag(id)
            .onFocusChanged { focused = it.hasFocus }
            .clip(shape)
            .background(if (selected) palette.selection else palette.card, shape)
            .border(if (focused) 2.dp else 1.dp, if (focused) palette.focus else palette.border, shape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = minimumHeight.dp)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (icon != null) {
            Box(
                Modifier
                    .size(
                        38.dp,
                    ).background(
                        if (selectedContrast) palette.selection else palette.sidebar,
                        RoundedCornerShape(10.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                ManagementIcon(
                    icon,
                    Modifier.size(24.dp),
                    if (selectedContrast) palette.onSelection else palette.action,
                )
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                title,
                Modifier.testTag("$id.title"),
                color = if (selectedContrast) palette.onSelection else palette.text,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            if (subtitle.isNotEmpty()) {
                Text(
                    subtitle,
                    Modifier.testTag("$id.subtitle"),
                    color = if (selectedContrast) palette.onSelection else palette.secondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                )
            }
        }
        trailingText?.let {
            Text(
                it,
                color = if (selectedContrast) palette.onSelection else palette.link,
                fontSize = 12.sp,
            )
        }
    }
}
