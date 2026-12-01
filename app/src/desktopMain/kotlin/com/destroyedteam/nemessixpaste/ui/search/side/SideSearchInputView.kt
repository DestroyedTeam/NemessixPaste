package com.destroyedteam.nemessixpaste.ui.search.side

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Close
import com.composables.icons.materialsymbols.rounded.Search
import com.composables.icons.materialsymbols.rounded.Settings
import com.destroyedteam.nemessixpaste.app.AppName
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.WindowTrigger
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.ui.LocalDesktopAppSizeValueState
import com.destroyedteam.nemessixpaste.ui.LocalSearchWindowInfoState
import com.destroyedteam.nemessixpaste.ui.NavigationManager
import com.destroyedteam.nemessixpaste.ui.Settings
import com.destroyedteam.nemessixpaste.ui.base.CustomTextField
import com.destroyedteam.nemessixpaste.ui.base.RecallBrandMark
import com.destroyedteam.nemessixpaste.ui.base.recallBrandImageSize
import com.destroyedteam.nemessixpaste.ui.base.recallBrandSlotSize
import com.destroyedteam.nemessixpaste.ui.management.openManagement
import com.destroyedteam.nemessixpaste.ui.model.FocusedElement
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchState
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchViewModel
import com.destroyedteam.nemessixpaste.ui.model.PasteSelectionViewModel
import com.destroyedteam.nemessixpaste.ui.model.RequestSearchInputFocus
import com.destroyedteam.nemessixpaste.ui.search.SearchTrailingIcon
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.LocalSystemContrast
import com.destroyedteam.nemessixpaste.ui.theme.SearchShelfShapes
import com.destroyedteam.nemessixpaste.ui.theme.contrastAwareAlpha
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
    val regularBreakpoint: Dp = 960.dp
    val wideBreakpoint: Dp = 1440.dp
    val compactHorizontalPadding: Dp = 16.dp
    val regularHorizontalPadding: Dp = 20.dp
    val wideHorizontalPadding: Dp = 24.dp
    val destinationWidth: Dp = 172.dp
    val destinationToSearchGap: Dp = 14.dp
    val compactSearchMinWidth: Dp = 160.dp
    val regularSearchMinWidth: Dp = 300.dp
    val wideSearchMinWidth: Dp = 420.dp
    val searchMaxWidth: Dp = 620.dp
    val searchHeight: Dp = 38.dp
    val searchToFiltersGap: Dp = 10.dp
    val filterGap: Dp = 6.dp
    val sortToTypeGap: Dp = 6.dp
    val sortWidth: Dp = 92.dp
    val typeWidth: Dp = 78.dp
    val tagWidth: Dp = 78.dp
    val navigationSize: Dp = 38.dp
    val pasteWidth: Dp = 96.dp
    val closeSize: Dp = 38.dp
    val actionsGap: Dp = 8.dp
    val hintGap: Dp = 0.dp
    val hintWidth: Dp = 0.dp

    val filterAndSettingsWidth: Dp =
        sortWidth +
            sortToTypeGap +
            typeWidth +
            filterGap +
            tagWidth + filterGap + navigationSize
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
                showHint = false,
            )
        windowWidth >= SearchShelfCommandGeometry.regularBreakpoint ->
            SearchShelfCommandLayout(
                widthClass = SearchShelfCommandWidthClass.REGULAR,
                horizontalPadding = SearchShelfCommandGeometry.regularHorizontalPadding,
                searchMinWidth = SearchShelfCommandGeometry.regularSearchMinWidth,
                searchMaxWidth = SearchShelfCommandGeometry.searchMaxWidth,
                showDestination = false,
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
        SearchShelfCommandGeometry.actionsGap +
        SearchShelfCommandGeometry.pasteWidth +
        SearchShelfCommandGeometry.actionsGap +
        SearchShelfCommandGeometry.closeSize +
        hintWidth
}

internal fun searchShelfCommandHint(
    isMacos: Boolean,
    isWindows: Boolean,
): String =
    when {
        isMacos -> "↑↓ Select  ·  ↩ Paste  ·  ⌘F Search"
        isWindows -> "↑↓ Select  ·  Enter Paste  ·  Ctrl+F Search"
        else -> "↑↓ Select  ·  Enter Paste  ·  Ctrl+F Search"
    }

