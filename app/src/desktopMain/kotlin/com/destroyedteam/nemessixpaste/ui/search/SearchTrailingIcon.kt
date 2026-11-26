package com.destroyedteam.nemessixpaste.ui.search

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.PasteType.Companion.ALL_TYPES
import com.destroyedteam.nemessixpaste.ui.base.MenuItemView
import com.destroyedteam.nemessixpaste.ui.model.FocusedElement
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchViewModel
import com.destroyedteam.nemessixpaste.ui.model.PasteSelectionViewModel
import com.destroyedteam.nemessixpaste.ui.search.side.SearchShelfCommandGeometry
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.AppUIFont.getFontWidth
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.small3X
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny2X
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny2XRoundedCornerShape
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny3X
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxxxLarge
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.zero
import com.destroyedteam.nemessixpaste.ui.theme.SearchShelfShapes
import org.koin.compose.koinInject

@Composable
fun SearchTrailingIcon() {
    val copywriter = koinInject<GlobalCopywriter>()

    val pasteSearchViewModel = koinInject<PasteSearchViewModel>()
    val pasteSelectionViewModel = koinInject<PasteSelectionViewModel>()

    val searchBaseParams by pasteSearchViewModel.searchBaseParams.collectAsState()

    val density = LocalDensity.current

    var showTypes by remember { mutableStateOf(false) }

    var currentType = searchBaseParams.pasteTypeList.singleOrNull()?.let { PasteType.fromType(it) }

    val textStyle =
        MaterialTheme.typography.labelSmall.copy(
            lineHeight = TextUnit.Unspecified,
        )

    val menuTexts =
        PasteType.TYPES
            .map { copywriter.getText(it.name) }
            .plus(copywriter.getText(ALL_TYPES))

    val paddingValues = PaddingValues(horizontal = small3X, vertical = tiny3X)

    val maxWidth = getFontWidth(menuTexts, textStyle, paddingValues)

    val sortValue =
        copywriter.getText(
            if (searchBaseParams.sort) "sort_recent" else "sort_oldest",
        )
    val sortLabel = copywriter.getText("sort_filter", sortValue)
    val typeValue = currentType?.let { copywriter.getText(it.name) } ?: copywriter.getText("all")
    val typeLabel = copywriter.getText("type_filter", typeValue)

    Row(
        modifier = Modifier.wrapContentWidth(),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedButton(
            onClick = pasteSearchViewModel::switchSort,
            modifier =
                Modifier
                    .width(SearchShelfCommandGeometry.sortWidth)
                    .height(28.dp)
                    .testTag("uios.sort-filter")
                    .onFocusEvent {
                        if (it.isFocused) pasteSelectionViewModel.setFocusedElement(FocusedElement.COMMAND)
                    },
            shape = SearchShelfShapes.commandControl,
            border = BorderStroke(1.dp, AppUIColors.searchDivider),
            colors =
                ButtonDefaults.outlinedButtonColors(
                    containerColor = AppUIColors.searchControlBackground,
                    contentColor = AppUIColors.searchControlForeground,
                ),
            contentPadding = PaddingValues(horizontal = tiny2X, vertical = small3X / 2),
        ) {
            Text(
                text = sortLabel,
                color = AppUIColors.searchControlForeground,
                style = textStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.width(SearchShelfCommandGeometry.sortToTypeGap))

        OutlinedButton(
            onClick = {
                showTypes = true
            },
            modifier =
                Modifier
                    .width(SearchShelfCommandGeometry.typeWidth)
                    .height(28.dp)
                    .testTag("uios.type-filter")
                    .onFocusEvent {
                        if (it.isFocused) pasteSelectionViewModel.setFocusedElement(FocusedElement.COMMAND)
                    },
            shape = SearchShelfShapes.commandControl,
            border =
                BorderStroke(
                    1.dp,
                    AppUIColors.searchDivider,
                ),
            colors =
                ButtonDefaults.outlinedButtonColors(
                    containerColor = AppUIColors.searchControlBackground,
                    contentColor = AppUIColors.searchControlForeground,
                ),
            contentPadding = PaddingValues(horizontal = tiny2X, vertical = small3X / 2),
        ) {
            Text(
                text = typeLabel,
                color = AppUIColors.searchControlForeground,
                style = textStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (showTypes) {
            Popup(
                alignment = Alignment.TopEnd,
                offset =
                    IntOffset(
                        with(density) { zero.roundToPx() },
                        with(density) { xxxxLarge.roundToPx() },
                    ),
                onDismissRequest = {
                    if (showTypes) {
                        showTypes = false
                    }
                },
                properties =
                    PopupProperties(
                        focusable = true,
                        dismissOnBackPress = true,
                        dismissOnClickOutside = true,
                    ),
            ) {
                Box(
                    modifier =
                        Modifier
                            .wrapContentSize()
                            .border(
                                width = 1.dp,
                                color = AppUIColors.searchDivider,
                                shape = tiny2XRoundedCornerShape,
                            ),
                ) {
                    Column(
                        modifier =
                            Modifier
                                .width(maxWidth)
                                .wrapContentHeight()
                                .clip(tiny2XRoundedCornerShape)
                                .background(AppUIColors.searchChromeBackground),
                    ) {
                        if (searchBaseParams.pasteTypeList.isNotEmpty()) {
                            MenuItemView(
                                text = copywriter.getText("all_types"),
                                textStyle = textStyle,
                                paddingValues = paddingValues,
                                background = AppUIColors.searchChromeBackground,
                            ) {
                                pasteSearchViewModel.updatePasteType(listOf())
                                currentType = null
                                showTypes = false
                            }
                            HorizontalDivider(color = AppUIColors.searchDivider)
                        }

                        PasteType.TYPES.forEach { pasteType ->
                            if (currentType != pasteType) {
                                MenuItemView(
                                    text = copywriter.getText(pasteType.name),
                                    textStyle = textStyle,
                                    paddingValues = paddingValues,
                                    background = AppUIColors.searchChromeBackground,
                                ) {
                                    pasteSearchViewModel.updatePasteType(listOf(pasteType.type))
                                    currentType = pasteType
                                    showTypes = false
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
