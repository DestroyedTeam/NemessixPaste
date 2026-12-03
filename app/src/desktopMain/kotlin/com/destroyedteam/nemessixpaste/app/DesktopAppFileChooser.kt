package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.utils.GlobalCoroutineScope.ioCoroutineDispatcher
import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.vinceglb.filekit.FileKit
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.dialogs.openDirectoryPicker
import io.github.vinceglb.filekit.dialogs.openFilePicker
import io.github.vinceglb.filekit.dialogs.openFileSaver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okio.Path
import okio.Path.Companion.toOkioPath

class DesktopAppFileChooser(
    @Suppress("UNUSED_PARAMETER")
    desktopAppWindowManager: DesktopAppWindowManager,
) : AppFileChooser {

    private val logger = KotlinLogging.logger {}

    private val _showFileDialog: MutableStateFlow<Boolean> = MutableStateFlow(false)

    override val showFileDialog: StateFlow<Boolean> = _showFileDialog

    override fun openFileChooser(
        fileSelectionMode: FileSelectionMode,
        initPath: Path?,
        cancel: (() -> Unit)?,
        action: (Any) -> Unit,
    ) {
        _showFileDialog.value = true
        ioCoroutineDispatcher.launch {
            try {
                when (fileSelectionMode) {
                    FileSelectionMode.FILE_ONLY -> {
                        FileKit
                            .openFilePicker(
                                directory = initPath?.let { path -> PlatformFile(path.toFile()) },
                            )?.let { platformFile ->
                                action(platformFile.file.toOkioPath(true))
                            } ?: run {
                            cancel?.let { cancelAction -> cancelAction() }
                        }
                    }
                    FileSelectionMode.DIRECTORY_ONLY -> {
                        FileKit
                            .openDirectoryPicker(
                                directory = initPath?.let { path -> PlatformFile(path.toFile()) },
                            )?.let { platformFile ->
                                action(platformFile.file.toOkioPath(true))
                            } ?: run {
                            cancel?.let { cancelAction -> cancelAction() }
                        }
                    }
                }
            } catch (e: Exception) {
                logger.error(e) { "Exception when open file chooser dialog" }
                cancel?.let { cancelAction -> cancelAction() }
            } finally {
                _showFileDialog.value = false
            }
        }
    }

    override fun openFileSaver(
        suggestedName: String,
        defaultExtension: String?,
        initPath: Path?,
        cancel: (() -> Unit)?,
        action: (Path) -> Unit,
    ) {
        _showFileDialog.value = true
        ioCoroutineDispatcher.launch {
            try {
                val chosen =
                    FileKit.openFileSaver(
                        suggestedName = suggestedName,
                        defaultExtension = defaultExtension?.trimStart('.')?.ifBlank { null },
                        directory = initPath?.let { path -> PlatformFile(path.toFile()) },
                    )
                if (chosen != null) {
                    action(chosen.file.toOkioPath(true))
                } else {
                    cancel?.invoke()
                }
            } catch (e: Exception) {
                logger.error(e) { "Exception when open file saver dialog" }
                cancel?.invoke()
            } finally {
                _showFileDialog.value = false
            }
        }
    }

    override fun openFileChooserToExport(
        initPath: Path?,
        cancel: (() -> Unit)?,
        action: (Any) -> Unit,
    ) {
        openFileChooser(
            fileSelectionMode = FileSelectionMode.DIRECTORY_ONLY,
            initPath,
            cancel,
            action,
        )
    }

    override fun openFileChooserToImport(
        initPath: Path?,
        cancel: (() -> Unit)?,
        action: (Any) -> Unit,
    ) {
        openFileChooser(
            fileSelectionMode = FileSelectionMode.FILE_ONLY,
            initPath,
            cancel,
            action,
        )
    }
}
