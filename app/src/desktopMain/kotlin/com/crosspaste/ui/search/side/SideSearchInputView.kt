package com.crosspaste.ui.search.side

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults.iconButtonColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Search
import com.composables.icons.materialsymbols.rounded.Settings
import com.crosspaste.app.DesktopAppWindowManager
import com.crosspaste.app.WindowTrigger
import com.crosspaste.i18n.GlobalCopywriter
import com.crosspaste.ui.LocalDesktopAppSizeValueState
import com.crosspaste.ui.LocalSearchWindowInfoState
import com.crosspaste.ui.NavigationManager
import com.crosspaste.ui.Settings
import com.crosspaste.ui.base.CrossPasteLogoView
import com.crosspaste.ui.base.CustomTextField
import com.crosspaste.ui.base.GeneralIconButton
import com.crosspaste.ui.model.FocusedElement
import com.crosspaste.ui.model.PasteSearchState
import com.crosspaste.ui.model.PasteSearchViewModel
import com.crosspaste.ui.model.PasteSelectionViewModel
import com.crosspaste.ui.model.RequestSearchInputFocus
import com.crosspaste.ui.search.SearchTrailingIcon
import com.crosspaste.ui.theme.AppUIColors
import com.crosspaste.ui.theme.AppUISize.large2X
import com.crosspaste.ui.theme.AppUISize.small
import com.crosspaste.ui.theme.AppUISize.small2X
import com.crosspaste.ui.theme.AppUISize.tiny
import com.crosspaste.ui.theme.LocalSearchShelfReducedMotion
import com.crosspaste.ui.theme.SearchShelfShapes
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal object SearchShelfCommandGeometry {
    val brandSlotWidth: Dp = 252.dp
    val brandLeading: Dp = 24.dp
    val destinationWidth: Dp = 126.dp
    val destinationHeight: Dp = 26.dp
    val destinationToSearchGap: Dp = 24.dp
    val searchWidth: Dp = 470.dp
    val searchToFiltersGap: Dp = 20.dp
    val filterGap: Dp = 8.dp
    val sortWidth: Dp = 92.dp
    val typeWidth: Dp = 66.dp
    val tagWidth: Dp = 62.dp
    val settingsSize: Dp = 28.dp
    val settingsToStatusGap: Dp = 12.dp
    val statusWidth: Dp = 116.dp
    val statusToHintGap: Dp = 26.dp
    val trailingPadding: Dp = 24.dp

    val searchStart: Dp = brandSlotWidth + destinationWidth + destinationToSearchGap
    val sortStart: Dp = searchStart + searchWidth + searchToFiltersGap
    val typeStart: Dp = sortStart + sortWidth + filterGap
    val tagStart: Dp = typeStart + typeWidth + filterGap
    val settingsStart: Dp = tagStart + tagWidth + filterGap
    val statusStart: Dp = settingsStart + settingsSize + settingsToStatusGap
    val hintStart: Dp = statusStart + statusWidth + statusToHintGap
}

