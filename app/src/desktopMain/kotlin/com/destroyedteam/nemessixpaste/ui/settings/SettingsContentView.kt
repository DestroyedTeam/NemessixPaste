package com.destroyedteam.nemessixpaste.ui.settings

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Chevron_right
import com.composables.icons.materialsymbols.rounded.Close
import com.composables.icons.materialsymbols.rounded.Content_paste
import com.composables.icons.materialsymbols.rounded.Extension
import com.composables.icons.materialsymbols.rounded.Info
import com.composables.icons.materialsymbols.rounded.Keyboard
import com.composables.icons.materialsymbols.rounded.Palette
import com.composables.icons.materialsymbols.rounded.Search
import com.composables.icons.materialsymbols.rounded.Settings
import com.composables.icons.materialsymbols.rounded.Shield
import com.composables.icons.materialsymbols.rounded.Wifi
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.ui.LocalMainWindowInfoState
import com.destroyedteam.nemessixpaste.ui.LocalSmallSettingItemState
import com.destroyedteam.nemessixpaste.ui.management.ManagementSettingsPage
import com.destroyedteam.nemessixpaste.ui.theme.DesktopReducedMotionDetector
import org.koin.compose.koinInject

private val SettingsRegularBreakpoint = 820.dp
private val SettingsWideBreakpoint = 1280.dp
private val SettingsDetailMaximumWidth = 820.dp

