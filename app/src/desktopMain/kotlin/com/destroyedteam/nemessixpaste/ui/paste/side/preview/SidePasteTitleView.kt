package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.notification.MessageType
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.getIconData
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteText
import com.destroyedteam.nemessixpaste.paste.item.UpdatePasteItemHelper
import com.destroyedteam.nemessixpaste.ui.base.PasteTooltipAreaView
import com.destroyedteam.nemessixpaste.ui.model.FocusedElement
import com.destroyedteam.nemessixpaste.ui.model.PasteSelectionViewModel
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.ui.paste.side.LocalSidePasteCardSelected
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.LocalSystemContrast
import com.destroyedteam.nemessixpaste.ui.theme.contrastSelectionTransformation
import com.destroyedteam.nemessixpaste.utils.getDateUtils
import kotlinx.coroutines.CoroutineScope
import org.koin.compose.koinInject

private val CODE_TITLE_SUFFIXES =
    setOf(
        "c",
        "cc",
        "cpp",
        "cs",
        "css",
        "go",
        "h",
        "hpp",
        "html",
        "java",
        "js",
        "json",
        "kt",
        "kts",
        "php",
        "py",
        "rb",
        "rs",
        "sh",
        "sql",
        "swift",
        "ts",
        "tsx",
        "xml",
        "yaml",
        "yml",
    )

internal fun isCodeLikeText(
    text: String,
    title: String? = null,
): Boolean {
    val titleSuffix = title?.substringAfterLast('.', missingDelimiterValue = "")?.lowercase()
    if (!titleSuffix.isNullOrEmpty() && titleSuffix in CODE_TITLE_SUFFIXES) return true

    val sample = text.take(1024)
    if (sample.startsWith("```") || sample.startsWith("#!")) return true
    if ((sample.startsWith("{") && sample.trimEnd().endsWith("}")) ||
        (sample.startsWith("[") && sample.trimEnd().endsWith("]"))
    ) {
        return true
    }

    val codeLine =
        Regex(
            pattern =
                """(?m)^\s*(package|import|class|interface|object|fun|val|var|const|def|""" +
                    """function|return|SELECT|INSERT|UPDATE)\b""",
        )
    return codeLine.containsMatchIn(sample) ||
        (sample.contains('\n') && sample.count { it == '{' || it == '}' || it == ';' } >= 2)
}

