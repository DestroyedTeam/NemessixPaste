package com.destroyedteam.nemessixpaste.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.fontawesome.FontAwesome
import com.composables.icons.fontawesome.brands.Github
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Auto_awesome
import com.composables.icons.materialsymbols.rounded.Favorite
import com.composables.icons.materialsymbols.rounded.Feedback
import com.composables.icons.materialsymbols.rounded.Language
import com.composables.icons.materialsymbols.rounded.Mail
import com.composables.icons.materialsymbols.rounded.School
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.AppName
import com.destroyedteam.nemessixpaste.app.AppUrls
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.ui.base.IconData
import com.destroyedteam.nemessixpaste.ui.base.NemessixPasteLogoView
import com.destroyedteam.nemessixpaste.ui.base.UISupport
import com.destroyedteam.nemessixpaste.ui.settings.SettingListItem
import com.destroyedteam.nemessixpaste.ui.settings.SettingSectionCard
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.giant
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.small
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxLarge
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxxxLarge
import com.destroyedteam.nemessixpaste.utils.DesktopResourceUtils
import org.koin.compose.koinInject

private const val GITHUB_URL = "https://github.com/DestroyedTeam/NemessixPaste"

@Composable
fun AboutContentView() {
    val appInfo = koinInject<AppInfo>()
    val appUrls = koinInject<AppUrls>()
    val uiSupport = koinInject<UISupport>()
    val configManager = koinInject<DesktopConfigManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val navigationManager = koinInject<NavigationManager>()
    val themeExt = LocalThemeExtState.current

    val config by configManager.config.collectAsState()
    var showLegalNotices by remember { mutableStateOf(false) }

    if (showLegalNotices) {
        val notices =
            remember {
                DesktopResourceUtils.readResourceBytes("legal/UPSTREAM_NOTICES.md").decodeToString() +
                    "\n\n" + DesktopResourceUtils.readResourceBytes("legal/LICENSE.txt").decodeToString()
            }
        AlertDialog(
            onDismissRequest = { showLegalNotices = false },
            title = { Text("License & source notices") },
            text = {
                Text(
                    text = notices,
                    modifier = Modifier.height(360.dp).verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                TextButton(onClick = { showLegalNotices = false }) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { uiSupport.openUrlInBrowser(GITHUB_URL) }) { Text("Source") }
            },
        )
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Brand Section
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            NemessixPasteLogoView(
                size = giant,
                color = MaterialTheme.colorScheme.primary,
                enableDebugToggle = true,
            )

            Spacer(modifier = Modifier.height(medium))

            Text(
                text =
                    if (!config.enableDebugMode) {
                        AppName
                    } else {
                        "$AppName [Debug]"
                    },
                style =
                    MaterialTheme.typography.headlineMedium.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
            )

            Text(
                modifier = Modifier.padding(top = tiny),
                text = "Version ${appInfo.displayVersion()}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // Social Links
            Row(
                modifier = Modifier.padding(top = medium),
                horizontalArrangement = Arrangement.spacedBy(medium),
            ) {
                SocialLinkButton(
                    icon = FontAwesome.Brands.Github,
                    onClick = { uiSupport.openUrlInBrowser(GITHUB_URL) },
                )
                SocialLinkButton(
                    icon = MaterialSymbols.Rounded.Language,
                    onClick = { uiSupport.openNemessixPasteWebInBrowser() },
                )
            }
        }

        // Resources Section
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(small),
        ) {
            Text(
                text = copywriter.getText("resources"),
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SettingSectionCard {
                SettingListItem(
                    title = "official_website",
                    subtitle = "official_website_desc",
                    icon = IconData(MaterialSymbols.Rounded.Language, themeExt.blueIconColor),
                ) {
                    uiSupport.openNemessixPasteWebInBrowser()
                }
                HorizontalDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListItem(
                    title = "newbie_tutorial",
                    subtitle = "newbie_tutorial_desc",
                    icon = IconData(MaterialSymbols.Rounded.School, themeExt.greenIconColor),
                ) {
                    uiSupport.openNemessixPasteWebInBrowser("tutorial/pasteboard")
                }
                HorizontalDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListItem(
                    title = "change_log",
                    subtitle = "change_log_desc",
                    icon = IconData(MaterialSymbols.Rounded.Auto_awesome, themeExt.purpleIconColor),
                ) {
                    navigationManager.navigateAndClearStack(ChangeLog)
                }
            }
        }

        Spacer(modifier = Modifier.height(xxLarge))

        // Support Section
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(small),
        ) {
            Text(
                text = copywriter.getText("support"),
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SettingSectionCard {
                SettingListItem(
                    title = "feedback",
                    subtitle = "feedback_desc",
                    icon = IconData(MaterialSymbols.Rounded.Feedback, themeExt.amberIconColor),
                ) {
                    uiSupport.openUrlInBrowser(appUrls.issueTrackerUrl)
                }
                HorizontalDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListItem(
                    title = "contact_us",
                    subtitle = "contact_us_desc",
                    icon = IconData(MaterialSymbols.Rounded.Mail, themeExt.cyanIconColor),
                ) {
                    uiSupport.openEmailClient(appUrls.supportEmail)
                }
            }
        }

        // Footer
        Column(
            modifier = Modifier.padding(vertical = medium),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(tiny),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Made with",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Icon(
                    imageVector = MaterialSymbols.Rounded.Favorite,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = Color(0xFFEF4444),
                )
                Text(
                    text = "by DestroyedTeam",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = "Based on CrossPaste · AGPL-3.0 · \u00A9 2024 Compile Future",
                style =
                    MaterialTheme.typography.labelSmall.copy(
                        letterSpacing = 0.5.sp,
                    ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = { showLegalNotices = true }) {
                Text("License & source notices")
            }
        }
    }
}

@Composable
private fun SocialLinkButton(
    icon: ImageVector,
    onClick: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
