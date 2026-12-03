package com.destroyedteam.nemessixpaste.ui.paste.edit

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Redo
import com.composables.icons.materialsymbols.rounded.Save
import com.composables.icons.materialsymbols.rounded.Undo
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.notification.MessageType
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.item.TextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.UpdatePasteItemHelper
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.ui.LocalThemeState
import com.destroyedteam.nemessixpaste.ui.base.CustomTextField
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.AppUIFont.pasteTextStyle
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private const val MAX_HISTORY_SIZE = 50

@Composable
fun PasteDataScope.PasteTextEditContentView() {
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val notificationManager = koinInject<NotificationManager>()
    val updatePasteItemHelper = koinInject<UpdatePasteItemHelper>()
    val platform = koinInject<Platform>()

    val scope = rememberCoroutineScope()
    val isMac = remember { platform.isMacos() }
    val isDark = LocalThemeState.current.isCurrentThemeDark

    val textPasteItem = getPasteItem(TextPasteItem::class)
    val originalText = remember(pasteData.id, pasteData.hash) { textPasteItem.text }
    var textValue by remember(pasteData.id, pasteData.hash) { mutableStateOf(originalText) }
    var history by remember(pasteData.id, pasteData.hash) { mutableStateOf(listOf(originalText)) }
    var historyIndex by remember(pasteData.id, pasteData.hash) { mutableStateOf(0) }

    val canUndo = historyIndex > 0
    val canRedo = historyIndex < history.size - 1
    val hasChanges = textValue != originalText && textValue.isNotEmpty()

    fun updateTextWithHistory(newText: String) {
        if (newText == textValue) return
        val newHistory = history.subList(0, historyIndex + 1).toMutableList()
        newHistory.add(newText)
        if (newHistory.size > MAX_HISTORY_SIZE) {
            newHistory.removeAt(0)
        }
        history = newHistory
        historyIndex = newHistory.size - 1
        textValue = newText
    }

    fun undo() {
        if (canUndo) {
            historyIndex -= 1
            textValue = history[historyIndex]
        }
    }

    fun redo() {
        if (canRedo) {
            historyIndex += 1
            textValue = history[historyIndex]
        }
    }

    fun save() {
        if (hasChanges) {
            scope.launch {
                updatePasteItemHelper
                    .updateText(pasteData, textValue, textPasteItem)
                    .onSuccess {
                        notificationManager.sendNotification(
                            title = { copywriter.getText("save_successful") },
                            messageType = MessageType.Success,
                        )
                        appWindowManager.hideBubbleWindow()
                    }.onFailure {
                        notificationManager.sendNotification(
                            title = { copywriter.getText("save_failed") },
                            messageType = MessageType.Error,
                        )
                    }
            }
        }
    }

    val editorSurface =
        if (isDark) {
            Color(0xFF1A1D24).copy(alpha = 0.78f)
        } else {
            Color(0xFFF3F6FB)
        }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .onPreviewKeyEvent { keyEvent ->
                    if (keyEvent.type == KeyEventType.KeyDown &&
                        keyEvent.key == Key.S &&
                        (if (isMac) keyEvent.isMetaPressed else keyEvent.isCtrlPressed)
                    ) {
                        save()
                        true
                    } else {
                        false
                    }
                },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Recessed calm editor well matching Big Bang & Sub-Items visual grammar
        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(editorSurface)
                    .padding(4.dp),
        ) {
            CustomTextField(
                modifier = Modifier.fillMaxSize(),
                shape = RoundedCornerShape(10.dp),
                value = textValue,
                onValueChange = { updateTextWithHistory(it) },
                textStyle = pasteTextStyle.copy(color = AppUIColors.searchOnSurface),
            )
        }

        // Unified calm footer (Undo/Redo left, Cancel/Save right)
        val actionShape = RoundedCornerShape(9.dp)
        Row(
            modifier = Modifier.fillMaxWidth().height(34.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            EditFooterIcon(
                icon = MaterialSymbols.Rounded.Undo,
                contentDescription = "undo",
                enabled = canUndo,
                isDark = isDark,
                onClick = { undo() },
            )
            EditFooterIcon(
                icon = MaterialSymbols.Rounded.Redo,
                contentDescription = "redo",
                enabled = canRedo,
                isDark = isDark,
                onClick = { redo() },
            )
            Spacer(modifier = Modifier.weight(1f))
            FilledTonalButton(
                onClick = { appWindowManager.hideBubbleWindow() },
                shape = actionShape,
                colors =
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor =
                            if (isDark) Color.White.copy(alpha = 0.08f) else AppUIColors.searchFieldBackground,
                        contentColor = AppUIColors.searchOnSurface,
                    ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                modifier = Modifier.height(32.dp),
            ) {
                Text(copywriter.getText("cancel"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            Button(
                onClick = { save() },
                enabled = hasChanges,
                shape = actionShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = AppUIColors.searchPrimary,
                        contentColor = AppUIColors.searchOnPrimary,
                        disabledContainerColor = AppUIColors.searchFieldBackground,
                        disabledContentColor = AppUIColors.searchSecondary.copy(alpha = 0.55f),
                    ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                modifier = Modifier.height(32.dp),
            ) {
                Icon(MaterialSymbols.Rounded.Save, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(copywriter.getText("save"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun EditFooterIcon(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    isDark: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg =
        when {
            !enabled -> Color.Transparent
            hovered -> if (isDark) Color.White.copy(alpha = 0.12f) else Color(0xFF0F172A).copy(alpha = 0.08f)
            else -> if (isDark) Color.White.copy(alpha = 0.06f) else Color(0xFF0F172A).copy(alpha = 0.045f)
        }
    Box(
        modifier =
            Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(bg)
                .hoverable(interaction)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    enabled = enabled,
                    onClick = onClick,
                ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = AppUIColors.searchOnSurface.copy(alpha = if (enabled) 0.85f else 0.30f),
            modifier = Modifier.size(16.dp),
        )
    }
}
