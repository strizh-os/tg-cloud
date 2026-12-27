package com.drdisagree.teledrive.core.dav

import com.drdisagree.teledrive.core.common.AppError
import com.drdisagree.teledrive.core.common.AppResult
import com.drdisagree.teledrive.core.files.AppStoragePaths
import com.drdisagree.teledrive.data.local.FileQueryBuilder
import com.drdisagree.teledrive.data.local.NameSortKey
import com.drdisagree.teledrive.data.local.dao.FileDao
import com.drdisagree.teledrive.data.local.entity.FileEntity
import com.drdisagree.teledrive.data.repository.ActiveChannel
import com.drdisagree.teledrive.data.repository.ChosenDrive
import com.drdisagree.teledrive.domain.model.FileQuerySpec
import com.drdisagree.teledrive.domain.repository.FileRepository
import com.drdisagree.teledrive.domain.repository.SettingsRepository
import com.drdisagree.teledrive.domain.repository.TransferRepository
import com.drdisagree.teledrive.domain.repository.TrashRepository
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Changes to any drive, open in the app or not, made the way the app makes them: files go up
 * through its queue, and what is removed or replaced goes to its trash.
 */
class DriveDavEdits(
    private val files: FileRepository,
    private val fileDao: FileDao,
    private val trash: TrashRepository,
    private val transfers: TransferRepository,
    private val settings: SettingsRepository,
    private val activeChannel: ActiveChannel,
    private val folderPushes: FolderPushes,
    private val storagePaths: AppStoragePaths
) : DavEdits {

    private val mutex = Mutex()

    init {
        receiving().listFiles()?.forEach { it.delete() }
    }

    override fun newFile(): File = File(receiving().apply { mkdirs() }, UUID.randomUUID().toString())

    override suspend fun put(folderId: String, name: String, content: File, replaced: DavNode?): DavResult =
        change(folderId, replaced) { parent ->
            // Files here are deleted by the app once they are in Telegram.
            val staged = File(File(storagePaths.filesDir, "imports").apply { mkdirs() }, content.name)
            Files.move(content.toPath(), staged.toPath())

            val file = when (val added = files.importLocalFile(staged.path, parent, name)) {
                is AppResult.Success -> added.value
                is AppResult.Failure -> {
                    staged.delete()
                    return@change DavResult.FAILED
                }
            }
            keepName(file.id, parent, name)

            when (val queued = transfers.enqueueUpload(file.id)) {
                is AppResult.Success -> DavResult.DONE
                is AppResult.Failure -> {
                    fileDao.deleteByIds(listOf(file.id))
                    staged.delete()
                    if (queued.error is AppError.InsufficientStorage) DavResult.NO_SPACE else DavResult.FAILED
                }
            }
        }

    override suspend fun createFolder(folderId: String, name: String): DavResult =
        change(folderId) { parent ->
            val created = files.createFolder(parent, name)
            folderPushes.changed()
            when {
                created is AppResult.Success -> DavResult.DONE
                (created as AppResult.Failure).error == AppError.FolderNameTaken -> DavResult.TAKEN
                else -> DavResult.FAILED
            }
        }

    override suspend fun remove(node: DavNode): DavResult = when {
        node.id == null -> DavResult.REFUSED
        node.isFolder -> change(node.id) { id ->
            if (id == null) return@change DavResult.REFUSED
            result(trash.moveFolderToTrash(id)).also { folderPushes.changed() }
        }
        else -> change(null) { result(trash.moveFilesToTrash(listOf(node.id))) }
    }

    override suspend fun move(node: DavNode, folderId: String, name: String, replaced: DavNode?): DavResult =
        change(folderId, replaced) { parent ->
            when {
                node.id == null -> DavResult.REFUSED
                node.isFolder -> moveFolder(node, parent, name)
                else -> moveFile(node.id, node.name, parent, name)
            }
        }

    override suspend fun copy(node: DavNode, folderId: String, name: String, replaced: DavNode?): DavResult =
        change(folderId, replaced) { parent ->
            // File managers copy a folder file by file.
            if (node.id == null || node.isFolder) return@change DavResult.REFUSED

            // The app cannot copy what is still going up, nor files sent in several parts.
            val source = fileDao.byId(node.id)
            if (source?.remoteFileId == null || source.partCount > 1) return@change DavResult.REFUSED

            val before = inside(parent).mapTo(HashSet()) { it.id }
            val copied = result(files.copyFiles(listOf(node.id), parent))
            if (copied != DavResult.DONE) return@change copied

            val copy = inside(parent).firstOrNull { it.id !in before }
                ?: return@change DavResult.FAILED
            moveFile(copy.id, copy.name, parent, name)
        }

    private suspend fun inside(parent: String?): List<FileEntity> = fileDao.observeList(
        FileQueryBuilder.build(
            FileQuerySpec(folderId = parent, filterByFolder = true, chatId = activeChannel.id())
        )
    ).first()

    private suspend fun moveFolder(node: DavNode, parent: String?, name: String): DavResult {
        val id = node.id?.substringAfter('/')?.ifEmpty { null } ?: return DavResult.REFUSED
        if (files.getFolder(id)?.parentId != parent) {
            result(files.moveFolder(id, parent)).let { if (it != DavResult.DONE) return it }
        }
        val renamed = if (name == node.name) DavResult.DONE else result(files.renameFolder(id, name))
        folderPushes.changed()
        return renamed
    }

    private suspend fun moveFile(id: String, shown: String, parent: String?, name: String): DavResult {
        if (files.getFile(id)?.folderId != parent) {
            result(files.moveFiles(listOf(id), parent)).let { if (it != DavResult.DONE) return it }
        }
        if (name == shown) return DavResult.DONE
        return result(files.renameFile(id, name)).also { keepName(id, parent, name) }
    }

    /** At the top of a drive the app also steps aside for names on other drives. Here it must not. */
    private suspend fun keepName(id: String, parent: String?, name: String) {
        if (fileDao.byId(id)?.name == name) return
        if (fileDao.idsNamedInFolder(parent, name, activeChannel.id()).any { it != id }) return
        fileDao.rename(id, name, NameSortKey.of(name), System.currentTimeMillis())
    }

    /** One change at a time, on the drive [folderId] is on. [replaced] comes back if it fails. */
    private suspend fun change(
        folderId: String?,
        replaced: DavNode? = null,
        work: suspend (folder: String?) -> DavResult
    ): DavResult = mutex.withLock {
        if (settings.preferences.first().appLockEnabled) return DavResult.REFUSED
        if (folderId == null) return work(null)
        val drive = folderId.substringBefore('/').toLongOrNull() ?: return DavResult.REFUSED

        withContext(ChosenDrive(drive)) {
            val old = listOfNotNull(replaced?.id)
            if (old.isNotEmpty()) trash.moveFilesToTrash(old)
            var done = false
            try {
                work(folderId.substringAfter('/').ifEmpty { null }).also { done = it == DavResult.DONE }
            } finally {
                if (!done && old.isNotEmpty()) trash.restoreFiles(old)
            }
        }
    }

    private fun result(from: AppResult<*>): DavResult =
        if (from is AppResult.Success) DavResult.DONE else DavResult.FAILED

    private fun receiving() = File(storagePaths.filesDir, "receiving")
}
