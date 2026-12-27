package com.drdisagree.teledrive.core.dav

import com.drdisagree.teledrive.core.common.SafeLog
import com.drdisagree.teledrive.core.media.parseByteRange
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import kotlinx.coroutines.runBlocking

/**
 * Shows the drive to file managers on this computer over WebDAV. Bound to the loopback address, and
 * every request must carry [token]. Read only without [edits].
 */
class DavServer(
    private val tree: DavTree,
    private val token: String,
    edits: DavEdits? = null
) {

    private val writer = edits?.let { DavWriter(it, ::find) }
    private val methods = if (edits == null) READING else "$READING, $WRITING"

    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool { task ->
        Thread(task, "dav").apply { isDaemon = true }
    }

    /** Any program on the computer can connect, long before it shows a token. */
    private val places = Semaphore(MOST_AT_ONCE)

    /** Returns the port in use: [preferredPort] when it is free. */
    @Synchronized
    fun start(preferredPort: Int): Int {
        server?.let { return it.localPort }
        val address = InetAddress.getByName(LOOPBACK)
        val socket = runCatching { ServerSocket(preferredPort, BACKLOG, address) }
            .getOrElse { ServerSocket(0, BACKLOG, address) }
        server = socket
        pool.execute { accept(socket) }
        return socket.localPort
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    private fun accept(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = runCatching { socket.accept() }.getOrNull() ?: break
            if (places.tryAcquire()) {
                pool.execute { serve(client) }
            } else {
                runCatching { client.close() }
            }
        }
    }

    private fun serve(client: Socket) = try {
        handle(client)
    } finally {
        places.release()
    }

    private fun handle(client: Socket) {
        runCatching {
            client.use { socket ->
                socket.soTimeout = READ_TIMEOUT_MS
                val input = BufferedInputStream(socket.getInputStream())
                val output = BufferedOutputStream(socket.getOutputStream())
                val request = DavHttp.readRequest(input) ?: return
                runBlocking { respond(request, input, output) }
                output.flush()
            }
        }.onFailure { SafeLog.d(TAG, "connection ended: ${it::class.simpleName} ${it.message}") }
    }

    private suspend fun respond(request: DavRequest, input: InputStream, output: OutputStream) {
        if (!allowed(request.headers["authorization"])) {
            return DavHttp.head(output, "401 Unauthorized", "WWW-Authenticate" to "Bearer")
        }

        if (writer != null && request.method in WRITING.split(", ")) {
            return writer.respond(request, input, output)
        }

        DavHttp.skipBody(request, input)
        when (request.method) {
            "OPTIONS" -> DavHttp.head(output, "200 OK", "DAV" to "1", "Allow" to methods)
            "PROPFIND" -> list(request, output)
            "GET", "HEAD" -> send(request, output)
            else -> DavHttp.head(output, "405 Method Not Allowed", "Allow" to methods)
        }
    }

    private suspend fun list(request: DavRequest, output: OutputStream) {
        val depth = request.headers["depth"] ?: "infinity"
        if (depth != "0" && depth != "1") return DavHttp.head(output, "403 Forbidden")
        val node = find(request.path) ?: return DavHttp.head(output, "404 Not Found")

        val entries = buildList {
            add(request.path to node)
            if (depth == "1" && node.isFolder) {
                contents(node.id).forEach { add(request.path + it.name to it) }
            }
        }

        val body = DavXml.listing(entries).toByteArray()
        DavHttp.writeHead(
            output,
            "207 Multi-Status",
            listOf("Content-Type" to "application/xml; charset=utf-8", "Content-Length" to "${body.size}")
        )
        output.write(body)
    }

    private suspend fun send(request: DavRequest, output: OutputStream) {
        val node = find(request.path) ?: return DavHttp.head(output, "404 Not Found")
        if (node.isFolder) return DavHttp.head(output, "405 Method Not Allowed", "Allow" to methods)
        val source = node.id?.let { tree.open(it) } ?: return DavHttp.head(output, "403 Forbidden")

        source.use {
            val size = source.size()
            val asked = request.headers["range"]
            val range = parseByteRange(asked, size)
            if (asked != null && range == null) {
                return DavHttp.head(output, "416 Range Not Satisfiable", "Content-Range" to "bytes */$size")
            }

            val start = range?.first ?: 0L
            val end = range?.last ?: (size - 1)
            val headers = buildList {
                add("Content-Type" to node.mimeType.ifBlank { FALLBACK_MIME })
                add("Accept-Ranges" to "bytes")
                add("Content-Length" to "${end - start + 1}")
                if (node.modifiedAt > 0) add("Last-Modified" to DavXml.date(node.modifiedAt))
                if (range != null) add("Content-Range" to "bytes $start-$end/$size")
            }
            DavHttp.writeHead(output, if (range != null) "206 Partial Content" else "200 OK", headers)
            if (request.method == "HEAD") return

            var position = start
            while (position <= end) {
                val data = source.read(position, minOf(CHUNK.toLong(), end - position + 1).toInt())
                if (data.isEmpty()) break
                output.write(data)
                position += data.size
            }
        }
    }

    private suspend fun find(path: List<String>): DavNode? {
        var node = DavNode(id = null, name = "", isFolder = true)
        for (name in path) {
            if (!node.isFolder) return null
            node = contents(node.id).firstOrNull { it.name == name } ?: return null
        }
        return node
    }

    private suspend fun contents(folderId: String?): List<DavNode> =
        DavNames.unique(tree.children(folderId))

    private fun allowed(header: String?): Boolean = MessageDigest.isEqual(
        header.orEmpty().toByteArray(),
        "Bearer $token".toByteArray()
    )

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val BACKLOG = 32
        const val MOST_AT_ONCE = 32
        const val CHUNK = 256 * 1024
        const val READ_TIMEOUT_MS = 60_000
        const val READING = "OPTIONS, PROPFIND, GET, HEAD"
        const val WRITING = "PUT, MKCOL, DELETE, MOVE, COPY"
        const val FALLBACK_MIME = "application/octet-stream"
        const val TAG = "DavServer"
    }
}
