package com.drdisagree.teledrive.core.dav

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URI

/** The requests that change something. The top of the tree and what lies in it stay as they are. */
internal class DavWriter(
    private val edits: DavEdits,
    private val find: suspend (List<String>) -> DavNode?
) {

    suspend fun respond(request: DavRequest, input: InputStream, output: OutputStream) {
        if (request.method != "PUT") DavHttp.skipBody(request, input)
        val status = if (request.path.size < 2) {
            DavResult.REFUSED.status
        } else {
            when (request.method) {
                "PUT" -> put(request, input, output)
                "MKCOL" -> createFolder(request)
                "DELETE" -> remove(request)
                else -> transfer(request)
            }
        }
        DavHttp.head(output, status)
    }

    private suspend fun put(request: DavRequest, input: InputStream, output: OutputStream): String {
        val size = request.bodySize ?: return "411 Length Required"
        val parent = folder(request.path) ?: return NO_PARENT
        val present = find(request.path)
        if (present?.isFolder == true) return DavResult.TAKEN.status
        if (size == 0L) return DavResult.EMPTY.status

        val file = edits.newFile()
        try {
            if (file.parentFile.usableSpace < size + SPARE_BYTES) return DavResult.NO_SPACE.status
            if (request.headers["expect"].equals("100-continue", ignoreCase = true)) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray())
                output.flush()
            }
            receive(input, file, size)
            return edits.put(parent, request.path.last(), file, present).status
        } finally {
            file.delete()
        }
    }

    private fun receive(input: InputStream, file: File, size: Long) = file.outputStream().use { out ->
        val buffer = ByteArray(BUFFER)
        var left = size
        while (left > 0) {
            val count = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (count < 0) error("The sender stopped before the end")
            out.write(buffer, 0, count)
            left -= count
        }
    }

    private suspend fun createFolder(request: DavRequest): String {
        if (find(request.path) != null) return DavResult.TAKEN.status
        val parent = folder(request.path) ?: return NO_PARENT
        return edits.createFolder(parent, request.path.last()).status
    }

    private suspend fun remove(request: DavRequest): String {
        val node = find(request.path) ?: return NOT_FOUND
        return done(edits.remove(node), replaced = true)
    }

    private suspend fun transfer(request: DavRequest): String {
        val node = find(request.path) ?: return NOT_FOUND
        val target = request.headers["destination"]
            ?.let { runCatching { DavHttp.pathOf(URI(it).rawPath) }.getOrNull() }
            ?: return "400 Bad Request"
        if (target.size < 2 || target.take(request.path.size) == request.path) return DavResult.REFUSED.status
        if (target.first() != request.path.first()) return "502 Bad Gateway"

        val present = find(target)
        if (present != null && request.headers["overwrite"].equals("F", ignoreCase = true)) {
            return "412 Precondition Failed"
        }
        // A folder is never replaced as a whole: what is in it would go with it.
        if (present?.isFolder == true) return "412 Precondition Failed"

        val parent = folder(target) ?: return NO_PARENT
        val result = if (request.method == "MOVE") {
            edits.move(node, parent, target.last(), present)
        } else {
            edits.copy(node, parent, target.last(), present)
        }
        return done(result, replaced = present != null)
    }

    private fun done(result: DavResult, replaced: Boolean): String =
        if (result == DavResult.DONE && replaced) "204 No Content" else result.status

    private suspend fun folder(path: List<String>): String? =
        find(path.dropLast(1))?.takeIf { it.isFolder }?.id

    private companion object {
        const val BUFFER = 256 * 1024
        const val SPARE_BYTES = 200L * 1024 * 1024
        const val NOT_FOUND = "404 Not Found"
        const val NO_PARENT = "409 Conflict"
    }
}
