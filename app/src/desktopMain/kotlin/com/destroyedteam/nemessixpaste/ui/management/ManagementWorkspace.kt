package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.toRoute
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.ui.*
import com.destroyedteam.nemessixpaste.ui.settings.*
import com.destroyedteam.nemessixpaste.ui.theme.LocalSystemContrast
import com.destroyedteam.nemessixpaste.ui.theme.contrastSelectionTransformation
import org.koin.compose.koinInject

private data class ManagementSearchHit(
    val id: String,
    val title: String,
    val subtitle: String,
    val route: Route,
)

@Composable
fun ManagementWorkspace(content: @Composable () -> Unit) {
    val copywriter = koinInject<GlobalCopywriter>()
    val platform = koinInject<Platform>()
    val screens = koinInject<DesktopScreenProvider>()
    val navigationEpoch by screens.navigationEpoch.collectAsState()
    val configManager = koinInject<DesktopConfigManager>()
    val config by configManager.config.collectAsState()
    val entry by LocalNavHostController.current.currentBackStackEntryAsState()
    val routeName = entry?.destination?.let(::getRouteName)
    val category = if (routeName == "management_settings") entry?.toRoute<ManagementSettings>()?.categoryId else null
    val selected = ManagementDestination.forRoute(routeName, category)
    val target =
        when {
            platform.isMacos() -> "macos"
            platform.isWindows() -> "windows"
            else -> "linux-generic"
        }
    var query by remember(navigationEpoch) { mutableStateOf(TextFieldValue()) }
    var committedQuery by remember(navigationEpoch) { mutableStateOf("") }
    var compactNavigation by remember(navigationEpoch) { mutableStateOf(false) }
    var selectedHit by remember(navigationEpoch) { mutableIntStateOf(-1) }
    val searchFocus = remember { FocusRequester() }
    val visible = LocalMainWindowInfoState.current.show
    val currentContent by rememberUpdatedState(content)
    // Preserve the one NavHost (and all its pane state) across compact/split placement.
    val retainedContent = remember { movableContentOf { currentContent() } }

    val hits =
        remember(committedQuery, copywriter.language(), config.enableExpirationCleanup, config.enableThresholdCleanup) {
            if (committedQuery.isBlank()) {
                emptyList()
            } else {
                val terms = committedQuery.trim().lowercase().split(Regex("\\s+"))
                val destinations =
                    ManagementDestination.entries.mapNotNull { destination ->
                        val title = copywriter.getText(destination.titleKey)
                        val aliases =
                            when (destination) {
                                ManagementDestination.DEVICES ->
                                    "sync device devices pair pairing code qr pin network proxy port " +
                                        "同步 设备 装置 配对 配对码 扫码 网络 代理 端口"
                                else -> destination.id
                            }
                        if (terms.all { "$title $aliases".lowercase().contains(it) }) {
                            ManagementSearchHit(
                                destination.id,
                                title,
                                copywriter.getText("management_destination"),
                                destination.route(),
                            )
                        } else {
                            null
                        }
                    }
                val settings =
                    SettingsRegistry
                        .search(
                            committedQuery,
                            SettingsRuntimeAvailability(
                                platform.isMacos(),
                                platform.isWindows(),
                                config.enableExpirationCleanup,
                                config.enableThresholdCleanup,
                            ),
                            copywriter::getText,
                        ).map {
                            ManagementSearchHit(
                                it.entry.stableId,
                                it.title,
                                it.categoryTitle,
                                ManagementSettings(it.entry.category.stableId, it.entry.focusTarget),
                            )
                        }
                (destinations + settings).sortedBy { if (it.title.lowercase().startsWith(terms.first())) 0 else 1 }
            }
        }

    fun clearSearch() {
        query = TextFieldValue()
        committedQuery = ""
        selectedHit = -1
    }

    fun navigate(route: Route) {
        clearSearch()
        compactNavigation = false
        screens.navigateAndClearStack(route)
    }
    LaunchedEffect(visible) {
        if (!visible) {
            clearSearch()
            compactNavigation = false
        }
    }
    LaunchedEffect(hits.size) { selectedHit = selectedHit.coerceIn(-1, (hits.size - 1).coerceAtLeast(0)) }

    ManagementTheme(target) {
        BoxWithConstraints(
            Modifier.fillMaxSize().background(LocalManagementPalette.current.window).onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown || query.composition != null) {
                    false
                } else if ((event.isMetaPressed || event.isCtrlPressed) && event.key == Key.F) {
                    searchFocus.requestFocus()
                    true
                } else {
                    false
                }
            },
        ) {
            val compact = maxWidth < 820.dp
            val large = LocalDensity.current.fontScale >= 1.3f
            val sidebarWidth = managementSidebarWidth(target, large).dp
            val search: @Composable () -> Unit = {
                ManagementSearchField(
                    query,
                    searchFocus,
                    copywriter.getText("management_search"),
                    onChange = {
                        query = it
                        // Composition stays owned by the same native text field. Do not navigate,
                        // replace its DOM-equivalent node or interpret IME Escape/Enter as commands.
                        if (it.composition == null) {
                            committedQuery = it.text
                            selectedHit = -1
                        }
                    },
                    onKey = { event ->
                        if (query.composition != null || event.type != KeyEventType.KeyDown) {
                            false
                        } else {
                            when (event.key) {
                                Key.DirectionDown -> {
                                    selectedHit =
                                        (selectedHit + 1).coerceAtMost((hits.size - 1).coerceAtLeast(0))
                                    hits.isNotEmpty()
                                }
                                Key.DirectionUp -> {
                                    selectedHit = (selectedHit - 1).coerceAtLeast(0)
                                    hits.isNotEmpty()
                                }
                                Key.Enter -> {
                                    hits.getOrNull(selectedHit)?.let { navigate(it.route) }
                                    hits.isNotEmpty()
                                }
                                Key.Escape -> {
                                    if (query.text.isNotEmpty()) {
                                        clearSearch()
                                        true
                                    } else {
                                        false
                                    }
                                }
                                else -> false
                            }
                        }
                    },
                )
            }
            val detail: @Composable () -> Unit = {
                Box(Modifier.fillMaxSize().testTag("management.content")) {
                    // Keep the NavHost composed behind search so destination controllers and
                    // navigation event collection never disappear or lose an incoming route.
                    val obscureContent = committedQuery.isNotBlank() || (compact && compactNavigation)
                    Box(
                        Modifier
                            .fillMaxSize()
                            .then(if (obscureContent) Modifier.clearAndSetSemantics {} else Modifier)
                            .layout { measurable, constraints ->
                                val placeable = measurable.measure(constraints)
                                layout(
                                    placeable.width,
                                    placeable.height,
                                ) { if (!obscureContent) placeable.placeRelative(0, 0) }
                            },
                    ) {
                        CompositionLocalProvider(
                            LocalManagementPaneVisible provides (visible && !obscureContent),
                        ) { retainedContent() }
                    }
                    if (compact && compactNavigation && committedQuery.isBlank()) {
                        LazyColumn(
                            Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            item {
                                ManagementPageHeader(
                                    copywriter.getText("management_picker_title"),
                                    copywriter.getText("management_picker_subtitle"),
                                )
                                Spacer(Modifier.height(12.dp))
                            }
                            itemsIndexed(ManagementDestination.entries, key = { _, item -> item.id }) { _, item ->
                                ManagementCardRow(
                                    "compact.${item.id}",
                                    copywriter.getText(item.titleKey),
                                    "",
                                    icon = item.icon,
                                    trailingText = "›",
                                    onClick = { navigate(item.route()) },
                                    minimumHeight = 50,
                                )
                            }
                        }
                    }
                    if (committedQuery.isNotBlank()) {
                        LazyColumn(
                            Modifier.fillMaxSize().background(LocalManagementPalette.current.window).padding(32.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            item {
                                ManagementPageHeader(
                                    copywriter.getText("management_search_results"),
                                    copywriter.getText("management_search_count", hits.size),
                                )
                            }
                            if (hits.isEmpty()) {
                                item {
                                    Text(
                                        copywriter.getText("management_search_empty"),
                                        color = LocalManagementPalette.current.secondary,
                                    )
                                }
                            }
                            itemsIndexed(hits, key = { _, hit -> hit.id }) { index, hit ->
                                ManagementCardRow(
                                    "result.${hit.id}",
                                    hit.title,
                                    hit.subtitle,
                                    onClick = { navigate(hit.route) },
                                    modifier = Modifier.semantics { this.selected = index == selectedHit },
                                    selected =
                                        index == selectedHit,
                                )
                            }
                        }
                    }
                }
            }
            if (compact) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ManagementAction("management.compact-picker", copywriter.getText("management_pages")) {
                            compactNavigation =
                                !compactNavigation
                        }
                        Box(Modifier.weight(1f)) { search() }
                    }
                    Box(Modifier.weight(1f)) {
                        detail()
                    }
                }
            } else {
                Row(Modifier.fillMaxSize()) {
                    ManagementSidebar(selected, copywriter::getText, {
                        navigate(it.route())
                    }, Modifier.width(sidebarWidth), search = search)
                    Box(Modifier.width(1.dp).fillMaxHeight().background(LocalManagementPalette.current.border))
                    Box(Modifier.weight(1f)) { detail() }
                }
            }
        }
    }
}

