package com.drdisagree.teledrive.core.dav

import com.drdisagree.teledrive.core.media.FileByteSource
import com.drdisagree.teledrive.core.media.MediaByteSource
import com.drdisagree.teledrive.core.media.MediaSourceFactory
import com.drdisagree.teledrive.data.local.FileQueryBuilder
import com.drdisagree.teledrive.data.local.dao.FileDao
import com.drdisagree.teledrive.data.local.dao.FolderDao
import com.drdisagree.teledrive.data.mapper.toDomain
import com.drdisagree.teledrive.domain.model.FileQuerySpec
import com.drdisagree.teledrive.domain.repository.ChannelRepository
import com.drdisagree.teledrive.domain.repository.SettingsRepository
import java.io.File
import kotlinx.coroutines.flow.first

/**
 * Every drive as a folder named by its number, which stays when the drive is renamed. Hidden and archived items stay out, and nothing is shown under an app
 * lock. The id of a folder is its drive and its own id, which is empty for the drive itself.
 */
class DriveDavTree(
    private val channels: ChannelRepository,
    private val folderDao: FolderDao,
    private val fileDao: FileDao,
    private val sources: MediaSourceFactory,
    private val settings: SettingsRepository
) : DavTree {

    override suspend fun children(folderId: String?): List<DavNode> {
        if (locked()) return emptyList()
        if (folderId == null) return drives()

        val drive = folderId.substringBefore('/').toLongOrNull() ?: return emptyList()
        val parent = folderId.substringAfter('/').ifEmpty { null }
        val folders = folderDao
            .observeChildrenWithCountsScoped(parent, drive, showHidden = false, showArchived = false)
            .first().map { it.toDomain() }
        val spec = FileQuerySpec(folderId = parent, filterByFolder = true, chatId = drive)
        val files = fileDao.observeList(FileQueryBuilder.build(spec)).first().map { it.toDomain() }

        return folders.map {
            DavNode("$drive/${it.id}", it.name, true, createdAt = it.createdAt, modifiedAt = it.modifiedAt)
        } + files.map {
            DavNode(it.id, it.name, false, it.sizeBytes, it.mimeType, it.createdAt, it.modifiedAt)
        }
    }

    private suspend fun drives(): List<DavNode> = channels.observeChannels().first()
        .map { DavNode("${it.chatId}/", "${it.chatId}", true) }

    override suspend fun open(fileId: String): MediaByteSource? {
        if (locked()) return null
        val file = fileDao.byId(fileId)?.toDomain()?.takeUnless { it.isTrashed } ?: return null
        val local = file.localPath?.let(::File)?.takeIf { it.isFile && it.length() == file.sizeBytes }
        return local?.let(::FileByteSource) ?: sources.sourceFor(file)
    }

    private suspend fun locked(): Boolean = settings.preferences.first().appLockEnabled
}
