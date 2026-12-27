// Modified for TG-Cloud, a fork of TeleDrive.
package com.drdisagree.teledrive.presentation.platform

import androidx.compose.runtime.staticCompositionLocalOf

interface PlatformCapabilities {

    val supportsAutoBackup: Boolean

    val supportsBackupConditions: Boolean

    val supportsNotificationSettings: Boolean

    val detectsMeteredNetworks: Boolean

    /** Whether a file manager on this computer can list the drive. */
    val showsDriveInFileManager: Boolean get() = false

    val supportsBackgroundPlayback: Boolean

    val supportsStartWithComputer: Boolean

    val requiresPermissions: Boolean

    val supportsPullToRefresh: Boolean

    val supportsAppLock: Boolean

    val supportsScreenCaptureBlocking: Boolean

    val supportsDynamicColor: Boolean

    val usesPointerSelection: Boolean

    val usesRemoteControl: Boolean

    val supportsFolderPages: Boolean get() = false
}

val LocalPlatformCapabilities = staticCompositionLocalOf<PlatformCapabilities> {
    error("PlatformCapabilities is not provided")
}