@Composable
fun SideSearchInputView() {
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val navigationManager = koinInject<NavigationManager>()
    val pasteSearchViewModel = koinInject<PasteSearchViewModel>()
    val pasteSelectionViewModel = koinInject<PasteSelectionViewModel>()

    val appSizeValue = LocalDesktopAppSizeValueState.current
    val searchWindowInfo = LocalSearchWindowInfoState.current
    val reducedMotion = LocalSearchShelfReducedMotion.current

    val inputSearch by pasteSearchViewModel.inputSearch.collectAsState()
    val searchResults by pasteSearchViewModel.searchResults.collectAsState()
    val searchState by pasteSearchViewModel.searchState.collectAsState()
    val focusedElement by pasteSelectionViewModel.focusedElement.collectAsState()

    val prevAppName by appWindowManager.getPrevAppName().collectAsState(null)

    val searchFocusRequester = remember { FocusRequester() }
    var isSearchFocused by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()

    LaunchedEffect(searchWindowInfo.show) {
        if (searchWindowInfo.show) {
            pasteSearchViewModel.resetSearch()
        }
    }

    LaunchedEffect(Unit) {
        pasteSelectionViewModel.uiEvent.collect { event ->
            when (event) {
                RequestSearchInputFocus -> {
                    if (searchFocusRequester.requestFocus()) {
                        pasteSelectionViewModel.setFocusedElement(
                            FocusedElement.SEARCH_INPUT,
                        )
                    }
                }
            }
        }
    }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(appSizeValue.sideSearchTopBarHeight)
                .background(AppUIColors.searchChromeBackground),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .width(SearchShelfCommandGeometry.brandSlotWidth)
                    .fillMaxHeight(),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                modifier = Modifier.padding(start = SearchShelfCommandGeometry.brandLeading),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CrossPasteLogoView(
                    size = large2X,
                    color = AppUIColors.searchPrimary,
                    modifier = Modifier.testTag("uios.brand-symbol"),
                )
                Spacer(modifier = Modifier.width(tiny))
                Text(
                    text = "CrossPaste",
                    color = AppUIColors.searchOnSurface,
                    style =
                        MaterialTheme.typography.labelLarge.copy(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    maxLines = 1,
                )
            }
        }

        Box(
            modifier =
                Modifier
                    .width(SearchShelfCommandGeometry.destinationWidth)
                    .height(SearchShelfCommandGeometry.destinationHeight)
                    .clip(SearchShelfShapes.destination)
                    .background(AppUIColors.searchFieldBackground)
                    .padding(horizontal = small),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text =
                    prevAppName?.let { "${copywriter.getText("paste_to")} $it" }
                        ?: copywriter.getText("paste_to"),
                style =
                    MaterialTheme.typography.labelSmall.copy(
                        color = AppUIColors.searchOnSurface,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.width(SearchShelfCommandGeometry.destinationToSearchGap))

        CustomTextField(
            modifier =
                Modifier
                    .fillMaxHeight()
                    .padding(vertical = small2X)
                    .width(SearchShelfCommandGeometry.searchWidth)
                    .clip(SearchShelfShapes.searchField)
                    .background(AppUIColors.searchFieldBackground)
                    .border(
                        width = if (isSearchFocused) 2.dp else 1.dp,
                        color =
                            if (isSearchFocused) {
                                AppUIColors.searchFocusRing
                            } else {
                                AppUIColors.searchSecondary
                            },
                        shape = SearchShelfShapes.searchField,
                    ).testTag("uios.search-input")
                    .focusRequester(searchFocusRequester)
                    .onFocusEvent {
                        isSearchFocused = it.isFocused
                        if (it.isFocused) {
                            pasteSelectionViewModel.setFocusedElement(
                                FocusedElement.SEARCH_INPUT,
                            )
                        }
                    }.onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown) {
                            pasteSelectionViewModel.requestPasteListFocus()
                            true
                        } else {
                            false
                        }
                    },
            value = inputSearch,
            leadingIcon = {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Search,
                    contentDescription = "search",
                    tint = AppUIColors.searchSecondary,
                )
            },
            onValueChange = { pasteSearchViewModel.updateInputSearch(it) },
            keyboardOptions = KeyboardOptions.Default.copy(autoCorrectEnabled = true),
            visualTransformation = VisualTransformation.None,
            placeholder = {
                Text(
                    modifier = Modifier.wrapContentSize(),
                    text = copywriter.getText("search_pasteboard"),
                    color = AppUIColors.searchSecondary,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            isError = false,
            singleLine = true,
            contentPadding = PaddingValues(0.dp),
            colors =
                TextFieldDefaults.colors(
                    focusedTextColor = AppUIColors.searchOnSurface,
                    unfocusedTextColor = AppUIColors.searchOnSurface,
                    disabledTextColor = Color.Transparent,
                    errorTextColor = AppUIColors.searchError,
                    cursorColor = AppUIColors.searchPrimary,
                    errorCursorColor = AppUIColors.searchError,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                    errorIndicatorColor = AppUIColors.searchError,
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                    errorContainerColor = Color.Transparent,
                    focusedPlaceholderColor = AppUIColors.searchSecondary,
                    unfocusedPlaceholderColor = AppUIColors.searchSecondary,
                    disabledPlaceholderColor = Color.Transparent,
                    errorPlaceholderColor = AppUIColors.searchError,
                ),
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
        )

        Spacer(modifier = Modifier.width(SearchShelfCommandGeometry.searchToFiltersGap))

        SearchTrailingIcon()

        Spacer(modifier = Modifier.width(SearchShelfCommandGeometry.filterGap))

        SearchTagsView()

        Spacer(modifier = Modifier.width(SearchShelfCommandGeometry.filterGap))

        GeneralIconButton(
            imageVector = MaterialSymbols.Rounded.Settings,
            desc = "settings",
            colors =
                iconButtonColors(
                    containerColor = Color.Transparent,
                    contentColor = AppUIColors.searchSecondary,
                ),
            shape = SearchShelfShapes.commandControl,
            modifier =
                Modifier
                    .testTag("uios.settings-action")
                    .onFocusEvent {
                        if (it.isFocused) {
                            pasteSelectionViewModel.setFocusedElement(FocusedElement.COMMAND)
                        }
                    },
            buttonSize = SearchShelfCommandGeometry.settingsSize,
            iconSize = small,
        ) {
            scope.launch {
                navigationManager.navigateAndClearStack(Settings)
                appWindowManager.showMainWindow(WindowTrigger.MENU)
                appWindowManager.hideSearchWindow()
            }
        }

        Spacer(modifier = Modifier.width(SearchShelfCommandGeometry.settingsToStatusGap))
        SearchStatusPill(
            state = searchState,
            isEmpty = searchResults.isEmpty(),
            isKeyboardSelection = focusedElement == FocusedElement.PASTE_LIST,
            isReducedMotion = reducedMotion,
            copywriter = copywriter,
        )

        Spacer(modifier = Modifier.width(SearchShelfCommandGeometry.statusToHintGap))
        val commandHint =
            if (searchWindowInfo.state.size.width < 1680.dp) {
                "↑↓ Select · Enter Paste"
            } else {
                "macOS ⌘ · Windows Ctrl · Linux Super"
            }
        Text(
            modifier =
                Modifier
                    .weight(1f)
                    .padding(end = SearchShelfCommandGeometry.trailingPadding),
            text = commandHint,
            color = AppUIColors.searchSecondary,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SearchStatusPill(
    state: PasteSearchState,
    isEmpty: Boolean,
    isKeyboardSelection: Boolean,
    isReducedMotion: Boolean,
    copywriter: GlobalCopywriter,
) {
    val isError = state == PasteSearchState.ERROR
    val label = copywriter.getText(searchStatusKey(state, isEmpty, isKeyboardSelection, isReducedMotion))

    Row(
        modifier =
            Modifier
                .width(SearchShelfCommandGeometry.statusWidth)
                .height(28.dp)
                .clip(CircleShape)
                .background(AppUIColors.searchFieldBackground)
                .padding(horizontal = small)
                .testTag("uios.status")
                .semantics(mergeDescendants = true) {
                    stateDescription = label
                    if (!isError) liveRegion = LiveRegionMode.Polite
                },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = if (isError) AppUIColors.searchError else AppUIColors.searchSuccess,
            style =
                MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    lineHeight = TextUnit.Unspecified,
                ),
            maxLines = 1,
        )
    }
}

internal fun searchStatusKey(
    state: PasteSearchState,
    isEmpty: Boolean,
    isKeyboardSelection: Boolean,
    isReducedMotion: Boolean,
): String =
    when (state) {
        PasteSearchState.SEARCHING,
        PasteSearchState.LOADING_MORE,
        -> "search_status_searching"
        PasteSearchState.ERROR -> "search_status_error"
        PasteSearchState.READY ->
            when {
                isEmpty -> "search_status_empty"
                isReducedMotion -> "search_status_reduced"
                isKeyboardSelection -> "search_status_keyboard"
                else -> "search_status_ready"
            }
    }
