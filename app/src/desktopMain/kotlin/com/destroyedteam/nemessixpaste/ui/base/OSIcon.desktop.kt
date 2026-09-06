package com.destroyedteam.nemessixpaste.ui.base

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.Painter
import com.destroyedteam.nemessixpaste.app.generated.resources.Res
import com.destroyedteam.nemessixpaste.app.generated.resources.android
import com.destroyedteam.nemessixpaste.app.generated.resources.chrome_extension
import com.destroyedteam.nemessixpaste.app.generated.resources.harmony
import com.destroyedteam.nemessixpaste.app.generated.resources.ipad
import com.destroyedteam.nemessixpaste.app.generated.resources.iphone
import com.destroyedteam.nemessixpaste.app.generated.resources.linux
import com.destroyedteam.nemessixpaste.app.generated.resources.macos
import com.destroyedteam.nemessixpaste.app.generated.resources.windows
import org.jetbrains.compose.resources.painterResource

@Composable
actual fun android(): Painter = painterResource(Res.drawable.android)

@Composable
actual fun harmony(): Painter = painterResource(Res.drawable.harmony)

@Composable
actual fun ipad(): Painter = painterResource(Res.drawable.ipad)

@Composable
actual fun iphone(): Painter = painterResource(Res.drawable.iphone)

@Composable
actual fun linux(): Painter = painterResource(Res.drawable.linux)

@Composable
actual fun macos(): Painter = painterResource(Res.drawable.macos)

@Composable
actual fun windows(): Painter = painterResource(Res.drawable.windows)

@Composable
actual fun chromeExtension(): Painter = painterResource(Res.drawable.chrome_extension)
