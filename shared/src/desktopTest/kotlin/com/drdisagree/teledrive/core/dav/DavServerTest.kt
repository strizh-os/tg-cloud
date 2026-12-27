package com.drdisagree.teledrive.core.dav

import com.drdisagree.teledrive.core.media.MediaByteSource
import java.net.Socket
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DavServerTest {

    private val bytes = Random(3).nextBytes(700_000)

    private val tree = object : DavTree {
        override suspend fun children(folderId: String?): List<DavNode> = when (folderId) {
            null -> listOf(
                DavNode("a", "Отчёт & 100% + #1.txt", false, 700_000, "text/plain", 1, 1_700_000_000_000),
                DavNode("b", "same.txt", false, 700_000, "text/plain"),
                DavNode("c", "Same.txt", false, 700_000, "text/plain"),
                DavNode("locked", "locked.bin", false, 5),
                DavNode("dir", "Папка", true)
            )

            "dir" -> listOf(DavNode("e", "empty.txt", false, 0))
            else -> emptyList()
        }

        override suspend fun open(fileId: String): MediaByteSource? = when (fileId) {
            "locked" -> null
            "e" -> source(ByteArray(0))
            else -> source(bytes)
        }
    }

    private val server = DavServer(tree, TOKEN)
    private val port = server.start(0)

    @After
    fun tearDown() = server.stop()

    @Test
    fun `nothing is given without the token`() {
        assertTrue(ask("PROPFIND", "/", "Depth: 1", token = null).head.startsWith("HTTP/1.1 401"))
        assertTrue(ask("GET", "/same.txt", token = "wrong").head.startsWith("HTTP/1.1 401"))
    }

    @Test
    fun `a listing holds the folder and what is inside`() {
        val reply = ask("PROPFIND", "/", "Depth: 1")

        assertTrue(reply.head.startsWith("HTTP/1.1 207"))
        assertTrue(reply.text.contains("<D:href>/</D:href>"))
        assertTrue(reply.text.contains("Отчёт &amp; 100% + #1.txt"))
        assertTrue(reply.text.contains("same (2).txt") || reply.text.contains("Same (2).txt"))
        assertFalse(reply.text.contains("empty.txt"))
    }

    @Test
    fun `depth zero describes only the item and a deep listing is refused`() {
        assertEquals(1, ask("PROPFIND", "/", "Depth: 0").text.split("<D:response>").size - 1)
        assertTrue(ask("PROPFIND", "/").head.startsWith("HTTP/1.1 403"))
    }

    @Test
    fun `a file comes whole or in part`() {
        val name = "/%D0%9E%D1%82%D1%87%D1%91%D1%82%20%26%20100%25%20+%20%231.txt"
        assertArrayEquals(bytes, ask("GET", name).body)

        val part = ask("GET", name, "Range: bytes=1000-299999")
        assertTrue(part.head.startsWith("HTTP/1.1 206"))
        assertArrayEquals(bytes.copyOfRange(1000, 300_000), part.body)
        assertTrue(ask("GET", name, "Range: bytes=900000-").head.startsWith("HTTP/1.1 416"))
    }

    @Test
    fun `an empty file is empty`() {
        val reply = ask("GET", "/%D0%9F%D0%B0%D0%BF%D0%BA%D0%B0/empty.txt")
        assertTrue(reply.head.startsWith("HTTP/1.1 200"))
        assertEquals(0, reply.body.size)
    }

    @Test
    fun `missing and unreadable files say so`() {
        assertTrue(ask("GET", "/none.txt").head.startsWith("HTTP/1.1 404"))
        assertTrue(ask("GET", "/locked.bin").head.startsWith("HTTP/1.1 403"))
    }

    @Test
    fun `nothing can be changed`() {
        for (method in listOf("PUT", "DELETE", "MKCOL", "MOVE", "COPY", "PROPPATCH", "LOCK")) {
            assertTrue(method, ask(method, "/same.txt").head.startsWith("HTTP/1.1 405"))
        }
    }

    /** Names a file manager on Windows could not show, and a file named like a folder. */
    @Test
    fun `names are safe and unique`() {
        val names = DavNames.unique(
            listOf(
                DavNode("1", "a/b", false),
                DavNode("2", "..", false),
                DavNode("3", "x.", false),
                DavNode("4", "X", true)
            )
        ).associate { it.id to it.name }

        assertEquals(mapOf("1" to "a_b", "2" to "_", "3" to "x (2)", "4" to "X"), names)
    }

    /** Set RCLONE to the program's path to read the drive the way file managers do. */
    @Test
    fun `rclone reads the drive`() {
        val rclone = System.getenv("RCLONE") ?: return
        fun run(vararg args: String): ByteArray {
            val process = ProcessBuilder(
                rclone, *args, "--config", "/dev/null", "--retries", "1",
                "--webdav-url", "http://127.0.0.1:$port/", "--webdav-bearer-token", TOKEN
            ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
            val out = process.inputStream.readBytes()
            assertEquals(0, process.waitFor())
            return out
        }

        val listed = String(run("lsf", "-R", ":webdav:")).lines()
        assertTrue(listed.toString(), listed.containsAll(listOf("Папка/", "Папка/empty.txt", "same.txt")))
        assertArrayEquals(bytes, run("cat", ":webdav:Отчёт & 100% + #1.txt"))
        assertArrayEquals(
            bytes.copyOfRange(5000, 5100),
            run("cat", "--offset", "5000", "--count", "100", ":webdav:same.txt")
        )
    }

    private class Reply(val head: String, val body: ByteArray) {
        val text: String get() = String(body)
    }

    private fun ask(
        method: String,
        path: String,
        vararg headers: String,
        token: String? = TOKEN
    ): Reply = Socket("127.0.0.1", port).use { socket ->
        val lines = listOf("$method $path HTTP/1.1", "Host: 127.0.0.1") + headers +
            listOfNotNull(token?.let { "Authorization: Bearer $it" })
        socket.getOutputStream().write((lines.joinToString("\r\n") + "\r\n\r\n").toByteArray())

        val all = socket.getInputStream().readBytes()
        val text = String(all, Charsets.ISO_8859_1)
        val split = text.indexOf("\r\n\r\n")
        Reply(text.take(split), all.copyOfRange(split + 4, all.size))
    }

    private fun source(content: ByteArray) = object : MediaByteSource {
        override suspend fun size(): Long = content.size.toLong()

        override suspend fun read(position: Long, count: Int): ByteArray =
            content.copyOfRange(position.toInt(), minOf(content.size.toLong(), position + count).toInt())

        override fun close() = Unit
    }

    private companion object {
        const val TOKEN = "secret"
    }
}
