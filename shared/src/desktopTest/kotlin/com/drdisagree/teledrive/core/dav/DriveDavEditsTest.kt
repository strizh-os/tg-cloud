package com.drdisagree.teledrive.core.dav

import com.drdisagree.teledrive.core.common.AppError
import com.drdisagree.teledrive.core.common.AppResult
import com.drdisagree.teledrive.core.crypto.SecureFileDeleter
import com.drdisagree.teledrive.core.crypto.StreamCrypto
import com.drdisagree.teledrive.core.dispatchers.DispatcherProvider
import com.drdisagree.teledrive.core.media.MediaInfo
import com.drdisagree.teledrive.core.media.MediaMetadataExtractor
import com.drdisagree.teledrive.data.local.entity.FileEntity
import com.drdisagree.teledrive.data.local.entity.FolderEntity
import com.drdisagree.teledrive.data.repository.FileRepositoryImpl
import com.drdisagree.teledrive.data.repository.SyncHarness
import com.drdisagree.teledrive.data.repository.TEST_CHAT
import com.drdisagree.teledrive.data.repository.TrashRepositoryImpl
import com.drdisagree.teledrive.domain.repository.TransferRepository
import com.drdisagree.teledrive.testing.unused
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveDavEditsTest {

    private val harness = SyncHarness()
    private val files = harness.database.fileDao()
    private val folders = harness.database.folderDao()
    private var queueError: AppError? = null
    private val queued = mutableListOf<String>()

    private val transfers = object : TransferRepository by unused() {
        override suspend fun enqueueUpload(fileId: String, priority: Int): AppResult<String> {
            queueError?.let { return AppResult.Failure(it) }
            queued += fileId
            return AppResult.Success("t")
        }
    }

    private val repository = FileRepositoryImpl(
        fileDao = files,
        folderDao = folders,
        publishScheduler = harness.scheduler,
        localCopyDeleter = unused(),
        telegramClient = harness.telegram,
        manifestCodec = harness.codec,
        folderPathResolver = harness.folderPaths,
        activeChannel = harness.activeChannel,
        noteStore = harness.noteStore,
        streamCrypto = StreamCrypto(),
        driveKeys = harness.driveKeys,
        settingsRepository = harness.settings,
        fileImporter = unused(),
        mediaMetadataExtractor = object : MediaMetadataExtractor {
            override fun extract(file: File, mimeType: String) = MediaInfo(null, null, null)
        }
    )

    private val edits = DriveDavEdits(
        files = repository,
        fileDao = files,
        trash = TrashRepositoryImpl(
            storagePaths = harness.storagePaths,
            fileDao = files,
            folderDao = folders,
            backupDao = harness.database.backupDao(),
            thumbnailDao = harness.database.thumbnailDao(),
            telegramClient = harness.telegram,
            secureFileDeleter = SecureFileDeleter(),
            publishScheduler = harness.scheduler,
            pendingDeleteDao = harness.database.pendingDeleteDao(),
            filePartDao = harness.database.filePartDao(),
            activeChannel = harness.activeChannel,
            transferRepository = transfers,
            tombstoneDao = harness.database.folderTombstoneDao()
        ),
        transfers = transfers,
        settings = harness.settings,
        activeChannel = harness.activeChannel,
        folderPushes = FolderPushes(
            harness.folderState,
            harness.activeChannel,
            harness.settings,
            object : DispatcherProvider {
                override val main = Dispatchers.IO
                override val io = Dispatchers.IO
                override val default = Dispatchers.IO
            }
        ),
        storagePaths = harness.storagePaths
    )

    @After
    fun tearDown() = harness.close()

    @Test
    fun `a file goes to the drive it was put on and keeps its name`() = test {
        put("$OPEN/", "a.txt", "one")
        put("$OTHER/", "a.txt", "two")

        val all = queued.map { files.byId(it)!! }
        assertEquals(listOf(OPEN, OTHER), all.map { it.chatId })
        assertEquals(listOf("a.txt", "a.txt"), all.map { it.name })
        assertEquals("two", File(all[1].localPath!!).readText())
    }

    @Test
    fun `a replaced file is in the trash`() = test {
        val old = put("$OTHER/", "a.txt", "one")
        val new = put("$OTHER/", "a.txt", "two", old)

        assertNotNull(files.byId(old.id)!!.trashedAt)
        assertEquals("a.txt", files.byId(new.id)!!.name)
    }

    @Test
    fun `when the new file cannot go up the old one stays`() = test {
        val old = put("$OPEN/", "a.txt", "one")
        queueError = AppError.InsufficientStorage(2, 1)
        val content = edits.newFile().apply { writeText("two") }

        assertEquals(DavResult.NO_SPACE, edits.put("$OPEN/", "a.txt", content, node(old)))
        assertNull(files.byId(old.id)!!.trashedAt)
        assertEquals(listOf("a.txt"), files.namesInFolder(null))
        assertFalse(content.exists())
    }

    @Test
    fun `files and folders move, get names and are removed`() = test {
        folders.upsert(FolderEntity("f", OPEN, null, "Dir", createdAt = 1, modifiedAt = 1))
        folders.upsert(FolderEntity("g", OPEN, null, "In", createdAt = 1, modifiedAt = 1))
        val file = put("$OPEN/", "a.txt", "one")

        assertEquals(DavResult.DONE, edits.move(node(file), "$OPEN/f", "b.txt", null))
        assertEquals("f" to "b.txt", files.byId(file.id)!!.let { it.folderId to it.name })
        assertEquals(DavResult.DONE, edits.move(DavNode("$OPEN/g", "In", true), "$OPEN/f", "Inside", null))
        assertEquals("f" to "Inside", folders.byId("g")!!.let { it.parentId to it.name })
        assertEquals(DavResult.DONE, edits.createFolder("$OPEN/f", "New"))
        assertEquals(DavResult.TAKEN, edits.createFolder("$OPEN/f", "new"))

        assertEquals(DavResult.DONE, edits.remove(DavNode("$OPEN/f", "Dir", true)))
        assertNotNull(files.byId(file.id)!!.trashedAt)
        assertNotNull(folders.byId("g")!!.trashedAt)
    }

    @Test
    fun `folders of a drive that is not open are sent to Telegram`() = test {
        assertEquals(DavResult.DONE, edits.createFolder("$OTHER/", "New"))

        withTimeout(PUSH_TIMEOUT_MS) {
            while (harness.telegram.uploads.none { "New" in it.second }) delay(PUSH_CHECK_MS)
        }
        assertEquals(OTHER, folders.allFolders(OTHER).single().chatId)
    }

    @Test
    fun `nothing changes under an app lock, and a drive cannot be removed`() = test {
        assertEquals(DavResult.REFUSED, edits.remove(DavNode("$OPEN/", "1", true)))
        harness.settings.update { it.copy(appLockEnabled = true) }
        val content = edits.newFile().apply { writeText("one") }
        assertEquals(DavResult.REFUSED, edits.put("$OPEN/", "a.txt", content, null))
        assertTrue(queued.isEmpty())
    }

    private fun test(block: suspend () -> Unit) = runBlocking { block() }

    private suspend fun put(folder: String, name: String, text: String, old: FileEntity? = null): FileEntity {
        val content = edits.newFile().apply { writeText(text) }
        assertEquals(DavResult.DONE, edits.put(folder, name, content, old?.let(::node)))
        return files.byId(queued.last())!!
    }

    private fun node(file: FileEntity) = DavNode(file.id, file.name, false)

    private companion object {
        const val OPEN = TEST_CHAT
        const val OTHER = 88L
        const val PUSH_TIMEOUT_MS = 15_000L
        const val PUSH_CHECK_MS = 100L
    }
}
