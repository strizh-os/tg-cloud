package com.drdisagree.teledrive.core.dav

import com.drdisagree.teledrive.core.crypto.StreamCrypto
import com.drdisagree.teledrive.core.files.StorageInspector
import com.drdisagree.teledrive.core.media.FakeDisk
import com.drdisagree.teledrive.core.media.MediaSourceFactory
import com.drdisagree.teledrive.core.media.StreamedFiles
import com.drdisagree.teledrive.data.local.entity.FileEntity
import com.drdisagree.teledrive.data.local.entity.FolderEntity
import com.drdisagree.teledrive.data.repository.FakeSettings
import com.drdisagree.teledrive.data.repository.SyncHarness
import com.drdisagree.teledrive.domain.model.BackupState
import com.drdisagree.teledrive.domain.model.DriveChannel
import com.drdisagree.teledrive.domain.model.FileCategory
import com.drdisagree.teledrive.domain.model.UserPreferences
import com.drdisagree.teledrive.domain.repository.ChannelRepository
import com.drdisagree.teledrive.testing.unused
import java.io.File
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DriveDavTreeTest {

    private val channels = object : ChannelRepository by unused() {
        override fun observeChannels() = flowOf(listOf(drive(1, "Home"), drive(2, "Work")))
    }

    @Test
    fun `every drive is a folder with its own items`() = with { harness, original ->
        val tree = tree(harness, UserPreferences())

        val drives = tree.children(null)
        assertEquals(listOf("1", "2"), drives.map { it.name })
        assertEquals(listOf("Photos", "a.txt"), tree.children(drives[0].id).map { it.name })
        assertEquals(listOf("b.txt"), tree.children(drives[1].id).map { it.name })

        val photos = tree.children(drives[0].id).first { it.isFolder }
        assertEquals(listOf("c.txt"), tree.children(photos.id).map { it.name })
        tree.open("a")!!.use { assertArrayEquals(original.readBytes(), it.read(0, 100)) }
    }

    @Test
    fun `an app lock hides everything`() = with { harness, _ ->
        val tree = tree(harness, UserPreferences(appLockEnabled = true))
        assertEquals(emptyList<DavNode>(), tree.children(null))
        assertEquals(emptyList<DavNode>(), tree.children("1/"))
        assertNull(tree.open("a"))
    }

    private fun with(check: suspend (SyncHarness, File) -> Unit) = runBlocking {
        val original = File.createTempFile("original", ".txt").apply { writeText("hello") }
        SyncHarness().use { harness ->
            val folders = harness.database.folderDao()
            folders.upsert(FolderEntity("f", 1, null, "Photos", createdAt = 1, modifiedAt = 1))
            folders.upsert(FolderEntity("h", 1, null, "Hidden", isHidden = true, createdAt = 1, modifiedAt = 1))
            val files = harness.database.fileDao()
            files.upsert(file("a", 1, null, original.path))
            files.upsert(file("b", 2, null))
            files.upsert(file("c", 1, "f"))
            files.upsert(file("d", 1, null).copy(isHidden = true))
            files.upsert(file("e", 1, null).copy(trashedAt = 5))
            check(harness, original)
        }
        original.delete()
        Unit
    }

    private fun tree(harness: SyncHarness, preferences: UserPreferences) = DriveDavTree(
        channels,
        harness.database.folderDao(),
        harness.database.fileDao(),
        MediaSourceFactory(
            harness.telegram,
            StreamCrypto(),
            harness.driveKeys,
            harness.database.filePartDao(),
            StreamedFiles(
                harness.telegram,
                harness.database.transferDao(),
                FakeSettings(preferences),
                StorageInspector(FakeDisk(Long.MAX_VALUE) { 0 })
            )
        ),
        FakeSettings(preferences)
    )

    private fun drive(id: Long, title: String) = DriveChannel(
        chatId = id, title = title, fileCount = 0, remoteFileCount = 0, storedBytes = 0,
        backupFolders = emptySet(), photoPath = null, isActive = id == 1L, isIndexed = true, lastOpenedAt = 0
    )

    private fun file(id: String, drive: Long, folder: String?, path: String? = null) = FileEntity(
        id = id, folderId = folder, name = "$id.txt", sizeBytes = 5, mimeType = "text/plain",
        category = FileCategory.DOCUMENT, localPath = path, contentHash = null, chatId = drive,
        messageId = null, remoteFileId = null, remoteUniqueId = null,
        backupState = BackupState.entries.first(), createdAt = 1, modifiedAt = 1, addedAt = 1
    )
}
