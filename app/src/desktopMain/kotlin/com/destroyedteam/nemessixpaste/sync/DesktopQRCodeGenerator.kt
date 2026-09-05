package com.destroyedteam.nemessixpaste.sync

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.EndpointInfoFactory
import com.destroyedteam.nemessixpaste.image.DesktopQRCodeImage
import com.destroyedteam.nemessixpaste.image.PlatformImage
import com.destroyedteam.nemessixpaste.net.NetworkInterfaceService

class DesktopQRCodeGenerator(
    appInfo: AppInfo,
    endpointInfoFactory: EndpointInfoFactory,
    networkInterfaceService: NetworkInterfaceService,
) : QRCodeGenerator(appInfo, endpointInfoFactory, networkInterfaceService) {

    override suspend fun generateQRCode(token: CharArray): PlatformImage =
        DesktopQRCodeImage(
            data = buildQRCode(token).encodeToByteArray(),
        )
}
