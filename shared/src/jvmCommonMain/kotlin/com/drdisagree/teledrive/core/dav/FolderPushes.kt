package com.drdisagree.teledrive.core.dav

import com.drdisagree.teledrive.core.common.SafeLog
import com.drdisagree.teledrive.core.common.runCatchingCancellable
import com.drdisagree.teledrive.core.dispatchers.DispatcherProvider
import com.drdisagree.teledrive.data.repository.ActiveChannel
import com.drdisagree.teledrive.data.repository.FolderStateSynchronizer
import com.drdisagree.teledrive.domain.repository.SettingsRepository
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The app sends changed folders to Telegram for the open drive only. This does it for the others. */
class FolderPushes(
    private val synchronizer: FolderStateSynchronizer,
    private val activeChannel: ActiveChannel,
    private val settings: SettingsRepository,
    dispatchers: DispatcherProvider
) {

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val waiting = ConcurrentHashMap<Long, Job>()

    /** Many changes in a row are sent once. */
    suspend fun changed() {
        val drive = activeChannel.id() ?: return
        if (drive == settings.preferences.first().storageChatId) return

        waiting.put(drive, scope.launch {
            repeat(ATTEMPTS) { attempt ->
                delay((QUIET_SECONDS * (attempt + 1)).seconds)
                runCatchingCancellable { synchronizer.push(drive) }
                    .onSuccess { return@launch }
                    .onFailure { SafeLog.w(TAG, "Folders of a drive not sent yet", it) }
            }
        })?.cancel()
    }

    private companion object {
        const val QUIET_SECONDS = 3
        const val ATTEMPTS = 10
        const val TAG = "FolderPushes"
    }
}