@Composable
fun ManagementSidebar(
    selected: ManagementDestination,
    text: (String) -> String,
    onSelect: (ManagementDestination) -> Unit,
    modifier: Modifier = Modifier,
    showSearch: Boolean = true,
    search: @Composable () -> Unit = {},
) {
    val palette = LocalManagementPalette.current
    val large = LocalDensity.current.fontScale >= 1.3f
    val requesters = remember { ManagementDestination.entries.map { FocusRequester() } }
    LazyColumn(
        modifier.fillMaxHeight().background(palette.sidebar).testTag("management.sidebar"),
        contentPadding = PaddingValues(horizontal = 15.dp, vertical = if (large) 14.dp else 17.dp),
    ) {
        if (showSearch) {
            item {
                search()
                Spacer(Modifier.height(if (large) 14.dp else 16.dp))
            }
        }
        for (group in 0..2) {
            item {
                Text(
                    text(listOf("management_connections", "management_preferences", "management_more")[group]),
                    Modifier.padding(
                        start = 11.dp,
                        top =
                            if (group ==
                                0
                            ) {
                                0.dp
                            } else {
                                12.dp
                            },
                        bottom = if (large) 4.dp else 10.dp,
                    ),
                    color = palette.secondary,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
            }
            itemsIndexed(ManagementDestination.entries.filter { it.group == group }, key = {
                _,
                it,
                ->
                it.id
            }) { _, destination ->
                val index = destination.ordinal
                val isSelected = selected == destination
                var focused by remember { mutableStateOf(false) }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .testTag("nav.${destination.id}")
                        .focusRequester(requesters[index])
                        .onFocusChanged { focused = it.isFocused }
                        .onPreviewKeyEvent {
                            if (it.type == KeyEventType.KeyDown &&
                                (it.key == Key.DirectionDown || it.key == Key.DirectionUp)
                            ) {
                                requesters[
                                    (
                                        index +
                                            if (it.key ==
                                                Key.DirectionDown
                                            ) {
                                                1
                                            } else {
                                                -1
                                            }
                                    ).coerceIn(0, requesters.lastIndex),
                                ].requestFocus()
                                true
                            } else {
                                false
                            }
                        }.clip(RoundedCornerShape(8.dp))
                        .background(
                            if (isSelected) palette.selection else androidx.compose.ui.graphics.Color.Transparent,
                            RoundedCornerShape(8.dp),
                        ).border(
                            if (focused) 2.dp else 0.dp,
                            if (focused) palette.focus else androidx.compose.ui.graphics.Color.Transparent,
                            RoundedCornerShape(8.dp),
                        ).semantics { this.selected = isSelected }
                        .clickable(role = Role.Tab, onClick = { onSelect(destination) })
                        .heightIn(min = if (large) 44.dp else 40.dp)
                        .padding(horizontal = 12.dp, vertical = if (large) 6.5.dp else 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ManagementIcon(
                        destination.icon,
                        Modifier.size(18.dp),
                        if (isSelected &&
                            palette.isHighContrast
                        ) {
                            palette.onSelection
                        } else if (isSelected) {
                            palette.action
                        } else {
                            palette.secondary
                        },
                    )
                    Text(
                        text(destination.titleKey),
                        color =
                            if (isSelected &&
                                palette.isHighContrast
                            ) {
                                palette.onSelection
                            } else if (isSelected) {
                                palette.link
                            } else {
                                palette.text
                            },
                        fontSize = 13.sp,
                        lineHeight = if (large) 15.5.sp else 20.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ManagementSearchField(
    value: TextFieldValue,
    requester: FocusRequester,
    placeholder: String,
    onChange: (TextFieldValue) -> Unit,
    onKey: (KeyEvent) -> Boolean,
) {
    val palette = LocalManagementPalette.current
    var focused by remember { mutableStateOf(false) }
    val large = LocalDensity.current.fontScale >= 1.3f
    val inputLineHeight = with(LocalDensity.current) { 20.sp.toDp() }
    BasicTextField(
        value,
        onChange,
        singleLine = true,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("management.search")
                .focusRequester(requester)
                .onFocusChanged { focused = it.isFocused }
                .onPreviewKeyEvent(onKey)
                .semantics { contentDescription = placeholder }
                .background(palette.card, RoundedCornerShape(palette.controlRadius))
                .border(
                    if (focused) 2.dp else 1.dp,
                    if (focused) palette.focus else palette.controlBoundary,
                    RoundedCornerShape(palette.controlRadius),
                ).heightIn(min = if (large) 48.dp else 36.dp),
        visualTransformation = contrastSelectionTransformation(value.selection, LocalSystemContrast.current),
        textStyle = TextStyle(color = palette.text, fontSize = 13.sp, lineHeight = 20.sp),
        cursorBrush = SolidColor(palette.action),
        decorationBox = { inner ->
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ManagementIcon("search", Modifier.size(14.dp))
                // A single-line field can otherwise size itself from Latin font
                // metrics and clip the taller Windows CJK fallback glyphs.
                Box(Modifier.weight(1f).heightIn(min = inputLineHeight), propagateMinConstraints = true) {
                    if (value.text.isEmpty()) {
                        Text(
                            placeholder,
                            color = palette.secondary,
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                        )
                    }
                    inner()
                }
            }
        },
    )
}

internal fun managementSidebarWidth(
    target: String,
    largeText: Boolean,
): Int =
    (
        when (target) {
            "windows" -> 292
            "linux-generic" -> 258
            else -> 272
        }
    ) + if (largeText) 64 else 0
