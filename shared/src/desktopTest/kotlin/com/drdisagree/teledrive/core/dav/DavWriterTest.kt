package com.drdisagree.teledrive.core.dav

import com.drdisagree.teledrive.core.media.FileByteSource
import com.drdisagree.teledrive.core.media.MediaByteSource
import java.io.File
import java.net.Socket
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DavWriterTest {

    @get:Rule
    val folder = TemporaryFolder()

    /** The drive "1" is a folder on this computer. */
    private inner class Disk : DavTree, DavEdits {
        val top = folder.newFolder("top")
        private fun at(id: String?) = if (id == null) top else File(top, id)

        override suspend fun children(folderId: String?) = at(folderId).listFiles()!!.map {
            DavNode(it.relativeTo(top).path, it.name, it.isDirectory, it.length())
        }

        override suspend fun open(fileId: String): MediaByteSource = FileByteSource(at(fileId))

        val receiving = folder.newFolder("receiving")
        override fun newFile() = File(receiving, UUID.randomUUID().toString())

        override suspend fun put(folderId: String, name: String, content: File, replaced: DavNode?): DavResult {
            content.copyTo(File(at(folderId), name), overwrite = replaced != null)
            return DavResult.DONE
        }

        override suspend fun createFolder(folderId: String, name: String) = done(File(at(folderId), name).mkdir())

        override suspend fun remove(node: DavNode) = done(at(node.id).deleteRecursively())

        override suspend fun move(node: DavNode, folderId: String, name: String, replaced: DavNode?) =
            done(at(node.id).renameTo(File(at(folderId), name)))

        override suspend fun copy(node: DavNode, folderId: String, name: String, replaced: DavNode?): DavResult {
            at(node.id).copyTo(File(at(folderId), name), overwrite = true)
            return DavResult.DONE
        }

        private fun done(ok: Boolean) = if (ok) DavResult.DONE else DavResult.FAILED
    }

    private val disk by lazy { Disk() }
    private val drive by lazy { File(disk.top, "1").apply { mkdir() } }
    private val server by lazy { DavServer(disk, TOKEN, disk) }
    private val port by lazy { server.start(0) }

    @After
    fun tearDown() = server.stop()

    @Test
    fun `files are put, replaced, renamed and removed`() {
        drive
        assertEquals("201", ask("PUT", "/1/a.txt", "one"))
        assertEquals("one", File(drive, "a.txt").readText())
        assertEquals("201", ask("PUT", "/1/a.txt", "two!"))
        assertEquals("two!", File(drive, "a.txt").readText())
        assertEquals("201", ask("MOVE", "/1/a.txt", "", "Destination: http://127.0.0.1:$port/1/%D0%B1%20%2B.txt"))
        assertEquals("two!", File(drive, "б +.txt").readText())
        assertEquals("204", ask("DELETE", "/1/%D0%B1%20+.txt"))
        assertEquals(0, drive.list()!!.size)
    }

    @Test
    fun `what cannot be done is refused and changes nothing`() {
        File(drive, "a.txt").writeText("one")
        File(drive, "dir").mkdir()
        File(disk.top, "2").mkdir()
        val to = "Destination: http://127.0.0.1:$port"

        assertEquals("403", ask("DELETE", "/1/"))
        assertEquals("403", ask("PUT", "/x.txt", "x"))
        assertEquals("409", ask("PUT", "/1/none/x.txt", "x"))
        assertEquals("415", ask("PUT", "/1/empty.txt", ""))
        assertEquals("405", ask("PUT", "/1/dir", "x"))
        assertEquals("405", ask("MKCOL", "/1/dir"))
        assertEquals("404", ask("DELETE", "/1/none"))
        assertEquals("400", ask("MOVE", "/1/a.txt"))
        assertEquals("502", ask("MOVE", "/1/a.txt", "", "$to/2/a.txt"))
        assertEquals("403", ask("MOVE", "/1/dir", "", "$to/1/dir/inside"))
        assertEquals("412", ask("MOVE", "/1/a.txt", "", "$to/1/dir"))
        assertEquals("one", File(drive, "a.txt").readText())
        assertEquals(setOf("a.txt", "dir"), drive.list()!!.toSet())
    }

    @Test
    fun `a file cut short is not kept`() {
        drive
        Socket("127.0.0.1", port).use {
            it.getOutputStream().write(
                "PUT /1/a.txt HTTP/1.1\r\nAuthorization: Bearer $TOKEN\r\nContent-Length: 100\r\n\r\nhalf".toByteArray()
            )
            it.shutdownOutput()
            it.getInputStream().readBytes()
        }
        assertEquals(0, drive.list()!!.size)
        assertEquals(0, disk.receiving.list()!!.size)
    }

    /** Set RCLONE to the program's path to change the drive the way file managers do. */
    @Test
    fun `rclone changes the drive`() {
        val rclone = System.getenv("RCLONE") ?: return
        drive
        fun run(vararg args: String, input: File? = null) {
            val process = ProcessBuilder(
                rclone, *args, "--config", "/dev/null", "--retries", "1",
                "--webdav-url", "http://127.0.0.1:$port/1/", "--webdav-bearer-token", TOKEN
            ).redirectErrorStream(true).apply { input?.let(::redirectInput) }.start()
            val said = process.inputStream.readBytes().decodeToString()
            assertEquals(said, 0, process.waitFor())
        }

        val source = folder.newFolder("Мои файлы")
        val big = ByteArray(BIG) { it.toByte() }
        File(source, "100% + #1.bin").writeBytes(big)
        File(source, "вложено").mkdir()
        File(source, "вложено/a.txt").writeText("a")

        run("copy", source.path, ":webdav:Папка")
        assertArrayEquals(big, File(drive, "Папка/100% + #1.bin").readBytes())
        run("moveto", ":webdav:Папка/вложено/a.txt", ":webdav:Папка/б.txt")
        assertEquals("a", File(drive, "Папка/б.txt").readText())
        run("copyto", ":webdav:Папка/б.txt", ":webdav:в.txt")
        run("moveto", ":webdav:Папка", ":webdav:Другая")
        assertTrue(File(drive, "Другая/б.txt").isFile)
        run("rcat", ":webdav:поток.bin", input = File(source, "100% + #1.bin"))
        assertArrayEquals(big, File(drive, "поток.bin").readBytes())
        run("deletefile", ":webdav:поток.bin")
        run("mkdir", ":webdav:пусто")
        run("rmdir", ":webdav:пусто")
        run("deletefile", ":webdav:в.txt")
        run("purge", ":webdav:Другая")
        assertEquals(0, drive.list()!!.size)
    }

    private fun ask(method: String, path: String, body: String = "", vararg headers: String): String =
        Socket("127.0.0.1", port).use { socket ->
            val lines = listOf(
                "$method $path HTTP/1.1",
                "Authorization: Bearer $TOKEN",
                "Content-Length: ${body.length}"
            ) + headers
            socket.getOutputStream().write((lines.joinToString("\r\n") + "\r\n\r\n" + body).toByteArray())
            socket.getInputStream().readBytes().decodeToString().split(" ")[1]
        }

    private companion object {
        const val TOKEN = "secret"
        const val BIG = 3_000_000
    }
}