/** Titlebar-external, searchable split workspace used by the dedicated Settings window route. */
@Composable
fun SettingsContentView(initialCategory: SettingsCategory = SettingsCategory.CLIPBOARD) {
    val copywriter = koinInject<GlobalCopywriter>()
    val configManager = koinInject<DesktopConfigManager>()
    val platform = koinInject<Platform>()
    val reducedMotionDetector = koinInject<DesktopReducedMotionDetector>()
    val config by configManager.config.collectAsState()
    val reducedMotion by reducedMotionDetector.reducedMotion.collectAsState()
    val target = remember(platform) { platform.settingsTargetName() }
    val presentationIdentity =
        SettingsPresentationIdentity(
            directedCategory = initialCategory,
            presentationId = LocalMainWindowInfoState.current.presentationId,
        )

    var selectedCategoryId by remember(presentationIdentity) {
        mutableStateOf(initialCategory.stableId)
    }
    var searchQuery by remember(presentationIdentity) { mutableStateOf("") }
    var selectedSearchResult by remember(presentationIdentity) { mutableIntStateOf(0) }
    var compactNavigatorVisible by remember(presentationIdentity) { mutableStateOf(false) }
    var focusGeneration by remember(presentationIdentity) { mutableLongStateOf(0L) }
    var focusTarget by remember(presentationIdentity) { mutableStateOf<String?>(null) }

    val selectedCategory =
        SettingsCategory.entries.firstOrNull { it.stableId == selectedCategoryId }
            ?: initialCategory
    val availability =
        remember(
            platform,
            config.enableExpirationCleanup,
            config.enableThresholdCleanup,
        ) {
            SettingsRuntimeAvailability(
                isMacos = platform.isMacos(),
                isWindows = platform.isWindows(),
                expirationCleanupEnabled = config.enableExpirationCleanup,
                thresholdCleanupEnabled = config.enableThresholdCleanup,
            )
        }
    val searchResults =
        remember(searchQuery, copywriter.language(), availability) {
            SettingsRegistry.search(searchQuery, availability, copywriter::getText)
        }
    val searchFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        reducedMotionDetector.refresh()
        searchFocusRequester.requestFocus()
    }

    LaunchedEffect(searchQuery, searchResults.size) {
        selectedSearchResult = selectedSearchResult.coerceIn(0, (searchResults.size - 1).coerceAtLeast(0))
    }

    fun selectCategory(category: SettingsCategory) {
        selectedCategoryId = category.stableId
        searchQuery = ""
        selectedSearchResult = 0
        compactNavigatorVisible = false
        focusTarget = null
    }

    fun activateSearchResult(result: SettingsSearchResult) {
        selectedCategoryId = result.entry.category.stableId
        searchQuery = ""
        selectedSearchResult = 0
        compactNavigatorVisible = false
        focusGeneration += 1
        focusTarget = result.entry.focusTarget
    }

    CompositionLocalProvider(
        LocalSmallSettingItemState provides true,
        LocalSettingsFocusRequest provides
            focusTarget?.let {
                SettingsFocusRequest(
                    categoryId = selectedCategory.stableId,
                    targetId = it,
                    generation = focusGeneration,
                    contentItemIndex =
                        SettingsRegistry.entries
                            .first { entry -> entry.focusTarget == it && entry.category == selectedCategory }
                            .contentItemIndex,
                )
            },
    ) {
        BoxWithConstraints(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surface)
                    .testTag("nemessix.settings.window.$target")
                    .semantics { contentDescription = copywriter.getText("settings") },
        ) {
            val compact = maxWidth < SettingsRegularBreakpoint
            val fontScale = LocalDensity.current.fontScale
            val sidebarWidth =
                when {
                    fontScale >= 1.3f -> 340.dp
                    maxWidth >= SettingsWideBreakpoint -> 288.dp
                    else -> 272.dp
                }

            if (compact) {
                CompactSettingsWorkspace(
                    target = target,
                    category = selectedCategory,
                    searchQuery = searchQuery,
                    searchResults = searchResults,
                    selectedSearchResult = selectedSearchResult,
                    navigatorVisible = compactNavigatorVisible,
                    searchFocusRequester = searchFocusRequester,
                    reducedMotion = reducedMotion,
                    onSearchQueryChange = { searchQuery = it },
                    onSelectedSearchResultChange = { selectedSearchResult = it },
                    onNavigatorVisibilityChange = { compactNavigatorVisible = it },
                    onCategorySelected = ::selectCategory,
                    onResultActivated = ::activateSearchResult,
                )
            } else {
                Row(modifier = Modifier.fillMaxSize()) {
                    SettingsSidebar(
                        modifier = Modifier.width(sidebarWidth).fillMaxHeight(),
                        target = target,
                        selectedCategory = selectedCategory,
                        searchQuery = searchQuery,
                        searchResults = searchResults,
                        selectedSearchResult = selectedSearchResult,
                        searchFocusRequester = searchFocusRequester,
                        onSearchQueryChange = { searchQuery = it },
                        onSelectedSearchResultChange = { selectedSearchResult = it },
                        onCategorySelected = ::selectCategory,
                        onResultActivated = ::activateSearchResult,
                    )
                    Box(
                        modifier =
                            Modifier
                                .fillMaxHeight()
                                .width(1.dp)
                                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                    )
                    SettingsDetailOwner(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        target = target,
                        category = selectedCategory,
                        searchQuery = searchQuery,
                        searchResults = searchResults,
                        selectedSearchResult = selectedSearchResult,
                        reducedMotion = reducedMotion,
                        onResultActivated = ::activateSearchResult,
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactSettingsWorkspace(
    target: String,
    category: SettingsCategory,
    searchQuery: String,
    searchResults: List<SettingsSearchResult>,
    selectedSearchResult: Int,
    navigatorVisible: Boolean,
    searchFocusRequester: FocusRequester,
    reducedMotion: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onSelectedSearchResultChange: (Int) -> Unit,
    onNavigatorVisibilityChange: (Boolean) -> Unit,
    onCategorySelected: (SettingsCategory) -> Unit,
    onResultActivated: (SettingsSearchResult) -> Unit,
) {
    val copywriter = koinInject<GlobalCopywriter>()

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier.heightIn(min = 44.dp),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                onClick = { onNavigatorVisibilityChange(!navigatorVisible) },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(category.icon(), contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(
                        text = copywriter.getText(category.titleKey),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Icon(
                        MaterialSymbols.Rounded.Chevron_right,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            SettingsSearchField(
                modifier = Modifier.weight(1f),
                target = target,
                query = searchQuery,
                results = searchResults,
                selectedResult = selectedSearchResult,
                focusRequester = searchFocusRequester,
                onQueryChange = onSearchQueryChange,
                onSelectedResultChange = onSelectedSearchResultChange,
                onResultActivated = onResultActivated,
            )
        }

        if (navigatorVisible) {
            CompactNavigationSheet(
                target = target,
                selectedCategory = category,
                onDismiss = { onNavigatorVisibilityChange(false) },
                onCategorySelected = onCategorySelected,
            )
        }

        SettingsDetailOwner(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            target = target,
            category = category,
            searchQuery = searchQuery,
            searchResults = searchResults,
            selectedSearchResult = selectedSearchResult,
            reducedMotion = reducedMotion,
            onResultActivated = onResultActivated,
        )
    }
}

@Composable
private fun SettingsSidebar(
    modifier: Modifier,
    target: String,
    selectedCategory: SettingsCategory,
    searchQuery: String,
    searchResults: List<SettingsSearchResult>,
    selectedSearchResult: Int,
    searchFocusRequester: FocusRequester,
    onSearchQueryChange: (String) -> Unit,
    onSelectedSearchResultChange: (Int) -> Unit,
    onCategorySelected: (SettingsCategory) -> Unit,
    onResultActivated: (SettingsSearchResult) -> Unit,
) {
    Column(
        modifier =
            modifier
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(horizontal = 14.dp, vertical = 16.dp)
                .testTag("nemessix.settings.navigator.$target"),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SettingsSearchField(
            modifier = Modifier.fillMaxWidth(),
            target = target,
            query = searchQuery,
            results = searchResults,
            selectedResult = selectedSearchResult,
            focusRequester = searchFocusRequester,
            onQueryChange = onSearchQueryChange,
            onSelectedResultChange = onSelectedSearchResultChange,
            onResultActivated = onResultActivated,
        )
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(SettingsCategory.entries, key = SettingsCategory::stableId) { category ->
                SettingsCategoryItem(
                    target = target,
                    category = category,
                    selected = category == selectedCategory && searchQuery.isBlank(),
                    onClick = { onCategorySelected(category) },
                )
            }
        }
    }
}

@Composable
private fun CompactNavigationSheet(
    target: String,
    selectedCategory: SettingsCategory,
    onDismiss: () -> Unit,
    onCategorySelected: (SettingsCategory) -> Unit,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp)
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .testTag("nemessix.settings.navigator.$target"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 8.dp,
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = copywriter.getText("settings_categories"),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Close,
                        contentDescription = copywriter.getText("close"),
                    )
                }
            }
            LazyColumn(modifier = Modifier.fillMaxWidth()) {
                items(SettingsCategory.entries, key = SettingsCategory::stableId) { category ->
                    SettingsCategoryItem(
                        target = target,
                        category = category,
                        selected = category == selectedCategory,
                        onClick = { onCategorySelected(category) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsCategoryItem(
    target: String,
    category: SettingsCategory,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val containerColor =
        if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.13f)
        } else {
            Color.Transparent
        }
    val contentColor =
        if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .background(containerColor, MaterialTheme.shapes.medium)
                .clickable(role = Role.Tab, onClick = onClick)
                .padding(horizontal = 11.dp, vertical = 10.dp)
                .testTag("nemessix.settings.category.${category.stableId}.$target")
                .semantics { this.selected = selected },
        horizontalArrangement = Arrangement.spacedBy(11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = category.icon(),
            contentDescription = null,
            tint = if (selected) MaterialTheme.colorScheme.primary else contentColor,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = copywriter.getText(category.titleKey),
            modifier = Modifier.weight(1f),
            color = contentColor,
            maxLines = 2,
            style =
                MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                ),
        )
    }
}

@Composable
private fun SettingsSearchField(
    modifier: Modifier,
    target: String,
    query: String,
    results: List<SettingsSearchResult>,
    selectedResult: Int,
    focusRequester: FocusRequester,
    onQueryChange: (String) -> Unit,
    onSelectedResultChange: (Int) -> Unit,
    onResultActivated: (SettingsSearchResult) -> Unit,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    OutlinedTextField(
        modifier =
            modifier
                .focusRequester(focusRequester)
                .testTag("nemessix.settings.search.$target")
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.DirectionDown -> {
                            if (results.isNotEmpty()) {
                                onSelectedResultChange((selectedResult + 1).coerceAtMost(results.lastIndex))
                                true
                            } else {
                                false
                            }
                        }
                        Key.DirectionUp -> {
                            if (results.isNotEmpty()) {
                                onSelectedResultChange((selectedResult - 1).coerceAtLeast(0))
                                true
                            } else {
                                false
                            }
                        }
                        Key.Enter -> {
                            results.getOrNull(selectedResult)?.let(onResultActivated) != null
                        }
                        Key.Escape -> {
                            if (query.isNotBlank()) {
                                onQueryChange("")
                                true
                            } else {
                                false
                            }
                        }
                        else -> false
                    }
                },
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
        textStyle = MaterialTheme.typography.bodyMedium,
        placeholder = {
            Text(
                text = copywriter.getText("settings_search_placeholder"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingIcon = {
            Icon(
                imageVector = MaterialSymbols.Rounded.Search,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        },
        trailingIcon =
            if (query.isBlank()) {
                null
            } else {
                {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Close,
                            contentDescription = copywriter.getText("clear_search"),
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            },
    )
}

@Composable
private fun SettingsDetailOwner(
    modifier: Modifier,
    target: String,
    category: SettingsCategory,
    searchQuery: String,
    searchResults: List<SettingsSearchResult>,
    selectedSearchResult: Int,
    reducedMotion: Boolean,
    onResultActivated: (SettingsSearchResult) -> Unit,
) {
    BoxWithConstraints(
        modifier =
            modifier
                .background(MaterialTheme.colorScheme.surface)
                .testTag("nemessix.settings.detail.$target"),
        contentAlignment = Alignment.TopStart,
    ) {
        val contentWidth = minOf(maxWidth, SettingsDetailMaximumWidth)
        Crossfade(
            targetState = if (searchQuery.isBlank()) category.stableId else "search",
            modifier = Modifier.width(contentWidth).fillMaxHeight(),
            animationSpec = tween(if (reducedMotion) 0 else 140),
            label = "settings-detail",
        ) {
            if (searchQuery.isNotBlank()) {
                SettingsSearchResults(
                    target = target,
                    query = searchQuery,
                    results = searchResults,
                    selectedResult = selectedSearchResult,
                    onResultActivated = onResultActivated,
                )
            } else {
                SettingsCategoryDetail(target = target, category = category)
            }
        }
    }
}

@Composable
private fun SettingsSearchResults(
    target: String,
    query: String,
    results: List<SettingsSearchResult>,
    selectedResult: Int,
    onResultActivated: (SettingsSearchResult) -> Unit,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = copywriter.getText("settings_search_results_title"),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = copywriter.getText("settings_search_result_count", results.size, query),
                    modifier =
                        Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        if (results.isEmpty()) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Text(
                        text = copywriter.getText("settings_no_results"),
                        modifier = Modifier.padding(20.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        } else {
            item {
                SettingSectionCard(
                    modifier = Modifier.testTag("nemessix.settings.group.search.$target"),
                ) {
                    results.forEachIndexed { index, result ->
                        SettingsSearchResultRow(
                            target = target,
                            result = result,
                            selected = index == selectedResult,
                            onClick = { onResultActivated(result) },
                        )
                        if (index != results.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSearchResultRow(
    target: String,
    result: SettingsSearchResult,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 58.dp)
                .background(
                    color =
                        if (selected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                        } else {
                            Color.Transparent
                        },
                ).clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .testTag("nemessix.settings.result.${result.entry.stableId}.$target")
                .semantics { this.selected = selected },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = result.title,
                maxLines = 2,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = result.categoryTitle + if (result.subtitle.isBlank()) "" else " › ${result.subtitle}",
                maxLines = 3,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Icon(MaterialSymbols.Rounded.Chevron_right, contentDescription = null, modifier = Modifier.size(18.dp))
    }
}

@Composable
internal fun SettingsCategoryDetail(
    target: String,
    category: SettingsCategory,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val focusRequest = LocalSettingsFocusRequest.current
    val listState = rememberLazyListState()
    var readyGeneration by remember(category) { mutableStateOf<Long?>(null) }

    LaunchedEffect(
        category,
        focusRequest?.generation,
        focusRequest?.contentItemIndex,
    ) {
        if (focusRequest?.categoryId == category.stableId) {
            listState.scrollToItem(focusRequest.contentItemIndex)
            readyGeneration = focusRequest.generation
        }
    }

    CompositionLocalProvider(
        LocalSettingsLazyListState provides listState,
        LocalSettingsFocusReadyGeneration provides readyGeneration,
    ) {
        ManagementSettingsPage(
            controlSurface = category.stableId,
            title =
                copywriter.getText(
                    if (category ==
                        SettingsCategory.ABOUT_UPDATE
                    ) {
                        "management_about"
                    } else {
                        category.titleKey
                    },
                ),
            subtitle =
                copywriter.getText(
                    when (category) {
                        SettingsCategory.INTEGRATIONS -> "management_integrations_description"
                        SettingsCategory.PRIVACY_STORAGE -> "management_storage_description"
                        SettingsCategory.ABOUT_UPDATE -> "management_about_description"
                        else -> "management_settings_description"
                    },
                ),
            group =
                if (category == SettingsCategory.ABOUT_UPDATE) {
                    "NemessixPaste"
                } else {
                    copywriter.getText(
                        when (category) {
                            SettingsCategory.INTEGRATIONS -> "management_tools_group"
                            SettingsCategory.PRIVACY_STORAGE -> "management_storage_group"
                            else -> "management_preferences"
                        },
                    )
                },
            groupId =
                when (category) {
                    SettingsCategory.INTEGRATIONS -> "group.06f694be5a"
                    SettingsCategory.PRIVACY_STORAGE -> "group.1680b1b4c5"
                    SettingsCategory.ABOUT_UPDATE -> "group.c9bd11296f"
                    else -> "group.57907a69fc"
                },
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                when (category) {
                    SettingsCategory.GENERAL -> GeneralSettingsPane(target)
                    SettingsCategory.APPEARANCE -> AppearanceSettingsContentView(Modifier.fillMaxSize())
                    SettingsCategory.CLIPBOARD -> ClipboardSettingsPane(target)
                    SettingsCategory.KEYBOARD_ACCESSIBILITY ->
                        ShortcutKeysContentView(
                            modifier = Modifier.fillMaxSize(),
                            showPermissionPrompt = false,
                        )
                    SettingsCategory.SYNC_NETWORK -> SyncNetworkSettingsPane(target)
                    SettingsCategory.PRIVACY_STORAGE -> PrivacyStorageSettingsPane(target)
                    SettingsCategory.INTEGRATIONS -> IntegrationsSettingsPane(target)
                    SettingsCategory.ABOUT_UPDATE -> AboutUpdateSettingsPane(target)
                }
            }
        }
    }
}

private fun SettingsCategory.icon(): ImageVector =
    when (this) {
        SettingsCategory.GENERAL -> MaterialSymbols.Rounded.Settings
        SettingsCategory.APPEARANCE -> MaterialSymbols.Rounded.Palette
        SettingsCategory.CLIPBOARD -> MaterialSymbols.Rounded.Content_paste
        SettingsCategory.KEYBOARD_ACCESSIBILITY -> MaterialSymbols.Rounded.Keyboard
        SettingsCategory.SYNC_NETWORK -> MaterialSymbols.Rounded.Wifi
        SettingsCategory.PRIVACY_STORAGE -> MaterialSymbols.Rounded.Shield
        SettingsCategory.INTEGRATIONS -> MaterialSymbols.Rounded.Extension
        SettingsCategory.ABOUT_UPDATE -> MaterialSymbols.Rounded.Info
    }

private fun Platform.settingsTargetName(): String =
    when {
        isMacos() -> "macos"
        isWindows() -> "windows"
        else -> "linux-generic"
    }
