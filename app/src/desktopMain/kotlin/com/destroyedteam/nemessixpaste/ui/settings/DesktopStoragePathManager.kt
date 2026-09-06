package com.destroyedteam.nemessixpaste.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Archive
import com.destroyedteam.nemessixpaste.app.AppFileChooser
import com.destroyedteam.nemessixpaste.app.FileSelectionMode
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.notification.MessageType
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.path.DesktopMigration
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.base.IconData
import com.destroyedteam.nemessixpaste.ui.base.SectionHeader
import com.destroyedteam.nemessixpaste.ui.settings.SettingsDivider
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.giant
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.small2XRoundedCornerShape
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxxxLarge
import okio.Path
import org.koin.compose.koinInject

class DesktopStoragePathManager : StoragePathManager {
    @Composable
    override fun StoragePathHeader() {
        SectionHeader("storage_directory", topPadding = medium)
    }

    @Composable
    override fun StoragePathContentView() {
        val appFileChooser = koinInject<AppFileChooser>()
        val configManager = koinInject<CommonConfigManager>()
        val copywriter = koinInject<GlobalCopywriter>()
        val desktopMigration = koinInject<DesktopMigration>()
        val notificationManager = koinInject<NotificationManager>()
        val userDataPathProvider = koinInject<UserDataPathProvider>()
        val themeExt = LocalThemeExtState.current

        val config by configManager.config.collectAsState()

        var migrationPath by remember { mutableStateOf<Path?>(null) }

        var showMigrateStorageDialog by remember { mutableStateOf(false) }

        var useDefaultStoragePath by remember { mutableStateOf(config.useDefaultStoragePath) }

        val currentStoragePath by remember(config) {
            mutableStateOf(
                userDataPathProvider.getUserDataPath(),
            )
        }

        if (showMigrateStorageDialog) {
            migrationPath?.let {
                MigrationStorageDialog(it) {
                    showMigrateStorageDialog = false
                }
            }
        }

        SettingSectionCard(
            modifier =
                Modifier
                    .settingsFocusTarget("settings.row.storage_directory")
                    .focusable(),
        ) {
            if (useDefaultStoragePath) {
                SettingListSwitchItem(
                    title = "use_default_storage_path",
                    icon = IconData(MaterialSymbols.Rounded.Archive, themeExt.amberIconColor),
                    checked = useDefaultStoragePath,
                ) {
                    useDefaultStoragePath = !useDefaultStoragePath
                }
                SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
            }
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = giant)
                        .padding(horizontal = medium),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight()
                            .clip(small2XRoundedCornerShape)
                            .clickable {
                                val action: (Path) -> Unit = { path ->
                                    migrationPath = path
                                    showMigrateStorageDialog = true
                                }
                                val errorAction: (String) -> Unit = { message ->
                                    notificationManager.sendNotification(
                                        title = { it.getText(message) },
                                        messageType = MessageType.Error,
                                        duration = null,
                                    )
                                }
                                appFileChooser.openFileChooser(
                                    FileSelectionMode.DIRECTORY_ONLY,
                                    currentStoragePath,
                                ) { path ->

                                    desktopMigration.checkMigrationPath(path as Path)?.let { errorMessage ->
                                        errorAction(errorMessage)
                                    } ?: run {
                                        action(path)
                                    }
                                }
                            },
                    value = currentStoragePath.toString(),
                    onValueChange = {},
                    enabled = useDefaultStoragePath,
                    readOnly = useDefaultStoragePath,
                    textStyle =
                        MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.primary,
                        ),
                    singleLine = false,
                    minLines = 1,
                    maxLines = 5,
                    shape = MaterialTheme.shapes.medium,
                )
            }
        }
    }
}
