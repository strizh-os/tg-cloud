package com.drdisagree.teledrive.core.dav

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder

/** [headers] have names in small letters. */
internal class DavRequest(
    val method: String,
    val path: List<String>,
    val headers: Map<String, String>
)

/** The little of HTTP that [DavServer] needs: one request to a connection. */
internal object DavHttp {

    private const val MAX_LINE = 16 * 1024
    private const val MAX_HEADERS = 100
    private const val MAX_BODY = 64L * 1024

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

        // Closing with an unread body resets the connection before the reply arrives.
        val body = headers["content-length"]?.toLongOrNull() ?: 0L
        if (body in 1..MAX_BODY) input.skipNBytes(body)

        val path = parts[1].substringBefore('?').split('/').filter { it.isNotEmpty() }
            .map { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }
        return DavRequest(parts[0].uppercase(), path, headers)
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
