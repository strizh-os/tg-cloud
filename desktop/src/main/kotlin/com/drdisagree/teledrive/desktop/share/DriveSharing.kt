package com.drdisagree.teledrive.desktop.share

import com.drdisagree.teledrive.core.common.SafeLog
import com.drdisagree.teledrive.core.dav.DavServer
import com.drdisagree.teledrive.core.dav.DriveDavEdits
import com.drdisagree.teledrive.core.dav.DriveDavTree
import com.drdisagree.teledrive.core.files.AppStoragePaths
import com.drdisagree.teledrive.domain.repository.ChannelRepository
import com.drdisagree.teledrive.domain.repository.SettingsRepository
import java.io.File
import java.security.SecureRandom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

/** Keeps the drives visible in RustyFiles while the setting is on. */
class DriveSharing(
    private val tree: DriveDavTree,
    private val edits: DriveDavEdits,
    private val channels: ChannelRepository,
    private val settings: SettingsRepository,
    private val storagePaths: AppStoragePaths
) {

    private var server: DavServer? = null
    private var port = 0
    private var token = ""

    fun start(scope: CoroutineScope) {
        val on = settings.preferences.map { it.onboardingComplete && it.showInFileManager }
        val drives = channels.observeChannels().map { all -> all.map { it.displayName to it.chatId } }

        combine(on, drives) { shown, list -> list.takeIf { shown } }
            .distinctUntilChanged()
            .onEach { list ->
                runCatching { if (list != null) show(list) else close() }
                    .onFailure { SafeLog.d(TAG, "sharing failed: ${it::class.simpleName}") }
            }
            .launchIn(scope)
    }

    private fun show(drives: List<Pair<String, Long>>) {
        if (server == null) open()
        rcloneConfig(configs())?.let { config ->
            RcloneAccounts(config)
                .set(drives.map { (title, id) -> title to "http://127.0.0.1:$port/$id/" }, token)
        }
    }

    private fun open() {
        val saved = File(storagePaths.filesDir, "file-manager-port")
        token = ByteArray(TOKEN_BYTES).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }
        val started = DavServer(tree, token, edits)
        port = started.start(runCatching { saved.readText().trim().toInt() }.getOrDefault(0))
        server = started
        saved.writeText("$port")
    }

    private fun close() {
        server?.stop()
        server = null
        configs().forEach { RcloneAccounts(it).remove() }
    }

    private fun configs(): List<File> = listOf("APPDATA", "LOCALAPPDATA")
        .mapNotNull { System.getenv(it) }
        .map { File(it, "rustyfiles/rclone/rclone.conf") }

    private companion object {
        const val TOKEN_BYTES = 32
        const val TAG = "DriveSharing"
    }
}