internal fun searchFieldStatusKey(state: PasteSearchState): String? =
    if (state == PasteSearchState.ERROR) "search_status_error" else null

@Composable
@OptIn(ExperimentalComposeUiApi::class)
internal fun SideSearchInputView(
    isSearchInteractionMode: Boolean,
    isPreview: Boolean,
    onSearchInputPointerIntent: () -> Unit,
    onSearchInputChanged: (String) -> Unit,
    onDismiss: suspend () -> Unit,
) {
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val navigationManager = koinInject<NavigationManager>()
    val pasteSearchViewModel = koinInject<PasteSearchViewModel>()
    val pasteSelectionViewModel = koinInject<PasteSelectionViewModel>()

    val appSizeValue = LocalDesktopAppSizeValueState.current
    val searchWindowInfo = LocalSearchWindowInfoState.current
    val runtimeTarget = LocalShelfRuntimeTarget.current
    val commandLayout = searchShelfCommandLayout(searchWindowInfo.state.size.width)

    val inputSearch by pasteSearchViewModel.inputSearch.collectAsState()
    val searchState by pasteSearchViewModel.searchState.collectAsState()
    val searchBaseParams by pasteSearchViewModel.searchBaseParams.collectAsState()

    val prevAppName by appWindowManager.getPrevAppName().collectAsState(null)
    val searchStatus = searchFieldStatusKey(searchState)?.let(copywriter::getText)

    val searchFocusRequester = remember { FocusRequester() }
    var isSearchFocused by remember { mutableStateOf(false) }
    val showSearchFocusRing = isSearchFocused && isSearchInteractionMode

    val scope = rememberCoroutineScope()

    // Every refinement creates a new result identity. Keep the keyboard contract deterministic:
    // the first surviving card is selected and typing continues in the physical query field.
    var previousRefinement by remember { mutableStateOf(searchBaseParams) }
    LaunchedEffect(searchBaseParams.pasteTypeList, searchBaseParams.sort, searchBaseParams.tag) {
        if (previousRefinement != searchBaseParams) {
            previousRefinement = searchBaseParams
            pasteSelectionViewModel.initSelectIndex()
            pasteSelectionViewModel.requestPasteListFocus()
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
                // AppKit owns macOS' only material layer. This translucent tint preserves that
                // material instead of stacking a second fake blur; on opaque Windows/Linux roots
                // it simply composites to the same stable command surface.
                .background(contrastAwareAlpha(AppUIColors.searchChromeBackground, 0.84f, LocalSystemContrast.current))
                .padding(horizontal = commandLayout.horizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (commandLayout.showDestination) {
            Row(
                modifier =
                    Modifier
                        .width(SearchShelfCommandGeometry.destinationWidth)
                        .testTag("uios.destination"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(recallBrandSlotSize), contentAlignment = Alignment.Center) {
                    RecallBrandMark(Modifier.size(recallBrandImageSize))
                }
                Column(modifier = Modifier.padding(start = 10.dp)) {
                    Text(
                        text = AppName,
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                color = AppUIColors.searchSecondary,
                                fontSize = 11.sp,
                            ),
                        maxLines = 1,
                    )
                    Text(
                        text =
                            prevAppName?.let { "${copywriter.getText("paste_to")} $it" }
                                ?: copywriter.getText("pasteboard"),
                        style =
                            MaterialTheme.typography.labelMedium.copy(
                                color = AppUIColors.searchOnSurface,
                                fontSize = 13.sp,
                            ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(modifier = Modifier.width(SearchShelfCommandGeometry.destinationToSearchGap))
        }

        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .height(SearchShelfCommandGeometry.searchHeight),
            contentAlignment = Alignment.Center,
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
                        ).testTag(shelfRuntimeTag("query", runtimeTarget))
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
                        tint = AppUIColors.searchFieldSecondary,
                    )
                },
                onValueChange = onSearchInputChanged,
                keyboardOptions = KeyboardOptions.Default.copy(autoCorrectEnabled = true),
                visualTransformation = VisualTransformation.None,
                placeholder = {
                    Text(
                        modifier = Modifier.wrapContentSize(),
                        text = copywriter.getText("search_pasteboard"),
                        color = AppUIColors.searchFieldSecondary,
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
                        focusedPlaceholderColor = AppUIColors.searchFieldSecondary,
                        unfocusedPlaceholderColor = AppUIColors.searchFieldSecondary,
                        disabledPlaceholderColor = Color.Transparent,
                        errorPlaceholderColor = AppUIColors.searchFieldSecondary,
                    ),
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
            )
        }

        Spacer(modifier = Modifier.width(SearchShelfCommandGeometry.searchToFiltersGap))

        Row(
            modifier = Modifier.testTag(shelfRuntimeTag("filters", runtimeTarget)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SearchTrailingIcon()
            Spacer(modifier = Modifier.width(SearchShelfCommandGeometry.filterGap))
            SearchTagsView()
        }

        Spacer(modifier = Modifier.width(SearchShelfCommandGeometry.filterGap))
        RecallCommandIconButton(
            contentDescription = "$AppName ${copywriter.getText("settings")}",
            testTag = shelfRuntimeTag("settings", runtimeTarget),
            onClick = {
                // Intentional navigation inside this app, not dismissal back to the paste target.
                appWindowManager.hideSearchWindow()
                navigationManager.openManagement(Settings, appWindowManager, WindowTrigger.MENU)
            },
            onFocus = { pasteSelectionViewModel.setFocusedElement(FocusedElement.COMMAND) },
        ) {
            Icon(MaterialSymbols.Rounded.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
        }
        Spacer(modifier = Modifier.width(SearchShelfCommandGeometry.actionsGap))

        val canPaste = canPasteSearchResults(searchState, pasteSearchViewModel.searchResults.value.size)
        Button(
            onClick = {
                // Re-read the state at submission so a same-frame replacement query cannot
                // paste the rail which was rendered for the prior fingerprint.
                if (
                    canPasteSearchResults(
                        pasteSearchViewModel.searchState.value,
                        pasteSearchViewModel.searchResults.value.size,
                    )
                ) {
                    val pasteAction = pasteSelectionViewModel.createPasteAction()
                    scope.launch { pasteAction() }
                }
            },
            enabled = canPaste,
            modifier =
                Modifier
                    .width(SearchShelfCommandGeometry.pasteWidth)
                    .height(SearchShelfCommandGeometry.searchHeight)
                    .testTag(shelfRuntimeTag("paste", runtimeTarget))
                    .onFocusEvent {
                        if (it.isFocused) pasteSelectionViewModel.setFocusedElement(FocusedElement.COMMAND)
                    },
            shape = SearchShelfShapes.commandControl,
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = AppUIColors.searchPrimary,
                    contentColor = AppUIColors.searchOnPrimary,
                    disabledContainerColor =
                        LocalSystemContrast.current?.buttonFace ?: AppUIColors.searchDivider.copy(alpha = 0.65f),
                    disabledContentColor = AppUIColors.searchDisabledForeground,
                ),
            contentPadding = PaddingValues(horizontal = 12.dp),
        ) {
            Text(copywriter.getText("paste"), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        Spacer(modifier = Modifier.width(SearchShelfCommandGeometry.actionsGap))

        RecallCommandIconButton(
            contentDescription = "Close clipboard history",
            testTag = shelfRuntimeTag("dismiss", runtimeTarget),
            onClick = { scope.launch { onDismiss() } },
            onFocus = { pasteSelectionViewModel.setFocusedElement(FocusedElement.COMMAND) },
        ) {
            Icon(MaterialSymbols.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun RecallCommandIconButton(
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
    onFocus: () -> Unit,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides SearchShelfCommandGeometry.navigationSize) {
        IconButton(
            onClick = onClick,
            colors =
                IconButtonDefaults.iconButtonColors(
                    contentColor = AppUIColors.searchControlForeground,
                    disabledContentColor = AppUIColors.searchDisabledForeground,
                ),
            modifier =
                Modifier
                    .size(SearchShelfCommandGeometry.navigationSize)
                    .clip(SearchShelfShapes.commandControl)
                    .background(AppUIColors.searchControlBackground)
                    .border(1.dp, AppUIColors.searchDivider, SearchShelfShapes.commandControl)
                    .testTag(testTag)
                    .semantics { this.contentDescription = contentDescription }
                    .onFocusEvent { if (it.isFocused) onFocus() },
            content = content,
        )
    }
}

internal fun shouldStartSearchInputFromPointer(isPreview: Boolean): Boolean = !isPreview
