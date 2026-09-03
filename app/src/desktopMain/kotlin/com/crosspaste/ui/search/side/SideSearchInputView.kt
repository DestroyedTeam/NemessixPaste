package com.crosspaste.ui.search.side

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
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
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Search
import com.composables.icons.materialsymbols.rounded.Settings
import com.crosspaste.app.DesktopAppWindowManager
import com.crosspaste.app.WindowTrigger
import com.crosspaste.i18n.GlobalCopywriter
import com.crosspaste.platform.Platform
import com.crosspaste.ui.LocalDesktopAppSizeValueState
import com.crosspaste.ui.LocalSearchWindowInfoState
import com.crosspaste.ui.NavigationManager
import com.crosspaste.ui.Settings
import com.crosspaste.ui.base.CustomTextField
import com.crosspaste.ui.base.GeneralIconButton
import com.crosspaste.ui.model.FocusedElement
import com.crosspaste.ui.model.PasteSearchState
import com.crosspaste.ui.model.PasteSearchViewModel
import com.crosspaste.ui.model.PasteSelectionViewModel
import com.crosspaste.ui.model.RequestSearchInputFocus
import com.crosspaste.ui.search.SearchTrailingIcon
import com.crosspaste.ui.theme.AppUIColors
import com.crosspaste.ui.theme.AppUISize.small
import com.crosspaste.ui.theme.SearchShelfShapes
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal enum class SearchShelfCommandWidthClass {
    COMPACT,
    REGULAR,
    WIDE,
}

internal data class SearchShelfCommandLayout(
    val widthClass: SearchShelfCommandWidthClass,
    val horizontalPadding: Dp,
    val searchMinWidth: Dp,
    val searchMaxWidth: Dp,
    val showDestination: Boolean,
    val showHint: Boolean,
)

internal object SearchShelfCommandGeometry {
    val regularBreakpoint: Dp = 1200.dp
    val wideBreakpoint: Dp = 1440.dp
    val compactHorizontalPadding: Dp = 16.dp
    val regularHorizontalPadding: Dp = 20.dp
    val wideHorizontalPadding: Dp = 24.dp
    val destinationWidth: Dp = 156.dp
    val destinationToSearchGap: Dp = 16.dp
    val compactSearchMinWidth: Dp = 320.dp
    val regularSearchMinWidth: Dp = 360.dp
    val wideSearchMinWidth: Dp = 420.dp
    val searchMaxWidth: Dp = 680.dp
    val searchHeight: Dp = 36.dp
    val searchToFiltersGap: Dp = 12.dp
    val filterGap: Dp = 6.dp
    val sortToTypeGap: Dp = 6.dp
    val sortWidth: Dp = 92.dp
    val typeWidth: Dp = 78.dp
    val tagWidth: Dp = 78.dp
    val settingsSize: Dp = 30.dp
    val hintGap: Dp = 18.dp
    val hintWidth: Dp = 218.dp

    val filterAndSettingsWidth: Dp =
        sortWidth +
            sortToTypeGap +
            typeWidth +
            filterGap +
            tagWidth +
            filterGap +
            settingsSize
}

internal fun searchShelfCommandLayout(windowWidth: Dp): SearchShelfCommandLayout =
    when {
        windowWidth >= SearchShelfCommandGeometry.wideBreakpoint ->
            SearchShelfCommandLayout(
                widthClass = SearchShelfCommandWidthClass.WIDE,
                horizontalPadding = SearchShelfCommandGeometry.wideHorizontalPadding,
                searchMinWidth = SearchShelfCommandGeometry.wideSearchMinWidth,
                searchMaxWidth = SearchShelfCommandGeometry.searchMaxWidth,
                showDestination = true,
                showHint = true,
            )
        windowWidth >= SearchShelfCommandGeometry.regularBreakpoint ->
            SearchShelfCommandLayout(
                widthClass = SearchShelfCommandWidthClass.REGULAR,
                horizontalPadding = SearchShelfCommandGeometry.regularHorizontalPadding,
                searchMinWidth = SearchShelfCommandGeometry.regularSearchMinWidth,
                searchMaxWidth = SearchShelfCommandGeometry.searchMaxWidth,
                showDestination = true,
                showHint = false,
            )
        else ->
            SearchShelfCommandLayout(
                widthClass = SearchShelfCommandWidthClass.COMPACT,
                horizontalPadding = SearchShelfCommandGeometry.compactHorizontalPadding,
                searchMinWidth = SearchShelfCommandGeometry.compactSearchMinWidth,
                searchMaxWidth = SearchShelfCommandGeometry.searchMaxWidth,
                showDestination = false,
                showHint = false,
            )
    }

internal fun searchShelfMinimumRequiredWidth(layout: SearchShelfCommandLayout): Dp {
    val destinationWidth =
        if (layout.showDestination) {
            SearchShelfCommandGeometry.destinationWidth + SearchShelfCommandGeometry.destinationToSearchGap
        } else {
            0.dp
        }
    val hintWidth =
        if (layout.showHint) {
            SearchShelfCommandGeometry.hintGap + SearchShelfCommandGeometry.hintWidth
        } else {
            0.dp
        }

    return layout.horizontalPadding * 2f +
        destinationWidth +
        layout.searchMinWidth +
        SearchShelfCommandGeometry.searchToFiltersGap +
        SearchShelfCommandGeometry.filterAndSettingsWidth +
        hintWidth
}

