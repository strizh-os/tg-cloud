package com.drdisagree.teledrive.core.dav

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder

/** [headers] have names in small letters. The body is still to be read from the connection. */
internal class DavRequest(
    val method: String,
    val path: List<String>,
    val headers: Map<String, String>
) {
    /** Null when the sender does not say. */
    val bodySize: Long?
        get() = headers["content-length"]?.toLongOrNull()
            ?: 0L.takeIf { "transfer-encoding" !in headers }
}

/** The little of HTTP that [DavServer] needs: one request to a connection. */
internal object DavHttp {

    private const val MAX_LINE = 16 * 1024
    private const val MAX_HEADERS = 100
    private const val MAX_BODY = 1024L * 1024

    fun head(output: OutputStream, status: String, vararg headers: Pair<String, String>) =
        writeHead(output, status, headers.toList() + ("Content-Length" to "0"))

    fun writeHead(output: OutputStream, status: String, headers: List<Pair<String, String>>) {
        val text = buildString {
            append("HTTP/1.1 ").append(status).append("\r\n")
            headers.forEach { (name, value) ->
                append(name).append(": ").append(value.filter { it >= ' ' }).append("\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
        output.write(text.toByteArray())
    }

    fun readRequest(input: InputStream): DavRequest? {
        val parts = readLine(input)?.split(" ") ?: return null
        if (parts.size < 2) return null

        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: return null
            if (line.isEmpty()) break
            if (headers.size >= MAX_HEADERS) return null
            headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':', "").trim()
        }

        return DavRequest(parts[0].uppercase(), pathOf(parts[1]), headers)
    }

    fun pathOf(address: String): List<String> = address.substringBefore('?').split('/')
        .filter { it.isNotEmpty() }
        .map { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }

    /** Closing with an unread body resets the connection before the reply arrives. */
    fun skipBody(request: DavRequest, input: InputStream) {
        val size = request.bodySize ?: return
        if (size in 1..MAX_BODY) input.skipNBytes(size)
    }

    private fun readLine(input: InputStream): String? {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val next = input.read()
            if (next == -1 || bytes.size() > MAX_LINE) return null
            if (next == '\n'.code) return bytes.toString("UTF-8").trimEnd('\r')
            bytes.write(next)
        }
    }
}
