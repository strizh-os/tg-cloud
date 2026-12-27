package com.drdisagree.teledrive.data.repository

import com.drdisagree.teledrive.domain.repository.SettingsRepository
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Work done with this in its context belongs to [chatId], whichever drive is open in the app. */
class ChosenDrive(val chatId: Long) : AbstractCoroutineContextElement(ChosenDrive) {
    companion object Key : CoroutineContext.Key<ChosenDrive>
}

class ActiveChannel(
    private val settingsRepository: SettingsRepository
) {

    suspend fun id(): Long? = currentCoroutineContext()[ChosenDrive]?.chatId
        ?: settingsRepository.preferences.first().storageChatId

    fun observe(): Flow<Long?> = settingsRepository.preferences
        .map { it.storageChatId }
        .distinctUntilChanged()
}