internal fun sidePasteKind(
    typeName: String,
    text: String? = null,
    title: String? = null,
): String =
    if (text != null && isCodeLikeText(text, title)) {
        "CODE"
    } else {
        typeName.uppercase()
    }

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PasteDataScope.SidePasteTitleView(
    modifier: Modifier = Modifier,
    headerHeight: Dp,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val updatePasteItemHelper = koinInject<UpdatePasteItemHelper>()
    val notificationManager = koinInject<NotificationManager>()
    val pasteItem = pasteData.pasteAppearItem
    val scope = rememberCoroutineScope()
    val initialName = pasteItem?.getUserEditName() ?: copywriter.getText(pasteData.getTypeName())

    var pasteboardName by remember(pasteData.id, initialName) { mutableStateOf(initialName) }
    var editedTextValue by remember(pasteData.id, initialName) {
        mutableStateOf(TextFieldValue(initialName))
    }
    var isEditing by remember(pasteData.id) { mutableStateOf(false) }
    var titleOverflowed by remember(pasteData.id) { mutableStateOf(false) }
    val focusRequester = remember(pasteData.id) { FocusRequester() }
    val kind =
        sidePasteKind(
            typeName = pasteData.getTypeName(),
            text = (pasteItem as? PasteText)?.text,
            title = pasteboardName,
        )
    val relativeTime =
        remember(pasteData.id, pasteData.createTime) {
            getDateUtils().getRelativeTime(pasteData.createTime)
        }
    val relativeLabel =
        relativeTime.value?.let { copywriter.getText(relativeTime.unit, it) }
            ?: copywriter.getText(relativeTime.unit)
    val subtitle =
        listOfNotNull(kind, relativeLabel, pasteData.source?.takeIf(String::isNotBlank))
            .joinToString("  ·  ")
    val iconData = pasteData.getType().getIconData()
    val contrast = LocalSystemContrast.current
    val selectedContrast = contrast != null && LocalSidePasteCardSelected.current
    val headerBackground = if (selectedContrast) contrast!!.highlight else Color.Transparent
    val headerForeground = if (selectedContrast) contrast!!.highlightText else AppUIColors.searchOnSurface

    Row(
        modifier =
            modifier
                .height(
                    headerHeight,
                ).background(headerBackground)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(32.dp)
                    .background(if (selectedContrast) headerBackground else iconData.bgColor, RoundedCornerShape(9.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = iconData.imageVector,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = if (selectedContrast) headerForeground else iconData.color,
            )
        }

        PasteTooltipAreaView(
            modifier = Modifier.weight(1f).padding(start = 10.dp, end = 24.dp),
            text = editedTextValue.text,
            enabled = titleOverflowed && !isEditing,
        ) {
            Column {
                if (isEditing && pasteItem != null) {
                    EditableSidePasteTitle(
                        modifier = Modifier.fillMaxWidth().height(20.dp),
                        pasteItem = pasteItem,
                        pasteboardName = pasteboardName,
                        editedTextValue = editedTextValue,
                        onEditedTextValueChange = { editedTextValue = it },
                        onPasteboardNameChange = { pasteboardName = it },
                        onEditingChange = { isEditing = it },
                        focusRequester = focusRequester,
                        scope = scope,
                        updatePasteItemHelper = updatePasteItemHelper,
                        notificationManager = notificationManager,
                        copywriter = copywriter,
                    )
                } else {
                    Text(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(20.dp)
                                .focusProperties { canFocus = false }
                                .clickable(enabled = pasteItem != null) { isEditing = true },
                        text = editedTextValue.text,
                        color = headerForeground,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 18.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { titleOverflowed = it.hasVisualOverflow },
                    )
                }
                Text(
                    modifier = Modifier.fillMaxWidth().height(16.dp),
                    text = subtitle,
                    color = if (selectedContrast) headerForeground else AppUIColors.searchSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Normal,
                    lineHeight = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun PasteDataScope.EditableSidePasteTitle(
    modifier: Modifier,
    pasteItem: PasteItem,
    pasteboardName: String,
    editedTextValue: TextFieldValue,
    onEditedTextValueChange: (TextFieldValue) -> Unit,
    onPasteboardNameChange: (String) -> Unit,
    onEditingChange: (Boolean) -> Unit,
    focusRequester: FocusRequester,
    scope: CoroutineScope,
    updatePasteItemHelper: UpdatePasteItemHelper,
    notificationManager: NotificationManager,
    copywriter: GlobalCopywriter,
) {
    val pasteSelectionViewModel = koinInject<PasteSelectionViewModel>()
    val contrast = LocalSystemContrast.current
    val onBackground = AppUIColors.searchOnSurface
    var hadFocus by remember(pasteData.id) { mutableStateOf(false) }
    val customTextSelectionColors =
        remember(onBackground, contrast) {
            TextSelectionColors(
                handleColor = contrast?.highlight ?: onBackground,
                backgroundColor = contrast?.highlight ?: onBackground.copy(alpha = 0.3f),
            )
        }
    val committer =
        remember(pasteData.id, pasteItem, updatePasteItemHelper) {
            TitleEditCommitter(scope) { name ->
                updatePasteItemHelper.updateName(pasteData, name, pasteItem).map { }
            }
        }
    val completeEditing: () -> Unit = {
        committer.commit(
            text = editedTextValue.text,
            onRevert = {
                onEditedTextValueChange(
                    TextFieldValue(
                        text = pasteboardName,
                        selection = TextRange(pasteboardName.length),
                    ),
                )
                onEditingChange(false)
                pasteSelectionViewModel.restorePasteListFocusAfterInlineEditor()
            },
            onSaved = { savedName ->
                onPasteboardNameChange(savedName)
                onEditedTextValueChange(
                    TextFieldValue(
                        text = savedName,
                        selection = TextRange(savedName.length),
                    ),
                )
                onEditingChange(false)
                pasteSelectionViewModel.restorePasteListFocusAfterInlineEditor()
            },
            onFailure = {
                notificationManager.sendNotification(
                    title = { copywriter.getText("save_failed") },
                    messageType = MessageType.Error,
                )
            },
        )
    }

    CompositionLocalProvider(LocalTextSelectionColors provides customTextSelectionColors) {
        BasicTextField(
            value = editedTextValue,
            visualTransformation = contrastSelectionTransformation(editedTextValue.selection, contrast),
            onValueChange = onEditedTextValueChange,
            modifier =
                modifier
                    .then(if (contrast != null) Modifier.background(contrast.window) else Modifier)
                    .focusRequester(focusRequester)
                    .onFocusChanged { state ->
                        if (state.isFocused) {
                            hadFocus = true
                            // The shelf-level recall shortcuts must stand down while this nested
                            // text editor owns Enter, Escape and arrow-key semantics.
                            pasteSelectionViewModel.setFocusedElement(FocusedElement.INLINE_EDITOR)
                        } else if (hadFocus) {
                            hadFocus = false
                            completeEditing()
                        }
                    },
            textStyle =
                TextStyle(
                    color = onBackground,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 20.sp,
                ),
            cursorBrush = SolidColor(onBackground),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { completeEditing() }),
        )
    }

    LaunchedEffect(pasteData.id) {
        focusRequester.requestFocus()
        onEditedTextValueChange(
            editedTextValue.copy(
                selection = TextRange(0, editedTextValue.text.length),
            ),
        )
    }
}