internal fun searchShelfCommandHint(
    isMacos: Boolean,
    isWindows: Boolean,
): String =
    when {
        isMacos -> "↑↓ Select  ·  ↩ Paste  ·  Type to search"
        isWindows -> "↑↓ Select  ·  Enter Paste  ·  Type to search"
        else -> "↑↓ Select  ·  Enter Paste  ·  Type to search"
    }

internal fun searchFieldStatusKey(state: PasteSearchState): String? =
    if (state == PasteSearchState.ERROR) "search_status_error" else null

@Composable
@OptIn(ExperimentalComposeUiApi::class)
fun SideSearchInputView(
    isSearchInteractionMode: Boolean,
    isPreview: Boolean,
    onSearchInputPointerIntent: () -> Unit,
    onSearchInputChanged: (String) -> Unit,
) {
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val navigationManager = koinInject<NavigationManager>()
    val pasteSearchViewModel = koinInject<PasteSearchViewModel>()
    val pasteSelectionViewModel = koinInject<PasteSelectionViewModel>()
    val platform = koinInject<Platform>()

    val appSizeValue = LocalDesktopAppSizeValueState.current
    val searchWindowInfo = LocalSearchWindowInfoState.current
    val commandLayout = searchShelfCommandLayout(searchWindowInfo.state.size.width)

    val inputSearch by pasteSearchViewModel.inputSearch.collectAsState()
    val searchState by pasteSearchViewModel.searchState.collectAsState()

    val prevAppName by appWindowManager.getPrevAppName().collectAsState(null)
    val searchStatus = searchFieldStatusKey(searchState)?.let(copywriter::getText)

    val searchFocusRequester = remember { FocusRequester() }
    var isSearchFocused by remember { mutableStateOf(false) }
    val showSearchFocusRing = isSearchFocused && isSearchInteractionMode

    val scope = rememberCoroutineScope()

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
                .background(AppUIColors.searchChromeBackground)
                .padding(horizontal = commandLayout.horizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (commandLayout.showDestination) {
            Text(
                modifier =
                    Modifier
                        .width(SearchShelfCommandGeometry.destinationWidth)
                        .testTag("uios.destination"),
                text =
                    prevAppName?.let { "${copywriter.getText("paste_to")} $it" }
                        ?: copywriter.getText("paste_to"),
                style =
                    MaterialTheme.typography.labelSmall.copy(
                        color = AppUIColors.searchSecondary,
                        fontSize = 12.sp,
                    ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(modifier = Modifier.width(SearchShelfCommandGeometry.destinationToSearchGap))
        }

        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .height(SearchShelfCommandGeometry.searchHeight),
            contentAlignment = Alignment.CenterStart,
        ) {
            CustomTextField(
                modifier =
                    Modifier
                        .widthIn(
                            min = commandLayout.searchMinWidth,
                            max = commandLayout.searchMaxWidth,
                        ).fillMaxSize()
                        .clip(SearchShelfShapes.searchField)
                        .background(AppUIColors.searchFieldBackground)
                        .border(
                            width = if (showSearchFocusRing) 2.dp else 1.dp,
                            color =
                                when {
                                    searchStatus != null -> AppUIColors.searchError
                                    showSearchFocusRing -> AppUIColors.searchFocusRing
                                    else -> AppUIColors.searchDivider
                                },
                            shape = SearchShelfShapes.searchField,
                        ).testTag("uios.search-input")
                        .semantics {
                            if (searchStatus != null) stateDescription = searchStatus
                        }.onPointerEvent(
                            eventType = PointerEventType.Press,
                            pass = PointerEventPass.Initial,
                        ) {
                            if (shouldStartSearchInputFromPointer(isPreview)) {
                                // Initial pass runs before focus transfer. Do not consume: the
                                // TextField must still receive the press and place its caret.
                                pasteSelectionViewModel.setFocusedElement(FocusedElement.SEARCH_INPUT)
                                onSearchInputPointerIntent()
                            }
                        }.focusRequester(searchFocusRequester)
                        .onFocusEvent {
                            isSearchFocused = it.isFocused
                            if (it.isFocused) {
                                pasteSelectionViewModel.setFocusedElement(
                                    FocusedElement.SEARCH_INPUT,
                                )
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
                onValueChange = onSearchInputChanged,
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
                isError = searchStatus != null,
                singleLine = true,
                contentPadding = PaddingValues(0.dp),
                colors =
                    TextFieldDefaults.colors(
                        focusedTextColor = AppUIColors.searchOnSurface,
                        unfocusedTextColor = AppUIColors.searchOnSurface,
                        disabledTextColor = Color.Transparent,
                        errorTextColor = AppUIColors.searchOnSurface,
                        cursorColor = AppUIColors.searchPrimary,
                        errorCursorColor = AppUIColors.searchError,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                        errorIndicatorColor = Color.Transparent,
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent,
                        errorContainerColor = Color.Transparent,
                        focusedPlaceholderColor = AppUIColors.searchSecondary,
                        unfocusedPlaceholderColor = AppUIColors.searchSecondary,
                        disabledPlaceholderColor = Color.Transparent,
                        errorPlaceholderColor = AppUIColors.searchSecondary,
                    ),
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
            )
        }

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

        if (commandLayout.showHint) {
            Spacer(modifier = Modifier.width(SearchShelfCommandGeometry.hintGap))
            Text(
                modifier =
                    Modifier
                        .width(SearchShelfCommandGeometry.hintWidth)
                        .testTag("uios.command-hint"),
                text =
                    searchShelfCommandHint(
                        isMacos = platform.isMacos(),
                        isWindows = platform.isWindows(),
                    ),
                color = AppUIColors.searchSecondary,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun shouldStartSearchInputFromPointer(isPreview: Boolean): Boolean = !isPreview
